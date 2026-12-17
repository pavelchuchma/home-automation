# Louvers

A louver is driven by two relays (up, down) and has no position sensor. `LouversControllerImpl`
keeps an estimate of the position from the time the relays were on; the whole way down is the
`downPositionMs` given to `addLouversController` in the configurator. A new command to a louver
always replaces the one in progress.

## Wall switch

`configureLouvers` binds one side of a wall switch to louvers through a `LouversActionGroup`.
A command is given when the button is released, by how long it was down:

| Button | Down for | Command |
| --- | --- | --- |
| upper | up to 5 s | up; stop if the louvers move up |
| bottom | up to 0.5 s | down and closed (`blind`); stop if the louvers move down |
| bottom | 0.5 s to 5 s | down with open slats (`outshine(0)`) |
| any | over 5 s | none |

Buttons held together act as one press. All action groups of one louvers controller share a
`LouversPressGuard`: the first released button gives the command, and a button that was already
down at that moment gives none. Without it, two sides of a switch mapped to the same louvers
started the movement and stopped it at once.

The upper and bottom button of one side pressed together switch the tuning mode on for 5 s:
the louvers then move only while a button is down. The bottom button there calls `tuneDown()`: as
`blind()`, but louvers that are down and closed by the estimate move down anyway, at most for the
time the slats take to close, and the estimate stays at the bottom. It closes the slats that the
estimate holds for closed, see "Drift at the bottom".

## Drift at the bottom

The same relay time moves the louvers a little further up than down. The estimate counts the relay
time only, so after a few short moves up and back down (on 2026-12-17, eight of them on
`Obývák 1`, relay times equal to the millisecond) the louvers stop above the bottom with the slats a
little open while the estimate says down and closed; `blind()` then does nothing.

- The way up runs 8 % longer than the estimate (`UP_POSITION_RESERVE`), so the top limit switch of
  the motor resets the estimate at each full way up.
- The way down has no such reserve on purpose: with snow the configurator shortens the way down
  (`snowConstant` in `PiConfigurator`) so that the louvers stop above the sill and do not freeze to
  it, and the bottom limit switch would undo that.
- To close the slats, switch the tuning mode on and hold the bottom button (`tuneDown()`), or go up
  and down again.

## Louver groups with a common bottom edge

`LouversGroupController` drives several louvers as one. It is meant for windows under a sloped
roof: the louvers have different heights but the same bottom level.

- **Up** starts all members at once.
- **Down** (`blind`, `outshine`) keeps a common bottom edge. Each member starts after
  `the longest remaining time down in the group − its own remaining time down`, so it joins when
  the edge of the highest one gets to its level, and all members arrive together.
- The remaining time down is `downPositionMs − position`; an unknown position counts as fully up.
  Members at the same level therefore start together, from any position.
- Delays under 100 ms are dropped, so members already moving together are not stopped and
  started again.
- A waiting member is stopped and reports `stopped`. Any later command to it (stop, up, a command
  from the web) cancels the delayed start.
- The group reports `movingDown` while at least one member moves down, so a second press of the
  button stops the whole group even while some members still wait.

Example, the group `lvObyvakHore` in `PiPeConfigurator`, from the fully up position:

| Louver | Way down | Starts after |
| --- | --- | --- |
| `lvObyvak7` | 59 s | 0 s |
| `lvObyvak6` | 48 s | 11 s |
| `lvObyvak5` | 37 s | 22 s |
| `lvObyvak4` | 25 s | 34 s |

The bottom edges line up only as well as the `downPositionMs` values are measured.

A group is created by `addLouversGroup(id, name, members...)`. It is listed on the `/louvers`
page and in `/rest/louvers` at the place where it is created, and can be bound to a wall switch
by `configureLouvers` like a single louver. The members stay available on their own, without any
delay. A group is not on the floor plan, because it has no `LouversItem` in the configuration
script.
