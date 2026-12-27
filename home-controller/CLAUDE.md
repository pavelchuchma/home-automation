# Project Guidance for AI Assistants — HomeAutomation / home-controller

These guidelines tell Claude Code, Junie, and any other AI assistant how to work
with this repository: project layout, build/test instructions, coding
conventions, and safety rules. If anything here becomes outdated, prefer what is
in the code (Gradle files) and CI over this document.

## Language

**All code, identifiers, comments, commit messages, PR/MR titles and
descriptions, and AI guidance documents are written in English.** No Czech (or
any other language) in source files, JavaDoc, log strings, or this document.
The one exception is the text the UI shows to the people in the house (labels,
button titles, messages of a page): it is Czech. A comment that speaks about
such a text is still English.
Interactive chat with the project owner may be in Czech if the owner prefers,
but anything written to disk or git history must be English.

## Project overview

Gradle multi-project Java codebase with several modules:

- `base` — foundational utilities and shared types used by other modules.
- `controller` — core logic for device control/integration and runtime behavior.
- `app` — application/UI layer. Contains servlet/static resources under
  `app/src/main/resources/servlet/content` (HTML/JS/CSS/images such as floor
  plans).
- `extensions` — optional integrations with external services and devices
  (Solax inverter, recuperation unit, boiler, air-conditioning, heat pump) and
  related tests.
- `buildSrc` — Gradle build logic.

Other notable directories:

- `cfg`, `doc`, `script` — configuration, documentation, helper scripts.
- `doc/inverter/solax_modbus_spec_3.34.md` — Solax X3-Hybrid G4 Modbus register
  specification. Read-side and write-side maps are separate; see the Solax
  section below.
- `doc/inverter/solax_vpp_protocol.md` — SolaX VPP / remote control protocol
  (RAM-side control without EEPROM writes): new 0x00A0 and legacy 0x007C
  blocks (FC 0x10 only), modes 0–12, duration / timeout / next-motion rules,
  firmware requirement, and the inconsistencies in SolaX's own document.
- `doc/inverter.md` — how the controller drives the inverter: stored settings
  vs. VPP modes, the firmware gate, which feature holds the battery
  (`VppBatteryControl` owner, refusals, the 180 s duration as failsafe), the
  high tariff reserve (VPP mode 7, with the stored min SoC as the night
  fallback and where mode 7 cannot be used), force
  discharge and its SoC floor, the one-shot force charge from the grid in the
  cheapest slots (window, slot decision at the wake lead, `inverter.forceCharge.until`
  in the state map, REST and dialog), the 15-minute features, and the inverter
  log lines. Read it before adding a feature that writes to the inverter.
- `doc/recuperation/futura_modbus_tcp.md` — Jablotron Futura (recuperation
  unit) Modbus TCP register map: input and holding registers, bit tables, the
  single-socket limit, and which registers `FuturaController` already polls.
  Look addresses up there before adding a `State` getter or a setter.
- `doc/mpd.md` — MPD (Music Player Daemon) setup on the Pi: hardware, current
  `/etc/mpd.conf`, control over port 6600, and a troubleshooting section for the
  USB audio "Kuchyn" going silent after reconnecting USB.
- `doc/log-analysis.md` — reading the app log on the Pi to reconstruct PIR /
  sensor activity: where the rotated logs live, how a pin edge is split across
  two log lines, and the three gotchas that silently corrupt counts (pair edges
  by thread; PIRs are active HIGH but magnetic sensors active LOW; a urinal
  fires its valve on both edges). Ships `script/sensor_events.py`.
- `doc/metrics.md` — metrics reporting to InfluxDB / Grafana: the `influx.*` options
  (off unless `influx.url` is set), the reporter and the two-rate `AbstractStateMonitor`,
  the measurement reference, and the list of things deliberately not recorded (sensors,
  lights, louvers, valves, garage). Design and reasoning in
  `doc/todo/_003-influxdb-metrics-grafana.md`.
- `doc/boiler.md` — the boiler heat pump: the ESP32 Modbus gateway (every
  write is a self-verifying key sequence, so repeating a rejected write is
  safe), the controller classes and `boiler.*` options, the write retry, the
  dialog with the electricity price chart, and how to read the boiler lines
  in the log (`Mode:`, `lastFail:`, retry warnings). Gateway firmware lives
  in a separate GitHub repo linked there.
