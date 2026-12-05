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

Status 2026-12-01: implementation designed, see "Implementation design" (code read the same day). Nothing
implemented. The owner's decisions of 2026-12-01 are in "Decisions for the owner" and already worked into the
design (one limit per device, boiler power counted, no REST reset; limits inverter 20, boiler 10, Futura
20 a day with `writeGuard.enforce=true` from the start). Next: steps 1 and 2. The design found two
problems that are worth fixing on their own, before the guard: `doPowerManagement()` stops at the first
failed write, and `ModbusClient` silently resends every request up to 5 times (j2mod `setRetries(0)`).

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

Status 2026-12-01: superseded by the agreed limits in "Implementation design", section 5 (one limit per
device: inverter 20, boiler 10, Futura 20; blocking on from the start, no count-only period).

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

## Implementation design

Designed 2026-12-01 against the code of that day. Section numbers are referenced from "Steps".

### 1. `DeviceWriteGuard`

New class in `extensions/.../external/utils`, one instance per device (`inverter`, `futura`, `boiler`),
passed to the device client's constructor. Each device has exactly one client instance in the application
(`createSolaxInverterModbusClient()` in `PiConfigurator` and `PiPeConfigurator` has no caller and is
removed), so a guard per client is a guard per device.

```java
public class DeviceWriteGuard {
    public enum Kind { STORED, VOLATILE }

    public DeviceWriteGuard(String device, Supplier<Limits> limits, StateMap stateMap, Clock clock)

    /** Checks the limit, runs the write and counts it, see "Counting". */
    public synchronized void write(String register, Kind kind, Runnable write)

    public synchronized Counts getCounts()   // metrics, UI
}
```

- **One limit per device** (owner, 2026-12-01). A device over its limit has an obvious bug; once it is fixed,
  the limit can be raised on the Options page. Counts are still kept per register, but only to name the
  culprit in the log.
- **STORED** writes count against the device's limit.
- **VOLATILE** writes count against a separate, much higher sanity limit of the device, not against the
  STORED one.
- **Midnight reset:** the guard keeps the `LocalDate` of its counters and resets them on the first call of a
  new day (local time of the injected `Clock`).
- `DeviceWriteGuard.unlimited(device)` for the HW tests that construct clients directly.

### 2. Counting

Two phases, so that a write which never left the application does not count, and one that may have reached
the device always does:

1. **Before the write:** check the limit. Over the limit (and enforcing) → throw
   `WriteLimitExceededException` (unchecked), nothing is sent.
2. **Run the write**, then:
   - success → count;
   - `DeviceUnreachableException` (no TCP connection, the request was not sent) → do not count, rethrow;
   - any other failure (response timeout, slave exception, ...) → count, rethrow. The device may have
     received and stored the value.

`DeviceUnreachableException` is new, thrown by `ModbusClient.doModbusCall`: it connects explicitly
(`connection.connect()`) before `trans.execute()`, and a failure there means nothing was sent. Its cause stays
the `ModbusIOException`, so `BoilerController.writeWithRetry` still treats it as an I/O error and retries.

The guard sits inside the `writeWithRetry` lambda, so every boiler retry is checked and counted on its own.
`WriteLimitExceededException` is neither `ModbusIOException` nor `ModbusSlaveException`, so
`writeWithRetry` does not repeat a blocked write.

### 3. Which writes are STORED

The device client decides, not the caller; the generic `ModbusClient` stays unaware of the guard.

| Device | Call | Kind | Register key |
| --- | --- | --- | --- |
| Inverter | `setInverterOn`, `setSelfUseMinimalSoc`, `setExportControlUserLimit`, `setPgridBias`, `setBatteryMode` | STORED | `0x001C`, `0x0061`, `0x0042`, `0x008D`, `0x001F` |
| Inverter | `setManualMode` (0x0020 is not ★, but it has no caller and costs nothing) | STORED | `0x0020` |
| Inverter | `vppPvBattery`, `vppDisable` | VOLATILE | `vpp` |
| Futura | `writeRegister` for holding 0, 10, 11, 12, 14 (unknown which are stored) | STORED | `0`, `10`, `11`, `12`, `14` |
| Futura | `startTimedFunction` | VOLATILE | `timed` |
| Boiler | `setTargetTemp`, `turnEHeatOn`, `pressKey` | STORED | `targetTemp`, `eHeat`, `pressKey` |
| Boiler | `setPowerOn` — most likely not stored, but the boiler has no reason to switch several times a day (owner, 2026-12-01) | STORED | `power` |
| Boiler | `refreshStatus` | VOLATILE | `refresh` |

