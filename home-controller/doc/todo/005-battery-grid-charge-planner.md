---
id: 005
title: Force charge the battery from the grid up to the high tariff reserve in the cheapest slots
type: enhancement
status: in-progress
priority: medium
component: inverter
created: 2026-11-08
---

# Force charge the battery from the grid up to the high tariff reserve in the cheapest slots

**Status (2026-12-10, later):** the plan counts with a charge rate of 4000 W now (`chargeRateW`), the
command still asks for 4800 W; see the open point "Mode 8 at 4.8 kW".

**Status (2026-12-10):** the second night ran as designed too, see "Second night (2026-12-09/10)": it
survived a deploy (restart) while switched on, charged the seven cheapest slots plus a part of an eighth
and stopped at 100 % at 5:09. The SoC jump from 77 % to 95 % within 15 minutes repeated, so it is how the
battery reports the SoC there, not a one-off.

**Status (2026-12-09):** the first night ran as designed, see "First night (2026-12-08/09)": switched on
at 23:26 with SoC 11 % and the inverter in `Idle`, nine slots charged, stopped at 100 % at 5:55 and switched
off at the 7:00 deadline, no refusal. Step 8 is half done: the log is checked; the battery power, the
run mode between the blocks (from the metrics) and the dialog in a browser are still to be looked at by the
owner.

**Status (2026-12-08):** steps 1–7 implemented in commit 7fd30e8 and deployed to `pi` the same evening;
build and the unit tests without hardware pass. After the deploy the status reports the feature as
available (VPP, `VPPExitIdleEn` = 1) and plans 8 slots (8.9 kWh, ≈ 68 Kč) from SoC 11 % to 8:15, the start
of the high tariff configured there (`8:15-23:00`). The switch was not turned on. Open: step 8, the manual
verification on the real inverter (first night) and the dialog in a browser. The current
behavior is documented in `doc/inverter.md`, "Force charge". Where the implementation differs from the
design below:

- The logic is in a new class `ForceCharge` (state, decision, start / stop), not inside `InverterManager`;
  the manager owns it and runs it every minute after the force discharge (`manageBattery`).
- A slot being charged counts with the energy it still delivers in the decision for the next slot, so a
  running block is not lengthened by one slot.
- An awake inverter (e.g. `Normal` in the high tariff right before the first slot) gets the first command
  at the slot start, not at the wake lead.
- New: the negative price turn-off does not turn the inverter off while a slot charges (negative prices
  are candidates).
- The inverter REST action runs synchronously now (204, or 400 with the reason), for `pgridBias` too.
- The status has also `nothingToCharge` (less than `TOP_UP_TOLERANCE` missing); the dialog shows the
  "nothing to charge" text from it.
- The dialog parts the mockup patched in are generic `SettingsSheet` features now: field type `custom`,
  a group hint given by a function, `toggleEnabledIf`, `timeline: false`. The prices for the chart come
  from the electricity price widget of the floor plan (`EPriceItem.instance`).

The mockup (`005-mockup/`) is kept as it was; the real dialog replaces it. The first design (target SoC
and time, `HOLD` and `DISCHARGE` slots, stored settings) is kept below under "Superseded design".

## Summary

A one-shot "Force charge" switch in the inverter dialog. When switched on, the manager charges the
battery from the grid up to `minimal SoC + reserve` in the cheapest 15-minute slots outside the high
tariff, from now to the start of the next high tariff. At that start the switch turns itself off, so
every charge is switched on explicitly. It is meant for the night: switched on in the evening, when the
prices of today and tomorrow are known.

The battery is driven through the VPP interface only (mode 8); there is no write to the inverter's
EEPROM and no fallback through the stored settings.

## Decisions

Agreed with the owner on 2026-12-08:

- The target is `minimal SoC + reserve` (`inverter.manager.minimal.soc` +
  `inverter.manager.high.tariff.battery.reserve`), the min SoC the high tariff scheduler already keeps
  outside the high tariff. No target SoC and no target time fields. At home it is 20 + 80, so the
  target is 100 %.
- The window runs from now to the start of the next high tariff, and only as far as the prices are
  published. Without a price for the current slot the switch cannot be turned on.
- Switched on inside the high tariff (e.g. at 18:30), it charges after that high tariff ends and before
  the next one starts.
- VPP or nothing: without VPP firmware, or with `VPPExitIdleEn` disabled, the group is not shown.
- After the charge the inverter sleeps at the min SoC until the high tariff starts, and wakes about
  5 minutes after the scheduler lowers the min SoC, so the first minutes of the high tariff run from
  the grid. This is how it works today and stays so.
- Charge power is the battery maximum, 4.8 kW. The main breakers (3 × 25 A) leave enough for the house
  load on top; the import limit is not considered.
- The server sends the plan in the status also while the switch is off; the dialog has no planner of its
  own (see "REST and UI").

## Measured inverter behavior

Solax X3-Hybrid G4, 10 kWh battery, battery charge current limited to 20 A. Measured on 2026-11-08 (local
time) with a one-off test against the real inverter and with the `home-inverter` series in InfluxDB.

| Situation | Observed |
| --- | --- |
| SelfUse, SoC below `SelfUse_Discharge_MinSoC` | inverter goes `Idle` within ~1 min, battery 0 W, the house runs from the grid (grid import = house load). It does **not** recharge itself from the grid. SoC stays flat for 7–12 h (nights of 2–5 Nov). |
| Raising min SoC above SoC (42 % → 60 %) | `Idle` within ~1 min |
| Lowering min SoC below SoC while `Idle` (60 % → 40 % at SoC 43 %) | wakes: `Checking` within a minute, then `Normal` (~5 min) |
| Writing ManualMode=ForceCharge, then SolarChargerUseMode=Manual while `Idle` | `Checking` after ~25 s, `Normal` after 324 s, charging after **330 s**. One write was enough, no retry needed. |
| ForceCharge at SoC 42 % | **4845–4880 W** into the battery, grid import 5540–5590 W at ~485 W house load, i.e. ~96 % AC→battery |
| Back to SelfUse (min SoC still above SoC) | charging stops immediately, `Idle` again ~28 s later |
| Manual / Stop | stays `Normal`, battery −71 W (inverter self-consumption), house from the grid |

