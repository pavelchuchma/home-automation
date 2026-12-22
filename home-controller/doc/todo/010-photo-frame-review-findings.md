---
id: 010
title: Resolve the code review findings of the photo frame work
type: task
status: open
priority: medium
component: app
created: 2026-12-02
---

# Resolve the code review findings of the photo frame work

**Status 2026-12-02:** findings 1 to 6 are fixed, none is deployed. Findings 7 to 13 are open; the
owner goes through them later.

**Status 2026-12-22:** findings 9 and 10 are fixed (owner's request, after the GeoNames download
failed on that day). Findings 7, 8 and 11 to 13 are open. Findings 1 to 6 run on the Pi since
2026-12-06. Findings 9 and 10 are deployed since 2026-12-22 16:41 (`68a7ff2`); not seen at work on
the Pi yet, as no photo there has failed or waits for its place.

| Finding | Commit |
| --- | --- |
| 1 | `4a25d7b` |
| 2 | `8634477` |
| 3 | `242679d` |
| 4, 6 | `dbfc1f2` |
| 5 | `cf0b60d` |
| 9, 10 | "todo-010: Try a failed photo again and look a missing location up later" |

## Summary

Code review of the photo frame and the tablet screen control (`008-photo-frame.md`, commits
`0bcd0e0..2985949` on the branch `sunCalculator`), done on 2026-12-02 by reading the code, twice
independently. The implementation follows the plan and its recorded deviations. The unit tests
pass (43 Python, 64 Java).

Finding 1 is confirmed by a test, finding 2 by a run of `URI.create` and `HttpRequest.newBuilder`,
finding 3 by a run of `json.dump`. The others come from reading the code only; check each one
against the code before fixing it. Line numbers are those of commit `7ed16fc`.

Markers: ✅ done · ⏳ in progress · ⬜ open · ❌ decided otherwise.

## Findings

### 1. ✅ A screen turned on by hand in the quiet hours stays on until the morning

`TabletScreenController.handlePresence` (line 163) returns in the quiet hours and leaves "turned off
by me" set, also for a sign of life of the tablet page. `tick` (line 207) never turns the screen off
while that flag is set. A screen turned off by the controller and then turned on by the power button
between 01:00 and 06:00 therefore stays on until the first presence after 06:00.

2026-12-02, fixed: a sign of life from the tablet's address in the quiet hours, while the flag is
set, reads `/api/status` once (`releaseScreenTurnedOnByHand`). Screen on → the flag is cleared and
the normal 10 minutes apply; screen still off → nothing changes; off the charger → parked. Three
tests in `TabletScreenControllerTest` (28 now). Not tried on the tablet.

### 2. ✅ A malformed `tablet.api.url` stops the start-up or floods the log

`PiConfigurator.createTabletScreenController` (line 969) called `URI.create(apiUrl).getHost()`
unguarded. A value without a scheme (`<tablet-ip>:8080`, the form of the other `*.ip` options) throws
inside `configure()`, and `Main` exits with code 3: no inverter, boiler or light control. A value like
`tablet:8080` parses with host null; every PIR edge and tick then logs an ERROR with a stack trace,
and the controller never parks, because the exception is not a `TabletApiException`.

2026-12-02, fixed:

- `FreeKioskClient.parseUrl` accepts only an http(s) URL with a host; the constructor uses it.
- Start-up: a malformed `tablet.api.url` or `tablet.page.url` logs
  `Tablet screen control off: <option>: Invalid URL '…', expected http://host:port` at ERROR, and the
  application starts without the screen control.
- Saving: `UrlOptionValidator`, an `Options.OptionChangeListener` registered in `PiConfigurator`,
  rejects such a value of the two options. That is the validation the boiler and inverter options
  already use: `/rest/options/save` answers 400 with the message; the `/options` page answers 500 with
  the stack trace, as for every rejected option there.
- Tests: `testParseUrl` and `testUrlOptionValidator` in `FreeKioskClientTest` (14 now).

### 3. ✅ A folder name that is not valid UTF-8 fails the nightly set and the day view

`photoFrame.py` reads such names with `surrogateescape` for the index and the ids, but writes the
folder name into the manifest (line 702) and into `day.json` (line 753) as strict UTF-8, and prints
the path in `log()` (line 562). `UnicodeEncodeError` is not an `OSError`, so `main()` does not catch
it. The nightly run fails at the manifest, after the whole resize, on every night that draws such a
folder; `prepare-day` of a day in it always fails.

Whether the photo tree has such names is not checked; the first full run passed, but its manifest
holds only the folders drawn that night. Fix: turn the name into text with `errors='replace'` before
it is written or logged.

