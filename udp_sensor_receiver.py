#!/usr/bin/env python3
"""
Low-latency UDP H.264 video + 50 Hz IMU/GPS telemetry receiver for RoverSensorService.

Requirements (Ubuntu 22.04):
    pip install av opencv-python numpy
"""

import argparse
import json
import socket
import struct
import sys
import time
from typing import Dict, Optional

import av
import cv2
import numpy as np

PACKET_VIDEO_H264 = 0x01
PACKET_JSON_TELEMETRY = 0x02
HEADER_FORMAT = "!BHBB3x"
HEADER_SIZE = struct.calcsize(HEADER_FORMAT)  # 8 bytes
MAX_CONSECUTIVE_DECODE_ERRORS = 15


def is_newer_frame_id(candidate: int, current: int) -> bool:
    """Wrap-around safe comparison for 16-bit unsigned frame IDs."""
    diff = (candidate - current) & 0xFFFF
    return 0 < diff < 0x8000


def rotate_frame_bgr(frame_bgr: np.ndarray, rot_deg: int) -> np.ndarray:
    """Rotate decoded H.264 frame clockwise by telemetry rot (0, 90, 180, 270)."""
    if rot_deg == 90:
        return cv2.rotate(frame_bgr, cv2.ROTATE_90_CLOCKWISE)
    if rot_deg == 180:
        return cv2.rotate(frame_bgr, cv2.ROTATE_180)
    if rot_deg == 270:
        return cv2.rotate(frame_bgr, cv2.ROTATE_90_COUNTERCLOCKWISE)
    return frame_bgr


def compute_steering_offset(raw_path_offset: float, telemetry: dict) -> float:
    """Invert steering path_offset when FRONT camera is used without --unmirror-front."""
    if telemetry.get("lens") == "FRONT":
        return -raw_path_offset
    return raw_path_offset


def create_low_delay_h264_codec() -> av.CodecContext:
    codec = av.CodecContext.create("h264", "r")
    codec.flags = "LOW_DELAY"
    codec.flags2 = "FAST"
    return codec


def draw_hud_overlay(
    frame_bgr: np.ndarray,
    telemetry: dict,
    fps: float,
    kbps: float,
    dropped_frames: int,
) -> np.ndarray:
    """Render compact telemetry HUD overlay onto the upright BGR video frame."""
    out = frame_bgr.copy()
    h, w = out.shape[:2]

    overlay = out.copy()
    cv2.rectangle(overlay, (8, 8), (min(w - 8, 340), 118), (11, 14, 20), -1)
    cv2.addWeighted(overlay, 0.72, out, 0.28, 0, out)

    yaw = float(telemetry.get("yaw", 0.0))
    pitch = float(telemetry.get("pitch", 0.0))
    roll = float(telemetry.get("roll", 0.0))
    lat = float(telemetry.get("lat", 0.0))
    lon = float(telemetry.get("lon", 0.0))
    acc = float(telemetry.get("acc", 0.0))
    bat = int(telemetry.get("bat", 0))
    therm = int(telemetry.get("therm", 0))
    mount = str(telemetry.get("mount", "PORTRAIT_UPRIGHT"))
    lens = str(telemetry.get("lens", "BACK"))
    rot = int(telemetry.get("rot", 0))

    pitch_color = (163, 229, 0) if abs(pitch) <= 1.5 else (248, 189, 56)  # BGR
    font = cv2.FONT_HERSHEY_SIMPLEX

    cv2.putText(
        out,
        f"FPS {fps:4.1f} | {kbps:6.0f} kbps | DROP {dropped_frames}",
        (16, 28),
        font,
        0.48,
        (163, 229, 0),
        1,
        cv2.LINE_AA,
    )
    cv2.putText(
        out,
        f"YAW {yaw:5.1f}  PITCH {pitch:+5.1f}  ROLL {roll:+5.1f}",
        (16, 50),
        font,
        0.48,
        pitch_color,
        1,
        cv2.LINE_AA,
    )
    cv2.putText(
        out,
        f"GPS {lat:.5f}, {lon:.5f} (+-{acc:.1f}m)",
        (16, 72),
        font,
        0.45,
        (241, 245, 249),
        1,
        cv2.LINE_AA,
    )
    lens_tag = f"{lens}(MIRROR)" if lens == "FRONT" else lens
    cv2.putText(
        out,
        f"{mount} | {lens_tag} ROT {rot} | BAT {bat}% T{therm}",
        (16, 94),
        font,
        0.42,
        (0, 171, 255) if lens == "FRONT" else (148, 163, 184),
        1,
        cv2.LINE_AA,
    )

    cx, cy = w // 2, h // 2
    cv2.line(out, (cx - 14, cy), (cx + 14, cy), (163, 229, 0), 1, cv2.LINE_AA)
    cv2.line(out, (cx, cy - 14), (cx, cy + 14), (163, 229, 0), 1, cv2.LINE_AA)
    return out


