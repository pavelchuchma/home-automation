package org.chuma.homecontroller.extensions.external.tablet;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.chuma.homecontroller.extensions.external.tablet.DoorCameraController.Reason;
import org.chuma.homecontroller.extensions.external.tablet.DoorCameraController.State;
import org.chuma.homecontroller.extensions.external.tablet.TabletScreenControllerTest.MutableClock;

public class DoorCameraControllerTest {
    private static final DoorCameraController.Config CONFIG = new DoorCameraController.Config(
            Duration.ofSeconds(60), Duration.ofSeconds(30), Duration.ofSeconds(30), Duration.ofMinutes(3),
            Duration.ofMinutes(3), Duration.ofSeconds(60));
    private static final State RING = new State(true, Reason.RING);
    private static final State MOVEMENT = new State(true, Reason.MOVEMENT);
    private static final State DOOR_OPENER = new State(true, Reason.DOOR_OPENER);
    private static final State HIDDEN = new State(false, null);

    /** Records the calls; starts a wake when {@link #wakeNeeded} is set. */
    static class FakeScreen implements DoorCameraController.Screen {
        final List<String> calls = new ArrayList<>();
        boolean wakeNeeded;
        Runnable wakeFinished;

        @Override
        public boolean doorViewStarted(boolean alsoInQuietHours, Runnable wakeFinished) {
            calls.add("started " + alsoInQuietHours);
            this.wakeFinished = wakeFinished;
            return wakeNeeded;
        }

        @Override
        public void doorViewEnded() {
            calls.add("ended");
        }
    }

    private final FakeScreen screen = new FakeScreen();
    private final MutableClock clock = new MutableClock(LocalDateTime.parse("2026-12-05T18:00:00"));
    private final List<State> states = new ArrayList<>();
    private DoorCameraController controller;

    @Before
    public void setUp() {
        controller = new DoorCameraController(CONFIG, screen, clock);
        controller.setListener(states::add);
    }

    /** What the executor does when the time of the next evaluation comes. */
    private void after(int seconds) {
        clock.instant = clock.instant.plusSeconds(seconds);
        controller.evaluate();
    }

    private void assertShown(State expected) {
        Assert.assertEquals(expected, controller.getState());
    }

    @Test
    public void testRingShowsForSixtySeconds() {
        Instant start = clock.instant();
        Assert.assertEquals(start.plusSeconds(60), controller.handleRing());
        assertShown(RING);
        after(59);
        assertShown(RING);
        after(1);
        assertShown(HIDDEN);
        Assert.assertNull("nothing to wait for", controller.evaluate());
        Assert.assertEquals(List.of(RING, HIDDEN), states);
    }

    @Test
    public void testSecondRingExtends() {
        controller.handleRing();
        after(40);
        controller.handleRing();
        after(59);
        assertShown(RING);
        after(1);
        assertShown(HIDDEN);
        Assert.assertEquals("no duplicate states", List.of(RING, HIDDEN), states);
    }

    @Test
    public void testMovementHoldsAndEndsThirtySecondsAfterDeactivation() {
        controller.handleEntranceMotion(true);
        assertShown(MOVEMENT);
        after(100);
        assertShown(MOVEMENT);
        Assert.assertEquals(clock.instant().plusSeconds(30), controller.handleEntranceMotion(false));
        after(29);
        assertShown(MOVEMENT);
        after(1);
        assertShown(HIDDEN);
        Assert.assertEquals(List.of(MOVEMENT, HIDDEN), states);
    }

    @Test
    public void testMovementAgainDuringTheTailHolds() {
        controller.handleEntranceMotion(true);
        controller.handleEntranceMotion(false);
        after(20);
        controller.handleEntranceMotion(true);
        after(20);
        assertShown(MOVEMENT);
        controller.handleEntranceMotion(false);
        after(29);
        assertShown(MOVEMENT);
        after(1);
        assertShown(HIDDEN);
    }

    @Test
    public void testRingAndMovementLaterEndWins() {
        controller.handleRing();
        controller.handleEntranceMotion(true);
        after(50);
        controller.handleEntranceMotion(false);
        after(10);
        assertShown(MOVEMENT);
        after(19);
        assertShown(MOVEMENT);
        after(1);
        assertShown(HIDDEN);
        Assert.assertEquals(List.of(RING, MOVEMENT, HIDDEN), states);
    }

