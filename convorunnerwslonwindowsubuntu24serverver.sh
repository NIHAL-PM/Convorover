
#!/usr/bin/env bash
# setup_rover_server.sh
# Campus Rover Server - Ubuntu 24.04 LTS / ROS 2 Jazzy
# CPU inference: YOLO11n, SegFormer-B0, DINOv2-Small
#
# Run as a normal user with sudo rights, NOT as root.
# Safe to re-run. Existing model files and venv are preserved.

set -Eeuo pipefail
trap 'echo "ERROR: line $LINENO: $BASH_COMMAND" >&2' ERR

ROVER_DIR="${ROVER_DIR:-$HOME/campus_rover}"
VENV_DIR="$ROVER_DIR/venv"
MODELS_DIR="$ROVER_DIR/models"

ROS_DISTRO="jazzy"
UBUNTU_CODENAME="noble"

UDP_PORT=5005
API_PORT=8000

YOLO_IMGSZ=416
SEGFORMER_HW="${SEGFORMER_HW:-256}"
RUN_APT_UPGRADE="${RUN_APT_UPGRADE:-1}"

apt_get() {
    sudo DEBIAN_FRONTEND=noninteractive apt-get -y "$@"
}

step() {
    printf '\n[%s] %s\n' "$1" "$2"
}

echo "============================================================"
echo " Campus Rover Server Setup"
echo " Ubuntu 24.04 / ROS 2 Jazzy / CPU inference"
echo "============================================================"

# 0. Preflight ---------------------------------------------------------------

if [[ $EUID -eq 0 ]]; then
    echo "Run as a normal user, not root." >&2
    exit 1
fi

. /etc/os-release

if [[ "${ID:-}" != "ubuntu" ||
      "${VERSION_ID:-}" != "24.04" ]]; then
    echo "This script targets Ubuntu 24.04." >&2
    echo "Found: ${PRETTY_NAME:-unknown}" >&2
    exit 1
fi

if [[ "$(dpkg --print-architecture)" != "amd64" ]]; then
    echo "This script currently targets amd64/x86_64." >&2
    exit 1
fi

sudo -v

# 1. Locale and base packages -----------------------------------------------

step "1/6" "Locale and base packages"

apt_get update

if [[ "$RUN_APT_UPGRADE" == "1" ]]; then
    apt_get upgrade
fi

apt_get install \
    locales \
    software-properties-common \
    ca-certificates \
    curl \
    gnupg \
    lsb-release \
    python3-pip \
    python3-venv \
    python3-dev \
    build-essential \
    git \
    ufw \
    ffmpeg \
    libglib2.0-0 \
    libgomp1 \
    libgl1 \
    libsm6 \
    libxext6 \
    libxrender1

sudo locale-gen en_US.UTF-8

sudo update-locale \
    LC_ALL=en_US.UTF-8 \
    LANG=en_US.UTF-8

export LANG=en_US.UTF-8
export LC_ALL=en_US.UTF-8

sudo add-apt-repository -y universe

# 2. ROS 2 Jazzy -------------------------------------------------------------

step "2/6" "Installing ROS 2 Jazzy"

sudo install -d -m 0755 /usr/share/keyrings

sudo curl -fsSL \
    https://raw.githubusercontent.com/ros/rosdistro/master/ros.key \
    -o /usr/share/keyrings/ros-archive-keyring.gpg

sudo chmod 0644 /usr/share/keyrings/ros-archive-keyring.gpg

printf \
    'deb [arch=%s signed-by=/usr/share/keyrings/ros-archive-keyring.gpg] http://packages.ros.org/ros2/ubuntu %s main\n' \
    "$(dpkg --print-architecture)" \
    "$UBUNTU_CODENAME" \
    | sudo tee /etc/apt/sources.list.d/ros2.list >/dev/null

apt_get update

if [[ ! -f "/opt/ros/$ROS_DISTRO/setup.bash" ]]; then
    apt_get install \
        "ros-$ROS_DISTRO-ros-base" \
        python3-colcon-common-extensions