### 4. Persistence

- Counters are stored in the existing `StateMap` (`cfg/app-state.properties`, already used by `extensions`),
  **one key per device**: `writeGuard.inverter=2026-12-01;0x0061:4;0x001C:1`. A new day overwrites the whole
  key, so no stale per-register keys stay behind (`StateMap` cannot list keys). The per-register split only
  serves the log line; the limit applies to their sum.
- **Only STORED counters are persisted.** They change a few times a day. VOLATILE counters live in memory: a
  restart loop does not wear RAM, and persisting the boiler refresh (~145 a day) would rewrite the file on the
  SD card on every refresh.
- `PersistentStateMap` saves with a 10 s delay. An application start takes longer, so a restart loop does not
  lose the counts.

### 5. Limits and options

New options in `default-app.properties`, editable live on the Options page:

```
writeGuard.enforce=true
inverter.writeGuard.maxPerDay=20
futura.writeGuard.maxPerDay=20
boiler.writeGuard.maxPerDay=10
```

Limits agreed with the owner on 2026-12-01, from the measured STORED writes (2026-11-15 to 2026-11-29) and a
summer estimate:

| Device | Measured, usual | Measured, max | Summer estimate | Limit | A loop hits it after |
| --- | ---: | ---: | ---: | ---: | --- |
| Inverter | 4 (min SoC) | 8 (11-25: 7× min SoC, 1× on/off) | 8–12 | **20** | ~5 h (15-min loop) |
| Boiler | 2 (power) + rarely 1 (target temp) | 10 (11-25, the anomaly) | same | **10** | ~1.5 h (10-min loop) |
| Futura | 0 | 0 | dialog only | **20** | — |

- Inverter summer estimate: min SoC 4, on/off around negative prices 2–4, export limit at sign changes of
  the net sell price 2–4; plus a manual Pgrid bias. Locally only `turnoff.on.negative.price` is enabled
  (export priority timer and force discharge are off); not checked on the Pi. The grid charge planner
  (005) would add 4–6 on a plan night — raise the limit when it is built.
- Boiler: the 2026-11-25 anomaly would have been stopped at its 11th write, which is the loop the guard is
  for.
- **`writeGuard.enforce=true` from the start** (owner, 2026-12-01): no count-only period. A limit hit at home
  is cheap; the limit is raised on the Options page when it turns out too tight. `false` stays as a switch
  that only checks and logs (`would be blocked`).
- The VOLATILE sanity limit is a code constant, **3000 a day per device**. Each device has one VOLATILE
  write (`vpp`, `timed`, `refresh`), so per device equals per register. Not 2000: force discharge
  refreshes the VPP block every minute, i.e. up to 1440 writes on a day it held the battery all day.
- The guard reads the limits through `Supplier<Limits>` on every check, so a limit raised on the Options page
  applies at once. That covers the "manual override" open point; no REST action to reset the counters
  (owner, 2026-12-01).
- Boiler: power, target temperature and eHeat share the device limit of 10; every gateway attempt of
  `writeWithRetry` counts, so a day with retries uses more of it.

### 6. Logging

- **ERROR** once per device and day when a limit is hit:
  `Write limit reached: inverter 20/20 writes today (0x001F: 16, 0x0061: 4), further writes blocked until
  midnight` — the per-register counts point at the culprit. With
  `writeGuard.enforce=false` the line says `would be blocked` and the write goes through.
- **WARN** once per device and day when it passes half of its limit — an early warning without Grafana.
- Further blocked writes on DEBUG.

### 7. Changes in the callers

- **`InverterManager.doPowerManagement()` stops at the first failed write.** `setInverterOn` and
  `setExportControlUserLimit` are not in a `try`, so an exception from the on/off write (today already a
  Modbus error) skips the export limit and `applyBatteryMode()`. Each write gets its own try/catch, so
  one failing register does not stop the others. Each write gets its own try/catch — a fix worth having without the guard.
