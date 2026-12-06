"""OpenVINO YOLO/SegFormer inference and DINOv2 visual embeddings."""

from __future__ import annotations

import logging
import math
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Optional


@dataclass(frozen=True)
class ObstacleDetection:
    class_id: int
    confidence: float
    x1: float
    y1: float
    x2: float
    y2: float


@dataclass(frozen=True)
class PerceptionResult:
    timestamp: float
    free_ratio: float
    left_free_ratio: float
    right_free_ratio: float
    segmentation_confidence: float
    obstacle_confidence: float
    obstacle_center_x: Optional[float]
    path_blocked: bool
    detections: tuple[ObstacleDetection, ...]
    dino_embedding: tuple[float, ...]

    @property
    def confidence(self) -> float:
        return self.segmentation_confidence


class PerceptionPipeline:
    def __init__(
        self,
        yolo_openvino_xml: str,
        segformer_openvino_xml: str,
        dino_hub_dir: str,
        yolo_confidence_threshold: float = 0.25,
        yolo_iou_threshold: float = 0.45,
        traversable_class_ids: tuple[int, ...] = (3, 6, 11),
        segmentation_mean: tuple[float, float, float] = (0.485, 0.456, 0.406),
        segmentation_std: tuple[float, float, float] = (0.229, 0.224, 0.225),
        openvino_device: str = "CPU",
    ) -> None:
        self.yolo_path = Path(yolo_openvino_xml)
        self.segformer_path = Path(segformer_openvino_xml)
        self.dino_hub_dir = Path(dino_hub_dir)
        self.yolo_confidence_threshold = yolo_confidence_threshold
        self.yolo_iou_threshold = yolo_iou_threshold
        self.traversable_class_ids = frozenset(traversable_class_ids)
        self.segmentation_mean = segmentation_mean
        self.segmentation_std = segmentation_std
        self.openvino_device = openvino_device
        if not self.traversable_class_ids or any(
            class_id < 0 or class_id >= 150 for class_id in self.traversable_class_ids
        ):
            raise ValueError("Traversable ADE20K class IDs must be a non-empty subset of 0..149")
        if len(segmentation_mean) != 3 or len(segmentation_std) != 3:
            raise ValueError("SegFormer normalization mean and std must have three channels")
        if any(not math.isfinite(value) for value in (*segmentation_mean, *segmentation_std)):
            raise ValueError("SegFormer normalization values must be finite")
        if any(value <= 0 for value in segmentation_std):
            raise ValueError("SegFormer normalization standard deviations must be positive")
        if not 0 <= yolo_confidence_threshold <= 1:
            raise ValueError("YOLO confidence threshold must be between 0 and 1")
        if not 0 <= yolo_iou_threshold <= 1:
            raise ValueError("YOLO IoU threshold must be between 0 and 1")

        self._yolo = None
        self._segformer = None
        self._yolo_input = None
        self._segformer_input = None
        self._yolo_input_size: Optional[tuple[int, int]] = None
        self._segformer_input_size: Optional[tuple[int, int]] = None
        self._dino = None
        self._np = None
        self._cv2 = None

    def load(self) -> None:
        """Load all configured models or fail; never report fake inference results."""
        for path in (self.yolo_path, self.segformer_path):
            if not path.is_file():
                raise FileNotFoundError(f"Required OpenVINO model XML not found: {path}")
            weights = path.with_suffix(".bin")
            if not weights.is_file():
                raise FileNotFoundError(f"Required OpenVINO model weights not found: {weights}")

        if not self.dino_hub_dir.is_dir():
            raise FileNotFoundError(f"DINOv2 Torch Hub directory not found: {self.dino_hub_dir}")
        dino_repo = self.dino_hub_dir / "facebookresearch_dinov2_main"
        if not (dino_repo / "hubconf.py").is_file():
            raise FileNotFoundError(f"DINOv2 Torch Hub source is missing: {dino_repo}")
        dino_checkpoint = self.dino_hub_dir / "checkpoints" / "dinov2_vits14_pretrain.pth"
        if not dino_checkpoint.is_file() or dino_checkpoint.stat().st_size == 0:
            raise FileNotFoundError(f"DINOv2 pretrained weights not found: {dino_checkpoint}")

        try:
            import cv2
            import numpy as np
            import openvino as ov
            import torch
        except ImportError as exc:
            raise RuntimeError(
                "Perception dependencies are missing; install the cntrl requirements in this Python environment"
            ) from exc

        self._np = np
        self._cv2 = cv2
        core = ov.Core()
        try:
            yolo_model = core.read_model(str(self.yolo_path))
            segformer_model = core.read_model(str(self.segformer_path))
            self._yolo_input_size = self._input_image_size(yolo_model.inputs[0], (640, 640))
            self._segformer_input_size = self._input_image_size(
                segformer_model.inputs[0], (512, 512)
            )
            self._yolo = core.compile_model(yolo_model, self.openvino_device)
            self._segformer = core.compile_model(segformer_model, self.openvino_device)
            self._yolo_input = self._yolo.input(0)
            self._segformer_input = self._segformer.input(0)
        except Exception as exc:
            raise RuntimeError(
                f"Could not load OpenVINO models on device {self.openvino_device}"
            ) from exc

        try:
            torch.hub.set_dir(str(self.dino_hub_dir))
            self._dino = torch.hub.load(
                str(dino_repo),
                "dinov2_vits14",
                source="local",
                pretrained=True,
            )
            self._dino.eval()
        except Exception as exc:
            self._dino = None
            raise RuntimeError("Could not load DINOv2-Small with its local pretrained weights") from exc

        logging.info(
            "Loaded YOLO (%s; input %s, output %s), SegFormer (%s; input %s, output %s) "
            "on OpenVINO %s, and DINOv2-Small",
            self.yolo_path,
            self._yolo.input(0).get_partial_shape(),
            self._yolo.output(0).get_partial_shape(),
            self.segformer_path,
            self._segformer.input(0).get_partial_shape(),
            self._segformer.output(0).get_partial_shape(),
            self.openvino_device,
        )

    @staticmethod
    def _input_image_size(input_port: object, fallback: tuple[int, int]) -> tuple[int, int]:
        partial_shape = input_port.get_partial_shape()
        if len(partial_shape) != 4:
            raise ValueError(f"Expected a rank-4 image input, got {partial_shape}")
        batch = partial_shape[0]
        if batch.is_static and batch.get_length() != 1:
            raise ValueError(f"Expected batch size 1, got {partial_shape}")
        channels = partial_shape[1]
        if channels.is_static and channels.get_length() != 3:
            raise ValueError(f"Expected 3-channel NCHW input, got {partial_shape}")

        height_dim, width_dim = partial_shape[2], partial_shape[3]
        height = height_dim.get_length() if height_dim.is_static else fallback[0]
        width = width_dim.get_length() if width_dim.is_static else fallback[1]
        return int(height), int(width)

    def infer(self, frame: object) -> Optional[PerceptionResult]:
        if frame is None:
            return None
        if any(
            component is None
            for component in (
                self._yolo,
                self._segformer,
                self._dino,
                self._np,
                self._cv2,
                self._yolo_input_size,
                self._segformer_input_size,
            )
        ):
            raise RuntimeError("PerceptionPipeline.load() must succeed before infer()")

        np = self._np
        cv2 = self._cv2
        image = np.asarray(frame)
        if image.ndim != 3 or image.shape[2] != 3 or image.shape[0] == 0 or image.shape[1] == 0:
            raise ValueError(f"Expected a non-empty BGR image with 3 channels, got {image.shape}")
        if not np.issubdtype(image.dtype, np.number) or not np.isfinite(image).all():
            raise ValueError("Camera frame contains non-numeric or non-finite pixel values")
        image = np.clip(image, 0, 255).astype(np.uint8, copy=False)

        yolo_input, scale, pad_x, pad_y = self._preprocess_yolo(image)
        yolo_outputs = self._yolo({self._yolo_input: yolo_input})
        raw_detections = yolo_outputs[self._yolo.output(0)]
        detections = self._decode_yolo(raw_detections, image.shape, scale, pad_x, pad_y)

        segformer_input = self._preprocess_segformer(image)
        segformer_outputs = self._segformer({self._segformer_input: segformer_input})
        raw_logits = segformer_outputs[self._segformer.output(0)]
        segmentation, confidence_map = self._decode_segformer(raw_logits, image.shape)

        dino_embedding = self._infer_dino(image)
        free_ratio, left_free_ratio, right_free_ratio, segmentation_confidence = (
            self._summarize_traversability(segmentation, confidence_map)
        )

        height, width = image.shape[:2]
        path_detections = tuple(
            detection
            for detection in detections
            if detection.y2 >= height * 0.55
            and detection.x2 >= width * 0.30
            and detection.x1 <= width * 0.70
        )
        nearest_obstacle = max(path_detections, key=lambda detection: detection.y2, default=None)

        return PerceptionResult(
            timestamp=time.monotonic(),
            free_ratio=free_ratio,
            left_free_ratio=left_free_ratio,
            right_free_ratio=right_free_ratio,
            segmentation_confidence=segmentation_confidence,
            obstacle_confidence=(
                nearest_obstacle.confidence if nearest_obstacle is not None else 0.0
            ),
            obstacle_center_x=(
                (nearest_obstacle.x1 + nearest_obstacle.x2) / (2 * width)
                if nearest_obstacle is not None
                else None
            ),
            path_blocked=nearest_obstacle is not None,
            detections=detections,
            dino_embedding=dino_embedding,
        )

    def _preprocess_yolo(self, image: object) -> tuple[object, float, int, int]:
        np, cv2 = self._np, self._cv2
        target_h, target_w = self._yolo_input_size
        height, width = image.shape[:2]
        scale = min(target_w / width, target_h / height)
        resized_w = max(1, round(width * scale))
        resized_h = max(1, round(height * scale))
        resized = cv2.resize(image, (resized_w, resized_h), interpolation=cv2.INTER_LINEAR)
        pad_x = (target_w - resized_w) // 2
        pad_y = (target_h - resized_h) // 2
        padded = cv2.copyMakeBorder(
            resized,
            pad_y,
            target_h - resized_h - pad_y,
            pad_x,
            target_w - resized_w - pad_x,
            cv2.BORDER_CONSTANT,
            value=(114, 114, 114),
        )
        tensor = padded[:, :, ::-1].transpose(2, 0, 1)
        tensor = np.ascontiguousarray(tensor[None], dtype=np.float32) / 255.0
        return tensor, scale, pad_x, pad_y

    def _preprocess_segformer(self, image: object) -> object:
        np, cv2 = self._np, self._cv2
        target_h, target_w = self._segformer_input_size
        rgb = cv2.cvtColor(image, cv2.COLOR_BGR2RGB)
        resized = cv2.resize(rgb, (target_w, target_h), interpolation=cv2.INTER_LINEAR)
        tensor = resized.astype(np.float32) / 255.0
        mean = np.asarray(self.segmentation_mean, dtype=np.float32)
        std = np.asarray(self.segmentation_std, dtype=np.float32)
        tensor = (tensor - mean) / std
        return np.ascontiguousarray(tensor.transpose(2, 0, 1)[None], dtype=np.float32)

    def _decode_yolo(
        self,
        output: object,
        original_shape: tuple[int, ...],
        scale: float,
        pad_x: int,
        pad_y: int,
    ) -> tuple[ObstacleDetection, ...]:
        np = self._np
        prediction = np.asarray(output, dtype=np.float32)
        if prediction.ndim == 3:
            if prediction.shape[0] != 1:
                raise ValueError(f"Only batch size 1 is supported for YOLO, got {prediction.shape}")
            prediction = prediction[0]
        if prediction.ndim != 2:
            raise ValueError(f"Unsupported YOLO output shape: {prediction.shape}")

        # YOLO11 OpenVINO export emits [1, 84, 8400]; accept channel-last too.
        if prediction.shape[1] < 5 or (
            prediction.shape[0] >= 5 and prediction.shape[0] < prediction.shape[1]
        ):
            prediction = prediction.T
        if prediction.shape[1] < 5:
            raise ValueError(f"YOLO output has too few channels: {prediction.shape}")
        if not np.isfinite(prediction).all():
            raise ValueError("YOLO output contains non-finite values")

        class_scores = prediction[:, 4:]
        class_ids = np.argmax(class_scores, axis=1)
        scores = class_scores[np.arange(class_scores.shape[0]), class_ids]
        valid = scores >= self.yolo_confidence_threshold
        if not np.any(valid):
            return ()

        boxes = prediction[valid, :4].copy()
        scores = scores[valid]
        class_ids = class_ids[valid]
        centers_x, centers_y, widths, heights = boxes.T
        boxes_xyxy = np.column_stack(
            (
                centers_x - widths / 2,
                centers_y - heights / 2,
                centers_x + widths / 2,
                centers_y + heights / 2,
            )
        )
        boxes_xyxy[:, [0, 2]] = (boxes_xyxy[:, [0, 2]] - pad_x) / scale
        boxes_xyxy[:, [1, 3]] = (boxes_xyxy[:, [1, 3]] - pad_y) / scale
        boxes_xyxy[:, [0, 2]] = np.clip(boxes_xyxy[:, [0, 2]], 0, original_shape[1])
        boxes_xyxy[:, [1, 3]] = np.clip(boxes_xyxy[:, [1, 3]], 0, original_shape[0])

        keep = self._class_aware_nms(boxes_xyxy, scores, class_ids)
        return tuple(
            ObstacleDetection(
                class_id=int(class_ids[index]),
                confidence=float(scores[index]),
                x1=float(boxes_xyxy[index, 0]),
                y1=float(boxes_xyxy[index, 1]),
                x2=float(boxes_xyxy[index, 2]),
                y2=float(boxes_xyxy[index, 3]),
            )
            for index in keep
        )

    def _class_aware_nms(self, boxes: object, scores: object, class_ids: object) -> list[int]:
        np = self._np
        retained: list[int] = []
        for class_id in np.unique(class_ids):
            indices = np.flatnonzero(class_ids == class_id)
            indices = indices[np.argsort(scores[indices])[::-1]]
            while indices.size:
                current = int(indices[0])
                retained.append(current)
                if indices.size == 1:
                    break
                rest = indices[1:]
                xx1 = np.maximum(boxes[current, 0], boxes[rest, 0])
                yy1 = np.maximum(boxes[current, 1], boxes[rest, 1])
                xx2 = np.minimum(boxes[current, 2], boxes[rest, 2])
                yy2 = np.minimum(boxes[current, 3], boxes[rest, 3])
                intersection = np.maximum(0, xx2 - xx1) * np.maximum(0, yy2 - yy1)
                current_area = max(0, boxes[current, 2] - boxes[current, 0]) * max(
                    0, boxes[current, 3] - boxes[current, 1]
                )
                rest_area = np.maximum(0, boxes[rest, 2] - boxes[rest, 0]) * np.maximum(
                    0, boxes[rest, 3] - boxes[rest, 1]
                )
                union = current_area + rest_area - intersection
                iou = np.divide(
                    intersection,
                    union,
                    out=np.zeros_like(intersection, dtype=np.float32),
                    where=union > 0,
                )
                indices = rest[iou <= self.yolo_iou_threshold]
        return sorted(retained, key=lambda index: float(scores[index]), reverse=True)[:100]

    def _decode_segformer(
        self, output: object, original_shape: tuple[int, ...]
    ) -> tuple[object, object]:
        np, cv2 = self._np, self._cv2
        logits = np.asarray(output, dtype=np.float32)
        if logits.ndim != 4 or logits.shape[0] != 1:
            raise ValueError(f"Unsupported SegFormer output shape: {logits.shape}")
        if logits.shape[1] == 150:
            logits = logits[0]
        elif logits.shape[3] == 150:
            logits = logits[0].transpose(2, 0, 1)
        else:
            raise ValueError(
                f"Expected ADE20K SegFormer logits with 150 classes, got {logits.shape}"
            )
        if not np.isfinite(logits).all():
            raise ValueError("SegFormer output contains non-finite values")

        shifted = logits - np.max(logits, axis=0, keepdims=True)
        exponentials = np.exp(shifted)
        probabilities = exponentials / np.sum(exponentials, axis=0, keepdims=True)
        labels = np.argmax(probabilities, axis=0).astype(np.uint8)
        confidence = np.max(probabilities, axis=0).astype(np.float32)
        target_h, target_w = original_shape[:2]
        labels = cv2.resize(labels, (target_w, target_h), interpolation=cv2.INTER_NEAREST)
        confidence = cv2.resize(
            confidence, (target_w, target_h), interpolation=cv2.INTER_LINEAR
        )
        return labels, confidence

    def _summarize_traversability(
        self, labels: object, confidence: object
    ) -> tuple[float, float, float, float]:
        np = self._np
        height, width = labels.shape
        y0, y1 = int(height * 0.55), height
        x0, x1 = int(width * 0.10), int(width * 0.90)
        midpoint = width // 2
        roi_labels = labels[y0:y1, x0:x1]
        roi_confidence = confidence[y0:y1, x0:x1]
        if roi_labels.size == 0:
            raise ValueError("SegFormer output produced an empty traversability region")
        traversable = np.isin(roi_labels, tuple(self.traversable_class_ids))
        left_traversable = np.isin(
            labels[y0:y1, x0:midpoint], tuple(self.traversable_class_ids)
        )
        right_traversable = np.isin(
            labels[y0:y1, midpoint:x1], tuple(self.traversable_class_ids)
        )
        if left_traversable.size == 0 or right_traversable.size == 0:
            raise ValueError("SegFormer output produced an empty left or right region")
        return (
            float(np.mean(traversable)),
            float(np.mean(left_traversable)),
            float(np.mean(right_traversable)),
            float(np.mean(roi_confidence)),
        )

    def _infer_dino(self, image: object) -> tuple[float, ...]:
        np, cv2 = self._np, self._cv2
        import torch

        rgb = cv2.cvtColor(image, cv2.COLOR_BGR2RGB)
        resized = cv2.resize(rgb, (518, 518), interpolation=cv2.INTER_LINEAR)
        tensor = torch.from_numpy(np.ascontiguousarray(resized)).permute(2, 0, 1).float()
        tensor = tensor.div_(255.0)
        mean = torch.tensor((0.485, 0.456, 0.406), dtype=tensor.dtype)[:, None, None]
        std = torch.tensor((0.229, 0.224, 0.225), dtype=tensor.dtype)[:, None, None]
        tensor = ((tensor - mean) / std).unsqueeze(0)
        with torch.inference_mode():
            features = self._dino.forward_features(tensor)
        embedding = features.get("x_norm_clstoken")
        if embedding is None or embedding.ndim != 2 or embedding.shape[0] != 1:
            raise ValueError("DINOv2 did not produce the expected normalized CLS embedding")
        values = embedding[0].detach().cpu().numpy()
        if values.ndim != 1 or not np.isfinite(values).all():
            raise ValueError("DINOv2 embedding is malformed or contains non-finite values")
        return tuple(float(value) for value in values)
