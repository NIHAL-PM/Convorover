import unittest

from cntrl.control_layer import ControlLayer
from cntrl.ai_layer import NavigationIntent


class ControlLayerTests(unittest.TestCase):
    def intent(self, name="MOVE_FORWARD", confidence=0.9, timestamp=100.0):
        return NavigationIntent(name, confidence, timestamp, ("TEST",), 0.1, 0.1, 0.1)

    def test_pwm_is_clamped(self):
        control = ControlLayer(max_pwm=200, forward_pwm=500)
        control.arm()
        command = control.decide(self.intent(timestamp=0.0), now=0.1)
        self.assertEqual(command.wire_format(), "200,200")

    def test_disarmed_sends_zero(self):
        control = ControlLayer()
        command = control.decide(self.intent(timestamp=100.0), now=100.0)
        self.assertEqual(command.wire_format(), "0,0")

    def test_emergency_stop_overrides_intent(self):
        control = ControlLayer()
        control.arm()
        control.emergency_stop()
        command = control.decide(self.intent(), now=100.0)
        self.assertEqual(command.wire_format(), "0,0")
        self.assertFalse(control.arm())

    def test_clear_emergency_stop_does_not_rearm(self):
        control = ControlLayer()
        control.arm()
        control.emergency_stop()
        control.clear_emergency_stop()
        self.assertFalse(control.armed)
        self.assertEqual(control.decide(self.intent(), now=100.0).wire_format(), "0,0")

    def test_exact_wire_format_and_range(self):
        control = ControlLayer()
        control.arm()
        command = control.decide(self.intent("TURN_LEFT"), now=100.0)
        left, right = command.wire_format().split(",")
        self.assertTrue(left.lstrip("-").isdigit())
        self.assertTrue(right.lstrip("-").isdigit())
        self.assertGreaterEqual(command.left, -200)
        self.assertLessEqual(command.right, 200)

    def test_stale_intent_stops(self):
        control = ControlLayer(command_duration_seconds=0.5)
        control.arm()
        command = control.decide(self.intent(timestamp=99.0), now=100.0)
        self.assertEqual(command.wire_format(), "0,0")

    def test_acceleration_limit_applies_to_forward_speed(self):
        control = ControlLayer(max_acceleration_pwm_per_second=20)
        control.arm()
        control._last_command_timestamp = 10.0
        command = control.decide(self.intent(timestamp=10.1), now=10.1)
        self.assertEqual(command.wire_format(), "2,2")

    def test_turn_rate_limit_applies_to_differential_speed(self):
        control = ControlLayer(max_turn_rate_pwm_per_second=30)
        control.arm()
        control._last_command_timestamp = 10.0
        command = control.decide(self.intent("TURN_LEFT", timestamp=10.1), now=10.1)
        self.assertEqual(command.wire_format(), "-3,3")


if __name__ == "__main__":
    unittest.main()
