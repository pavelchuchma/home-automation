package org.chuma.homecontroller.extensions.external.inverter;

import junit.framework.TestCase;

import org.chuma.homecontroller.extensions.external.inverter.InverterState.BatteryMode;
import org.chuma.homecontroller.extensions.external.inverter.InverterState.ManualMode;
import org.chuma.homecontroller.extensions.external.inverter.InverterState.Mode;

/**
 * Mapping of the Solax RunMode, SolarChargerUseMode and ManualMode registers to their enums.
 * No inverter hardware is involved.
 */
public class InverterStateModeTest extends TestCase {
    public void testCodesFromTheSpec() {
        assertEquals(Mode.Waiting, Mode.fromCode(0));
        assertEquals(Mode.Checking, Mode.fromCode(1));
        assertEquals(Mode.Normal, Mode.fromCode(2));
        assertEquals(Mode.Fault, Mode.fromCode(3));
        assertEquals(Mode.PermanentFault, Mode.fromCode(4));
        assertEquals(Mode.Updating, Mode.fromCode(5));
        assertEquals(Mode.EPSCheck, Mode.fromCode(6));
        assertEquals(Mode.EPSMode, Mode.fromCode(7));
        assertEquals(Mode.SelfTest, Mode.fromCode(8));
        assertEquals(Mode.Idle, Mode.fromCode(9));
        assertEquals(Mode.Standby, Mode.fromCode(10));
    }

    public void testRemoteControl() {
        assertEquals(Mode.RemoteControl, Mode.fromCode(20));
    }

    public void testUnknownCodeDoesNotThrow() {
        assertEquals(Mode.Unknown, Mode.fromCode(11));
        assertEquals(Mode.Unknown, Mode.fromCode(65535));
        assertEquals(Mode.Unknown, Mode.fromCode(Integer.MIN_VALUE));
    }

    public void testRunning() {
        for (Mode mode : Mode.values()) {
            assertEquals(mode.name(), mode == Mode.Normal || mode == Mode.RemoteControl, mode.isRunning());
        }
    }

    public void testBatteryModeCodesFromTheSpec() {
        assertEquals(BatteryMode.SelfUse, BatteryMode.fromCode(0));
        assertEquals(BatteryMode.FeedInPriority, BatteryMode.fromCode(1));
        assertEquals(BatteryMode.BackUp, BatteryMode.fromCode(2));
        assertEquals(BatteryMode.Manual, BatteryMode.fromCode(3));
        assertEquals(BatteryMode.PeakShaving, BatteryMode.fromCode(4));
        assertEquals(BatteryMode.TOU, BatteryMode.fromCode(5));
    }

    public void testBatteryModeUnknownCodeDoesNotThrow() {
        assertEquals(BatteryMode.Unknown, BatteryMode.fromCode(6));
        assertEquals(BatteryMode.Unknown, BatteryMode.fromCode(-1));
        assertEquals(BatteryMode.Unknown, BatteryMode.fromCode(Integer.MIN_VALUE));
    }

    public void testManualModeCodesFromTheSpec() {
        assertEquals(ManualMode.Stop, ManualMode.fromCode(0));
        assertEquals(ManualMode.ForceCharge, ManualMode.fromCode(1));
        assertEquals(ManualMode.ForceDischarge, ManualMode.fromCode(2));
    }

    public void testManualModeUnknownCodeDoesNotThrow() {
        assertEquals(ManualMode.Unknown, ManualMode.fromCode(3));
        assertEquals(ManualMode.Unknown, ManualMode.fromCode(-1));
        assertEquals(ManualMode.Unknown, ManualMode.fromCode(Integer.MIN_VALUE));
    }

    public void testCodesRoundTrip() {
        for (BatteryMode mode : BatteryMode.values()) {
            if (mode != BatteryMode.Unknown) {
                assertEquals(mode, BatteryMode.fromCode(mode.getCode()));
            }
        }
        for (ManualMode mode : ManualMode.values()) {
            if (mode != ManualMode.Unknown) {
                assertEquals(mode, ManualMode.fromCode(mode.getCode()));
            }
        }
    }
}
