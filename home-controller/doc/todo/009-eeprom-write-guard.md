---
id: 009
title: Daily write limit per device to protect device EEPROMs from runaway writes
type: enhancement
status: open
priority: medium
component: controller
created: 2026-11-29
---

# Daily write limit per device to protect device EEPROMs from runaway writes

Status 2026-11-29: idea recorded with the owner, nothing designed in detail, nothing implemented.
Real write counts for 2026-11-15 to 2026-11-29 taken from the Pi log, see "Measured write counts".

## Summary

The application writes settings into devices that keep them in EEPROM (or flash): the Solax inverter,
the Futura recuperation unit, the boiler, possibly others. EEPROM endurance is limited and, for these
devices, not published. A wrong configuration or a bug that writes in a loop (every cycle, on every
REST call, in a retry loop) can wear the EEPROM out within weeks, and the damage is irreversible.

Add a safety net independent of the feature logic: a maximum number of writes per day for each device
(and possibly each register). Writes over the limit are blocked and logged as an error.

## Current write paths

Writes that may reach a device EEPROM (code read 2026-11-29):

| Device | Code | Writes | Who writes, how often |
| --- | --- | --- | --- |
| Inverter | `SolaxInverterModbusClient` | ★ registers (FC 0x06, go to EEPROM on change): on/off 0x001C, min SoC 0x0061, export limit 0x0042, Pgrid bias 0x008D, work mode 0x001F. Manual mode 0x0020 is not ★ and `setManualMode` has no caller | `InverterManager`: on/off, export limit and work mode checked every 15 min in `doPowerManagement()`, min SoC and work mode at tariff / export window switches; Pgrid bias from the inverter dialog (`InverterHandler`). Each is written only when needed, see below |
| Inverter | `VppBatteryControl` | VPP block 0x00A0 (FC 0x10) | force discharge and other VPP owners, re-sent before the 180 s duration ends; held in RAM according to the Home Assistant integration, not verifiable on the device (`doc/inverter.md`) |
| Recuperation | `FuturaController.writeRegister` | holding 0, 10, 11, 12, 14, timed functions 1–5 | `FuturaHandler` (UI dialog); unknown which holding registers the unit stores in EEPROM |
| Boiler | `BoilerController` | every write is a key sequence on the panel over the ESP32 gateway: target temperature (set-temp screen + Enter — the only one likely stored), power on/off (OnOff key; not stored according to the owner), eHeat, refresh status (walks the info screens, changes nothing) | `BoilerManager.turnOn()/turnOff()` (scheduled intervals), UI; `writeWithRetry` repeats a failed write up to `WRITE_ATTEMPTS` |

Not in scope: relays, lights, louvers and valves on the own PIC nodes (no EEPROM write), the floor
heating relays, the tablet (FreeKiosk REST). `RobonectClient` has write methods (`setMode`, `startJob`,
`setName`, ...) but nothing in the application calls them today; if it ever does, it should go through
the same guard.

The inverter code writes its stored settings only when needed: min SoC, export limit and work mode are
compared with the read value and written only on a difference; the on/off switch has no read register, so
`getInverterOnWrite()` decides from the run mode (off only when running at a negative price, on only from
`Waiting`); the inverter dialog sends Pgrid bias only when the user changed it. The boiler does the same
for the target temperature and power (`BoilerManager.turnOn()/turnOff()`). In normal operation this keeps
the writes at a few a day.

The 15-minute check protects against repeated identical writes, but not against a read-back that never
matches the written value — then "write on difference" becomes "write every cycle":

- `applyBatteryMode()`: if the inverter keeps ignoring the 0x001F write (or the read decodes a different
  value), it is written 96 times a day, forever, with only an error logged per cycle.
- Same for the export limit 0x0042 if the read register and the write register disagree (e.g. a wrong
  scale or address after a refactoring).
- On/off: an inverter in `Waiting` for another reason than being switched off gets `setInverterOn(true)`
  in every 15-minute cycle it stays there. The inverter does pass through `Waiting` on its own (seen twice
  in November for one cycle each, see "Measured write counts"); a longer stay would repeat the write.

## Measured write counts

