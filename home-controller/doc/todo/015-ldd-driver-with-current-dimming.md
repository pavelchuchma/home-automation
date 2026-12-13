---
id: 015
title: Replace an LDD driver by one that dims by current, for the lights that stay audible
type: enhancement
status: open
priority: low
component: hardware
created: 2026-12-13
---

# Replace an LDD driver by one that dims by current, for the lights that stay audible

**Status 2026-12-13:** open, research only. Nothing is bought, built or changed. The owner put the
replacement aside for now.

## Summary

The LED strips are audible when the LDD-H drivers dim them by PWM
([todo 014](014-ldd-software-pwm-1khz.md)). Todo 014 moved the software PWM of the three LDD nodes to
434 Hz, where the lights tried were silent. The light that sounds the most is the one above the dining
table (`pwmJdl`, `lddDevice9` on `LDD-ActorB`, 1.5 A, 48 V supply): it hangs freely and resonates more
than the strips on fixed profiles (the owner, 2026-12-13).

Wanted, if the sound comes back or stays somewhere: a driver for such a light that changes the size
of the LED current instead of switching it, so the LEDs get no pulses at an audible frequency.

## Background

- The LDD-H dims by PWM only: its output current is switched in the rhythm of the input signal.
  Source: the Mean Well catalog and the NLDD-H datasheet, found by a web search; a catalog of one
  distributor lists "PWM + analog" for the LDD-H/HW. Not checked in the official LDD-H specification.
- By ear (todo 014): audible at 502 and 1004 Hz, silent at 326, 401, 434 and 801 Hz, the loudest at
  about 40 % brightness. The sound comes from the strips and their aluminium profiles, not from the
  drivers, which are in the switchboard.
- What makes the sound is not known. A hypothesis, not checked: the strip heats the profile from one
  side in every pulse, the profile bends a little like a bimetal, and a bending resonance near 1 kHz
  amplifies it. Other candidates: the electrostatic force between the copper of the strip and the
  profile, magnetic forces, ceramic capacitors on the strip if it has any. A test that tells heat
  from the electrostatic force: connect the profile to the minus of the LED string and listen for a
  change.

## Options

Markers: ✅ done · ⏳ in progress · ⬜ open · ❌ decided otherwise.

### A. Damp the light mechanically

Butyl tape or a weight on the profile, or more fixing points. Costs nothing and takes minutes, so it
comes before any new hardware.

### B. Recom RCDE-48, in the place of an LDD-H

From the datasheet (REV 0/2020, read on 2026-12-13):

| Parameter | Value |
| --- | --- |
| Input / output | 6–60 V / 3–52 V, dropout 1 to 2 V (3 V max.) |
| Current | 350, 700 or 1050 mA |
| Control pin | one `Dim/CTRL` (pin 22) for both analog and PWM dimming |
| Off | 0–0.3 V |
| Analog dimming | 0.3–2.5 V gives 20–100 % of the current (the graph starts at about 13 %) |
| Full current, logic high | 3–12 V |
| PWM dimming | linear for 200 Hz to 1 kHz, 10 kHz at most |
| Full current up to | 55 °C ambient for 1.05 A, 70 °C for 0.70 A, 80 °C for 0.35 A |
| Case and pins | 32.1 × 20.6 × 12.3 mm; 1, 2 `-Vin`; 11, 12 `LED-`; 13, 14 `LED+`; 22 `Dim/CTRL`; 23, 24 `+Vin` |

- It has about the size of an LDD-H (31.8 × 20.3 × 12.2 mm) and, by one source, the same supply and
  output pins. The dimming pin of the LDD-H is 21 by one source and 22 by another; check it on a
  board.
- Driven by PWM directly it behaves like an LDD-H and changes nothing. For current dimming the PWM
  of the node goes through an RC filter and a 1:1 divider to 0–2.5 V; the application then maps the
  brightness to that range (about 42 of the 48 steps stay usable).
- The lowest brightness is 20 % of the rated current, against about 2 % today. Analog and PWM cannot
  be combined by one node output, because the pin is shared and the filter removes the PWM.
- 1.05 A at most, so it does not cover the 1.5 A of the dining table light. Whether two outputs may
  be connected in parallel was not found.
- It must not run without a load, and `LED+` must not be connected to `+Vin` nor `LED-` to `-Vin`.

### C. Infineon ILD8150E, on an own small board

The only candidate found that keeps the control of today and the low brightness. From the datasheet
(V1.5) and the application note AN_1809 (V1.1), read on 2026-12-13:

| Parameter | Value |
| --- | --- |
| Input | 8–80 V |
| Current | up to 1.5 A, set by the sense resistor: 0.36 V / current |
| Dimming input | a PWM signal on `DIM`, 250 Hz to 20 kHz; the chip measures its duty cycle |
| 100 to 12.5 % | the size of the current changes (analog dimming) |
| 12.5 to 0.5 % | PWM of the output at 3.4 kHz (3060 to 3740 Hz) |
| Off | below 0.45 % duty cycle, on again above 0.5 % |
| `DIM` pin | 3.6 V absolute maximum; high from 2.1 V, low up to 1.0 V; pulled up inside, so open means full current |
| Switch resistance | 0.33 Ω typical, 0.585 Ω at 150 °C (the package with the exposed pad) |
| Over-temperature | off at 153 to 161 °C |

