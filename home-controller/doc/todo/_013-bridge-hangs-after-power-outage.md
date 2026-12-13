---
id: 013
title: The bridge node hangs after a power outage and the node bus stays dead
type: bug
status: done
priority: high
component: controller
created: 2026-12-12
resolved: 2026-12-13
---

# The bridge node hangs after a power outage and the node bus stays dead

**Status 2026-12-12:** open. The owner power cycled the bridge by hand on the same morning (see
"Recovery"). Items 3, 6 and 7 are dropped; firmware changes are limited to the bridge at home and
the other deployments keep the old firmware (see "Proposed fix"). Nothing in the code or firmware has changed yet. The root cause is a hypothesis (see
"Root cause"); the fixes in "Proposed fix" do not depend on it.

**Status 2026-12-12, later:** the implementation is planned, see "Implementation plan": application
steps A1–A4 (all deployments) and bridge firmware steps B1–B4 (one flash at home). Decided with the
owner on the way: the settle delay of item 4 is dropped, the fast bridge is hard-coded in the firmware
(no build switch), the serial reader fix (A3) belongs to this issue, and a keepalive between the
application and the bridge (B5) is not wanted. Still nothing implemented.

**Status 2026-12-12, evening:** the application steps A1–A4 are implemented and their unit tests
pass (commits `fe05081`, `8938253`, `6d8c596`); not deployed yet.

**Status 2026-12-12, night:** the firmware steps B1–B4 are written in `pic/node` and the source
builds with XC8 3.00 (commit `da5d2c0`). Nothing was flashed and nothing was tested on hardware: the
bench tests of "Verification and rollout" decide whether the firmware is right. Every installation stays on `LEGACY`. The firmware steps
B1–B4, the bench tests and the rollout are open. See the status lines in "Implementation plan".

**Status 2026-12-12, 23:05:** the owner flashed the bridge at home with the firmware of `da5d2c0`
(build time 2026-12-12 22:56) and the application with `PiConfigurator` on `FAST` is deployed there
(started 23:02, commit `adac69b`). The bridge answers at 125000 Bd and the
nodes answer through it. The bench tests were skipped, so the watchdog, the send timeout and the
handling of damaged frames are still not tested. `petr` and `pioa` are untouched.

**Status 2026-12-13, closed:** closed by the owner without the bench tests. The watchdog, the send
timeout and the handling of damaged frames have never been triggered on hardware; real operation
is the test, and the owner comes back to this issue if a problem shows. What runs where and what
is unchecked is in "Resolution".

## Summary

Deployment `chuma` (`PiConfigurator`). A power outage of a fraction of a second on 2026-12-12 rebooted
the Pi and every PIC node. The application started again, but the bridge (node 1) stopped talking
one second after the application opened the serial port and stayed silent until it was power cycled by
hand. All lights, PIRs, louvers and the floor heating relays were out of service for about 50 minutes.
Software could not recover it: the bridge firmware has no watchdog and no other way to reset it.

## Observed behavior

Logs on the Pi: `out/app.log` and `out/messages.log` of the start at 09:11:57; the log before the
outage is `out/app-2026-12-12-0.log.gz`.

- 09:11:29 last packet before the outage. The Pi booted at about 09:12 (`uptime`), the application
  logged its first line at 09:11:57.
- 09:12:06.935 the first read on `/dev/ttyUSB_CH340` failed with `CRC FAILED - too short packet: 1`
  (garbage on opening the port); the port was reopened and data flowed.
- 09:12:07.0 – 09:12:08.1 a burst of `MSG_OnReboot` from 28 nodes, the bridge included, all with
  `data=[6, 60]`: `RCON = 60` means a power-on reset (POR bit cleared) on every node.
- The application started to initialize the nodes. Responses were slow: node 10 answered `SetPortA`
  only after the third attempt (sent 07.633, response 07.858, timeout 100 ms), because the bridge was
  still forwarding the reboot burst to the UART at 19200 Bd.
- 09:12:08.088 the last packet ever received from the bridge (`nodeId=10, MSG_OnPortCPinChange`).
  Around that moment the application sent `InitializationFinished` to node 10 (08.086; node 10 answers
  it with an immediate heartbeat), `SetHeartBeatPeriod` and `SetPortA` to node 7 (08.087, 08.088) and
  `GetBuildTimeRequest` to node 10 (08.095).
- From then on no byte arrived: every node initialization ended `Initialization of node: ... FAILED`,
  the bridge did not answer packets addressed to itself (`SetHeartBeatPeriod`, `GetBuildTimeRequest`
  to node 1 at 09:12:50), and the reader thread logged a `SerialPortTimeoutException` and reopened the
  port every ~16 s. `messages.log` got outgoing packets only, and stopped at 09:13:01.
- The USB side was fine: CH340 enumerated as `/dev/ttyUSB1` (`/dev/ttyUSB_CH340` symlink), no USB error
  in `dmesg`.
- The other integrations (inverter, Futura, boiler) failed only until the network came up and then
  recovered on their own (last errors at about 09:21).
