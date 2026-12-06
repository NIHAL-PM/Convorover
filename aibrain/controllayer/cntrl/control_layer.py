"""Safely converts approved navigation intents into bounded PWM values."""

from __future__ import annotations

import time
from dataclasses import dataclass
from typing import Iterable, Optional

from .ai_layer import NavigationIntent, VALID_INTENTS


@dataclass(frozen=True)
class MotorCommand:
    left: int
    right: int
    timestamp: float

    def wire_format(self) -> str:
        return f"{self.left},{self.right}"


class ControlLayer:
    def __init__(
        self,
        max_pwm: int = 200,
        max_acceleration_pwm_per_second: float = 250,
        max_turn_rate_pwm_per_second: float = 300,
        command_duration_seconds: float = 0.5,
        confidence_threshold: float = 0.65,
        forward_pwm: int = 100,
        turn_pwm: int = 120,
        reverse_pwm: int = -70,
    ) -> None:
        self.max_pwm = min(abs(max_pwm), 200)
        self.max_acceleration = max_acceleration_pwm_per_second
        self.max_turn_rate = max_turn_rate_pwm_per_second
        self.command_duration = command_duration_seconds
        self.confidence_threshold = confidence_threshold
        self.forward_pwm = forward_pwm
        self.turn_pwm = turn_pwm
        self.reverse_pwm = reverse_pwm
        self.armed = False
        self.emergency_stopped = False
        self._last_left = 0
        self._last_right = 0
        self._last_command_timestamp = time.monotonic()

    def arm(self) -> bool:
        if self.emergency_stopped:
            return False
        self.armed = True
        return True

    def disarm(self) -> None:
        self.armed = False
        self._last_left = 0
        self._last_right = 0

    def emergency_stop(self) -> None:
        self.emergency_stopped = True
        self.armed = False
        self._last_left = 0
        self._last_right = 0

    def clear_emergency_stop(self) -> None:
        # Clearing E-stop never arms the rover.
        self.emergency_stopped = False
        self.armed = False

    def clamp(self, value: int) -> int:
        return max(-self.max_pwm, min(self.max_pwm, int(value)))

    def decide(self, intent: Optional[NavigationIntent], now: Optional[float] = None) -> MotorCommand:
        now = now or time.monotonic()
        left = right = 0

        if not self.armed or self.emergency_stopped:
            return MotorCommand(0, 0, now)
        if intent is None or intent.intent not in VALID_INTENTS:
            return MotorCommand(0, 0, now)
        if intent.confidence < self.confidence_threshold:
            return MotorCommand(0, 0, now)
        if now - intent.timestamp > self.command_duration:
            return MotorCommand(0, 0, now)

        if intent.intent == "MOVE_FORWARD":
            left = right = self.forward_pwm
        elif intent.intent == "TURN_LEFT":
            left = -self.turn_pwm
            right = self.turn_pwm
        elif intent.intent == "TURN_RIGHT":
            left = self.turn_pwm
            right = -self.turn_pwm
        elif intent.intent == "REVERSE":
            left = right = self.reverse_pwm

        left = self.clamp(left)
        right = self.clamp(right)
        elapsed = max(now - self._last_command_timestamp, 0.0)
        if elapsed > 0:
            left_limit = self.max_acceleration * elapsed
            right_limit = self.max_acceleration * elapsed
            left = self._approach(self._last_left, left, left_limit)
            right = self._approach(self._last_right, right, right_limit)

        self._last_left = left
        self._last_right = right
        self._last_command_timestamp = now
        return MotorCommand(left, right, now)

    @staticmethod
    def _approach(current: int, target: int, limit: float) -> int:
        delta = target - current
        if abs(delta) <= limit:
            return target
        return current + (int(limit) if delta > 0 else -int(limit))
