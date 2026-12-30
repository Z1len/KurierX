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
    var floor = ""
    var cargo = ""
    var updateID: UUID?
    var edited = false
    var manual = false
    var conflicting = false

    static func canonical(_ s: String) -> String {
        KXText.clean(s).filter { $0.isLetter || $0.isNumber || $0 == "/" }
    }
    var key: String { Self.canonical(address) }
    var nameKey: String { Self.canonical(name) }

    func same(_ other: KXScanCard) -> Bool {
        guard !key.isEmpty, key == other.key, key.contains(where: \.isNumber),
              let bags, let tip else { return false }
        return other.bags == bags && other.tip == tip
    }
    func same(_ customer: Customer) -> Bool {
        guard let bags, let tip, bags == customer.bags, tip == customer.tipsHellers else { return false }
        return !key.isEmpty && key.contains(where: \.isNumber) && key == Self.canonical(customer.address)
    }

    mutating func complete(from next: KXScanCard) {
        guard !edited else { return }
        if name.isEmpty { name = next.name }
        if completedMinute == nil { completedMinute = next.completedMinute }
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

    init(boxes: [KXBox]) {
        guard !boxes.isEmpty, boxes.count < 400 else { return }
        quality = boxes.reduce(Float.zero) { $0 + $1.confidence } / Float(boxes.count)
        let rows = KXText.rows(boxes)
        let lines = rows.map { row in
            row.map(\.text).joined(separator: " ").trimmingCharacters(in: .whitespacesAndNewlines)
        }
        let text = KXText.clean(lines.joined(separator: " "))
        let count = KXText.first(text, #"(?:zbyv(?:a|ajic[iy])?\.?\s*zakaz(?:ek|ky)|pocet objednavek|orders|заказов)\s*[:.]?\s*(\d{1,3})\b"#)
            ?? KXText.first(text, #"\b(\d{1,3})\s*(?:zakazek|objednavek|orders|заказов)"#)
        if let count, let value = Int(count), (1...250).contains(value) { orders = value }
        if let km = KXText.first(text, #"(?:zbyvajici trasa|vzdalenost|trasa|маршрут)\s*[:.]?\s*(\d{1,4}(?:[.,]\d{1,2})?)\s*km"#)
                        ?? KXText.first(text, #"\b(\d{1,4}(?:[.,]\d{1,2})?)\s*km\b"#),
           let value = Double(km.replacingOccurrences(of: ",", with: ".")), (0.01...2000).contains(value) {
            kilometers = value
        }

        var anchors: [(begin: Int, end: Int, address: String)] = []
        let banned = #"(?i)^(?:praha\s*\d|zakazk|odjet|odchylka|teplota|zbyv|sklad|planov|navigovat|liboc\b|objedn|doru|task|patro|cena|dysko|rampa|cargo|platba|poschod|vchod|zvonek|id\b|telefon|vaha|cislo|bali[ck]|kuryr|soucet|typ platby|placeno|historie|seznam|vyzved|trasa\b|poznam|naklad|celkem|zakaznik|spropitne|payment|total|price|tips?\b)"#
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
                  value.range(of: #"(?i)\b(?:km|kč|kc|czk|kg)\b"#, options: .regularExpression) == nil else { continue }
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

        for (index, anchor) in anchors.enumerated() {
            let from = max((index == 0 ? 0 : anchors[index-1].end+1), anchor.begin - 4)
            let to = index+1 == anchors.count ? lines.count : anchors[index+1].begin
            guard from <= anchor.begin, to > anchor.end else { continue }
            let head = lines[from..<anchor.begin]
            let labels = head.joined(separator: " ")
            let details = lines[(anchor.end+1)..<to].prefix(14).prefix(while: {
                $0.range(of: #"(?i)^(?:navigovat|doru[cč]eno|pl[aá]nov|\d\d?:\d\d\s*[-–])"#, options: .regularExpression) == nil
            })
            let body = KXText.clean(details.joined(separator: " "))
            let names = head.reversed().map {
                $0.replacingOccurrences(of: #"^(?:\[\s*\d{1,3}\s*\]\s*|#?\d{1,3}[.)\]]?\s+)"#, with: "", options: .regularExpression)
                    .replacingOccurrences(of: #"\s*\(.*$"#, with: "", options: .regularExpression)
            }
            var card = KXScanCard()
            card.address = anchor.address
            card.name = names.first(where: { s in
                !excluded(s) && s.count >= 2 && s.count <= 70 && s.range(of: #"^[\p{L}][\p{L} .'’\-]{1,69}$"#, options: .regularExpression) != nil
            }) ?? ""
            card.window = KXText.first(labels, #"((?:[01]?\d|2[0-3]):[0-5]\d\s*[-–—]\s*(?:[01]?\d|2[0-3]):[0-5]\d)"#) ?? ""
            let stamp = KXText.groups(KXText.clean(labels), #"\bdoruceno\s*(?:v\s*)?:?\s*(?:\d{1,2}[., ]+\d{1,2}[., ]+\d{4}\s+)?([01]?\d|2[0-3]):([0-5]\d)(?!\s*-)"#)
            if stamp.count == 3, let hour = Int(stamp[1]), let minute = Int(stamp[2]) {
                card.completedMinute = hour * 60 + minute
            }
            card.floor = KXText.first(body, #"\bpatro\s*[:.]?\s*(-?\d{1,3}|prizemi|suter[eé]n)"#) ?? ""
            card.cargo = KXText.first(body, #"\bcargo\s*[:.]?\s*([a-z0-9-]{1,12})"#)?.uppercased() ?? ""
            card.bags = Self.bags(body)
            if let t = KXText.first(body, #"\b(?:d\s*[yÿ]\s*[s58]\s*k\s*[o0]|spropitne|tips?|чаевые)\s*[:.]?\s*(\d{1,5}(?:[.,]\s*\d{1,2})?)\s*(?:k\s*[ce]|czk)\b"#),
               let amt = Double(t.replacingOccurrences(of: " ", with: "").replacingOccurrences(of: ",", with: ".")) {
                card.tip = Int64((amt * 100).rounded())
            }
            guard !card.name.isEmpty || card.bags != nil || card.tip != nil else { continue }
            cards.append(card)
            let rect = rows[anchor.begin...anchor.end].flatMap { $0 }.reduce(CGRect.null) { $0.union($1.rect) }
            frames.append(rect)
        }
    }

    private static func bags(_ s: String) -> Int? {
        let value = s.replacingOccurrences(of: #"(?<=[(\[])o(?=[)\]])"#, with: "0", options: .regularExpression)
        let terms = KXText.groups(value, #"\ba\s*[\[(](\d{1,3})[\])][\s+\-]*c\s*[\[(](\d{1,3})[\])][\s+\-]*f\s*[\[(](\d{1,3})[\])]"#)
        let total = KXText.first(value, #"(?:f\s*[\[(]\d{1,3}[\])]\s*[-=]?\s*[\[(]|=\s*[\[(]?)\s*(\d{1,3})\s*[\])]?"#).flatMap(Int.init)
        if terms.count == 4 {
            let sum = terms.dropFirst().compactMap { Int($0) }.reduce(0, +)
            if let total, total > 0 && total != sum { return nil }
            return (1...999).contains(sum) ? sum : nil
        }
        if let total, total > 0 { return total }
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
                self.session.stopRunning()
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
private struct KXScanDraft: Codable, Equatable {
    var runs: [KXDayRun] = []
    var count = ""
    var distance = ""
    var type = RouteType.ot
    var warehouse = Warehouse.liboc
    var cards: [KXScanCard] = []

    mutating func receive(_ batch: KXScanBatch, existing: [Customer], counters: Bool, orders: Bool) {
        if counters {
            if count.isEmpty, let n = batch.orders { count = String(n) }
            if distance.isEmpty, let km = batch.kilometers { distance = KXFormat.number(km) }
        }
        guard orders else { return }
        var matched = Set<UUID>()
        for card in batch.cards {
            if let i = cards.firstIndex(where: { $0.same(card) }) {
                cards[i].complete(from: card)
                matched.insert(cards[i].id)
                continue
            }
            if let i = cards.firstIndex(where: {
                !matched.contains($0.id) && $0.key == card.key &&
                    ($0.completedMinute == nil || card.completedMinute == nil || $0.completedMinute == card.completedMinute) &&
                    ($0.nameKey == card.nameKey || $0.nameKey.isEmpty || card.nameKey.isEmpty) &&
                    ($0.window.isEmpty || card.window.isEmpty || $0.window == card.window)
            }) {
                cards[i].complete(from: card)
                matched.insert(cards[i].id)
                continue
            }
            if existing.contains(where: { card.same($0) }) { continue }
            if cards.count < 250 {
                var added = card
                let matches = existing.filter {
                    KXScanCard.canonical($0.address) == card.key &&
                        !card.nameKey.isEmpty && KXScanCard.canonical($0.displayName) == card.nameKey
                }
                if matches.count == 1 { added.updateID = matches[0].id }
                matched.insert(added.id)
                cards.append(added)
            }
        }
    }

    var newCount: Int { cards.filter { $0.updateID == nil }.count }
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
    @State private var paused = false
    @State private var zoom: CGFloat = 1
    @State private var torch = false
    @State private var countVote: Int?
    @State private var distanceVote: Double?
    @State private var lastCard: KXScanCard?
    @State private var recent = false
    @State private var point: CGPoint?

    private var progress: Int { mode == .history ? draft.cards.count : existing.count + draft.newCount }
    private var total: Int { Int(draft.count) ?? 0 }
    private var status: String {
        if mode == .counter {
            return "\(draft.count.isEmpty ? "?" : draft.count) зак. · \(draft.distance.isEmpty ? "?" : draft.distance) км"
        }
        return "\(progress) / \(total > 0 ? String(total) : "—")"
    }
    private var advice: String {
        if !camera.message.isEmpty { return camera.message }
        if paused { return "Поставьте нужную карточку в кадр и продолжите." }
        if camera.batch.quality < 0.48 { return "Коснитесь текста для фокусировки. Уберите блики и держите телефон ровно." }
        switch mode {
        case .counter: return "Покажите Zbýv. zakázek и Zbývající trasa вместе с числами."
        case .history: return "Листайте от новых к старым. Покажите адрес и Dýško вместе."
        case .orders: return "Листайте плавно. Оставляйте одну карточку с прошлого кадра."
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                Button { dismiss() } label: { Image(systemName: "xmark").frame(width: 38, height: 44) }.accessibilityLabel("Закрыть")
                Text(mode.rawValue).font(.headline).lineLimit(1).minimumScaleFactor(0.7)
                Spacer()
                Text(status).foregroundStyle(Color.kxGreen).font(.subheadline.bold()).monospacedDigit()
                Button {
                    torch.toggle()
                    camera.configure(zoom: zoom, light: torch)
                } label: {
                    Image(systemName: torch ? "flashlight.on.fill" : "flashlight.off.fill").frame(width: 38, height: 44)
                }.accessibilityLabel("Фонарик")
            }.padding(.horizontal, 6)
            if mode != .counter && total > 0 {
                ProgressView(value: min(Double(progress) / Double(total), 1.0)).tint(Color.kxGreen)
            }
            preview
            controls
        }
        .background(Color.kxBackground.ignoresSafeArea())
        .preferredColorScheme(.dark)
        .onAppear { camera.run(phase == .active) }
        .onDisappear { camera.run(false) }
        .onChange(of: phase) { _, value in camera.run(value == .active && !paused) }
        .onReceive(camera.$batch) { shot in
            guard !paused && phase == .active else { return }
            if mode == .counter {
                if let n = shot.orders, n == countVote { draft.count = String(n) }
                if let d = shot.kilometers, d == distanceVote { draft.distance = KXFormat.number(d) }
                countVote = shot.orders
                distanceVote = shot.kilometers
            } else {
                let previous = draft.cards.count
                draft.receive(shot, existing: existing, counters: false, orders: true)
                if let last = shot.cards.last { lastCard = draft.cards.last(where: { $0.key == last.key }) ?? last }
                if draft.cards.count != previous { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
            }
        }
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
                ForEach(Array(camera.batch.frames.enumerated()), id: \.offset) { _, rect in
                    RoundedRectangle(cornerRadius: 6).stroke(Color.kxGreen, lineWidth: 2)
                        .frame(width: rect.width * width + 8, height: rect.height * height + 6)
                        .position(x: (size.width - width) / 2 + rect.midX * width,
                                  y: (size.height - height) / 2 + rect.midY * height)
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
                if mode != .counter && !draft.cards.isEmpty {
                    DisclosureGroup("Последние заказы", isExpanded: $recent) {
                        ForEach(draft.cards.suffix(3)) { card in
                            Text(card.address).lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }.font(.caption).padding(10).background(.black.opacity(0.8), in: RoundedRectangle(cornerRadius: 10))
                }
            }.padding(10)
        }.clipped()
    }

    private var controls: some View {
        VStack(alignment: .leading, spacing: 7) {
            if let card = lastCard {
                Text(card.name.isEmpty ? "Имя не прочитано" : card.name).font(.headline).foregroundStyle(Color.kxGreen).lineLimit(1)
                Text(card.summary).font(.footnote).foregroundStyle(.secondary)
                Text(card.address).font(.footnote).lineLimit(1)
            }
            Text(advice).font(.subheadline).frame(maxWidth: .infinity, alignment: .leading)
            HStack {
                KXSecondaryButton(title: paused ? "Продолжить" : "Пауза") {
                    paused.toggle()
                    camera.run(!paused)
                    if !paused { camera.configure(zoom: zoom, light: torch) }
                }
                KXPrimaryButton(title: mode == .counter && draft.count.isEmpty ? "Вручную" : "Проверить") { dismiss() }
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
    @State private var problem = ""
    @State private var matches: [RuianSuggestion] = []
    let onSave: (KXScanCard) -> Void

    init(card: KXScanCard, onSave: @escaping (KXScanCard) -> Void) {
        _card = State(initialValue: card)
        _count = State(initialValue: card.bags.map { String($0) } ?? "")
        _tip = State(initialValue: card.tip.map { KXFormat.number(Double($0) / 100, digits: 2) } ?? "")
        _completed = State(initialValue: card.completedMinute.map { KXFormat.minutesToTime($0) } ?? "")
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
                        }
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
                    KXInput(title: "Окно доставки", text: $card.window)
                    KXInput(title: "Доставлено, ЧЧ:ММ", text: $completed, keyboard: .numbersAndPunctuation)
                    KXErrorText(text: problem)
                    KXPrimaryButton(title: "Сохранить", icon: "checkmark") { apply() }
                }.padding(16)
            }
            .navigationTitle("Проверка заказа")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Отмена") { dismiss() } } }
            .scrollDismissesKeyboard(.interactively)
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
        next.conflicting = false
        next.edited = true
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
    private let route: Route?
    @State private var draft = KXScanDraft()
    @State private var mode: KXScanMode?
    @State private var startShift = false
    @State private var edit: KXScanCard?
    @State private var photos: [PhotosPickerItem] = []
    @State private var reading = false
    @State private var message = ""
    @State private var link: Route?
    @State private var opened = false
    @State private var confirmDiscard = false
    @State private var loadedURL: URL?
    @State private var saving = false
    @State private var unresolvedOnly = false

    init(route: Route? = nil) { self.route = route }

    private var shift: Shift? {
        shifts.first { s in
            guard s.deletedAt == nil else { return false }
            if let route { return route.shiftID == s.id }
            return s.status == .active
        }
    }
    private var target: Route? {
        route ?? routes.first { $0.shiftID == shift?.id && $0.deletedAt == nil && !$0.confirmed }
    }
    private var simple: Bool { shift?.simple == true && target == nil }
    private var dayRoutes: [Route] { routes.filter { $0.deletedAt == nil && $0.shiftID == shift?.id } }
    private var existing: [Customer] {
        let ids = Set(dayRoutes.map(\.id))
        return customers.filter { item in
            guard let routeID = item.routeID, item.deletedAt == nil, !item.cancelled else { return false }
            return simple ? ids.contains(routeID) : routeID == target?.id
        }
    }

    private var file: URL? {
        guard let shift else { return nil }
        return URL.cachesDirectory.appendingPathComponent("kx-draft-\(shift.id.uuidString)-\(target?.id.uuidString ?? "new").json")
    }

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 14) {
                if let shift {
                    KXHeader(title: simple ? "История за день" : (target == nil ? "Новая трасса" : "Сверка заказов"),
                             subtitle: "\(KXFormat.shortDate(shift.date))  ·  \(shift.warehouse.rawValue)")
                    if let target, route == nil {
                        NavigationLink { LiveTripView(route: target) } label: {
                            KXSectionRow(title: "Открыть трассу №\(target.sequence)",
                                         subtitle: "Продолжить маршрут", icon: "map.fill")
                        }.buttonStyle(.plain)
                    }
                    if !simple { plan }
                    importButtons
                    review
                    if simple { grouping }
                    submission
                } else {
                    KXHeader(title: "Сканирование", subtitle: "Сначала откройте смену для сохранения трассы.")
                    KXPrimaryButton(title: "Начать смену", icon: "play.fill") { startShift = true }
                }
            }.padding(16)
        }
        .scrollDismissesKeyboard(.interactively)
        .kxPageBackground()
        .navigationBarTitleDisplayMode(.inline)
        .navigationDestination(isPresented: $opened) { if let link { LiveTripView(route: link) } }
        .sheet(isPresented: $startShift) { StartShiftSheet() }
        .sheet(item: $edit) { item in
            KXScanEditor(card: item) { card in
                if let index = draft.cards.firstIndex(where: { $0.id == card.id }) { draft.cards[index] = card }
                else { draft.cards.append(card) }
            }
        }
        .fullScreenCover(item: $mode) { setting in KXCaptureView(draft: $draft, mode: setting, existing: existing) }
        .confirmationDialog("Удалить текущий черновик?", isPresented: $confirmDiscard) {
            Button("Очистить", role: .destructive) { empty() }
        }
        .onChange(of: photos) { _, selected in
            if !selected.isEmpty { Task { await importPhotos(selected) } }
        }
        .onChange(of: file, initial: true) { _, value in load(value) }
        .onChange(of: draft) { _, _ in persist() }
        .onChange(of: scene) { _, state in if state != .active { persist() } }
        .onDisappear { persist() }
    }

    private var plan: some View {
        KXCard {
            VStack(alignment: .leading, spacing: 12) {
                Picker("Тип", selection: $draft.type) {
                    ForEach(RouteType.allCases) { type in Text(type.rawValue).tag(type) }
                }.pickerStyle(.segmented).disabled(target != nil)
                HStack {
                    Text("Склад").font(.headline)
                    Spacer()
                    Picker("Склад", selection: $draft.warehouse) {
                        ForEach(Warehouse.allCases) { place in Text(place.rawValue).tag(place) }
                    }.disabled(target != nil)
                }
                HStack {
                    KXInput(title: "Заказов", text: $draft.count, keyboard: .numberPad)
                    KXInput(title: "Км", text: $draft.distance, keyboard: .decimalPad)
                }
                KXSecondaryButton(title: "Заказы и километры", icon: "viewfinder") { mode = .counter }
            }
        }
    }

    private var importButtons: some View {
        VStack(spacing: 10) {
            if !simple {
                KXPrimaryButton(title: "Сканировать список", icon: "viewfinder") { mode = .orders }
                    .disabled(reading)
            }
            HStack {
                KXSecondaryButton(title: "История", icon: "clock.arrow.circlepath") { mode = .history }
                PhotosPicker(selection: $photos, maxSelectionCount: 24, selectionBehavior: .ordered, matching: .images) {
                    Label("Галерея", systemImage: "photo.on.rectangle")
                        .frame(maxWidth: .infinity).frame(height: 50)
                        .background(Color.kxSurface2, in: RoundedRectangle(cornerRadius: 15))
                }
            }.disabled(reading)
            if reading { ProgressView("Читаю снимки…") }
        }
    }

    private func needsReview(_ card: KXScanCard) -> Bool {
        card.name.isEmpty || card.bags == nil || card.tip == nil || card.conflicting
    }

    private var review: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("К проверке · \(draft.cards.count)").font(.headline)
                Spacer()
                Button { edit = KXScanCard(manual: true) } label: { Label("Вручную", systemImage: "plus") }
            }
            if !draft.cards.isEmpty {
                Text("Ташки \(draft.cards.compactMap(\.bags).reduce(0,+))  ·  Чаевые \(KXFormat.money(draft.cards.compactMap(\.tip).reduce(0,+)))")
                    .foregroundStyle(Color.kxGreen).font(.subheadline)
                Toggle("Только неполные", isOn: $unresolvedOnly).font(.subheadline)
                ForEach(Array(draft.cards.enumerated()), id: \.element.id) { index, card in
                    if !unresolvedOnly || needsReview(card) { row(index, card) }
                }
            }
        }
    }

    private func row(_ index: Int, _ card: KXScanCard) -> some View {
        let related = existing.filter { KXScanCard.canonical($0.address) == card.key }
        return KXCard {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text("\(index+1). \(card.name.isEmpty ? "Без имени" : card.name)").font(.headline)
                    Spacer()
                    Button { edit = card } label: { Image(systemName: "pencil").frame(width: 32, height: 32) }
                        .accessibilityLabel("Изменить заказ")
                }
                Text(card.address).font(.subheadline)
                Text(card.summary).font(.footnote).foregroundStyle(needsReview(card) ? Color.orange : Color.kxGreen)
                if let minute = card.completedMinute {
                    Text("Доставлено \(KXFormat.minutesToTime(minute))").font(.caption)
                }
                if card.conflicting { Text("Данные на кадрах отличаются. Проверьте вручную.").font(.caption).foregroundStyle(.orange) }
                if !related.isEmpty {
                    Picker("Совпадение", selection: Binding<UUID?>(get: { card.updateID }, set: { value in
                        if let i = draft.cards.firstIndex(where: { $0.id == card.id }) { draft.cards[i].updateID = value }
                    })) {
                        Text("Отдельный заказ").tag(nil as UUID?)
                        ForEach(related) { item in Text("Обновить №\(item.position) \(item.displayName)").tag(Optional(item.id)) }
                    }.pickerStyle(.menu)
                }
                HStack(spacing: 24) {
                    Button { move(card, by: -1) } label: { Image(systemName: "chevron.up") }
                        .disabled(index == 0).accessibilityLabel("Выше")
                    Button { move(card, by: 1) } label: { Image(systemName: "chevron.down") }
                        .disabled(index + 1 == draft.cards.count).accessibilityLabel("Ниже")
                    Spacer()
                    Button(role: .destructive) { draft.cards.removeAll { $0.id == card.id } }
                    label: { Image(systemName: "trash") }.accessibilityLabel("Удалить")
                }.frame(minHeight: 34)
            }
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
                        Button { let id = run.id; draft.runs.removeAll { $0.id == id } }
                        label: { Image(systemName: "minus.circle") }
                    }
                }
                Button("Добавить трассу") { draft.runs.append(KXDayRun()) }
            }
        }
    }

    private var submission: some View {
        VStack(alignment: .leading, spacing: 12) {
            if !message.isEmpty { Text(message).foregroundStyle(Color.orange).font(.subheadline) }
            if !draft.cards.isEmpty {
                KXPrimaryButton(title: simple ? "Сохранить историю" : (target == nil ? "Открыть маршрут" : "Сохранить изменения"),
                                icon: "checkmark.circle", disabled: reading || saving) { save() }
                KXSecondaryButton(title: "Очистить список", icon: "trash", destructive: true) { confirmDiscard = true }
            }
        }
    }

    private func move(_ card: KXScanCard, by delta: Int) {
        guard let i = draft.cards.firstIndex(where: { $0.id == card.id }), draft.cards.indices.contains(i+delta) else { return }
        draft.cards.swapAt(i, i + delta)
    }

    private func load(_ value: URL?) {
        guard value != loadedURL else { return }
        loadedURL = value
        if let value, let data = try? Data(contentsOf: value), let old = try? JSONDecoder().decode(KXScanDraft.self, from: data) {
            draft = old
        } else { empty() }
    }

    private func empty() {
        if let loadedURL { try? FileManager.default.removeItem(at: loadedURL) }
        var fresh = KXScanDraft()
        fresh.warehouse = target?.warehouse ?? shift?.warehouse ?? .liboc
        if let target {
            fresh.type = target.type
            fresh.count = String(target.factualOrders)
            fresh.distance = target.distanceKm.map { KXFormat.number($0) } ?? ""
        }
        draft = fresh
        message = ""
    }

    private func persist() {
        guard !saving, let loadedURL, loadedURL == file else { return }
        do {
            try JSONEncoder().encode(draft).write(to: loadedURL, options: [.atomic, .completeFileProtection])
        } catch { message = "Черновик пока не сохранён. \(error.localizedDescription)" }
    }

    @MainActor private func importPhotos(_ items: [PhotosPickerItem]) async {
        reading = true
        let key = file
        defer { reading = false; photos = [] }
        let count = draft.cards.count
        var failed = false
        for item in items {
            do {
                guard let data = try await item.loadTransferable(type: Data.self),
                      let image = UIImage(data: data) else { failed = true; continue }
                let document = try await OCRService.recognize(image)
                guard key == file else { return }
                let boxes = document.lines.map { KXBox(text: $0.text, rect: $0.rect, confidence: $0.confidence) }
                draft.receive(KXScanBatch(boxes: boxes), existing: existing, counters: !simple, orders: true)
            } catch { failed = true }
        }
        message = "Добавлено в список \(draft.cards.count - count)." + (failed ? " Часть снимков не прочитана." : "")
    }

    private func save() {
        guard !saving, !reading, !draft.cards.isEmpty,
              let shift, shift.deletedAt == nil, shift.status == .active,
              loadedURL == file, target?.deletedAt == nil else {
            message = "Смена или трасса изменилась. Откройте сканер заново."
            return
        }
        let wasSimple = simple
        let current = target
        let old = existing
        var editedIDs = Set<UUID>()
        var additions: [KXScanCard] = []
        var updates: [(KXScanCard,Customer)] = []
        for (i, card) in draft.cards.enumerated() {
            if card.conflicting || card.key.isEmpty {
                message = "Уточните данные заказа №\(i+1)."
                return
            }
            if draft.cards[..<i].contains(where: { $0.same(card) }) {
                message = "Заказ №\(i+1) повторяется. Совпадают адрес, ташки и чаевые."
                return
            }
            if old.contains(where: { card.same($0) && card.updateID != $0.id }) {
                message = "Заказ №\(i+1) уже есть в трассе."
                return
            }
            if let id = card.updateID {
                guard let item = old.first(where: { $0.id == id && KXScanCard.canonical($0.address) == card.key }),
                      editedIDs.insert(id).inserted else {
                    message = "Проверьте совпадение заказа №\(i+1)."
                    return
                }
                updates.append((card, item))
            } else {
                if wasSimple && card.tip == nil {
                    message = "Проверьте чаевые заказа №\(i+1). Если чаевых нет, укажите 0."
                    return
                }
                additions.append(card)
            }
        }
        var groups: [(RouteType, [KXScanCard])] = []
        if wasSimple && !additions.isEmpty {
            let sorted = additions.sorted { ($0.completedMinute ?? 1440) < ($1.completedMinute ?? 1440) }
            let runs = draft.runs.isEmpty ? [KXDayRun(type: .ot, count: String(sorted.count))] : draft.runs
            var start = 0
            for run in runs {
                guard let n = Int(run.count), (1...999).contains(n), start + n <= sorted.count else {
                    message = "Число заказов по трассам должно совпадать с числом новых заказов."
                    return
                }
                groups.append((run.type, Array(sorted[start..<(start+n)])))
                start += n
            }
            guard start == sorted.count else { message = "Распределите оставшиеся заказы по трассам."; return }
        }
        let distance = Double(draft.distance.replacingOccurrences(of: ",", with: "."))
        if !draft.distance.isEmpty && !(distance.map { (0...2000).contains($0) } ?? false) {
            message = "Проверьте километраж."
            return
        }
        let planned = draft.count.isEmpty ? old.count + additions.count : (Int(draft.count) ?? 0)
        if !wasSimple && !(1...999).contains(planned) { message = "Укажите от 1 до 999 заказов."; return }
        let number = (dayRoutes.map(\.sequence).max() ?? 0) + 1
        let source: DataSource = draft.cards.allSatisfy(\.manual) ? .manual : .ocr
        saving = true
        defer { saving = false }
        let oldURL = loadedURL
        var destination: Route?
        var finished: [Route] = []
        do {
            for (card, item) in updates {
                if let n = card.bags { item.bags = n }
                if let n = card.tip { item.tipsHellers = n }
                fill(item, with: card, date: shift.date)
            }
            if wasSimple {
                for (offset, run) in groups.enumerated() {
                    let trip = Route(shiftID: shift.id, date: shift.date, sequence: number + offset, type: run.0,
                                     warehouse: shift.warehouse, factualOrders: run.1.count, confirmed: true, source: source)
                    trip.finishedAt = .now
                    context.insert(trip)
                    append(run.1, to: trip, after: 0)
                    finished.append(trip)
                }
            } else {
                let trip = current ?? Route(shiftID: shift.id, date: shift.date, sequence: number, type: draft.type,
                                            warehouse: draft.warehouse, factualOrders: planned, confirmed: false, source: source)
                if current == nil { context.insert(trip) }
                let allRows = customers.filter { $0.routeID == trip.id && $0.deletedAt == nil }
                trip.distanceKm = distance
                trip.factualOrders = max(planned, allRows.count + additions.count)
                append(additions, to: trip, after: allRows.map(\.position).max() ?? 0)
                destination = trip
            }
            audit(context, action: "import", entityType: "orders",
                  entityID: destination?.id.uuidString ?? shift.id.uuidString,
                  details: "Добавлено \(additions.count), обновлено \(updates.count).")
            try context.save()
            for item in finished { KXReaction.closed(item, context: context) }
            if let oldURL { try? FileManager.default.removeItem(at: oldURL) }
            loadedURL = nil
            load(file)
            if let destination, route == nil {
                link = destination
                opened = true
            } else if route != nil {
                dismiss()
            } else { message = "История сохранена. Новых трасс \(finished.count)." }
        } catch {
            context.rollback()
            message = "Сохранить не удалось. \(error.localizedDescription)"
        }
    }

    private func append(_ items: [KXScanCard], to trip: Route, after last: Int) {
        for (index, card) in items.enumerated() {
            let customer = Customer(routeID: trip.id, date: trip.date, routeSequence: trip.sequence, routeType: trip.type,
                                    position: last + index + 1, photoOrder: last + index + 1,
                                    firstName: "", address: card.address,
                                    normalizedAddress: RuianAddressService.normalize(card.address), bags: card.bags ?? -1,
                                    tipsHellers: card.tip ?? 0, source: card.manual ? .manual : .ocr)
            customer.tipsHellers = card.tip
            fill(customer, with: card, date: trip.date)
            context.insert(customer)
        }
    }

    private func fill(_ customer: Customer, with card: KXScanCard, date: Date) {
        if !card.name.isEmpty && (customer.displayName.isEmpty || card.edited) {
            let parts = card.name.split(separator: " ", maxSplits: 1)
            customer.firstName = parts.first.map(String.init) ?? ""
            customer.lastName = parts.dropFirst().first.map(String.init) ?? ""
        }
        if !card.window.isEmpty { customer.deliveryWindow = card.window }
        if !card.floor.isEmpty { customer.deliveryFloor = card.floor }
        if !card.cargo.isEmpty { customer.cargo = card.cargo }
        if let m = card.completedMinute {
            customer.deliveredAt = Calendar.current.date(bySettingHour: m / 60, minute: m % 60, second: 0, of: date)
        }
    }
}
