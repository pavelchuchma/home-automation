package org.chuma.homecontroller.extensions.external.garage;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads the end contacts of the garage door after the start of the application. A node reports only the changes
 * of its pins, so without the read the door stays unknown until it moves.
 */
public class GarageContactSync {
    static final int ATTEMPTS = 10;
    static final int ATTEMPT_PERIOD_MS = 20_000;
    private static final Logger log = LoggerFactory.getLogger(GarageContactSync.class);

    private final GarageManager garageManager;
    private final Contact openContact;
    private final Contact closedContact;

    public interface Contact {
        /**
         * @return whether the contact is pressed, null when the node did not answer
         */
        Boolean isPressed() throws IOException;
    }

    public GarageContactSync(GarageManager garageManager, Contact openContact, Contact closedContact) {
        this.garageManager = garageManager;
        this.openContact = openContact;
        this.closedContact = closedContact;
    }

    public void start() {
        Thread thread = new Thread(() -> {
            try {
                run(ATTEMPTS, ATTEMPT_PERIOD_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "GarageContactSync");
        thread.setDaemon(true);
        thread.start();
    }

    /** Asks until the node answers or a contact reports a change by itself. */
    void run(int attempts, int periodMs) throws InterruptedException {
        for (int i = 0; i < attempts; i++) {
            Thread.sleep(periodMs);
            if (garageManager.isContactsKnown()) {
                return;
            }
            try {
                Boolean open = openContact.isPressed();
                // a node that did not answer is not asked twice in one attempt
                Boolean closed = (open != null) ? closedContact.isPressed() : null;
                if (open != null && closed != null) {
                    garageManager.setContacts(open, closed);
                    return;
                }
            } catch (IOException | RuntimeException e) {
                log.debug("Reading of the garage contacts failed", e);
            }
        }
        log.warn("Garage contacts not read in {} attempts, the door stays unknown until it moves", attempts);
    }
}
