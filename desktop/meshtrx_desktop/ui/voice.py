"""Voice tab: the transmit button, peers on air, calls."""

from __future__ import annotations

from PySide6.QtCore import Qt, QTimer
from PySide6.QtGui import QKeyEvent
from PySide6.QtWidgets import (QComboBox, QGroupBox, QHBoxLayout, QLabel,
                               QListWidget, QListWidgetItem, QProgressBar,
                               QPushButton, QVBoxLayout, QWidget)

from ..client import Client
from . import theme
from .bridge import Bridge


class PttButton(QPushButton):
    """Transmission goes on while the button is pressed — with the mouse or the space bar.

    A radio doesn't tolerate toggles: release — go silent. That's why it's
    hold-to-talk here, not a toggle.

    When time runs out, the transmission stops by itself, but a held-down button doesn't
    continue it: to keep talking, you have to release and press again. Otherwise
    a finger forgotten on the button would occupy the channel with endless ten-second
    chunks.
    """

    def __init__(self, client: Client):
        super().__init__("TALK  (space)")
        self.client = client
        self.setMinimumHeight(110)
        self.setStyleSheet(theme.ptt_style(theme.ACCENT, theme.ON_ACCENT))
        self.setFocusPolicy(Qt.StrongFocus)
        self._blocked_until_release = False
        self.pressed.connect(self._down)
        self.released.connect(self._up)

    def _down(self):
        if self._blocked_until_release:
            return
        self.client.start_ptt()

    def _up(self):
        self._blocked_until_release = False
        self.client.stop_ptt()

    def block_until_release(self):
        """Time ran out: until the button is released, we don't start a new transmission."""
        self._blocked_until_release = self.isDown()

    def keyPressEvent(self, event: QKeyEvent):
        if event.key() == Qt.Key_Space and not event.isAutoRepeat():
            self.setDown(True); self._down(); return
        super().keyPressEvent(event)

    def keyReleaseEvent(self, event: QKeyEvent):
        if event.key() == Qt.Key_Space and not event.isAutoRepeat():
            self.setDown(False); self._up(); return
        super().keyReleaseEvent(event)