- In the retained app logs (since 2026-09-13) this is the only moment with five or more node reboots
  within a minute, so the situation is rare but not tested before. Restarts of the application by a
  deploy do not hit it: the nodes and the bridge keep running then.

### Recovery

- 09:53:53 the bridge alone was power cycled by hand: `nodeId=1, MSG_OnReboot, data=[0, 60]`. The
  application was not restarted.
- The other nodes had kept sending `OnReboot` every 10 s (counters such as 253 instead of the common
  6 of the outage), so they now came spread over ~12 s instead of in one burst.
- 09:53:53 – 09:54:05 all 36 nodes the application knows logged
  `Initialization of node: ... succeeded`, none `FAILED`. The bridge took the burst without trouble
  this time.
- Only transient errors right after the reconnect: one `No response` to `GetBuildTimeRequest` of
  node 1 and one failed `SetPin triak1:3.out4(node32.pinC4)` at 09:54:02.930, set successfully on the
  repeat 36 ms later.

## Expected behavior

After a power outage the system comes back on its own: the bridge forwards packets, every node is
initialized, and nothing waits for a person to power cycle a board.

## Root cause

**Confirmed:** the main loop of the bridge stopped. Even if the CAN bus were dead, a running bridge
would still send its own `OnReboot` to the UART every 10 s and answer packets addressed to node 1;
neither happened.

**Hypothesis:** the loop is stuck in the busy wait without timeout in `can_sendPacket`
(`pic/node/uart.c:226`, `while (MAPPED_CONbits.MAPPED_TXREQ);`), the caveat already listed in
`doc/nodes.md`. The wait ends only when the previous frame is sent. Contributing factors:

- The protocol uses the same CAN identifier (`SIDH = nodeId`) for a request to a node and for every
  packet from that node. When the bridge forwards a request to node N while node N sends its own
  frame, two transmitters use one identifier with different data, which CAN does not allow: the
  arbitration cannot separate them and the frame ends in a bit error. Around 09:12:08 exactly this
  could happen with node 10 (its forced heartbeat after `InitializationFinished` against the
  forwarded `GetBuildTimeRequest`). Why it would never resolve is not proven: once an error-passive
  node sends only a passive error flag, the other frame should get through.
- The bridge was overloaded: 28 reboot frames at once, the CAN FIFO has 8 buffers, the UART at 19200 Bd
  takes ~4.7 ms per frame, and the application repeats each unanswered request after 100 ms.
- Nothing can reset the bridge from outside: `WDTEN = OFF` (`pic/node/configuration_bits.c:25`),
  `MSG_ResetRequest` is handled by the stuck main loop, the CH340E has no line to MCLR, and the bridge
  is powered from the CAN connector, so switching off its USB port would not reset the PIC either.

Application side, found while reading the code:

- The nodes are initialized one at a time: `Node.doInitialization` holds the static
  `typeInitializationLock` (`Node.java:41`, `:506`). Each received packet is processed in a new thread
  of a cached pool (`AbstractPacketUartIO.java:28`), so every `OnReboot` (one per node every 10 s until
  it is initialized) queues another `initialize()` on that lock, duplicates included.
- `Node.initialize()` tries `doInitialization` up to 20 times with a 100 ms response timeout
  (`Node.java:484`). After `FAILED` the `OnReboot` branch still calls `setInitializationFinished()`
  (`Node.java:453`). When the bus is lossy rather than dead, a node may get `InitializationFinished`
  with its ports not configured; it then stops sending `OnReboot` and is never initialized again
  (`//todo: reboot device and try it again in case of failure!`, `Node.java:490`).
- The read timeout set in `PacketUartIO.initializePort` is 3600 s, yet the log shows a timeout every
  ~16 s. Not harmful, but worth understanding while touching the reader.
  - 2026-12-12, explained (not verified in the jSerialComm source): on Linux the timeout goes to the
    termios `VTIME`, one byte in tenths of a second. 3600 s = 36000 tenths, and 36000 mod 256 = 160,
    which is exactly 16.0 s.
  - The reader treats every `IOException` of `readImpl` as a broken port and closes and reopens it
    (`AbstractSerialPortConnection.java:64`). That covers the timeout (so a quiet bus, as on
    `pi-petr`, gets its port reopened after every 16 s of silence) and also every CRC failure of
    `PacketSerializer` (one damaged frame, as at 09:12:06.935). While the port is being reopened
    `outputStream` is null and a send from another thread ends in a `NullPointerException`.
    Fixed by step A3.

Firmware side, found while planning (2026-12-12). None of it is shown to be the cause of the hang:

- `uart_readPacket` (`pic/node/uart.c:95`) does not validate what it reads from the receive queue:
  - It stores up to 9 bytes into `receivedPacket.bytes[7]`. When a terminating byte is lost (UART
    overrun, full queue) two frames merge, and a ninth byte without a terminator is written one byte
    past `receivedPacket`. In the local build (XC8 3.00) that byte is a parameter of the interrupt
    routine and the write is harmless; the layout of the build in the bridge is not known.
  - A terminator at index 0 gives `dataLen = 255` (`char` is unsigned), which is not rejected before
    the CRC check.
  - A terminator at index 1 is consumed without `packetCount--`. The counter then stays above the
    number of frames in the queue, and the next call reads old bytes of the ring buffer as a frame.