- `doc/floor-heating.md` — the electric floor heating: relays follow absolute
  heating ranges (planned / manual), the morning pre-heating planner (cheapest
  15-minute slots before a target time with a later-is-better bonus), the
  `floorHeater.*` keys in `cfg/app-state.properties`, the REST handler, the
  dialog and the INFO log lines. Design in `doc/todo/_004-floor-heating-planner.md`.
- `doc/louvers.md` — louvers: position estimated from relay time, and louver
  groups with a common bottom edge (`LouversGroupController`): the start delay
  rule on the way down, how a delayed start is cancelled, and how a group shows
  on the `/louvers` page.
- `doc/garage.md` — the garage door: one relay that steps the drive by pulses,
  two end contacts, `GarageManager` (states, pulses per command, position
  estimated from the measured travel time, the timeout to an unknown position,
  the read of the contacts after a start), `/rest/garage`, the icon in the
  plan driven by the louvers tools (acts only on a click into it), and the log
  lines.
- `doc/nodes.md` — the PIC nodes on the CAN bus: firmware in `pic/node` at the
  repo root (node ID is compiled in), node 1 as the USB/CAN bridge, the UART
  framing and CAN mapping, the reboot/initialization lifecycle, connector pin
  layout and the pins reserved by the firmware (CAN on every node; UART and
  LED on the bridge, so its connector 3 is unusable), and known caveats.
- `doc/weather-forecast.md` — hourly weather forecast download on the Pi (met.no and
  Aladin) by `downloadForecast.sh`, monthly archiving by `archiveForecast.sh`
  (both in `RaspberryPI/usr/local/bin/homeAutomation/` at the repo root), the
  cron entries, and the file formats.
- `doc/photo-frame.md` — the photo frame on the wall tablet and its screen
  control: the nightly `photoFrame.py` run that resizes the daily set onto the
  USB flash drive (the photo disks stay spun down by day), the shell page
  `/tablet` (console in an iframe, photo frame, day view, door camera layer),
  the QR code with a download link of the original of a photo for a phone,
  the rotation of the original (EXIF orientation only),
  the `/rest/photoframe` handler, `TabletScreenController` (screen off / on by
  PIRs over FreeKiosk, quiet hours, the parked mode, the wake for a door
  view), the options and the log lines. Design in
  `doc/todo/008-photo-frame.md`, `doc/todo/_019-photo-frame-qr-download.md` and
  `doc/todo/_020-photo-frame-rotate.md`.
- `doc/door-camera.md` — the door cameras: a separate Raspberry Pi Zero 2 W
  with two HP Webcam HD 3300, each streaming MJPEG with its own `ustreamer`
  (ports 8080 and 8081) over a USB hub with built-in Ethernet, Wi-Fi as
  fallback (endpoints `/stream`, `/snapshot`, `/state`), its full installation
  (OS, locale, packages, network, templated systemd unit with cameras told
  apart by hub port), measured frame rate and bandwidth (Wi-Fi vs. Ethernet,
  one and two cameras), and troubleshooting. Its hostname is private and
  written as `<camera-host>`. Also the view on the wall tablet:
  `DoorCameraController` (shown by the door bell and the entrance PIR, muted
  by the vestibule PIRs and Home), the option `doorCamera.streamUrl`,
  `/rest/doorcamera`, the web socket `/web-socket/tablet`, the camera layer
  of the page and the log lines; the stream passed through home-controller
  (`/rest/doorcamera/stream`, so the pages never talk to the camera Pi); and
  the camera page `/camera`, opened by the 🎥 button of the console (door
  opener by the relay only).
- `../tablet/` (repo root, outside this module) — the wall tablet (Galaxy
  Tab A, non-rooted Android 11) driven from this app through the FreeKiosk
  REST API: device, FreeKiosk setup and API, test results, helper scripts.
  Start with `tablet/README.md`; `tablet/doc/integration-design.md` holds the
  test plan and the open questions.
- `out`, `*/out` — compiled outputs; treat as generated. Never edit or place
  source files here.

Standard source layout per module:

- `src/main/java` — production Java code
- `src/main/resources` — resources
- `src/test/java` — unit/integration tests
- `src/test/resources` — test resources

