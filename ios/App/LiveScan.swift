import SwiftUI
import SwiftData
import AVFoundation
import PhotosUI
import ImageIO

private struct KXScanCard: Identifiable, Codable, Equatable {
    var id = UUID()
    var name = ""
    var address = ""
    var bags: Int?
    var tip: Int64?
    var window = ""
    var completedMinute: Int?
    var completedDay: String?
    var sourcePosition: Int?
    var isRohlikPoint: Bool?
    var floor = ""
    var cargo = ""
    var updateID: UUID?
    var edited = false
    var manual = false
    var conflicting = false
    var reviewReason: String?

    static func canonical(_ s: String) -> String {
        KXText.clean(s).filter { $0.isLetter || $0.isNumber || $0 == "/" }
    }
    var key: String { Self.canonical(address) }
    var nameKey: String { Self.canonical(name) }
    var cargoKey: String { Self.canonical(cargo) }
    var identity: KXOrderIdentity {
        KXOrderIdentity(address: address, bags: bags ?? -1, tips: tip, name: name, cargo: cargo, isRohlikPoint: isRohlikPoint)
    }
    var readablePointRecipient: Bool {
        !cargoKey.isEmpty || KXOrderIdentity.nameKey(name).split(separator: " ").count >= 2
    }

    static func addressMatches(_ a: String, _ b: String) -> Bool {
        let x = canonical(a), y = canonical(b)
        guard !x.isEmpty, !y.isEmpty else { return false }
        if x == y { return true }
        func street(_ value: String) -> String { canonical(String(value.split(separator: ",", maxSplits: 1).first ?? "")) }
        func withoutPostal(_ value: String) -> String {
            canonical(value.replacingOccurrences(of: #"\s+\d{3}\s?\d{2}$"#, with: "", options: .regularExpression))
        }
        // A clipped city/postcode may enrich a unique street. Two explicit towns never collapse.
        return x == street(b) || y == street(a) || x == withoutPostal(b) || y == withoutPostal(a)
    }

    static func closeText(_ a: String, _ b: String, limit: Int = 2) -> Bool {
        if a == b { return true }
        guard min(a.count,b.count) >= 4, abs(a.count-b.count) <= limit else { return false }
        let left = Array(a), right = Array(b)
        var costs = Array(0...right.count)
        for (i,c) in left.enumerated() {
            var diagonal = costs[0]
            costs[0] = i+1
            for (j,d) in right.enumerated() {
                let up = costs[j+1]
                costs[j+1] = min(up+1,costs[j]+1,diagonal+(c == d ? 0 : 1))
                diagonal = up
            }
        }
        return costs[right.count] <= limit
    }

    func samePerson(_ other: KXScanCard) -> Bool {
        if nameKey.isEmpty || other.nameKey.isEmpty { return true }
        if isRohlikPoint == true || other.isRohlikPoint == true {
            return KXOrderIdentity.nameKey(name) == KXOrderIdentity.nameKey(other.name)
        }
        if nameKey == other.nameKey { return true }
        let x = KXText.clean(name).split(separator: " ").sorted()
        let y = KXText.clean(other.name).split(separator: " ").sorted()
        if x.count == 1, y.contains(x[0]) { return true }
        if y.count == 1, x.contains(y[0]) { return true }
        return x == y || Self.closeText(nameKey,other.nameKey)
    }

    func compatibleIdentity(_ other: KXScanCard) -> Bool {
        Self.addressMatches(address,other.address) && samePerson(other) &&
            (bags == nil || other.bags == nil || bags == other.bags) &&
            (cargoKey.isEmpty || other.cargoKey.isEmpty || cargoKey == other.cargoKey)
    }

    func distinctPointRecipient(_ other: KXScanCard) -> Bool {
        guard isRohlikPoint == true || other.isRohlikPoint == true else { return false }
        if !cargoKey.isEmpty && !other.cargoKey.isEmpty { return cargoKey != other.cargoKey }
        let a = KXOrderIdentity.nameKey(name), b = KXOrderIdentity.nameKey(other.name)
        return !a.isEmpty && !b.isEmpty && a != b
    }

    func couldBeRepeat(_ other: KXScanCard) -> Bool {
        if (isRohlikPoint == true || other.isRohlikPoint == true),
           !cargoKey.isEmpty, !other.cargoKey.isEmpty, cargoKey != other.cargoKey { return false }
        guard !nameKey.isEmpty, !other.nameKey.isEmpty,
              samePerson(other) || ((isRohlikPoint == true || other.isRohlikPoint == true) && Self.closeText(nameKey,other.nameKey)),
              key.filter(\.isNumber) == other.key.filter(\.isNumber) else { return false }
        return Self.closeText(key,other.key)
    }

    func same(_ other: KXScanCard) -> Bool {
        guard !key.isEmpty, key == other.key, key.contains(where: \.isNumber),
              let bags, let tip else { return false }
        return other.bags == bags && other.tip == tip && identity.comparison(with: other.identity) == .duplicate
    }
    func same(_ customer: Customer) -> Bool {
        guard let bags, let tip, bags == customer.bags, tip == customer.tipsHellers else { return false }
        guard !key.isEmpty, key.contains(where: \.isNumber), key == Self.canonical(customer.address) else { return false }
        return identity.comparison(with: KXOrderIdentity(address: customer.address, bags: customer.bags, tips: customer.tipsHellers,
            name: customer.displayName, cargo: customer.cargo, isRohlikPoint: customer.isRohlikPoint)) == .duplicate
    }

    mutating func complete(from next: KXScanCard) {
        guard !edited else { return }
        if name.isEmpty || (samePerson(next) && next.name.count > name.count) { name = next.name }
        if !edited && Self.addressMatches(address,next.address) && next.address.count > address.count { address = next.address }
        if completedMinute == nil { completedMinute = next.completedMinute }
        if completedDay == nil { completedDay = next.completedDay }
        if sourcePosition == nil { sourcePosition = next.sourcePosition }
        if next.isRohlikPoint == true { isRohlikPoint = true }
        if floor.isEmpty { floor = next.floor }
        if cargo.isEmpty { cargo = next.cargo }
        if window.isEmpty { window = next.window }
        if let n = next.bags {
            if let bags, bags != n { conflicting = true } else { bags = n }
        }
        if let t = next.tip {
            if let tip, tip != t { conflicting = true } else { tip = t }
        }
    }

    static func day(_ text: String, calendar: Calendar = .current) -> Date? {
        let fields = KXText.groups(text, #"^(\d{4})-(\d{2})-(\d{2})$"#)
        guard fields.count == 4, let year = Int(fields[1]), let month = Int(fields[2]), let day = Int(fields[3]),
              (2000...2200).contains(year), (1...12).contains(month), (1...31).contains(day),
              let date = calendar.date(from: DateComponents(year: year, month: month, day: day)) else { return nil }
        let check = calendar.dateComponents([.year,.month,.day], from: date)
        return check.year == year && check.month == month && check.day == day ? date : nil
    }

    static func dayKey(_ date: Date, calendar: Calendar = .current) -> String {
        let fields = calendar.dateComponents([.year,.month,.day], from: date)
        return String(format: "%04d-%02d-%02d", fields.year ?? 0, fields.month ?? 0, fields.day ?? 0)
    }

    func explicitCompletion(calendar: Calendar = .current) -> Date? {
        guard let completedDay, let day = Self.day(completedDay, calendar: calendar), let minute = completedMinute else { return nil }
        return calendar.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: day)
    }

    func possibleCompletions(in window: DateInterval, calendar: Calendar = .current) -> [Date] {
        guard let minute = completedMinute else { return [] }
        let first = calendar.dateInterval(of: .minute, for: window.start)?.start ?? window.start
        if completedDay != nil {
            guard let stamp = explicitCompletion(calendar: calendar), first <= stamp, stamp <= window.end else { return [] }
            return [stamp]
        }
        let firstDay = calendar.startOfDay(for: window.start)
        let span = calendar.dateComponents([.day], from: firstDay, to: calendar.startOfDay(for: window.end)).day ?? 0
        guard (0...7).contains(span) else { return [] }
        return (0...span).compactMap { offset in
            guard let day = calendar.date(byAdding: .day, value: offset, to: firstDay),
                  let stamp = calendar.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: day),
                  first <= stamp, stamp <= window.end else { return nil }
            return stamp
        }
    }

    func historyProblem(in window: DateInterval?, calendar: Calendar = .current) -> String? {
        if let minute = completedMinute, !(0...1439).contains(minute) { return "Время доставки не распознано корректно. Исправьте время." }
        if let completedDay {
            guard let day = Self.day(completedDay, calendar: calendar) else { return "Дата доставки не распознана корректно. Исправьте дату." }
            if let window, !(calendar.startOfDay(for: window.start) <= day && day <= calendar.startOfDay(for: window.end)) {
                return "Дата доставки вне периода этой трассы. Исключите карточку или исправьте дату."
            }
        }
        // History often omits the date, or crops the entire delivery header. An
        // optional timestamp corroborates identity; it is not a required field.
        // Never manufacture a timestamp when several days could fit the reading.
        guard let window, completedMinute != nil else { return nil }
        if completedDay != nil, explicitCompletion(calendar: calendar) == nil {
            return "Дата доставки не распознана корректно. Исправьте дату."
        }
        return possibleCompletions(in: window, calendar: calendar).isEmpty
            ? "Дата или время доставки вне периода этой трассы. Исключите карточку или исправьте данные." : nil
    }

    var summary: String {
        let count = bags.map { String($0) } ?? "?"
        let amount = tip.map { KXFormat.money($0) } ?? "?"
        return "Ташки \(count)  ·  Чаевые \(amount)"
    }
}

private struct KXScanBatch {
    var id = UUID()
    var orders: Int?
    var kilometers: Double?
    var cards: [KXScanCard] = []
    var frames: [CGRect] = []
    var quality: Float = 0

    mutating func applyKnownPoints(_ addresses: Set<String>) {
        guard !addresses.isEmpty else { return }
        for index in cards.indices where addresses.contains(AddressMark.canonical(cards[index].address)) {
            cards[index].isRohlikPoint = true
        }
    }

