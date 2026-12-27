package org.chuma.homecontroller.extensions.external.garage;

import java.util.function.LongSupplier;

import org.slf4j.Logger;

import org.chuma.homecontroller.controller.actor.IOnOffActor;
import org.chuma.homecontroller.controller.controller.Activity;

/**
 * Garage door driven by one relay: each pulse is a step of the drive (move, stop, move the other way). The two end
 * contacts tell the end positions; between them the position is estimated from the time of the movement.
 */
public class GarageManager {
    /** Travel between the end contacts in ms, measured in the log of the house. */
    public static final int OPENING_MS = 13_800;
    public static final int CLOSING_MS = 21_900;
    /** A movement that takes this much longer than its travel has failed and the position is unknown. */
    static final int TIMEOUT_RESERVE_MS = 5_000;
    /** An end contact lets go at most this long after the pulse (measured: 0.6 s closing, 1.1 s opening). */
    static final int START_TIMEOUT_MS = 3_000;
    static final int PULSE_ON_MS = 250;
    static final int PULSE_OFF_MS = 300;
    static final double POSITION_OPEN = 0;
    static final double POSITION_CLOSED = 1;
    static final double POSITION_UNKNOWN = -1;
    // a moving door is never shown at an end position, only the contact tells that
    private static final double MOVING_POSITION_MARGIN = 0.03;
    static Logger log = org.slf4j.LoggerFactory.getLogger(GarageManager.class.getName());

    private final IOnOffActor pulseActor;
    private final int openingMs;
    private final int closingMs;
    private final LongSupplier clock;
    // only one command sends its pulses at a time; the state lock is free meanwhile
    private final Object commandLock = new Object();

    State state = State.UNKNOWN;
    PreviousMove previousMove = PreviousMove.UNKNOWN;
    // 0 = open, 1 = closed, -1 = unknown; of a moving door the position at moveStart
    private double position = POSITION_UNKNOWN;
    private long moveStart;
    private boolean openContact;
    private boolean closedContact;
    private boolean contactsKnown;

    public GarageManager(IOnOffActor pulseActor) {
        // a clock that a time synchronization cannot move
        this(pulseActor, OPENING_MS, CLOSING_MS, () -> System.nanoTime() / 1_000_000);
    }

    GarageManager(IOnOffActor pulseActor, int openingMs, int closingMs, LongSupplier clock) {
        this.pulseActor = pulseActor;
        this.openingMs = openingMs;
        this.closingMs = closingMs;
        this.clock = clock;
    }

    /** State, position and activity of one moment. */
    public record Status(State state, double position, Activity activity) {
    }

    public synchronized Status getStatus() {
        long now = clock.getAsLong();
        refresh(now);
        return new Status(state, positionAt(now), activity());
    }

    public synchronized State getState() {
        refresh(clock.getAsLong());
        return state;
    }

    /**
     * @return 0 = open, 1 = closed, -1 = unknown
     */
    public synchronized double getPosition() {
        long now = clock.getAsLong();
        refresh(now);
        return positionAt(now);
    }

    public synchronized Activity getActivity() {
        refresh(clock.getAsLong());
        return activity();
    }

    private Activity activity() {
        return switch (state) {
            case OPENING -> Activity.movingUp;
            case CLOSING -> Activity.movingDown;
            default -> Activity.stopped;
        };
    }

    /**
     * @return false until the state of the end contacts is known; a node reports only the changes of its pins
     */
    public synchronized boolean isContactsKnown() {
        return contactsKnown;
    }

    void doPulse(int count) {
        log.debug("doPulse({})", count);
        try {
            for (int i = 0; i < count; i++) {
                pulseActor.switchOn(null);
                Thread.sleep(PULSE_ON_MS);
                pulseActor.switchOff(null);
                Thread.sleep(PULSE_OFF_MS);
            }
        } catch (InterruptedException e) {
            pulseActor.switchOff(null);
            Thread.currentThread().interrupt();
        }
    }

    public enum State {
        UNKNOWN, OPEN, CLOSED, OPENING, CLOSING, STOPPED;
    }

    public enum PreviousMove {
        UNKNOWN, OPENING, CLOSING;
    }

    /**
     * Opens the door; stops it when it is already opening. Ignored, as every command, while the door starts from
     * an end position: a pulse sent before the door has left would be a step of the drive nobody can see.
     */
    public void open() {
        synchronized (commandLock) {
            doPulse(planMove(State.OPENING));
        }
    }

    /** Closes the door; stops it when it is already closing. */
    public void close() {
        synchronized (commandLock) {
            doPulse(planMove(State.CLOSING));
        }
    }

    /** One step of the drive, as the remote control does it. */
    public void pulse() {
        synchronized (commandLock) {
            doPulse(planPulse());
        }
    }

