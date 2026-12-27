---
id: 019
title: Photo frame, QR code with a download link of the photo on the screen
type: enhancement
status: done
priority: low
component: app
created: 2026-12-25
resolved: 2026-12-27
---

# Photo frame: QR code with a download link of the photo on the screen

Status 2026-12-27 (closed): tested by the owner on the deployed application, with an Android
phone. An iPhone was not tried. Closed, see [Resolution](#resolution).

Status 2026-12-25 (afternoon): deployed to the Pi, the tablet page reloaded. On the Pi a
link was made and its original downloaded from the Mac, with the headers for Android and
for an iPhone. Open in step 5: the checks by eye on the tablet and with the phones, and
the time of a download with the disk spun down.

Status 2026-12-25 (later): agreed with the owner and implemented, steps 1 to 4 ✅. Not
committed, not deployed. Open: step 5, the deploy and the checks on the tablet and the
phones. The Java tests, the Python tests and a try of the page in a desktop browser against
a stub of the server pass; nothing ran against the Pi, the tablet or a phone yet.

Deviations from the proposal below, each marked at its place:

- decision 5: the whole file is read ahead, not its first bytes;
- decision 7: `attachment`, but `inline` for an iPhone or iPad, told by the `User-Agent`;
- a missing original answers a plain 404, without a text of its own;
- the key `q` opens the code in a desktop browser;
- decision 3: a request over IPv6 gets the IPv4 address of the same network interface.

Status 2026-12-25: design proposal, not agreed with the owner yet, nothing implemented. All
steps ⬜. The questions for the owner are at the end.

## Summary

Somebody sees a photo on the wall tablet and wants it in the phone. Wanted: the buttons
shown by a tap on a photo ([photo-frame.md](../photo-frame.md), "The page `/tablet`") get one
more button. It shows a QR code with a link to the photo on the home Pi. The phone scans the
code and downloads the photo.

The link must carry the numeric IP address of the Pi: a phone does not resolve `pi`, and
Android does not resolve `pi.local` reliably.

## What the code gives

- The page knows the photo on the screen by its day key and id (`_currentPhoto()` in
  `photoFrame.js`), in the random slideshow and in the day view. It never sees a path.
- `GET /rest/photoframe/photo/<dayKey>/<id>.jpg` already serves the resized photo
  (1920 × 1200, about 0.25 MB) from the flash drive, without waking a disk.
- The original is found through the `index` file on the flash drive
  (`dayKey <tab> time <tab> path`, sorted). The id is the first 12 hex digits of the SHA-1 of
  the path bytes (`photo_id()` in `photoFrame.py`). `block-photo` does this lookup in the
  script.
- Jetty listens on port 80 itself, there is no proxy in front of it. So
  `request.getLocalAddr()` is the numeric address of the interface the request came to.
- The tablet opens `http://<pi-ip>/tablet` (`tablet.page.url`), so `window.location` of the
  page is numeric there, but not in a desktop browser opened as `http://pi/tablet`.
- The page has no build step; a third-party library is a file in `content/lib/`
  (`svg.min.js` is there already). The application has no QR or image library.
- The question of 🚫 already is a panel in the middle that stops the slideshow and the
  gestures, closes by itself, and closes when the page is hidden or the camera covers the
  frame. The QR panel needs the same.

## Proposed decisions

2026-12-25 (owner): agreed. The original; Android phones and iPhones; open to everybody on
the home network is fine.

1. **The link downloads the original, not the resized photo.** The resized one is a degraded
   copy made for the tablet screen; a photo worth taking to the phone is worth its full
   size (5 to 10 MB). Cost: the disk spins up (20 to 30 s, softened by point 5), as it does
   for the day view. The rule "originals are never sent to the tablet" stays: the original
   goes to the phone.
   - Cheaper variant, if the resized photo is enough: the QR code points at the existing
     `/photo/` address, no new endpoint, no disk wake. Only points 3, 4 and 6 remain.
2. **A new request serves the original by day key and id**, never by a path:
   `GET /rest/photoframe/original/<dayKey>/<id>.jpg`. The path comes from the `index` only,
   so nothing outside the included folders can be read, and a blocked photo (taken out of
   the index) cannot be downloaded. The lookup is in Java: the script would cost a process
   start (about 1 s) and waits for its lock, up to minutes behind a nightly run.
3. **The server builds the link**, from `request.getLocalAddr()` and the local port (left
   out when 80): `POST /rest/photoframe/share?key=<dayKey>&id=<id>` answers
   `{"url": "http://<pi-ip>/rest/photoframe/original/<dayKey>/<id>.jpg"}`. No option to set,
   the address is always numeric, and it is the address of the network the tablet is on,
   which is the one the phones are on. A page opened over the VPN gets the VPN address,
   which is right for that client.
   - 2026-12-25, found on the Pi: `curl` at `pi.local` reaches the Pi over IPv6, and the
     link then carried its link-local IPv6 address with a scope, in two pairs of brackets
     (Jetty gives the address in brackets already). No phone opens such a link. Now
     `linkHost()` answers with the IPv4 address of the network interface that has the IPv6
     address. The tablet opens the page at the IPv4 address, so it was not affected.
   - Rejected: `window.location` in the page (numeric only on the tablet); an option with
     the address (one more thing to set and to forget when the address changes); listing
     the network interfaces (Ethernet, Wi-Fi and the VPN give three candidates).
4. **The QR code is drawn by the page**, with a small library in `content/lib/`. Candidate:
   `qrcode-generator` by Kazuhiko Arase (MIT, one file, no dependencies, draws SVG; about
   50 KB, size from memory, not checked). The link has about 75 characters, which is a code
   of 37 × 37 modules at error correction M; at 8 px per module with the quiet zone that is
   360 px, readable from more than a metre.
   - Rejected: ZXing on the server (a new dependency of 0.5 MB for something the page does
     itself); Python (process start, lock, an `apt install`); an encoder of our own (about
     300 lines of Reed–Solomon to keep).
5. **`/share` wakes the disk**: it starts a read of the first bytes of the file on a
   background thread and answers at once. The disk spins up while the phone is taken out and
   the code scanned, so the download itself starts without the 20 to 30 s of waiting.
   - 2026-12-25: the whole file is read, not its first bytes. The start of a file can
     still be in memory from the night, and then a short read would not wake the disk.
     After a read of the whole file the download needs no disk at all.
6. **No token, no time limit of the link.** The application has no authentication at all;
   whoever is on the home network can already switch the lights and read the resized
   photos. A token would add state on the server and protect nothing more. The link also
   stays valid, so it can be opened again later. If the originals should not be open to
   everybody on the home Wi-Fi, a token that `/share` makes and that ends after 10 minutes is
   the variant.
7. **The phone downloads the file under its original name**
   (`Content-Disposition: attachment`, the name in the `filename*` form for non-ASCII
   names). Depends on question 2: on an iPhone an attachment goes to Files, not to Photos;
   there `inline` is better (the photo opens, a long press saves it to Photos).
   - 2026-12-25 (owner: Android and iPhone): `attachment` by default, `inline` when the
     `User-Agent` names an iPhone, iPad or iPod. An iPad that reports itself as a Mac
     gets a download.

## Behaviour

- Button 📲 ("Stáhnout do telefonu") in the row of the frame, after 📅 / 🔀. Random
  slideshow and day view alike.
- A press sends `/share` and shows a panel in the middle: the QR code on a white square, the
  text "Naskenujte telefonem na domácí Wi-Fi" and the button "Zavřít".
- While the panel is open the photo stays: the photo timer stops, swipes do nothing, and
  the day view does not return to the random slideshow (its 60 s start again when the panel
  closes).
- The panel closes by "Zavřít", by a tap outside it, after `shareSeconds` (60) without a
  touch, when the page is hidden, when the frame is left and when the camera covers it.
- `/share` answers 404 when the photo is no longer in the index (blocked or moved since the
  night): the page shows the notice "Fotku nelze stáhnout" and no panel.
- The phone opens the link in its browser. A file that is gone, or a path that Java cannot
  open (a name in Latin-2, not UTF-8), answers 404 with a short text.
  2026-12-25: a plain 404 of the server, no text of its own; a Czech text for the phone
  would be the only one in the Java sources.
- 2026-12-25, added: `q` opens the code in a desktop browser, Enter or Esc closes it.

## Server

- `PhotoIndex` in `extensions/.../external/photoframe/`: `find(dayKey, id)` reads the
  `index` as bytes, line by line, takes the lines of the day (they are together, the file is
  sorted) and compares the first 12 hex digits of the SHA-1 of the path bytes with the id.
  Bytes, not text, so the id matches the script for every name. About 6 MB for 63 000
  photos, read in a stream; nothing is kept in the heap.
- `PhotoFrameHandler`:
  - `POST /share?key=&id=`: both checked against the existing patterns, lookup, the read
    that wakes the disk, the JSON with the link. 400 on a bad parameter, 404 when not in
    the index.
  - `GET /original/<dayKey>/<id>.jpg`: lookup, then the file as a stream with
    `Content-Type: image/jpeg` (the index holds only `.jpg` and `.jpeg`), `Content-Length`
    and `Content-Disposition`. 8 KB of buffer, so the 128 MB heap does not care about the
    size of the photo.
- Log, at INFO: `Photo frame: download link of photo <id> of day <dayKey> made for <address>`
  and `Photo frame: original of photo <id> of day <dayKey> (6.2 MB) sent to <address> in 4 s`.
- The disks stay spun down by day as before; a download wakes one on demand, like a day
  view, and it spins down again by itself.

## Page

- `tablet.html`: the button, the panel `div.share` beside `div.confirm`, the script of the
  library.
- `photoFrame.js`: `share()` and `_closeShare()`; the state "a panel is open" shared with
  the question of 🚫, so `_restartPhotoTimer()`, `_onPointerDown()` and `_onKey()` have one
  check; the day return timer held while the panel is open.
- `photoFrame.css`: the panel, the white square with the quiet zone.
- `configuration-pi.js`: `shareSeconds: 60` in `getPhotoFrameConfig()`.

## Implementation steps

1. ✅ `PhotoIndex` with tests: a day in the middle of the file, a photo not in the day, a
   path with bytes that are not UTF-8. One fixed path with its id in both the Java and the
   Python test, so the two hash functions cannot drift apart.
   2026-12-25: done, `PhotoIndexTest` (5 tests) and `PhotoIdTest` in `test_photo_frame.py`,
   three paths with their ids on both sides.
2. ✅ `/share` and `/original` in `PhotoFrameHandler` with tests (`PhotoFrameHandlerTest`;
   the link with the local address over a real local server, as `DoorCameraHandlerTest`
   does).
   2026-12-25: done; the tests are in a class of their own, `PhotoFrameDownloadTest`
   (8 tests, a local Jetty and a temporary index).
3. ✅ The library in `content/lib/`, the button, the panel, the styles, `shareSeconds`.
   2026-12-25: done. `lib/qrcode.js` is `qrcode-generator` 1.4.4 from the npm registry,
   unchanged (57 KB, no network or DOM access). Tried in Chrome on the Mac against a stub of
   `/rest/photoframe`: the code decodes to the link (`BarcodeDetector`), the photo stays
   while it is shown, it closes by the button, Esc and a touch beside it, and a photo
   without an original shows the notice. Not tried on the tablet.
4. ✅ `doc/photo-frame.md`: the button, the two requests in the REST table, the log lines,
   the tests.
   2026-12-25: done, section "Download to a phone"; `CLAUDE.md` names it.
5. ✅ Deploy and the checks below.
   2026-12-25: deployed with `deploy-pi.sh`, twice (the second time with the IPv6 fix); no
   light was on. The log of the start holds only ERROR lines of kinds that earlier starts
   have too (a node without an answer to the build time request, Robonect). On the Pi:
   `lib/qrcode.js` and the new `/tablet` are served; `/share` answers in 0.03 to 0.07 s with
   the IPv4 address, over IPv4 and over IPv6; the original of a photo of today's set came
   whole (0.3 MB, a JPEG) with `attachment` for an Android `User-Agent` and `inline` for an
   iPhone one; an unknown id answers 404. The tablet page was reloaded over FreeKiosk
   (`show_page.py`). Still open: the list below, all of it needs the tablet or a phone.
   2026-12-27: tested by the owner, without an iPhone; the issue is closed.

No test touches the tablet or the photo disks.

## To check on the devices

2026-12-27: the owner reported the feature as tested, without a result for each point. The
list stays as it was written; the iPhone was not tried and no download time was noted.

- The 📲 glyph on the tablet (Android 11 WebView).
- The code scanned from the usual distance, also with a bright photo behind the panel.
- A plain `http://` link to a private address in the phone browser: Chrome with
  "Always use secure connections" may show a warning first.
- Where the file ends in the phone (gallery, Downloads, Files) with `attachment`.
  2026-12-25 (owner, Android): the scan and the download work, the file ends in the
  `Download` folder. A browser on Android saves every download there; the page cannot
  choose another folder. The gallery shows that folder as an album. iPhone not tried yet.
- Time from the press to the end of the download with the disk spun down.

## Resolution

Closed on 2026-12-27.

- 📲 on the photo frame shows a QR code with a link to the original of the photo;
  `POST /rest/photoframe/share` makes the link and `GET /rest/photoframe/original/…` sends
  the file, found by `PhotoIndex`.
- Commit: `f4d83c1`.
- Tests: `PhotoIndexTest`, `PhotoFrameDownloadTest`, `PhotoIdTest` in `test_photo_frame.py`.
- Tested by the owner on the deployed application; on Android the file ends in `Download`.
- Not verified: an iPhone (only the `inline` header for its `User-Agent` was checked), and
  the time of a download with the disk spun down (not recorded).
- Documentation: `doc/photo-frame.md` ("Download to a phone").

## Questions for the owner

2026-12-25: all answered, see "Proposed decisions".

1. The original, or is the resized photo (1920 × 1200) enough? Proposed: the original.
2. Which phones will scan the code, Android only or iPhones too? It decides `attachment`
   or `inline` (decision 7).
3. Is it fine that everybody on the home Wi-Fi can download the originals of the photos the
   frame shows, as with the resized ones today? Proposed: yes (decision 6).
