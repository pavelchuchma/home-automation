---
id: 008
title: Photo frame mode on the wall tablet
type: enhancement
status: open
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
| Location name | offline, from GeoNames, names not translated |
| Files on the flash drive | everything under `/mnt/flash/photo-frame/`, the day cache in `/mnt/flash/photo-frame/cache` |
| Caption | hidden; shown by a tap |
| Tablet wake-up | works, also after two days; takes up to a minute in the worst case |

## Design

### Why the resize runs outside home-controller

Decoding one 20-megapixel JPEG in Java needs about 80 MB of heap. The JVM that drives the
inverter and the boiler has 128 MB. The resize therefore runs in a separate process: a
Python 3 script using Pillow (`apt install python3-pil`). Pillow decodes a JPEG directly at
a reduced size, which keeps one photo within tens of MB and about a second.

The script lives next to the other Pi scripts in
`RaspberryPI/usr/local/bin/homeAutomation/` at the repo root. Proposed name:
`photoFrame.py`, with two commands, `prepare-day-set` and `prepare-day`.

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

### Location name (GeoNames, offline)

- The GPS position comes from the EXIF during the resize, when the file is open anyway.
  Reading the EXIF of all 63 000 photos every night would take tens of minutes; this way it
  is read for a few hundred.
- The GeoNames file of places above 500 inhabitants (`cities500`, about 10 MB) is downloaded
  once. The script finds the nearest place. No network access, no extra library, no photo
  position leaves the house.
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
- The cache in `/mnt/flash/photo-frame/cache` has a size limit of 20 GB; the days used
  longest ago are deleted first.
- Originals are never sent to the tablet: 5 to 10 MB each over Wi-Fi into a WebView with
  2 GB of RAM is slow and may fail.

### Page

The photo frame is one view of the shell page planned in
`../../../tablet/doc/integration-design.md` (section "Pages").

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
| tap | caption and button bar together; both hide after a few seconds |

- Button bar: previous, next, "this day", back to the random slideshow, home.
- Caption: date, location, folder name, e.g.
  `24. 3. 2026 · Hanoi, Vietnam · 260300 Vietnam trip`.
- A swipe that starts at the very top edge pulls down the Android status bar. The gesture
  has to start inside the photo.
- Pull-to-refresh and overscroll of the WebView have to be switched off for this view.

### Screen control

- A PIR event of the configured sensors or a touch on the tablet counts as presence.
- 10 minutes after the last one home-controller turns the screen off over the FreeKiosk REST
  API; the next event turns it on.
- Between 01:00 and 06:00 the screen is not woken.
- A wake-up is retried for about a minute. An unreachable tablet is a normal state, not an
  error.
- The rules of `integration-design.md` apply: act only while FreeKiosk is in front and the
  tablet is on the charger.
- A screen that is off stops the slideshow through the page visibility (section "Page").
  That holds for a real screen off (Device Admin). With the backlight-only fallback of
  `integration-design.md` the page stays visible and the slideshow would run on in the
  dark; the page would then need a signal from home-controller. Not built now.

### Room for the door camera

Not built now. What this issue has to respect:

- The shell page has a view manager with "interrupt and restore": the camera covers any
  view, and afterwards the previous view comes back, including the position in the
  slideshow.
- The frame keeps its state outside its view (manifest and position).
- The camera needs a channel from the server to the page. `websocket.js` exists in the web
  resources; whether it fits is to be checked then. The photo frame does not need it.
- The quiet hours will need an exception for the door bell.

## Implementation steps

1. ⬜ Install Pillow on the Pi; download the GeoNames file.
2. ⬜ `photoFrame.py prepare-day-set`: folder config, walk, name parsing, draw, resize,
   location, manifest, switch. Unit tests for the folder rules, the name formats, the 04:00
   day boundary and the draw.
3. ⬜ home-controller: the photo frame component created in `PiConfigurator`, which starts
   the script at the configured time.
4. ⬜ home-controller: a REST handler that serves the manifest and the photos from the flash
   drive; `getPhotoFrameConfig()` in `configuration-pi.js`.
5. ⬜ Page: photo frame view, idle timer, gestures, caption, position in `localStorage`,
   previous and next photo loaded in advance, stop while the page is hidden.
6. ⬜ `photoFrame.py prepare-day`, the handler that starts it, the day view in the page, the
   cache limit.
7. ⬜ Screen control from PIR sensors with the quiet hours (depends on the tablet
   integration, `integration-design.md` test plan step 11).
8. ⬜ Documentation: `doc/photo-frame.md`, a pointer in `CLAUDE.md`, update of
   `tablet/README.md`.

Steps 1 to 6 can be tried in a desktop browser without the tablet, by opening the address
of the shell page.

## Open points

- The place of the tablet is not final: the kitchen or the dining room (owner, 2026-11-22).
  `tablet/README.md` still says the living room; update it when the place is decided. The
  list of PIR sensors may change with it.
- Who reads the folder config, only the script or home-controller too: decide during the
  implementation, as needed.
- To verify on the tablet: after `/api/screen/off` the page gets `visibilitychange` with
  `hidden`, and with `visible` after `/api/screen/on`. Not measured yet. If the event does
  not come, the slideshow needs another stop signal.
