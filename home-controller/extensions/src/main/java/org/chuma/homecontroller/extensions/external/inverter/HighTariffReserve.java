package org.chuma.homecontroller.extensions.external.inverter;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.extensions.external.inverter.VppBatteryControl.Owner;
import org.chuma.homecontroller.extensions.external.utils.IntervalScheduler;

/**
 * Keeps the battery at the floor (minimal SoC plus the high tariff reserve) outside the high tariff. The
 * battery is held with VPP mode 7, which bans its discharge and writes nothing to the EEPROM. Where the
 * inverter would stay awake for hours without PV, the floor is written to the stored min SoC instead and the
 * inverter sleeps; that lasts until the next high tariff. See doc/inverter.md, "High tariff reserve".
 * <p>
 * Not thread safe: the manager calls it under the lock of its min SoC writes.
 */
class HighTariffReserve {
    enum Action {
        NONE,
        /** Hold the battery with VPP mode 7. */
        HOLD,
        /** Write the floor to the stored min SoC and let the inverter sleep. */
        STORE
    }

    /**
     * A hold lasts until the SoC is this much above the floor, so it does not start and end with every
     * percent.
     */
    static final int HYSTERESIS = 2;
    /**
     * Without PV for longer than this the night has come.
     */
    static final Duration DARK_TIME = Duration.ofMinutes(15);

    private static final Logger log = LoggerFactory.getLogger(HighTariffReserve.class.getName());
    private final VppBatteryControl vpp;
    private final Clock clock;
    private final IntervalScheduler highTariff;
    private final IntSupplier minimalSoc;
    private final IntSupplier floor;
    private final IntConsumer storeMinSoc;
    private final boolean exportAllowed;
    private final int fallbackHours;
    /**
     * Since when a running inverter reports no PV; null while it reports some or does not run.
     */
    private LocalDateTime darkSince;
    /**
     * The floor is in the stored min SoC, until the next high tariff.
     */
    private boolean stored;

    /**
     * @param floor the minimal SoC plus the reserve
     * @param storeMinSoc writes the stored min SoC
     * @param fallbackHours the floor is stored only when the next high tariff starts in more than this
     */
    HighTariffReserve(VppBatteryControl vpp, Clock clock, IntervalScheduler highTariff, IntSupplier minimalSoc,
                      IntSupplier floor, IntConsumer storeMinSoc, boolean exportAllowed, int fallbackHours) {
        this.vpp = vpp;
        this.clock = clock;
        this.highTariff = highTariff;
        this.minimalSoc = minimalSoc;
        this.floor = floor;
        this.storeMinSoc = storeMinSoc;
        this.exportAllowed = exportAllowed;
        this.fallbackHours = fallbackHours;
    }

    /**
     * Whether the stored min SoC keeps the floor outside the high tariff: always where VPP mode 7 cannot be
     * used, otherwise after the switch for the night. Asked when the min SoC for the low tariff is stored. A
     * stored value at the floor means the stored path then, so it survives a restart with nothing persisted.
     *
     * @param storedMinSoc the min SoC the inverter holds now
     */
    boolean usesStoredMinSoc(int storedMinSoc) {
        if (!usesVpp()) {
            return true;
        }
        int floorSoc = floor.getAsInt();
        if (!stored && floorSoc > minimalSoc.getAsInt() && storedMinSoc == floorSoc) {
            log.info("High tariff reserve: the stored min SoC {} % is the floor, kept until the next high tariff",
                    storedMinSoc);
            stored = true;
        }
        return stored;
    }

    /**
     * Runs every minute, after the other owners of the battery.
     */
    void tick(InverterState state) {
        if (state == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Duration dark = trackDarkness(state, now);
        int floorSoc = floor.getAsInt();
        if (!usesVpp() || floorSoc <= minimalSoc.getAsInt()) {
            stored = false;
            release("there is no reserve to keep");
            return;
        }
        if (highTariff.contains(now)) {
            stored = false;
            release("the high tariff started");
            return;
        }
        if (stored) {
            release("the stored min SoC keeps the floor");
            return;
        }
        Owner owner = vpp.getOwner();
        if (owner != Owner.NONE && owner != Owner.RESERVE) {
            return;
        }
        boolean holding = owner == Owner.RESERVE;
        int soc = state.getBatterySoc();
        LocalDateTime highTariffStart = highTariff.nextIntervalStart(now);
        Duration toHighTariff = highTariffStart != null ? Duration.between(now, highTariffStart) : null;
        switch (decide(soc, floorSoc, holding, dark, toHighTariff, fallbackHours)) {
            case NONE -> release("SoC " + soc + " % is above the floor " + floorSoc + " %");
            case STORE -> {
                log.info("High tariff reserve: no PV for {} min and {}, storing min SoC {} % (SoC {} %)",
                        dark.toMinutes(), highTariffStart != null ? "the high tariff starts at " + highTariffStart
                                : "there is no high tariff", floorSoc, soc);
                // written first, so the battery is not discharged between the two
                storeMinSoc.accept(floorSoc);
                stored = true;
                vpp.release(Owner.RESERVE);
            }
            case HOLD -> {
                if (!state.getMode().isRunning()) {
                    // a sleeping inverter does not discharge the battery
                    release("the inverter is " + state.getMode());
                } else if (vpp.holdChargeOnly(Owner.RESERVE, state) && !holding) {
                    log.info("High tariff reserve: holding the battery, SoC {} %, floor {} %", soc, floorSoc);
                }
            }
        }
    }

    /**
     * What the reserve does outside the high tariff.
     *
     * @param holding the reserve holds the battery with VPP mode 7
     * @param dark for how long a running inverter has reported no PV; null when it reports some
     * @param toHighTariff time to the next start of the high tariff; null without high tariff times
     */
    static Action decide(int soc, int floor, boolean holding, Duration dark, Duration toHighTariff, int fallbackHours) {
        if (soc >= floor + (holding ? HYSTERESIS : 1)) {
            return Action.NONE;
        }
        boolean night = dark != null && dark.compareTo(DARK_TIME) > 0;
        boolean longWait = toHighTariff == null || toHighTariff.compareTo(Duration.ofHours(fallbackHours)) > 0;
        return night && longWait ? Action.STORE : Action.HOLD;
    }

    /**
     * No PV means no power and no voltage on the strings: a dark day has voltage without power. A sleeping
     * inverter reports zeros whatever the light, so only a running one counts.
     */
    static boolean isDark(InverterState state) {
        return state.getMode().isRunning() && state.getPvPower() <= 0 && state.getPv1Voltage() <= 0
                && state.getPv2Voltage() <= 0;
    }

    private Duration trackDarkness(InverterState state, LocalDateTime now) {
        if (!isDark(state)) {
            darkSince = null;
            return null;
        }
        if (darkSince == null) {
            darkSince = now;
        }
        return Duration.between(darkSince, now);
    }

    private boolean usesVpp() {
        return exportAllowed && vpp.isVppSupported();
    }

    private void release(String reason) {
        if (vpp.release(Owner.RESERVE)) {
            log.info("High tariff reserve: ended, {}", reason);
        }
    }
}
