#!/usr/bin/env python3
"""Capture real Shutterlink screenshots on a booted Android emulator.

Prerequisites:
  * A debug APK at app/build/outputs/apk/debug/app-debug.apk (./gradlew :app:assembleDebug)
  * A booted emulator/device visible to adb (an emulator image that supports `adb root`,
    e.g. the google_apis arm64 API 36 AVD used for README captures)
  * rsvg-convert and sips (to generate demo camera fixtures via scripts/demo/mock_servers.py)

The script starts the local mock LUMIX + Immich servers, wires adb reverse ports,
walks the real app flows (Immich setup, manual-IP connect, gallery, preview, paging),
and writes docs/screenshots/*.png.
"""

from __future__ import annotations

import argparse
import os
import shutil
import socket
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PACKAGE = "net.cheeseverse.shutterlink"
ACTIVITY = f"{PACKAGE}/.MainActivity"
DEMO_API_KEY = "demo-immich-key"
SCREENSHOT_DIR = ROOT / "docs" / "screenshots"


def find_adb() -> str:
    candidates = [
        os.environ.get("ANDROID_HOME"),
        os.environ.get("ANDROID_SDK_ROOT"),
        str(Path.home() / "Android" / "Sdk"),
        str(Path.home() / "Library" / "Android" / "sdk"),
    ]
    for base in candidates:
        if base:
            path = Path(base) / "platform-tools" / "adb"
            if path.exists():
                return str(path)
    found = shutil.which("adb")
    if found:
        return found
    raise SystemExit("adb not found. Set ANDROID_HOME or install platform-tools.")


def wait_port(port: int, timeout: float = 15.0) -> None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=0.4):
                return
        except OSError:
            time.sleep(0.2)
    raise RuntimeError(f"Mock server port {port} did not open")