    init(boxes: [KXBox]) {
        guard !boxes.isEmpty, boxes.count < 400 else { return }
        let symbols = boxes.filter { $0.symbol == "rohlikPoint" }
        let textBoxes = boxes.filter { $0.symbol == nil && !$0.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        guard !textBoxes.isEmpty else { return }
        quality = textBoxes.reduce(Float.zero) { $0 + $1.confidence } / Float(textBoxes.count)
        let rows = KXText.rows(textBoxes)
        let lines = rows.map { row in
            row.map(\.text).joined(separator: " ").trimmingCharacters(in: .whitespacesAndNewlines)
        }
        // A counter may close the camera, so every value needs its dashboard
        // caption. Flattening the whole screen can pair another column's number
        // with a cropped label, or mistake history totals / navigation km for a plan.
        let countCaption = #"(?:zbyv(?:a|ajic[iy])?\.?\s*zakaz(?:ek|ky)|pocet\s+objednavek|remaining\s+orders|осталось\s+заказов)"#
        let distanceCaption = #"(?:zbyvajici\s+trasa|vzdalenost|trasa|маршрут)"#
        let countValues = Self.inlineValues(textBoxes, pattern: #"\b"# + countCaption + #"\s*[:.]?\s*(\d{1,3})(?!\d|[.,]\d)\b"#)
            + Self.gridValues(textBoxes, caption: "^" + countCaption + #"\s*[:.]?$"#,
                              continuation: #"^zakaz(?:ek|ky)\s*[:.]?$"#, number: #"^(\d{1,3})$"#)
        let counts = Set(countValues.compactMap(Int.init))
        if counts.count == 1, let value = counts.first, (1...250).contains(value) { orders = value }
        let distanceValues = Self.inlineValues(textBoxes, pattern: #"\b"# + distanceCaption + #"\s*[:.]?\s*(\d{1,4}(?:[.,]\d{1,2})?)\s*km\b"#)
            + Self.gridValues(textBoxes, caption: "^" + distanceCaption + #"\s*[:.]?$"#,
                              continuation: #"^trasa\s*[:.]?$"#, number: #"^(\d{1,4}(?:[.,]\d{1,2})?)\s*km$"#)
        let distances = Set(distanceValues.compactMap { Double($0.replacingOccurrences(of: ",", with: ".")) })
        if distances.count == 1, let value = distances.first, value.isFinite, (0.01...2000).contains(value) { kilometers = value }

        var anchors: [(begin: Int, end: Int, address: String)] = []
        let banned = #"(?i)^(?:praha\s*\d|zakazk|odjet|odchylka|teplota|zbyv|sklad|planov|navigovat|liboc\b|objedn|doru|task|patro|cena|dysko|rampa|cargo|platba|poschod|vchod|zvonek|id\b|telefon|vaha|cislo|bali[ck]|kuryr|soucet|typ platby|placeno|historie|seznam|vyzved|trasa\b|poznam|naklad|celkem|zakaznik|spropitne|payment|total|price|tips?\b|истори|заказ|список|скан|сверк|начисл|чаев|кольц|маршрут|достав|очеред|сумма|закры|history|order\s*(?:history|list|count)|customer\s*list|remaining|delivery\s*history|prehled|zpet\b)"#
        func excluded(_ value: String) -> Bool { KXText.clean(value).range(of: banned, options: .regularExpression) != nil }
        let street = #"(?i)^[\p{L}\d][\p{L}\d .’'/-]{0,80}\s+\d{1,5}[a-z]?(?:/\d{1,5}[a-z]?)?(?:\s*,.*|\s+\p{L}.*\d{3}\s?\d{2})?$"#
        for i in lines.indices {
            if let end = anchors.last?.end, i <= end { continue }
            var begin = i, end = i
            var value = lines[i].replacingOccurrences(of: #"(\d)\s*/\s*(\d)"#, with: "$1/$2", options: .regularExpression)
            if value.range(of: #"^\d{1,5}[a-zA-Z]?(?:/\d{1,5}[a-zA-Z]?)?\s*,"#, options: .regularExpression) != nil, i > 0 {
                begin -= 1
                value = lines[begin] + " " + value
            }
            value = value.replacingOccurrences(of: #"(?i)\s+(?:patro\b|pl[aá]nov|objedn|\d{1,2}:\d\d\b).*$"#, with: "", options: .regularExpression)
            guard !excluded(value),
                  value.range(of: street, options: .regularExpression) != nil,
                  value.prefix(while: { $0 != "," }).contains(where: \.isLetter),
                  value.range(of: #"(?i)\b(?:km|kč|kc|czk|kg)\b"#, options: .regularExpression) == nil,
                  value.range(of: #"\b\d{1,2}:\d{2}\b"#, options: .regularExpression) == nil else { continue }
            let postal = #"\s+\d{3}\s?\d{2}$"#
            if value.range(of: postal, options: .regularExpression) != nil {
                if !value.replacingOccurrences(of: postal, with: "", options: .regularExpression).contains(where: \.isNumber) { continue }
            } else if lines.indices.contains(i+1) {
                let next = lines[i+1]
                if next.range(of: postal, options: .regularExpression) != nil,
                   !next.replacingOccurrences(of: postal, with: "", options: .regularExpression).contains(where: \.isNumber) {
                    value += (value.hasSuffix(",") ? " " : ", ") + next
                    end += 1
                }
            }
            anchors.append((begin, end, value))
        }

        let namePattern = #"^[\p{L}][\p{L} .'’\-]{1,69}$"#
        func name(_ raw: String) -> String? {
            let candidate = raw.replacingOccurrences(of: #"^[\s▲△⚠!›>•]+"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: #"^(?:\[\s*\d{1,3}\s*\]\s*|#?\d{1,3}[.)\]]?\s+|[AΔIl]\]?\s+(?=\p{L}{2}))"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: #"\s*\(.*$"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: #"\s*[>›»]+\s*$"#, with: "", options: .regularExpression)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            guard !excluded(candidate), (2...70).contains(candidate.count),
                  candidate.range(of: namePattern, options: .regularExpression) != nil else { return nil }
            return candidate
        }
        let headers: [(begin: Int, name: String, position: Int?)] = anchors.enumerated().map { index, anchor in
            let lower = max(index == 0 ? 0 : anchors[index-1].end+1, anchor.begin-6)
            var begin = anchor.begin
            var person = ""
            var position: Int?
            if lower < anchor.begin {
                for i in stride(from: anchor.begin-1, through: lower, by: -1) {
                    if let found = name(lines[i]) {
                        begin = i; person = found
                        position = KXText.first(lines[i], #"^(?:\[\s*|#?)(\d{1,3})(?:[.)\]]?\s+)"#).flatMap(Int.init)
                        break
                    }
                    if lines[i].range(of: #"(?i)(?:ta[sš]k|d[yý]s|spropit|cargo|patro|cena|a\s*\[)"#, options: .regularExpression) != nil { break }
                }
                // Vision can split “Doručeno v”, the date and the clock into
                // separate rows. Keep the whole header, not just its last row.
                while begin > lower {
                    let preceding = KXText.clean(lines[begin-1])
                    guard preceding.range(of: #"(?:\b\d{1,2}:\d{2}\b|^doruceno\b|^\d{1,2}[., ]+\s*\d{1,2}[., ]+\s*\d{4}$)"#, options: .regularExpression) != nil else { break }
                    begin -= 1
                }
            }
            return (begin,person,position)
        }
        for (index, anchor) in anchors.enumerated() {
            let from = headers[index].begin
            let to = index+1 == anchors.count ? lines.count : headers[index+1].begin
            guard from <= anchor.begin, to > anchor.end else { continue }
            let labels = lines[from..<anchor.begin].joined(separator: " ")
            let detailStart = anchor.end+1
            var detailEnd = min(to,detailStart+14)
            if detailStart < detailEnd {
                for i in detailStart..<detailEnd {
                    if lines[i].range(of: #"(?i)^(?:navigovat|pl[aá]nov|\d\d?:\d\d\s*[-–]|historie|история|seznam|zp[eě]t|celkem\b|soucet\b|order history)"#, options: .regularExpression) != nil {
                        detailEnd = i; break
                    }
                }
            }
            let body = KXText.clean(lines[detailStart..<detailEnd].joined(separator: " "))
            let detailBoxes = rows[detailStart..<detailEnd].flatMap { $0 }
            var card = KXScanCard()
            card.address = anchor.address
            card.name = headers[index].name
            card.sourcePosition = headers[index].position
            card.window = KXText.first(labels, #"((?:[01]?\d|2[0-3]):[0-5]\d\s*[-–—]\s*(?:[01]?\d|2[0-3]):[0-5]\d)"#) ?? ""
            let deliveryText = Self.deliveryHeader(Array(rows[from..<anchor.begin]).flatMap { $0 }) + " " + body
            let stamp = KXText.groups(deliveryText, #"\bdoruceno\s*(?:v\s*)?:?\s*(?:\d{1,2}[., ]+\s*\d{1,2}[., ]+\s*\d{4}\s+)?([01]?\d|2[0-3]):([0-5]\d)(?!\d|\s*-)"#)
            if stamp.count == 3, let hour = Int(stamp[1]), let minute = Int(stamp[2]) { card.completedMinute = hour*60+minute }
            let day = KXText.groups(deliveryText, #"\bdoruceno\s*(?:v\s*)?:?\s*(\d{1,2})[., ]+\s*(\d{1,2})[., ]+\s*(\d{4})(?!\d)"#)
            if day.count == 4, let d = Int(day[1]), let m = Int(day[2]), let y = Int(day[3]) {
                // Keep invalid dates visible for manual correction; never silently roll February 30 into March.
                card.completedDay = String(format: "%04d-%02d-%02d", y,m,d)
            }
            card.floor = KXText.first(body, #"\bpatro\s*[:.]?\s*(-?\d{1,3}|prizemi|suteren)"#) ?? ""
            card.cargo = KXText.first(body, #"\bcargo\s*[:.]?\s*([a-z0-9-]{1,12})"#)?.uppercased() ?? ""
            card.bags = Self.bags(body)
            card.tip = Self.tips(detailBoxes)
            // An address and a generic nearby heading are not enough. Require an order field.
            let hasDetails = card.bags != nil || card.tip != nil || !card.cargo.isEmpty
            let hasHeader = !card.name.isEmpty && (!card.window.isEmpty || card.completedMinute != nil)
            guard hasDetails || hasHeader else { continue }
            let first = from
            let last = max(anchor.end,detailEnd-1)
            var rect = rows[first...last].flatMap { $0 }.reduce(CGRect.null) { $0.union($1.rect) }
            let addressBottom = rows[anchor.end].map { $0.rect.maxY }.max() ?? rect.minY
            let bodyBottom = detailBoxes.map { $0.rect.maxY }.max() ?? addressBottom
            let pointMarkers = symbols.filter { marker in
                marker.rect.midY > addressBottom && marker.rect.midY <= bodyBottom + min(0.012, marker.rect.height/2) &&
                    marker.rect.midX >= rect.minX && marker.rect.midX <= 1
            }
            if !pointMarkers.isEmpty {
                card.isRohlikPoint = true
                for marker in pointMarkers { rect = rect.union(marker.rect) }
            }
            guard rect.width > 0, rect.height > 0 else { continue }
            cards.append(card)
            frames.append(rect.insetBy(dx:-0.006,dy:-0.004).intersection(CGRect(x:0,y:0,width:1,height:1)))
        }
    }

    private static func inlineValues(_ boxes: [KXBox], pattern: String) -> [String] {
        guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { return [] }
        return boxes.flatMap { box in
            let text = KXText.clean(box.text)
            return regex.matches(in: text, range: NSRange(text.startIndex..., in: text)).compactMap { match in
                Range(match.range(at: 1), in: text).map { String(text[$0]) }
            }
        }
    }

    private static func gridValues(_ boxes: [KXBox], caption: String, continuation: String, number: String) -> [String] {
        var labels = boxes.filter { KXText.clean($0.text).range(of: caption, options: .regularExpression) != nil }
        for box in boxes where KXText.clean(box.text).range(of: continuation, options: .regularExpression) != nil {
            if let above = boxes.first(where: { candidate in
                let word = KXText.clean(candidate.text)
                return word.range(of: #"^zbyv(?:a|ajic[iy])?\.?$"#, options: .regularExpression) != nil &&
                    candidate.rect.midY < box.rect.midY && box.rect.minY - candidate.rect.maxY < max(candidate.rect.height*2,0.035) &&
                    abs(candidate.rect.midX-box.rect.midX) < max(candidate.rect.width,box.rect.width)*0.55
            }) {
                labels.append(KXBox(text: above.text+" "+box.text, rect: above.rect.union(box.rect)))
            }
        }
        return labels.flatMap { label -> [String] in
            // Vision can split an inline caption and value into separate boxes.
            // Keep a close right-hand neighbor, never concatenate other columns.
            let sameRow = boxes.compactMap { value -> String? in
                guard let amount = KXText.first(KXText.clean(value.text), number) else { return nil }
                let height = max(label.rect.height, value.rect.height)
                let gap = value.rect.minX-label.rect.maxX
                guard abs(value.rect.midY-label.rect.midY) <= height*0.55,
                      gap >= -0.008, gap <= max(height*4,0.08) else { return nil }
                let obstructed = boxes.contains { other in
                    other != label && other != value && other.text.contains(where: { $0.isLetter || $0.isNumber }) &&
                        abs(other.rect.midY-label.rect.midY) <= max(height,other.rect.height)*0.55 &&
                        other.rect.minX >= label.rect.maxX-0.004 && other.rect.maxX <= value.rect.minX+0.004
                }
                return obstructed ? nil : amount
            }
            if !sameRow.isEmpty { return sameRow }
            let candidates = boxes.compactMap { value -> (String,CGFloat)? in
                guard let amount = KXText.first(KXText.clean(value.text),number) else { return nil }
                let gap = value.rect.minY-label.rect.maxY
                guard gap >= -0.008, gap <= max(label.rect.height*5,0.10),
                      abs(value.rect.midX-label.rect.midX) <= max(label.rect.width*0.45,value.rect.width*0.6)+0.018 else { return nil }
                return (amount,gap)
            }.sorted { $0.1 < $1.1 }
            guard let first = candidates.first else { return [] }
            // Two different values on the same baseline are ambiguous, even if
            // an OCR implementation happens to return one of them first.
            return candidates.filter { abs($0.1-first.1) <= 0.008 }.map { $0.0 }
        }
    }

    private static func deliveryHeader(_ boxes: [KXBox]) -> String {
        let delivered = boxes.first { KXText.clean($0.text).contains("doruceno") }
        let ordered = boxes.first { KXText.clean($0.text).contains("objednano na") }
        let selected: [KXBox]
        if let delivered, let ordered, delivered != ordered, delivered.rect.midX < ordered.rect.minX {
            selected = boxes.filter { box in
                let text = KXText.clean(box.text)
                return !text.contains("objednano na") &&
                    (box.rect.midX < ordered.rect.minX || (box.rect.minX < ordered.rect.minX && text.range(of: #"\d{1,2}[., ]+\s*\d{1,2}[., ]+\s*\d{4}"#, options: .regularExpression) != nil))
            }
        } else { selected = boxes }
        // A single Vision box can contain both column labels. Removing only
        // the right-hand label preserves the left date/time; the time parser
        // explicitly rejects the planned delivery-window range that follows.
        return KXText.clean(KXText.rows(selected).flatMap { $0.map(\.text) }.joined(separator: " "))
            .replacingOccurrences(of: #"\bobjednano\s+na\b"#, with: "", options: .regularExpression)
    }

    private static func tips(_ boxes: [KXBox]) -> Int64? {
        let label = #"\b(?:d\s*[yÿ]\s*[s58]\s*k\s*[o0]|spropitne|tips?|чаевые)\s*[:.]?\s*"#
        func money(_ text: String) -> Int64? {
            guard let amount = KXText.first(KXText.clean(text), #"^(\d{1,5}(?:\s\d{3})*(?:[.,]\s*\d{1,2})?)\s*(?:k\s*[ce]|czk)\b"#),
                  let value = Double(amount.replacingOccurrences(of: " ", with: "").replacingOccurrences(of: ",", with: ".")),
                  value.isFinite, (0...999_999.99).contains(value) else { return nil }
            return Int64((value*100).rounded())
        }
        var labels: [KXBox] = []
        var inline: [Int64] = []
        for box in boxes {
            let text = KXText.clean(box.text)
            guard let range = text.range(of: label,options: .regularExpression) else { continue }
            labels.append(box)
            if let value = money(String(text[range.upperBound...])) { inline.append(value) }
        }
        if !inline.isEmpty { return Set(inline).count == 1 ? inline[0] : nil }
        guard labels.count == 1, let tipLabel = labels.first else { return nil }
        let amounts = boxes.compactMap { box in money(box.text).map { (box,$0) } }.sorted { $0.0.rect.midY < $1.0.rect.midY }
        let prices = boxes.filter { KXText.clean($0.text).range(of: #"^ce\s*na\s*[:.]?\s*$"#,options: .regularExpression) != nil }
        if prices.count == 1, let priceLabel = prices.first {
            // In the actual two-column screen both amounts end in one column.
            // Their vertical order, not nearest raw Y alone, distinguishes the
            // potentially large price from the following Dýško on a tilted photo.
            guard amounts.count == 2, priceLabel.rect.midY < tipLabel.rect.midY else { return nil }
            let labelStep = tipLabel.rect.midY-priceLabel.rect.midY
            let valueStep = amounts[1].0.rect.midY-amounts[0].0.rect.midY
            guard valueStep >= labelStep*0.35, valueStep <= labelStep*2.5,
                  abs(amounts[0].0.rect.maxX-amounts[1].0.rect.maxX) < max(amounts[0].0.rect.width,amounts[1].0.rect.width)*0.65+0.02 else { return nil }
            return amounts[1].1
        }
        guard amounts.count == 1, let amount = amounts.first else { return nil }
        let gap = amount.0.rect.midY-tipLabel.rect.midY
        guard gap >= -max(tipLabel.rect.height,amount.0.rect.height)*0.55,
              gap <= max(tipLabel.rect.height,amount.0.rect.height)*3.2,
              amount.0.rect.minX >= tipLabel.rect.minX-0.02 else { return nil }
        return amount.1
    }

    private static func bags(_ s: String) -> Int? {
        let value = s.replacingOccurrences(of: #"(?<=[(\[])o(?=[)\]])"#, with: "0", options: .regularExpression)
        let terms = KXText.groups(value, #"\ba\s*[\[(]\s*(\d{1,3})\s*[\])][\s+\-]*c\s*[\[(]\s*(\d{1,3})\s*[\])][\s+\-]*f\s*[\[(]\s*(\d{1,3})\s*[\])]"#)
        let total = KXText.first(value, #"(?:f\s*[\[(]\s*\d{1,3}\s*[\])]\s*[-=]?\s*[\[(]|=\s*[\[(]?)\s*(\d{1,3})\s*[\])]?"#).flatMap(Int.init)
        if terms.count == 4 {
            let sum = terms.dropFirst().compactMap { Int($0) }.reduce(0, +)
            if let total, total != sum { return nil }
            return (0...999).contains(sum) ? sum : nil
        }
        if let total, total >= 0 { return total }
        return KXText.first(value, #"\b(?:t\s*a\s*[sd]\s*k(?:[yuaei])?|bags?|пакет(?:ов|ы)?)\s*[:.]?\s*(\d{1,3})\b"#).flatMap(Int.init)
    }
}

private final class KXCamera: NSObject, ObservableObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "cz.courierledger.ios.camera", qos: .userInitiated)
    private var device: AVCaptureDevice?
    private var lastTime: TimeInterval = -100
    private var requested = false
    @Published var batch = KXScanBatch(boxes: [])
    @Published var message = ""

    func run(_ on: Bool) {
        queue.async { [weak self] in
            guard let self else { return }
            self.requested = on
            if !on {
                if self.session.isRunning { self.session.stopRunning() }
                return
            }
            switch AVCaptureDevice.authorizationStatus(for: .video) {
            case .authorized: self.start()
            case .notDetermined:
                AVCaptureDevice.requestAccess(for: .video) { [weak self] allowed in
                    guard let self else { return }
                    self.queue.async {
                        guard self.requested else { return }
                        if allowed { self.start() } else { self.fail() }
                    }
                }
            default: self.fail()
            }
        }
    }

    private func start() {
        if device == nil {
            guard let rear = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .back),
                  let input = try? AVCaptureDeviceInput(device: rear) else { fail(); return }
            session.beginConfiguration()
            if session.canSetSessionPreset(.hd1920x1080) { session.sessionPreset = .hd1920x1080 }
            guard session.canAddInput(input) else { session.commitConfiguration(); fail(); return }
            session.addInput(input)
            let output = AVCaptureVideoDataOutput()
            output.alwaysDiscardsLateVideoFrames = true
            output.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: Int(kCVPixelFormatType_420YpCbCr8BiPlanarFullRange)]
            output.setSampleBufferDelegate(self, queue: queue)
            guard session.canAddOutput(output) else {
                session.removeInput(input)
                session.commitConfiguration()
                fail()
                return
            }
            session.addOutput(output)
            session.commitConfiguration()
            device = rear
        }
        if !session.isRunning { session.startRunning() }
        DispatchQueue.main.async { self.message = "" }
    }

    private func fail() {
        DispatchQueue.main.async { self.message = "Камера недоступна. Разрешите доступ в настройках iPhone или выберите снимки." }
    }

    func configure(zoom: CGFloat, light: Bool, point: CGPoint? = nil) {
        queue.async { [weak self] in
            guard let d = self?.device else { return }
            do {
                try d.lockForConfiguration()
                defer { d.unlockForConfiguration() }
                d.videoZoomFactor = max(d.minAvailableVideoZoomFactor, min(zoom, d.maxAvailableVideoZoomFactor))
                if d.hasTorch, d.isTorchModeSupported(light ? .on : .off) { d.torchMode = light ? .on : .off }
                if let p = point {
                    if d.isFocusPointOfInterestSupported, d.isFocusModeSupported(.autoFocus) {
                        d.focusPointOfInterest = p
                        d.focusMode = .autoFocus
                    }
                    if d.isExposurePointOfInterestSupported, d.isExposureModeSupported(.continuousAutoExposure) {
                        d.exposurePointOfInterest = p
                        d.exposureMode = .continuousAutoExposure
                    }
                }
            } catch { self?.fail() }
        }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        guard requested, session.isRunning else { return }
        let now = ProcessInfo.processInfo.systemUptime
        guard now - lastTime >= 0.21 else { return }
        lastTime = now
        autoreleasepool {
            do {
                let shot = KXScanBatch(boxes: try KXVision.read(sampleBuffer, orientation: .right))
                DispatchQueue.main.async { self.batch = shot }
            } catch {
                DispatchQueue.main.async { self.message = "Не удалось прочитать кадр. Попробуйте снимок экрана." }
            }
        }
    }
}

private final class KXPreviewSurface: UIView {
    override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
    var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    var onFocus: ((CGPoint) -> Void)?
    @objc func focus(_ recognizer: UITapGestureRecognizer) {
        onFocus?(preview.captureDevicePointConverted(fromLayerPoint: recognizer.location(in: self)))
    }
}

private struct KXPreview: UIViewRepresentable {
    let camera: KXCamera
    let onFocus: (CGPoint) -> Void
    func makeUIView(context: Context) -> KXPreviewSurface {
        let view = KXPreviewSurface()
        view.preview.session = camera.session
        view.preview.videoGravity = .resizeAspect
        if let connection = view.preview.connection, connection.isVideoRotationAngleSupported(90) {
            connection.videoRotationAngle = 90
        }
        view.onFocus = onFocus
        view.addGestureRecognizer(UITapGestureRecognizer(target: view, action: #selector(KXPreviewSurface.focus(_:))))
        return view
    }
    func updateUIView(_ uiView: KXPreviewSurface, context: Context) {
        uiView.onFocus = onFocus
    }
    static func dismantleUIView(_ uiView: KXPreviewSurface, coordinator: ()) {
        uiView.preview.session = nil
    }
}

private struct KXDayRun: Codable, Equatable, Identifiable {
    var id = UUID()
    var type = RouteType.ot
    var count = ""
}
enum LiveScanPurpose: Equatable {
    case capture
    case reconciliation
}

private struct KXScanOrderAnchor: Codable, Equatable {
    var address: String
    var name: String
    var nameKey: String { KXText.clean(name).split(separator: " ").sorted().joined(separator: " ") }
    var key: String { KXScanCard.canonical(address) + "|" + nameKey }
    init(_ card: KXScanCard) { address = card.address; name = card.name }
}

private struct KXScanOrderHint: Codable, Equatable {
    var before: KXScanOrderAnchor
    var after: KXScanOrderAnchor
}

private struct KXScanDraft: Codable, Equatable {
    var runs: [KXDayRun] = []
    var count = ""
    var distance = ""
    var type = RouteType.ot
    var warehouse = Warehouse.liboc
    var cards: [KXScanCard] = []
    // Optional fields preserve older saved drafts rather than discarding their work.
    var acceptedCount: Int?
    var acceptedDistance: Double?
    var planConfirmed: Bool?
    var heldCards: [KXScanCard]?
    var ignoredReadings: [String]?
    var orderHints: [KXScanOrderHint]?
    var recentCardIDs: [UUID]?

    var held: [KXScanCard] { heldCards ?? [] }
    var planned: Int { acceptedCount ?? Int(count) ?? 0 }
    var newCount: Int { cards.filter { $0.updateID == nil }.count }
    var planReady: Bool { planConfirmed == true && (1...250).contains(planned) }
    var recentCards: [KXScanCard] {
        guard let recentCardIDs else { return Array(cards.suffix(4).reversed()) }
        return recentCardIDs.reversed().compactMap { id in cards.first { $0.id == id } }
    }

    private mutating func recordRead(_ id: UUID) {
        if recentCardIDs == nil { recentCardIDs = [] }
        recentCardIDs?.removeAll { $0 == id }
        recentCardIDs?.append(id)
        if let count = recentCardIDs?.count, count > 4 { recentCardIDs?.removeFirst(count-4) }
    }

    func acceptedIndex(for card: KXScanCard, existing: [Customer], reconciling: Bool) -> Int? {
        if reconciling {
            guard let item = Self.matchingCustomer(card,in: existing) else { return nil }
            return cards.firstIndex { $0.updateID == item.id && $0.tip != nil && !$0.conflicting &&
                (card.tip == nil || card.tip == $0.tip) &&
                (card.completedDay == nil || $0.completedDay == nil || card.completedDay == $0.completedDay) &&
                (card.completedMinute == nil || $0.completedMinute == nil || card.completedMinute == $0.completedMinute) }
        }
        return captureIndex(for: card)
    }

    static func signature(_ card: KXScanCard) -> String {
        [card.key,card.nameKey,card.bags.map(String.init) ?? "?",card.tip.map(String.init) ?? "?",card.window,card.cargoKey,card.completedDay ?? "?",card.completedMinute.map(String.init) ?? "?",card.isRohlikPoint == true ? "point" : "?"].joined(separator:"|")
    }

    mutating func hold(_ card: KXScanCard, reason: String) {
        let key = Self.signature(card)
        guard !(ignoredReadings ?? []).contains(key) else { return }
        if let index = held.firstIndex(where:{ Self.signature($0) == key || ($0.key == card.key && $0.samePerson(card) && $0.completedDay == card.completedDay && $0.completedMinute == card.completedMinute) }) {
            heldCards?[index].complete(from:card)
            return
        }
        var copy = card
        copy.reviewReason = reason
        if heldCards == nil { heldCards = [] }
        heldCards?.append(copy)
    }

    mutating func discardHeld(_ card: KXScanCard) {
        if ignoredReadings == nil { ignoredReadings = [] }
        ignoredReadings?.append(Self.signature(card))
        heldCards?.removeAll { $0.id == card.id }
    }

    private static func compatibleCustomers(_ card: KXScanCard, in existing: [Customer]) -> [Customer] {
        existing.filter { item in
            guard KXScanCard.addressMatches(item.address,card.address) else { return false }
            let cargo = KXScanCard.canonical(item.cargo ?? "")
            if !card.cargoKey.isEmpty && !cargo.isEmpty && card.cargoKey != cargo { return false }
            if let bags = card.bags, item.bags >= 0, bags != item.bags { return false }
            var old = KXScanCard()
            old.name = item.displayName
            old.isRohlikPoint = item.isRohlikPoint
            if card.isRohlikPoint == true || item.isRohlikPoint == true {
                let commonCargo = !card.cargoKey.isEmpty && !cargo.isEmpty && card.cargoKey == cargo
                if !commonCargo && (card.nameKey.isEmpty || KXScanCard.canonical(item.displayName).isEmpty) { return false }
            }
            return card.samePerson(old)
        }
    }

    static func matchingCustomer(_ card: KXScanCard, in existing: [Customer]) -> Customer? {
        let compatible = compatibleCustomers(card,in: existing)
        // A cargo ID is strong corroboration, but cannot override a different
        // known recipient or bag count at the same address.
        if !card.cargoKey.isEmpty {
            let cargo = compatible.filter { KXScanCard.canonical($0.cargo ?? "") == card.cargoKey }
            if cargo.count == 1 { return cargo[0] }
        }
        let names = compatible.filter { !card.nameKey.isEmpty && KXScanCard.canonical($0.displayName) == card.nameKey }
        if names.count == 1 { return names[0] }
        if compatible.count == 1, let item = compatible.first {
            let fullAddress = KXScanCard.canonical(item.address) == card.key
            let sameBags = card.bags != nil && card.bags == item.bags
            // Tips deliberately do not identify a customer: suggested and final amounts differ.
            if fullAddress || sameBags { return item }
        }
        return nil
    }

    private static func provisionalHistory(_ card: KXScanCard, existing: [Customer]) -> Bool {
        !card.manual && !card.edited && card.updateID == nil && card.bags == nil && card.cargoKey.isEmpty &&
            KXText.clean(card.name).split(separator: " ").count < 2 &&
            compatibleCustomers(card,in: existing).count > 1
    }

    mutating func revalidateHistory(existing: [Customer], window: DateInterval?, earlier: [Customer] = []) {
        // A query may still be loading when a persisted draft is restored.
        // An empty route is not sufficient evidence to discard old readings.
        guard !existing.isEmpty else { return }
        let accepted = cards
        heldCards?.removeAll { held in
            guard !held.manual, !held.edited else { return false }
            if held.updateID == nil {
                let related = existing.contains { item in
                    if KXScanCard.addressMatches(item.address,held.address) { return true }
                    let old = KXScanCard(name: item.displayName, address: item.address)
                    return held.couldBeRepeat(old)
                }
                // 4.1.1 held every unrelated history row. Apply today's same
                // ignore rule to that automatic evidence when restoring it.
                // Known-address conflicts and explicit/manual links stay put.
                if !related { return true }
            }
            guard held.historyProblem(in: window) == nil,
                  Self.earlierHistoryProblem(held, earlier: earlier, window: window) == nil else { return false }
            if Self.provisionalHistory(held, existing: existing) { return true }
            let candidates = Self.compatibleCustomers(held,in: existing)
            guard !candidates.isEmpty else { return false }
            let resolved = candidates.compactMap { item in accepted.first { $0.updateID == item.id && $0.tip != nil && !$0.conflicting } }
            // Once all possible slots are independently checked, an earlier
            // crop that agrees with one of them is redundant evidence. It must
            // not force a second manual match or write the same money twice.
            guard resolved.count == candidates.count else { return false }
            return resolved.contains { card in
                (held.tip == nil || held.tip == card.tip) &&
                    (held.completedDay == nil || held.completedDay == card.completedDay) &&
                    (held.completedMinute == nil || held.completedMinute == card.completedMinute)
            }
        }
    }

    static func historyInterval(shiftDay: Date, startedAt: Date?, now: Date, calendar: Calendar = .current) -> DateInterval? {
        // The app may be opened after actual deliveries have already happened.
        // Its Start tap is not evidence that an earlier delivery that day belongs
        // to another route. Explicit dates still have to belong to this shift.
        let day = calendar.startOfDay(for: shiftDay)
        let start = min(day, startedAt.map { calendar.startOfDay(for: $0) } ?? day)
        guard start <= now else { return nil }
        return DateInterval(start: start, end: now)
    }

    static func earlierHistoryProblem(_ card: KXScanCard, earlier: [Customer], window: DateInterval?,
                                      allowUncertain: Bool = false, calendar: Calendar = .current) -> String? {
        let previous = earlier.filter { item in
            var other = KXScanCard(name: item.displayName, address: item.address,
                                   bags: item.bags >= 0 ? item.bags : nil)
            other.cargo = item.cargo ?? ""
            other.isRohlikPoint = item.isRohlikPoint
            return card.compatibleIdentity(other)
        }
        guard !previous.isEmpty else { return nil }
        let candidates = window.map { card.possibleCompletions(in: $0, calendar: calendar) } ?? []
        let stamps = previous.compactMap(\.deliveredAt)
        if candidates.count == 1, let stamp = candidates.first {
            if stamps.contains(where: { calendar.isDate($0, equalTo: stamp, toGranularity: .minute) }) {
                return "Это время доставки уже есть в предыдущей трассе. Проверьте карточку истории."
            }
            if stamps.count == previous.count, let last = stamps.max() {
                if stamp > last { return nil }
                return "Время доставки раньше такого же заказа в предыдущей трассе. Проверьте историю."
            }
        }
        return allowUncertain ? nil : "Этот клиент был в предыдущей трассе. Покажите время доставки или проверьте заказ."
    }

    private func captureIndex(for card: KXScanCard) -> Int? {
        let exact = cards.indices.filter { cards[$0].same(card) }
        if exact.count == 1 { return exact[0] }
        let compatible = cards.indices.filter { cards[$0].compatibleIdentity(card) &&
            (cards[$0].window.isEmpty || card.window.isEmpty || cards[$0].window == card.window) }
        return compatible.count == 1 ? compatible[0] : nil
    }

    private mutating func recordOrder(_ reading: [KXScanCard]) {
        guard reading.count > 1 else { return }
        if orderHints == nil { orderHints = [] }
        for pair in zip(reading,reading.dropFirst()) {
            let before = KXScanOrderAnchor(pair.0), after = KXScanOrderAnchor(pair.1)
            // Same-house recipients need distinct, readable names. Geometry is
            // ordering evidence only; it never identifies an order or its money.
            if KXScanCard.addressMatches(before.address,after.address) &&
                (before.nameKey.isEmpty || after.nameKey.isEmpty || before.nameKey == after.nameKey) { continue }
            let hint = KXScanOrderHint(before: before, after: after)
            if !(orderHints ?? []).contains(hint) { orderHints?.append(hint) }
        }
        if let count = orderHints?.count, count > 750 { orderHints?.removeFirst(count-750) }
    }

    private func rememberedInsertion(for card: KXScanCard) -> Int? {
        let hints = orderHints ?? []
        guard !hints.isEmpty else { return nil }
        let anchors = hints.flatMap { [$0.before,$0.after] } + cards.map(KXScanOrderAnchor.init)
        func matches(_ a: KXScanOrderAnchor, _ b: KXScanOrderAnchor) -> Bool {
            guard KXScanCard.addressMatches(a.address,b.address) else { return false }
            if !a.nameKey.isEmpty && !b.nameKey.isEmpty { return a.nameKey == b.nameKey }
            let names = Set(anchors.filter { KXScanCard.addressMatches($0.address,a.address) }.map(\.nameKey).filter { !$0.isEmpty })
            return names.count <= 1
        }
        func reachable(forward: Bool) -> [Int] {
            var pending = [KXScanOrderAnchor(card)]
            var visited = Set<String>()
            var rows = Set<Int>()
            while let anchor = pending.popLast() {
                guard visited.insert(anchor.key).inserted else { continue }
                for hint in hints {
                    let from = forward ? hint.before : hint.after
                    let to = forward ? hint.after : hint.before
                    guard matches(from,anchor) else { continue }
                    let targets = cards.indices.filter { matches(to,KXScanOrderAnchor(cards[$0])) }
                    if targets.count == 1 { rows.insert(targets[0]) }
                    if !visited.contains(to.key) { pending.append(to) }
                }
            }
            return Array(rows)
        }
        let before = reachable(forward: false), after = reachable(forward: true)
        guard !before.isEmpty || !after.isEmpty else { return nil }
        let first = (before.max().map { $0+1 }) ?? 0
        let last = after.min() ?? cards.count
        // Conflicting order evidence cannot undo a manual rearrangement.
        guard first <= last else { return nil }
        return after.isEmpty ? first : last
    }

    private mutating func insertCapture(_ card: KXScanCard, reading: [KXScanCard]) {
        // Insert a newly resolved row relative to visible, already known rows.
        // This is the Android list-reader cursor rule: late OCR of the upper
        // customer cannot put that customer behind the lower one. Known rows
        // retain their relative order, including manual corrections.
        let source = reading.firstIndex { $0.id == card.id }
            ?? reading.indices.first { reading[$0].compatibleIdentity(card) }
        if let source {
            let previous = reading[..<source].reversed().compactMap { captureIndex(for: $0) }.first
            let following = reading.dropFirst(source+1).compactMap { captureIndex(for: $0) }.first
            if let following, previous.map({ $0 < following }) ?? true {
                cards.insert(card, at: following)
                return
            }
            if let previous, following == nil {
                cards.insert(card, at: previous+1)
                return
            }
        }
        if let index = rememberedInsertion(for: card) {
            cards.insert(card, at: index)
            return
        }
        if let position = card.sourcePosition, !cards.contains(where: { $0.sourcePosition == position }) {
            let numbered = cards.compactMap(\.sourcePosition)
            if numbered == numbered.sorted(), let next = cards.firstIndex(where: { ($0.sourcePosition ?? Int.min) > position }) {
                cards.insert(card, at: next)
                return
            }
        }
        cards.append(card)
    }

    /// Validate the resulting route, including untouched rows. Comparing only the
    /// old values would miss two updates converging on one identity (or reject a
    /// valid simultaneous change because a different row is about to move away).
    func duplicateIssue(existing: [Customer]) -> String? {
        var final: [String:KXOrderIdentity] = [:]
        for item in existing {
            final["saved:" + item.id.uuidString] = KXOrderIdentity(address: item.address, bags: item.bags, tips: item.tipsHellers,
                name: item.displayName, cargo: item.cargo, isRohlikPoint: item.isRohlikPoint)
        }
        for card in cards {
            if let id = card.updateID, let item = existing.first(where: { $0.id == id }) {
                let name = !card.name.isEmpty && (item.displayName.isEmpty || card.edited) ? card.name : item.displayName
                let point = item.isRohlikPoint == false && !card.edited ? false : (card.isRohlikPoint ?? item.isRohlikPoint)
                final["saved:" + id.uuidString] = KXOrderIdentity(address: item.address, bags: card.bags ?? item.bags,
                    tips: card.tip ?? item.tipsHellers, name: name, cargo: card.cargo.isEmpty ? item.cargo : card.cargo, isRohlikPoint: point)
            } else {
                final["new:" + card.id.uuidString] = card.identity
            }
        }
        let rows = Array(final.values)
        for (index,row) in rows.enumerated() {
            if row.isRohlikPoint && !row.hasRecipient { return "Для Rohlík Point нужно имя клиента или Cargo. Покажите карточку целиком." }
            for other in rows[..<index] {
                switch row.comparison(with: other) {
                case .duplicate: return "Повтор заказа: совпадают адрес, ташки и чаевые либо Cargo. Для Rohlík Point также проверяется получатель."
                case .unresolved: return "Уточните имя клиента или Cargo у заказа Rohlík Point, чтобы отличить его от соседнего заказа."
                case .distinct: break
                }
            }
        }
        return nil
    }

    /// The same gate is used by manual entry, editing and held-card resolution.
    /// A failed admission leaves both the accepted list and held evidence intact.
    mutating func acceptReviewed(_ input: KXScanCard, existing: [Customer], reconciling: Bool, limit: Int,
                                 historyWindow: DateInterval? = nil, earlier: [Customer] = []) -> String? {
        var card = input
        guard !card.key.isEmpty else { return "Укажите адрес заказа." }
        if card.isRohlikPoint == true && !card.identity.hasRecipient { return "Укажите имя клиента или Cargo для Rohlík Point." }
        if reconciling && card.updateID == nil { card.updateID = Self.matchingCustomer(card,in:existing)?.id }
        if reconciling && card.updateID == nil { return "Выберите, с каким заказом трассы сопоставить карточку." }
        if reconciling, let problem = card.historyProblem(in: historyWindow) { return problem }
        if reconciling, let problem = Self.earlierHistoryProblem(card, earlier: earlier, window: historyWindow, allowUncertain: true) { return problem }
        if let id = card.updateID, !existing.contains(where: { $0.id == id }) { return "Заказ трассы уже изменился." }
        if let id = card.updateID, let item = existing.first(where: { $0.id == id }),
           !KXScanCard.addressMatches(item.address,card.address) { return "Адрес отличается от выбранного заказа. Исправьте карточку." }
        if cards.contains(where: { $0.id != card.id && $0.same(card) && $0.updateID != card.updateID }) {
            return "Такой заказ уже есть: совпадают адрес, ташки и чаевые. Объедините повтор."
        }
        if card.updateID == nil && cards.contains(where: { $0.id != card.id && $0.same(card) }) {
            return "Такой заказ уже прочитан. Объедините повтор вместо добавления."
        }
        if existing.contains(where: { card.same($0) && card.updateID != $0.id }) {
            return "Такой заказ уже сохранён в трассе. Сопоставьте карточку с ним."
        }
        let otherNew = cards.filter { $0.id != card.id && $0.updateID == nil }.count
        if !reconciling && existing.count + otherNew + (card.updateID == nil ? 1 : 0) > limit {
            return "Норма \(limit) заказов достигнута. Проверьте повтор или явно измените норму."
        }
        card.edited = true
        card.reviewReason = nil
        if let i = cards.firstIndex(where: { $0.id == card.id }) { cards[i] = card }
        else if let id = card.updateID, let i = cards.firstIndex(where: { $0.updateID == id }) {
            card.id = cards[i].id
            cards[i] = card
        } else { cards.append(card) }
        recordRead(card.id)
        heldCards?.removeAll { $0.id == input.id }
        if reconciling { revalidateHistory(existing: existing, window: historyWindow, earlier: earlier) }
        return nil
    }

    mutating func receive(_ batch: KXScanBatch, existing: [Customer], counters: Bool, orders: Bool,
                          reconciling: Bool = false, expected: Int? = nil, historyWindow: DateInterval? = nil,
                          ordering: [KXScanCard]? = nil, earlier: [Customer] = []) {
        if counters && planConfirmed != true {
            if count.isEmpty, let n = batch.orders { count = String(n) }
            if distance.isEmpty, let km = batch.kilometers { distance = KXFormat.number(km) }
        }
        guard orders else { return }
        let limit = expected ?? (planned > 0 ? planned : 250)
        let reading = ordering ?? batch.cards
        if !reconciling { recordOrder(reading) }
        let previousIDs = Set(cards.map(\.id))
        let incomplete = Set(cards.filter { $0.tip == nil }.map(\.id))
        defer {
            for card in cards where !previousIDs.contains(card.id) || (incomplete.contains(card.id) && card.tip != nil) { recordRead(card.id) }
            if reconciling { revalidateHistory(existing: existing, window: historyWindow, earlier: earlier) }
        }
        var matched = Set<UUID>()
        for original in batch.cards {
            var card = original
            guard !(ignoredReadings ?? []).contains(Self.signature(card)) else { continue }
            let pointAddress = card.isRohlikPoint == true ||
                reading.contains { $0.isRohlikPoint == true && KXScanCard.addressMatches($0.address,card.address) } ||
                cards.contains { $0.isRohlikPoint == true && KXScanCard.addressMatches($0.address,card.address) } ||
                existing.contains { $0.isRohlikPoint == true && KXScanCard.addressMatches($0.address,card.address) }
            if pointAddress && !card.readablePointRecipient { continue }
            if reconciling {
                guard let item = Self.matchingCustomer(card,in:existing) else {
                    // History also contains other routes. Ignore an unrelated
                    // address instead of turning every such row into a task.
                    if !Self.provisionalHistory(card,existing: existing), existing.contains(where: { KXScanCard.addressMatches($0.address,card.address) }) {
                        hold(card,reason:"Данные подходят нескольким заказам или отличаются от списка. Проверьте клиента.")
                    }
                    continue
                }
                card.updateID = item.id
                if item.isRohlikPoint == true { card.isRohlikPoint = true }
                if item.isRohlikPoint == false { card.isRohlikPoint = false }
                if let reason = card.historyProblem(in: historyWindow) {
                    hold(card,reason:reason)
                    continue
                }
                let approved = cards.contains { $0.updateID == item.id && $0.edited &&
                    ($0.tip == nil || card.tip == nil || $0.tip == card.tip) }
                if let reason = Self.earlierHistoryProblem(card, earlier: earlier, window: historyWindow, allowUncertain: approved) {
                    hold(card,reason:reason)
                    continue
                }
                if let i = cards.firstIndex(where:{ $0.updateID == item.id }) {
                    let old = cards[i]
                    let sameTime = (card.completedDay == nil || old.completedDay == nil || old.completedDay == card.completedDay) &&
                        (card.completedMinute == nil || old.completedMinute == nil || old.completedMinute == card.completedMinute)
                    let sameFields = (card.bags == nil || old.bags == nil || old.bags == card.bags) &&
                        (card.tip == nil || old.tip == nil || old.tip == card.tip)
                    if sameTime && sameFields {
                        cards[i].complete(from:card)
                        let finalTip = cards[i].tip
                        heldCards?.removeAll { held in held.updateID == item.id && held.compatibleIdentity(card) &&
                            (held.tip == nil || held.tip == finalTip) && held.historyProblem(in: historyWindow) == nil }
                        continue
                    }
                    hold(card,reason:"Для этого клиента прочитаны разные чаевые или время доставки. Проверьте карточку.")
                    continue
                }
                if cards.contains(where: { $0.updateID != item.id && $0.same(card) }) {
                    hold(card,reason:"У другого заказа уже совпадают адрес, ташки и чаевые. Проверьте дубль перед сверкой.")
                    continue
                }
                heldCards?.removeAll { held in
                    held.updateID == item.id && (held.completedDay == nil || held.completedDay == card.completedDay) &&
                        (held.completedMinute == nil || held.completedMinute == card.completedMinute) &&
                        (held.bags == nil || held.bags == card.bags) && (held.tip == nil || held.tip == card.tip) &&
                        held.historyProblem(in: historyWindow) == nil
                }
                cards.append(card)
                continue
            }
            if let i = cards.firstIndex(where:{ $0.same(card) }) {
                cards[i].complete(from:card); matched.insert(cards[i].id); continue
            }
            let sameAddress = cards.indices.filter { KXScanCard.addressMatches(cards[$0].address,card.address) }
            let compatible = sameAddress.filter { i in
                let old = cards[i]
                return !matched.contains(old.id) && old.samePerson(card) &&
                    !((old.isRohlikPoint == true || card.isRohlikPoint == true) && !old.cargoKey.isEmpty && !card.cargoKey.isEmpty && old.cargoKey != card.cargoKey) &&
                    (old.completedMinute == nil || card.completedMinute == nil || old.completedMinute == card.completedMinute) &&
                    (old.window.isEmpty || card.window.isEmpty || old.window == card.window)
            }
            if compatible.count == 1, let i = compatible.first {
                cards[i].complete(from:card); matched.insert(cards[i].id); continue
            }
            if existing.contains(where:{ card.same($0) }) { continue }
            if let item = Self.matchingCustomer(card,in:existing) {
                if let i = cards.firstIndex(where:{ $0.updateID == item.id }) { cards[i].complete(from:card) }
                else { card.updateID = item.id; insertCapture(card, reading: reading) }
                continue
            }
            if !card.manual && !card.edited {
                let savedHere = existing.filter { KXScanCard.addressMatches($0.address,card.address) }
                let distinctSavedPoint = !savedHere.isEmpty && savedHere.allSatisfy { item in
                    var old = KXScanCard(name: item.displayName, address: item.address, isRohlikPoint: item.isRohlikPoint)
                    old.cargo = item.cargo ?? ""
                    return card.distinctPointRecipient(old)
                }
                if !savedHere.isEmpty && !distinctSavedPoint {
                    hold(card,reason:"По этому адресу уже есть сохранённый заказ. Проверьте клиента и сопоставление.")
                    continue
                }
                let suspect = cards.contains { $0.couldBeRepeat(card) }
                if suspect || compatible.count > 1 {
                    hold(card,reason:"Возможный повтор: отличаются отдельные символы. Проверьте адрес и имя.")
                    continue
                }
                if !sameAddress.isEmpty {
                    let together = batch.cards.filter { KXScanCard.addressMatches($0.address,card.address) }.count > sameAddress.count
                    let distinct = !card.nameKey.isEmpty && sameAddress.allSatisfy {
                        !cards[$0].nameKey.isEmpty && !cards[$0].samePerson(card)
                    }
                    let separatePointRecipient = sameAddress.allSatisfy { card.distinctPointRecipient(cards[$0]) }
                    if (!together || !distinct) && !separatePointRecipient {
                        hold(card,reason:"По этому адресу уже есть заказ. Подтвердите, что это другой клиент.")
                        continue
                    }
                }
            }
            if existing.count + newCount >= limit {
                hold(card,reason:"Норма \(limit) заказов достигнута. Проверьте лишнюю карточку или измените норму явно.")
                continue
            }
            matched.insert(card.id)
            insertCapture(card, reading: reading)
        }
    }
}

private struct KXScanEvidence {
    private var recent: [[KXScanCard]] = []
    mutating func confirmed(_ cards: [KXScanCard]) -> [KXScanCard] {
        defer {
            recent.append(cards)
            if recent.count > 3 { recent.removeFirst() }
        }
        return cards.compactMap { card in
            let peers = recent.compactMap { frame -> KXScanCard? in
                let compatible = frame.filter { old in
                    old.compatibleIdentity(card) &&
                        (old.window.isEmpty || card.window.isEmpty || old.window == card.window) &&
                        (old.completedDay == nil || card.completedDay == nil || old.completedDay == card.completedDay) &&
                        (old.completedMinute == nil || card.completedMinute == nil || old.completedMinute == card.completedMinute)
                }
                return compatible.count == 1 ? compatible[0] : nil
            }
            guard !peers.isEmpty else { return nil }
            // A missing date/cargo/field on alternate frames must not reset a
            // stable customer. Money still requires two explicit equal readings;
            // an unread amount never turns into zero or inherits a nearby price.
            var stable = card
            for old in peers {
                guard stable.compatibleIdentity(old),
                      stable.completedDay == nil || old.completedDay == nil || stable.completedDay == old.completedDay,
                      stable.completedMinute == nil || old.completedMinute == nil || stable.completedMinute == old.completedMinute else { return nil }
                var identity = old
                identity.tip = nil
                stable.complete(from: identity)
            }
            let amounts = (peers + [card]).compactMap(\.tip)
            stable.tip = amounts.count >= 2 && Set(amounts).count == 1 ? amounts.first : nil
            let observations = peers + [card]
            if observations.contains(where: { $0.isRohlikPoint == true }) {
                guard observations.filter({ $0.isRohlikPoint == true }).count >= 2 else { return nil }
                stable.isRohlikPoint = true
                let names = observations.map { KXOrderIdentity.nameKey($0.name) }.filter { $0.split(separator: " ").count >= 2 }
                let cargo = observations.map(\.cargoKey).filter { !$0.isEmpty }
                let named = names.count >= 2 && Set(names).count == 1
                let identifiedCargo = cargo.count >= 2 && Set(cargo).count == 1
                guard named || identifiedCargo else { return nil }
            }
            return stable
        }
    }
}

private struct KXScanPlanReading: Equatable {
    let orders: Int
    let kilometers: Double?

    func apply(to draft: inout KXScanDraft) {
        draft.count = String(orders)
        // An explicit skip clears an older draft's distance; it never reuses it.
        draft.distance = kilometers.map { KXFormat.number($0) } ?? ""
        draft.planConfirmed = false
    }
}

private struct KXScanPlanEvidence {
    private struct Frame {
        let id: UUID
        let orders: Int?
        let kilometers: Double?
    }
    private var recent: [Frame] = []
    private var previousCount: Int?

    var orders: Int? { agreed(recent.map(\.orders)) }
    var kilometers: Double? { agreed(recent.map(\.kilometers)) }

    private func agreed<Value: Hashable>(_ observations: [Value?]) -> Value? {
        let values = observations.compactMap { $0 }
        return values.count >= 2 && Set(values).count == 1 ? values.first : nil
    }

    mutating func observe(_ batch: KXScanBatch) {
        guard !recent.contains(where: { $0.id == batch.id }) else { return }
        let count = batch.quality >= 0.48 ? batch.orders.flatMap { (1...250).contains($0) ? $0 : nil } : nil
        let distance = batch.quality >= 0.48 ? batch.kilometers.flatMap { $0.isFinite && (0.01...2000).contains($0) ? $0 : nil } : nil
        if let count {
            // A changed norm must not inherit kilometers from the previous plan.
            if let previousCount, previousCount != count { recent.removeAll() }
            previousCount = count
        }
        recent.append(Frame(id: batch.id, orders: count, kilometers: distance))
        if recent.count > 4 { recent.removeFirst() }
    }

    func reading(skippingKilometers: Bool = false) -> KXScanPlanReading? {
        guard let orders else { return nil }
        if skippingKilometers { return KXScanPlanReading(orders: orders, kilometers: nil) }
        guard let kilometers, let current = recent.last,
              current.orders == orders, current.kilometers == kilometers else { return nil }
        return KXScanPlanReading(orders: orders, kilometers: kilometers)
    }
}

private enum KXScanMode: String, Identifiable {
    case counter = "Заказы и километры"
    case orders = "Список клиентов"
    case history = "История заказов"
    var id: String { rawValue }
}

private struct KXCaptureView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @StateObject private var camera = KXCamera()
    @Binding var draft: KXScanDraft
    let mode: KXScanMode
    let existing: [Customer]
    let reconciling: Bool
    let expected: Int?
    let historyWindow: DateInterval?
    let earlier: [Customer]
    let knownPoints: Set<String>
    @State private var paused = false
    @State private var finishing = false
    @State private var zoom: CGFloat = 1
    @State private var torch = false
    @State private var counterEvidence = KXScanPlanEvidence()
    @State private var evidence = KXScanEvidence()
    @State private var point: CGPoint?

    private var progress: Int { reconciling ? draft.cards.filter { $0.updateID != nil && $0.tip != nil && !$0.conflicting }.count : existing.count + draft.newCount }
    private var total: Int { expected ?? 0 }
    private var status: String {
        if mode == .counter {
            let count = counterEvidence.orders.map(String.init) ?? "?"
            let distance = counterEvidence.kilometers.map { KXFormat.number($0) } ?? "?"
            return "\(count) зак. · \(distance) км"
        }
        return "\(progress) / \(total > 0 ? String(total) : "—")"
    }
    private var advice: String {
        if !camera.message.isEmpty { return camera.message }
        if !draft.held.isEmpty { return "Нужно проверить \(draft.held.count) карточек с разными данными. Остальные заказы сверяются автоматически." }
        if !reconciling && mode == .orders && total > 0 && progress >= total {
            return "Норма заполнена. Повторы не добавляются. Нажмите «К проверке»."
        }
        if paused { return "Поставьте нужную карточку в кадр и продолжите." }
        if camera.batch.quality < 0.48 { return "Коснитесь текста для фокусировки. Уберите блики и держите телефон ровно." }
        if camera.batch.cards.contains(where: { $0.isRohlikPoint == true && !$0.readablePointRecipient }) {
            return "Rohlík Point: покажите полное имя клиента или Cargo. Заказы на один шкафчик учитываются отдельно."
        }
        if reconciling && !camera.batch.cards.isEmpty && camera.batch.cards.allSatisfy({ $0.tip == nil }) {
            return "Клиент виден. Покажите строку Dýško с суммой чаевых."
        }
        switch mode {
        case .counter:
            if counterEvidence.orders != nil { return "Норма прочитана. Покажите обе строки вместе или выберите «Без километров»." }
            return "Покажите Zbýv. zakázek и Zbývající trasa вместе с числами. Камера закроется после чтения."
        case .history: return "Держите в кадре карточку целиком: имя, адрес, ташки и Dýško."
        case .orders: return "Листайте плавно. Рамка должна охватывать всю карточку клиента."
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                KXIconButton(title: "Назад к проверке", icon: "arrow.left") { closeCapture() }
                Text(mode.rawValue).font(.headline).lineLimit(1).minimumScaleFactor(0.7)
                Spacer()
                Text(status).foregroundStyle(Color.kxGreen).font(.subheadline.bold()).monospacedDigit()
                KXIconButton(title: "Фонарик", icon: torch ? "flashlight.on.fill" : "flashlight.off.fill") {
                    torch.toggle()
                    camera.configure(zoom: zoom, light: torch)
                }
            }.padding(.horizontal, 6)
            if mode != .counter && total > 0 {
                ProgressView(value: min(Double(progress) / Double(total), 1.0)).tint(Color.kxGreen)
            }
            preview
            if mode != .counter { recentCards }
            controls
        }
        .background(Color.kxBackground.ignoresSafeArea())
        .preferredColorScheme(.dark)
        .onAppear {
            KXKeyboard.dismiss()
            finishing = false; paused = false
            counterEvidence = KXScanPlanEvidence()
            camera.run(phase == .active)
        }
        .onDisappear { camera.run(false) }
        .onChange(of: phase) { _, value in
            if value != .active { counterEvidence = KXScanPlanEvidence(); evidence = KXScanEvidence() }
            camera.run(value == .active && !paused && !finishing)
        }
        .onReceive(camera.$batch) { shot in
            guard !finishing && !paused && phase == .active else { return }
            if mode == .counter {
                counterEvidence.observe(shot)
                if let n = counterEvidence.orders { draft.count = String(n) }
                if let d = counterEvidence.kilometers { draft.distance = KXFormat.number(d) }
                finishCounter()
            } else {
                let previous = progress
                var reading = shot
                let remembered = knownPoints.union(draft.cards.filter { $0.isRohlikPoint == true }.map { AddressMark.canonical($0.address) })
                reading.applyKnownPoints(remembered)
                var stable = reading
                stable.cards = evidence.confirmed(reading.cards)
                draft.receive(stable, existing: existing, counters: false, orders: true,
                              reconciling: reconciling, expected: expected,
                              historyWindow: historyWindow.map { DateInterval(start: $0.start, end: max($0.start, Date.now)) },
                              ordering: reading.cards, earlier: earlier)
                if progress > previous { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
            }
        }
    }

    private func closeCapture() {
        guard !finishing else { return }
        finishing = true; paused = true
        camera.run(false)
        dismiss()
    }

    private func finishCounter(skippingKilometers: Bool = false) {
        guard !finishing, let reading = counterEvidence.reading(skippingKilometers: skippingKilometers) else { return }
        reading.apply(to: &draft)
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        closeCapture()
    }

    private var preview: some View {
        ZStack {
            Color.black
            KXPreview(camera: camera) { p in
                point = p
                camera.configure(zoom: zoom, light: torch, point: p)
            }
            GeometryReader { proxy in
                let size = proxy.size
                let width = min(size.width, size.height * 9 / 16)
                let height = width * 16 / 9
                ForEach(Array(camera.batch.frames.enumerated()), id: \.offset) { index, rect in
                    if camera.batch.cards.indices.contains(index), mode != .counter {
                        let card = camera.batch.cards[index]
                        let held = draft.held.contains { KXScanDraft.signature($0) == KXScanDraft.signature(card) }
                        let accepted = held ? nil : draft.acceptedIndex(for: card, existing: existing, reconciling: reconciling)
                        let color: Color = held ? .orange : (accepted == nil ? .white : .green)
                        ZStack(alignment: .topLeading) {
                            RoundedRectangle(cornerRadius: 8).stroke(color, lineWidth: 2)
                            Text(held ? "Проверить" : (accepted.map { "✓ \($0+1)" } ?? "Читаю"))
                                .font(.caption.bold()).foregroundStyle(color)
                                .padding(.horizontal, 7).padding(.vertical, 4)
                                .background(.black.opacity(0.82), in: Capsule())
                                .padding(4)
                        }
                        .frame(width: rect.width * width, height: rect.height * height)
                        .position(x: (size.width - width) / 2 + rect.midX * width,
                                  y: (size.height - height) / 2 + rect.midY * height)
                    }
                }
                if let point {
                    Circle().stroke(.white, lineWidth: 1.5).frame(width: 44, height: 44)
                        .position(x: (size.width - width) / 2 + (1 - point.y) * width,
                                  y: (size.height - height) / 2 + point.x * height)
                }
            }.allowsHitTesting(false)
            if paused { Text("Пауза").bold().padding(16).background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12)) }
            VStack {
                HStack {
                    Spacer()
                    Button(String(format: "%.1f×", Double(zoom))) {
                        zoom = zoom == 1 ? 1.5 : zoom == 1.5 ? 2 : 1
                        camera.configure(zoom: zoom, light: torch)
                    }.padding(12).background(.black.opacity(0.75), in: Capsule())
                }
                Spacer()
            }.padding(10)
        }.frame(minHeight: 150).clipped()
    }

    private var recentCards: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(reconciling ? "Последние 4 совпадения" : "Последние 4 заказа").font(.caption.bold()).foregroundStyle(.secondary)
            if draft.cards.isEmpty {
                Text("Прочитанные карточки появятся здесь").font(.caption).foregroundStyle(.secondary).frame(maxWidth: .infinity, minHeight: 58, alignment: .leading)
            } else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(alignment: .top, spacing: 8) {
                        ForEach(draft.recentCards) { card in
                            VStack(alignment: .leading, spacing: 4) {
                                Text(card.name.isEmpty ? "Клиент" : card.name).font(.caption.bold()).foregroundStyle(Color.kxGreen).lineLimit(1)
                                Text(card.address).font(.caption).lineLimit(2)
                                if card.isRohlikPoint == true { Text("Rohlík Point").font(.caption2.bold()).foregroundStyle(Color.green) }
                                Text(card.summary).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                            }.frame(width: 148, alignment: .leading).padding(10)
                                .background(Color.kxSurface2, in: RoundedRectangle(cornerRadius: 10))
                        }
                    }
                }
            }
        }.padding(.horizontal, 14).padding(.top, 10)
    }

    private var controls: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(advice).font(.footnote).frame(maxWidth: .infinity, alignment: .leading).fixedSize(horizontal: false, vertical: true)
            HStack {
                KXSecondaryButton(title: paused ? "Продолжить" : "Пауза") {
                    paused.toggle()
                    evidence = KXScanEvidence()
                    counterEvidence = KXScanPlanEvidence()
                    camera.run(!paused && phase == .active)
                    if !paused { camera.configure(zoom: zoom, light: torch) }
                }
                KXPrimaryButton(title: mode == .counter ? "Проверить норму" : "К проверке") { closeCapture() }
            }
            if mode == .counter {
                KXSecondaryButton(title: "Без километров") { finishCounter(skippingKilometers: true) }
                    .disabled(counterEvidence.orders == nil || finishing)
            }
        }.padding(14)
    }
}

private struct KXScanEditor: View {
    @Environment(\.dismiss) private var dismiss
    @State private var card: KXScanCard
    @State private var count: String
    @State private var tip: String
    @State private var completed: String
    @State private var deliveredDay: Date
    @State private var hasDay: Bool
    private let reconciling: Bool
    @State private var problem = ""
    @State private var matches: [RuianSuggestion] = []
    let onSave: (KXScanCard) -> Void

    init(card: KXScanCard, reconciling: Bool = false, historyWindow: DateInterval? = nil, onSave: @escaping (KXScanCard) -> Void) {
        _card = State(initialValue: card)
        _count = State(initialValue: card.bags.map { String($0) } ?? "")
        _tip = State(initialValue: card.tip.map { KXFormat.number(Double($0) / 100, digits: 2) } ?? "")
        _completed = State(initialValue: card.completedMinute.map { KXFormat.minutesToTime($0) } ?? "")
        _deliveredDay = State(initialValue: card.completedDay.flatMap { KXScanCard.day($0) } ?? historyWindow?.end ?? Date.now)
        _hasDay = State(initialValue: card.completedDay != nil)
        self.reconciling = reconciling
        self.onSave = onSave
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 12) {
                    KXInput(title: "Имя и фамилия", text: $card.name)
                    KXInput(title: "Адрес", text: $card.address)
                    ForEach(matches.prefix(4)) { match in
                        Button {
                            card.address = match.text
                            matches = []
                        } label: {
                            Label(match.text, systemImage: "mappin").frame(maxWidth: .infinity, alignment: .leading)
                        }.buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true))
                    }
                    HStack {
                        KXInput(title: "Ташки", text: $count, keyboard: .numberPad)
                        KXInput(title: "Чаевые, Kč", text: $tip, keyboard: .decimalPad)
                    }
                    Text("Оставьте неизвестные значения пустыми. Если чаевых нет, укажите 0.")
                        .font(.footnote).foregroundStyle(.secondary)
                    HStack {
                        KXInput(title: "Этаж", text: $card.floor)
                        KXInput(title: "Cargo", text: $card.cargo)
                    }
                    Toggle("Rohlík Point", isOn: Binding(get: { card.isRohlikPoint == true }, set: { card.isRohlikPoint = $0 }))
                    KXInput(title: "Окно доставки", text: $card.window)
                    KXInput(title: "Доставлено, ЧЧ:ММ", text: $completed, keyboard: .numbersAndPunctuation)
                    if reconciling || card.completedDay != nil {
                        Toggle("Дата доставки известна", isOn: $hasDay)
                        if hasDay {
                            DatePicker("Дата доставки", selection: $deliveredDay, displayedComponents: .date)
                                .datePickerStyle(.graphical)
                        } else {
                            Text("Если дата не показана в истории, оставьте её пустой. Клиент сверяется по данным заказа.")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                    KXErrorText(text: problem)
                    KXPrimaryButton(title: "Сохранить", icon: "checkmark") { apply() }
                }.padding(16)
            }
            .navigationTitle("Проверка заказа")
            .navigationBarTitleDisplayMode(.inline)
            .kxKeyboardDismissal()
            .kxBackButton()
            .kxPageBackground()
            .task(id: card.address) {
                guard card.address.count > 3 else { matches = []; return }
                try? await Task.sleep(for: .milliseconds(500))
                guard !Task.isCancelled else { return }
                let results = (try? await RuianAddressService.shared.suggest(card.address)) ?? []
                if !Task.isCancelled { matches = results.filter { $0.text != card.address } }
            }
        }
    }

    private func apply() {
        var next = card
        next.name = card.name.trimmingCharacters(in: .whitespacesAndNewlines)
        next.address = card.address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !next.address.isEmpty else { problem = "Укажите адрес."; return }
        next.bags = nil
        if !count.isEmpty {
            guard let n = Int(count), (0...999).contains(n) else { problem = "Введите число ташек от 0 до 999."; return }
            next.bags = n
        }
        next.tip = nil
        if !tip.isEmpty {
            guard tip.range(of: #"^\d{1,6}(?:[.,]\d{1,2})?$"#, options: .regularExpression) != nil,
                  let amount = Double(tip.replacingOccurrences(of: ",", with: ".")), amount.isFinite else {
                problem = "Проверьте сумму чаевых."
                return
            }
            next.tip = Int64((amount * 100).rounded())
        }
        next.completedMinute = nil
        if !completed.isEmpty {
            let time = KXText.groups(completed, #"^([01]?\d|2[0-3]):([0-5]\d)$"#)
            guard time.count == 3, let h = Int(time[1]), let m = Int(time[2]) else {
                problem = "Пример времени доставки 14:25."
                return
            }
            next.completedMinute = h * 60 + m
        }
        next.completedDay = hasDay ? KXScanCard.dayKey(deliveredDay) : nil
        next.conflicting = false
        next.edited = true
        KXKeyboard.dismiss()
        onSave(next)
        dismiss()
    }
}

struct LiveScanView: View {
    @Environment(\.modelContext) private var context
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scene
    @Query(sort: \Shift.date, order: .reverse) private var shifts: [Shift]
    @Query(sort: \Route.sequence) private var routes: [Route]
    @Query(sort: \Customer.position) private var customers: [Customer]
    @Query private var addressMarks: [AddressMark]
    private let route: Route?
    private let purpose: LiveScanPurpose
    private let onBack: (() -> Void)?
    private let onStarted: (() -> Void)?
    @State private var draft = KXScanDraft()
    @State private var preparedRoute: Route?
    @State private var showingPlan = true
    @State private var showDistance = false
    @State private var mode: KXScanMode?
    @State private var startShift = false
    @State private var edit: KXScanCard?
    @State private var savedEdit: Customer?
    @State private var resolving: KXScanCard?
    @State private var pendingEdit: KXScanCard?
    @State private var photos: [PhotosPickerItem] = []
    @State private var reading = false
    @State private var message = ""
    @State private var link: Route?
    @State private var opened = false
    @State private var confirmDiscard = false
    @State private var loadedURL: URL?
    @State private var draftReadFailed = false
    @State private var saving = false
    @State private var unresolvedOnly = false
#if DEBUG && targetEnvironment(simulator)
    @State private var verificationSeeded = false
#endif

    init(route: Route? = nil, purpose: LiveScanPurpose = .capture, onBack: (() -> Void)? = nil,
         onStarted: (() -> Void)? = nil) {
        self.route = route
        self.purpose = purpose
        self.onBack = onBack
        self.onStarted = onStarted
    }

    private var reconciling: Bool { purpose == .reconciliation }
    private var shift: Shift? {
        shifts.first { s in
            guard s.deletedAt == nil else { return false }
            if let route { return route.shiftID == s.id }
            return s.status == .active
        }
    }
    private var target: Route? {
        if let route { return route }
        if let preparedRoute, preparedRoute.shiftID == shift?.id,
           preparedRoute.deletedAt == nil, !preparedRoute.confirmed { return preparedRoute }
        return routes.first { $0.shiftID == shift?.id && $0.deletedAt == nil && !$0.confirmed }
    }
    private var simple: Bool { !reconciling && shift?.simple == true && target == nil }
    private var dayRoutes: [Route] { routes.filter { $0.deletedAt == nil && $0.shiftID == shift?.id } }
    private var existing: [Customer] {
        let ids = Set(dayRoutes.map(\.id))
        return customers.filter { item in
            guard let routeID = item.routeID, item.deletedAt == nil else { return false }
            if (reconciling || simple) && item.cancelled { return false }
            return simple ? ids.contains(routeID) : routeID == target?.id
        }
    }
    private var expected: Int? { reconciling ? existing.count : (simple ? nil : draft.planned) }
    private var knownPointKeys: Set<String> {
        let scope = AddressMark.scope
        let personal = addressMarks.filter { $0.isRohlikPoint && $0.key.hasPrefix(scope) }.map { AddressMark.canonical($0.address) }
        let current = existing.filter { $0.isRohlikPoint == true }.map { AddressMark.canonical($0.address) }
        return Set(personal + current)
    }
    private var earlier: [Customer] {
        guard reconciling, let target else { return [] }
        let ids = Set(dayRoutes.filter { $0.sequence < target.sequence }.map(\.id))
        return customers.filter { item in
            item.deletedAt == nil && !item.cancelled && item.routeID.map { ids.contains($0) } == true
        }
    }
    private var historyWindow: DateInterval? {
        guard reconciling, let shift else { return nil }
        return KXScanDraft.historyInterval(shiftDay: shift.date, startedAt: target?.startedAt, now: .now)
    }
    private var mayScan: Bool { !draftReadFailed && (reconciling || simple || draft.planReady) }
    private var planning: Bool { !reconciling && !simple && showingPlan }
    private var listCount: Int { existing.count + draft.newCount }
    private var orphanUpdates: [KXScanCard] {
        guard !reconciling && !simple else { return [] }
        let currentIDs = Set(existing.map(\.id))
        return draft.cards.filter { $0.updateID.map { !currentIDs.contains($0) } == true }
    }
    private var canStart: Bool {
        !draftReadFailed && draft.planReady && listCount > 0 && listCount == draft.planned &&
            draft.held.isEmpty && orphanUpdates.isEmpty &&
            !draft.cards.contains { $0.conflicting || $0.key.isEmpty }
    }
    private var listCards: [KXScanCard] {
        let saved = existing.map { item in
            draft.cards.first { $0.updateID == item.id } ?? snapshot(item)
        }
        return saved + draft.cards.filter { $0.updateID == nil }
    }
    private var title: String {
        if reconciling { return "Сверка истории" }
        if simple { return "История за день" }
        if !showingPlan { return "Список клиентов" }
        return target.map { "План трассы №\($0.sequence)" } ?? "Новая трасса"
    }
    private var file: URL? {
        guard let shift else { return nil }
        let suffix = reconciling ? "reconciliation" : "capture"
        return draftFile(shiftID: shift.id, routeID: target?.id, suffix: suffix)
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 14) {
                if let shift {
                    let warehouse = !reconciling && !simple ? draft.warehouse : (target?.warehouse ?? shift.warehouse)
                    KXHeader(title: title, subtitle: "\(KXFormat.shortDate(shift.date))  ·  \(warehouse.rawValue)")
                    if draftReadFailed {
                        Text(message).font(.subheadline).foregroundStyle(.orange)
                        KXSecondaryButton(title: "Прочитать черновик снова", icon: "arrow.clockwise") {
                            let value = file; loadedURL = nil; load(value)
                        }
                        KXSecondaryButton(title: "Очистить черновик", icon: "trash", destructive: true) { confirmDiscard = true }
                    } else if let target, target.startedAt != nil, !reconciling {
                        NavigationLink { LiveTripView(route: target) } label: {
                            KXSectionRow(title: "Открыть трассу №\(target.sequence)", subtitle: "Продолжить маршрут", icon: "map.fill")
                        }.buttonStyle(.plain)
                    } else if planning {
                        plan
                    } else if reconciling {
                        KXCard {
                            VStack(alignment: .leading, spacing: 10) {
                                HStack {
                                    Text("Сверено заказов").font(.headline)
                                    Spacer()
                                    Text("\(draft.cards.filter { $0.updateID != nil && $0.tip != nil && !$0.conflicting }.count) / \(existing.count)")
                                        .font(.title3.bold()).monospacedDigit().foregroundStyle(Color.kxGreen)
                                }
                                ProgressView(value: Double(draft.cards.filter { $0.updateID != nil && $0.tip != nil && !$0.conflicting }.count), total: Double(max(1,existing.count)))
                                    .tint(Color.kxGreen)
                                Text("Покажите историю заказов. Клиенты и чаевые сверятся автоматически.")
                                    .font(.subheadline).foregroundStyle(.secondary)
                            }
                        }
                        importButtons
                        review
                        heldReview
                        submission
                    } else if simple {
                        importButtons
                        review
                        heldReview
                        grouping
                        submission
                    } else {
                        listSummary
                        listImportButtons
                        submission
                        review
                        heldReview
                        orphanReview
                    }
                } else {
                    KXHeader(title: "Сканирование", subtitle: "Сначала откройте смену для сохранения трассы.")
                    KXPrimaryButton(title: "Начать смену", icon: "play.fill") { KXKeyboard.dismiss(); startShift = true }
                }
            }.padding(16)
        }
        .id(planning)
        .kxKeyboardDismissal()
        .kxBackButton(action: back)
        .kxPageBackground()
        .navigationBarTitleDisplayMode(.inline)
        .navigationDestination(isPresented: $opened) { if let link { LiveTripView(route: link) } }
        .sheet(isPresented: $startShift) { StartShiftSheet() }
        .sheet(item: $edit) { item in KXScanEditor(card: item, reconciling: reconciling, historyWindow: historyWindow) { card in acceptEdited(card) } }
        .sheet(item: $savedEdit) { item in
            if let target { TripOrderEditor(route: target, customer: item) }
        }
        .sheet(item: $resolving, onDismiss: {
            if let pendingEdit { self.pendingEdit = nil; edit = pendingEdit }
        }) { card in recovery(card) }
        .fullScreenCover(item: $mode) { setting in
            KXCaptureView(draft: $draft, mode: setting, existing: existing, reconciling: reconciling, expected: expected, historyWindow: historyWindow, earlier: earlier, knownPoints: knownPointKeys)
        }
        .confirmationDialog("Удалить текущий черновик?", isPresented: $confirmDiscard) {
            Button("Очистить", role: .destructive) { empty() }
        }
        .onChange(of: photos) { _, selected in
            if !selected.isEmpty { KXKeyboard.dismiss(); Task { await importPhotos(selected) } }
        }
        .onChange(of: draft.count) { _, _ in invalidatePlanIfChanged() }
        .onChange(of: draft.distance) { _, _ in invalidatePlanIfChanged() }
        .onChange(of: draft.type) { _, _ in invalidatePlanIfChanged() }
        .onChange(of: draft.warehouse) { _, _ in invalidatePlanIfChanged() }
        .onChange(of: file, initial: true) { _, value in load(value) }
        .onChange(of: draft) { _, _ in persist() }
        .onChange(of: scene) { _, state in if state != .active { persist() } }
        .onDisappear { persist() }
#if DEBUG && targetEnvironment(simulator)
        .onChange(of: existing.map(\.id), initial: true) { _, _ in seedVerification() }
#endif
    }

    private var plan: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("ПОСЛЕ ЗАГРУЗКИ  ·  01 / 02")
                .font(.caption.weight(.bold)).foregroundStyle(Color.kxGreen)
            Text("До первой доставки покажите в одном кадре Zbýv. zakázek и оставшиеся километры в меню Rohlík.")
                .font(.subheadline).foregroundStyle(.secondary)
            KXPrimaryButton(title: "Считать заказы и километры", icon: "viewfinder", disabled: reading || saving) { openCamera(.counter) }
                .accessibilityIdentifier("scan.plan.scan")
            KXInput(title: "Заказов на трассе", text: $draft.count, keyboard: .numberPad, accessibilityID: "scan.plan.count")
            if showDistance || !draft.distance.isEmpty {
                HStack {
                    KXInput(title: "Километраж трассы, км", text: $draft.distance, keyboard: .decimalPad, accessibilityID: "scan.plan.distance")
                    KXIconButton(title: "Пропустить километраж", icon: "xmark") { draft.distance = ""; showDistance = false }
                }
            } else {
                HStack {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Километраж трассы").font(.subheadline)
                        Text("Можно пропустить").font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    KXSecondaryButton(title: "Добавить км", icon: "plus", compact: true) { showDistance = true }
                        .fixedSize(horizontal: true, vertical: false)
                }
            }
            VStack(alignment: .leading, spacing: 10) {
                Text("Тип трассы").font(.headline)
                Picker("Тип", selection: $draft.type) {
                    ForEach(RouteType.allCases) { type in Text(type.rawValue).tag(type) }
                }.pickerStyle(.segmented)
                HStack {
                    Text("Склад").font(.headline)
                    Spacer()
                    Picker("Склад", selection: $draft.warehouse) {
                        ForEach(Warehouse.allCases) { place in Text(place.rawValue).tag(place) }
                    }
                }
            }
            if !message.isEmpty { Text(message).font(.subheadline).foregroundStyle(.orange) }
            KXPrimaryButton(title: "К списку клиентов", icon: "arrow.right",
                            disabled: reading || saving || !(Int(draft.count).map { (1...250).contains($0) } ?? false)) { confirmPlan() }
                .accessibilityIdentifier("scan.plan.continue")
        }
    }

    private var listSummary: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Text("\(listCount) / \(draft.planned)").font(.largeTitle.bold()).monospacedDigit()
                    .accessibilityIdentifier("scan.clients.count")
                Spacer()
                let bags = listCards.compactMap(\.bags).reduce(0, +)
                Text("\(draft.type.rawValue)  ·  \(bags) пак.\(listCards.contains { $0.bags == nil } ? " + ?" : "")")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            ProgressView(value: Double(min(listCount, draft.planned)), total: Double(max(1, draft.planned)))
                .tint(Color.kxGreen)
            Text("План трассы" + (draft.acceptedDistance.map { " · \(KXFormat.number($0)) км" } ?? " · без километража"))
                .font(.subheadline).foregroundStyle(.secondary)
        }
    }

    private var listImportButtons: some View {
        VStack(spacing: 10) {
            KXPrimaryButton(title: "Сканировать список", icon: "viewfinder", disabled: reading || saving || !mayScan) { openCamera(.orders) }
                .accessibilityIdentifier("scan.clients.scan")
            HStack(spacing: 10) {
                KXSecondaryButton(title: "Вручную", icon: "plus", disabled: reading || saving || !mayScan, compact: true) {
                    KXKeyboard.dismiss(); edit = KXScanCard(manual: true)
                }.accessibilityIdentifier("scan.clients.manual")
                KXSecondaryButton(title: "Исправить план", icon: "pencil", disabled: reading || saving, compact: true) {
                    KXKeyboard.dismiss(); message = ""; showingPlan = true
                }.accessibilityIdentifier("scan.clients.editPlan")
            }
            PhotosPicker(selection: $photos, maxSelectionCount: 24, selectionBehavior: .ordered, matching: .images) {
                Label("Список из галереи", systemImage: "photo.on.rectangle")
                    .font(.subheadline).frame(maxWidth: .infinity, minHeight: 44)
            }.buttonStyle(.plain).disabled(reading || saving || !mayScan)
                .simultaneousGesture(TapGesture().onEnded { KXKeyboard.dismiss() })
            if reading { ProgressView("Читаю снимки…") }
        }
    }

    private var importButtons: some View {
        VStack(spacing: 10) {
            KXPrimaryButton(title: reconciling || simple ? "Сканировать историю" : "Сканировать список", icon: "viewfinder") {
                openCamera(reconciling || simple ? .history : .orders)
            }.disabled(reading || !mayScan)
            PhotosPicker(selection: $photos, maxSelectionCount: 24, selectionBehavior: .ordered, matching: .images) {
                Label(reconciling || simple ? "История из галереи" : "Список из галереи", systemImage: "photo.on.rectangle")
            }.buttonStyle(KXActionButtonStyle(tone: .secondary)).disabled(reading || !mayScan)
                .simultaneousGesture(TapGesture().onEnded { KXKeyboard.dismiss() })
            if !mayScan { Text("Сначала укажите число заказов и нажмите «Задать норму».").font(.footnote).foregroundStyle(.secondary) }
            if reading { ProgressView("Читаю снимки…") }
        }
    }

    private func needsReview(_ card: KXScanCard) -> Bool {
        if reconciling { return card.tip == nil || card.conflicting || card.updateID == nil }
        return card.name.isEmpty || card.bags == nil || card.conflicting || (simple && card.tip == nil)
    }

    private var review: some View {
        let displayed = reconciling || simple ? draft.cards : listCards
        return VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("\(reconciling ? "Совпадения" : simple ? "К проверке" : "Клиенты") · \(displayed.count)").font(.headline)
                Spacer()
                if simple {
                    KXIconButton(title: "Добавить вручную", icon: "plus") {
                        KXKeyboard.dismiss(); edit = KXScanCard(manual: true)
                    }
                }
            }
            if !displayed.isEmpty {
                Text(tipsDescription(displayed))
                    .foregroundStyle(Color.kxGreen).font(.subheadline)
                if !reconciling && !simple {
                    Text("Непрочитанные чаевые остаются неизвестными и не мешают начать трассу. Итог сверяется по истории после доставки.")
                        .font(.caption).foregroundStyle(.secondary)
                }
                Toggle(reconciling || simple ? "Только неполные" : "Нужны уточнения", isOn: $unresolvedOnly).font(.subheadline)
                if !reconciling && !simple {
                    ForEach(existing.sorted { $0.position < $1.position }) { item in
                        if let index = draft.cards.firstIndex(where: { $0.updateID == item.id }) {
                            let card = draft.cards[index]
                            if !unresolvedOnly || needsReview(card) { row(index, card) }
                        } else {
                            let card = snapshot(item)
                            if !unresolvedOnly || needsReview(card) { savedRow(item, card: card) }
                        }
                    }
                }
                ForEach(Array(draft.cards.enumerated()), id: \.element.id) { index, card in
                    if (reconciling || simple || card.updateID == nil) && (!unresolvedOnly || needsReview(card)) { row(index, card) }
                }
            }
        }
    }

    private func snapshot(_ item: Customer) -> KXScanCard {
        KXScanCard(id: item.id, name: item.displayName, address: item.address,
                   bags: item.bags >= 0 ? item.bags : nil, tip: item.tipsHellers,
                   window: item.deliveryWindow ?? "", sourcePosition: item.position,
                   isRohlikPoint: item.isRohlikPoint, floor: item.deliveryFloor ?? "",
                   cargo: item.cargo ?? "", updateID: item.id)
    }

    private func tipsDescription(_ cards: [KXScanCard]) -> String {
        let values = cards.compactMap(\.tip)
        guard !values.isEmpty else { return "Чаевые пока не прочитаны" }
        let amount = KXFormat.money(values.reduce(0, +))
        if values.count == cards.count { return "Чаевые: \(amount)" }
        return "Прочитанные чаевые: \(amount) · \(values.count) из \(cards.count) заказов"
    }

    private func savedRow(_ item: Customer, card: KXScanCard) -> some View {
        KXCard {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text("\(item.position). \(item.displayName.isEmpty ? "Без имени" : item.displayName)").font(.headline)
                    Spacer()
                    KXIconButton(title: "Изменить заказ", icon: "pencil") { KXKeyboard.dismiss(); savedEdit = item }
                }
                Text(item.address).font(.subheadline)
                if item.isRohlikPoint == true { Label("Rohlík Point", systemImage: "shippingbox.fill").font(.caption.weight(.semibold)).foregroundStyle(Color.green) }
                Text(card.summary).font(.footnote).foregroundStyle(needsReview(card) ? Color.orange : Color.kxGreen)
            }
        }
    }

    private func row(_ index: Int, _ card: KXScanCard) -> some View {
        let related = existing.first { $0.id == card.updateID }
        let name = card.name.isEmpty ? (related?.displayName ?? "Без имени") : card.name
        let number = reconciling ? (related?.position ?? index+1) : simple ? index+1 :
            (related?.position ?? existing.count + draft.cards.prefix(index).filter { $0.updateID == nil }.count + 1)
        return KXCard {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text("\(number). \(name)").font(.headline)
                    Spacer()
                    KXIconButton(title: "Изменить заказ", icon: "pencil") { KXKeyboard.dismiss(); edit = card }
                }
                Text(card.address).font(.subheadline)
                if card.isRohlikPoint == true { Label("Rohlík Point", systemImage: "shippingbox.fill").font(.caption.weight(.semibold)).foregroundStyle(Color.green) }
                Text(card.summary).font(.footnote).foregroundStyle(needsReview(card) ? Color.orange : Color.kxGreen)
                if let minute = card.completedMinute { Text("Доставлено \(card.completedDay.map { "\($0) " } ?? "")\(KXFormat.minutesToTime(minute))").font(.caption) }
                if card.conflicting { Text("Данные на кадрах отличаются. Проверьте вручную.").font(.caption).foregroundStyle(.orange) }
                if reconciling {
                    Label(needsReview(card) ? "Нужно прочитать чаевые" : "Сверено", systemImage: needsReview(card) ? "viewfinder" : "checkmark.circle.fill")
                        .font(.subheadline.weight(.semibold)).foregroundStyle(needsReview(card) ? Color.orange : Color.kxGreen)
                }
                HStack(spacing: 10) {
                    if !reconciling && (simple || card.updateID == nil) {
                        KXIconButton(title: "Выше", icon: "arrow.up", disabled: index == 0) { move(card, by: -1) }
                        KXIconButton(title: "Ниже", icon: "arrow.down", disabled: index + 1 == draft.cards.count) { move(card, by: 1) }
                    }
                    Spacer()
                    KXIconButton(title: reconciling ? "Убрать из сверки" : card.updateID == nil ? "Удалить" : "Отменить изменения",
                                 icon: "trash", destructive: true) { discard(card) }
                }
            }
        }
    }

    @ViewBuilder private var heldReview: some View {
        if !draft.held.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text("Проверить · \(draft.held.count)").font(.headline).foregroundStyle(.orange)
                Text(reconciling ? "Только карточки с неоднозначными или разными данными. Остальные заказы сверяются автоматически." : "Проверьте возможные повторы и карточки сверх заданной нормы.")
                    .font(.footnote).foregroundStyle(.secondary)
                ForEach(draft.held) { card in heldRow(card) }
            }
        }
    }

    @ViewBuilder private var orphanReview: some View {
        if !orphanUpdates.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text("Устаревшие правки · \(orphanUpdates.count)").font(.headline).foregroundStyle(.orange)
                Text("Эти заказы не найдены в текущем списке. Правки сохранены в черновике и не добавляют новых заказов.")
                    .font(.footnote).foregroundStyle(.secondary)
                ForEach(orphanUpdates) { card in
                    KXCard {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(card.name.isEmpty ? "Без имени" : card.name).font(.headline)
                            Text(card.address).font(.subheadline)
                            Text(card.summary).font(.footnote).foregroundStyle(.secondary)
                            KXSecondaryButton(title: "Убрать устаревшую правку", icon: "trash", destructive: true) { discard(card) }
                        }
                    }
                }
            }
        }
    }

    private func heldRow(_ card: KXScanCard) -> some View {
        KXCard {
            VStack(alignment: .leading, spacing: 8) {
                Text(card.name.isEmpty ? "Без имени" : card.name).font(.headline)
                Text(card.address).font(.subheadline)
                Text(card.summary).font(.footnote)
                Text(card.reviewReason ?? "Проверьте карточку.").font(.caption).foregroundStyle(.orange)
                if let day = card.completedDay { Text("Дата в истории: \(day)").font(.caption) }
                if let minute = card.completedMinute { Text("Доставлено: \(KXFormat.minutesToTime(minute))").font(.caption) }
                HStack(spacing: 10) {
                    KXSecondaryButton(title: "Проверить", icon: "magnifyingglass", compact: true) { KXKeyboard.dismiss(); resolving = card }
                    KXIconButton(title: "Исключить", icon: "trash", destructive: true) { draft.discardHeld(card) }
                }
            }
        }
    }

    private func recovery(_ card: KXScanCard) -> some View {
        let related = existing.filter { KXScanCard.addressMatches($0.address,card.address) }
        let repeats = draft.cards.filter { $0.compatibleIdentity(card) || $0.couldBeRepeat(card) }
        return NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    KXCard {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(card.name.isEmpty ? "Клиент" : card.name).font(.headline)
                            Text(card.address)
                            Text(card.summary).font(.subheadline)
                            Text(card.reviewReason ?? "Проверьте карточку.").font(.subheadline).foregroundStyle(.orange)
                        }
                    }
                    if !related.isEmpty {
                        Text(related.count == 1 ? "Заказ в трассе" : "Какой это клиент?").font(.headline)
                        ForEach(related) { item in
                            Button {
                                matchHeld(card, to: item)
                                resolving = nil
                            } label: {
                                VStack(alignment: .leading, spacing: 5) {
                                    Text("№\(item.position) · \(item.displayName)").font(.headline)
                                    Text(item.address).font(.subheadline)
                                    Text(item.bags >= 0 ? "Ташки: \(item.bags)" : "Ташки не указаны").font(.caption)
                                }.frame(maxWidth: .infinity, alignment: .leading)
                            }.buttonStyle(KXActionButtonStyle(tone: .secondary))
                        }
                    }
                    if !reconciling {
                        ForEach(repeats) { item in
                            KXSecondaryButton(title: "Объединить с \(item.name.isEmpty ? item.address : item.name)", icon: "arrow.triangle.merge") {
                                mergeHeld(card, into: item); resolving = nil
                            }
                        }
                        KXSecondaryButton(title: "Это отдельный заказ", icon: "plus") { acceptEdited(card); resolving = nil }
                    }
                    KXPrimaryButton(title: "Исправить данные", icon: "pencil") { pendingEdit = card; resolving = nil }
                }.padding(16)
            }
            .navigationTitle("Проверка заказа")
            .navigationBarTitleDisplayMode(.inline)
            .kxBackButton()
            .kxPageBackground()
        }
    }

    private var grouping: some View {
        KXCard {
            VStack(alignment: .leading, spacing: 12) {
                Text("Разбивка на трассы").font(.headline)
                Text("Укажите тип и число заказов по порядку выезда. Заказы с известным временем доставки распределятся по времени, остальные — в порядке списка.")
                    .font(.footnote).foregroundStyle(.secondary)
                ForEach($draft.runs) { $run in
                    HStack {
                        Picker("Тип", selection: $run.type) {
                            ForEach(RouteType.allCases) { item in Text(item.rawValue).tag(item) }
                        }
                        KXInput(title: "Заказов", text: $run.count, keyboard: .numberPad)
                        KXIconButton(title: "Удалить трассу", icon: "minus", destructive: true) { let id = run.id; draft.runs.removeAll { $0.id == id } }
                    }
                }
                KXSecondaryButton(title: "Добавить трассу", icon: "plus") { KXKeyboard.dismiss(); draft.runs.append(KXDayRun()) }
            }
        }
    }

    private var submission: some View {
        VStack(alignment: .leading, spacing: 12) {
            if !message.isEmpty { Text(message).foregroundStyle(Color.orange).font(.subheadline) }
            if !reconciling && !simple {
                if !draft.planReady {
                    Text("План изменён. Подтвердите его через «Исправить план».").font(.subheadline).foregroundStyle(.orange)
                } else if !orphanUpdates.isEmpty {
                    Text("Уберите устаревшие правки перед стартом. Остальной список сохранится.").font(.subheadline).foregroundStyle(.orange)
                } else if listCount != draft.planned {
                    Text("Проверьте список. Сейчас \(listCount) из \(draft.planned).").font(.subheadline).foregroundStyle(.orange)
                } else if !draft.held.isEmpty || draft.cards.contains(where: { $0.conflicting || $0.key.isEmpty }) {
                    Text("Перед стартом проверьте карточки с неоднозначными данными.").font(.subheadline).foregroundStyle(.orange)
                }
                KXPrimaryButton(title: "Начать трассу", icon: "play.fill", disabled: reading || saving || !canStart) { save() }
                    .accessibilityIdentifier("scan.clients.start")
            } else if !draft.cards.isEmpty {
                KXPrimaryButton(title: reconciling ? "Подтвердить сверку" : "Сохранить историю",
                                icon: "checkmark.circle", disabled: reading || saving) { save() }
            }
            if !draft.cards.isEmpty || !draft.held.isEmpty {
                KXSecondaryButton(title: "Очистить список", icon: "trash", destructive: true) { KXKeyboard.dismiss(); confirmDiscard = true }
            }
        }
    }

    private func back() {
        KXKeyboard.dismiss()
        persist()
        if !draftReadFailed, planning, target != nil { showingPlan = false }
        else if let onBack { onBack() }
        else { dismiss() }
    }

    private func draftFile(shiftID: UUID, routeID: UUID?, suffix: String) -> URL {
        KXScanDraftFiles.url(shiftID: shiftID, routeID: routeID, suffix: suffix)
    }

    private func openCamera(_ setting: KXScanMode) {
        KXKeyboard.dismiss()
        guard setting == .counter || mayScan else { message = "Сначала задайте норму заказов."; return }
        mode = setting
    }

    private func invalidatePlanIfChanged() {
        guard draft.planConfirmed == true else { return }
        let distance = Double(draft.distance.replacingOccurrences(of: ",", with: "."))
        if Int(draft.count) != draft.acceptedCount || distance != draft.acceptedDistance ||
            target.map({ $0.type != draft.type || $0.warehouse != draft.warehouse }) == true { draft.planConfirmed = false }
    }

    private func confirmPlan() {
        KXKeyboard.dismiss()
        guard !saving, !reading, !draftReadFailed, !reconciling, !simple,
              let shift, shift.deletedAt == nil, shift.status == .active,
              loadedURL == file, target?.deletedAt == nil,
              target?.startedAt == nil, target?.confirmed != true else {
            message = "Смена или трасса изменилась. Откройте план заново."; return
        }
        guard let count = Int(draft.count), (1...250).contains(count) else { message = "Введите норму от 1 до 250 заказов."; return }
        let distance = Double(draft.distance.replacingOccurrences(of: ",", with: "."))
        guard draft.distance.isEmpty || (distance.map { $0.isFinite && (0...2000).contains($0) } ?? false) else {
            message = "Введите километраж от 0 до 2000."; return
        }
        guard existing.count + draft.newCount <= count else {
            message = "Уже есть \(existing.count + draft.newCount) заказов. Проверьте список перед уменьшением нормы."; return
        }
        var confirmed = draft
        confirmed.acceptedCount = count
        confirmed.acceptedDistance = distance
        confirmed.planConfirmed = true
        let current = target
        let trip = current ?? Route(shiftID: shift.id, date: shift.date,
                                    sequence: (dayRoutes.map(\.sequence).max() ?? 0) + 1,
                                    type: confirmed.type, warehouse: confirmed.warehouse,
                                    factualOrders: count, distanceKm: distance, confirmed: false)
        let previousURL = loadedURL
        let nextURL = draftFile(shiftID: shift.id, routeID: trip.id, suffix: "capture")
        var previousData: Data?
        var wroteDraft = false
        var changedStore = false
        saving = true
        defer { saving = false }
        do {
            if FileManager.default.fileExists(atPath: nextURL.path) { previousData = try Data(contentsOf: nextURL) }
            // Write the route-specific draft before publishing a Route. MainShell
            // may replace this view as soon as its query observes that Route.
            try JSONEncoder().encode(confirmed).write(to: nextURL, options: [.atomic, .completeFileProtection])
            wroteDraft = true
            changedStore = true
            if current == nil { context.insert(trip) }
            trip.factualOrders = count
            trip.distanceKm = distance
            trip.type = confirmed.type
            trip.warehouse = confirmed.warehouse
            for item in existing { item.routeType = confirmed.type }
            audit(context, action: "TRIP_PLAN", entityType: "Route", entityID: trip.id.uuidString,
                  details: "Трасса №\(trip.sequence), норма \(count).")
            try context.save()
            draft = confirmed
            preparedRoute = trip
            loadedURL = nextURL
            showingPlan = false
            message = ""
            if let previousURL, previousURL != nextURL { try? FileManager.default.removeItem(at: previousURL) }
        } catch {
            if changedStore { context.rollback() }
            var failure = "План не сохранён. \(error.localizedDescription)"
            if wroteDraft {
                do {
                    if let previousData { try previousData.write(to: nextURL, options: [.atomic, .completeFileProtection]) }
                    else { try FileManager.default.removeItem(at: nextURL) }
                } catch { failure += " Не удалось восстановить файл черновика. Повторите сохранение." }
            }
            message = failure
        }
    }

    private func acceptEdited(_ input: KXScanCard) {
        KXKeyboard.dismiss()
        let error = draft.acceptReviewed(input, existing: existing, reconciling: reconciling, limit: simple ? 250 : draft.planned, historyWindow: historyWindow, earlier: earlier)
        message = error ?? "Карточка подтверждена."
    }

    private func matchHeld(_ input: KXScanCard, to item: Customer) {
        var card = input
        card.updateID = item.id
        card.address = item.address
        acceptEdited(card)
    }

    private func mergeHeld(_ card: KXScanCard, into old: KXScanCard) {
        guard let index = draft.cards.firstIndex(where: { $0.id == old.id }) else { return }
        draft.cards[index].complete(from: card)
        draft.discardHeld(card)
        message = draft.cards[index].conflicting ? "Повтор объединён. Различающиеся ташки или чаевые нужно проверить." : "Повтор объединён."
    }

    private func discard(_ card: KXScanCard) {
        if draft.ignoredReadings == nil { draft.ignoredReadings = [] }
        draft.ignoredReadings?.append(KXScanDraft.signature(card))
        draft.cards.removeAll { $0.id == card.id }
    }

    private func move(_ card: KXScanCard, by delta: Int) {
        guard let i = draft.cards.firstIndex(where: { $0.id == card.id }), draft.cards.indices.contains(i+delta) else { return }
        draft.cards.swapAt(i, i + delta)
    }

    private func load(_ value: URL?) {
        guard value != loadedURL else { return }
        loadedURL = value
        draftReadFailed = false
        do {
            var data = try value.flatMap { try KXScanDraftFiles.read($0) }
            var migratedURL: URL?
            // History never adopts an insertion draft. A read/decoding error is
            // not an empty draft and must not erase the file on the next save.
            if data == nil, !reconciling, let value {
                let legacy = value.deletingLastPathComponent().appendingPathComponent(value.lastPathComponent.replacingOccurrences(of: "-capture.json", with: ".json"))
                data = try KXScanDraftFiles.read(legacy)
                if data != nil { migratedURL = legacy }
            }
            if let data {
                let old = try JSONDecoder().decode(KXScanDraft.self, from: data)
                draft = old
                if !reconciling, !simple, let target, old.planReady,
                   target.factualOrders != old.planned || target.distanceKm != old.acceptedDistance ||
                    target.type != old.type || target.warehouse != old.warehouse {
                    draft.planConfirmed = false
                    message = "План трассы изменился. Проверьте и подтвердите параметры."
                }
                showingPlan = !reconciling && !simple && (target == nil || !draft.planReady)
                showDistance = !old.distance.isEmpty
                if reconciling { draft.revalidateHistory(existing: existing, window: historyWindow, earlier: earlier) }
                if let migratedURL, let value {
                    do {
                        try data.write(to: value, options: [.atomic, .completeFileProtection])
                        try? FileManager.default.removeItem(at: migratedURL)
                    } catch { message = "Черновик прочитан; перенос в новый формат пока не сохранён." }
                }
            } else { empty() }
#if DEBUG && targetEnvironment(simulator)
            seedVerification()
#endif
        } catch {
            draftReadFailed = true
            message = "Не удалось прочитать черновик. Файл сохранён. \(error.localizedDescription)"
        }
    }

