---
id: 008
title: Photo frame mode on the wall tablet
type: enhancement
status: in-progress
priority: medium
component: app
created: 2026-11-22
---

# Photo frame mode on the wall tablet

Status 2026-11-22: design agreed with the owner, nothing implemented. No code was read for
this design beyond `PiConfigurator`, `configuration-pi.js` and the list of REST handlers
and web resources, so class names below are proposals.

2026-11-23: added that the slideshow stops while the page is hidden (sections "Page" and
"Screen control"); to be verified on the tablet, see "Open points". Added that the page
loads the previous and the next photo in advance (section "Page"). Decided that the photo
frame is only on a separate address for the tablet (sections "Decisions" and "Page").

2026-11-24: the implementation was thought through against the code, see "Implementation
plan". It changes the design below in six points, A to F; the owner agreed to all of them
the same day. Also decided: the day of a photo is browsed by hand and returns to the random
slideshow by itself (sections "Decisions" and "Slideshow of the day"), and it is resized in
batches, one conversion at a time (change E). Still nothing implemented.

2026-11-24 (later): implementation started. ✅ `photoFrame.py prepare-day-set` with unit tests
(step 2 of "Implementation steps"), committed the same day. It passes on the Mac under Python 3.13
and 3.9 and on the Pi (Python 3.11.2, Pillow 9.4.0 installed the same day). The checks on the
Pi are done, GeoNames included (see "Checks before coding"). The two owner
questions are answered: a `photoFrame.dir` override for the Mac, duplicates stay. Details and
deviations under "Script `photoFrame.py`" and "Implementation steps".

