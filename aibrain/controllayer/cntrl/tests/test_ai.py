import unittest

from cntrl.ai_layer import NavigationAI
from cntrl.perception import PerceptionResult


class NavigationAITests(unittest.TestCase):
    @staticmethod
    def perception(
        *,
        timestamp=100.0,
        free_ratio=0.8,
        left_free_ratio=0.8,
        right_free_ratio=0.8,
        confidence=0.9,
        path_blocked=False,
        obstacle_confidence=0.0,
        obstacle_center_x=None,
    ):
        return PerceptionResult(
            timestamp=timestamp,
            free_ratio=free_ratio,
            left_free_ratio=left_free_ratio,
            right_free_ratio=right_free_ratio,
            segmentation_confidence=confidence,
            obstacle_confidence=obstacle_confidence,
            obstacle_center_x=obstacle_center_x,
            path_blocked=path_blocked,
            detections=(),
            dino_embedding=(),
        )

    def test_missing_frame_stops(self):
        ai = NavigationAI(minimum_decision_interval_seconds=0)
        intent = ai.decide(0.0, {"yaw": 0, "pitch": 0}, 100.0, None, now=100.5)
        self.assertEqual(intent.intent, "STOP")
        self.assertIn("STALE_OR_MISSING_FRAME", intent.reason_codes)

    def test_missing_telemetry_stops(self):
        ai = NavigationAI(minimum_decision_interval_seconds=0)
        intent = ai.decide(100.0, {}, 0.0, self.perception(), now=100.1)
        self.assertEqual(intent.intent, "STOP")
        self.assertIn("STALE_OR_MISSING_TELEMETRY", intent.reason_codes)

    def test_low_confidence_stops(self):
        ai = NavigationAI(confidence_threshold=0.65, minimum_decision_interval_seconds=0)
        intent = ai.decide(
            100.0,
            {"yaw": 0, "pitch": 0},
            100.0,
            self.perception(confidence=0.5),
            now=100.1,
        )
        self.assertEqual(intent.intent, "STOP")
        self.assertIn("LOW_PERCEPTION_CONFIDENCE", intent.reason_codes)

    def test_clear_path_moves_forward(self):
        ai = NavigationAI(minimum_decision_interval_seconds=0)
        intent = ai.decide(
            100.0, {"yaw": 0, "pitch": 0}, 100.0, self.perception(), now=100.1
        )
        self.assertEqual(intent.intent, "MOVE_FORWARD")

    def test_blocked_path_turns_toward_clear_side(self):
        ai = NavigationAI(minimum_decision_interval_seconds=0)
        intent = ai.decide(
            100.0,
            {"yaw": 0, "pitch": 0},
            100.0,
            self.perception(
                left_free_ratio=0.9,
                right_free_ratio=0.2,
                path_blocked=True,
                obstacle_confidence=0.8,
                obstacle_center_x=0.5,
            ),
            now=100.1,
        )
        self.assertEqual(intent.intent, "TURN_LEFT")

    def test_blocked_path_with_ambiguous_evasion_holds(self):
        ai = NavigationAI(minimum_decision_interval_seconds=0)
        intent = ai.decide(
            100.0,
            {"yaw": 0, "pitch": 0},
            100.0,
            self.perception(
                left_free_ratio=0.5,
                right_free_ratio=0.5,
                path_blocked=True,
                obstacle_confidence=0.8,
                obstacle_center_x=0.5,
            ),
            now=100.1,
        )
        self.assertEqual(intent.intent, "HOLD_POSITION")

    def test_invalid_telemetry_stops(self):
        ai = NavigationAI(minimum_decision_interval_seconds=0)
        intent = ai.decide(
            100.0,
            {"yaw": float("nan"), "pitch": 0},
            100.0,
            self.perception(),
            now=100.1,
        )
        self.assertEqual(intent.intent, "STOP")
        self.assertIn("INVALID_TELEMETRY", intent.reason_codes)


if __name__ == "__main__":
    unittest.main()
