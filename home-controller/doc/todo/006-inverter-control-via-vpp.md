---
id: 006
title: Drive the inverter's temporary battery modes through the VPP interface instead of EEPROM settings
type: enhancement
status: in-progress
priority: medium
component: inverter
created: 2026-11-11
---

# Drive the inverter's temporary battery modes through the VPP interface instead of EEPROM settings

**Status (2026-12-01):** in progress, on the branch `sunCalculator`.

- Done: steps 1 (night part of the experiment), 2, 3, 5 and 6, and the guards for deployments without
  export. Force discharge through VPP has not run on the inverter yet.
- Open: the day part of the experiment (needs PV), step 4 (negative buy price on mode 8), step 8 (high
  tariff reserve on mode 7, added 2026-12-01) and step 7 (manual verification).
- 2026-12-02: `testStep11ChargeOnlySelfConsumption` for experiment row 11 is written; its first run
  was refused by its own start checks (inverter `Idle`), nothing was written. Row 11 is still open.
- 2026-12-02: experiment row 9 done: with `VPPExitIdleEn` enabled (now stored as 1), a mode 8 charge
  command wakes an `Idle` inverter; charging starts 329 s after the first command.
- 2026-12-08: 005 is simplified to a one-shot force charge on mode 8 up to `minimal SoC + reserve`;
  it adds the owner `FORCE_CHARGE`, which may wake an `Idle` inverter (see the open points).
- 2026-12-09: the design of step 8 has a night fallback: mode 7 stays the primary hold, and 0x0061 is
  raised as today when the inverter would stay awake for hours without PV. It replaces the clock-based
  hybrid; experiment row 11 no longer decides the design. Nothing is implemented. See "Night fallback
  to the stored min SoC".
- 2026-12-09, later: step 8 is implemented (`HighTariffReserve`, owner `RESERVE`, `vppChargeOnly`), with
  the night fallback. The build and the hardware-free tests pass. Not deployed, not run
  on the inverter. Experiment rows 10 and 11 stay open; row 12 is answered by production (mode 8 is
  sent straight over mode 7). `doc/inverter.md`, "High tariff reserve", describes what runs.
- 2026-12-09 23:15: step 8 is committed (`cbd88ec`) and deployed to the Pi. Mode 7 has not run yet: the
  application found the stored min SoC at the floor and stays on the stored path until 7:00. The high
  tariff times on the Pi are `13:15-21:30;7:00-9:00` now, so mode 7 first runs in the low tariff window
  9:00–13:15 of 2026-12-10, by day, with a floor of 100 %: the case that experiment row 10 was meant to
  measure first. See step 8.
- Details and dated notes are in "Current state" at the end.

## Summary

`InverterManager` switches the inverter's behavior by rewriting stored settings: the work mode
(`SolarChargerUseMode` 0x001F ★) for force discharge and `SystemON_OFF` (0x001C ★) for the negative
price turn-off. ★ registers are written to EEPROM on change, and EEPROM endurance is limited and not
published.

SolaX inverters have a VPP (remote control) interface for exactly this: a mode command written with
FC 0x10 that runs for a given duration and then returns the inverter to its stored work mode. It is held
in RAM. The protocol is transcribed in `doc/inverter/solax_vpp_protocol.md`.

This issue moves the temporary behaviors onto VPP and introduces one owner of the battery while a VPP
mode runs.

## Motivation

1. **Active inverter management.** The plan is to manage the inverter actively from the weather forecast
   and the spot prices. That switches the battery behavior many times a day, which stored settings cannot
   carry: at tens of changes a day even an optimistic EEPROM endurance is used up within years. VPP is
   the control channel that makes it possible, and this issue builds and proves it on the two existing
   temporary behaviors. The active management itself is out of scope.
2. **Grid charging** (`005-battery-grid-charge-planner.md`) costs 4–6 EEPROM writes per plan night as
   designed. It will be reworked on top of this separately.
3. **Failsafe.** Today an app crash leaves the inverter turned off or in Manual / ForceDischarge until the
   app is back. A VPP mode with a duration ends by itself (confirmed by the experiment).
4. **No grid check after a negative price window:** the inverter stays on instead of spending ~5.5 min in
   `Checking`.

Saving today's EEPROM writes is not the main gain. In the current configuration force discharge and the
export priority timer are off and the high tariff reserve is 0, so the only moved feature that writes is
the negative price turn-off, and the buy price is negative only when the spot price is below about
−1.2 CZK/kWh (distribution fee ~1.4 CZK/kWh, 21 % VAT), a few days a year. The most frequent writer
today is most likely the export limit, which stays a stored setting (see Scope).

## Current writes to the inverter

| Feature | Code | Register | EEPROM | Frequency |
| --- | --- | --- | --- | --- |
| Force discharge | `startForceDischarge` / `stopForceDischarge` | 0x001F Manual ↔ SelfUse, 0x0020 ForceDischarge | 0x001F ★ | two 0x001F writes per discharge block; disabled today |
| Negative price turn-off | `doPowerManagement` | 0x001C | ★ | off/on per negative window (a few days a year), plus `setInverterOn(true)` every 15 min while `Idle` (same value) |
| Export priority timer | `applyBatteryMode` | 0x001F SelfUse ↔ FeedInPriority | ★ | two per day when enabled; disabled today |
| High tariff reserve | `applyMinBatterySoc` | 0x0061 | ★ | two per day when the reserve is > 0 (today 0) |
| Export limit on negative sell price | `doPowerManagement` | 0x0042 | ★ | two per negative-sell window. The net sell price is negative whenever spot with VAT is below the sell fee (0.45 CZK/kWh), which is common on sunny days. Not measured; count the sign changes of `sell_price_net` in `home-inverter-manager`. |
| PgridBias | `InverterHandler` | 0x008D | ★ | manual, rare |

- 2026-12-01: the high tariff reserve row no longer holds. The reserve is in use at home and 0x0061 is
  written four times a day since 2026-11-23 (two high tariff windows; measured in
  `009-eeprom-write-guard.md`). It is the only regular inverter writer today, see step 8.

## Evidence from homeassistant-solax-modbus

