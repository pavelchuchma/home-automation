# Nodes (PIC boards on the CAN bus)

How the PIC nodes work, how the controller talks to them through the bridge
node, and which pins are off limits. The node firmware lives next to this
project in `pic/node` (repo root); the boards are described in
[`pcb/pcb-boards.md`](../../pcb/pcb-boards.md).

## Topology

```
home-controller (Pi)  --USB/serial-->  node 1 (bridge)  --CAN 62.5 kb/s-->  nodes 2..n
```

- Every node is the same [generic PIC board](../../pcb/pic-board/pic-board.md):
  PIC18F26K80, MCP2551 CAN transceiver, three 8-pin device connectors
  (`PORT1`..`PORT3`, 6 I/O pins each) and a CAN connector that also powers the board.
- Node 1 is an ordinary board with the
  [USB-CAN bridge](../../pcb/usb-bridge/usb-bridge.md) (CH340E USB/TTL module
  and a packet LED) plugged into `PORT3`. Only `PORT3` carries the PIC UART pins.
- The serial port is `system.bridge.port` in `cfg/app.properties`. The baud
  rate follows the firmware generation of the bridge, which the configurator
  of the installation gives (`AbstractConfigurator.getBridgeFirmware()`):
  `LEGACY` is 19200 Bd (bridge at 1 MHz), `FAST` is 125000 Bd (bridge at
  16 MHz). A wrong generation leaves the bridge silent.
- The source in `pic/node` builds a `FAST` bridge. The bridge at home
  (`PiConfigurator`) runs it; the bridges of the other installations still run
  an older `LEGACY` build. A bridge board replaced there gets the fast
  firmware, and its configurator is switched in the same step.

## Firmware (`pic/node`)

- MPLAB X project (`nbproject/`), XC8 compiler, internal RC oscillator: 1 MHz
  by default, 16 MHz on the bridge (`BRIDGE_CPU_MHZ` in `system.h`). The
  application switches a node to 2, 4, 8, 16 or 64 MHz (16 MHz with the PLL)
  with `MSG_SetFrequencyRequest`, when a device on it asks for that.
- One source for all nodes. The node ID is compiled in: `#define NODE_ID` in
  `system.h`, so each node gets its own build. The `NodeId` enum lists only
  1..26, but nodes with higher IDs exist (see the configurators); the enum
  enforces nothing.
- Main loop (`main.c`): read a packet from the UART queue, otherwise from the
  CAN FIFO; process it if `nodeId` matches; send the heartbeat / reboot
  message when the timer fires; run the software PWM; check inputs every 4th
  iteration. The NOPs keep both branches the same length for the software PWM.
- Software PWM (`MSG_SetManualPwmValueRequest`, LDD boards and dimmed switch
  indicators): 48 steps. The main loop steps it, so its frequency follows the
  length of the loop: about 500 Hz at 16 MHz with pins on all three ports. At
  64 MHz Timer2 steps it in the interrupt routine instead, at a fixed
  frequency given by its period register: 4 MHz / (`PR2` + 1) / 48. The
  firmware sets `PR2 = 82`, 1004 Hz, at the cost of about 28 % of the CPU
  time. The 64 MHz clock and the Timer2 step are in the source since todo 014
  and run on the three LDD nodes at home; a build older than that falls back
  to 1 MHz when asked for 64 MHz and leaves the bus. `LddBoardDevice` asks
  for 64 MHz and for `PR2 = 191`, 434 Hz, which `Node` writes at the end of
  the initialization: the LED strips are audible near 500 Hz and 1 kHz.
  `/rest/nodes/action?id=<node>&action=pwmPeriod&val=<PR2>` (82 to 255)
  changes the period of a running node until it reboots.
- Bridge behaviour is just `if (nodeId == NODE_ROUTER)` branches: it sets up
  the UART, handles packets addressed to node 1 itself, forwards everything
  else UART -> CAN and CAN -> UART, sends its own messages straight to the UART
  and blinks the packet LED on RB1 (active low) on forwarded packets.
