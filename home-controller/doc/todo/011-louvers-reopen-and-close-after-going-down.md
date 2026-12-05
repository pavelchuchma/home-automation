---
id: 011
title: Bathroom louvers sometimes open and close again after going down
type: bug
status: open
priority: low
component: controller
created: 2026-12-05
---

# Bathroom louvers sometimes open and close again after going down

**Status 2026-12-05:** open, waiting for data. The cause is not known. The owner's hypothesis (both
sides of the switch pressed together) is ruled out as the cause of this symptom. The user promised
to report the exact time when it happens again; then the log decides (see "Next steps").
The louvers DEBUG log and the press guard run on `pi-petr` since 2026-12-05 14:56 (commits `c24d179`,
`a3ba1bf`); the DEBUG lines were seen in the log right after the start. An incident before that
time has to be read from the button and relay lines only.

## Summary

Deployment `petr` (`PiPeConfigurator`). The louvers `lvKoupelnaDole` are driven from the wall switch
`koupelnaDoleSw` (node 54, connector 1); both sides of the switch are mapped to the same louvers.
A user reports that the louvers sometimes "behave strangely" after a command to go down.

## Observed behavior

As reported by the user, no log and no timestamp so far:

- sometimes, after a command to go down, the louvers go down, then open a little, then close again;
- it has happened now and then for months, so it is not caused by the louver groups added on
  2026-12-05 (commit `acb7a28`). The logic of `LouversControllerImpl` and `LouversActionGroup` had
  not changed since 2023 before that commit.

## Expected behavior

One command, one movement: a short press ends down and closed, a press over 0.5 s ends down with
open slats (see "Wall switch" in `doc/louvers.md`).

## Root cause

Not known. What is known:

### Ruled out: both sides of the switch pressed together

Hypothesis of the owner: the user presses the left and the right side together, the command runs
twice, one after the other, and the second run lifts the louvers a little and lowers them again.

How the application handled it (before the fix below):

- Each `configureLouvers` call creates its own `LouversActionGroup`, so the two sides did not know
  about each other. The tuning mode needs the upper and the bottom button of the same side.
- A press does nothing. The command is given on release, by the time the button was down
  (`Node.packetReceivedImpl` measures it between the two packets): up to 0.5 s `blind()`, or `stop()`
  if the louvers move down; over 0.5 s `outshine(0)`; over 5 s nothing. There is no 2 s limit.
- The two releases run on two threads of the `NodeListener` executor against one controller.
- A command to `LouversControllerImpl` replaces the one in progress, it is never queued behind it:
  `setPosition` sets a new `actionData` and wakes the waiting thread, which ends by
  `ExternalModificationException` without touching the relays.
- A second `outshine(0)` after the first one finished does nothing: the louvers are down
  (`isDown()`) and the offset is already 0.

Measured by a temporary test with mock actors (way down 1000 ms, slats 100 ms, both releases
started at the same instant, 12 rounds per row; the test was not kept):

| Left / right down for | Result |
| --- | --- |
| 600 / 600 ms | 12× down and open, once, without a break |
| 100 / 100 ms | 9× down and closed; 3× the relay goes on and off at once, the louvers stay |
| 600 / 100 ms | 6× down and open; 3× down and closed; 3× the louvers stay |

The reported sequence did not appear once.

### What would produce the symptom

The sequence "down 27 s, up 1.6 s, down 1.6 s" is an `outshine(0)` followed by a `blind()`. The
`blind()` has to come at the end of the way down, about 27 s after the first command (way down
27 000 ms, slats 1 600 ms). One press of two buttons cannot give that; another short event on a
bottom button has to come at that time. Candidates, none verified:

- a second press by the user (the louvers ended open after a press over 0.5 s, which the user did
  not expect, and the user closed them);
- a false input event on node 54 at the moment the relays switch at the end of the way. This is a
  guess only, nothing supports it yet.

### Found on the way