#if DEBUG && targetEnvironment(simulator)
    private func seedVerification() {
        guard loadedURL != nil, loadedURL == file, !verificationSeeded,
              let index = ProcessInfo.processInfo.arguments.firstIndex(of: "-kxVerifyScreen"),
              ProcessInfo.processInfo.arguments.indices.contains(index+1) else { return }
        let screen = ProcessInfo.processInfo.arguments[index+1]
        if ["scan-plan", "scan-list"].contains(screen), !reconciling, shift != nil, target == nil {
            verificationSeeded = true
            draft.count = "18"; draft.distance = "25"
            showingPlan = true
            if screen == "scan-list" { confirmPlan() }
        } else if screen == "scan-review", reconciling, existing.count >= 2 {
            verificationSeeded = true
            // Fictional in-memory fixtures enter through the same parser,
            // independent-frame evidence and admission as the actual camera.
            // No date/cargo is supplied: that is the failed real-world layout.
            let clients = Array(existing.sorted { $0.position < $1.position }.prefix(2))
            let lines = clients.enumerated().flatMap { offset, item in
                ["\(item.position). \(item.displayName)", item.address,
                 "Tašky: \(item.bags)", "Dýško: \(offset == 0 ? 40 : 0) Kč"]
            }
            var boxes = lines.enumerated().map { index, text in
                KXBox(text: text, rect: CGRect(x: 0.08, y: 0.04+Double(index)*0.045, width: 0.76, height: 0.025))
            }
            for (offset,item) in clients.enumerated() where item.isRohlikPoint == true {
                boxes.append(KXBox(text: "", rect: CGRect(x: 0.87, y: 0.04+Double(offset*4+2)*0.045, width: 0.035, height: 0.03), symbol: "rohlikPoint"))
            }
            let batch = KXScanBatch(boxes: boxes)
            var evidence = KXScanEvidence()
            for _ in 0..<2 {
                var stable = batch
                stable.cards = evidence.confirmed(batch.cards)
                draft.receive(stable, existing: existing, counters: false, orders: true, reconciling: true,
                              expected: existing.count, historyWindow: historyWindow, ordering: batch.cards, earlier: earlier)
            }
        }
    }
