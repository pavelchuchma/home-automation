package org.chuma.homecontroller.extensions.external.tablet;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.chuma.homecontroller.controller.persistence.StateMap;

public class TabletScreenControllerTest {
    private static final String PAGE = "http://pi/tablet";
    private static final String TABLET_IP = "192.0.2.10";

    /** Records the calls; the state is what a tablet on the wall with FreeKiosk in front reports. */
    static class FakeTablet implements TabletApi {
        final List<String> calls = new ArrayList<>();
        boolean reachable = true;
        boolean plugged = true;
        boolean screenOn = true;
        boolean inFront = true;
        String currentUrl = PAGE;

        private void call(String name) throws TabletApiException {
            calls.add(name);
            if (!reachable) {
                throw new TabletApiException(name + ": no answer");
            }
        }

        @Override
        public Status status() throws TabletApiException {
            call("status");
            return new Status(plugged, screenOn, currentUrl);
        }

        @Override
        public void screenOn() throws TabletApiException {
            call("screenOn");
            screenOn = true;
        }

        @Override
        public boolean waitForInFront(Duration timeout) throws TabletApiException {
            call("waitForInFront");
            return screenOn && inFront;
        }

        @Override
        public void screenOff() throws TabletApiException {
            call("screenOff");
            screenOn = false;
        }

        @Override
        public boolean isInFront() throws TabletApiException {
            call("isInFront");
            return screenOn && inFront;
        }

        @Override
        public void loadUrl(String url) throws TabletApiException {
            call("loadUrl " + url);
            currentUrl = url;
        }

        @Override
        public boolean waitForScreen(boolean on, Duration timeout) throws TabletApiException {
            call("waitForScreen");
            return screenOn == on;
        }
    }

    static class MemoryStateMap implements StateMap {
        final Map<String, String> map = new HashMap<>();

        @Override
        public void setValue(String key, int value) {
            map.put(key, Integer.toString(value));
        }

        @Override
        public void setValue(String key, String value) {
            map.put(key, value);
        }

        @Override
        public void removeValue(String key) {
            map.remove(key);
        }

        @Override
        public Integer getValue(String key) {
            return map.containsKey(key) ? Integer.valueOf(map.get(key)) : null;
        }

        @Override
        public String getString(String key) {
            return map.get(key);
        }
    }

    static class MutableClock extends Clock {
        Instant instant;

        MutableClock(LocalDateTime time) {
            set(time);
        }

        void set(LocalDateTime time) {
            instant = time.atZone(ZoneId.systemDefault()).toInstant();
        }

