---
id: 014
title: Raise the software PWM of the LDD light drivers from about 514 Hz to 1 kHz
type: enhancement
status: open
priority: low
component: firmware
created: 2026-12-12
---

# Raise the software PWM of the LDD light drivers from about 514 Hz to 1 kHz

**Status 2026-12-12:** open, analysis only. The frequencies below are counted from compiler listings,
nothing was measured on a node. Two variants were compiled in a scratch copy of `pic/node` to count
their cycles; no source in the repository has changed and nothing was flashed.

**Status 2026-12-13:** variant A is written, in the firmware and in the application, and is not
committed. The firmware builds with XC8 3.00 (a scratch copy with `NODE_ID` 29 and the flags of the
production configuration); the application compiles and `LddBoardDeviceTest` passes. Nothing is
flashed, nothing is deployed and nothing is tested on hardware. The owner has a spare chip: it is
flashed as node 29 (`LDD-ActorC`) and tried first, so the application asks only that node for 64 MHz.
Open: the trial on node 29 (step 9), then the other two LDD nodes and the removal of the exception
in `PiConfigurator` (step 8).

**Status 2026-12-13, 00:25:** node 29 runs at 64 MHz. The owner flashed the spare chip (build time
2026-12-13 00:14, with the start-up delay fix) and put it in at about 00:17; with the application of
that time it ran at 16 MHz without a problem. The application was deployed at home at 00:20 from the
working tree (nothing is committed) and node 29 was reset through the application at 00:23; it
initialized at 64 MHz. Seen so far: the response to `MSG_SetFrequencyRequest`, the heartbeat period
and no error in the log (details in step 9). Not checked yet: the lights at the lowest steps and
while dimming, the PWM frequency on a pin, the registers and the CAN error counters of the node.
Nodes 19 and 24 keep the old firmware and 16 MHz.

**Status 2026-12-13, 00:47:** all three LDD nodes run the new firmware at 64 MHz. The owner flashed
nodes 19 and 24 (build times 00:37 and 00:40; node 29 was flashed again with a build of 00:32). The
application without the exception for node 29 was deployed at 00:45 from the working tree and nodes
19 and 24 were reset through it; both initialized at 64 MHz. Nothing is committed. Open: the look
of the lights and the PWM frequency on a pin (the owner), the CAN error counters after some time,
and the commit.

**Status 2026-12-13, 00:55:** committed, not pushed: `b30ff1e` (firmware and application) and
`19aae51` (the start-up delay). `system.h` is back at `NODE_ID NODE_ROUTER`; the builds for nodes 19,
24 and 29 differed only in that line. Open: the look of the lights and the PWM frequency on a pin
(the owner), and the CAN error counters after some time.

**Status 2026-12-13, closed:** the owner looked at the lights and they look good. The PWM frequency
was not measured on a pin and the CAN error counters of the three nodes were not read; see
"Resolution".

**Status 2026-12-13, reopened:** at 1004 Hz the LED strips are audible. The owner hears the sound from
the strips in the rooms; the LDD boards are in the switchboard in another room. Nothing is changed
yet: the three LDD nodes still run at 64 MHz with the 1004 Hz PWM. Open: choose the frequency, see
"Reopened: the LED strips are audible at 1 kHz".

**Status 2026-12-13, 21:35:** tried on node 29 only, through a new REST action that writes `PR2` of
a running node: 326, 401 and 801 Hz are silent, 502 and 1004 Hz are audible. After a scan from
401 to 992 Hz the owner chose 434 Hz (`PR2 = 191`). Nodes 24 and 29 hold it from the trial until
they reboot; node 19 is at 1004 Hz. The application is changed to write `PR2 = 191` when it
initializes an LDD node.

**Status 2026-12-13, 21:56:** the three LDD nodes run at 434 Hz. The application that writes
`PR2 = 191` at the initialization is deployed from the working tree, and the value was written to
nodes 19, 24 and 29 with the REST action. Committed with this status. Open: a look for visible
flicker at 434 Hz, and whether the owner hears anything in the other rooms.

