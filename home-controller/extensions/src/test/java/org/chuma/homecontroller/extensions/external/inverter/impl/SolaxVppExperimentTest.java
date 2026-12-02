package org.chuma.homecontroller.extensions.external.inverter.impl;

import java.time.Duration;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.base.utils.Utils;
import org.chuma.homecontroller.extensions.external.inverter.InverterState;
import org.chuma.homecontroller.extensions.external.utils.ModbusClient;

/**
 * One-off experiment on the real inverter for doc/todo/006-inverter-control-via-vpp.md. Every method except
 * {@link #testStep1Snapshot()} WRITES to the inverter. Run the methods one at a time and in order, never the
 * whole class:
 * <pre>
 * ./gradlew :extensions:test --rerun -i --tests "*SolaxVppExperimentTest.testStep1Snapshot"
 * </pre>
 * Battery power is logged as the inverter reports it (positive charges); VPP targets have the opposite sign
 * (positive discharges). Feed-in is positive for export.
 */
public class SolaxVppExperimentTest extends AbstractSolaxInverterTestBase {
    private static final Logger log = LoggerFactory.getLogger(SolaxVppExperimentTest.class.getName());

    /**
     * Set to true once step 2 has shown that the firmware runs the VPP blocks. Until a run proves it by itself,
     * mode 0 is not sent: where the firmware does not know the VPP block, a single 0 at 0x00A0 would be a valid
     * stored MeterFunction = 0.
     */
    private static final boolean VPP_PROVEN_BY_OWNER = true;
    /**
     * PV target meaning "PV not limited"; must be at or above the PV peak power of the installation.
     */
    private static final int PV_NO_LIMIT_W = 10_000;
    private static final int PV_ABOVE_PEAK_W = 30_000;
    private static final int BATTERY_W = 2000;
    /**
     * SelfUse_Discharge_MinSoC left behind by step 6.
     */
    private static final int MIN_SOC_AFTER_STEP6 = 100;
    private static final int EXPORT_TEST_BATTERY_W = 4000;
    private static final int EXPORT_TEST_LIMIT_W = 1000;
    /**
     * Feed-in needed with the stored limit untouched, so that the lowered limit shows clearly.
     */
    private static final int EXPORT_TEST_MIN_REFERENCE_W = 2000;
    private static final int EXPORT_TEST_TOLERANCE_W = 300;
    private static final int EXPORT_TEST_MIN_SOC = 30;
    /**
     * The application rewrites the export limit at every quarter of an hour; the test needs this long without it.
     */
    private static final int EXPORT_TEST_QUIET_S = 360;

    private static final int SELF_CONSUMPTION_BASELINE_S = 180;
    private static final int SELF_CONSUMPTION_SETTLE_S = 60;
    private static final int SELF_CONSUMPTION_HOLD_MINUTES = 15;
    /**
     * Duration sent with every re-issue, as {@code VppBatteryControl.DURATION_S}.
     */
    private static final int SELF_CONSUMPTION_DURATION_S = 180;
    private static final int SELF_CONSUMPTION_MAX_PV_W = 50;
    private static final int SELF_CONSUMPTION_MIN_SOC_MARGIN = 2;
    /**
     * Edges of inverter.manager.high.tariff.times on the Pi, where the application writes SelfUse_Discharge_MinSoC
     * (measured in doc/todo/009-eeprom-write-guard.md).
     */
    private static final LocalTime[] TARIFF_EDGES = {LocalTime.of(7, 0), LocalTime.of(11, 0), LocalTime.of(17, 0),
            LocalTime.of(21, 0)};

    private static final int WAKE_FLAG_ONLY_S = 30;
    private static final int WAKE_MAX_S = 600;
    private static final int WAKE_REISSUE_S = 60;
    private static final int WAKE_DURATION_S = 180;
    private static final int WAKE_HOLD_S = 60;
    private static final int VPP_EXIT_IDLE_READ = 0x00B4;
    private static final int VPP_EXIT_IDLE_WRITE = 0x00F4;

    private static final int VPP_BLOCK_ADDRESS = 0x00A0;
    private static final int NEXT_MOTION_EXIT = 0x00A0;
    private static final int VPP_STATUS_START = 0x0100;
    private static final int[] VPP_STATUS_ENDS = {0x0121, 0x0101};
    private static final int METER_SETTINGS_START = 0x0108;
    private static final int METER_SETTINGS_END = 0x010D;

    private SolaxInverterModbusClient inverter;
    private long startTime;
    // last readable register of the VPP status block: -1 not tried yet, 0 unreadable
    private int vppStatusEnd = -1;
    private int[] meterSettingsBefore;

