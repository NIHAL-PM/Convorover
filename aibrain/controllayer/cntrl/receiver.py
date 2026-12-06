"""UDP H.264 receiver interface for the AI/control application.

This module preserves the protocol in udp_sensor_receiver.py and exposes frames
and telemetry to consumers through one bounded, thread-safe snapshot interface.
"""

from __future__ import annotations

import json
import socket
import struct
import threading
import time
from collections import deque
from dataclasses import dataclass
from typing import Callable, Deque, Optional

try:
    import av
except ImportError:  # pragma: no cover - environment-specific dependency
    av = None

PACKET_VIDEO_H264 = 0x01
PACKET_JSON_TELEMETRY = 0x02
HEADER_FORMAT = "!BHBB3x"
HEADER_SIZE = struct.calcsize(HEADER_FORMAT)
MAX_CONSECUTIVE_DECODE_ERRORS = 15


@dataclass(frozen=True)
class SensorSnapshot:
    frame: object
    frame_timestamp: float
    telemetry: dict
    telemetry_timestamp: float


class BoundedFrameQueue:
    def __init__(self, maxsize: int = 3) -> None:
        self._queue: Deque[object] = deque(maxlen=maxsize)
        self._lock = threading.Lock()

    def put(self, frame: object, timestamp: Optional[float] = None) -> None:
        with self._lock:
            self._queue.append((timestamp or time.monotonic(), frame))

    def latest(self) -> tuple[Optional[float], object]:
        with self._lock:
            if not self._queue:
                return None, None
            return self._queue[-1]


class RoverUDPReceiver:
    def __init__(
        self,
        host: str = "0.0.0.0",
        port: int = 5005,
        frame_queue: Optional[BoundedFrameQueue] = None,
        on_snapshot: Optional[Callable[[SensorSnapshot], None]] = None,
    ) -> None:
        self.host = host
        self.port = port
        self.frame_queue = frame_queue or BoundedFrameQueue()
        self.on_snapshot = on_snapshot
        self._telemetry: dict = {}
        self._telemetry_timestamp: Optional[float] = None
        self._socket: Optional[socket.socket] = None
        self._thread: Optional[threading.Thread] = None
        self._running = False
        self._lock = threading.Lock()

    def start(self) -> None:
        if av is None:
            raise RuntimeError("PyAV is required; install requirements.txt")
        self._socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self._socket.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 2_097_152)
        self._socket.bind((self.host, self.port))
        self._socket.settimeout(0.2)
        self._running = True
        self._thread = threading.Thread(target=self._run, name="RoverUDPReceiver", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._running = False
        if self._thread:
            self._thread.join(timeout=1)
        if self._socket:
            self._socket.close()

    def snapshot(self) -> SensorSnapshot:
        frame_timestamp, frame = self.frame_queue.latest()
        with self._lock:
            telemetry = dict(self._telemetry)
            telemetry_timestamp = self._telemetry_timestamp
        return SensorSnapshot(
            frame=frame,
            frame_timestamp=frame_timestamp or 0.0,
            telemetry=telemetry,
            telemetry_timestamp=telemetry_timestamp or 0.0,
        )

    @staticmethod
    def is_newer_frame_id(candidate: int, current: int) -> bool:
        diff = (candidate - current) & 0xFFFF
        return 0 < diff < 0x8000

    def _run(self) -> None:
        codec = av.CodecContext.create("h264", "r")
        codec.flags = "LOW_DELAY"
        codec.flags2 = "FAST"
        active_frame_id: Optional[int] = None
        active_total_chunks = 0
        chunk_buffer: dict[int, bytes] = {}
        consecutive_decode_errors = 0

        while self._running and self._socket:
            try:
                packet_bytes, _ = self._socket.recvfrom(4096)
            except socket.timeout:
                continue

            if len(packet_bytes) < HEADER_SIZE:
                continue
            pkt_type, frame_id, chunk_idx, total_chunks = struct.unpack(
                HEADER_FORMAT, packet_bytes[:HEADER_SIZE]
            )
            payload = packet_bytes[HEADER_SIZE:]

            if pkt_type == PACKET_JSON_TELEMETRY:
                try:
                    parsed = json.loads(payload.decode("utf-8"))
                    if isinstance(parsed, dict):
                        with self._lock:
                            self._telemetry = parsed
                            self._telemetry_timestamp = time.monotonic()
                except (UnicodeDecodeError, json.JSONDecodeError):
                    pass
                continue

            if pkt_type != PACKET_VIDEO_H264 or total_chunks == 0 or chunk_idx >= total_chunks:
                continue

            if active_frame_id is None:
                active_frame_id = frame_id
                active_total_chunks = total_chunks
                chunk_buffer.clear()
            elif frame_id != active_frame_id:
                if self.is_newer_frame_id(frame_id, active_frame_id):
                    active_frame_id = frame_id
                    active_total_chunks = total_chunks
                    chunk_buffer.clear()
                else:
                    continue

            chunk_buffer[chunk_idx] = payload
            if len(chunk_buffer) != active_total_chunks:
                continue

            frame_data = b"".join(chunk_buffer[i] for i in range(active_total_chunks))
            chunk_buffer.clear()
            active_frame_id = None
            try:
                frames = codec.decode(av.Packet(frame_data))
                consecutive_decode_errors = 0
            except av.AVError:
                frames = []
                consecutive_decode_errors += 1
                if consecutive_decode_errors >= MAX_CONSECUTIVE_DECODE_ERRORS:
                    codec = av.CodecContext.create("h264", "r")
                    codec.flags = "LOW_DELAY"
                    codec.flags2 = "FAST"
                    consecutive_decode_errors = 0

            for av_frame in frames:
                now = time.monotonic()
                frame = av_frame.to_ndarray(format="bgr24")
                self.frame_queue.put(frame, now)
                snapshot = self.snapshot()
                if self.on_snapshot:
                    self.on_snapshot(snapshot)