**Status 2026-12-13, later:** the owner closes the issue after a few days at 434 Hz. One more step
is planned before that or after it: a message of its own for the PWM frequency instead of the write
to `PR2`, see the last step of "Reopened: the LED strips are audible at 1 kHz". A driver that dims
by current is [todo 015](015-ldd-driver-with-current-dimming.md).

## Summary

The LDD boards (Mean Well LDD-H drivers, `LddBoardDevice`) are dimmed by the software PWM of the node
firmware (`doManualPwm()` in `pic/node/user.c`). On the three LDD nodes at home (19, 24, 29 in
`PiConfigurator`) the PWM runs at about 514 Hz with 48 duty steps. Wanted: about 1 kHz, the upper end
of the dimming range of the LDD-H, with the 48 steps kept.

## Current behavior

- `LddBoardDevice` asks for `CpuFrequency.sixteenMHz`; `Node` sets it with `MSG_SetFrequencyRequest`
  during initialization. The clock is the internal oscillator without PLL, so one instruction cycle
  is 0.25 µs.
- `doManualPwm()` is called once per pass of the main loop (`main.c:255`) and moves one position in a
  table of 48 entries per port (`PWM_RESOLUTION` in `system.h`, `MAX_PWM_VALUE` in `Packet.java`).
  No timer is involved: the PWM frequency is the length of the main loop times 48.
- Length of an idle pass, counted from `dist/PIC18F26K80/production/node.production.lst` (XC8 3.00,
  `-O0`, source of commit `da5d2c0`), for a node that is not the bridge:

  | Part | Cycles |
  | --- | --- |
  | main loop without `doManualPwm()` (watchdog, empty UART queue, empty CAN FIFO, no ping, loop counter, balanced tail) | 65 |
  | `doManualPwm()`, port A active | 27 |
  | `doManualPwm()`, port B or C active | 29 each |
  | `doManualPwm()`, a port that is not active | 6 |
  | `doManualPwm()`, the rest (bank select, position, return) | 12 |

- Each LDD node has LDD boards on connectors 1 to 3, which use pins of ports A, B and C, so all three
  ports are active: 65 + 97 = 162 cycles per step, 40.5 µs, 48 steps = 1.94 ms, about 514 Hz.
  With one active port it would be about 706 to 718 Hz, with two about 591 to 599 Hz.
- The period is not fixed. Every received packet (a `MSG_SetManualPwmValueRequest` and its response
  above all) and every heartbeat makes one step longer by hundreds of cycles, so the period wobbles
  while a light is being dimmed.
- The LDD nodes keep the build they were flashed with, which is older than `da5d2c0`. That build was
  not looked up; the difference is expected to be a few cycles per step (no `CLRWDT`, for example).
- The same software PWM dims the indicators of wall switches (`WallSwitch` with an indicator intensity
  other than 1, also at 16 MHz). Those nodes are out of scope and are not flashed again.

## Options

For 1 kHz with 48 steps a step may take at most 83 instruction cycles at 16 MHz.

| Variant | Cycles per step | PWM | How the number was obtained |
| --- | --- | --- | --- |
| today (`-O0`, 16 MHz) | 162 | 514 Hz | counted from the listing |
| `-O2` only | 136 | 613 Hz | compiled, counted |
| `-O2` and one write to `LATx` per port (below) | 108 | 772 Hz | compiled, counted |
| the same with `doManualPwm()` in assembler and a few cycles saved in the loop | about 75 to 80 | about 1.0 to 1.1 kHz | estimate, not compiled |
| PLL, 64 MHz, code as today | 162 | about 2.06 kHz | calculated |
| PLL, 64 MHz, step driven by Timer2 | – | 1004 Hz, fixed | design |

The compiled variant of the third row (XC8 3.00 in free mode accepts `-O2`):

```c
#define SET_PORT_MANUAL_PWM(lat, index) \
    if (manualPwmPortData[index].mask) { \
        lat = (unsigned char) ((lat & ~manualPwmPortData[index].mask) | manualPwmPortData[index].data[position]); \
    }
```

### A. PLL to 64 MHz and a Timer2 step (recommended)

