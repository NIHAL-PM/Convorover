#!/usr/bin/env bash
# verify_rover_server.sh - post-install checks. Read-only; prints [ OK ] / [FAIL].
set -uo pipefail
ROVER_DIR="${ROVER_DIR:-$HOME/campus_rover}"
VENV="$ROVER_DIR/venv"
MODELS="$ROVER_DIR/models"
FAILS=0

check() { # check "description" cmd...
    local d="$1"; shift
    if "$@" >/dev/null 2>&1; then printf '  [ OK ] %s\n' "$d"; else printf '  [FAIL] %s\n' "$d"; FAILS=$((FAILS+1)); fi
}
pyv() { "$VENV/bin/python" - "$@"; }
sec() { printf '\n== %s ==\n' "$1"; }

sec "1. Base system"
check "en_US.UTF-8 locale"            bash -c 'locale -a | grep -qi "^en_US.utf-\?8$"'
check "universe enabled"              bash -c 'grep -rqs "^deb .* universe" /etc/apt/sources.list /etc/apt/sources.list.d/'
check "ffmpeg/ffprobe present"        bash -c 'ffmpeg -version && ffprobe -version'
check "sysctl file exists"            test -f /etc/sysctl.d/99-rover-udp.conf
check "no duplicate bashrc ROS line"  bash -c '[ "$(grep -cxF "source /opt/ros/humble/setup.bash" ~/.bashrc)" = 1 ]'

sec "2. ROS 2 Humble"
check "ROS apt source is packages.ros.org" bash -c 'grep -q "packages.ros.org/ros2/ubuntu jammy" /etc/apt/sources.list.d/ros2.list'
check "keyring is non-empty"          test -s /usr/share/keyrings/ros-archive-keyring.gpg
check "ros2 CLI"                      bash -c 'set +u; source /opt/ros/humble/setup.bash; ros2 pkg list'
check "colcon"                        colcon --help

sec "3. Venv + ROS/NumPy ABI"
check "venv exists"                   test -x "$VENV/bin/python"
check "numpy is 1.x"                  pyv <<'PY'
import numpy; assert numpy.__version__.startswith("1."), numpy.__version__
PY
check "only headless OpenCV installed" bash -c "! '$VENV/bin/python' -m pip show opencv-python"
check "cv2 imports (no libGL)"        pyv <<'PY'
import cv2; print(cv2.__version__)
PY
check "rclpy + numpy-backed msg (venv + ROS)" bash -c "set +u; source '$VENV/bin/activate'; source /opt/ros/humble/setup.bash; python -c 'import rclpy; from sensor_msgs.msg import CameraInfo; CameraInfo()'"
check "pip check"                     "$VENV/bin/python" -m pip check
check "torch is CPU build"            pyv <<'PY'
import torch; assert not torch.cuda.is_available() and torch.version.cuda is None
PY
check "core imports"                  pyv <<'PY'
import av, scipy, fastapi, uvicorn, websockets, ultralytics, transformers, openvino
PY
check "PyAV H.264 decode round-trip"  bash -c "
  ffmpeg -loglevel error -y -f lavfi -i testsrc=duration=1:size=320x240:rate=15 -c:v libx264 -f h264 /tmp/rover_t.h264 &&
  '$VENV/bin/python' -c \"import av; c=av.open('/tmp/rover_t.h264'); n=sum(1 for _ in c.decode(video=0)); assert n>=10, n\""

sec "4. Models"
check "YOLO11n IR files"              test -f "$MODELS/yolo11n_openvino_model/yolo11n.xml" -a -f "$MODELS/yolo11n_openvino_model/yolo11n.bin"
check "SegFormer IR files"            test -f "$MODELS/segformer_b0_ade20k.xml" -a -f "$MODELS/segformer_b0_ade20k.bin"
check "OpenVINO CPU device"           pyv <<'PY'
import openvino as ov; assert "CPU" in ov.Core().available_devices
PY
check "IRs compile (offline)"         bash -c "HF_HUB_OFFLINE=1 '$VENV/bin/python' - <<PY
import openvino as ov
c = ov.Core()
c.compile_model('$MODELS/yolo11n_openvino_model/yolo11n.xml', 'CPU')
c.compile_model('$MODELS/segformer_b0_ade20k.xml', 'CPU')
PY"
check "DINOv2-Small loads offline (HF)"  bash -c "HF_HUB_OFFLINE=1 '$VENV/bin/python' -c \"from transformers import AutoModel; AutoModel.from_pretrained('facebook/dinov2-small')\""
check "DINOv2 hub cache present"      bash -c 'ls ~/.cache/torch/hub/checkpoints/dinov2_vits14_pretrain.pth && ls -d ~/.cache/torch/hub/facebookresearch_dinov2_main'

sec "5. Network"
check "rmem_max >= 4194304"           bash -c '[ "$(sysctl -n net.core.rmem_max)" -ge 4194304 ]'
check "tailscaled running"            systemctl is-active tailscaled
check "tailscale logged in"           bash -c 'tailscale status --json | grep -q "\"BackendState\": *\"Running\""'
echo "  ufw:";            sudo ufw status | sed 's/^/    /'
echo "  tailscale:";      tailscale status 2>&1 | head -8 | sed 's/^/    /'
echo "  funnel:";         tailscale funnel status 2>&1 | sed 's/^/    /'
echo "  Phone path (run after the phone joins the tailnet):  tailscale ping <phone-name>"
echo "    -> 'via DERP(...)' = relayed (higher latency); 'direct' = peer-to-peer"
echo "  UDP listener check (while your receiver runs):       ss -lunp | grep :5005"
echo "  Fake sensor packet from another tailnet device:      echo hi | nc -u -w1 <server-tailscale-ip> 5005"

printf '\n%s failure(s)\n' "$FAILS"
exit $((FAILS > 0))
