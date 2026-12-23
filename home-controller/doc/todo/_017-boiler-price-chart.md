---
id: 017
title: Electricity price chart in the boiler dialog
type: enhancement
status: done
priority: low
component: app
created: 2026-12-22
resolved: 2026-12-22
---

# Electricity price chart in the boiler dialog

**Status 2026-12-22:** done: committed on the branch `sunCalculator` and deployed to the
owner's house. Both dialogs were seen on the real page (see "Verification"). Closed by the owner.

## Summary

The Settings tab of the inverter dialog has a chart of the electricity price with the tariff ranges. The
boiler dialog showed only the 24-hour timeline of the heating and high tariff ranges, so the operating
times were set without seeing the prices. The boiler dialog gets the same chart.

## Resolution

Frontend only; no change of the server, the REST handlers or the options. Commit
`todo-017: Show the electricity price chart in the boiler dialog`.

- `items/priceChart.js` (new) holds the chart both dialogs share: the grid, the price steps, the "prices
  not published yet" area, the lanes under the plot, the time axis, the "now" line and the tip of the slot
  under the pointer. A dialog gives the span of the axis and the lanes, and draws its own marks through the
  hooks `under` (below the price line) and `over` (above everything).
- `inverterItem.js` uses it and keeps only what belongs to the force charge: the charge slots, the
  projected SoC and the deadline line. The chart looks as before; the projected SoC and its axis labels are
  now drawn in another order, which is seen only where the SoC line starts at the "now" line.
- `boilerItem.js`: `boilerSettings()` replaces the timeline with the chart. The axis goes from today's
  midnight to the end of the last day with prices, not from the current hour as in the inverter dialog:
  the heating ranges are a daily setting, and a range that has passed today would not be seen otherwise.
  The server always sends today's prices whole (with tomorrow, or with yesterday before tomorrow is
  published). Over more than a day the ticks are 6 hours apart. The heating ranges of the form are filled
  under the price line.
- On a page without the electricity price widget the boiler dialog keeps the timeline.
- `SettingsSheet`: `live.needsData: false` draws the block above the settings also while the widget has no
  data. The boiler sends none for about 15 s while Refresh reads the state again, and the chart does not
  need it.
- `floorPlan.html` loads `items/priceChart.js`.

The chart of the floor heating dialog is left as it is: another page, its own source of the prices and an
axis that follows the target time.

## Verification

There are no JavaScript tests in the repository.

- Inverter: the old `inverterItem.js` and the new one were run in Node over the same ten states (no
  prices, no force charge, export allowed with the timer off, plan saved / unsaved / with the SoC hidden,
  tomorrow not published, plan offered with the switch off, invalid ranges, negative prices with a range
  over midnight). The SVG elements are the same set in all of them and the tips are the same at every
  pointer position.
- Boiler: the real dialog in a browser over simulated prices: both days, tomorrow not published, no
  prices for today, no boiler data, no price widget (the timeline), and an edit of the ranges.
- The real page after the deploy, with tomorrow's prices published: the boiler dialog shows the chart
  over both days with the heating range 2:00-7:00 filled on each of them, the ticks 6 hours apart, and
  the tip with the time, the price and "Heating"; the inverter dialog shows its chart from the current
  hour as before. Nothing was saved in either dialog.

## Next steps

- ✅ Commit (`todo-017: ...`).
  - 2026-12-22: committed on the branch `sunCalculator`.
- ✅ Deploy to the owner's house.
  - 2026-12-22: deployed with `deploy-pi.sh`; the application started, with no new kind of `ERROR` in the
    log.
- ✅ See the boiler and the inverter dialog on the real page.
  - 2026-12-22: see "Verification".
- ✅ The owner's check of both dialogs; then close the issue.
  - 2026-12-22: closed by the owner.
