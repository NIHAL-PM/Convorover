"""Application entry point."""

from __future__ import annotations

import argparse
import asyncio
import logging
import os
import sys
import time
from pathlib import Path

import yaml

from .ai_layer import NavigationAI
from .control_layer import ControlLayer
from .motor_server import MotorWebSocketServer
from .perception import PerceptionPipeline
from .receiver import RoverUDPReceiver


def load_config(path: str) -> dict:
    with open(path, "r", encoding="utf-8") as handle:
        return yaml.safe_load(handle)


async def motor_loop(control: ControlLayer, ai: NavigationAI, receiver: RoverUDPReceiver,
                     perception: PerceptionPipeline, server: MotorWebSocketServer,
                     interval: float) -> None:
    latest_intent = None
    latest_perception = None

    while True:
        snapshot = receiver.snapshot()
        latest_perception = perception.infer(snapshot.frame)
        latest_intent = ai.decide(
            snapshot.frame_timestamp,
            snapshot.telemetry,
            snapshot.telemetry_timestamp,
            latest_perception,
        )
        motor_command = control.decide(latest_intent)
        await server.send(motor_command.wire_format())
        await asyncio.sleep(interval)


async def command_loop(control: ControlLayer) -> None:
    loop = asyncio.get_running_loop()
    print("Commands: arm | disarm | estop | clear-estop | quit")
    while True:
        command = await loop.run_in_executor(None, sys.stdin.readline)
        if not command:
            await asyncio.sleep(0.25)
            continue
        command = command.strip().lower()
        if command == "arm":
            print("ARMED" if control.arm() else "ARM rejected; clear emergency stop first")
        elif command == "disarm":
            control.disarm()
            print("DISARMED")
        elif command == "estop":
            control.emergency_stop()
            print("EMERGENCY STOP")
        elif command == "clear-estop":
            control.clear_emergency_stop()
            print("Emergency stop cleared; rover remains disarmed")
        elif command == "quit":
            return


async def run(config: dict) -> None:
    network = config["network"]
    timing = config["timing"]
    safety = config["safety"]
    models = config["models"]

    receiver = RoverUDPReceiver(network["udp_host"], network["udp_port"])
    receiver.start()

    perception = PerceptionPipeline(
        models.get("yolo_openvino_xml", ""),
        models.get("segformer_openvino_xml", ""),
        models.get("dino_source", "dinov2_vits14"),
    )
    try:
        perception.load()
    except RuntimeError as exc:
        logging.exception("%s", exc)

    ai = NavigationAI(
        confidence_threshold=safety["confidence_threshold"],
        frame_max_age_seconds=timing["frame_max_age_seconds"],
        telemetry_max_age_seconds=timing["telemetry_max_age_seconds"],
        perception_max_age_seconds=timing["perception_max_age_seconds"],
        low_free_ratio=safety["low_obstacle_free_ratio"],
        high_free_ratio=safety["high_obstacle_free_ratio"],
        minimum_decision_interval_seconds=timing["minimum_decision_interval_seconds"],
    )
    control = ControlLayer(
        max_pwm=safety["max_pwm"],
        max_acceleration_pwm_per_second=safety["max_acceleration_pwm_per_second"],
        max_turn_rate_pwm_per_second=safety["max_turn_rate_pwm_per_second"],
        command_duration_seconds=safety["command_duration_seconds"],
        confidence_threshold=safety["confidence_threshold"],
        forward_pwm=safety["forward_pwm"],
        turn_pwm=safety["turn_pwm"],
        reverse_pwm=safety["reverse_pwm"],
    )
    server = MotorWebSocketServer(
        network["websocket_host"],
        network["websocket_port"],
        network["websocket_path"],
    )
    await server.start()

    motor_task = asyncio.create_task(
        motor_loop(control, ai, receiver, perception, server, timing["motor_command_interval_seconds"])
    )
    command_task = asyncio.create_task(command_loop(control))
    try:
        await command_task
    finally:
        control.emergency_stop()
        await server.send("0,0")
        motor_task.cancel()
        await server.stop()
        receiver.stop()


def main() -> None:
    parser = argparse.ArgumentParser(description="Rover Windows AI and motor control")
    parser.add_argument(
        "--config",
        default=str(Path(__file__).with_name("config.yaml")),
        help="Path to YAML configuration",
    )
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")

    config = load_config(args.config)
    try:
        asyncio.run(run(config))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
