---
id: 013
title: The bridge node hangs after a power outage and the node bus stays dead
type: bug
status: open
priority: high
component: controller
created: 2026-12-12
---

# The bridge node hangs after a power outage and the node bus stays dead

**Status 2026-12-12:** open. The owner power cycled the bridge by hand on the same morning (see
"Recovery"). Items 3, 6 and 7 are dropped; firmware changes are limited to the bridge at home and
the other deployments keep the old firmware (see "Proposed fix"). Nothing in the code or firmware has changed yet. The root cause is a hypothesis (see
"Root cause"); the fixes in "Proposed fix" do not depend on it.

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

1. ⬜ **Firmware: watchdog.** Enable the watchdog in software (`WDTEN = SWDTDIS` or `ON`, `SWDTEN = 1`
   after init) with a period of a few seconds and `CLRWDT()` once per main loop pass. Any stuck node
   then resets itself; a bridge reset is followed by `OnReboot` and a normal initialization. Check that
   no legitimate path (frequency change in `processSetFrequencyRequest`, start-up delay) runs longer
   than the period.
2. ⬜ **Firmware: timeout in `can_sendPacket`.** Bound the `TXREQ` wait (a loop counter scaled by
   `getCpuFrequency()`), then abort the frame (`TXABT` / clear `TXREQ`), count it in a diagnostic
   counter and go on. The bridge then drops a frame instead of stopping. Keep it even with the
   watchdog: a dropped frame is cheaper than a reset.
   After N timeouts in a row, reinitialize the CAN module (`setupCanBus`) or reset the PIC: a CAN
   module stuck in an error state would otherwise drop every frame while the main loop keeps
   clearing the watchdog.
3. ❌ **Application: bridge silence alarm.** With 28 nodes and a 60 s heartbeat a packet arrives every
   ~2 s. When nothing arrives from the bridge for about 2 minutes, log one ERROR, show it in the UI /
   metrics and send a notification; log recovery once. Optional: send `EchoRequest` to node 1 first to
   tell a silent bus from a dead bridge.
   - 2026-12-12, decided by the owner: not wanted. A dead bus is obvious at once in the house, and
     the log already holds plenty of errors when it happens.
4. ⬜ **Application: gentler start-up after a mass reboot.** Drop duplicate `OnReboot` handling for a
   node whose initialization is queued or running; wait a few seconds after the first `OnReboot` burst
   before initializing; consider a longer response timeout (e.g. `SLOW_RESPONSE_TIMEOUT`) or a small
   back-off between attempts while many nodes are pending, so the retries do not flood the bridge.
5. ⬜ **Application: do not mark a failed node initialized.** Send `InitializationFinished` only after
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
8. ⬜ **Faster bridge, selected per deployment.** The UART at 19200 Bd (~4.7 ms per frame) is 3–4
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

Testing: items 4 and 5 can be tested with a fake `IPacketUartIO` in unit tests, item 8 on the
application side by a test that each configurator gives the expected generation (only
`PiConfigurator` is `FAST`). Items 1, 2 and the firmware part of 8 need a bench node; the hang can be
provoked by disconnecting the CAN bus from the bridge (no ACK, `TXREQ` never clears) while the
application sends a request through it. Never test by switching off the power of the house.

Docs to update with the fix: `doc/nodes.md` (topology and baud rate per firmware generation,
caveats, lifecycle).
