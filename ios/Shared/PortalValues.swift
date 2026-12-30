import Foundation

// Same field keys and localized labels as Android PortalFields. Canonical
// values are ungrouped decimal strings, monetary amounts in Kč, not hellers.
struct KXPortalField: Identifiable {
    let id: String
    let title: String
    let pattern: NSRegularExpression
    var money: Bool { ["bonuses", "penalties", "earnings", "tips"].contains(id) }

    init(_ id: String, _ title: String, _ labels: String) {
        self.id = id
        self.title = title
        self.pattern = try! NSRegularExpression(pattern: "^(?:" + labels + #")\s*[:=|]?\s*([+\-]?\s*\d.*)?$"#)
    }
    static let all: [KXPortalField] = [
        KXPortalField("rating", "Рейтинг", #"(?:moje |prumerne |zakaznicke )?hodnoceni(?: kuryra| zakazniku)?|(?:my |average |driver )?rating|(?:мой |средний )?рейтинг(?: курьера)?"#),
        KXPortalField("karma", "Карма", #"(?:prubezna |moje |tvoje |aktualni |my |kuryrni )?karma(?: kuryra| body)?|(?:stav|hodnota|pocet bodu) karmy|(?:моя )?карма"#),
        KXPortalField("delay", "Опоздания", #"zpozdeni|zpozdene objednavky|delays?|late deliveries|опоздания"#),
        KXPortalField("orders_month", "Заказы за месяц", #"(?:pocet )?(?:dorucenych objednavek|dorucene objednavky|objednavky|objednavek) (?:(?:za|v) )?(?:(?:tento|tomto|aktualni|aktualnim) )?mesic(?:i)?|(?:(?:za|v) )?(?:(?:tento|tomto|aktualni|aktualnim) )?mesic(?:i)? (?:pocet )?(?:dorucenych objednavek|dorucene objednavky|objednavky|objednavek)|(?:this month|monthly) (?:delivered )?orders|(?:delivered )?orders (?:this month|for the month)|(?:количество заказов|заказов|заказы) (?:за |в )?(?:этот |этом |текущий |текущем )?месяц(?:е)?|(?:за |в )?(?:этот |этом |текущий |текущем )?месяц(?:е)? (?:количество заказов|заказов|заказы)"#),
        KXPortalField("orders_total", "Всего заказов", #"(?:celkem |celkovy )(?:pocet )?(?:dorucenych objednavek|dorucene objednavky|objednavky|objednavek)|(?:pocet )?(?:dorucenych objednavek|dorucene objednavky|objednavky|objednavek) (?:celkem|celkove|za celou dobu)|total (?:delivered )?orders|(?:delivered )?orders (?:total|all time)|(?:всего |общее )(?:количество заказов|заказов|заказы)|(?:количество заказов|заказов|заказы) (?:всего|за всё время|за все время)"#),
        KXPortalField("penalties", "Штрафы", #"(?:total |celkem |всего )?(?:(?:(?:celkove |mesicni )?(?:pokuty|penalizace|sankce|penale)|pokuta|(?:soucet|celkova vyse) (?:pokut|penalizaci|sankci))(?: (?:(?:za|v) )?(?:(?:tento|tomto|aktualni|aktualnim) )?mesic(?:i)?)?|penalties|fines|штрафы)(?: celkem| total| всего)?"#),
        KXPortalField("bonuses", "Бонусы", #"(?:total |celkem |всего )?(?:(?:(?:celkove |mesicni )?(?:bonusy|odmeny|premie)|bonus|odmena|(?:soucet|celkova vyse) (?:bonusu|odmen|premii))(?: (?:(?:za|v) )?(?:(?:tento|tomto|aktualni|aktualnim) )?mesic(?:i)?)?|bonuses|бонусы)(?: celkem| total| всего)?"#),
        KXPortalField("earnings", "Заработок", #"(?:total |celkem |всего )?(?:vydelek|vydelky|vyplata|celkovy vydelek|earnings|pay|заработок|доход)(?: celkem| total| всего)?"#),
        KXPortalField("tips", "Чаевые", #"(?:total |celkem |всего )?(?:(?:(?:celkove |mesicni )?spropitne|dyska|dysko|soucet spropitneho)(?: (?:(?:za|v) )?(?:(?:tento|tomto|aktualni|aktualnim) )?mesic(?:i)?)?|tips|чаевые)(?: celkem| total| всего)?"#),
        KXPortalField("blocks", "Блоки заказов", #"zakazkove bloky"#),
        KXPortalField("shifts", "Количество смен", #"(?:pocet (?:(?:odpracovanych|odjetych|dokoncenych) )?(?:smen|bloku)|(?:(?:odpracovane|odjete|dokoncene) )?(?:smeny|bloky))(?: celkem| (?:(?:za|v) )?(?:(?:tento|tomto|aktualni|aktualnim) )?mesic(?:i)?)?|(?:completed )?shifts|смены|количество смен|отработано смен"#),
        KXPortalField("shift_time", "Время смены", #"(?:(?:dnesni|pristi|dalsi) )?(?:smena|blok)|cas (?:smeny|bloku)|(?:next )?shift(?: time)?|(?:следующая |время )?смен[аы]"#),
    ]

    func parse(_ raw: String, explicit: Bool = false) -> String? {
        let v = KXText.clean(raw)
        switch id {
        case "shift_time":
            return KXText.first(v, #"^((?:[01]?\d|2[0-3]):[0-5]\d\s*-\s*(?:[01]?\d|2[0-3]):[0-5]\d)$"#)
        case "blocks":
            return KXText.first(v, #"^(\d{1,5}\s*/\s*\d{1,5})$"#)?.replacingOccurrences(of: " ", with: "")
        case "orders_month", "orders_total", "shifts":
            guard let text = KXText.first(v, #"^(\d{1,8}|\d{1,3}(?: \d{3}){1,2})(?: objednavek| orders| заказов| smen[ay]?| blok[yu]?| shifts| смен)?$"#),
                  let count = Int(text.replacingOccurrences(of: " ", with: "")) else { return nil }
            return String(count)
        case "delay", "rating", "karma":
            let n = KXText.groups(v, #"^([+-]?\s*\d{1,5}(?:[.,]\s*\d{1,2})?)\s*(%|/\s*5|/\s*10|bod[yu]?|points|баллов)?$"#)
            guard n.count == 3 else { return nil }
            let number = n[1].replacingOccurrences(of: ",", with: ".").replacingOccurrences(of: " ", with: "")
            guard let score = Double(number) else { return nil }
            let unit = n[2].replacingOccurrences(of: " ", with: "")
            if id == "delay" {
                guard (unit == "%" || (unit.isEmpty && explicit)), (0...100).contains(score) else { return nil }
                return number
            }
            if unit == "%" { return (0...100).contains(score) ? number + "%" : nil }
            if unit.hasPrefix("/") {
                return score >= 0 && score <= (unit == "/10" ? 10 : 5) ? number + unit : nil
            }
            guard id != "rating" || ((0...5).contains(score) && unit.isEmpty) else { return nil }
            return number
        default:
            let suffix = explicit ? #"(?:kc|czk)?"# : #"(?:kc|czk)"#
            guard var n = KXText.first(v, #"^([+-]? ?(?:(?:\d{1,8}|\d{1,3}(?: \d{3}){1,2})(?:[,.] ?\d{1,2}|, ?-)?|\d{1,3}(?:\.\d{3}){1,2},(?:\d{1,2}|-))) ?"# + suffix + "$") else { return nil }
            n = n.replacingOccurrences(of: " ", with: "")
            if n.contains(",") {
                n = n.replacingOccurrences(of: ".", with: "").replacingOccurrences(of: ",-", with: "").replacingOccurrences(of: ",", with: ".")
            }
            guard let decimal = Decimal(string: n, locale: Locale(identifier: "en_US_POSIX")) else { return nil }
            return NSDecimalNumber(decimal: decimal).stringValue
        }
    }
}

struct KXPortalPacket: Codable {
    var id = UUID()
    var started = Date()
    var values: [String: String] = [:]
    var conflicts: Set<String> = []
    var calendars: [[KXBox]] = []
    var finished = false
    var failed = false

    mutating func add(_ boxes: [KXBox]) {
        guard boxes.count <= 350 else { return }
        var cells: [KXBox] = []
        for row in KXText.rows(boxes) {
            var line: [KXBox] = []
            for item in row where item.text.count <= 160 {
                let t = KXText.clean(item.text)
                if let before = line.last, ["kc", "czk", "%"].contains(t),
                   item.rect.minX - before.rect.maxX < item.rect.height,
                   before.text.last?.isNumber == true {
                    line[line.count - 1] = KXBox(text: before.text + " " + t, rect: before.rect.union(item.rect))
                } else {
                    line.append(KXBox(text: t, rect: item.rect))
                }
            }
            cells.append(contentsOf: line)
        }
        // Persist only schedule tokens from recognizable month grids. Raw screen
        // text, images and microphone audio never cross the process boundary.
        let title = #"^(?:leden|unor|brezen|duben|kveten|cerven|cervenec|srpen|zari|rijen|listopad|prosinec)\s*20\d{2}$"#
        let dateParts = #"^(?:[1-9]|[12]\d|3[01]|(?:ch|hp|l|op)|(?:(?:ch|hp|l|op)\s*)?\d{1,2}[:.]\d{2}(?:\s*-?\s*\d{1,2}\s*[kк])?|-?\s*\d{1,2}\s*[kк])$"#
        if calendars.count < 12,
           let header = cells.first(where: { $0.text.trimmingCharacters(in: CharacterSet(charactersIn: "«»<> ")).range(of: title, options: .regularExpression) != nil }) {
            let tokens = cells.filter { $0.rect.midY > header.rect.midY && $0.text.range(of: dateParts, options: .regularExpression) != nil }
            let grid = [header] + tokens
            if tokens.count >= 5, tokens.contains(where: { $0.text.contains(":") }),
               !calendars.contains(where: { $0.map(\.text) == grid.map(\.text) }) { calendars.append(grid) }
        }

        for label in cells where label.text.first?.isLetter == true {
            for field in KXPortalField.all {
                let text = label.text
                guard let m = field.pattern.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) else { continue }
                if let range = Range(m.range(at: 1), in: text) {
                    if let value = field.parse(String(text[range])) { put(field.id, value) }
                    break
                }
                var ranked: [(CGFloat,String)] = []
                for item in cells where item.text.contains(where: \.isNumber) {
                    let a = label.rect, b = item.rect, h = max(a.height, b.height)
                    let dx = abs(a.midX - b.midX), dy = abs(a.midY - b.midY)
                    guard h > 0, dy < h * 2.45 else { continue }
                    let score: CGFloat
                    if dy < h * 0.55, b.minX >= a.maxX - h / 4, b.minX - a.maxX < 28 * h {
                        score = 0.7 + 0.12 * (b.minX - a.maxX) / h + dy / h
                    } else {
                        guard dy > 0.6 * h, dx < h || abs(a.minX - b.minX) < h / 2 || (a.minX...a.maxX).contains(b.midX) else { continue }
                        if field.money && b.midY < a.midY && !(field.id == "tips" && b.height > a.height * 1.3 && dx < h * 0.5) { continue }
                        score = dy / h + min(1,dx / h) * 0.3 + ((!field.money && b.midY > a.midY) ? 0.65 : 0)
                    }
                    guard let value = field.parse(item.text) else { continue }
                    ranked.append((score, value))
                }
                ranked.sort { $0.0 < $1.0 }
                if let first = ranked.first, ranked.count == 1 || ranked[1].0 - first.0 > 0.2 { put(field.id, first.1) }
                break
            }
        }
    }

    private mutating func put(_ id: String, _ value: String) {
        if let prior = values[id], prior != value { conflicts.insert(id) }
        values[id] = value
    }

    static var file: URL? {
        guard var bundle = Bundle.main.bundleIdentifier else { return nil }
        if bundle.hasSuffix(".Broadcast") { bundle.removeLast(".Broadcast".count) }
        return FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group." + bundle)?
            .appendingPathComponent("KXPortal-v1.json")
    }
    func write() throws {
        guard let url = Self.file else { throw CocoaError(.fileNoSuchFile) }
        try JSONEncoder().encode(self).write(to: url, options: [.atomic, .completeFileProtection])
    }
}