    private boolean vppProven = VPP_PROVEN_BY_OWNER;
    private boolean modeStarted;
    private boolean firmwareTookBlockAsSettings;
    private int commandedMode;
    // battery power expected in the samples (positive charges), null when the mode sets no battery target
    private Integer expectedBatteryW;
    private int baselineBatteryW;
    private int samplesNearTarget;
    private int lastVppMode = -1;

    @Override
    protected void setUp() throws Exception {
        inverter = new SolaxInverterModbusClient(localIp);
        startTime = System.currentTimeMillis();
    }

    /**
     * Step 1: read only.
     */
    public void testStep1Snapshot() {
        snapshot();
        observe(30, 5);
    }

    /**
     * Read only: waits up to 9 minutes until the inverter runs in the Normal mode.
     */
    public void testWaitForNormal() {
        for (int i = 0; i < 54; i++) {
            Sample sample = observe(10, 10);
            if (sample != null && sample.runMode.equals(InverterState.Mode.Normal.name())) {
                return;
            }
        }
        fail("The inverter did not reach the Normal mode");
    }

    /**
     * Steps 2 and 3: charge 2 kW for 120 s, then send nothing. Is the block accepted, does the battery charge,
     * does 0x0100 show 8, and does the mode end by itself after the duration? Run it in the Normal run mode:
     * from Idle the inverter needs about 330 s to start charging, longer than this command lasts.
     */
    public void testStep2ChargeAndStep3Expire() {
        run(() -> {
            startPvBattery(PV_NO_LIMIT_W, -BATTERY_W, 120);
            observe(240, 5);
        });
    }

    /**
     * Step 4: the same command re-issued every 60 s. Does the duration restart (the mode then ends 120 s after
     * the last command), and does the battery power dip at a re-issue?
     */
    public void testStep4Reissue() {
        run(() -> {
            startPvBattery(PV_NO_LIMIT_W, -BATTERY_W, 120);
            for (int i = 0; i < 3; i++) {
                observe(60, 2);
                startPvBattery(PV_NO_LIMIT_W, -BATTERY_W, 120);
            }
            observe(180, 5);
        });
    }

    /**
     * Step 5: mode 0 while a mode runs. Does the inverter return to the stored work mode at once?
     */
    public void testStep5DisableWhileRunning() {
        run(() -> {
            startPvBattery(PV_NO_LIMIT_W, -BATTERY_W, 600);
            observe(40, 2);
            if (!vppProven) {
                log.warn("VPP mode not proven to run, mode 0 is not sent");
                return;
            }
            log.info("{} WRITE mode 0", elapsed());
            inverter.vppDisable();
            observe(60, 2);
        });
    }

    /**
     * Step 6: discharge 2 kW. Does the discharge stop at SelfUse_Discharge_MinSoC? To keep the run short it
     * WRITES that stored setting: SoC - 1 % before the run and {@link #MIN_SOC_AFTER_STEP6} after it. The run
     * ends itself 2 % below the min SoC. By day the log also shows whether PV stays unlimited.
     */
    public void testStep6DischargeToMinSoc() {
        int minSoc = inverter.getState().getBatterySoc() - 1;
        log.info("WRITE SelfUse_Discharge_MinSoC = {} %", minSoc);
        inverter.setSelfUseMinimalSoc(minSoc);
        try {
            run(() -> {
                startPvBattery(PV_NO_LIMIT_W, BATTERY_W, 900);
                int chunksWithoutDischarge = 0;
                for (int i = 0; i < 32 && chunksWithoutDischarge < 3; i++) {
                    Sample sample = observe(30, 5);
                    if (sample == null) {
                        continue;
                    }
                    if (sample.soc < minSoc - 2) {
                        log.warn("SoC {} % is below min SoC - 2 %, the discharge did not stop by itself", sample.soc);
                        return;
                    }
                    chunksWithoutDischarge = sample.batteryW > -BATTERY_W / 2 ? chunksWithoutDischarge + 1 : 0;
                }
            });
        } finally {
            log.info("WRITE SelfUse_Discharge_MinSoC = {} %", MIN_SOC_AFTER_STEP6);
            inverter.setSelfUseMinimalSoc(MIN_SOC_AFTER_STEP6);
        }
    }

