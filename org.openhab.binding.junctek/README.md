# Junctek Battery Monitor Binding

This binding integrates [Junctek](https://www.junteks.com/) KM-F series WiFi battery monitors (coulomb meters), e.g. the KM105F, KM110F, KM140F and KM160F.
These devices measure battery voltage, current, power, state of charge, remaining capacity and temperature, and expose them over a WebSocket endpoint on the local network: the app (and this binding) periodically requests fresh values and the device answers with text based messages.

The binding connects to the device, keeps the connection alive, periodically polls for fresh data and publishes the received measurements to channels.

> **Development status:** The WebSocket transport is implemented and verified against a real device. `voltage`, `current`, `power`, `state-of-charge`, `remaining-capacity`, `remaining-time` and `direction` are decoded and cross-checked against the vendor app and an independent implementation (see [Protocol notes](#protocol-notes) below).
> `temperature` is not decoded yet - no capture so far has shown a field that looks like a temperature reading.

## Supported Things

- `battery-monitor`: A Junctek KM-F series battery monitor reachable over TCP/IP

## Discovery

Auto-discovery is not implemented yet.
Things must be added manually with the IP address of the device.

## Thing Configuration

### `battery-monitor` Thing Configuration

| Name              | Type    | Description                                                             | Default | Required | Advanced |
|-------------------|---------|-------------------------------------------------------------------------|---------|----------|----------|
| hostname          | text    | Hostname or IP address of the device                                     | N/A     | yes      | no       |
| port              | integer | TCP port the device's WebSocket endpoint listens on                      | 8899    | no       | yes      |
| reconnectInterval | integer | Delay in seconds before a lost connection is re-established              | 10      | no       | yes      |
| messageTimeout    | integer | Seconds without received data after which the connection is reconnected  | 60      | no       | yes      |
| pollInterval      | integer | Seconds between requests for fresh measurements from the device          | 10      | no       | yes      |

## Channels

| Channel            | Type                     | Read/Write | Description                                                              |
|--------------------|--------------------------|------------|--------------------------------------------------------------------------|
| voltage            | Number:ElectricPotential | R          | Battery voltage                                                          |
| current            | Number:ElectricCurrent   | R          | Current flowing into (positive) or out of (negative) the battery         |
| power              | Number:Power             | R          | Momentary charging or discharging power                                  |
| state-of-charge    | Number:Dimensionless     | R          | Remaining battery capacity in percent                                    |
| remaining-capacity | Number:ElectricCharge    | R          | Remaining battery capacity in ampere-hours                               |
| temperature        | Number:Temperature       | R          | Temperature measured by the battery monitor                              |
| direction          | String                   | R          | `CHARGING` or `DISCHARGING`                                              |
| remaining-time     | Number:Time              | R          | Estimated time until the battery is full (charging) or empty (discharging) |

## Full Example

### Thing Configuration

```java
Thing junctek:battery-monitor:main "Battery Monitor" [ hostname="192.168.1.50" ]
```

### Item Configuration

```java
Number:ElectricPotential Battery_Voltage "Battery Voltage [%.2f V]" { channel="junctek:battery-monitor:main:voltage" }
Number:ElectricCurrent   Battery_Current "Battery Current [%.2f A]" { channel="junctek:battery-monitor:main:current" }
Number:Dimensionless     Battery_SOC     "State of Charge [%.0f %%]" { channel="junctek:battery-monitor:main:state-of-charge" }
```

## Protocol Notes

The following was captured from a real KM105F (firmware reports `Server: arduino-WebSocketsServer`)
using a small MITM proxy placed between the vendor Android app and the device.

**Transport:** the device is a WebSocket server (RFC 6455), not a passive raw TCP stream as earlier
community write-ups assumed. It opens TCP port `8899` (also seen as `9988`) and expects a standard
HTTP upgrade handshake (`GET / HTTP/1.1`, `Upgrade: websocket`, `Sec-WebSocket-Key`, ...).

**Polling:** the device does not push data on its own. The client sends a WebSocket text frame with
payload `:*` roughly every 10 seconds; the device answers with three separate text frames, for
example while a ~30W DC load was attached (cross-checked against the vendor app's own display,
which showed 11.80V / 2.58A / 30.444W / 594.924 Ah remaining / 850.0 Ah capacity / 230h35m
estimated / 69% state of charge at the same time):

```text
:A=1180,2580,0,13835,594922,8500,55,150500,7064,
:B=1226140,0,532736,1,6,50400,260727,211836,4288,
:C=0,0,0,0,0,0,0,0,4534,
```

- `:A=` carries the live electrical measurements:
  - field 0 is voltage (&divide;100): `1180` &rarr; 11.80V, exact match.
  - field 1 is the current magnitude (&divide;1000): `2580` &rarr; 2.58A, exact match.
  - field 2 is the charging direction: `0` = discharging, `1` = charging. Current and power are
    negated while discharging, per the sign convention documented on `JunctekData`.
  - field 3 is the estimated remaining time in **minutes**: `13835` = 230h35m, exact match.
  - field 4 is remaining capacity in Ah (&divide;1000): `594922` &rarr; 594.922 Ah, matches (small
    diff is just capture timing).
  - field 5 is the configured battery capacity in Ah (&divide;10): `8500` &rarr; 850.0 Ah, matches
    the value set on the device just before this capture.
  - power and state of charge are not separate fields - both the vendor app and an independent
    implementation derive them the same way this binding does: power = voltage &times; current,
    state of charge = remaining capacity &divide; configured capacity &times; 100.
  - field 6 is the display brightness percentage, but it's **not just the raw percentage**: a
    capture toggling the app's dark/bright color scheme showed the field switch between `55`
    (dark) and `1055` (bright) with the same underlying brightness (55%) - i.e. it's
    `1000 &times; colorSchemeFlag + brightnessPercent` (`0`=dark, `1`=bright). Not exposed as a
    channel.
  - field 7 is **not a pure constant**: it reads `150500` normally, but toggling the device's
    "key lock" setting changes it to `150501` (locked) and back to `150500` (unlocked), confirmed
    by a capture that toggled the lock OFF &rarr; ON &rarr; OFF and watched the field track it
    exactly. So it's most likely a fixed base value with the lock state (and maybe other small
    settings) added as a low-order offset. Not exposed as a channel.
  - field 8 is live (changes every poll) but doesn't correlate with voltage, current or power in
    any way found so far. Not decoded.
  - **Any settings write (brightness, key lock, ...) causes a transient write-race glitch** in the
    corresponding field of the very next response(s) - a fixed-width buffer in the firmware isn't
    cleared before the new value is written, so intermediate reads show leftover digits (e.g.
    brightness set to 55 briefly read as `1000000055`; key lock toggling briefly produced
    `1000000000` &rarr; `0` &rarr; `1000000500` &rarr; `500` &rarr; ... &rarr; `150501`). These
    garbled values aren't real data and should be ignored/discarded, not decoded.
- `:B=` carries counters. Fields 6 and 7 are the device's own clock (date `YYMMDD` and time
  `HHMMSS`), confirmed against wall-clock time. An earlier version of this parser also decoded the
  last field as the remaining-time estimate (in seconds), but a side-by-side capture against the
  vendor app showed that value (`4288`, i.e. 71 minutes) does not match the app's displayed
  estimate at all (230h35m in the same capture) - that decode was wrong and has been removed; the
  real remaining-time field is `:A=` field 3 above. The rest of `:B=` is still unmapped.
- `:C=` was static except for its last field in every capture so far. Previously guessed as an
  alarm/fault bitmask; the official protocol manual (see below) suggests a more likely
  explanation: it may hold the cumulative charge/discharge energy counters (kWh, &divide;1000) -
  a screenshot taken during a capture showed the vendor app's "Charging energy/kWh" and
  "Discharging energy/kWh" both reading `00.000` at the exact same time `:C=` was
  `0,0,0,0,0,0,0,0,4534` - consistent with both being zero (freshly cleared) rather than proof
  either theory is right. Still not mapped - needs a capture with nonzero accumulated energy, or a
  deliberately triggered protection alarm (to see if one of the fields flips to a nonzero fault
  code), to tell the two theories apart.

Temperature remains undecoded, but its **encoding is confirmed**: the official protocol manual
(see below) and two independent implementations all agree temperature is transmitted as
`raw - 100` (allowing sub-zero values without a sign character). The capture device has no
external temperature probe attached, so whichever field carries it here would read a constant
`100` (raw) / `0` (after the -100 offset) and is indistinguishable from this protocol's other
permanently-zero fields (`:C=` fields 0-7, `:B=` field 1) by correlation alone. Needs either a unit
with a probe attached, or a capture where the ambient temperature visibly changes, to pin down
which field it is.

**Official protocol manual cross-reference:** Junctek publishes a communication protocol manual
for the KH-F series (the RS485/serial-addressed sibling protocol, using explicit `:R##=`/`:W##=`
read/write commands with checksums - a different wire format than this device's WebSocket push
messages, but the same underlying data model). Its `:R50=` "read all measurement values" response
is documented field-by-field and independently confirms several things found here:
- Temperature is `raw - 100` (in Celsius) - see above.
- Remaining capacity is Ah &divide;1000, and remaining time is in minutes - both match `:A=`
  fields 4 and 3 here exactly.
- Current direction is `0`=discharge / `1`=charge - matches `:A=` field 2 here, now confirmed by
  three independent sources (this manual, `ha-addon-km140f` below, and this project's own
  capture-timing cross-checks).
- It documents an explicit **output/fault status enum**: `0`=ON (no fault), `1`=OVP, `2`=OCP,
  `3`=LVP, `4`=NCP, `5`=OPP, `6`=OTP, `99`=OFF. This is the strongest lead yet for what `:C=`'s
  always-`0` fields might mean if the energy-counter theory above turns out wrong - `0` = "no
  fault" is consistent with every capture so far never having tripped a protection limit.
- It documents **two genuinely separate settings** - "Battery Capacity" (Ah, command `W28`) and
  "Remaining Capacity Percentage" (`W60`) - matching exactly the two distinct actions taken when
  capturing the 850Ah/70% session earlier (capacity and percentage were set independently).
- Its own `:R50=` example uses current &divide;100, not &divide;1000 like this device's `:A=` -
  not a contradiction, just a different current-sensor resolution per model (the manual's own
  spec table lists 0.01A resolution for the KH110F vs 0.1A for the KH140F/160F; this device
  apparently transmits at finer 0.001A resolution).

**Cross-reference:** [bootuz-dinamon/ha-addon-km140f](https://github.com/bootuz-dinamon/ha-addon-km140f)
is an independent Home Assistant add-on for the same device family and confirms every `:A=` field
above (including the direction/sign convention) with identical scale factors. Interestingly, it
talks to the device over **plain raw TCP** - a direct socket connection, no HTTP/WebSocket
handshake, requests sent as bare `:A\n`/`:C\n` - unlike the WebSocket transport confirmed here.
This is most likely a firmware or WiFi-module revision difference across KM-F units rather than a
mistake on either side; its `:C=` message also only has 2 fields (energy totals) versus the 9
mostly-static fields seen here, reinforcing that the two are talking to different firmware
versions. Don't assume its transport-layer details apply to this binding's target device, but its
`:A=` field mapping is a strong independent confirmation of the values above.

The related KG-F series RS485 protocol is well documented and uses similar field scaling (voltage
/100, current /100, capacity /1000); the KM-F WiFi variant clearly shares some of it, but the
transport, polling model and field mapping above were independently re-derived and verified against
this WebSocket protocol and should be trusted over the RS485-based assumptions in older notes.

Useful references:

- [Junctek KM140F to Solar Assistant (DIY Solar Forum)](https://diysolarforum.com/threads/junctek-km140f-to-solar-assistant.96901/)
- [tfyoung/esphome-junctek_kgf](https://github.com/tfyoung/esphome-junctek_kgf) (KG-F RS485 protocol implementation)
- [AnalogThinker/junctek_monitor](https://github.com/AnalogThinker/junctek_monitor) (Python implementation)
- [bootuz-dinamon/ha-addon-km140f](https://github.com/bootuz-dinamon/ha-addon-km140f) (independent KM140F implementation, raw-TCP variant, confirms the `:A=` field mapping)
- Junctek's official KH-F series user manual and communication protocol chapter (vendor PDF, not linked here - documents the RS485-style `:R##=`/`:W##=` addressed protocol; confirms temperature encoding, the fault-status enum, and the direction convention used above)

## Building

The project is built with the included Maven wrapper:

```shell
cd org.openhab.binding.junctek
mvnw -s ../dev-settings.xml clean install
```

The resulting `target/org.openhab.binding.junctek-*.jar` can be dropped into the `addons` folder of an openHAB 5.2 installation.