class VoiceTab(QWidget):
    def __init__(self, client: Client, bridge: Bridge):
        super().__init__()
        self.client = client
        layout = QVBoxLayout(self)

        # --- transmission ---
        self.ptt = PttButton(client)
        layout.addWidget(self.ptt)

        level_row = QHBoxLayout()
        level_row.addWidget(QLabel("Microphone"))
        self.level = QProgressBar(); self.level.setRange(0, 100); self.level.setTextVisible(False)
        level_row.addWidget(self.level)
        self.rx_label = QLabel("—"); self.rx_label.setProperty("dim", True)
        level_row.addWidget(self.rx_label)
        layout.addLayout(level_row)

        # --- calls ---
        calls = QGroupBox("Calls")
        call_row = QHBoxLayout(calls)
        btn_all = QPushButton("Call all"); btn_all.clicked.connect(lambda: client.call("all"))
        btn_priv = QPushButton("Call peer"); btn_priv.clicked.connect(self._call_private)
        for b in (btn_all, btn_priv):
            call_row.addWidget(b)
        layout.addWidget(calls)

        self.call_banner = QLabel(""); self.call_banner.setVisible(False)
        self.call_banner.setProperty("accent", True)
        layout.addWidget(self.call_banner)
        self.call_actions = QWidget(); actions = QHBoxLayout(self.call_actions)
        self.btn_accept = QPushButton("Accept"); self.btn_accept.setProperty("accent", True)
        self.btn_reject = QPushButton("Decline"); self.btn_reject.setProperty("danger", True)
        self.btn_accept.clicked.connect(client.accept_call)
        self.btn_reject.clicked.connect(client.reject_call)
        actions.addWidget(self.btn_accept); actions.addWidget(self.btn_reject)
        self.call_actions.setVisible(False)
        layout.addWidget(self.call_actions)

        # --- peers ---
        peers_box = QGroupBox("On air")
        peers_layout = QVBoxLayout(peers_box)
        mode_row = QHBoxLayout()
        mode_row.addWidget(QLabel("Listen:"))
        self.listen = QComboBox(); self.listen.addItems(["all", "caller only"])
        self.listen.currentIndexChanged.connect(
            lambda i: setattr(client, "listen_all", i == 0))
        mode_row.addWidget(self.listen)
        refresh = QPushButton("Refresh list")
        refresh.clicked.connect(client.scan_peers)
        mode_row.addWidget(refresh)
        mode_row.addStretch()
        peers_layout.addLayout(mode_row)
        self.peers = QListWidget()
        peers_layout.addWidget(self.peers)
        layout.addWidget(peers_box, 1)

        bridge.mic_level.connect(lambda v: self.level.setValue(int(v * 100)))
        bridge.peers_changed.connect(lambda _p: self.refresh_peers())
        bridge.call_changed.connect(self.on_call)
        bridge.audio_rx.connect(self.on_audio)
        bridge.ptt_changed.connect(self.on_ptt)
        bridge.ptt_limit.connect(self.on_ptt_limit)

        # The remaining talk time right on the button: the transmission will stop by itself,
        # and the person needs to see how much is left.
        self._countdown = QTimer(self)
        self._countdown.timeout.connect(self._tick_ptt)

        self._rx_timer = QTimer(self); self._rx_timer.setSingleShot(True)
        self._rx_timer.timeout.connect(lambda: self.rx_label.setText("—"))
        QTimer(self, interval=5000, timeout=self.refresh_peers).start()

    # --- updates ---
    def refresh_peers(self):
        current = self.peers.currentItem().data(Qt.UserRole) if self.peers.currentItem() else None
        self.peers.clear()
        for peer in sorted(self.client.active_peers(), key=lambda p: -p.rssi):
            bat = f", {peer.battery}%" if peer.battery is not None else ""
            item = QListWidgetItem(f"{peer.call_sign or 'TX-' + peer.device_id[-4:]}"
                                   f"   {peer.rssi} dBm / SNR {peer.snr}{bat}"
                                   f"   [{peer.device_id}]")
            item.setData(Qt.UserRole, peer.device_id)
            self.peers.addItem(item)
            if peer.device_id == current:
                self.peers.setCurrentItem(item)

    def _call_private(self):
        item = self.peers.currentItem()
        if item:
            self.client.call("private", item.data(Qt.UserRole))

    def on_call(self, call):
        if call is None:
            self.call_banner.setVisible(False)
            self.call_actions.setVisible(False)
            return
        who = call.call_sign or f"TX-{call.sender_id[-4:]}"
        kind = {0: "all call", 1: "private call", 2: "group call",
                3: "EMERGENCY"}.get(int(call.call_type), "call")
        self.call_banner.setText(f"Incoming {kind}: {who}")
        self.call_banner.setVisible(True)
        self.call_actions.setVisible(True)

    def _tick_ptt(self):
        left = self.client.ptt_seconds_left()
        self.ptt.setText(f"TRANSMITTING…  {left} s left")

    def on_ptt_limit(self, _seconds):
        self.ptt.block_until_release()
        self.rx_label.setText("talk limit — release the button")
        self._rx_timer.start(3000)

    def on_audio(self, frame):
        self.rx_label.setText(f"receiving: {self.client.peer_name(frame.sender_id)}")
        self._rx_timer.start(1200)

    def on_ptt(self, active: bool):
        if active:
            self._countdown.start(250)
        else:
            self._countdown.stop()
        self.ptt.setText("TRANSMITTING…" if active else "TALK  (space)")
        self.restyle()

    def restyle(self):
        """The button color — by theme and by whether a transmission is in progress."""
        if self.client.ptt_active:
            self.ptt.setStyleSheet(theme.ptt_style(theme.DANGER, "#ffffff"))
        else:
            self.ptt.setStyleSheet(theme.ptt_style(theme.ACCENT, theme.ON_ACCENT))