    /**
     * Step 6, export limit: does ExportControl_User_Limit cap the export of a VPP discharge? Discharges
     * {@link #EXPORT_TEST_BATTERY_W} with the stored limit untouched, then WRITES the limit down to
     * {@link #EXPORT_TEST_LIMIT_W} and compares the feed-in. The stored limit is written twice (lowered and
     * restored). Run it without PV.
     */
    public void testStep6ExportLimit() {
        InverterState before = inverter.getState();
        int storedLimitW = before.getExportControlUserLimit();
        if (before.getMode() != InverterState.Mode.Normal) {
            fail("Run mode is " + before.getMode() + ", not Normal");
        }
        if (storedLimitW < EXPORT_TEST_BATTERY_W) {
            fail("Stored export limit " + storedLimitW + " W is below the discharge power, the reference phase"
                    + " would be capped already");
        }
        if (before.getBatterySoc() < EXPORT_TEST_MIN_SOC) {
            fail("SoC " + before.getBatterySoc() + " % is below " + EXPORT_TEST_MIN_SOC + " %");
        }
        LocalTime now = LocalTime.now();
        int intoQuarterS = (now.getMinute() % 15) * 60 + now.getSecond();
        if (intoQuarterS < 30 || intoQuarterS > 900 - EXPORT_TEST_QUIET_S) {
            fail("The application rewrites the export limit at every quarter of an hour; start the test 30 s to "
                    + (900 - EXPORT_TEST_QUIET_S) / 60 + " min after one");
        }

        boolean[] limitLowered = {false};
        try {
            run(() -> {
                startPvBattery(PV_NO_LIMIT_W, EXPORT_TEST_BATTERY_W, 300);
                observe(30, 2);
                Mean reference = observeMean(60, 2);
                log.info("{} reference with the limit {} W: {}", elapsed(), storedLimitW, reference);
                if (reference.feedInW < EXPORT_TEST_MIN_REFERENCE_W) {
                    log.warn("RESULT: none. The feed-in is below {} W (house load too high), the limit is not written",
                            EXPORT_TEST_MIN_REFERENCE_W);
                    return;
                }

                log.info("{} WRITE ExportControl_User_Limit = {} W", elapsed(), EXPORT_TEST_LIMIT_W);
                limitLowered[0] = true;
                inverter.setExportControlUserLimit(EXPORT_TEST_LIMIT_W);
                observe(60, 2);
                Mean limited = observeMean(60, 2);
                log.info("{} with the limit {} W: {}", elapsed(), EXPORT_TEST_LIMIT_W, limited);

                int limitNowW = inverter.getState().getExportControlUserLimit();
                if (limitNowW != EXPORT_TEST_LIMIT_W) {
                    log.warn("RESULT: invalid. The export limit reads {} W, not the {} W written",
                            limitNowW, EXPORT_TEST_LIMIT_W);
                } else if (limited.feedInW <= EXPORT_TEST_LIMIT_W + EXPORT_TEST_TOLERANCE_W) {
                    log.info("RESULT: the export limit CAPS a VPP discharge, feed-in {} W -> {} W",
                            reference.feedInW, limited.feedInW);
                } else if (limited.feedInW >= reference.feedInW - EXPORT_TEST_TOLERANCE_W) {
                    log.info("RESULT: the export limit does NOT cap a VPP discharge, feed-in {} W -> {} W",
                            reference.feedInW, limited.feedInW);
                } else {
                    log.warn("RESULT: unclear, feed-in {} W -> {} W; compare the battery power and the samples",
                            reference.feedInW, limited.feedInW);
                }
            });
        } finally {
            if (limitLowered[0]) {
                restoreExportLimit(storedLimitW);
            }
        }
    }

    /**
     * Step 6, second part: is a PV target far above the PV peak accepted?
     */
    public void testStep6PvTargetAbovePeak() {
        run(() -> {
            startPvBattery(PV_ABOVE_PEAK_W, -BATTERY_W, 60);
            observe(120, 5);
        });
    }

    /**
     * Step 7, by day: PV off and the battery charged from the grid for 300 s. How long does PV take to go down,
     * and to come back after the mode ends? Run it at SoC 100 % as well.
     */
    public void testStep7PvOffGridCharge() {
        run(() -> {
            startPvBattery(0, -BATTERY_W, 300);
            observe(600, 5);
        });
    }

    /**
     * Step 8, optional: mode 4 (push power) through 0x00A0, discharge 2 kW for 120 s.
     */
    public void testStep8PushPower() {
        run(() -> {
            start("mode 4 push power", 4, -BATTERY_W,
                    new int[]{4, BATTERY_W & 0xFFFF, BATTERY_W >>> 16, 120, NEXT_MOTION_EXIT});
            observe(180, 5);
        });
    }