- ✅ 2026-12-05, fixed: two buttons released together could start the movement and stop it at once
  (`DownReleased` and `UpReleased` read `getActivity()` and then called `blind()` / `up()` or
  `stop()`). All action groups of one controller now share a `LouversPressGuard`; a button that was
  already down when the last command was given gives no command. Test `LouversActionGroupTest`.
  This is a different symptom from the reported one and does not explain it.
- ⬜ From reading the code, not verified: `LouversControllerImpl.getPosition()`, `getOffset()`,
  `isUp()` and `isDown()` are not synchronized and end in `Position.recalculate()`, which changes
  `positionMs` and `activityStartTime`. A web request that reads the state during a movement can
  count a part of the movement twice. It cannot produce the reported symptom, because the time of a
  movement is fixed when it starts.
- ⬜ From reading the code, not verified: a command to go down that comes in the last 1.6 s of the
  way down skips the rest of the way, because `isDown()` is already true there.

## Next steps

When the user reports the time of an incident (the log is kept for up to 90 days, `doc/log-analysis.md`
describes where it is and how the lines pair), read the minute before and the two minutes after:

1. The button events of node 54: the INFO line `input '<pin>' LOW|HIGH (<n>ms)` and the DEBUG line
   of the same thread, `Executing ActionBinding: koupelnaDoleSw:1.btn<n>(node54.<pin>)`, followed by
   `-> action: {null} of action type DownReleased` (or `UpReleased`, `DownPressed`, `UpPressed`).
   The number on a HIGH line is the time the button was down; it tells the command.
2. The relay lines `<pin> set to: 0|1` of relays 7 (up) and 8 (down) of the board `rele2`. They give
   the real sequence of movements and their lengths.

The louvers commands themselves are not in the log: `LouversControllerImpl` and `LouversActionGroup`
log at DEBUG and the root level is INFO, and `LouversHandler` (commands from the web) logs nothing.
A command from a switch has to be worked out from steps 1 and 2; a command from the web leaves only
the relay lines.

Checked on the deployed application on 2026-12-05: the `logback.xml` in the deployed `app-0.1.0.jar`
has the same loggers as the repository, the JVM gets no `-Dlogback...` option, and the current log
and the five rotated ones before it hold no line of either class, while they do hold the
`NodeListener` DEBUG lines and the relay lines.

What the result means:

| In the log before the extra movement | Conclusion |
| --- | --- |
| a button event of some 100 ms or more | a second press; then the question is why the user pressed |
| a button event of a few ms, within a few ms of a relay line | false input event; look at the wiring and at filtering short pulses |
| no button event | a command from the web (ask the user) or the controller itself; rebuild the exact sequence in a unit test |
| a sequence of movements other than down, up, down | the description was not exact; start from the log |

### Louvers DEBUG log

- 2026-12-05: `logback.xml` now logs `LouversActionGroup`, `LouversControllerImpl` and
  `LouversGroupController` at DEBUG. The file is packed in the application jar and shared by all
  deployments, so it is on everywhere, from the next deployment on. It adds about a dozen lines
  per command.
- 2026-12-05 14:56: deployed to `pi-petr`. Not deployed to the other targets.
- A command shows as `'KoupelnaDole': Blind, delay 0 ms` (`Outshine 0.0`, `Up`, `Stop`), followed by
  the position estimates (`Before move: desiredPos ..., currentPos ..., diff ...`), the relay times
  (`switching on actor ... for <n> ms`) and, when a later command replaced it, `Modified by another
  thread, exiting` and `External modification, exiting`.
- Source of a command: one from a wall switch has `DownReleased.perform(mute:false)` (or
  `UpReleased`) on the same thread right before it; one from the web has not.

## Proposed fix

None until the cause is known.

- ❌ Log every louvers command at INFO with its source, in `LouversActionGroup` (louvers, command,
  button down time) and in `LouversHandler`.
  - 2026-12-05, on the owner's suggestion: no code change for this; the DEBUG log of the louvers
    classes is enabled instead (see "Louvers DEBUG log"). It shows more (position estimates, replaced
    commands) and covers the commands from the web as well.