- "The main loop stopped" is inferred from the silence on the UART. A bridge whose loop runs but which
  no longer acts as node 1 or no longer transmits would look the same. The owner rates such states
  as very unlikely (2026-12-12); they are not pursued, see B5.
- Receiving one UART byte costs about 100 instruction cycles (estimate from the local `-O0` build:
  the interrupt routine has 143 instruction words, `uart_putReceiveQueue` 44). This limits the baud
  rate of the fast bridge, see item 8.

## Proposed fix

Ordered by effect.

Firmware constraints (owner, 2026-12-12):

- The application runs on three isolated deployments. Only the owner's house (`chuma`,
  `PiConfigurator`) is within reach; the firmware of the other two (`petr` and `pioa`) will not be
  updated. Every change must keep working with the old firmware there.
- Reflashing all ~40 nodes is out of the question even at home: they are spread over the house, it
  would take two days. Firmware changes are realistic for the bridge only (and for a node that is
  reflashed for another reason), until firmware upload over the bus exists.

What this means for the items below:

| Item | Changes | Old firmware elsewhere |
| --- | --- | --- |
| 1, 2 | bridge firmware only, the wire protocol stays the same | works unchanged, just without the protection; no switch needed |
| 4, 5 | application only | works, all deployments get it |
| 8 | bridge firmware and application | needs the switch in the configurator |
| 6 | every node | dropped |

1. ✅ **Firmware: watchdog.** Enable the watchdog in software (`WDTEN = SWDTDIS` or `ON`, `SWDTEN = 1`
   after init) with a period of a few seconds and `CLRWDT()` once per main loop pass. Any stuck node
   then resets itself; a bridge reset is followed by `OnReboot` and a normal initialization. Check that
   no legitimate path (frequency change in `processSetFrequencyRequest`, start-up delay) runs longer
   than the period.
   - 2026-12-12: planned as step B3.
   - 2026-12-13: in the bridge at home and in nodes 19, 24 and 29. Never triggered.
2. ✅ **Firmware: timeout in `can_sendPacket`.** Bound the `TXREQ` wait (a loop counter scaled by
   `getCpuFrequency()`), then abort the frame (`TXABT` / clear `TXREQ`), count it in a diagnostic
   counter and go on. The bridge then drops a frame instead of stopping. Keep it even with the
   watchdog: a dropped frame is cheaper than a reset.
   After N timeouts in a row, reinitialize the CAN module (`setupCanBus`) or reset the PIC: a CAN
   module stuck in an error state would otherwise drop every frame while the main loop keeps
   clearing the watchdog.
   - 2026-12-12: planned as step B2, with a reinitialization of the CAN module and not a reset of
     the PIC.
   - 2026-12-13: in the bridge at home and in nodes 19, 24 and 29. Never triggered.
3. ❌ **Application: bridge silence alarm.** With 28 nodes and a 60 s heartbeat a packet arrives every
   ~2 s. When nothing arrives from the bridge for about 2 minutes, log one ERROR, show it in the UI /
   metrics and send a notification; log recovery once. Optional: send `EchoRequest` to node 1 first to
   tell a silent bus from a dead bridge.
   - 2026-12-12, decided by the owner: not wanted. A dead bus is obvious at once in the house, and
     the log already holds plenty of errors when it happens.
4. ✅ **Application: gentler start-up after a mass reboot.** Drop duplicate `OnReboot` handling for a
   node whose initialization is queued or running; wait a few seconds after the first `OnReboot` burst
   before initializing; consider a longer response timeout (e.g. `SLOW_RESPONSE_TIMEOUT`) or a small
   back-off between attempts while many nodes are pending, so the retries do not flood the bridge.
   - 2026-12-12: the duplicate `OnReboot` handling is planned as part of step A1, the retry policy as
     step A2.
   - ❌ 2026-12-12, decided with the owner: no wait after the `OnReboot` burst. It would delay the
     restart of a single node too, unless the application learns to tell a burst from one reboot.
     It would help only partly: the nodes repeat `OnReboot` every 10 s all at once and the
     initialization of 36 nodes took 12 s, so the next burst arrives in the middle anyway. The
     benefit is not shown: 28 `OnReboot` frames take about 90 ms of the 1.1 s on the UART. Steps A1
     and A2 already lower the load.
