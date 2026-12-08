"""Voice capture and playback: microphone → Codec2 → device and back.

Voice goes in 80 ms packets (four 20 ms Codec2 frames) — the same as in
the firmware and the Android client. There's a small buffer between receiving and sound:
packets arrive from the air unevenly, and without it speech breaks up on every
late packet.
"""

from __future__ import annotations

import queue
import threading
from collections.abc import Callable

import numpy as np


def _use_bundled_portaudio():
    """In the program built for Linux, PortAudio is bundled inside it, but
    sounddevice looks for the library only in the system. We point it to the path."""
    import ctypes.util
    import glob
    import os
    import sys
    base = getattr(sys, "_MEIPASS", "")
    found = sorted(glob.glob(os.path.join(base, "libportaudio.so*"))) if base else []
    if not found:
        return
    original = ctypes.util.find_library
    ctypes.util.find_library = lambda name: (found[0] if name == "portaudio"
                                             else original(name))


_use_bundled_portaudio()
import sounddevice as sd  # noqa: E402

from .codec2 import Codec2, PACKET_BYTES, PACKET_SAMPLES, SAMPLE_RATE

JITTER_PACKETS = 3          # ~240 ms of margin before playback starts
MAX_QUEUED_PACKETS = 50     # beyond this the stream is clearly broken, old data is already stale


class Playback:
    """Queue of received packets → sound in the speaker."""

    def __init__(self, device: int | str | None = None):
        self._codec = Codec2()
        self._pcm = queue.Queue(maxsize=MAX_QUEUED_PACKETS)
        self._tail = np.zeros(0, dtype=np.int16)
        self._priming = True
        self._stream: sd.OutputStream | None = None
        self._device = device
        self._lock = threading.Lock()

    def start(self):
        if self._stream:
            return
        self._stream = sd.OutputStream(
            samplerate=SAMPLE_RATE, channels=1, dtype="int16",
            blocksize=0, device=self._device, callback=self._callback)
        self._stream.start()

    def stop(self):
        stream, self._stream = self._stream, None
        if stream:
            stream.stop(); stream.close()
        with self._lock:
            self._tail = np.zeros(0, dtype=np.int16)
        while not self._pcm.empty():
            self._pcm.get_nowait()
        self._priming = True

    def push(self, encoded: bytes, is_last: bool = False):
        """A Codec2 packet received from the air. We decode right away: it's cheaper than
        keeping a queue of encoded frames and guessing whether we'll make the deadline."""
        if len(encoded) < PACKET_BYTES:
            return
        pcm = np.frombuffer(self._codec.decode_packet(encoded), dtype=np.int16)
        try:
            self._pcm.put_nowait(pcm)
        except queue.Full:
            try:                      # free up space by losing the oldest
                self._pcm.get_nowait()
                self._pcm.put_nowait(pcm)
            except queue.Empty:
                pass
        if is_last:
            self._priming = True      # the next transmission builds up the buffer again

    def _callback(self, outdata, frames, _time, _status):
        with self._lock:
            buf = self._tail
            if self._priming and self._pcm.qsize() < JITTER_PACKETS:
                outdata[:] = 0
                return
            self._priming = False
            while len(buf) < frames:
                try:
                    buf = np.concatenate([buf, self._pcm.get_nowait()])
                except queue.Empty:
                    break
            if len(buf) < frames:     # the stream ended — pad with silence
                take = np.concatenate([buf, np.zeros(frames - len(buf), dtype=np.int16)])
                self._tail = np.zeros(0, dtype=np.int16)
                self._priming = True
            else:
                take, self._tail = buf[:frames], buf[frames:]
        outdata[:, 0] = take

    def close(self):
        self.stop()
        self._codec.close()


class Capture:
    """Microphone → Codec2 → callback with a ready packet to send."""

    def __init__(self, on_packet: Callable[[bytes], None],
                 on_level: Callable[[float], None] | None = None,
                 device: int | str | None = None):
        self._on_packet = on_packet
        self._on_level = on_level or (lambda level: None)
        self._codec = Codec2()
        self._buf = np.zeros(0, dtype=np.int16)
        self._stream: sd.InputStream | None = None
        self._device = device

    def start(self):
        if self._stream:
            return
        self._buf = np.zeros(0, dtype=np.int16)
        self._stream = sd.InputStream(
            samplerate=SAMPLE_RATE, channels=1, dtype="int16",
            blocksize=PACKET_SAMPLES, device=self._device, callback=self._callback)
        self._stream.start()

    def stop(self):
        stream, self._stream = self._stream, None
        if stream:
            stream.stop(); stream.close()

    def _callback(self, indata, _frames, _time, _status):
        samples = indata[:, 0].copy()
        self._on_level(float(np.sqrt(np.mean(samples.astype(np.float32) ** 2)) / 32768.0))
        self._buf = np.concatenate([self._buf, samples])
        while len(self._buf) >= PACKET_SAMPLES:
            chunk, self._buf = self._buf[:PACKET_SAMPLES], self._buf[PACKET_SAMPLES:]
            self._on_packet(self._codec.encode_packet(chunk.tobytes()))

    def close(self):
        self.stop()
        self._codec.close()


def list_devices() -> tuple[list[tuple[int, str]], list[tuple[int, str]]]:
    """(inputs, outputs) — IDs and names for selection in settings."""
    inputs, outputs = [], []
    for idx, dev in enumerate(sd.query_devices()):
        if dev["max_input_channels"] > 0:
            inputs.append((idx, dev["name"]))
        if dev["max_output_channels"] > 0:
            outputs.append((idx, dev["name"]))
    return inputs, outputs
