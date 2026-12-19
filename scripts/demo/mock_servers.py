#!/usr/bin/env python3
"""Local mock LUMIX camera + Immich server for Shutterlink demo screenshots.

Runs four tiny stdlib HTTP servers on localhost ports (default):
  cam    8080   -> forward from device port 80    (adb reverse tcp:80 tcp:8080)
  upnp   60607  -> forward from device port 60606 (adb reverse tcp:60606 tcp:60607)
  media  50002  -> forward from device port 50001 (adb reverse tcp:50001 tcp:50002)
  immich 2283   -> forward from device port 2283  (adb reverse tcp:2283 tcp:2283)

All media and credentials are fake demo data. Photo fixtures are generated at
startup with rsvg-convert + sips (macOS) so no binary assets are committed.
"""

from __future__ import annotations

import argparse
import base64
import html
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse
from xml.sax.saxutils import escape

DEMO_API_KEY = "demo-immich-key"
DEMO_CAMERA_KEY = "GX85"
TOTAL_ITEMS = 34

SCENES = [
    ("alpine", ["#f4a261", "#e76f51", "#6d597a"], ["#2b2d42", "#4a4e69", "#8d99ae"], "#ffd166"),
    ("forest", ["#a8dadc", "#457b9d", "#1d3557"], ["#1b4332", "#2d6a4f", "#40916c"], "#f1faee"),
    ("coast", ["#90e0ef", "#00b4d8", "#0077b6"], ["#023e8a", "#0353a4", "#caf0f8"], "#ffe8a3"),
    ("night", ["#0b132b", "#1c2541", "#3a506b"], ["#050a14", "#111827", "#1f2937"], "#e0e1dd"),
    ("autumn", ["#ffd6a5", "#f4a261", "#bc6c25"], ["#7f4f24", "#936639", "#582f0e"], "#fff3b0"),
    ("blossom", ["#ffd6e0", "#ffafcc", "#cdb4db"], ["#6d597a", "#7b2d5e", "#4a2545"], "#fff0f3"),
]


def build_photo_svg(index: int, width: int = 720, height: int = 480) -> str:
    name, sky, land, accent = SCENES[index % len(SCENES)]
    sky_top, sky_mid, sky_bot = sky
    land_a, land_b, land_c = land
    h = height
    w = width
    sun_x = 150 + (index * 97) % 430
    sun_y = 120 + (index * 37) % 80
    body = f"""
<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="0 0 {w} {h}">
  <defs>
    <linearGradient id="sky" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="{sky_top}"/>
      <stop offset="0.6" stop-color="{sky_mid}"/>
      <stop offset="1" stop-color="{sky_bot}"/>
    </linearGradient>
    <linearGradient id="water" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="{land_b}"/>
      <stop offset="1" stop-color="{land_a}"/>
    </linearGradient>
  </defs>
  <rect width="{w}" height="{h}" fill="url(#sky)"/>
  <circle cx="{sun_x}" cy="{sun_y}" r="52" fill="{accent}" opacity="0.85"/>
  <circle cx="{sun_x}" cy="{sun_y}" r="92" fill="{accent}" opacity="0.16"/>
  <path d="M0 {h*0.58:.0f} L{w*0.18:.0f} {h*0.32:.0f} L{w*0.36:.0f} {h*0.55:.0f} L{w*0.52:.0f} {h*0.28:.0f} L{w*0.74:.0f} {h*0.56:.0f} L{w*0.9:.0f} {h*0.4:.0f} L{w} {h*0.56:.0f} V{h} H0 Z" fill="{land_c}" opacity="0.75"/>
  <path d="M0 {h*0.66:.0f} L{w*0.22:.0f} {h*0.46:.0f} L{w*0.42:.0f} {h*0.66:.0f} L{w*0.62:.0f} {h*0.44:.0f} L{w*0.84:.0f} {h*0.68:.0f} L{w} {h*0.52:.0f} V{h} H0 Z" fill="{land_b}"/>
  <rect y="{h*0.66:.0f}" width="{w}" height="{h*0.34:.0f}" fill="url(#water)" opacity="0.9"/>
  <path d="M0 {h*0.8:.0f} Q{w*0.25:.0f} {h*0.74:.0f} {w*0.5:.0f} {h*0.82:.0f} T{w} {h*0.8:.0f} V{h} H0 Z" fill="{land_a}"/>
  <ellipse cx="{sun_x}" cy="{h*0.76:.0f}" rx="120" ry="10" fill="{accent}" opacity="0.22"/>
  <g fill="{accent}" opacity="0.22">
    <circle cx="{w*0.12:.0f}" cy="{h*0.16:.0f}" r="3"/>
    <circle cx="{w*0.82:.0f}" cy="{h*0.13:.0f}" r="2.5"/>
    <circle cx="{w*0.7:.0f}" cy="{h*0.22:.0f}" r="2"/>
    <circle cx="{w*0.28:.0f}" cy="{h*0.1:.0f}" r="2"/>
  </g>
</svg>"""
    return body


