package org.chuma.homecontroller.extensions.external.inverter;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.chuma.homecontroller.extensions.external.inverter.ElectricitySpotPriceMonitor.IntervalPrice;
import org.chuma.homecontroller.extensions.external.inverter.ForceChargePlanner.Slot;
import org.chuma.homecontroller.extensions.external.inverter.InverterState.BatteryMode;
import org.chuma.homecontroller.extensions.external.inverter.InverterState.Mode;
import org.chuma.homecontroller.extensions.external.inverter.VppBatteryControl.Owner;
import org.chuma.homecontroller.extensions.external.inverter.impl.SolaxInverterModbusClient;
import org.chuma.homecontroller.extensions.external.utils.IntervalScheduler;

/**
 * The one-shot force charge driven minute by minute. The client records the commands instead of writing them,
 * nothing connects to an inverter.
 */
public class ForceChargeTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);
    private static final LocalDate TOMORROW = TODAY.plusDays(1);

    private static class RecordingClient extends SolaxInverterModbusClient {
        final List<String> commands = new ArrayList<>();
        final List<LocalDateTime> times = new ArrayList<>();
        Clock clock;
        boolean vppSupported = true;

        RecordingClient() {
            super("127.0.0.1");
        }

        @Override
        public synchronized boolean isVppSupported() {
            return vppSupported;
        }

        @Override
        public synchronized void vppPvBattery(int pvLimitW, int batteryW, int durationS) {
            record("pvBattery " + pvLimitW + " " + batteryW + " " + durationS);
        }

        @Override
        public synchronized void vppDisable() {
            record("disable");
        }

        private void record(String command) {
            commands.add(command);
            times.add(LocalDateTime.now(clock));
        }
    }

    private static class MutableClock extends Clock {
        Instant instant;

        void set(LocalDateTime time) {
            instant = time.atZone(ZoneId.systemDefault()).toInstant();
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.systemDefault();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private final MutableClock clock = new MutableClock();
    private final MemoryStateMap stateMap = new MemoryStateMap();
    private final IntervalScheduler highTariff = new IntervalScheduler(() -> {
    }, () -> {
    });
    private RecordingClient client;
    private VppBatteryControl vpp;
    private IntervalPrice[] prices;
    private double soc;
    private Mode mode;
    private boolean exitIdle;
    private int capacityWh;
    private int chargeRateW;
    private boolean exportAllowed;

    @Before
    public void setUp() {
        client = new RecordingClient();
        client.clock = clock;
        vpp = new VppBatteryControl(client, true);
        highTariff.setIntervals("7:00-11:00;17:00-21:00");
        prices = ForceChargePlannerTest.prices(ForceChargeTest::night, TODAY, TOMORROW);
        soc = 35;
        mode = Mode.Idle;
        exitIdle = true;
        capacityWh = 10_000;
        chargeRateW = 4800;
        exportAllowed = true;
        at("2026-12-08T20:10");
    }

    /**
     * Cheapest at 3:00, more expensive the farther from it.
     */
    private static double night(LocalDateTime t) {
        double hours = t.getHour() + t.getMinute() / 60.0;
        double fromThree = Math.min(Math.abs(hours - 3), 24 - Math.abs(hours - 3));
        return 2 + fromThree / 2;
    }

    private static LocalDateTime t(String s) {
        return LocalDateTime.parse(s);
    }

    private void at(String time) {
        clock.set(t(time));
    }

    private ForceCharge forceCharge() {
        return new ForceCharge(vpp, stateMap, clock, () -> prices, highTariff, () -> 100, capacityWh, 4800, chargeRateW, exportAllowed);
    }

    private InverterState state() {
        int socNow = (int)Math.floor(soc);
        Mode modeNow = mode;
        boolean exitIdleNow = exitIdle;
        return (InverterState)Proxy.newProxyInstance(InverterState.class.getClassLoader(),
                new Class<?>[]{InverterState.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getMode" -> modeNow;
                    case "getBatteryMode" -> BatteryMode.SelfUse;
                    case "getBatterySoc" -> socNow;
                    case "getSelfUseMinimalSoc" -> 100;
                    case "isVppExitIdleEnabled" -> exitIdleNow;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /**
     * Ticks every minute until the time; while the charge holds the battery it charges 0.8 % a minute.
     */
    private void runUntil(ForceCharge fc, String time) {
        LocalDateTime end = t(time);
        for (LocalDateTime now = LocalDateTime.now(clock); now.isBefore(end); now = now.plusMinutes(1)) {
            clock.set(now);
            fc.tick(state());
            if (vpp.getOwner() == Owner.FORCE_CHARGE) {
                soc = Math.min(100, soc + 0.8);
            }
        }
        clock.set(end);
    }

    private List<LocalDateTime> commandTimes(String command) {
        List<LocalDateTime> result = new ArrayList<>();
        for (int i = 0; i < client.commands.size(); i++) {
            if (client.commands.get(i).startsWith(command)) {
                result.add(client.times.get(i));
            }
        }
        return result;
    }

    private static IntervalPrice[] prices(Function<LocalDateTime, Double> price) {
        return ForceChargePlannerTest.prices(price, TODAY, TOMORROW);
    }

    @Test
    public void testTurnOnStoresTheNextHighTariffStart() {
        ForceCharge fc = forceCharge();
        fc.turnOn(state());

        Assert.assertEquals("2026-12-09T07:00", stateMap.getString(ForceCharge.KEY_UNTIL));
        ForceCharge.Status status = fc.getStatus(state());
        Assert.assertTrue(status.isOn());
        Assert.assertEquals(t("2026-12-09T07:00"), status.deadline());
        Assert.assertFalse(status.endOfPrices());
        Assert.assertEquals(100, status.targetSoc());
        Assert.assertEquals(6, status.plan().slots().size());
        Assert.assertEquals(6.5, status.plan().kwh(), 1e-9);
    }

    @Test
    public void testDeadlineAtTheEndOfThePrices() {
        prices = ForceChargePlannerTest.prices(ForceChargeTest::night, TODAY);
        ForceCharge fc = forceCharge();
        ForceCharge.Status off = fc.getStatus(state());
        Assert.assertEquals(t("2026-12-09T00:00"), off.deadline());
        Assert.assertTrue(off.endOfPrices());

        fc.turnOn(state());

        Assert.assertEquals("2026-12-09T00:00", stateMap.getString(ForceCharge.KEY_UNTIL));
        Assert.assertTrue(fc.getStatus(state()).endOfPrices());
    }

    @Test
    public void testPlanIsInTheStatusWhileOff() {
        ForceCharge.Status status = forceCharge().getStatus(state());

        Assert.assertFalse(status.isOn());
        Assert.assertNull(status.blocked());
        Assert.assertEquals(t("2026-12-09T07:00"), status.deadline());
        Assert.assertEquals(t("2026-12-09T02:30"), status.plan().slots().get(0).from());
    }

    @Test
    public void testCannotTurnOnWithoutAPriceForNow() {
        prices = ForceChargePlannerTest.prices(ForceChargeTest::night, TOMORROW);
        ForceCharge fc = forceCharge();

        Assert.assertEquals("No electricity prices for now", fc.getStatus(state()).blocked());
        IllegalStateException e = Assert.assertThrows(IllegalStateException.class, () -> fc.turnOn(state()));
        Assert.assertEquals("No electricity prices for now", e.getMessage());
        Assert.assertNull(stateMap.getString(ForceCharge.KEY_UNTIL));
    }

    @Test
    public void testCannotTurnOnWithoutHighTariff() {
        highTariff.setIntervals("");
        ForceCharge fc = forceCharge();

        Assert.assertEquals("No high tariff times, so there is no deadline", fc.getStatus(state()).blocked());
        Assert.assertThrows(IllegalStateException.class, () -> fc.turnOn(state()));
    }

    @Test
    public void testUnavailableWithoutExitIdle() {
        exitIdle = false;
        ForceCharge fc = forceCharge();

        Assert.assertEquals("VPPExitIdleEn is disabled on the inverter", fc.getStatus(state()).unavailable());
        IllegalStateException e = Assert.assertThrows(IllegalStateException.class, () -> fc.turnOn(state()));
        Assert.assertTrue(e.getMessage(), e.getMessage().contains("VPPExitIdleEn"));
    }

    @Test
    public void testUnavailableWithoutVppOrBattery() {
        client.vppSupported = false;
        Assert.assertEquals("the inverter firmware has no VPP", forceCharge().getStatus(state()).unavailable());

        client.vppSupported = true;
        capacityWh = 0;
        Assert.assertNotNull(forceCharge().getStatus(state()).unavailable());
        Assert.assertNotNull(forceCharge().getStatus(null).unavailable());
    }

    @Test
    public void testNight() {
        ForceCharge fc = forceCharge();
        fc.turnOn(state());

        runUntil(fc, "2026-12-09T07:05");

        List<LocalDateTime> charges = commandTimes("pvBattery");
        // decided for 2:30 at the wake lead before it
        Assert.assertEquals(t("2026-12-09T02:24"), charges.get(0));
        Assert.assertEquals("pvBattery 30000 -4800 180", client.commands.get(0));
        // charged without a gap until the target, then released once
        for (int i = 1; i < charges.size(); i++) {
            Assert.assertEquals(charges.get(i - 1).plusMinutes(1), charges.get(i));
        }
        Assert.assertEquals(100, soc, 0);
        Assert.assertEquals(List.of(charges.get(charges.size() - 1).plusMinutes(1)), commandTimes("disable"));
        Assert.assertEquals(Owner.NONE, vpp.getOwner());
        // switched off at the deadline
        Assert.assertNull(stateMap.getString(ForceCharge.KEY_UNTIL));
        Assert.assertFalse(fc.isOn());
    }

    @Test
    public void testNoNewBlockWithinTheTolerance() {
        soc = 98;
        ForceCharge fc = forceCharge();
        fc.turnOn(state());

        Assert.assertTrue(fc.getStatus(state()).plan().slots().isEmpty());
        runUntil(fc, "2026-12-09T07:05");

        Assert.assertEquals(List.of(), client.commands);
    }

    @Test
    public void testStopsAtTheTarget() {
        soc = 90;
        ForceCharge fc = forceCharge();
        fc.turnOn(state());
        // one slot, 3:00
        runUntil(fc, "2026-12-09T03:05");
        Assert.assertEquals(Owner.FORCE_CHARGE, vpp.getOwner());

        soc = 100;
        fc.tick(state());

        Assert.assertEquals(Owner.NONE, vpp.getOwner());
        Assert.assertEquals("disable", client.commands.get(client.commands.size() - 1));
        Assert.assertTrue(fc.isOn());
    }

    @Test
    public void testTurnOffEndsTheCharge() {
        ForceCharge fc = forceCharge();
        fc.turnOn(state());
        runUntil(fc, "2026-12-09T02:35");

        Assert.assertTrue(fc.turnOff());

        Assert.assertEquals(Owner.NONE, vpp.getOwner());
        Assert.assertNull(stateMap.getString(ForceCharge.KEY_UNTIL));
        Assert.assertEquals("disable", client.commands.get(client.commands.size() - 1));
    }

    @Test
    public void testRestartSkipsTheSlotInProgress() {
        ForceCharge fc = forceCharge();
        fc.turnOn(state());
        runUntil(fc, "2026-12-09T02:35");
        client.commands.clear();
        client.times.clear();

        // the application restarts; the VPP mode it left ends by itself
        vpp = new VppBatteryControl(client, true);
        ForceCharge restarted = forceCharge();
        Assert.assertTrue(restarted.isOn());
        runUntil(restarted, "2026-12-09T02:39");
        Assert.assertEquals(List.of(), client.commands);

        runUntil(restarted, "2026-12-09T02:45");
        // decided again at 2:39 for 2:45
        Assert.assertEquals(t("2026-12-09T02:39"), commandTimes("pvBattery").get(0));
    }

    @Test
    public void testAwakeInverterStartsAtTheSlot() {
        // only the slot right after the high tariff is cheap
        prices = prices(t -> t.equals(t("2026-12-08T21:00")) ? 0.5 : 5.0);
        soc = 88;
        mode = Mode.Normal;
        ForceCharge fc = forceCharge();
        fc.turnOn(state());

        runUntil(fc, "2026-12-08T21:02");

        Assert.assertEquals(t("2026-12-08T21:00"), commandTimes("pvBattery").get(0));
        Assert.assertTrue(fc.getStatus(state()).charging());
    }

    @Test
    public void testRunningSlotIsInThePlan() {
        ForceCharge fc = forceCharge();
        fc.turnOn(state());
        runUntil(fc, "2026-12-09T02:35");

        ForceCharge.Status status = fc.getStatus(state());

        Assert.assertTrue(status.charging());
        Slot first = status.plan().slots().get(0);
        Assert.assertEquals(t("2026-12-09T02:30"), first.from());
        // 10 of its 15 minutes are left
        Assert.assertEquals(0.8, first.kwh(), 1e-9);
        Assert.assertEquals(100, status.plan().finalSoc(), 1e-9);
    }

    @Test
    public void testPlansWithTheChargeRateAndCommandsThePower() {
        chargeRateW = 4000;
        ForceCharge fc = forceCharge();
        fc.turnOn(state());

        // 35 -> 100 %: 6.5 kWh at 1.0 kWh a slot -> 7 slots instead of 6
        Assert.assertEquals(7, fc.getStatus(state()).plan().slots().size());
        runUntil(fc, "2026-12-09T03:00");
        Assert.assertEquals("pvBattery 30000 -4800 180", client.commands.get(0));
    }

    @Test
    public void testNoPvWithoutExport() {
        exportAllowed = false;
        ForceCharge fc = forceCharge();
        fc.turnOn(state());

        runUntil(fc, "2026-12-09T02:25");

        Assert.assertEquals("pvBattery 0 -4800 180", client.commands.get(0));
    }

    @Test
    public void testOffSendsNothing() {
        ForceCharge fc = forceCharge();

        runUntil(fc, "2026-12-09T07:05");

        Assert.assertEquals(List.of(), client.commands);
    }
}
