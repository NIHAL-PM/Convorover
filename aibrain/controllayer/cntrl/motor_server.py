"""WebSocket server for the ESP32 motor endpoint."""

from __future__ import annotations

import asyncio
import logging
from typing import Optional

try:
    import websockets
except ImportError:  # pragma: no cover - dependency must be declared
    websockets = None


class MotorWebSocketServer:
    def __init__(self, host: str = "0.0.0.0", port: int = 8000, path: str = "/ws/motor") -> None:
        self.host = host
        self.port = port
        self.path = path
        self._server = None
        self._connection = None
        self._connection_generation = 0
        self._log = logging.getLogger(__name__)

    @property
    def connected(self) -> bool:
        return self._connection is not None

    @property
    def connection_generation(self) -> int:
        return self._connection_generation

    async def start(self) -> None:
        if websockets is None:
            raise RuntimeError("websockets is required; install requirements.txt")
        self._server = await websockets.serve(
            self._handler,
            self.host,
            self.port,
            compression=None,
            ping_interval=20,
            ping_timeout=20,
        )
        self._log.info("Motor WebSocket listening on ws://%s:%d%s", self.host, self.port, self.path)

    async def stop(self) -> None:
        await self.send("0,0")
        if self._server:
            self._server.close()
            await self._server.wait_closed()
        self._connection = None

    async def send(self, payload: str) -> bool:
        if self._connection is None:
            return False
        if not isinstance(payload, str):
            return False
        fields = payload.split(",")
        if len(fields) != 2:
            return False
        try:
            left, right = (int(field) for field in fields)
        except ValueError:
            return False
        if not -200 <= left <= 200 or not -200 <= right <= 200:
            return False
        try:
            await self._connection.send(f"{left},{right}")
            return True
        except Exception:
            self._connection = None
            return False

    async def _handler(self, websocket) -> None:
        request_path = getattr(websocket, "path", None)
        request = getattr(websocket, "request", None)
        if request_path is None and request is not None:
            request_path = getattr(request, "path", None)
        if request_path != self.path:
            await websocket.close(code=1008, reason="Unexpected motor endpoint")
            return
        if self._connection is not None:
            await websocket.close(code=1008, reason="Motor endpoint already occupied")
            return
        self._connection = websocket
        self._connection_generation += 1
        self._log.info("ESP32 motor client connected")
        try:
            async for message in websocket:
                self._log.debug("Ignoring malformed or informational ESP32 message: %r", message)
        finally:
            self._connection = None
            self._log.warning("ESP32 motor client disconnected")