5. ✅ **Application: do not mark a failed node initialized.** Send `InitializationFinished` only after
   a successful `doInitialization`; after `FAILED`, try `reset()` on the node (it reboots and asks
   again) or leave it uninitialized so its next `OnReboot` triggers a new attempt.
   - Why it matters: a node sends `OnReboot` every 10 s until it gets `InitializationFinished`, then
     switches to `OnHeartBeat` for good (`pic/node/main.c:151`, `:211`). `InitializationFinished` is
     sent without waiting for a response, so on a lossy bus it can get through after all 20
     `SetPort` attempts failed (about 2 s of lost responses is enough). The node then keeps its
     power-on port state: all pins inputs, event mask 0. It reports no input change (PIRs, buttons
     dead) and drives no output (`SetPin` writes the value, not TRIS, so a relay stays off while the
     application logs `set to: 1`). It sends normal heartbeats, so it looks healthy, and it never
     sends `OnReboot` again; only a reboot of that node (power outage, by hand) recovers it, and the
     nodes get no watchdog (their firmware stays). On 2026-12-12 this did not happen only because
     the whole bridge was dead and no `InitializationFinished` reached the nodes.
   - 2026-12-12, decided with the owner: no `reset()`. After `FAILED` the application sends nothing;
     the node keeps sending `OnReboot` every 10 s and the next one starts a new attempt by itself.
     Call `setInitializationFinished()` and the `onInitialized` listeners only after a successful
     initialization.
   - `initialize()` is called from the listener `NodeListener.onReboot`, not by `Node` itself, so its
     result has to get back to the `OnReboot` branch in `Node` (return value or a flag in `Node`).
   - Together with item 4: a repeated `OnReboot` must not queue another initialization while one is
     queued or running.
   - Application only, works with the old firmware: all three deployments get it.
   - 2026-12-12: planned as step A1.
6. ❌ **Protocol (longer term):** separate the identifiers of requests and of node packets (e.g. one
   bit of `SIDL` or of the extended ID for the direction), so a request and a node packet never share
   an identifier. Needs every node reflashed together with the bridge, plus a Java change; decide after
   items 1 and 2 show whether it is still needed.
   - 2026-12-12, decided by the owner: dropped. It needs all ~40 nodes reflashed, which is not
     feasible (two days of work at home, impossible on the other deployments). Maybe later, once
     firmware upload over the bus exists.
7. ❌ **Hardware (optional):** wire CH340E `RTS#` through a transistor to MCLR of the bridge so the
   application can reset the bridge itself when it stops answering (detection would be needed only
   for this, see item 3).
   - 2026-12-12, decided by the owner: dropped. The watchdog (item 1) resets a stuck bridge by
     itself, and a bridge whose loop runs but whose CAN is stuck is handled in firmware (item 2).
     A hardware change is not possible on the remote deployments anyway.
8. ✅ **Faster bridge, selected per deployment.** The UART at 19200 Bd (~4.7 ms per frame) is 3–4
   times slower than the CAN bus (~1–1.8 ms per frame), so a burst like the 28 reboot frames fills
   the 8-buffer CAN FIFO of the bridge and the bridge falls behind.
   - Firmware, bridge only (`nodeId == NODE_ROUTER`): run at 16 MHz from the internal oscillator
     right after start, CAN prescaler set so the bus stays at 62.5 kb/s (BRP = 15), UART at
     250000 Bd (`SPBRG = 15`, exact) or 115200 Bd (`SPBRG = 34`, -0.8 %). The heartbeat period already
     scales with `getCpuFrequency()`. Not possible without a firmware change: at 1 MHz only
     19231, 41667, 62500, 125000 and 250000 Bd can be set, and the PIC at 250 000 instructions per
     second cannot serve a byte every ~40 instructions (62500 Bd) in the receive interrupt.
   - Application: a bridge firmware generation in the configurator, e.g. `LEGACY` (1 MHz,
     19200 Bd) and `FAST` (16 MHz, 250000 Bd). The default in `AbstractConfigurator` is `LEGACY`;
     only `PiConfigurator` overrides it. A generation rather than a bare baud rate, so further
     behaviour that depends on the bridge firmware can hang off the same switch. The value belongs to
     the hardware of the installation, so it lives in the configurator (in git), not in the local
     `cfg/app.properties`.
   - `Main` creates `PacketUartIO` with the fixed `19200` before the configurator is chosen (the
     configurator needs `NodeInfoRegistry`, which needs `PacketUartIO`). The port is opened only in
     `packetUartIO.start()` after `configure()`, so the baud rate can be set once the configurator
     is known; a small reordering in `Main`.
   - A wrong switch leaves the bridge silent and the whole house dead. Chosen approach (variant 1 of
     three considered): the switch defaults to the old firmware and is changed only at home. Reflash
     the bridge and deploy the application together while the owner is at home, with the old `.hex`
     at hand to roll back. Check after the flash that the bridge reports the new build time
     (`MSG_GetBuildTimeRequest`, `NodeInfoRegistry`).
   - Rejected variants: an automatic fallback to the other baud rate when no valid packet arrives
     (more logic in the reader thread, not needed while the switch changes only at home), and a new
     firmware that boots at 19200 Bd and is switched by a message (fully compatible, but after every
     bridge reset, watchdog included, the application must notice and switch again: fragile exactly
     after a power outage).
   - Does not fix the hang itself; items 1 and 2 do. It removes the overload that came before it.
     Do it in the same flash of the bridge as items 1 and 2.
   - 2026-12-12, baud rate: 125000 Bd (`SPBRG = 31`) is planned instead of 250000 Bd. At 16 MHz and
     250000 Bd a byte arrives every 160 instruction cycles and the receive interrupt takes about 100
     of them, so receiving and sending at once would leave nothing for the main loop. At 125000 Bd
     the divider is exact on the PIC and on the CH340, and a 9-byte frame takes 0.72 ms, less than a
     frame on the CAN bus, so the UART is no longer the bottleneck. To be confirmed on the bench.
   - 2026-12-12, decided by the owner: the bridge firmware is fast always, with no build switch. The
     firmware of the other deployments is not rebuilt, so the source needs no slow variant; it stays
     in the git history. The switch in the application stays. A bridge board replaced on `petr` or
     `pioa` would get the fast firmware, and their configurator is switched in the same step.
   - Planned as steps A4 and B4.

