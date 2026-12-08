"""Messages tab: conversations with peers and the common channel, text and voice."""

from __future__ import annotations

import time

from PySide6.QtCore import Qt, QTimer
from PySide6.QtGui import QColor
from PySide6.QtWidgets import (QComboBox, QHBoxLayout, QLabel, QLineEdit,
                               QListWidget, QListWidgetItem, QPushButton,
                               QVBoxLayout, QWidget)

from ..client import PTT_MAX_SECONDS, Client, Message
from . import theme
from .bridge import Bridge


class RecordButton(QPushButton):
    """A voice message is recorded while the button is held — like on the phone."""

    def __init__(self, tab: "MessagesTab"):
        super().__init__("🎤 Hold")
        self.tab = tab
        self.pressed.connect(tab.start_record)
        self.released.connect(tab.stop_record)


class MessagesTab(QWidget):
    def __init__(self, client: Client, bridge: Bridge):
        super().__init__()
        self.client = client
        layout = QVBoxLayout(self)

        self.list = QListWidget()
        self.list.setWordWrap(True)
        self.list.itemDoubleClicked.connect(self.play)
        layout.addWidget(self.list, 1)

        self.hint = QLabel("Voice message — hold the microphone button (up to "
                           f"{PTT_MAX_SECONDS} s). Double-click a voice message to play it.")
        self.hint.setProperty("dim", True); self.hint.setWordWrap(True)
        layout.addWidget(self.hint)

        row = QHBoxLayout()
        row.addWidget(QLabel("To:"))
        self.dest = QComboBox(); self.dest.setMinimumWidth(200)
        row.addWidget(self.dest)
        self.input = QLineEdit(); self.input.setPlaceholderText("Message (up to 84 characters)")
        self.input.setMaxLength(84)
        self.input.returnPressed.connect(self.send)
        row.addWidget(self.input, 1)
        btn = QPushButton("Send"); btn.setProperty("accent", True)
        btn.clicked.connect(self.send)
        row.addWidget(btn)
        self.record = RecordButton(self)
        row.addWidget(self.record)
        layout.addLayout(row)

        self._rec_timer = QTimer(self)
        self._rec_timer.timeout.connect(self._tick_record)

        bridge.message.connect(self.on_message)
        bridge.peers_changed.connect(lambda _p: self.refresh_dest())
        bridge.record_limit.connect(lambda _s: self.stop_record())
        self.refresh_dest()

    def refresh_dest(self):
        current = self.dest.currentData()
        self.dest.clear()
        self.dest.addItem("all", None)
        for peer in sorted(self.client.active_peers(), key=lambda p: -p.rssi):
            label = peer.call_sign or f"TX-{peer.device_id[-4:]}"
            self.dest.addItem(f"{label} [{peer.device_id[-4:]}]", peer.device_id[-4:])
        idx = self.dest.findData(current)
        if idx >= 0:
            self.dest.setCurrentIndex(idx)

    def send(self):
        text = self.input.text().strip()
        if not text:
            return
        self.client.send_message(text, self.dest.currentData())
        self.input.clear()

    # --- voice messages ---
    def start_record(self):
        if not self.client.link.connected:
            return
        self.client.start_voice_record()
        self._rec_timer.start(250)
        self._tick_record()

    def stop_record(self):
        if not self.client.recording:
            return
        self._rec_timer.stop()
        self.record.setText("🎤 Hold")
        data = self.client.stop_voice_record()
        if self.client.send_voice(data, self.dest.currentData()) is None:
            self.hint.setText("Too short — hold the button longer than a second.")

    def _tick_record(self):
        left = max(0, int(PTT_MAX_SECONDS - (time.time() - self.client._rec_started)))
        self.record.setText(f"● recording, {left} s left")

    def play(self, item: QListWidgetItem):
        msg = item.data(Qt.UserRole)
        if msg is not None and msg.voice:
            self.client.play_voice(msg.voice)

    # --- list ---
    def on_message(self, msg: Message):
        # A message already shown may have received a confirmation — then
        # we update the row instead of adding a second one.
        for row in range(self.list.count()):
            item = self.list.item(row)
            if item.data(Qt.UserRole) is msg:
                self._render(item, msg)
                return
        item = QListWidgetItem()
        item.setData(Qt.UserRole, msg)
        self._render(item, msg)
        self.list.addItem(item)
        self.list.scrollToBottom()

    def _render(self, item: QListWidgetItem, msg: Message):
        item.setText(self._format(msg))
        if msg.outgoing:
            item.setTextAlignment(Qt.AlignRight)
            color = (theme.DANGER if msg.failed else
                     theme.TEXT if (msg.delivered or msg.stored) else theme.TEXT_DIM)
            item.setForeground(QColor(color))
        elif msg.voice:
            item.setForeground(QColor(theme.SECONDARY))

    def _format(self, msg: Message) -> str:
        stamp = time.strftime("%H:%M", time.localtime(msg.time))
        body = f"🎤 voice, {msg.voice_seconds} s  ▶" if msg.voice else msg.text
        if msg.outgoing:
            if msg.failed:
                mark = "✗ not delivered"
            elif msg.delivered:
                mark = "✓ delivered"
            elif msg.stored:
                # Text — waits on the recipient's radio; voice message to all — sent to all
                mark = "✓ sent" if msg.voice else "✓ accepted by node"
            else:
                mark = "…"
            return f"{stamp}  →  {msg.peer_name}: {body}  {mark}"
        rssi = f"  [{msg.rssi} dBm]" if msg.rssi is not None else ""
        # With a key set, unencrypted messages are marked in words: anyone on the
        # channel could have read them
        open_mark = ("  [unencrypted]" if msg.encrypted is False and self.client.key_fingerprint
                     else "")
        return f"{stamp}  ←  {msg.peer_name}: {body}{rssi}{open_mark}"
