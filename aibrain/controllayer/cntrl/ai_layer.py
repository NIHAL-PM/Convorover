"""Deterministic navigation intent generation."""

from __future__ import annotations

import math
import time
from dataclasses import dataclass
from typing import Optional

from .perception import PerceptionResult


VALID_INTENTS = {
    "STOP", "HOLD_POSITION", "MOVE_FORWARD", "TURN_LEFT", "TURN_RIGHT", "REVERSE"
}


@dataclass(frozen=True)
class NavigationIntent:
    intent: str
    confidence: float
    timestamp: float
    reason_codes: tuple[str, ...]
    frame_age: float
    telemetry_age: float
    perception_age: float


class NavigationAI:
    def __init__(
        self,
        confidence_threshold: float = 0.65,
        frame_max_age_seconds: float = 0.5,
        telemetry_max_age_seconds: float = 0.5,
        perception_max_age_seconds: float = 0.5,
        low_free_ratio: float = 0.35,
        high_free_ratio: float = 0.55,
        minimum_decision_interval_seconds: float = 0.25,
    ) -> None:
        self.confidence_threshold = confidence_threshold
        self.frame_max_age_seconds = frame_max_age_seconds
        self.telemetry_max_age_seconds = telemetry_max_age_seconds
        self.perception_max_age_seconds = perception_max_age_seconds
        self.low_free_ratio = low_free_ratio
        self.high_free_ratio = high_free_ratio
        self.minimum_decision_interval_seconds = minimum_decision_interval_seconds
        self._last_decision_timestamp = 0.0
        self._last_intent = "STOP"

    def decide(
        self,
        frame_timestamp: float,
        telemetry: dict,
        telemetry_timestamp: float,
        perception: Optional[PerceptionResult],
        now: Optional[float] = None,
    ) -> NavigationIntent:
        now = time.monotonic() if now is None else now
        frame_age = now - frame_timestamp if frame_timestamp > 0 else float("inf")
        telemetry_age = now - telemetry_timestamp if telemetry_timestamp > 0 else float("inf")
        perception_age = (
            now - perception.timestamp if perception is not None else float("inf")
        )

        reasons = []
        if not 0 <= frame_age <= self.frame_max_age_seconds:
            reasons.append("STALE_OR_MISSING_FRAME")
        if not 0 <= telemetry_age <= self.telemetry_max_age_seconds:
            reasons.append("STALE_OR_MISSING_TELEMETRY")
        elif not self._valid_telemetry(telemetry):
            reasons.append("INVALID_TELEMETRY")
        if perception is None or not 0 <= perception_age <= self.perception_max_age_seconds:
            reasons.append("STALE_OR_MISSING_PERCEPTION")
        elif not self._valid_perception(perception):
            reasons.append("INVALID_PERCEPTION")
        if reasons:
            return self._stop(now, frame_age, telemetry_age, perception_age, reasons)

        confidence = perception.confidence
        if confidence < self.confidence_threshold:
            reasons.append("LOW_PERCEPTION_CONFIDENCE")
            return self._stop(now, frame_age, telemetry_age, perception_age, reasons)

        if perception.path_blocked:
            difference = perception.left_free_ratio - perception.right_free_ratio
            if max(perception.left_free_ratio, perception.right_free_ratio) < self.high_free_ratio:
                intent = "HOLD_POSITION"
                reasons.append("NO_CLEAR_EVASION_PATH")
            elif abs(difference) < 0.05:
                intent = "HOLD_POSITION"
                reasons.append("AMBIGUOUS_EVASION_PATH")
            else:
                intent = "TURN_LEFT" if difference > 0 else "TURN_RIGHT"
                reasons.append("OBSTACLE_AHEAD")
        elif perception.free_ratio < self.low_free_ratio:
            difference = perception.left_free_ratio - perception.right_free_ratio
            if max(perception.left_free_ratio, perception.right_free_ratio) >= self.high_free_ratio and abs(difference) >= 0.05:
                intent = "TURN_LEFT" if difference > 0 else "TURN_RIGHT"
                reasons.append("LOW_TRAVERSABILITY")
            else:
                intent = "HOLD_POSITION"
                reasons.append("NO_CLEAR_EVASION_PATH")
        elif perception.free_ratio < self.high_free_ratio:
            intent = "HOLD_POSITION"
            reasons.append("AMBIGUOUS_TRAVERSABLE_SPACE")
        else:
            intent = "MOVE_FORWARD"
            reasons.append("CLEAR_PATH")

        if now - self._last_decision_timestamp < self.minimum_decision_interval_seconds:
            intent = self._last_intent
            reasons.append("DECISION_HYSTERESIS")
        self._last_decision_timestamp = now
        self._last_intent = intent
        return NavigationIntent(
            intent=intent,
            confidence=confidence,
            timestamp=now,
            reason_codes=tuple(reasons),
            frame_age=frame_age,
            telemetry_age=telemetry_age,
            perception_age=perception_age,
        )

    @staticmethod
    def _valid_telemetry(telemetry: dict) -> bool:
        if not isinstance(telemetry, dict):
            return False
        for field in ("yaw", "pitch"):
            value = telemetry.get(field)
            if isinstance(value, bool):
                return False
            try:
                if not math.isfinite(float(value)):
                    return False
            except (TypeError, ValueError):
                return False
        return True

    @staticmethod
    def _valid_perception(perception: PerceptionResult) -> bool:
        if not isinstance(perception.path_blocked, bool):
            return False
        values = (
            perception.free_ratio,
            perception.left_free_ratio,
            perception.right_free_ratio,
            perception.segmentation_confidence,
            perception.obstacle_confidence,
        )
        try:
            if not all(math.isfinite(float(value)) and 0 <= float(value) <= 1 for value in values):
                return False
            return perception.obstacle_center_x is None or (
                math.isfinite(float(perception.obstacle_center_x))
                and 0 <= float(perception.obstacle_center_x) <= 1
            )
        except (TypeError, ValueError):
            return False

    def _stop(
        self,
        now: float,
        frame_age: float,
        telemetry_age: float,
        perception_age: float,
        reasons: list[str],
    ) -> NavigationIntent:
        self._last_decision_timestamp = now
        self._last_intent = "STOP"
        return NavigationIntent(
            intent="STOP",
            confidence=0.0,
            timestamp=now,
            reason_codes=tuple(reasons),
            frame_age=frame_age,
            telemetry_age=telemetry_age,
            perception_age=perception_age,
        )
