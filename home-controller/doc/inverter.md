# Inverter (Solax X3-Hybrid G4)

How the controller drives the Solax inverter and its battery: the classes, the two ways of writing to the
inverter (stored settings and VPP modes), which feature may hold the battery, the failsafe, and how to
read the inverter lines in the log. The design and its history are in
`doc/todo/006-inverter-control-via-vpp.md`; the register maps are in `doc/inverter/`.

## Classes

| Class | Role |
| --- | --- |
| `SolaxInverterModbusClient` | Modbus TCP client. Reads the state (`getState()`), writes stored settings, sends VPP mode 8 (`vppPvBattery`) and ends a VPP mode (`vppDisable`). |
| `InverterState` | Read-only snapshot; `Mode` (run mode), `BatteryMode` (stored work mode), `ManualMode`, `PgridBias`. Unknown register codes map to `Unknown` instead of throwing. |
| `InverterManager` | The decisions: high tariff reserve, export limit, negative price turn-off, export priority timer, force discharge, force charge. |
| `ForceCharge`, `ForceChargePlanner` | The one-shot force charge from the grid and its slot choice, see "Force charge" below. |
| `VppBatteryControl` | Sends the VPP commands for the manager and remembers which feature holds the battery. |
| `InverterHandler` (app) | REST status and actions for the inverter dialog (`inverterItem.js`). |
| `InverterMetrics` | `home-inverter` and `home-inverter-manager` in InfluxDB, see `doc/metrics.md`. |

Registers: `doc/inverter/solax_modbus_spec_3.34.md` (read and write maps are separate, see `CLAUDE.md`)
and `doc/inverter/solax_vpp_protocol.md` (VPP blocks, written with FC 0x10 only).

## Two ways of writing

**Stored settings** (FC 0x06, registers marked ★ in the spec go to EEPROM on change): work mode 0x001F,
manual mode 0x0020, on/off 0x001C, min SoC 0x0061, export limit 0x0042, Pgrid bias 0x008D. They stay
until written again, also when the application stops. EEPROM endurance is not published, so they are for
settings that change a few times a day at most. The min SoC, the export limit and the work mode are
compared with the read value and written only on change; the on/off switch has no read register, so the
turn-off decides from the run mode.

**VPP modes** (FC 0x10 block at 0x00A0, held in RAM according to the Home Assistant integration, which
cannot be checked on the device): a mode command with a duration. When the duration runs out the
inverter returns to its stored work mode by itself, 5–15 s after it and without a `Checking` phase. The
stored settings are not changed. Only mode 8 (PV and battery controlled individually) and mode 0 (end)
are used.

- `vppPvBattery(pvLimitW, batteryW, durationS)`: `batteryW` is **positive for discharge**, negative for
  charge. The metrics have it the other way round (`battery_w` is +charge).
- `pvLimitW = VppBatteryControl.PV_UNLIMITED_W` (30 kW) leaves PV unlimited; 0 turns PV off.
- There is no generic "write a VPP block" method: in the FC 0x06 map 0x007C and 0x00A0 are unrelated
  stored settings, so a VPP block must never go through `writeSingleRegisterValue`.

## Firmware gate

The new VPP protocol needs ARM firmware 1.45 or newer on X3-Hybrid-G4 (the home inverter has ARM 1.54 /
DSP 1.56). `isVppSupported()` reads the ARM version (holding 0x0080 / 0x0083); other models are not told
apart. Without VPP:

- `vppPvBattery` and `vppDisable` throw `UnsupportedOperationException` before any write;
- the VPP status register (input 0x0100) is not polled, because an inverter without it may reject the
  whole read, and `getVppMode()` is 0. With VPP, polling it is given up after three failed attempts;
- force discharge never starts (there is no fallback to Manual / ForceDischarge);
- force charge is not available and its group is not in the inverter dialog;
- the negative price turn-off through 0x001C stays as it is.

## Who holds the battery

`VppBatteryControl.Owner` says which feature runs a VPP mode: `NONE` (the stored work mode applies),
`FORCE_DISCHARGE` or `FORCE_CHARGE`. More owners will come: `NEGATIVE_PRICE` (negative buy price on mode 8,
step 4 of 006).

- One owner at a time. Another feature is refused with "`<owner>` holds the battery".
- While an owner holds the battery, the export priority timer (`applyBatteryMode`) does not write the work
  mode. When the owner releases it, the manager calls `exportPriorityScheduler.applyCallback()`, so the
  work mode the timer wants is written then.
- The owner re-issues its command every minute while it still wants the battery
  (`hold(owner, state, pvLimitW, batteryW)`), and calls `release(owner)` when it does not; release sends
  mode 0 only when the owner had the battery.

### Refusals

A mode is not started when the inverter cannot take it, and a mode the owner had running is ended. It is
a refusal, not an exception: the check runs every minute and a sleeping inverter is a normal state. The
reasons, in the order they are checked:

| Reason | When |
| --- | --- |
| export is not allowed in this deployment | the mode could feed the grid (battery discharging or PV limit above 0) and `hardMaxExportPower` is 0 |
| `<owner>` holds the battery | another feature runs a VPP mode |
| the inverter firmware has no VPP | `isVppSupported()` is false |
| the stored work mode is Manual | protocol rule; a Manual mode set by hand stays and wins |
| the inverter is `<run mode>` | not `Normal` or `RemoteControl`, e.g. `Idle`, `Waiting`, a fault. An `Idle` inverter is not woken, except by `FORCE_CHARGE` (below). |

`FORCE_CHARGE` is the only owner whose command may go to a sleeping inverter (`Idle`, `Waiting`,
`Checking`), and only while `VPPExitIdleEn` (read holding 0x00B4, `InverterState.isVppExitIdleEnabled()`)
is 1. The application never writes that flag (0x00F4 is ★, stored in EEPROM); at home it was written once
by hand and stays 1. With the flag enabled a mode 8 charge command wakes the inverter and it charges about
330 s after the first command (`doc/inverter/solax_vpp_protocol.md`, "Verified on the home inverter").

The refusal is logged once as a warning, until the reason changes or the owner stops wanting the battery,
so every discharge block reports it again. The inverter dialog shows it as "`<feature>` cannot run" with
the reason (`refusedOwner` and `refusal` in the `InverterHandler` status); it is not in the metrics.

### Failsafe

Every command lasts `VppBatteryControl.DURATION_S` (180 s) and is re-issued every minute. A re-issued
command restarts the duration without a dip in the battery power. When the application stops or loses
the Modbus connection, the mode ends within three minutes and the inverter continues in its stored work
mode. There is no cleanup at startup: a mode left by a previous run ends by its own duration.

## Force discharge

Sells the battery to the grid in the most expensive 15-minute slots of the day. Runs every minute in
`InverterManager.manageForceDischarge`.

| Option (`cfg/app.properties`) | Meaning |
| --- | --- |
| `inverter.manager.force.discharge` | on/off (off at home today) |
| `inverter.manager.force.discharge.minimal.price` | lowest net sell price (CZK/kWh) at which a slot may be used |
| `inverter.manager.force.discharge.minimal.soc` | the SoC floor of the discharge (10–100 %) |

- Allowed only with export (`hardMaxExportPower > 0`) and with the battery capacity and discharge power
  configured (`PiConfigurator`: 8500 W, 10 000 Wh, 5900 W; `PiPeConfigurator` passes zeros, so force
  discharge never runs there).
- `shouldDischargeNow` estimates how many slots are needed to go from the current SoC to the floor at full
  power, and discharges when the current slot is among that many most expensive remaining slots of today
  at or above the minimal price.
- Battery target: `min(dischargePowerW, hardMaxExportPower − PV power)`, the house load ignored. The
  inverter's export limit (0x0042) also caps a VPP discharge (measured without PV), so this is a second
  guard. PV that rises between two re-issues may add to the export; that is accepted.
- **The floor is the application's job.** A VPP discharge does not stop at `SelfUse_Discharge_MinSoC`
  (measured: it ran from 43 % to 39 % with the min SoC at 42 %). The mode is ended as soon as the SoC is at
  or below `force.discharge.minimal.soc`. After a crash the discharge goes on for up to one duration, about
  0.3 kWh (3 % SoC) below the floor.

## Force charge

A one-shot switch in the inverter dialog: charge the battery from the grid up to `minimal SoC + reserve`
(`inverter.manager.minimal.soc` + `inverter.manager.high.tariff.battery.reserve`, at home 20 + 80 = 100 %)
in the cheapest 15-minute slots outside the high tariff before the next high tariff starts. It is meant
for the night: switched on in the evening, when the prices of tomorrow are known. VPP mode 8 only, no
write to the EEPROM. Design: `doc/todo/005-battery-grid-charge-planner.md`.

It needs little: outside the high tariff the min SoC is already the target, so below it the inverter
sleeps (`Idle`, the battery at 0 W, the house from the grid) between the charge slots, and above it the
battery supplies the house down to the target in SelfUse as always.

- **Window.** Switching on stores the deadline in `cfg/app-state.properties` as
  `inverter.forceCharge.until=2026-12-09T07:00`: the next start of a high tariff range
  (`IntervalScheduler.nextIntervalStart`, the midnight inside a range over midnight is no start), or the
  end of the prices published without a gap from now, whichever comes first. Without high tariff ranges,
  or without a price for the current slot, the switch cannot be turned on (400 with the reason). At the
  deadline the switch turns itself off.
