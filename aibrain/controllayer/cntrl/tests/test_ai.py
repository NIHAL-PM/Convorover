import unittest

from cntrl.ai_layer import NavigationAI
from cntrl.perception import PerceptionResult


class NavigationAITests(unittest.TestCase):
    def test_missing_frame_stops(self):
        ai = NavigationAI(minimum_decision_interval_seconds=0)
        intent = ai.decide(0.0, {"yaw": 0}, 100.0, None, now=100.5)
        self.assertEqual(intent.intent, "STOP")
        self.assertIn("STALE_OR_MISSING_FRAME", intent.reason_codes)

    def test_missing_telemetry_stops(self):
        ai = NavigationAI(minimum_decision_interval_seconds=0)
        perception = PerceptionResult(100.0, 0.8, 0.9, yolo_confidence=0.9, segformer_confidence=0.9)
        intent = ai.decide(100.0, {}, 0.0, perception, now=100.1)
        self.assertEqual(intent.intent, "STOP")
        self.assertIn("STALE_OR_MISSING_TELEMETRY", intent.reason_codes)

    def test_low_confidence_stops(self):
        ai = NavigationAI(confidence_threshold=0.65, minimum_decision_interval_seconds=0)
        perception = PerceptionResult(100.0, 0.8, 0.9, yolo_confidence=0.5, segformer_confidence=0.9)
        intent = ai.decide(100.0, {"yaw": 0}, 100.0, perception, now=100.1)
        self.assertEqual(intent.intent, "STOP")
        self.assertIn("LOW_PERCEPTION_CONFIDENCE", intent.reason_codes)

    def test_clear_path_moves_forward(self):
        ai = NavigationAI(minimum_decision_interval_seconds=0)
        perception = PerceptionResult(100.0, 0.8, 0.9, yolo_confidence=0.9, segformer_confidence=0.9)
        intent = ai.decide(100.0, {"yaw": 0}, 100.0, perception, now=100.1)
        self.assertEqual(intent.intent, "MOVE_FORWARD")


if __name__ == "__main__":
    unittest.main()