def generate_photo_jpegs(workdir: str) -> list[bytes]:
    rsvg = shutil.which("rsvg-convert")
    sips = shutil.which("sips")
    if not rsvg or not sips:
        raise SystemExit("Screenshot fixtures need rsvg-convert and sips (macOS).")
    out: list[bytes] = []
    for i in range(len(SCENES)):
        svg_path = os.path.join(workdir, f"scene-{i}.svg")
        png_path = os.path.join(workdir, f"scene-{i}.png")
        jpg_path = os.path.join(workdir, f"scene-{i}.jpg")
        with open(svg_path, "w", encoding="utf-8") as f:
            f.write(build_photo_svg(i))
        subprocess.run([rsvg, svg_path, "-o", png_path], check=True)
        subprocess.run(
            [sips, "-s", "format", "jpeg", "-s", "formatOptions", "80", png_path, "--out", jpg_path],
            check=True,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        with open(jpg_path, "rb") as f:
            out.append(f.read())
    return out


def media_items(photo_sizes: list[int]) -> list[dict]:
    # Shutterlink browses the last 21 catalog entries for page 0 and the
    # preceding entries for "Older". Seed the catalog so page 0 contains the
    # newest 21 captures (0004xx) newest-first and page 1 holds 13 older ones.
    numbers = list(range(400, 387, -1)) + list(range(421, 400, -1))
    items: list[dict] = []
    for index, number in enumerate(numbers):
        scene = index % len(SCENES)
        is_video = number in (404, 418)
        ext = "MP4" if is_video else "JPG"
        title = f"P100{number:04d}.{ext}"
        size = photo_sizes[scene]
        base = "http://127.0.0.1:50001"
        if is_video:
            resources = [
                (f"{base}/thumbs/{scene}.jpg", "image/jpeg", "CAM_TN", size),
                (f"{base}/thumbs/{scene}.jpg", "image/jpeg", "CAM_LRGTN", size),
                (f"{base}/originals/{scene}.jpg", "video/mp4", "CAM_AVC_MP4", size),
            ]
        else:
            resources = [
                (f"{base}/thumbs/{scene}.jpg", "image/jpeg", "CAM_TN", size),
                (f"{base}/thumbs/{scene}.jpg", "image/jpeg", "CAM_LRGTN", size),
                (f"{base}/originals/{scene}.jpg", "image/jpeg", "CAM_ORG", size),
            ]
        items.append({
            "id": f"item-{index:02d}",
            "title": title,
            "scene": scene,
            "is_video": is_video,
            "resources": resources,
            "date": f"2026-12-{18 - (index % 12):02d}T{9 + (index % 9):02d}:{(index * 7) % 60:02d}:00",
        })
    return items


def build_didl(items: list[dict]) -> str:
    chunks = [
        '<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" '
        'xmlns:dc="http://purl.org/dc/elements/1.1/" '
        'xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">'
    ]
    for item in items:
        chunks.append(f'<item id="{escape(item["id"])}" parentID="0" restricted="1">')
        chunks.append(f'<dc:title>{escape(item["title"])}</dc:title>')
        chunks.append("<upnp:class>object.item</upnp:class>")
        for url, mime, pn, size in item["resources"]:
            protocol = f"http-get:*:{mime}:DLNA.ORG_PN=JPEG_LRG;PANASONIC.COM_PN={pn}"
            chunks.append(
                f'<res protocolInfo="{escape(protocol)}" size="{size}">{escape(url)}</res>'
            )
        chunks.append("</item>")
    chunks.append("</DIDL-Lite>")
    return "".join(chunks)


class DemoState:
    def __init__(self, photos: list[bytes]) -> None:
        self.photos = photos
        self.items = media_items([len(p) for p in photos])


class CamHandler(BaseHTTPRequestHandler):
    state: DemoState

    def log_message(self, fmt: str, *args) -> None:  # noqa: A003
        pass

    def do_GET(self) -> None:  # noqa: N802
        parsed = urlparse(self.path)
        query = parse_qs(parsed.query)
        mode = query.get("mode", [""])[0]
        if parsed.path != "/cam.cgi":
            self.send_error(404)
            return
        if mode == "getstate":
            body = (
                "<camrply><result>ok</result><state>"
                "<batt>full</batt><cammode>play</cammode><sdaccess>1</sdaccess>"
                "</state></camrply>"
            )
        elif mode == "accctrl" and query.get("type", [""])[0] == "req_acc":
            body = f"ok,{DEMO_CAMERA_KEY},remote,1"
        elif mode == "setsetting":
            body = "ok"
        elif mode == "camcmd":
            body = "ok"
        else:
            body = "ok"
        payload = body.encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


class UpnpHandler(BaseHTTPRequestHandler):
    state: DemoState

    def log_message(self, fmt: str, *args) -> None:  # noqa: A003
        pass

    def _send_xml(self, body: str, status: int = 200) -> None:
        payload = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", 'text/xml; charset="utf-8"')
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self) -> None:  # noqa: N802
        if self.path in ("/Server0/ddd", "/Lumix/Server0/ddd"):
            self._send_xml(
                """<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <device>
    <deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType>
    <friendlyName>LUMIX GX85</friendlyName>
    <modelName>LUMIX GX85</modelName>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>
        <serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId>
        <controlURL>/Server0/CDS_control</controlURL>
        <eventSubURL>/Server0/CDS_event</eventSubURL>
        <SCPDURL>/Server0/CDS_scpd</SCPDURL>
      </service>
    </serviceList>
  </device>
</root>"""
            )
            return
        self.send_error(404)

    def do_POST(self) -> None:  # noqa: N802
        if self.path.rstrip("/") != "/Server0/CDS_control":
            self.send_error(404)
            return
        length = int(self.headers.get("Content-Length", "0"))
        raw = self.rfile.read(length).decode("utf-8", errors="replace")
        import re

        def value(tag: str, default: str = "0") -> int:
            match = re.search(rf"<{tag}>\s*(\d+)\s*</{tag}>", raw)
            return int(match.group(1)) if match else int(default)

        start = value("StartingIndex", "0")
        requested = value("RequestedCount", "21")
        requested = min(requested, 50)
        items = self.state.items
        window = items[start : start + requested] if requested > 0 else []
        didl = build_didl(window)
        body = (
            '<?xml version="1.0" encoding="utf-8"?>'
            '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
            's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">'
            "<s:Body>"
            '<u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">'
            f"<Result>{html.escape(didl)}</Result>"
            f"<NumberReturned>{len(window)}</NumberReturned>"
            f"<TotalMatches>{len(items)}</TotalMatches>"
            "<UpdateID>1</UpdateID>"
            "</u:BrowseResponse>"
            "</s:Body></s:Envelope>"
        )
        self._send_xml(body)


