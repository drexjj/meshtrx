#!/usr/bin/env python3
"""Testing the desktop client on a live pair: client ↔ device ↔ device.

On the left, a computer with the client, connected over BLE to its own board. On the right,
a second board with the test console, which plays the correspondent on the air.
This checks the whole path: the client core, BLE, radio and back.

Run (from the repository root):
    PYTHONPATH=firmware/test/harness/vendor \
        .venv-desktop/bin/python desktop/tests/test_live.py [--only text,voice]

Blocks: link, text, voice, calls, beacon, files, settings, reconnect, load.
"""

from __future__ import annotations

import argparse
import os
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
sys.path.insert(0, os.path.join(ROOT, "desktop"))
sys.path.insert(0, os.path.join(ROOT, "firmware/test/harness"))

import numpy as np                                          # noqa: E402
from device import Device as Board                          # noqa: E402
from meshtrx_desktop import protocol as proto               # noqa: E402
from meshtrx_desktop.client import Client                   # noqa: E402
from meshtrx_desktop.codec2 import Codec2, PACKET_SAMPLES   # noqa: E402

CHANNEL = 22
BOARD_POWER = 9          # the correspondent board: the boards sit on the desk
CLIENT_POWER = 14        # the client device power is set through the client itself

results: list[tuple[str, bool, str]] = []


def check(name: str, ok: bool, detail: str = "") -> bool:
    results.append((name, ok, detail))
    print(f"  {'✓ OK  ' if ok else '✗ FAIL'} {name}" + (f" — {detail}" if detail else ""))
    return ok


def wait_until(predicate, timeout: float, step: float = 0.2) -> bool:
    deadline = time.time() + timeout
    while time.time() < deadline:
        if predicate():
            return True
        time.sleep(step)
    return False


class Collector:
    """Counts client events — the test needs not just "something arrived", but how many."""

    def __init__(self, client: Client):
        self.counts: dict[str, int] = {}
        self.last: dict[str, object] = {}
        client.subscribe(self._on)

    def _on(self, event: str, payload: object):
        self.counts[event] = self.counts.get(event, 0) + 1
        self.last[event] = payload

    def count(self, event: str) -> int:
        return self.counts.get(event, 0)

    def reset(self, event: str | None = None):
        if event:
            self.counts.pop(event, None)
        else:
            self.counts.clear()


# ---------------------------------------------------------------- blocks

def test_link(client: Client, board: Board, col: Collector, peer_addr: str):
    print("\n[1] Client link with the device")
    check("device connected", client.link.connected)
    check("settings read", bool(client.settings),
          ", ".join(f"{k}={v}" for k, v in list(client.settings.items())[:3]))
    ok = wait_until(lambda: col.count("status") > 0, 20)
    check("device sends status", ok,
          f"channel {client.channel}, signal {client.rssi} dBm" if ok else "no status in 20 s")


def test_text(client: Client, board: Board, col: Collector, peer_addr: str):
    print("\n[2] Text messages")
    board.drain()
    client.send_message("desktop-to-air", peer_addr)
    ev = board.wait("TEXT_RX", 12.0)
    check("client's addressed message reached the board", ev is not None,
          f"len={ev.get('len')} crc={ev.get('crc')}" if ev else "not received")

    # The correspondent board has no phone: since firmware 4.4.32 it replies
    # "accepted by node" — the message waits on the radio — not "delivered"
    ack = wait_until(lambda: any(m.outgoing and (m.delivered or m.stored)
                                 for m in client.messages), 8)
    check("delivery confirmation came back to the client", ack,
          "accepted by node" if ack and any(m.stored for m in client.messages) else "")

    before = len(client.messages)
    board.send_text(client.own_id, "air-to-desktop")
    got = wait_until(lambda: len(client.messages) > before, 12)
    check("message from the air reached the client", got,
          client.messages[-1].text if got else "not received")

    before = len(client.messages)
    board.send_text("BCAST", "broadcast-check")
    got = wait_until(lambda: len(client.messages) > before, 12)
    check("broadcast message received", got)

    board.drain()
    # Cyrillic and special characters on purpose: checks that UTF-8 survives the air
    client.send_message("Кириллица и знаки: №«»—", peer_addr)
    ev = board.wait("TEXT_RX", 12.0)
    if ev:
        text = bytes.fromhex(ev.get("hex", "")).decode("utf-8", "replace")
        check("text is not corrupted", text == "Кириллица и знаки: №«»—", f"{text} (len={ev.get('len')}, hex={ev.get('hex')})")
    else:
        check("text is not corrupted", False, "message did not arrive")