- The existing `catch (Exception e)` blocks (`applyMinBatterySoc`, `applyBatteryMode`,
  `manageForceDischarge`, `BoilerManager.turnOn/turnOff`, `BoilerMonitor.getStateImpl`) get a
  `catch (WriteLimitExceededException e)` logging on DEBUG; otherwise a blocked write logs an ERROR with a
  stack trace every cycle. The guard logs the daily ERROR itself.
- REST handlers (`InverterHandler`, `FuturaHandler`) return the exception message, so the dialog shows why
  the change was not applied.

### 8. No-export deployments

Checked in the code: where `isExportAllowed()` is false, the application never writes anything that starts an
export (the export limit is not written at all; FeedInPriority and VPP modes with PV or a discharging
battery are refused). A blocked write therefore cannot leave such a deployment exporting, and **no write
bypasses the guard**. VPP has its own failsafe: a blocked `vppDisable` ends by the 180 s duration anyway.

In a deployment with export, a blocked "export limit → 0" at a negative price costs money but breaks no
rule. The device limit of 20 is well above the normal 2–4 price sign changes a day. A bypass for it
would exempt exactly the read/write register mismatch the guard exists for.

### 9. Behavior during a network outage

The device does not accept a TCP connection:

| Path | What happens | Counted |
| --- | --- | --- |
| Inverter `doPowerManagement`, `applyMinBatterySoc`, `applyBatteryMode` | read `client.getState()` first, it fails, nothing is written | no write |
| Inverter force discharge (VPP) | `manageForceDischarge` reads the state first and stops | no write |
| Boiler `refreshStatus` | a write **before** the read: `BoilerMonitor` every 10 min, first step of `turnOn` / `turnOff`; `writeWithRetry` tries 3× | no (`DeviceUnreachableException`) |
| Boiler `setTargetTemp`, `setPowerOn` | not reached, `refreshStatus` throws first | no write |
| UI: Pgrid bias, Futura dialog | write directly without a read | no (`DeviceUnreachableException`) |

So an outage neither consumes the limits nor gets blocked by them. Without the two-phase counting (counting
before the send) the boiler refresh would count ~430 failed attempts a day, and every UI change during an
outage would count too.

The 2026-11-25 case (the gateway answers, the boiler is off) is not an outage: the gateway confirms the
write, so it counts. The application cannot tell that the write did not reach the boiler.

### 10. Hidden j2mod retries

`ModbusClient.doModbusCall` calls `trans.setRetries(0)`, meant as "no retries". j2mod 3.2.0
(`ModbusTCPTransaction.execute`) reads it as:

```java
int retryLimit = (retries > 0 ? retries : Modbus.DEFAULT_RETRIES);   // DEFAULT_RETRIES = 5
```

A response timeout (`ModbusIOException` after `writeRequest`) closes and reopens the connection and **sends
the same request again, up to 5 times in total**. A connection failure is not retried, it throws at once.
Consequences:

- One application write can reach the device up to 5 times; a boiler write up to 3 (`writeWithRetry`) × 5 =
  15 times. A guard counting application calls would undercount the physical writes up to five times.
- With the boiler's 30 s timeout one attempt can take up to 5 × 30 s plus j2mod's sleeps.
- Reads are retried the same way, silently.

Fix: `trans.setRetries(1)` (one try). Retries stay only where the application does them explicitly
(`writeWithRetry`), where the guard sees them; the monitors retry a failed read in their next cycle. It also
changes reads, so it is a separate commit before the guard. Not verified in the Pi log how often these
retries happen today (j2mod logs them on DEBUG only).

### 11. Visibility

- `WriteGuardMetrics implements MetricSource`: measurement `device_writes`, tag `device`, fields
  `stored_today`, `volatile_today`, `blocked_today`. Added to `doc/metrics.md`.
- "Writes blocked today" in the device dialogs: second phase. The daily ERROR and the metric come first.

### 12. Tests (none touches hardware)

