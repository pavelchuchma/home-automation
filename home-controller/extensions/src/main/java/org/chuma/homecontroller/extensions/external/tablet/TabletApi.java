package org.chuma.homecontroller.extensions.external.tablet;

import java.time.Duration;

/**
 * The calls {@link TabletScreenController} makes to the kiosk app on the tablet. Every call throws
 * {@link TabletApiException} when the tablet does not answer or refuses the command.
 */
public interface TabletApi {
    /**
     * @param plugged the tablet is on the charger (on the wall)
     * @param screenOn the screen is really on (false after a screen off by the Device Admin)
     * @param currentUrl the page loaded in the kiosk, null when not known
     */
    record Status(boolean plugged, boolean screenOn, String currentUrl) {
    }

    Status status() throws TabletApiException;

    void screenOn() throws TabletApiException;

    void screenOff() throws TabletApiException;

    /**
     * Whether the kiosk app is in front. Meaningful only while the screen is on: with the screen off the answer is
     * always false.
     */
    boolean isInFront() throws TabletApiException;

    /**
     * Waits until the kiosk app is in front; right after a screen on it is not reported in front for a moment.
     *
     * @return false when it is not within the timeout
     */
    boolean waitForInFront(Duration timeout) throws TabletApiException;

    void loadUrl(String url) throws TabletApiException;

    /**
     * Waits until the screen reports the given state.
     *
     * @return false when it does not within the timeout
     */
    boolean waitForScreen(boolean on, Duration timeout) throws TabletApiException;

    class TabletApiException extends Exception {
        public TabletApiException(String message) {
            super(message);
        }

        public TabletApiException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
