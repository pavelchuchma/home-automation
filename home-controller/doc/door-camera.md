# Door camera (Raspberry Pi Zero 2 W)

Two identical USB webcams on a separate Raspberry Pi Zero 2 W stream MJPEG over wired
Ethernet, through a USB hub with built-in Ethernet; Wi-Fi stays connected as a fallback.
home-controller shows camera 1 on the wall tablet when the door bell rings or the PIR at the
entrance sees movement; see [View on the wall tablet](#view-on-the-wall-tablet). A button of
the console opens it on every device as a page of its own; see [Camera page](#camera-page). The
pages get the stream from home-controller, which passes it through. This document
describes the device, how it is set up, how to check it, and the tablet side. Design and
history in "Door camera view" of [todo/008-photo-frame.md](todo/008-photo-frame.md) and in
[todo/_018-door-camera-in-console.md](todo/_018-door-camera-in-console.md).

The camera Pi is not the home-automation Pi, so its setup is here and not in
`RaspberryPI/Install.md`. Its hostname stays out of git: this document writes
`<camera-host>`.

## Hardware

- **Raspberry Pi Zero 2 W**: 4 × Cortex-A53, 512 MB RAM (415 MB visible to Linux), Wi-Fi
  2.4 GHz 802.11n only, with a small on-board antenna. 16 GB microSD card.
- **Cameras: 2 × HP Webcam HD 3300** (USB `03f0:e307`, driver `uvcvideo`), the second one
  since 2026-12-05. They are plugged into the hub (below), which sits on the Pi's "USB" port
  (not "PWR") through an OTG adapter. The cameras are powered by the Pi, so the supply must be
  5 V / 2.5 A. The cameras have **no serial number**, so Linux cannot tell them apart by
  themselves; they are told apart by the hub port they are plugged into (see "systemd
  service").
- The camera has fixed focus and auto exposure, no IR, and is not weatherproof. Reasons for
  choosing it over the other cameras are in todo 008.
- **USB hub with Ethernet** (since 2026-12-05): one dongle on the OTG adapter that holds a
  Genesys Logic 4-port USB 2.0 hub (`05e3:0610`) and, behind it, a Realtek RTL8153 gigabit
  Ethernet adapter (`0bda:8153`, kernel driver `r8152`) on hub port 2. The cameras are on hub
  ports 1 and 4. The Zero has a single USB 2.0 port, so both cameras and Ethernet share
  480 Mbit/s; Ethernet links at 1000 Mbit/s full duplex but cannot reach that.

## How the stream works

One `ustreamer` per camera reads MJPEG frames from it and serves them over HTTP without
re-encoding. The camera sends ready JPEG frames, which `ustreamer` logs as
"Switching to HW encoder: the input is (M)JPEG". The CPU stays almost idle; the limit is the
network: with 2.4 GHz Wi-Fi it was the stream's bottleneck, over Ethernet it is not (see the
measurements below). Every client gets its own copy of the stream.

Camera 1 (hub port 1) is on HTTP port **8080**, camera 2 (hub port 4) on **8081**. Each port
has the same endpoints; for camera 2 replace 8080 with 8081:

| Endpoint | What it gives |
|---|---|
| `http://<camera-host>:8080/stream` | MJPEG stream (`multipart/x-mixed-replace`), for `<img src>` |
| `http://<camera-host>:8080/snapshot` | one JPEG picture |
| `http://<camera-host>:8080/state` | JSON: resolution, `online`, `captured_fps`, number of clients |
| `http://<camera-host>:8080/` | small HTML page with links to the above |

There is no authentication and no HTTPS. The stream is reachable by anyone on the LAN.

### Camera formats

From `v4l2-ctl -d /dev/video0 --list-formats-ext` on the Zero:

- **MJPG**: up to 1280×800; every size up to 1280×800 at 30 fps.
- **YUYV** (uncompressed): up to 640×360 at 30 fps; 1280×720 and 1280×800 at 10 fps only.
- Frame rates are fixed steps: 30, 20, 15, 10 and 7.5 fps.

The sensor is natively **1280×800** (16:10). 1280×720 is a crop of it: the same picture with
40 rows cut off at the top and 40 at the bottom, at the same scale (compared on two frames
taken right after each other). So the service uses 1280×800, which shows 11 % more height.

`desired_fps` in `/state` is only what `--desired-fps` asks for; `captured_fps` is what the
camera delivers.

The camera also creates `/dev/video1`, a metadata node with no picture. The
`/dev/video10`–`video31` nodes belong to the Pi's own codec/ISP hardware.

### Measured (2026-12-02)

At a desk inside the house, in the evening, with dark room light, 1280×720 MJPEG at a
requested 15 fps:

- the camera delivered **about 8 fps**. Auto exposure lengthens the frame time in the dark,
  so the camera cannot reach 15 fps. Still to be checked in daylight;
- **3.6 Mbit/s** for one client, about 56 KiB per frame;
- CPU about 90 % idle while streaming; about 270 MB of RAM available;
- Wi-Fi signal -57 dBm. This was **not** measured at the door.

### Measured (2026-12-05)

Still inside the house, about 16:40, 1280×720 MJPEG at a requested 15 fps:

- **Frame rate follows the room light**: 15 fps with the room light on, 7–8 fps in the dark.
  Auto exposure (`auto_exposure = 3`, aperture priority) lengthens the exposure beyond the
  frame time. The camera has no `exposure_auto_priority` control, so the only way to a fixed
  frame rate is manual exposure (`exposure_time_absolute`, in units of 100 µs; at most 660 for
  15 fps), which then does not adapt to the light.
- The Pi is not the limit: CPU about 95 % idle, `vcgencmd get_throttled` = `0x0`.
- Stream for one client in the dark: **about 5.2 Mbit/s**, about 80 KB per frame. At 15 fps in
  light that is about 10 Mbit/s, at 30 fps about 20 Mbit/s. (Too low: measured in light
  later the same day, 30 fps took 32–44 Mbit/s; see "Measured with two cameras".)
- Wi-Fi of the Pi: 2.4 GHz, link rate 270 Mbit/s, signal -51 dBm, almost no TX retries.
- Throughput over SSH, 50 MB from `/dev/zero`, to a Mac on the 5 GHz band of the same network:
  **Pi → Mac 9.2 Mbit/s**, Mac → Pi 33.2 Mbit/s. SSH encryption on the Zero may lower these
  figures; `iperf3` is not installed. The direction the stream uses is the slow one, so 15 fps
  in full light is already near this figure, and 30 fps at 1280×800 would not fit.
- Ping: 0 % loss, 5–76 ms, 48 ms on average.

### Measured over Ethernet (2026-12-05)

Evening, with the Pi in the same place as for the Wi-Fi measurement above and the same method
(50 MB over SSH, each direction twice, to the same Mac):

| | Ethernet | Wi-Fi (above) |
|---|---|---|
| Pi → Mac (the stream's direction) | **136 Mbit/s** | 9.2 Mbit/s |
| Mac → Pi | **119 Mbit/s** | 33.2 Mbit/s |
| Ping (20 packets) | 0 % loss, 3.2–6.9 ms, **3.7 ms** on average | 0 % loss, 5–76 ms, 48 ms on average |

- The stream's direction is about 15× faster than over Wi-Fi. 1280×800 at 30 fps in full light
  (32–44 Mbit/s per camera, measured below) fits, even for two cameras.
- About 130 Mbit/s is most likely the limit of SSH encryption on the Zero or of the Mac's own
  link, not of the adapter or the USB 2.0 port.
- Wi-Fi was not measured at the same moment: traffic goes over the cable while it is plugged
  in (see "Network" under Installation).
- Decision: the cable is the better choice for this camera.

### Measured with two cameras (2026-12-05)

Evening, room light on, both cameras at 1280×800 MJPEG and 30 fps, each stream read from the
Mac for 15 s, first each camera alone, then both at once:

| | fps | Frame size | Throughput |
|---|---|---|---|
| Camera 1 alone | 30 | 135 KB | 32.1 Mbit/s |
| Camera 2 alone | 30 | 184 KB | 43.8 Mbit/s |
| Both at once: camera 1 | 30 | 139 KB | 33.1 Mbit/s |
| Both at once: camera 2 | 30 | 178 KB | 42.3 Mbit/s |

- The cameras do not slow each other down: the same fps and throughput alone and together.
  The first frame came 170–190 ms after connecting, the first second had 25–26 frames, then
  a steady 30.
- With room light off, both gave 7–8 fps and about 4 Mbit/s each (auto exposure).
- No kernel errors (no `No space left on device` from the USB bandwidth reservation); CPU
  about 89 % idle, `vcgencmd get_throttled` = `0x0`.
- Frame size depends on the scene; camera 2 had more detail in view. Plan for about
  **45 Mbit/s per camera and client** at 30 fps in light.
- `eth0` sent about 111 Mbit/s during the test, as one more client (a browser) was watching.
  So the single USB 2.0 port carried about 75 Mbit/s from the cameras and 111 Mbit/s out at
  the same time without loss.

### Checked on the wall tablet (2026-12-05)

First the owner opened a camera's `/stream` in the tablet's ordinary browser, outside
FreeKiosk: the picture shows and is smooth.

Then inside FreeKiosk, in the evening with room light (both cameras at 30 fps): FreeKiosk
loaded the home-controller page `/tablet`, and `POST /api/js` added a full-screen overlay
with `<img src="http://<camera-ip>:8080/stream">` (and 8081). The page reported the result
back with image requests to a temporary HTTP server on the camera Pi.

- **Plain HTTP works inside the page.** The page itself is plain HTTP, so an HTTP stream
  from another host and port is not mixed content, and `<img>` needs no CORS. Both streams
  loaded at 1280×800. This would break if `/tablet` moved to HTTPS: Android WebView blocks
  mixed content by default. HTTPS is needed only for WebRTC / `getUserMedia` (a two-way
  intercom), not for MJPEG.
- **`<camera-host>` (a `.local` mDNS name) does not resolve on the tablet** (Android 11):
  an `<img>` with the hostname failed, the same with the IP address loaded. home-controller
  must address the cameras by IP. Give the camera's Ethernet interface a DHCP reservation on
  the router and keep the address in local, git-ignored config. Use the Ethernet address,
  not the Wi-Fi one: the Wi-Fi address works only while Wi-Fi stays connected.
- **Two streams at once do not keep up.** The tablet took only 14 and 23 fps, and the owner
  saw the picture about 1 s behind. The tablet's Wi-Fi is the limit: 5 GHz, signal
  -53 dBm, link speed 86 Mbit/s (`/api/status`), while two streams in light need about
  75 Mbit/s. Frames the tablet cannot take pile up in the TCP buffers, hence the delay.
- **One stream full screen keeps up:** the tablet took a steady 30 fps for 90 s. The owner:
  smoother, still slightly behind, but usable.
- To show both cameras at once, the second one would need a smaller stream (for example
  640×400 at 15 fps; `ustreamer` serves one size per instance), or the page switches
  between the cameras instead.
- `/api/screenshot` returned a blank page while FreeKiosk showed the raw `/stream` URL,
  but the real picture with an HTML page holding the `<img>`.

Still to be checked: the frame rate at the door, and in daylight; throughput without SSH
(`iperf3`); the delay of one stream on the tablet, measured rather than seen.

## View on the wall tablet

Status 2026-12-06: built, covered by unit tests and checked in headless Chrome with a fake
stream. Not deployed, not turned on on the Pi (the option is empty) and not tried on the
tablet yet. The findings of its code review are in
`todo/_012-door-camera-review-findings.md`.

Status 2026-12-07: deployed on the Pi (the build of 2026-12-06) and turned on: the option is
set and the log says `Door camera control started`. First try on the tablet (owner): 📷 shows
the camera and the door opener of the view opens the door. A ring, movement and the wake of the
screen for a view are not tried yet; the list is in todo 008, "To check on the tablet".

Status 2026-12-27: the stream goes through home-controller and the console has a button to
the camera page (todo 018); covered by unit tests against a fake camera and checked in
headless Chrome.
Deployed the same day; the first view of the tablet after it (movement, with the page still
loaded from before the deploy) took the stream through home-controller: the camera logged
only clients with the address of the home Pi, a new one every 5 s. Tested by the owner the
same day on the tablet, on a phone and over the VPN: it works, over the VPN the picture is
slower but usable.

The tablet page `/tablet` ([photo-frame.md](photo-frame.md)) has the camera as a layer above
the console and the photo frame. `DoorCameraController` in home-controller decides when it
shows; the page only follows. Only the Pi deployment (`PiConfigurator`) has it, and only
camera 1 is shown.

### Behaviour

The view is on while one of its parts holds:

| Part | Starts | Ends |
| --- | --- | --- |
| ring | a button of the door bell (`zvonekLevySw`, `zvonekPravySw`) | 60 s after the last ring |
| movement | activation of `pirVchH` ("Vchod hore"), unless muted or blocked by the limit | 30 s after the deactivation; at once when the PIR gets muted; 3 minutes after its start (limit) |
| door opener | the door button of the view | 30 s after the press |

- **Mute:** an edge of a vestibule PIR (`pirZadHVch`, `pirZadHCh`) or the Home button mutes
  the entrance PIR for 10 s. Somebody who leaves the house walks through the vestibule
  first and does not start a view. A muted PIR neither starts nor holds a view; a ring is not
  touched. A PIR still active when the mute runs out starts nothing, only its next activation.
  It was 3 minutes until 2026-12-27; with that, movement at the door showed nothing for
  3 minutes after every Home. The vestibule PIRs are not bound at present
  (`doorCameraVestibule` in `PiConfigurator`), so only Home mutes.
- **Limit:** after a movement view ran into its 3 minutes, the PIR starts a view again only
  when it was inactive for 60 s before the activation.
- **Home** ends the whole view and mutes the PIR; a ring right after it shows the camera again.
  Home in a view on demand (🎥) only closes that view and mutes nothing. The photos button
  (📷) does the same as Home, only the tablet then shows the photo frame.
- Accepted: somebody coming home is seen by the entrance PIR first, so the camera shows for
  the few seconds until a vestibule PIR mutes it.
- The times are constants in `PiConfigurator.createDoorCameraController()`.

### Screen

`TabletScreenController` wakes the screen for a view and turns it off after it (details in
[photo-frame.md](photo-frame.md#screen-control)):

- A ring wakes a screen that home-controller turned off, also in the quiet hours (01:00 to
  06:00); movement only outside them. Whether the screen is off is checked on the thread of the
  screen control, so a view that starts while the screen is being turned off wakes it again.
- While the tablet wakes (up to a minute after hours of sleep), no part of the view ends by
  its time; the times start again when the wake is over. A wake that reports no end counts as
  over after 5 minutes.
- A door view is not presence. When nobody came meanwhile (a PIR of the tablet, a touch), the
  screen that the view turned on goes off at the end of the view.
- A parked controller (tablet off the charger, another app in front) calls nothing. A page
  that is visible anyway still shows the camera.

### Page

- The camera covers whatever is shown. Afterwards the console comes back with its idle time
  from zero, the photo frame on the same photo with its time from zero, the day view on the
  same photo.
- The stream is an `<img>` that exists only while the view is shown, so the camera sends
  nothing otherwise. When a connection has no picture after 4 s: "Kamera nedostupná" and a new
  try every 2 s; the buttons work meanwhile.
- A stream that stops gives no error in the browser, only its last picture. So every 5 s the
  page opens a new connection in a second `<img>` under the shown one and removes the old image
  once the new one has a picture; the camera sees a second client for a moment. A stopped
  stream gives the message after at most 9 s. Each connection adds `?connection=N` to the
  address, which home-controller does not pass on to the camera.
- Buttons over the video: Home (🏠, bottom left) goes to the console; photos (📷, beside
  Home) goes to the photo frame, to the same photo when the frame was under the camera; the
  door opener (🚪, bottom right) runs the `bzucakDvere` relay for 5 s, one tap, no
  confirmation, and stays green for those 5 s. All three ignore taps for the first second
  after the view appears and are dimmed meanwhile, so a tap aimed at the console or the frame below opens no door.
- 🎥 among the photo frame buttons, or below the widgets of the console, opens the view on
  demand. Inside the shell the button of the console opens this view, not the camera page.
  It is local to the page: closed after 60 s without a touch (`cameraSeconds` in
  `getPhotoFrameConfig()`), back to the frame or the console it covered. A view of
  home-controller takes it over and then ends it.
- The page asks `GET /rest/doorcamera` at its load and opens the web socket when the answer
  names a stream. While home-controller has no door camera it asks again every 30 s, and
  there is no 🎥 button.
- When the socket is closed for 10 s, a view shown by home-controller is closed, so a stopped
  home-controller does not leave the camera on. The socket reconnects every second. The page
  asks for the state again when it becomes visible.
- The state request, the socket, the buttons and the stream all go to `getBaseUrl()`, so the
  page never shows the state or the picture of one server and opens the door of another. The
  state names the stream by its path only.

### Option

`doorCamera.streamUrl` in `cfg/app.properties`: the stream as home-controller reaches it,
`http://<camera-ip>:8080/stream`; use the Ethernet address of the camera Pi (see "Checked on
the wall tablet"). No page gets this address. Empty = no door camera: no controller, no
handlers, no 🎥 button, the bell and the PIRs work as before. It is read at start-up only. A
malformed URL is rejected when the option is saved; found at start-up, it is logged at ERROR
and the door camera stays off.

### Stream through home-controller

`GET /rest/doorcamera/stream` passes the stream of the camera on, for the tablet and for
every other page. So a page needs only the address of home-controller: it works over the VPN,
where the camera Pi is not reachable, and the stream is on the same server as the page.

- Each request opens its own connection to the camera (connect timeout 2 s). The content
  type of the camera is passed on.
- **A slow page gets fewer frames, not old ones.** A thread of its own ("DoorCameraStream")
  reads the camera as fast as it sends and cuts the stream into frames (`MjpegFrameReader`:
  the headers of a part, the picture by its `Content-Length`, and the boundary line after
  it). It keeps only the newest frame for the page; a frame the page did not take before the
  next one came is left out. The thread of the request sends a frame, and when that is done
  takes the newest one. The send buffer of the connection to the page is set to 64 KB
  (`SEND_BUFFER_SIZE`), as what waits there is old when it arrives. The first frame is
  always sent: it holds the boundary line that opens the stream.
- A stream that cannot be cut into frames (no `Content-Length`, as with `advance_headers=1`
  of `ustreamer`) is passed on byte by byte as it comes, with one WARN; a slow page then sees
  it late again.
- A camera that does not answer, or answers with another status than 200 (a redirect is not
  followed): `502`. The page shows "Kamera nedostupná" and tries again.
- A camera that sends nothing for 5 s ends the stream; the next connection of the page then
  fails or gets pictures again.
- A page that is gone (it drops a connection every 5 s by design) ends the request, and the
  reading thread closes the connection to the camera with the next frame.
- Each viewer holds one thread of the web server and one reading thread for the time of the
  stream.
- The stream now counts into the 6 connections a browser opens to one server: 2 streams while
  the page replaces the connection, the status requests of the console inside the tablet
  shell and the photos of the frame.
- Measured on 2026-12-27 in daylight (frames of about 177 KB, 42 Mbit/s), as the age of a
  frame at its arrival (the `X-Timestamp` of `ustreamer`), in connections of 5 s:
  - on the home Pi itself: 30 fps both ways; a frame is 3 to 16 ms old straight from the
    camera and 7 to 20 ms through home-controller, with a single frame of about 150 ms every
    few seconds;
  - on a Mac on Wi-Fi: 30 fps both ways and no difference in the age that could be told from
    the noise of the Wi-Fi (single frames of 100 to 400 ms late on either way);
  - the same Mac while the tablet showed the camera too (two viewers on the Wi-Fi, 84 Mbit/s):
    8 to 25 fps for the first 5 s and frames up to 1 s old, then 30 fps again. The direct
    way was not measured in that moment.
- Not measured: the delay as seen on the tablet and on a phone over the VPN. The owner tried
  both on 2026-12-27: fine on the tablet and on a phone, slower over the VPN but usable (from
  the Mac over the VPN address the stream came at about 6.5 Mbit/s).
- The numbers hold only for a viewer whose link is faster than the stream. On a slower
  link (a phone over the VPN, the tablet on weak Wi-Fi in daylight) the frames wait in the
  buffers of two connections instead of one, so the picture can fall behind and jump back to
  now with each new connection, every 5 s. If that shows, the answer is a snapshot mode
  (todo 018, decision 4) or dropping frames here.
- Measured for a slow viewer on 2026-12-27, in the evening (the camera gave 7.7 fps; frames of
  57 KB in the dark, 3.6 Mbit/s, and about 220 KB with the light at the entrance on,
  13.6 Mbit/s):
  - over the VPN address of the home Pi, from the Mac at home (the tunnel passed about
    5 Mbit/s): with the dark picture 7.6 fps and frames 0.1 s old (0.6 s at most); with the
    lit picture 2.8 fps and frames 1.5 to 2 s old, up to 4 s and still growing after 20 s;
  - a reader on the LAN held to 2 Mbit/s (dark picture): frames 1.5 s old straight from the
    camera, 4.7 s through home-controller; held to 1 Mbit/s: 3.2 s and 11 s.

  So for a viewer slower than the stream home-controller made the delay about three times
  what the camera alone gives. That was before the frames were left out.
- Measured the same evening with the frames left out (dark picture, 7.7 fps, 3.7 Mbit/s):
  - a viewer on the LAN at full speed: 7.7 fps and frames 10 ms old, both straight from the
    camera and through home-controller;
  - a reader held to 2 Mbit/s: frames 2.0 s old straight from the camera, 1.15 s through
    home-controller (4.7 s before); held to 1 Mbit/s: 3.2 s and 2.1 s (11 s before). What is
    left is the send buffer, the frame that is being sent and the buffer of the reader;
  - over the VPN address (round trip 42 to 198 ms, 77 ms on average): 6.0 to 7.4 fps, frames
    0.2 to 0.4 s old in the middle, 1.3 s at most, and not growing.

  Not measured yet with the frames left out: the lit picture over the VPN, and daylight
  (42 Mbit/s) on the tablet. A send buffer of 64 KB carries about its size per round trip,
  so on a link with a long round trip it can hold the stream below what the link would
  carry; frames are then left out, the picture does not fall behind.

### REST and web socket

`DoorCameraHandler` at `/rest/doorcamera`:

| Request | Answer |
| --- | --- |
| `GET` | the state, as in the web socket message; with `Access-Control-Allow-Origin: *`, so a console served from another address (`default.backed.url`) finds the camera too |
| `GET /stream` | the camera stream, see [Stream through home-controller](#stream-through-home-controller); `502` when the camera does not answer |
| `POST /home` | ends the view and mutes the entrance PIR, 204; the page sends it only for a view shown by home-controller |
| `POST /open` | runs the door opener and holds the view for 30 s, 204 |

Other methods answer 405, other paths 404.

`DoorCameraWebSocketHandler` at `ws://<pi>/web-socket/tablet` sends the state to every
connected page on a change, to a page when it connects, and as the answer to the text message
`state`:

```json
{"show": true, "reason": "ring", "streamUrl": "/rest/doorcamera/stream"}
```

`reason` is the part that holds the view: `ring`, `movement` or `door_opener` (a ring before
movement before the door opener), `null` when hidden. `streamUrl` is always there: the path
of the stream on home-controller, to which the page adds `getBaseUrl()`. A page can get the
same state twice.

The handler pings every connected page each 60 s. Jetty closes a web socket without traffic
after 5 minutes, and the state changes only with a ring or movement; without the ping the page
would lose the connection and reconnect all day.

### Components

| Part | Where | What it does |
| --- | --- | --- |
| `DoorCameraController` | `extensions/.../external/tablet/` | the parts of the view, the mute and the limit, on its own thread ("DoorCameraController"); the sensor actions only queue work |
| `TabletScreenController` | same | implements `DoorCameraController.Screen`: the wake and the screen off after the view |
| `DoorCameraWebSocketHandler` | `app/.../servlet/ws/` | the state for the pages, sent on its own thread |
| `DoorCameraHandler` | `app/.../servlet/rest/` | Home, the door opener, the state, the stream |
| `MjpegFrameReader` | same | cuts the stream of the camera into frames that can be left out |
| `doorCamera.js`, `doorCamera.css`, `tablet.js` | `app/src/main/resources/servlet/content/` | the camera layer; `tablet.js` switches the views and owns the socket |
| `floorPlan.js`, `floorPlan.css` | same | the 🎥 button of the console |
| `camera.html`, `camera.js` | same | the camera page `/camera`, registered by `PiConfigurator` only with a door camera |

### Log

At INFO:

```
Door camera control started, view for 60 s after a ring, 30 s after movement
Door camera shown (ring | movement | door opener)
Door camera hidden after 62 s (timeout | home | muted | limit)
Tablet screen on (door)[, page loaded]
Tablet screen off after the door view
Door camera view off: doorCamera.streamUrl not set
```

`Door camera view off: doorCamera.streamUrl: Invalid URL …` is an ERROR;
`Door camera: the wake of the tablet reported no end in 5 min` a WARN. The mute and an ignored
movement are DEBUG only, as the vestibule PIRs fire all day.

The stream:

```
WARN  Door camera stream: no answer of the camera: java.net.ConnectException: Connection refused
WARN  Door camera stream: the camera stopped: java.net.SocketTimeoutException: Read timed out
INFO  Door camera stream: the camera sends again
WARN  Door camera stream: not cut into frames, a slow page will see it late: a part without Content-Length
```

`no answer` (no connection, or another status than 200) and `the camera stopped` (silent for
5 s, or the connection broke) are a WARN only for the first failure after a connection that
got data, as a page asks again every few seconds; the failures that follow are DEBUG
(`still failing, …`), until `the camera sends again`. `not cut into frames` is logged once
after a start: the stream of the camera has another shape than expected and is passed on
whole. A page that is gone is DEBUG too. No
line says that somebody watches. The DEBUG lines are not written by the application as it
is set up (`logback.xml` has `org.chuma.homecontroller.app` at INFO); who watched and when
is in the journal of `ustreamer` on the camera Pi (`Registered client`).

### Tests

No test talks to the camera, the tablet, the bell or the door opener:

```
./gradlew :extensions:test --tests "*DoorCameraControllerTest*" --tests "*TabletScreenControllerTest*"
./gradlew :app:test --tests "*DoorCameraHandlerTest*" --tests "*MjpegFrameReaderTest*"
```

`DoorCameraControllerTest` drives the controller with a clock; `DoorCameraHandlerTest` starts
a local Jetty with both handlers and follows a ring over HTTP and the web socket. For the
stream it starts a fake camera on a local port: the bytes and the content type arrive, a page
that leaves closes the connection to the camera and logs no error, a camera that is down or
answers an error or a redirect gives 502, a silent camera ends the stream, a failing camera
is warned about once, a stream without frame lengths is passed on whole. A slow page is
tested without a network (the buffers of the system would hide it): a camera stream of
100 frames a second and a page that takes a tenth of it; the page gets whole frames, fewer of
them, each one fresh when its sending starts. The test server listens on `127.0.0.1` only: a
port it got on every address could be one that another program holds on `127.0.0.1`, and
the requests of the test went there. `MjpegFrameReaderTest` covers the cutting. The pages
have no automated test; how they were
checked in headless Chrome is in step 4 of the plan in todo 008, in findings 3 to 5 of
todo 012 and in step 4 of todo 018.

## Camera page

The console (`/`, `floorPlan.*`) has the 🎥 button below its widgets wherever home-controller
has a door camera: on a PC, on a phone, over the VPN too. Outside the tablet shell the button
goes to the camera page `/camera` (`camera.html`, `camera.js`). It is a page of its own, so
Back of the browser returns to the console, and the camera has an address that can be opened
directly or kept as a shortcut on a phone. Design in
[todo/_018-door-camera-in-console.md](todo/_018-door-camera-in-console.md).

- At its load the console asks `GET /rest/doorcamera`; an answer with `streamUrl` sets the
  body class `has-camera`, which shows the button. A home-controller without a door camera
  redirects the request, and there is no button; `/camera` is redirected to the console
  there too.
- The page shows the camera with the same `doorCamera.js` as the tablet: the stream through
  home-controller, a new connection every 5 s, "Kamera nedostupná", the buttons without
  effect for the first second.
- Nothing there follows the door bell or the entrance PIR, and there is no web socket.
- 🏠 (bottom left) leaves the page, and so do 60 s without a touch (`IDLE_SECONDS` in
  `camera.js`), so a forgotten page takes no stream. Leaving goes back in the history when
  the page was opened from the console, and to the console when it was opened by its
  address. There is no photos button.
- A page that gets hidden (another tab, a locked phone) drops the stream and takes it again
  when it is shown; the 60 s start anew then.
- 🚪 (bottom right) runs the relay of the door opener for 5 s through the servlet action
  `openDoor` (`/rest/servletActions/action?id=openDoor&action=perform`). It does not use
  `POST /rest/doorcamera/open`, which would also show the camera on the wall tablet and wake
  its screen.
- Inside the tablet shell the button of the console calls the shell
  (`window.parent.tabletShell`), so the view of the shell shows and the console stays on its
  page.
- The page is as wide as the device (`viewport`), and the picture can be zoomed with the
  fingers there; on the tablet the gestures are off.

## Installation

How the Pi was set up on 2026-12-02. Follow it to rebuild the card.

### 1. Write the card

Use Raspberry Pi Imager with **Raspberry Pi OS Lite (64-bit)**, based on Debian 13 Trixie. In
the Imager's OS customisation settings:

- hostname `<camera-host>`, user `pi` and a password;
- Wi-Fi SSID and password, country `CZ`. Without the country the Wi-Fi stays off. Use the
  2.4 GHz network, because the Zero has no 5 GHz;
- time zone `Europe/Prague`;
- SSH on, with the public key of the admin machine.

The Pi then joins the Wi-Fi at first boot and is reachable with `ssh pi@<camera-host>`.

#### Network

The Imager's first boot also writes a netplan file for `eth0` with DHCP (IPv4 and IPv6),
rendered by NetworkManager as the connection `netplan-eth0`, next to the Wi-Fi connection.
So the USB hub with Ethernet needs no setup: the `r8152` driver is in the kernel and `eth0`
gets an address as soon as the cable is plugged in.

- Both connections stay up, each with its own DHCP address and default route.
  NetworkManager gives Ethernet route metric 100 and Wi-Fi 600, so all traffic uses the cable
  while it is plugged in.
- Without the cable, traffic falls back to Wi-Fi by itself (both connections autoconnect).
- The hostname resolves over mDNS to the Ethernet address as well.

### 2. Passwordless sudo

The Imager's user needs a password for `sudo`, so remote scripts cannot use it. Run once,
interactively, and enter the password of `pi`:

```
ssh -t pi@<camera-host> 'echo "pi ALL=(ALL) NOPASSWD: ALL" | sudo tee /etc/sudoers.d/010_pi-nopasswd && sudo chmod 440 /etc/sudoers.d/010_pi-nopasswd'
```

Login works only with the SSH key, so passwordless `sudo` does not open anything new.

### 3. Locale

The image has only `en_GB.UTF-8`. A Mac's SSH client sends `LC_CTYPE=en_US.UTF-8`, and every
login then printed
`-bash: warning: setlocale: LC_CTYPE: cannot change locale (en_US.UTF-8)`. Generate that
locale too:

```
sudo sed -i 's/^# *en_US.UTF-8 UTF-8/en_US.UTF-8 UTF-8/' /etc/locale.gen
sudo locale-gen
```

### 4. Update and packages

```
sudo apt-get update
sudo apt-get full-upgrade -y
sudo apt-get install -y ustreamer v4l-utils
```

`ustreamer` comes from Debian (version 5.4 on Trixie). The package ships no systemd unit.

### 5. systemd service

One templated unit runs one `ustreamer` per camera. The instance name is the HTTP port, and
`/etc/ustreamer/<port>.conf` names the camera's device.

`/etc/ustreamer/8080.conf` (camera 1, hub port 1):

```
DEVICE=/dev/v4l/by-path/platform-3f980000.usb-usb-0:1.1:1.0-video-index0
```

`/etc/ustreamer/8081.conf` (camera 2, hub port 4):

```
DEVICE=/dev/v4l/by-path/platform-3f980000.usb-usb-0:1.4:1.0-video-index0
```

`/etc/systemd/system/ustreamer@.service`:

```ini
[Unit]
Description=uStreamer MJPEG stream of a door camera, HTTP port %i
After=network-online.target
Wants=network-online.target

[Service]
EnvironmentFile=/etc/ustreamer/%i.conf
ExecStart=/usr/bin/ustreamer --device=${DEVICE} --format=MJPEG --resolution=1280x800 --desired-fps=30 --host=0.0.0.0 --port=%i --slowdown
DynamicUser=yes
SupplementaryGroups=video
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
```

```
sudo systemctl daemon-reload
sudo systemctl enable --now ustreamer@8080.service ustreamer@8081.service
```

- **The device is named by its `/dev/v4l/by-path/` link**, which follows the hub port, not
  `/dev/video0`, whose number can change. The `/dev/v4l/by-id/` link does not work with two
  identical cameras without a serial number: both get the same name, and the link points to
  whichever camera was plugged in last. Moving a camera to another hub port therefore swaps
  or breaks the streams; `v4l2-ctl --list-devices` shows which camera is on which port
  (`usb-3f980000.usb-1.1`, `usb-3f980000.usb-1.4`).
- Until 2026-12-05 there was a single unit `ustreamer.service` for one camera, with the
  `by-id` link; it was replaced by this template.
- 1280×800 is the full sensor (see "Camera formats"). The service ran at 1280×720 until
  2026-12-05.
- 30 fps, the camera's maximum, since 2026-12-05. It ran at 15 fps before, to stay within the
  Wi-Fi throughput; over Ethernet 30 fps fits easily. In the dark the camera's auto exposure
  lowers the frame rate anyway (7–8 fps in the evening).
- `--slowdown` (since 2026-12-05): with no client, `ustreamer` captures at 1 fps or less
  instead of the full rate (`/state` shows `captured_fps` 1–2). Without it, the camera is
  read at full rate all the time and the frames are thrown away. Measured from the Mac after
  10 s without clients, in the evening: the first frame came 150 ms after connecting, and the
  stream had the full rate (7–8 fps in the dark) from the first second, about 69 KB per
  frame, 4.3 Mbit/s. In room light the same test gave 30 fps from the second second (see
  "Measured with two cameras").
- `DynamicUser` runs the service as a throw-away user without a home directory.
  `SupplementaryGroups=video` gives it access to the camera.
- Verified after a reboot (2026-12-05, with both cameras): both instances start by
  themselves, each on its own camera, and `/state` reports `online: true` and 30 fps.

## Checking and troubleshooting

```
systemctl status 'ustreamer@*'
journalctl -u ustreamer@8080 -n 50          # or ustreamer@8081
curl -s http://<camera-host>:8080/state      # camera 2: port 8081
curl -s -o snapshot.jpg http://<camera-host>:8080/snapshot
v4l2-ctl --list-devices                      # which /dev/video belongs to which hub port
ls -l /dev/v4l/by-path/
cat /proc/net/wireless          # Wi-Fi signal (dBm in the "level" column)
nmcli device status             # which of eth0 / wlan0 is connected
ip route                        # the default route with the lowest metric is the one in use
cat /sys/class/net/eth0/speed   # Ethernet link speed in Mbit/s
```

- `ERROR ... Device doesn't support setting of HW encoding quality parameters` at start-up
  is harmless. The JPEG quality is set by the camera, not by `ustreamer`.
- `"online": false` in `/state`, or a "NO SIGNAL" picture in the stream: the camera is not
  delivering frames, for example because it is unplugged. `ustreamer` keeps retrying, so it
  recovers once the camera is back.
- `"online": false` although the camera is plugged in, `Can't set device format: Input/output
  error` every second in the `ustreamer` journal, and `uvcvideo 1-1.1:1.1: Failed to set UVC
  probe control : -71` in the kernel log: the camera is still on the bus but refuses to
  negotiate the video format. Reset that one USB device; `ustreamer` then recovers by itself
  and the other camera and the Ethernet adapter are not touched. Both cameras have the same
  vendor and product ID, so name the device by bus and device number, taken from the hub port
  (`1-1.1` for port 8080, `1-1.4` for port 8081):

  ```
  d=/sys/bus/usb/devices/1-1.1
  sudo usbreset "$(printf '%03d/%03d' "$(cat $d/busnum)" "$(cat $d/devnum)")"
  ```

  If it comes back, swap the cameras between the hub ports to tell the camera from the port
  or the cable. The retries write about six journal lines a second, so the journal soon holds
  only about the last 20 minutes and the time the failure started is lost.
- A `captured_fps` of 1 to 2 with `"clients": 0` is `--slowdown`: without a viewer the capture
  is slowed down on purpose.
- A low `captured_fps` in the dark is the camera's auto exposure, not the Pi.
- `iw` is not installed; use `/proc/net/wireless` or `nmcli dev wifi`.
