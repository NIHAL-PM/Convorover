#!/usr/bin/env bash
# setup_rover_server.sh - Campus rover server (Ubuntu 22.04, ROS 2 Humble, CPU inference)
# Safe to re-run. Run as a normal user with sudo rights (NOT as root).
set -Eeuo pipefail
trap 'echo "ERROR: line $LINENO: $BASH_COMMAND" >&2' ERR

ROVER_DIR="${ROVER_DIR:-$HOME/campus_rover}"
VENV_DIR="$ROVER_DIR/venv"
MODELS_DIR="$ROVER_DIR/models"
UDP_PORT=5005
API_PORT=8000
YOLO_IMGSZ=416
SEGFORMER_HW="${SEGFORMER_HW:-256}"        # static SegFormer input (H=W)
RUN_APT_UPGRADE="${RUN_APT_UPGRADE:-1}"    # ROS docs recommend upgrading first on 22.04

apt_get() { sudo DEBIAN_FRONTEND=noninteractive apt-get -y "$@"; }
step() { printf '\n[%s] %s\n' "$1" "$2"; }

echo "============================================================"
echo " Campus Robotaxi Server Automated Setup (Ubuntu 22.04)"
echo "============================================================"

# 0. Preflight ---------------------------------------------------------------
if [[ $EUID -eq 0 ]]; then
    echo "Run as a normal user, not root (venv/models would end up root-owned)." >&2
    exit 1
fi
# shellcheck disable=SC1091
. /etc/os-release
if [[ "${ID:-}" != "ubuntu" || "${VERSION_ID:-}" != "22.04" ]]; then
    echo "This script targets Ubuntu 22.04 (found ${PRETTY_NAME:-unknown})." >&2
    exit 1
fi
UBUNTU_CODENAME="${UBUNTU_CODENAME:-jammy}"
sudo -v

# 1. Locale & base packages ----------------------------------------------------
step "1/6" "Locale and base packages"
apt_get update
if [[ "$RUN_APT_UPGRADE" == "1" ]]; then
    apt_get upgrade
fi
apt_get install locales software-properties-common ca-certificates curl gnupg lsb-release \
    python3-pip python3-venv python3-dev build-essential git ufw \
    ffmpeg libglib2.0-0 libgomp1
sudo locale-gen en_US.UTF-8
sudo update-locale LC_ALL=en_US.UTF-8 LANG=en_US.UTF-8
export LANG=en_US.UTF-8 LC_ALL=en_US.UTF-8
sudo add-apt-repository -y universe

# 2. ROS 2 Humble --------------------------------------------------------------
if [[ ! -f /opt/ros/humble/setup.bash ]]; then
    step "2/6" "Installing ROS 2 Humble"
    sudo install -d -m 0755 /usr/share/keyrings
    # -f: fail on HTTP errors (otherwise an HTML 404 page becomes your "keyring")
    sudo curl -fsSL https://raw.githubusercontent.com/ros/rosdistro/master/ros.key \
        -o /usr/share/keyrings/ros-archive-keyring.gpg
    sudo chmod 0644 /usr/share/keyrings/ros-archive-keyring.gpg
    printf 'deb [arch=%s signed-by=/usr/share/keyrings/ros-archive-keyring.gpg] http://packages.ros.org/ros2/ubuntu %s main\n' \
        "$(dpkg --print-architecture)" "$UBUNTU_CODENAME" \
        | sudo tee /etc/apt/sources.list.d/ros2.list >/dev/null
    apt_get update
    apt_get install ros-humble-ros-base python3-colcon-common-extensions
else
    step "2/6" "ROS 2 Humble already installed, skipping"
fi
# NOTE: never `source` ROS setup scripts in this file; they break under `set -u`.
if ! grep -qxF "source /opt/ros/humble/setup.bash" "$HOME/.bashrc" 2>/dev/null; then
    echo "source /opt/ros/humble/setup.bash" >> "$HOME/.bashrc"
fi

# 3. Tailscale -----------------------------------------------------------------
if ! command -v tailscale >/dev/null 2>&1; then
    step "3/6" "Installing Tailscale"
    curl -fsSL https://tailscale.com/install.sh | sh
else
    step "3/6" "Tailscale already installed, skipping"
fi
sudo systemctl enable --now tailscaled

# 4. Python venv & dependencies ------------------------------------------------
step "4/6" "Python virtual environment in $VENV_DIR"
mkdir -p "$MODELS_DIR"
cd "$ROVER_DIR"
if [[ ! -x "$VENV_DIR/bin/python" ]]; then
    rm -rf "$VENV_DIR"
    # --system-site-packages so rclpy (apt) is importable next to pip packages
    python3 -m venv --system-site-packages "$VENV_DIR"
fi
# shellcheck disable=SC1091
source "$VENV_DIR/bin/activate"
export PIP_DISABLE_PIP_VERSION_CHECK=1

# numpy<2: ROS Humble's compiled message modules (rosidl_generator_py) are built
# against NumPy 1.x. A NumPy 2.x in the venv shadows the system one and breaks them.
# opencv<4.12: 4.12+ wheels require numpy>=2.
cat > "$ROVER_DIR/constraints.txt" <<'EOF'
numpy>=1.24,<2
opencv-python<4.12
opencv-python-headless<4.12
EOF