    @Test
    public void testRingOutlastsMovement() {
        controller.handleEntranceMotion(true);
        controller.handleRing();
        controller.handleEntranceMotion(false);
        after(30);
        assertShown(RING);
        after(30);
        assertShown(HIDDEN);
        Assert.assertEquals(List.of(MOVEMENT, RING, HIDDEN), states);
    }

    @Test
    public void testVestibuleEndsMovementViewAtOnce() {
        controller.handleEntranceMotion(true);
        after(5);
        controller.handleVestibule();
        assertShown(HIDDEN);
    }

    @Test
    public void testVestibuleDoesNotEndRingView() {
        controller.handleRing();
        controller.handleEntranceMotion(true);
        after(5);
        controller.handleVestibule();
        assertShown(RING);
        after(55);
        assertShown(HIDDEN);
    }

    @Test
    public void testMutedPirStartsNothing() {
        controller.handleVestibule();
        after(100);
        controller.handleEntranceMotion(true);
        assertShown(HIDDEN);
        after(80);
        Assert.assertNull(controller.evaluate());
        assertShown(HIDDEN);
        Assert.assertEquals("a PIR still active when the mute runs out starts nothing", List.of(), states);
        Assert.assertEquals(List.of(), screen.calls);
    }

    @Test
    public void testActivationAfterMuteStarts() {
        controller.handleVestibule();
        after(100);
        controller.handleEntranceMotion(true);
        controller.handleEntranceMotion(false);
        after(80);
        controller.handleEntranceMotion(true);
        assertShown(MOVEMENT);
    }

    @Test
    public void testVestibuleActivityExtendsMute() {
        controller.handleVestibule();
        after(170);
        controller.handleVestibule();
        after(170);
        controller.handleEntranceMotion(true);
        assertShown(HIDDEN);
    }

    @Test
    public void testHomeEndsEverythingAndMutes() {
        controller.handleRing();
        controller.handleEntranceMotion(true);
        controller.handleDoorOpened();
        after(5);
        Assert.assertNull(controller.handleHome());
        assertShown(HIDDEN);
        controller.handleEntranceMotion(false);
        after(10);
        controller.handleEntranceMotion(true);
        assertShown(HIDDEN);
        controller.handleRing();
        assertShown(RING);
        Assert.assertEquals(List.of(RING, HIDDEN, RING), states);
    }

    @Test
    public void testLimitEndsMovementView() {
        controller.handleEntranceMotion(true);
        after(179);
        assertShown(MOVEMENT);
        after(1);
        assertShown(HIDDEN);
    }

    @Test
    public void testAfterLimitPirShowsOnlyAfterSixtySecondsInactive() {
        controller.handleEntranceMotion(true);
        after(180);
        assertShown(HIDDEN);
        after(10);
        controller.handleEntranceMotion(false);
        after(59);
        controller.handleEntranceMotion(true);
        assertShown(HIDDEN);
        after(5);
        controller.handleEntranceMotion(false);
        after(60);
        controller.handleEntranceMotion(true);
        assertShown(MOVEMENT);
    }

    @Test
    public void testLimitDoesNotApplyToRing() {
        controller.handleEntranceMotion(true);
        after(150);
        controller.handleRing();
        after(30);
        assertShown(RING);
        after(30);
        assertShown(HIDDEN);
        controller.handleEntranceMotion(false);
        controller.handleRing();
        assertShown(RING);
    }

    @Test
    public void testDoorOpenerAddsThirtySeconds() {
        controller.handleRing();
        after(50);
        controller.handleDoorOpened();
        after(10);
        assertShown(DOOR_OPENER);
        after(19);
        assertShown(DOOR_OPENER);
        after(1);
        assertShown(HIDDEN);
        Assert.assertEquals(List.of(RING, DOOR_OPENER, HIDDEN), states);
    }

    @Test
    public void testDoorOpenerAloneShowsWithoutTheScreen() {
        controller.handleDoorOpened();
        assertShown(DOOR_OPENER);
        after(30);
        assertShown(HIDDEN);
        Assert.assertEquals(List.of(), screen.calls);
    }