- **Slots.** `ForceChargePlanner.plan`: N = ⌈(target − SoC) × capacity / (P × ¼ h)⌉ with P = 4.8 kW, i.e.
  about 12 % a slot; the N cheapest whole slots that end by the deadline and do not overlap a high tariff
  range (`IntervalScheduler.overlaps`; `22:01` excludes the 22:00 slot) charge, ties go to the later slot.
  Negative prices are candidates like any other. Switched on inside the high tariff it charges after it
  ends.
- **Decision.** Every minute (`InverterManager.manageBattery`, after the force discharge) `ForceCharge.tick`
  checks the minute 6 minutes before every slot boundary (:09, :24, :39, :54; `WAKE_LEAD_MINUTES`). There it
  plans again from the real SoC with the candidates from that slot on; when the slot is among the chosen
  ones it charges for the whole slot. During a charging slot the energy it still delivers counts in the
  SoC of the next decision. A new block (the battery not charging now) starts only when at least 3 % is
  missing (`TOP_UP_TOLERANCE`).
- **Charging.** From the decision to the end of the slot `hold(FORCE_CHARGE, …)` re-issues mode 8 every
  minute with the battery at −4800 W and PV unlimited (PV limit 0 where export is not allowed). A sleeping
  inverter gets the command right at the decision, so it charges from the slot boundary; an awake one
  (`Normal`, e.g. in the high tariff before the slot) only from the slot start.
- **Stop.** As soon as the SoC reaches the target, at the end of the last slot of a block, when switched
  off, and at the deadline the owner is released (mode 0); the inverter returns to SelfUse and sleeps at
  the min SoC. After the deadline the scheduler lowers the min SoC and the inverter wakes about 5 minutes
  later, so the first minutes of the high tariff run from the grid, as without the force charge.
- **Restart.** Only the deadline is stored. A slot in progress when the application starts is not
  charged; the next decision moves its energy to another slot. A mode 8 left by the previous run ends by
  its duration.
- **Other features.** While the switch is on the force discharge is not wanted. While a slot charges the
  negative price turn-off does not turn the inverter off. The export priority timer is skipped while the
  owner holds the battery, as for every owner.
- **Availability.** `ForceCharge.getUnavailable`: the battery capacity and charge power must be configured
  (`PiConfigurator`: 10 000 Wh, 4800 W; `PiPeConfigurator` passes zeros), the firmware must have VPP and
  `VPPExitIdleEn` must be 1. Otherwise the group is not in the dialog (it stays while the switch is on, so it
  can be turned off).

### REST and dialog

`InverterHandler` writes `forceCharge` into the inverter status: `unavailable` and `blocked` (reasons,
null when they do not apply), `until` (the stored deadline, 0 while off), `deadline` (the stored one, or
the one switching on would store), `endOfPrices`, `targetSoc`, `charging`, `nothingToCharge`, and the plan:
`slots` (`from`, `to`, `kwh`), `kwh`, `cost` (at the spot price incl. fees), `finalSoc`. The plan is sent
also while the switch is off: it is what switching on would charge now with the saved settings. The action
`/rest/inverter/action?id=inverter&forceCharge=on|off` runs synchronously and answers 400 with the reason
when the switch cannot be turned on.

The inverter dialog shows a price chart instead of the 24-hour timeline (the prices come from the
electricity price widget of the page), with lanes for the high tariff, the feed-in priority and the charge
slots, and the projected SoC. The "Force charge" group after "High tariff" has the switch, the hint "To
100 % by 7:00 Wed, 12/9" (with "(end of prices)" when the prices end first, or the reason in red when it
cannot be turned on) and three tiles: charging time left, kWh with the SoC change and the cost. While the
switch in the form is on and not saved the plan is drawn pale and dashed. Save writes the options first
and then switches the force charge, so a changed reserve or high tariff is already in the plan. The switch
follows the server (`sync`): it turns off in the dialog when the deadline passes.

## Deployments without export

`InverterManager.isExportAllowed()` (`hardMaxExportPower > 0`) is the single switch; the rules are in
`CLAUDE.md`, "Deployments without export". For VPP it means: no battery discharge and no PV limit above 0
in a VPP mode, so only charging (or idling) with PV off can pass there.

## Other features (stored settings)

Run every 15 minutes in `doPowerManagement`, except the high tariff reserve, which follows its own times.

- **High tariff reserve** (`inverter.manager.minimal.soc`, `.high.tariff.battery.reserve`,
  `.high.tariff.times`): min SoC 0x0061 is `minimal.soc` in high tariff and `minimal.soc + reserve`
  otherwise. Written at the tariff boundary and read back. The inverter now and then drops this write
  without an error (seen four times between October and December 2026, in Idle and Normal run modes
  alike), so `doPowerManagement` compares the stored value with the last applied one every 15 minutes
  and writes it again when they differ, at most 3 times per tariff change, so a write that never holds
  costs no more than 4 EEPROM writes; then it gives up until the next tariff change. A min SoC changed by
  hand at the inverter is therefore put back within 15 minutes. A stored value outside 10–100 % is taken
  for a failed read and not overwritten.
