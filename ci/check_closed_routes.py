"""Verify the shift shortcut and archive on the real Android UI with synthetic data."""
from pathlib import Path
import time
from check_scroll import adb, tap
from check_reports import wait

def capture(name):
    time.sleep(.45)
    image = adb("exec-out", "screencap", "-p")
    assert image.startswith(b"\x89PNG")
    Path("shots/guide_" + name + ".png").write_bytes(image)
    Path("shots/guide_" + name + ".xml").write_bytes(adb("exec-out", "cat", "/sdcard/kx-reports.xml"))

def check():
    adb("shell", "am", "force-stop", "cz.courierledger")
    adb("shell", "am", "start", "-W", "-n", "cz.courierledger/.ui.RouteGallery",
        "--ez", "closedRoutes", "true")
    home = "Кольца за смену"
    archive = "Закрытые трассы"
    detail = "Доход за трассу"
    region = "№2 · Region"
    ot = "№1 · OT"
    ui = wait(home, "66,5 км", "3 / 4", "19", "380 Kč", absent=archive)
    capture("rings")
    tap(ui[home])
    ui = wait(detail, region, ot, "44,5 км", "Изменить км")
    capture("ring_detail")
    tap(ui[ot])
    ui = wait(detail, "22 км", absent="44,5 км")
    tap(ui[region])
    wait(detail, "44,5 км", absent="22 км")
    adb("shell", "input", "keyevent", "4")
    tap(wait(home, "66,5 км", "Ещё")["Ещё"])
    ui = wait(archive, "Аккаунт")
    capture("more_routes")
    tap(ui[archive])
    ui = wait(archive, "44,5 км", "22 км", "17 км", absent="87 км")
    capture("archive")
    tap(ui["22 км"])
    tap(wait(detail, "22 км", "‹", absent=region)["‹"])
    wait(archive, "44,5 км", "22 км")
    adb("shell", "input", "keyevent", "4")
    tap(wait(archive, "Аккаунт", "Трасса")["Трасса"])
    wait("Новая трасса", "Считать заказы и километры", "18", "44,5 км")
    capture("route_count")
    print("KX checked initial distance, OT + Region = 3 rings, 66.5 km, 19 orders, no earlier/deleted route, both entry points and back", flush=True)

if __name__ == "__main__":
    try:
        check()
    except Exception:
        capture("routes_failure")
        print(adb("logcat", "-d", "-b", "crash", "-t", "45").decode(errors="replace"))
        raise
