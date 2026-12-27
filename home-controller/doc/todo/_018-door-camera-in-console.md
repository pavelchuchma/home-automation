---
id: 018
title: Door camera in the console, the stream through home-controller
type: enhancement
status: done
priority: medium
component: app
created: 2026-12-24
resolved: 2026-12-27
---

# Door camera in the console, the stream through home-controller

Status 2026-12-27 (evening, after the close): the owner found the picture slow. Measured: for
a viewer slower than the stream the delay through home-controller was about three times that
of the camera alone (review finding 1). ✅ Fixed the same evening on the owner's word: the
stream is cut into frames and a slow page gets fewer frames, not old ones; deployed at 17:54.
See review finding 1 below and "Stream through home-controller" in `doc/door-camera.md`.

Status 2026-12-27 (closed): tested by the owner on the deployed application: the tablet, a
phone, and over the VPN. Over the VPN the picture is slower, but usable. Closed, see
[Resolution](#resolution).

Status 2026-12-27 (camera page): the owner tried the console view and Back of the browser
left the console instead of closing the camera. The view of the console is now a page of its
own, `/camera`; see [Camera on its own page](#camera-on-its-own-page-2026-12-27). What the
steps and the review say about the view inside the console (the layer, `Status.pause()`, the
`z-index`) holds only for the first deploy.

Status 2026-12-27 (deployed): both commits are on the house Pi since 14:12 and checked there
as far as it goes without the owner, see step 7. Left for the owner: a look at the tablet
(delay, the swap of the connections, daylight) and at a phone, on the Wi-Fi and over the VPN,
and the door opener of the console (not pressed in the checks, it opens the door).

Status 2026-12-27 (after the code review): the findings of the review are worked in, see
[Code review](#code-review-2026-12-27): 14 unit tests of `DoorCameraHandlerTest` and 60
checks in headless Chrome pass. Open: step 7 (deploy, the check on the tablet and on the phone
over the VPN).

Status 2026-12-27: steps 1 to 6 ✅ (code, tests, pages, documentation), checked on the Mac
only: 12 unit tests of `DoorCameraHandlerTest` and 56 checks in headless Chrome against a
local server with a fake camera. Open: the code review and step 7 (deploy, the check on the
tablet and on the phone over the VPN). Where the code differs from the plan is written under
the steps.

Status 2026-12-24: plan agreed with the owner, nothing implemented. All steps ⬜.

## Summary

The door camera view exists only inside the tablet shell (`/tablet`); the 🎥 button below
the widgets of the console is hidden elsewhere. Wanted: the camera on demand in the console
everywhere (PC, phone, over the VPN too), with the door opener.

The stream today goes from the camera Pi to the tablet directly
(`http://<camera-ip>:8080/stream`). That address is not reachable over the VPN and would be
mixed content on an HTTPS page. So home-controller passes the stream through, for the tablet
too.

## Decisions (2026-12-24)

1. **The stream goes through home-controller for every page, the tablet included.** One
   address for all, the tablet needs no camera IP, and the camera could later accept only
   the home Pi. Both Pis are on 1 Gbit Ethernet: a frame of about 80 KB takes well under
   1 ms per hop, so the proxy adds an estimated 1 to 10 ms (not measured). Home-controller
   already serves the tablet page and decides when the camera shows, so the proxy adds no
   new dependency.
2. **Door opener in the console outside the tablet: the relay only**, through the existing
   servlet action `openDoor` (`/rest/servletActions/action?id=openDoor&action=perform`).
   `POST /rest/doorcamera/open` is not used there, as its `doorOpened()` shows the camera on
   the wall tablet and wakes its screen. The tablet keeps `/rest/doorcamera/open`.
3. **The console does not open the camera by itself** on a ring or movement; only the 🎥
   button opens it. No web socket in the console.
4. **No snapshot mode for now.** A stream is about 5 Mbit/s per viewer (more in full light);
   a mode with one `/snapshot` every 1–2 s for the phone over the VPN comes only when the
   stream proves too heavy there.

## Design

### Proxy `GET /rest/doorcamera/stream` (`DoorCameraHandler`)

- Opens `HttpURLConnection` to `doorCamera.streamUrl` (the option keeps its value: the
  camera as the home Pi reaches it). Connect timeout about 2 s, read timeout about 5 s, so
  a stalled camera ends the proxied stream too. The query of the request (`connection=N`
  from the page) is not passed on.
- Camera unreachable or not 200: answer 502 (the page shows "Kamera nedostupná" and tries
  again, as today).
- Copies `Content-Type` of the camera (`multipart/x-mixed-replace; boundary=...`), sets
  `Cache-Control: no-cache`, no `Content-Length`. Copies in a loop with a buffer of a few
  tens of KB and `flush()` after every read, so no frame waits in the Jetty buffer.
- A client that went away (the page drops a connection every 5 s by design) makes the write
  fail: the handler closes the camera connection in `finally` and logs at DEBUG. The
  exception must not reach `Servlet.handle`, which logs it at ERROR and would do so every
  5 s; the deploy check counts new ERROR lines.
- A failed camera read (timeout, reset) is logged at WARN, once per connection.
- Blocks one Jetty thread per viewer (default pool 200; viewers are a few).
- Only `GET`; other methods 405, like the rest of the handler.

### State with the proxy address

- `stateJson(...)` (REST and the web socket) sends `streamUrl` = `/rest/doorcamera/stream`,
  a path, not the camera address. The page builds the address from `getBaseUrl()` + path,
  so the stream, the state and the buttons always go to the same server (rule in
  `doc/door-camera.md`). `DoorCameraWebSocketHandler` and `DoorCameraHandler` get the
  path instead of the option value; the option stays for the proxy only.
- The tablet's own logic does not change: `streamUrl` present = there is a camera.

### Console outside the tablet (`floorPlan.*`)

❌ 2026-12-27: the view inside the console was built and deployed, then replaced by the camera
page, see [Camera on its own page](#camera-on-its-own-page-2026-12-27). The button, the body
class and the door opener action stay as written here.

- `floorPlan.html`: loads `doorCamera.css` and `doorCamera.js`, and has a
  `<div id="doorCamera" hidden>` with the message, 🏠 and 🚪 (no 📷).
- `doorCamera.js`: the photos button is optional (`?.addEventListener`). The door opener
  action comes from the callbacks: the tablet passes the existing
  `POST /rest/doorcamera/open`, the console passes the servlet action `openDoor`. Arming
  for 1 s and the green "lit" state stay for both.
- `floorPlan.js`:
  - at load, `GET /rest/doorcamera` (with `redirect: 'manual'`, as `tablet.js`); a
    `streamUrl` in the answer adds the body class `has-camera`. In the tablet the shell sets
    it too, no conflict. Configurations without a door camera get the redirect, no 🎥.
  - 🎥: in the tablet shell (`window.parent.tabletShell`) as today; otherwise it shows the
    local camera view. 🏠 or 60 s without a touch (`cameraSeconds`; the console reads its
    own value, as `getPhotoFrameConfig()` is tablet-only) closes it.
  - while the view is shown, the status polling (`status`, every 750 ms) pauses.
- `floorPlan.css`: 📷 stays only `in-tablet`; 🎥 shows with `has-camera` alone.

### Browser connection limit

The stream is now on the same host as the page: 6 HTTP/1.1 connections per host. While the
page swaps connections there are 2 streams, plus the status polling and, on the tablet, the
web socket (counted separately in Chrome) and the photo requests. Under the limit, but
watch for a stuck status poll while the camera is shown.

## Implementation steps

1. ✅ Proxy in `DoorCameraHandler` (`/stream`), with tests in `DoorCameraHandlerTest`
   against a fake camera (a second Jetty server or `com.sun.net.httpserver` serving a few
   multipart frames): content type passed on, bytes arrive, client disconnect closes the
   camera connection, camera down = 502, camera stalled = the stream ends after the read
   timeout, query not passed on, `POST` = 405.

   2026-12-27: done as planned (`sendStream()` / `copyStream()`, connect timeout 2 s, read
   timeout 5 s, buffer 32 KB, `Proxy.NO_PROXY`). The fake camera is
   `com.sun.net.httpserver`; six new tests, also a camera that answers 503 (= 502). Beyond
   the plan: "no answer of the camera" is a WARN only for the first failed request after one
   that worked (the page asks again every 2 s), DEBUG afterwards, and an INFO says when the
   camera answers again. The log of the test run has no ERROR for a page that leaves.
2. ✅ `streamUrl` in the state = the proxy path; page builds it from `getBaseUrl()`
   (`tablet.js` / `doorCamera.js`); tests of `stateJson` and the web socket updated.

   2026-12-27: `stateJson(state)` has no address parameter any more and always names
   `DoorCameraHandler.STREAM_PATH`; `DoorCameraWebSocketHandler` lost its address parameter
   too. The option value goes to the handler only. A tablet page loaded before the deploy
   still works with the new state: its old script resolves the path against the page.
3. ✅ `doorCamera.js`: optional photos button, door opener action from the caller.

   2026-12-27: callback `onOpen`; the tablet passes `doorCamera.openDoorWithView()`
   (`POST /rest/doorcamera/open`).
4. ✅ Console: `floorPlan.html`, `floorPlan.js`, `floorPlan.css` as above. Check in
   headless Chrome against a local server: the button with and without a camera, the view,
   🏠, the timeout, the door opener request.

   2026-12-27: done. `Status` got `pause()` / `resume()`. Beyond the plan, in
   `floorPlan.css`: the view of the console has `z-index: 200` (above the settings sheets)
   and keeps the zoom gestures (`touch-action: auto`), as a phone shows the console zoomed;
   and the row of the buttons is hidden only when neither class is set. Outside the shell
   the 🎥 button is as wide as the widgets.

   Checked in headless Chrome (1920 × 1200, over the DevTools protocol) against a local
   Jetty with the real `Servlet`, `DoorCameraHandler`, `DoorCameraWebSocketHandler`,
   `ServletActionHandler` and the static pages, and a fake camera that sends real JPEG
   frames; a second server had no door camera. 56 checks pass:
   - console with a camera: 🎥 shown and 📷 hidden; no camera connection before the view; the
     picture arrives from `/rest/doorcamera/stream?connection=1`; the buttons do nothing in
     the first second; no status request while the view is shown, and again after it; 🚪
     calls only the servlet action (the door opener of `DoorCameraHandler` is not called,
     the state stays hidden) and turns green; a new connection after 5 s with at most 2
     clients on the camera; 🏠 closes the view and the camera loses its client;
   - camera answering 503: "Kamera nedostupná", then the picture when it answers again; a
     camera that goes silent: the message, then the picture again;
   - timeout: the view stays 64 s after the button when touched at 40 s, and closes 60 s
     after that touch;
   - without a door camera: no button row, no page error;
   - phone (390 × 844, mobile emulation, layout 980 px wide): the button, the picture, both
     view buttons inside the window;
   - tablet shell: both console buttons; 🎥 of the console opens the view of the shell, the
     one of the console stays hidden; the stream goes through home-controller; 🚪 calls
     `POST /rest/doorcamera/open` and home-controller holds the view; 🏠; a ring shows the
     camera; 📷 goes to the photo frame; the camera loses its client.

   Not checked there: the real camera, a real phone (zoom gestures, the size of the
   buttons: 120 px of a 980 px wide layout), the tablet itself.
5. ✅ `./gradlew compileJava compileTestJava` and the app tests
   (`:app:test --tests "*DoorCameraHandlerTest"`; no hardware).

   2026-12-27: both pass, 12 tests.
6. ✅ Documentation: `doc/door-camera.md` (stream through home-controller, the option
   now means "as the home Pi reaches it", the console view, the door opener of the
   console), `CLAUDE.md` description of `doc/door-camera.md`.

   2026-12-27: also `doc/photo-frame.md` (the console buttons, the option) and
   `RaspberryPI/Install.md` §16 (the option is the address for home-controller; the value
   on the Pi stays).
7. ✅ Deploy only when the owner asks; the owner checks on the tablet (latency, two
   connections at the swap, 30 fps full screen) and on the phone over the VPN.

   2026-12-27: deployed with `deploy-pi.sh` at 14:12 on the owner's order (the lights that
   were on, Prádelna 2 and 3, were set again). The start is clean: the only ERROR kind of the
   new log, `Failed to refresh Robonect state`, is in every log before the deploy too. Checked
   on the deployed application:
   - `GET /rest/doorcamera` gives the path; the stream through home-controller has the
     content type of the camera and 29.7 fps (42 Mbit/s in daylight); also over the VPN
     address of the Pi.
   - Headless Chrome on the Mac, 19 checks pass: the console shows 🎥, the picture of the
     real camera (1280 × 800) arrives 0.1 s after the button, the connection is replaced
     every 5 s with at most 2 clients on the camera and the picture stays, 🏠 closes the
     view and the camera loses its client; the same through the shell page `/tablet`. The
     door opener was not pressed and the sign of life of the page was blocked, so the screen
     control of the tablet did not see the Mac.
   - The wall tablet: its page was still the one loaded before the deploy. In the first
     view after it (movement, 14:14 to 14:16) the camera logged only clients with the address
     of the home Pi, a new one every 5 s; before the deploy they had the address of the
     tablet. So the old page takes the stream through home-controller too.
   - No `Door camera stream` WARN and no `failed to process` in the log after all of it.
   - Delay: measured on the Pi and on a Mac on Wi-Fi, numbers in `doc/door-camera.md`
     ("Stream through home-controller"). No difference to the direct way with one viewer;
     with the tablet and the Mac watching at once the Mac fell up to 1 s behind for some
     seconds (finding 1 of the review, or the Wi-Fi itself).

   2026-12-27: tested by the owner: the tablet, a phone, and over the VPN, where the picture
   is slower but usable. The issue is closed. The list below stays as it was written; the
   owner did not say anything about 🚪 of the camera page.

   Left for the owner: the view on the tablet itself (delay, daylight, the page after its
   reload), a phone on the Wi-Fi and over the VPN (the size of the buttons, the zoom, the
   delay), and 🚪 of the console.

## Code review (2026-12-27)

Review of the implementation commit by a separate agent: all changed files and their
neighbours read, the unit tests run, and the proxy tried in a throwaway harness (real
`Servlet` and handler on Jetty, a fake camera, raw-socket clients). No bug that breaks the
feature. Found correct there: a page that leaves mid-stream (DEBUG, camera connection closed
in about 50 ms, no ERROR), a client that stops reading (thread released after the 30 s idle
timeout of Jetty), a client that resets while the camera still answers, HEAD = 405, an
HTTP/1.0 client, every blocking call bounded (connect 2 s, read 5 s, write 30 s).

1. ✅ **Risk: one more hop of buffering.** (2026-12-27, evening: the risk was real. A reader
   held to 2 Mbit/s got frames 4.7 s old through home-controller and 1.5 s old from the
   camera; over the VPN the lit picture fell 2 to 4 s behind. Done: `MjpegFrameReader` cuts
   the stream into frames, `DoorCameraHandler` keeps only the newest one for the page and
   sets the send buffer to 64 KB. Afterwards 1.15 s for the reader held to 2 Mbit/s, and 0.2
   to 0.4 s over the VPN with the dark picture. Tests: `MjpegFrameReaderTest`, and
   `slowPageGetsFewerFramesNotOldOnes` in `DoorCameraHandlerTest`. Not checked yet: the lit
   picture over the VPN and daylight on the tablet.)
   (Earlier the same day, ❌: nothing changed in the code. The
   owner tested the tablet, a phone and the VPN: over the VPN the picture is slower but
   usable, so no snapshot mode for now. It stays described as a known limit in
   `doc/door-camera.md`.) With a viewer slower than the stream the frames
   wait in the buffers of two connections, so the picture can fall behind and jump back with
   every new connection (5 s). Reasoned, not measured. Nothing changed in the code; written
   to `doc/door-camera.md` ("Stream through home-controller") and to be looked for in step 7,
   on the phone over the VPN and on the tablet in daylight. If it shows: snapshot mode
   (decision 4) or dropping frames in the proxy.
2. ✅ **Stale option description.** `default-app.properties` (shown on the options page) and
   the header of `doorCamera.css` still spoke of the tablet. Both reworded.
3. ✅ **A WARN per connection for a camera that accepts and stays silent**, about 10 a
   minute per viewer, and WARN / INFO in turns. Now one flag for both failures: a WARN for
   the first failure after a connection that got data, DEBUG after it, and the INFO
   (`the camera sends again`) only when data arrive, not at the status 200.
4. ✅ **The console view went on streaming on a hidden page** (a locked phone, another tab)
   until the 60 s ran out. The view now closes when the page gets hidden.
5. ✅ **No CORS header on the state**, so a console served from another address
   (`default.backed.url`) found no camera. `GET /rest/doorcamera` now sends
   `Access-Control-Allow-Origin: *`, as the other REST handlers do. The tablet shell on
   such a host is not covered (its buttons and the web socket were never meant for it).
6. ✅ **`sendStream` promised to throw nothing but an address that is no URI would.** Not
   reachable (the option is checked before the handler exists); the URL is now built once in
   the constructor.
7. ✅ **Redirects of the camera were followed.** Turned off; a redirect is a 502.
8. ✅ **Test gaps.** Added: a page that leaves logs "the page is gone" at DEBUG and neither
   a WARN nor an ERROR of `Servlet`; the failing camera is warned about once, with the INFO
   in between; a redirect is not followed. The read timeout of the silent camera test is 1 s
   instead of 300 ms, as it also covers the wait for the headers.

Checked again in headless Chrome after the fixes, with 4 more checks for the hidden page:
60 of 60 pass.

## Camera on its own page (2026-12-27)

The owner, after the first deploy: Back of the browser does not close the camera. The view
was a layer of the console page, so the browser had nothing to go back to and left the
console. Decided with the owner: the camera of the console is a page of its own.

- ✅ `/camera` (`camera.html`, `camera.js`), registered by `PiConfigurator` only with a door
  camera. The 🎥 button of the console goes there (`location.assign`); inside the tablet
  shell it still calls the shell.
- ✅ The page holds what the layer did: the stream, 🏠, 🚪 by the servlet action, 60 s
  without a touch, no stream while hidden. 🏠 and the 60 s go back in the history when the
  page was opened from the console, and to the console when it was opened by its address
  (a shortcut on a phone). A hidden page now only drops the stream and takes it again when
  shown, as the page has nothing else to show.
- ✅ Removed from the console: the layer in `floorPlan.html`, its code in `floorPlan.js`,
  the rules in `floorPlan.css`, and `Status.pause()` / `resume()`, which nothing uses any
  more (the console is not loaded while the camera page is shown).
- ✅ The page has a `viewport`, so on a phone the buttons have their full size (they were
  120 px of a 980 px wide layout in the console) and the picture can be zoomed.
- Alternative not taken: keep the layer and add a history entry when it opens. Less code,
  but no address for a shortcut, and a reload with the view open leaves an empty step in the
  history.

Checked in headless Chrome against the local server with a fake camera, 45 of 46 checks pass:
- the console has no camera layer; 🎥 goes to `/camera`, the picture arrives through
  home-controller, no status request of the console meanwhile; 🚪 calls only the servlet
  action;
- Back of the browser returns to the console, which draws and asks for the status again, and
  the camera loses its client; Forward shows the camera again; 🏠 goes back in the history
  without a new entry;
- a hidden page takes no stream and shows the picture again afterwards; 60 s without a touch
  (restarted by a touch) return to the console;
- opened by its address: the picture, 🏠 goes to the console and the camera page is not left
  in the history;
- without a door camera: no button, `/camera` and `/camera.html` end in the console;
- phone (390 × 844): the page is 390 px wide, both buttons inside the window;
- tablet shell: 🎥 of the console opens the view of the shell and the console stays on `/`.

The one that fails is "no page errors": `status.js` logs its `Refresh inProgress, skipping the
refresh...` a few times when the console comes back from the page cache of the browser with a
request that was in flight. The refresh goes on: 5 status requests in 4 s after each way of
return (Back, 🏠, `history.back()`), the page restored from the cache every time.

Deployed with `deploy-pi.sh` at 16:38 (the six lights that were on were set again); the start
is clean, the only ERROR kind is again `Failed to refresh Robonect state`. Checked on the
deployed application in headless Chrome, 19 checks pass: 🎥 of the console goes to `/camera`
and the picture of the real camera (1280 × 800) arrives and stays over a swap of the
connection; Back returns to the console and the camera loses its client; Forward shows the
camera again; 🏠 returns; the page opened by its address shows the picture and 🏠 goes to
the console; the shell page `/tablet` still opens its own view. The door opener was not
pressed. No `Door camera stream` warning and no `failed to process` in the log afterwards.

2026-12-27: tested by the owner on the tablet, on a phone and over the VPN (slower there, but
usable). Left for him at that time, as in step 7: the page on a phone (Wi-Fi and VPN, Back of the phone,
a shortcut to `/camera`), 🚪 of the page, and the view on the tablet.

## Resolution

Closed on 2026-12-27.

- `GET /rest/doorcamera/stream` in `DoorCameraHandler` passes the camera stream through
  home-controller for every page, the wall tablet included; the state names the stream by
  that path and `doorCamera.streamUrl` is the camera address for home-controller only.
- The console shows 🎥 wherever home-controller has a door camera. Outside the tablet shell
  the button goes to the camera page `/camera` (`camera.html`, `camera.js`): the stream, 🏠,
  the door opener by the relay only, 60 s without a touch. The first version, a layer inside
  the console, was replaced the same day because Back of the browser left the console.
- Commits: `7573e80` (stream and the first console view), `005fd51` (code review findings),
  `dd8a9f2` (camera page), with `dbf77c8` and `e10c36f` for the records of the two deploys.
- Tests: `DoorCameraHandlerTest` (14 tests, fake camera on a local port); the pages checked
  in headless Chrome locally and against the deployed application.
- Tested by the owner on 2026-12-27: the wall tablet, a phone, and over the VPN. Over the
  VPN the picture is slower, but usable.
- Documentation: `doc/door-camera.md` ("Stream through home-controller", "Camera page").
- Not done here, see below: the firewall on the camera Pi, a snapshot mode, the second camera.

## Later, not part of this issue

- The camera Pi accepts ports 8080/8081 only from the home Pi (firewall), recorded in
  `doc/door-camera.md`.
- Snapshot mode for the phone over the VPN (decision 4).
- The second camera (port 8081) in the view.
