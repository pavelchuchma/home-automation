package org.chuma.homecontroller.extensions.external.inverter;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.controller.persistence.StateMap;
import org.chuma.homecontroller.extensions.external.inverter.ElectricitySpotPriceMonitor.IntervalPrice;
import org.chuma.homecontroller.extensions.external.inverter.ForceChargePlanner.Plan;
import org.chuma.homecontroller.extensions.external.inverter.ForceChargePlanner.Slot;
import org.chuma.homecontroller.extensions.external.utils.IntervalScheduler;

/**
 * One-shot charge of the battery from the grid up to the high tariff reserve, in the cheapest slots before the
 * next high tariff. The only state is the deadline in the {@link StateMap}; the switch turns itself off there.
 * The battery is charged through VPP mode 8 only. See doc/inverter.md, "Force charge".
 */
public class ForceCharge {
    static final String KEY_UNTIL = "inverter.forceCharge.until";
    /**
     * A command wakes a sleeping inverter and it charges about 330 s later, so a slot is decided this long
     * before it starts.
     */
    static final int WAKE_LEAD_MINUTES = 6;
    /**
     * Missing SoC in % below which no new block starts: a drift of the SoC is not worth a wake-up.
     */
    static final int TOP_UP_TOLERANCE = 3;

    private static final Logger log = LoggerFactory.getLogger(ForceCharge.class.getName());

    /**
     * @param unavailable why the feature cannot be used on this inverter; null when it can
     * @param until the stored deadline; null while the switch is off
     * @param deadline end of the window: the stored one while on, the one switching on would store while off;
     * null when the switch cannot be turned on
     * @param endOfPrices the deadline is the end of the published prices, not the start of the high tariff
     * @param blocked why the switch cannot be turned on now; null when it can or is on
     * @param charging a slot is decided to charge and has not ended
     * @param plan the slots that charge from now on; null without a deadline
     */
    public record Status(String unavailable, LocalDateTime until, int targetSoc, int soc, LocalDateTime deadline,
                         boolean endOfPrices, String blocked, boolean charging, Plan plan) {
        public boolean isOn() {
            return until != null;
        }

        /**
         * Whether the battery is close enough to the target that no charge starts.
         */
        public boolean isNothingToCharge() {
            return !charging && targetSoc - soc < TOP_UP_TOLERANCE;
        }
    }

    private record Window(LocalDateTime deadline, boolean endOfPrices, String blocked) {
    }

    private final VppBatteryControl vpp;
    private final StateMap stateMap;
    private final Clock clock;
    private final Supplier<IntervalPrice[]> prices;
    private final IntervalScheduler highTariff;
    private final IntSupplier targetSoc;
    private final int capacityWh;
    private final int chargePowerW;
    private final int chargeRateW;
    private final boolean exportAllowed;
    /**
     * End of the slot decided to charge, in memory only: after a restart the slot in progress is not charged
     * and the next decision moves its energy to another slot.
     */
    private LocalDateTime chargeUntil;

    /**
     * @param prices supplies the known 15-minute prices, null when they are not available
     * @param targetSoc the minimal SoC plus the high tariff reserve
     * @param chargePowerW battery power the charge command asks for
     * @param chargeRateW charge power the plan counts with, as the SoC rises; below chargePowerW by the losses
     */
    ForceCharge(VppBatteryControl vpp, StateMap stateMap, Clock clock, Supplier<IntervalPrice[]> prices,
                IntervalScheduler highTariff, IntSupplier targetSoc, int capacityWh, int chargePowerW,
                int chargeRateW, boolean exportAllowed) {
        this.vpp = vpp;
        this.stateMap = stateMap;
        this.clock = clock;
        this.prices = prices;
        this.highTariff = highTariff;
        this.targetSoc = targetSoc;
        this.capacityWh = capacityWh;
        this.chargePowerW = chargePowerW;
        this.chargeRateW = chargeRateW;
        this.exportAllowed = exportAllowed;
    }

    public synchronized boolean isOn() {
        return until() != null;
    }

    /**
     * Whether a slot is decided to charge and has not ended.
     */
    public synchronized boolean isCharging() {
        return isCharging(now());
    }

