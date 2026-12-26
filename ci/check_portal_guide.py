"""Follow the portal help shortcut through the actual guide, while retaining the scan."""
import time
from pathlib import Path
from check_scroll import adb, tap
from check_reports import wait

def check():
    adb("shell", "am", "force-stop", "cz.courierledger")
    adb("shell", "am", "start", "-W", "-n", "cz.courierledger/.ui.RouteGallery",
        "--es", "portalLesson", "plan")
    tap(wait("Обучение", "Moje bloky")["Обучение"])
    pages = [
        ("start", "Выбери окно портала"),
        ("scan", "Покажи нужные разделы"),
        ("blocks", "Проверь блоки из Moje bloky"),
        ("calendar", "Добавь смены в календарь"),
        ("cutoff", "Укажи последний учтённый день"),
        ("amounts", "Проверь суммы и отметки"),
        ("base", "Сохрани точку отсчёта"),
        ("next", "Повтори скан после смены"),
        ("delta", "Разберись с разницей"),
    ]
    for name, title in pages:
        action = "Готово" if name == "delta" else "Далее"
        ui = wait(title, "Все шаги", action)
        if name == "start":
            tap(ui["Показать больше"])
            time.sleep(.5)
            adb("shell", "input", "swipe", 400, 1310, 400, 430, 560)
            tap(wait("Вернуться к фрагменту")["Вернуться к фрагменту"])
            time.sleep(.5)
            adb("shell", "input", "swipe", 400, 460, 400, 1280, 450)
            ui = wait(title, action, "Показать больше")
        time.sleep(.35)
        shot = adb("exec-out", "screencap", "-p")
        assert shot.startswith(b"\x89PNG")
        Path(f"shots/tutorial-{name}.png").write_bytes(shot)
        tap(ui[action])
    wait("Обучение", "Moje bloky", "Добавить в календарь")
    print("KX checked all portal guide pages, screenshot zoom, return to pending calendar")
    adb("shell", "am", "force-stop", "cz.courierledger")
    adb("shell", "am", "start", "-W", "-n", "cz.courierledger/.ui.RouteGallery",
        "--ez", "moreScroll", "true")
    tap(wait("Обучение / Как пользоваться")["Обучение / Как пользоваться"])
    tap(wait("Все шаги")["Все шаги"])
    tap(wait("Исправь адрес заказа")["Исправь адрес заказа"])
    wait("Исправь адрес заказа", "Далее", "Показать больше")
    Path("shots/tutorial-address.png").write_bytes(adb("exec-out", "screencap", "-p"))
    print("KX opened the new address lesson from the illustrated contents")

if __name__ == "__main__":
    check()
