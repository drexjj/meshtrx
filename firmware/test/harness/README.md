# MeshTRX test bench (pair of devices)

Controls two boards over UART, runs the protocols and checks the results.
No phone needed.

## Requirements

- Both boards flashed with the dev build: `pio run -e heltec_v3_dev --target upload --upload-port /dev/ttyUSBx`
- `pyserial` (it's in `vendor/`, nothing needs installing)
- for the `phone` block — a phone with the app, connected over adb; without it
  the block is skipped and the others run as usual

## Running

```bash
# all tests
PYTHONPATH=firmware/test/harness/vendor python3 firmware/test/harness/run_tests.py

# individual blocks
... run_tests.py --only text,voice
... run_tests.py --only files
... run_tests.py --only nack,load     # channel losses and concurrent load
... run_tests.py --only phone        # phone: does the delivery mark arrive
... run_tests.py --ports /dev/ttyUSB0,/dev/ttyACM0 --logdir /tmp/meshtrx-logs
```

You don't need to look for ports: without `--ports` the found `ttyUSB*` and `ttyACM*` are used in order.
The V3 shows up through its bridge as `/dev/ttyUSB*`; the V4 exposes native USB and appears as
`/dev/ttyACM*` — a mixed pair works the same as two identical boards.

The boards can be attached to another machine. Then its ports are exported over RFC2217
(`esp_rfc2217_server` from esptool), and the bench gets their addresses via
`--ports` or the `MESHTRX_BENCH_PORTS` variable:

```bash
export MESHTRX_BENCH_PORTS='rfc2217://localhost:4000?ign_set_control,rfc2217://localhost:4001?ign_set_control'
```

`ign_set_control` is mandatory — without it pyserial does not open this server's port.
The bench lowers DTR and RTS for a network port itself: otherwise the V3 stays in reset.
Opening a port over the network takes a few seconds, and flashing this way is not possible
(the speed doesn't switch, the V4.3 doesn't enter the bootloader) — flashing is done
with esptool on the machine the boards are attached to.

Logs from both boards with timestamps are written to `--logdir` — crashes are analyzed from them.

## The phone in the bench

Checking the air misses half of the path: between the radio and the person there is
the app, and it breaks on its own. That's exactly what happened in September 2026 —
the delivery confirmation reached the phone, but the screen showed the "not
delivered" cross, because the app looked up its message by the remainder of the send
time. The radio had nothing to do with it, and the bench was silent.

The `phone` block covers this piece: the phone connects to board B over BLE,
sends an addressed message to board A and checks what can be seen with your eyes —
whether the check mark appeared, whether the confirmation arrived, whether there were extra retries.

What to know if the block starts acting up:

- **The app is driven through uiautomator, by IDs, not by
  coordinates.** Phone screens differ, and a set of checks nailed to
  coordinates falls apart on the very first different device.
- **There are 45 seconds to connect.** The radio itself drops a client
  that stays silent that long; entering the PIN step by step, with a screen dump between steps,
  doesn't fit into that time.
- **The PIN is obtained from the board itself** with the `PIN` command, and which of the two answers
  the phone first isn't known in advance, so we take the PIN from both and
  match them by the second-to-last MAC octet from the app log. The last
  octet won't do: in the BLE address it is one greater than in the device name.

## Console commands (dev build)

| Command | Purpose |
|---------|-----------|
| `PING` / `INFO` | response, full state (channel, power, heap, uptime, boot count) |
| `PIN` | PIN and device name for connecting the phone |
| `TESTMODE ON\|OFF` | bench mode: TX −9 dBm, continuous receive without a phone |
| `CH <n>` / `PWR <dBm>` | channel (0-22), power (−9…22) |
| `TX TEXT <BCAST\|hex4> <text>` | text message |
| `TX AUDIO <count> [gap_ms]` | synthetic voice stream |
| `TX PTT ON\|OFF` | hold PTT |
| `TX FILE <photo\|text\|bin\|voice\|pttvoice> <bytes> <hex4>` | file with a verifiable pattern |
| `TX BEACON` | immediate beacon |
| `TX CALL <all\|priv <id8>\|group\|sos>` | calls |
| `CALL <accept\|reject\|cancel> [seq]` | answer an incoming call |
| `RX STATS` / `RX RESET` | receive counters, losses by seq, RSSI/SNR |
| `LOSS <pct> [ALL]` | channel loss emulation: drop a share of chunks (or of all packets) |
| `LOAD START <text\|audio\|beacon\|mixed> <ms> [dest]` | background traffic |
| `LOAD STOP` / `LOAD STATS` | stop the load / sent counters |
| `RADIO` | chip state: IRQ, mode, rx_armed, DIO1 level |
| `RADIO TIME [RESET]` | milliseconds in standby/RX/TX/duty — the basis for current estimation |
| `DUTY ON\|OFF` | force duty-cycle RX, to test the mode on its own |
| `LORA <rx\|duty\|standby>` | radio mode |
| `BLE [ADV ON\|OFF]` | BLE state / advertising |
| `BLE STATS` | connections, disconnects, notify_ok/fail/retry/noconn |
| `REBOOT` | reboot |

Responses are a single line `EVT <NAME> key=value ...`, so they parse easily.

## Separate tools

| Script | What it does |
|--------|------------|
| `run_tests.py` | the main suite: text, voice, files, beacons, calls, channels, NACK, load, edge cases |
| `test_ble.py` | the whole "phone ↔ device" path: connection, PIN, reconnection cycles, traffic from the air to the phone |
| `fuzz.py` | garbage and malicious packets on air — the receiver must not crash or leak |
| `power.py` | estimates average current and battery life from the actual time spent in radio modes |
| `soak.py` | long run (hours) with CSV: heap, reboots, mode shares |
| `battery.py` | real battery discharge over BLE (without USB): voltage, average current, remaining |
| `probe_*.py` | targeted probes for analyzing a specific defect |

```bash
PYTHONPATH=firmware/test/harness/vendor python3 firmware/test/harness/power.py --window 20
PYTHONPATH=firmware/test/harness/vendor python3 firmware/test/harness/soak.py --minutes 60 --interval 60
PYTHONPATH=firmware/test/harness/vendor python3 firmware/test/harness/test_ble.py --cycles 20
```

The tests take device addresses from the devices themselves (`INFO id=…`) — the port order
can be changed, nothing needs editing.