#endif

    private func empty() {
        if let loadedURL { try? FileManager.default.removeItem(at: loadedURL) }
        draftReadFailed = false
        var fresh = KXScanDraft()
        fresh.warehouse = target?.warehouse ?? shift?.warehouse ?? .liboc
        if let target {
            fresh.type = target.type
            fresh.count = String(target.factualOrders)
            fresh.distance = target.distanceKm.map { KXFormat.number($0) } ?? ""
            fresh.acceptedCount = target.factualOrders
            fresh.acceptedDistance = target.distanceKm
            fresh.planConfirmed = target.factualOrders > 0
        }
        draft = fresh
        showingPlan = !reconciling && !simple && (target == nil || !fresh.planReady)
        showDistance = !fresh.distance.isEmpty
        message = ""
    }

    private func persist() {
        guard !saving, !draftReadFailed, let loadedURL, loadedURL == file else { return }
        do {
            try JSONEncoder().encode(draft).write(to: loadedURL, options: [.atomic, .completeFileProtection])
        } catch { message = "Черновик пока не сохранён. \(error.localizedDescription)" }
    }

    @MainActor private func importPhotos(_ items: [PhotosPickerItem]) async {
        KXKeyboard.dismiss()
        guard mayScan else { message = "Сначала задайте норму заказов."; photos = []; return }
        reading = true
        let key = file
        defer { reading = false; photos = [] }
        let count = draft.cards.count
        var failed = false
        for item in items {
            do {
                guard let data = try await item.loadTransferable(type: Data.self),
                      let image = UIImage(data: data) else { failed = true; continue }
                let document = try await OCRService.recognize(image, correctLanguage: false)
                guard key == file else { return }
                let boxes = document.lines.map { KXBox(text: $0.text, rect: $0.rect, confidence: $0.confidence) } + document.symbols
                var batch = KXScanBatch(boxes: boxes)
                batch.applyKnownPoints(knownPointKeys.union(draft.cards.filter { $0.isRohlikPoint == true }.map { AddressMark.canonical($0.address) }))
                draft.receive(batch, existing: existing, counters: false, orders: true,
                              reconciling: reconciling, expected: expected, historyWindow: historyWindow, earlier: earlier)
            } catch { failed = true }
        }
        message = "\(reconciling ? "Найдено совпадений" : "Добавлено карточек"): \(draft.cards.count - count)." +
            (draft.held.isEmpty ? "" : " Нужно проверить: \(draft.held.count).") + (failed ? " Часть снимков не прочитана." : "")
    }

    private func save() {
        KXKeyboard.dismiss()
        guard !saving, !reading, !draftReadFailed, (!draft.cards.isEmpty || (!reconciling && !simple && !existing.isEmpty)),
              let shift, shift.deletedAt == nil, shift.status == .active,
              loadedURL == file, target?.deletedAt == nil else {
            message = "Смена или трасса изменилась. Откройте сканер заново."
            return
        }
        if reconciling { draft.revalidateHistory(existing: existing, window: historyWindow, earlier: earlier) }
        guard draft.held.isEmpty else { message = "Откройте раздел «Проверить» и уточните оставшиеся карточки."; return }
        if target?.confirmed == true { message = "Трасса уже закрыта. Откройте её из истории."; return }
        if reconciling && (target == nil || target?.startedAt == nil) { message = "Откройте сверку из начатой трассы."; return }
        if !reconciling && !simple && !draft.planReady { message = "Подтвердите план через «Исправить план»."; return }
        let wasSimple = simple
        let current = target
        let old = existing
        if let issue = draft.duplicateIssue(existing: old) { message = issue; return }
        var editedIDs = Set<UUID>()
        var additions: [KXScanCard] = []
        var updates: [(KXScanCard,Customer)] = []
        for (i, card) in draft.cards.enumerated() {
            if card.conflicting || card.key.isEmpty {
                message = "Уточните данные заказа №\(i+1)."; return
            }
            if draft.cards[..<i].contains(where: { $0.same(card) }) {
                message = "Заказ №\(i+1) повторяется. Совпадают адрес, ташки и чаевые."; return
            }
            if !reconciling && old.contains(where: { card.same($0) && card.updateID != $0.id }) {
                message = "Заказ №\(i+1) уже есть в трассе."; return
            }
            if reconciling, let issue = card.historyProblem(in: historyWindow) {
                message = "Заказ №\(i+1): \(issue)"; return
            }
            if reconciling, let issue = KXScanDraft.earlierHistoryProblem(card, earlier: earlier, window: historyWindow, allowUncertain: card.edited) {
                message = "Заказ №\(i+1): \(issue)"; return
            }
            if reconciling || wasSimple {
                guard let tip = card.tip, (0...99_999_999).contains(tip) else {
                    message = "Проверьте чаевые заказа №\(i+1). Если чаевых нет, укажите 0."; return
                }
            }
            if let id = card.updateID {
                guard let item = old.first(where: { $0.id == id }),
                      KXScanCard.addressMatches(item.address,card.address), editedIDs.insert(id).inserted else {
                    message = "Проверьте совпадение заказа №\(i+1)."; return
                }
                updates.append((card, item))
            } else {
                if reconciling { message = "Сопоставьте заказ №\(i+1) с заказом этой трассы."; return }
                additions.append(card)
            }
        }
        var groups: [(RouteType, [KXScanCard])] = []
        if wasSimple && !additions.isEmpty {
            let sorted = additions.sorted { ($0.completedMinute ?? 1440) < ($1.completedMinute ?? 1440) }
            let runs = draft.runs.isEmpty ? [KXDayRun(type: .ot, count: String(sorted.count))] : draft.runs
            var start = 0
            for run in runs {
                guard let n = Int(run.count), (1...250).contains(n), start + n <= sorted.count else {
                    message = "Число заказов по трассам должно совпадать с числом новых заказов."; return
                }
                groups.append((run.type, Array(sorted[start..<(start+n)])))
                start += n
            }
            guard start == sorted.count else { message = "Распределите оставшиеся заказы по трассам."; return }
        }
        let planned = draft.planned
        if !wasSimple && !reconciling {
            if current?.startedAt != nil { message = "Трасса уже начата. Используйте «Сверить» для проверки истории."; return }
            guard current != nil, (1...250).contains(planned), old.count + additions.count == planned else {
                message = "В списке \(old.count + additions.count) из \(planned). Проверьте пропуски и повторы или исправьте план."; return
            }
        }
        let number = (dayRoutes.map(\.sequence).max() ?? 0) + 1
        let source: DataSource = draft.cards.allSatisfy(\.manual) ? .manual : .ocr
        saving = true
        defer { saving = false }
        let oldURL = loadedURL
        var destination: Route?
        var finished: [Route] = []
        do {
            for (card, item) in updates {
                let changed = (card.bags != nil && card.bags != item.bags) || (card.tip != nil && card.tip != item.tipsHellers)
                if let n = card.bags { item.bags = n }
                if let n = card.tip { item.tipsHellers = n }
                if reconciling || wasSimple { item.historyCheckedAt = .now }
                else if changed { item.historyCheckedAt = nil }
                fill(item, with: card, date: shift.date)
            }
            if reconciling {
                destination = current
            } else if wasSimple {
                for (offset, run) in groups.enumerated() {
                    let trip = Route(shiftID: shift.id, date: shift.date, sequence: number + offset, type: run.0,
                                     warehouse: shift.warehouse, factualOrders: run.1.count, confirmed: true, source: source)
                    trip.finishedAt = .now
                    context.insert(trip)
                    append(run.1, to: trip, after: 0, checked: true)
                    finished.append(trip)
                }
            } else {
                guard let trip = current else { throw TripIssue("Сначала сохраните план трассы.") }
                let allRows = customers.filter { $0.routeID == trip.id && $0.deletedAt == nil }
                trip.distanceKm = draft.acceptedDistance
                trip.factualOrders = planned
                if !draft.cards.isEmpty { trip.sourceRaw = source.rawValue }
                let inserted = append(additions, to: trip, after: allRows.map(\.position).max() ?? 0, checked: false)
                // @Query can refresh after this transaction. Include each newly
                // inserted row explicitly, plus the same-day cargo outside this route.
                let insertedIDs = Set(inserted.map(\.id))
                let allForStart = customers.filter { !insertedIDs.contains($0.id) } + inserted
                try TripLedger.start(trip, shift: shift, all: allForStart, context: context)
                destination = trip
            }
            audit(context, action: reconciling ? "reconcile" : "import", entityType: "orders",
                  entityID: destination?.id.uuidString ?? shift.id.uuidString,
                  details: "Добавлено \(additions.count), обновлено \(updates.count).")
            for card in draft.cards where card.isRohlikPoint == true {
                if let id = card.updateID, updates.first(where: { $0.1.id == id })?.1.isRohlikPoint == false { continue }
                try AddressMark.recordRohlikPoint(card.address, context: context)
            }
            try context.save()
            KXReaction.closed(finished, context: context)
            if let oldURL { try? FileManager.default.removeItem(at: oldURL) }
            loadedURL = nil
            if !reconciling && !wasSimple, let destination {
                if let onStarted { onStarted() }
                else { link = destination; opened = true }
            } else {
                load(file)
                if reconciling { dismiss() }
                else { message = "История сохранена. Новых трасс \(finished.count)." }
            }
        } catch {
            context.rollback()
            message = "Сохранить не удалось. \(error.localizedDescription)"
        }
    }

    @discardableResult
    private func append(_ items: [KXScanCard], to trip: Route, after last: Int, checked: Bool) -> [Customer] {
        var inserted: [Customer] = []
        for (index, card) in items.enumerated() {
            let customer = Customer(routeID: trip.id, date: trip.date, routeSequence: trip.sequence, routeType: trip.type,
                                    position: last + index + 1, photoOrder: last + index + 1,
                                    firstName: "", address: card.address,
                                    normalizedAddress: RuianAddressService.normalize(card.address), bags: card.bags ?? -1,
                                    tipsHellers: card.tip ?? 0, source: card.manual ? .manual : .ocr)
            customer.tipsHellers = card.tip
            customer.historyCheckedAt = checked && card.tip != nil ? .now : nil
            fill(customer, with: card, date: trip.date)
            context.insert(customer)
            inserted.append(customer)
        }
        return inserted
    }

    private func fill(_ customer: Customer, with card: KXScanCard, date: Date) {
        if let point = card.isRohlikPoint, customer.isRohlikPoint != false || card.edited { customer.isRohlikPoint = point }
        if !card.name.isEmpty && (customer.displayName.isEmpty || card.edited) {
            let parts = card.name.split(separator: " ", maxSplits: 1)
            customer.firstName = parts.first.map(String.init) ?? ""
            customer.lastName = parts.dropFirst().first.map(String.init) ?? ""
        }
        if !card.window.isEmpty { customer.deliveryWindow = card.window }
        if !card.floor.isEmpty { customer.deliveryFloor = card.floor }
        if !card.cargo.isEmpty { customer.cargo = card.cargo }
        if let stamp = card.explicitCompletion() {
            customer.deliveredAt = stamp
        } else if reconciling {
            if let historyWindow {
                let candidates = card.possibleCompletions(in: historyWindow)
                if candidates.count == 1 { customer.deliveredAt = candidates[0] }
            }
        } else if let m = card.completedMinute {
            customer.deliveredAt = Calendar.current.date(bySettingHour: m / 60, minute: m % 60, second: 0, of: date)
        }
    }
}