# setuptools 58.2.0 is the version ROS 2 Humble's colcon/ament_python expects.
python -m pip install --upgrade pip wheel "setuptools==58.2.0"
python -m pip install -c constraints.txt "numpy>=1.24,<2"
# CPU-only torch. numpy is already satisfied, so nothing is pulled from this index.
python -m pip install -c constraints.txt torch torchvision \
    --index-url https://download.pytorch.org/whl/cpu
python -m pip install -c constraints.txt \
    ultralytics openvino transformers pillow numpy scipy av \
    fastapi "uvicorn[standard]" websockets python-multipart requests \
    "opencv-python-headless<4.12"
# ultralytics depends on the GUI opencv-python, which collides with headless and needs libGL.
python -m pip uninstall -y opencv-python opencv-contrib-python || true
python -m pip install --force-reinstall --no-deps -c constraints.txt "opencv-python-headless<4.12"
python -c "import numpy, cv2; assert numpy.__version__.startswith('1.'), numpy.__version__; print('numpy', numpy.__version__, 'cv2', cv2.__version__)"
python -m pip check || echo "WARNING: pip check reported conflicts (see above)"

# 5. Models --------------------------------------------------------------------
step "5/6" "YOLO11n -> OpenVINO, SegFormer-B0 -> OpenVINO, DINOv2-Small cache"
cd "$MODELS_DIR"
yolo settings sync=False >/dev/null 2>&1 || true
if [[ ! -f yolo11n_openvino_model/yolo11n.xml ]]; then
    rm -rf yolo11n_openvino_model
    yolo export model=yolo11n.pt format=openvino imgsz="$YOLO_IMGSZ" half=False
fi

MODELS_DIR="$MODELS_DIR" SEG_HW="$SEGFORMER_HW" python - <<'PY'
import os, pathlib, torch, openvino as ov
from transformers import AutoImageProcessor, AutoModel, SegformerForSemanticSegmentation

models = pathlib.Path(os.environ["MODELS_DIR"])
hw = int(os.environ["SEG_HW"])
core = ov.Core()

# --- SegFormer-B0 (ADE20K) -> OpenVINO IR ---
seg_name = "nvidia/segformer-b0-finetuned-ade-512-512"
xml = models / "segformer_b0_ade20k.xml"
AutoImageProcessor.from_pretrained(seg_name)
pt_seg = SegformerForSemanticSegmentation.from_pretrained(seg_name).eval()
example = torch.randn(1, 3, hw, hw)

class LogitsOnly(torch.nn.Module):          # trace a plain tensor, not a ModelOutput
    def __init__(self, m):
        super().__init__(); self.m = m
    def forward(self, x):
        return self.m(pixel_values=x).logits

if not (xml.exists() and xml.with_suffix(".bin").exists()):
    with torch.no_grad():
        ov_seg = ov.convert_model(LogitsOnly(pt_seg).eval(), example_input=example)
    ov.save_model(ov_seg, str(xml))
out = core.compile_model(str(xml), "CPU")(example.numpy())[0]
print("SegFormer IR OK, output", out.shape)

# --- YOLO IR smoke test ---
yxml = models / "yolo11n_openvino_model" / "yolo11n.xml"
core.compile_model(str(yxml), "CPU")
print("YOLO IR compiles on CPU")

# --- DINOv2-Small: HF cache (primary) + torch.hub cache (dinov2_vits14) ---
AutoImageProcessor.from_pretrained("facebook/dinov2-small")
AutoModel.from_pretrained("facebook/dinov2-small")
torch.hub.load("facebookresearch/dinov2", "dinov2_vits14", trust_repo=True, skip_validation=True)
print("DINOv2-Small cached (HF + torch.hub)")
PY

# 6. Kernel buffers & firewall -------------------------------------------------
step "6/6" "UDP receive buffers and UFW"
# rmem_max is only a CAP; rmem_default is what sockets get without setsockopt(SO_RCVBUF).
sudo tee /etc/sysctl.d/99-rover-udp.conf >/dev/null <<'EOF'
net.core.rmem_max = 4194304
net.core.rmem_default = 1048576
EOF
sudo sysctl -q -p /etc/sysctl.d/99-rover-udp.conf

UFW_STATUS="$(sudo ufw status)"   # capture first: `ufw | grep -q` + pipefail can false-fail (SIGPIPE)
if [[ "$UFW_STATUS" == *"Status: active"* ]]; then
    sudo ufw allow in on tailscale0 to any port "$UDP_PORT" proto udp comment 'rover sensor UDP'
    sudo ufw allow in on tailscale0 to any port "$API_PORT" proto tcp comment 'rover API'
else
    echo "UFW is inactive: rules not added. Before enabling: sudo ufw allow OpenSSH && sudo ufw enable"
    echo "Then re-run this script (or add the two tailscale0 rules by hand)."
fi

echo "============================================================"
echo " Setup Complete! Next manual steps:"
echo "   1. Authenticate Tailscale:  sudo tailscale up"
echo "   2. Funnel (needs HTTPS + Funnel enabled in the admin console / ACL):"
echo "        sudo tailscale funnel --bg $API_PORT"
echo "   3. Activate env:            source $VENV_DIR/bin/activate"
echo "   4. With ROS:                source /opt/ros/humble/setup.bash  (after activating venv)"
echo "   5. Verify:                  bash verify_rover_server.sh"
echo "============================================================"
