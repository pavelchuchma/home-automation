package org.chuma.homecontroller.controller.controller;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.chuma.homecontroller.controller.persistence.StateMap;

public class LouversGroupControllerTest extends AbstractControllerTest {
    static final int OFFSET_LENGTH = 50;
    static final int LONG_LENGTH = 1_000;
    static final int MIDDLE_LENGTH = 600;
    static final int SHORT_LENGTH = 300;
    static final double TOLERANCE = 40;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
    Member longMember;
    Member middleMember;
    Member shortMember;
    LouversGroupController group;
    long start;

    @Before
    public void setUp() {
        StateMap stateMap = PositionTest.createEmpty100MsStateMap();
        longMember = new Member("long", LONG_LENGTH, stateMap);
        middleMember = new Member("middle", MIDDLE_LENGTH, stateMap);
        shortMember = new Member("short", SHORT_LENGTH, stateMap);
        // the order must not matter
        group = new LouversGroupController("group", "Group", middleMember.controller, longMember.controller, shortMember.controller);
    }

    private void startMeasuring() {
        start = System.currentTimeMillis();
        for (Member member : new Member[]{longMember, middleMember, shortMember}) {
            member.down.onAt = -1;
            member.down.offAt = -1;
            member.up.onAt = -1;
            member.up.offAt = -1;
        }
    }

    @Test
    public void testDownFromUpKeepsCommonBottomEdge() {
        group.up();
        assertTrue(group.isUp());
        assertEquals(LONG_LENGTH, group.getRemainingDownMs());

        startMeasuring();
        group.blind();
        long duration = System.currentTimeMillis() - start;

        assertEquals("duration", LONG_LENGTH, duration, TOLERANCE);
        assertEquals("long start", 0, longMember.down.onAt, TOLERANCE);
        assertEquals("middle start", LONG_LENGTH - MIDDLE_LENGTH, middleMember.down.onAt, TOLERANCE);
        assertEquals("short start", LONG_LENGTH - SHORT_LENGTH, shortMember.down.onAt, TOLERANCE);
        assertEquals("long end", LONG_LENGTH, longMember.down.offAt, TOLERANCE);
        assertEquals("middle end", LONG_LENGTH, middleMember.down.offAt, TOLERANCE);
        assertEquals("short end", LONG_LENGTH, shortMember.down.offAt, TOLERANCE);
        assertTrue(group.isDown());
        assertEquals(1, group.getPosition(), 0);
        assertEquals(Activity.stopped, group.getActivity());
    }

    @Test
    public void testUpStartsAllAtOnce() {
        group.blind();

        startMeasuring();
        group.up();
        long duration = System.currentTimeMillis() - start;

        assertEquals("duration", LONG_LENGTH * (1 + LouversControllerImpl.UP_POSITION_RESERVE), duration, TOLERANCE);
        assertEquals("long start", 0, longMember.up.onAt, TOLERANCE);
        assertEquals("middle start", 0, middleMember.up.onAt, TOLERANCE);
        assertEquals("short start", 0, shortMember.up.onAt, TOLERANCE);
        assertTrue(group.isUp());
        assertEquals(0, group.getPosition(), 0);
    }

    @Test
    public void testDownFromCommonLevelStartsAllAtOnce() throws Exception {
        group.blind();
        // all members 200 ms above the down position
        ScheduledFuture<?> future = scheduler.schedule(group::stop, 200, TimeUnit.MILLISECONDS);
        group.up();
        Assert.assertNull(future.get());
        assertEquals(200, group.getRemainingDownMs(), TOLERANCE);

        startMeasuring();
        group.blind();
        long duration = System.currentTimeMillis() - start;

        assertEquals("duration", 200, duration, TOLERANCE);
        assertEquals("long start", 0, longMember.down.onAt, TOLERANCE);
        assertEquals("middle start", 0, middleMember.down.onAt, TOLERANCE);
        assertEquals("short start", 0, shortMember.down.onAt, TOLERANCE);
        assertTrue(group.isDown());
    }