Side notes:

- Right after entering `Idle` at low SoC the SoC once dropped 15 % → 11 % in 1.5 h at 0 W battery power.
  It is most likely the BMS re-estimating SoC at the bottom of the LFP curve, not a real energy loss, and is
  not expected at a charged battery. The re-planning tolerance below covers it if it happens.
- The quiet house load is about 400 W.
- Registers written by this feature and whether the inverter stores them in EEPROM (spec "Write" section,
  `doc/inverter/solax_modbus_spec_3.34.md`): `SolarChargerUseMode` 0x001F ★, `ManualMode` 0x0020 (not
  stored), `SelfUse_Discharge_MinSoC` 0x0061 ★. The spec says ★ registers are written to EEPROM on change.
- The 324 s from the write to `Normal` is the grid checking time (`CheckingTime`, 0x0002, X3 0–1000 s) plus
  ~25 s before `Checking`. It was measured once. The client does not read 0x0002 today, so `WAKE_LEAD` is a
  constant with a margin rather than a value read from the inverter.
- The nights of 2–5 Nov ran with `inverter.manager.turnoff.on.negative.price=true`, so `doPowerManagement()`
  wrote `setInverterOn(true)` every 15 minutes while the inverter was `Idle` (see Ownership below). The
  inverter stayed `Idle` for 7–12 h, so these writes do not wake it.

### Findings of the VPP experiment (006)

Added 2026-11-13. `006-inverter-control-via-vpp.md` moves the temporary battery modes onto the VPP
interface, and this planner is to be reworked on top of it. Its experiment (night of 2026-11-11, ARM
1.54 / DSP 1.56, details in `doc/inverter/solax_vpp_protocol.md`, "Verified on the home inverter") found
two things that this design does not cover yet:

- **`VPPExitIdleEn` is disabled.** Holding 0x00B4 reads 0; it is written at 0x00F4 ★ (stored in EEPROM).
  Whether a VPP command sent while the inverter is `Idle` wakes it, with the flag enabled or not, is not
  measured. Until it is, the wake lead above (ManualMode=ForceCharge + SolarChargerUseMode=Manual, or a
  lowered min SoC) is the only measured way out of `Idle`.
  - 2026-12-02: measured with the flag enabled (written once, stays 1): a mode 8 charge command
    re-issued every minute wakes the inverter and it charges 329 s after the first command, the same
    lead as the stored path but without its two 0x001F writes per block. See 006, experiment row 9.
- **VPP modes 5–7 take three registers,** as in SolaX's tables: mode number at 0xA0, `ExecDuration` at
  0xA1, `NextMotion` at 0xA2. SolaX's own examples write the duration to 0xA3 and the next motion to 0xA4,
  which are the mode 4 offsets, and are wrong: mode 7 with 60 s at 0xA1 ended after about 75 s. Mode 7
  (Self-Consume Charge Only) held the battery at 0 W with the house running from the grid while the
  inverter stayed awake, which is the behavior `HOLD` needs; it was measured at night only.

## Design

### Why one slot state is enough

Outside the high tariff the high tariff scheduler (`applyMinBatterySoc`, 0x0061) keeps the min SoC at
`minimal + reserve`, which is the target. Below it the inverter goes `Idle` within a minute: the
battery stays at 0 W and the house runs from the grid (measured, see above). So:

- the battery is not drained between the charge slots, without a `HOLD` state;
- above the target it supplies the house down to the target in SelfUse, as it does today, without a
  `DISCHARGE` state;
- the plan has one state, charge; there is no wear cost, house load, minimum discharge block or surplus
  rule to plan.

### Window and charge slots

- **Deadline:** the earlier of the next start of a high tariff range after now and the end of the
  published prices (contiguous from the current slot). A range continued over midnight is not a start.
  Fixed when the switch is turned on and stored; the switch turns off then. Without high tariff ranges
  there is no deadline and the switch cannot be turned on.
- **Candidates:** whole 15-minute slots that end by the deadline, do not overlap a high tariff range
  (`22:01` excludes the 22:00 slot, `6:55` the 6:45 slot) and start at least `WAKE_LEAD` (6 min) after
  now. Slots with a negative price are candidates like any other.
- **Choice:** N = ⌈(target − SoC) × capacity / (P × ¼ h)⌉ with P = 4.8 kW, i.e. about 12 % per slot;
  the N cheapest candidates charge, ties go to the later slot. With fewer candidates than N all of them
  charge and the dialog shows the SoC reached.

### `ForceChargePlanner` (extensions, pure functions)

Same style as `FloorHeaterPlanner`, unit tested. Input: prices, now, deadline, SoC, target SoC, the high
tariff ranges, capacity, charge power. Output: the chosen slots, the kWh and the estimated cost. The
deadline itself comes from `IntervalScheduler.nextIntervalStart(now)` (new) and the end of the prices.

### Execution in `InverterManager`

A one-minute task, next to `manageForceDischarge()`:

- **Slot decision:** `WAKE_LEAD` before every slot boundary (at :09, :24, :39 and :54), the plan is
  made again from the real SoC with the candidates from the next slot on, and decides whether the next
  slot charges. The decision holds for the whole slot. A new block (the battery not charging now) starts
  only when at least 3 % is missing (`TOP_UP_TOLERANCE`): a 1 % drift of the SoC is not worth a wake-up.