The node would drive it as it drives an LDD today (434 Hz is inside the input range), through a
divider.

Parts for a fixed 1.5 A, about 15 to 17 plus terminals (values of the reference board
`REF_ILD8150_DC_1.5A`, roles read from its schematic):

| Part | Reference board | For 1.5 A at 48 V |
| --- | --- | --- |
| `ILD8150E` | DSO-8 with exposed pad | 1 |
| Input capacitors | 4.7 µF / 100 V and 100 nF / 100 V | 2, close to the chip |
| `VCC` capacitor | 100 nF / 50 V | 1 |
| Bootstrap capacitor | 22 nF / 100 V | 1 |
| Schottky diode | `MBR2H100SF`, 2 A / 100 V | 1 |
| Inductor | 860 µH (for 1 A at 70 V) | 1, another value, see below |
| Sense resistor | 0.36 V / current | 0.24 Ω, 0.54 W: 2 or 3 resistors in parallel |
| Filter of the sense input | 1.5 kΩ and 180 pF | 2 |
| Filter on `DIM` | 100 pF | 1 |
| Output capacitor | 10 nF / 100 V | 1, optional |
| Divider on `DIM` | not on the reference board | 2 resistors, 5 V of the node to about 3.2 V |

The reference board has 41 lines in its bill of materials: 10 of them are test points, 5 connectors
and jumpers, and 8 resistors only select the current. Its protection against an open load (a 51 V
TVS diode and two resistors) is not needed at 48 V.

Three things decide the design:

- `DIM` takes 3.6 V at most. The 5 V output of a node must never be connected to it directly.
- Heat at 1.5 A. With a string voltage close to the supply the switch dissipates about 0.6 to 1 W in
  a small package. The application note says 1.5 A is possible "with a short duty cycle" and the
  datasheet that the system must be capable of dissipating the power. The board needs a copper area
  with vias under the chip. This is the main risk.
- The inductor depends on the string voltage: the switching frequency must stay above 20 kHz in all
  conditions. For 0.24 Ω and a string of about 36 V the formula of the application note gives 220 to
  330 µH (about 90 to 120 kHz), with a saturation current above 1.7 A. This is a calculation with an
  assumed string voltage, not a value from the document.

Below 12.5 % the output is switched again, at 3.4 kHz. The pulses are an eighth of the full current
and the application note says the hybrid dimming avoids audible noise; whether the light stays
silent there has to be tried.

The reference boards: the owner found `REF_ILD8150_DC_1.5A` as no longer made; a web search showed it
and the SMD variant (`REFILD8150DC15ASMDTOBO1`) as active at Infineon, with mixed listings at
distributors. Stock was not checked. The chip itself is on offer.

### D. Other candidates, not read in detail

- Cincon DLD-C: a 57 W module, up to 1.4 A, 48 V nominal input, analog and PWM dimming.
- Analog Devices `EVAL-LT8376-AZ`: 60 V, 2 A; the board gives 1.5 A into a string of up to 36 V from
  43 to 57 V. The current follows a DC voltage on `CTRL`, so it needs the RC filter of option B and
  has no hybrid mode.
- Recom RCD-48 (up to 1.2 A) is end of life. Mean Well NLDD-H dims by PWM only.

## Open questions

- ⬜ The voltage of the LED string above the dining table (or the number of LEDs in series). It
  decides the inductor and the heat in the chip of option C.
- ⬜ Is the dining table light audible at 434 Hz at all? If not, nothing here is needed.
- ⬜ Does option A silence it?
- ⬜ The dimming pin of the LDD-H, 21 or 22, for option B.

## Sources

- [Recom RCDE-48 series](https://recom-power.com/en/rec-s-RCDE-48.html)
- [Infineon ILD8150 / ILD8150E datasheet](https://www.infineon.com/dgdl/Infineon-Datasheet_ILD8150_ILD8150E-DataSheet-v01_01-EN.pdf)
- [Infineon AN_1809, reference design REF_ILD8150_DC_1.5A](https://www.infineon.com/dgdl/Infineon-ApplicationNote_reference_design_REF_ILD8150_ILD8150E_DC_1.5A_LightingICs_LED_driver-ApplicationNotes-v02_00-EN.pdf)
- [Infineon REF_ILD8150_DC_1.5A](https://www.infineon.com/cms/en/product/evaluation-boards/ref_ild8150_dc_1.5a/)
- [Mean Well LED driver catalog, LDD-H](https://www.meanwell.com/catalog/led/files/basic-html/page86.html)
- [Mean Well NLDD-H specification](https://www.meanwell.com/Upload/PDF/NLDD-H/NLDD-H-SPEC.PDF)
- [Cincon DLD-C datasheet](https://www.cincon.com/productdownload/Datasheet-DLD-C.pdf)
- [Analog Devices EVAL-LT8376-AZ](https://www.analog.com/en/resources/evaluation-hardware-and-software/evaluation-boards-kits/EVAL-LT8376-AZ.html)
