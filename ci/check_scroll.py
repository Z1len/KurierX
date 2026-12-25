"""Verify exact scroll restoration on the 816x1760 synthetic Android gallery."""
import re
import subprocess
import sys
import time
import unicodedata
import xml.etree.ElementTree as ET


def adb(*args):
    return subprocess.check_output(["adb", *map(str, args)], timeout=18)


def display():
    path = "/sdcard/kx-scroll.xml"
    adb("shell", "uiautomator", "dump", path)
    tree = ET.fromstring(adb("exec-out", "cat", path))
    result = {}
    for node in tree.iter("node"):
        label = node.get("text") or node.get("content-desc")
        if not label:
            continue
        x, y, right, bottom = map(int, re.findall(r"-?\d+", node.get("bounds")))
        if x < right and y < bottom:
            result[unicodedata.normalize("NFC", label)] = (x, y, right, bottom)
    return result


def wait_for(*labels):
    deadline = time.monotonic() + 20
    screen = {}
    while time.monotonic() < deadline:
        try:
            screen = display()
        except (ET.ParseError, subprocess.CalledProcessError):
            time.sleep(.3)
            continue
        if all(label in screen for label in labels):
            return screen
        time.sleep(.3)
    raise AssertionError(f"Missing {labels}, visible labels: {list(screen)}")


def tap(bounds):
    x, y, right, bottom = bounds
    adb("shell", "input", "tap", (x + right) // 2, (y + bottom) // 2)


def verify(mode):
    if mode == "more":
        top, anchors = "Аккаунт", ("Журнал", "Корзина")
        detail, actions = "Журнал изменений", ("system", "arrow")
    elif mode == "stops":
        top, anchors = "K metru 2", ("Plzeňská 26", "Radlická 3")
        detail, actions = "Карточка адреса", ("system",)
    else:
        raise SystemExit("usage: python3 ci/check_scroll.py [more|stops]")

    start = wait_for(top)
    if anchors[0] in start:
        raise AssertionError("Expected the test target to start below the viewport")
    for _ in range(5):
        adb("shell", "input", "swipe", 400, 1280, 400, 440, 325)
        time.sleep(.7)
        screen = wait_for("Адреса трассы" if mode == "stops" else "Обучение / Как пользоваться")
        if top not in screen and all(label in screen for label in anchors):
            break
    else:
        raise AssertionError(f"Could not scroll to {anchors}")

    screen = wait_for(*anchors)
    before = [screen[label][1] for label in anchors]
    for action in actions:
        tap(screen[anchors[0]])
        page = wait_for(detail, "‹") if action == "arrow" else wait_for(detail)
        if action == "arrow":
            tap(page["‹"])
        else:
            adb("shell", "input", "keyevent", 4)
        screen = wait_for(*anchors)
        after = [screen[label][1] for label in anchors]
        if top in screen or before != after:
            raise AssertionError(f"{mode}/{action} changed Y {before} -> {after}")
        print(f"KX checked scroll {mode}/{action}: {anchors} Y {before} -> {after}", flush=True)


if __name__ == "__main__":
    verify(sys.argv[1] if len(sys.argv) > 1 else "more")
