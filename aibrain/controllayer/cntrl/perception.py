"""Optional native Windows perception backends.

No model is assumed to exist. A backend that is not configured or loaded emits
no movement-worthy perception data; the AI layer fails safely to STOP.
"""

from __future__ import annotations

import time
from dataclasses import dataclass
from typing import Optional


@dataclass(frozen=True)
class PerceptionResult:
    timestamp: float
    free_ratio: float
    obstacle_confidence: float
    obstacle_center_x: Optional[float] = None
    yolo_confidence: float = 0.0
    segformer_confidence: float = 0.0
    dino_embedding_available: bool = False

    @property
    def confidence(self) -> float:
        return min(self.yolo_confidence, self.segformer_confidence)


class PerceptionPipeline:
    def __init__(
        self,
        yolo_openvino_xml: str = "",
        segformer_openvino_xml: str = "",
        dino_source: str = "dinov2_vits14",
    ) -> None:
        self.yolo_openvino_xml = yolo_openvino_xml
        self.segformer_openvino_xml = segformer_openvino_xml
        self.dino_source = dino_source
        self._yolo = None
        self._segformer = None
        self._dino = None

    def load(self) -> None:
        """Load configured local models. Missing model paths leave the pipeline unarmed."""
        if not self.yolo_openvino_xml or not self.segformer_openvino_xml:
            return
        try:
            import openvino as ov
            core = ov.Core()
            devices = ["GPU", "CPU"] if "GPU" in core.available_devices else ["CPU"]
            last_error = None
            for device in devices:
                try:
                    self._yolo = core.compile_model(self.yolo_openvino_xml, device)
                    self._segformer = core.compile_model(self.segformer_openvino_xml, device)
                    last_error = None
                    break
                except Exception as exc:
                    last_error = exc
            if last_error is not None:
                raise last_error
        except Exception as exc:
            raise RuntimeError(
                "Configured OpenVINO model could not be loaded; rover movement remains disabled"
            ) from exc

    def infer(self, frame: object) -> PerceptionResult:
        if frame is None or self._yolo is None or self._segformer is None:
            return PerceptionResult(
                timestamp=time.monotonic(),
                free_ratio=0.0,
                obstacle_confidence=0.0,
                yolo_confidence=0.0,
                segformer_confidence=0.0,
            )

        # Model-specific post-processing must be supplied with measured output metadata.
        # Until it is implemented from the actual model output shapes, return unknown.
        return PerceptionResult(
            timestamp=time.monotonic(),
            free_ratio=0.0,
            obstacle_confidence=0.0,
            yolo_confidence=0.0,
            segformer_confidence=0.0,
            dino_embedding_available=self._dino is not None,
        )