    /**
     * Step 9, for todo 005: mode 7 (self-consume, charge only) for 60 s with the offsets from SolaX's tables.
     * The two layouts use different durations, and neither the 120 s of the other steps: a block shorter than
     * the previous one may leave the earlier values in the registers behind it.
     */
    public void testStep9ChargeOnlyTableLayout() {
        run(() -> {
            start("mode 7, duration at 0xA1", 7, null, new int[]{7, 60, NEXT_MOTION_EXIT});
            observe(180, 5);
        });
    }

    /**
     * Step 9: mode 7 for 90 s with the offsets from SolaX's examples.
     */
    public void testStep9ChargeOnlyExampleLayout() {
        run(() -> {
            start("mode 7, duration at 0xA3", 7, null, new int[]{7, 0, 0, 90, NEXT_MOTION_EXIT});
            observe(210, 5);
        });
    }

    /**
     * Step 9, for todo 005: charge 2 kW for 600 s while the inverter is Idle. Does the command wake it
     * (VPPExitIdleEn), and how long does it take to start charging?
     */
    public void testStep9ChargeFromIdle() {
        run(() -> {
            startPvBattery(PV_NO_LIMIT_W, -BATTERY_W, 600);
            observe(900, 5);
        });
    }

    /**
     * Step 9, for todo 005: does a VPP charge command wake an Idle inverter with VPPExitIdleEn enabled? WRITES
     * VPPExitIdleEn = 1 (0x00F4, stored in EEPROM), then sends mode 8 charging {@link #BATTERY_W} W, re-issued
     * every minute with a short duration as the application would, for up to {@link #WAKE_MAX_S} s. Once the
     * battery charges, it is held for {@link #WAKE_HOLD_S} s and ended with mode 0. The flag stays enabled when
     * the inverter woke and is written back when it did not.
     */
    public void testStep9WakeFromIdleWithExitIdleEn() {
        InverterState before = inverter.getState();
        int pvW = before.getPv1Power() + before.getPv2Power();
        if (before.getMode() != InverterState.Mode.Idle) {
            fail("Run mode is " + before.getMode() + ", not Idle");
        }
        if (pvW > SELF_CONSUMPTION_MAX_PV_W) {
            fail("PV produces " + pvW + " W, run the test at night");
        }
        if (before.getVppMode() != 0) {
            fail("VPP mode " + before.getVppMode() + " runs, the application holds the battery");
        }
        failOnTariffEdge(WAKE_FLAG_ONLY_S + WAKE_MAX_S + WAKE_HOLD_S + 120);
        int[] flag = read(false, VPP_EXIT_IDLE_READ, VPP_EXIT_IDLE_READ);
        if (flag == null) {
            fail("VPPExitIdleEn is not readable");
        }
        int flagBefore = flag[0];

        boolean[] woke = {false};
        try {
            run(() -> {
                if (flagBefore == 1) {
                    log.info("VPPExitIdleEn is enabled already");
                } else {
                    writeExitIdleEn(1);
                    Sample sample = observe(WAKE_FLAG_ONLY_S, 5);
                    log.info("{} with the flag alone the run mode is {}", elapsed(), sample != null ? sample.runMode : "unknown");
                }

                long firstCommandMs = System.currentTimeMillis();
                int[] chargingSamples = {0};
                Sample charging = null;
                for (int waitedS = 0; waitedS < WAKE_MAX_S && charging == null; waitedS += WAKE_REISSUE_S) {
                    startPvBattery(PV_NO_LIMIT_W, -BATTERY_W, WAKE_DURATION_S);
                    charging = observeUntil(WAKE_REISSUE_S, 5, sample -> {
                        chargingSamples[0] = sample.batteryW >= BATTERY_W / 2 ? chargingSamples[0] + 1 : 0;
                        return chargingSamples[0] >= 2;
                    });
                }
                long waitedS = (System.currentTimeMillis() - firstCommandMs) / 1000;
                if (charging == null) {
                    log.warn("RESULT: the inverter did NOT wake from Idle in {} s with VPPExitIdleEn enabled", waitedS);
                    return;
                }
                woke[0] = true;
                log.info("RESULT: the inverter WOKE from Idle and charges {} W, {} s after the first command", charging.batteryW, waitedS);
                observe(WAKE_HOLD_S, 5);
            });
        } finally {
            if (woke[0]) {
                log.info("VPPExitIdleEn stays enabled");
            } else if (flagBefore != 1) {
                writeExitIdleEn(flagBefore);
            }
        }
    }

