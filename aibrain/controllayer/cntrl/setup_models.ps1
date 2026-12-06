param(
    [string]$ModelDir = "",
    [string]$VenvPath = ""
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..\..")).Path

if ([string]::IsNullOrWhiteSpace($ModelDir)) {
    $ModelDir = Join-Path $repoRoot "models"
} elseif (-not [System.IO.Path]::IsPathRooted($ModelDir)) {
    $ModelDir = Join-Path $repoRoot $ModelDir
}

if ([string]::IsNullOrWhiteSpace($VenvPath)) {
    $VenvPath = Join-Path $PSScriptRoot ".venv-models"
} elseif (-not [System.IO.Path]::IsPathRooted($VenvPath)) {
    $VenvPath = Join-Path $repoRoot $VenvPath
}

$pythonLauncher = Get-Command py -ErrorAction SilentlyContinue
if (-not $pythonLauncher) {
    throw "Python Launcher for Windows (py.exe) was not found. Install Python 3.11, then retry."
}

& py -3.11 --version
if ($LASTEXITCODE -ne 0) {
    throw "Python 3.11 is required. Install it from python.org and retry."
}

New-Item -ItemType Directory -Force -Path $ModelDir | Out-Null
if (-not (Test-Path $VenvPath)) {
    & py -3.11 -m venv $VenvPath
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to create virtual environment at $VenvPath"
    }
}

$python = Join-Path $VenvPath "Scripts\python.exe"
if (-not (Test-Path $python)) {
    throw "Virtual environment Python not found: $python"
}

& $python -m pip install --upgrade pip
if ($LASTEXITCODE -ne 0) {
    throw "Failed to upgrade pip."
}

# This rover uses an AMD GPU, so the script installs CPU PyTorch and uses the
# OpenVINO CPU device rather than implying Radeon GPU acceleration.
& $python -m pip install torch torchvision --index-url https://download.pytorch.org/whl/cpu
if ($LASTEXITCODE -ne 0) {
    throw "Failed to install CPU PyTorch."
}

& $python -m pip install "ultralytics[export-openvino]" optimum-intel transformers huggingface_hub safetensors
if ($LASTEXITCODE -ne 0) {
    throw "Failed to install model download/export dependencies."
}

& $python -m pip check
if ($LASTEXITCODE -ne 0) {
    throw "The model environment has incompatible Python dependencies."
}

& $python (Join-Path $PSScriptRoot "setup_models.py") --model-dir $ModelDir
if ($LASTEXITCODE -ne 0) {
    throw "Model download, conversion, or load verification failed. See the error above."
}

Write-Host ""
Write-Host "Model assets downloaded and load-verified under: $ModelDir"
Write-Host "YOLO:      $ModelDir\yolo11n_openvino_model\yolo11n.xml (+ .bin)"
Write-Host "SegFormer: $ModelDir\segformer_b0_ade20k.xml (+ .bin)"
Write-Host "DINOv2:    $ModelDir\.torchhub\checkpoints\dinov2_vits14_pretrain.pth"
Write-Host "This verifies model loading, not rover perception correctness or motor safety."