def main() -> None:
    parser = argparse.ArgumentParser(
        description="Near-zero-latency UDP H.264 + IMU/GPS telemetry receiver."
    )
    parser.add_argument("--host", default="0.0.0.0", help="Bind IP (default: 0.0.0.0)")
    parser.add_argument("--port", type=int, default=5005, help="UDP port (default: 5005)")
    parser.add_argument(
        "--show",
        action="store_true",
        help="Display live OpenCV video window",
    )
    parser.add_argument(
        "--no-hud",
        action="store_true",
        help="Disable telemetry HUD overlay when --show is enabled",
    )
    parser.add_argument(
        "--unmirror-front",
        action="store_true",
        help="Horizontally flip frames in OpenCV when lens == FRONT",
    )
    args = parser.parse_args()

    if not (1 <= args.port <= 65535):
        print(f"Error: UDP port must be between 1 and 65535 (got {args.port})", file=sys.stderr)
        sys.exit(2)

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 2_097_152)
        sock.bind((args.host, args.port))
    except OSError as exc:
        print(f"Error binding UDP socket {args.host}:{args.port}: {exc}", file=sys.stderr)
        sock.close()
        sys.exit(1)
    sock.settimeout(0.2)

    codec = create_low_delay_h264_codec()

    active_frame_id: Optional[int] = None
    active_total_chunks: int = 0
    chunk_buffer: Dict[int, bytes] = {}

    latest_telemetry: dict = {
        "lat": 0.0,
        "lon": 0.0,
        "acc": 0.0,
        "speed": 0.0,
        "yaw": 0.0,
        "pitch": 0.0,
        "roll": 0.0,
        "bat": 0,
        "therm": 0,
        "mount": "PORTRAIT_UPRIGHT",
        "lens": "BACK",
        "rot": 90,
    }

    bytes_rx = 0
    decoded_frames = 0
    dropped_frames = 0
    malformed_packets = 0
    consecutive_decode_errors = 0
    last_fps = 0.0
    last_kbps = 0.0
    last_report_ts = time.monotonic()

    print(f"[UDP Receiver] Listening on {args.host}:{args.port} (SO_RCVBUF=2MB)...")

    try:
        while True:
            packet_bytes = None
            try:
                packet_bytes, _addr = sock.recvfrom(4096)
            except socket.timeout:
                if args.show and cv2.waitKey(1) & 0xFF == ord("q"):
                    break

            if packet_bytes is not None and len(packet_bytes) >= HEADER_SIZE:
                bytes_rx += len(packet_bytes)
                pkt_type, frame_id, chunk_idx, total_chunks = struct.unpack(
                    HEADER_FORMAT, packet_bytes[:HEADER_SIZE]
                )
                payload = packet_bytes[HEADER_SIZE:]

                if pkt_type == PACKET_JSON_TELEMETRY:
                    try:
                        parsed = json.loads(payload.decode("utf-8"))
                        if isinstance(parsed, dict):
                            latest_telemetry = parsed
                        else:
                            malformed_packets += 1
                    except (UnicodeDecodeError, json.JSONDecodeError):
                        malformed_packets += 1

                elif pkt_type == PACKET_VIDEO_H264:
                    if total_chunks > 0 and chunk_idx < total_chunks:
                        if active_frame_id is None:
                            active_frame_id = frame_id
                            active_total_chunks = total_chunks
                            chunk_buffer.clear()
                        elif frame_id != active_frame_id:
                            if is_newer_frame_id(frame_id, active_frame_id):
                                if len(chunk_buffer) < active_total_chunks:
                                    dropped_frames += 1
                                active_frame_id = frame_id
                                active_total_chunks = total_chunks
                                chunk_buffer.clear()
                            else:
                                chunk_idx = -1  # Stale older chunk

                        if chunk_idx >= 0:
                            chunk_buffer[chunk_idx] = payload

                            if len(chunk_buffer) == active_total_chunks:
                                frame_data = b"".join(
                                    chunk_buffer[i] for i in range(active_total_chunks)
                                )
                                chunk_buffer.clear()
                                active_frame_id = None

                                try:
                                    av_pkt = av.Packet(frame_data)
                                    frames = codec.decode(av_pkt)
                                    consecutive_decode_errors = 0
                                except av.AVError:
                                    frames = []
                                    consecutive_decode_errors += 1
                                    if consecutive_decode_errors >= MAX_CONSECUTIVE_DECODE_ERRORS:
                                        codec = create_low_delay_h264_codec()
                                        consecutive_decode_errors = 0

                                for av_frame in frames:
                                    decoded_frames += 1
                                    bgr = av_frame.to_ndarray(format="bgr24")
                                    rot_deg = int(latest_telemetry.get("rot", 0))
                                    bgr = rotate_frame_bgr(bgr, rot_deg)

                                    if (
                                        args.unmirror_front
                                        and latest_telemetry.get("lens") == "FRONT"
                                    ):
                                        bgr = cv2.flip(bgr, 1)

                                    if args.show:
                                        display_frame = (
                                            bgr
                                            if args.no_hud
                                            else draw_hud_overlay(
                                                bgr,
                                                latest_telemetry,
                                                last_fps,
                                                last_kbps,
                                                dropped_frames,
                                            )
                                        )
                                        cv2.imshow(
                                            "Rover Sensor Live (PyAV LOW_DELAY)",
                                            display_frame,
                                        )
                                        if cv2.waitKey(1) & 0xFF == ord("q"):
                                            return

            now = time.monotonic()
            elapsed = now - last_report_ts
            if elapsed >= 0.5:
                last_fps = decoded_frames / elapsed
                last_kbps = (bytes_rx * 8.0) / (elapsed * 1000.0)
                decoded_frames = 0
                bytes_rx = 0
                last_report_ts = now

                lens = latest_telemetry.get("lens", "BACK")
                offset_sign = -1 if lens == "FRONT" and not args.unmirror_front else 1
                print(
                    f"\rFPS: {last_fps:5.1f} | {last_kbps:6.0f} kbps | Drop: {dropped_frames:3d} | "
                    f"Bad: {malformed_packets:2d} | "
                    f"Yaw: {latest_telemetry.get('yaw', 0.0):5.1f} | "
                    f"Pitch: {latest_telemetry.get('pitch', 0.0):+5.1f} | "
                    f"GPS: {latest_telemetry.get('lat', 0.0):.5f},{latest_telemetry.get('lon', 0.0):.5f} "
                    f"(+-{latest_telemetry.get('acc', 0.0):.1f}m) | "
                    f"{latest_telemetry.get('mount', '?')}/{lens}(sign={offset_sign:+d}) rot={latest_telemetry.get('rot', 0)}",
                    end="",
                    flush=True,
                )
    except KeyboardInterrupt:
        print("\n[UDP Receiver] Stopped.")
    finally:
        sock.close()
        if args.show:
            cv2.destroyAllWindows()


if __name__ == "__main__":
    main()