    private void writeExitIdleEn(int value) {
        log.info("{} WRITE VPPExitIdleEn = {}", elapsed(), value);
        try {
            noRangesClient().writeSingleRegisterValue(VPP_EXIT_IDLE_WRITE, value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        Utils.sleep(2000);
        int[] now = read(false, VPP_EXIT_IDLE_READ, VPP_EXIT_IDLE_READ);
        if (now == null || now[0] != value) {
            throw new IllegalStateException("VPPExitIdleEn reads " + hex(now) + " after writing " + value);
        }
        log.info("{} VPPExitIdleEn reads {}", elapsed(), now[0]);
    }

    private void failOnTariffEdge(int totalS) {
        LocalTime now = LocalTime.now();
        for (LocalTime edge : TARIFF_EDGES) {
            long untilEdgeS = Duration.between(now, edge).getSeconds();
            if (untilEdgeS >= 0 && untilEdgeS < totalS) {
                fail("The test would run over the tariff edge " + edge + "; start it after it");
            }
        }
    }

    /**
     * Step 11, for step 8: the inverter's own consumption while held in mode 7 at night without PV. Logs a
     * baseline in the stored mode, then holds mode 7 for {@link #SELF_CONSUMPTION_HOLD_MINUTES} minutes,
     * re-issued every minute as the application would. Only samples taken while mode 7 runs count; the test
     * fails as soon as it stops running, e.g. when the application writes to the inverter meanwhile.
     */
    public void testStep11ChargeOnlySelfConsumption() {
        InverterState before = inverter.getState();
        int pvW = before.getPv1Power() + before.getPv2Power();
        if (before.getMode() != InverterState.Mode.Normal) {
            fail("Run mode is " + before.getMode() + ", not Normal");
        }
        if (pvW > SELF_CONSUMPTION_MAX_PV_W) {
            fail("PV produces " + pvW + " W, run the test at night");
        }
        if (before.getBatterySoc() < before.getSelfUseMinimalSoc() + SELF_CONSUMPTION_MIN_SOC_MARGIN) {
            fail("SoC " + before.getBatterySoc() + " % is too close to min SoC " + before.getSelfUseMinimalSoc()
                    + " %, the inverter would go Idle");
        }
        if (before.getVppMode() != 0) {
            fail("VPP mode " + before.getVppMode() + " runs, the application holds the battery");
        }
        failOnTariffEdge(SELF_CONSUMPTION_BASELINE_S + SELF_CONSUMPTION_SETTLE_S + SELF_CONSUMPTION_HOLD_MINUTES * 60 + 120);

        run(() -> {
            Mean baseline = observeMean(SELF_CONSUMPTION_BASELINE_S, 10);
            log.info("{} baseline in {}: {}", elapsed(), before.getBatteryMode(), baseline);

            startChargeOnly();
            observe(SELF_CONSUMPTION_SETTLE_S, 5);
            Sums held = new Sums();
            for (int minute = 0; minute < SELF_CONSUMPTION_HOLD_MINUTES; minute++) {
                Sample[] lost = {null};
                observe(55, 5, sample -> {
                    if (sample.vppMode == 7 && sample.runMode.equals(InverterState.Mode.RemoteControl.name())) {
                        held.add(sample);
                    } else if (lost[0] == null) {
                        lost[0] = sample;
                    }
                });
                if (lost[0] != null) {
                    log.warn("RESULT: invalid. Mode 7 stopped running after {} min: {}", minute, lost[0]);
                    fail("Mode 7 stopped running: " + lost[0]);
                }
                if (minute < SELF_CONSUMPTION_HOLD_MINUTES - 1) {
                    startChargeOnly();
                }
            }

            if (held.count == 0) {
                fail("No sample read while mode 7 ran");
            }
            Mean mean = held.mean();
            int ownW = -(mean.gridW + mean.batteryW);
            log.info("{} mode 7 for {} min ({} samples): {}", elapsed(), SELF_CONSUMPTION_HOLD_MINUTES, held.count, mean);
            log.info("RESULT: the inverter's own consumption in mode 7 is about {} W (AC {} W, battery {} W);"
                    + " baseline in {}: {}", ownW, mean.gridW, mean.batteryW, before.getBatteryMode(), baseline);
            if (Math.abs(mean.epsW) > 10) {
                log.warn("EPS output carries {} W, it may be part of the AC power", mean.epsW);
            }
            if (Math.abs(mean.batteryW) > 30) {
                log.warn("The battery is not at 0 W in mode 7 ({} W), compare it with step 9", mean.batteryW);
            }
        });
    }

    private void startChargeOnly() {
        start("mode 7 charge only, " + SELF_CONSUMPTION_DURATION_S + " s", 7, null,
                new int[]{7, SELF_CONSUMPTION_DURATION_S, NEXT_MOTION_EXIT});
    }

    /**
     * Ends a VPP mode left running. Only once step 2 has shown that the firmware runs the VPP blocks, see
     * {@link #VPP_PROVEN_BY_OWNER}.
     */
    public void testVppDisable() {
        snapshot();
        inverter.vppDisable();
        observe(60, 5);
    }

    private void run(Runnable body) {
        snapshot();
        try {
            body.run();
        } finally {
            finish();
        }
    }

    private void startPvBattery(int pvLimitW, int batteryW, int durationS) {
        start("mode 8, PV " + pvLimitW + " W, battery " + batteryW + " W, " + durationS + " s", 8, -batteryW,
                () -> inverter.vppPvBattery(pvLimitW, batteryW, durationS));
    }

    private void start(String description, int mode, Integer expectedBatteryW, int[] block) {
        start(description + ": " + hex(block), mode, expectedBatteryW, () -> {
            try {
                noRangesClient().writeMultipleRegisterValues(VPP_BLOCK_ADDRESS, block);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    /**
     * Sends a VPP command. The first command of a run is guarded: it is sent only from a known state and the
     * stored meter settings are compared afterwards.
     */
    private void start(String description, int mode, Integer expectedBatteryW, Runnable write) {
        boolean first = !modeStarted;
        if (first) {
            if (meterSettingsBefore == null) {
                throw new IllegalStateException("Meter settings 0x0108-0x010D are not readable, cannot detect a block taken as stored settings");
            }
            Sample sample = sample();
            if (sample.batteryMode == InverterState.BatteryMode.Manual) {
                throw new IllegalStateException("Work mode is Manual, a VPP mode must not be started from it");
            }
            baselineBatteryW = sample.batteryW;
        }
        commandedMode = mode;
        this.expectedBatteryW = expectedBatteryW;
        samplesNearTarget = 0;
        log.info("{} WRITE {}", elapsed(), description);
        // a rejected write throws and leaves modeStarted unset
        write.run();
        modeStarted = true;
        if (first) {
            Utils.sleep(2000);
            checkMeterSettings();
        }
    }

    private void finish() {
        if (!modeStarted || firmwareTookBlockAsSettings) {
            return;
        }
        try {
            checkMeterSettings();
        } catch (RuntimeException e) {
            log.error("Meter settings check failed, mode 0 is not sent", e);
            return;
        }
        if (!vppProven) {
            log.warn("No sign that a VPP mode ran (0x0100 never showed mode {} and the battery did not follow the target),"
                    + " mode 0 is NOT sent. Check the inverter.", commandedMode);
            return;
        }
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                log.info("{} WRITE mode 0 (cleanup)", elapsed());
                inverter.vppDisable();
                observe(20, 5);
                return;
            } catch (RuntimeException e) {
                log.error("Cannot send mode 0, attempt {}", attempt, e);
                Utils.sleep(2000);
            }
        }
        log.error("VPP MODE MAY STILL BE RUNNING, run testVppDisable");
    }

    private void restoreExportLimit(int limitW) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                log.info("{} WRITE ExportControl_User_Limit = {} W (restore)", elapsed(), limitW);
                inverter.setExportControlUserLimit(limitW);
                Utils.sleep(2000);
                int limitNowW = inverter.getState().getExportControlUserLimit();
                if (limitNowW == limitW) {
                    log.info("{} export limit reads {} W again", elapsed(), limitNowW);
                    return;
                }
                log.error("Export limit reads {} W after the restore, attempt {}", limitNowW, attempt);
            } catch (RuntimeException e) {
                log.error("Cannot restore the export limit, attempt {}", attempt, e);
                Utils.sleep(2000);
            }
        }
        log.error("EXPORT LIMIT NOT RESTORED, set ExportControl_User_Limit to {} W by hand", limitW);
    }

    private void snapshot() {
        InverterState state = inverter.getState();
        log.info("version: {}", state.getVersion());
        log.info("run mode {}, work mode {}, manual mode {}, SoC {} %, min SoC {} %, export limit {} W",
                runMode(state), state.getBatteryMode(), state.getManualMode(), state.getBatterySoc(),
                state.getSelfUseMinimalSoc(), state.getExportControlUserLimit());
        log.info("VPP supported: {}, VPP mode polled by the client: {}", inverter.isVppSupported(), state.getVppMode());
        log.info("input   0x0054 LockState (0 locked, 1 unlocked): {}", hex(read(true, 0x0054, 0x0054)));
        log.info("holding 0x00B4 VPPExitIdleEn: {}", hex(read(false, 0x00B4, 0x00B4)));
        meterSettingsBefore = read(false, METER_SETTINGS_START, METER_SETTINGS_END);
        log.info("holding 0x0108-0x010D MeterFunction, Meter1ID, Meter2ID, DirectionMeterCT1, DirectionMeter2, ExternalInv: {}",
                hex(meterSettingsBefore));
        int[] vppStatus = readVppStatus();
        log.info("input   0x0100-0x{} VPP status: {}", String.format("%04X", vppStatusEnd), hex(vppStatus));
    }

    private void checkMeterSettings() {
        int[] now = null;
        for (int attempt = 0; now == null && attempt < 3; attempt++) {
            now = read(false, METER_SETTINGS_START, METER_SETTINGS_END);
        }
        if (now == null) {
            throw new IllegalStateException("Meter settings 0x0108-0x010D are not readable any more");
        }
        if (!Arrays.equals(meterSettingsBefore, now)) {
            firmwareTookBlockAsSettings = true;
            throw new IllegalStateException("STORED METER SETTINGS CHANGED, the firmware took the VPP block as settings."
                    + " Holding 0x0108-0x010D before: " + hex(meterSettingsBefore) + ", now: " + hex(now)
                    + ". Restore them (FC 0x06, 0x00A0-0x00A7); nothing more is written.");
        }
    }

    /**
     * Logs a sample every {@code intervalS} seconds, returns the last one (null when no read succeeded).
     */
    private Sample observe(int seconds, int intervalS) {
        return observe(seconds, intervalS, sample -> {
        });
    }

    /**
     * Observes and returns the mean feed-in and battery power of the samples.
     */
    private Mean observeMean(int seconds, int intervalS) {
        Sums sums = new Sums();
        observe(seconds, intervalS, sums::add);
        if (sums.count == 0) {
            throw new IllegalStateException("No sample read in " + seconds + " s");
        }
        return sums.mean();
    }

    private Sample observe(int seconds, int intervalS, Consumer<Sample> onSample) {
        Sample[] last = {null};
        observeUntil(seconds, intervalS, sample -> {
            last[0] = sample;
            onSample.accept(sample);
            return false;
        });
        return last[0];
    }

    /**
     * Observes until {@code stop} holds for a sample, which is returned; null when the time ran out first.
     */
    private Sample observeUntil(int seconds, int intervalS, Predicate<Sample> stop) {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            try {
                Sample sample = sample();
                log.info("{} {}", elapsed(), sample);
                trackVppMode(sample);
                if (stop.test(sample)) {
                    return sample;
                }
            } catch (RuntimeException e) {
                log.warn("{} sample failed: {}", elapsed(), e.toString());
            }
            Utils.sleep(intervalS * 1000L);
        }
        return null;
    }