The integration drives Gen4 inverters through the same interface
(<https://github.com/wills106/homeassistant-solax-modbus>, `plugin_solax.py`, and its documentation page
<https://homeassistant-solax-modbus.readthedocs.io/en/latest/solax-mode8-modbus-power-control/>):

- Modes 8 and 9 are written with FC 0x10 from 0x00A0 on Gen4, with the same field order as in
  `solax_vpp_protocol.md` (mode, set type, PV limit U32, battery power S32, duration or target SoC, next
  motion).
- Modes 1–7 are written **only through the legacy block 0x007C**. Nothing there writes mode 4 to 0x00A0,
  so that path has no field evidence.
- Before a write it reads input register 0x0100 and accepts values 0–9, so the status register most
  likely reflects the new protocol modes too.
- Re-sending the command periodically ("autorepeat") is its normal way of holding a mode.
- Its "Negative Injection and Consumption Price" submode of mode 8 is our negative price case: PV limited
  and the battery charged from the grid.
- Known issues listed there: the mode 8 duration "seems to be ignored by the SolaX firmware", the inverter
  sometimes ends in VPP mode 6 afterwards, and PV can take a minute or more to reach its target. The
  integration's default next motion is 0xA1 (switch to mode 6), which may explain the second one.
- "On the Gen4, these actions are not stored in EEPROM, so they can be executed frequently." This is the
  only source for the RAM claim and it cannot be verified on the device.

The experiment on the home inverter (below) confirmed the block layout, the status register and the
re-sending, and showed that mode 4 works through 0x00A0 as well. It did not reproduce the duration issue:
modes 4, 7 and 8 ended on time.

## Scope

**Moved to VPP:**

- **Force discharge → VPP mode 8** (PV & BAT individual): `PvWTarget` at or above the PV peak power (PV
  not limited), `BatWTarget = +dischargePowerW` (positive is discharge), `NextMotion = 0xA0` (back to the
  stored work mode). The stored work mode stays SelfUse / FeedInPriority, so 0x001F is no longer written
  for force discharge and Manual mode is not used at all. Mode 4 (Push Power) is the natural mode for
  this and works through 0x00A0 too (experiment), but mode 8 for both features means one block layout
  and one client method.
- **Negative buy price → VPP mode 8** instead of turning the inverter off: `PvWTarget = 0`,
  `BatWTarget = −chargePowerW` while SoC < 100 %, otherwise 0. The house runs from the grid as today, the
  battery additionally charges from the grid while the buy price is negative, and the inverter stays on.
  0x001C is no longer written.
  - 2026-11-13, decided by the owner: where the firmware has VPP, the turn-off through 0x001C is
    replaced in one go, with no option to switch back to it. Where it has no VPP, the turn-off stays,
    with fewer writes of 0x001C (see step 4).
- **High tariff reserve → VPP mode 7** (Self-Consume – Charge Only), added 2026-12-01: outside the high
  tariff hours the battery is held by mode 7 while the SoC is at or below `minimal.soc + reserve`, and
  0x0061 stays at `minimal.soc` all day. See "High tariff reserve on mode 7" and step 8.
  - 2026-12-09: not all day any more. Without PV and with more than 4 hours to the next high tariff the
    floor is written to 0x0061 and the inverter sleeps, see "Night fallback to the stored min SoC".

The export during force discharge must not exceed `hardMaxExportPower`. Whether a VPP mode obeys
`ExportControl_User_Limit` (0x0042) is not measured yet. If it does not, the manager limits the battery
target itself every minute: `BatWTarget = min(dischargePowerW, hardMaxExportPower − PV power)`. Ignoring
the house load keeps it on the safe side.

Measured 2026-11-12: the inverter does obey the limit in mode 8 (4 kW discharge, limit lowered from
8.5 kW to 1 kW, feed-in at 1 kW within 3–5 s). The manager's own limit of the battery target is already
implemented (step 3) and stays as a second guard: the measurement was without PV and with a limit
above 0.

Decided 2026-11-13 (code review, finding 1 of `_007-vpp-force-discharge-review-findings.md`): the battery
target is worked out once a minute from the PV power at that moment, so PV that rises between two
re-issues adds to the export. That is accepted and `PvWTarget` stays unlimited. The inverter's export
limit, which `doPowerManagement` keeps at `hardMaxExportPower` while the net sell price is positive, is
the cap, and force discharge is there to empty the battery as fast as possible at the highest price, so
PV on top of it is welcome. The limit with PV running is still an open row of the experiment.

A VPP discharge does not stop at `SelfUse_Discharge_MinSoC` (experiment: with the min SoC at 42 % it ran
at full power from 43 % to 39 %, until the test ended it). The only floor is `forceDischargeMinimalSoc`,
which `shouldDischargeNow` evaluates every minute; `manageForceDischarge` must end the mode with VPP
mode 0 as soon as the SoC is at or below it, whatever the prices say. After a crash the discharge goes on
for the rest of the duration, which at 5.9 kW and 180 s is up to about 0.3 kWh (3 % SoC) below the floor.

**Kept as stored settings** (no VPP equivalent or not worth it):

- Export priority timer: FeedInPriority exports first and charges the battery only from the surplus above
  the export limit, and it discharges the battery to its own min SoC when PV is short. No VPP mode does
  that; mode 5 (battery idle) is the closest and behaves differently. Emulating it needs a control loop
  in seconds.
- Export limit on negative sell price: VPP has no grid-meter export limit (mode 1 controls the inverter AC
  port, mode 8 only caps PV at a fixed power). Replacing it means a PV limit that follows the house load
  in a loop of seconds, as the Home Assistant "Negative Injection Price" submode does. That belongs to the
  active management, not here, although this is probably the most frequent EEPROM writer today.
- High tariff reserve, PgridBias: few writes.
  - ❌ 2026-12-01, decided by the owner for the high tariff reserve: it moves to VPP mode 7 (step 8).
    "Few writes" was true with the reserve at 0; with it in use 0x0061 is written four times a day.
    PgridBias stays a stored setting.

## Design

### Client layer

- `ModbusClient`: `writeMultipleRegisterValues(int address, int[] values)` (FC 0x10 with a register array).
  The existing `writeMultipleRegisterValue` writes one register only.
- `SolaxInverterModbusClient`: `vppDisable()` and `vppPvBattery(int pvLimitW, int batteryW, int durationS)`.
  No generic "write any VPP block" method, so 0x007C / 0x00A0 can never go through
  `writeSingleRegisterValue` (in the FC 0x06 map they are `PowerFactor_Curve_PfLockInPoint` ★ and
  `MeterFunction` ★).
- The block is built by a package-private pure static function returning the register array (S32/U32
  LSB word first), unit tested against SolaX's own example
  `0008 0001 0000 0000 EC78 FFFF 0708 00A0`. A recording client as in `InverterHandlerTest` overrides the
  setter itself and cannot check the layout.
- Firmware gate: the application also runs in a deployment with an older inverter, where VPP need not
  work but must fail the same way every time. `vppPvBattery` and `vppDisable` throw
  `UnsupportedOperationException` before any write when the ARM version is below 1.45 (holding 0x0080 /
  0x0083), and `isVppSupported()` lets the manager ask first. The version is the X3-Hybrid-G4
  requirement; other models are not told apart.
- Status: input register 0x0100 is exposed as `getVppMode()`. It shows the modes of the new protocol,
  but up to about 13 s behind the battery (experiment), so it serves the status display and the startup
  cleanup, not as a confirmation of a command just sent. An inverter without VPP may reject the read and
  with it the whole poll, so the register is polled only where `isVppSupported()` holds; elsewhere
  `getVppMode()` is 0.
- Run mode: while a VPP mode runs, input 0x0009 reads 20. `getMode()` used to index `Mode.values()` and
  threw on it, which broke the monitor, the metrics and the inverter dialog for as long as the mode ran.
  It now maps the register by code: 20 is `Mode.RemoteControl`, any other unlisted code is
  `Mode.Unknown` with one warning in the log. `doPowerManagement` takes `RemoteControl` as a running
  inverter (`Mode.isRunning()`).
- No unlock (0x0000 = password): the inverter reports unlocked (input 0x0054 = 1) and takes the blocks
  without it.

### Owner state in `InverterManager`

`forceDischargeActive` became an owner enum in `VppBatteryControl`, which sends the VPP commands for the
manager: `NONE / FORCE_DISCHARGE` so far, `NEGATIVE_PRICE` comes with the negative price case (005 adds
`GRID_CHARGE`). While an owner holds the battery:

- `applyBatteryMode` (export priority) is skipped, as it is for force discharge today;
- the other VPP features do not start; negative price wins over force discharge (discharging into a
  negative-price grid makes no sense anyway);
- when the owner releases, it writes VPP mode 0 and calls `exportPriorityScheduler.applyCallback()`.

The negative price check moves from the 15-minute `doPowerManagement` to a one-minute task, next to
`manageForceDischarge`.

### Leftovers of the old control

The new code no longer writes 0x001C or 0x001F for these features, so a state left by the old version
(deployment or restart in the middle of a window) would stay forever:

- stored Manual / ForceDischarge is switched back to SelfUse while force discharge is enabled and
  allowed, the same condition under which the old code adopted it. Without that condition a Manual /
  ForceDischarge set by hand would be reverted within a minute, also in a deployment that never used
  the feature;
  - ❌ 2026-11-13, decided by the owner (finding 3 of `_007-vpp-force-discharge-review-findings.md`): no
    migration from the old version is needed, so this cleanup (`leaveStoredForceDischarge`) is removed.
    The application never writes 0x001F for force discharge. A Manual work mode set by hand stays, and
    force discharge is refused meanwhile with "the stored work mode is Manual";
- `setInverterOn(true)` is still written when the inverter is `Waiting` outside a negative price window.
  - ❌ 2026-11-13, decided by the owner: no migration from the old version is needed, so with VPP this
    write is not kept as a cleanup. It is the live "on" half of the turn-off in `doPowerManagement`,
    which stays for a firmware without VPP (see step 4).

A VPP mode is not started when the inverter cannot take it, and a mode the owner had running is ended.
This is a refusal, not an exception: the check runs every minute and a sleeping inverter is an expected
state. The reason is logged as a warning with the SoC and the stored min SoC, once until it changes or
the owner stops wanting the battery, so every discharge block reports it again.
`VppBatteryControl.getRefusal(owner)` keeps it for the status in step 5. The reasons:

- the stored work mode is Manual (protocol rule), whatever the manual mode;
- the inverter is not running (`Idle`, `Waiting`, a fault). It is not woken from `Idle`, see the open
  points;
- the firmware has no VPP. Force discharge then never starts; it no longer falls back to Manual /
  ForceDischarge.

### Deployments without export

Added 2026-11-12 after an audit of every write to the inverter. A deployment with
`hardMaxExportPower = 0` (`PiPeConfigurator`) must never feed the grid, whatever the options, the UI or a
VPP mode ask for; `InverterManager.isExportAllowed()` is the single switch.

- ✅ `VppBatteryControl` refuses every mode that can export, with the reason "export is not allowed in
  this deployment": a discharging battery, and any PV limit above 0, because mode 8 sends what the house
  does not take to the grid. The export limit caps a battery discharge in mode 8 (measured 2026-11-12),
  but it is not measured with PV running or at 0 W, so the refusal stays.
  Charging with PV off passes, which is what the negative price case and 005 need.
- ✅ Force discharge was already tied to `hardMaxExportPower > 0`; the battery target
  `min(dischargePowerW, hardMaxExportPower − PV power)` is never positive there either.
- ✅ The feed-in priority timer no longer writes the work mode there (`getTimerBatteryMode`). Before, the
  option switched the inverter to FeedInPriority and only the inverter's own limit stood against export.
- ✅ Pgrid bias `Grid` (feed-in held at ~+40 W) is rejected by the `InverterHandler` action there.
- ✅ The inverter dialog hides the feed-in priority timer, force discharge and Pgrid bias where the status
  says `exportAllowed` is false. The options stay editable on the Options page, without effect.
- ✅ No active correction of the inverter's own settings (decided by the owner: changing them takes the
  admin password, so it does not happen by accident). `doPowerManagement` logs an error, once until it
  changes, when the stored export limit is not 0 or Pgrid bias is `Grid`.