- Start-up is staggered by about 136 ms per node ID (node 29 waits 3.8 s) so
  the nodes do not boot in the same instant. In a build older than todo 014
  the delay was `2000 * (nodeId - 1)` loop passes in a 16-bit `int`, which
  overflows from node 18 up: those nodes start with no delay at all.
- Watchdog of about 2 s, enabled in software at the start of `main` (not in a
  debug build) and cleared once per pass of the main loop. A node whose main
  loop stops resets itself and asks for initialization again.
- `can_sendPacket` waits at most about 100 ms for the previous frame to be
  sent. Then it drops that frame, counts it in `canSendTimeoutCount` (a RAM
  variable, see "Reading node memory") and sends the new one. After 3 timeouts in a row it starts the CAN module again.
- The watchdog, the send timeout and the 16 MHz bridge are in the source since
  todo 013. A node keeps the build it was flashed with: its build time is on
  the node info page. Neither the watchdog nor the send timeout has been
  triggered on hardware yet.

## Protocol

A packet is `nodeId, messageType, 0..5 data bytes`. `nodeId` is the target of
a request and the source of a response or event; a node always answers with
its own ID. Message types are in `Constants.h` and mirrored in
`MessageType.java`; the order of `MSG_SetPortA..D` and
`MSG_OnPortXPinChange` is relied on by the Java side.

### UART framing (`uart.c` <-> `PacketSerializer`)

- Every byte except the last has bit 7 set; the last byte (bit 7 clear) is the
  CRC and ends the frame.
- The original bit 7 of each byte travels in the last-but-one byte
  ("eighth bits"), bit 0 for the first byte.
- CRC = `length + all bytes + eighth bits`, low 7 bits.
- At most 9 bytes per frame. The PIC receives into a 32-byte ring buffer in
  the ISR.
- The application drops a damaged frame with the WARN `Damaged packet dropped`
  and reads on; a quiet line is no error. `Read failed` means an I/O error of
  the serial port, after which the port is closed and opened again.

### CAN mapping (`can_readPacket` / `can_sendPacket`)

- Standard ID with `SIDH = nodeId`, `D0 = messageType`, `D1..D5 = data`,
  `DLC = length - 1`.
- 62.5 kb/s, with the CAN prescaler `clock in MHz - 1`. `MSG_SetFrequencyRequest`
  changes the CPU clock and the CAN prescaler together so the bus rate stays
  the same.
- Enhanced FIFO mode with 8 receive buffers and one accept-all filter: every
  node sees all traffic and filters by `nodeId` in software.

## Node lifecycle

1. After reset a node sends `MSG_OnReboot` (heartbeat counter, `RCON`) every
   10 s until it is initialized. A build since todo 013 sends `RCON` as it was
   at the start and so tells the cause of the reset: 60 power-on, 55 watchdog,
   47 `MSG_ResetRequest`, 63 the reset pin. An older build sends the current
   `RCON`, which stays 60 after a power-on.
2. `Node.packetReceivedImpl` calls the `onReboot` listeners;
   `NodeListener.onReboot` runs `Node.initialize()`: heartbeat period 60 s,
   `SetPort` with value, event mask and TRIS for each used port, and
   `SetFrequency` if a device needs it. Then `MSG_InitializationFinished` is sent.
   - An initialization is tried 5 times with a growing pause. When it still
     fails (`Initialization of node: ... FAILED`), nothing is sent: the node
     keeps asking and its next `MSG_OnReboot` starts a new attempt. A node that
     got `MSG_InitializationFinished` never asks again, so it must not get it
     with its ports not configured.
   - A repeated `MSG_OnReboot` starts nothing while the initialization of that
     node is queued or running. When its counter did not grow, the node
     rebooted again during the initialization, and that initialization is not
     finished either.
3. From then on the node sends `MSG_OnHeartBeat` and, for pins in the event
   mask, `MSG_OnPortXPinChange` (changed-bits mask + values). Debounce is
   `PIN_CHANGE_LOOP_COUNT` (37) main-loop passes per pin.
4. `NodeInfoRegistry` registers every node seen in a sent or received packet,
   records boot and last-ping time, and asks for the build time
   (`MSG_GetBuildTimeRequest`) on the first heartbeat.