        void advanceMinutes(long minutes) {
            instant = instant.plus(Duration.ofMinutes(minutes));
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.systemDefault();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private final FakeTablet tablet = new FakeTablet();
    private final MemoryStateMap state = new MemoryStateMap();
    private final MutableClock clock = new MutableClock(LocalDateTime.parse("2026-11-26T18:00:00"));
    private boolean pirActive;
    private TabletScreenController controller;

    @Before
    public void setUp() {
        controller = newController();
    }

    private TabletScreenController newController() {
        return new TabletScreenController(tablet,
                new TabletScreenController.Config(Duration.ofMinutes(10), LocalTime.of(1, 0), LocalTime.of(6, 0), PAGE, TABLET_IP),
                state, clock, () -> pirActive);
    }

    /** What the executor does for a presence event. */
    private void presence() {
        controller.onPresence();
        controller.handlePresence();
    }

    private void minutesWithoutPresence(int minutes) {
        for (int i = 0; i < minutes; i++) {
            clock.advanceMinutes(1);
            controller.tick();
        }
    }

    private void turnedOffByController() {
        minutesWithoutPresence(10);
        Assert.assertTrue(controller.isOffByMe());
        tablet.calls.clear();
    }

    @Test
    public void testScreenOffAfterTenMinutesWithoutPresence() {
        minutesWithoutPresence(9);
        Assert.assertEquals(List.of(), tablet.calls);
        minutesWithoutPresence(1);
        Assert.assertEquals(List.of("status", "isInFront", "screenOff"), tablet.calls);
        Assert.assertFalse(tablet.screenOn);
        Assert.assertTrue(controller.isOffByMe());
        tablet.calls.clear();
        minutesWithoutPresence(30);
        Assert.assertEquals("no more calls once off", List.of(), tablet.calls);
    }

    @Test
    public void testPresencePostponesScreenOff() {
        minutesWithoutPresence(8);
        presence();
        Assert.assertEquals("the first presence reads the screen state", List.of("status"), tablet.calls);
        tablet.calls.clear();
        presence();
        minutesWithoutPresence(9);
        Assert.assertEquals("a presence while on calls nothing", List.of(), tablet.calls);
        minutesWithoutPresence(1);
        Assert.assertEquals(List.of("status", "isInFront", "screenOff"), tablet.calls);
    }

    @Test
    public void testScreenOffAtStartIsWokenAtFirstPresence() {
        tablet.screenOn = false;
        presence();
        Assert.assertEquals(List.of("status", "status", "screenOn", "waitForScreen", "waitForInFront"), tablet.calls);
        Assert.assertTrue(tablet.screenOn);
        Assert.assertFalse(controller.isOffByMe());
    }

    @Test
    public void testScreenOnAtStartIsReadOnce() {
        presence();
        presence();
        Assert.assertEquals(List.of("status"), tablet.calls);
        Assert.assertFalse(controller.isOffByMe());
    }

    @Test
    public void testFirstPresenceInQuietHoursReadsNothing() {
        clock.set(LocalDateTime.parse("2026-11-26T02:00:00"));
        tablet.screenOn = false;
        presence();
        Assert.assertEquals(List.of(), tablet.calls);
        clock.set(LocalDateTime.parse("2026-11-26T06:30:00"));
        presence();
        Assert.assertTrue(tablet.screenOn);
    }

    @Test
    public void testFirstPresenceOffChargerParks() {
        tablet.plugged = false;
        presence();
        Assert.assertTrue(controller.isParked());
        Assert.assertEquals(List.of("status"), tablet.calls);
    }

    @Test
    public void testFailedFirstPresenceCheckIsRepeated() {
        tablet.screenOn = false;
        tablet.reachable = false;
        presence();
        Assert.assertFalse(controller.isParked());
        tablet.reachable = true;
        presence();
        Assert.assertTrue(tablet.screenOn);
    }

    @Test
    public void testFailedFirstPresenceCheckDoesNotCountAfterASuccessfulOne() {
        tablet.reachable = false;
        presence();
        tablet.reachable = true;
        presence();
        Assert.assertEquals(List.of("status", "status"), tablet.calls);

        tablet.reachable = false;
        minutesWithoutPresence(10);
        Assert.assertFalse("the first failure in a row", controller.isParked());
        minutesWithoutPresence(1);
        Assert.assertTrue(controller.isParked());
    }

    @Test
    public void testActivePirKeepsScreenOn() {
        pirActive = true;
        minutesWithoutPresence(30);
        Assert.assertEquals(List.of(), tablet.calls);
        pirActive = false;
        minutesWithoutPresence(10);
        Assert.assertTrue(controller.isOffByMe());
    }

    @Test
    public void testPresenceWakesScreenTurnedOffByController() {
        turnedOffByController();
        presence();
        Assert.assertEquals(List.of("status", "screenOn", "waitForScreen", "waitForInFront"), tablet.calls);
        Assert.assertTrue(tablet.screenOn);
        Assert.assertFalse(controller.isOffByMe());
    }

    @Test
    public void testWakeLoadsPageOnlyWhenAnotherIsShown() {
        turnedOffByController();
        tablet.currentUrl = PAGE + "/";
        presence();
        Assert.assertFalse(tablet.calls.contains("loadUrl " + PAGE));

        minutesWithoutPresence(10);
        tablet.calls.clear();
        tablet.currentUrl = "http://pi/";
        presence();
        Assert.assertEquals(List.of("status", "screenOn", "waitForScreen", "waitForInFront", "loadUrl " + PAGE), tablet.calls);
    }

    @Test
    public void testNoWakeInQuietHours() {
        clock.set(LocalDateTime.parse("2026-11-26T00:50:00"));
        controller = newController();
        turnedOffByController();
        presence();
        Assert.assertEquals("01:00", List.of(), tablet.calls);
        clock.set(LocalDateTime.parse("2026-11-26T05:59:00"));
        presence();
        Assert.assertEquals(List.of(), tablet.calls);
        clock.set(LocalDateTime.parse("2026-11-26T06:00:00"));
        presence();
        Assert.assertTrue(tablet.screenOn);
    }

    @Test
    public void testQuietHoursBoundaries() {
        Assert.assertFalse(controller.isQuietHours(LocalTime.of(0, 59)));
        Assert.assertTrue(controller.isQuietHours(LocalTime.of(1, 0)));
        Assert.assertTrue(controller.isQuietHours(LocalTime.of(5, 59)));
        Assert.assertFalse(controller.isQuietHours(LocalTime.of(6, 0)));
        TabletScreenController overMidnight = new TabletScreenController(tablet,
                new TabletScreenController.Config(Duration.ofMinutes(10), LocalTime.of(23, 0), LocalTime.of(6, 0), null, null),
                state, clock, () -> false);
        Assert.assertTrue(overMidnight.isQuietHours(LocalTime.of(23, 30)));
        Assert.assertTrue(overMidnight.isQuietHours(LocalTime.of(2, 0)));
        Assert.assertFalse(overMidnight.isQuietHours(LocalTime.of(12, 0)));
    }

    @Test
    public void testOneFailedWakeDoesNotPark() {
        turnedOffByController();
        tablet.reachable = false;
        presence();
        Assert.assertFalse(controller.isParked());
        Assert.assertTrue("the next presence tries again", controller.isOffByMe());
        tablet.reachable = true;
        presence();
        Assert.assertTrue(tablet.screenOn);
    }

    @Test
    public void testTwoFailedWakesPark() {
        turnedOffByController();
        tablet.reachable = false;
        presence();
        presence();
        Assert.assertTrue(controller.isParked());
        Assert.assertFalse("parking forgets the screen off", controller.isOffByMe());
    }

    @Test
    public void testParkedMakesNoCalls() {
        turnedOffByController();
        tablet.reachable = false;
        presence();
        presence();
        tablet.calls.clear();
        tablet.reachable = true;
        presence();
        minutesWithoutPresence(60);
        Assert.assertEquals(List.of(), tablet.calls);
    }

    @Test
    public void testTwoFailedScreenOffsPark() {
        tablet.reachable = false;
        minutesWithoutPresence(10);
        Assert.assertFalse(controller.isParked());
        minutesWithoutPresence(1);
        Assert.assertTrue(controller.isParked());
        tablet.calls.clear();
        minutesWithoutPresence(60);
        Assert.assertEquals(List.of(), tablet.calls);
    }

    @Test
    public void testAnotherAppAtScreenOffParks() {
        tablet.inFront = false;
        minutesWithoutPresence(10);
        Assert.assertTrue(controller.isParked());
        Assert.assertTrue("the screen stays on", tablet.screenOn);
        Assert.assertFalse(tablet.calls.contains("screenOff"));
    }

    @Test
    public void testOffChargerAtScreenOffParks() {
        tablet.plugged = false;
        minutesWithoutPresence(10);
        Assert.assertTrue(controller.isParked());
        Assert.assertEquals(List.of("status"), tablet.calls);
    }

    @Test
    public void testOffChargerAtWakeParks() {
        turnedOffByController();
        tablet.plugged = false;
        presence();
        Assert.assertTrue(controller.isParked());
        Assert.assertEquals(List.of("status"), tablet.calls);
        Assert.assertFalse(controller.isOffByMe());
    }

    @Test
    public void testNotInFrontAfterWakeParks() {
        turnedOffByController();
        tablet.inFront = false;
        presence();
        Assert.assertTrue(controller.isParked());
        Assert.assertFalse(controller.isOffByMe());
    }

    @Test
    public void testScreenFoundOffIsWokenOnPresence() {
        tablet.screenOn = false;
        minutesWithoutPresence(10);
        Assert.assertEquals(List.of("status"), tablet.calls);
        Assert.assertTrue(controller.isOffByMe());
        tablet.calls.clear();
        presence();
        Assert.assertTrue(tablet.screenOn);
    }

    @Test
    public void testSignOfLifeFromTabletResumes() {
        tablet.inFront = false;
        minutesWithoutPresence(10);
        Assert.assertTrue(controller.isParked());

        tablet.inFront = true;
        controller.handlePageSignal("192.0.2.99");
        Assert.assertTrue("another device does not resume", controller.isParked());

        controller.handlePageSignal(TABLET_IP);
        Assert.assertFalse(controller.isParked());
        tablet.calls.clear();
        minutesWithoutPresence(9);
        Assert.assertEquals("the sign of life is presence", List.of(), tablet.calls);
        minutesWithoutPresence(1);
        Assert.assertEquals(List.of("status", "isInFront", "screenOff"), tablet.calls);
    }

    @Test
    public void testSignOfLifeWakesScreenTurnedOffByController() {
        turnedOffByController();
        controller.handlePageSignal("192.0.2.99");
        Assert.assertTrue(tablet.screenOn);
    }

    @Test
    public void testScreenTurnedOnByHandInQuietHoursGoesOffAgain() {
        clock.set(LocalDateTime.parse("2026-11-26T00:40:00"));
        controller = newController();
        turnedOffByController();
        clock.set(LocalDateTime.parse("2026-11-26T02:00:00"));
        tablet.screenOn = true;

        controller.handlePageSignal("192.0.2.99");
        Assert.assertEquals("another device changes nothing", List.of(), tablet.calls);
        Assert.assertTrue(controller.isOffByMe());

        controller.handlePageSignal(TABLET_IP);
        Assert.assertEquals("read only, no wake", List.of("status"), tablet.calls);
        Assert.assertFalse(controller.isOffByMe());
        tablet.calls.clear();
        minutesWithoutPresence(9);
        Assert.assertEquals(List.of(), tablet.calls);
        minutesWithoutPresence(1);
        Assert.assertEquals(List.of("status", "isInFront", "screenOff"), tablet.calls);
        Assert.assertFalse(tablet.screenOn);
        Assert.assertTrue(controller.isOffByMe());
    }

    @Test
    public void testPageSignalInQuietHoursWithScreenOffKeepsItTurnedOffByController() {
        clock.set(LocalDateTime.parse("2026-11-26T00:40:00"));
        controller = newController();
        turnedOffByController();
        clock.set(LocalDateTime.parse("2026-11-26T02:00:00"));

        controller.handlePageSignal(TABLET_IP);
        Assert.assertEquals(List.of("status"), tablet.calls);
        Assert.assertFalse(tablet.screenOn);
        Assert.assertTrue("still woken after the quiet hours", controller.isOffByMe());
    }

    @Test
    public void testOffChargerInQuietHoursParks() {
        clock.set(LocalDateTime.parse("2026-11-26T00:40:00"));
        controller = newController();
        turnedOffByController();
        clock.set(LocalDateTime.parse("2026-11-26T02:00:00"));
        tablet.screenOn = true;
        tablet.plugged = false;

        controller.handlePageSignal(TABLET_IP);
        Assert.assertTrue(controller.isParked());
        Assert.assertFalse(controller.isOffByMe());
    }

    @Test
    public void testScreenOffSurvivesRestart() {
        turnedOffByController();
        controller = newController();
        presence();
        Assert.assertTrue(tablet.screenOn);
    }

    @Test
    public void testSamePage() {
        Assert.assertTrue(TabletScreenController.samePage("http://pi/tablet", "http://pi/tablet"));
        Assert.assertTrue(TabletScreenController.samePage("http://pi/tablet/", "http://pi/tablet"));
        Assert.assertTrue(TabletScreenController.samePage("http://pi/tablet#frame", "http://pi/tablet"));
        Assert.assertFalse(TabletScreenController.samePage("http://pi/", "http://pi/tablet"));
        Assert.assertFalse(TabletScreenController.samePage(null, "http://pi/tablet"));
    }
}
