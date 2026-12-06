---
id: 012
title: Resolve the code review findings of the door camera view
type: task
status: done
priority: medium
component: app
created: 2026-12-06
resolved: 2026-12-06
---

# Resolve the code review findings of the door camera view

**Status 2026-12-06:** findings 1 to 5 are fixed, none is deployed or tried on the tablet.
Findings 6 to 8 are open; the owner goes through them later.

**Status 2026-12-06 (later):** findings 6 to 8 are fixed too. All eight are resolved and the
issue is closed. Nothing is deployed; what is left to try on the tablet is listed in "To check
on the tablet" of `008-photo-frame.md`.

| Finding | Commit |
| --- | --- |
| 1 | `6198f97` |
| 2 | `dfbd857` |
| 3 | `336f188` |
| 4 | `2128f81` |
| 5 | `93e7de5` |
| 6 | `352955f` |
| 7 | `04c4526` |
| 8 | `2cef9ea` |

## Summary

Code review of the door camera view on the wall tablet (`008-photo-frame.md`, "Door camera
view", steps 2 to 5: commits `a3a7fb8..e2ebcd9` on the branch `sunCalculator`), done on
2026-12-06 by reading the code. Nothing was compiled or run for the review itself.

The findings come from reading the code only. Findings 1 and 2 were then confirmed by tests that
fail against the code before the fix. Finding 4 is a guess about the browser that is not checked
on the tablet, finding 6 a guess about a Jetty default (confirmed when it was fixed). Line numbers
are those of commit `e2ebcd9`.

Markers: ✅ done · ⏳ in progress · ⬜ open · ❌ decided otherwise.

## Findings

### 1. ✅ A screen woken for a door view stays on, or goes off and straight back on

`TabletScreenController.handlePageSignal` (line 205) decided "not presence" from `doorViewRunning`,
read when the task runs. The `visible` or `load` signal that the wake itself causes is queued
behind `handleDoorWake`. When the view ends meanwhile (somebody comes home: `pirVchH` starts a
movement view and a wake, a vestibule PIR mutes it while the wake still runs), the signal counts
as presence:

- signal handled before the end of the view: the presence is not older than the wake, so the
  screen off at the end of the view is skipped and the screen stays on for 10 minutes;
- end of the view handled first: the screen goes off, then the signal wakes it again.

2026-12-06, fixed: a `load` or `visible` signal is not presence during a door view and for 30 s
after the end of a wake for one (`DOOR_WAKE_SIGNAL_TIME`, `doorWakeEnd`); a touch always is. The
rule for a running view stays as it was. Three tests in `TabletScreenControllerTest`; the two for
the cases above fail without the fix.

### 2. ✅ A door view can be shown on a dark screen with no wake

`TabletScreenController.doorViewStarted` (line 161) decided on the thread of
`DoorCameraController` from `isOffByMe()` and `screenStateKnown`, while the controller's own thread
may be inside `screenOff()` (from `tick`, or from the end of the previous view), which sets "turned
off by me" only after its HTTP calls. Example: a visitor rings again about 60 s later, just as the
first view times out. The end of the first view is turning the screen off; `doorViewStarted` sees
the screen as on and returns false. The second view runs on a dark screen until a PIR of the
tablet fires.

2026-12-06, fixed: `doorViewStarted` no longer judges the screen. When the controller is not
parked and the quiet hours allow it, it always queues `handleDoorWake`, which checks on the
controller's thread, after a running screen off, and wakes when needed. Consequences:

- `doorViewStarted` returns true also for a screen that is on, and `wakeFinished` is called at
  once after the check. `DoorCameraController` starts the times of the view at that call, as
  after a wake; with a free thread that is the same moment.
- A view that starts during a screen off sees the screen go dark and come back; the times of
  the view run from the end of that wake.
- The contract of `DoorCameraController.Screen.doorViewStarted` says so now.

Two new tests (a view started during the screen off at the end of a view, and during the one of
the minute tick); four tests changed, as they expected false for a screen that is on. 53 tests
in `TabletScreenControllerTest`, 26 in `DoorCameraControllerTest`, all pass.

### 3. ✅ The door can be opened by a tap that was meant for something else

The camera layer appears by itself (ring, movement) over the console or the photo frame, and its
door opener (`doorCamera.js` line 84) was live at once: one tap, no confirmation. A tap aimed at a
control in the bottom right of the console could land on it and run the `bzucakDvere` relay for
5 s with a stranger at the door. Home had the same problem, and muted the entrance PIR.

2026-12-06, fixed: both buttons ignore taps for 1 s after the view appears (`ARM_MS`) and are
dimmed meanwhile (class `unarmed`). It applies to a view on demand too. Checked in headless
Chrome: taps right after the appearance send nothing, a tap after a second runs the door opener.

### 4. ✅ A stream that dies during a view leaves a frozen picture

`DoorCamera._connect` (line 53) tried again only on the `error` event of the image. A browser
does not have to fire it when an MJPEG connection stalls or closes after the first frame, so the
view could show the last picture as if it were live. Not checked on the tablet.

2026-12-06, fixed without relying on that event:

- Every 5 s (`REFRESH_MS`) the page opens a new connection in a second `<img>` under the shown
  one. When it has a picture (`naturalWidth`, polled), the old image is removed. The picture has
  no gap.
- A connection without a picture after 4 s (`FIRST_FRAME_MS`) has failed: "Kamera nedostupná",
  no image, a new try every 2 s as before. That also covers the first connection, which showed
  no message while the browser waited for a host that does not answer.
- An `error` of the shown image starts a new connection at once.
- Each connection adds `?connection=N` to the stream address, so the browser cannot serve it
  from the connection it has. `ustreamer` ignores the parameter (the camera answered such a
  request with the stream).
- A stopped stream is seen after at most 9 s.

Checked in headless Chrome against a fake camera (21 checks with those of findings 3 and 5): a
picture all the time over the refreshes, never more than two images, the old connection closed;
a stream that stops sending gives the message after about 5 s and the picture is back 2 s after
it sends again; a camera that closes its connections (restart) shows no message; refused
connections give the message; no connection is left or opened after the view. The harness is not
in the repo. Not tried on the tablet: see "To check on the tablet" in `008-photo-frame.md`.

### 5. ✅ Home in a camera view on demand mutes the movement view

`DoorCamera._onHome` (line 80) always posted `/home`, and `DoorCameraController.handleHome` mutes
the entrance PIR for 3 minutes also when home-controller showed no view. Somebody who opened the
camera with 📷 and left it with Home turned the movement view off for a visitor who came in the
next 3 minutes. It was a recorded choice of step 4 in `008-photo-frame.md`.

2026-12-06, fixed on the owner's request, which reverses that choice: `tablet.js` reports Home to
home-controller only for a view shown by it (`cameraView === 'server'`, also a view on demand that
it took over); Home in a view on demand only closes the view. Checked in headless Chrome for the
three cases.

### 6. ✅ The web socket of the tablet is probably closed every 5 minutes

Nothing is sent on `/web-socket/tablet` unless the view changes (`DoorCameraWebSocketHandler`
line 21), and `WebSocketServletImpl.configure` sets no idle timeout. If the Jetty default of
300 s applies (not checked), the session is closed after 5 minutes without a ring or movement;
`SimpleWebSocket` reconnects after 1 s and gets the state again. A change that falls into the gap
reaches the page late. Fix: a longer idle timeout, or a ping.

2026-12-06, confirmed and fixed. The default is 300 s (`WebSocketPolicy` of Jetty 9.4.57) and
nothing in the application changes it. `DoorCameraWebSocketHandler` now pings every connected
page each 60 s (`PING_PERIOD`) on its sender thread; the browser answers a ping by itself, so
the page needs no change. A ping instead of a longer timeout, as it also keeps the connection
of a page whose scripts are paused, as long as its browser still answers.

- Test `silentPageIsPinged` in `DoorCameraHandlerTest` (6 tests now).
- Tried once with the idle timeout set to 1 s, not kept in the code: a silent socket is closed
  with "Idle timeout expired", one pinged every 300 ms stays open.
- Not known: whether the tablet answers pings with its screen off. If not, the connection is
  closed after 5 minutes as before and the page reconnects after the wake.

### 7. ✅ The camera state and the camera buttons can talk to different servers

`tablet.js` asks the relative `/rest/doorcamera` (line 157) and opens the socket at
`location.host` (line 168), while `doorCamera.js` posts Home and the door opener to
`getBaseUrl()`, which follows the option `default.backed.url`. On a development host with that
option set to the Pi, a tap on the door opener would open the real door. Same kind as finding 12
of `010-photo-frame-review-findings.md`. Fix: build all three from `getBaseUrl()`.

2026-12-06, fixed: `tablet.js` asks `getBaseUrl() + '/rest/doorcamera'` and opens the socket at
the same base with `http` turned into `ws` (`https` into `wss`). Checked in headless Chrome with
the other page checks (22 now). The sign of life (`/rest/photoframe/touch`) still uses a relative
path; that is finding 12 of `010-photo-frame-review-findings.md`, left open there.

### 8. ✅ An import out of order in `PiConfigurator`

`org.chuma.homecontroller.app.servlet.rest.DoorCameraHandler` (line 44) stands between
`OptionsHandler` and `PhotoFrameHandler`; it belongs between `BoilerHandler` and
`ElectricitySpotPriceHandler`.

2026-12-06, fixed: moved there.