Taken 2026-11-29 from the Pi application log (`out/app-*.log.gz` and `app.log`, 2026-11-15 to
2026-11-29 22:40, i.e. 14 full days and most of the 15th). Every Modbus write is logged by `ModbusClient`
at DEBUG (`writing single|multiple|coil register: <address>=<value>`); the address and the call type tell
the device: single 0x001C/0x001F/0x0020/0x0042/0x0061/0x008D = inverter, single 300/310 and coils
200/210/211 = boiler gateway, `multiple registers` at 0x00A0 = inverter VPP, `multiple register` = Futura.
The thread name may contain `]` (cron4j executors), so match the level and logger, not `[thread]`.

| Day | Inverter min SoC 0x0061 | Inverter on/off 0x001C | Boiler power (coil 210) | Boiler target temp (300) | Boiler refresh status (coil 200) |
| --- | ---: | ---: | ---: | ---: | ---: |
| 11-15 | 0 | 0 | 2 | 0 | 213 |
| 11-16 | 0 | 0 | 2 | 1 | 284 |
| 11-17 | 0 | 0 | 2 | 0 | 202 |
| 11-18 | 2 | 0 | 2 | 0 | 92 |
| 11-19 | 0 | 0 | 2 | 0 | 144 |
| 11-20 | 0 | 0 | 2 | 0 | 145 |
| 11-21 | 0 | 0 | 2 | 1 | 144 |
| 11-22 | 1 | 0 | 2 | 0 | 145 |
| 11-23 | 5 | 0 | 2 | 1 | 145 |
| 11-24 | 3 | 0 | 2 | 0 | 145 |
| 11-25 | 7 | 1 | 10 | 0 | 157 |
| 11-26 | 4 | 1 | 2 | 0 | 153 |
| 11-27 | 3 | 0 | 2 | 0 | 144 |
| 11-28 | 4 | 0 | 2 | 0 | 145 |
| 11-29 (to 22:40) | 4 | 0 | 2 | 0 | 136 |
| **Total** | **33** | **2** | **38** | **3** | **2394** |

No writes at all in the period: inverter export limit 0x0042, work mode 0x001F, manual mode 0x0020,
Pgrid bias 0x008D, VPP 0x00A0 (no force discharge in November), boiler eHeat, Futura (no change from the
dialog). The application was restarted 12 times in the period; a restart itself wrote nothing except
one min SoC write right after the start on 11-25 09:18.

What the numbers say:

- **Inverter min SoC is the only regular inverter writer: 4 a day since 2026-11-23** (07:00 → 20,
  11:00 → 50, 17:00 → 20, 21:00 → 50 — the two high-tariff windows with the battery reserve), 0–2 a day
  before. 4 a day is ~1460 a year and ~29 000 in 20 years on one ★ register — above the pessimistic
  10 000-cycle budget in `005-battery-grid-charge-planner.md` ("EEPROM budget", 1.4 a day), below the
  100 000 one. Worth a look on its own, independent of the guard.
  - 2026-12-01: picked up as step 8 of `006-inverter-control-via-vpp.md`: the reserve is to be held by
    VPP mode 7, with 0x0061 left at `minimal.soc`.
- **Inverter on/off: `setInverterOn(true)` was written on 11-25 and 11-26 at 16:15** at a positive price
  because the inverter was in `Waiting` — on its own, the application had not turned it off. One cycle
  each, harmless, but it confirms that `Waiting` is not only the state of a switched-off inverter (see
  "Current write paths").
- **Boiler power: 2 a day by the schedule** (on at 11:00, off at 16:00). On 11-25 eight extra off writes
  from the "boiler is on outside the scheduled intervals" check (`afa54aa`, 2026-11-08): at 10:09, 10:30
  and 10:50 the boiler had come back on by itself (flags `on, pump`) after each turn-off. From 16:16 to
  16:56 the boiler was switched off and did not respond (owner); the gateway still reported `on` with
  `statusAge: 0` and `lastFail: none` and accepted the off write every 10 minutes, until it reported off
  at 17:06. So these five writes never reached the boiler and are not a real write loop. They still show
  how the application behaves when the read-back does not match: it writes again on every check, with
  no limit. The same check also fired once on 11-12, 11-13 and 11-23. The power state is not stored in
  EEPROM according to the owner (to confirm: after a power cut the boiler does not return to its last
  on/off state).
