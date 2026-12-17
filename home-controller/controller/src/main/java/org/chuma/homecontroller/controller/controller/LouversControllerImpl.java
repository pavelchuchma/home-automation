package org.chuma.homecontroller.controller.controller;

import java.util.function.IntSupplier;

import org.apache.commons.lang3.Validate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.base.node.OutputNodePin;
import org.chuma.homecontroller.controller.actor.IOnOffActor;
import org.chuma.homecontroller.controller.actor.OnOffActor;
import org.chuma.homecontroller.controller.persistence.StateMap;

public class LouversControllerImpl implements LouversController {
    public static final double UP_POSITION_RESERVE = 0.08;
    static Logger log = LoggerFactory.getLogger(LouversControllerImpl.class.getName());
    LouversPosition louversPosition;
    IOnOffActor upActor;
    IOnOffActor downActor;
    String id;
    String name;
    // initialization necessary due to optimized stop()
    Object actionData = new Object();

    public LouversControllerImpl(String id, String name, IOnOffActor upActor, IOnOffActor downActor, int downPositionMs, int maxOffsetMs, StateMap stateMap) {
        init(id, name, upActor, downActor, downPositionMs, maxOffsetMs, stateMap);
    }

    public LouversControllerImpl(String id, String name, OutputNodePin relayUp, OutputNodePin relayDown, int downPositionMs, int maxOffsetMs, StateMap stateMap) {
        IOnOffActor upActor = new OnOffActor(name + " Up", "LABEL", relayUp);
        IOnOffActor downActor = new OnOffActor(name + " Down", "LABEL", relayDown);

        init(id, name, upActor, downActor, downPositionMs, maxOffsetMs, stateMap);
    }

    private void init(String id, String name, IOnOffActor upActor, IOnOffActor downActor, int downPositionMs, int maxOffsetMs, StateMap stateMap) {
        this.id = id;
        this.name = name;
        this.upActor = upActor;
        this.downActor = downActor;
        louversPosition = new LouversPosition(downPositionMs, maxOffsetMs, (int)(downPositionMs * UP_POSITION_RESERVE), id, stateMap);
    }

