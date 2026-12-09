package org.chuma.homecontroller.extensions.external.inverter;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.chuma.homecontroller.extensions.external.inverter.HighTariffReserve.Action;
import org.chuma.homecontroller.extensions.external.inverter.InverterState.BatteryMode;
import org.chuma.homecontroller.extensions.external.inverter.InverterState.Mode;
import org.chuma.homecontroller.extensions.external.inverter.VppBatteryControl.Owner;
import org.chuma.homecontroller.extensions.external.inverter.impl.SolaxInverterModbusClient;
import org.chuma.homecontroller.extensions.external.utils.IntervalScheduler;

/**
 * The high tariff reserve driven minute by minute. The client records the commands instead of writing them,
 * nothing connects to an inverter.
 */
public class HighTariffReserveTest {
    private static final int MINIMAL_SOC = 20;
    private static final String HOLD = "chargeOnly 180";

    private static class RecordingClient extends SolaxInverterModbusClient {
        final List<String> commands = new ArrayList<>();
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
            commands.add("pvBattery " + pvLimitW + " " + batteryW + " " + durationS);
        }

        @Override
        public synchronized void vppChargeOnly(int durationS) {
            commands.add("chargeOnly " + durationS);
        }

        @Override
        public synchronized void vppDisable() {
            commands.add("disable");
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
    private final IntervalScheduler highTariff = new IntervalScheduler(() -> {
    }, () -> {
    });
    private RecordingClient client;
    private VppBatteryControl vpp;
    private HighTariffReserve reserve;
    private int batteryReserve;
    private int soc;
    private int storedMinSoc;
    private Mode mode;
    private int pvPower;
    private double pvVoltage;

    @Before
    public void setUp() {
        client = new RecordingClient();
        vpp = new VppBatteryControl(client, true);
        reserve = reserve(vpp, true);
        highTariff.setIntervals("7:00-11:00;17:00-21:00");
        batteryReserve = 50;
        soc = 70;
        storedMinSoc = MINIMAL_SOC;
        mode = Mode.Normal;
        night();
        at("2026-12-08T12:00");
    }

    private HighTariffReserve reserve(VppBatteryControl control, boolean exportAllowed) {
        return new HighTariffReserve(control, clock, highTariff, () -> MINIMAL_SOC, () -> MINIMAL_SOC + batteryReserve,
                minSoc -> {
                    client.commands.add("minSoc " + minSoc);
                    storedMinSoc = minSoc;
                }, exportAllowed, 4);
    }

    private static LocalDateTime t(String s) {
        return LocalDateTime.parse(s);
    }

    private void at(String time) {
        clock.set(t(time));
    }

    private void night() {
        pvPower = 0;
        pvVoltage = 0;
    }

    private void day() {
        pvPower = 400;
        pvVoltage = 420;
    }

    private InverterState state() {
        int socNow = soc;
        int storedNow = storedMinSoc;
        Mode modeNow = mode;
        int powerNow = pvPower;
        double voltageNow = pvVoltage;
        return (InverterState)Proxy.newProxyInstance(InverterState.class.getClassLoader(),
                new Class<?>[]{InverterState.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getMode" -> modeNow;
                    case "getBatteryMode" -> BatteryMode.SelfUse;
                    case "getBatterySoc" -> socNow;
                    case "getSelfUseMinimalSoc" -> storedNow;
                    case "getPvPower" -> powerNow;
                    case "getPv1Voltage" -> voltageNow;
                    case "getPv2Voltage" -> 0.0;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /**
     * Ticks every minute from the current time up to the given one, which is not ticked.
     */
    private void runUntil(String time) {
        LocalDateTime end = t(time);
        for (LocalDateTime now = LocalDateTime.now(clock); now.isBefore(end); now = now.plusMinutes(1)) {
            clock.set(now);
            reserve.tick(state());
        }
        clock.set(end);
    }

    private void tickAt(String time) {
        at(time);
        reserve.tick(state());
    }

    @Test
    public void testDecideWatchesTheFloor() {
        Duration far = Duration.ofHours(10);
        Assert.assertEquals(Action.NONE, HighTariffReserve.decide(71, 70, false, null, far, 4));
        Assert.assertEquals(Action.HOLD, HighTariffReserve.decide(70, 70, false, null, far, 4));
        Assert.assertEquals(Action.HOLD, HighTariffReserve.decide(30, 70, false, null, far, 4));
    }

    @Test
    public void testDecideKeepsAHoldForTwoPercent() {
        Duration far = Duration.ofHours(10);
        Assert.assertEquals(Action.HOLD, HighTariffReserve.decide(71, 70, true, null, far, 4));
        Assert.assertEquals(Action.NONE, HighTariffReserve.decide(72, 70, true, null, far, 4));
    }

    @Test
    public void testDecideStoresAtNightFarFromTheHighTariff() {
        Duration far = Duration.ofHours(4).plusMinutes(1);
        Assert.assertEquals(Action.HOLD, HighTariffReserve.decide(70, 70, true, Duration.ofMinutes(15), far, 4));
        Assert.assertEquals(Action.STORE, HighTariffReserve.decide(70, 70, true, Duration.ofMinutes(16), far, 4));
        // not held yet: stored without a minute of mode 7
        Assert.assertEquals(Action.STORE, HighTariffReserve.decide(70, 70, false, Duration.ofMinutes(16), far, 4));
        Assert.assertEquals(Action.HOLD, HighTariffReserve.decide(70, 70, true, Duration.ofMinutes(16), Duration.ofHours(4), 4));
        // no high tariff times: the reserve applies all day
        Assert.assertEquals(Action.STORE, HighTariffReserve.decide(70, 70, true, Duration.ofMinutes(16), null, 4));
        Assert.assertEquals(Action.NONE, HighTariffReserve.decide(72, 70, true, Duration.ofHours(3), far, 4));
    }

    @Test
    public void testDarkNeedsNoPowerAndNoVoltage() {
        Assert.assertTrue(HighTariffReserve.isDark(state()));
        pvVoltage = 310;
        // an overcast day: voltage on the string, no power
        Assert.assertFalse(HighTariffReserve.isDark(state()));
        day();
        Assert.assertFalse(HighTariffReserve.isDark(state()));
        night();
        mode = Mode.Idle;
        // a sleeping inverter reports zeros by day as well
        Assert.assertFalse(HighTariffReserve.isDark(state()));
    }

    @Test
    public void testHoldsAtTheFloorUntilTwoPercentAbove() {
        day();
        soc = 71;
        runUntil("2026-12-08T12:03");
        Assert.assertEquals(List.of(), client.commands);

        soc = 70;
        runUntil("2026-12-08T12:05");
        soc = 71;
        tickAt("2026-12-08T12:05");
        Assert.assertEquals(List.of(HOLD, HOLD, HOLD), client.commands);
        Assert.assertEquals(Owner.RESERVE, vpp.getOwner());

        soc = 72;
        tickAt("2026-12-08T12:06");
        Assert.assertEquals(List.of(HOLD, HOLD, HOLD, "disable"), client.commands);
        Assert.assertEquals(Owner.NONE, vpp.getOwner());
    }

    @Test
    public void testNothingInTheHighTariff() {
        day();
        soc = 40;
        at("2026-12-08T08:00");
        runUntil("2026-12-08T08:10");

        Assert.assertEquals(List.of(), client.commands);
    }

    @Test
    public void testHoldEndsWithTheHighTariff() {
        day();
        at("2026-12-08T16:58");
        runUntil("2026-12-08T17:02");

        Assert.assertEquals(List.of(HOLD, HOLD, "disable"), client.commands);
    }

    @Test
    public void testNothingWithoutAReserve() {
        batteryReserve = 0;
        soc = MINIMAL_SOC;
        runUntil("2026-12-08T12:30");

        Assert.assertEquals(List.of(), client.commands);
        Assert.assertFalse(reserve.usesStoredMinSoc(MINIMAL_SOC));
    }

    @Test
    public void testNightStoresTheFloorAndStaysThere() {
        soc = 60;
        // dark for the last 20 minutes of the high tariff
        at("2026-12-08T20:40");
        runUntil("2026-12-08T21:01");
        Assert.assertEquals(List.of("minSoc 70"), client.commands);
        Assert.assertTrue(reserve.usesStoredMinSoc(storedMinSoc));

        // no way back to mode 7, even with PV and a SoC below the floor
        runUntil("2026-12-09T06:00");
        day();
        runUntil("2026-12-09T07:00");
        Assert.assertEquals(List.of("minSoc 70"), client.commands);
    }

    @Test
    public void testStoredPathEndsWithTheHighTariff() {
        soc = 60;
        at("2026-12-08T20:40");
        runUntil("2026-12-08T21:01");
        client.commands.clear();

        // the manager stores the minimal SoC at the start of the high tariff
        tickAt("2026-12-09T07:00");
        storedMinSoc = MINIMAL_SOC;
        Assert.assertFalse(reserve.usesStoredMinSoc(storedMinSoc));

        day();
        tickAt("2026-12-09T11:00");
        Assert.assertEquals(List.of(HOLD), client.commands);
    }

    @Test
    public void testSwitchWritesBeforeItReleases() {
        soc = 60;
        // the inverter has run in the dark since 20:50
        at("2026-12-08T20:50");
        runUntil("2026-12-08T21:07");

        Assert.assertEquals(List.of(HOLD, HOLD, HOLD, HOLD, HOLD, HOLD, "minSoc 70", "disable"), client.commands);
        Assert.assertEquals(Owner.NONE, vpp.getOwner());
    }

    @Test
    public void testNoSwitchWithinFourHoursOfTheHighTariff() {
        soc = 60;
        // exactly four hours before the high tariff; dark for more than 15 minutes from 3:16 on
        at("2026-12-09T03:00");
        runUntil("2026-12-09T07:01");

        Assert.assertEquals(241, client.commands.size());
        Assert.assertEquals(240, client.commands.stream().filter(HOLD::equals).count());
        Assert.assertEquals("disable", client.commands.get(240));
        Assert.assertEquals(MINIMAL_SOC, storedMinSoc);
    }

    @Test
    public void testSwitchJustOverFourHoursBeforeTheHighTariff() {
        soc = 60;
        at("2026-12-09T02:30");
        mode = Mode.Idle;
        runUntil("2026-12-09T02:40");
        // woken by a force charge, which then leaves the battery
        mode = Mode.Normal;
        runUntil("2026-12-09T03:00");

        // 16 minutes awake in the dark at 2:56
        Assert.assertEquals(16, client.commands.stream().filter(HOLD::equals).count());
        Assert.assertEquals(List.of("minSoc 70", "disable"), client.commands.subList(16, client.commands.size()));
    }

    @Test
    public void testDarkDayDoesNotSwitch() {
        pvVoltage = 310;
        runUntil("2026-12-08T12:40");

        Assert.assertEquals(40, client.commands.size());
        Assert.assertTrue(client.commands.stream().allMatch(HOLD::equals));
    }

    @Test
    public void testSleepingInverterIsLeftAlone() {
        mode = Mode.Idle;
        soc = MINIMAL_SOC;
        at("2026-12-08T22:00");
        runUntil("2026-12-08T23:00");

        Assert.assertEquals(List.of(), client.commands);
        Assert.assertNull(vpp.getBatteryRefusal());
    }

    @Test
    public void testHoldIsReleasedWhenTheInverterStops() {
        day();
        tickAt("2026-12-08T12:00");
        mode = Mode.Fault;
        tickAt("2026-12-08T12:01");

        Assert.assertEquals(List.of(HOLD, "disable"), client.commands);
        Assert.assertNull(vpp.getBatteryRefusal());
    }

    @Test
    public void testOtherOwnerKeepsTheBattery() {
        day();
        vpp.hold(Owner.FORCE_DISCHARGE, state(), 30000, 5900);
        client.commands.clear();

        runUntil("2026-12-08T12:05");
        Assert.assertEquals(List.of(), client.commands);
        Assert.assertEquals(Owner.FORCE_DISCHARGE, vpp.getOwner());
        Assert.assertNull(vpp.getBatteryRefusal());

        vpp.release(Owner.FORCE_DISCHARGE);
        tickAt("2026-12-08T12:05");
        Assert.assertEquals(List.of("disable", HOLD), client.commands);
    }

    @Test
    public void testForceChargeTakesTheBatteryWithoutEndingTheHold() {
        soc = 60;
        at("2026-12-09T03:30");
        reserve.tick(state());

        Assert.assertTrue(vpp.hold(Owner.FORCE_CHARGE, state(), 30000, -4800));
        tickAt("2026-12-09T03:31");

        Assert.assertEquals(List.of(HOLD, "pvBattery 30000 -4800 180"), client.commands);
        Assert.assertEquals(Owner.FORCE_CHARGE, vpp.getOwner());
    }

    @Test
    public void testNoExportKeepsTheStoredMinSoc() {
        VppBatteryControl noExport = new VppBatteryControl(client, false);
        reserve = reserve(noExport, false);
        soc = 60;
        runUntil("2026-12-08T12:30");
        at("2026-12-08T21:00");
        runUntil("2026-12-08T23:00");

        // no VPP mode and no write by the reserve: the manager stores the floor at the tariff edge
        Assert.assertEquals(List.of(), client.commands);
        Assert.assertNull(noExport.getBatteryRefusal());
        Assert.assertTrue(reserve.usesStoredMinSoc(MINIMAL_SOC));
        Assert.assertEquals(70, InverterManager.getTariffMinSoc(reserve.usesStoredMinSoc(MINIMAL_SOC), MINIMAL_SOC, 50));
    }

    @Test
    public void testNoVppFirmwareKeepsTheStoredMinSoc() {
        client.vppSupported = false;
        soc = 60;
        runUntil("2026-12-08T12:30");

        Assert.assertEquals(List.of(), client.commands);
        Assert.assertNull(vpp.getBatteryRefusal());
        Assert.assertTrue(reserve.usesStoredMinSoc(MINIMAL_SOC));
    }

    @Test
    public void testMinSocAtTheTariffEdge() {
        // VPP mode 7 keeps the reserve: the stored value stays at the minimal SoC in both tariffs
        Assert.assertFalse(reserve.usesStoredMinSoc(MINIMAL_SOC));
        Assert.assertEquals(MINIMAL_SOC, InverterManager.getTariffMinSoc(false, MINIMAL_SOC, 50));
        Assert.assertEquals(70, InverterManager.getTariffMinSoc(true, MINIMAL_SOC, 50));
    }

    @Test
    public void testStoredFloorIsKeptAfterARestart() {
        storedMinSoc = 70;
        soc = 60;
        at("2026-12-08T22:00");

        // what the manager asks at its start
        Assert.assertTrue(reserve.usesStoredMinSoc(storedMinSoc));
        runUntil("2026-12-08T23:00");
        Assert.assertEquals(List.of(), client.commands);
    }

    @Test
    public void testChangedReserveStaysOnTheStoredPath() {
        storedMinSoc = 70;
        at("2026-12-08T22:00");
        Assert.assertTrue(reserve.usesStoredMinSoc(storedMinSoc));

        // the manager stores the new floor; mode 7 does not come back before the high tariff
        batteryReserve = 60;
        soc = 75;
        Assert.assertTrue(reserve.usesStoredMinSoc(storedMinSoc));
        runUntil("2026-12-08T22:10");
        Assert.assertEquals(List.of(), client.commands);
    }
}