## Build and test

Before submitting code changes, build the project and run relevant tests for
the impacted module(s). Documentation-only changes (Markdown, comments, static
resources without code changes) do not need a build.

Local Gradle commands:

- `./gradlew build` — full build
- `./gradlew test` — all tests (see safety note below — do NOT run blindly)
- `./gradlew :extensions:test --tests "org.chuma.*SolarPanelCalculatorTest"` —
  pattern
- `./gradlew compileJava compileTestJava` — build only, runs no tests (always
  safe)

In a JetBrains/Junie environment, prefer the provided Build and Test tools over
shell commands; the Gradle commands above are the equivalents.

### Test safety — never run tests that touch real devices

Some tests under `extensions/src/test/java/.../external/` are integration tests
that connect to and CHANGE STATE of real hardware in the user's house:

- Solax inverter (`SolaxInverterModbusClientTest` — calls
  `setSelfUseMinimalSoc`, `setExportControlUserLimit`, `setPgridBias`,
  `setInverterOn`, `setBatteryMode` against the real Solax X3-Hybrid G4)
- Recuperation unit, boiler, air-conditioning, heat pump
- Anything reachable via Modbus or Ethernet device control

Rules:

- Never run `./gradlew :extensions:test` (no `--tests` filter) without explicit
  user permission.
- For filtered runs (`--tests <Name>`), first read the test source to verify it
  does not touch external HW. If it does, ask before running.
- `./gradlew compileJava compileTestJava` is always safe — it runs no tests.
- When the user says "run the tests", clarify scope; do not interpret it as
  "run everything".
- After code changes in the inverter / recuperation / boiler / AC layer, report
  that the build passed and explicitly state you cannot run HW-touching tests —
  the user should run them.

Reason: running these blindly could switch the inverter into Standby mid-day,
change battery SoC limits, disable export, close the recuperation unit, or
overheat the boiler. Manual recovery would be required; there is risk of
damage or discomfort.

### Never propose shifting the system clock

When designing tests or verifications, never suggest changing the user's system
clock (`date`, `timedatectl`, manually changing time in Windows/macOS, etc.) —
not even as a "temporary" trick.

Why: shifting the clock can cause unintended side effects the user does not
expect — log timestamps, file timestamps, certificates, cron jobs, lock files,
NTP resync.

Use instead:

- TZ-dependent UI behavior — emulate timezone in DevTools (Sensors panel) or
  set `TZ=...` env var for Node processes.
- Clock-skew / server-time fixes — let the user verify manually with their own
  strategy; in your plan, limit yourself to "user verifies manually" and do not
  suggest how to reset the clock.

## Deploy

Deploy only when the owner asks for it: the script restarts the application that runs the house.

1. Build the distribution, from `home-controller/`:

   ```shell
   ./gradlew clean build testClasses -x test
   ```

   Use exactly this command. `-x test` leaves the tests out, so no test touches a real device.
   The result is `app/build/distributions/home-controller-0.1.0.tar`.
2. Run the script of the target from `script/`:

   | Script | Target |
   | --- | --- |
   | `deploy-pi.sh` | the owner's house, configuration `chuma` (`PiConfigurator`); host `pi` over VPN or `pi.local` on the LAN |
   | `deploy-pi-petr.sh` | `pi-petr`, configuration `petr` (`PiPeConfigurator`); over WireGuard |
   | `deploy-pioa.sh` | `pioa` (`doc/rpi-oa-installation.md`); over WireGuard |

   The script copies the tar and `runJar-debug.sh` to `/usr/local/bin/homeAutomation/` on the Pi,
   and `finish-deploy.sh` unpacks it there and restarts the `homeAutomation` service. The `.bat`
   files are the Windows variants.

   **Owner's house: keep the lights.** A restart loses the state of the lights, so `deploy-pi.sh`
   saves it right before the restart and sets it again afterwards, with `script/lights_state.py`
   (`save <file>` / `restore <file>`, the latter waits for the application). Do the same by hand
   around any other restart of the application there.

   It covers the PWM lights (`/rest/pwmLights`): a light that was on gets its value again, a light
   that was off is left alone. A light set this way has no switch-off timer. Tell the owner which
   lights were set, and which could not be.
