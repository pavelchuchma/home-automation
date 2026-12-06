# Wall tablet

A tablet mounted on the living-room wall serves as the home-automation display.
When taken off the wall it must stay usable as an ordinary tablet with normal apps.
The home-controller app on the Pi drives it over the local network.

## Status (2026-11-16)

- ✅ **Decision: FreeKiosk** (free, open source), a kiosk browser controlled over its REST
  API. Chosen by the owner on 2026-11-16 after the tests below. The alternatives looked at
  were dropped: Fully Kiosk Browser (paid), WallPanel (no screen off), and Termux with an
  automation app.
- ✅ FreeKiosk 2.0.0 installed on the tablet; first impression: usable.
- ✅ Its REST API answers from the LAN (read-only status calls).
- ✅ Real screen off and on over the API work once FreeKiosk is a Device Admin.
- ✅ Loading a page over the API works.
- ❌ Bringing FreeKiosk back to the foreground from another app: not needed (owner's
  decision). home-controller leaves the tablet alone while another app is in front; whoever
  hangs it back on the wall starts FreeKiosk by hand.
- ✅ Setting the media volume over the API works.
- ✅ Playing a sound from a URL over the API works.
- ✅ Text to speech works in Czech; the pronunciation is poor, which is not a blocker.
- ⏳ Waking after hours of screen off (2026-11-17): one run failed after 6 h 24 min (the
  FreeKiosk process was gone), the next one woke after 9 h 45 min, but only after most of
  a minute of repeated requests. A third run woke after about 11 h within a few seconds.
  Two out of three; not reliable yet.
- ⏳ No code in home-controller yet.
  2026-11-26: the photo frame and the screen control are in home-controller and run on
  the Pi: the shell page `/tablet` (console and photo frame), screen off 10 minutes after
  the last presence (PIRs or a touch), on at the next one, never between 01:00 and 06:00;
  a tablet that cannot be controlled (another app in front, off the charger, no answer)
  is left alone until its page shows a sign of life. See
  [home-controller/doc/photo-frame.md](../home-controller/doc/photo-frame.md). The door
  bell is not built.
  2026-12-06: the door bell is written, not deployed and not tried on the tablet: a ring or
  movement at the entrance shows the door camera on the page `/tablet`. See
  [home-controller/doc/door-camera.md](../home-controller/doc/door-camera.md#view-on-the-wall-tablet).

Next step: the rest of the hands-on test in
[doc/integration-design.md](doc/integration-design.md#test-plan). Write the integration
only after that test passes.
2026-11-26: the screen control was written before the rest of the test, see step 11 there.
Still open there: `battery.plugged` without the charger (step 5), the door bell.

## Use case

| Situation | Tablet |
| --- | --- |
| Nobody home, or everybody asleep | screen off |
| Normal operation, somebody nearby (PIR sensors) | screen on, full-screen web app |

The full-screen web content is one of:

- photo slideshow
- door bell / door intercom (camera view)
- home-automation console

## Device

- Samsung Galaxy Tab A 10.1 (2019), **SM-T510**
- Android 11 (One UI 3.1), the last update for this model
- **Not rooted**
- No fingerprint reader
- Samsung "Protect battery" (charge limit 85 %) is **on**

## Scripts

`scripts/` holds Python 3 scripts (standard library only) that drive the tablet through
the FreeKiosk REST API. Copy `scripts/tablet.example.ini` to `scripts/tablet.local.ini`
(git-ignored) and fill in the tablet address, the API key and the default page.

- `show_page.py [url]`: wakes the screen and loads the page, or reloads it when it is
  already shown.
- `screen_off.py`: turns the screen off and checks that it reports off.
- `screen_on.py`: turns the screen on and checks that it reports on; the page is not
  reloaded, so it shows how the page survived the screen off.

All retry for up to a minute, because a tablet asleep for hours ignores the first requests.

## Documents

- [doc/freekiosk.md](doc/freekiosk.md): FreeKiosk modes and privileges, REST API, test
  results from the tablet, limitations, and setup on the tablet.
- [doc/integration-design.md](doc/integration-design.md): how home-controller should
  drive the tablet (state logic, on-wall detection, door bell override), battery care,
  risks, open questions and the test plan.
- [home-controller/doc/photo-frame.md](../home-controller/doc/photo-frame.md): what
  home-controller does with the tablet today: the page `/tablet`, the photo frame, the
  screen control and its log lines.