Testing: items 4 and 5 can be tested with a fake `IPacketUartIO` in unit tests, item 8 on the
application side by a test that each configurator gives the expected generation (only
`PiConfigurator` is `FAST`). Items 1, 2 and the firmware part of 8 need a bench node; the hang can be
provoked by disconnecting the CAN bus from the bridge (no ACK, `TXREQ` never clears) while the
application sends a request through it. Never test by switching off the power of the house.

Docs to update with the fix: `doc/nodes.md` (topology and baud rate per firmware generation,
caveats, lifecycle).

## Implementation plan

**Status 2026-12-12:** planned with the owner, nothing implemented yet.

**Status 2026-12-12, evening:** A1–A4 implemented: A1 and A2 in `fe05081`, A3 in `8938253`, A4 in
`6d8c596`. Not deployed. B1–B4 and the rollout are open.

**Status 2026-12-12, night:** B1–B4 written and compiled (XC8 3.00, 5967 bytes of program, 5653
before) in `da5d2c0`, not flashed, not tested on the bench.

**Status 2026-12-12, 23:05:** different from the order below: the bridge at home was flashed and the
application deployed with `FAST` before any bench test (rollout step 3 before step 2). B1–B4 stay ⏳
until the cases of step 2 are tested.

Order: the application first (steps A1–A4, deployable to all three deployments at any time, the
bridge switch on `LEGACY` everywhere), then the firmware on the bench (B1–B4), then the flash of the
bridge at home together with the deploy that switches `PiConfigurator` to `FAST`.

### Application (all deployments)

- ✅ **A1 (items 5 and 4): initialization result and duplicate `OnReboot`** (`Node.java:449`, `:469`).
  - 2026-12-12: done in `Node` (`onRebootReceived`, `initialize()`), tests in `NodeOfflineTest`.
    The optional wait for the heartbeat after `InitializationFinished` is not done: a firmware that
    does not send it would add an ERROR `No response` to every initialization, and the firmware of
    the other deployments cannot be checked.
  - `Node.initialize()` returns `boolean` and records a failure in a flag of `Node`. The `OnReboot`
    branch clears the flag, calls the `onReboot` listeners and, when the flag is set, ends without
    `setInitializationFinished()` and without the `onInitialized` listeners. `Listener.onReboot`
    keeps its signature; a listener that does not call `initialize()` behaves as before.
  - After `FAILED` nothing is sent to the node. One WARN says that the node waits for its next
    `OnReboot`.
  - A flag in `Node` (`AtomicBoolean`) marks an initialization that is queued or running. An
    `OnReboot` that arrives meanwhile starts nothing.
  - Such an `OnReboot` is still checked: when the initialization is running and the counter in
    `data[0]` did not grow since the previous `OnReboot`, the node rebooted again. The result of the
    running initialization is then thrown away and `InitializationFinished` is not sent. The counter
    wraps after 256 messages; a false hit costs one more round 10 s later.
  - Optional: after `InitializationFinished` wait for the heartbeat that the node sends at once
    (`pic/node/main.c:149`) and repeat the message up to twice when it does not come. Never a
    failure: the firmware of the other deployments is not known to send it.
  - Tests with a fake `AbstractPacketUartIO` that answers from a script: success; every `SetPort`
    unanswered (no `InitializationFinished`, no `onInitialized`, the next `OnReboot` starts a new
    attempt); a duplicate `OnReboot` during a running initialization (one initialization only); an
    `OnReboot` with a counter that did not grow (no `InitializationFinished`).
- ✅ **A2 (item 4): retry policy** (`Node.java:484`).
  - 2026-12-12: done, `INITIALIZATION_ATTEMPTS = 5`, pauses of 100, 200, 400 and 800 ms. 5 attempts instead of 20, with a growing pause
  between them (about 100 ms doubling), slept outside `typeInitializationLock` so other nodes go
  on. A node that still fails is tried again at its next `OnReboot` (A1).
