package org.chuma.homecontroller.controller.controller;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.ObjIntConsumer;

import org.apache.commons.lang3.Validate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Louvers of different heights with a common bottom level, driven as one.
 * <p>
 * On the way down a member starts when the bottom edge of the highest one gets to its level, so all of them
 * go with a common bottom edge and arrive together. The way up starts at once for all members.
 */
public class LouversGroupController implements LouversController {
    /**
     * Shorter delays are dropped, they would only stop and start again louvers that already move together.
     */
    static final int MIN_START_DELAY_MS = 100;
    static Logger log = LoggerFactory.getLogger(LouversGroupController.class.getName());
    private final String id;
    private final String name;
    private final List<LouversController> members;
    // a member call blocks until its movement ends and only a newer call ends it sooner, so a bounded pool would deadlock
    private final ExecutorService executor = Executors.newCachedThreadPool();

    public LouversGroupController(String id, String name, LouversController... members) {
        Validate.notEmpty(members, "Louvers group '%s' has no members", id);
        this.id = id;
        this.name = name;
        this.members = Arrays.asList(members);
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public String getLabel() {
        return name;
    }

    @Override
    public Activity getActivity() {
        Activity activity = Activity.stopped;
        for (LouversController member : members) {
            Activity memberActivity = member.getActivity();
            if (memberActivity == Activity.movingDown) {
                return Activity.movingDown;
            }
            if (memberActivity == Activity.movingUp) {
                activity = Activity.movingUp;
            }
        }
        return activity;
    }

    @Override
    public boolean isUp() {
        return members.stream().allMatch(LouversController::isUp);
    }

    @Override
    public boolean isDown() {
        return members.stream().allMatch(LouversController::isDown);
    }

    @Override
    public double getPosition() {
        return average(members.stream().mapToDouble(LouversController::getPosition).toArray());
    }

    @Override
    public double getOffset() {
        return average(members.stream().mapToDouble(LouversController::getOffset).toArray());
    }

    /**
     * @return -1 (unknown) if any of the values is unknown
     */
    private static double average(double[] values) {
        double sum = 0;
        for (double value : values) {
            if (value < 0) {
                return -1;
            }
            sum += value;
        }
        return sum / values.length;
    }

    @Override
    public int getRemainingDownMs() {
        return members.stream().mapToInt(LouversController::getRemainingDownMs).max().orElse(0);
    }

    @Override
    public void up() {
        log.debug("'{}': Up", name);
        List<Runnable> calls = new ArrayList<>();
        for (LouversController member : members) {
            calls.add(member::up);
        }
        runAll(calls);
    }

    @Override
    public void blind() {
        blind(0);
    }

    @Override
    public void blind(int startDelayMs) {
        log.debug("'{}': Blind", name);
        moveDown(startDelayMs, LouversController::blind);
    }

    @Override
    public void outshine(double offset) {
        outshine(offset, 0);
    }

    @Override
    public void outshine(double offset, int startDelayMs) {
        log.debug("'{}': Outshine {}", name, offset);
        moveDown(startDelayMs, (member, delayMs) -> member.outshine(offset, delayMs));
    }

    /**
     * Members that are all down only close their slats or move on below the estimate, so they need no common
     * bottom edge; otherwise as {@link #blind()}.
     */
    @Override
    public void tuneDown() {
        log.debug("'{}': Tune down", name);
        if (isDown()) {
            List<Runnable> calls = new ArrayList<>();
            for (LouversController member : members) {
                calls.add(member::tuneDown);
            }
            runAll(calls);
        } else {
            blind();
        }
    }

    @Override
    public void stop() {
        log.debug("'{}': Stop", name);
        members.forEach(LouversController::stop);
    }

    private void moveDown(int startDelayMs, ObjIntConsumer<LouversController> action) {
        int[] remainingMs = new int[members.size()];
        int maxRemainingMs = 0;
        for (int i = 0; i < remainingMs.length; i++) {
            remainingMs[i] = members.get(i).getRemainingDownMs();
            maxRemainingMs = Math.max(maxRemainingMs, remainingMs[i]);
        }

        List<Runnable> calls = new ArrayList<>();
        for (int i = 0; i < remainingMs.length; i++) {
            LouversController member = members.get(i);
            int levelDelayMs = maxRemainingMs - remainingMs[i];
            int delayMs = startDelayMs + ((levelDelayMs >= MIN_START_DELAY_MS) ? levelDelayMs : 0);
            log.debug("  '{}': {} ms to down position, start in {} ms", member.getLabel(), remainingMs[i], delayMs);
            calls.add(() -> action.accept(member, delayMs));
        }
        runAll(calls);
    }

    /**
     * Runs the calls in parallel and waits for all of them, as a call of a single controller does.
     */
    private void runAll(List<Runnable> calls) {
        List<Future<?>> futures = new ArrayList<>();
        for (Runnable call : calls) {
            futures.add(executor.submit(call));
        }
        RuntimeException failure = null;
        for (Future<?> future : futures) {
            try {
                future.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (ExecutionException e) {
                log.error("Member of louvers group '" + name + "' failed", e.getCause());
                if (failure == null) {
                    failure = new RuntimeException("Member of louvers group '" + name + "' failed", e.getCause());
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
