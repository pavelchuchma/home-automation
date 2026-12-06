package org.chuma.homecontroller.extensions.external.tablet;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.controller.action.Action;
import org.chuma.homecontroller.controller.action.GenericCodeAction;

/**
 * Decides whether the wall tablet shows the door camera. The view is on while one of its parts holds: a ring of
 * the door bell, movement in front of the entrance, or the door opener pressed in the view. Activity in the
 * vestibule and the Home button mute the entrance PIR, so somebody who leaves the house does not start a view.
 * <p>
 * The end of the view is timed here, never by the page; the {@link Listener} gets every change of the state. When
 * the {@link Screen} has to wake the tablet first, the times of the view run from the end of the wake.
 * <p>
 * The inputs only queue the work; the state is used on the controller's own thread only.
 */
public class DoorCameraController {
    static Logger log = LoggerFactory.getLogger(DoorCameraController.class.getName());

    // a wake that reports no end counts as finished after this time, so a view cannot stay on for ever
    static final Duration WAKE_TIMEOUT = Duration.ofMinutes(5);

    /**
     * @param ringTime the view lasts this long after the last ring
     * @param motionTail the view lasts this long after the end of the movement
     * @param openTime the view lasts this long after the door opener was pressed
     * @param mute the entrance PIR is ignored for this long after an activity in the vestibule or after Home
     * @param motionLimit a view held by the movement alone ends after this time
     * @param motionQuiet after the limit, the entrance PIR starts a view again only when it was inactive this long
     */
    public record Config(Duration ringTime, Duration motionTail, Duration openTime, Duration mute,
                         Duration motionLimit, Duration motionQuiet) {
    }

    public enum Reason {
        RING("ring"), MOVEMENT("movement"), DOOR_OPENER("door opener");

        private final String label;

        Reason(String label) {
            this.label = label;
        }
    }

    /**
     * @param show whether the camera is shown
     * @param reason the part that holds the view (a ring before movement before the door opener); null when hidden
     */
    public record State(boolean show, Reason reason) {
        static final State HIDDEN = new State(false, null);
    }

    /** The screen of the tablet, told about a view so it can wake for it and go dark again after it. */
    public interface Screen {
        /**
         * @param alsoInQuietHours wake the screen in the quiet hours too
         * @param wakeFinished called when the screen is ready for the view: it was on already, or the wake started
         *         by this call ended, whatever its result
         * @return true when the screen is being checked or woken and {@code wakeFinished} will be called
         */
        boolean doorViewStarted(boolean alsoInQuietHours, Runnable wakeFinished);

        void doorViewEnded();
    }

    public interface Listener {
        void changed(State state);
    }

    private final Config config;
    private final Screen screen;
    private final Clock clock;
    private volatile Listener listener;
    private volatile State state = State.HIDDEN;
    // the fields below are used on the executor thread only
    private Instant ringUntil;
    private Instant openUntil;
    // start of the movement part; null = no movement part
    private Instant motionStart;
    private boolean pirActive;
    private Instant pirInactiveSince;
    private Instant mutedUntil;
    // the last movement part ran into the limit
    private boolean limitHit;
    private boolean waking;
    private Instant wakingSince;
    // the screen was told about the current view
    private boolean screenNotified;
    private Instant shownSince;
    private String endReason;
    private ScheduledExecutorService executor;
    private ScheduledFuture<?> nextEvaluation;