    /**
     * Sets the state the pulses will lead to.
     *
     * @param direction OPENING or CLOSING
     * @return number of pulses to send
     */
    private synchronized int planMove(State direction) {
        long now = clock.getAsLong();
        refresh(now);
        State target = (direction == State.OPENING) ? State.OPEN : State.CLOSED;
        State opposite = (direction == State.OPENING) ? State.CLOSING : State.OPENING;
        PreviousMove sameMove = (direction == State.OPENING) ? PreviousMove.OPENING : PreviousMove.CLOSING;
        int pulses;
        if (state == target || isWaitingForStart()) {
            pulses = 0;
        } else if (state == direction) {
            stop(now);
            pulses = 1;
        } else if (state == opposite) {
            // stop, then the other way
            pulses = 2;
            startMove(direction, now, pulses);
        } else if (state == State.STOPPED) {
            // a stopped drive goes on in the other direction than before
            pulses = (previousMove == sameMove) ? 3 : 1;
            startMove(direction, now, pulses);
        } else if (state == State.UNKNOWN) {
            pulses = 1;
        } else {
            // at the other end: the contact starts the clock when it lets go
            state = direction;
            moveStart = now;
            pulses = 1;
        }
        log.debug("{}: {} pulse(s), state={}", (direction == State.OPENING) ? "open" : "close", pulses, state);
        return pulses;
    }

    private synchronized int planPulse() {
        long now = clock.getAsLong();
        refresh(now);
        if (isWaitingForStart()) {
            log.debug("pulse: ignored, the door is starting");
            return 0;
        }
        switch (state) {
            case OPEN -> {
                state = State.CLOSING;
                moveStart = now;
            }
            case CLOSED -> {
                state = State.OPENING;
                moveStart = now;
            }
            case OPENING, CLOSING -> stop(now);
            case STOPPED -> {
                if (previousMove == PreviousMove.OPENING) {
                    startMove(State.CLOSING, now, 1);
                } else if (previousMove == PreviousMove.CLOSING) {
                    startMove(State.OPENING, now, 1);
                }
            }
            case UNKNOWN -> {
            }
        }
        log.debug("pulse: state={}", state);
        return 1;
    }

    private void startMove(State direction, long now, int pulses) {
        position = positionAt(now);
        state = direction;
        // the last pulse starts the movement
        moveStart = now + (long)(pulses - 1) * (PULSE_ON_MS + PULSE_OFF_MS);
    }

    private void stop(long now) {
        position = positionAt(now);
        previousMove = (state == State.OPENING) ? PreviousMove.OPENING : PreviousMove.CLOSING;
        state = State.STOPPED;
    }

    /** A command sent the door from an end position and its contact has not let go yet. */
    private boolean isWaitingForStart() {
        return (state == State.OPENING && closedContact) || (state == State.CLOSING && openContact);
    }

    private double positionAt(long now) {
        if (state != State.OPENING && state != State.CLOSING) {
            return (state == State.UNKNOWN) ? POSITION_UNKNOWN : position;
        }
        if (isWaitingForStart()) {
            return position;
        }
        double elapsed = Math.max(0, now - moveStart);
        double current = (state == State.OPENING) ? position - elapsed / openingMs : position + elapsed / closingMs;
        return Math.min(POSITION_CLOSED - MOVING_POSITION_MARGIN, Math.max(POSITION_OPEN + MOVING_POSITION_MARGIN, current));
    }

    /** Ends a movement that did not start or did not reach its end in time. */
    private void refresh(long now) {
        if (state != State.OPENING && state != State.CLOSING) {
            return;
        }
        if (isWaitingForStart()) {
            if (now - moveStart > START_TIMEOUT_MS) {
                log.warn("Garage door did not start {}", state);
                state = (state == State.OPENING) ? State.CLOSED : State.OPEN;
            }
            return;
        }
        double travel = (state == State.OPENING) ? position * openingMs : (POSITION_CLOSED - position) * closingMs;
        if (now - moveStart > travel + TIMEOUT_RESERVE_MS) {
            log.warn("Garage door {} did not reach the end in time, its position is unknown", state);
            state = State.UNKNOWN;
            previousMove = PreviousMove.UNKNOWN;
            position = POSITION_UNKNOWN;
        }
    }

    public void onOpenContactPressed() {
        onContact(true, true);
    }

    public void onOpenContactReleased() {
        onContact(true, false);
    }

    public void onClosedContactPressed() {
        onContact(false, true);
    }

    public void onClosedContactReleased() {
        onContact(false, false);
    }

    private void onContact(boolean open, boolean pressed) {
        long now = clock.getAsLong();
        synchronized (this) {
            contactsKnown = true;
            if (open) {
                openContact = pressed;
            } else {
                closedContact = pressed;
            }
            if (pressed) {
                // the door is at one end only, also when the release of the other contact got lost
                openContact = open;
                closedContact = !open;
            }
            position = open ? POSITION_OPEN : POSITION_CLOSED;
            if (pressed) {
                state = open ? State.OPEN : State.CLOSED;
            } else {
                state = open ? State.CLOSING : State.OPENING;
                moveStart = now;
            }
            log.debug("{} contact {}, state={}", open ? "open" : "closed", pressed ? "pressed" : "released", state);
        }
    }

    /**
     * Takes over the state of the end contacts read from the node. It is no event: it sets the state only while
     * the contacts have not reported anything.
     */
    public synchronized void setContacts(boolean openContactPressed, boolean closedContactPressed) {
        if (contactsKnown) {
            return;
        }
        contactsKnown = true;
        openContact = openContactPressed;
        closedContact = closedContactPressed;
        if (state == State.UNKNOWN && openContactPressed != closedContactPressed) {
            state = openContactPressed ? State.OPEN : State.CLOSED;
            position = openContactPressed ? POSITION_OPEN : POSITION_CLOSED;
        }
        log.info("Garage contacts read: open={}, closed={}, state={}", openContactPressed, closedContactPressed, state);
    }
}
