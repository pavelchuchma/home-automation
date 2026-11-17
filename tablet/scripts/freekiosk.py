"""Minimal FreeKiosk REST client shared by the tablet scripts (standard library only)."""

from __future__ import annotations

import configparser
import json
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

CONFIG_FILE = Path(__file__).with_name("tablet.local.ini")

# A tablet asleep for hours can ignore requests for most of a minute.
RETRY_DEADLINE_S = 60
REQUEST_TIMEOUT_S = 5
RETRY_PAUSE_S = 2


class FreeKioskError(Exception):
    pass


def load_config() -> configparser.SectionProxy:
    parser = configparser.ConfigParser()
    if not parser.read(CONFIG_FILE):
        sys.exit(f"Missing {CONFIG_FILE}; copy tablet.example.ini to it and fill it in.")
    return parser["tablet"]


def same_page(a: str, b: str) -> bool:
    return a.rstrip("/") == b.rstrip("/")


class FreeKiosk:
    def __init__(self, api_url: str, api_key: str | None = None):
        self.api_url = api_url.rstrip("/")
        self.api_key = api_key or None

    @classmethod
    def from_config(cls, section: configparser.SectionProxy) -> FreeKiosk:
        return cls(section["api_url"], section.get("api_key"))

    def call(self, method: str, path: str, body: dict | None = None) -> dict:
        """Sends a request and returns its `data`; retries while the tablet does not answer."""
        deadline = time.monotonic() + RETRY_DEADLINE_S
        attempt = 0
        while True:
            attempt += 1
            try:
                return self._send(method, path, body)
            except urllib.error.HTTPError as e:
                raise FreeKioskError(f"{method} {path}: HTTP {e.code}") from e
            except OSError as e:  # URLError, timeouts, refused connections
                if time.monotonic() >= deadline:
                    raise FreeKioskError(f"{method} {path}: no answer after {attempt} attempts ({e})") from e
                print(f"{path}: no answer ({e}), retrying", file=sys.stderr)
                time.sleep(RETRY_PAUSE_S)

    def _send(self, method: str, path: str, body: dict | None) -> dict:
        data = json.dumps(body).encode() if body is not None else None
        request = urllib.request.Request(self.api_url + path, data=data, method=method)
        if data is not None:
            request.add_header("Content-Type", "application/json")
        if self.api_key:
            request.add_header("X-Api-Key", self.api_key)
        with urllib.request.urlopen(request, timeout=REQUEST_TIMEOUT_S) as response:
            payload = json.load(response)
        if not payload.get("success"):
            raise FreeKioskError(f"{method} {path}: {payload}")
        return payload.get("data", {})

    def command(self, method: str, path: str, body: dict | None = None) -> dict:
        """Runs a command; a failed command still returns HTTP 200, so check `executed`."""
        data = self.call(method, path, body)
        if not data.get("executed"):
            raise FreeKioskError(f"{method} {path}: not executed: {data.get('error', data)}")
        return data

    def wait_for_screen(self, on: bool, timeout_s: float = 5) -> bool:
        deadline = time.monotonic() + timeout_s
        while True:
            if self.call("GET", "/api/screen").get("on") == on:
                return True
            if time.monotonic() >= deadline:
                return False
            time.sleep(0.5)

    def screen_on(self) -> None:
        self.command("GET", "/api/screen/on")

    def screen_off(self) -> None:
        self.command("GET", "/api/screen/off")

    def current_url(self) -> str:
        return self.call("GET", "/api/status").get("webview", {}).get("currentUrl", "")

    def load_url(self, url: str) -> None:
        self.command("POST", "/api/url", {"url": url})

    def reload(self) -> None:
        self.command("POST", "/api/reload")