    public synchronized Status getStatus(InverterState state) {
        String unavailable = getUnavailable(state);
        LocalDateTime now = now();
        LocalDateTime until = until();
        int target = targetSoc.getAsInt();
        int soc = state != null ? state.getBatterySoc() : 0;
        if (unavailable != null || state == null) {
            return new Status(unavailable, until, target, soc, until, false, null, false, null);
        }
        IntervalPrice[] p = prices.get();
        Window window = until != null ? new Window(until, false, null) : window(now, p);
        if (window.blocked() != null) {
            return new Status(null, null, target, soc, null, false, window.blocked(), false, null);
        }
        boolean endOfPrices = until != null ? isEndOfPrices(now, until) : window.endOfPrices();
        return new Status(null, until, target, soc, window.deadline(), endOfPrices, null, isCharging(now),
                plan(now, window.deadline(), soc, target, p));
    }

    /**
     * Stores the deadline: the start of the next high tariff, or the end of the published prices when that
     * comes first. Nothing changes while the switch is on.
     *
     * @throws IllegalStateException with the reason for the user when it cannot be turned on
     */
    public synchronized void turnOn(InverterState state) {
        if (until() != null) {
            return;
        }
        String unavailable = getUnavailable(state);
        if (unavailable != null) {
            throw new IllegalStateException("Force charge is not available: " + unavailable);
        }
        LocalDateTime now = now();
        Window window = window(now, prices.get());
        if (window.blocked() != null) {
            throw new IllegalStateException(window.blocked());
        }
        stateMap.setValue(KEY_UNTIL, window.deadline().toString());
        chargeUntil = null;
        log.info("Force charge: on until {}{}, target {} %, SoC {} %", window.deadline(),
                window.endOfPrices() ? " (end of prices)" : "", targetSoc.getAsInt(), state.getBatterySoc());
    }

    /**
     * @return whether a running charge was ended
     */
    public synchronized boolean turnOff() {
        if (until() != null) {
            log.info("Force charge: off");
        }
        stateMap.removeValue(KEY_UNTIL);
        chargeUntil = null;
        return vpp.release(VppBatteryControl.Owner.FORCE_CHARGE);
    }

    /**
     * Runs every minute. {@link #WAKE_LEAD_MINUTES} before every slot boundary it plans again from the real SoC
     * and decides whether the next slot charges; a decided slot charges until it ends or the target is reached.
     * At the deadline the switch is turned off.
     *
     * @return whether a running charge was ended
     */
    synchronized boolean tick(InverterState state) {
        LocalDateTime now = now();
        LocalDateTime until = until();
        if (until == null) {
            chargeUntil = null;
            return vpp.release(VppBatteryControl.Owner.FORCE_CHARGE);
        }
        if (!now.isBefore(until)) {
            stateMap.removeValue(KEY_UNTIL);
            chargeUntil = null;
            log.info("Force charge: deadline {} reached, switched off", until);
            return vpp.release(VppBatteryControl.Owner.FORCE_CHARGE);
        }
        if (state == null) {
            return false;
        }
        int soc = state.getBatterySoc();
        int target = targetSoc.getAsInt();
        if (soc >= target) {
            if (isCharging(now)) {
                log.info("Force charge: SoC {} % reached the target {} %", soc, target);
            }
            chargeUntil = null;
            return vpp.release(VppBatteryControl.Owner.FORCE_CHARGE);
        }

        LocalDateTime slot = now.truncatedTo(ChronoUnit.MINUTES).plusMinutes(WAKE_LEAD_MINUTES);
        if (slot.getMinute() % ForceChargePlanner.SLOT_MINUTES == 0 && (chargeUntil == null || !chargeUntil.isAfter(slot))) {
            Plan plan = plan(now, until, soc, target, prices.get());
            if (plan.slots().stream().anyMatch(s -> s.from().equals(slot))) {
                log.info("Force charge: charging {}–{}, SoC {} %, target {} %, plan {}", slot.toLocalTime(),
                        slot.plusMinutes(ForceChargePlanner.SLOT_MINUTES).toLocalTime(), soc, target, format(plan));
                chargeUntil = slot.plusMinutes(ForceChargePlanner.SLOT_MINUTES);
            }
        }

        if (isCharging(now)) {
            LocalDateTime slotStart = chargeUntil.minusMinutes(ForceChargePlanner.SLOT_MINUTES);
            boolean holding = vpp.getOwner() == VppBatteryControl.Owner.FORCE_CHARGE;
            if (now.isBefore(slotStart) && !holding && state.getMode().isRunning()) {
                // an awake inverter needs no wake lead, it would charge before the slot
                return false;
            }
            vpp.hold(VppBatteryControl.Owner.FORCE_CHARGE, state, exportAllowed ? VppBatteryControl.PV_UNLIMITED_W : 0,
                    -chargePowerW);
            return false;
        }
        chargeUntil = null;
        return vpp.release(VppBatteryControl.Owner.FORCE_CHARGE);
    }

