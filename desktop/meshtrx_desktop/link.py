"""BLE link with the device: connection, reconnection, packet exchange.

Lives in its own thread with its own asyncio loop — the interface shouldn't wait
for the radio. It hands parsed events out through a callback.

Reconnection here is endless and rescans. This isn't
overcaution: on Android exactly these two things were broken — the limit of ten
attempts made the app go silent forever, and connecting by address alone
failed because the system forgets the device after a disconnect.
"""

from __future__ import annotations

import asyncio
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass

from bleak import BleakClient, BleakScanner

from . import protocol as proto
from . import usb_link

USB_PREFIX = "usb:"

RECONNECT_DELAYS = (3, 5, 7, 10, 20, 30, 60)   # seconds, after that — the last value


@dataclass
class Device:
    name: str
    address: str
    rssi: int | None = None


class Link:
    def __init__(self, on_event: Callable[[object], None],
                 on_state: Callable[[str, str], None] | None = None):
        self._on_event = on_event
        self._on_state = on_state or (lambda state, detail: None)
        self._loop: asyncio.AbstractEventLoop | None = None
        self._thread: threading.Thread | None = None
        self._client: BleakClient | None = None
        self._address: str | None = None
        self._want_connection = False
        self._attempt = 0
        self._connected_at = 0.0
        self._usb: usb_link.UsbTransport | None = None
        self.authorized = False

    # ---------- thread lifecycle ----------
    def start(self):
        if self._thread:
            return
        ready = threading.Event()

        def runner():
            self._loop = asyncio.new_event_loop()
            asyncio.set_event_loop(self._loop)
            ready.set()
            self._loop.run_forever()

        self._thread = threading.Thread(target=runner, name="meshtrx-ble", daemon=True)
        self._thread.start()
        ready.wait(5)

    def stop(self):
        self._want_connection = False
        self._stop_usb()
        if self._loop:
            try:
                asyncio.run_coroutine_threadsafe(self._disconnect(), self._loop).result(5)
            except Exception:                                     # noqa: BLE001
                # Windows doesn't always manage to drop Bluetooth within 5 s, and
                # the program crashed on exit with a TimeoutError window. There's no reason
                # to wait longer: the process is closing anyway, the system will release the link.
                pass
            self._loop.call_soon_threadsafe(self._loop.stop)
        if self._thread:
            self._thread.join(timeout=3)
        self._thread = None

    def _submit(self, coro):
        if not self._loop:
            raise RuntimeError("Link.start() was not called")
        return asyncio.run_coroutine_threadsafe(coro, self._loop)

    # ---------- scanning ----------
    def scan(self, timeout: float = 6.0) -> list[Device]:
        return self._submit(self._scan(timeout)).result(timeout + 5)

    async def _scan(self, timeout: float) -> list[Device]:
        self._on_state("scanning", "")
        found: list[Device] = []
        try:
            for dev, adv in (await BleakScanner.discover(timeout=timeout,
                                                         return_adv=True)).values():
                if dev.name and "MeshTRX" in dev.name:
                    found.append(Device(dev.name, dev.address, adv.rssi))
        except Exception as e:                                    # noqa: BLE001
            # Without Bluetooth the radio can still be connected by cable
            self._on_state("scan_error", str(e))
        found.sort(key=lambda d: -(d.rssi or -999))
        # Radios on a cable first: if a wire was plugged in, that's what's wanted
        found[:0] = [Device(f"MeshTRX via USB ({desc})", USB_PREFIX + dev)
                     for dev, desc in usb_link.find_ports()]
        self._on_state("scan_done", f"{len(found)}")
        return found

    # ---------- connection ----------
    def connect(self, address: str):
        self._address = address
        self._want_connection = True
        self._attempt = 0
        if address.startswith(USB_PREFIX):
            self._stop_usb()
            self._usb = usb_link.UsbTransport(address[len(USB_PREFIX):],
                                              self._on_usb_payload, self._on_usb_state)
            self._usb.start()
            return
        self._submit(self._connect_loop())

    def disconnect(self):
        self._want_connection = False
        if self._usb:
            self._stop_usb()
            self._on_state("disconnected", "")
            return
        self._submit(self._disconnect())

    @property
    def connected(self) -> bool:
        if self._usb:
            return self._usb.is_open
        return bool(self._client and self._client.is_connected)

    @property
    def via_usb(self) -> bool:
        return self._usb is not None

    def _stop_usb(self):
        usb, self._usb = self._usb, None
        if usb:
            usb.stop()

    def _on_usb_state(self, state: str, detail: str):
        if state == "connected":
            self._connected_at = time.time()
            # No PIN needed over the cable: access to the wire already means access to the radio
            self.authorized = True
            detail = USB_PREFIX + detail
        elif state == "disconnected":
            self.authorized = False
        self._on_state(state, detail)

    def _on_usb_payload(self, payload: bytes):
        self._on_notify(None, bytearray(payload))

    @property
    def uptime(self) -> float:
        return time.time() - self._connected_at if self.connected else 0.0

    async def _connect_loop(self):
        while self._want_connection and not self.connected:
            self._attempt += 1
            try:
                await self._connect_once()
                self._attempt = 0
                return
            except Exception as e:                                # noqa: BLE001
                delay = RECONNECT_DELAYS[min(self._attempt - 1, len(RECONNECT_DELAYS) - 1)]
                self._on_state("reconnecting",
                               f"attempt {self._attempt}, retrying in {delay} s: {e}")
                await asyncio.sleep(delay)

    async def _connect_once(self):
        self._on_state("connecting", self._address or "")
        target: object = self._address
        if self._attempt > 1:
            # A fresh scan: after a disconnect the system forgets the device, and
            # connecting by address alone doesn't find it.
            found = await BleakScanner.find_device_by_address(self._address, timeout=10)
            if found is None:
                raise RuntimeError("device not found during scan")
            target = found

        client = BleakClient(target, timeout=20.0,
                             disconnected_callback=self._on_disconnected)
        await client.connect()
        await client.start_notify(proto.TX_CHAR, self._on_notify)
        self._client = client
        self._connected_at = time.time()
        self.authorized = False
        self._on_state("connected", self._address or "")

    def _on_disconnected(self, _client):
        self._client = None
        self.authorized = False
        self._on_state("disconnected", "")
        if self._want_connection and self._loop:
            self._attempt = 0
            asyncio.run_coroutine_threadsafe(self._connect_loop(), self._loop)

    async def _disconnect(self):
        client, self._client = self._client, None
        if client:
            try:
                await client.disconnect()
            except Exception:                                     # noqa: BLE001
                pass

    # ---------- exchange ----------
    def _on_notify(self, _sender, data: bytearray):
        try:
            self._on_event(proto.parse(bytes(data)))
        except Exception as e:                                    # noqa: BLE001
            self._on_state("parse_error", str(e))

    def send(self, payload: bytes):
        """Send a command. Doesn't block the calling thread."""
        if self._usb:
            return self._usb.send(payload)
        if not self.connected:
            return False
        self._submit(self._send(payload))
        return True

    async def _send(self, payload: bytes):
        try:
            await self._client.write_gatt_char(proto.RX_CHAR, payload, response=False)
        except Exception as e:                                    # noqa: BLE001
            self._on_state("send_error", str(e))

    def send_sync(self, payload: bytes, timeout: float = 5.0) -> bool:
        """Send and wait for the write confirmation — for commands whose order
        matters (PIN, settings, file start)."""
        if self._usb:
            return self._usb.send(payload)
        if not self.connected:
            return False
        try:
            self._submit(self._send(payload)).result(timeout)
            return True
        except Exception:                                         # noqa: BLE001
            return False
