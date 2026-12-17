---
id: 016
title: Tuning mode cannot close the slats of louvers that are down by the estimate
type: bug
status: done
priority: low
component: controller
created: 2026-12-17
resolved: 2026-12-17
---

# Tuning mode cannot close the slats of louvers that are down by the estimate

**Status 2026-12-17:** done: `tuneDown()` (commit "todo-016: Let the tuning mode move louvers down
past the estimated bottom") deployed at home (`chuma`) at 22:46, to `pi-petr` at 22:48 and to `pioa`
(`ondra`) at 22:49. The owner reported at home that holding the bottom button in the tuning mode
seems to close the slats.

## Summary

Deployment `chuma`. After a few short moves of a closed louver up and back down to the bottom, the
louver stops a little higher each time. In the end the web shows it down and closed, while the slats
are a little open. The owner has seen this on all louvers for years, also after the fix of todo-011.
Nothing on the switch or on the web could close the slats, short of going up and down again.

## Observed behavior

2026-12-17 22:19:14–22:19:45, `Obývák 1` (`lvOb1`, way down 54 000 ms, slats 1 600 ms), wall switch
`schodyDoleR1Sw` in the tuning mode: eight times the upper button held (`Up`, `Stop` on release),
then the bottom button (`Blind`). Relay times from the log:

| Up (ms) | Down (ms) |
| --- | --- |
| 859 | 862 |
| 1516 | 1516 |
| 657 | 657 |
| 1116 | 1117 |
| 1627 | 1628 |
| 1076 | 1077 |
| 1138 | 1139 |
| 48 | 50 |

A `Blind` from the web at 22:24:45 found `currentPos: 54000`, `currentOff: 1600` and did nothing.

## Root cause

- The controller drives the relays exactly: each way down ran as long as the way up before it, or
  1–2 ms longer.
- The louvers do not: the same relay time moves them a little further up than down (motor start,
  slack of the tapes, load; not measured). The estimate counts the relay time only, so the
  difference adds up with each cycle until the next full way up, where `UP_POSITION_RESERVE` lets
  the top limit switch reset it.
- The way down has no reserve and must not get one: with snow, `snowConstant` stops the louvers
  3 s above the sill so that they do not freeze to it, and the bottom limit switch would undo that.
  The owner accepts the drift, since many short moves in a row are rare.
- What is wrong is that the drift cannot be undone by hand: in the tuning mode the bottom button
  called `blind()`, which does nothing when the estimate is down and closed.

## Proposed fix

✅ In the tuning mode the bottom button calls the new `LouversController.tuneDown()`:

- louvers that are not down and closed by the estimate: as `blind()`;
- louvers that are: the down relay runs while the button is held, at most for the time of the slats
  (`maxOffsetMs`), and the estimate stays at the bottom;
- `LouversGroupController`: when all members are down, each member's `tuneDown()` at once,
  otherwise the group's `blind()` with the common bottom edge.

It runs on the user's command only, short and watched, so it does not undo `snowConstant`. A short
press, a long press and the automation do not change. Described in `doc/louvers.md` ("Wall switch",
"Drift at the bottom").

Tests: `LouversControllerImplTest.testTuneDown*`, `LouversGroupControllerTest.testTuneDown*`,
`LouversActionGroupTest.tuningModeMovesDownWhileButtonIsDown`.

## Resolution

Done as proposed above, in one commit with the tests and `doc/louvers.md`. Tried by the owner at home on
2026-12-17, with a good result. The drift itself stays, by decision of the owner (see "Root
cause").