- **Export limit:** 0x0042 is `hardMaxExportPower` while the net sell price is positive and 0 otherwise.
  Not written where export is not allowed; there the application only logs an error, once, when the
  stored limit is not 0 or Pgrid bias is `Grid`.
- **Negative price turn-off** (`inverter.manager.turnoff.on.negative.price`): a running inverter is
  turned off (0x001C) at a negative buy price, and turned back on only from `Waiting`, the run mode of a
  turned-off inverter. On a firmware with VPP it is to be replaced by mode 8 with PV off and the battery
  charging (step 4 of 006, waits for the day part of the experiment).
- **Export priority timer** (`inverter.manager.export.priority.timer.enabled`, `.export.priority.times`):
  work mode FeedInPriority inside the times and SelfUse outside, re-asserted every 15 minutes. Skipped
  while a VPP owner holds the battery and where export is not allowed.

## Run mode and status

- While a VPP mode runs, the run mode (input 0x0009) reads 20, `Mode.RemoteControl`, which counts as
  running. Any code the enum does not know is `Unknown`, logged once.
- Input 0x0100 shows the running VPP mode (0 = none) as `vppMode`, but up to about 13 s behind the
  battery, so it is for display, not a confirmation of a command just sent.
- Metrics: `vpp_mode` in `home-inverter`, `battery_owner` (also `FORCE_CHARGE`) and `force_discharge` in
  `home-inverter-manager`; "VPP mode" and "Battery owner" rows in the "Modes and decisions" panel of the
  `home-energy` dashboard.
- Inverter dialog: "Remote control" (the VPP mode), "Battery held by" (the owner) and the refusal row.

## Reading the log

| Line | Meaning |
| --- | --- |
| `FORCE_DISCHARGE: starting, PV limit 30000 W, battery <W> W` | the owner took the battery (INFO); re-issues are not logged at INFO |
| `FORCE_DISCHARGE: released` | mode 0 sent, the stored work mode applies again (INFO) |
| `FORCE_DISCHARGE is wanted but cannot run: <reason> (SoC <n> %, stored min SoC <n> %)` | a refusal (WARN), once per reason |
| `Force charge: on until <deadline>[ (end of prices)], target <n> %, SoC <n> %` | the switch turned on (INFO) |
| `Force charge: charging <from>–<to>, SoC <n> %, target <n> %, plan <slot starts>` | a slot decided to charge, 6 minutes before it (INFO) |
| `FORCE_CHARGE: starting, PV limit <W> W, battery -4800 W` / `FORCE_CHARGE: released` | a charge block began / ended (INFO) |
| `Force charge: SoC <n> % reached the target <n> %` | stopped at the target (INFO) |
| `Force charge: deadline <time> reached, switched off` / `Force charge: off` | the one-shot ended at the deadline / was switched off (INFO) |
| `setInverterOn(<bool>)`, `setBatteryMode(<mode>)`, `setManualMode(<mode>)` | a stored setting written (INFO) |
| `Failed to set MinBatterySoc to <n>, stored value is <n>; written again in the next cycle` | the inverter dropped a min SoC write (WARN) |
| `Min SoC on the inverter is <n> instead of <n>, writing it again (<i> of 3)` | the 15-minute check found a dropped write or a change made at the inverter (WARN) |
| `Min SoC on the inverter is <n> instead of <n> after 3 writes again, not written until the next tariff change` | the write does not hold; the check gave up (ERROR, once per tariff change) |
| `Unknown inverter run mode <code>` / `work mode` / `manual mode` | a register code the enums do not know (WARN), once per code |
| `Cannot read the VPP status register (attempt <n> of 3)` | the 0x0100 poll failed; after three attempts it is not polled any more |
| `Export is not allowed in this deployment, but ...` | an inverter setting feeds the grid where it must not (ERROR), once until it changes |

`manageForceDischarge: soc=..., minimalSoc=..., minimalPrice=... -> battery <W> W` is logged every minute
at DEBUG.

## Testing

Unit tests without hardware: `VppBatteryControlTest`, `ForceDischargeTest`, `ForceChargePlannerTest`,
`ForceChargeTest` (a night minute by minute against a recording client), `IntervalSchedulerTest`,
`InverterStateModeTest`,
`SolaxVppBlockTest` (block layout against SolaX's example), `SolaxVppFirmwareGateTest`.

`SolaxVppExperimentTest` and `SolaxInverterModbusClientTest` write to the real inverter (VPP modes, export
limit, work mode, on/off) and are run by the owner only, one method at a time, never against a deployment
without export. See the test safety rules in `CLAUDE.md`.