def test_voice(client: Client, board: Board, col: Collector, peer_addr: str):
    print("\n[3] Voice")
    codec = Codec2()
    tone = (7000 * np.sin(2 * np.pi * 440 * np.arange(PACKET_SAMPLES) / 8000)).astype("<i2")
    packet = codec.encode_packet(tone.tobytes())

    board.rx_reset(); board.drain()
    client.link.send(proto.ptt(True))
    time.sleep(0.3)
    for _ in range(30):
        client.link.send(proto.audio(packet))
        time.sleep(0.085)
    client.link.send(proto.ptt(False))
    time.sleep(3)
    _stats, types = board.rx_stats()
    got = types.get("A0", 0)
    check("client voice reached the board", got >= 24, f"{got} of 30 packets")

    col.reset("audio_rx")
    board.send_audio(30, 80)
    time.sleep(6)
    received = col.count("audio_rx")
    check("voice from the air reached the client", received >= 27, f"{received} of 30 packets")
    codec.close()


def test_calls(client: Client, board: Board, col: Collector, peer_addr: str):
    print("\n[4] Calls")
    col.reset("call")
    board.call("all")
    got = wait_until(lambda: client.incoming_call is not None, 12)
    check("incoming call visible to the client", got,
          f"from {client.incoming_call.call_sign or client.incoming_call.sender_id}"
          if got else "call did not arrive")
    if got:
        board.drain()
        client.accept_call()
        ev = board.wait("LORA_RX", 10.0, type="E4")
        check("call accept reached the board", ev is not None)
        client.call_active = False

    # The firmware doesn't start a new call until the previous one is closed, so
    # first we end the one accepted above.
    client.cancel_call()
    time.sleep(2)
    board.drain()
    client.call("all")
    ev = board.wait("LORA_RX", 12.0, type="E0")
    check("client call went out on air", ev is not None)
    time.sleep(1)
    client.cancel_call()
    time.sleep(1.5)

    # The alarm call was removed from the project; we check declining a regular one
    board.call("all")
    wait_until(lambda: client.incoming_call is not None, 12)
    if client.incoming_call:
        board.drain()
        client.reject_call()
        ev = board.wait("LORA_RX", 10.0, type="E5")
        check("call decline reached the board", ev is not None)


def test_beacon(client: Client, board: Board, col: Collector, peer_addr: str):
    print("\n[5] Beacons and the peer list")
    client.peers.clear(); client.peer_seen.clear()
    board.send_beacon()
    got = wait_until(lambda: len(client.active_peers()) > 0, 15)
    check("peer appeared in the list", got,
          ", ".join(f"{p.call_sign or p.device_id} {p.rssi} dBm"
                    for p in client.active_peers()) if got else "beacon not received")
    if got:
        peer = client.active_peers()[0]
        check("peer address is usable for sending",
              peer.device_id[-4:].upper() == peer_addr.upper(),
              f"from beacon {peer.device_id[-4:]}, expected {peer_addr}")


def test_files(client: Client, board: Board, col: Collector, peer_addr: str):
    print("\n[6] Files")
    payload = bytes((i * 31 + 7) & 0xFF for i in range(1024))
    # The device may still be busy after the previous block — let it
    # finish, otherwise we'd be testing someone else's timeout rather than files.
    wait_until(lambda: client.settings is not None, 1)
    time.sleep(3)
    board.drain()
    client.send_file("probe.bin", payload, proto.FileType.BINARY, peer_addr)
    status = client.upload_status
    check("device accepted the file for upload",
          status is not None and status.accepted,
          status.text if status else "device did not reply to the header")
    ev = board.wait("FILE_RX_START", 40.0)
    check("board started receiving the file from the client", ev is not None,
          f"size {ev.get('size')} B, chunks {ev.get('chunks')}" if ev else "header did not arrive")
    if ev:
        done = board.wait("FILE_RX", 90.0)
        check("file arrived intact",
              done is not None and done.get("pattern_ok") != "0",
              f"{done.get('size')} B, chunks {done.get('chunks')}, "
              f"mismatches {done.get('bad')}" if done else "did not complete")