class MediaHandler(BaseHTTPRequestHandler):
    state: DemoState

    def log_message(self, fmt: str, *args) -> None:  # noqa: A003
        pass

    def do_GET(self) -> None:  # noqa: N802
        parsed = urlparse(self.path)
        parts = parsed.path.strip("/").split("/")
        if len(parts) != 2 or parts[0] not in ("thumbs", "originals"):
            self.send_error(404)
            return
        try:
            index = int(parts[1].split(".")[0])
            payload = self.state.photos[index % len(self.state.photos)]
        except (ValueError, IndexError):
            self.send_error(404)
            return
        total = len(payload)
        size = total
        range_header = self.headers.get("Range")
        if range_header and range_header.startswith("bytes="):
            start_text = range_header[6:].split("-")[0]
            start = int(start_text) if start_text.isdigit() else 0
            if start >= total:
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{total}")
                self.end_headers()
                return
            chunk = payload[start:]
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{total - 1}/{total}")
            self.send_header("Content-Type", "image/jpeg")
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("X-FILE_SIZE", str(total))
            self.send_header("Content-Length", str(len(chunk)))
            self.send_header("X-REC_DATE_TIME", "2026-12-18T10:24:00")
            self.end_headers()
            self.wfile.write(chunk)
            return
        self.send_response(200)
        self.send_header("Content-Type", "image/jpeg")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("X-FILE_SIZE", str(size))
        self.send_header("Content-Length", str(total))
        self.send_header("X-REC_DATE_TIME", "2026-12-18T10:24:00")
        self.end_headers()
        self.wfile.write(payload)