    /**
     * Why the feature cannot be used; null when it can.
     */
    String getUnavailable(InverterState state) {
        if (capacityWh <= 0 || chargePowerW <= 0 || chargeRateW <= 0) {
            return "the battery capacity or the charge power is not configured";
        }
        if (!vpp.isVppSupported()) {
            return "the inverter firmware has no VPP";
        }
        if (state == null) {
            return "no data from the inverter";
        }
        if (!state.isVppExitIdleEnabled()) {
            return "VPPExitIdleEn is disabled on the inverter";
        }
        return null;
    }

    /**
     * The slots that charge from now to the deadline: the slot decided to charge, then the plan from the next
     * slot that can still be decided. A new block needs at least {@link #TOP_UP_TOLERANCE} % missing.
     */
    private Plan plan(LocalDateTime now, LocalDateTime deadline, int soc, int target, IntervalPrice[] p) {
        LocalDateTime firstStart = now.truncatedTo(ChronoUnit.MINUTES).plusMinutes(WAKE_LEAD_MINUTES);
        double slotKwh = chargeRateW / 1000.0 * ForceChargePlanner.SLOT_MINUTES / 60;
        List<Slot> running = new ArrayList<>();
        double expectedSoc = soc;
        if (isCharging(now)) {
            LocalDateTime from = chargeUntil.minusMinutes(ForceChargePlanner.SLOT_MINUTES);
            // whole minutes, so the status does not change with every poll
            LocalDateTime minute = now.truncatedTo(ChronoUnit.MINUTES);
            LocalDateTime chargingFrom = minute.isAfter(from) ? minute : from;
            double kwh = Math.min(slotKwh * Duration.between(chargingFrom, chargeUntil).toSeconds()
                    / (ForceChargePlanner.SLOT_MINUTES * 60.0), Math.max(0, (target - soc) / 100.0 * capacityWh / 1000));
            Double price = ForceChargePlanner.priceAt(p, from);
            running.add(new Slot(from, price != null ? price : 0, kwh));
            expectedSoc += kwh * 1000 / capacityWh * 100;
            if (firstStart.isBefore(chargeUntil)) {
                firstStart = chargeUntil;
            }
        } else if (target - soc < TOP_UP_TOLERANCE) {
            return new Plan(List.of(), 0, 0, soc);
        }
        Plan rest = ForceChargePlanner.plan(p, firstStart, deadline, expectedSoc, target, highTariff::overlaps,
                capacityWh, chargeRateW);
        if (running.isEmpty()) {
            return rest;
        }
        running.addAll(rest.slots());
        double kwh = running.stream().mapToDouble(Slot::kwh).sum();
        double cost = running.stream().mapToDouble(s -> s.kwh() * s.price()).sum();
        return new Plan(running, kwh, cost, soc + kwh * 1000 / capacityWh * 100);
    }

    private Window window(LocalDateTime now, IntervalPrice[] p) {
        LocalDateTime highTariffStart = highTariff.nextIntervalStart(now);
        if (highTariffStart == null) {
            return new Window(null, false, "No high tariff times, so there is no deadline");
        }
        LocalDateTime pricesEnd = ForceChargePlanner.pricesEnd(p, now);
        if (pricesEnd == null) {
            return new Window(null, false, "No electricity prices for now");
        }
        return pricesEnd.isBefore(highTariffStart)
                ? new Window(pricesEnd, true, null) : new Window(highTariffStart, false, null);
    }

    /**
     * Whether the stored deadline is not a start of the high tariff, i.e. it was the end of the prices.
     */
    private boolean isEndOfPrices(LocalDateTime now, LocalDateTime until) {
        LocalDateTime highTariffStart = highTariff.nextIntervalStart(now);
        return highTariffStart == null || !highTariffStart.equals(until);
    }

    private boolean isCharging(LocalDateTime now) {
        return chargeUntil != null && now.isBefore(chargeUntil);
    }

    private static String format(Plan plan) {
        return plan.slots().stream().map(s -> s.from().toLocalTime().toString()).collect(Collectors.joining(" "));
    }

    private LocalDateTime until() {
        String s = stateMap.getString(KEY_UNTIL);
        return s != null ? LocalDateTime.parse(s) : null;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }
}