- The export limit register (0x0042) was and is written only where export is allowed.

Not covered: what is set at the inverter itself, and how fast its zero-export regulation follows a load
drop. The hardware tests (`SolaxVppExperimentTest`, `SolaxInverterModbusClientTest`) discharge to the grid
and change the export limit; they must never be pointed at such an inverter.

### Duration and refresh

Every VPP command carries `ExecDuration`; when it runs out the inverter returns to the stored work mode
by itself (experiment: 5–15 s after the duration, straight into SelfUse without a `Checking` phase). That
is the failsafe: an app crash or a lost Modbus connection ends the mode within one duration.

- `manageForceDischarge` and the negative price check run every minute; while the decision holds they
  re-issue the command with a short duration (proposed 180 s), so a crash leaves at most three minutes
  of an unmanaged VPP mode. A re-issued command restarts the duration and the battery power does not dip
  (experiment). The writes are RAM-only, so re-issuing every minute is fine.
- Alternative: one command per block with the duration up to the block end. Fewer writes, but a crash
  leaves the mode running until then.
- At startup a non-zero 0x0100 is cleared with VPP mode 0, once, in the first minute. Mode 0 ends a
  running mode within about 5 s and is harmless when none runs (experiment). Later a mode without an
  owner is left alone: it ends by its own duration, and clearing it every minute would also end the
  modes of `SolaxVppExperimentTest`.
  - ❌ 2026-11-13, decided by the owner (finding 5 of `_007-vpp-force-discharge-review-findings.md`):
    the startup cleanup (`clearLeftoverOnce`) is removed. The 180 s duration is the failsafe after a
    restart as well, and the experiment test ends its own modes. Register 0x0100 now serves the status
    display only.

### High tariff reserve on mode 7

Added 2026-12-01. Not implemented; the numbers marked "proposed" are not decided.

- 2026-12-09: implemented as designed here and in "Night fallback to the stored min SoC", with the
  2 % hysteresis. The differences are listed under step 8.

Today `applyMinBatterySoc` writes 0x0061 ★ at every edge of the high tariff times: `minimal.soc` in high
tariff, `minimal.soc + reserve` outside it. The reserve is a cost optimization (keep the battery for the
expensive hours), so it need not be exact and may be lost when the application is down (owner,
2026-12-01). That makes it a fit for VPP mode 7, which runs like Self-Use but never discharges the
battery: PV still charges it and the grid covers what PV does not (measured at night: battery 0 W, the
house on the grid, ended by itself after the duration).

Mode 7 is a ban on discharging, not a SoC floor, so the application watches the floor:

- Every minute: the reserve wants the battery when the reserve is above 0, it is not high tariff and the
  SoC is at or below the floor `minimal.soc + reserve`. Once held, it is kept until the SoC is 2 % above
  the floor (proposed), the high tariff starts or the reserve is set to 0. Without the hysteresis the
  mode would start and end around every 1 % step of the SoC.
- While wanted, mode 7 is re-issued every minute with `DURATION_S`, as the other owners do. At a house
  load of about 1 kW the SoC moves by a fraction of a percent per minute, so the one-minute check is
  exact enough.
- 0x0061 stays at `minimal.soc` in both tariffs: one write when this is deployed, then only when the
  option changes.
  - 2026-12-09: changed by the night fallback below: 0x0061 is raised to the floor at the switch and
    lowered at the next high tariff start.
- Failsafe: when the application stops, the mode ends within `DURATION_S` and the battery discharges to
  the stored `minimal.soc`. Only the reserve is lost.

Code:

- `SolaxInverterModbusClient.vppChargeOnly(int durationS)`: the three-register block `0007 <duration>
  00A0` from 0x00A0 (FC 0x10), behind the firmware gate. The block builder is tested in
  `SolaxVppBlockTest` against `0007 003C 00A0`, the block measured on the inverter.
- `VppBatteryControl`: owner `RESERVE` and a hold method for mode 7. PV is not limited in mode 7, so it
  counts as a mode that can export and is refused where export is not allowed.
- Owner priority: `RESERVE` is the lowest. Any other owner takes the battery from it by sending its own
  command, and the reserve is refused with "`<owner>` holds the battery" meanwhile. Step 4 needs an
  order of owners anyway (negative price wins over force discharge), so it is built once for both.
- `InverterManager`: a one-minute task with the decision in a pure static function, as
  `shouldDischargeNow`. The path is chosen as for the negative price case: mode 7 where the firmware has
  VPP and export is allowed; elsewhere `applyMinBatterySoc` writes 0x0061 at the tariff edges as today.
- `getDesiredMinimalSoc()` stays the floor the manager wants (005 and the `desired_min_soc` metric use
  it). On the mode 7 path the stored `min_soc` no longer follows it; `doc/metrics.md` and the dashboard
  have to say so. `battery_owner` gets the value `RESERVE`.
