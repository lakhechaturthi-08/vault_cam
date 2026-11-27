"""Local static launcher for CloakLens Cross-Platform PWA (Laptop + USB Android)."""

from __future__ import annotations

import argparse
import functools
import http.server
import os
import socket
import socketserver
import webbrowser
from pathlib import Path


class CloakRequestHandler(http.server.SimpleHTTPRequestHandler):
    extensions_map = {
        **http.server.SimpleHTTPRequestHandler.extensions_map,
        ".html": "text/html; charset=utf-8",
        ".css": "text/css; charset=utf-8",
        ".js": "application/javascript; charset=utf-8",
        ".mjs": "application/javascript; charset=utf-8",
        ".webmanifest": "application/manifest+json; charset=utf-8",
        ".json": "application/json; charset=utf-8",
        ".svg": "image/svg+xml",
        ".png": "image/png",
    }

    def end_headers(self) -> None:
        self.send_header("Cache-Control", "no-cache")
        super().end_headers()


def find_open_port(start_port: int = 8080, attempts: int = 20) -> int:
    for port in range(start_port, start_port + attempts):
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            if s.connect_ex(("127.0.0.1", port)) != 0:
                return port
    return start_port


def main() -> None:
    parser = argparse.ArgumentParser(description="Run CloakLens Private Vault locally.")
    parser.add_argument("--port", type=int, default=0, help="Port to bind (default: auto 8080+)")
    parser.add_argument("--no-browser", action="store_true", help="Do not open browser automatically")
    args = parser.parse_args()

    web_dir = Path(__file__).resolve().parent / "web-app"
    if not web_dir.is_dir():
        raise SystemExit(f"Could not find web-app directory at {web_dir}")

    port = args.port or find_open_port(8080)
    handler = functools.partial(CloakRequestHandler, directory=str(web_dir))

    class ReuseTCPServer(socketserver.TCPServer):
        allow_reuse_address = True

    with ReuseTCPServer(("127.0.0.1", port), handler) as httpd:
        url = f"http://localhost:{port}"
        print("=" * 60)
        print("CloakLens Private Camera & Encrypted Vault")
        print("=" * 60)
        print(f"Laptop App URL : {url}")
        print(f"Serving folder : {web_dir}")
        print("Tip (Laptop)   : Click 'Install App' in the header or browser bar.")
        print("Tip (Android)  : Upload web-app/ to Netlify Drop / Cloudflare Pages")
        print("                 for HTTPS, or run 'adb reverse tcp:{0} tcp:{0}'.".format(port))
        print("Press Ctrl+C to stop.")
        print("=" * 60)
        if not args.no_browser:
            webbrowser.open(url)
        try:
            httpd.serve_forever()
        except KeyboardInterrupt:
            print("\nStopped CloakLens local server.")


if __name__ == "__main__":
    main()