    /**
     * @param screen null = no screen control
     */
    public DoorCameraController(Config config, Screen screen, Clock clock) {
        this.config = config;
        this.screen = screen;
        this.clock = clock;
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "DoorCameraController"));
        log.info("Door camera control started, view for {} s after a ring, {} s after movement",
                config.ringTime().toSeconds(), config.motionTail().toSeconds());
    }

    public synchronized void stop() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
            nextEvaluation = null;
        }
    }

    /** For the buttons of the door bell. */
    public Action getRingAction() {
        return new GenericCodeAction(t -> ring(), "doorCameraRing");
    }

    /** For the PIR in front of the entrance; one action for each edge. */
    public Action getEntranceMotionAction(boolean active) {
        return new GenericCodeAction(t -> entranceMotion(active), active ? "doorCameraMotionOn" : "doorCameraMotionOff");
    }

    /** For the PIRs of the vestibule, on both edges. */
    public Action getVestibuleAction() {
        return new GenericCodeAction(t -> vestibuleActivity(), "doorCameraVestibule");
    }

    public void ring() {
        submit("ring", this::handleRing);
    }

    public void entranceMotion(boolean active) {
        submit("entrance motion", () -> handleEntranceMotion(active));
    }

    public void vestibuleActivity() {
        submit("vestibule activity", this::handleVestibule);
    }

    /** The Home button of the camera view. */
    public void home() {
        submit("home", this::handleHome);
    }

    /** The door opener was pressed in the camera view. */
    public void doorOpened() {
        submit("door opener", this::handleDoorOpened);
    }

    public State getState() {
        return state;
    }

    /** Runs the task on the controller's thread and schedules the evaluation at the moment the task returns. */
    private synchronized void submit(String what, Supplier<Instant> task) {
        if (executor != null) {
            executor.execute(() -> run(what, task));
        }
    }

    private void run(String what, Supplier<Instant> task) {
        try {
            schedule(task.get());
        } catch (Exception e) {
            log.error("Door camera control: {} failed", what, e);
        }
    }

    private synchronized void schedule(Instant next) {
        if (nextEvaluation != null) {
            nextEvaluation.cancel(false);
            nextEvaluation = null;
        }
        if (next == null || executor == null) {
            return;
        }
        long delay = Math.max(0, Duration.between(clock.instant(), next).toNanos());
        nextEvaluation = executor.schedule(() -> run("evaluation", this::evaluate), delay, TimeUnit.NANOSECONDS);
    }

    Instant handleRing() {
        ringUntil = clock.instant().plus(config.ringTime());
        askScreen(true);
        return evaluate();
    }

    Instant handleEntranceMotion(boolean active) {
        Instant now = clock.instant();
        if (!active) {
            if (pirActive) {
                pirActive = false;
                pirInactiveSince = now;
            }
            return evaluate();
        }
        boolean quietBefore = !pirActive && pirInactiveSince != null
                && !now.isBefore(pirInactiveSince.plus(config.motionQuiet()));
        pirActive = true;
        if (motionStart == null) {
            if (isMuted(now)) {
                log.debug("Door camera: movement ignored, the entrance PIR is muted");
            } else if (limitHit && !quietBefore) {
                log.debug("Door camera: movement ignored, too soon after a view that ran into the limit");
            } else {
                motionStart = now;
                limitHit = false;
                askScreen(false);
            }
        }
        return evaluate();
    }

    Instant handleVestibule() {
        mute();
        return evaluate();
    }

    Instant handleHome() {
        if (ringUntil != null || openUntil != null || motionStart != null) {
            ringUntil = null;
            openUntil = null;
            motionStart = null;
            endReason = "home";
        }
        mute();
        return evaluate();
    }

    Instant handleDoorOpened() {
        openUntil = clock.instant().plus(config.openTime());
        return evaluate();
    }

    Instant handleWakeFinished() {
        if (waking) {
            wakeFinished(clock.instant());
        }
        return evaluate();
    }

    private void mute() {
        mutedUntil = clock.instant().plus(config.mute());
        log.debug("Door camera: entrance PIR muted for {} s", config.mute().toSeconds());
    }

    private boolean isMuted(Instant now) {
        return mutedUntil != null && now.isBefore(mutedUntil);
    }

    /** A ring asks for a wake in the quiet hours too, movement does not. */
    private void askScreen(boolean alsoInQuietHours) {
        if (screen == null || waking) {
            return;
        }
        screenNotified = true;
        try {
            if (screen.doorViewStarted(alsoInQuietHours, () -> submit("wake finished", this::handleWakeFinished))) {
                waking = true;
                wakingSince = clock.instant();
                log.debug("Door camera: waiting for the tablet screen");
            }
        } catch (RuntimeException e) {
            log.error("Door camera control: the screen failed at the start of the view", e);
        }
    }

    /** The times of the view start again, as nobody saw the camera during the wake. */
    private void wakeFinished(Instant now) {
        waking = false;
        if (ringUntil != null) {
            ringUntil = now.plus(config.ringTime());
        }
        if (openUntil != null) {
            openUntil = now.plus(config.openTime());
        }
        if (motionStart != null) {
            motionStart = now;
            if (!pirActive) {
                pirInactiveSince = now;
            }
        }
    }

    /**
     * Ends the parts whose time is over, and reports a changed state to the listener and the screen.
     *
     * @return the moment of the next evaluation, null when nothing is to end
     */
    Instant evaluate() {
        Instant now = clock.instant();
        if (waking && !now.isBefore(wakingSince.plus(WAKE_TIMEOUT))) {
            log.warn("Door camera: the wake of the tablet reported no end in {} min", WAKE_TIMEOUT.toMinutes());
            wakeFinished(now);
        }
        if (motionStart != null && isMuted(now)) {
            motionStart = null;
            endReason = "muted";
        }
        // no part ends by its time during a wake
        if (!waking) {
            if (ringUntil != null && !now.isBefore(ringUntil)) {
                ringUntil = null;
                endReason = "timeout";
            }
            if (openUntil != null && !now.isBefore(openUntil)) {
                openUntil = null;
                endReason = "timeout";
            }
            if (motionStart != null) {
                if (!now.isBefore(motionStart.plus(config.motionLimit()))) {
                    motionStart = null;
                    limitHit = true;
                    endReason = "limit";
                } else if (!pirActive && !now.isBefore(pirInactiveSince.plus(config.motionTail()))) {
                    motionStart = null;
                    endReason = "timeout";
                }
            }
        }
        publish(now);
        return nextMoment();
    }

    private void publish(Instant now) {
        State newState = currentState();
        State oldState = state;
        if (newState.equals(oldState)) {
            return;
        }
        state = newState;
        if (!newState.show()) {
            log.info("Door camera hidden after {} s ({})", Duration.between(shownSince, now).toSeconds(), endReason);
        } else if (!oldState.show()) {
            shownSince = now;
            log.info("Door camera shown ({})", newState.reason().label);
        }
        Listener currentListener = listener;
        if (currentListener != null) {
            try {
                currentListener.changed(newState);
            } catch (RuntimeException e) {
                log.error("Door camera control: the listener failed", e);
            }
        }
        if (!newState.show()) {
            waking = false;
            if (screenNotified) {
                screenNotified = false;
                try {
                    screen.doorViewEnded();
                } catch (RuntimeException e) {
                    log.error("Door camera control: the screen failed at the end of the view", e);
                }
            }
        }
    }

    private State currentState() {
        if (ringUntil != null) {
            return new State(true, Reason.RING);
        }
        if (motionStart != null) {
            return new State(true, Reason.MOVEMENT);
        }
        if (openUntil != null) {
            return new State(true, Reason.DOOR_OPENER);
        }
        return State.HIDDEN;
    }

    private Instant nextMoment() {
        if (waking) {
            return wakingSince.plus(WAKE_TIMEOUT);
        }
        Instant next = earlier(ringUntil, openUntil);
        if (motionStart != null) {
            next = earlier(next, motionStart.plus(config.motionLimit()));
            if (!pirActive) {
                next = earlier(next, pirInactiveSince.plus(config.motionTail()));
            }
        }
        return next;
    }

    private static Instant earlier(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        return (b == null || a.isBefore(b)) ? a : b;
    }
}
