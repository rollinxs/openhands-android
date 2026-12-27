#!/usr/bin/env python3
"""Read-only authenticated smoke test of the Android app on an emulator."""

import json
import os
import re
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET


SERVER_URL = os.environ.get("OPENHANDS_SERVER_URL", "https://app.all-hands.dev").rstrip("/")
API_KEY = os.environ.get("OPENHANDS_API_KEY", "")
APK_PATH = "app-debug.apk"


def api_get(path):
    request = urllib.request.Request(
        SERVER_URL + path,
        headers={"Authorization": f"Bearer {API_KEY}", "Accept": "application/json"},
    )
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            return json.loads(response.read())
    except urllib.error.HTTPError as error:
        raise RuntimeError(f"Authenticated API request failed with HTTP {error.code}.") from None
    except (urllib.error.URLError, TimeoutError) as error:
        raise RuntimeError(f"Could not reach the All Hands API: {error.reason if isinstance(error, urllib.error.URLError) else 'timeout'}.") from None


def adb(*args):
    result = subprocess.run(
        ["adb", *args],
        check=False,
        capture_output=True,
        text=True,
        timeout=45,
    )
    if result.returncode:
        raise RuntimeError("Android emulator command failed.")
    return result.stdout


def ui_hierarchy():
    adb("shell", "uiautomator", "dump", "/sdcard/window.xml")
    xml = adb("exec-out", "cat", "/sdcard/window.xml")
    if not xml.lstrip().startswith("<?xml"):
        return None
    try:
        return ET.fromstring(xml)
    except ET.ParseError:
        return None


def find_node(root, text):
    return next((node for node in root.iter("node") if node.attrib.get("text") == text), None)


def tap_node(node):
    bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.attrib["bounds"])
    if not bounds:
        raise RuntimeError("Could not locate the expected control in the app.")
    left, top, right, bottom = map(int, bounds.groups())
    adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))


def wait_for_text(text, timeout=40):
    deadline = time.monotonic() + timeout
    last_root = None
    while time.monotonic() < deadline:
        root = ui_hierarchy()
        if root is not None:
            last_root = root
        if root is not None and find_node(root, text) is not None:
            return root
        time.sleep(1)
    markers = (
        "All Hands",
        "Connect to All Hands",
        "Server URL",
        "Bearer/API token",
        "Connect",
        "Settings",
        "No conversations yet",
        "New chat",
        "Message",
    )
    visible = [marker for marker in markers if last_root is not None and find_node(last_root, marker) is not None]
    raise RuntimeError(
        f"The app did not show the expected screen ({text}); visible known labels: "
        f"{', '.join(visible) if visible else 'none'}."
    )


def main():
    if not API_KEY:
        raise RuntimeError("OPENHANDS_API_KEY secret is not configured.")
    if not re.fullmatch(r"[A-Za-z0-9._~-]+", API_KEY):
        raise RuntimeError("The test API key contains unsupported input characters.")

    conversations = api_get("/api/v1/app-conversations/search?limit=10&sort_order=UPDATED_AT_DESC")
    items = conversations.get("items")
    if not isinstance(items, list):
        raise RuntimeError("The conversation API returned an unexpected response.")
    print(f"Authenticated All Hands API: OK ({len(items)} conversations visible).")

    detail = None
    title = None
    if items:
        conversation_id = items[0].get("id")
        if not isinstance(conversation_id, str) or not conversation_id:
            raise RuntimeError("The API returned a conversation without an ID.")
        detail_path = "/api/v1/app-conversations?" + urllib.parse.urlencode({"ids": conversation_id})
        details = api_get(detail_path)
        if isinstance(details, list):
            detail_items = details
        elif isinstance(details, dict):
            detail_items = details.get("items", details.get("data", []))
        else:
            detail_items = []
        detail = detail_items[0] if detail_items and isinstance(detail_items[0], dict) else None
        if detail is None:
            raise RuntimeError("The API did not return the selected conversation details.")
        title = detail.get("title") or "New conversation"

    subprocess.run(["adb", "install", "-r", APK_PATH], check=True, capture_output=True, timeout=90)
    adb("shell", "am", "start", "-n", "dev.allhands.android/.MainActivity")
    time.sleep(3)
    root = wait_for_text("Bearer/API token")
    token_field = find_node(root, "Bearer/API token")
    tap_node(token_field)
    adb("shell", "input", "text", API_KEY)
    adb("shell", "input", "keyevent", "4")
    root = wait_for_text("Connect")
    tap_node(find_node(root, "Connect"))

    if title:
        root = wait_for_text(title, timeout=60)
    else:
        wait_for_text("No conversations yet", timeout=60)
    print("Android app authenticated and opened the conversation list: OK.")

    if detail and title:
        tap_node(find_node(root, title))
        wait_for_text(title, timeout=30)
        wait_for_text("Message", timeout=30)
        print(
            "Android app opened an existing conversation; runtime URL available: "
            f"{bool(detail.get('conversation_url'))}; runtime session key available: "
            f"{bool(detail.get('session_api_key'))}."
        )
    else:
        print("No conversations to open; authenticated empty-list state: OK.")


if __name__ == "__main__":
    main()