- Tests without hardware: the decision function (tariff, reserve 0, floor, hysteresis), the owner
  priority, and the refusal where export is not allowed.

To settle before or while implementing:

- **Consumption of an inverter that does not sleep.** With the SoC at the stored min SoC and no PV the
  inverter goes `Idle` today. In mode 7 it stays in `RemoteControl` and its own consumption comes from
  the grid, up to 16 hours a day. Manual / Stop costs 71 W (005); mode 7 is not measured (experiment
  row 11). If it is close to that, the fallback is a hybrid: mode 7 in the day window only and 0x0061
  for the night, which is two stored writes a day instead of four.
  - ❌ 2026-12-09, decided otherwise: the hybrid by the clock is replaced by the night fallback below,
    which writes only when the inverter would stay awake for long. The awake time without PV is then at
    most 4 hours per low tariff window, so row 11 no longer decides the design; it tunes the 4 hours.
- **Mode 7 with PV running** is not measured: charging from the surplus, where the rest of the surplus
  goes, and whether the export limit holds, also at 0 W during a negative sell price (experiment row 10).
  - 2026-12-09, decided by the owner: no guard for a negative sell price, and row 10 does not hold the
    implementation back. Mode 7 runs only with the SoC at the floor or up to 2 % above it, so PV
    charges the battery first, and the hold ends as soon as the SoC is 2 % above the floor; SelfUse
    with the export limit takes over then. What is left is PV above the house load plus the battery's
    charge power (4.8 kW) for the few minutes the SoC needs for those 2 %, at home, where export is
    allowed. One case is not covered by this: a floor of 98 % or more (as with 20 + 80 now) never
    releases the hold, so a full battery would stay on mode 7 with PV running. With the low tariff at
    night only it does not come up; it needs row 10 before a low tariff window by day is used with
    such a floor.
- **Taking the battery from a running mode 7:** whether a mode 8 command replaces it at once or mode 0
  has to be sent first (experiment row 12).
  - 2026-12-09, proposed, not decided: send the new owner's mode 8 straight away, without mode 0. Only
    the owner sends commands, so once the battery changes hands nobody re-issues mode 7. If the
    inverter ignored a different mode while one runs, mode 7 would end by itself within `DURATION_S`
    and the next re-issue of mode 8 would start from no mode, which is the measured path: a delay of
    3 minutes at worst, seen as `vpp_mode` staying at 7. SolaX's table also says modes 11 and 12 end
    on "mode 0 or another mode". Production then answers row 12.
    - ✅ 2026-12-09, decided by the owner: mode 8 is sent straight away.
- **Export priority timer:** `applyBatteryMode` is skipped while an owner holds the battery, and the
  reserve can hold it for hours. Mode 7 also charges the battery first, while FeedInPriority exports
  first. The timer is off at home; decide which one wins before both are used together.
- **RAM-only on trust**, see the open points: the reserve sends up to about 960 blocks a day, with the
  same values.

### Night fallback to the stored min SoC

Added 2026-12-09 on the owner's proposal, with three refinements agreed the same day (marked below).
Not implemented; the numbers marked "proposed" are not decided.

- 2026-12-09, later: implemented, see step 8.

Mode 7 stays the primary way to hold the reserve. Where the inverter would stay awake for hours with
nothing to do, the application writes the floor to 0x0061 as it does today and lets the inverter sleep.

- **Condition,** checked with the one-minute decision. All three hold:
  - the reserve holds the battery with mode 7. The owner's wording was "the SoC falls to
    `minimal.soc + reserve`"; with the hysteresis that is the same, and it needs no second threshold
    (refinement);
  - PV power has been below 50 W (proposed) for more than 15 minutes. "PV at zero" is a small
    threshold, not exactly 0 W (refinement);
    - ❌ 2026-12-09, decided by the owner: no threshold, PV power has to read exactly 0 W. With any PV
      left it may come up (a slow, overcast dawn), and the write only pays off when the inverter
      sleeps, which it does without PV only. The 50 W was a guard against a night reading that is not
      exactly 0, which nobody has seen. If the reading does not reach 0 at night, the fallback never
      switches and the reserve stays on mode 7: check `pv1_w` of a night in `home-inverter` before
      relying on it;
    - 2026-12-09, checked in InfluxDB (`home-inverter`, 2026-10-17 to 2026-12-09, 76 502 minutes):
      - At night the reading is exactly 0 W: all 19 082 minutes between 22:00 and 4:00, and `pv2_w`
        is always 0. Exact zero works; the guard was not needed.
      - The power reading has no slow ramp: the smallest value above zero is 21 W, and only 67 minutes
        are at 1–50 W. A 50 W threshold and exact 0 W give the same runs.
      - 0 W is not darkness. On an overcast day the awake inverter reads 0 W for hours with 150–770 V
        on the string (2026-12-08, 11:11–12:20 and the afternoon). An awake inverter read 0 W for 15
        minutes or more between 8:00 and 15:00 on 11 of 53 days; inside 11:00–13:00, where the
        condition would switch, on one (12-08).
      - The string voltage `pv1_v` tells night from a dark day. Awake between 21:00 and 5:00 it is 0 V
        in all but 2 of 10 416 minutes, and by day "0 W and 0 V for 15 minutes" never happened while
        awake. In these weeks it reaches 0 V at 16:50 (median).
      - In `Idle` the inverter reports 0 V and 0 W whatever the light (2026-11-27: `Idle` all day), so
        the reading says something only while the inverter is awake, which it is while mode 7 holds.
      - Proposed, not decided: the condition is PV power 0 W and string voltage 0 V for more than 15
        minutes;
        - ✅ 2026-12-09, decided by the owner: the condition is PV power 0 W (`pv1_w + pv2_w`) and
          string voltage 0 V (`pv1_v`, and `pv2_v` where a second string is connected) for more than
          15 minutes;
  - the next high tariff starts in more than 4 hours.
- **Switch:** write `minimal.soc + reserve` to 0x0061 first, then release the owner (mode 0), so the
  battery does not discharge in between. With the SoC at or below the stored min SoC the inverter goes
  `Idle` at once after mode 0 (measured 2026-11-11). With the SoC inside the hysteresis band SelfUse
  discharges to the floor first.
- **No way back to mode 7** (refinement). The stored value stays until the next high tariff starts,
  where `applyMinBatterySoc(true)` writes `minimal.soc` as today. If PV comes up earlier, the inverter
  wakes by itself, and SelfUse with the min SoC at the floor acts as mode 7 would. The reserve does not
  ask for the battery while the stored min SoC is at the floor.
  - 2026-12-09, from InfluxDB: the inverter does wake by itself. On 25 mornings between 2026-10-18 and
    2026-12-08 it went from `Idle` to `Normal` with the stored min SoC unchanged and the SoC at or
    below it, the string voltage above 400 V; on 6 of them before any PV power was reported.

What it gives:

- The awake time without PV is at most 4 hours per low tariff window. At the 71 W of Manual / Stop that
  is under 0.3 kWh; the real number is experiment row 11.
- Never more stored writes than today: at most two per low tariff window, up at the switch and down at
  the high tariff start. With the two high tariff windows at home (009) that is typically 2 a day
  instead of 4, about 14 600 in 20 years instead of 29 000: the day window stays on mode 7, while a
  winter night switches almost at once, because PV has been at zero for hours. An overcast winter day
  can still reach 4.
  - 2026-12-09, from `min_soc` in InfluxDB: the two windows are gone. Since 2026-12-03 the stored min
    SoC changes twice a day, down at 7:00 and up between 21:30 and 23:00 (20 ↔ 100 since 12-06), so
    the low tariff is the night only. There the fallback saves a write pair only on a night when
    nothing has to be held with more than 4 hours to go: the battery is already at `minimal.soc` at
    the start of the low tariff (the inverter sleeps, the reserve has nothing to hold) and no force
    charge fills it before about 3:00. On the other nights it writes the same two values as today.
    With these settings the saving in winter is small; the 4 hour limit decides it, and that is
    experiment row 11 again (the consumption of an inverter held awake all night).