2026-11-24 (late): ✅ steps 2 and 3 done. Step 3 committed (`51c34ea`) and deployed; the
first set of 360 photos was made on the Pi by home-controller in 157 s (step 3 under
"Implementation steps"). Next: step 4, the REST handler.
2026-11-24 (night): ✅ step 4 done, not committed and not deployed: `PhotoFrameHandler` serves
`/rest/photoframe/set` and `/rest/photoframe/photo/<dayKey>/<id>.jpg`; `getPhotoFrameConfig()`
in `configuration-pi.js`. Next: step 5, the page.
2026-11-25: step 4 committed (`9b18428`). ⏳ step 5, the page `/tablet` with the random
slideshow, done and tested in headless Chrome on the Mac; not committed, not deployed, not
tried on the tablet.
2026-11-25 (later): step 5 committed (`95a5c31`) and deployed by the owner, who is trying it on
the tablet with a shorter idle time. ⏳ step 6, the day view, done and tested on the Mac (Python
and Java unit tests, headless Chrome against the real script); committed, not deployed.
Details under "Script `photoFrame.py`", "home-controller", "Page" and step 6.
2026-11-25 (late): step 6 committed (`91f647a`). Owner's changes after the first look: the day
view wraps around its ends, and a second tap hides the controls (step 6); committed (`17bc1c2`).
2026-11-25 (night): ✅ steps 5 and 6 done. Deployed and checked by the owner on the Pi and the
tablet: gestures, day view, day batches on the Pi, and the screen off / on over FreeKiosk with
`tablet/scripts/screen_off.py` and the new `screen_on.py` (no reload) all work. Next: step 7
(screen control) and step 8 (documentation).
2026-11-26: step 7 design refined with the owner: the controller parks when it cannot control
the tablet and resumes on a sign of life of the tablet page ("Screen control" under
"Implementation plan"). Nothing implemented yet.
2026-11-26 (later): ⏳ step 7 coded and committed ("Turn the wall tablet screen off and on by presence"), not deployed, not tried on the tablet:
`FreeKioskClient`, `TabletScreenController`, `POST /rest/photoframe/touch`, the sign of life in
`tablet.js`, three `tablet.*` options. 30 unit tests (fake tablet, local HTTP server); the client
read the real tablet's status (read-only). Deviations under "Screen control" in "Implementation
plan".
2026-11-26 (night): deployed by the owner, the `tablet.*` options set on the Pi and
home-controller restarted (log: `Tablet screen control started`). Changed after the owner's
question: the first presence after start-up reads the screen state, so a screen already off is
woken at once (35 tests); committed ("Wake a screen found off at the first presence after start-up"), not deployed.
2026-11-26 (night, later): deployed. First wake on the tablet at 23:11:00 by `pirSch`: the
screen came on within a second, but `/api/screenshot` right after it answered 503, so the
controller parked ("another app in front after a wake"); the page's sign of life resumed it
4 s later. Fixed: after a wake the controller waits up to 5 s for FreeKiosk in front (37
tests); committed ("Wait for FreeKiosk in front after a wake"), not deployed.
2026-11-26 (night, late): deployed; a screen found off after the restart was woken at
23:40:27 without parking. ✅ step 8, the documentation: `doc/photo-frame.md`, the pointer in
`CLAUDE.md`, `tablet/README.md`. ⏳ step 7 stays open only for the checks on the tablet:
another app in front, off the charger, the quiet hours (see step 7).
2026-11-29: idea for the door camera hardware recorded (Raspberry Pi Zero 2 W with the HP
Webcam HD 3300, MJPEG over Wi-Fi); see "Room for the door camera". Not part of this issue.
2026-12-01: status set to `in-progress` (was still `open`). Steps 1–8 are implemented and
deployed; the issue stays open for further extensions and tuning by the owner.
2026-12-02: code review of the whole work, findings in `010-photo-frame-review-findings.md`. Two
are fixed and committed (`4a25d7b`, `8634477`), not deployed: a screen turned on by hand in the quiet hours is turned
off again after the delay, and a malformed `tablet.api.url` / `tablet.page.url` no longer stops the
start-up and is rejected when saved (details under "Screen control" in "Implementation plan"). The
other findings are open there.
2026-12-02 (evening): the door camera Pi is set up: Raspberry Pi Zero 2 W, Raspberry Pi OS Lite
64-bit, `ustreamer` as a systemd service streaming the HP Webcam HD 3300 at 720p. Description,
installation and the first measurements are in `doc/door-camera.md`. The page side (camera view
on the tablet) is not built. Still part of "Room for the door camera", not of this issue.
2026-12-05: the camera view on the tablet designed with the owner (ring or entrance PIR shows the
camera, Home and door opener buttons over the video, mute by the vestibule PIRs); see "Door
camera view". Nothing implemented.
2026-12-05 (later): the two open points decided (the PIR does not wake the screen in the quiet
hours; after a wake the times of the view run from its end) and the implementation planned in
six steps, see "Implementation plan (2026-12-05)" there. Next: step 1, `DoorCameraController`.
2026-12-05 (evening): ✅ step 1 of the camera plan: `DoorCameraController` with 26 unit tests,
committed ("Add DoorCameraController"), wired to nothing yet and not deployed. Deviations under
step 1 there. Next: step 2, the screen control.
2026-12-06: ✅ step 2 of the camera plan: `TabletScreenController` wakes the screen for a door
view and turns it off again after it, `POST /rest/photoframe/touch` takes a reason; committed
("Wake the tablet screen for a door view"), not deployed. Nothing calls the new methods until
step 3. Deviations under step 2 there. Next: step 3, the channel, REST and wiring.
2026-12-06 (later): ✅ step 3 of the camera plan: the option `doorCamera.streamUrl`, the web
socket `/web-socket/tablet`, `DoorCameraHandler` at `/rest/doorcamera` and the wiring in
`PiConfigurator` (bell, `pirVchH`, the two vestibule PIRs); committed ("Wire the door camera
view to the bell, the PIRs and the tablet page"), not deployed. With the option empty, as on the
Pi now, nothing changes. The page does not use the channel yet. Next: step 4, the page.
2026-12-06 (afternoon): ✅ step 4 of the camera plan: the page (`doorCamera.js`, `doorCamera.css`,
`tablet.js` as the view manager, `pause()` / `resume()` of the photo frame, the 📷 button);
committed ("Show the door camera on the tablet page"), not deployed, not tried on the tablet.
35 checks pass in headless Chrome on the Mac. Next: step 5, the documentation.
2026-12-06 (afternoon, later): two changes after the owner's remarks, committed ("Keep asking
for a door camera, door icon on the opener"): the page asks again every 30 s while
home-controller has no door camera, so one turned on later needs no reload; Bzučák is a round
button with a door icon. 37 checks pass in headless Chrome.
2026-12-06 (evening): ✅ step 5 of the camera plan, the documentation: `doc/door-camera.md`
("View on the wall tablet"), `doc/photo-frame.md`, `CLAUDE.md`, `RaspberryPI/Install.md` §16,
`tablet/doc/integration-design.md`, `tablet/README.md`; committed ("Document the door camera
view on the tablet"). Open: step 6, the deploy and the checks on the tablet, on the owner's
request. Nothing of the camera view is deployed and `doorCamera.streamUrl` is not set on the Pi.
2026-12-12: ✅ the camera button of the frame shows 🎥 instead of 📷, and the console got 📷
(photo frame) and 🎥 (door camera) below its widgets, shown only inside `/tablet`; see "Photo
frame and camera buttons in the console". Checked in headless Chrome, not deployed, not tried on
the tablet.
2026-12-22: the folder config file is renamed to `cfg/photo-frame-folders.cfg` (owner): the
default path in `PiConfigurator`, `default-app.properties`, `doc/photo-frame.md` and
`RaspberryPI/Install.md` §16; compiled, not committed, not deployed. On the Pi the file is
renamed too, so the deployed build, which still reads the old name, finds no folder config until
the new build is deployed. The owner also changed the folders the same day: `Akce` and `Rodinka`
under `/mnt/External4T-2/photos-work` instead of `/mnt/External4T/backup/Photos`, and makes a
new set with them after the restart.
2026-12-22 (later): ✅ blocking a photo with 🚫, designed with the owner and coded the same day,
see "Blocking a photo". Python, Java and page checks pass on the Mac; not committed, not
deployed, not tried on the tablet.
2026-12-22 (14:58): committed (`ff30a82`) and deployed. Before the deploy today's set was
deleted on the Pi (`current` and its manifest), so home-controller started a new one from the
new folders right after its start (index 32 296 photos). The page with 🚫 is served; the button
is not tried on the tablet yet.
2026-12-22 (afternoon): the nightly run is slow, 18 to 30 minutes since the second night; cause
found and the script changed, see "Slow nightly run". ⏳ Coded and tested on the Mac, not
committed, not deployed, not measured on the Pi.
2026-12-22 (15:28): the script change committed (`3db584f`) and deployed. It helped only at
the start of the run; the run was stopped at 300 of 360 photos after 1 115 s.
2026-12-22 (16:07): ✅ the real cause found and removed: the flash drive is slow only for
writes into places written earlier, which vfat does for every photo of an existing day
folder. The drive is formatted as F2FS now; a set of 360 photos takes 188 s. Details in "Slow
nightly run". The set of today was made by hand with the command of home-controller, which
was not restarted. Documentation not committed.

2026-11-24 (evening): ⏳ step 3 coded, not committed and not deployed. `PhotoFrameManager`
starts `prepare-day-set` at 04:00 and at start-up when there is no set; 7 unit tests, and a run
of the real script from the installed distribution on the Mac worked. Open: deploy, the folder
config file on the Pi and the first real run. Deviations under "home-controller".

## Summary

The wall tablet (see `../../../tablet/README.md`) shows the home-controller web UI. When
nobody touches it for about a minute it turns into a photo frame that shows random family
photos. The photos live on USB hard disks attached to the Pi. Those disks are normally spun
down and must stay so during the day, so a nightly job prepares the photos for the day on a
USB flash drive.

Wanted:

- after 1 minute without a touch the web UI switches to the photo frame; each photo stays
  for 30 s;
- going back to photos shown earlier by hand;
- from any photo, a slideshow of the day the photo was taken (forward, back, return to the
  random slideshow);
- the web UI reachable at any moment;
- the screen, and with it the slideshow, on only while somebody is around;
- later, not part of this issue: a door camera view that takes over the screen on the door
  bell or the PIR at the entrance. The design must leave room for it.

The reason for turning the screen off is light at night and in the evening and the life of
the display, not the electricity.

## Facts measured on the Pi (2026-11-22)

- Raspberry Pi 4, 2 GB RAM, about 1.1 GB available; home-controller runs with `-Xmx128m`.
- `/mnt/flash`: 30 GB USB flash drive, vfat (no symlinks), empty.
- No image tool is installed: no Pillow, ImageMagick, vips or exiftool.
- Photo tree `/mnt/External4T/backup/Photos`: 67 192 files in 743 directories, 63 021 of
  them JPG. Listing the whole tree took 8.5 s on the first run and 0.15 s on the second.
  Expect 20 to 30 s including the spin-up.
- Cron on the Pi: phone photo import at 23:00, disk backup at 00:00, Wi-Fi mesh restart at
  05:00. Nothing runs at 04:00.

File names of the JPGs:

| Name format | Count |
| --- | --- |
| `2004_06_11-20_57_46.jpg` | 33 020 |
| `2014-05-22 23.39.56.jpg` | 11 424 |
| `20200908_083910.jpg` | 3 644 |
| no date in the name (`DSC08571.JPG`, `strom 143.JPG`) | 14 933 |

Other files (`mp4`, `mts`, `3gp`, `avi`, `png`, 21 `heic`, logs, documents) are not photos
for the frame.

## Decisions

| Topic | Decision |
| --- | --- |
| Where the frame runs | only on the shell page, a separate address opened by the tablet; the console page used by phones and computers does not change |
| Idle time before the frame starts | 1 minute without a touch |
| Time per photo | 30 s |
| Daily set | 360 photos (3 hours), prepared at 04:00; when it ends it starts again |
| Configuration | every time, path and sensor is set in `PiConfigurator` (Java) and `configuration-pi.js` (page), like the other components |
| Photo size | resized to the tablet screen, 1920 × 1200, EXIF rotation applied |
| Portrait photos | one photo in the middle on a black background |
| Presence | PIR sensors `pirJid` (dining room), `pirObyv` (living room) and `pirSch` (staircase), for now, or a touch; screen off 10 minutes after the last one |
| Quiet hours | 01:00 to 06:00 the screen is never woken |
| Still person (watching TV) | the screen goes off after 10 minutes; accepted for now |
| Folder selection | a config file with absolute paths; a leading `!` excludes |
| Day cache limit | 20 GB; the flash drive is nearly dedicated to the frame |
| Unsorted `!incoming` folder | no special handling, the config file decides |
| Day of a photo | from the file name; the day ends at 04:00 |
| Browsing a day | by hand only, no timer; after 1 minute without a touch the page returns to the random slideshow (owner, 2026-11-24) |
| Location name | offline, from GeoNames, names not translated |
| Files on the flash drive | everything under `/mnt/flash/photo-frame/`, the day cache in `/mnt/flash/photo-frame/cache` |
| Caption | hidden; shown by a tap |
| Tablet wake-up | works, also after two days; takes up to a minute in the worst case |
| Tablet not controllable | two failed wakes, another app in front or off the charger: home-controller stops calling the tablet until the tablet page shows a sign of life (load, visible again, touch), from the tablet's address only (owner, 2026-11-26) |

## Design

### Why the resize runs outside home-controller

Decoding one 20-megapixel JPEG in Java needs about 80 MB of heap. The JVM that drives the
inverter and the boiler has 128 MB. The resize therefore runs in a separate process: a
Python 3 script using Pillow (`apt install python3-pil`). Pillow decodes a JPEG directly at
a reduced size, which keeps one photo within tens of MB and about a second.

The script lives next to the other Pi scripts in
`RaspberryPI/usr/local/bin/homeAutomation/` at the repo root. Proposed name:
`photoFrame.py`, with two commands, `prepare-day-set` and `prepare-day`.

2026-11-24: decided otherwise, the script is part of the distribution, in
`app/src/main/dist/script/` (change A in "Implementation plan").

### Configuration

Everything is configured where the other components are (owner, 2026-11-22): the deployment
configurator in Java and the deployment configuration of the page. Nothing is hard-coded in
the script or in the shared page code. A deployment without the photo frame (`PiPe`,
`martin`, `ondra`) does not create it.

`PiConfigurator` creates the photo frame component with:

| Value | Agreed setting |
| --- | --- |
| folder config file | absolute path |
| directory on the flash drive | `/mnt/flash/photo-frame` |
| time of the nightly preparation | 04:00 |
| photos in the daily set | 360 |
| most photos of one day in the set | 3 |
| end of the day | 04:00 |
| photo size | 1920 × 1200 |
| day cache limit | 20 GB |
| presence sensors | `pirJid` (dining room), `pirObyv` (living room), `pirSch` (staircase) |
| screen-off delay | 10 minutes |
| quiet hours | 01:00 to 06:00 |

The tablet address and the FreeKiosk API key are not in the configurator: they are local
secrets and go to the git-ignored options, like the device addresses (`inverter.ip`,
`boiler.ip`).

`configuration-pi.js` returns the page settings (proposed `getPhotoFrameConfig()`): idle
time before the frame starts (60 s), time per photo (30 s), how long the caption and the
button bar stay (a few seconds).

Consequence: **home-controller starts the nightly preparation, not cron.** The script gets
all values as arguments, so there is one place of configuration and the time is set in
`PiConfigurator`. This replaces the cron entry of the earlier draft.

The presence sensors `pirObyv` and `pirJid` are set up with no action today; the photo
frame attaches a presence action to the sensors it is given.

### Folder config file

The path of the folder list is set in `PiConfigurator`. The file has one absolute path per
line:

```
# shown
/mnt/External4T/backup/Photos/Akce
/mnt/External4T/backup/Photos/Rodinka
# not shown
!/mnt/External4T/backup/Photos/Rodinka/private
```

- A line starting with `/` includes the folder and everything under it.
- A line starting with `!/` excludes the folder and everything under it.
- The longest matching path wins, so a subfolder of an included folder can be excluded and
  the other way round.
- A folder that matches no line is not shown.
- Empty lines and lines starting with `#` are ignored.

Because paths are absolute, a folder whose own name starts with `!` is not ambiguous, and
folders on several disks can be listed.

### Files on the flash drive

```
/mnt/flash/photo-frame/
  index            list of all photos of the included folders
  current          pointer to the active daily set
  sets/<date>/     daily set: resized photos and the manifest
  cache/<day>/     resized photos of a day slideshow
  geonames/        the GeoNames files
```

Only `cache` was named by the owner; the rest is a proposal.

2026-11-24: decided otherwise for the sets. All resized photos are in `cache/<dayKey>/`,
and a daily set is only the manifest `sets/<date>.json` (change C).

### Nightly preparation (04:00, started by home-controller)

1. Walk the included folders and collect the paths of all `.jpg` / `.jpeg` files. No
   incremental index: the walk takes seconds and a fresh list needs no synchronisation when
   photos are moved or deleted.
2. Parse the date and time from the file name (the three formats above). A photo taken
   before 04:00 belongs to the previous day.
3. Save the list as the index on the flash drive. home-controller needs it for the day
   slideshow without waking the disks.
4. Draw 360 photos: first a random day, then a random photo of that day, at most 3 photos of
   one day in the set. Photos without a date in the name form one group per folder and are
   drawn the same way. This keeps bursts of near-identical shots and the years with the most
   photos from dominating.
5. For each drawn photo: read the EXIF, resize to fit 1920 × 1200, apply the rotation, write
   it as JPEG into a new directory on the flash drive. A photo without a date in the name
   gets its date from the EXIF here.
6. Look up the location name (next section).
7. Write the manifest: the order of the set and per photo the file, the date and time, the
   folder name, the location, the source path and the day key.
8. Switch to the new set and delete the old one. vfat has no symlinks, so the switch is a
   small pointer file (or a rename) written last. If any step fails, yesterday's set stays.

Size: about 150 MB per set and several minutes of work.

2026-11-24: with change C the photos of step 5 go to `cache/<dayKey>/`, and step 8 deletes
no photos. Old photos leave through the cache limit, which skips the days of the current
set.

### Location name (GeoNames, offline)

- The GPS position comes from the EXIF during the resize, when the file is open anyway.
  Reading the EXIF of all 63 000 photos every night would take tens of minutes; this way it
  is read for a few hundred.
- The GeoNames file of places above 500 inhabitants (`cities500`, about 10 MB) is downloaded
  once. The script finds the nearest place. No network access, no extra library, no photo
  position leaves the house.
  2026-11-24 (owner): decided otherwise, the nightly run downloads the files itself when
  they are missing or older than 60 days, and deletes old data before the download (see
  "Script `photoFrame.py`"). Still no photo position leaves the house: it only downloads a
  public file.
- Result: place and country, e.g. "Hallstatt, Austria". Names are used as GeoNames has
  them, without translation (owner, 2026-11-22). The country name comes from the GeoNames
  country table.
- Limits: the precision is the nearest town or village, not a peak or a district. The main
  GeoNames name of some large cities is the English one ("Prague", "Vienna"), not the local
  one. Photos without a geotag have no location.

### Slideshow of the day

- The page asks home-controller for the day of the current photo. home-controller finds the
  photos of that day in the index, across all included folders.
- For a photo without a date in the name, the "day" is its folder.
- home-controller starts `photoFrame.py prepare-day`, which resizes the photos into a cache
  on the flash drive, starting at the photo the user came from and continuing forward, then
  backward.
- The page shows photos as they appear. The first one takes 5 to 15 s because the disk
  spins up, so the page needs a loading state. After that the script makes one to two
  photos per second.
  2026-11-24: with change C the photo the viewer came from is already resized, so the day
  view opens at once; the 5 to 15 s and the loading state apply to its neighbours.
- 2026-11-24: decided otherwise in two points above. Only the script reads the index;
  home-controller passes it the day key and the photo id (change B). The script does not
  resize the whole day but batches of 10 photos around the viewer (change E).
- The day is browsed by hand: swipes and the buttons, no photo timer (owner, 2026-11-24).
  After 1 minute without a touch the page returns to the random slideshow, which continues
  from its stored position. A page that becomes hidden (screen off) returns too. Reasons:
  an automatic slideshow of a day left alone would resize the whole day and keep the disk
  awake for hours, and the screen stays on while the PIR sensors see anybody in the room.
- The cache in `/mnt/flash/photo-frame/cache` has a size limit of 20 GB; the days used
  longest ago are deleted first.
- Originals are never sent to the tablet: 5 to 10 MB each over Wi-Fi into a WebView with
  2 GB of RAM is slow and may fail.

### Page

The photo frame is one view of the shell page planned in
`../../../tablet/doc/integration-design.md` (section "Pages").
2026-11-24: the shell page holds the console in an iframe and the frame as a layer above
it (change D).

- The shell page has its own address, and only the tablet opens it (owner, 2026-11-23).
  The photo frame and its idle timer exist only there. The console page that phones and
  computers open today stays as it is, so nothing switches to photos on them. The address
  is chosen during the implementation.
- The idle timer runs in the page: 1 minute without a touch switches to the frame.
- The page loads the manifest and keeps its position in `localStorage`. The position
  survives a screen off and a reload; otherwise the frame would show the same first photos
  after every wake-up. The history for going back is the same list.
- A new manifest (new day) resets the position.
- The page always has the previous and the next photo loaded in advance (owner,
  2026-11-23), so a swipe shows the photo at once. After every change of the photo it loads
  the new neighbour. This holds for the random slideshow and for the slideshow of the day;
  there a neighbour is loaded as soon as the script has made it.
- The slideshow runs only while the page is visible (owner, 2026-11-23). On
  `visibilitychange` to `hidden` the page stops the photo timer and loads no further photo;
  on `visible` it continues from the stored position. home-controller has no channel to the
  page, so the page must not rely on Android pausing the WebView by itself.

Gestures:

| Gesture | Action |
| --- | --- |
| swipe left / right | next / previous photo |
| swipe down | web UI |
| swipe up | button bar |
| tap | caption and button bar together; both hide after a few seconds or on the next tap (owner, 2026-11-25) |

- Button bar: previous, next, "this day", back to the random slideshow, home.
- Caption: date, location, folder name, e.g.
  `24. 3. 2026 · Hanoi, Vietnam · 260300 Vietnam trip`.
- A swipe that starts at the very top edge pulls down the Android status bar. The gesture
  has to start inside the photo.
- Pull-to-refresh and overscroll of the WebView have to be switched off for this view.

### Screen control

- A PIR event of the configured sensors or a touch on the tablet counts as presence.
  2026-11-24: the page reports the touch to home-controller, at most once in 30 s
  (change F).
- 10 minutes after the last one home-controller turns the screen off over the FreeKiosk REST
  API; the next event turns it on.
- Between 01:00 and 06:00 the screen is not woken.
- A wake-up is retried for about a minute. An unreachable tablet is a normal state, not an
  error.
- 2026-11-26 (owner): when home-controller cannot control the tablet, it stops calling it
  and waits for a sign of life of the tablet page; see "Screen control" in "Implementation
  plan". Reason: a tablet that is off for a week, or used as an ordinary tablet, must not
  get a minute of retries after every PIR edge, nor a check every minute.
- The rules of `integration-design.md` apply: act only while FreeKiosk is in front and the
  tablet is on the charger.
- A screen that is off stops the slideshow through the page visibility (section "Page").
  That holds for a real screen off (Device Admin). With the backlight-only fallback of
  `integration-design.md` the page stays visible and the slideshow would run on in the
  dark; the page would then need a signal from home-controller. Not built now.

### Room for the door camera

2026-12-05: designed in "Door camera view (design, 2026-12-05)" below; that section is the
current one. The text here is the earlier sketch.

Not built now. What this issue has to respect:

- The shell page has a view manager with "interrupt and restore": the camera covers any
  view, and afterwards the previous view comes back, including the position in the
  slideshow.
- The frame keeps its state outside its view (manifest and position).
- The camera needs a channel from the server to the page. `websocket.js` exists in the web
  resources; whether it fits is to be checked then. The photo frame does not need it.
- The quiet hours will need an exception for the door bell.

#### Idea: camera hardware and stream (2026-11-29)

Not decided as a design; recorded from a discussion with the owner.

- **Device:** a Raspberry Pi Zero 2 W with an older USB webcam, streaming to the tablet over
  Wi-Fi. It is a separate Pi, not the home-automation Pi, so its setup does not go into
  `RaspberryPI/Install.md`; where it is documented is to be decided when it is built.
  2026-12-02: built; documented in `doc/door-camera.md`.
- **Stream:** MJPEG passed through as the camera sends it, served by `ustreamer` (or
  `mjpg-streamer`), at 1280×720 and 10–15 fps. The Pi only forwards ready JPEG frames, so
  the CPU is almost idle. The page shows it with a plain `<img src=".../stream">`: no WebRTC,
  no HTTPS, latency of a few hundred ms. `ustreamer` also serves `/snapshot` for a still
  picture at the ring. This answers the open question in
  `tablet/doc/integration-design.md` ("a stream the tablet can show without WebRTC?").
- **The limit is Wi-Fi, not CPU.** The Zero 2 W has 2.4 GHz 802.11n only, with a small
  on-board antenna; expect 10–30 Mbit/s, less at the edge of the house. MJPEG 720p takes
  about 4–8 Mbit/s at 10–15 fps and 10–20 Mbit/s at 30 fps. Every client gets its own copy
  of the stream, so two viewers double it. H.264 (hardware encoder on the Zero) would need
  5–10× less, but a browser needs WebRTC or HLS for it; keep that only as a fallback.
  2026-12-05: confirmed, Pi → Mac only 9.2 Mbit/s over Wi-Fi. A USB hub with built-in
  Ethernet gives 136 Mbit/s in the same place; the camera now streams over the cable, Wi-Fi
  stays as a fallback. Details in `doc/door-camera.md`.
  2026-12-05 (later): a second identical camera added on the same Pi, on its own port (8081).
  Both run at 1280×800 and 30 fps at once in room light, 32–44 Mbit/s each; the 10–20 Mbit/s
  estimate above was too low for 30 fps.
  2026-12-05: a camera stream plays smoothly in the tablet's ordinary browser (outside
  FreeKiosk so far), so the tablet's connectivity to the camera Pi is verified.
  2026-12-05 (later): also inside FreeKiosk, as an `<img>` over plain HTTP in `/tablet`. One
  stream: 30 fps, usable. Two at once: about 1 s lag, the tablet's Wi-Fi (86 Mbit/s link) is
  the limit. `.local` names do not resolve on the tablet, so the camera needs a fixed IP.
- **Camera: HP Webcam HD 3300** (USB `03f0:e307`). Compared on the Mac on 2026-11-29 by its
  UVC descriptors and a 720p snapshot:

  | | HP Webcam HD 3300 | Creative Live! Cam Chat HD | Venus USB2.0 Camera |
  |---|---|---|---|
  | MJPEG | up to 1280×800, all modes at 30 fps | up to 1280×720 at 30 fps | none |
  | Uncompressed (YUYV) | 720p at 10 fps | 720p at 10 fps | 640×480 at 30 fps |
  | Picture (720p, evening room light) | sharper, less noise | noisy, about 1 fps | not tried |

  Both the HP and the Creative: UVC 1.0, USB 2.0, 500 mA, fixed focus, auto exposure, auto
  white balance, backlight compensation, power-line flicker filter, built-in microphone. The
  Venus is ruled out: without MJPEG the Zero would have to encode, at a low resolution. The
  Logitech C930e (MJPEG up to 1080p30) stays with the owner's Mac.
- **Constraints:** no IR, so the entrance needs light at night; not weatherproof, so it sits
  behind glass (lens against the glass, against reflections) or in a housing; a 5 V / 2.5 A
  supply, as the camera is powered from the Pi; USB through an OTG adapter on the "USB" port.
- **Audio** (door intercom) is not in the MJPEG stream and would need its own path.
- **Check when built:** `v4l2-ctl --list-formats-ext` on the Zero, the Wi-Fi signal at the
  door, and how the 2.4 GHz link copes with 720p at 15 fps.
  2026-12-02: formats checked on the Zero (MJPEG 720p/800p at 30 fps, as on the Mac). At a
  desk in the evening, 720p at a requested 15 fps gave about 8 fps (auto exposure in the
  dark) and 3.6 Mbit/s per client. Signal at the door and daylight still open. Details in
  `doc/door-camera.md`.

## Implementation plan (2026-11-24)

Written after reading `PiConfigurator`, `AbstractConfigurator`, `Servlet`, the REST
handlers, `floorPlan.html` / `floorPlan.js` / `status.js`, the deploy scripts and the tablet
documents. The changes A to F are agreed by the owner (2026-11-24); the class names and the
rest of this section are still proposals.

### What the code gives

- Java 21. `java.net.http.HttpClient` is already used (`InfluxHttpSender`), Gson is a
  dependency of `extensions`. Nothing starts an external process yet.
- A daily time is scheduled with `Scheduler.getInstance().scheduleTask(LocalTime, Runnable)`
  (cron4j wrapper in `extensions.external.inverter`), as `IntervalScheduler` does.
- `Servlet` picks a `Handler` by path prefix and otherwise serves a static resource.
  `AbstractRestHandler` is built for items listed in `/rest/all/status`; the photo frame is
  not one, so its handler implements `Handler` directly.
- The console is `floorPlan.html` at `/`. It keeps global state, starts in `window.onload`
  and polls `/rest/all/status` every 750 ms. The other pages (`/nodes`, lights, options) are
  separate documents reached by links.
- `setupPir(pin, id, name, activate, deactivate)` takes the actions. `pirJid` and `pirObyv`
  pass `null`, `pirSch` drives the staircase light. `PirStatus` keeps `active` and
  `lastActivate`.
- Local secrets go to the git-ignored `cfg/app.properties` (defaults in
  `default-app.properties`); state that survives a restart goes to `StateMap`.
- `deploy-pi.sh` copies only the distribution tar, unpacked into
  `/usr/local/bin/homeAutomation/home-controller-0.1.0/`; the working directory of the app
  is `/usr/local/bin/homeAutomation`. Files under `RaspberryPI/` are copied by hand.

### Changes to the design (agreed 2026-11-24)

| # | Design above | Proposal | Reason |
| --- | --- | --- | --- |
| A | script in `RaspberryPI/usr/local/bin/homeAutomation/` | script in `app/src/main/dist/script/photoFrame.py`, so it is part of the distribution tar | home-controller passes it arguments; a script copied by hand can differ from the deployed jar |
| B | home-controller finds the photos of a day in the index | only the script reads the index and the folder config | 63 000 paths would hold about 10 MB of the 128 MB heap for good; Java passes a day key and a photo id |
| C | `sets/<date>/` with its own resized photos, `cache/<day>/` for the day slideshow | one store `cache/<dayKey>/<id>.jpg`; a daily set is only a manifest `sets/<date>.json` that points into it | one resize path, one photo address, "this day" already has its first photo, no broken photo while the set is switched |
| D | console and frame as views of one page | the shell page holds the console in an `<iframe src="/">` and the frame as a layer above it | the console is not touched, and the idle timer survives a click to `/nodes` or the options page |
| E | `prepare-day` resizes the whole day | it resizes the 10 photos before and the 10 after the photo the viewer came from (that one is already resized, see C); 10 more only when the viewer gets within 5 of an end; one conversion at a time (owner, 2026-11-24) | a day has 10 to 500 photos; resizing all of them for one click makes no sense |
| F | a touch counts as presence | the page reports touches to home-controller, at most once in 30 s | home-controller has no other way to see a touch |

Consequence of C: the cache eviction skips the days of the current set. Consequence of B:
the open point "who reads the folder config" is answered, only the script.

### Script `photoFrame.py`

- Python 3.9 compatible, Pillow only. The only writer on the flash drive; home-controller
  only reads there.
- `prepare-day-set`: folder config, walk, index, draw, resize, manifest, pointer, eviction.
  Arguments: folder config, flash directory, photos in the set, most photos of one day, end
  of the day, photo size, cache limit, optional seed for tests.
- `prepare-day --day-key K --from ID --before N --after M`: writes `cache/<K>/day.json`
  (the photos of the day in order, from the index, no disk access) when it is missing, then
  resizes the `N` photos before `ID` and the `M` photos after it, the nearest first,
  skipping what exists, and ends. With everything in place it ends at once.
- Batches of the day slideshow (owner, 2026-11-24):
  - entering a day: the 10 photos before and the 10 after the photo the viewer came from,
    so a swipe works in both directions. That photo itself is already resized: it comes
    from the daily set, which shares the store with the day slideshow (change C). The day
    view therefore opens at once, without waiting for the disk; only its neighbours wait;
  - when the viewer gets within 5 photos of either end of the ready range, the page asks
    for the next 10 photos beyond that end;
  - the day is browsed by hand only, so a batch is always the answer to a move of the
    viewer; nothing is resized while nobody touches the tablet.
- Only one conversion runs at a time (owner, 2026-11-24), because of the CPU and the
  memory of the Pi. Two guards: home-controller starts one script process at a time (see
  `PhotoFrameManager`), and the script itself takes one lock file for both commands, so a
  run started by hand or left over from a restart of home-controller cannot run next to
  another one either.
- Index: text file, one line per photo `dayKey <tab> time <tab> path`, sorted. Written to a
  temporary name and renamed.
- Day key: `2026-03-24` for a dated name, `f-<12 hex of the folder path hash>` for a photo
  without a date. Photo id: 12 hex of the hash of the source path. Both are safe as vfat
  names and as arguments, and no source path reaches the page.
- One function resizes a photo for both commands: `draft()` to decode at a reduced size,
  EXIF rotation, fit into 1920 × 1200, write to `<id>.jpg.tmp`, rename, then append one JSON
  line (id, size, EXIF date, location) to `cache/<dayKey>/ready.jsonl`. A photo counts as
  ready when the file and its line both exist; a broken line is skipped.
- The draw takes spare candidates, so an unreadable photo is replaced, not missing.
- GeoNames is loaded on the first photo with a GPS position, not at start, so a day
  slideshow does not wait for it before its first photo.
- Guards: the lock file above; `resource.setrlimit` on the
  address space so a broken or huge image cannot take the Pi's memory (see the 2026-08-03
  incident in `RaspberryPI/Install.md`); started with `nice` and `ionice`.
