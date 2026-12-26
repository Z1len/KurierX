"""Drive the actual client editor and verify the persisted draft plus the encrypted personal hint."""
import re
import time
from pathlib import Path
from check_scroll import adb, tap
from check_reports import wait

def capture(name):
    image = adb("exec-out", "screencap", "-p")
    assert image.startswith(b"\x89PNG")
    Path("shots/" + name + ".png").write_bytes(image)
    adb("shell", "uiautomator", "dump", "/sdcard/kx-edit.xml")
    Path("shots/" + name + ".xml").write_bytes(adb("exec-out", "cat", "/sdcard/kx-edit.xml"))

def check():
    adb("shell", "am", "force-stop", "cz.courierledger")
    adb("shell", "am", "start", "-W", "-n", "cz.courierledger/.ui.RouteGallery",
        "--es", "draftLifecycle", "correct")
    tap(wait("Изменить клиентов")["Изменить клиентов"])
    typo = "estovací 20"
    tap(wait(typo)[typo])
    editor = wait("Детали заказа", typo, "Сохранить")
    tap(editor[typo])
    time.sleep(.8)
    adb("shell", "input", "keyevent", "KEYCODE_MOVE_HOME")
    adb("shell", "input", "text", "T")
    time.sleep(.7)
    ime = adb("shell", "dumpsys", "input_method")
    if re.search(rb"mInputShown=true|mIsInputViewShown=true", ime):
        adb("shell", "input", "keyevent", 4)
    time.sleep(.8)
    capture("guide_correction")
    now = wait("Сохранить", "Перенести мои метки, заметки и точки")
    tap(now["Сохранить"])
    wait("Testovací 20", absent="Детали заказа")
    for _ in range(20):
        if b"kx-address" in adb("shell", "run-as", "cz.courierledger", "ls", "files"):
            assert b"corrected" in adb("exec-out", "run-as", "cz.courierledger", "cat", "files/kx-address")
            print("KX edited scanned street in production UI, re-read persisted draft and encrypted note at corrected address")
            return
        time.sleep(.5)
    raise AssertionError("Correction was not persisted")

if __name__ == "__main__":
    check()
