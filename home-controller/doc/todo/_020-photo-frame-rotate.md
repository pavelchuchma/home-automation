---
id: 020
title: Photo frame, rotate the original of the photo on the screen
type: enhancement
status: done
priority: low
component: app
created: 2026-12-26
resolved: 2026-12-27
---

# Photo frame: rotate the original of the photo on the screen

Status 2026-12-27 (closed): the checks on the devices are done by the owner on the deployed
application. The change is committed as `10df07c`. Closed, see [Resolution](#resolution).

Status 2026-12-26: agreed with the owner, implemented and deployed, the tablet page reloaded. Not
committed. Open: the checks on the tablet at the end; no real photo was rotated yet.

Status 2026-12-26 (night): the findings of the code review are fixed, see "Code review" below,
and deployed with `deploy-pi.sh` at 22:51 (three lights set again; the log of the start holds only
the known Robonect ERROR and one `No response` of a node at its start, a kind the older logs have
too). The tablet page is reloaded. Open: the checks on the tablet at the end.

## Summary

A photo that lies on its side on the wall tablet can be turned there, and the turn goes to the
original on the disk, not only to the frame. How it works: [photo-frame.md](../photo-frame.md),
"Rotation".

## Decisions (2026-12-26, owner)

1. **The original is changed**, by its EXIF orientation. The image data is not touched, so
   nothing is lost and the way back is another rotation.
   - Rejected: `jpegtran` (cuts or shifts the edge when a side is not a multiple of the JPEG
     block); a rotation known to the frame only (the photo stays on its side elsewhere).
   - Pillow cannot write EXIF without encoding the photo again, so `exiftool` does it.
     Replaced the same day by code of our own, see "Refused photos".
2. **The hard link to `photos-backup` may break**, the space does not matter. The backup keeps
   the photo as it was.
3. **"Uložit" is the consent to write EXIF** of that one photo. Otherwise the library keeps the
   rule that metadata is not edited.
4. **↺ and ↻ in the row, then "Uložit" / "Zrušit".** One write for any number of presses, and
   no original changes by an accidental touch.
5. **No previous / next buttons**: a swipe does it, the arrow keys on a desktop.
6. **Order of the buttons**: home, camera, day, QR code, block; ↺ ↻ at the right edge.

## Design notes

- The address of a resized photo is cached for good. It gets the EXIF orientation as a query
  (`?o=6`): the image depends on nothing but the original and its orientation, so the browser
  cache can never show an old one. A counter would start again after an eviction of the day.
- The page needs to know a failure, otherwise the photo would look turned while the original
  is not. So `POST /rotate` answers with a ticket and the page asks for its state.
- More rotations of one photo can wait at once; the page takes over the result of the last one.
- The ↺ ↻ icons are SVG: the font of the tablet need not have the characters.

## Refused photos (2026-12-26)

The owner rotated photos on the tablet and found them turned back later. The originals were not
rotated: `exiftool` refused them (`[minor] Suspicious ExifIFD offset for UserComment`,
`[minor] Bad format (932) for MakerNotes entry 0`), and the notice in the corner was gone after 3 s.
In a sample of 250 photos it refused 28.

- The script sets the tag itself and leaves the rest of the metadata alone. Tried on copies of
  602 photos on the Pi, both refused ones among them: all succeeded, `exiftool` reads the new
  orientation from each, and in the 403 that had the tag only its value differs.
- The failure is a red text in the middle for 10 s.

## Implementation steps

1. ✅ `rotate-photo` in `photoFrame.py`, with tests (all 8 orientations against the pixels).
2. ✅ `PhotoFrameManager.rotatePhoto()`, `/rotate` in `PhotoFrameHandler`, with tests.
3. ✅ The page. Tried in headless Chrome on the Mac against a stub server that calls the real
   script on made-up photos: cancel, save, failure, day view, two rotations at once, time out.
4. ✅ `doc/photo-frame.md`, `RaspberryPI/Install.md` §16, `CLAUDE.md`.
5. ✅ `exiftool` on the Pi, deploy, reload of the tablet page, checks below.
   2026-12-26: `exiftool` 12.57 installed; the script tests pass on the Pi on temporary files
   (Pillow 9.4), except one that needs the source tree. Deployed with `deploy-pi.sh`, no light
   was on; the log of the start holds only the known Robonect ERROR. Page reloaded with
   `show_page.py`.
   2026-12-26 (evening): the fix of "Refused photos" done, tested and
   deployed, the page reloaded, `exiftool` removed from the Pi. Open: the checks below.
   2026-12-27: the checks below are done by the owner.

## Code review (2026-12-26)

Review of the uncommitted change; the owner chose what to fix.

1. ✅ **The original rotated, but the rotation reported as failed.** A failure of the resize or of
   the set update after `write_orientation()` ended with exit code 1 and left the old record in
   the cache for good; a second "Uložit" then turned the original by 180°.
   Fixed: such a failure (a stop by SIGTERM as well) is `RotatedNotShown`, exit code 5, ticket
   state `not_shown` with a text of its own on the page. The old resized photo is deleted when
   the new one was not made, so the photo is resized again.
2. ✅ **"Not saved" shown for an outcome the page does not know.** A lost answer to `POST` and a
   404 for the ticket counted as a failure.
   Fixed: `_sendTurn()` tells `done` / `failed` / `not_shown` / `unknown`. For `unknown` the page
   waits up to 60 s for the orientation of the photo in `/day` to change, and shows a neutral
   text when it does not.
   Known gap: with an earlier rotation of the same photo still running, its change is taken for
   the outcome of the unknown one. The picture is right in the end, only the text can be missing.
3. ✅ **"Uložit" in the day view could save the rotation of a photo that left the screen**, when
   the list of the day arrived without the entry photo.
   Fixed: `_dayUpdated()` drops the unsaved rotation with the photo, and `_endTurn()` saves only
   the photo on the screen, as `_answerBlock()` does.
4. ✅ **A rotated original changed its owner and group** to the user of the service; a symbolic
   link became a file. Fixed in `write_orientation()`: `keep_owner()` and `os.path.realpath()`.
5. ✅ **Czech in comments**: the two comments that quoted the button labels are English. Czech
   texts of the UI stay; `CLAUDE.md` says so now.
6. ⬜ Not asked for, left as they are: the red text can pass unseen while the frame is hidden;
   `l` / `r` react with Cmd / Ctrl held as well.

Tests: 6 new ones in `RotatePhotoTest`, `rotationStateFollowsTheExitCode` in
`PhotoFrameManagerTest`. The page was checked in Node with a fake server (every outcome, the day
view case); that script is not in the repository.

## To check on the devices

Checked by the owner on 2026-12-27.

- ✅ Touch of the buttons and the look of the turned photo on the tablet.
- ✅ A rotation with the photo disk spun down.
- ✅ The rotated original on a computer.

## Resolution

Closed on 2026-12-27.

- ↺ ↻ at the right edge of the photo frame turn the photo; "Uložit" writes the turn to the
  EXIF orientation of the original (`photoFrame.py rotate-photo`, code of our own, no
  `exiftool`) and the resized photo is made again. `POST /rest/photoframe/rotate` answers
  with a ticket and the page asks for its state.
- Commit: `10df07c`.
- Tests: `RotatePhotoTest` in `test_photo_frame.py`, `PhotoFrameManagerTest`,
  `PhotoFrameRotationTest`.
- Tested by the owner on the deployed application, see "To check on the devices".
- Left as they are: item 6 of the code review and the known gap of its item 2.
- Documentation: `doc/photo-frame.md` ("Rotation").
