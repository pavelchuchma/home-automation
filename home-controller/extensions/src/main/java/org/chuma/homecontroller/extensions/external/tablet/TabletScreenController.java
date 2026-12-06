package org.chuma.homecontroller.extensions.external.tablet;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.controller.action.Action;
import org.chuma.homecontroller.controller.action.GenericCodeAction;
import org.chuma.homecontroller.controller.persistence.StateMap;
import org.chuma.homecontroller.extensions.external.tablet.TabletApi.Status;
import org.chuma.homecontroller.extensions.external.tablet.TabletApi.TabletApiException;

/**
 * Turns the wall tablet screen off after a time without presence and on again at the next presence (a PIR edge, a
 * PIR still active, or a touch reported by the tablet page), except in the quiet hours.
 * <p>
 * It acts only on a tablet on the charger with the kiosk app in front. When it cannot control the tablet (two
 * failed attempts in a row, another app in front, off the charger) it parks: no calls to the tablet at all until
 * the tablet page shows a sign of life ({@link #onPageSignal}) from the tablet's own address. The screen it turned
 * off itself is remembered in the {@link StateMap}, so a restart does not leave the screen dark.
 * <p>
 * A door camera view ({@link DoorCameraController.Screen}) wakes the screen too, but it is not presence: when
 * nobody came meanwhile, the screen goes off again at the end of the view.
 * <p>
 * All calls to the tablet run on one thread, and the state of the screen is judged only there; a wake can take a
 * minute of retries.
 */
public class TabletScreenController implements DoorCameraController.Screen {
    static Logger log = LoggerFactory.getLogger(TabletScreenController.class.getName());

    static final String OFF_BY_ME_KEY = "tablet.screenOffByMe";
    static final Duration SCREEN_STATE_TIMEOUT = Duration.ofSeconds(5);
    // FreeKiosk reports itself in front only a moment after a screen on (seen 503 one second after it)
    static final Duration IN_FRONT_AFTER_WAKE_TIMEOUT = Duration.ofSeconds(5);
    static final int FAILURES_TO_PARK = 2;
    // a page that loads or becomes visible this soon after a wake for a door view does so because of that wake
    static final Duration DOOR_WAKE_SIGNAL_TIME = Duration.ofSeconds(30);

    /**
     * @param offDelay screen off after this time without presence
     * @param quietFrom start of the quiet hours, when the screen is never woken
     * @param quietTo end of the quiet hours
     * @param pageUrl the page the kiosk shows; loaded after a wake when another one is shown; null = not checked
     * @param tabletHost host of the tablet; a page signal from it resumes a parked controller
     */
    public record Config(Duration offDelay, LocalTime quietFrom, LocalTime quietTo, String pageUrl, String tabletHost) {
    }

    private final TabletApi api;
    private final Config config;
    private final StateMap stateMap;
    private final Clock clock;
    private final BooleanSupplier presenceActive;
    private final Set<String> tabletAddresses;
    private final AtomicBoolean presencePending = new AtomicBoolean();
    private volatile Instant lastPresence;
    private volatile boolean parked;
    // false after start-up until the screen state is read or set here; a screen found off is then woken
    private volatile boolean screenStateKnown;
    private volatile boolean doorViewRunning;
    // the screen check for a door view, with its wake, is queued or runs; guarded by this
    private boolean doorWakePending;
    private Runnable doorWakeFinished;
    // the fields below are used on the executor thread only
    private int failures;
    // start of the wake by which a door view turned the screen on; null = it did not
    private Instant doorWakeAt;
    // end of the last wake for a door view; null = none yet
    private Instant doorWakeEnd;
    private ScheduledExecutorService executor;

    /**
     * @param presenceActive whether a presence sensor is active now; continuous movement gives no new edge
     */
    public TabletScreenController(TabletApi api, Config config, StateMap stateMap, Clock clock,
                                  BooleanSupplier presenceActive) {
        this.api = api;
        this.config = config;
        this.stateMap = stateMap;
        this.clock = clock;
        this.presenceActive = presenceActive;
        tabletAddresses = addresses(config.tabletHost());
        lastPresence = clock.instant();
        screenStateKnown = isOffByMe();
    }

