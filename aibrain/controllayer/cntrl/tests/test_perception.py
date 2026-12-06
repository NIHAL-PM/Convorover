import unittest

import cv2
import numpy as np

from cntrl.perception import PerceptionPipeline


class PerceptionPipelineTests(unittest.TestCase):
    def test_missing_frame_is_explicitly_absent(self):
        pipeline = PerceptionPipeline("", "", "")
        self.assertIsNone(pipeline.infer(None))

    def test_unloaded_pipeline_fails_instead_of_returning_fake_perception(self):
        pipeline = PerceptionPipeline("", "", "")
        with self.assertRaisesRegex(RuntimeError, "load\\(\\) must succeed"):
            pipeline.infer(object())

    def test_missing_model_file_fails_at_load(self):
        pipeline = PerceptionPipeline(
            "missing-yolo.xml",
            "missing-segformer.xml",
            "missing-dino-hub",
        )
        with self.assertRaisesRegex(FileNotFoundError, "Required OpenVINO model XML"):
            pipeline.load()

    def test_yolo_output_is_decoded_and_overlapping_boxes_suppressed_per_class(self):
        pipeline = PerceptionPipeline("", "", "", yolo_confidence_threshold=0.25)
        pipeline._np = np
        output = np.zeros((1, 84, 3), dtype=np.float32)
        output[0, :4, 0] = (320, 320, 100, 100)
        output[0, 4 + 2, 0] = 0.9
        output[0, :4, 1] = (322, 322, 100, 100)
        output[0, 4 + 2, 1] = 0.8
        output[0, :4, 2] = (320, 320, 100, 100)
        output[0, 4 + 3, 2] = 0.7

        detections = pipeline._decode_yolo(output, (640, 640, 3), 1.0, 0, 0)

        self.assertEqual(len(detections), 2)
        self.assertEqual([item.class_id for item in detections], [2, 3])
        self.assertAlmostEqual(detections[0].confidence, 0.9)
        self.assertAlmostEqual(detections[0].x1, 270)

    def test_segformer_logits_produce_ade20k_labels_and_confidence(self):
        pipeline = PerceptionPipeline("", "", "", traversable_class_ids=(6,))
        pipeline._np = np
        pipeline._cv2 = cv2
        logits = np.full((1, 150, 2, 2), -5, dtype=np.float32)
        logits[:, 6, :, :] = 5

        labels, confidence = pipeline._decode_segformer(logits, (4, 4, 3))

        self.assertEqual(labels.shape, (4, 4))
        self.assertTrue(np.all(labels == 6))
        self.assertTrue(np.all(confidence > 0.9))

    def test_traversability_summary_reports_side_specific_ground(self):
        pipeline = PerceptionPipeline("", "", "", traversable_class_ids=(6,))
        pipeline._np = np
        labels = np.zeros((10, 10), dtype=np.uint8)
        labels[5:, 1:5] = 6
        confidence = np.ones_like(labels, dtype=np.float32)

        total, left, right, score = pipeline._summarize_traversability(labels, confidence)

        self.assertAlmostEqual(total, 0.5)
        self.assertAlmostEqual(left, 1.0)
        self.assertAlmostEqual(right, 0.0)
        self.assertAlmostEqual(score, 1.0)

    def test_yolo_preprocessing_letterboxes_and_returns_nchw_float_input(self):
        pipeline = PerceptionPipeline("", "", "")
        pipeline._np = np
        pipeline._cv2 = cv2
        pipeline._yolo_input_size = (640, 640)
        frame = np.zeros((320, 640, 3), dtype=np.uint8)

        tensor, scale, pad_x, pad_y = pipeline._preprocess_yolo(frame)

        self.assertEqual(tensor.shape, (1, 3, 640, 640))
        self.assertEqual(tensor.dtype, np.float32)
        self.assertEqual((scale, pad_x, pad_y), (1.0, 0, 160))
        self.assertAlmostEqual(float(tensor[0, 0, 0, 0]), 114 / 255)
        self.assertEqual(float(tensor[0, 0, 200, 200]), 0.0)

    def test_segformer_preprocessing_uses_rgb_imagenet_normalization(self):
        pipeline = PerceptionPipeline("", "", "")
        pipeline._np = np
        pipeline._cv2 = cv2
        pipeline._segformer_input_size = (4, 4)
        frame = np.zeros((2, 2, 3), dtype=np.uint8)
        frame[:, :] = (0, 0, 255)

        tensor = pipeline._preprocess_segformer(frame)

        self.assertEqual(tensor.shape, (1, 3, 4, 4))
        self.assertEqual(tensor.dtype, np.float32)
        self.assertAlmostEqual(float(tensor[0, 0, 0, 0]), (1 - 0.485) / 0.229, places=5)

    def test_invalid_segformer_normalization_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "standard deviations must be positive"):
            PerceptionPipeline("", "", "", segmentation_std=(0.229, 0.0, 0.225))


if __name__ == "__main__":
    unittest.main()
