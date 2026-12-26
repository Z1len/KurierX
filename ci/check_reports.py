"""Exercise the production reports UI with three months of synthetic shifts."""
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

from check_scroll import adb, tap


def screen():
    path = "/sdcard/kx-reports.xml"
    adb("shell", "uiautomator", "dump", path)
    tree = ET.fromstring(adb("exec-out", "cat", path))
    result = {}
    for node in tree.iter("node"):
        bounds = tuple(map(int, re.findall(r"-?\d+", node.get("bounds"))))
        if len(bounds) != 4 or bounds[0] >= bounds[2] or bounds[1] >= bounds[3]:
            continue
        for field in ("text", "content-desc"):
            label = " ".join(node.get(field, "").split())
            if label and (label not in result or result[label][1] > bounds[1]):
                result[label] = bounds
    return result


def wait(*labels, absent=None):
    deadline = time.monotonic() + 22
    visible = {}
    while time.monotonic() < deadline:
        try:
            visible = screen()
        except (ET.ParseError, subprocess.CalledProcessError):
            time.sleep(.5)
            continue
        if all(label in visible for label in labels) and absent not in visible:
            return visible
        time.sleep(.4)
    raise AssertionError(f"Expected {labels}, absent {absent}, visible: {list(visible)}")


def shot(name):
    image = adb("exec-out", "screencap", "-p")
    assert image.startswith(b"\x89PNG"), "No screenshot"
    Path(f"shots/reports{name}.png").write_bytes(image)


def check():
    adb("shell", "am", "force-stop", "cz.courierledger")
    adb("shell", "am", "start", "-W", "-n", "cz.courierledger/.ui.RouteGallery",
        "--ez", "reports", "true")
    income, switch = "Доход по трассам", "Сравнение периодов"
    december, november = "58 864 Kč", "45 310 Kč"
    now = wait(income, switch, december, november)
    shot("")
    tap(now[switch])
    tap(wait(switch, december, absent=november)[switch])
    tap(wait(income, december, november)[income])
    tap(wait("Чаевые")["Чаевые"])
    now = wait("Чаевые", "8 074 Kč", "6 210 Kč")
    shot("-tips")
    tap(now["Чаевые"])
    tap(wait(income)[income])
    now = wait(income, december)
    for tab, expected in (("День", "3 930 Kč"), ("Неделя", "11 703 Kč"),
                          ("Всё время", "152 718 Kč"), ("Месяц", december)):
        tap(now[tab])
        now = wait(income, expected)
        if tab == "Всё время":
            shot("-history")
    print("KX checked report income, tips, comparison switch and day/week/month/history", flush=True)

    choice = "Сравнить с ноябрём"
    tap(wait(choice)[choice])
    tap(wait("Все месяцы")["Все месяцы"])
    now = wait(income, "Все месяцы", december)
    shot("-months")
    # Verify the third month and the controls below the fold on the gallery's 816x1760 display.
    seen = set(now)
    for index in range(5):
        adb("shell", "input", "swipe", 400, 1360, 400, 680, 600)
        time.sleep(.8)
        now = wait("Отчёты")
        seen.update(now)
        if index == 0:
            shot("-legend")
        if "Рекорды" in seen:
            break
    shot("-details")
    assert {"42 594 Kč", "Подробности", "Рекорды"} <= seen, sorted(seen)
    print("KX checked monthly overlays, October total and report details", flush=True)


if __name__ == "__main__":
    check()