enum KXScanDraftFiles {
    struct Summary: Equatable, Sendable {
        let newCount: Int
        let heldCount: Int
    }

    static func url(shiftID: UUID, routeID: UUID?, suffix: String) -> URL {
        URL.cachesDirectory.appendingPathComponent("kx-draft-\(shiftID.uuidString)-\(routeID?.uuidString ?? "new")-\(suffix).json")
    }

    static func read(_ url: URL) throws -> Data? {
        do { return try Data(contentsOf: url) }
        catch let error as CocoaError where error.code == .fileReadNoSuchFile { return nil }
    }

    static func summary(shiftID: UUID, routeID: UUID) throws -> Summary {
        let current = url(shiftID: shiftID, routeID: routeID, suffix: "capture")
        let legacy = current.deletingLastPathComponent().appendingPathComponent(current.lastPathComponent.replacingOccurrences(of: "-capture.json", with: ".json"))
        let data = try read(current) ?? read(legacy)
        guard let data else { return Summary(newCount: 0, heldCount: 0) }
        return try summarize(data)
    }

    static func summarize(_ data: Data) throws -> Summary {
        let draft = try JSONDecoder().decode(KXScanDraft.self, from: data)
        return Summary(newCount: draft.newCount, heldCount: draft.held.count)
    }
}