class Device:
    def __init__(self, adb: str) -> None:
        self.adb = adb

    def run(self, *args: str, check: bool = True, timeout: float = 30) -> str:
        proc = subprocess.run(
            [self.adb, *args],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=timeout,
        )
        out = proc.stdout.decode("utf-8", errors="replace")
        if check and proc.returncode != 0:
            err = proc.stderr.decode("utf-8", errors="replace").strip()
            raise RuntimeError(f"adb {' '.join(args)} failed: {err or out.strip()}")
        return out

    def shell(self, *args: str, check: bool = True) -> str:
        return self.run("shell", *args, check=check)

    def tap(self, x: float, y: float) -> None:
        self.shell("input", "tap", str(int(x)), str(int(y)))

    def keyevent(self, code: int) -> None:
        self.shell("input", "keyevent", str(code))

    def type_text(self, text: str) -> None:
        # Spaces must be escaped for `input text`.
        self.shell("input", "text", text.replace(" ", "%s"))

    def dump(self) -> ET.Element:
        last_error: Exception | None = None
        for _ in range(6):
            try:
                self.shell("uiautomator", "dump", "/sdcard/ui.xml", check=False)
                xml = self.run("exec-out", "cat", "/sdcard/ui.xml")
                if xml.strip().startswith("<?xml"):
                    return ET.fromstring(xml)
            except Exception as exc:  # noqa: BLE001
                last_error = exc
            time.sleep(0.5)
        raise RuntimeError(f"Could not read UI hierarchy: {last_error}")

    @staticmethod
    def nodes(root: ET.Element) -> list[ET.Element]:
        return list(root.iter("node"))

    @staticmethod
    def center(node: ET.Element) -> tuple[float, float]:
        bounds = node.get("bounds", "")
        try:
            left_top, right_bottom = bounds.split("][")
            left, top = left_top.strip("[").split(",")
            right, bottom = right_bottom.strip("]").split(",")
            return (int(left) + int(right)) / 2, (int(top) + int(bottom)) / 2
        except Exception as exc:  # noqa: BLE001
            raise RuntimeError(f"Bad bounds {bounds!r}") from exc

    def find_text(self, text: str, *, exact: bool = True, contains: bool = False) -> list[ET.Element]:
        root = self.dump()
        found = []
        for node in self.nodes(root):
            value = node.get("text", "")
            if exact and value == text:
                found.append(node)
            elif contains and text in value:
                found.append(node)
        return found

    def wait_text(
        self,
        text: str,
        *,
        exact: bool = True,
        contains: bool = False,
        timeout: float = 15.0,
    ) -> ET.Element:
        deadline = time.time() + timeout
        while time.time() < deadline:
            matches = self.find_text(text, exact=exact, contains=contains)
            if matches:
                return matches[0]
            time.sleep(0.5)
        raise RuntimeError(f"Timed out waiting for text: {text!r}")

    def tap_text(self, text: str, *, contains: bool = False, pick_lowest: bool = False) -> None:
        matches = self.find_text(text, exact=not contains, contains=contains)
        if not matches:
            raise RuntimeError(f"Text not found: {text!r}")
        node = max(matches, key=lambda n: self.center(n)[1]) if pick_lowest else matches[0]
        x, y = self.center(node)
        self.tap(x, y)

    def tap_nav(self, label: str) -> None:
        self.tap_text(label, pick_lowest=True)
        time.sleep(0.8)

    def edit_fields(self) -> list[ET.Element]:
        return [
            n
            for n in self.nodes(self.dump())
            if n.get("class", "").endswith("EditText")
        ]

    def fill_field(self, field: ET.Element, value: str) -> None:
        x, y = self.center(field)
        self.tap(x, y)
        time.sleep(0.8)
        # Wake the IME and discard a sentinel so the first real character is not lost.
        self.type_text("x")
        time.sleep(0.4)
        self.keyevent(67)
        time.sleep(0.2)
        self.type_text(value)
        time.sleep(0.6)

    def hide_keyboard(self) -> None:
        for _ in range(3):
            shown = self.shell("dumpsys", "input_method", check=False)
            if "mInputShown=true" not in shown:
                return
            self.keyevent(4)
            time.sleep(0.5)

    def wait_idle(self, seconds: float = 1.2) -> None:
        time.sleep(seconds)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--apk",
        default=str(ROOT / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"),
    )
    args = parser.parse_args()

    apk = Path(args.apk)
    if not apk.is_file():
        print(f"APK not found: {apk}\nRun: ./gradlew :app:assembleDebug", file=sys.stderr)
        return 1

    adb = find_adb()
    dev = Device(adb)
    devices = [line for line in dev.run("devices").splitlines()[1:] if "\tdevice" in line]
    if not devices:
        print("No booted emulator/device found. Start one and retry.", file=sys.stderr)
        return 1

    mock_cmd = [
        sys.executable,
        str(ROOT / "scripts" / "demo" / "mock_servers.py"),
        "--cam-port",
        "8080",
        "--upnp-port",
        "60607",
        "--media-port",
        "50002",
        "--immich-port",
        "2283",
    ]
    mock = subprocess.Popen(mock_cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    try:
        for port in (8080, 60607, 50002, 2283):
            wait_port(port)

        # Port 80 needs root adbd on an emulator google_apis image.
        dev.run("root", check=False)
        time.sleep(2)
        dev.run("wait-for-device")
        for device_port, host_port in ((80, 8080), (60606, 60607), (50001, 50002), (2283, 2283)):
            dev.run("reverse", f"tcp:{device_port}", f"tcp:{host_port}")

        dev.run("install", "-r", str(apk))
        dev.shell("pm", "clear", PACKAGE, check=False)
        dev.shell("am", "start", "-n", ACTIVITY)
        time.sleep(3)

        SCREENSHOT_DIR.mkdir(parents=True, exist_ok=True)

        def shot(name: str) -> Path:
            dev.wait_idle(0.8)
            path = SCREENSHOT_DIR / name
            data = subprocess.run(
                [adb, "exec-out", "screencap", "-p"],
                stdout=subprocess.PIPE,
                check=True,
            ).stdout
            path.write_bytes(data)
            print(f"captured {path.relative_to(ROOT)} ({len(data) // 1024} KB)")
            return path

        # 1. Onboarding / disconnected Home.
        dev.wait_text("GX85-ready Wi-Fi transfer", exact=False, contains=True)
        shot("home-connect.png")

        # 2. Settings: configure Immich against the local mock and save.
        dev.tap_nav("Settings")
        dev.wait_text("Immich", exact=True)
        fields = dev.edit_fields()
        if len(fields) < 2:
            raise RuntimeError(f"Expected URL and API key fields, found {len(fields)}")
        dev.fill_field(fields[0], "http://127.0.0.1:2283")
        dev.hide_keyboard()
        fields = dev.edit_fields()
        dev.fill_field(fields[1], DEMO_API_KEY)
        dev.hide_keyboard()
        dev.tap_text("Test & save connection")
        dev.wait_text("Settings saved", exact=False, contains=True, timeout=12)
        dev.wait_idle(1.0)
        shot("settings.png")

        # 3. Home: manual IP connect, collapse the IP field, capture connected state.
        dev.tap_nav("Home")
        dev.tap_text("Connect by IP instead")
        dev.wait_idle(0.6)
        fields = dev.edit_fields()
        if not fields:
            raise RuntimeError("Camera IP field did not appear")
        dev.fill_field(fields[0], "127.0.0.1")
        dev.hide_keyboard()
        dev.tap_text("Connect")
        dev.wait_text("Connected", exact=True, timeout=20)
        hide_ip = dev.find_text("Hide camera IP")
        if hide_ip:
            dev.tap_text("Hide camera IP")
        dev.wait_idle(1.0)
        shot("home-connected.png")

        # 4. Gallery: first page with real thumbnails loaded from the mock camera.
        dev.tap_text("Open gallery")
        dev.wait_text("Page 1 of 2", exact=True, timeout=20)
        dev.wait_idle(4.0)
        shot("gallery.png")

        # 5. Preview sheet for the first photo.
        first_title = dev.find_text("P1000421.JPG")
        if not first_title:
            raise RuntimeError("First gallery item P1000421.JPG not found")
        title_x, title_y = dev.center(first_title[0])
        dev.tap(title_x, max(300, title_y - 190))
        dev.wait_text("Download", exact=True, timeout=10)
        dev.wait_idle(2.5)
        shot("preview.png")

        # Close the preview sheet, then flip to the older page.
        dev.tap_text("Close")
        dev.wait_idle(0.8)
        dev.tap_text("Older")
        dev.wait_text("Page 2 of 2", exact=True, timeout=15)
        dev.wait_idle(3.0)
        shot("gallery-older.png")
        return 0
    finally:
        mock.terminate()
        try:
            mock.wait(timeout=3)
        except subprocess.TimeoutExpired:
            mock.kill()


if __name__ == "__main__":
    sys.exit(main())