    private void trackVppMode(Sample sample) {
        if (sample.vppMode != lastVppMode) {
            if (lastVppMode >= 0) {
                log.info("{} VPP status 0x0100 changed {} -> {}", elapsed(), lastVppMode, sample.vppMode);
            }
            lastVppMode = sample.vppMode;
        }
        if (vppProven || !modeStarted) {
            return;
        }
        if (sample.vppMode == commandedMode) {
            vppProven = true;
            log.info("{} VPP proven: 0x0100 shows mode {}", elapsed(), commandedMode);
            return;
        }
        // the battery counts only when it had to move at least 800 W to reach the target
        if (expectedBatteryW == null || Math.abs(baselineBatteryW - expectedBatteryW) < 800) {
            return;
        }
        samplesNearTarget = Math.abs(sample.batteryW - expectedBatteryW) < 400 ? samplesNearTarget + 1 : 0;
        if (samplesNearTarget >= 2) {
            vppProven = true;
            log.info("{} VPP proven: the battery follows the target", elapsed());
        }
    }

    private Sample sample() {
        InverterState state = inverter.getState();
        int[] vpp = readVppStatus();
        boolean full = vpp != null && vpp.length > 0x1E;
        return new Sample(runMode(state), state.getBatteryMode(), state.getManualMode(),
                vpp != null ? vpp[0] : -1,
                vpp != null ? vpp[1] : -1,
                full ? (vpp[0x15] << 16) | vpp[0x14] : 0,
                full ? vpp[0x1A] : -1,
                full ? vpp[0x1E] : -1,
                state.getBatteryPower(), state.getPv1Power() + state.getPv2Power(), state.getFeedInPower(),
                state.getGridPower(), state.getEpsPower(), state.getBatterySoc());
    }

