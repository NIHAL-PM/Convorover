"""Download the requested pretrained models, export OpenVINO IR, and verify loading."""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path


SEGFORMER_REPO = "nvidia/segformer-b0-finetuned-ade-512-512"
DINOV2_REPO = "facebookresearch/dinov2"
DINOV2_MODEL = "dinov2_vits14"


def existing_pair(xml_path: Path, bin_path: Path) -> bool:
    has_xml = xml_path.exists()
    has_bin = bin_path.exists()
    if has_xml != has_bin:
        raise RuntimeError(
            f"Incomplete model asset pair: expected both {xml_path} and {bin_path}. "
            "Move the partial files aside and rerun; this script does not delete assets."
        )
    return has_xml


def smoke_test_openvino(xml_path: Path, bin_path: Path) -> None:
    import numpy as np
    import openvino as ov

    core = ov.Core()
    model = core.read_model(str(xml_path), str(bin_path))
    compiled = core.compile_model(model, "CPU")
    input_port = compiled.input(0)
    partial_shape = input_port.get_partial_shape()
    shape = []
    for axis, dimension in enumerate(partial_shape):
        if dimension.is_dynamic:
            shape.append(1 if axis == 0 else (3 if axis == 1 else 512))
        else:
            shape.append(dimension.get_length())
    compiled({input_port: np.zeros(shape, dtype=np.float32)})


def ensure_yolo(model_dir: Path) -> tuple[Path, Path]:
    import openvino  # noqa: F401 - fail early if the runtime is unavailable
    from ultralytics import YOLO

    checkpoint = model_dir / "yolo11n.pt"
    xml_path = model_dir / "yolo11n_openvino_model" / "yolo11n.xml"
    bin_path = xml_path.with_suffix(".bin")

    if not existing_pair(xml_path, bin_path):
        export_dir = xml_path.parent
        if export_dir.exists() and any(export_dir.iterdir()):
            raise RuntimeError(
                f"YOLO export directory is non-empty but lacks the expected XML/weights: {export_dir}. "
                "Move it aside and rerun; no existing files were removed."
            )
        previous_cwd = Path.cwd()
        try:
            os.chdir(model_dir)
            model = YOLO(str(checkpoint) if checkpoint.exists() else "yolo11n.pt")
            model.export(format="openvino", imgsz=640, device="cpu")
        finally:
            os.chdir(previous_cwd)

    if not xml_path.is_file() or not bin_path.is_file():
        raise RuntimeError(
            "Ultralytics export did not create the expected YOLO11n OpenVINO XML and BIN files."
        )
    smoke_test_openvino(xml_path, bin_path)
    return xml_path, bin_path


def ensure_segformer(model_dir: Path) -> tuple[Path, Path]:
    import openvino  # noqa: F401 - fail early if the runtime is unavailable

    xml_path = model_dir / "segformer_b0_ade20k.xml"
    bin_path = model_dir / "segformer_b0_ade20k.bin"
    if not existing_pair(xml_path, bin_path):
        export_dir = model_dir / "segformer_b0_ade20k_openvino"
        if export_dir.exists() and any(export_dir.iterdir()):
            raise RuntimeError(
                f"SegFormer export directory already contains files: {export_dir}. "
                "Move it aside and rerun; no existing files were removed."
            )

        cli_name = "optimum-cli.exe" if os.name == "nt" else "optimum-cli"
        cli_path = Path(sys.executable).parent / cli_name
        if not cli_path.is_file():
            raise RuntimeError(f"Optimum export CLI was not installed at {cli_path}")
        command = [
            str(cli_path),
            "export",
            "openvino",
            "--model",
            SEGFORMER_REPO,
            "--task",
            "semantic-segmentation",
            "--weight-format",
            "fp32",
            "--cache_dir",
            str(model_dir / ".huggingface-cache"),
            str(export_dir),
        ]
        subprocess.run(command, check=True)

        xml_candidates = list(export_dir.rglob("*.xml"))
        if len(xml_candidates) != 1:
            raise RuntimeError(
                f"Expected exactly one exported SegFormer XML under {export_dir}; "
                f"found {len(xml_candidates)}."
            )
        exported_xml = xml_candidates[0]
        exported_bin = exported_xml.with_suffix(".bin")
        if not exported_bin.is_file():
            raise RuntimeError(f"SegFormer weights file was not exported: {exported_bin}")
        shutil.copy2(exported_xml, xml_path)
        shutil.copy2(exported_bin, bin_path)

    if not xml_path.is_file() or not bin_path.is_file():
        raise RuntimeError("SegFormer OpenVINO XML/BIN pair is incomplete.")
    smoke_test_openvino(xml_path, bin_path)
    return xml_path, bin_path


def ensure_dinov2(model_dir: Path) -> Path:
    import torch

    hub_dir = model_dir / ".torchhub"
    torch.hub.set_dir(str(hub_dir))
    model = torch.hub.load(
        DINOV2_REPO,
        DINOV2_MODEL,
        pretrained=True,
        trust_repo=True,
    )
    model.eval()

    checkpoints_dir = hub_dir / "checkpoints"
    checkpoints = sorted(checkpoints_dir.glob("*dinov2_vits14*pretrain*.pth"))
    if not checkpoints or any(not path.is_file() or path.stat().st_size == 0 for path in checkpoints):
        raise RuntimeError(
            "DINOv2 model code loaded, but the expected non-empty pretrained checkpoint "
            f"was not found under {checkpoints_dir}."
        )
    parameter_count = sum(parameter.numel() for parameter in model.parameters())
    if parameter_count == 0:
        raise RuntimeError("DINOv2 loaded with no model parameters.")
    return checkpoints[0]


def print_asset(path: Path) -> None:
    print(f"Verified: {path} ({path.stat().st_size:,} bytes)")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model-dir", required=True, type=Path)
    args = parser.parse_args()
    model_dir = args.model_dir.resolve()
    model_dir.mkdir(parents=True, exist_ok=True)

    try:
        yolo_xml, yolo_bin = ensure_yolo(model_dir)
        segformer_xml, segformer_bin = ensure_segformer(model_dir)
        dinov2_checkpoint = ensure_dinov2(model_dir)
    except (OSError, RuntimeError, subprocess.CalledProcessError) as exc:
        print(f"ERROR: Model setup did not complete: {exc}", file=sys.stderr)
        return 1

    for asset in (yolo_xml, yolo_bin, segformer_xml, segformer_bin, dinov2_checkpoint):
        print_asset(asset)
    print(
        "OpenVINO CPU compilation and a zero-input execution passed for YOLO and SegFormer. "
        "DINOv2 pretrained weights loaded through the official PyTorch Hub entry point."
    )
    print("These checks do not validate semantic accuracy or control-layer integration.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