- **Charging:** from the decision until the slot ends, `VppBatteryControl.hold(FORCE_CHARGE, …)`
  re-issues mode 8 every minute with battery −4800 W and `DURATION_S`. Below the target the inverter is
  always `Idle` outside the high tariff, so a block always starts with a wake-up: with `VPPExitIdleEn`
  enabled the inverter charges 329 s after the first command (006, experiment row 9), hence the 6 min
  lead.
- **Stop:** as soon as SoC ≥ target, or at the end of a block, the owner is released (mode 0). The
  inverter returns to SelfUse and sleeps at the min SoC.
- **End:** at the deadline the switch is cleared and a running mode 8 is released.
- **Restart:** the state is the stored deadline only; the next minute's run continues. A slot already in
  progress is not a candidate any more (the wake lead), so the re-plan moves its energy to another slot.

### Ownership

- `VppBatteryControl` gets the owner `FORCE_CHARGE`. It is the only owner allowed to send a command to
  an `Idle` (and `Waiting` / `Checking`) inverter, and only when `VPPExitIdleEn` (read 0x00B4) is 1.
  The application does not write that flag (0x00F4 is ★, stored in EEPROM); at home it was written once
  and stays 1.
- PV limit: `PV_UNLIMITED_W` where export is allowed; 0 elsewhere, which `VppBatteryControl` already
  allows (mode 8 with PV off and the battery charging, `testNoExportAllowsChargingWithPvOff`).
- While the switch is on, force discharge is not wanted. The export priority timer is skipped while an
  owner holds the battery, as for every owner.
- Later owners from 006: the high tariff reserve on mode 7 (`RESERVE`, step 8) ranks below
  `FORCE_CHARGE`; the negative price case (step 4) defines the order of owners for both.

### State

`InverterManager` gets `StateMap` and `Clock` constructor parameters, like `FloorHeaterManager`, wired in
`PiConfigurator` and `PiPeConfigurator`. The one-shot state is one key in `cfg/app-state.properties`:

```
inverter.forceCharge.until=2026-12-09T07:00
```

The switch is on while the key is set and in the future. The high tariff ranges changed while it is on
change the candidates (no slot overlaps the new ranges), not the stored deadline.

### Failure modes

- App down during a charge: mode 8 ends within `DURATION_S` (180 s), the inverter returns to SelfUse and
  sleeps at the min SoC. Safe.
- App down without a charge running: nothing runs, the battery sleeps at the min SoC. Safe; the charge
  does not happen.
- A command not taken while the inverter wakes: it is repeated the next minute.

### REST and UI

- `InverterHandler`: the status gets `forceCharge`: `until` (0 while off), the target SoC, whether it
  can be turned on and why not, and the plan (charge slots as ranges, kWh, estimated cost). The action
  takes `forceCharge=on|off`. Turning on answers 400 with the reason when there is no deadline, no price
  for now, or no VPP. The deadline is computed by the server when the action comes, not by the form.
- **The plan is in the status also while the switch is off** (decided by the owner on 2026-12-08): it is
  what would charge now with the saved settings. The dialog has no planner of its own; flipping the
  switch in the form shows that plan pale and dashed at once. A change of the minimal SoC, the reserve or
  the high tariff ranges in the form reaches the plan only after Save.
- Inverter dialog, as in the mockup: the price chart instead of the 24-hour timeline and the
  "Force charge" group right after "High tariff". The group has only the switch in its header, the hint
  with the target and the deadline (e.g. "To 100 % by 7:00 Wed, 12/9", with "(end of prices)" when the
  prices end first) and three tiles: charging time, kWh with the SoC change, estimated cost.
- The switch follows the live data like the one-shot of the floor heating (`syncFromItem`, there
  `scheduleUntil > 0`): it is on while `until` is set. Save sends only the changed keys, so saving
  another setting while it is on does not turn it on again.

What the dialog shows:

| Phase | Switch | Hint | Chart and tiles |
| --- | --- | --- | --- |
| Off | off | what switching on would do, e.g. "To 100 % by 7:00 Wed" | tiles hidden with the group's fields; no plan in the chart |
| On in the form, not saved | on | the same | the plan from the status, pale and dashed |
| Saved, waiting for a slot or charging | on | the **stored** deadline, not a recomputed one | the plan solid: the remaining slots of the last re-plan, so they can move; tiles with the remaining time, kWh (SoC now → end) and cost |
| Target reached before the deadline | on | the same | "Battery is at 100 %, the target is 100 %: nothing to charge" instead of the tiles |
| Refused (another owner holds the battery, `VPPExitIdleEn` is 0) | on | the same | the refusal reason, which the dialog already shows for the owners |
| After the deadline | **off by itself**: the server clears the key and the next poll turns the switch off, unless the user has changed it in the form | the next window, e.g. "To 100 % by 17:00 Wed" | no plan |

### Metrics

`battery_owner` in `home-inverter-manager` gets the value `FORCE_CHARGE`; list it in `doc/metrics.md`.
Nothing else is needed to read the first nights from Grafana against `home-inverter`.

## UI mockup

Added 2026-12-01, reworked 2026-12-08 for the simplified design. `005-mockup/index.html` is an
interactive mockup of the Settings tab of the inverter dialog. It loads the real `settingsSheet.css`,
`settingsSheet.js`, `floorHeaterItem.js` and `inverterItem.js` from
`app/src/main/resources/servlet/content`, so it follows the dialog as it changes; only
`005-mockup/mockup.js` is new (simulated prices and inverter state, the chart, the simplified planner).

Open it over HTTP from the repository root (`python3 -m http.server`, then
`/doc/todo/005-mockup/index.html`). The panel in the top left corner sets the simulated time, SoC,
whether today's and tomorrow's prices are published, whether export is allowed and whether the
firmware has VPP; `?fc=1&now=20:10&soc=35&published=0&today=0&vpp=0` presets them.

What it shows:

- **A price chart instead of the 24-hour timeline**, the same chart as in the floor heating dialog
  (current hour to the end of the deadline's day). Lanes under the plot share its time axis: high
  tariff, feed-in priority (pale while its timer is off, missing without export) and the charge slots.
  The charge slots are also filled under the price line; the projected SoC is flat and rises in them.
- **The "Force charge" group** after "High tariff": the switch in the header, the hint with the target
  and the deadline, the three tiles. The dialog keeps Save / Cancel; while the switch in the form
  differs from the saved state the plan is drawn pale and dashed. As in the real dialog, the plan uses
  the saved minimal SoC, reserve and high tariff ranges; a change of them shows after Save.
- Without a price for now, or without high tariff ranges, the switch is disabled and the hint says why
  in red. Without tomorrow's prices the deadline is the end of today's prices.
- At SoC ≥ target: "nothing to charge"; without a whole slot left: "No whole slot … is left".

The projected SoC line ignores the house load: switched on inside the high tariff the battery still
supplies the house until it ends, so the real SoC at the first slot is lower. The re-plan at every slot
uses the real SoC, so this changes the cost, not whether the target is reached.

## Worked example

Switched on at 20:10, inside the high tariff 17:00–21:00, SoC 35 %, minimal 20 + reserve 80, next high
tariff 7:00:

| Time | What happens | Inverter |
| --- | --- | --- |
| 20:10 | deadline 7:00 stored; 6.5 kWh → 6 slots, the cheapest around 2:00 | SelfUse, `Normal` |
| 20:10–21:00 | high tariff: min SoC 20 %, the battery supplies the house (SoC ~31 % at 21:00) | `Normal` |
| 21:00 | high tariff ends, the scheduler writes min SoC 100 % | `Idle` within ~1 min |
| 1:54 | decision for 2:00: charge; mode 8 every minute | `Waiting`, `Checking` |
| 2:00 | charging 4.8 kW, ~12 % per slot | `RemoteControl` |
| ~3:25 | SoC 100 %, owner released (mode 0) | `Idle` |
| 7:00 | high tariff starts, min SoC 20 %, switch cleared | wakes within ~5 min |

## First night (2026-12-08/09)

From `out/app.log` on `pi` (the INFO lines of `ForceCharge` and `VppBatteryControl`, the DEBUG lines of
the commands). The battery power and the run mode are not in the log; they are in `home-inverter` and were
not read here.

Switched on at 23:26 in the dialog: deadline 7:00, target 100 % (20 + 80), SoC 11 %, inverter `Idle`.
Plan at that time: 23:45, 3:00, 3:15, 4:00, 4:15, 5:00, 5:30, 5:45 (8.9 kWh, ≈ 68 Kč).

| Decision | Slot charged | SoC at the decision | Block (commands → mode 0) |
| --- | --- | --- | --- |
| 23:39 | 23:45–0:00 | 11 % | 23:39–0:00, 21 commands |
| 2:54 | 3:00–3:15 | 21 % | 2:54–3:30, 36 commands |
| 3:09 | 3:15–3:30 | 28 % | (same block) |
| 3:54 | 4:00–4:15 | 42 % | 3:54–4:30, 36 commands |
| 4:09 | 4:15–4:30 | 48 % | (same block) |
| 4:54 | 5:00–5:15 | 60 % | 4:54–5:55, 60 commands |
| 5:09 | 5:15–5:30 | 67 % | (same block) |
| 5:24 | 5:30–5:45 | 77 % | (same block) |
| 5:39 | 5:45–6:00 | 95 % | stopped at 5:55: "SoC 100 % reached the target 100 %" |

7:00: "deadline 2026-12-09T07:00 reached, switched off"; the scheduler lowered the min SoC to 20 % at the
same minute.

- **Wake-up works.** The inverter was `Idle` at 23:39 and the SoC rose by 10 % in the 23:45 slot, so it
  charged for the whole slot; the six-minute lead is enough. The same held at 2:54, 3:54 and 4:54.
- **Charge rate below the plan:** about 9–10.5 % per slot (0.6–0.7 %/min) instead of 12 %, i.e. about
  3.6–4.2 kW into the battery as the SoC counts it, not 4.8 kW. The re-plan from the real SoC covered it
  as designed: at 5:09 it added 5:15 (7.85 Kč/kWh, the cheapest slot left) to the plan, so nine slots
  charged instead of eight, and the last one was cut at 5:55.
- **Near the top** the SoC rose from 77 % to 95 % between 5:24 and 5:39, faster than the charge power
  allows (18 % in 15 minutes); probably the BMS correcting the SoC. To be compared with the battery power
  in the metrics.
- **The failsafe held one gap:** at 5:04 the Modbus connection timed out ("manageBattery: failed to get
  inverter state"), so that minute sent no command; the 180 s duration carried the mode to the next one.
- Between the blocks no command went out and nothing tried to take the battery; no "cannot run" warning
  all night. The export priority timer was skipped while `FORCE_CHARGE` held the battery, as designed.
- Cost: the charged slots were priced 7.3–7.9 Kč/kWh incl. fees (the 23:45 slot is no longer in the price
  list); about 9 kWh into the battery, so roughly 70 Kč plus the charge losses.

## Second night (2026-12-09/10)

Switched on at 19:15 (deadline 7:00, SoC 32 %). The application was restarted at 23:15 by the deploy of
`cbd88ec` (todo-006, the high tariff reserve on VPP mode 7). The switch kept its state through the
restart (`inverter.forceCharge.until`), and the new `HighTariffReserve` wrote the stored min SoC 100 % for
the night ("kept until the next high tariff"), so `RESERVE` never held the battery and the force charge
ran on its own as the first night.

| Decision | Slot charged | SoC at the decision | Plan at the decision |
| --- | --- | --- | --- |
| 1:39 | 1:45–2:00 | 21 % | 1:45 3:30 3:45 4:00 4:15 4:30 4:45 |
| 3:24 | 3:30–3:45 | 31 % | 3:30 … 4:45 |
| 3:39 | 3:45–4:00 | 38 % | 3:30 … 4:45 |
| 3:54 | 4:00–4:15 | 47 % | 3:45 … 4:45 5:00 (5:00 added) |
| 4:09 | 4:15–4:30 | 56 % | 4:00 … 5:00 |
| 4:24 | 4:30–4:45 | 67 % | 4:15 … 5:00 |
| 4:39 | 4:45–5:00 | 77 % | 4:30 4:45 5:00 |
| 4:54 | 5:00–5:15 | 95 % | 4:45 5:00 |

Stopped at 5:09 ("SoC 100 % reached the target 100 %"), switched off at 7:00. Two blocks: 1:39–2:00
(21 commands) and 3:24–5:09 (104 commands); no command between them.

- The chosen slots were the seven cheapest of the night (5.28–6.06 Kč/kWh incl. fees, the night ranged
  5.28–7.50). 5:00 (6.22) was added at 3:54 as the cheapest slot left, because a slot charged 9–11 %, not
  12 %, as in the first night. About 7.9 kWh into the battery at ≈ 5.8 Kč/kWh, i.e. ≈ 46 Kč plus the losses.
- The SoC rose from 77 % to 95 % between 4:39 and 4:54, the same jump as the first night (5:24–5:39).
  Below 77 % and above 95 % it rose 7–11 % per 15 minutes.
- The Modbus connection to the inverter failed at 5:03–5:04 again ("failed to get inverter state", one
  minute without a command, carried by the 180 s duration). The log has the same failure at 5:03–5:04 on
  2026-12-07, 08, 09 and 10, also on days without the force charge: something on the inverter side at that
  time every day, not this feature.

## Open points

- **Mode 8 at 4.8 kW and at SoC 100 %** are not measured (experiment row 9 charged 2 kW). The stop at
  SoC ≥ target does not depend on what the inverter does at full; the first night shows both.
  - 2026-12-09: the stop at 100 % works (5:55). The SoC rose about 10 % a slot, not 12 %; the real power is
    to be read from `battery_w` in the metrics. If it stays below 4.8 kW, `chargePowerW` in
    `PiConfigurator` could be lowered to what is measured, so the first plan is right and not only the
    re-plan.
  - 2026-12-10: done in a way that keeps the command: a new `chargeRateW` (4000 W in `PiConfigurator`) is
    what the plan and the running slot count with; `chargePowerW` (4800 W) stays the power of the mode 8
    command. Lowering `chargePowerW` alone would have asked the inverter for 4 kW and made the charge
    slower again. New test `ForceChargeTest.testPlansWithTheChargeRateAndCommandsThePower`.
- **Charge taper near 100 %:** not measured. The re-plan from the real SoC adds a slot when a slot
  charges less than 12 %.
  - 2026-12-09: no taper in the SoC; it rose faster above 77 % (see "First night"). The re-plan added one
    slot (5:15).
  - 2026-12-10: the same in the second night: 77 % → 95 % in 15 minutes, one slot added (5:00).
- **Second deployment (`pi-petr`):** firmware unknown; the group is hidden there until VPP and
  `VPPExitIdleEn` are known.

## Implementation steps

1. ✅ `ForceChargePlanner` + unit tests: deadline at the high tariff start and at the end of the prices,
   candidates (high tariff overlap, wake lead, slot past the deadline), ties to the later slot, rounding
   of N, SoC ≥ target, no slot left, a range over midnight, switched on inside the high tariff.
   - 2026-12-08: `ForceChargePlanner` (`pricesEnd`, `plan`, `priceAt`, `slotStart`) and
     `ForceChargePlannerTest` (16 tests). The deadline itself is chosen in `ForceCharge`.
2. ✅ `IntervalScheduler.nextIntervalStart(now)` and an overlap check for a slot, with tests (ranges over
   midnight).
   - 2026-12-08: `nextIntervalStart` and `overlaps`, `IntervalSchedulerTest` (6 tests; a start inside
     another range, e.g. `22:00-0:00;0:00-6:00`, is no start either).
3. ✅ Client: read `VPPExitIdleEn` (0x00B4) into the state. `VppBatteryControl`: owner `FORCE_CHARGE`,
   allowed while `Idle` with the flag set, PV limit 0 without export; tests.
   - 2026-12-08: `InverterState.isVppExitIdleEnabled()` (holding 0x00B4 was already polled);
     `Idle`, `Waiting` and `Checking` accepted for `FORCE_CHARGE` only; 6 new tests in
     `VppBatteryControlTest`.
4. ✅ `InverterManager`: `StateMap` and `Clock` constructor parameters; the one-minute task (slot
   decision at the wake lead, tolerance, stop at the target, end at the deadline); force discharge not
   wanted while on; tests including the deployment without export.
   - 2026-12-08: in `ForceCharge`, see the status above; also a `chargePowerW` constructor parameter
     (`PiConfigurator` 4800, `PiPeConfigurator` 0). `ForceChargeTest` (16 tests) runs a whole night minute
     by minute, the tolerance, the stop at the target, the restart, an awake inverter and no export.
5. ✅ `InverterHandler` status and action, tests.
   - 2026-12-08: `forceCharge` object in the status, `forceCharge=on|off` action, synchronous with 400;
     2 new tests in `InverterHandlerTest`.
6. ✅ Inverter dialog: the price chart instead of the timeline and the "Force charge" group, as in the
   mockup.
   - 2026-12-08: `inverterItem.js`, `settingsSheet.js`, `ePriceItem.js`. Checked only by running the render
     functions in Node (no NaN, hints, tiles, the order of the saves); not seen in a browser yet.
7. ✅ Documentation: a section in `doc/inverter.md`, `FORCE_CHARGE` in `doc/metrics.md`.
   - 2026-12-08: also the `doc/inverter.md` entry in `CLAUDE.md`.
8. ⏳ Manual verification by the owner on the real inverter: wake-up, charge power, stop at the target,
   `Idle` afterwards, the log lines (no HW-touching tests are run automatically). Also the dialog in a
   browser.
   - 2026-12-09: the first night is checked from the log, see "First night (2026-12-08/09)": wake-up, the
     slot decisions, the re-plan, the stop at the target and the end at the deadline work, with no refusal.
     Still open: the battery power, the `Idle` between the blocks and after 5:55 and the SoC jump near the
     top from the metrics (`home-inverter`), and the dialog in a browser.
   - 2026-12-10: the second night also ran as designed, including a restart (deploy) while switched on and
     together with the `RESERVE` owner of 006 deployed that evening. Still open as above.

## Superseded design

❌ 2026-12-08, replaced by the simplified design above (decided by the owner). The text below is the
first design of 2026-11-08 with its later notes, kept unchanged except for the heading levels.

### Summary

The inverter dialog should get a one-shot "charge from the grid" schedule, the same way the floor heating
has "Schedule morning heating": the user sets a target SoC and a target time (e.g. 80 % by 6:00) and the
manager charges the battery from the grid in the cheapest 15-minute spot price slots before that time.

Requirements agreed in the discussion:

- **One-shot**, like the floor heating: it turns itself off after the deadline.
- **No needless battery cycling.** Pushing energy through the battery costs about 1 CZK/kWh (wear plus
  conversion losses). On a night with cheap, flat prices the battery must not supply the house and be
  recharged later; the house runs from the grid for the whole window and the battery only takes the
  planned charge.
- The battery may still supply the house in a slot that is expensive enough to pay for the extra charge
  and the wear (typically the evening peak at the start of the window).

### Design

#### Slot states

The window runs from the activation to the deadline. Every 15-minute slot gets one of three states:

| State | Inverter | Battery | House | Cost of the slot |
| --- | --- | --- | --- | --- |
| `CHARGE` | Manual / ForceCharge | +4.8 kW | grid | price × (P + L) + wear × P |
| `HOLD` | SelfUse, min SoC 100 → `Idle` | 0 | grid | price × L |
| `DISCHARGE` | SelfUse, normal min SoC | −L | battery | nothing in the slot; L is bought back in a `CHARGE` slot, where it pays its price and wear |

P and L are energies per slot (P = 1.2 kWh, L = 0.1 kWh). The wear cost is per kWh of a full
charge–discharge cycle and is charged once, in the `CHARGE` slot that supplies the energy. A `DISCHARGE`
slot therefore pays off when `price > marginal charge price + wear` (step 2 below).

"Normal min SoC" is `getDesiredMinimalSoc()`, the configured minimum plus the battery reserve outside the
high tariff hours, not the bare option value.

`HOLD` uses min SoC 100 for the whole window instead of Manual / Stop: the inverter sleeps and nothing
is taken from the battery (Stop costs 71 W), only two 0x0061 writes per night are needed, and morning PV
can still charge the battery in SelfUse.

#### `BatteryChargePlanner` (extensions, pure functions)

Same style as `FloorHeaterPlanner`, unit tested, reuses its `nextDeadline()` and `nextSlotStart()`.

The window starts with the slot in progress (now rounded down to a 15-minute boundary), so the activation
has a state to apply. The rest of that slot is shorter than the wake lead, so it is never `CHARGE`, and its
house energy in the SoC simulation is prorated by the remaining minutes.

Input: prices, now, deadline, current SoC, target SoC, normal min SoC, battery capacity, charge power P,
house load L, wear cost. Output: the slots with their states, or null when a slot up to the deadline has no
published price (OTE publishes the next day around 14:00).

1. All slots start as `HOLD`. Energy to charge E = (target − SoC) × capacity. Take the
   ⌈E / (P × ¼ h)⌉ cheapest slots as `CHARGE`, ties go to the later slot. Slots with a negative price are
   not candidates: the inverter is turned off then (see Ownership) and the PV covers the house and charges
   the battery anyway.
2. Go through the remaining slots from the most expensive one. A slot becomes `DISCHARGE` when
   `price > marginal charge price + wear`. Each one adds L × ¼ h (0.1 kWh) to E; the marginal charge price
   is the price of the slot that supplies that energy: the unused part of the last `CHARGE` slot, then the
   next cheapest `HOLD` slot. A simulation of SoC over the slots (bounded by the normal min SoC and 100 %)
   checks that the target is reached at the deadline. The decision is made slot by slot and the block rule
   comes only in step 3, so the result is good, not optimal.
3. `DISCHARGE` costs two 0x0061 writes, so only blocks of at least `MIN_DISCHARGE_MINUTES` are kept
   (proposed 60); shorter ones go back to `HOLD`. Their energy no longer needs to be bought back, so E
   shrinks and step 1 is repeated. The cheapest-slot set is monotone in E, so only the most expensive
   `CHARGE` slots drop out and the earlier choices stay.
4. Adjacent `CHARGE` slots are merged into blocks.

On a flat night step 2 selects nothing and the whole window is `HOLD` except the charge blocks.

#### Execution in `InverterManager`

A new `manageGridCharge()` runs every minute (next to `manageForceDischarge()`); all writes happen only
when the value differs from what the inverter reports, so the method is idempotent and a restart is
reconciled within a minute.

- **Activation:** plan, then apply the state of the current slot. `HOLD` → min SoC 100.
- **Charge block:** `WAKE_LEAD` (330 s measured once, CheckingTime plus ~25 s, rounded up to 6 min)
  before the block starts, write
  ManualMode=ForceCharge and then SolarChargerUseMode=Manual, so the charging starts at the slot boundary.
- **Stop:** at the end of the block, or as soon as SoC ≥ target, back to SelfUse; with min SoC 100 the
  inverter goes `Idle`. In `Idle` the SoC does not fall, so the target needs no reserve.
- **Re-planning:** at every slot boundary from the real SoC. A top-up block is added only when the
  shortfall against the plan is at least 3 % (`TOP_UP_TOLERANCE`); SoC is an integer and a top-up costs a
  wake-up and two 0x001F writes.
- **Deadline:** `WAKE_LEAD` before the deadline restore the normal min SoC, so the inverter is awake and the
  battery takes over the house at the deadline. Then clear the one-shot.

#### Ownership of the battery settings

Three features write the same registers today. While a plan is active it owns them:

- the high tariff scheduler (`applyMinBatterySoc`, 0x0061) is skipped; at the end of the plan
  `highTariffScheduler.applyCallback()` restores the normal value;
- the export priority timer (`applyBatteryMode`, 0x001F, re-asserted every 15 min) is skipped;
- force discharge is suppressed.

The boolean `forceDischargeActive` becomes one owner state, e.g. `NONE / GRID_CHARGE / FORCE_DISCHARGE`.
It is reported to `home-inverter-manager` as the string field `battery_owner`, next to the existing
`force_discharge` bool; the planned state of the current slot (`charge` / `hold` / `discharge` / none) goes
there too as `grid_charge_slot`, so the first real night can be read from Grafana against `home-inverter`.
Document both in `doc/metrics.md`.

`doPowerManagement()` with `inverter.manager.turnoff.on.negative.price=true` calls `setInverterOn(true)`
whenever the mode is not `Normal`, i.e. every 15 minutes while `Idle`. The nights of 2–5 Nov show that
this does not wake the inverter, and SystemON_OFF (0x001C ★) is already 1, so per the spec the write does
not reach the EEPROM. Each one is still an INFO line `setInverterOn(true)`, about 30 per plan night, so
`Idle` and `Checking` should count as "on" there and the write is not issued. The negative-price turn-off
itself does not conflict with the plan: negative prices come only with full sun, when the PV covers the
house and charges the battery, so there is nothing to take from the grid.

#### Failure modes

- App down while min SoC is 100: the battery stays idle and the house runs from the grid until the app is
  back. Safe.
- App down during ForceCharge: the battery charges from the grid up to 100 %. Acceptable, the inverter
  stops at full.
- A write ignored while the inverter is waking up: the next minute's run repeats it.

#### State and parameters

`InverterManager` gets `StateMap` and `Clock` constructor parameters, like `FloorHeaterManager`, wired in
`PiConfigurator` and `PiPeConfigurator`; the `Clock` makes the manager unit-testable.

Runtime one-shot state goes to `StateMap` (`cfg/app-state.properties`), like the floor heating:

```
inverter.gridCharge.targetSoc=80
inverter.gridCharge.targetMinutes=360
inverter.gridCharge.scheduleUntil=2026-11-10T06:00
```

Deployment constants are constructor parameters set in `PiConfigurator` (next to the existing
`batteryCapacityWh`): charge power 4800 W, house load 400 W. The wear cost is an option,
`inverter.manager.battery.wear.cost=1.0` (CZK/kWh). The planner is disabled when the charge power is 0
(`PiPeConfigurator`).

#### REST and UI

- `InverterHandler`: the status gets `gridCharge` (scheduleUntil, targetSoc, target, canPlan, the slots as
  ranges `{from, to, kind}`, estimated cost); the action takes `gridCharge=on|off`, `targetSoc`, `target`.
  Like `FloorHeaterHandler`, it runs synchronously and a rejected change answers 400 with the message
  (e.g. "Prices until … are not published yet").
- `canPlan` is false until the prices up to the deadline are published: `getDayPrices()` returns today
  and tomorrow once OTE publishes tomorrow (~14:00), otherwise yesterday and today. The dialog shows this
  next to the switch before the user flips it, not only as the 400 afterwards.
- Inverter dialog: a "Charge from grid" section with the one-shot switch, a target SoC stepper (5 %) and a
  target time stepper (15 min, as `floorHeaterItem.js` does), and a summary such as
  `Charge 1:00 h in 2:00–3:00, battery idle 22:00–6:00, est. 13 CZK`. The price chart with ranges from the
  floor heating dialog can show the plan later.
- The dialog may warn (not block) when the morning price minus the charge price is below the wear cost.

#### EEPROM budget

The inverter's EEPROM endurance is not published. Typical figures give, for 20 years (7300 days):
10 000 writes (flash-emulated, pessimistic) → 1.4 a day; 100 000 → 14 a day. A plan night costs two
0x0061 writes plus two 0x001F writes per charge block, i.e. 4–6. At ~100 plan nights a year that is about
4000 writes per register in 20 years. Today's baseline is near zero: the existing code writes only on
change and the high tariff reserve is 0.

### UI mockup

Added 2026-12-01. `005-mockup/index.html` is an interactive mockup of the Settings tab of the inverter
dialog; open it in a browser straight from the repository. It loads the real `settingsSheet.css`,
`settingsSheet.js` and `inverterItem.js` from `app/src/main/resources/servlet/content`, so it follows the
dialog as it changes; only `005-mockup/mockup.js` is new (simulated prices and inverter state, the chart,
a simplified planner). The panel in the top left corner sets the simulated time, SoC, whether tomorrow's
prices are published and whether export is allowed; `?fc=1&now=20:10&soc=35&published=0` presets them.

What it shows, as agreed with the owner:

- **A price chart replaces the 24-hour timeline.** Same chart as in the floor heating dialog (current
  hour to the end of the target day). Three lanes under the plot share its time axis: high tariff,
  feed-in priority (pale while its timer is off, missing without export) and the battery plan (charge,
  idle, battery supplies the house). Charge and discharge slots are also filled under the price line.
- **The "Force charge" group** sits between "High tariff" and "Feed-in priority timer". Its switch is in
  the group header and hides the fields, as in the other groups; the dialog keeps Save / Cancel, so the
  plan is sent on Save. While the form differs from the saved state the plan is drawn pale and dashed.
- Fields: target SoC (5 % steps), target time (15 min steps), then three tiles: charging time, kWh with
  the SoC change, estimated cost. **No list of the plan blocks and no warning text** under the tiles;
  this replaces the summary line proposed in "REST and UI" above.
- Without published prices up to the target time the switch is disabled and the group hint says so.
- The charge slots are the cheapest single slots, as in step 1 of the planner above.

Proposed in the mockup and not decided yet:

- **No high tariff reserve inside the window.** With `getDesiredMinimalSoc()` as the floor the battery
  stopped supplying the house at the end of the high tariff although the evening prices were still far
  above the charge price. The mockup uses the bare minimal SoC inside the window, because the battery is
  recharged by the target time anyway.
- **VPP instead of stored settings** for the slot states: `DISCHARGE` is the stored SelfUse with no mode
  running, `HOLD` is mode 7, `CHARGE` is mode 8 with a negative battery power. No EEPROM write, no wake
  lead, and the 180 s duration as failsafe. Open before it can be relied on: a command sent while the
  inverter is `Idle` (SoC below the stored min SoC, the usual state when a charge is wanted), mode 7 by
  day, charging at 4.8 kW and at SoC 100 %; the client sends only modes 8 and 0 today.
- **The projected SoC line is an estimate** from three constants (10 kWh, 4.8 kW charge, 0.4 kW house
  load) with no PV. The weather forecast is not used; it is not ready. The plan is recomputed from the
  real SoC at every slot, so a wrong estimate changes the cost, not whether the target is reached. Ideas:
  draw the line only for the idle and charge slots, and take the house load from the last hour.

### Worked example

Activated at 20:00, SoC 30 %, target 80 % at 6:00, cheapest slots around 2:00:

| Time | Action | Inverter |
| --- | --- | --- |
| 20:00 | plan; evening slots expensive enough → `DISCHARGE` | SelfUse, `Normal` |
| ~22:00 | expensive slots over, min SoC → 100 | `Idle` within ~1 min |
| 1:54 | ForceCharge + Manual (wake lead) | `Checking` |
| 2:00 | charging 4.8 kW, +12 % per slot | `Normal` |
| ~3:15 | SoC 80 %, back to SelfUse | `Idle` within ~30 s |
| 5:54 | normal min SoC restored | `Checking` |
| 6:00 | battery supplies the house, plan off | SelfUse, `Normal` |

Without the evening discharge it is 5 kWh (~1:02 h of charging); with SoC down to 20 % by 22:00 it is
6 kWh (~1:15 h). The house takes ~2.8 kWh from the grid during the idle hours at night prices.

### Alternatives considered

- **SelfUse for the whole window** (the first idea): the house drains ~4 % SoC per hour; the plan needs
  ~2 more charge slots per night and ~2.5 kWh more passes through the battery. Rejected by the
  no-cycling requirement.
- **Manual / Stop as `HOLD`**: works and keeps the inverter awake (no wake delay), but costs 71 W from the
  battery all night and blocks morning PV charging. Kept as a fallback if min SoC 100 turns out badly.
- **Native SelfUse night charge** (0x0062/0x0063, periods 0x0068–0x0070): two fixed periods, every change
  is an EEPROM write, and the discharge periods share the settings.
- **Remote Power Control, SOCTarget** (0x007C+, not stored in EEPROM): exactly this use case, but added in
  protocol V3.33; firmware support unknown. Caution: in the single-register write table 0x007C is
  `PowerFactor_Curve_PfLockInPoint` ★; the Remote Power Control block is a separate write-multiple map.
  Never probe it with `writeSingleRegisterValue`.
  - 2026-11-13: firmware support is known now. The home inverter (ARM 1.54) accepts the newer VPP block
    at 0x00A0 (needs ARM ≥ 1.45), and the client writes it (`vppPvBattery`, `vppDisable`), see 006 and
    the findings above. Mode 9 (PV & battery to a target SoC) is the VPP counterpart of SOCTarget and is
    not measured.

### Open points

- **Surplus above the target** (SoC already above it at activation): hold it (simple), or allow
  `DISCHARGE` against the mean price of the 2–3 hours after the deadline.
- **Minimum discharge block:** 60 min proposed.
- **Charge taper above ~90 %:** not measured. Until then the planner can assume a lower power in the top
  band; the first real night shows it in the log.
- **SoC jump after falling asleep at high SoC:** not expected; check after the first real night.

### Implementation steps

1. `BatteryChargePlanner` + unit tests (flat night, evening peak, missing prices, SoC above target,
   minimum discharge block shrinking E, negative price slots, the partial slot at activation, target
   unreachable before the deadline).
2. Owner state in `InverterManager`; `StateMap` and `Clock` constructor parameters; skip the high tariff,
   export priority and force discharge writes while a plan owns the battery; `Idle` and `Checking` count as
   "on" in `doPowerManagement()`.
3. `manageGridCharge()`: one-shot state in `StateMap`, wake lead, stop at target, re-planning with
   tolerance, deadline hand-over, restart reconciliation.
4. `InverterHandler` status and action, tests.
5. Inverter dialog section and plan summary.
6. Metrics: `battery_owner` and `grid_charge_slot` in `InverterMetrics`, listed in `doc/metrics.md`.
7. Documentation: a section on the planner in an inverter doc (new `doc/inverter.md` or similar),
   referenced from `CLAUDE.md`.
8. Manual verification by the owner on the real inverter (no HW-touching tests are run automatically).