else
    echo "ROS 2 Jazzy already installed."
    apt_get install python3-colcon-common-extensions
fi

# Do not source ROS here. Its setup script can conflict with set -u.
ROS_SETUP="source /opt/ros/$ROS_DISTRO/setup.bash"

if ! grep -qxF "$ROS_SETUP" "$HOME/.bashrc" 2>/dev/null; then
    echo "$ROS_SETUP" >> "$HOME/.bashrc"
fi

# 3. Tailscale ---------------------------------------------------------------

if ! command -v tailscale >/dev/null 2>&1; then
    step "3/6" "Installing Tailscale"
    curl -fsSL https://tailscale.com/install.sh | sh
else
    step "3/6" "Tailscale already installed"
fi

sudo systemctl enable --now tailscaled

# 4. Python virtual environment and dependencies ----------------------------

step "4/6" "Python virtual environment"

mkdir -p "$MODELS_DIR"
cd "$ROVER_DIR"

# Ubuntu 24.04 uses Python 3.12.
# ROS 2 Jazzy's apt-installed Python modules are made visible
# through --system-site-packages.

if [[ ! -x "$VENV_DIR/bin/python" ]]; then
    python3 -m venv --system-site-packages "$VENV_DIR"
fi

# shellcheck disable=SC1091
source "$VENV_DIR/bin/activate"

export PIP_DISABLE_PIP_VERSION_CHECK=1

# NumPy 1.x is retained for compatibility with ROS Python modules.
# OpenCV 4.11 supports NumPy 1.x and Python 3.12.

cat > "$ROVER_DIR/constraints.txt" <<'EOF'
numpy>=1.26,<2
opencv-python<4.12
opencv-python-headless<4.12
EOF

python -m pip install --upgrade pip wheel setuptools

python -m pip install \
    -c constraints.txt \
    "numpy>=1.26,<2"

# CPU-only PyTorch.
python -m pip install \
    -c constraints.txt \
    torch torchvision \
    --index-url https://download.pytorch.org/whl/cpu

python -m pip install \
    -c constraints.txt \
    ultralytics \
    openvino \
    transformers \
    pillow \
    scipy \
    av \
    fastapi \
    "uvicorn[standard]" \
    websockets \
    python-multipart \
    requests \
    "opencv-python-headless<4.12"

# Ultralytics installs GUI OpenCV as a dependency.
# Remove it so only headless OpenCV remains.

python -m pip uninstall -y \
    opencv-python \
    opencv-contrib-python || true

python -m pip install \
    --force-reinstall \
    --no-deps \
    -c constraints.txt \
    "opencv-python-headless<4.12"

python - <<'PY'
import sys
import numpy
import cv2
import torch
import openvino

print("Python:", sys.version)
print("NumPy:", numpy.__version__)
print("OpenCV:", cv2.__version__)
print("PyTorch:", torch.__version__)
print("OpenVINO:", openvino.__version__)

assert numpy.__version__.startswith("1."), \
    "Expected NumPy 1.x"

assert not torch.cuda.is_available(), \
    "Unexpected CUDA availability in CPU setup"

print("Python dependency smoke test passed.")
PY

python -m pip check || \
    echo "WARNING: pip check reported dependency conflicts."

# Verify ROS Python modules are importable from the venv.

python - <<'PY'
import rclpy
print("ROS 2 Python module:", rclpy.__file__)
print("ROS Python import successful.")
PY

# 5. Models ------------------------------------------------------------------

step "5/6" "YOLO11n, SegFormer-B0, DINOv2-Small"

cd "$MODELS_DIR"

yolo settings sync=False >/dev/null 2>&1 || true

# YOLO11n -> OpenVINO IR

if [[ ! -f yolo11n_openvino_model/yolo11n.xml ]]; then
    rm -rf yolo11n_openvino_model

    yolo export \
        model=yolo11n.pt \
        format=openvino \
        imgsz="$YOLO_IMGSZ" \
        half=False
