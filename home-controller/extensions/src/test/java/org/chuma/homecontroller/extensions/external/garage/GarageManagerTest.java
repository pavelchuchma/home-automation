package org.chuma.homecontroller.extensions.external.garage;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.chuma.homecontroller.controller.controller.Activity;
import org.chuma.homecontroller.extensions.external.garage.GarageManager.State;

public class GarageManagerTest {
    private static final int UP_MS = 10_000;
    private static final int DOWN_MS = 20_000;
    private static final double DELTA = 0.001;

    private long now = 1_000_000;
    private int pulses;

    private class TestGarageManager extends GarageManager {
        TestGarageManager() {
            super(null, UP_MS, DOWN_MS, () -> now);
        }

        @Override
        void doPulse(int count) {
            pulses += count;
        }
    }

    private final GarageManager gm = new TestGarageManager();

    private void assertState(State expectedState, int expectedPulses) {
        assertEquals(expectedState, gm.getState());
        assertEquals(expectedPulses, pulses);
        pulses = 0;
    }

    /** A closed door, known from its contact. */
    private void closed() {
        gm.onClosedContactPressed();
        assertState(State.CLOSED, 0);
    }

    /** A door stopped by a command in the middle of its way up. */
    private void stoppedHalfOpen() {
        closed();
        gm.onClosedContactReleased();
        now += UP_MS / 2;
        gm.open();
        assertState(State.STOPPED, 1);
        assertEquals(0.5, gm.getPosition(), DELTA);
    }

    @Test
    public void unknownAfterStart() {
        assertState(State.UNKNOWN, 0);
        assertEquals(-1, gm.getPosition(), DELTA);
        assertEquals(Activity.stopped, gm.getActivity());
        assertFalse(gm.isContactsKnown());

        gm.open();
        assertState(State.UNKNOWN, 1);
        gm.close();
        assertState(State.UNKNOWN, 1);
    }

    @Test
    public void contactsSetTheEndPositions() {
        gm.onOpenContactPressed();
        assertState(State.OPEN, 0);
        assertEquals(0, gm.getPosition(), DELTA);
        assertTrue(gm.isContactsKnown());

        gm.onOpenContactReleased();
        assertState(State.CLOSING, 0);
        assertEquals(Activity.movingDown, gm.getActivity());

        gm.onClosedContactPressed();
        assertState(State.CLOSED, 0);
        assertEquals(1, gm.getPosition(), DELTA);

        gm.onClosedContactReleased();
        assertState(State.OPENING, 0);
        assertEquals(Activity.movingUp, gm.getActivity());
    }

    @Test
    public void commandAtTheEndPositionDoesNothing() {
        closed();
        gm.close();
        assertState(State.CLOSED, 0);

        gm.onOpenContactPressed();
        gm.open();
        assertState(State.OPEN, 0);
    }

    @Test
    public void positionFollowsTheTimeWhileOpening() {
        closed();
        gm.open();
        assertState(State.OPENING, 1);
        // the contact still holds: the door has not left yet
        now += 1000;
        assertEquals(1, gm.getPosition(), DELTA);

        gm.onClosedContactReleased();
        now += UP_MS / 4;
        assertEquals(0.75, gm.getPosition(), DELTA);
        now += UP_MS / 2;
        assertEquals(0.25, gm.getPosition(), DELTA);

        gm.onOpenContactPressed();
        assertState(State.OPEN, 0);
        assertEquals(0, gm.getPosition(), DELTA);
    }

    @Test
    public void positionFollowsTheTimeWhileClosing() {
        gm.onOpenContactPressed();
        gm.close();
        assertState(State.CLOSING, 1);
        gm.onOpenContactReleased();
        now += DOWN_MS / 4;
        assertEquals(0.25, gm.getPosition(), DELTA);
    }

    @Test
    public void movingDoorIsNotShownAtTheEnd() {
        closed();
        gm.onClosedContactReleased();
        // past the usual travel, the contact has not confirmed the end yet
        now += UP_MS + 1000;
        assertEquals(State.OPENING, gm.getState());
        assertTrue(gm.getPosition() > 0);
    }

    @Test
    public void timeoutMakesThePositionUnknown() {
        closed();
        gm.onClosedContactReleased();
        now += UP_MS + GarageManager.TIMEOUT_RESERVE_MS;
        assertEquals(State.OPENING, gm.getState());

        now += 1;
        assertState(State.UNKNOWN, 0);
        assertEquals(-1, gm.getPosition(), DELTA);
        assertEquals(Activity.stopped, gm.getActivity());

        // a contact tells the position again
        gm.onOpenContactPressed();
        assertState(State.OPEN, 0);
    }

    @Test
    public void timeoutOfClosingUsesItsOwnTravel() {
        gm.onOpenContactPressed();
        gm.onOpenContactReleased();
        now += DOWN_MS + GarageManager.TIMEOUT_RESERVE_MS;
        assertEquals(State.CLOSING, gm.getState());
        now += 1;
        assertEquals(State.UNKNOWN, gm.getState());
    }

    @Test
    public void doorThatDidNotStartIsStillAtItsEnd() {
        closed();
        gm.open();
        assertState(State.OPENING, 1);

        now += GarageManager.START_TIMEOUT_MS + 1;
        assertState(State.CLOSED, 0);
        assertEquals(1, gm.getPosition(), DELTA);

        // the next command is a new start, no stop
        gm.open();
        assertState(State.OPENING, 1);
    }

