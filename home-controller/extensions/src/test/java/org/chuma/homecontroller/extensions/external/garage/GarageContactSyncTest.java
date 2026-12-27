package org.chuma.homecontroller.extensions.external.garage;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.chuma.homecontroller.extensions.external.garage.GarageManager.State;

public class GarageContactSyncTest {
    private final GarageManager garageManager = new GarageManager(null);
    private final AtomicInteger reads = new AtomicInteger();

    private GarageContactSync.Contact contact(Boolean... answers) {
        AtomicInteger index = new AtomicInteger();
        return () -> {
            reads.incrementAndGet();
            return answers[Math.min(index.getAndIncrement(), answers.length - 1)];
        };
    }

    @Test
    public void readContactsSetTheState() throws Exception {
        new GarageContactSync(garageManager, contact(false), contact(true)).run(3, 0);
        assertEquals(State.CLOSED, garageManager.getState());
        assertEquals(2, reads.get());
    }

    @Test
    public void asksAgainUntilTheNodeAnswers() throws Exception {
        new GarageContactSync(garageManager, contact(null, null, true), contact(false)).run(5, 0);
        assertEquals(State.OPEN, garageManager.getState());
        // an attempt without an answer reads one contact only
        assertEquals(4, reads.get());
    }

    @Test
    public void failedReadIsTriedAgain() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        GarageContactSync.Contact failingOnce = () -> {
            if (calls.getAndIncrement() == 0) {
                throw new IOException("no answer");
            }
            return false;
        };
        new GarageContactSync(garageManager, failingOnce, contact(true)).run(3, 0);
        assertEquals(State.CLOSED, garageManager.getState());
    }

    @Test
    public void givesUpAfterTheAttempts() throws Exception {
        new GarageContactSync(garageManager, contact((Boolean)null), contact((Boolean)null)).run(3, 0);
        assertEquals(State.UNKNOWN, garageManager.getState());
        assertFalse(garageManager.isContactsKnown());
        assertEquals(3, reads.get());
    }

    @Test
    public void doesNotReadOnceAContactReported() throws Exception {
        garageManager.onOpenContactPressed();
        new GarageContactSync(garageManager, contact(false), contact(true)).run(3, 0);
        assertEquals(State.OPEN, garageManager.getState());
        assertEquals(0, reads.get());
    }
}