- ✅ **A3: serial reader** (`AbstractSerialPortConnection`, `PacketUartIO`, `PacketSerializer`).
  - 2026-12-12: done. `PacketFormatException` for a damaged frame (logged as the WARN
    `Damaged packet dropped`), read timeout 10 s and ignored, test `PacketUartIOReaderTest` in the
    `base` module. The check on `pi-petr` waits for the deploy.
  - A CRC failure gets its own exception type; the reader logs it and reads on. `PacketSerializer`
    already clears its buffer.
  - A read timeout is not an error: read on. Set a timeout that fits `VTIME` (at most 25 s) or none.
  - The port is closed and reopened only after another `IOException` (USB unplugged).
  - A send while no port is open throws an `IOException`, not a `NullPointerException`.
  - Test: a stream with a damaged frame followed by a good one gives the good packet.
  - After the deploy check `pi-petr`: the regular `Read failed` lines are gone and packets arrive.
- ✅ **A4 (item 8): bridge firmware generation.**
  - 2026-12-12, 23:02: `PiConfigurator` returns `FAST`, `BridgeFirmwareTest` expects it; deployed
    at home, log line `Bridge firmware: FAST, 125000 Bd`. Commit `adac69b`.
  - 2026-12-12: the switch is done (`BridgeFirmware`, `AbstractConfigurator.getBridgeFirmware()`,
    `PacketUartIO.setBaudRate()`, `Main`), test `BridgeFirmwareTest`. Open: `PiConfigurator` on
    `FAST`, together with the flash of the bridge; the test then expects `FAST` for it.
  - `enum BridgeFirmware { LEGACY(19200), FAST(125000) }`; `AbstractConfigurator.getBridgeFirmware()`
    returns `LEGACY`.
  - `PacketUartIO.setBaudRate()`, called by `Main` after the configurator is chosen and before
    `packetUartIO.start()`; one INFO line with the generation and the baud rate.
  - `PiConfigurator` returns `FAST` only in the commit that is deployed with the flash of the bridge.
  - Test: every configurator gives the expected generation.

### Firmware (bridge at home, one flash)

- ✅ **B1: `uart_readPacket`** (`pic/node/uart.c:89`).
  - 2026-12-13: runs in the bridge at home. Damaged frames were not sent to it on purpose; closed
    without that test.
  - 2026-12-12: written. The expectations of `testUart01` in `UnitTest1.c` still hold by reading;
    the test was not run. Accept a terminator only at index 3 to 8; keep
  the eighth-bits byte in a local variable and write nothing past `bytes[6]`; decrement `packetCount`
  whenever a terminator is consumed; count everything else as a receive error. A cheap correction,
  not the cause of the hang. Only the bridge runs this code.
- ✅ **B2 (item 2): timeout in `can_sendPacket`** (`pic/node/uart.c:226`).
  - 2026-12-13: runs in the bridge at home; `canSendTimeoutCount` was 0 on 2026-12-12, so the
    timeout has never fired. Closed without the test with the bus disconnected.
  - 2026-12-12: written. A pass of the wait loop takes 15 instruction cycles in the listing, so
    1700 passes per MHz give about 100 ms. After the abort the code waits up to about 5 ms for
    `TXREQ` to clear and starts the CAN module again when it does not. The prescaler is kept in
    `canBaudRatePrescaler` by `setupCanBus`, not read from `BRGCON1`. How the ECAN module behaves
    after the abort and in the restart is not verified; the bench test with the bus disconnected
    decides.
  - Bound the `TXREQ` wait to about 100 ms with a loop counter scaled by `getCpuFrequency()`.
  - On a timeout abort the stuck frame (clear `TXREQ`), increment `canSendTimeoutCount` and send the
    new frame. The counter is a RAM variable, readable with `ReadRam` at the address from the map
    file.
  - After 3 timeouts in a row call `setupCanBus()` with the current prescaler. Not a reset of the
    PIC: on a dead bus the bridge would reset in a loop and lose its own state.
  - The wait in `switchCanBusToConfigMode` stays without a timeout; the watchdog covers it.
- ✅ **B3 (item 1): watchdog.**
  - 2026-12-13: runs in the bridge at home; no reset with cause 55 has been seen, so the watchdog
    has never fired. Closed without a test.
  - 2026-12-12: written. `CONFIG2H` in the built hex is `0x26` (controlled by `SWDTEN`, 1:512).
    The copy of `RCON` is `resetCause`; `CM` is set back too. Expected values in `OnReboot`: 60
    power-on, 55 watchdog, 47 `ResetRequest`, 63 reset pin. The watchdog is not enabled in a debug
    build and with `RUN_TESTS`. The reset cause in the application log is not done.
  - `WDTEN = ON` (controlled by software, so a debug build can leave it off), `WDTPS = 512` (about
    2 s), `SWDTEN = 1` as the first statement of `main`; remove `SWDTEN = 0` in `InitApp`
    (`pic/node/user.c:71`).
  - `CLRWDT()` once per pass of the main loop and inside the start-up delay loop
    (`pic/node/main.c:60`).
  - Copy `RCON` at the start of `main`, before the first `CLRWDT()`, and send the copy in `OnReboot`:
    the `TO` bit goes back to 1 with the first `CLRWDT()` and a watchdog reset would not show. Then
    set the `POR`, `BOR` and `RI` bits, so the next reset shows its own cause.
  - Optional, application: decode the reset cause in the `Reboot received` log line.
