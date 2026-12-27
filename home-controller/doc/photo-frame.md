# Photo frame and wall tablet screen

How the wall tablet turns into a photo frame, how the photos are prepared at night,
how home-controller turns the tablet screen off and on by presence, and how to read
the log. The door camera view of the same page is in [door-camera.md](door-camera.md).
Design, decisions and the history of the implementation in
`doc/todo/008-photo-frame.md`; the download of a photo to a phone in
`doc/todo/_019-photo-frame-qr-download.md`, the rotation in `doc/todo/_020-photo-frame-rotate.md`. The tablet itself (FreeKiosk, its REST API, the device)
is described in `../tablet/README.md` at the repo root; installation on the Pi in
`../RaspberryPI/Install.md` §16.

## Overview

```
04:00  home-controller --starts--> photoFrame.py prepare-day-set --> /mnt/flash/photo-frame (index, cache, set)
                                         reads the photo folders on the USB disks (spun down the rest of the day)

tablet (FreeKiosk) --opens--> /tablet  shell page: console in an iframe + photo frame layer + door camera layer
                   <--------- /rest/photoframe/set, /photo/...  the daily set, from the flash drive only
                   ---------> /rest/photoframe/day/prepare      "this day": a batch of photoFrame.py prepare-day
                   ---------> /rest/photoframe/block            a photo never to be shown again: photoFrame.py block-photo
                   ---------> /rest/photoframe/rotate           turns the original of a photo: photoFrame.py rotate-photo
                   ---------> /rest/photoframe/share            the download link of a photo, shown as a QR code
                   ---------> /rest/photoframe/touch            presence and sign of life

phone --scans the QR code--> /rest/photoframe/original/...      the original of the photo, from the photo disk

PIRs pirJid, pirObyv, pirSch --> TabletScreenController --FreeKiosk REST--> screen off / on
door bell, pirVchH --> DoorCameraController --web socket--> door camera layer (door-camera.md)
```

Only the Pi deployment (`PiConfigurator`) has the photo frame. The other deployments
create none of it.

## Components

| Part | Where | What it does |
| --- | --- | --- |
| `photoFrame.py` | `app/src/main/dist/script/`, in the distribution as `home-controller-0.1.0/script/` | the only writer on the flash drive: index, resize (Pillow), locations (GeoNames), manifest, cache limit; blocks a photo (the only writer of the folder config besides the owner) |
| `PhotoFrameConfig`, `PhotoFrameManager` | `extensions/.../external/photoframe/` | the nightly run at 04:00, the day batches, the blocks of a photo, one script process at a time |
| `PhotoIndex` | `extensions/.../external/photoframe/` | finds the original of a photo in the `index` of the script |
| `PhotoFrameHandler` | `app/.../servlet/rest/`, at `/rest/photoframe` | the set, the photos, the day batches, the block of a photo, the download link and the original, the touch |
| `tablet.html`, `tablet.js`, `photoFrame.js`, `photoFrame.css` | `app/src/main/resources/servlet/content/` | the shell page `/tablet`: idle timer, photo frame, day view, QR code, sign of life; `tablet.js` also switches to the door camera layer (`doorCamera.js`) |
| `lib/qrcode.js` | `app/src/main/resources/servlet/content/` | draws the QR code: `qrcode-generator` 1.4.4 by Kazuhiko Arase (MIT), as published on npm |
| `getPhotoFrameConfig()` | `configuration-pi.js` | page timings |
| `TabletApi`, `FreeKioskClient`, `TabletScreenController` | `extensions/.../external/tablet/` | screen control over the FreeKiosk REST API |

The resize runs in Python, not in the JVM: one 20-megapixel JPEG needs about 80 MB of
heap in Java, and home-controller runs with 128 MB. Pillow decodes a JPEG at a reduced
size within tens of MB.

## Configuration

Fixed values are in `PiConfigurator.createPhotoFrameConfig()`: the folder config file
`/usr/local/bin/homeAutomation/cfg/photo-frame-folders.cfg`, the directory
`/mnt/flash/photo-frame`, the nightly run at 04:00, 360 photos in a set, at most 3 of one
day, the day ends at 04:00, photos 1920 × 1200, a cache limit of 20 GB, batches of 10. The
screen values are in `createTabletScreenController()`: off after 10 minutes, quiet hours
01:00 to 06:00, the PIRs `pirJid`, `pirObyv` and `pirSch`.