    @Test
    public void testStopCancelsWaitingMembers() throws Exception {
        group.up();

        startMeasuring();
        AtomicReference<Activity> activityWhileWaiting = new AtomicReference<>();
        scheduler.schedule(() -> activityWhileWaiting.set(group.getActivity()), 100, TimeUnit.MILLISECONDS);
        ScheduledFuture<?> future = scheduler.schedule(group::stop, 200, TimeUnit.MILLISECONDS);
        group.blind();
        long duration = System.currentTimeMillis() - start;
        Assert.assertNull(future.get());

        assertEquals("duration", 200, duration, TOLERANCE);
        // only the longest one moved, but the group already reported the movement
        assertEquals(Activity.movingDown, activityWhileWaiting.get());
        assertEquals("long end", 200, longMember.down.offAt, TOLERANCE);

        // nothing may start after the cancelled delays
        Thread.sleep(LONG_LENGTH);
        assertEquals("middle start", -1, middleMember.down.onAt);
        assertEquals("short start", -1, shortMember.down.onAt);
        assertEquals(Activity.stopped, group.getActivity());
        assertFalse(group.isDown());
        assertTrue(middleMember.controller.isUp());
    }

    @Test
    public void testOutshineKeepsCommonBottomEdge() {
        group.up();

        startMeasuring();
        group.outshine(0);

        assertEquals("middle start", LONG_LENGTH - MIDDLE_LENGTH, middleMember.down.onAt, TOLERANCE);
        assertEquals("short start", LONG_LENGTH - SHORT_LENGTH, shortMember.down.onAt, TOLERANCE);
        assertEquals("long end", LONG_LENGTH, longMember.down.offAt, TOLERANCE);
        assertEquals("short end", LONG_LENGTH, shortMember.down.offAt, TOLERANCE);
        assertEquals(0, group.getOffset(), 0.1);
        assertTrue(group.isDown());
    }

    @Test
    public void testTuneDownFromUpKeepsCommonBottomEdge() {
        group.up();

        startMeasuring();
        group.tuneDown();

        assertEquals("middle start", LONG_LENGTH - MIDDLE_LENGTH, middleMember.down.onAt, TOLERANCE);
        assertEquals("short start", LONG_LENGTH - SHORT_LENGTH, shortMember.down.onAt, TOLERANCE);
        assertEquals("long end", LONG_LENGTH, longMember.down.offAt, TOLERANCE);
        assertEquals("short end", LONG_LENGTH, shortMember.down.offAt, TOLERANCE);
        assertEquals(1, group.getPosition(), 0);
    }

    @Test
    public void testTuneDownWhenDownMovesAllOn() {
        group.blind();

        startMeasuring();
        group.tuneDown();

        for (Member member : new Member[]{longMember, middleMember, shortMember}) {
            assertEquals(member.controller.getLabel() + " start", 0, member.down.onAt, TOLERANCE);
            assertEquals(member.controller.getLabel() + " end", OFFSET_LENGTH, member.down.offAt, TOLERANCE);
        }
        assertEquals(1, group.getPosition(), 0);
        assertEquals(1, group.getOffset(), 0);
    }

    /**
     * Actor recording when it was switched on and off since {@link #start}, -1 if never.
     */
    class TimedActor extends Actor {
        volatile long onAt = -1;
        volatile long offAt = -1;

        TimedActor(String id) {
            super(id);
        }

        @Override
        public boolean switchOn(Object actionData) {
            onAt = System.currentTimeMillis() - start;
            return super.switchOn(actionData);
        }

        @Override
        public boolean switchOff(Object actionData) {
            if (isOn()) {
                offAt = System.currentTimeMillis() - start;
            }
            return super.switchOff(actionData);
        }
    }

    class Member {
        final TimedActor up;
        final TimedActor down;
        final LouversControllerImpl controller;

        Member(String id, int length, StateMap stateMap) {
            up = new TimedActor(id + " up");
            down = new TimedActor(id + " down");
            controller = new LouversControllerImpl(id, id, up, down, length, OFFSET_LENGTH, stateMap);
        }
    }
}
