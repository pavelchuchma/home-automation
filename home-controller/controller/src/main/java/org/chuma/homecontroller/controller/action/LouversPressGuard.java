package org.chuma.homecontroller.controller.action;

import java.util.function.LongSupplier;

/**
 * Makes buttons held together act as one press. It is shared by all action groups of one louvers
 * controller: the first released button gives the command, a button that was already down at that
 * moment gives none.
 */
public class LouversPressGuard {
    private final LongSupplier clock;
    private long lastCommandTime = Long.MIN_VALUE;

    public LouversPressGuard() {
        this(System::currentTimeMillis);
    }

    LouversPressGuard(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * @param buttonDownDurationMs how long the just released button was down
     * @return true if the release may give a command
     */
    public synchronized boolean tryCommand(int buttonDownDurationMs) {
        long now = clock.getAsLong();
        if (now - buttonDownDurationMs < lastCommandTime) {
            return false;
        }
        lastCommandTime = now;
        return true;
    }
}
