# Louvers

A louver is driven by two relays (up, down) and has no position sensor. `LouversControllerImpl`
keeps an estimate of the position from the time the relays were on; the whole way down is the
`downPositionMs` given to `addLouversController` in the configurator. A new command to a louver
always replaces the one in progress.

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
