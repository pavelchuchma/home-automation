# Garage door

The drive of the garage door has one input: each pulse is a step (move, stop, move the other
way), the same as a button of its remote control. Home-controller sends the pulses by the relay
`ovladacGaraz` and knows the two end positions from magnetic contacts on the node `GarazVzadu`:
`mgntGH` (top, door open) and `mgntGD` (bottom, door closed). Between the contacts there is no
sensor. `GarageManager` (`extensions/.../external/garage/`) keeps the state and an estimate of
the position.

## State and commands

States: `OPEN`, `CLOSED`, `OPENING`, `CLOSING`, `STOPPED` (stopped between the ends by a
command), `UNKNOWN`.

`open()` and `close()` send as many pulses as the drive needs from the current state:

| State | `open()` | `close()` |
| --- | --- | --- |
| `OPEN` | nothing | 1 pulse |
| `CLOSED` | 1 pulse | nothing |
| `OPENING` | 1 pulse: stop | 2 pulses: stop, close |
| `CLOSING` | 2 pulses: stop, open | 1 pulse: stop |
| `STOPPED` after opening | 3 pulses: close, stop, open | 1 pulse |
| `STOPPED` after closing | 1 pulse | 3 pulses: open, stop, close |
| `UNKNOWN` | 1 pulse, the state stays unknown | 1 pulse, the state stays unknown |

So a command repeated during its movement stops the door, as with louvers. A pulse is 250 ms on
and 300 ms off. Commands are sent one at a time; the contacts are processed meanwhile.

While the door starts from an end position (the command was sent, the end contact still holds;
about 1 s, at most 3 s), every command and `pulse()` is ignored and sends nothing. A pulse sent
then would be a step of the drive that nobody can see: a double tap would stop the door at
once, and the state of the drive would no longer be known.

`pulse()` is one step, as the remote control does it. The button "Garáž" on `/nodes` (servlet
action `openGarage`) calls it, so the state follows that button too.

The wall switches in the vestibule and in the garage call `open()` and `close()`.

## Contacts

- A pressed contact sets `OPEN` or `CLOSED`, whatever the state was, and marks the other
  contact as free, also when its release got lost.
- A contact that lets go starts the movement: `CLOSING` from the top, `OPENING` from the bottom.
  That is also how a movement started by the remote control is seen.
- After a command at an end position the state is `OPENING` / `CLOSING` at once, but the position
  stays at the end until the contact lets go. When it does not within 3 s
  (`START_TIMEOUT_MS`; measured 0.6 s closing, 1.1 s opening), the door did not start and the
  state goes back to the end position, with the WARN `Garage door did not start`.
- A node reports only the changes of its pins. `GarageContactSync` therefore reads both contacts
  from the node 20 s after the start of the application (`MSG_ReadRam` of the port, up to 10
  attempts 20 s apart) and sets `OPEN` or `CLOSED` from them. A door between the ends stays
  `UNKNOWN` until it reaches a contact.

## Position estimate and timeout

The position is 0 for open, 1 for closed and -1 for unknown, as with louvers. A moving door has
the position of its start moved by the time of the movement. The travel between the contacts,
from the log of 2026-12-24 to 2026-12-27:

| Direction | Measured | Constant |
| --- | --- | --- |
| opening (13 times) | 13.55 to 14.10 s | `OPENING_MS` 13.8 s |
| closing (7 times) | 21.82 to 21.92 s | `CLOSING_MS` 21.9 s |

A moving door is never shown at an end; only the contact tells that.

A movement that takes 5 s longer than the rest of its way (`TIMEOUT_RESERVE_MS`) has failed:
the state becomes `UNKNOWN` and the position -1, with the WARN
`Garage door ... did not reach the end in time, its position is unknown`. That happens when the
door is stopped or turned by the remote control or by an obstacle, which home-controller cannot
see. The next contact tells the position again. The timeouts are checked when the state is read
or a command comes, so the WARN appears then. The times come from a clock that a time
synchronization cannot move (`System.nanoTime`).

Known limits:

- A door stopped by a command within about 4 % of an end and then sent on in the same direction
  (3 pulses) may end elsewhere than the state says: its first pulse runs the door into the end,
  where the drive stops by itself. The timeout then makes the position unknown.
- An unknown door gets one blind pulse per command, whatever the command is.

## REST

`GarageHandler`, also part of `/rest/all/status`:

| Request | Meaning |
| --- | --- |
| `GET /rest/garage/status` | `{"garage": [{"id": "garage", "name", "pos", "act", "state"}]}`; `act` is `movingUp`, `movingDown` or `stopped` |
| `GET /rest/garage/action?id=garage&action=up` | `open()` |
| `GET /rest/garage/action?id=garage&action=blind` | `close()` |

The actions have the names of the louvers actions, as the console sends them by the louvers
tools.

## Console

`GarageItem` (`items/garageItem.js`, placed in `configuration-pi.js`) draws the door in the plan
of the upper floor: the gray door hangs from the top down to the position, `?` stands for an
unknown position. A movement has no mark of its own, as with louvers: the position changes.
The frame is orange whenever the door is not closed.

The louvers tools drive it: "up" opens, "down" closes, with no confirmation. Unlike the other
items, which take the click nearest to them, the door acts only on a click into its icon
(15 plan units around it included, `isHit`). A click outside the icon does nothing wherever the
door is the nearest item of the louvers tools, which is the corner of the plan around it; such
a click does not go on to the next louvers. The third louvers tool hits the icon too and does
nothing, so that its click does not move the louvers nearby.

## Log

```
DEBUG GarageManager  open: 1 pulse(s), state=OPENING
DEBUG GarageManager  open: 0 pulse(s), state=OPENING          (ignored, the door is starting)
DEBUG GarageManager  closed contact released, state=OPENING
DEBUG GarageManager  open contact pressed, state=OPEN
INFO  GarageManager  Garage contacts read: open=false, closed=true, state=CLOSED
WARN  GarageManager  Garage door OPENING did not reach the end in time, its position is unknown
WARN  GarageManager  Garage door did not start OPENING
WARN  GarageContactSync  Garage contacts not read in 10 attempts, the door stays unknown until it moves
```

A node that does not answer the read of the contacts also gives the ERROR `No response for ...`
of the packet layer, once per attempt.

## Tests

`GarageManagerTest` and `GarageContactSyncTest` (`extensions`) use a fake clock and fake
contacts. `GarageHandlerTest` (`app`) runs the real pulses on an actor without a pin. None of
them talks to a node.