def test_settings(client: Client, board: Board, col: Collector, peer_addr: str):
    print("\n[7] Device settings through the client")
    base_channel = client.channel
    target = 5 if base_channel != 5 else 7
    client.set_channel(target)
    time.sleep(2)
    ok = wait_until(lambda: client.channel == target, 10)
    check("channel changed", ok, f"{base_channel} → {client.channel}")

    # On another channel the board must not hear us — that confirms the change
    board.drain()
    client.send_message("wrong-channel", peer_addr)
    ev = board.wait("TEXT_RX", 6.0)
    check("board does not hear on another channel", ev is None,
          "received, although it should not have" if ev else "silence, as expected")

    client.set_channel(base_channel)
    time.sleep(2)
    board.drain()
    client.send_message("back-on-channel", peer_addr)
    ev = board.wait("TEXT_RX", 12.0)
    check("link restored after returning to the channel", ev is not None)

    client.apply_settings(tx_power=CLIENT_POWER)
    time.sleep(1.5)
    client.request_settings()
    ok = wait_until(lambda: client.settings.get("tx_power") == CLIENT_POWER, 8)
    check("power applied", ok, f"tx_power={client.settings.get('tx_power')}")


def test_reconnect(client: Client, board: Board, col: Collector, peer_addr: str):
    print("\n[8] Reconnection")
    address = client.device.address
    times = []
    for i in range(3):
        client.disconnect()
        ok = wait_until(lambda: not client.link.connected, 10)
        if not ok:
            check(f"cycle {i + 1}: disconnect", False, "device did not release the connection")
            continue
        time.sleep(1.0)
        t0 = time.time()
        client.link.connect(address)
        ok = wait_until(lambda: client.link.connected, 40)
        times.append(time.time() - t0)
        if not ok:
            check(f"cycle {i + 1}: connect", False, "did not connect within 40 s")
            return
    check("three reconnection cycles", len(times) == 3,
          f"time: {', '.join(f'{t:.1f} s' for t in times)}" if times else "none succeeded")

    time.sleep(2)
    board.drain()
    client.send_message("after-reconnect", peer_addr)
    ev = board.wait("TEXT_RX", 12.0)
    check("link works after reconnecting", ev is not None)


def test_load(client: Client, board: Board, col: Collector, peer_addr: str):
    print("\n[9] Client under opposing traffic")
    # The interval is chosen so the air is busy but not completely jammed: in
    # half-duplex a board that transmits continuously physically can't
    # receive anything, and the test would be checking the laws of nature, not the client.
    board.load_start("mixed", 1500)
    time.sleep(1)
    col.reset("message"); col.reset("audio_rx")
    delivered = 0
    for i in range(5):
        board.drain()
        client.send_message(f"under-load-{i}", peer_addr)
        if board.wait("TEXT_RX", 12.0):
            delivered += 1
        time.sleep(0.8)
    board.load_stop()
    check("messages get through under load", delivered >= 3, f"{delivered} of 5")
    check("client received opposing traffic", col.count("message") > 0,
          f"received {col.count('message')} messages")