class ImmichHandler(BaseHTTPRequestHandler):
    def log_message(self, fmt: str, *args) -> None:  # noqa: A003
        pass

    def _json(self, status: int, body: dict) -> None:
        payload = json.dumps(body).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def do_GET(self) -> None:  # noqa: N802
        path = urlparse(self.path).path.rstrip("/")
        if path == "/api/server/ping":
            self._json(200, {"res": "pong"})
        elif path == "/api/server/version":
            self._json(200, {"major": 3, "minor": 0, "patch": 2})
        elif path == "/api/users/me":
            if self.headers.get("x-api-key") != DEMO_API_KEY:
                self._json(401, {"message": "Invalid API key"})
            else:
                self._json(200, {"email": "demo@example.invalid", "name": "Demo Photographer"})
        else:
            self._json(404, {"message": "Not found"})

    def do_POST(self) -> None:  # noqa: N802
        path = urlparse(self.path).path.rstrip("/")
        length = int(self.headers.get("Content-Length", "0"))
        if length:
            self.rfile.read(length)
        if path == "/api/assets":
            if self.headers.get("x-api-key") != DEMO_API_KEY:
                self._json(401, {"message": "Invalid API key"})
            else:
                self._json(201, {"id": "demo-asset", "status": "created"})
        else:
            self._json(404, {"message": "Not found"})


def serve(port: int, handler_cls, state: DemoState) -> ThreadingHTTPServer:
    handler_cls.state = state

    class Bound(handler_cls):
        pass

    Bound.state = state
    server = ThreadingHTTPServer(("127.0.0.1", port), Bound)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cam-port", type=int, default=8080)
    parser.add_argument("--upnp-port", type=int, default=60607)
    parser.add_argument("--media-port", type=int, default=50002)
    parser.add_argument("--immich-port", type=int, default=2283)
    parser.add_argument("--fixtures-dir", help="Optional directory to keep generated JPEGs")
    args = parser.parse_args()

    workdir = args.fixtures_dir or tempfile.mkdtemp(prefix="shutterlink-demo-")
    os.makedirs(workdir, exist_ok=True)
    try:
        photos = generate_photo_jpegs(workdir)
        state = DemoState(photos)
        servers = [
            serve(args.cam_port, CamHandler, state),
            serve(args.upnp_port, UpnpHandler, state),
            serve(args.media_port, MediaHandler, state),
            serve(args.immich_port, ImmichHandler, state),
        ]
        print(
            "Mock LUMIX + Immich ready:\n"
            f"  cam    http://127.0.0.1:{args.cam_port}/cam.cgi\n"
            f"  upnp   http://127.0.0.1:{args.upnp_port}/Server0/ddd\n"
            f"  media  http://127.0.0.1:{args.media_port}/\n"
            f"  immich http://127.0.0.1:{args.immich_port} (API key: {DEMO_API_KEY})\n"
            f"  camera total: {TOTAL_ITEMS} items",
            flush=True,
        )
        try:
            threading.Event().wait()
        except KeyboardInterrupt:
            pass
        finally:
            for server in servers:
                server.shutdown()
    finally:
        if not args.fixtures_dir:
            shutil.rmtree(workdir, ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
