# Integration design: home-controller driving the tablet

Status 2026-11-16: draft, nothing implemented in home-controller. **FreeKiosk is the chosen
app.** Screen off/on, page loading, volume, sound and text to speech were tried on the tablet
over its REST API and work; see [freekiosk.md](freekiosk.md). The rest of the
[test plan](#test-plan) is still open.

## Overview

home-controller already knows about presence from the PIR sensors on the PIC nodes (see
`home-controller/doc/nodes.md` and `home-controller/doc/log-analysis.md`). It calls the
FreeKiosk REST API with plain HTTP requests (`java.net.http.HttpClient`): JSON bodies in POST
requests and the API key in the `X-Api-Key` header.

| Situation | Calls |
| --- | --- |
| Nobody home or everybody asleep | `/api/screen/off` |
| Somebody nearby (PIR) | `/api/screen/on`, `/api/url` |
| Photo slideshow | `/api/url` with the gallery page, or the screensaver |
| Door bell | `/api/screen/on`, `/api/url` with the camera page, `/api/volume`, `/api/audio/play` or `/api/tts` |
| Tablet in someone's hands | nothing |

2026-12-06: the door bell is built differently from the row above (not deployed yet): the
screen is woken with `/api/screen/on`, but the camera is a layer of the shell page `/tablet`,
shown over a web socket, not another page loaded with `/api/url`. No sound on the tablet for
now; the bell in the living room rings through its relay. See
`home-controller/doc/door-camera.md` ("View on the wall tablet").

What the tests showed about the API and the integration has to respect:

- After hours with the screen off the tablet may ignore the first requests for most of a
  minute. Retry for about a minute, with short timeouts, before giving up.

- A failed command still returns HTTP 200 and `"success": true`. Check `data.executed`.
- `executed: true` means only that the command was accepted, not that it had an effect.
- The volume is rounded down to the tablet's steps, and writing a read-back value loses a
  step. To restore a saved level, send the read-back value plus 1.
- `battery.level` is not the real charge (see
  [Battery](#battery-while-permanently-on-the-charger)). Use `battery.plugged`.
- Czech text to speech works, but the pronunciation is poor. That is not a blocker; if it
  matters later, generate the speech elsewhere and play the file with `/api/audio/play`.

## On-wall detection

home-controller must know whether the tablet hangs on the wall. Otherwise it turns the
screen off in someone's hands at night, or switches to the web page in the middle of another
app.

Proposal: **on the wall = power connected.** The wall mount has the charger cable, a tablet
in hand does not. "Protect battery" stops charging at 85 % but power stays connected, so the
signal should hold. Verify it in the `plugged` and `charging` fields of `/api/battery`.

**Decision (owner, 2026-11-16): home-controller never brings FreeKiosk to the
foreground.** While somebody uses the tablet as a tablet, home-controller does not control
it in their hands. Whoever hangs it back on the wall starts FreeKiosk by hand.

What follows from it:

- "Controlled by home-controller" means **FreeKiosk is in front**. Check that before
  every state-changing call (screen off, page, sound) and do nothing otherwise.
- The check is the status code of `/api/screenshot`: 200 when FreeKiosk is in front, 503
  when another app is. ⬜ Find out what it returns while the screen is off; until then,
  home-controller can remember that it turned the screen off itself.
  2026-11-16: with the screen off it returns **503** too, although FreeKiosk was in front
  just before. So the check works only while `screen.on` is `true`. For a wake-up,
  home-controller has to remember that it turned the screen off itself with FreeKiosk in
  front, and check again right after `screen/on`.
- Power connected stays a useful second signal, but it is no longer the only one.

Rules:

- **Power connected:** full control (screen off when nobody is home or asleep; screen on
  and page when somebody is nearby).
- **Power disconnected:** leave the tablet alone. It is an ordinary tablet now.
- **Exception, door bell:** show the camera page even off the wall. To be decided.
  2026-11-16: under the decision above the door bell does not take over a tablet in
  someone's hands. ⬜ Confirm with the owner that the door bell is no exception.
  ✅ 2026-12-05: proposed to the owner again, no objection: the door bell is no exception. A
  parked screen control calls nothing for a door view. A tablet page that is visible anyway
  still shows the camera, as the page gets the event by itself.

## Pages

Switching between the console, the camera and the slideshow should not reload the page
every time. FreeKiosk has no tabs, and `/api/url` replaces the page. Serve one shell page
from home-controller that holds all views and switches between them itself, driven by
home-controller (WebSocket or server-sent events) or by `/api/js`. Use `/api/url` only for
the initial load and for recovery.

2026-12-06: built this way. `/tablet` holds the console, the photo frame and the door camera;
the frame is switched by the page itself, the camera by home-controller over a WebSocket
(`/web-socket/tablet`).

## Battery while permanently on the charger

A tablet kept at 100 % on the charger is a known cause of swollen batteries. Samsung
"Protect battery" (85 % limit) is **on** on this tablet, which removes the main risk, so
no smart-plug charge cycling is needed. What remains:

- **Displayed level.** After a restart the tablet shows 100 % at the 85 % limit (the
  setting's own text says so; seen on 2026-11-16 as `level: 100` at 4.235 V). A reading of
  100 % therefore does not mean that the limit is off.
- **Heat.** Keep the tablet out of direct sun, away from heaters, and not in a closed case.
- **Swelling check.** Look for a bulging back or a display lifting from the frame whenever
  the tablet is taken off the wall.

Because the charger stays connected, "plugged in" remains usable as the on-wall signal.

## Risks

- ✅ **Screen on without root.** Waking the screen on this tablet was the main unknown.
  2026-11-16: works over the API once FreeKiosk is a Device Admin. Still untested: a wake
  after hours of screen off.
- **Process not running.** With the FreeKiosk process gone, the API is gone too and there
  is no remote way to start the app. It happened once on 2026-11-16 after a permission
  change. "Never sleeping apps" has to be set.
  After a restart of the tablet FreeKiosk is started by hand from the Home chooser
  (accepted by the owner), so until then home-controller gets no answer. It has to treat
  an unreachable tablet as a normal state, not as an error.
- **Settings PIN.** FreeKiosk once rejected its own settings PIN; the only reset was to
  clear the app's data and set it up again (see
  [freekiosk.md](freekiosk.md#settings-pin-rejected-2026-11-16)).
- **Video door intercom.** Two-way audio and video in a web page (WebRTC, `getUserMedia`)
  needs a secure context (HTTPS). Over plain `http://` on the LAN it may fail. A one-way
  camera view (MJPEG, snapshots) is not affected.
- **Unreachable after hours of screen off.** On 2026-11-17 the tablet was gone from the
  network after 6 h 24 min with the screen off, so it could not be woken (see test plan
  step 3). Until the cause is found, the design cannot rely on waking the tablet remotely
  after a night. This is the main open risk.
  A second run on the same day woke after 9 h 45 min, so the failure is not constant.
  The FreeKiosk process had ended without a restart of the tablet, so Android or One UI
  most likely stopped it. First fix to try: "Never sleeping apps" and no battery
  optimisation for FreeKiosk. Fallback if a real screen off cannot be kept alive: turn off
  only the backlight (`/api/brightness` 0, or `screen/off` without Device Admin). The tablet
  then stays awake and reachable, at the cost of a running panel and an active touch layer.
- **Background killing.** Samsung puts apps to sleep unless they are in "Never sleeping
  apps". If the REST API stops answering after some hours, check this first.
- **Battery.** It is covered by the 85 % limit; see
  [Battery](#battery-while-permanently-on-the-charger).

## Open questions

- How does home-controller decide "everybody asleep"? A time window, a night mode, or the
  absence of PIR activity for some time?
- Which PIR sensors count as "somebody near the tablet", and how long is the screen-off
  delay after the last motion?
- Should the door bell take over the screen even when the tablet is off the wall?
  2026-12-05: no, see the door bell exception under "On-wall detection".
- Where do the tablet address and the API key live in the local config (git-ignored, see
  the repository hygiene rules in `home-controller/CLAUDE.md`)?
- Does the door camera offer a stream the tablet can show without WebRTC?
  2026-12-05: yes. The camera Pi serves MJPEG (`ustreamer`), and the tablet's ordinary browser
  shows it smoothly. Also checked inside FreeKiosk: an `<img>` with the stream over plain
  HTTP in the page `/tablet` works. One stream runs at 30 fps and is usable; two at once
  exceed the tablet's Wi-Fi and lag about 1 s. The tablet does not resolve `.local` names,
  so the camera needs a fixed IP address. Details in `home-controller/doc/door-camera.md`
  ("Checked on the wall tablet").
- Which volume does the door bell use?
  2026-12-05 (owner): no sound on the tablet at a ring for now.

## Test plan

Sound tests run at **system volume 20 %** (owner's instruction, 2026-11-16).

Status 2026-11-17: the several-hour screen-off test gave one failure and one success.
First run: after 6 h 24 min the FreeKiosk process was gone and the tablet unreachable.
Second run: after 9 h 45 min the tablet woke, but answered only after 35 to 50 s of
attempts (step 3). Steps 2, 9 and 10 are done, steps 4
and 8 are dropped, step 1 is partly done. Volume, sound and text to speech were tested outside this list and work; the
results are in [freekiosk.md](freekiosk.md).

1. ⏳ Set up the tablet as described in [freekiosk.md](freekiosk.md#setup-on-the-tablet).
   2026-11-16: installed, REST API on, Device Admin granted, Basic mode. Open: API key,
   "Never sleeping apps", screen lock, fixed address. Auto-start on boot is not required.
   2026-11-16, later: the fixed address is done (reservation by MAC address on the router).
2. ✅ From the Pi, run `curl` against `/api/status` and `/api/battery` and save the JSON.
   Record in [freekiosk.md](freekiosk.md#device-state) which fields give power
   connected, battery level, screen state, foreground app and current URL.
   2026-11-16: done from the development Mac instead of the Pi. `battery.plugged`,
   `battery.level`, `screen.on` and `webview.currentUrl` are there; no field reports the
   foreground app.
3. ⏳ `/api/screen/off`, then `/api/screen/on`. Does the screen really go dark, and does
   the page show again without touching the tablet? Try `/api/lock` too.
   2026-11-16: both calls answer `executed: true`, but the app has no privilege, so only
   the backlight goes off (confirmed on the tablet) and `screen.on` stays `true`;
   `/api/lock` fails. Details in [freekiosk.md](freekiosk.md#first-screen-test-2026-11-16).
   2026-11-16, later: with Device Admin granted the screen really goes off (`screen.on`
   `false`) and comes back within 1.5 s; the API answers while the screen is off. Still
   open: confirm on the tablet that the page shows without a touch, and try a wake after
   hours of screen off.
   2026-11-16 17:49 CET: long test started. Screen turned off over the API (`screen.on`
   `false`), tablet on the charger, FreeKiosk in front, page on the start URL. ⬜ Wake it
   after a few hours and record here whether the API answered and the page came back.
   2026-11-16 18:00 CET: woken after **11 minutes**, on the owner's request. The API
   answered at once while the screen was off (0.13 s), `/api/screen/on` gave `screen.on`
   `true` within 2 s, `/api/screenshot` returned 200 (FreeKiosk in front) and the page was
   still the start URL. ⬜ A wake after several hours is still untested.
   2026-11-16 18:06 CET: screen turned off again for the several-hour test (`screen.on`
   `false`, charger connected, FreeKiosk in front, start URL). ⬜ Wake it and record the
   result here.
   2026-11-17 00:30 CET, after 6 h 24 min: **the wake failed, the tablet was not on the
   network.** It answered neither the API nor ping on its address, and its address did not
   resolve on the LAN (no ARP reply) for about a minute of retries; the Pi answered ping
   from the same machine. So `screen/on` could not even be delivered. The cause is not
   known yet: Wi-Fi dropped while the screen was off, the tablet powered off, or it left
   the wall. ⬜ Look at the tablet: is it on, is Wi-Fi connected, is FreeKiosk running?
   2026-11-17 00:35 CET: seen by the owner, **the FreeKiosk app was gone**; started again
   from Home, it answers. The tablet had not restarted: its uptime continued exactly from
   the value read at 18:06. So two things happened while the screen was off: the FreeKiosk
   process ended, and the tablet stopped answering on the network. Which came first is
   unknown. ⬜ Set "Never sleeping apps" and switch battery optimisation off for FreeKiosk,
   then repeat the test.
   2026-11-17 00:52 CET: second several-hour run started. Screen turned off over the API
   (`screen.on` `false`), charger connected, FreeKiosk in front, start URL, uptime 26173 s.
   ⬜ Record whether "Never sleeping apps" and the battery setting were changed before this
   run, then wake the tablet and record the result.
   2026-11-17 10:37 CET, after 9 h 45 min: **the wake worked.** FreeKiosk was still
   running (uptime continuous, `screen.on` `false`), `/api/screen/on` gave `screen.on`
   `true` within 2 s, FreeKiosk was in front and the page was the start URL.
   But **the tablet did not answer for the first 35 to 50 s**: one request timed out after
   10 s, ping failed, three more requests failed, then it answered normally. So a sleeping
   tablet needs repeated attempts for about a minute before it counts as unreachable.
   ⬜ Not known: whether somebody touched the tablet during those attempts, and which
   settings differed from the failed run.
   2026-11-17: the owner is not aware of having changed any setting between the two runs.
   So the failed run is unexplained, and "Never sleeping apps" is presumably still unset.
   2026-11-17 10:43 CET: third run started. Screen turned off over the API (`screen.on`
   `false`), charger connected, FreeKiosk in front, start URL, uptime 61644 s. ⬜ Wake it
   after a few hours and record the result; retry for a minute before giving up.
   2026-11-17 evening: the owner woke the tablet with `scripts/show_page.py`, ending the
   third run after about 11 h; FreeKiosk was still running (uptime continuous at 21:48).
   **The wake worked within a few seconds** (reported by the owner). A later wake at 21:48,
   after only a short screen off, answered at the first request.
   So far two successes out of three runs; the first failure is still unexplained.
4. ❌ Open another app on the tablet, then try to get FreeKiosk back in front:
   `/api/url`, `/api/mode`, `/api/restart-ui`.
   2026-11-16: none of `/api/url`, `/api/mode`, `/api/app/launch`, `/api/restart-ui` and
   `/api/screen/on` brought FreeKiosk forward.
   Details in [freekiosk.md](freekiosk.md#foreground-test-2026-11-16).
   2026-11-16, later: dropped. The owner decided that the app is never brought forward.
5. ⬜ Unplug the charger and compare the `/api/battery` output; plug it back in and compare
   again.
6. ⬜ Switch between two views without a reload: a shell page switched with `/api/js`.
7. ⬜ Leave the tablet for a day and confirm the REST API still answers (background killing).
8. ❌ Reboot the tablet and confirm FreeKiosk starts by itself and the API answers.
   2026-11-16: decided otherwise. After a restart, pressing Home on the tablet offers
   "One UI Home" or FreeKiosk, and FreeKiosk is started from there. The owner accepts
   that: the tablet stays usable as an ordinary tablet. An automatic start is not required.
9. ✅ Check that the tablet is still an ordinary tablet: Home leads to the Samsung home
   screen and other apps work.
   2026-11-16: confirmed by the owner in Basic mode. Home leads to the One UI home screen
   and other apps open, although the app reports `kioskMode: true`.
10. ✅ Read `/api/screenshot` while the screen is off, to see whether the foreground check
    still works then.
    2026-11-16: it returns HTTP 503, the same as with another app in front. The check does
    not work while the screen is off; see [On-wall detection](#on-wall-detection).
11. ⏳ If all of this works, write the integration in home-controller.
    2026-11-26: the screen control is written and runs on the Pi (photo frame, todo 008;
    `home-controller/doc/photo-frame.md`), without waiting for steps 5 to 7: a tablet that
    cannot be controlled parks the controller instead. Checked on the tablet: screen off
    after 10 minutes, wake by a PIR, a screen found off after a restart of home-controller
    woken at the first presence. New finding: right after `/api/screen/on`,
    `/api/screenshot` answers 503 for about a second with FreeKiosk in front, so the check
    after a wake polls it for up to 5 s. Open: parking with another app in front and off
    the charger (the `battery.plugged` value without the charger is step 5), the quiet
    hours, the door bell.
    2026-12-06: the door bell (the door camera view) is written in home-controller and
    checked without the tablet; not deployed. Open: the checks on the tablet, listed under
    "To check on the tablet" in `home-controller/doc/todo/008-photo-frame.md`.