3. Check the start on the Pi: the `java` process runs and `out/app.log`, which starts anew with
   every start of the application, holds no `ERROR` line of a kind that the log before the deploy
   (`out/app-<date>-<n>.log.gz`) did not have. `Read failed` is an I/O error of
   the serial port to the bridge. A quiet line is no longer logged, and a damaged frame is the WARN
   `Damaged packet dropped` (seen right after the port is opened).

## Coding conventions

- Follow the existing style of the module you are editing. Mirror import order,
  spacing, and brace style.
- Java:
  - Descriptive names in `camelCase` for methods/variables, `UpperCamelCase`
    for classes.
  - Prefer explicit imports over wildcards.
  - Keep methods focused and small; avoid large, multi-responsibility methods.
  - Add tests in the corresponding module under `src/test/java` when fixing
    bugs or adding non-trivial features.
- Resources/Frontend (under `app/src/main/resources/servlet/content`):
  - Keep JS/CSS/HTML formatting consistent with neighboring files.
  - Large images (floor plans) should be optimized but lossless where possible.

## Working with Solax inverter / Modbus code

The header comment of `SolaxInverterModbusClient.java` references the spec at
`doc/inverter/solax_modbus_spec_3.34.md`. Always open that spec and grep for
the symbol before adding or modifying a getter/setter.

Key gotcha: Solax has separate read and write register maps. The same variable
lives at different addresses for read vs write:

- `SolarChargerUseMode` — read at `0x008B`, write at `0x001F`
- `SystemON_OFF` — write at `0x001C`
- `SelfUse_Discharge_MinSoC` — write at `0x0061`

Do not infer register addresses from commit messages, related code, or memory.
Look them up in the spec's "Write" section.

### Deployments without export

A deployment built with `hardMaxExportPower = 0` (`PiPeConfigurator`) has no permission from the grid
operator to feed the grid, and any export is fined. `InverterManager.isExportAllowed()` is the single
switch. Where it is false, nothing in the application may start an export — no option, no UI action, no
VPP mode:

- Existing guards: the feed-in priority timer (`getTimerBatteryMode`), force discharge
  (`isForceDischargeAllowed`), every VPP mode with PV or a discharging battery (`VppBatteryControl`),
  Pgrid bias `Grid` (`InverterHandler.applyAction`); the export limit register is never written there.
  The inverter dialog hides these settings (`needsExport` in `inverterItem.js`).
- Every new feature that writes to the inverter must check `isExportAllowed()` and have a test for the
  no-export case. Do not rely on the inverter's own export limit: in VPP modes it is
  measured only for a battery discharge without PV and with a limit above 0.
- The application does not correct the inverter's own settings there. It logs an error, once, when the
  stored export limit is not 0 or Pgrid bias is `Grid`.

## Repository hygiene

- Do not edit anything in `out/` or `*/out/` folders — they are generated.
- Keep changes minimal and localized; avoid broad refactors unless requested.
- When adding a new module or dependency, update `settings.gradle` and the
  relevant Gradle build files.
- Committed documentation (Markdown, code comments, this file) must not contain
  local secrets, credentials, tokens, or private LAN IP addresses. Use
  placeholders instead (e.g. `<mpd-host>`, `<inverter-ip>`,
  `192.168.x.x`/`<local-ip>`). Real host IPs and secrets belong in local,
  git-ignored config — never in git history.

## Commit messages

A commit that belongs to an issue in `doc/todo/` starts with the prefix `todo-NNN: `, where
`NNN` is the issue number as in its file name, e.g.
`todo-008: Wait for FreeKiosk in front after a wake`. This replaces the `(todo 008)` suffix
used in older commits. A commit that belongs to no issue has no prefix.

## Installation steps on the Pi

Every installation or configuration step done on the Raspberry Pi (`apt install`, mounts,
cron entries, downloaded data files, system settings, local config files) is written to
`../RaspberryPI/Install.md` (repo root), so the Pi can be rebuilt from that file. Write it
in the same change as the code that needs it; a step done by hand on the Pi and recorded
nowhere else does not count as done.

## When unsure

- If the task is ambiguous, ask the user to clarify (which module, expected
  behavior, how to run a demo).
- If a non-standard test or run process is required, request exact instructions
  before proceeding.
