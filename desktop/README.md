# MeshTRX Desktop

The MeshTRX desktop client: the same thing the Android app does, but on a
computer. The link to the device is Bluetooth LE, voice is Codec2 3200,
the same as in the firmware.

Linux (x86-64 and 64-bit Raspberry Pi), Windows and macOS. Developed and tested on Linux.

## Features

- **Voice**: transmit by holding the button or the space bar, with a countdown
  to the 10-second limit; receive with a buffer against choppy air; choice of
  microphone and speaker
- **Calls**: all-call and private call; incoming calls can be accepted or declined
- **Messages**: broadcast and addressed, with delivery confirmation
- **Files**: send over the mesh and receive with saving to disk
- **Radar**: peers by signal strength
- **Map**: peers by coordinates from beacons, without using the internet
- **Settings**: channel, power, call sign, beacon interval, repeater mode
- **Diagnostics**: event log and counters — something the phone doesn't have

## Running from source

```bash
python3 -m venv .venv
.venv/bin/pip install -r desktop/requirements.txt
.venv/bin/python desktop/run.py
```

Codec2 comes from the system:

| System | How to install |
|---------|---------------|
| Debian/Ubuntu | `apt install libcodec2-1.2` (or `libcodec2-dev`) |
| Fedora | `dnf install codec2` |
| macOS | `brew install codec2` |
| Windows | put `codec2.dll` next to the program |

If the library is not found, the client says so at startup instead of
silently running without voice.

## Program structure

| File | Responsibility |
|------|-----------------|
| `protocol.py` | BLE packet formats — the only place where they are described |
| `link.py` | connection, endless reconnection, data exchange |
| `codec2.py` | wrapper around the native codec via ctypes |
| `audio.py` | microphone and speaker, 20 ms frames |
| `client.py` | core: network state, voice, files, calls |
| `config.py` | settings and device PIN codes in the home directory |
| `ui/` | PySide6 window: tabs, radar, map, theme |

The core does not depend on Qt: all the logic can be run against a live device
without a window — that is exactly how it was tested.

## Good to know

- **The PIN is asked once** per device and remembered. If the device
  rejects it, the saved one is forgotten and the client asks again.
- **On exit the connection is closed forcibly**, including on Ctrl+C.
  The device keeps an abandoned connection until the supervision timeout and
  does not advertise during all that time — from outside it looks like "the radio vanished".
- **Voice goes in 80 ms packets** (four Codec2 frames). Before
  playback a buffer of about a quarter second is collected, otherwise speech
  breaks up every time a packet is late.
- **The desktop client has no coordinates of its own**: they are entered manually
  on the map tab, and the same ones are sent to the device when it asks for them for a beacon.

## Tested on a live pair of devices

| What | Result |
|-----|-----------|
| Scan, connect, read settings | works, connecting takes ~3 s |
| Text from the computer to the air | delivered to the second board |
| Text from the air to the computer | received, sender recognized |
| Voice from the computer to the air | 17 packets received by the board |
| Voice from the air | 20 of 20, decodes to audio |
| Beacon | the peer appeared in the list and on the radar |

The peer address is taken from the beacon (`PEER_SEEN`) and used as is —
it is the same byte order the device expects. Do not substitute the string
from the firmware's diagnostic console: there the address is printed
as a 16-bit value, i.e. with the byte order reversed.

## Test suite on a live pair

```bash
PYTHONPATH=firmware/test/harness/vendor \
    .venv/bin/python desktop/tests/test_live.py [--only text,voice]
```

On the left, a computer with the client, connected over BLE to its own board; on the right, a second
board with the test console acting as the correspondent. The whole path is checked:
client core, BLE, radio and back.

Nine blocks, 28 checks: link and reading settings, text in both directions with
confirmation and Cyrillic, voice in both directions, calls of every kind with accept
and decline, beacons and peer addressing, file transfer, channel and
power change, three reconnection cycles, operation under opposing traffic.

The settings block checks the channel change not by the device's reply but over the air:
after switching to another channel the correspondent stops hearing the client, and
after switching back hears it again.