    /**
     * Run mode name, or the raw register value for a mode missing in {@link InverterState.Mode}.
     */
    private String runMode(InverterState state) {
        InverterState.Mode mode = state.getMode();
        return mode == InverterState.Mode.Unknown ? "#" + hex(read(true, 0x0009, 0x0009)) : mode.name();
    }

    /**
     * Legacy VPP status block, as much of it as the inverter lets read; null when none.
     */
    private int[] readVppStatus() {
        if (vppStatusEnd < 0) {
            vppStatusEnd = 0;
            for (int end : VPP_STATUS_ENDS) {
                int[] res = read(true, VPP_STATUS_START, end);
                if (res != null) {
                    vppStatusEnd = end;
                    return res;
                }
            }
        }
        return vppStatusEnd == 0 ? null : read(true, VPP_STATUS_START, vppStatusEnd);
    }

    /**
     * Reads registers outside the polled ranges; null when the inverter rejects the read.
     */
    private int[] read(boolean inputRegisters, int from, int to) {
        int[][] range = {{from, to}};
        int[][] none = {};
        try {
            ModbusClient client = new ModbusClient(localIp, 502, true, 3000,
                    inputRegisters ? range : none, inputRegisters ? none : range, none);
            client.refreshData();
            ModbusClient.Registers registers = inputRegisters ? client.input : client.holding;
            int[] res = new int[to - from + 1];
            for (int i = 0; i < res.length; i++) {
                res[i] = registers.getUnsignedInt(from + i);
            }
            return res;
        } catch (Exception e) {
            log.warn("cannot read {} registers 0x{}-0x{}: {}", inputRegisters ? "input" : "holding",
                    String.format("%04X", from), String.format("%04X", to), e.toString());
            return null;
        }
    }