    @Test
    public void repeatedCommandStopsTheDoor() {
        stoppedHalfOpen();
        assertEquals(Activity.stopped, gm.getActivity());
        // a stopped door keeps its position
        now += 60_000;
        assertState(State.STOPPED, 0);
        assertEquals(0.5, gm.getPosition(), DELTA);
    }

    @Test
    public void commandsAreIgnoredUntilTheDoorLeavesItsEnd() {
        closed();
        gm.open();
        assertState(State.OPENING, 1);

        gm.open();
        assertState(State.OPENING, 0);
        gm.close();
        assertState(State.OPENING, 0);
        gm.pulse();
        assertState(State.OPENING, 0);

        // once the contact let go, a command acts again
        gm.onClosedContactReleased();
        now += UP_MS / 2;
        gm.close();
        assertState(State.CLOSING, 2);
    }

    @Test
    public void commandsAreIgnoredUntilTheDoorLeavesTheOpenEnd() {
        gm.onOpenContactPressed();
        gm.close();
        assertState(State.CLOSING, 1);
        gm.open();
        assertState(State.CLOSING, 0);
        gm.close();
        assertState(State.CLOSING, 0);
    }

    @Test
    public void lostReleaseOfAContactDoesNotHoldTheDoorAtItsEnd() {
        closed();
        // the release of the closed contact got lost
        gm.onOpenContactPressed();
        gm.close();
        assertState(State.CLOSING, 1);
        gm.onOpenContactReleased();
        now += DOWN_MS / 2;
        gm.open();
        assertState(State.OPENING, 2);
        // the second pulse starts the movement
        now += GarageManager.PULSE_ON_MS + GarageManager.PULSE_OFF_MS + UP_MS / 4;
        assertEquals(0.25, gm.getPosition(), DELTA);
    }

    @Test
    public void statusIsOneSnapshot() {
        closed();
        gm.onClosedContactReleased();
        now += UP_MS / 2;
        GarageManager.Status status = gm.getStatus();
        assertEquals(State.OPENING, status.state());
        assertEquals(0.5, status.position(), DELTA);
        assertEquals(Activity.movingUp, status.activity());
    }

    @Test
    public void stoppedDoorGoesOnInTheSameDirectionByThreePulses() {
        stoppedHalfOpen();
        gm.open();
        assertState(State.OPENING, 3);
        // the third pulse starts the movement
        int pulsePeriod = GarageManager.PULSE_ON_MS + GarageManager.PULSE_OFF_MS;
        now += 2 * pulsePeriod;
        assertEquals(0.5, gm.getPosition(), DELTA);
        now += UP_MS / 4;
        assertEquals(0.25, gm.getPosition(), DELTA);
    }

    @Test
    public void stoppedDoorTurnsByOnePulse() {
        stoppedHalfOpen();
        gm.close();
        assertState(State.CLOSING, 1);
        now += DOWN_MS / 4;
        assertEquals(0.75, gm.getPosition(), DELTA);
    }

    @Test
    public void timeoutFromTheMiddleCountsTheRestOfTheWay() {
        stoppedHalfOpen();
        gm.close();
        pulses = 0;
        now += DOWN_MS / 2 + GarageManager.TIMEOUT_RESERVE_MS;
        assertEquals(State.CLOSING, gm.getState());
        now += 1;
        assertEquals(State.UNKNOWN, gm.getState());
    }

    @Test
    public void oppositeCommandTurnsAMovingDoorByTwoPulses() {
        closed();
        gm.onClosedContactReleased();
        now += UP_MS / 2;
        gm.close();
        assertState(State.CLOSING, 2);
        assertEquals(0.5, gm.getPosition(), DELTA);

        gm.open();
        assertState(State.OPENING, 2);
    }

    @Test
    public void pulseStepsLikeTheRemoteControl() {
        closed();
        gm.pulse();
        assertState(State.OPENING, 1);
        gm.onClosedContactReleased();
        now += UP_MS / 2;

        gm.pulse();
        assertState(State.STOPPED, 1);
        gm.pulse();
        assertState(State.CLOSING, 1);
        gm.pulse();
        assertState(State.STOPPED, 1);
        gm.pulse();
        assertState(State.OPENING, 1);

        gm.onOpenContactPressed();
        gm.pulse();
        assertState(State.CLOSING, 1);
    }

    @Test
    public void pulseOfAnUnknownDoorKeepsItUnknown() {
        gm.pulse();
        assertState(State.UNKNOWN, 1);
    }

    @Test
    public void readContactsSetTheStateAfterStart() {
        gm.setContacts(false, true);
        assertState(State.CLOSED, 0);
        assertEquals(1, gm.getPosition(), DELTA);
        assertTrue(gm.isContactsKnown());

        // a closed door opens by one pulse and waits for its contact
        gm.open();
        assertState(State.OPENING, 1);
        assertEquals(1, gm.getPosition(), DELTA);
    }

    @Test
    public void readOpenContactSetsOpen() {
        gm.setContacts(true, false);
        assertState(State.OPEN, 0);
        assertEquals(0, gm.getPosition(), DELTA);
    }

    @Test
    public void readContactsOfADoorBetweenTheEndsKeepItUnknown() {
        gm.setContacts(false, false);
        assertState(State.UNKNOWN, 0);
        assertTrue(gm.isContactsKnown());
    }

    @Test
    public void readContactsDoNotOverrideAnEvent() {
        gm.onOpenContactPressed();
        gm.setContacts(false, true);
        assertState(State.OPEN, 0);
    }
}