The PIC18F26K80 has a 4x PLL that works with the internal oscillator; it is switched on by `PLLEN`
(`OSCTUNE<6>`), `PLLCFG` in the configuration bits stays off. 16 MHz becomes 64 MHz, four times the
clock of today. The loop alone would then give about 2 kHz, which is above the 100 Hz to 1 kHz the
LDD-H is specified for, so the step is taken from Timer2 instead of the loop length.

- Fixed frequency, independent of what the main loop does: the wobble during packets goes away and
  later changes of the loop do not move the PWM.
- The interrupt runs 48 000 times a second and is expected to take a quarter to a third of the CPU
  time. The LDD nodes have no inputs, so nothing else needs that time.

### B. Shorter loop at 16 MHz

`-O2`, `doManualPwm()` written by hand in assembler and the balancing NOPs tuned again.

- No change of the clock, of the CAN timing or of the Java side.
- It reaches 1 kHz only just, the frequency still depends on the loop length (any later change of the
  loop moves it) and the wobble during packets stays.
- `-O2` changes timing elsewhere: the wait loops of `can_sendPacket` and the input debounce are
  counted in passes, so they have to be measured again. The two branches at the end of the main loop
  are no longer balanced with `-O2` (13 and 10 cycles; 8 NOPs become 5).

## Proposed fix

Variant A, decided by the owner on 2026-12-13.

Markers: ✅ done · ⏳ in progress · ⬜ open · ❌ decided otherwise.

Firmware (`pic/node`):

1. ✅ `configureOscillator()`: a 64 MHz branch (16 MHz and `PLLEN`, wait for the PLL), and
   `getCpuFrequency()` has to return 64 when the PLL is on.
   - 2026-12-13: written. `OSCCON = 0x70` selects 16 MHz as the primary oscillator (`SCS = 00`,
     not `1x` as the other branches), then `PLLEN` is set; a fixed wait of 8000 loop passes follows
     (the family has no PLL ready bit). `PLLEN` is cleared before the clock changes to any other
     frequency. That the PLL needs `SCS = 00` comes from extracts of the data sheet, see
     "Open questions".
   - 2026-12-13, later: checked against the data sheet (DS30009977G), which the owner supplied, and
     the order changed to the one of its figure 4-4: 16 MHz, then `PLLEN`, then `SCS = 00`, so the
     node runs from the internal oscillator until the PLL has locked and the clock switches by
     itself. The fixed wait stays (5.5 ms at 64 MHz, 22 ms at 16 MHz; the lock time is 2 ms at
     most). A request for 64 MHz on a node already at 64 MHz leaves the oscillator alone. On the
     way to another frequency `PLLEN` is now cleared after the clock has left the PLL.
2. ✅ `can_waitForTransmitBuffer()`: `loopsPerMHz * getCpuFrequency()` is an `unsigned short` and
   overflows at 64 MHz (1700 × 64). Make it wide enough or count differently.
   - 2026-12-13: the wait is counted per MHz in two nested loops. The length of a pass was not
     counted again, so the 100 ms and 5 ms of todo 013 are approximate.
3. ✅ CAN bit timing: the baud rate prescaler for 64 MHz is 63, the maximum of the 6-bit field, so
   62.5 kb/s still fits. Check the heartbeat period and the Timer0 reload at 64 MHz as well.
   - 2026-12-13: checked by reading, no change needed. The Timer0 interrupt comes 128 times a
     second at 64 MHz, and the longest heartbeat period (255 s) counts to 32640, which fits.
4. ✅ Timer2 with prescaler 4 and `PR2 = 82`: 16 MHz / 4 / 83 = 48.19 kHz, PWM 1004 Hz. The port
   writes of `doManualPwm()` move into the interrupt routine (interrupt priorities are not used, so
   it is the one routine in `interrupts.c`), written with one `LATx` write per port.
   - 2026-12-13: written. `configureOscillator()` starts Timer2 and its interrupt at 64 MHz; the
     step is the first branch of `high_isr`. Counted from the listing of the build: 93 cycles from
     the interrupt to the return with three ports, of the 332 between two steps, so about 28 % of
     the CPU time.