    private ModbusClient noRangesClient() throws Exception {
        int[][] none = {};
        return new ModbusClient(localIp, 502, true, 3000, none, none, none);
    }

    private String elapsed() {
        return String.format("t=+%ds", (System.currentTimeMillis() - startTime) / 1000);
    }

    private static String hex(int[] values) {
        if (values == null) {
            return "unreadable";
        }
        StringBuilder res = new StringBuilder();
        for (int value : values) {
            res.append(String.format("%04X ", value));
        }
        return res.toString().trim();
    }

    private static final class Sums {
        private long feedInW;
        private long batteryW;
        private long gridW;
        private long epsW;
        private int count;

        void add(Sample sample) {
            feedInW += sample.feedInW;
            batteryW += sample.batteryW;
            gridW += sample.gridW;
            epsW += sample.epsW;
            count++;
        }

        Mean mean() {
            return new Mean((int)(feedInW / count), (int)(batteryW / count), (int)(gridW / count),
                    (int)(epsW / count));
        }
    }

    /**
     * @param feedInW  positive exports
     * @param batteryW positive charges
     * @param gridW    inverter AC output, positive to the house
     */
    private record Mean(int feedInW, int batteryW, int gridW, int epsW) {
        @Override
        public String toString() {
            return String.format("mean feedIn=%dW bat=%dW ac=%dW eps=%dW", feedInW, batteryW, gridW, epsW);
        }
    }

    /**
     * @param vppMode       input 0x0100 ModbusPowerControl, -1 when unreadable
     * @param vppFinished   input 0x0101 TargetFinishFlag
     * @param vppBatteryW   input 0x0114 Charge_Discharg_Power
     * @param vppDurationS  input 0x011A Time_of_Duration
     * @param vppTimeoutS   input 0x011E RemoteCtrlTimeOut
     * @param batteryW      positive charges
     * @param feedInW       positive exports
     * @param gridW         inverter AC output, positive to the house
     */
    private record Sample(String runMode, InverterState.BatteryMode batteryMode,
                          InverterState.ManualMode manualMode, int vppMode, int vppFinished, int vppBatteryW,
                          int vppDurationS, int vppTimeoutS, int batteryW, int pvW, int feedInW, int gridW,
                          int epsW, int soc) {
        @Override
        public String toString() {
            return String.format("run=%s work=%s/%s vpp=%d finished=%d vppBat=%dW vppDur=%ds vppTimeout=%ds"
                            + " | bat=%dW pv=%dW feedIn=%dW ac=%dW eps=%dW soc=%d%%",
                    runMode, batteryMode, manualMode, vppMode, vppFinished, vppBatteryW, vppDurationS, vppTimeoutS,
                    batteryW, pvW, feedInW, gridW, epsW, soc);
        }
    }
}
