# Rover AI and Control Layer (`cntrl`)

This directory contains the Windows-native bridge between the existing UDP H.264/telemetry receiver and an ESP32 motor controller.

## Repository findings

- The actual location in this repository is the root `/workspaces/Convorover`; no `campus_rover` directory exists.
- The existing UDP/telemetry implementation is [udp_sensor_receiver.py](../../../../udp_sensor_receiver.py).
- Its protocol is H.264 video and JSON telemetry on UDP port `5005`, packet types `0x01` and `0x02`.
- Model assets are not checked into this repository. Run the Windows setup script below to download and verify them on the Windows machine.
- This workspace is GitHub Codespaces, not the user's Windows or WSL filesystem. The model setup script must be run on Windows.

## Safety

1. The application starts disarmed and will send `0,0`.
2. Enter `arm` only after the ESP32, wiring, watchdog, and restrained rover have been verified.
3. `estop` permanently prevents automatic re-arming until `clear-estop`; clearing does not arm.
4. Missing/stale frame, telemetry, or perception data produces a stop intent.
5. Software stop is not a physical guarantee. Keep an accessible power cutoff and the ESP32 500 ms watchdog active.
6. Autonomous movement is not enabled by default. Model loading is fail-safe: missing or unconfigured perception data cannot produce movement.

## Installation on Windows 11 PowerShell

From the repository root, install the app dependencies in the app's Python 3.11 environment:

```powershell
py -3.11 -m venv .venv
.\.venv\Scripts\Activate.ps1
python -m pip install --upgrade pip
python -m pip install -r aibrain\controllayer\cntrl\requirements.txt
```

### Download and verify model assets

Run this from the repository root in Windows PowerShell:

```powershell
Set-ExecutionPolicy -Scope Process Bypass
.\aibrain\controllayer\cntrl\setup_models.ps1
```

The script creates an isolated `.venv-models`, installs CPU PyTorch and the export tools, then downloads and checks:

- `models\yolo11n_openvino_model\yolo11n.xml` and `yolo11n.bin`, exported from Ultralytics' pretrained `yolo11n.pt`.
- `models\segformer_b0_ade20k.xml` and `segformer_b0_ade20k.bin`, exported from Hugging Face model `nvidia/segformer-b0-finetuned-ade-512-512`.
- The official `dinov2_vits14` checkpoint in `models\.torchhub\checkpoints`.

The script runs OpenVINO CPU compilation and zero-input execution for both OpenVINO models, and loads DINOv2 with its pretrained weights. Any missing download, export, or load check exits with an error. It does not delete existing model files; if it finds an incomplete or conflicting export, move those files aside before rerunning.

All three models and conversion dependencies are downloaded from the internet. This setup targets CPU inference. The AMD Radeon RX 6500M is not an OpenVINO-supported GPU target; no AMD GPU acceleration is claimed.

The perception module loads both OpenVINO models and local pretrained DINOv2-Small, runs YOLO detection and SegFormer ADE20K segmentation on each frame, and exposes DINOv2's normalized CLS embedding as a visual feature only. Missing assets or inference errors fail explicitly rather than producing synthetic perception results. The deterministic traversability estimate is based on configurable ADE20K floor, road, and sidewalk classes; validate and tune it against representative rover-camera data before any movement. Model load checks do not establish perception accuracy, obstacle recall, or safe autonomous navigation. Review upstream model licenses and terms before deployment.

## Configuration

Edit [config.yaml](config.yaml). Use environment variables outside source code for Wi-Fi or network secrets. The Windows LAN IP is discovered with:

```powershell
Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike "127.*" }
```

Set the ESP32 `WS_URL` to an address from that command, for example:

```text
ws://192.168.1.25:8000/ws/motor
```

Do not hardcode the address in source or firmware credentials.

## Run

```powershell
python -m cntrl.main --config aibrain\controllayer\cntrl\config.yaml
```

If running from the `cntrl` parent:

```powershell
cd aibrain\controllayer
python -m cntrl.main --config cntrl\config.yaml
```

Start with:

```text
disarm
quit
```

Only after staged validation enter `arm`. Available stdin commands are `arm`, `disarm`, `estop`, `clear-estop`, and `quit`.

## Receiver interface

`RoverUDPReceiver.snapshot()` returns frame, frame timestamp, telemetry, and telemetry timestamp. A bounded three-frame queue prevents decoding from increasing inference latency. The UDP receiver remains the sole H.264/telemetry source.

## Motor protocol

- Server: TCP `8000`, path `/ws/motor`
- ESP32: WebSocket client
- Payload: plain text exactly `left,right`
- Valid range: `-200..200`
- Active commands should be sent approximately every `100 ms`
- Stop payload: `0,0`
- Unexpected paths are rejected.
- Reconnection does not arm or move the rover.

## Firmware safety requirements

The supplied [espcode.ino](../../../../espcode.ino) has not been changed by the model setup work. Before hardware use:

1. Replace `String.toInt()` with strict parsing of exactly two fully parsed integer fields.
2. Reject malformed text and do not refresh the 500 ms watchdog on malformed input.
3. Keep rejecting out-of-range values consistently with the Windows controller.
4. Stop motors on Wi-Fi/WebSocket loss and after watchdog timeout.
5. Add an explicit arm/disarm state compatible with the controller.
6. Treat the watchdog as last-resort protection, not the sole safety mechanism.
7. Rotate the Wi-Fi credentials currently embedded in the sketch and keep replacements out of source control.

## Staged hardware validation

1. Disconnect motors or restrain the rover and an accessible power cutoff.
2. Start the Windows server and verify the ESP32 connects to `/ws/motor`.
3. Observe that only `0,0` is sent.
4. Verify `arm`, `estop`, reconnect-disarmed, and clean-shutdown behavior.
5. Restrict the rover, then test low PWM direction commands.
6. Repeat stop tests after connection loss and application exit.
7. Do not run autonomous driving until each step passes.

## Tests

```powershell
python -m unittest discover -s aibrain\controllayer\cntrl\tests -t aibrain\controllayer
```