2026-12-02, fixed (owner: the tree has no such name today, but the hole is not to stay). Unicode
names were never the problem, any valid UTF-8 name passes as it is; the fault is only a name whose
bytes are not UTF-8 at all, e.g. Latin-2 from an old Windows disk.

- `display_text` / `folder_name`: such bytes become U+FFFD in the folder name of the manifest and of
  `day.json` ("Dovolen� 2004"). The index, the day keys and the photo ids still use the raw path, so
  nothing in the cache changes.
- `configure_output`: the script prints with `backslashreplace`, so every log line with such a path
  passes (`cannot resize /p/Dovolen\udce1/x.jpg`), not only the one of line 562.
- The folder config file is read with `surrogateescape`, so it can name such a folder too.
- Not done: guessing the encoding (cp1250) to show the real name. Renaming the folder is simpler.
- Tests: 6 more, 49 in `test_photo_frame.py`. The one with a real folder of that name is skipped on
  the Mac (APFS refuses the name); it passes in a Linux container with Python 3.11 and Pillow 9.4.0,
  and fails there against the script before the fix with the `UnicodeEncodeError` above. Not run on
  the Pi.

### 4. ✅ A photo missing on the disk blocks the day view in one direction

A photo moved or deleted after the 04:00 index gets no line in `ready.jsonl`: a missing file is not
marked as failed, on purpose (`is_lasting_failure`). In `photoFrame.js`, `_dayNeighbour` (line 424)
steps over failed photos only, and `_requestBatch` (line 329) asks once per direction and photo.
Every swipe towards that photo ends in "Fotku se nepodařilo načíst", and the photos behind it are
reached only the other way round the ring, until the next nightly index.

The same once-only rule keeps a batch whose POST failed, or whose script run died, from being asked
for again (the known limitation of two devices in `008-photo-frame.md`). Fix: after a batch that
ended without settling its start photo, let the viewer step over that photo, or ask again a few
times.

2026-12-02, fixed in the page only (`photoFrame.js`); the script, `ready.jsonl` and the Java side are
unchanged:

- The page remembers the photo the running batch starts at. When the batch has ended and that photo
  is neither ready nor failed, the page adds it to `day.skipped`. A skipped photo is stepped over
  like a failed one, in the moves and in the refill. The set lives until the day view is left, so
  the next visit tries the photo again (a disk that was only away for a moment).
- A photo missing in the middle of a batch costs one more batch: the page asks from it, the script
  does not find it again, and only then it is skipped.
- It also covers a batch whose POST failed or whose script run died, and the two-device limitation:
  the device whose batch was stopped steps over one photo instead of staying at the edge.
- Known cost: with the whole photo disk away, one swipe walks through the day, one batch per photo,
  with "Načítám…" until a photo is found, the day view is left or the return time passes. Before,
  it failed at once.
- Not done, the alternative in the script: a `missing` line in `ready.jsonl`. More exact, but a
  format change, and no help for stopped or dead batches.
- Checked without a browser: the day view code of the page run in Node against the real
  `photoFrame.py` (fake DOM, `fetch` answered like `PhotoFrameHandler`), 30 photos `p0` to `p29`, entered at `p5`,
  `p9` deleted after the index. Before the fix: `p6 p7 p8 p8 p8 p8` and "Fotku se nepodařilo načíst"; after:
  `p6 p7 p8 p10 p11 p12`, `skipped: p9`. The harness is not in the repo. Not tried in a browser or on
  the tablet.

### 5. ✅ The screen control can park after a single failure

`TabletScreenController.takeOverScreenFoundOff` (line 185) does not reset `failures` after a
successful status read with the screen on, unlike `wake` and `screenOff`. A failed first read after
start-up followed by a successful one leaves `failures = 1`; one failed screen off hours later then
parks. Fix: `failures = 0` after every successful status read.

2026-12-02, fixed: `failures = 0` in the screen-on branch of `takeOverScreenFoundOff`. The
screen-off branch goes on into `wake`, which resets the count itself. One more test (29 in
`TabletScreenControllerTest`); it fails without the fix.

### 6. ✅ The day view gets stuck behind five or more broken photos in a row

`_dayRefill` (`photoFrame.js` line 490) asks for a batch only when the first photo that is neither
ready nor failed is within `dayRefillDistance` (5). `_dayMove` aims at the first photo that is not
failed, which can be further away. Then no batch is asked for and the swipe ends in "Fotku se
nepodařilo načíst". Fix: with a move pending, ask for the batch of the target photo whatever the
distance.

2026-12-02, fixed with finding 4: a move to a photo that is not ready asks for a `forward` or
`backward` batch from that photo itself when no batch runs, instead of calling `_dayRefill`. Checked
in the same harness with `p11` to `p15` of 30 broken: before `… p9 p10 p10 p10`, after
`… p9 p10 p16 p17`.