    public synchronized void start() {
        if (executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "TabletScreenController"));
        executor.scheduleWithFixedDelay(() -> safely("tick", this::tick), 60, 60, TimeUnit.SECONDS);
        log.info("Tablet screen control started, screen off after {} min, quiet hours {}-{}",
                config.offDelay().toMinutes(), config.quietFrom(), config.quietTo());
    }

    public synchronized void stop() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    /** For the actions of the presence sensors, on both edges. */
    public Action getPresenceAction() {
        return new GenericCodeAction(t -> onPresence(), "tabletPresence");
    }

    /**
     * Presence. Events that come while a wake is still running are dropped; they only postpone the screen off.
     */
    public void onPresence() {
        lastPresence = clock.instant();
        if (presencePending.compareAndSet(false, true)) {
            boolean submitted = submit("presence", () -> {
                try {
                    handlePresence();
                } finally {
                    presencePending.set(false);
                }
            });
            if (!submitted) {
                presencePending.set(false);
            }
        }
    }

    /**
     * A sign of life of the tablet page: it loaded, became visible or was touched. From the tablet's address it
     * resumes a parked controller; from any address it is presence, except during a door view and right after a
     * wake for one, when only a touch is.
     *
     * @param touch the page was touched; false = it loaded or became visible
     */
    public void onPageSignal(String remoteAddress, boolean touch) {
        submit("page signal", () -> handlePageSignal(remoteAddress, touch));
    }

    /**
     * Queues a check of the screen when the controller may act; the check wakes a screen that is off by this
     * controller, or whose state is not known yet. Whether the screen is on is not judged here: a screen off may
     * be running on the controller's thread at this moment. A call during a queued or running check queues
     * nothing.
     */
    @Override
    public synchronized boolean doorViewStarted(boolean alsoInQuietHours, Runnable wakeFinished) {
        doorViewRunning = true;
        if (doorWakePending) {
            doorWakeFinished = wakeFinished;
            return true;
        }
        if (parked || (!alsoInQuietHours && isQuietHours(LocalTime.now(clock)))) {
            return false;
        }
        doorWakePending = true;
        doorWakeFinished = wakeFinished;
        if (!submit("door wake", this::handleDoorWake)) {
            doorWakePending = false;
            doorWakeFinished = null;
            return false;
        }
        return true;
    }

    @Override
    public void doorViewEnded() {
        doorViewRunning = false;
        submit("door view end", this::handleDoorViewEnded);
    }

    /** @return false when the controller is not running */
    synchronized boolean submit(String what, Runnable task) {
        if (executor == null) {
            return false;
        }
        executor.execute(() -> safely(what, task));
        return true;
    }

    private void safely(String what, Runnable task) {
        try {
            task.run();
        } catch (Exception e) {
            log.error("Tablet screen control: {} failed", what, e);
        }
    }

    void handlePageSignal(String remoteAddress, boolean touch) {
        boolean fromTablet = tabletAddresses.contains(remoteAddress);
        if (parked && fromTablet) {
            parked = false;
            failures = 0;
            log.info("Tablet screen control resumed: sign of life of the tablet page");
        }
        // the wake for a door view makes the page visible by itself; that signal can come after the view ended
        boolean presence = touch || !(doorViewRunning || isRightAfterDoorWake());
        if (presence) {
            lastPresence = clock.instant();
        }
        if (fromTablet && !parked && isOffByMe() && isQuietHours(LocalTime.now(clock))) {
            releaseScreenTurnedOnByHand();
            return;
        }
        if (presence) {
            handlePresence();
        }
    }

    /**
     * Somebody turned the screen on by hand in the quiet hours. No wake clears "turned off by me" then, so it is
     * cleared here; otherwise the screen would stay on until the morning.
     */
    private void releaseScreenTurnedOnByHand() {
        try {
            Status status = api.status();
            if (!status.plugged()) {
                park("off the charger in the quiet hours");
                return;
            }
            failures = 0;
            if (status.screenOn()) {
                setOffByMe(false);
                log.info("Tablet screen turned on by hand in the quiet hours, off again after {} min without presence",
                        config.offDelay().toMinutes());
            }
        } catch (TabletApiException e) {
            failed("status check", e);
        }
    }

    void handlePresence() {
        if (parked || isQuietHours(LocalTime.now(clock))) {
            return;
        }
        if (!isOffByMe() && (screenStateKnown || !takeOverScreenFoundOff("presence"))) {
            return;
        }
        wake("presence");
    }

    void handleDoorWake() {
        try {
            if (parked || (!isOffByMe() && (screenStateKnown || !takeOverScreenFoundOff("door view")))) {
                return;
            }
            Instant start = clock.instant();
            if (wake("door")) {
                doorWakeAt = start;
            }
            doorWakeEnd = clock.instant();
        } finally {
            Runnable finished;
            synchronized (this) {
                doorWakePending = false;
                finished = doorWakeFinished;
                doorWakeFinished = null;
            }
            if (finished != null) {
                finished.run();
            }
        }
    }

    private boolean isRightAfterDoorWake() {
        return doorWakeEnd != null && clock.instant().isBefore(doorWakeEnd.plus(DOOR_WAKE_SIGNAL_TIME));
    }

    /** A screen that the door view turned on goes off again, unless somebody came meanwhile. */
    void handleDoorViewEnded() {
        if (doorViewRunning) {
            // the next view started already; its end decides
            return;
        }
        Instant wakeAt = doorWakeAt;
        doorWakeAt = null;
        if (wakeAt == null || parked || presenceActive.getAsBoolean() || !lastPresence.isBefore(wakeAt)) {
            return;
        }
        screenOff("the door view");
    }

    /**
     * The first presence or door view after start-up reads the screen state once: a screen that is off (turned off
     * before the start, or by somebody else) is taken over and woken at once, not only after the delay without
     * presence.
     *
     * @return true when the screen is off and is to be woken
     */
    private boolean takeOverScreenFoundOff(String cause) {
        try {
            Status status = api.status();
            if (!status.plugged()) {
                park("off the charger at the first " + cause);
                return false;
            }
            if (status.screenOn()) {
                screenStateKnown = true;
                failures = 0;
                return false;
            }
            setOffByMe(true);
            log.info("Tablet screen found off at the first {} after start-up, waking it", cause);
            return true;
        } catch (TabletApiException e) {
            failed("status check", e);
            return false;
        }
    }

    /** Every minute: the screen off after the delay without presence, also one that did not get through before. */
    void tick() {
        if (parked) {
            return;
        }
        Instant now = clock.instant();
        if (presenceActive.getAsBoolean()) {
            lastPresence = now;
        }
        if (doorViewRunning || isOffByMe() || Duration.between(lastPresence, now).compareTo(config.offDelay()) < 0) {
            return;
        }
        screenOff(config.offDelay().toMinutes() + " min without presence");
    }

    /** @return true when the screen was turned on and the kiosk app is in front */
    private boolean wake(String cause) {
        try {
            // answers also with the screen off; the retries here cover a tablet asleep for hours
            Status status = api.status();
            if (!status.plugged()) {
                park("off the charger at a wake");
                return false;
            }
            api.screenOn();
            if (!api.waitForScreen(true, SCREEN_STATE_TIMEOUT)) {
                throw new TabletApiException("the screen still reports off after screen on");
            }
            if (!api.waitForInFront(IN_FRONT_AFTER_WAKE_TIMEOUT)) {
                park("another app in front after a wake");
                return false;
            }
            boolean load = config.pageUrl() != null && !samePage(status.currentUrl(), config.pageUrl());
            if (load) {
                api.loadUrl(config.pageUrl());
            }
            setOffByMe(false);
            failures = 0;
            log.info("Tablet screen on ({}){}", cause, load ? ", page loaded" : "");
            return true;
        } catch (TabletApiException e) {
            failed("wake", e);
            return false;
        }
    }

    private void screenOff(String after) {
        try {
            Status status = api.status();
            if (!status.plugged()) {
                park("off the charger at the screen off");
                return;
            }
            if (!status.screenOn()) {
                // turned off by somebody else: from now on it is woken like one turned off here
                setOffByMe(true);
                failures = 0;
                log.info("Tablet screen found off, it will be woken on presence");
                return;
            }
            if (!api.isInFront()) {
                park("another app in front at the screen off");
                return;
            }
            api.screenOff();
            setOffByMe(true);
            failures = 0;
            log.info("Tablet screen off after {}", after);
        } catch (TabletApiException e) {
            failed("screen off", e);
        }
    }

    private void failed(String what, TabletApiException e) {
        failures++;
        if (failures >= FAILURES_TO_PARK) {
            park(what + " failed " + failures + " times in a row, last: " + e.getMessage());
        } else {
            log.debug("Tablet {} failed: {}", what, e.getMessage());
        }
    }

    /** Parking forgets the screen turned off here, so a tablet taken over by hand is never woken. */
    private void park(String reason) {
        parked = true;
        failures = 0;
        setOffByMe(false);
        log.info("Tablet screen control parked until the tablet page shows a sign of life: {}", reason);
    }

    boolean isParked() {
        return parked;
    }

    boolean isOffByMe() {
        Integer value = stateMap.getValue(OFF_BY_ME_KEY);
        return value != null && value != 0;
    }

    private void setOffByMe(boolean value) {
        screenStateKnown = true;
        if (value) {
            stateMap.setValue(OFF_BY_ME_KEY, 1);
        } else {
            stateMap.removeValue(OFF_BY_ME_KEY);
        }
    }

    boolean isQuietHours(LocalTime time) {
        LocalTime from = config.quietFrom();
        LocalTime to = config.quietTo();
        if (from.isBefore(to)) {
            return !time.isBefore(from) && time.isBefore(to);
        }
        return !time.isBefore(from) || time.isBefore(to);
    }

    /** The kiosk reports the address without the fragment; a trailing slash does not matter. */
    static boolean samePage(String current, String wanted) {
        return current != null && strip(current).equals(strip(wanted));
    }

    private static String strip(String url) {
        int hash = url.indexOf('#');
        return ((hash >= 0) ? url.substring(0, hash) : url).replaceAll("/+$", "");
    }

    private static Set<String> addresses(String host) {
        Set<String> result = new HashSet<>();
        if (host != null) {
            result.add(host);
            try {
                result.add(InetAddress.getByName(host).getHostAddress());
            } catch (UnknownHostException e) {
                log.warn("Tablet host '{}' cannot be resolved; a sign of life of its page cannot resume the screen control", host);
            }
        }
        return result;
    }
}
