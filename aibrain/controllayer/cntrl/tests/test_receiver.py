import time
import unittest

from cntrl.receiver import BoundedFrameQueue


class BoundedFrameQueueTests(unittest.TestCase):
    def test_queue_keeps_only_latest_frames(self):
        queue = BoundedFrameQueue(maxsize=2)
        queue.put("first", 1.0)
        queue.put("second", 2.0)
        queue.put("third", 3.0)
        timestamp, frame = queue.latest()
        self.assertEqual(timestamp, 3.0)
        self.assertEqual(frame, "third")


if __name__ == "__main__":
    unittest.main()