- ✅ **B4 (item 8): fast bridge**, in the `nodeId == NODE_ROUTER` branches, with no build switch.
  - 2026-12-13: in operation at home since 2026-12-12, 23:02, at 125000 Bd.
  - 2026-12-12: written. `BRIDGE_CPU_MHZ 16` in `system.h`; `setupCanBus(getCpuFrequency() - 1)`
    for every node, which is 0 at 1 MHz as before. The LED counter stays a `char` and is set to 255
    (a shorter blink than at 1 MHz) instead of getting a wider type.
  - `configureOscillator(16)`, `setupCanBus(15)`, `setupUart(0, 31)` (125000 Bd).
  - `heartBeatPeriod = 20 * getCpuFrequency()` in `InitApp` (`pic/node/user.c:85` sets a fixed 20,
    which would be 0.6 s at 16 MHz).
  - `switchBridgeLedOffCounter` (`pic/node/main.c:241`) is a `char`; 23 scaled by 16 does not fit.
  - The debounce of inputs is counted in passes of the main loop, so it is about 16 times shorter
    on the fast bridge. The bridge at home has no device; write it to `doc/nodes.md`.
- ❌ **B5: keepalive between the application and the bridge** (an `Echo` to node 1 every 30 s, the
  bridge resets itself after 2 minutes without a packet for node 1).
  - 2026-12-12, decided by the owner: not wanted. It guards against a bridge whose main loop runs
    but which is deaf or mute, and such states are very unlikely; there is no evidence of one.

### Verification and rollout

1. ✅ Application: unit tests of A1–A4, none of them touching a real device. Deploy to the three
   deployments when the owner asks; it does not depend on the firmware.
   - 2026-12-13: deployed at home only. `petr` and `pioa` get A1–A4 with their next deploy, on
     `LEGACY`.
   - 2026-12-12: `NodeOfflineTest`, `PacketUartIOReaderTest` and `BridgeFirmwareTest` pass.
     Three older tests failed before the change and still fail:
     `PacketSerializerTest.testReadPacketByParts` (expects `null` at the end of the stream, gets an
     `EOFException`) and `PacketUartIOTest.testRequestResponse` and `testListeners` in the
     `controller` module (they send without an open port and expect listeners to be called in the
     calling thread). Not deployed.
   - 2026-12-12: `testReadPacketByParts` described a behaviour the serializer has not had since at
     least 2022 (`null` at the end of the stream, the unfinished packet kept). Rewritten as
     `testEndOfStreamInsidePacket`: the end of the stream throws an `EOFException` and the next
     packet is read from its beginning. `PacketSerializerTest` passes; the two `PacketUartIOTest`
     tests still fail.
2. ❌ Firmware on the bench (a bridge board, one node, the CH340 on a computer):
   - 2026-12-13, decided by the owner: not done. No further firmware is flashed for a test, and
     the test with the bus disconnected from the powered bridge (the send timeout) was not done
     either. Real operation shows whether the firmware holds.
   - CAN bus disconnected: the bridge keeps answering `Echo` to node 1, `canSendTimeoutCount` grows,
     and the traffic continues after the bus is connected again, without a reset.
   - A test build that stops in a loop on `MSG_OnDebug`: the bridge comes back with `OnReboot` and
     `TO = 0` in the reset cause.
   - Damaged frames sent to the UART (a lost terminator, a lone byte, 9 and more bytes without a
     terminator): the bridge stays in sync and answers the next `Echo`.
   - A flood of `Echo` requests at 125000 Bd: no UART overrun (`uartReceiveBufferErrCount`), no CRC
     failure in the application log.
