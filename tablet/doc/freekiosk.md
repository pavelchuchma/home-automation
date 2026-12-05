# FreeKiosk

FreeKiosk is a free, open-source (MIT) kiosk browser for Android 8.0+ with a REST API. It is
**the app chosen for the wall tablet** (owner's decision, 2026-11-16).
Facts below come from the project's docs, read on 2026-11-16. Nothing here is verified on
the tablet unless marked ✅.

## Status (2026-11-16)

- ✅ Installed on the tablet: version **2.0.0**, not Device Owner. First impression by the
  owner: usable.
- ✅ REST API reachable from the LAN on port 8080. The read-only endpoints (`health`, `info`,
  `status`, `battery`, `screen`) answer; see [Device state](#device-state).
- ✅ Real screen off and on work over the API with **Device Admin** granted; see
  [Second screen test](#second-screen-test-2026-11-16-device-admin-granted). Without a
  privilege only the backlight went off
  ([First screen test](#first-screen-test-2026-11-16)).
- ✅ `POST /api/url` loads a page: the response is `{"executed": true, "command": "setUrl"}`
  and `webview.currentUrl` shows the new address within 1.5 s, with `loading: false`.
  `canGoBack` stays `false`, so the page is replaced, not navigated to.
- ⬜ The command is called `setUrl`: check whether it also changes the configured start
  URL, that is, which page loads after an app restart or a reboot.
- ❌ **Bringing FreeKiosk to the foreground: not needed** (owner's decision). Five calls
  were tried and none helped; see [Foreground test](#foreground-test-2026-11-16). The
  "Appear on top" retest is dropped.
- ✅ Volume control works: `POST /api/volume` sets the media volume and `GET /api/volume`
  reads it back; see [Volume test](#volume-test-2026-11-16).
- ✅ `/api/audio/beep` is audible on the tablet (confirmed by the owner at volume 30
  and 60). ✅ `/api/audio/play` plays a sound from a URL; see
  [Sound test](#sound-test-2026-11-16).
- ✅ `POST /api/tts` with `{"text": "<text>", "language": "cs-CZ"}` speaks Czech
  (confirmed by the owner with "Dobrý den"). On a long tongue-twister sentence the owner
  found the **pronunciation not good**. The tag `cs` sounds the same as `cs-CZ`, equally
  poor. **Not a blocker for now** (owner).
- ⬜ If the voice matters later, two things to try: another text-to-speech engine or Czech
  voice in the Android settings (FreeKiosk uses the system one), or generating the speech
  elsewhere and playing the file with `/api/audio/play`.
- ⬜ **No API key is set.** The API answered without authentication, so anybody on the LAN
  can control the tablet. Set a key.
- ✅ The battery reports **100 %** while charging although "Protect battery" is on
  (checked by the owner). The setting's own text says that after a restart the tablet shows
  100 % instead of 85 %, and the tablet had been restarted. The reported voltage of
  4.235 V fits a charge held below full. So `battery.level` is not the real charge here;
  the integration should rely on `battery.plugged` only.
- ⬜ Media volume is 0, so a door bell sound would be silent until `/api/volume` raises it.
- ✅ Privilege granted: Device Admin.
- ⬜ Record here: install source (Google Play or GitHub APK).

## Licence and source

- MIT, no paid tier for the features used here.
- Install from Google Play or as an APK from GitHub Releases. The README badge showed
  version 2.0.0.
- The Google Play build is cut down. Per `android/app/build.gradle` in the repository it
  has **no Accessibility service**, no self-update and no camera foreground service (the
  camera works only while FreeKiosk is in front). The GitHub APK has all three.
- 2026-11-16: Android's Accessibility → Installed services list is empty on the tablet. On
  Android 11 every app that declares such a service is listed, so the installed build
  declares none; it is most likely the Play build. ⬜ Confirm the install source.

## Modes and privileges

FreeKiosk runs in **Basic mode** (an ordinary app) or as **Device Owner**.

| | Basic mode | Device Owner |
| --- | --- | --- |
| Home button, recent apps, notifications | accessible (Home ✅ confirmed on the tablet) | disabled while the kiosk is active |
| Auto-start on boot | yes | yes |
| Real screen off | with Device Admin or the Accessibility service | yes |
| Reboot over the API | no | yes |

**Use Basic mode.** The tablet has to stay an ordinary tablet off the wall, and Device Owner
adds only the reboot and the full lockdown. Device Owner is not ruled out for good:

- It needs all accounts (Google, Samsung, Microsoft) removed once, before activation. The
  docs say they can be signed in again afterwards.
- It can be removed with the in-app "Remove Device Owner" button, without a factory reset.
- The docs do not say whether Device Owner can be active without the lockdown. Find out on
  the tablet before relying on it.

Screen off depends on the privilege granted to the app:

| Privilege | `/api/screen/off` | `/api/screen/on` | `/api/lock` |
| --- | --- | --- | --- |
| none | dims brightness to 0 %; the backlight stays on | restores brightness | error |
| Device Admin | real screen off (`lockNow()`) | wakes the device | works |
| Accessibility service (Android 9+) | real screen off (lock-screen action) | wakes the device | works |
| Device Owner | real screen off (`lockNow()`) | wakes the device | works |

### First screen test (2026-11-16)

Run over the API with no privilege granted to the app:

| Call | Response | `/api/screen` afterwards |
| --- | --- | --- |
| `/api/screen/off` | `{"executed": true, "command": "screenOff"}` | `on: true`, `brightness: 50`, unchanged for 8 s |
| `/api/lock` | `{"executed": false, "command": "lockDevice", "error": "Lock device requires Device Owner mode or AccessibilityService (API 28+)"}` | unchanged |
| `/api/screen/on` | `{"executed": true, "command": "screenOn"}` | `on: true`, `brightness: 50` |

- The `lock` error proves that neither Device Admin nor the Accessibility service is
  active, so `screen/off` can only dim. `screen.on` stayed `true` the whole time, and
  `screen.brightness` did not show the dimming either.
- ✅ Seen on the tablet by the owner: only the **backlight** went off and on, not the
  display. The device stays awake, so the panel and the touch layer keep running and
  `screen.on` is right to stay `true`.
- ⬜ Repeat after granting Device Admin or the Accessibility service. The error names only
  the Accessibility service; Device Admin is in the docs' table but not in the error text.
  Expect `screen.on` to turn `false`.
- **A failed command still returns HTTP 200 and `"success": true`.** The result is in
  `data.executed` and `data.error`, so the integration has to check `data.executed`.

### Second screen test (2026-11-16, Device Admin granted)

| Call | Response | `/api/screen` afterwards |
| --- | --- | --- |
| `/api/screen/off` | `{"executed": true, "command": "screenOff"}` | `on: false` within 2 s, still `false` 18 s later |
| `/api/screen/on` | `{"executed": true, "command": "screenOn"}` | `on: true` within 1.5 s |

- ✅ **Device Admin is enough for a real screen off**, also in the build without the
  Accessibility service.
- ✅ The HTTP server kept answering while the screen was off.
- ✅ `webview.currentUrl` was unchanged after the wake.
- ✅ To confirm on the tablet: after `screen/on` the page shows without a touch (no lock
  screen or swipe in between).
  2026-11-25: confirmed by the owner with `scripts/screen_on.py`, which does not reload the page.
- ⬜ Not tested: a long screen-off period (hours, Doze) followed by `screen/on`.
  2026-11-16 17:49 CET: test started, screen turned off over the API. At that moment the
  device uptime was 787 s, so the tablet had been restarted about 13 minutes earlier and
  FreeKiosk was running again. ✅ The owner started it from the Home chooser (see
  [Setup on the tablet](#setup-on-the-tablet), step 5).
  18:00 CET: woken after 11 minutes. The API answered while the screen was off,
  `screen.on` turned `true` within 2 s, FreeKiosk was in front and the page unchanged.
  ⬜ Several hours of screen off are still untested.
  18:06 CET: screen turned off again for that test.
  2026-11-17 00:30 CET: **failed.** After 6 h 24 min the tablet answered neither the API
  nor ping and did not reply to ARP, so it was off the network and could not be woken.
  Cause unknown; details in [integration-design.md](integration-design.md#test-plan), step 3.
  00:35 CET: the owner found the FreeKiosk app gone and started it again. The tablet had
  not restarted (uptime 25190 s, continuous since 18:06), so the process was stopped while
  the screen was off.
  00:52 CET: second several-hour run started, screen turned off over the API.
  10:37 CET: **woke after 9 h 45 min.** FreeKiosk was still running and in front, the page
  unchanged. The tablet answered only after 35 to 50 s of repeated requests.
  The owner is not aware of any setting changed between the failed and the successful run.
  10:43 CET: third run started, screen turned off over the API.
  Evening: the owner ended the third run by running `scripts/show_page.py` and
  `scripts/screen_off.py`, so the screen was off only briefly before the next wake. That
  first wake, after about 11 h, **worked within a few seconds** (reported by the owner).
  21:48 CET: woken again after that short screen off, at the first request
  (`show_page.py` took 0.2 s). FreeKiosk in front, uptime continuous. `POST /api/reload`
  answered `executed: true`, and `/api/screenshot` returned a 1920 × 1200 PNG of the page.
- With the screen off, `GET /api/screenshot` returns HTTP 503, the same as with another app
  in front.

### Foreground test (2026-11-16)

Another app was opened on the tablet, then each call was tried in turn. Every one answered
`executed: true`, and after every one FreeKiosk was still behind the other app:

| Call | Brought FreeKiosk to the front |
| --- | --- |
| `POST /api/url` (same URL) | no |
| `POST /api/mode` with `{"mode": "webview"}` | no |
| `POST /api/app/launch` with `{"package": "com.freekiosk"}` | no |
| `/api/restart-ui` | no |
| `/api/screen/on` | no |

- **Foreground detector.** While another app is in front, `GET /api/screenshot` returns
  HTTP 503 and `{"success": false, "error": "Accessibility service is not enabled (required
  to capture another app)"}`. That is how "no" was read above.
  ✅ After FreeKiosk was started again the same call returned HTTP 200 with a PNG, so the
  status code tells the two cases apart. ⬜ The owner still has to confirm that FreeKiosk
  was in front at that moment.
- **Likely cause:** Android 10+ blocks an app in the background from starting an activity
  unless it holds "Appear on top" (`SYSTEM_ALERT_WINDOW`). FreeKiosk declares that
  permission in its manifest. ⬜ Check Settings → Apps → FreeKiosk → Appear on top, grant
  it and repeat the test.
- **Second attempt, after the owner changed a "re-order running apps" setting:** the API
  port was closed. The tablet answered ping, but port 8080 refused connections for at least
  20 s, so the FreeKiosk process was not running. The cause is unknown: Android stops an
  app when some of its permissions change, and Samsung may have killed it in the
  background ("Never sleeping apps" is not set yet). ⬜ Start FreeKiosk again and repeat.
  **With the process gone there is no remote way to bring the app back**, so the watchdog
  and auto-start settings matter.
- `executed: true` means only that the command was accepted, not that it had an effect.
- `POST /api/js` takes `{"code": "<javascript>"}`. Its result is not returned, and a
  `location.hash` change made that way does not show in `webview.currentUrl`. To get values
  back, let the code load an image from a URL whose query carries them, and log the
  requests on a small HTTP server (used for the door camera test, 2026-12-05).
- `/api/screenshot` returns a blank page while the WebView shows a raw MJPEG URL, but shows
  the picture when an HTML page holds the stream in an `<img>` (2026-12-05).

### Settings PIN rejected (2026-11-16)

After FreeKiosk was started again, its settings could not be opened: the PIN dialog (5 taps
in the top right corner) rejected both the PIN the owner had set and the default 1234.
After 5 wrong attempts the app blocks the PIN entry for 5 minutes. Why the PIN was rejected
is unknown.

- ✅ **The tablet was not locked in.** In Basic mode the Home button leads to the One UI
  home screen, although `/api/info` reports `kioskMode: true`. Only the FreeKiosk settings
  were out of reach. An earlier note here assumed Android screen pinning; that was wrong.
- **The PIN cannot be read or reset over REST.** The route list in `KioskHttpServer.kt` has
  nothing for kiosk mode, PIN or settings.
- **Reset path:** clear the app's data (Settings → Apps → FreeKiosk → Storage → Clear data).
  That resets the PIN together with every other setting (URL, REST API). Android refuses it
  for an active Device Admin, so switch the admin off first. The settings PIN defaults to
  **1234** when no PIN was ever set (per the project's test `PinDefaultAfterKeystoreFailure`).
  ✅ Done by the owner: data cleared and the app set up again, so the settings were
  reachable again.
- `POST /api/app/launch` answered `executed: true` for both packages tried. With the Samsung
  launcher (`com.sec.android.app.launcher`) FreeKiosk stayed in front for the next 12 s.
  With `com.android.settings`, `/api/screenshot` returned 503 (another app in front) for
  the next 9 s. ⬜ Not confirmed on the tablet that it was Settings that opened.

### Retest after the reset (2026-11-16)

After the data was cleared and the app set up again (Device Admin granted again), the same
calls were repeated:

| Call | Result |
| --- | --- |
| `/api/health`, `/api/status` | answer; version 2.0.0, not Device Owner, `kioskMode: true` |
| `/api/screen/off` | `screen.on` `false` within 2 s, still `false` 6 s later |
| `/api/screen/on` | `screen.on` `true` within 1.5 s; `/api/screenshot` 200, so FreeKiosk in front |
| `POST /api/url` to another page | `webview.currentUrl` changed within 2 s |
| `POST /api/url` back to the start page | `webview.currentUrl` changed back within 2 s |

- ✅ Screen off/on and page loading are reproducible after a fresh setup.
- ⬜ The API still answers **without a key**.
- ⬜ Media volume is still 0.

### Volume test (2026-11-16)

| Call | Result |
| --- | --- |
| `GET /api/volume` | `{"level": 0, "maxLevel": 100}` |
| `POST /api/volume` with `{"value": 30}` | read back as `level: 26` |
| `POST /api/volume` with `{"value": 60}` | read back as `level: 60` |
| `POST /api/audio/beep` at both levels | `{"executed": true, "command": "audioBeep"}` |
| `POST /api/volume` with `{"value": 0}` | read back as `level: 0` (restored) |
| `POST /api/volume` with `{"value": 100}`, two beeps, then back to 0 | read back as `level: 100`, then `level: 0` |

- The value is rounded down to the tablet's volume steps (30 became 26), so do not compare
  the read-back value with the one sent.
- **Writing a read-back value loses a step:** the level read as 26, written back as 26,
  became 20; writing 27 restored 26. The steps look like fifteenths of 100 (20, 26, 33, …,
  46, …, 60). To restore a saved level, send the read-back value plus 1.
- ✅ The owner heard the beeps at 30 and 60. ⬜ Loudness at 100 still to be judged by the
  owner: is it enough for a door bell?
- The volume was left at 0, as found. home-controller has to raise it before a door bell
  sound and can lower it again afterwards.

### Sound test (2026-11-16)

`POST /api/audio/play` with `{"url": "<url>", "loop": false, "volume": 100}`, using a 26 s
marimba ringtone as an MP3 on a public HTTPS address:

| System volume (`/api/volume`) | Result |
| --- | --- |
| 100 | played; the owner answered "ok" |
| 50 | played; the owner answered "ok" |
| 20 | started; stopped on the owner's request |

- ✅ `/api/audio/play` fetches the file itself and plays it; `/api/audio/stop` ends it.
- The `volume` field of the call was kept at 100 and only the system volume was changed.
  ⬜ Which level suits the door bell is the owner's call; record it here.
- ✅ The owner's verdict: the sound works nicely.
- **For testing, use system volume 20 %** (owner's instruction, 2026-11-16). Set it with
  `/api/volume` before a sound test; do not test at higher levels unless asked.
- ⬜ Not tested: a sound served from the home network. The development Mac could not serve
  the file, because its macOS firewall resets incoming connections; serve the door bell
  sound from home-controller on the Pi instead.
- ⬜ Not tested: `loop: true`, and playing while the screen is off.

## REST API

- Base URL: `http://<tablet-ip>:8080` (the port is configurable).
- Auth: optional API key, sent as the `X-Api-Key` header or as the password of HTTP Basic
  auth (any user name).
- Responses are JSON: `{"success": true, "data": {…}}`.
- Enable it in the app: tap the secret button 5 times, enter the PIN, **Advanced** →
  **Enable REST API**, set the port and the API key.
- The docs say the HTTP server stays reachable while the screen is off.

```sh
B="http://<tablet-ip>:8080"; K="X-Api-Key: <api-key>"
curl -H "$K" "$B/api/status"
curl -H "$K" "$B/api/battery"
curl -H "$K" -X POST -H "Content-Type: application/json" -d '{"url": "https://example.com"}' "$B/api/url"
curl -H "$K" "$B/api/screen/off"
curl -H "$K" "$B/api/screen/on"
```

### Commands relevant for this use case

| Command | Use |
| --- | --- |
| `GET\|POST /api/screen/on`, `/api/screen/off` | presence and sleep handling |
| `GET\|POST /api/lock` | alternative to `screen/off`; compare in the test |
| `POST /api/url` with `{"url": "<url>"}` | show a page |
| `GET\|POST /api/reload` | reload the current page |
| `POST /api/js` | run JavaScript in the page, for example to switch a view without a reload |
| `GET\|POST /api/screensaver/on`, `/api/screensaver/off`, `/api/wake` | built-in screensaver |
| `POST /api/audio/play` with `{"url": "<url>", "loop": false, "volume": 50}`, `/api/audio/stop`, `/api/audio/beep` | door bell sound |
| `POST /api/tts` with `{"text": "<text>", "language": "<BCP 47 tag>"}` | spoken announcements |
| `POST /api/volume` with `{"value": 0-100}` | volume |
| `POST /api/brightness` with `{"value": 0-100}` | brightness; ignored when "App Brightness Control" is off |
| `POST /api/toast` with `{"text": "<text>"}` | short text message |
| `GET /api/screenshot`, `/api/camera/photo`, `/api/camera/stream` | see what the tablet shows; camera snapshot and MJPEG stream |
| `POST /api/app/launch` with `{"package": "<pkg>"}` | start another app |
| `GET /api/status`, `/api/battery`, `/api/screen`, `/api/info`, `/api/health` | device state (see below) |
| `GET\|POST /api/restart-ui` | recreate the app activity; recovery |

Not usable in Basic mode: `/api/reboot`.

### Device state

✅ Read from the tablet on 2026-11-16 (version 2.0.0, on the charger, screen on). Every
response is wrapped as `{"success": true, "data": {…}, "timestamp": <epoch s>}`.

`GET /api/battery`:

```json
{"level": 100, "charging": true, "plugged": "ac", "temperature": 27.2,
 "voltage": 4.235, "health": "good", "technology": "Li-ion"}
```

`GET /api/screen`:

```json
{"on": true, "brightness": 50, "screensaverActive": false}
```

`GET /api/info`:

```json
{"ip": "<tablet-ip>", "hostname": "freekiosk", "version": "2.0.0",
 "isDeviceOwner": false, "kioskMode": true, "manufacturer": "samsung",
 "model": "SM-T510", "androidVersion": "11", "apiLevel": 30, "uptime": 5962}
```

`GET /api/status` returns these sections in one call:

| Section | Fields |
| --- | --- |
| `battery` | same as `/api/battery` |
| `screen` | same as `/api/screen` |
| `device` | same as `/api/info` |
| `webview` | `currentUrl`, `canGoBack`, `loading` |
| `audio` | `volume` |
| `wifi` | `connected`, `ssid`, `signalStrength`, `signalLevel`, `linkSpeed`, `frequency`, `ipAddress` |
| `rotation` | `enabled`, `urls`, `interval`, `currentIndex` (built-in URL rotation) |
| `sensors` | `light`, `proximity`, `accelerometer` (`x`, `y`, `z`) |
| `autoBrightness` | `enabled`, `min`, `max`, `currentLightLevel` |
| `storage`, `memory` | `totalMB`, `availableMB`, `usedMB`, `usedPercent` |

What this gives the integration:

- **Power connected:** `battery.plugged` (`"ac"` on the wall charger) and
  `battery.charging`. ⬜ Still to read: the values with the charger unplugged and at the
  85 % "Protect battery" limit.
- **Screen state:** `screen.on`. The docs say it is the physical state and stays `true`
  while the screensaver overlay shows.
- **Current page:** `webview.currentUrl`.
- **Foreground:** no field says whether FreeKiosk is in front. The real output confirms
  the gap.
- **No light or proximity sensor:** both report `-1`, so auto-brightness by sensor will not
  work on this tablet.
- `kioskMode` is `true` although the app is not Device Owner. ✅ The Home button still
  leads to the One UI home screen in Basic mode.
- The SSID shows as `"WiFi (location off)"` because location is off; harmless.

## Limitations

- **No "bring to foreground".** If another app stays open on the wall, there is no way to
  put FreeKiosk back in front; the five calls tried on the tablet did not do it.
  ❌ Not a problem: by the owner's decision home-controller must not pull the app forward
  at all (see [integration-design.md](integration-design.md#on-wall-detection)).
- **No tabs.** `/api/url` replaces the page. To avoid reloading the console or the camera
  stream on every switch, serve one shell page from home-controller that switches its own
  views, or switch with `/api/js`.
- **No foreground state** in the status output (see above). The status code of
  `/api/screenshot` can stand in for it (see
  [Foreground test](#foreground-test-2026-11-16)).

## Setup on the tablet

1. ✅ Install FreeKiosk.
2. ⏳ Enable the REST API and set an API key. Keep the key in local, git-ignored config,
   never in this repo.
   2026-11-16: the API is enabled on port 8080, but no key is set yet.
3. ✅ Grant **Device Admin** or enable the **Accessibility service**, so that `screen/off`
   really turns the screen off.
   2026-11-16: Device Admin granted, real screen off confirmed. The steps below record how
   it got there.
   2026-11-16: neither is active; `/api/lock` reports the missing privilege. The
   Accessibility service is not offered by the installed build (see
   [Licence and source](#licence-and-source)). Next, in this order:
   1. ✅ Device Admin: Settings → Biometrics and security → Other security settings →
      Device admin apps → FreeKiosk, then repeat the screen test.
   2. ❌ Not needed. If FreeKiosk is not listed there or the screen still only dims: replace the app
      with the GitHub APK and enable its Accessibility service (FreeKiosk settings →
      Advanced → Accessibility Service → "Open Accessibility Settings").
4. ✅ Stay in Basic mode: no Device Owner. Check that the Home button leads to the normal
   Samsung home screen.
   2026-11-16: confirmed by the owner, Home leads to the One UI home screen.
5. ❌ Enable auto-start on boot.
   2026-11-16: not required. After a restart, pressing Home offers "One UI Home" or
   FreeKiosk, and the owner starts FreeKiosk from there. Do not pick FreeKiosk with
   "Always" in that chooser: Home would then always lead to FreeKiosk and the tablet would
   stop being an ordinary tablet.
6. ⬜ Samsung: Settings → Battery and device care → Battery → Background usage limits →
   **Never sleeping apps** → add FreeKiosk.
   2026-11-17: now required, not optional. Without it the app was gone after 6 h of screen
   off. Also switch battery optimisation off for FreeKiosk (Settings → Apps → FreeKiosk →
   Battery).
7. ⬜ Screen lock: **no PIN or pattern**. Otherwise `screen/on` lights up the lock screen
   instead of the web page.
8. ✅ Give the tablet a fixed address on the home network (DHCP reservation).
   2026-11-16: done by the owner, a reservation by MAC address on the router. The API
   answers on the new address.
9. ⬜ Do not expose the API port to the internet.

## Sources

- [FreeKiosk on GitHub](https://github.com/RushB-fr/freekiosk)
- [FreeKiosk – REST API](https://raw.githubusercontent.com/RushB-fr/freekiosk/main/docs/rest-api.md)
- [FreeKiosk – installation guide](https://raw.githubusercontent.com/RushB-fr/freekiosk/main/docs/installation.md)
- [FreeKiosk – features and modes](https://raw.githubusercontent.com/RushB-fr/freekiosk/main/docs/features-and-modes.md)
- [FreeKiosk – ADB configuration](https://raw.githubusercontent.com/RushB-fr/freekiosk/main/docs/adb-configuration.md)