- Tests: `unittest` (standard library) in `app/src/test/python/`, for the folder rules, the
  name formats, the 04:00 boundary, the draw, the keys and the eviction order. The resize
  test is skipped where Pillow is missing.

2026-11-24, ✅ `prepare-day-set` implemented in `app/src/main/dist/script/photoFrame.py`, 26
tests in `app/src/test/python/test_photo_frame.py` (run from `home-controller`:
`python3 -m unittest discover -s app/src/test/python`; not part of the Gradle build). The
script lands in the distribution tar as `home-controller-0.1.0/script/photoFrame.py`. Details
the plan did not fix, or where it differs:

- Command line: global `--dir`, `--size 1920x1200`, `--day-end 04:00`, `--cache-limit-mb`,
  `--memory-limit-mb` (default 600, 0 = none), `--lock-wait` (default 600 s); then
  `prepare-day-set --folders F --count 360 --per-day 3 [--seed N]`. Exit codes: 0 done,
  1 failed (the previous set stays), 3 lock still busy after `--lock-wait`.
- The lock waits instead of failing at once, so a nightly run started while a leftover batch
  ends still runs.
- `nice` and `ionice` are not applied by the script; home-controller puts them in front of
  the command.
- Hidden files and folders (leading `.`, e.g. macOS `._x.jpg`) are skipped. A missing
  included folder (disk not mounted) is logged; no photo at all fails the run.
- `current` holds the relative name of the manifest, e.g. `sets/2026-11-25.json`. Every other
  manifest in `sets/` is deleted after the switch.
- Manifest: `id` (time of the run, the page reloads when it changes), `size`, and per photo
  `id`, `day`, `time` (from the name, else the EXIF date, else null), `folder` (last folder
  name), `location`, `w`, `h`. No source path.
- `ready.jsonl` line: `id`, `w`, `h`, `taken` (EXIF), `location`. A photo already in the cache
  is not resized again, so a day that comes back in a later set costs nothing.
- Eviction measures each day by the mtime of its `ready.jsonl`; the run touches the days of
  the new set.
- GeoNames: `geonames/cities500.txt` or the downloaded `cities500.zip` as it is, plus
  `countryInfo.txt`. A place farther than 100 km gives no location (photos at sea or from a
  plane).
  2026-11-24, decided otherwise (owner): no zip reading, the flash drive has room for the
  unpacked file. `prepare-day-set` keeps the data itself before the resize: valid means both
  `cities500.txt` and `countryInfo.txt` exist and `cities500.txt` is younger than 60 days
  (`--geonames-max-age-days`). Otherwise it deletes its GeoNames files (also a leftover
  `cities500.zip` and `.tmp` files, nothing else) and downloads `cities500.zip` and
  `countryInfo.txt` from `--geonames-url` (default `https://download.geonames.org/export/dump/`),
  unpacks the zip and deletes it; `cities500.txt` is written last, so a half-done download
  never looks valid. 300 s limit for the downloads. A failure is logged, the run goes on
  without locations, and the next night tries again. Old data is never used silently. The
  day batches (`prepare-day`, later) do not download. Tests download through `file://`
  URLs; 32 tests now.
  On the Pi (from the manual zip, so deleted first): download and unpacking added about
  9 s, the 20-photo run took 18.5 s with 130 MB peak RSS.
- On the Mac a 20-megapixel JPEG takes 0.18 s and about 4 MB above the baseline; the Pi
  numbers are under "Checks before coding".
- The tests write EXIF sub-IFDs as dicts: Pillow 9.4 on the Pi does not save what `get_ifd()`
  returns for a new `Exif`. Reading real photos works the same in 9.4 and 11.

2026-11-25, ✅ `prepare-day` implemented, 43 tests now (Python 3.9 and 3.13 on the Mac, not run
on the Pi yet). Details and deviations:

- `prepare-day --day-key K --from ID --before N --after M` (defaults 10 and 10). It reads the
  photos of the day from the index, writes `cache/<K>/day.json` (`key`, and per photo `id`,
  `time` from the name or null, `folder`; no path) and resizes `ID`, then the nearest first:
  the next photo before the previous one at each distance. Photos already done are skipped.
- `day.json` is written whenever it differs from the index, not only when it is missing: the
  phone import at 23:00 can add photos to a day that is already cached.
- An unknown `ID` (the photo is gone from the index) logs and starts at the first photo of the
  day; an unknown day or a malformed key or id fails with exit code 1.
- A photo that cannot be read gets the line `{"id": …, "failed": true}` in `ready.jsonl` and is
  not tried again while its day is in the cache, by either command, so the day view can step
  over it. A missing file or a disk error (an `OSError` with an errno) is not marked: the disk
  may only be away for a moment.
- SIGTERM ends the script after the photo being decoded, with the line `stopped` and exit code
  4; the temporary file is removed and `ready.jsonl` stays consistent. home-controller sends it
  to stop a batch (see "home-controller").
- The cache limit is applied only by the nightly run. A day batch marks its day as used (the
  mtime of `ready.jsonl`), so the days looked at last are deleted last; the cache grows during
  the day only by what is browsed.
- On the Mac a batch of 19 photos of the Vietnam folder took about 1 s.

### home-controller

`extensions/external/photoframe/`:

- `PhotoFrameConfig`: record with the values of the "Configuration" table.
- `PhotoFrameManager`: schedules the nightly run; starts it right after start-up only when
  there is no set at all (first install), never to catch up a missed night, which would
  wake the disks during the day. Runs every script process, the nightly one and the
  batches, through one slot, so two never run side by side:
  - a batch request that comes while a batch runs is kept as the one waiting request (a
    newer one replaces it) and starts when the running batch has ended;
  - a waiting request for another day stops the running batch, waits for the process to
    end, and only then starts (at most one photo of work is lost);
  - a batch asked for during the nightly run waits until that run ends; the nightly run is
    never stopped.

  No watchdog is needed, a batch ends by itself. The batch size (10) is a
  `PhotoFrameConfig` value. The script output goes to the application log line by line.
- The process start is behind a small interface, so the tests use a fake.

2026-11-24, ⏳ the nightly part done (step 3): `PhotoFrameConfig` and `PhotoFrameManager` in
`extensions/.../external/photoframe/`, `PhotoFrameManagerTest` (7 tests, fake process, no
hardware). Details and deviations:

- `PhotoFrameConfig` has only what the nightly run needs: script, folder config, directory,
  run time, set size, most per day, day end, width, height, cache limit. The batch size, the
  sensors and the screen values come with steps 6 and 7.
- Command: `nice -n 10 ionice -c3 python3 <script> --dir … --size 1920x1200 --day-end 04:00
  --cache-limit-mb 20480 prepare-day-set --folders … --count 360 --per-day 3`. `ionice` only
  on Linux (the Mac has none). `PYTHONIOENCODING=utf-8`, stderr merged into stdout; every
  line goes to the application log as `photoFrame.py: <line>`, then one line with the exit
  code and the duration (exit code 3, lock busy, is a warning; others an error).
- The script is found from the location of the jar: `<app home>/lib/` → `<app home>/script/
  photoFrame.py`. From the IDE (classes in a directory) it is searched upwards for
  `app/src/main/dist/script/photoFrame.py`. A missing script is logged and only fails the run,
  never the start-up.
  2026-11-25, fixed: IntelliJ runs the app with `extensions/build/libs/extensions-0.1.0.jar`,
  a jar without `script/` next to it, so the script was looked for in
  `extensions/build/script/` and the start-up run failed (exit code 2). Now the distribution
  path is used only when the script is there; otherwise the source tree is searched upwards
  from the jar as well. Two more tests (9 in `PhotoFrameManagerTest`).
- The slot is one running process for now: a request while one runs is dropped with a
  warning. The waiting batch request and its rules come with step 6 (the only caller now is
  the nightly run).
- The start-up check (`current` missing) runs in its own thread, because the access to
  `/mnt/flash` can wait for the automount.
- `photoFrame.dir` in `default-app.properties`, empty = `/mnt/flash/photo-frame`. On the Mac
  without it the start-up run fails at once (no `/mnt/flash`), with an error in the log only.