    @Test
    public void testWakeFreezesTimesAndTheyRestartAtItsEnd() {
        screen.wakeNeeded = true;
        Instant start = clock.instant();
        Assert.assertEquals(start.plus(DoorCameraController.WAKE_TIMEOUT), controller.handleRing());
        Assert.assertNotNull(screen.wakeFinished);
        controller.handleEntranceMotion(true);
        controller.handleDoorOpened();
        after(50);
        controller.handleEntranceMotion(false);
        after(40);
        assertShown(RING);
        Assert.assertEquals(clock.instant().plusSeconds(30), controller.handleWakeFinished());
        after(29);
        assertShown(RING);
        after(1);
        Assert.assertEquals("movement and door opener ended 30 s after the wake", List.of(RING), states);
        after(29);
        assertShown(RING);
        after(1);
        assertShown(HIDDEN);
        Assert.assertEquals("one call for the ring; the movement asks nothing during the wake",
                List.of("started true", "ended"), screen.calls);
    }

    @Test
    public void testLimitRunsFromTheEndOfTheWake() {
        screen.wakeNeeded = true;
        controller.handleEntranceMotion(true);
        after(100);
        controller.handleWakeFinished();
        after(179);
        assertShown(MOVEMENT);
        after(1);
        assertShown(HIDDEN);
    }

    @Test
    public void testMuteEndsMovementViewDuringWake() {
        screen.wakeNeeded = true;
        controller.handleEntranceMotion(true);
        after(5);
        controller.handleVestibule();
        assertShown(HIDDEN);
        Assert.assertEquals(List.of("started false", "ended"), screen.calls);
        Assert.assertNull("a late end of the wake changes nothing", controller.handleWakeFinished());
        assertShown(HIDDEN);
    }

    @Test
    public void testWakeWithoutEndTimesOut() {
        screen.wakeNeeded = true;
        controller.handleRing();
        after((int) DoorCameraController.WAKE_TIMEOUT.toSeconds());
        assertShown(RING);
        after(60);
        assertShown(HIDDEN);
    }

    @Test
    public void testRingAsksForWakeInQuietHoursMovementDoesNot() {
        controller.handleEntranceMotion(true);
        controller.handleRing();
        Assert.assertEquals(List.of("started false", "started true"), screen.calls);
    }

    @Test
    public void testScreenCallsComeInPairs() {
        controller.handleEntranceMotion(true);
        controller.handleEntranceMotion(false);
        after(30);
        controller.handleRing();
        controller.handleRing();
        controller.handleHome();
        Assert.assertEquals(List.of("started false", "ended", "started true", "started true", "ended"), screen.calls);
    }

    @Test
    public void testWorksWithoutScreenAndListener() {
        controller = new DoorCameraController(CONFIG, null, clock);
        controller.handleRing();
        assertShown(RING);
        after(60);
        assertShown(HIDDEN);
    }

    @Test
    public void testFailingListenerDoesNotStopTheView() {
        controller.setListener(s -> {
            throw new IllegalStateException("test");
        });
        controller.handleRing();
        after(60);
        assertShown(HIDDEN);
        Assert.assertEquals(List.of("started true", "ended"), screen.calls);
    }

    /** The real thread and clock: the inputs are queued and the end comes by itself. */
    @Test
    public void testExecutorTimesTheEnd() throws InterruptedException {
        DoorCameraController.Config shortTimes = new DoorCameraController.Config(Duration.ofMillis(200),
                Duration.ofMillis(100), Duration.ofMillis(100), Duration.ofSeconds(1), Duration.ofSeconds(1),
                Duration.ofSeconds(1));
        controller = new DoorCameraController(shortTimes, null, Clock.systemDefaultZone());
        List<State> seen = new ArrayList<>();
        CountDownLatch hidden = new CountDownLatch(1);
        controller.setListener(s -> {
            synchronized (seen) {
                seen.add(s);
            }
            if (!s.show()) {
                hidden.countDown();
            }
        });
        controller.start();
        try {
            controller.getRingAction().perform(0);
            Assert.assertTrue("hidden by the scheduled evaluation", hidden.await(5, TimeUnit.SECONDS));
            synchronized (seen) {
                Assert.assertEquals(List.of(RING, HIDDEN), seen);
            }
        } finally {
            controller.stop();
        }
    }
}