def test_new(client: Client, board: Board, col: Collector, peer_addr: str):
    print("\n[10] Catching up with the phone: key, channel scan, voice messages, counters")
    phrase = "desktop-key-check"
    client.set_passphrase(phrase)
    got = wait_until(lambda: bool(client.key_fingerprint), 8)
    board.drain()
    board.send(f"KEY PASS {phrase}")
    ev = board.wait("KEY", 5.0)
    check("key set, fingerprint visible to the client", got, client.key_fingerprint or "no KEY_STATE")
    check("fingerprint matches the board", bool(ev) and ev.get("fp") == client.key_fingerprint,
          f"client {client.key_fingerprint}, board {ev.get('fp') if ev else '—'}")
    board.drain()
    client.send_message("encrypted-check", peer_addr)
    rx = board.wait("TEXT_RX", 12.0)
    check("message with a key arrived", rx is not None)
    client.clear_key()
    board.send("KEY OFF")
    gone = wait_until(lambda: not client.key_fingerprint, 8)
    check("key cleared", gone)

    col.reset("channel_scan")
    client.scan_channels()
    got = wait_until(lambda: col.count("channel_scan") > 0, 30)
    scan = client.channel_scan
    check("free channel scan returned levels", got and scan is not None
          and len(scan.levels) == client.band.count,
          f"quietest channel {scan.best}, channels {len(scan.levels)}" if got and scan else "no reply")
    client.set_channel(CHANNEL)
    time.sleep(2)

    codec = Codec2()
    tone = (7000 * np.sin(2 * np.pi * 440 * np.arange(PACKET_SAMPLES) / 8000)).astype("<i2")
    voice = codec.encode_packet(tone.tobytes()) * 100          # 8 s
    board.drain()
    msg = client.send_voice(voice, None)
    rx = board.wait("FILE_RX", 40.0)
    check("client voice message to all reached the board", rx is not None,
          f"received {rx.get('chunks')}" if rx else "not received")
    done = wait_until(lambda: msg is not None and (msg.stored or msg.failed), 20)
    check("client showed \"sent to all\"", done and msg.stored and not msg.failed)

    client.chat_open = False
    before = client.unread_messages
    board.send_file("voice", 2000, "BCAST", timeout=60)
    got = wait_until(lambda: any(m.voice and not m.outgoing for m in client.messages), 20)
    check("voice message from the air arrived in the chat", got)
    check("unread messages counted", client.unread_messages > before,
          f"{before} → {client.unread_messages}")

    before = client.missed_calls
    board.call("all")
    wait_until(lambda: client.incoming_call is not None, 12)
    missed = wait_until(lambda: client.missed_calls > before, 45)
    check("unanswered call counted as missed", missed,
          f"{before} → {client.missed_calls}")


BLOCKS = {
    "link": test_link, "text": test_text, "voice": test_voice, "calls": test_calls,
    "beacon": test_beacon, "files": test_files, "settings": test_settings,
    "reconnect": test_reconnect, "load": test_load, "new": test_new,
}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--board", default="", help="correspondent board port")
    ap.add_argument("--device", default="", help="client BLE device name")
    ap.add_argument("--only", default="", help=",".join(BLOCKS))
    args = ap.parse_args()

    from device import discover_ports
    port = args.board or (discover_ports(2)[-1] if discover_ports(2) else None)
    if not port:
        print("correspondent board port not found")
        return 1

    board = Board(port, name="board")
    time.sleep(1.2)
    board.set_channel(CHANNEL)
    board.testmode(True)
    board.set_power(BOARD_POWER)
    time.sleep(1)
    info = board.info()
    print(f"correspondent board: {info.get('name')} channel {info.get('ch')} "
          f"power {info.get('pwr')} dBm on {port}")
    # The board address in the byte order the air expects
    board_id = info.get("id")
    peer_addr = board_id[2:4] + board_id[0:2]

    client = Client()
    client.start()
    found = client.scan(8)
    print(f"BLE: {[d.name for d in found]}")
    target = next((d for d in found if args.device in d.name), None) if args.device \
        else (found[0] if found else None)
    if target is None:
        print("client device not found over BLE")
        board.close(); client.stop()
        return 1
    print(f"client connecting to {target.name}")
    client.connect(target)
    if not wait_until(lambda: client.link.connected, 40):
        print("failed to connect")
        board.close(); client.stop()
        return 1
    time.sleep(2.5)

    # Our own address for the board: in the device name the bytes are in reverse order
    # relative to how the console command TX TEXT reads them.
    name_tail = target.name[-4:]
    client.own_id = name_tail[2:4] + name_tail[0:2]
    client.set_channel(CHANNEL)
    client.apply_settings(tx_power=CLIENT_POWER)
    time.sleep(2)

    col = Collector(client)
    only = {x.strip() for x in args.only.split(",") if x.strip()}
    t0 = time.time()
    try:
        for name, func in BLOCKS.items():
            if only and name not in only:
                continue
            func(client, board, col, peer_addr)
    finally:
        board.load_stop()
        board.testmode(False)
        board.close()
        client.disconnect()
        time.sleep(1.5)
        client.stop()

    passed = sum(1 for _, ok, _ in results if ok)
    print("\n" + "=" * 60)
    print(f"TOTAL: {passed}/{len(results)} checks in {time.time() - t0:.0f} s")
    for name, ok, detail in results:
        if not ok:
            print(f"  ✗ {name} — {detail}")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
