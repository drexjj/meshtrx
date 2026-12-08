"""Settings tab: channel, power, call sign, encryption, audio, appearance."""

from __future__ import annotations

import threading

from PySide6.QtCore import Signal
from PySide6.QtWidgets import (QCheckBox, QComboBox, QFormLayout, QGroupBox,
                               QHBoxLayout, QLabel, QLineEdit, QMessageBox,
                               QPushButton, QScrollArea, QSpinBox, QVBoxLayout,
                               QWidget)

from .. import __version__, update_check
from ..audio import list_devices
from ..client import Client
from . import theme
from .bridge import Bridge

MIN_PASSPHRASE = 8


class SettingsTab(QScrollArea):
    update_result = Signal(object)

    def __init__(self, client: Client, bridge: Bridge, on_theme=None, current_theme="main"):
        super().__init__()
        self.client = client
        self.on_theme = on_theme
        # The latest values that came from the radio. The field is rewritten only
        # when the value in the radio changed: otherwise the poll every 20 seconds
        # would knock out the number the person is typing right now.
        self._radio: dict = {}
        self.setWidgetResizable(True)
        body = QWidget(); self.setWidget(body)
        layout = QVBoxLayout(body)

        # --- radio ---
        radio = self.radio_box = QGroupBox("Radio")
        form = QFormLayout(radio)
        self.channel = QComboBox()
        apply_ch = QPushButton("Apply channel")
        apply_ch.clicked.connect(lambda: client.set_channel(self.channel.currentData()))
        ch_row = QHBoxLayout(); ch_row.addWidget(self.channel); ch_row.addWidget(apply_ch)
        form.addRow("Channel", ch_row)

        scan_row = QHBoxLayout()
        self.btn_scan = QPushButton("Find a free channel")
        self.btn_scan.clicked.connect(self.scan_channels)
        self.btn_all = QPushButton("Change channel for all")
        self.btn_all.clicked.connect(self.channel_for_all)
        scan_row.addWidget(self.btn_scan); scan_row.addWidget(self.btn_all); scan_row.addStretch()
        form.addRow("", scan_row)
        self.scan_info = QLabel(""); self.scan_info.setProperty("dim", True)
        self.scan_info.setWordWrap(True)
        form.addRow("", self.scan_info)

        self.power = QSpinBox(); self.power.setRange(-9, 22); self.power.setSuffix(" dBm")
        apply_pw = QPushButton("Apply power")
        apply_pw.clicked.connect(lambda: client.apply_settings(tx_power=self.power.value()))
        pw_row = QHBoxLayout(); pw_row.addWidget(self.power); pw_row.addWidget(apply_pw)
        form.addRow("Power", pw_row)

        self.call_sign = QLineEdit(); self.call_sign.setMaxLength(8)
        apply_cs = QPushButton("Save call sign")
        apply_cs.clicked.connect(lambda: client.set_call_sign(self.call_sign.text().strip()))
        cs_row = QHBoxLayout(); cs_row.addWidget(self.call_sign); cs_row.addWidget(apply_cs)
        form.addRow("Call sign", cs_row)

        self.beacon = QSpinBox(); self.beacon.setRange(30, 3600); self.beacon.setSuffix(" s")
        apply_bc = QPushButton("Apply")
        apply_bc.clicked.connect(
            lambda: client.apply_settings(beacon_interval=self.beacon.value()))
        bc_row = QHBoxLayout(); bc_row.addWidget(self.beacon); bc_row.addWidget(apply_bc)
        form.addRow("Beacon interval", bc_row)

        self.repeater = QCheckBox("Act as repeater")
        self.repeater.toggled.connect(client.set_repeater)
        form.addRow("", self.repeater)
        layout.addWidget(radio)

        # --- encryption ---
        crypto = self.crypto_box = QGroupBox("Air encryption")
        cf = QFormLayout(crypto)
        self.key_state = QLabel("unencrypted: no key set")
        self.key_state.setWordWrap(True)
        cf.addRow("Key", self.key_state)
        self.phrase = QLineEdit(); self.phrase.setEchoMode(QLineEdit.Password)
        self.phrase.setPlaceholderText(f"Group passphrase, at least {MIN_PASSPHRASE} characters")
        key_row = QHBoxLayout()
        btn_key = QPushButton("Apply key"); btn_key.setProperty("accent", True)
        btn_key.clicked.connect(self.apply_key)
        btn_clear = QPushButton("Remove"); btn_clear.clicked.connect(self.clear_key)
        key_row.addWidget(self.phrase, 1); key_row.addWidget(btn_key); key_row.addWidget(btn_clear)
        cf.addRow("", key_row)
        self.hear_open = QCheckBox("Also hear unencrypted traffic")
        self.hear_open.clicked.connect(lambda on: client.set_hear_plaintext(on))
        cf.addRow("", self.hear_open)
        hint = QLabel("The radio derives the key itself; the phrase is not stored here. Enter the same "
                      "phrase on every radio in the group — the four-character fingerprint must "
                      "match.")
        hint.setProperty("dim", True); hint.setWordWrap(True)
        cf.addRow("", hint)
        self.alien = QLabel(""); self.alien.setWordWrap(True)
        self.alien.setStyleSheet(f"color: {theme.WARN}")
        cf.addRow("", self.alien)
        layout.addWidget(crypto)

        # --- audio ---
        audio = QGroupBox("Audio")
        audio_form = QFormLayout(audio)
        ins, outs = list_devices()
        self.mic = QComboBox(); self.mic.addItem("default", None)
        for idx, name in ins:
            self.mic.addItem(name, idx)
        self.spk = QComboBox(); self.spk.addItem("default", None)
        for idx, name in outs:
            self.spk.addItem(name, idx)
        self.mic.currentIndexChanged.connect(self._apply_audio)
        self.spk.currentIndexChanged.connect(self._apply_audio)
        audio_form.addRow("Microphone", self.mic)
        audio_form.addRow("Speaker", self.spk)
        ahint = QLabel("Voice uses 20 ms frames at 8 kHz — same as the device. "
                       "A speaker change applies immediately, a microphone change from the next transmission.")
        ahint.setWordWrap(True); ahint.setProperty("dim", True)
        audio_form.addRow("", ahint)
        layout.addWidget(audio)

        # --- appearance ---
        look = QGroupBox("Appearance")
        lf = QFormLayout(look)
        self.theme = QComboBox()
        for key, name in theme.THEME_NAMES.items():
            self.theme.addItem(name, key)
        self.theme.setCurrentIndex(max(0, self.theme.findData(current_theme)))
        self.theme.currentIndexChanged.connect(
            lambda _i: self.on_theme and self.on_theme(self.theme.currentData()))
        lf.addRow("Theme", self.theme)
        layout.addWidget(look)

        # --- about ---
        about = QGroupBox("About")
        af = QVBoxLayout(about)
        self.versions = QLabel(f"Client {__version__} · radio firmware —")
        af.addWidget(self.versions)
        upd_row = QHBoxLayout()
        self.btn_update = QPushButton("Check for updates")
        self.btn_update.clicked.connect(self.check_updates)
        upd_row.addWidget(self.btn_update); upd_row.addStretch()
        af.addLayout(upd_row)
        self.update_info = QLabel(""); self.update_info.setWordWrap(True)
        self.update_info.setOpenExternalLinks(True)
        af.addWidget(self.update_info)
        self.device_info = QLabel("device not connected")
        self.device_info.setProperty("dim", True)
        af.addWidget(self.device_info)
        layout.addWidget(about)
        layout.addStretch()

        bridge.settings_changed.connect(self.on_settings)
        bridge.band_changed.connect(self.on_band)
        self.on_band(client.band)
        bridge.status_changed.connect(self.on_status)
        bridge.key_changed.connect(lambda _k: self.on_key())
        bridge.channel_scan.connect(self.on_scan)
        bridge.firmware.connect(self.on_firmware)
        self.update_result.connect(self.on_update)

    def set_connected(self, connected: bool):
        """Without a radio we disable only what talks to it; audio,
        appearance and the update check always work."""
        self.radio_box.setEnabled(connected)
        self.crypto_box.setEnabled(connected)

    # --- audio ---
    def _apply_audio(self):
        """The speaker can be switched on the fly, the microphone only between
        transmissions: the capture stream is recreated on the next press."""
        self.client.playback.stop()
        self.client.playback._device = self.spk.currentData()
        self.client.playback.start()
        if self.client.capture:
            self.client.capture.close()
            self.client.capture = None
        self.client.mic_device = self.mic.currentData()

    # --- channels ---
    def scan_channels(self):
        self.scan_info.setText("The radio is listening on all channels, this takes a few seconds…")
        self.client.scan_channels()

    def on_scan(self, scan):
        band = self.client.band
        levels = sorted(enumerate(scan.levels), key=lambda x: x[1])
        quiet = ", ".join(f"{ch} ({lvl} dBm)" for ch, lvl in levels[:3])
        loud = ", ".join(f"{ch} ({lvl} dBm)" for ch, lvl in levels[-2:])
        self.scan_info.setText(
            f"Quietest: {quiet}. Noisiest: {loud}. "
            f"Channel {scan.best} — {band.mhz(scan.best):.{band.decimals}f} MHz is selected in the list; "
            "to move the whole group to it — \"Change channel for all\".")
        idx = self.channel.findData(scan.best)
        if idx >= 0:
            self.channel.setCurrentIndex(idx)

    def channel_for_all(self):
        ch = self.channel.currentData()
        if ch is None:
            return
        if QMessageBox.question(
                self, "Change channel for all",
                f"The radio will broadcast the command, and everyone who hears it will switch to "
                f"channel {ch}. Those who don't hear it will stay on the old one. Switch?") \
                == QMessageBox.Yes:
            self.client.set_channel_for_all(ch)

    # --- key ---
    def apply_key(self):
        phrase = self.phrase.text()
        if len(phrase) < MIN_PASSPHRASE:
            self.key_state.setText(f"Phrase too short — at least {MIN_PASSPHRASE} characters needed")
            return
        self.client.set_passphrase(phrase)
        self.phrase.clear()

    def clear_key(self):
        if QMessageBox.question(self, "Remove key",
                                "Traffic will be unencrypted: call sign, coordinates and speech "
                                "can be heard by anyone on the channel. Remove the key?") == QMessageBox.Yes:
            self.client.clear_key()

    def on_key(self):
        fp = self.client.key_fingerprint
        if fp:
            self.key_state.setText(f"Key set, fingerprint <b>{fp}</b> — compare it with your group")
        else:
            self.key_state.setText("Unencrypted: no key set, everyone on the channel can hear")
        if self.client.hear_plaintext is not None:
            self.hear_open.setChecked(self.client.hear_plaintext)
        self.hear_open.setEnabled(bool(fp))
        n = self.client.alien_packets
        self.alien.setText(f"Someone nearby uses a different key: {n} packets. Check that everyone has "
                           "the same passphrase." if n else "")

    # --- updates ---
    def check_updates(self):
        self.btn_update.setEnabled(False)
        self.update_info.setText("checking…")
        threading.Thread(target=lambda: self.update_result.emit(update_check.check()),
                         daemon=True).start()

    def on_update(self, res: dict):
        self.btn_update.setEnabled(True)
        if res.get("error"):
            self.update_info.setText("The site did not respond — no internet? The client works without it.")
        elif res.get("newer"):
            self.update_info.setText(
                f"Version {res['latest']} is out: <a href=\"{res['url']}\">download</a>")
        else:
            self.update_info.setText(f"You have the latest version ({res['current']}).")
        fw = res.get("firmware")
        if fw and self.client.firmware and fw != self.client.firmware:
            self.update_info.setText(self.update_info.text() +
                                     f" New radio firmware {fw} is available: drexjj.github.io/meshtrx")

    def on_firmware(self, version: str):
        self.versions.setText(f"Client {__version__} · radio firmware {version}")

    # --- values from the radio ---
    def on_settings(self, settings: dict):
        def fresh(key):
            changed = key in settings and settings[key] != self._radio.get(key)
            if changed:
                self._radio[key] = settings[key]
            return changed
        if fresh("tx_power"):
            self.power.setValue(int(settings["tx_power"]))
        if fresh("beacon_interval"):
            self.beacon.setValue(int(settings["beacon_interval"]))
        if fresh("callsign") and settings["callsign"]:
            self.call_sign.setText(settings["callsign"])

    def on_band(self, band):
        """The channel list and power limit follow the radio's grid (US915, 868 or 433)."""
        self.channel.clear()
        digits = band.decimals
        for ch in range(band.count):
            self.channel.addItem(f"{ch} — {band.mhz(ch):.{digits}f} MHz", ch)
        idx = self.channel.findData(self.client.channel)
        if idx >= 0:
            self.channel.setCurrentIndex(idx)
        self.power.setRange(band.min_dbm, band.max_dbm)
        self._radio.pop("tx_power", None)     # after the limit changes, set it again

    def on_status(self, status):
        if status is None:
            return
        idx = self.channel.findData(status.channel)
        if idx >= 0 and not self.channel.hasFocus() and not self.scan_info.text():
            self.channel.setCurrentIndex(idx)
        bat = f", battery {status.battery:.1f} V" if status.battery else ""
        self.device_info.setText(
            f"channel {status.channel}, signal {status.rssi} dBm, SNR {status.snr}{bat}")