- `DeviceWriteGuardTest`: the device limit, VOLATILE counted against its own limit only, midnight
  reset (fixed `Clock`), counters restored from the `StateMap` after a "restart", an old day discarded,
  `enforce=false` blocks nothing, the ERROR logged once, `DeviceUnreachableException` not counted, other
  failures counted.
- Per client: a guard that blocks everything plus a `ModbusClient` that fails the test when called; every
  public setter must go through the guard with the expected `Kind` and register key.
- `InverterManagerTest`: a blocked `setInverterOn` does not stop the export limit and battery mode writes; the
  no-export case.
- The existing HW tests (`BoilerControllerTest`, `FuturaControllerTest`, `SolaxInverterModbusClientTest`) only
  get `DeviceWriteGuard.unlimited(...)` for the constructor change. They are not run.

### Steps

- ⬜ 1. Separate try/catch per write in `doPowerManagement()` (section 7), independent of the guard.
- ⬜ 2. `ModbusClient`: `setRetries(1)` and `DeviceUnreachableException` (sections 2, 10).
- ⬜ 3. `DeviceWriteGuard`, `WriteLimitExceededException`, `DeviceWriteGuardTest` (sections 1, 2, 4, 6).
- ⬜ 4. Wire the inverter, Futura and boiler clients (section 3), options (section 5), caller changes
  (section 7), `PiConfigurator` / `PiPeConfigurator`, remove the unused `createSolaxInverterModbusClient()`.
- ⬜ 5. Metrics and documentation: `doc/metrics.md`, `doc/inverter.md`, `doc/boiler.md`, `CLAUDE.md`.
- ⬜ 6. Deploy with `writeGuard.enforce=false`, collect a sunny period, adjust the limits, switch to `true`.
  2026-12-01: changed by the owner — deploy with `writeGuard.enforce=true` right away and raise a limit when
  it is hit.

### Decisions for the owner

All three answered by the owner on 2026-12-01.

- ✅ Boiler power counted as STORED until it is confirmed that the boiler does not restore its on/off state
  after a power cut. Proposed: yes.
  2026-12-01, owner: yes — most likely not stored in EEPROM, but there is no reason to switch the boiler on
  and off several times a day, so count it.
- ✅ No REST action to reset the counters; raising the limit on the Options page is the override. Proposed:
  yes.
  2026-12-01, owner: agreed.
- ❌ Both per-register and per-device limits, or per device only. Proposed: both — per register catches one
  runaway register earlier, the extra cost is one option per device.
  2026-12-01, owner: per device only. A device over its limit has an obvious bug; after the fix the limit is
  raised on the Options page. The design is changed accordingly (sections 1, 4, 5, 6).

## Open points

- ⏳ Which Futura holding registers and which boiler settings actually go to EEPROM — unknown. Default: treat
  every write as stored. Futura input registers 62–63 (`mbdev_stat_writes`, Modbus write count) can verify
  the guard's counters and reveal writes from other clients (`doc/recuperation/futura_modbus_tcp.md`).
  2026-12-01: the design follows the default (section 3). Boiler power is counted regardless (owner: most
  likely not stored, but there is no reason to switch the boiler several times a day).
- ✅ Per-register limits as well, or only per device? Per register catches one runaway register earlier;
  per device is simpler to configure.
  2026-12-01: per device only (owner). Over the limit is an obvious bug; after the fix the limit is raised.
- ✅ Manual override: a way to reset today's counter or raise the limit without a redeploy (REST action /
  option), for the day the owner deliberately makes many changes.
  2026-12-01: the live option only, no REST reset (owner, section 5).
- ⏳ What a blocked write means for a feature that depends on it (e.g. the battery mode stays wrong for the
  rest of the day). Probably acceptable — it is the failure the guard exists for — but the UI should make
  it obvious.
  2026-12-01: the REST handlers return the reason, a daily ERROR is logged; a dialog indicator is the second
  phase (sections 6, 7, 11).
- ✅ No-export deployments (`CLAUDE.md`, "Deployments without export"): a blocked write must never leave the
  inverter in a state that exports. Check which writes could be the ones that end an export (e.g. export
  limit to 0) and whether they need to bypass the limit.
  2026-12-01: checked, no bypass needed (section 8).