- Folder config: `cfg/photo-frame-folders.txt` relative to the working directory, turned into
  an absolute path in `PiConfigurator` (`/usr/local/bin/homeAutomation/cfg/` on the Pi, which
  is git-ignored and in the nightly backup). On the Mac it is the git-ignored `cfg/` of the
  checkout. Written to `RaspberryPI/Install.md` §16.
  2026-11-24, decided otherwise (owner): an absolute path in `PiConfigurator`,
  `/usr/local/bin/homeAutomation/cfg/photo-frame-folders.txt`, so the place does not depend on
  the working directory. For the Mac an optional `photoFrame.folders` in `cfg/app.properties`
  replaces it, like `photoFrame.dir` (defaults in `default-app.properties`, empty = the
  configurator's path).
  2026-12-22: the file is named `photo-frame-folders.cfg` now (owner), see the status at the top.

2026-11-25, ✅ the batches (step 6), 16 tests in `PhotoFrameManagerTest` now. Details:

- `prepareDay(dayKey, fromId, Direction)`: `BOTH` gives `--before 10 --after 10`, `FORWARD` and
  `BACKWARD` 10 on one side. The batch size is `PhotoFrameConfig.batchSize` (10). Key and id
  are checked against `DAY_KEY` and `PHOTO_ID` before they become arguments.
- The slot rules as planned: one waiting batch, a newer one replaces it; a waiting batch of
  another day stops the running batch with `Process.destroy()` (SIGTERM; `nice` and `ionice`
  exec the script, so it reaches Python); the daily set is never stopped. Added: a daily set
  asked for during a batch runs next, before a waiting batch; the same batch asked for again
  while it runs is ignored.
- `isDayBusy(dayKey)`: a batch of the day runs (and is not being stopped) or waits.
- A stopped batch is logged as `prepare-day <key> stopped after N s`. The script's own
  `stopped` line does not reach the log, because the JDK closes the process streams on
  `destroy()`; checked on the Mac that the cache of the stopped day stays consistent.

`extensions/external/tablet/`:

- `FreeKioskClient`: `status()`, `screenOn()`, `screenOff()`, `isInFront()` over
  `HttpClient`, short timeouts, checks `data.executed`. Address and key from
  `tablet.api.url` / `tablet.api.key` in `cfg/app.properties`; empty means no screen
  control.
- `TabletScreenController`: presence events in, screen commands out, on its own thread.

`app/servlet/rest/PhotoFrameHandler` (implements `Handler`, not in `/rest/all/status`):

| Request | Answer |
| --- | --- |
| `GET /rest/photoframe/set` | the manifest of the current set, the file sent as it is |
| `GET /rest/photoframe/photo/<dayKey>/<id>.jpg` | the photo, cacheable for good (the id never changes its content) |
| `POST /rest/photoframe/day/prepare?key=<dayKey>&from=<id>&dir=both\|forward\|backward` | asks for one batch: `both` around the photo on entering a day, otherwise beyond the given end of the ready range |
| `GET /rest/photoframe/day?key=<dayKey>` | `day.json`, the ready lines and `running`; reads files only, starts nothing |
| `POST /rest/photoframe/touch` | presence for the screen control; 2026-11-26: also the sign of life of the tablet page, sent on load, on becoming visible and on touches (at most once in 30 s) |

`dayKey` and `id` are checked against a fixed pattern before they are used in a path or as
a process argument. JSON written by the script is passed through, not parsed.

2026-11-24, ✅ `set` and `photo` done (step 4), `PhotoFrameHandlerTest` (8 tests). Details:

- The handler gets only the photo-frame directory; the manager comes with the `day` requests
  of step 6.
- `set`: reads `current`, accepts only `sets/YYYY-MM-DD.json`, sends that file with
  `Cache-Control: no-cache`. 404 while there is no set, or when the manifest was deleted
  between reading `current` and opening the file.
- `photo`: `dayKey` is `YYYY-MM-DD` or `f-` + 12 hex, `id` 12 lower-case hex; `Cache-Control:
  public, max-age=31536000, immutable`; 404 when the photo is not in the cache.
- Other paths 404, other methods than GET 405.
- Checked through Jetty with a copy of the first set from the Pi: manifest 62 KB, photo
  `image/jpeg` with the headers above; a `..%2F` path never reaches the handler (Jetty
  normalises it outside `/rest/photoframe`).

2026-11-25, ✅ `day` and `day/prepare` done (step 6), 11 tests in `PhotoFrameHandlerTest` now:

- `POST /rest/photoframe/day/prepare?key=K&from=ID&dir=both|forward|backward`: 204, 400 for a
  malformed parameter, 405 for another method. The handler now gets the manager too.
- `GET /rest/photoframe/day?key=K`: `{"key", "running", "day": <day.json or null>, "ready":
  [<lines of ready.jsonl>]}`, `no-cache`. The files are passed through, not parsed; only
  complete lines that look like an object (`{` … `}`) are taken, so a line the script is
  appending at that moment is left out. 400 for a malformed key.

`getPhotoFrameConfig()` in `configuration-pi.js`: `idleSeconds` 60, `photoSeconds` 30,
`controlsSeconds` 5, `dayRefillDistance` 5, `dayReturnSeconds` 60. The other deployments do not
define it, they have no tablet page.

`PiConfigurator`: creates the config, the manager and the handler, registers
`new StaticPage("/tablet", "/tablet.html", null)`, and passes the presence action to
`pirJid`, `pirObyv` and `pirSch` (for `pirSch` next to its light actions, through the
`Action[]` variant of `setupPir`).

### Page

- `tablet.html` (address `/tablet`), `tablet.js` (view manager with "interrupt and
  restore", idle timer), `photoFrame.js`, `photoFrame.css`; `getPhotoFrameConfig()` in
  `configuration-pi.js`.
- The idle timer listens to touches in the shell and, same origin, in the document of the
  iframe; the listeners are attached again on every `load` of the iframe.
- While the frame covers the console the shell sets `hidden` on the iframe, and
  `Status._refreshImpl` skips a refresh when `document.hidden` or
  `window.frameElement?.hidden`. This is the only change to the shared page code; without it
  the console keeps polling every 750 ms behind the photos.
- Three image elements (previous, current, next), `object-fit: contain` on black.
- When the manifest has a new set id the page reloads itself once. That resets the
  position and also keeps a WebView that runs for weeks fresh.
- Day view: asks for a batch as described under the script, and polls
  `/rest/photoframe/day` once a second only while a batch runs or waits. No photo timer;
  the view returns to the random slideshow after a time without a touch or when the page
  becomes hidden. The refill threshold (5) and the return time (60 s, its own value, not
  the idle time of the web UI) are values of `getPhotoFrameConfig()`.

2026-11-25, ✅ the random slideshow done (step 5), not committed, not deployed, not tried on
the tablet. Files: `tablet.html` (address `/tablet`, a `StaticPage` in `PiConfigurator`, not
linked from the other pages), `tablet.js` (shell, idle timer), `photoFrame.js`,
`photoFrame.css`; one change in `status.js`. Details and deviations:

- Three `<img>` elements; the element of a photo is its step modulo 3, where the step is the
  position without the wrap-around of the set, so the previous, current and next photo always
  have different elements. Cross-fade 0.8 s.
- Position in `localStorage` (`photoFrame.position`: set id and step); another set id starts
  at the first photo.
- The manifest is read when the frame shows, when the page becomes visible, and every 10
  minutes while the frame runs. A new set id reloads the page once; a `sessionStorage` flag
  makes the reloaded page start in the frame instead of the console. Without a set the frame
  shows "Zatím žádné fotky" and asks again every minute; an unreachable server keeps the
  loaded set.
- Gestures as planned, from pointer events: a swipe needs 50 px, a tap moves less than 10 px,
  a gesture that starts in the top 30 px is ignored (Android status bar). Tap: caption and
  buttons; swipe up: buttons only; both hide after `controlsSeconds`. `touch-action: none` on
  the frame and `overscroll-behavior: none` on the page against pull-to-refresh.
- Buttons now: previous, home, next. "This day" and "back to the random slideshow" come with
  the day view (step 6).
- For a desktop browser: arrow keys, Esc (console), space (caption); `/tablet#frame` starts
  in the frame at once.
- The idle timer watches `pointerdown`, `keydown`, `wheel` and `touchstart` in the shell and
  in the console document; the first console document is already loaded when the shell's
  `window.onload` runs, so it is watched there and every later one on the iframe `load`.
- `status.js`: `_refreshImpl` skips while `document.hidden` or `window.frameElement?.hidden`,
  and refreshes at once on `visibilitychange` to visible. This holds for every page with a
  `Status`, not only the tablet: a hidden browser tab no longer polls.
- The touch report to home-controller (change F) is not there yet; it comes with the screen
  control (step 7).
- Tested in headless Chrome (1920 × 1200, driven over the DevTools protocol) with a copy of
  the first set from the Pi and a small Jetty with the real handlers: start in the frame, all
  three photos loaded, no console request while the frame covers it, swipes left and right,
  tap and the 5 s hide, swipe up, the next button, a swipe from the top edge ignored, the
  position after a reload, arrow keys, swipe down to the console and its polling again, a
  touch in the console postpones the frame, the frame after 60 s, a new set id (reload into
  the frame at the first photo), and the message without a set. Not tested: the page being
  hidden (no way to make it hidden in headless Chrome) and anything on the tablet.

2026-11-25, ✅ the day view done (step 6), not deployed, not tried on the tablet. Details and
deviations:

- Buttons: previous, "this day" (📅) or in the day view "back to random photos" (🔀), home,
  next. Key `d` on a desktop.
- Entering keeps the current photo on the screen at once (it is in the cache), asks for a
  `both` batch and polls `/rest/photoframe/day` once a second while `running` is true or the
  server does not answer.
- Moves go over the photos of `day.json` and step over the failed ones. A move to a photo that
  is not ready yet waits with "Načítám…" in the corner and is done when the photo arrives; a
  move before `day.json` arrived waits the same way. At an end of the day a short "První / Poslední
  fotka dne", and "Fotku se nepodařilo načíst" or "Den se nepodařilo načíst" when the batch has
  ended without it.
  2026-11-25 (late), owner: ❌ decided otherwise, the day is a ring. A move past the last photo
  goes to the first one with the notice "První fotka dne", a move back past the first one to the
  last with "Poslední fotka dne"; "Jediná fotka dne" when no other photo of the day is readable.
- Refill: when the viewer is fewer than `dayRefillDistance` (5) photos from an end of the
  photos ready or failed around the current one, the page asks for `forward` or `backward` from the last
  one. Each direction and photo is asked for once, so a photo that stays missing cannot cause
  a loop.
  2026-11-25 (late): with the ring the page looks around the end of the day and asks from the
  first photo that is neither ready nor failed (the script's batch includes its start photo).
  A batch still stops at the end of the day; the next refill then starts at the other end, so
  the script is unchanged.
- 2026-11-25 (late), owner: a tap on a photo shows the caption and buttons, the next tap hides
  them (space on a desktop likewise).
- Known limitation, accepted by the owner (2026-11-25): the page is built for one primary
  tablet; `/tablet` open on another device at the same time is an exception. The random
  slideshow and the position are per browser, so several devices do not disturb each other
  there. The day batches share one script process with one waiting slot
  (`PhotoFrameManager`): a batch of another day stops the running one, and a newer batch
  replaces the waiting one. The device whose batch was stopped or dropped shows "Fotku se
  nepodařilo načíst" and, since each direction and photo is asked for once, stays at the edge
  of the resized photos until it leaves the day (button or the return after
  `dayReturnSeconds`) and enters it again. Nothing breaks on the server: at most one photo of
  work is lost and the daily set is never stopped. Possible fix if it ever matters: the page
  asks again, a few times per photo, when the day reports no batch running and the photo is
  still not ready.
  2026-12-02: changed by findings 4 and 6 of `010-photo-frame-review-findings.md`. A photo that a
  finished batch did not make (file gone, batch stopped or dropped) is stepped over until the day
  view is left, and a move to a photo that is not ready asks for a batch from that photo. The
  device whose batch was stopped no longer stays at the edge; it steps over one photo.
- The caption adds the position, e.g. `25. 3. 2026 · Pleiku, Vietnam · Vietnam2026 · 62 / 79`.
- The image element is chosen by a slot counter that the day view moves by one with every move
  (a step over a failed photo would otherwise give two neighbours the same element). The
  random position (`step`) is not changed by the day view.
- Back to the random slideshow after `dayReturnSeconds` without a touch or key, by the button,
  when the page becomes hidden, or on the way to the console.
- Tested in headless Chrome against a copy of the Mac photo-frame directory, with the real
  `PhotoFrameManager` running the real script: the day view at once with the same photo, the
  buttons of both views, a move before `day.json` waits and is done, 79 photos listed and the
  batch ready in under 4 s, neighbours loaded, seven swipes and a `forward` refill, the random
  position untouched, return after the return time and by the button. Also through curl: two
  days asked for in a row stop the first batch and run the second. The random slideshow tests
  of step 5 pass unchanged.

### Screen control

- Presence = an edge (activate or deactivate) of a configured PIR, a PIR still active, or a
  reported touch. A PIR that stays active during continuous movement gives no new edge, so
  the timeout also looks at `active`.
- Off: 10 minutes without presence, only when `screen.on`, FreeKiosk in front
  (`/api/screenshot` 200) and `battery.plugged`. The controller then stores "turned off by
  me" in `StateMap`, so a restart of home-controller does not leave the screen dark.
- On: a presence event outside the quiet hours while "turned off by me" is set; retried
  for a minute, one attempt at a time, later events during the retry are dropped. After the
  wake it checks that FreeKiosk is in front and reloads the page only when the address
  differs.
- An unreachable tablet is logged once per change of state, at INFO.
- Tests with a fake client and a `Clock`: delay, quiet hours, retry, not in front, not
  plugged. No test talks to the real tablet.

2026-11-26, agreed with the owner: **the controller parks when it cannot control the tablet.**
It replaces four gaps found in the rules above (a wake did not check the charger, "turned off
by me" was never cleared, no rule for another app in front after a wake, a failed screen off
was not repeated) and the retries after every PIR edge for a tablet that is away for days.

- Two modes: **active** (the rules above) and **parked** (no call to the tablet at all, PIR
  events and timeouts are ignored). Start-up is active.
- Active → parked, when:
  - a wake fails twice in a row; one wake is the whole minute of retries, because a tablet
    asleep for hours ignored requests for 35–50 s (`tablet/doc/integration-design.md`, step 3),
    so a single failed request says nothing;
  - at the screen off, another app is in front (`/api/screenshot` 503 while `screen.on`);
  - at the screen off or a wake, the tablet is off the charger (`battery.plugged` false;
    `/api/status` answers also while the screen is off);
  - after a wake, FreeKiosk is not in front.
  Parking clears "turned off by me", so a tablet woken or used by hand is never woken again.
- Parked → active on a **sign of life of the tablet page**: `POST /rest/photoframe/touch`
  from the tablet's address (the host of `tablet.api.url`; requests from other devices are
  presence only, see the known limitation of the day view). The page sends it:
  - on load: hanging the tablet back on the wall means starting FreeKiosk, which loads
    `/tablet`;
  - on `visibilitychange` to visible: a wake by the power button does not reload the page;
  - on touches, at most once in 30 s, as planned (change F).
  The sign of life also counts as presence.
- While active, the controller checks once a minute (presence timeout and a screen off that
  did not get through); while parked it does nothing.
- Log: one INFO line on parking with the reason, one on resuming; nothing in between.
- Known gap, accepted: a tablet on the wall that drops off Wi-Fi while the screen is off (the
  unexplained failure of 2026-11-17) stays dark until somebody presses the power button or
  restarts FreeKiosk.
- Not persisted: a restart of home-controller starts active; if the tablet is still not
  controllable, the controller parks again at the next attempt. "Turned off by me" stays in
  `StateMap`.
- Tests add: two failed wakes park, one failed wake does not; parked makes no calls; another
  app at the screen off parks; off the charger parks; a sign of life from the tablet's address
  resumes, from another address it does not.

2026-11-26, ⏳ coded (step 7), not deployed, not tried on the tablet. Files in
`extensions/.../external/tablet/`: `TabletApi` (the calls, so the tests use a fake),
`FreeKioskClient`, `TabletScreenController`; `PhotoFrameHandler` (`POST /touch`, 204),
`PiConfigurator`, `tablet.js`, `default-app.properties`, `RaspberryPI/Install.md` §16. Details and
deviations:

- Options in `cfg/app.properties`: `tablet.api.url` (empty = no screen control, nothing is
  created), `tablet.api.key`, and new `tablet.page.url`, the page loaded after a wake when
  another one is shown (empty = not checked). The tablet host for the sign of life is the host
  of `tablet.api.url`.
- `FreeKioskClient`: `java.net.http.HttpClient` and Gson; 5 s per request, every call repeated
  every 2 s while the tablet does not answer, up to 60 s; an HTTP error is not repeated. Screen
  on and off are `GET /api/screen/on|off` as in the scripts, with `data.executed` checked;
  `isInFront` is the status of `/api/screenshot` (200 / 503).
- `battery.plugged` is a string on the real tablet (`"ac"`), not a boolean. Taken as plugged:
  `ac`, `usb`, `wireless`, `dock` or `true`; anything else parks, which is the safe side. The
  value with the charger unplugged is still not known (`integration-design.md` test plan,
  step 5).
- One thread for all tablet calls. A PIR edge (both edges of `pirJid`, `pirObyv`, `pirSch`;
  `pirSch` keeps its light actions) only records the time and queues a wake; edges while a
  wake runs are dropped. The minute tick also reads whether one of the three PIRs is active.
- A wake reads `/api/status` first (it answers with the screen off, and its retries cover a
  tablet asleep for hours), parks when off the charger, then screen on, waits up to 5 s for
  `screen.on`, checks FreeKiosk in front and loads `tablet.page.url` only when another page is
  shown.
  2026-11-26 (night): on the tablet `/api/screenshot` answered 503 about one second after the
  screen on, with FreeKiosk in front. The check after a wake now polls it every 0.5 s for up to
  5 s (`waitForInFront`) before parking; the check at the screen off stays a single call.
- Changed: a failed screen off counts like a failed wake. Two failed attempts in a row, of
  either kind, park; otherwise a tablet that disappears with the screen on would be called
  every minute.
- Added: when the screen is already off at the time of the screen off (power button, or the
  screen went dark another way), the controller takes it over as turned off by itself, so the
  next presence wakes it.
  2026-11-26 (night), owner, after the first deploy: that was not enough after a start-up with
  the screen already off: it was taken over only after 10 minutes without presence, which may
  not come in the evening. Now the first presence after start-up (outside the quiet hours)
  reads `/api/status` once: screen off and on the charger → taken over and woken at once; off
  the charger → parked; screen on → nothing more until the screen off. A failed read counts
  like a failed wake. Not needed when "turned off by me" is in `StateMap` from before the
  restart. 5 more tests (25 in `TabletScreenControllerTest`).
- Log at INFO: start, screen off, screen on, screen found off, parked with the reason, resumed.
  A first failed attempt is DEBUG only.
- The sign of life: `tablet.js` posts `/rest/photoframe/touch` on load, on `visibilitychange`
  to visible and on a touch or key at most once in 30 s, in the frame and in the console. A
  post from the tablet's address resumes a parked controller; from any address it is presence
  (so `/tablet` open on a phone also wakes the wall tablet, see the known limitation of the day
  view).
- Tests: `TabletScreenControllerTest` (20: delay, presence, active PIR, wake and page load,
  quiet hours and their bounds, one and two failed wakes, two failed screen offs, parked makes
  no calls, another app, off the charger at off and at wake, not in front after a wake, screen
  found off, sign of life from the tablet and from another address, restart);
  `FreeKioskClientTest` (10, against a local HTTP server: status, `plugged` values, executed /
  not executed, JSON body, 200 / 503, no retry on an HTTP error, unreachable). The client read
  the real tablet once, read-only: `Status[plugged=true, screenOn=false, currentUrl=…/tablet]`,
  in front `false` (screen off).

2026-12-02, after the code review (`010-photo-frame-review-findings.md`, findings 1 and 2), not
deployed, not tried on the tablet:

- Gap in the rules above: a screen turned off by the controller and turned on by hand in the quiet
  hours kept "turned off by me" (no wake clears it there), so it was never turned off again and
  stayed on until the first presence after 06:00. Now a sign of life from the tablet's address in
  the quiet hours, while the flag is set, reads `/api/status` once: screen on → the flag is cleared
  and the 10 minutes apply; screen off → nothing; off the charger → parked. 3 more tests (28 in
  `TabletScreenControllerTest`).
- `tablet.api.url` and `tablet.page.url` must be http(s) URLs with a host
  (`FreeKioskClient.parseUrl`). A malformed one at start-up logs an ERROR and leaves the screen
  control off; before, `URI.create` threw inside `configure()` and the application did not start.
  `UrlOptionValidator` rejects such a value when the option is saved. 2 more tests (14 in
  `FreeKioskClientTest`).

### Order of work

Each step ends with something to look at. The numbers in brackets are the steps below.

1. Checks, before any code (next section).
2. Script `prepare-day-set` with tests, run by hand on the Pi; look at the photos and the
   manifest (1, 2).
3. Handler `set` and `photo`, the frame view alone in a desktop browser (4, part of 5).
4. `PhotoFrameManager` with the nightly run (3).
5. `prepare-day`, handler `day`, the day view (6).
6. Shell page with the iframe, idle timer and gestures, on the tablet (rest of 5).
7. Screen control (7).
8. Documentation (8).

### Checks before coding

They decide between branches of the plan, and each takes minutes:

- Tablet: does the page get `visibilitychange` on `/api/screen/off` and `on`, and do its
  timers still run while the screen is off? A test page that reports both to a server log.
  If not, the page reads the screen state from home-controller with its set poll.
  2026-11-25 (night): ✅ checked by the owner with `screen_off.py` / `screen_on.py`, the page
  survives the screen off and on; no poll of the screen state needed.
- Tablet: swipes inside the FreeKiosk WebView (pull-to-refresh, overscroll), and touch
  listeners in the document of a same-origin iframe.
  2026-11-25 (night): ✅ checked by the owner, the frame works on the tablet.
- Pi: Python and Pillow version after `apt install python3-pil`; time and memory for 20
  photos; the user that runs home-controller can write `/mnt/flash` and read the photo tree.
  2026-11-24, ✅ done: Debian 12 with Python 3.11.2; `python3-pil` installed, Pillow 9.4.0.
  `/mnt/flash` is vfat mounted with `uid=1000,gid=1000` (user `pi`, who runs home-controller)
  and `x-systemd.automount`; write, rename over a file, `flock` and `utime` work there. All 26
  tests pass on the Pi with their temporary files on the flash drive. A run of
  `prepare-day-set --count 20` on `Akce/260300 Vietnam trip` (942 photos, disk already
  spinning, under `nice` / `ionice`, without GeoNames): 6.7 s in all, about 0.3 s per photo,
  peak RSS 59 MB, about 440 KB per resized photo. So a set of 360 takes about 2 minutes and
  160 MB. Memory with GeoNames loaded is not measured yet.
  2026-11-24, later: the same run with GeoNames (`cities500.zip`, 14 MB, 42 MB unpacked,
  read from the zip): 9.3 s, peak RSS 127 MB, so the place table costs about 3 s and 70 MB
  once per run. 19 of 20 photos got a location. The 600 MB address-space limit leaves room.
  Some names are parts of a town rather than the town ("Vinhomes Royal City", a district of
  Hanoi; "Huyện Bảo Lâm", a district), because `cities500` also holds sections of populated
  places (feature code `PPLX`). Leaving them out is possible, not decided.
- ❌ Pi: the largest day and the largest undated folder, from one listing. It tells whether
  change E is enough or the day view needs paging.
  2026-11-24: dropped, the batches of change E are the paging.

### Questions for the owner

- ✅ Changes A to F: agreed?
  2026-11-24: all agreed by the owner; E in the form of batches described above.
- ✅ Development on the Mac has no `/mnt/flash`. Proposal: an optional `photoFrame.dir` in the
  git-ignored `cfg/app.properties` that replaces the `PiConfigurator` value. Or develop only
  against the Pi.
  2026-11-24: the owner chose the `photoFrame.dir` override.
- ✅ The same photo in two folders (phone import and a sorted album) shows twice in a day
  slideshow. Leave it, or drop one by day, time and file size?
  2026-11-24: the owner chose to leave it, duplicates show twice.

## Implementation steps

1. ✅ Install Pillow on the Pi; download the GeoNames file.
   2026-11-24: Pillow 9.4.0 installed (`apt install python3-pil`). `cities500.zip` and
   `countryInfo.txt` downloaded to `/mnt/flash/photo-frame/geonames/`. Not yet written to
   `RaspberryPI/Install.md`, see step 8.
   2026-11-24, later: written, `RaspberryPI/Install.md` §5 (the `/mnt/flash` line of
   `fstab`) and §16 (Pillow, GeoNames).
   2026-11-24, later: the GeoNames download is no longer an installation step, the script
   does it (see "Script `photoFrame.py`"). The manual `cities500.zip` in
   `/mnt/flash/photo-frame/geonames/` was left there on purpose: the first nightly run
   replaces it.
2. ✅ `photoFrame.py prepare-day-set`: folder config, walk, name parsing, draw, resize,
   location, manifest, switch. Unit tests for the folder rules, the name formats, the 04:00
   day boundary and the draw.
   2026-11-24: script and tests done (see "Script `photoFrame.py`"), tests pass on the Pi, a
   run by hand on 20 real photos worked (numbers under "Checks before coding"). Open: a full
   run of 360 with GeoNames and the real folder config. The cache eviction of step 6 came
   with it.
   2026-11-24, 23:46: the full run of 360 with GeoNames and the real folder config is done,
   started by home-controller (numbers under step 3).
3. ✅ home-controller: the photo frame component created in `PiConfigurator`, which starts
   the script at the configured time.
   2026-11-24: coded and tested (see "home-controller"); a run of the real script through
   `PhotoFrameManager` from the installed distribution on the Mac made a set of 3 photos and
   logged the script output. Open: deploy to the Pi, create
   `cfg/photo-frame-folders.txt` there, and look at the first run (it doubles as the open full
   run of step 2).
   2026-11-24, late: `cfg/photo-frame-folders.txt` created on the Pi with `Akce` and `Rodinka`
   under `/mnt/External4T/backup/Photos` (owner's choice for now). Deploy and first run still
   open.
   2026-11-24, 23:44: deployed by the owner; home-controller found no set and started the run
   at once. Index 29 487 photos in 1 127 days and undated folders (4 s), GeoNames deleted (the
   manual zip) and downloaded again (7 s), 360 photos in 157 s, 0 unreadable, cache 88 MB in
   316 day folders (about 245 KB per photo), GeoNames 40 MB. 26 of 360 photos got a location
   (mostly 2000 to 2012 photos from cameras without GPS); 4 have no time; 12 from undated
   folders. One photo logged Pillow's `UserWarning: Truncated File Read` (a damaged EXIF) and
   was resized anyway. Observed: about 34 s between the last resized photo (23:46:04) and the
   end of the run (23:46:38), spent in the manifest, touch and eviction part; not explained
   yet, harmless at 04:00.
4. ✅ home-controller: a REST handler that serves the manifest and the photos from the flash
   drive; `getPhotoFrameConfig()` in `configuration-pi.js`.
   2026-11-24: done, see the status line under "home-controller". Not deployed yet.
5. ✅ Page: photo frame view, idle timer, gestures, caption, position in `localStorage`,
   previous and next photo loaded in advance, stop while the page is hidden.
   2026-11-25: done and tested in headless Chrome on the Mac (see the status line under
   "Page" in "Implementation plan"). Open: deploy, and on the tablet the checks of "Checks
   before coding" (gestures and pull-to-refresh in the FreeKiosk WebView, touches in the
   iframe, `visibilitychange` on screen off and on).
   2026-11-25, later: committed (`95a5c31`) and deployed by the owner; trying it on the tablet
   with a shorter `idleSeconds` (not committed). The checks on the tablet are still open.
   2026-11-25 (night): ✅ the checks on the tablet done by the owner, see the status at the top.
6. ✅ `photoFrame.py prepare-day`, the handler that starts it, the day view in the page, the
   cache limit.
   2026-11-25: done and tested on the Mac (see the status lines of 2026-11-25 under "Script
   `photoFrame.py`", "home-controller", the handler and "Page"). The cache limit stays in the
   nightly run; a day batch only marks its day as used. Committed ("Add the day view to the
   photo frame"). Open: deploy, a batch on the Pi (time with the disk spinning up), and the
   day view on the tablet.
   2026-11-25 (night): ✅ deployed with the ring and tap changes (`17bc1c2`); a batch on the Pi
   and the day view on the tablet checked by the owner. Batch times from the Pi log
   (`photoFrame.py: day …` lines): 11 photos in 10.2 s (day of 12 photos, `both` batch, GeoNames
   load included, disk state unknown); 1 photo in 1.0 s (day of 2). No day yet large enough
   for a `forward` / `backward` refill batch.
   The nightly set of 2026-11-25 04:00 took 614 s against 157 s for the first set the evening
   before (index walk 9 s against 4 s, uneven progress between the 50-photo lines); not
   investigated. `ionice -c3` yields to any other disk I/O, so another job at 04:00 is a
   possible cause.
7. ⏳ Screen control from PIR sensors with the quiet hours (depends on the tablet
   integration, `integration-design.md` test plan step 11).
   2026-11-26: coded with unit tests (see "Screen control" in "Implementation plan"); committed, not
   deployed. Open: the options on the Pi, deploy, and on the tablet: the screen
   off after 10 minutes, a wake by a PIR, parking when another app is in front or the tablet is
   taken off the charger, resuming when FreeKiosk is started again.
   2026-11-26 (night): options set on the Pi, deployed (`2985949`). ✅ checked in the Pi log:
   screen off after 10 minutes (23:25:57), wake by `pirSch` (23:27:01), a screen found off
   after a restart woken at the first presence without parking (23:40:27), resuming on a sign
   of life of the page (23:11:05). ⬜ Open on the tablet: parking with another app in front
   at the screen off and resuming when FreeKiosk is started again, parking off the charger
   (the `battery.plugged` value without the charger is still unknown), the quiet hours after
   01:00.
8. ✅ Documentation: `doc/photo-frame.md`, a pointer in `CLAUDE.md`, update of
   `tablet/README.md`.
   2026-11-26: `doc/photo-frame.md` written (components, configuration, files, nightly run,
   page and day view, screen control, REST, log lines, tests); `CLAUDE.md` points to it and
   no longer says the tablet has nothing implemented; `tablet/README.md` and step 11 of
   `tablet/doc/integration-design.md` updated. The place of the tablet ("living room" in
   `tablet/README.md`) stays as it is until it is decided (see "Open points").
   2026-11-24 (owner): every installation step on the Pi goes to
   `../../../RaspberryPI/Install.md` (repo root), so the Pi can be rebuilt from it; the rule
   is also in `CLAUDE.md` ("Installation steps on the Pi"). Known so far:
   - `sudo apt install python3-pil` (Pillow 9.4.0 on Debian 12);
   - `/mnt/flash`: the USB flash drive, vfat mounted with `uid=1000,gid=1000` (user `pi`)
     and `x-systemd.automount`; the `fstab` line is to be copied from the Pi;
   - ❌ `mkdir -p /mnt/flash/photo-frame/geonames`, then in it
     `wget https://download.geonames.org/export/dump/cities500.zip https://download.geonames.org/export/dump/countryInfo.txt`;
     2026-11-24: dropped, the script downloads GeoNames itself.
   - the folder config file (its path is set in `PiConfigurator`);
   - later steps add their own (e.g. the FreeKiosk address and key in `cfg/app.properties`).

   Each later step that installs or configures something on the Pi adds it there in the
   same change.
   2026-11-24: ✅ the first three items are in `Install.md` §5 and §16; ⬜ the folder config
   file and the tablet settings come with steps 3 and 7.
   2026-11-24, later: §16 now says GeoNames needs internet access at 04:00 instead of a
   manual download.
   2026-11-24, evening: ✅ the folder config file `cfg/photo-frame-folders.txt` is in §16, with
   how to make the first set without waiting for 04:00. ⬜ the tablet settings (step 7).
   2026-11-26: ✅ the tablet settings (`tablet.*` in `cfg/app.properties`) are in §16.

Steps 1 to 6 can be tried in a desktop browser without the tablet, by opening the address
of the shell page.

## Door camera view (design, 2026-12-05)

Status 2026-12-05: design agreed with the owner in a discussion, nothing implemented. Next:
step 1 of "Implementation plan (2026-12-05)" below.
Status 2026-12-05 (evening): ✅ step 1 (`DoorCameraController`, not wired yet). Steps 2 to 6 are
open; next: step 2, the screen control.
Status 2026-12-06: ✅ step 2 (screen control, not wired yet). Steps 3 to 6 are open; next:
step 3, the channel, REST and wiring.
Status 2026-12-06 (later): ✅ step 3 (channel, REST, wiring). The server side is complete;
steps 4 to 6 are open; next: step 4, the page.
Status 2026-12-06 (afternoon): ✅ step 4 (page), checked in headless Chrome only. Steps 5 and 6
are open; next: step 5, the documentation.
Status 2026-12-06 (evening): ✅ step 5 (documentation). Only step 6 is open: the deploy and the
checks on the tablet. How the view works is now in `doc/door-camera.md`; this section stays as
the design and its history.
Status 2026-12-06 (after the review): code review of steps 2 to 5, findings in
`_012-door-camera-review-findings.md`. Findings 1 to 5 are fixed (commits listed there, not
deployed): the screen control (page signals after a wake, the screen judged on the controller's
thread) and the page (buttons live after 1 s, the stream replaced every 5 s, Home in a view on
demand). The notes dated 2026-12-06 (after the review) below mark what they change in this
section. Later the same day findings 6 to 8 were fixed too (a ping on the web socket, one base
URL for the camera requests of the page, an import), and the issue is closed.
The camera Pi runs
(`doc/door-camera.md`); this section is the tablet side. It replaces the sketch in "Room
for the door camera". Class and file names are proposals. One camera for now (port 8080).

### Decisions (owner, 2026-12-05)

- The camera shows on the tablet when somebody rings the door bell or the PIR in front of the
  upper entrance (`pirVchH`, "Vchod hore") sees movement. Both also wake a screen that is off.
- It ends 60 s after the last ring, or 30 s after the end of the movement, whichever is later.
  Then the tablet goes back to what it showed before: the console, or the photo frame on the
  same photo with the photo timer started again.
- The camera interrupts every view, also a console somebody is using. The quick way back is the
  Home button.
- Buttons lie over the video: **Home** and **Bzučák** (door opener, the `openDoor` action of
  `/nodes`), one tap, no confirmation, far from each other.
- Home goes to the console (as in the photo frame) and mutes the entrance PIR for 3 minutes.
  A ring during that time shows the camera again.
  (2026-12-27: the mute is 10 s, on the owner's word. With 3 minutes, movement at the door
  showed nothing on the tablet for 3 minutes after every Home.)
- Activity of the vestibule PIRs `pirZadHVch` ("Zadveri hore vchod") or `pirZadHCh` ("Zadveri
  hore chodba") mutes the entrance PIR for 3 minutes: somebody who leaves the house walks
  through the vestibule first and does not wake the tablet.
- A view held by the PIR alone lasts at most 3 minutes; the PIR shows the camera again only
  after 1 minute without movement. A ring has no limit.
- A camera button for a view on demand comes to the photo frame buttons only. Later (not now):
  buttons for the photo frame and the camera in the console with the floor plan.
- No sound on the tablet at a ring for now; the bell in the living room rings through its relay.

### Behaviour

`DoorCameraController` on the server decides whether the camera shows; the page only follows.
The view is on while one of these holds:

| Part | Starts | Ends |
| --- | --- | --- |
| ring | any button of `zvonekLevySw` / `zvonekPravySw` | 60 s after the last ring |
| movement | activation of `pirVchH`, unless muted or blocked by the limit | 30 s after the deactivation; at once when the PIR gets muted; 3 minutes after its start (limit) |
| door opener | Bzučák pressed in the camera view | 30 s after the press, to see the visitor enter |

- **Mute** of the entrance PIR: until 3 minutes after the last edge (activation or deactivation)
  of `pirZadHVch` / `pirZadHCh`, or after Home. While muted, the PIR neither starts nor holds a
  view. It does not touch the ring part.
- **Limit:** after a movement view ran into its 3 minutes, the PIR starts a view again only when
  it was inactive for 60 s.
- **Home** ends the whole view (ring part included) and mutes the PIR.
- Known and accepted: somebody coming home is seen by the entrance PIR first, so the camera
  shows for the few seconds until a vestibule PIR mutes it.

### Screen

- A ring wakes a screen that home-controller turned off, also in the quiet hours (01:00 to
  06:00). The PIR wakes it outside the quiet hours only (owner, 2026-12-05). In the quiet hours
  the PIR still shows the camera on a screen that is on.
- A door event is not presence. When the view ends and nobody was present since the wake (PIR
  of the tablet, touch), the screen is turned off again at once, not after 10 minutes.
- The page reports a sign of life when it becomes visible, and that counts as presence today.
  After a wake for the door it must not: `POST /rest/photoframe/touch` gets a reason (`load`,
  `visible`, `touch`), and `visible` during a door view is not presence.
- A parked controller (tablet off the charger, another app in front) calls nothing, as for
  presence. The decision of 2026-11-16 holds: home-controller never takes a tablet used by hand.
  Proposed again on 2026-12-05, the owner did not object. A page that is visible anyway still
  shows the camera, as the page gets the event by itself.
- A tablet asleep for hours ignores requests for most of a minute, so the 60 s of a ring could
  pass before the screen is on. So when a wake was needed, the times of the view run from the
  end of the wake (owner, 2026-12-05).

### Server

- `DoorCameraController` (`extensions/.../external/tablet/`): own thread and clock, like
  `TabletScreenController`; the sensor actions only queue events. Inputs: `ring()`,
  `entranceMotion(active)`, `vestibuleActivity()`, `home()`, `doorOpened()`. Output: a listener
  with the state `{show, reason}`, called on every change; the end is timed here, never by the
  page. The times are constants of `PiConfigurator.createDoorCameraController()`.
- `TabletScreenController`: `doorViewStarted(alsoInQuietHours, wakeFinished)` and
  `doorViewEnded()`.
- Channel to the page: a WebSocket at `/web-socket/tablet` (`DoorCameraWebSocketHandler`; the
  infrastructure and `websocket.js` with its reconnect exist, used by the simulation so far).
  The state goes to every connected page on a change and to a page right after it connects.
  The message carries the stream address.
- `DoorCameraHandler` at `/rest/doorcamera`: `POST /home`, `POST /open` (runs the door opener
  action and extends the view), `GET` the state for debugging.
- Option `doorCamera.streamUrl` in `cfg/app.properties`: `http://<camera-ip>:8080/stream`. An
  IP address, as the tablet does not resolve `.local` names. Empty = no door camera at all.
  Checked like the tablet URLs (`UrlOptionValidator`). The stream goes from the camera Pi to the
  tablet directly, not through home-controller.
- Only `PiConfigurator` has it. Wiring: the controller's actions are added to the bell bindings,
  to both edges of `pirVchH` and to both edges of the two vestibule PIRs.
- Log at INFO: `Door camera shown (ring | movement)`, `Door camera hidden after N s (timeout |
  home | muted | limit)`; the mute itself at DEBUG, as the vestibule PIRs fire all day.

### Page

- `tablet.js` becomes the view manager: the camera is a third layer above the console and the
  photo frame (`doorCamera.js`, `doorCamera.css`, `<div id="doorCamera">` in `tablet.html`).
- Show: the idle timer stops, the console is hidden (so it does not poll), the frame is paused
  with a new `pause()` that stops its timers but keeps the position and the day view (`hide()`
  leaves the day view). Hide: `resume()` renders the same photo and starts the photo timer (or
  the day return timer) from zero; a console comes back with the idle timer from zero.
- The stream is an `<img>` created at show and removed from the document at hide, so the
  30 to 45 Mbit/s flow only while the camera is seen. On `error`: "Kamera nedostupná" and a new
  try every 2 s; the buttons work meanwhile.
- The buttons stay visible all the time: Home bottom left, Bzučák bottom right; Bzučák is lit
  for the 5 s of the relay. Home: `POST /rest/doorcamera/home`, then the console.
- The page asks for the state again when it becomes visible (a message over the socket). When
  the socket is closed for more than 10 s, a camera view is hidden, so a stopped home-controller
  does not leave the camera on.
- 📷 among the photo frame buttons: a view on demand, local to the page, closed after 60 s
  without a touch (back to the frame) or by Home. A view asked for by the server takes it over.

### Implementation plan (2026-12-05)

Written against the code as of commit `fe31358`. Steps 1 (2026-12-05) and 2 to 5 (2026-12-06)
are done, step 6 is open. Each step is one
commit with the prefix `todo-008: `, builds on its own (`./gradlew compileJava compileTestJava`)
and is ticked off here with a dated line when done. None of the tests below touches the tablet,
the camera or another device; read a test before running it all the same (see `CLAUDE.md`).

#### What the code gives

- `Action` is `perform(int)` plus `getActor()`; `GenericCodeAction` wraps a lambda.
  `ActionBinding(pin, Action[] onLow, Action[] onHigh)`; a button press is the low edge.
- The bell: `zvonekAction` (`SwitchOnActionWithTimer(obyvakZasLZvonek, 5)`) bound to the four
  buttons of `zvonekLevySw` and of `zvonekPravySw` (`PiConfigurator`, "zadveri venku"). The door
  opener: `bzucakAction` (`SwitchOnActionWithTimer(bzucakDvere, 5)`), also the servlet action
  `openDoor`.
- `setupPir(pin, id, name, Action[] activate, Action[] deactivate)`; the `actions(...)` helper of
  `PiConfigurator` drops nulls. `pirVchH`, `pirZadHVch` and `pirZadHCh` have light actions today.
- `TabletScreenController` is created after the bell bindings (it only needs `pirStatusList`
  lazily), so its creation can move up. Its work runs on one thread; `parked` and
  `screenStateKnown` are fields of that thread, "turned off by me" is in the `StateMap`.
  `tick()` every minute turns the screen off; `onPageSignal()` counts every sign of life as
  presence.
- `TabletScreenControllerTest` has a `FakeTablet`, a `MemoryStateMap` and a `MutableClock`, and
  calls the package-private `handle…()` / `tick()` methods directly, without the executor.
- WebSocket: `Servlet` takes a list of `WebSocketHandler` and serves them under `/web-socket`;
  `PiConfigurator` passes an empty list today. Pattern in `SimulationWebSocketHandler`: a set of
  adapters, `AbstractWebSocketAdapter.sendText()`, `onWebSocketText()` for messages from the
  page. Page side: `SimpleWebSocket` in `websocket.js` (reconnect after 1 s, no open / close
  hook), URL `"ws://" + host + "/web-socket/<path>"` as in `simulation.js`.
- `PhotoFrameHandler` is a plain `Handler` with sub-paths and a static, testable core; its
  `POST /touch` calls `onPageSignal(remoteAddr)`. `tablet.js` sends it on load, on visible and on
  a touch (at most once in 30 s).
- `PhotoFrame.hide()` leaves the day view and stops the timers; `_isRunning()` is
  `shown && !document.hidden`; `_restartPhotoTimer()` starts the 30 s from zero.
- Options: `default-app.properties` holds the defaults, `UrlOptionValidator` checks URL options
  at start-up and when saved.

#### Step 1: `DoorCameraController` ✅

2026-12-05: done and committed ("Add DoorCameraController"); nothing uses the class yet. 26 tests
pass (`DoorCameraControllerTest`), one of them with the real thread and clock and times of
100 to 200 ms; the others call the `handle…()` methods and `evaluate()` with the `MutableClock`
of `TabletScreenControllerTest`. Different from the text below:

- The listener is set by `setListener()`, not in the constructor: the WebSocket handler of
  step 3 is created after the controller. The constructor is `(Config, Screen, Clock)`.
- `State.reason` is the part that holds the view now, a ring before movement before the door
  opener. So the listener also gets a change of the reason while the view stays on (e.g. `RING`
  then `DOOR_OPENER`); two equal states never follow each other.
- "While `waking`, no part ends" holds for the ends by time. A mute (vestibule) and Home end
  the movement part during a wake too.
- New: a wake that reports no end counts as finished after 5 minutes (`WAKE_TIMEOUT`, with a
  warning in the log), so a view cannot stay on for ever.
- The screen is asked at every ring and at every new movement part, but not while a wake runs
  and not for the door opener. `doorViewEnded()` comes once, at the end of a view in which the
  screen was asked.
- The door opener alone starts a view too (Bzučák pressed in a view on demand).
- After the limit, an activation counts only when the PIR was inactive before it; every other
  activation call is taken as an edge, so a lost deactivation does not block the PIR.
- A failure of the listener or of the screen is logged and does not stop the timing.

`extensions/.../external/tablet/DoorCameraController.java`, test `DoorCameraControllerTest`.

- `record Config(Duration ringTime, Duration motionTail, Duration openTime, Duration mute,
  Duration motionLimit, Duration motionQuiet)`: 60 s, 30 s, 30 s, 3 min, 3 min, 60 s.
- Collaborators, both interfaces declared in the class so the test fakes them:
  - `Screen`: `boolean doorViewStarted(boolean alsoInQuietHours, Runnable wakeFinished)` (true =
    a wake was started and `wakeFinished` will be called) and `void doorViewEnded()`. Null = no
    screen control.
  - `Listener`: `void changed(State state)` with `record State(boolean show, Reason reason)`,
    `Reason` = `RING`, `MOVEMENT`, `DOOR_OPENER`.
- Public inputs, each only queues the work on the controller's own thread ("DoorCameraController",
  a single-thread scheduled executor, as in `TabletScreenController`): `ring()`,
  `entranceMotion(boolean active)`, `vestibuleActivity()`, `home()`, `doorOpened()`, plus
  `getState()` and action getters for the bindings (`getRingAction()`,
  `getEntranceMotionAction(boolean active)`, `getVestibuleAction()`).
- The logic is in package-private `handle…()` methods and `evaluate()`, called by the test
  directly with a `MutableClock`:
  - state: `ringUntil`, `openUntil`, `motionStart` (null = no movement view), `pirActive`,
    `pirInactiveSince`, `mutedUntil`, `limitHit`, `waking`, `shown`, `shownSince`;
  - `evaluate()`: the ring part is on until `ringUntil`, the door opener part until `openUntil`,
    the movement part while `motionStart` is set, the PIR is not muted, the limit is not reached
    and the PIR is active or went inactive less than `motionTail` ago. It ends a finished
    movement part (and sets `limitHit` when the limit ended it), calls the listener and the
    screen on a change, logs, and returns the next moment to evaluate; the executor schedules it;
  - `handleEntranceMotion(true)`: starts a movement part only on this edge, when not muted and,
    after a limit, when the PIR was inactive for `motionQuiet` before it. A PIR still active
    when a mute runs out starts nothing;
  - `handleVestibule()` and `handleHome()` set `mutedUntil`; Home also clears every part;
  - the wake: `handleRing()` asks the screen with `alsoInQuietHours = true`, a new movement part
    with `false`. While `waking`, no part ends. `handleWakeFinished()` restarts the times from
    now: `ringUntil`, `openUntil`, `motionStart`, and the 30 s after a movement that ended during
    the wake.
- Tests: a ring shows for 60 s; a second ring extends; movement holds and ends 30 s after the
  deactivation; ring and movement, the later end wins; a vestibule edge ends a movement view at
  once but not a ring view; a muted PIR starts nothing, an activation after the mute does; Home
  ends everything and mutes, a ring right after it shows again; the limit ends a view after
  3 min and the PIR shows again only after 60 s inactive; the door opener adds 30 s; a wake
  freezes the times and they restart at its end; the screen gets `doorViewStarted` /
  `doorViewEnded` in pairs; the listener gets no duplicate states.
- Run: `./gradlew :extensions:test --tests "*DoorCameraControllerTest*"`.

#### Step 2: screen control ✅

2026-12-06: done and committed ("Wake the tablet screen for a door view"), not deployed; the
door methods are called by nobody until step 3. 48 tests pass in `TabletScreenControllerTest`
(17 new), 12 in `PhotoFrameHandlerTest` (1 new). The only change that is live after a deploy:
the page sends the reason with its sign of life. Different from the text below:

- "No presence came after that" counts from the start of the wake, not from its end, so
  somebody who walks to the tablet while it wakes keeps the screen on. A PIR of the tablet
  that is still active at the end of the view keeps it on too.
- `wakeFinished` of the last call is the one that runs: a second `doorViewStarted()` during a
  running wake replaces the callback, and the end of the wake is reported once.
- `doorViewStarted()` returns false when the controller is not started (nothing could run the
  wake).
  2026-12-06 (after the review), finding 2 of `_012-door-camera-review-findings.md`: it now returns true
  and queues the check also for a screen that is on; the check, not the caller's thread, decides
  whether a wake is needed. The first item of the list below is changed by that.
- The end of a view is handled on the controller's thread. When the next view started before
  that, the screen is left on and the end of the next view decides, also for a screen the first
  view turned on.
- A `visible` signal during a door view is not presence, but it still clears "turned off by me"
  for a screen turned on by hand in the quiet hours (a movement view does not wake there).
  2026-12-06 (after the review), finding 1 of `_012-door-camera-review-findings.md`: also not presence for
  30 s after a wake for a door view, whether the view still runs or not.
- `tablet.js` limits only the `touch` reports to one in 30 s. Before, a `visible` report
  started the 30 s too, so a touch right after a wake for the door would not have been
  reported and the screen would have gone off at the end of the view.
- An unknown `reason` is answered with 400.
- `screenStateKnown` is `volatile` too; `submit()` is package-private, so the door tests can
  run the queued work at once or by hand.
- Log lines: `Tablet screen on (door)`, `Tablet screen off after the door view`,
  `Tablet screen found off at the first door view after start-up, waking it`.

`TabletScreenController` implements `DoorCameraController.Screen`; tests added to
`TabletScreenControllerTest`.

- `doorViewStarted(alsoInQuietHours, wakeFinished)`: marks a door view as running and returns
  true, with a wake queued, when the controller is not parked, the quiet hours allow it and the
  screen is "turned off by me" or its state is not known yet (after a start-up; the wake then
  reads the state and ends at once when the screen is on). `parked` becomes `volatile`. A second
  call while the wake runs queues nothing and returns true. The wake is the existing `wake()`
  with its own log line (`Tablet screen on (door)`); it remembers that it really turned the
  screen on, and when. `wakeFinished` runs when the wake ends, whatever its result.
- `doorViewEnded()`: when this view turned the screen on and no presence came after that, turn
  the screen off now (the existing `screenOff()`, log `Tablet screen off after the door view`).
- While a door view runs, `tick()` does not turn the screen off, and a page signal that is not
  a touch is not presence. `onPageSignal(remoteAddress, boolean touch)`; resuming a parked
  controller works as before for every signal from the tablet.
- `PhotoFrameHandler`: `POST /touch?reason=load|visible|touch`; a missing reason means `touch`
  (a page still cached). `tablet.js`: `reportSignOfLife(reason)`.
- A door event never sets `lastPresence`.
- Tests: a ring wakes a screen turned off here, also in the quiet hours; movement does not in
  the quiet hours; a parked controller makes no call and returns false; the screen is turned off
  again at the end of the view; not when a PIR of the tablet or a touch came meanwhile; a
  `visible` signal during the view does not prevent it; no screen off by `tick()` during the
  view; a screen that was on is left on. `PhotoFrameHandlerTest`: the reason parameter.
- Run: `./gradlew :extensions:test --tests "*TabletScreenControllerTest*"` and
  `./gradlew :app:test --tests "*PhotoFrameHandlerTest*"`.

#### Step 3: channel, REST, wiring ✅

2026-12-06: done and committed ("Wire the door camera view to the bell, the PIRs and the tablet
page"), not deployed. `DoorCameraHandlerTest` (5 tests) passes; `PiConfigurator` compiles but
was not run (it needs the house). Different from the text below:

- The check "on the Mac the state over `GET /rest/doorcamera`" is a test instead of a run by
  hand: `DoorCameraHandlerTest` starts a Jetty on a free local port with both handlers and the
  real controller, and follows a ring, a state request, the door opener and Home over HTTP and
  the web socket. For that `Servlet.createServer(servlet, port)` was split from
  `startServer()`.
- The message always carries `streamUrl`, also with `"show": false`, as the view on demand of
  step 4 needs the address. The reasons are `ring`, `movement`, `door_opener`; `null` when
  hidden.
- The messages are sent on one thread of the handler ("DoorCameraWebSocket"), so a page that
  does not read cannot hold the door camera control up. Each message carries the state at the
  moment it is sent, so a page can get the same state twice, never an older one last.
- `DoorCameraWebSocketHandler` sets itself as the listener of the controller.
- `POST /open` runs the door opener first, then tells the controller; an unknown sub-path is
  404.
- The option is read at start-up only, like the tablet URLs; a malformed one is logged as an
  error and the door camera stays off (`Door camera view off: …`).

- Option `doorCamera.streamUrl=` with a comment in `default-app.properties`, checked by
  `UrlOptionValidator` like the tablet URLs. Empty: no controller, no handlers.
- `app/.../servlet/ws/DoorCameraWebSocketHandler` at `/tablet` (so `/web-socket/tablet`):
  implements `DoorCameraController.Listener`; sends
  `{"show": true, "reason": "ring", "streamUrl": "…"}` to every connected page on a change, to a
  page when it connects, and as the answer to the text message `state`.
- `app/.../servlet/rest/DoorCameraHandler` at `/rest/doorcamera`: `POST /home` →
  `controller.home()`; `POST /open` → the door opener action and `controller.doorOpened()`;
  `GET` → the state as JSON; other methods 405. Test `DoorCameraHandlerTest` with a fake
  controller and action.
- `PiConfigurator`:
  - move `createTabletScreenController()` above the bell bindings and add
    `createDoorCameraController(tabletScreenController)` (null when the option is empty);
  - the bell bindings get `actions(zvonekAction, ringAction)` as the low-edge actions;
  - `pirVchH`: the entrance actions added to both edges; `pirZadHVch`, `pirZadHCh`: the
    vestibule action added to both edges;
  - `wsHandlers.add(...)`, `handlers.add(new DoorCameraHandler(...))`, `start()` beside the
    photo frame manager.
- Check: the build, the handler test, and on the Mac the state over `GET /rest/doorcamera`.

#### Step 4: page ✅

2026-12-06: done and committed ("Show the door camera on the tablet page"), not deployed, not
tried on the tablet. Checked in headless Chrome (1920 × 1200, over the DevTools protocol)
against a small Jetty with the real handlers, the real `DoorCameraController` with short times,
a fake MJPEG stream and `POST` hooks for the bell, the entrance PIR and the vestibule; 35 checks,
all pass:

- from the console and back, with the idle timer from zero; one stream connection while the
  camera is seen and none after it (the `<img>` is gone and the server sees the connection closed);
- from the frame and back on the same photo, the next photo only after its full time from zero;
- from the day view and back into it on the same photo, the day return time from zero;
- Home: console, the view ended on the server, the entrance PIR muted;
- 📷: a view on demand while the server shows nothing, a touch keeps it, closed after its time
  back to the frame; Bzučák in it runs the door opener, lights the button and the server takes
  the view over and ends it;
- movement shows the camera, a vestibule edge hides it at once;
- a stream address that does not answer: the message, one `<img>` after the retries, Home works;
- home-controller stopped during a view: the camera closes after 10 s;
- a server without a door camera: no 📷 button and no connection attempts.

Not checked: the real camera stream, a hidden page (not possible in headless Chrome) and
anything on the tablet; see "To check on the tablet".

Different from the text below:

- The page first asks `GET /rest/doorcamera` and opens the socket only when the answer names a
  stream. Without a door camera on the server there is no 📷 button and no reconnecting every
  second. A door camera turned on later shows after a reload of the page (the nightly reload for
  the new set does it too). A request that fails is repeated after 10 s.
  ❌ 2026-12-06 (later), the reload is not needed any more: while home-controller has no door
  camera, or the request fails, the page asks again every 30 s (checked: found 25 s after a
  restart with the option set, then a ring shows the camera). This is only about the option
  `doorCamera.streamUrl`. An outage of the camera itself, or of home-controller, was never
  touched by it: the stream is tried again every 2 s during a view and anew with every view,
  and the socket reconnects every second.
  Left as it is: a door camera turned off later (option cleared, restart) leaves the page trying
  the socket every second until its next reload.
- 📷 is hidden until the stream address is known (class `has-camera` on the frame).
- The message "Kamera nedostupná" lies under the picture and is also hidden on `load`, so it
  cannot stay over a stream that plays even if the WebView fires no `load` for MJPEG.
- `hide()` clears `src` before it removes the `<img>`; an image only taken out of the document
  can go on loading.
  2026-12-06 (after the review), findings 3 and 4 of `_012-door-camera-review-findings.md`: the buttons act
  only 1 s after the view appeared; the stream is replaced by a new connection every 5 s and a
  connection without a picture after 4 s counts as failed, so the `error` event is no longer the
  only way to the message and the retries.
- `DoorCamera(root, {onHome})`: the only callback. Home sends `POST /home` in a view on demand
  too, so it also mutes the entrance PIR there.
  ❌ 2026-12-06 (after the review, owner), finding 5 of `_012-door-camera-review-findings.md`: Home in a view
  on demand only closes the view; `tablet.js` sends `POST /home` only for a view shown by
  home-controller (`DoorCamera.reportHome()`).
- Bzučák is a wide button with the word, not an icon, as one tap opens the door.
  ❌ 2026-12-06 (later, owner): a door icon (🚪) on a round button like Home, bottom right.
- `pause()` also hides the caption and the buttons of the frame; the day poll does nothing while
  paused and is started again by `resume()` when a batch was running.
- `SimpleWebSocket` got `isOpen()` beside the two hooks; `onclose()` is called after every
  failed reconnect too.
- A view on demand that the server took over ends with the server's view, not after its own
  60 s.

- `websocket.js`: optional `onopen()` / `onclose()` hooks on `SimpleWebSocket` (the simulation
  page is not affected).
- `tablet.html`: `<div id="doorCamera" hidden>` with a message paragraph and the buttons Home
  (bottom left) and Bzučák (bottom right); 📷 (`data-action="camera"`) among the photo frame
  buttons; the scripts `websocket.js` and `doorCamera.js`, the style `doorCamera.css`.
- `doorCamera.js`, class `DoorCamera(root, callbacks)`: `show(streamUrl)` creates the `<img>`,
  `hide()` removes it from the document; on `error` the message "Kamera nedostupná" and a new
  `<img>` after 2 s; the buttons call `POST /rest/doorcamera/home` and `/open` (Bzučák lit for
  5 s) and the callbacks.
- `photoFrame.js`: `pause()` stops the photo, manifest and day timers without leaving the day
  view; `resume()` renders, starts the photo timer or the day return timer from zero and polls
  a day batch that was running; `_isRunning()` and `_onKey()` respect the pause; a new `onCamera`
  callback for 📷.
- `tablet.js` as the view manager: it remembers the view under the camera (console or frame).
  Camera on: stop the idle timer, hide the console, `pause()` the frame, show the camera. Camera
  off: `resume()` the frame or show the console and restart the idle timer. Home in the camera
  always ends in the console. It owns the socket: a `show` state opens the camera, a state
  without `show` closes one opened by the server; `state` is sent when the page becomes visible;
  the camera is closed when the socket stays closed for 10 s. The view on demand is local:
  closed after 60 s without a touch (`cameraSeconds` in `getPhotoFrameConfig()`), taken over by
  a `show` from the server.
- Touches on the camera layer count as activity (sign of life with the reason `touch`).
- Check in headless Chrome on the Mac as in steps 5 and 6 of the photo frame (1920 × 1200, over
  the DevTools protocol): a view from the console and back; from the frame and back on the same
  photo with the timer from zero; from the day view and back into it; Home; 📷 and its timeout;
  a stream address that does not answer. The server side is driven by `POST` requests of a
  small test hook or by a fake WebSocket server; no bell or PIR is needed for it.

#### Step 5: documentation ✅

2026-12-06: done and committed ("Document the door camera view on the tablet"). Different
from the text below:

- `doc/door-camera.md` says in its new section that the view is not deployed and not tried on
  the tablet yet; that line is to be changed with step 6.
- `Install.md` §16 describes the option and says that it is not set on the Pi yet, as nothing
  was done on the Pi in this step.
- `tablet/README.md` got a dated line too (it said "the door bell is not built"), and the
  `CLAUDE.md` entry of `../tablet/` no longer names the door bell as not built.

- `doc/door-camera.md`: a section for the tablet side (behaviour, option, REST, WebSocket, log
  lines, tests), and the opening paragraph no longer says "not built yet".
- `doc/photo-frame.md`: the page (third layer, 📷), the screen control (door view, reason of the
  sign of life), the REST table.
- `CLAUDE.md`: the entries for `doc/photo-frame.md` and `doc/door-camera.md`.
- `../RaspberryPI/Install.md` §16: `doorCamera.streamUrl` in `cfg/app.properties`, and a line in
  the change table at its end.
- `../tablet/doc/integration-design.md`: the door bell rows and the answered open questions.

#### Step 6: deploy and checks on the tablet ⬜

Deploy only on the owner's request (`CLAUDE.md`, "Deploy"). Before it: a fixed address for the
camera Pi's Ethernet interface and `doorCamera.streamUrl` set on the Pi. Then the list "To check
on the tablet" below, and by hand: a ring with the screen on, a ring with the screen off, a ring
in the quiet hours, movement, leaving the house through the vestibule (no camera), coming home,
Home, Bzučák.

⏳ 2026-12-07: the build with the door camera view and the review fixes runs on the Pi since
2026-12-06 17:56, and `doorCamera.streamUrl` is set since 2026-12-07 (Ethernet address of the
camera Pi; `Door camera control started` in the log, `GET /rest/doorcamera` names the stream).
That address and the address of the tablet are reserved on the router (owner, 2026-12-07).
Still open: nothing is tried on the tablet. FreeKiosk on the tablet did not answer (port 8080
closed, the tablet answers a ping), so the screen control is parked since 2026-12-05 19:23 and
after both restarts.

⏳ 2026-12-07 (13:00): first try on the tablet by the owner. The screen control resumed with the
sign of life of the page. 📷 shows the camera, and the door opener of the view opens the door.
The log shows the rest of that try: `Door camera shown (door opener)`, so home-controller took
the view on demand over, and 6 s later `Door camera hidden after 6 s (home)`, so Home ended it
there. Afterwards the camera reported no client. Still to try by hand: a ring with the screen
on and off, a ring in the quiet hours, movement, leaving through the vestibule, coming home.

✅ 2026-12-12 (owner): leaving the house through the vestibule shows no camera. Still to try by
hand: a ring with the screen on and off, a ring in the quiet hours, movement, coming home.

### To check on the tablet

- ⬜ The WebSocket after a screen off: does it stay connected, or reconnect within about a second
  after the wake?
  2026-12-06 (after the review): home-controller now pings the page every 60 s (finding 6 of
  `_012-door-camera-review-findings.md`). To see: whether the tablet answers with its screen
  off, i.e. whether the connection outlives 5 minutes of a dark screen.
- ✅ Removing the `<img>` really ends the stream (`clients` in `/state` of the camera back to 0).
  2026-12-07: `clients` was 0 a few minutes after the first view on the tablet.
- ⬜ How long `pirVchH` stays active and how often it fires without a person (wind, sun, cats);
  from the log with `script/sensor_events.py`. It decides how often the camera shows.
- ⬜ Delay of the picture at 30 fps ("slightly behind" on 2026-12-05); try 15 fps on the camera.
- ✅ A fixed address for the camera Pi's Ethernet interface (reservation on the router).
  2026-12-07 (owner): reserved on the router; the tablet's address is reserved too.
- ⏳ The real stream in the FreeKiosk WebView: it plays in the `<img>`, the message goes away, and
  what happens when the camera Pi drops out during a view (an `error` with the message and the
  retries, or a frozen picture).
  2026-12-07 (owner): the stream shows in the view opened with 📷. A camera that drops out
  during a view is not tried.
- ⬜ The buttons over the video: size and place of Home and Bzučák, 📷 among the frame buttons.
- ⬜ 2026-12-06 (after the review): the stream replaced every 5 s in the FreeKiosk WebView: no flicker at
  the change, `clients` in `/state` of the camera stays at 1 (2 for a moment) and is 0 after the
  view; the camera Pi unplugged during a view gives "Kamera nedostupná" within about 9 s.
- ⬜ 2026-12-06 (after the review): the buttons dimmed for the first second: long enough against a stray
  tap, not annoying in a view opened with 📷.

## Photo frame and camera buttons in the console (2026-12-12)

Owner, 2026-12-12: 📷 reads as a camera for photos, so the door camera button of the frame
shows 🎥. The console in `/tablet` gets two buttons below its widgets: 📷 starts the slideshow,
🎥 shows the door camera.

- ✅ `tablet.html`: the camera button of the frame shows 🎥 (`&#x1F3A5;`).
- ✅ `floorPlan.js` adds a row with the two buttons after the widgets (`widgetTable` in the wide
  view, `toolbarTable` otherwise). `floorPlan.css` hides the row without the body class
  `in-tablet` and 🎥 without `has-camera`, so phones and computers that open `/` see nothing new,
  and 📷 takes the whole width when there is no door camera.
- ✅ `tablet.js` marks the console document at every load of the iframe and at every camera
  state (`markConsole()`), and gives it `window.tabletShell` with `showFrame()` and
  `openCamera()`. The shell pushes the classes, so it does not matter whether the console builds
  its widgets before or after the shell's `onload`.
- ✅ 📷 does what the idle timer does, at once. 🎥 opens a view on demand as from the frame: local
  to the page, back to the console after `cameraSeconds` without a touch or by Home, taken over
  by a view of home-controller.
- ✅ Docs: `doc/photo-frame.md`, `doc/door-camera.md`.

2026-12-12: checked in headless Chrome (1920 × 1200, over the DevTools protocol) against a small
Python server with the static content, a fake `/rest/doorcamera` and a minimal web socket that
sends one state; 18 checks pass: with a door camera both buttons below the last widget, 🎥 opens
the camera and Home brings the console back, 📷 starts the frame; without a door camera only 📷;
`/` opened on its own shows no buttons. ⬜ Deploy and a look on the tablet (size and place of the
buttons).

## Blocking a photo (2026-12-22)

A new button 🚫 in the button bar blocks the photo on the screen for good, in the random
slideshow and in the day view.

Decisions (owner, 2026-12-22):

- The block is written to the folder config file as a line with `!`, so one file holds
  everything that decides what is shown.
- It is by file name, not by path: `!<file name>`. The names carry the date and time and are
  unique in practice (measured on the Pi: 32 300 photos in `Akce` and `Rodinka`, 32 names
  used twice), and a block by name holds after a photo is moved to another folder.
- Duplicates are not handled: there are none on the disk. Two photos of the same name are
  blocked together.
- No question before the block. A photo comes back by deleting its line by hand.

Implementation, ✅ all coded 2026-12-22:

- ✅ `photoFrame.py`: `FolderRules` reads `!<name>` (no `/` in it) as a blocked file name and
  `walk_photos` skips such files; before, a `!` line was tested against folders only. New
  command `block-photo --folders F --day-key K --id I`: finds the path in the index, appends
  the line (not twice), takes the photos of that name out of the index and the active
  manifest (same set id), deletes their resized files, writes `day.json` again. The folder
  config is written first, so a failure later still blocks the photo from the next set on.
  12 new tests (61 in all).
- ✅ `PhotoFrameManager.blockPhoto()`: a queue of blocks, never dropped or stopped, run before
  a waiting daily set or batch. The slot now tells its three kinds of job apart, so a daily
  set asked for while a block runs waits instead of being refused. 4 new tests.
- ✅ `POST /rest/photoframe/block?key=<dayKey>&id=<id>` in `PhotoFrameHandler`. The page sends
  only the day key and the id, never a path or a name.
- ✅ Page: the button in `tablet.html`, `blockCurrent()` in `photoFrame.js`. The page drops
  the photo from its set and its day at once and does not wait for the server; ids blocked
  on the page are filtered out of every later day list, because the script may run a few
  seconds later. The last photo of a set cannot be blocked. Checked with a stub DOM in node
  (36 checks: both views, the ends of the set and of the day, a day before its list is
  loaded, a failed request), not in a browser.
- ✅ Documentation: `doc/photo-frame.md` ("Blocking a photo", REST, log), `Install.md` §16.

⬜ To check after the deploy: the six buttons fit the width of the tablet; a block on the Pi
writes the line to `cfg/photo-frame-folders.cfg` and the photo is gone after a reload of the
page.
2026-12-22 (16:26): ✅ a block from the tablet by the owner: the `block-photo` run took 1 s,
the line `!<file name>` is in `cfg/photo-frame-folders.cfg`, the photo left the index and the
set (359 photos) and its file left the cache. ⬜ Not confirmed: that the six buttons fit, and
the page after a reload.

2026-12-22: FreeKiosk on the tablet stopped answering between 15:37:52 (a wake for a door
view passed) and 15:39:16 (connection refused on port 8080, the tablet answered ping and had
not rebooted). The screen control parked at 15:41:18 and resumed at 16:25:45, when the owner
started FreeKiosk again. Cause not known.

## Slow nightly run (2026-12-22)

The set made after the deploy of 2026-12-22 took about half an hour. The log shows that this
is not new: 158 s for the first set (2026-11-24), 614 s the next night, 1 063 s the third one,
and 1 100 to 1 830 s every night since 2026-11-27.

Measured on the Pi during that run:

| Disk, 30 s | Reads | Wait per read | Writes | Wait per write | Written |
| --- | --- | --- | --- | --- | --- |
| flash drive (`/mnt/flash`, USB 2.0, Silicon Motion `090c:1000`) | 10 | 206 ms | 55 | 1 116 ms | 1.9 MB |
| photo disk (`/mnt/External4T-2`) | 188 | 9 ms | 0 | | |

`strace` of the script over the same 30 s: 11.4 s in `stat` of resized photos on the flash
drive, 8.9 s reading `ready.jsonl`, 3.9 s opening it, 1.6 s reading the originals, 1.3 s writing
resized photos. So about 85 % of the run waits for the flash drive, and nearly all of it in
reads.

Cause: the writes go to the page cache and the kernel writes them back in the background, at
about a second per request. The drive serves one request at a time, so every read of the
script waits behind the write-back of its own photos, 0.2 to 4 s each. The script read from
the flash drive for every photo whose day was in the cache already (`ready.jsonl` and a
`stat` per resized photo of that day), and at the end once more for every day of the cache
(the size for the cache limit; 57 s on 2026-12-22, about 4.5 minutes on 2026-12-21). The first
run was fast because the cache was empty and nothing was read. No kernel message about the
drive; the mount has neither `sync` nor `flush`.

✅ Change (owner, 2026-12-22): `prepare_day_set` reads everything from the flash drive before
its first write. It draws the photos first, then reads the cache state of their days, the
GeoNames table and the size of the cache, and only then writes the index and resizes. The
cache limit is therefore checked before the photos of the run are added, and it spares the
days of the set on the screen besides those of the new one. New log line
`flash drive: state of <n> days and the cache size read, <n> s`. Two new tests (63 in all),
both fail against the script before the change.

2026-12-22 (15:28), measured on the Pi after the deploy: the reads took 32 s and the first 150
photos 2 minutes instead of 12, then the run slowed down again: with about 35 MB waiting for
the drive the kernel holds the writer back to the speed of the drive, 23 to 83 kB/s. The
`strace` then shows the script waiting in `write`. So the order of the reads was not the
cause, only the first thing to wait. The run was stopped at 300 of 360 photos (1 115 s).

### The real cause: vfat on this drive (2026-12-22)

The idle drive measured alone, still on vfat:

| Test | Result |
| --- | --- |
| one file of 16 MB | 2.5 MB/s |
| 10 files of 250 kB in a new folder, synced | 0.2 s, 7 ms per request |
| 4 kB overwrites in a file just written, each synced | 5 ms |
| reading 16 MB | 24.5 MB/s |
| a file into an **existing** day folder of the cache, synced | median 2.0 s per file, at times 15 to 21 s |

The last line is the same for a file of 1 kB and of 250 kB, and with or without
`ionice -c3`, so neither the amount of data nor the I/O class of the script matters. The
drive is fast where it appends and needs about a second for every write into a place written
earlier (a directory entry of an old day folder, the end of an old `ready.jsonl`); vfat makes
two such writes per photo. That fits the history: the first run wrote only new folders
(158 s), and the runs got slow as the day folders filled.

✅ The drive is formatted as F2FS, which only appends (owner, 2026-12-22; steps in
`RaspberryPI/Install.md` §16 and §5). Measured on it with a copy of the workload:

| Test on F2FS | Result |
| --- | --- |
| 300 new day folders with a photo each (77 MB) | 19 s |
| a photo into each of those 300 folders, after 100 MB written elsewhere | 11.6 s, 39 ms per file |
| a photo into 12 old folders, each synced | 36 ms per file (vfat: 2.0 s) |

Real runs of `prepare-day-set` on the empty drive: 196 s and 188 s for 360 photos, the
write-back done 1.5 s after the end. ⬜ Still to see: a nightly run with a filled cache (the
runs so far started with an empty one), and the drive after weeks of use.

The change of the order of the reads stays: it costs nothing and keeps the reads from waiting.

### GeoNames download fails at times (2026-12-22)

The first run on the new drive got no locations: the download of `cities500.zip` failed with
`SSLError: DECRYPTION_FAILED_OR_BAD_RECORD_MAC`. Not the script and not the Pi: large HTTPS
downloads break about every second time from the Pi (against three servers: GeoNames,
Cloudflare, OVH) and from the Mac in the same network, small ones pass. The second attempt
by hand worked, and the set was made again with locations (76 of 360 photos have one).
⬜ Open: the cause in the home network or the internet line, not looked into; the script tries
the download once per run, so a night can end without locations. A photo resized in such a
night keeps no location while its day stays in the cache.
2026-12-22 (evening): ✅ the last sentence no longer holds: such a photo keeps its position and
gets the place in a later run (finding 9 of `010-photo-frame-review-findings.md`, with finding
10). The download itself is still tried once per run.

## Open points

- The place of the tablet is not final: the kitchen or the dining room (owner, 2026-11-22).
  `tablet/README.md` still says the living room; update it when the place is decided. The
  list of PIR sensors may change with it.
- Who reads the folder config, only the script or home-controller too: decide during the
  implementation, as needed.
  2026-11-24: decided, only the script (change B in "Implementation plan").
- To verify on the tablet: after `/api/screen/off` the page gets `visibilitychange` with
  `hidden`, and with `visible` after `/api/screen/on`. Not measured yet. If the event does
  not come, the slideshow needs another stop signal.
  2026-11-25 (night): ✅ checked by the owner, screen off and on over FreeKiosk work with the
  photo frame; no other stop signal needed.

## Ideas (not part of this issue)

- Names of peaks, castles and other places in the caption (owner, 2026-11-24). GeoNames has
  them beside the towns: class `T` (`MT` mountain, `PK` peak, `HLL` hill, `PASS`), `H`
  (`LK` lake, `WTRF` waterfall), `S` (`CSTL` castle, `CH` church, `HUT` hut), `L` (`PRK`
  park, `RESV` reserve). They come in `allCountries.zip` (roughly 400 MB packed, over 1 GB
  and 10 million rows unpacked; sizes from memory, not checked) or per country (`CZ.zip`,
  `AT.zip`, ...), from the same place as `cities500`. OpenStreetMap extracts (Geofabrik) are
  more detailed but harder to process.
  - Memory: the full file does not fit the 2 GB Pi. It would be filtered once into a small
    file (e.g. only peaks and castles of chosen countries), not every night.
  - The nearest peak is not where the photo was taken: a photo from a valley 3 km below
    Sněžka must not say "Sněžka". A peak is used only within a few hundred metres (300 to
    500 m), or when `GPSAltitude` from the EXIF matches the elevation of the peak; otherwise
    the town stays. Caption e.g. `Sněžka · Pec pod Sněžkou, Czechia`.
  - To be done after the first working frame. It only changes the function that turns a
    position into a text (`GeoNames.lookup` in `photoFrame.py`); nothing else depends on it.