### 7. ⬜ The tablet host name is resolved only at start-up

`TabletScreenController.addresses` (line 322) resolves the host of `tablet.api.url` once in the
constructor. With a host name there, a DNS that is not up at boot or a new DHCP address of the tablet
means that a sign of life never matches, and a parked controller stays parked until a restart. With
an IP address in the option nothing happens. Same kind of fault as the Modbus host name (`798dd05`).
Fix: resolve when a sign of life arrives.

### 8. ⬜ A stopped batch can be logged as an error

`Process.destroy()` closes the process streams. When the reader in `PhotoFrameManager.execute`
(lines 228 to 249) is not blocked in a read at that moment, `readLine` throws "Stream closed": the
batch is logged as `failed` at ERROR with a stack trace instead of `stopped`, and `waitFor` is
skipped. A race, not reproduced. Fix: treat an `IOException` of a stopped job as the stop.

### 9. ✅ The cache never forgets a failed photo or a missing location

The whole library is about 7 GB resized (29 487 photos of about 245 KB) against the limit of 20 GB,
so no day is ever deleted. Two things stay for good (`photoFrame.py`, lines 486 and 561 to 575):

- a `failed` line written for a passing fault: a file read while it is being copied ("image file is
  truncated" has no errno), a `MemoryError` under the address-space limit;
- `location: null` stored on a night when the GeoNames download failed. The data is deleted before
  the download, so the photos resized that night never get a place.

Possible fix: store the GPS position in the record and look the place up again when it is null and
the data is there; try a failed photo again after some days.

2026-12-22, fixed in `photoFrame.py`:

- A `failed` line carries its time (`at`) and counts for 7 days (`FAILED_RETRY_DAYS`); after that,
  and for the old lines without a time, the photo is tried again. A later line of a photo replaces
  an earlier one, so a successful try clears the failed mark; `photoFrame.js` does the same with
  the lines of the day view.
- A photo with a position resized while there is no GeoNames data gets `gps: [lat, lon]` in its
  record. `Cache.ensure` looks the place up once the data is there and appends a record with the
  `location` and without `gps`; `prepare-day` now calls it for the photos already done too. Only
  such a pending record is looked up again, so a photo far from any place costs nothing.
- Different from the proposal: the position is stored only while the lookup is pending, not in
  every record. Records written before this change on a night without data have no position and
  stay without a place; the cache was made anew on 2026-12-22 with the data present, so there is
  none on the Pi.
- 6 new Python tests (69 in all); the page change checked in Node with a stub DOM (6 checks).

### 10. ✅ A damaged `cities500.txt` fails the whole nightly run

`geo.lookup()` in `Cache.ensure` (`photoFrame.py` line 572) runs outside the `try`. A `ValueError`
from `GeoNames._load` (a damaged line, bytes that are not UTF-8, e.g. after the USB drive dropped
out) ends the run with a traceback, every night until the data is 60 days old. Fix: catch it, log
once and go on without locations.

2026-12-22, fixed: `GeoNames._load` reads into a table of its own and takes it over only when the
whole file parsed. A `ValueError` logs once, deletes the GeoNames files and leaves the run without
locations; the next nightly run downloads them again, and the photos resized meanwhile get their
place then (finding 9). An `OSError` (the drive dropped out) logs and deletes nothing. More than
the proposal: the damaged data is deleted, otherwise it would stay for up to 60 days.

### 11. ⬜ The slideshow waits for the manifest request

`PhotoFrame._loadSet` (`photoFrame.js` line 95) starts the photo timer only after the answer, and
`fetch` has no timeout. A request that hangs after the frame is shown, or after the screen comes on,
stops the slideshow. Fix: with a set already loaded, start the timer before the request.

Two calls of `_loadSet` that overlap (`show()` and a `visibilitychange` at the same moment) also
leave a second timer that `_stopTimers` cannot cancel; it ends by itself at its next run. Harmless.

### 12. ⬜ The sign of life does not use `getBaseUrl()`

`tablet.js` line 13 posts to the absolute path `/rest/photoframe/touch`; every other request of the
page goes through `getBaseUrl()`. It matters only for development against another backend.

### 13. ⬜ `doc/photo-frame.md` lists the nightly steps in the wrong order

"Nightly run" names the GeoNames download as step 1. The script walks the folders and writes the
index first (`prepare_day_set`, lines 677 to 687).

## Still to check on the tablet

From step 7 of `008-photo-frame.md`, not part of this review: parking with another app in front,
the `battery.plugged` value off the charger, the quiet hours after 01:00. The fix of finding 1
belongs to the last one.