    @Override
    public String getLabel() {
        return name;
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public Activity getActivity() {
        return louversPosition.getActivity();
    }

    @Override
    public boolean isUp() {
        return louversPosition.getPosition() == 0;
    }

    @Override
    public boolean isDown() {
        return louversPosition.isDown();
    }

    @Override
    public double getPosition() {
        double pos = louversPosition.getPosition();
        return (pos >= 0) ? pos / louversPosition.position.maxPositionMs : -1;
    }

    @Override
    public double getOffset() {
        double offset = louversPosition.getOffset();
        return (offset >= 0) ? offset / louversPosition.offset.maxPositionMs : -1;
    }

    @Override
    public synchronized int getRemainingDownMs() {
        int positionMs = louversPosition.getPosition();
        int maxPositionMs = louversPosition.position.maxPositionMs;
        return (positionMs >= 0) ? maxPositionMs - positionMs : maxPositionMs;
    }

    @Override
    public void up() {
        log.debug("'{}': Up", name);
        setPosition(0, 0);
    }

    void setPosition(double position, double offset) {
        setPosition(position, offset, 0);
    }

    /**
     * @param position     value from interval <0;1>, where 0 stands for up and 1 for down
     * @param offset       value from interval <0;1>, where 0 stands for open and 1 for closed
     * @param startDelayMs time to stay stopped before the movement starts
     */
    void setPosition(double position, double offset, int startDelayMs) {
        Validate.inclusiveBetween(0d, 1d, position);
        Validate.inclusiveBetween(0d, 1d, offset);
        Validate.isTrue(startDelayMs >= 0, "Negative start delay: %d", startDelayMs);

        int desiredPositionMs = (int)(position * louversPosition.position.maxPositionMs);
        int desiredOffsetMs = (int)(offset * louversPosition.offset.maxPositionMs);
        log.debug("setPosition to: {} ms, offset: {} ms", desiredPositionMs, desiredOffsetMs);
        final Object aData = new Object();
        try {
            synchronized (this) {
                actionData = aData;
                notifyAll();
                if (startDelayMs > 0) {
                    waitForStart(startDelayMs, aData);
                }
                int currentPositionMs = louversPosition.getPosition();
                int currentOffsetMs = louversPosition.getOffset();

                while (currentPositionMs < 0 || currentOffsetMs < 0) {
                    log.debug(" finding current position first. Current position: {}, offset: {}", currentPositionMs, currentOffsetMs);
                    // position unknown, move to closer end
                    if (position > 0.5) {
                        // move down
                        moveImpl(downActor, upActor, louversPosition::startDown, true, aData);
                    } else {
                        // move up
                        moveImpl(upActor, downActor, louversPosition::startUp, true, aData);
                    }
                    currentPositionMs = louversPosition.getPosition();
                    currentOffsetMs = louversPosition.getOffset();
                }

                boolean needStopConflictingActor = true;
                int posMsDiff = desiredPositionMs - currentPositionMs;
                if (desiredPositionMs == 0 && currentPositionMs != 0) {
                    posMsDiff -= louversPosition.upReserve;
                }
                log.debug(" Before move: desiredPos: {}, currentPos: {}, diff: {}", desiredPositionMs, currentPositionMs, posMsDiff);
                if (Math.abs(posMsDiff) > louversPosition.position.maxPositionMs * 0.005
                        && (position != 1 || !louversPosition.isDown())) {
                    // position needs a correction
                    moveImpl(posMsDiff, aData, true);
                    currentPositionMs = louversPosition.getPosition();
                    needStopConflictingActor = false;
                    log.debug(" After move: desiredPos: {}, currentPos: {}, diff: {}", desiredPositionMs, currentPositionMs, desiredPositionMs - currentPositionMs);
                } else {
                    log.debug("  no position change needed");
                }

                currentOffsetMs = louversPosition.getOffset();
                int offMsDiff = desiredOffsetMs - currentOffsetMs;
                log.debug(" Before move: desiredOff: {}, currentOff: {}, diff: {}", desiredOffsetMs, currentOffsetMs, offMsDiff);

                if (Math.abs(offMsDiff) > louversPosition.offset.maxPositionMs * 0.025) {
                    // offset needs a correction
                    moveImpl(offMsDiff, aData, needStopConflictingActor);
                    currentOffsetMs = louversPosition.getOffset();
                    log.debug(" After move: desiredOff: {}, currentOff: {}, diff: {}", desiredOffsetMs, currentOffsetMs, desiredOffsetMs - currentOffsetMs);
                } else {
                    log.debug("  no offset change needed");
                }
                currentPositionMs = louversPosition.getPosition();
                log.debug(" after setPosition: {} (off: {})", currentPositionMs, currentOffsetMs);
            }
        } catch (ExternalModificationException e) {
            log.debug("External modification, exiting");
        } catch (Exception e) {
            log.error("Unexpected exception caught, invalidating position info", e);
            louversPosition.invalidate();
            throw e;
        }
    }

    /**
     * @param msDiff negative -> up, positive -> down
     */
    private void moveImpl(int msDiff, Object aData, boolean stopConflictingActor) throws ExternalModificationException {
        if (msDiff > 0) {
            // move down
            moveImpl(downActor, upActor, () -> {
                louversPosition.startDown();
                return msDiff;
            }, stopConflictingActor, aData);
        } else {
            // move up
            moveImpl(upActor, downActor, () -> {
                louversPosition.startUp();
                return -msDiff;
            }, stopConflictingActor, aData);
        }
    }

    /**
     * @param positionAction starts tracking the position and returns how long to move
     */
    private void moveImpl(IOnOffActor actor, IOnOffActor conflictingActor, IntSupplier positionAction, boolean stopConflictingActor, Object aData) throws ExternalModificationException {
        actionData = aData;
        if (stopConflictingActor) {
            if (!conflictingActor.switchOff(aData)) {
                throw new RuntimeException("Failed to stop actor '" + conflictingActor.getId() + "'");
            }
        } else {
            // not stopping, but verify last modification was done by me
            if (conflictingActor.getActionData() != aData) {
                throw new ExternalModificationException();
            }
            Validate.isTrue(!conflictingActor.isOn());
        }
        int moveMs = positionAction.getAsInt();
        long startTime = System.currentTimeMillis();
        if (moveMs > 0) {
            log.debug("{} switching on actor '{}' for {} ms", name, actor.getId(), moveMs);
            actor.switchOn(aData);
            // switching on takes a round trip to the node, which already counts into the movement
            int remainingMs = moveMs - (int)(System.currentTimeMillis() - startTime);
            log.debug("{} waiting on actor '{}' for {} ms", name, actor.getId(), remainingMs);
            wait(actor, aData, remainingMs);
            log.debug("done, switching actor '{}' off", actor.getId());
        }
        louversPosition.stop();
        if (!actor.switchOff(aData)) {
            throw new RuntimeException("Failed to stop actor '" + actor.getId() + "'");
        }
    }

    /**
     * Stops the louvers and waits; a command coming meanwhile ends the wait by an exception.
     */
    private void waitForStart(int delayMs, Object aData) throws ExternalModificationException {
        log.debug("{} waiting {} ms before start", name, delayMs);
        louversPosition.stop();
        for (IOnOffActor actor : new IOnOffActor[]{upActor, downActor}) {
            if (actor.isOn() && !actor.switchOff(aData)) {
                throw new RuntimeException("Failed to stop actor '" + actor.getId() + "'");
            }
        }
        long deadline = System.currentTimeMillis() + delayMs;
        long remainingMs;
        while ((remainingMs = deadline - System.currentTimeMillis()) > 0) {
            try {
                this.wait(remainingMs);
            } catch (InterruptedException e) {
                throw new ExternalModificationException();
            }
            if (actionData != aData) {
                log.debug("Modified by another thread, exiting");
                throw new ExternalModificationException();
            }
        }
    }

    private void wait(IOnOffActor actor, Object aData, int ms) throws ExternalModificationException {
        try {
            if (ms > 0) {
                this.wait(ms);
            }
            if (actionData != aData || actor.getActionData() != aData) {
                log.debug("Modified by another thread, exiting");
                throw new ExternalModificationException();
            }
        } catch (InterruptedException e) {
            throw new ExternalModificationException();
        }
    }

    @Override
    public void blind() {
        blind(0);
    }

    @Override
    public synchronized void blind(int startDelayMs) {
        log.debug("'{}': Blind, delay {} ms", name, startDelayMs);
        setPosition(1, 1, startDelayMs);
    }

    @Override
    public void outshine(double offset) {
        outshine(offset, 0);
    }

    @Override
    public synchronized void outshine(double offset, int startDelayMs) {
        log.debug("'{}': Outshine {}, delay {} ms", name, offset, startDelayMs);
        setPosition(1, offset, startDelayMs);
    }

    @Override
    public synchronized void tuneDown() {
        log.debug("'{}': Tune down", name);
        if (!isDownAndClosed()) {
            setPosition(1, 1);
            return;
        }
        final Object aData = new Object();
        actionData = aData;
        notifyAll();
        try {
            // the position is clamped at the bottom, so the estimate stays there
            moveImpl(downActor, upActor, () -> {
                louversPosition.startDown();
                return louversPosition.offset.maxPositionMs;
            }, true, aData);
        } catch (ExternalModificationException e) {
            log.debug("External modification, exiting");
        } catch (Exception e) {
            log.error("Unexpected exception caught, invalidating position info", e);
            louversPosition.invalidate();
            throw e;
        }
    }

    /**
     * @return true if {@link #blind()} would not move the louvers
     */
    private boolean isDownAndClosed() {
        int offsetMs = louversPosition.getOffset();
        int maxOffsetMs = louversPosition.offset.maxPositionMs;
        return louversPosition.isDown() && offsetMs >= 0 && maxOffsetMs - offsetMs <= maxOffsetMs * 0.025;
    }

    @Override
    public void stop() {
        log.debug("'{}': Stop", name);
        synchronized (this) {
            louversPosition.stop();
            Object stopData = new Object();
            stopActorIfNecessary(upActor, stopData);
            stopActorIfNecessary(downActor, stopData);
            actionData = stopData;
            notifyAll();
        }
    }

    private void stopActorIfNecessary(IOnOffActor actor, Object stopData) {
        if (actor.getActionData() != actionData || actor.isOn()) {
            if (!actor.switchOff(stopData)) {
                throw new RuntimeException("Failed to stop actor " + actor);
            }
        }
    }

    private static class ExternalModificationException extends Exception {
    }
}