fi

# SegFormer-B0 -> OpenVINO IR
# DINOv2-Small -> Hugging Face and torch.hub caches

MODELS_DIR="$MODELS_DIR" \
SEG_HW="$SEGFORMER_HW" \
python - <<'PY'
import os
import pathlib

import numpy as np
import torch
import openvino as ov

from transformers import (
    AutoImageProcessor,
    AutoModel,
    SegformerForSemanticSegmentation,
)

models = pathlib.Path(os.environ["MODELS_DIR"])
hw = int(os.environ["SEG_HW"])

core = ov.Core()

# --- SegFormer-B0 (ADE20K) ---

seg_name = "nvidia/segformer-b0-finetuned-ade-512-512"

xml = models / "segformer_b0_ade20k.xml"
bin_file = xml.with_suffix(".bin")

AutoImageProcessor.from_pretrained(seg_name)

if not (xml.exists() and bin_file.exists()):
    pt_seg = SegformerForSemanticSegmentation.from_pretrained(
        seg_name
    ).eval()

    example = torch.randn(1, 3, hw, hw)

    class LogitsOnly(torch.nn.Module):
        def __init__(self, model):
            super().__init__()
            self.model = model

        def forward(self, x):
            return self.model(pixel_values=x).logits

    with torch.no_grad():
        ov_seg = ov.convert_model(
            LogitsOnly(pt_seg),
            example_input=example,
        )

    ov.save_model(ov_seg, str(xml))

compiled_seg = core.compile_model(str(xml), "CPU")

out = compiled_seg(
    np.random.randn(1, 3, hw, hw).astype(np.float32)
)[0]

print("SegFormer IR OK:", out.shape)

# --- YOLO11n IR smoke test ---

yxml = models / "yolo11n_openvino_model" / "yolo11n.xml"

core.compile_model(str(yxml), "CPU")

print("YOLO11n IR compiles on CPU")

# --- DINOv2-Small ---

AutoImageProcessor.from_pretrained("facebook/dinov2-small")

AutoModel.from_pretrained("facebook/dinov2-small")

torch.hub.load(
    "facebookresearch/dinov2",
    "dinov2_vits14",
    trust_repo=True,
    skip_validation=True,
)

print("DINOv2-Small cached.")
PY

# 6. Kernel buffers and firewall ---------------------------------------------

step "6/6" "UDP receive buffers and UFW"

sudo tee /etc/sysctl.d/99-rover-udp.conf >/dev/null <<'EOF'
net.core.rmem_max = 4194304
net.core.rmem_default = 1048576
EOF

sudo sysctl -q -p /etc/sysctl.d/99-rover-udp.conf

UFW_STATUS="$(sudo ufw status)"

if [[ "$UFW_STATUS" == *"Status: active"* ]]; then
    sudo ufw allow in on tailscale0 \
        to any port "$UDP_PORT" proto udp \
        comment 'rover sensor UDP'

    sudo ufw allow in on tailscale0 \
        to any port "$API_PORT" proto tcp \
        comment 'rover API'
else
    echo "UFW is inactive: rules were not added."
    echo "Before enabling UFW, allow SSH if required:"
    echo "  sudo ufw allow OpenSSH"
    echo "  sudo ufw enable"
    echo "Then re-run this script."
fi

echo "============================================================"
echo " Setup Complete!"
echo "============================================================"
echo
echo "Next steps:"
echo
echo "1. Authenticate Tailscale:"
echo "   sudo tailscale up"
echo
echo "2. Activate Python environment:"
echo "   source $VENV_DIR/bin/activate"
echo
echo "3. Source ROS 2 Jazzy:"
echo "   source /opt/ros/jazzy/setup.bash"
echo
echo "4. Verify setup:"
echo "   bash verify_rover_server.sh"
echo
echo "5. Start your rover API server on port $API_PORT."
echo
echo "============================================================"