- **Boiler refresh status: ~145 a day** (every 10 min from `BoilerMonitor`, more on days with failed
  attempts: 494 WARN lines from `writeWithRetry` in the period). It walks the info screens and changes no
  setting (`doc/boiler.md`), so it is no EEPROM write — but it is by far the most frequent write, so the
  guard must tell it apart.
- **The only boiler write that may reach its EEPROM is the target temperature: 3 in the period.**

## Proposed solution

A shared guard, e.g. `DeviceWriteGuard` in `extensions/.../external/utils`, used by each device client
right before a write that may reach EEPROM:

- **Counters per device**, optionally per register, reset at local midnight.
- **Limit per device** (and optionally per register) from options, e.g. `inverter.maxWritesPerDay`,
  `futura.maxWritesPerDay`, `boiler.maxWritesPerDay`, with safe defaults in code.
- **Over the limit the write is not sent.** The guard throws a dedicated exception
  (e.g. `WriteLimitExceededException`), so the callers' existing error handling applies and nothing
  silently pretends the write succeeded. ERROR in the log once per device and day when the limit is hit
  (not on every blocked write); DEBUG for further blocked writes.
- **Counters survive a restart.** Otherwise a crash/restart loop resets them and the guard does nothing
  against exactly the kind of bug it is meant for. Store them in a small local state file (same idea as
  `cfg/app-state.properties`, or that file itself).
- **Count every attempt that reached the device**, including failed ones and each retry in
  `BoilerController.writeWithRetry` — a write that timed out may still have been stored.
- **Visible:** report the counters to InfluxDB (`doc/metrics.md`) so a slowly growing write rate shows up
  long before the limit; show "writes blocked today" in the device dialog or the main page.

Where to hook it in: at the device-client level (`SolaxInverterModbusClient` setters,
`FuturaController.writeRegister`, `BoilerController` writes), not in the generic `ModbusClient`. Only the
device client knows which writes are stored and which are RAM-only (VPP, Futura timed functions,
boiler refresh status).

## Limits — starting point

To be agreed with the owner. The November baseline is in "Measured write counts" (at most 7 inverter
writes a day, boiler target temperature 3 in two weeks); summer adds export-limit, work-mode and VPP writes that did not
occur in November, so run the guard in "count and warn only" mode over a sunny period before turning
blocking on:

- Inverter: today's normal is a few writes a day (min SoC twice, export limit at price sign changes,
  battery mode at window boundaries, on/off at negative prices; the grid charge planner, if built with
  stored settings, would add 4–6 on a plan night, `005-battery-grid-charge-planner.md` "EEPROM budget"). A limit around 20 per register and 50 per device
  leaves room for manual changes and still caps a 15-minute loop (96/day) well before it runs for weeks.
- Futura: writes come only from the UI dialog; a limit around 30–50 a day.
- Boiler: only the target temperature counts (power and refresh status are not stored); a limit around
  10–20 a day. A separate sanity limit on power writes is cheap to have even without EEPROM wear: the
  "outside the scheduled intervals" check writes again on every 10-minute read that still shows `on`.
- VPP writes: they are RAM-side by the available information, so they do not count against the EEPROM
  limit. A separate much higher sanity limit (e.g. 2000/day) would still catch a tight loop, and it
  covers the case that the RAM claim is wrong.

## Open points

- Which Futura holding registers and which boiler settings actually go to EEPROM — unknown. Default: treat
  every write as stored. Futura input registers 62–63 (`mbdev_stat_writes`, Modbus write count) can verify
  the guard's counters and reveal writes from other clients (`doc/recuperation/futura_modbus_tcp.md`).
- Per-register limits as well, or only per device? Per register catches one runaway register earlier;
  per device is simpler to configure.
- Manual override: a way to reset today's counter or raise the limit without a redeploy (REST action /
  option), for the day the owner deliberately makes many changes.
- What a blocked write means for a feature that depends on it (e.g. the battery mode stays wrong for the
  rest of the day). Probably acceptable — it is the failure the guard exists for — but the UI should make
  it obvious.
- No-export deployments (`CLAUDE.md`, "Deployments without export"): a blocked write must never leave the
  inverter in a state that exports. Check which writes could be the ones that end an export (e.g. export
  limit to 0) and whether they need to bypass the limit.