5. ✅ Timer2 is also the time base of the hardware PWM on CCP1 (`processEnablePwmRequest`,
   `PR2 = 15`). A node cannot use both; reject the second one or document it.
   - 2026-12-13: `processEnablePwmRequest` switches the Timer2 interrupt off, so the main loop
     steps the software PWM again. No device of the application uses the hardware PWM.
6. ✅ Decide what a node at another frequency does: keep the loop-driven PWM there (wall switch
   indicators) and use Timer2 only at 64 MHz, or drive the step from Timer2 everywhere.
   - 2026-12-13: Timer2 only at 64 MHz; `doManualPwm()` is unchanged and the main loop calls it
     when the Timer2 interrupt is off. That test adds 5 cycles to a pass, so a node flashed with
     this source and left at 16 MHz gets about 499 Hz instead of 514 Hz.
   - 2026-12-13, later: with the start-up delay fix (see "Found on the way") the compiler drops
     the bridge branches from a node build, so a pass of the node 29 build is 160 cycles and the
     loop-driven PWM at 16 MHz is about 521 Hz, not 499 Hz. That is what node 29 does with the
     application of today, which asks it for 16 MHz.

Application:

7. ✅ `CpuFrequency`: a 64 MHz value; `LddBoardDevice` asks for it. `Packet.createMsgSetFrequency`
   already sends the frequency and `frequency - 1` as the CAN prescaler, which gives 64 and 63.
   - 2026-12-13: `CpuFrequency.sixtyFourMHz`, and a second constructor of `LddBoardDevice` that
     takes the frequency; the old constructor keeps 16 MHz.
8. ✅ A node with an old build does not know 64 MHz: `configureOscillator()` falls to its default
   branch, 1 MHz, while the CAN prescaler is set to 63, so the node leaves the bus. The application
   must not ask an old build for it: order the flash and the deploy, or decide by the build time of
   the node.
   - ✅ 2026-12-13: for the trial `PiConfigurator` asks for 64 MHz only on the three boards of
     `LDD-ActorC` (`lddActorCFrequency`); `LDD-ActorA` and `LDD-ActorB` stay at 16 MHz. The chip
     of node 29 is flashed before the application is deployed. To go back to the old chip, deploy
     the application without the exception first. When all three nodes have the firmware, the
     exception goes and `LddBoardDevice` asks for 64 MHz by default.
   - ✅ 2026-12-13, 00:30: the owner flashes nodes 19 and 24 next. The exception is removed in
     the source and `LddBoardDevice` asks every LDD node for 64 MHz; `PiConfigurator` is back as
     it was and the second constructor is gone. Not deployed: the application running at home
     still has the exception. Deploy only when both chips are in, then reset nodes 19 and 24
     through the application, because a restart of the application does not initialize them.
   - ✅ 2026-12-13, 00:45: deployed at home after all three nodes had the new firmware.

Rollout:

9. ✅ Flash one LDD node first and check one light at the lowest steps, then the other two nodes. Each
   node needs its own build (`NODE_ID` in `system.h`).
   - 2026-12-13: the first one is a spare chip flashed as node 29. To check on it:
     - the node initializes (`Initialization of node: ... succeeded`). If the PLL does not start,
       the node runs at 16 MHz with the CAN prescaler of 64 MHz and goes silent after
       `MSG_SetFrequencyRequest`;
     - the heartbeat comes with the configured period, which shows the clock is what
       `getCpuFrequency()` says;
     - `OSCCON`, `OSCTUNE` (bit 6) and `T2CON` on the node detail page;
     - the lights of the three boards at the lowest steps and while dimming, and the PWM frequency
       on a pin, if a scope or a meter is at hand.
   - ✅ 2026-12-13, 00:25, trial on node 29 at home:
     - a restart of the application does not initialize a node again, so after the deploy the node
       was still at 16 MHz. It was reset with `/rest/nodes/action?id=29&action=reset` (the reset
       button of the node detail page). The same holds for the rollout: a node changes its frequency
       only when it reboots;
     - `MSG_OnReboot` came 3.85 s after the reset request, which is the new start-up delay of
       node 29;
     - the node answered `MSG_SetFrequencyRequest [64, 63]` in 15 ms and the initialization
       succeeded. With the CAN prescaler of 63 the answer can only arrive when the clock is 64 MHz,
       so the PLL runs;
     - the heartbeat came exactly a minute apart (the owner, on the `/nodes` page), as configured
       (60 s);
     - `MSG_SetManualPwmValueRequest` is answered in 7 ms and the log has no error or warning about
       the node since the reset;
     - still open: the look of the lights, the PWM frequency on a pin, the registers and the CAN
       error counters, and then nodes 19 and 24.
   - ✅ 2026-12-13, 00:47, nodes 19 and 24: with the new firmware and the application of that
     time both ran at 16 MHz (initialized at 00:38 and 00:41). After the deploy of 00:45 they were
     reset through the application: `MSG_OnReboot` after 2.5 s (node 19) and 3.2 s (node 24), the
     answer to `MSG_SetFrequencyRequest [64, 63]` in 15 ms, initialization succeeded. Nodes 19 and
     29 sent heartbeats 60 s apart; node 24 answered PWM requests the whole time. The log since
     the start has no error but the two reset requests, which are never answered, and one build
     time request sent to node 24 during its reset. Still open: the look of the lights, the PWM
     frequency on a pin and the CAN error counters.
   - ✅ 2026-12-13, the owner: the lights look good. Not done: the PWM frequency on a pin, the
     registers (`OSCCON`, `OSCTUNE`, `T2CON`) and the CAN error counters.
10. ✅ Update `doc/nodes.md` (clock, software PWM frequency) with the change.
    - 2026-12-13: done, with a note that it is not tried on hardware yet.
    - 2026-12-13, after the rollout: the note now says that it runs on the three LDD nodes.

## Found on the way

### ✅ The start-up delay overflows from node 18 up

`main.c` delayed the start by `2000 * (nodeId - 1)` loop passes, counted in an `int`, which is 16
bits wide in XC8. From node 18 up the product is above 32767 and negative, so the loop did not run:
nodes 2 to 17 started 136 ms apart (17 cycles a pass at 1 MHz) and every node from 18 up at once.

- 2026-12-13, fixed in the source, not committed: the delay is counted per node ID in two nested
  loops, 3100 passes of 11 cycles each, which keeps the 136 ms a step. Node 29 now waits 3.8 s
  before its first `MSG_OnReboot`, node 54 would wait 7.2 s. The watchdog is cleared in the loop.
  Only a node that is flashed again gets the fix.
  - 2026-12-13: committed as `19aae51`.
- Side effect, seen in the listing: without the old `int` expression XC8 treats `nodeId` as a
  constant (nothing writes it) and removes the code of the other role, so a node build no longer
  holds the bridge branches and the bridge build no longer the node ones. The node 29 build is 330
  bytes smaller and its main loop 7 cycles shorter. The comparisons use the right ID (29 in that
  build); a node keeps needing its own build, as before.
- Possible link to todo 013, a hypothesis that is not checked against the log: a node that is not
  initialized repeats `MSG_OnReboot` every 10 s from its start, so after a power outage all nodes
  from 18 up repeat it at the same instant. That would make the burst the bridge has to forward
  denser than the stagger was meant to allow.

## Open questions

