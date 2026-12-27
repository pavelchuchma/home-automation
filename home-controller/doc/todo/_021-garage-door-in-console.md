---
id: 021
title: Garage door in the plan of the console, with its position
type: enhancement
status: done
priority: medium
component: app
created: 2026-12-27
resolved: 2026-12-27
---

# Garage door in the plan of the console, with its position

Status 2026-12-27: implemented, reviewed by a second agent (the confirmed findings are in, see
"Review"), committed and deployed to the owner's house at 22:00. The contacts were
read from the node after the start. The arrow of a moving door was left out and the application
deployed again at 22:11. The owner confirmed the place of the icon and tested the deployed
application. Closed; nothing is open.

## Summary

The garage door could be driven from the web only by the button "Garáž" on `/nodes`, a bare
pulse with no state. Wanted: the door in the main view with its position, and its control.

The door opener of the entrance stays on the camera page (`/camera`, todo 018); it gets no icon
in the plan.

## Decisions (2026-12-27, with the owner)

1. An icon in the plan, driven by the louvers tools "up" and "down". No confirmation.
2. The icon acts only on a click into it. The other items take the nearest click with no limit
   of the distance, which for the door would open it by any click in that corner of the plan.
3. The position is shown continuously, estimated from the travel time taken from the log.
4. Timeout = the usual travel + 5 s; after it the position is unknown and shown as `?`, as with
   louvers.

## What was wrong in `GarageManager`

- The button on `/nodes` sent its pulse past the manager, so the state did not follow it.
- `OPENING` / `CLOSING` never ended when the door was stopped by the remote control.
- After every start of the application the state was `UNKNOWN` until the door moved, and a
  command then sent a blind pulse.
- A command set the state after its pulses, over the state a contact had set meanwhile (seen in
  the log: the open contact let go 13 ms before `close()` finished).
- `open()` in `STOPPED` with an unknown previous direction ended in `OPENING`.

## Implementation steps

1. ✅ `GarageManager`: position by time, the two timeouts, state set before the pulses under a
   lock of its own for commands, `pulse()`, `setContacts()`. Travel 13.8 s up and 21.9 s down
   from 13 openings and 7 closings in the log of 2026-12-24 to 2026-12-27.
2. ✅ `GarageContactSync`: the contacts read from the node after the start.
   Differs from the first proposal, which stored the state in the state map: a stored state is
   wrong when the door moved while the application was down.
3. ✅ `GarageHandler` (`/rest/garage`), in `/rest/all/status`; `PiConfigurator` wiring; the
   button on `/nodes` calls `pulse()`.
4. ✅ Console: `GarageItem`, the hit rule in `onPlanClick`, the louvers tools in
   `configuration-pi.js`. All three louvers tools hit the icon, only "up" and "down" act.
5. ✅ Tests: `GarageManagerTest` (24), `GarageContactSyncTest` (5), `GarageHandlerTest` (4);
   headless Chrome against a fake backend: the icon in six states, and nine clicks (into the
   icon, into its margin, next to it, on louvers, with a light tool).
6. ✅ Documentation: `doc/garage.md`, `CLAUDE.md`.
7. ✅ Owner, after a deploy: the icon follows a real opening and closing; stop and turn in the
   middle; a stop by the remote control ends in `?`; a double tap on the icon opens the door
   and does not stop it.
   2026-12-27, after the deploy: the application started with no new kind of ERROR line. The
   contacts were read 22 s after the start (node 20 answered in 15 ms, port value 61):
   `Garage contacts read: open=false, closed=true, state=CLOSED`, and `/rest/garage/status`
   gives `pos` 1, `CLOSED`. The door was not moved.
   2026-12-27, later: tested by the owner on the deployed application.
8. ✅ Owner: move the icon to the right place in the plan (`configuration-pi.js`, now 55, 70 on
   the upper floor).
   2026-12-27: the owner confirmed the place as it is, nothing moved.
9. ✅ 2026-12-27, asked by the owner after the first deploy: no arrow on a moving door, as
   louvers have none. The movement shows as the changing position.

## Review (2026-12-27, a second agent, read only)

No blocker. Findings and what was done:

1. ✅ An opposite command before the end contact let go (`CLOSED`, `open()`, `close()` within
   about 1 s) ended in `UNKNOWN` on a door that sat on its contact. Fixed together with 2.
2. ✅ A stop before the contact let go sent a pulse the state could not follow. Now every
   command is ignored while the door starts from an end position (decision of this session, not
   asked by the owner: it also makes a double tap open the door instead of stopping it at once).
3. ❌ The 3 pulses of a door stopped within about 4 % of an end: rare, and it depends on the
   drive. Recorded as a known limit in `doc/garage.md`.
4. ✅ A lost release of a contact left its flag set and could hold a moving door "at its end".
   A pressed contact now marks the other one as free.
5. ✅ The status was read under three locks; `getStatus()` gives one snapshot.
6. ✅ The wall clock: a time synchronization during a movement could cause a timeout. The
   manager now uses `System.nanoTime`.
7. ❌ A click outside the icon does nothing in the whole corner of the plan where the door is
   the nearest item of the louvers tools; before, such a click moved the nearest louvers. Kept,
   as agreed in decision 2; `doc/garage.md` now says it exactly. The other way (the click goes
   on to the next louvers) is one line in `onPlanClick`.
8. ✅ The third louvers tool drew the gray "sent" mark on the icon though it sent nothing.
9. ✅ `GarageHandlerTest` did not test "blind"; a silent node was asked twice per attempt (two
   ERROR lines of the packet layer), now once.

## Resolution

Done as planned in the steps above, with the changes from the review, in one commit with the
prefix `todo-021`. Deployed on 2026-12-27 and tested there by the owner. How it works: [garage.md](../garage.md).