3. ✅ At home: read the current firmware out of the bridge with the PICkit first (code protection
   is off) and keep it as the `.hex` to roll back to. Flash the bridge and deploy the application
   with `PiConfigurator` on `FAST` together. Check the build time of node 1 and that every node logs
   `Initialization of node: ... succeeded`.
   - ✅ 2026-12-12, 23:02: flashed by the owner and deployed. Node 1 reports the build time
     2026-12-12 22:56 and reset cause 60 (power-on); its initialization succeeded. The other nodes
     were not rebooted, so they logged no initialization; within a minute 36 nodes (the bridge
     included) got a `GetBuildTimeRequest` after their first heartbeat and all 36 answered. In the first minute the log has two `Damaged packet
     dropped` lines right after the port was opened, no `Read failed` and no `No response`. Not
     known here: whether the old firmware was read out first.
   - 2026-12-12, 23:15: the owner switched off the Pi (after `poweroff`), the bus and all nodes and
     switched them on together. All 36 nodes were initialized, none `FAILED`, no `Read failed`; the
     bridge reported reset cause 60. 35 nodes were initialized within 2 s of the first `OnReboot`.
     Node 31 followed 10 s later with its next `OnReboot` (counter 8): its first one did not
     arrive, and two `Damaged packet dropped` lines stand at the start of that burst. One
     `GetBuildTimeRequest` to node 61 got no answer and its retry did. Where these two packets
     were lost (UART at 125000 Bd, CAN FIFO of the bridge) is not known; the counters of the
     bridge were not read.
   - Same start, not caused by the bridge: `SetPin triak1:3.out4(node32.pinC4) failed` five times.
     An action set that pin 0.2 s after the `OnReboot` of node 32 and before its initialization,
     so the pin was still an input and read back 1. Its first attempt got `No response` while a
     second request to node 32 waited for the same `SetPortResponse`.
   - 2026-12-12, 23:24: counters of the bridge read through the new `memory` parameter of the node
     detail page (commit `0b3ef28`, deployed at 23:23, the bridge was not reset by it), 10 minutes after the start:
     `uartReceiveBufferErrCount` 0, `uartReceiveCrcErrCount` 17, `canSendTimeoutCount` 0,
     `canReceiveMismatch` 0, `canReceiveLongMsgCount` 0, `resetCause` 60, `COMSTAT` 0,
     `RXERRCNT` 0, `TXERRCNT` 30. Over the next minute and about 100 forwarded requests no counter
     grew and `TXERRCNT` fell to 0. So the bridge had no UART overrun, no CAN receive overflow and
     no send timeout. The 17 damaged frames from the Pi are not explained: the port was opened
     twice and closed once in that time, and no value from before is known.
   - Same reading on the other nodes (`COMSTAT`, `RXERRCNT`, `TXERRCNT`): node 61 had `TXERRCNT`
     124 with the transmit warning set, node 18 had 83; both fall by one with every frame they
     send and did not grow during the reading. Every other node had 0. This is the state of those
     two nodes on the CAN bus, not of the bridge; whether it was the same before the new bridge
     firmware is not known. Node 61 is the node whose `GetBuildTimeResponse` was missing.
   - Nodes 2–17, 34, 35 and 39 have the receive overflow flag set in `COMSTAT` (64), nodes 18–33
     and 61 do not. The split matches the start-up delay in `main.c`: `2000 * (nodeId - 1)` is
     computed in a 16-bit `int`, so for node 18 and above it overflows and nodes 18–33 and 61 start
     with no delay, while the others wait with the CAN module already receiving. A reading, not
     tested. The old firmware of those nodes has the same code.
4. ✅ `doc/nodes.md`: topology and baud rate per firmware generation, the watchdog and the send
   timeout in the caveats, the lifecycle after a failed initialization, the debounce on the fast
   bridge, and the note about a replaced bridge on `petr` or `pioa`.
   - 2026-12-12: the baud rate per generation, the serial reader and the lifecycle after a failed
     initialization are written. The firmware parts wait for B1–B4.
   - 2026-12-12, night: the firmware parts are written too (watchdog, send timeout, reset cause,
     16 MHz bridge, debounce, replaced bridge), as a description of the source and with the note
     that the bridges in the field run older builds.
   - 2026-12-13: added that the watchdog and the send timeout have not been triggered on hardware.

## Resolution

Closed on 2026-12-13 by the owner, without the bench tests.

What runs:

- Application, at home: an initialization that failed is not reported to the node as finished, a
  repeated `OnReboot` starts no second initialization, the serial reader drops a damaged frame and
  reads on, and the bridge generation is chosen by the configurator (`fe05081`, `8938253`,
  `6d8c596`, `adac69b`).
- Bridge at home: the firmware of `da5d2c0` at 16 MHz and 125000 Bd, with the watchdog and the
  send timeout. Nodes 19, 24 and 29 got the same watchdog and timeout with todo 014; every other
  node keeps its old build.
- One test of the original case passed: on 2026-12-12 at 23:15 the Pi, the bus and all nodes were
  switched off and on together and all 36 nodes were initialized.

Not tested, accepted by the owner:

- The watchdog has never fired (no reset with cause 55) and the send timeout has never fired
  (`canSendTimeoutCount` 0). How the ECAN module behaves after the abort of a frame and in the
  restart of the module is not verified.
- Damaged frames, a lost terminator and a flood at 125000 Bd were not sent to the bridge on purpose.
- The root cause of the hang of 2026-12-12 stays a hypothesis.

Left as found:

- 17 CRC errors on the UART of the bridge in its first 10 minutes, `TXERRCNT` 124 on node 61 and
  83 on node 18, and one lost `OnReboot` of node 31: not explained.
- `PacketUartIOTest.testRequestResponse` and `testListeners` failed before the change and still
  fail.
- `petr` and `pioa` have neither the new application nor a new bridge firmware.
- Whether the old firmware of the bridge was read out before the flash is not recorded.

If the bus goes dead again: read `resetCause` and `canSendTimeoutCount` of the bridge first
(`doc/nodes.md`, "Reading node memory") and reopen this issue with them. For a test without a
flash, disconnect only the data wires of the bus from the powered bridge: it has to keep answering
and `canSendTimeoutCount` has to grow.