- ✅ The PLL with the internal oscillator. Resolved on 2026-12-13 from the data sheet
  ([DS30009977G](https://www.microchip.com/content/dam/mchp/documents/OTH/ProductDocuments/DataSheets/PIC18F66K80FAMILYEnhancedFlashMCUwithECANXLPTechnology30009977G.pdf)):
  - the PLL is available to the internal oscillator only as the primary clock source, and `SCS = 00`
    selects "HF-INTOSC with or without PLL" (register 3-1, sections 3.5.3.2 and 3.6.2); with
    `SCS = 1x`, which the firmware uses for the other frequencies, the clock bypasses the PLL;
  - the input may be 4, 8 or 16 MHz (`IRCF` = 101, 110, 111), so 32 MHz is possible too;
  - 64 MHz needs VDD of 3.0 V or more (figure 31-1, table 31-7); the nodes run from 5 V (the
    owner, 2026-12-13);
  - the lock time is 2 ms at most and the jitter of the PLL clock is up to 2 % (table 31-7, F12 and
    F13). Whether the CAN bus minds the jitter shows in the trial (CAN error counters of the node).
  - 2026-12-13: the three nodes answer every request and the log has no error about them; their
    CAN error counters were not read.
- ❌ The dimming range of the LDD-H, 100 Hz to 1 kHz, comes from a Mean Well catalog and from copies at
  distributors; the official LDD-H specification was not opened. Confirm it for the models used
  (LDD-350H to LDD-1500H).
  - 2026-12-13: not confirmed from the specification; the lights work at 1 kHz.
- ✅ At 1 kHz the shortest pulse is about 21 µs. Whether the LDD-H passes it without making the lowest
  steps darker or uneven is not known; step 9 answers it.
  - 2026-12-13, the owner: the lights look good.
- ✅ Is 1 kHz worth a quarter of the CPU time in an interrupt, or is about 770 Hz of the compiled
  `-O2` variant enough? The owner decides.
  - 2026-12-13: 1 kHz, variant A, rolled out to the three LDD nodes.

## Reopened: the LED strips are audible at 1 kHz

2026-12-13, the owner: with the 1004 Hz PWM the lights make an audible sound. It comes from the LED
strips in the rooms, not from the LDD boards, which are in the switchboard in another room.

Not known yet:

- ⬜ whether the strips were audible at about 514 Hz as well and nobody noticed, or were silent;
- ✅ at which brightness the sound is the loudest;
  - 2026-12-13, the owner, by ear: at about 40 %. Tried on the ten lights of node 29 in the living
    room, the dining room and the kitchen (all 0.7 A), with the other lights of those rooms off,
    at 10, 30, 40, 50, 60, 70 and 90 %.
- ⬜ whether every strip makes the sound or only some;
- ⬜ which part of a strip makes the sound.

❌ A hypothesis, not checked: the strip gets the current of the driver in pulses of the PWM frequency,
and the pulses have harmonics. At 1 kHz the first harmonics fall at 2 to 4 kHz, where the ear is
the most sensitive; at 514 Hz they fell lower.

- 2026-12-13: wrong, and so is "the way is down" below: 801 Hz is silent and 502 Hz is audible,
  see the summary of the trial on node 29.

A frequency above the audible range is not possible: 48 steps at 20 kHz need a step every 16
instruction cycles at 64 MHz, and the LDD-H is specified for dimming up to 1 kHz. The way is down.

Options:

| Option | PWM | Flash | Notes |
| --- | --- | --- | --- |
| R1. `LddBoardDevice` asks for 16 MHz again | about 521 Hz, loop-driven | no | Application only: deploy, then reset the three nodes. The firmware of today steps the PWM in the main loop at 16 MHz. The wobble during packets is back. |
| R2. 64 MHz and Timer2 with `PR2 = 165` | 502 Hz, fixed | three nodes | 16 MHz / 4 / 166 / 48. The interrupt takes about 14 % of the CPU time instead of 28 %. |
| R3. As R2, with the frequency chosen by ear | 325 Hz to 1004 Hz with prescaler 4 | no, for the trial | `PR2` is a register in the data memory, so `MSG_WriteRamRequest` can change it on a running node (`Node` has the method; no REST handler or page uses it). The value found by ear then goes to the firmware as in R2. A reset of the node brings 82 back. |

The owner chose R3 on 2026-12-13.

- ✅ 2026-12-13: the registers of node 29 read before the trial, through the `memory` parameter of
  the node detail page (`/nodes/detail?id=29&memory=0xFCB,0xFCA,0xF9B,0xFD3,0xF9D`). All are as
  the firmware sets them:

  | Register | Value | Meaning |
  | --- | --- | --- |
  | `PR2` (0xFCB) | 82 | 1004 Hz |
  | `T2CON` (0xFCA) | 5 | Timer2 on, prescaler 4 |
  | `OSCTUNE` (0xF9B) | 0x40 | `PLLEN` set |
  | `OSCCON` (0xFD3) | 0x7C | 16 MHz, `SCS = 00`, `HFIOFS` set |
  | `PIE1` (0xF9D) | 0x22 | `TMR2IE` and `RCIE` set |

- ✅ a REST action that writes `PR2` of a node.
  - 2026-12-13: `/rest/nodes/action?id=<node>&action=pwmPeriod&val=<PR2>` in `NodeHandler`, 82 to
    255 only, with a read back; `NodeHandlerTest` covers the range. Deployed at home at 21:19 from
    the working tree, not committed. The start had no new kind of `ERROR`.
- ✅ the trial by ear on node 29.
  - 2026-12-13, 21:21: `PR2` of node 29 changed from 82 to 255 (326 Hz), read back as 255. The
    owner listened to the ten lights from 10 to 100 % in steps of 10: silent.
  - 2026-12-13, 21:26: `PR2 = 165` (502 Hz): audible, so the strips most likely made the sound at
    the about 514 Hz before this issue as well.
  - 2026-12-13, 21:28: `PR2 = 207` (401 Hz), the ten lights from 10 to 100 % in steps of 10, 5 s
    each, twice: silent.
  - 2026-12-13, 21:33: `PR2 = 103` (801 Hz), the same sweep: silent.
  - Summary of node 29, by ear:

    | `PR2` | PWM | Sound |
    | --- | --- | --- |
    | 82 | 1004 Hz | audible, the loudest at about 40 % |
    | 103 | 801 Hz | silent |
    | 165 | 502 Hz | audible |
    | 207 | 401 Hz | silent |
    | 255 | 326 Hz | silent |

    The sound does not fall with the frequency: 801 Hz is silent and 502 Hz is not. A hypothesis
    that fits the five points, not checked: the strips, or what they are mounted on, resonate
    near 1 kHz. 1004 Hz hits it directly and 502 Hz with its second harmonic; the harmonics of
    801 Hz (1602 Hz) and 401 Hz (802, 1203 Hz) miss it. The third harmonic of 326 Hz (978 Hz) is
    close and was not heard. Only the strips of node 29 were tried; other strips may resonate
    elsewhere.
  - 2026-12-13, 21:45 to 21:48: a scan on nodes 24 and 29 together, the ten lights of node 29 and
    `pwmJdl` (dining table, 1.5 A, node 24): 19 frequencies from 401 to 992 Hz about 33 Hz apart
    (`PR2` 207, 191, 178, 166, 156, 146, 138, 131, 125, 119, 113, 108, 104, 100, 96, 92, 89, 86,
    83), each 2 s dark and 3 s at 30 %. Every write was confirmed by the read back. The owner
    then asked for single frequencies with the lights at 30 %: 466, 430, 499, 401 and 434 Hz.
    Result: the owner chose 434 Hz (`PR2 = 191`). Which of the scanned frequencies were audible
    is not recorded. Nodes 19 and 24 are still at 1004 Hz, and node 29 goes back to it when
    it reboots.
- ✅ make the value permanent on the three nodes.
  - 2026-12-13: by the application, no flash. `ConnectedDevice.getRequiredPwmPeriod()` (0 by
    default); `LddBoardDevice` returns 191 and `Node` writes it to `PR2` at the end of the
    initialization, after the frequency, and reads it back; a failed write fails the attempt.
    The REST action uses the same `Node.setPwmPeriod()`. The simulator answers
    `MSG_WriteRamRequest` now, and `LddBoardDeviceTest` checks `PR2` after the initialization.
    The firmware keeps `PR2 = 82`, so a node is at 1004 Hz between its reboot and the end of
    its initialization. `doc/nodes.md` is updated.
  - ✅ 2026-12-13, 21:56: deployed at home from the working tree, not committed. A restart of
    the application does not initialize the nodes, so `PR2 = 191` was written to nodes 19, 24
    and 29 with the REST action and read back as 191 on each (node 19 came from 82). From the
    next reboot of a node on, the initialization writes it.
- ⬜ look for visible flicker at 434 Hz.
- 2026-12-13: a driver that dims by current instead of PWM, for a light that stays audible (the
  dining table light sounds the most), is a separate issue:
  [todo 015](015-ldd-driver-with-current-dimming.md).
- ⬜ A message of its own for the PWM frequency, instead of the write to `PR2` (the owner,
  2026-12-13).
  - Why: the write through `MSG_WriteRamRequest` goes around the firmware. Nothing in the node
    checks the value, and the prescaler of Timer2 stays 4, so 326 Hz is the lowest frequency.
  - The message carries the wanted PWM frequency in Hz (2 bytes). The node sets Timer2 itself: the
    smallest prescaler that reaches the frequency and `PR2`. It answers with the frequency it has
    set, or with an error for a value out of range.
  - Range 100 Hz to 1 kHz: the lower end is the dimming range of the LDD-H by the catalog, the
    upper end the CPU time of the interrupt. At 64 MHz prescaler 4 reaches down to 326 Hz and
    prescaler 16 down to 81 Hz. Near 434 Hz a step of `PR2` is about 2 Hz with prescaler 4 and
    about 9 Hz with prescaler 16.
  - ❌ The message does not choose the CPU frequency. Timer2 at 64 MHz covers the whole range, so
    a lower clock is not needed. A change of the clock also changes the CAN timing and the
    heartbeat period, the node leaves the bus if it fails, and the PWM stands still while the PLL
    locks (5.5 to 22 ms), which shows as a blink. `MSG_SetFrequencyRequest` stays as it is.
  - Application: `Node` sends the message after `MSG_SetFrequencyRequest` when it initializes an
    LDD node, with 434 Hz; `getRequiredPwmPeriod()` becomes a frequency and the REST action uses
    the message too.
  - Remove the workaround of 2026-12-13 (commit `41818dd`) from the application with it, so
    nothing writes `PR2` directly any more:
    - `Node.setPwmPeriod()`, which writes `PR2` with `writeMemory()`;
    - `ConnectedDevice.getRequiredPwmPeriod()` and `LddBoardDevice.PWM_PERIOD` (191), replaced by
      the frequency in Hz;
    - the REST action `pwmPeriod` of `NodeHandler` with `validatePwmPeriod()` and its limits 82
      and 255, replaced by an action that takes the frequency; `NodeHandlerTest` follows;
    - `LddBoardDeviceTest.testInitializationSetsPwmPeriod`, which reads `PR2` of the simulated
      node; the simulator has to answer the new message instead;
    - the sentences about `PR2 = 191` and the `pwmPeriod` action in `doc/nodes.md`.

    `Node.writeMemory()` and the answer of the simulator to `MSG_WriteRamRequest` stay: they are
    general tools, not part of the workaround.
  - Rollout: a new firmware for the three LDD nodes, flashed before the application is deployed,
    because an older firmware does not know the message.
  - A frequency below about 200 Hz is for a trial only: the flicker gets visible when the eye or
    the light moves.

Timer2 values at 64 MHz (prescaler 4 unless noted):

| `PR2` | PWM |
| --- | --- |
| 82 | 1004 Hz (today) |
| 110 | 751 Hz |
| 165 | 502 Hz |
| 207 | 401 Hz |
| 255 | 326 Hz |
| 103, prescaler 16 | 200 Hz |

A lower frequency is quieter to the ear but the flicker gets easier to see when the eye or the
light moves, so the lowest value is not automatically the best one.

## Resolution

**2026-12-13: reopened, see "Reopened: the LED strips are audible at 1 kHz". The text below is the
state at the first close.**

Closed on 2026-12-13. The three LDD nodes at home (19, 24 and 29) run at 64 MHz and Timer2 steps
their software PWM: 1004 Hz by the count of cycles, with the 48 steps kept. The owner looked at the
lights and they look good.

- Firmware and application: `b30ff1e`. `LddBoardDevice` asks for 64 MHz, so every LDD node needs a
  firmware of this commit or newer before an application of this commit is deployed.
- Start-up delay of nodes 18 and up, found on the way: `19aae51`.
- Documentation: `doc/nodes.md`.

Left unchecked: the PWM frequency was not measured on a pin, the CAN error counters of the three
nodes were not read after the change, and the dimming range of the LDD-H was not confirmed from the
official specification.