- At night the force charge of 005 finds what it has today: the stored min SoC is its target and the
  inverter sleeps between the slots.
- On the stored path the reserve survives an application outage; on the mode 7 path it is lost within
  `DURATION_S`, as above.

What it does not give:

- Both paths stay in the code, with `reassertMinBatterySoc` for the dropped writes of the stored one,
  and the switch between them comes on top.
- Experiment rows 10 and 12 are still needed: by day mode 7 runs with PV.
- At a high tariff start that follows the stored path the inverter wakes in about 5 minutes, as today;
  after mode 7 SelfUse takes over within about 10 s.

Code, on top of the list above:

- The decision function also takes how long PV has been below the threshold and the time to
  `highTariffScheduler.nextIntervalStart`, and returns one of: nothing, hold with mode 7, switch to the
  stored min SoC.
- `applyMinBatterySoc(false)` no longer writes at the end of the high tariff on the mode 7 path. The
  switch sets `targetMinSoc` to the floor, so `reassertMinBatterySoc` covers its write as well.
- Tests without hardware: PV below the threshold for less and for more than 15 minutes, the 4 hour
  edge, the order of the write and the release, and no return to mode 7 before the high tariff.
- 2026-12-09, decided by the owner: the 4 hours are a constructor parameter set in `PiConfigurator`,
  like the battery capacity, not an option. No option switches the reserve back to the 0x0061 writes
  either: at home a new deploy costs nothing.

To settle while implementing:

- How the stored path is recognized after a restart and after a changed option. Proposed: from the
  inverter, outside the high tariff a stored min SoC equal to the floor means the stored path; nothing
  is persisted. The PV timer starts anew, which delays a switch by 15 minutes at most.
  - ✅ 2026-12-09: done as proposed, in one place only: `HighTariffReserve.usesStoredMinSoc`, asked by
    `applyMinBatterySoc(false)` (application start, saved options, end of the high tariff). The
    one-minute tick does not look at the stored value: a min SoC set to the floor by hand would
    otherwise switch the reserve off while the 15-minute re-assert writes the minimal SoC back. While
    the stored path lasts, a changed reserve or minimal SoC is written as the new floor.
- No high tariff range configured (`nextIntervalStart` returns null): the reserve then applies all day
  and "more than 4 hours" has no meaning.
  - ✅ 2026-12-09: without high tariff times the condition counts as met, so the first dark quarter of
    an hour stores the floor and it stays stored, which is what the old code did there.

### Metrics and status

The mode the inverter itself reports (0x0100) is already there: `vpp_mode` in `home-inverter`, a
"VPP mode" row in the "Modes and decisions" panel of the `home-energy` dashboard, `vppMode` in the
`InverterHandler` status, and in the UI an icon on the inverter item and a "Remote control" row in the
dialog.

The owner is the string field `battery_owner` (`NONE`, `FORCE_DISCHARGE`) in `home-inverter-manager`,
with a "Battery owner" row in the same panel; `force_discharge` stays as a bool derived from it for the
existing row. The `InverterHandler` status has `batteryOwner`, and `refusedOwner` with `refusal` (both
null when nothing is refused); the dialog shows a "Battery held by" row and, while a feature is refused,
a "<feature> cannot run" row with the reason. The refusal reason is in the dialog and the log only, not
in the metrics. `inverter_off_negative_price` still reports the option, not a state; it becomes derived
from the owner with the negative price case (step 4).

## Experiment on the real inverter

Run by the owner with `SolaxVppExperimentTest` (HW-touching, never run automatically), one test method
per step. The night part was done on 2026-11-11 from SelfUse / `Normal` without PV; the measured values
are in `doc/inverter/solax_vpp_protocol.md`, section "Verified on the home inverter".

The local `cfg/app.properties` on the development machine holds an invalid `inverter.ip` on purpose, so
that the application started from a debugger does not write to the inverter. For a run the owner sets
the real address and puts the invalid one back afterwards; it is not a typo to fix.

| Step | Question | Result |
| --- | --- | --- |
| 1 | Snapshot before any write | unlocked, `VPPExitIdleEn` disabled, status block 0x0100–0x0121 readable |
| 2 | Mode 8 charge: accepted, battery charging, 0x0100 = 8, stored settings unchanged? | yes to all; the run mode reads 20 meanwhile |
| 3 | Does the mode end by itself after the duration? | yes, 5–15 s after it |
| 4 | Does a re-issued command restart the duration, does the battery power dip? | it restarts, no dip |
| 5 | Mode 0 while a mode runs | back in the stored mode within about 5 s |
| 6 | Mode 8 discharge: does it stop at min SoC? | **no**, it discharges below it |
| 6 | Is a `PvWTarget` above the PV peak accepted? | yes (30 kW) |
| 6 | Does `ExportControl_User_Limit` cap the export? | **yes** (2026-11-12, `testStep6ExportLimit`): 4 kW discharge, feed-in 3.47 kW → 1.0 kW within 3–5 s of the limit lowered to 1 kW, by a lower battery power. Without PV and with a limit above 0 only |
| 6 | Is PV really not limited by a high `PvWTarget`? | **open**; needs PV |
| 7 | Mode 8 with `PvWTarget = 0` by day: PV off, battery charging from the grid, how fast PV goes down and comes back, what happens at SoC 100 % | **open**; needs PV |
| 8 | Mode 4 through 0x00A0 | works |
| 9 | For 005: register offsets of modes 5–7 | as in SolaX's tables (duration at 0xA1) |
| 9 | For 005: a charge command while `Idle` | **wakes it** with `VPPExitIdleEn` enabled (2026-12-02, `testStep9WakeFromIdleWithExitIdleEn`): `Idle` → `Waiting` 16 s → `Checking` 28 s (0x0100 = 8 already) → `RemoteControl` and charging 2 kW 329 s after the first command, re-issued every minute with 180 s. As long as the stored path (330 s). `VPPExitIdleEn` alone did not wake it in 30 s. Whether a command wakes it with the flag disabled is not measured |
| 10 | For step 8: mode 7 by day with PV: is the battery charged from the surplus, where does the rest go, does `ExportControl_User_Limit` hold, also at 0 W? | **open** (added 2026-12-01); needs PV. 2026-12-09: by the owner's decision it does not hold step 8 back; it is needed before a floor of 98 % or more meets a low tariff window by day |
| 11 | For step 8: the inverter's own consumption while held in mode 7 at night without PV. Proposed: hold mode 7 for 10–15 min and read the inverter AC power (`grid_w` in `home-inverter`), which should be negative by that consumption with the battery at 0 W; if it is not readable there, compare the grid import with a night in `Idle` | **open** (added 2026-12-01). The 60 s mode 7 run of 2026-11-11 recorded only "battery 0 W, the house runs from the grid". 2026-12-02: `testStep11ChargeOnlySelfConsumption` written (3 min baseline, then mode 7 for 15 min re-issued every minute with 180 s, only samples with 0x0100 = 7 and run mode `RemoteControl` count, `RESULT:` = −(AC + battery)). The run at 21:17 was refused: `Idle`, SoC 26 % below the stored min SoC 50 %. Seen meanwhile: in `Idle` the inverter reports AC 0 W and battery 0 W, so its consumption there shows only in the grid meter. Needs an evening in `Normal` with the SoC above min SoC, outside a tariff edge. 2026-12-09: with the night fallback the row no longer decides the design; it tunes the 4 hour limit, and needs the consumption in `Idle` from the grid meter to compare with |
| 12 | For step 8 and step 4: a mode 8 command sent while mode 7 runs: replaced at once, or is mode 0 needed first? | **open** (added 2026-12-01). 2026-12-09: no test method; by the owner's decision mode 8 is sent straight over mode 7 and production answers the row: `vpp_mode` goes from 7 to 8 within seconds, or stays at 7 for up to 3 minutes |

