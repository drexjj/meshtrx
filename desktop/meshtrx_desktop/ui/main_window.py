"""Main window: a header with the link and tabs by function."""

from __future__ import annotations

from PySide6.QtCore import Qt, QThread, QTimer, Signal
from PySide6.QtWidgets import (QApplication, QComboBox, QHBoxLayout,
                               QInputDialog, QLabel, QMainWindow, QMessageBox,
                               QPushButton, QStatusBar, QTabWidget, QVBoxLayout,
                               QWidget)

from ..client import Client
from ..config import Config
from . import theme
from .bridge import Bridge
from .diagnostics import DiagnosticsTab
from .files import FilesTab
from .map import MapTab
from .messages import MessagesTab
from .radar import RadarTab
from .settings import SettingsTab
from .voice import VoiceTab


class ScanWorker(QThread):
    """Scanning takes seconds, and the window shouldn't freeze during that time."""

    done = Signal(list)

    def __init__(self, client: Client, seconds: float = 6.0):
        super().__init__()
        self.client, self.seconds = client, seconds

    def run(self):
        try:
            self.done.emit(self.client.scan(self.seconds))
        except Exception:                                        # noqa: BLE001
            self.done.emit([])


class MainWindow(QMainWindow):
    def __init__(self, client: Client, config: Config | None = None):
        super().__init__()
        self.client = client
        self.config = config or Config()
        self.bridge = Bridge(client)
        self.setWindowTitle("MeshTRX")
        self.resize(980, 700)

        central = QWidget()
        root = QVBoxLayout(central)
        root.addWidget(self._build_header())

        self.tabs = QTabWidget()
        self.voice_tab = VoiceTab(client, self.bridge)
        self.tabs.addTab(self.voice_tab, "Voice")
        self.tabs.addTab(MessagesTab(client, self.bridge), "Messages")
        self.tabs.addTab(FilesTab(client, self.bridge), "Files")
        self.tabs.addTab(RadarTab(client, self.bridge), "Radar")
        self.tabs.addTab(MapTab(client, self.bridge), "Map")
        self.tabs.addTab(SettingsTab(client, self.bridge, on_theme=self.set_theme,
                                     current_theme=self.config.get("ui_theme", "main")),
                         "Settings")
        self.tabs.addTab(DiagnosticsTab(client, self.bridge), "Diagnostics")
        # Counters on the tabs, like on the phone: missed calls — on
        # "Voice", unread — on "Messages". Opened the tab — reset it.
        self.tabs.currentChanged.connect(self.on_tab)
        # Tabs always switch — settings, the theme and the update check
        # are needed without a radio too. Without a link we disable only what talks to the radio.
        self._set_connected(False)
        root.addWidget(self.tabs, 1)
        self.setCentralWidget(central)

        self.setStatusBar(QStatusBar())
        self.statusBar().showMessage("not connected")

        self.bridge.state_changed.connect(self.on_state)
        self.bridge.status_changed.connect(self.on_status)
        self.bridge.pin_result.connect(self.on_pin)
        self.bridge.call_changed.connect(self.on_call)
        self.bridge.counters.connect(self.on_counters)

        # A device we've already worked with is connected automatically: the user
        # doesn't need to look for it in the list every time.
        QTimer.singleShot(300, self.start_up)
        # The device frees the slot from a silent client, so
        # we remind it about ourselves even when the user is just listening to the air.
        self._keepalive = QTimer(self)
        self._keepalive.timeout.connect(self.client.keepalive)
        self._keepalive.start(20000)

    def start_up(self):
        last = self.config.last_device
        if last:
            self.statusBar().showMessage("connecting to the last device…")
            from ..link import Device as LinkDevice
            self.client.connect(LinkDevice(name="MeshTRX", address=last))
            QTimer.singleShot(12000, self._scan_if_idle)
        else:
            self.scan()

    def _scan_if_idle(self):
        if not self.client.link.connected:
            self.scan()

    # ---------- header ----------
    def _build_header(self) -> QWidget:
        header = QWidget()
        row = QHBoxLayout(header)
        row.setContentsMargins(0, 0, 0, 6)

        self.devices = QComboBox(); self.devices.setMinimumWidth(260)
        row.addWidget(self.devices)
        self.btn_scan = QPushButton("Scan"); self.btn_scan.clicked.connect(self.scan)
        row.addWidget(self.btn_scan)
        self.btn_connect = QPushButton("Connect")
        self.btn_connect.setProperty("accent", True)
        self.btn_connect.clicked.connect(self.toggle_connection)
        row.addWidget(self.btn_connect)

        row.addStretch()
        self.link_label = QLabel("no link"); self.link_label.setProperty("dim", True)
        row.addWidget(self.link_label)
        self.signal_label = QLabel(""); self.signal_label.setProperty("dim", True)
        row.addWidget(self.signal_label)
        self.battery_label = QLabel(""); self.battery_label.setProperty("dim", True)
        row.addWidget(self.battery_label)
        return header

    # ---------- actions ----------
    def scan(self):
        if getattr(self, "_scanner", None) and self._scanner.isRunning():
            return
        self.btn_scan.setEnabled(False)
        self.statusBar().showMessage("searching for devices…")
        self._scanner = ScanWorker(self.client)
        self._scanner.done.connect(self.on_scan_done)
        self._scanner.start()

    def on_scan_done(self, found: list):
        self.devices.clear()
        for dev in found:
            self.devices.addItem(f"{dev.name}   {dev.rssi} dBm", dev)
        self.btn_scan.setEnabled(True)
        self.statusBar().showMessage(
            f"devices found: {len(found)}" if found
            else "no devices found — turn on the power and Bluetooth")

    def toggle_connection(self):
        if self.client.link.connected:
            self.client.disconnect()
            return
        dev = self.devices.currentData()
        if dev is None:
            self.statusBar().showMessage("select a device first")
            return
        self.client.connect(dev)

    def on_state(self, state: str, detail: str):
        human = {
            "scanning": "searching…", "connecting": "connecting…",
            "connected": "connected", "disconnected": "link lost",
            "reconnecting": "reconnecting…",
        }.get(state, state)
        self.link_label.setText(human)
        self.link_label.setStyleSheet(
            f"color: {theme.ACCENT}" if state == "connected" else f"color: {theme.TEXT_DIM}")
        self.btn_connect.setText("Disconnect" if state == "connected" else "Connect")
        self._set_connected(state == "connected")
        self.statusBar().showMessage(f"{human} {detail}".strip())

        if state == "connected":
            dev = self.client.device
            if dev:
                self.config.last_device = dev.address
            QTimer.singleShot(800, self.authorize)

    def authorize(self):
        """We ask for the PIN only for an unfamiliar device.

        The phone behaves the same way: once on the first connection. Otherwise
        every reconnection — and there can be many — would run into a dialog.
        """
        if self.client.authorized or not self.client.link.connected:
            return
        dev = self.client.device
        saved = self.config.known_pin(dev.address) if dev else None
        if saved is not None:
            self.client.submit_pin(saved)
            return
        self.ask_pin()

    def ask_pin(self):
        if self.client.authorized or not self.client.link.connected:
            return
        pin, ok = QInputDialog.getInt(self, "Device PIN",
                                      "Enter the PIN shown on the device screen:",
                                      0, 0, 9999)
        if ok:
            self._pending_pin = pin
            self.client.submit_pin(pin)

    def on_pin(self, accepted: bool):
        dev = self.client.device
        if accepted:
            self.statusBar().showMessage("PIN accepted")
            if dev and getattr(self, "_pending_pin", None) is not None:
                self.config.remember_pin(dev.address, self._pending_pin)
                self._pending_pin = None
        else:
            if dev:
                self.config.forget_device(dev.address)   # the saved one didn't work
            QMessageBox.warning(self, "PIN", "The device rejected the PIN")
            QTimer.singleShot(300, self.ask_pin)

    def on_status(self, status):
        if status is None:
            return
        self.signal_label.setText(f"channel {status.channel}   {status.rssi} dBm")
        if status.battery:
            self.battery_label.setText(f"{status.battery:.1f} V")

    def on_call(self, call):
        if call is not None:
            self.tabs.setCurrentIndex(0)
            self.raise_(); self.activateWindow()

    def _set_connected(self, connected: bool):
        for i in range(self.tabs.count()):
            page = self.tabs.widget(i)
            if isinstance(page, SettingsTab):
                page.set_connected(connected)
            elif not isinstance(page, DiagnosticsTab):
                page.setEnabled(connected)

    # ---------- counters and appearance ----------
    def on_tab(self, index: int):
        self.client.chat_open = index == 1
        if index == 1:
            self.client.mark_chat_read()
        elif index == 0:
            self.client.mark_calls_seen()
        self.on_counters()

    def on_counters(self):
        missed, unread = self.client.missed_calls, self.client.unread_messages
        self.tabs.setTabText(0, f"Voice  ({missed})" if missed else "Voice")
        self.tabs.setTabText(1, f"Messages  ({unread})" if unread else "Messages")
        # Arrived while the window was minimized or another tab was open — flash in the taskbar
        if (missed or unread) and not self.isActiveWindow():
            QApplication.alert(self)

    def set_theme(self, name: str):
        self.config.set("ui_theme", name)
        QApplication.instance().setStyleSheet(theme.use(name))
        self.voice_tab.restyle()
        self.on_state(self.client.state, "")
        self.update()

    def changeEvent(self, event):
        # Came back to the window with the chat open — what arrived is already in front of the user
        super().changeEvent(event)
        if self.isActiveWindow() and self.tabs.currentIndex() == 1 and self.client.unread_messages:
            self.client.mark_chat_read()

    def closeEvent(self, event):
        self.client.stop()
        super().closeEvent(event)