Options in `cfg/app.properties` (defaults in `default-app.properties`):

| Option | Meaning |
| --- | --- |
| `photoFrame.dir` | replaces `/mnt/flash/photo-frame` (development on the Mac) |
| `photoFrame.folders` | replaces the path of the folder config file |
| `tablet.api.url` | FreeKiosk REST API, `http://<tablet-ip>:8080`; empty = no screen control |
| `tablet.api.key` | `X-Api-Key`, empty while FreeKiosk has none |
| `tablet.page.url` | the page the tablet shows (`http://<pi-ip>/tablet`), loaded after a wake when another one is shown; empty = not checked |
| `doorCamera.streamUrl` | the stream of the door camera as home-controller reaches it; empty = no door camera view. See [door-camera.md](door-camera.md#option) |

The two tablet URLs must be http(s) URLs with a host. A malformed one is rejected when the option
is saved; found at start-up, it is logged at ERROR and the screen control stays off.

The folder config file has one absolute path per line; `!` in front excludes a folder,
the longest matching path wins, `#` starts a comment, a folder that matches no line is
not shown. A `!` with a file name instead of a path (`!2026-03-24 10.15.00.jpg`) blocks the
photos of that name in every folder; these lines are added by 🚫 on the tablet, see
"Blocking a photo". Example in `Install.md` §16.

Page timings in `getPhotoFrameConfig()`: `idleSeconds` (60, without a touch before the
console turns into the frame), `photoSeconds` (30), `controlsSeconds` (5),
`dayRefillDistance` (5), `dayReturnSeconds` (60), `shareSeconds` (60, the QR code closes),
`cameraSeconds` (60, a door camera opened by a button closes without a touch).

## Files on the flash drive

```
/mnt/flash/photo-frame/
  index                      all photos of the included folders: dayKey <tab> time <tab> path, sorted
  current                    name of the active manifest, e.g. sets/2026-11-25.json
  sets/<date>.json           the daily set: order and per photo id, day, time, folder, location, size
  cache/<dayKey>/<id>.jpg    resized photos, shared by the daily set and the day view
  cache/<dayKey>/ready.jsonl one line per resized (or unreadable) photo
  cache/<dayKey>/day.json    the photos of a day in order, written by prepare-day
  geonames/                  cities500.txt and countryInfo.txt, downloaded by the script
```

- Day key: `2026-03-24` for a photo with a date in the file name (a photo taken before
  04:00 belongs to the day before), `f-<12 hex>` for a folder of photos without a date.
  Photo id: 12 hex of the hash of the source path. No source path reaches the page.
- The caption names the folder of a photo with its parent, e.g. `Rodinka/2005Q4`; a folder
  right below `/` shows alone.
- A folder name goes to the page as it is, in any script. Bytes of a name that are not UTF-8
  (e.g. Latin-2 from an old disk) show as `�` in the caption and as `\udc..` in the log.
- `o` of a photo is the EXIF orientation of its original. The page puts it into the address of
  the resized photo (`?o=6`), so a rotated photo is another one for the browser cache. Records
  made before 2026-12-26 have none.
- A photo counts as ready when its file and its `ready.jsonl` line both exist. A later line
  of a photo replaces an earlier one, in the script and in the page.
- An unreadable photo gets a `failed` line with the time (`at`) and is tried again after 7
  days: a file read while it was being copied fails only once.
- A photo with a GPS position resized without GeoNames data (failed download, damaged data)
  keeps the position in `gps`. Once the data is there, the next run that uses the photo looks
  the place up and appends a line with the `location` and without `gps`.
- The switch to a new set is the `current` file, written last. A failed run leaves
  yesterday's set.
- The flash drive is formatted as F2FS (`Install.md` §16). The drive is fast only where it
  appends; on vfat, which it had until 2026-12-22, every photo added to an existing day
  folder cost about 2 s.

## Nightly run (04:00)

`PhotoFrameManager` starts `nice -n 10 ionice -c3 python3 photoFrame.py … prepare-day-set`:

1. downloads GeoNames when the files are missing or older than 60 days (a failure only
   means no locations tonight; the photos get them in a later run);
2. walks the included folders and parses the date from the file name;
3. draws 360 photos: a random day, then a random photo of it, at most 3 per day;
4. reads everything it needs from the flash drive: the cache state of the drawn days, the
   GeoNames table and the size of the cache; deletes the days used longest ago while the
   cache is above 20 GB, never the days of the set on the screen or of the new one;
5. writes the index and resizes the photos into the cache (EXIF rotation, fit into
   1920 × 1200), with the location of the nearest GeoNames place within 100 km;
6. writes the manifest, switches `current`, deletes the old manifests.

Step 4 comes before the first write on purpose. The flash drive serves one request at a
time, so a read during step 5 waits behind the write-back of the resized photos. A photo
drawn later in place of an unreadable one may still read the state of its day during
step 5. A run takes about 3 minutes (188 s on 2026-12-22); the history of the slow runs on
vfat is in `doc/todo/008-photo-frame.md`, "Slow nightly run".

At start-up home-controller runs it at once only when there is no set at all (first
install). A missed night is not caught up during the day, so the disks stay spun down.
To get a new set without waiting for 04:00, delete `current` and restart home-controller.

The script takes a lock file, so two runs never overlap, also with one started by hand.
It limits its own address space (600 MB). Exit codes: 0 done, 1 failed, 3 lock still busy
after 10 minutes, 4 stopped by SIGTERM.

## The page `/tablet`

FreeKiosk opens `http://<pi-ip>/tablet`. The page holds the normal console (`/`) in an
iframe, the photo frame as a layer above it and the door camera as a layer above both.
Phones and computers open `/` and never see the frame.

- After `idleSeconds` without a touch the frame covers the console. While it does, the
  console does not poll (`status.js` skips while its frame is hidden).
- The position in the set is kept in `localStorage`, so a screen off or a reload continues
  where it stopped. A new set id reloads the page once and starts from the first photo.
- The slideshow runs only while the page is visible; a screen off hides it.
- Gestures: swipe left / right = next / previous; swipe down = console; swipe up = buttons;
  tap = caption and buttons, the next tap hides them. A gesture starting in the top 30 px is
  ignored (Android status bar). On a desktop: arrow keys, Esc, space, `d`, `q`, `l` / `r`
  (rotation), Enter / Esc in the question of 🚫, at the QR code and at an unsaved rotation; `/tablet#frame` starts in the frame.
- Buttons: home, 🎥 door camera (only when home-controller has one), 📅 this day (🔀 back to
  random photos in the day view), 📲 the photo into a phone, 🚫 never show this photo again,
  and at the right edge ↺ ↻ rotation. Photos are changed by a swipe only.
- Below the widgets of the console: 📷 starts the frame at once, 🎥 opens the door camera
  (only when home-controller has one). The console shows 📷 only inside `/tablet`: the
  shell sets the body classes `in-tablet` and `has-camera` of the console document at every
  load of the iframe, and the buttons call `window.tabletShell` of the shell
  (`addTabletButtons()` in `floorPlan.js`). Outside the shell 🎥 goes to the camera
  page `/camera` ([door-camera.md](door-camera.md#camera-page)).
- The door camera covers the console or the frame and gives the view back afterwards
  ([door-camera.md](door-camera.md#page)); its 📷 button goes to the frame whatever it covered. The frame is paused meanwhile (`pause()`,
  `resume()`): it keeps its photo and its day view, and the time of the photo, or the time
  to leave the day view, starts from zero.

### Day view

📅 opens the day of the current photo. The photo is already in the cache, so it shows at
once; the page asks for a `both` batch (10 photos before and 10 after it) and polls
`/rest/photoframe/day` once a second while the batch runs. When the viewer gets within 5
photos of the end of the ready range, the next batch of 10 is asked for. The day is a ring:
past the last photo comes the first one. An unreadable photo is stepped over, and so is one
that a finished batch did not make (the file is gone since the night, the batch was stopped);
that one is tried again at the next visit of the day. Browsing is by hand only; after
`dayReturnSeconds` without a touch, or when the page is hidden, the page returns to the
random slideshow.

`PhotoFrameManager` runs one script at a time. A batch asked for while another runs waits
(a newer one replaces the waiting one); a batch of another day stops the running batch
(SIGTERM, at most one photo lost). The nightly run is never stopped, batches wait for it.
A block of a photo is never dropped or stopped: it waits for the running script and runs
before a waiting nightly run or batch.

Known limitation: the page is built for one tablet. `/tablet` on a second device works for
the random slideshow, but two day views at once can stop each other's batches; the device
that lost its batch steps over one photo.

### Blocking a photo

🚫 blocks the photo on the screen for good, in the random slideshow and in the day view,
after a question in the middle of the screen ("Nezobrazovat" / "Zrušit"). While the question
is open the slideshow stops and swipes do nothing; it closes without a block after 15 s, when
the page is hidden or the camera covers the frame. A photo that left the screen meanwhile (the
day view returned to the random slideshow) is not blocked. After "Nezobrazovat" the page
takes the photo out of its set and its day at once, shows the next one and sends
`POST /rest/photoframe/block` with the day key and the id. The server part runs as `photoFrame.py block-photo`, a moment later when a batch is running:

1. finds the path of the photo in the index and appends `!<file name>` to the folder config
   file (not twice);
2. takes every photo of that file name out of the index, so the day view no longer lists it;
3. takes them out of the active manifest, which keeps its id, so the page is not reloaded;
4. deletes their resized files and writes `day.json` of their days again.

The block is by file name, so it holds after the photo is moved to another folder, and it
ends when the file is renamed. Two photos of the same name in different folders are blocked
together. To show a photo again, delete its line in the folder config file; it comes back
with the next nightly run. A file name with a space at its start or end cannot be blocked
(the script fails, the photo stays). A set is never emptied: its last photo cannot be
blocked on the page.

The folder config file is written by the script and by hand. The script only appends, but
an editor that had the file open before a block overwrites the new line when it saves.

### Rotation

↺ and ↻ turn the photo on the screen by 90°, in the random slideshow and in the day view. The
first press changes the other buttons to "Uložit" and "Zrušit"; the photo stays, swipes do
nothing. "Uložit" turns the original on the disk. "Zrušit", 15 s without a touch, a hidden page
or the camera over the frame drop the rotation; a full turn saves nothing. Only the photo on the
screen is saved: when the day view replaces it (its list arrived without the photo), the unsaved
rotation is dropped.

- The page sends `POST /rest/photoframe/rotate` with the sum of the presses and asks once a
  second for the state of the ticket it got. Meanwhile the page itself shows the photo turned:
  a disk that is spun down takes 20 to 30 s. After a success and after a failure alike the page
  takes over what the server has. Anything but a success turns the photo back and shows a red
  text for 10 s, by the state of the ticket:

  | Outcome | Text | Original |
  | --- | --- | --- |
  | `failed`, or `POST` refused | "Otočení se neuložilo, fotka na disku je beze změny" | as it was |
  | `not_shown` | "Fotka na disku je otočená, rámeček ji tak ukáže až později" | rotated |
  | unknown | "Nepodařilo se zjistit, jestli se otočení uložilo" | not known |

  The outcome is unknown when the answer to `POST` got lost or the ticket is gone (404, the
  application restarted). The page then asks `/day` once a second for up to 60 s: a changed
  orientation of the photo counts as a success. Do not save the same rotation again after
  "not_shown" or an unknown outcome before looking at the original.
- `photoFrame.py rotate-photo` changes only the EXIF orientation of the original (and the one of
  XMP where there is one); the way back is another rotation. A mirrored orientation stays
  mirrored. A photo that has the tag, most of them, differs in that one value. Where it is
  missing, a longer copy of IFD0 goes to the end of the EXIF block, so nothing else moves; a
  photo without EXIF gets a small block.
- The script writes the tag itself, without `exiftool`: that rewrites the whole block and refuses
  about one photo in eight of this library for damaged pointers in the old metadata, which the
  rotation has no need to touch.
- The script writes a copy beside the photo (`.rotate-<name>`). The copy takes the place of the
  photo only when it has the right orientation and the same image data. Name, times, mode,
  owner and group stay. A user other than root cannot give a file to another owner: the script
  then keeps the group alone, or logs `does not keep its owner`. A symbolic link stays a link,
  its target is rotated. **The photo is a new file then**: a hard link to it (`photos-backup`)
  keeps the photo as it was before.
- Then the resized photo is made again and its size and orientation go to `ready.jsonl` and to
  the active manifest, which keeps its id.
- A failure of that last step, or a stop of the script in it, leaves the original rotated: the
  script ends with exit code 5 (`not shown: …` in the log, ticket state `not_shown`). When the
  resized photo was not made, the old one is deleted, so its `ready.jsonl` line does not count
  any more and the next batch or daily set with the photo resizes it again. Exit code 1 always
  means that the original is as it was.
- In the queue of `PhotoFrameManager` a rotation has the rules of a block: never dropped or
  stopped, before a waiting nightly run or batch.

### Download to a phone

📲 shows a QR code with a link to the original of the photo on the screen, in the random
slideshow and in the day view. A phone on the home network scans it and gets the file.

- The page sends `POST /rest/photoframe/share` with the day key and the id. The server
  finds the path of the original in the `index` (`PhotoIndex`: the lines of the day, the id
  is the start of the SHA-1 of the path bytes, as in the script) and answers with the link
  `http://<pi-ip>/rest/photoframe/original/<dayKey>/<id>.jpg`.
- The address in the link is the one the request came to (`getLocalAddr()`), so it is
  numeric whatever name the page was opened with; a phone resolves neither `pi` nor,
  reliably, `pi.local`. Nothing is configured. A request that came over IPv6 (a desktop
  browser at `pi.local` gets the link-local address of the Pi) is answered with the IPv4
  address of the same network interface, as a phone cannot open a link-local IPv6 address.
  A page opened on the server itself (`localhost`) gets a link no phone can use.
- With the link the server starts reading the original through in the background. The photo
  disk, spun down by day, spins up (20 to 30 s) while the phone is taken out, and the file
  is in memory when the phone asks for it.
- The page draws the code itself (`lib/qrcode.js`) in a panel in the middle. While it is
  shown the photo stays: the photo timer stops, swipes and keys do nothing, the day view
  does not return to the random slideshow. It closes by "Zavřít", by a touch beside it,
  after `shareSeconds`, when the page is hidden, when the frame is left and when the camera
  covers it.
- A photo that is no longer in the index (blocked or moved since the night) gets no code,
  only the notice "Fotku nelze stáhnout".
- `GET /original/…` sends the file under its original name: as a download
  (`Content-Disposition: attachment`), but shown in the browser (`inline`) for an iPhone or
  iPad, where a shown photo can be saved to the gallery by a long press and a download
  would end in Files (not tried on an iPhone yet). A file that is gone, or a name that is not UTF-8, answers 404.
- The path of an original comes from the index only, never from the request: a photo
  outside the included folders, or a blocked one, cannot be read. The link has no time
  limit and needs no login, like the rest of the application: whoever is on the home
  network and knows the day key and the id gets the original.

## Screen control

`TabletScreenController` works on its own thread ("TabletScreenController"); PIR events and
page requests only queue work, so a slow tablet never blocks the application.

**Presence** is an edge of `pirJid`, `pirObyv` or `pirSch`, one of them still active (seen
by the minute tick), or `POST /rest/photoframe/touch` from the page. During a door view only
a touch counts from the page, see "Door view" below.

**Active mode:**

- Screen off, checked every minute: 10 minutes without presence, the tablet on the charger
  (`battery.plugged`), the screen on and FreeKiosk in front (`/api/screenshot` 200). Then
  "turned off by me" is stored in `StateMap` (`tablet.screenOffByMe`), so it survives a
  restart.
- Screen on: a presence outside 01:00 to 06:00 while "turned off by me" is set. The wake
  reads `/api/status`, turns the screen on, waits up to 5 s for `screen.on`, waits up to
  5 s for FreeKiosk in front (right after a screen on `/api/screenshot` answers 503 for
  about a second), and loads `tablet.page.url` only when another page is shown.
- The first presence after a start-up reads the status once: a screen found off on the
  charger is taken over and woken at once.
- A screen found off at the screen off (power button) is taken over, the next presence
  wakes it.
- Every call is repeated for up to 60 s while the tablet does not answer: a tablet asleep
  for hours ignores requests for most of a minute.
- A screen turned on by hand in the quiet hours (power button) is not woken, so nothing would
  clear "turned off by me" and it would stay on. A sign of life from the tablet's address in
  the quiet hours, while that is set, therefore reads `/api/status` once: with the screen on the
  flag is cleared and the 10 minutes apply again.

**Parked mode**, no call to the tablet at all, entered when:

- two attempts in a row fail (wake, screen off or the start-up status read);
- another app is in front at the screen off, or FreeKiosk is not in front 5 s after a wake;
- the tablet is off the charger.

Parking clears "turned off by me", so a tablet used by hand is never woken. The controller
**resumes** on a sign of life of the tablet page: `POST /rest/photoframe/touch` from the
tablet's address (the host of `tablet.api.url`). The page sends it on load (FreeKiosk
started again), when it becomes visible (power button) and on a touch, a touch at most once
in 30 s; the request names which of the three it is (`reason`). From another address the
request is presence only. The parked state is not stored; a restart starts active.

**Door view.** `DoorCameraController` tells the screen control when a door camera view
starts and ends ([door-camera.md](door-camera.md#screen)):

- At the start the screen is woken when it is "turned off by me", or its state is not known
  yet after a start-up: for a ring also in the quiet hours, for movement only outside them.
  A parked controller does nothing. The log says `Tablet screen on (door)`. The check runs on
  the controller's thread like every call to the tablet, so a view that starts during a screen
  off wakes the screen again after it.
- A door view is not presence and never moves the 10 minutes. While it runs, the minute tick
  turns nothing off, and a `load` or `visible` sign of life is not presence (the wake itself
  makes the page visible); a touch is. The same holds for 30 s after a wake for a door view,
  as that signal can arrive after a view that ended early. Every sign of life from the tablet
  still resumes a parked controller and still clears "turned off by me" for a screen turned on
  by hand in the quiet hours.
- At the end the screen that the view turned on goes off at once
  (`Tablet screen off after the door view`), unless a presence came since the wake started or
  a PIR of the tablet is still active. A screen that was on before the view is left on; the
  10 minutes apply.

Accepted gap: a tablet that drops off Wi-Fi with the screen off stays dark until somebody
presses the power button or restarts FreeKiosk.

## REST

`PhotoFrameHandler` at `/rest/photoframe`, not part of `/rest/all/status`:

| Request | Answer |
| --- | --- |
| `GET /set` | the current manifest as it is, `no-cache`; 404 while there is no set |
| `GET /photo/<dayKey>/<id>.jpg` | the photo, cacheable for good; 404 when not in the cache |
| `POST /day/prepare?key=<dayKey>&from=<id>&dir=both\|forward\|backward` | queues a batch, 204 |
| `GET /day?key=<dayKey>` | `{key, running, day: <day.json or null>, ready: [<ready.jsonl lines>]}`, starts nothing |
| `POST /block?key=<dayKey>&id=<id>` | queues the block of the photo, 204; the page never sends a path or a file name |
| `POST /rotate?key=<dayKey>&id=<id>&degrees=90\|180\|270` | queues the rotation clockwise, `{"ticket": <number>}` |
| `GET /rotate?ticket=<number>` | `{"state": "running\|done\|failed\|not_shown"}` (`failed`: the original is as it was; `not_shown`: it is rotated, the photo of the frame is not); 404 for a ticket from before a restart or older than the last 50 |
| `POST /share?key=<dayKey>&id=<id>` | `{"url": "http://<pi-ip>/rest/photoframe/original/<dayKey>/<id>.jpg"}` and starts reading the original ahead; 404 when the photo is not in the index |
| `GET /original/<dayKey>/<id>.jpg` | the original of the photo under its file name, `no-cache`; 404 when it is not in the index or the file is gone |
| `POST /touch?reason=load\|visible\|touch` | presence and sign of life for the screen control, 204; no reason = `touch`, another one 400 |

`dayKey` and `id` are checked against a fixed pattern before they reach a path or a process
argument. Other methods answer 405. The door camera has its own handler at
`/rest/doorcamera` and a web socket, see [door-camera.md](door-camera.md#rest-and-web-socket).

## Reading the log

The log is `/usr/local/bin/homeAutomation/out/app.log`. Photo frame, at INFO:

```
Photo frame: daily set at 04:00 in /mnt/flash/photo-frame, script …/script/photoFrame.py
Photo frame: starting nice -n 10 ionice -c3 python3 … prepare-day-set …
photoFrame.py: <every line the script prints>
photoFrame.py: flash drive: state of <n> days and the cache size read, <n> s
Photo frame: prepare-day-set done in 157 s
Photo frame: prepare-day 2026-03-24 stopped after 3 s
Photo frame: photo 0123456789ab of day 2026-03-24 blocked from <tablet-ip>
photoFrame.py: blocked 2026-03-24 10.15.00.jpg: added to …/cfg/photo-frame-folders.cfg, 1 taken out of the index, 1 out of the set
Photo frame: rotation of photo 0123456789ab of day 2026-03-24 by 90 degrees asked for from <tablet-ip>
photoFrame.py: rotated /mnt/…/2026-03-24 10.15.00.jpg by 90 degrees, orientation 1 -> 6
photoFrame.py: not shown: /mnt/…/2026-03-24 10.15.00.jpg is rotated, the frame does not show it yet: OSError: …
Photo frame: rotate-photo 2026-03-24 0123456789ab changed the original, but not the photo of the frame, after 12 s
Photo frame: download link of photo 0123456789ab of day 2026-03-24 made for <tablet-ip>
Photo frame: original of photo 0123456789ab of day 2026-03-24 (6.2 MB) sent to <phone-ip> in 2 s
```

`Photo frame: original of photo … not sent whole to …` is a WARN: the phone broke the
download off, or the file could not be read to its end.

`… failed with exit code N` is an ERROR (the previous set stays); `… gave up …, another
photoFrame.py holds the lock` a WARN, and so is `… changed the original, but not the photo of
the frame` of a rotation.

GeoNames data that cannot be parsed does not fail a run: the script logs
`photoFrame.py: GeoNames data in … is damaged and deleted, photos get no location: …`, goes on
without locations, and the next nightly run downloads the data again.

Screen control, at INFO:

```
Tablet screen control started, screen off after 10 min, quiet hours 01:00-06:00
Tablet screen off after 10 min without presence
Tablet screen on (presence | door)[, page loaded]
Tablet screen off after the door view
Tablet screen found off at the first presence after start-up, waking it
Tablet screen found off, it will be woken on presence
Tablet screen turned on by hand in the quiet hours, off again after 10 min without presence
Tablet screen control parked until the tablet page shows a sign of life: <reason>
Tablet screen control resumed: sign of life of the tablet page
```

`Tablet screen control off: tablet.api.url not set` means the option is empty;
`Tablet screen control off: <option>: Invalid URL …` (ERROR) a malformed tablet URL. A first
failed attempt is DEBUG only; the second one parks with the reason. The PIR edges show up as
`NodeListener … action:` DEBUG lines (`Schodiste` for `pirSch`), which helps to tell a
missing presence from a failed wake. The lines of the door camera view are in
[door-camera.md](door-camera.md#log).

## Tests

No test talks to the tablet or the photo disks:

```
python3 -m unittest discover -s app/src/test/python
./gradlew :extensions:test --tests "*PhotoFrameManagerTest*" --tests "*PhotoIndexTest*" --tests "*TabletScreenControllerTest*" --tests "*FreeKioskClientTest*"
./gradlew :app:test --tests "*PhotoFrameHandlerTest*" --tests "*PhotoFrameDownloadTest*"
```

`TabletScreenControllerTest` uses a fake `TabletApi` and a clock (the door view included);
`FreeKioskClientTest` a local HTTP server; `PhotoFrameManagerTest` a fake process;
`PhotoFrameDownloadTest` and `PhotoFrameRotationTest` a local server and temporary files. `PhotoIndexTest` and
`PhotoIdTest` of the Python tests hold the same paths and ids, so the two hash functions
cannot drift apart. The tests
of the door camera view are listed in [door-camera.md](door-camera.md#tests). The tablet scripts in
`../tablet/scripts/` (`screen_off.py`, `screen_on.py`, `show_page.py`) drive the real tablet
by hand.