The export limit row of step 6 says the manager need not limit the battery target itself; it does so
anyway, as a second guard. Step 7 comes before the negative price case is implemented.

Firmware: ARM 1.54 / DSP 1.56 (SolaX Cloud "ARM IC" / "DSP IC"); the new 0x00A0 protocol needs ARM
≥ 1.45 on X3-Hybrid-G4.

The legacy 0x007C protocol is a fallback for force discharge only: it has no mode 8, and its modes 4–7
run a fixed 10 minutes and then switch to VPP mode 6 instead of the stored work mode, so they must be
re-issued within 10 minutes and always ended with mode 0.

## Open points

- **RAM-only is taken on trust:** it comes from the Home Assistant documentation, SolaX's article does not
  mention EEPROM, and the device offers no way to check it.
  - 2026-12-01: the reserve on mode 7 (step 8) raises the stake: up to about 960 blocks a day instead of
    a few discharge slots. The re-issued blocks carry the same values, and ★ registers are written to
    EEPROM on change, so even a wrong RAM claim would cost one change per start and end of a hold.
- **Negative price completeness:** `IntervalPrice.price()` is spot with VAT plus `distributionFee`. Grid
  charging during negative prices is only a gain if every per-kWh charge is in `distributionFee`. Check
  the configured fee against an invoice before enabling mode 8 charging; the current turn-off relies on
  the same assumption.
- **Import limit:** mode 8 charging adds ~4.8 kW to the house load; check against the main breaker.
  - ✅ 2026-12-08, decided by the owner: the main breakers are 3 × 25 A, enough for the house load on
    top of the 4.8 kW battery charge; the import limit is not considered.
- **Start from `Idle`:** decided not to wake the inverter.
  - 2026-12-02: measured (experiment row 9). With `VPPExitIdleEn` enabled a mode 8 charge command wakes
    the inverter and charges after 329 s, with no stored write per block. The flag was written once
    (0x00F4 ★) and stays enabled. The refusal of an `Idle` inverter in `VppBatteryControl` is unchanged;
    waking is a decision for 005 / the owner.
  - 2026-12-08, decided by the owner for 005: the force charge wakes the inverter, as the only owner
    allowed to (`FORCE_CHARGE`, only with `VPPExitIdleEn` read as 1). Every other owner is still
    refused while `Idle`.
  - Original note: The inverter sleeps only
  when the SoC is below the stored min SoC, and force discharge wants the SoC above
  `forceDischargeMinimalSoc`, so both hold only with the stored min SoC above that floor: a min SoC set
  to 100 % by hand, or the `HOLD` state of 005, which is planned for cheap hours. Force discharge is
  refused then (see the leftovers section). If it is needed later: a Manual / ForceCharge write and a
  lowered min SoC wake the inverter in about 5 minutes (see 005) at two stored writes per block; whether
  a VPP command does, with `VPPExitIdleEn` (write 0x00F4 ★, now disabled) enabled or not, is the open
  experiment row.
- **Deployments:** `PiPeConfigurator` has no export (`hardMaxExportPower = 0`) and no battery parameters
  for force discharge; the negative price behavior there must stay as it is or be configurable. Export
  itself is closed there, see "Deployments without export" (2026-11-12).
  - 2026-11-13, decided by the owner: the firmware decides, not the deployment and not an option.
    With VPP the negative price case runs as mode 8; mode 8 with PV off and the battery charging or idle
    is allowed without export (`testNoExportAllowsChargingWithPvOff`). Without VPP the inverter is
    turned off through 0x001C as today (see step 4). The firmware version of the second deployment is
    not known.

## Implementation steps

1. Experiment (above), results recorded in `doc/inverter/solax_vpp_protocol.md`. Night part done; the
   open rows remain.
2. Client layer: `ModbusClient.writeMultipleRegisterValues`, the mode 8 block builder with its layout
   test (`SolaxVppBlockTest`), `vppPvBattery` and `vppDisable` with the firmware gate, `getVppMode()`
   and the run mode 20, shown in the metrics, Grafana and the UI. Done.
3. Owner enum (`VppBatteryControl`); force discharge on mode 8 with the SoC floor and the battery target
   limited to `hardMaxExportPower − PV power`; leftovers of the old control; startup cleanup of a running
   VPP mode; tests (`VppBatteryControlTest`, `ForceDischargeTest`). Done, not yet run against the
   inverter.
4. Negative price on mode 8 in a one-minute task, with the old turn-off kept behind an option until the
   first real negative day is checked. Needs step 7 of the experiment first.
   - 2026-11-13, decided by the owner: ❌ no option for the old turn-off. A negative day can be months
     away and the option would be dead code until then. Step 7 of the experiment measures what mode 8
     does with `PvWTarget = 0`; the price condition does not need the inverter and is covered by unit
     tests. Once step 7 confirms it, mode 8 replaces the turn-off at once where the firmware has VPP.
   - 2026-11-13, decided by the owner: a firmware without VPP (`isVppSupported()` false) keeps the
     turn-off through 0x001C, so that code stays, chosen by the firmware. It must not write 0x001C more
     than needed. Today `setInverterOn(true)` is written every 15 minutes whenever the inverter is not
     running and the price is not negative, that is all night in `Idle`.
   - ✅ Proposed 2026-11-13, decided and done the same day (see below): write `setInverterOn(true)`
     only in the `Waiting` run mode, which is what
     a turned-off inverter reports (`SolaxInverterModbusClientTest.testSetSystemOff` waits for it); the
     spec has no read register for `SystemON_OFF`, so the stored value cannot be compared. It needs no
     state, so an application restart inside a negative window still turns the inverter back on, and a
     lost write is repeated at the next quarter of an hour. That leaves one write per turn-off and one
     per turn-on. Also closes finding 8 of 007 (`Mode.Unknown` no longer triggers a write). To check
     first: that a turned-off inverter stays in `Waiting` for the whole window, also after sunset, and
     does not go to `Idle`; the run mode of a past negative day is in the metrics. This can be done
     now, before step 7 of the experiment.
   - 2026-11-13, InfluxDB checked (`home-price`, `home-inverter`, `home-inverter-manager`, data from
     2026-10-17): no interval with a negative buy price, the lowest is 3.33 CZK/kWh, so what a
     turned-off inverter reports over a whole window is still not known. The option is on at home
     in every sample. The inverter was not running for about 6760 minutes (`Idle` 6602, `Checking` 155,
     `Waiting` 6), which is about 450 writes of `setInverterOn(true)` in four weeks. `Waiting` by itself
     shows only as a single one-minute sample when the inverter wakes from `Idle`, before `Checking`
     (6 times, none at a quarter of an hour), so the `Waiting` condition would leave almost no write
     outside a negative window.
   - 2026-11-13, application logs on the Pi checked (2026-08-15 to today, the price and the run mode
     are logged at every 15-minute check): the lowest buy price is 1.03 CZK/kWh and
     `setInverterOn(false)` was never written, so the logs do not show a turned-off inverter either.
     `setInverterOn(true)` was written 823 times: 810 in `Idle`, 12 in `Checking`, 1 in `Waiting`. With
     the `Waiting` condition it would have been one write in three months. Whether a turned-off
     inverter stays in `Waiting` can only be seen by turning it off (`testSetSystemOff`, two writes of
     0x001C) and watching the run mode for a few hours, or on the next negative day.
   - ✅ 2026-11-13, decided by the owner and done: turned on only from `Waiting`, with no further
     safeguard (`InverterManager.getInverterOnWrite`, tested in `ForceDischargeTest`). Accepted risk: if
     a turned-off inverter leaves `Waiting` during a long window, it is not turned back on; that will
     show as an inverter that stays off after a negative price, and is fixed then. Not run against the
     inverter. The change is independent of the rest of step 4, which still waits for step 7 of the
     experiment.
