"""Follow the portal help shortcut through the actual guide, while retaining the scan."""
import time
from pathlib import Path
from check_scroll import adb, tap
from check_reports import wait, screen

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

    # Follow the same contents list that a courier uses, then advance between the four ring lessons.
    tap(wait("Все шаги")["Все шаги"])
    tap(wait("Считай заказы и километры")["Считай заказы и километры"])
    ui = wait("Считай заказы и километры", "Показать больше", "Далее")
    Path("shots/tutorial-route-count.png").write_bytes(adb("exec-out", "screencap", "-p"))
    tap(ui["Далее"])
    ui = wait("Проверь километраж", "Показать больше", "Все шаги")
    Path("shots/tutorial-route-km.png").write_bytes(adb("exec-out", "screencap", "-p"))
    tap(ui["Все шаги"])
    for _ in range(7):
        time.sleep(.65)
        ui = screen()
        if "Проверь итог смены" in ui:
            break
        adb("shell", "input", "swipe", 400, 1300, 400, 570, 600)
    tap(ui["Проверь итог смены"])
    for key, title in (("rings", "Проверь итог смены"), ("ring", "Открой нужную трассу"),
                       ("edit", "Уточни километраж"), ("archive", "Найди прошлую трассу")):
        ui = wait(title, "Показать больше", "Далее")
        Path(f"shots/tutorial-{key}.png").write_bytes(adb("exec-out", "screencap", "-p"))
        tap(ui["Далее"])
    wait("Сравни месяцы на графике")
    print("KX checked six illustrated lessons for scan, mileage, shift, switching, corrections and route history")

if __name__ == "__main__":
    check()
