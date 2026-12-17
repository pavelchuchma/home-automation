package org.chuma.homecontroller.controller.action;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

import org.chuma.homecontroller.controller.actor.ActorListener;
import org.chuma.homecontroller.controller.actor.IReadableOnOff;
import org.chuma.homecontroller.controller.controller.Activity;
import org.chuma.homecontroller.controller.controller.LouversController;

public class LouversActionGroupTest {
    private static final int SHORT_PRESS = 100;
    private static final int LONG_PRESS = 600;

    private final AtomicLong now = new AtomicLong(1_000_000);
    private final FakeLouversController louvers = new FakeLouversController();
    private final LouversPressGuard pressGuard = new LouversPressGuard(now::get);
    // both sides of one wall switch mapped to the same louvers
    private final LouversActionGroup left = new LouversActionGroup(louvers, new NoIndicator(), pressGuard);
    private final LouversActionGroup right = new LouversActionGroup(louvers, new NoIndicator(), pressGuard);

    @Test
    public void shortPressGoesDownAndNextPressStops() {
        left.getDownButtonUpAction().perform(SHORT_PRESS);
        now.addAndGet(2_000);
        left.getDownButtonUpAction().perform(SHORT_PRESS);

        assertEquals(Arrays.asList("blind", "stop"), louvers.commands);
    }

    @Test
    public void pressOnOtherSideStopsMovement() {
        left.getDownButtonUpAction().perform(SHORT_PRESS);
        now.addAndGet(2_000);
        right.getDownButtonUpAction().perform(SHORT_PRESS);

        assertEquals(Arrays.asList("blind", "stop"), louvers.commands);
    }

    @Test
    public void bottomButtonsHeldTogetherGiveOneCommand() {
        left.getDownButtonUpAction().perform(SHORT_PRESS);
        now.addAndGet(20);
        right.getDownButtonUpAction().perform(SHORT_PRESS);

        assertEquals(Collections.singletonList("blind"), louvers.commands);
    }

    @Test
    public void longAndShortPressHeldTogetherGiveOneCommand() {
        left.getDownButtonUpAction().perform(LONG_PRESS);
        right.getDownButtonUpAction().perform(SHORT_PRESS);

        assertEquals(Collections.singletonList("outshine 0.0"), louvers.commands);
    }

    @Test
    public void upperButtonsHeldTogetherGiveOneCommand() {
        left.getUpButtonUpAction().perform(SHORT_PRESS);
        now.addAndGet(20);
        right.getUpButtonUpAction().perform(SHORT_PRESS);

        assertEquals(Collections.singletonList("up"), louvers.commands);
    }

    @Test
    public void tuningModeMovesDownWhileButtonIsDown() {
        left.getUpButtonDownAction().perform(0);
        left.getDownButtonDownAction().perform(0);
        left.getUpButtonUpAction().perform(SHORT_PRESS);
        left.getDownButtonUpAction().perform(SHORT_PRESS);
        assertEquals("switching the tuning mode on gives no command", Collections.emptyList(), louvers.commands);

        left.getDownButtonDownAction().perform(1_000);
        left.getDownButtonUpAction().perform(SHORT_PRESS);

        assertEquals(Arrays.asList("tuneDown", "stop"), louvers.commands);
    }

    @Test
    public void buttonsReleasedConcurrentlyGiveOneCommand() throws Exception {
        ExecutorService executor = Executors.newCachedThreadPool();
        try {
            for (int i = 0; i < 500; i++) {
                louvers.reset();
                now.addAndGet(10_000);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<?>> releases = new ArrayList<>();
                for (LouversActionGroup group : new LouversActionGroup[]{left, right}) {
                    releases.add(executor.submit(() -> {
                        start.await();
                        group.getDownButtonUpAction().perform(SHORT_PRESS);
                        return null;
                    }));
                }
                start.countDown();
                for (Future<?> release : releases) {
                    release.get();
                }

                assertEquals("round " + i, Collections.singletonList("blind"), louvers.commands);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static class NoIndicator implements ActorListener {
        @Override
        public void onAction(IReadableOnOff source, Object actionData) {
        }

        @Override
        public void addSource(IReadableOnOff source) {
        }
    }

    /**
     * Records the commands; a movement started by a command never ends on its own.
     */
    private static class FakeLouversController implements LouversController {
        final List<String> commands = Collections.synchronizedList(new ArrayList<>());
        volatile Activity activity = Activity.stopped;

        void reset() {
            commands.clear();
            activity = Activity.stopped;
        }

        private void command(String name, Activity newActivity) {
            commands.add(name);
            activity = newActivity;
        }

        @Override
        public String getId() {
            return "lv";
        }

        @Override
        public String getLabel() {
            return "Louvers";
        }

        @Override
        public Activity getActivity() {
            return activity;
        }

        @Override
        public boolean isUp() {
            return false;
        }

        @Override
        public boolean isDown() {
            return false;
        }

        @Override
        public double getPosition() {
            return -1;
        }

        @Override
        public double getOffset() {
            return -1;
        }

        @Override
        public int getRemainingDownMs() {
            return 0;
        }

        @Override
        public void up() {
            command("up", Activity.movingUp);
        }

        @Override
        public void blind() {
            command("blind", Activity.movingDown);
        }

        @Override
        public void blind(int startDelayMs) {
            command("blind " + startDelayMs, Activity.movingDown);
        }

        @Override
        public void outshine(double offset) {
            command("outshine " + offset, Activity.movingDown);
        }

        @Override
        public void outshine(double offset, int startDelayMs) {
            command("outshine " + offset + " " + startDelayMs, Activity.movingDown);
        }

        @Override
        public void tuneDown() {
            command("tuneDown", Activity.movingDown);
        }

        @Override
        public void stop() {
            command("stop", Activity.stopped);
        }
    }
}