5. Metrics, `InverterHandler` status and `doc/metrics.md`. Done (2026-11-12): `battery_owner` in the
   metrics and Grafana, the owner and the refusal reason in the status and the dialog. Not seen in a
   browser, dashboard not pushed.
6. ✅ Inverter documentation section on VPP ownership (new `doc/inverter.md` or similar), referenced from
   `CLAUDE.md`.
   - 2026-11-13: done as `doc/inverter.md`, a general inverter page rather than one section: classes,
     stored settings vs. VPP, firmware gate, owner and refusals, failsafe, force discharge, the
     15-minute features, status and metrics, log lines, tests. Referenced from `CLAUDE.md`. The
     negative price case is described as it is today; the page needs an update with step 4.
7. Manual verification by the owner on the real inverter.
8. ⏳ High tariff reserve on VPP mode 7 instead of the 0x0061 writes (added 2026-12-01, design in "High
   tariff reserve on mode 7"). Not started.
   - 2026-12-09: the code, the tests and the documentation are done, not deployed.
     Open: the deploy and a look at the first nights (the log lines `High tariff reserve: …`, `vpp_mode`
     7 and `battery_owner` `RESERVE` in InfluxDB, a mode 8 command over a running mode 7), and
     experiment rows 10 and 11.
   - 2026-12-09 23:15: committed as `cbd88ec` and deployed to the Pi with `deploy-pi.sh`. The start is
     clean: the `ERROR` lines of the new log are of the kinds earlier starts have (nodes not answering
     `MSG_GetBuildTimeRequest`, `Read failed`, Robonect). At the start the low tariff was on with the
     stored min SoC at 100 %, the floor, so the application logged `High tariff reserve: the stored min
     SoC 100 % is the floor, kept until the next high tariff` and wrote nothing.
   - 2026-12-09: the statement "the low tariff is the night only" (in "Night fallback to the stored min
     SoC" and in the owner's decision on the negative sell price) does not hold for the times on the Pi
     today, `13:15-21:30;7:00-9:00`: there is a low tariff window by day, 9:00–13:15. With the floor at
     100 % the hold never ends by the SoC, so from 2026-12-10 mode 7 runs there every day with PV: the
     case left uncovered by that decision. Not changed, the owner's decision stands; to watch on the
     first sunny day: `feed_in_w` and `battery_w` against `pv1_w` while `vpp_mode` is 7, also at a
     negative sell price (export limit 0). That is experiment row 10 measured by production.
   - 2026-12-10 09:05, first check after the deploy: mode 7 has not run yet. The owner changed the high
     tariff times to `7:00-20:30` at 23:20 on 2026-12-09, so there is no low tariff window by day and
     the note above about 9:00–13:15 no longer applies. The night ran on the stored path taken over at
     the start (min SoC 100 %, the inverter `Idle`); the force charge woke it and charged 1:45–2:00 and
     3:30–5:09 up to 100 % with the owner `FORCE_CHARGE`, as before the change. At 7:00 the min SoC was
     written to 20 % and held. No `ERROR` line from the inverter code. With these times an awake
     inverter gets the floor stored in the first minute after 20:30 (dark for hours, 10.5 hours to the
     high tariff), so mode 7 runs only after a force charge that wakes a sleeping inverter later than
     3:00, and the stored writes stay at two a day.
   - ⏳ Experiment rows 10–12 with new methods in `SolaxVppExperimentTest`, run by the owner. Row 10
     shares a PV day with step 7 of the experiment. Row 11 decides between mode 7 all day and the
     hybrid (mode 7 by day, 0x0061 at night).
     - 2026-12-02: row 11 written (`testStep11ChargeOnlySelfConsumption`, samples now log `ac` and
       `eps`); not measured yet, see the row. Rows 10 and 12 have no method.
     - 2026-12-09: row 11 no longer decides anything: the hybrid by the clock is replaced by the night
       fallback, and the row only tunes its 4 hour limit. Rows 10 and 12 still come before the reserve
       is switched on.
     - ❌ 2026-12-09, decided by the owner: the rows do not come before the reserve. Row 10 does not
       hold the implementation back, row 12 has no method and is answered by production. Rows 10 and
       11 stay open as measurements.
   - ✅ Client: `vppChargeOnly` with the block layout test.
     - 2026-12-09: `vppChargeOnly(durationS)` and `buildVppChargeOnlyBlock`; `SolaxVppBlockTest` checks
       `0007 003C 00A0` and the duration range.
   - ✅ `VppBatteryControl`: owner `RESERVE`, the mode 7 hold, the order of owners (shared with step 4).
     - 2026-12-09: `holdChargeOnly(owner, state)` counts as a mode that can export. The order is one
       rule for now: every owner takes the battery from `RESERVE`, with its command sent straight over
       mode 7. The order between the other owners is left to step 4.
   - ✅ `InverterManager`: the one-minute decision with hysteresis; 0x0061 kept at `minimal.soc` on the
     mode 7 path and written at the tariff edges elsewhere (no VPP, or no export).
     - 2026-12-09: the decision is in the new class `HighTariffReserve` (`tick`, static `decide`), as
       `ForceCharge` is, and `InverterManager.manageBattery` calls it last, after the force discharge
       and the force charge. `applyMinBatterySoc` asks it which value the low tariff stores
       (`usesStoredMinSoc`, static `getTariffMinSoc`). The tick and the tariff edge share the lock of
       the min SoC writes, because both fire in the same second at an edge.
     - Differences from the design: the reserve does not ask for the battery while another owner holds
       it, so no "`<owner>` holds the battery" refusal is reported for it (a charge or a discharge is
       not a fault of the reserve). An inverter that does not run is left alone without a refusal. No
       `applyCallback` of the export priority timer after the reserve releases; the 15-minute cycle
       writes the work mode.
   - ✅ `InverterManager`: the night fallback (added 2026-12-09, design in "Night fallback to the stored
     min SoC"): the switch to the stored min SoC without PV and with more than 4 hours to the high
     tariff, the write before the release, no return to mode 7.
     - 2026-12-09: in `HighTariffReserve`; the 4 hours are `reserveFallbackHours`, the new constructor
       parameter of `InverterManager` (`PiConfigurator` 4, `PiPeConfigurator` 0, unused there). "The
       reserve holds" is taken as "the SoC is at the floor": an awake inverter that meets the other two
       conditions gets the floor stored at once, without a minute of mode 7 first. The darkness is
       timed from every tick, also in the high tariff and while another owner holds the battery. The
       switch makes the floor the target of `reassertMinBatterySoc`.
   - ✅ Tests without hardware, including the deployment without export.
     - 2026-12-09: `HighTariffReserveTest` (the decision, the darkness, minute-by-minute runs: floor
       and hysteresis, the high tariff, the switch and its order, no return to mode 7, the 4 hour
       edge, a dark day, a sleeping and a stopped inverter, the other owners, no export, no VPP, a
       restart on the stored path), new cases in `VppBatteryControlTest`, `SolaxVppBlockTest` and
       `IntervalSchedulerTest` (`contains`). Run together with `ForceChargeTest` and
       `MinSocReassertTest`: 83 tests pass. `InverterManagerTest` and the other tests that write to the
       inverter were not run; `applyMinBatterySoc` itself is covered only through the two functions it
       calls.
   - ✅ `battery_owner = RESERVE` in the metrics, the dashboard and the dialog; `doc/inverter.md` and
     `doc/metrics.md`.
     - 2026-12-09: the metric takes the owner's name as it is. `grafana/home-energy.json` maps
       `RESERVE` ("Reserve") and `FORCE_CHARGE` ("Force charge"), which was missing; the dashboard has
       to be imported again. The dialog shows "High tariff reserve" in "Battery held by".
   - Step 7 (manual verification) covers this step too.

## Current state (2026-11-12)

Steps 1 (night part), 2, 3 and 5 are committed on the branch `sunCalculator`, not pushed. The export
guards for deployments without export ("Deployments without export") are done on top of them. The build
and the hardware-free tests pass. Force discharge through VPP has not run on the inverter, and the feature is
disabled in the configuration (`inverter.manager.force.discharge=false`), so deploying changes nothing
by itself.

Next:

- ✅ Step 5: `battery_owner` in `home-inverter-manager`, the owner and the refusal reason in the
  `InverterHandler` status and the inverter dialog (2026-11-12).
- The day part of the experiment needs PV and the owner's permission for every run:
  `testStep7PvOffGridCharge` and `testStep6PvTargetAbovePeak`. Step 4 waits for it.
- ✅ The export limit row of step 6: `testStep6ExportLimit` run on 2026-11-12 at 22:50, result in the
  experiment table and in `doc/inverter/solax_vpp_protocol.md`. The stored limit was read back as
  8500 W afterwards. It discharges 4 kW in mode 8 with the stored limit untouched, lowers
  the limit to 1 kW, compares the mean feed-in of the two phases and logs a `RESULT:` line. It costs two
  stored writes of 0x0042 and about 0.25 kWh from the battery. The application rewrites 0x0042 at every
  quarter of an hour, so the test starts only 30 s to 9 min after one, and it refuses to start outside
  the `Normal` run mode, below SoC 30 % or with the stored limit below 4 kW. With a feed-in below 2 kW
  in the first phase (house load too high) it ends before any stored write.

- 2026-11-13: the code review of the branch is in `_007-vpp-force-discharge-review-findings.md`. Finding 1
  (export not capped when PV rises) is decided as no change, see "Scope"; the other ten are
  open.
- 2026-11-13: findings 3, 5 and 10 are decided otherwise, by removing code: the
  cleanup of a stored Manual / ForceDischarge, see "Leftovers of the old control", and the startup
  cleanup of a running VPP mode, see "Duration and refresh". Both were part of step 3.
- 2026-11-13: step 4 is changed by the owner: where the firmware has VPP, the negative price turn-off
  is replaced by mode 8 in one go once step 7 of the experiment is done, with no option for the old
  turn-off and no wait for a negative day. A firmware without VPP keeps the turn-off through 0x001C.
- 2026-11-13: the turn-off writes `setInverterOn(true)` only from `Waiting` now, instead of every
  15 minutes while the inverter is not running (823 writes in three months of logs). Not run
  against the inverter. Closes finding 8 of 007.
- 2026-11-13: the code review (007) is closed: findings 8 and 11 fixed, the other nine decided
  otherwise, see there.
- 2026-11-13: step 6 done (`doc/inverter.md`); the work and manual mode getters no longer throw on
  an unknown code; 005 has the two findings of the experiment. Left: the day part of the experiment
  (step 7 there), then step 4, and step 7 of this plan.
- 2026-12-01: scope extended by the owner with step 8, the high tariff reserve on VPP mode 7. The
  reserve is in use at home now and writes 0x0061 four times a day (009). Nothing is implemented yet;
  three rows (10–12) are added to the experiment.
- 2026-12-02 21:52–22:00: experiment row 9 run with `testStep9WakeFromIdleWithExitIdleEn`. Wrote
  `VPPExitIdleEn = 1` (read back 1), then mode 8 charging 2 kW every minute: the inverter woke and
  charged after 329 s, held ~70 s, mode 0, back in `Normal` with the battery at 0 W. SoC 26 → 27 %,
  ~0.04 kWh from the grid. The flag stays enabled. `TARIFF_EDGES` in the test now holds the Pi's edges
  (07:00, 11:00, 17:00, 21:00 from 009) instead of the local `7:00-22:01`.
- 2026-12-02: the test for experiment row 11 is written and compiles. Its start checks refused the
  first run (inverter `Idle` at SoC 26 %, stored min SoC 50 %, which is not the `minimal.soc` of the
  local configuration). The running application cannot disturb it unnoticed: with force discharge off
  and reserve 0 nothing in it sends a VPP command, and the test fails as soon as mode 7 stops running
  (e.g. the negative price turn-off at a quarter of an hour).
- 2026-12-09: the design of step 8 is extended on the owner's proposal with the night fallback to the
  stored min SoC (mode 7 primary; 0x0061 raised when the reserve holds, PV has been at zero for more
  than 15 minutes and the high tariff is more than 4 hours away), with three refinements: no return to
  mode 7 before the high tariff, "the reserve holds" instead of a second SoC threshold, and a small PV
  threshold instead of 0 W. Design only, no code.
  - 2026-12-09, later: the third refinement is dropped by the owner, PV has to read exactly 0 W. Where
    the section says "below the threshold", the threshold is 0 W.
  - 2026-12-09, later: the PV readings of 53 days in InfluxDB are checked. The night reads exactly
    0 W, but 0 W by day is not darkness; the string voltage is. Proposed, not decided: the condition
    asks for 0 W and 0 V. The same data confirm that an `Idle` inverter wakes by itself on PV.
  - 2026-12-09, later: the owner decided for 0 W and 0 V. `min_soc` in InfluxDB shows one high tariff
    window a day since 2026-12-03, so the low tariff is the night only and the fallback with its
    4 hour limit saves few writes there; see "What it gives".
- 2026-12-09, later: the open decisions of step 8 are closed by the owner (no guard for a negative
  sell price, mode 8 straight over mode 7, no option back to the 0x0061 writes, the 4 hours in
  `PiConfigurator`) and step 8 is implemented, see there. Not deployed.

Loose ends:

- `grafana/home-energy.json` has the "VPP mode" and "Battery owner" rows, but the dashboard is not
  pushed to Grafana (`script/grafana_dashboards.py push`).
- The UI changes (icon on the inverter item, the "Remote control", "Battery held by" and
  "<feature> cannot run" rows in the dialog, the settings hidden without export) were not seen in a
  browser.
- ✅ `SolaxInverterModbusClient.State.getBatteryMode()` and `getManualMode()` index the enum by the register
  value; a work mode code above 3 (PeakShaving, TOU) would throw. `getMode()` was fixed the same way in
  this work.
  - 2026-11-13: fixed. Both map the register by code (`BatteryMode.fromCode`, `ManualMode.fromCode`),
    `BatteryMode` has `PeakShaving` and `TOU` from the spec, and any other code is `Unknown` with one
    warning in the log. `setBatteryMode` / `setManualMode` write the code, not the ordinal, and refuse
    `Unknown`. Tested in `InverterStateModeTest`.
- The firmware gate checks the ARM version only, not the inverter model. The model of the inverter in
  the second deployment is not known.
- ✅ 005 does not have two findings of the experiment yet: `VPPExitIdleEn` is disabled, and VPP modes 5–7
  take the duration at 0x00A1 as in SolaX's tables.
  - 2026-11-13: added to 005 as "Findings of the VPP experiment (006)", with a status line on the
    Remote Power Control alternative there.
- The application log on the Pi from the experiment night (2026-11-11 23:35 to 2026-11-12 00:23) was
  not read. The version running then could not map the run mode 20.
- In `SolaxVppExperimentTest`, `testStep9ChargeOnlyExampleLayout` was left out on purpose (the table
  layout was confirmed), and `PV_NO_LIMIT_W = 10_000` is a guess, the PV peak power is not in the
  repository.