5. Diagnostics: `ReadRam` / `WriteRam`, `ReadProgram`, `Echo`, `Reset`.

### Reading node memory

The node detail page reads the bytes at the addresses given in the parameter
`memory` (comma separated, decimal or `0x` hex) with `ReadRam` and lists them
under the pin tables:

```
/nodes/detail?id=1&memory=0x006,0x007,0x016,0xF71,0xE41,0xE42
```

- Registers have fixed addresses (`Pic.java`): `COMSTAT` `0xF71` (64 = a
  receive overflow happened, 1/2/4 = error, receive and transmit warning),
  `RXERRCNT` `0xE41`, `TXERRCNT` `0xE42`, `RCSTA1` `0xFAB`.
- Firmware variables move with every build. Take the address from the map file
  of the build that is in the node (`dist/.../node.production.map`, symbol with
  a leading underscore). `appFlags` is 4 bytes: the flag bits,
  `uartReceiveBufferErrCount`, `uartReceiveCrcErrCount`, `enabledPwmModules`.
- In the bridge build of 2026-12-12 22:56: `appFlags` `0x005`,
  `canSendTimeoutCount` `0x016`, `canReceiveMismatch` `0x017`,
  `canReceiveLongMsgCount` `0x018`, `resetCause` `0x04B`.
- The counters are single bytes and start at 0 with every reset of the node.
  A restart of the application does not reset the bridge.

## Connectors and reserved pins

`AbstractConnectedDevice.layouts` maps connector pins to PIC pins:

| Connector | PIC pins |
| --- | --- |
| 1 | A5, A3, A2, A0, B4, B5 |
| 2 | C3, C1, C0, A6, C2, A7 |
| 3 | B0, B1, C5, C4, C6, C7 |

Some pins are driven by the firmware itself. `Node` knows them
(`getReservedOutputMask()` / `getReservedInputMask()`): `addDevice` rejects a
device that uses them (`DeviceUsesReservedPins`) and `doInitialization` keeps
their TRIS whatever the devices ask for.

| Node | Outputs | Inputs |
| --- | --- | --- |
| every node | RB2 (CAN TX) | RB3 (CAN RX) |
| bridge (node 1), additionally | RC6 (UART TX), RB1 (packet LED) | RC7 (UART RX) |

So devices can be attached to connectors 1 and 2 of the bridge, never to
connector 3. Without this guard a device on port C would set TRISC6 = 1 and
the bridge would stop transmitting to the Pi. No firmware change is needed:
the firmware writes whatever TRIS the controller sends.

On the bridge, keep to inputs and slow outputs (buttons, PIRs, relays). Its
main loop does the forwarding too, so the software PWM would flicker under
bus traffic and the debounce (counted in loop passes) gets longer.

## Caveats

- `Pic.java` holds fixed RAM addresses of firmware variables taken from a
  linker map. They move whenever the firmware is rebuilt, and some
  (`displaySegments`, `displayValue`) no longer exist, so treat
  `readMemory` / `dumpMemory` output with care.
- In a build older than todo 013 `can_sendPacket` busy-waits on `TXREQ` with
  no timeout and there is no watchdog. If no node acknowledges a frame (broken
  bus, all nodes unpowered) such a bridge hangs and stops serving the UART as
  well, and only a power cycle helps.
- The bridge has a single UART send buffer. On a `LEGACY` bridge 19200 Bd
  (~4.7 ms per 9-byte frame) is slower than the CAN bus, and a burst of more
  than ~8 CAN frames can overflow the CAN FIFO. On a `FAST` bridge a frame
  takes 0.72 ms, less than on the CAN bus.
- The debounce of inputs is counted in passes of the main loop, so it is about
  16 times shorter on a 16 MHz bridge. Check it before attaching buttons or
  PIRs to a `FAST` bridge.
- The protocol and `Pin` know ports A..D, but the 28-pin PIC18F26K80 has no
  PORTD; `SetPortD` would write to an address that is not PORTD.
- A misconfigured bridge cuts off the whole bus, and `MSG_ResetRequest` cannot
  reach it any more; only a physical reset or power cycle helps.
