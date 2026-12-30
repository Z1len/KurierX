import SwiftUI
import SwiftData
import PhotosUI
#if KX_BROADCAST
import ReplayKit
#endif

@Model
final class PortalReading {
    @Attribute(.unique) var id: UUID
    var through: Date
    var capturedAt: Date
    private var payload: Data
    var moneyConfirmed: Bool

    var values: [String: String] {
        (try? JSONDecoder().decode([String: String].self, from: payload)) ?? [:]
    }

    init(id: UUID = UUID(), through: Date, capturedAt: Date = .now,
         values: [String: String], moneyConfirmed: Bool = false) {
        self.id = id
        self.through = through.startOfDay
        self.capturedAt = capturedAt
        self.payload = (try? JSONEncoder().encode(values)) ?? Data()
        self.moneyConfirmed = moneyConfirmed
    }
}

#if KX_BROADCAST
private struct PortalBroadcastButton: UIViewRepresentable {
    func makeUIView(context: Context) -> RPSystemBroadcastPickerView {
        let picker = RPSystemBroadcastPickerView(frame: CGRect(x: 0, y: 0, width: 52, height: 52))
        if let app = Bundle.main.bundleIdentifier {
            picker.preferredExtension = app + ".Broadcast"
        }
        picker.showsMicrophoneButton = false
        return picker
    }
    func updateUIView(_ uiView: RPSystemBroadcastPickerView, context: Context) {}
}
#endif

struct PortalImportView: View {
    @Environment(\.modelContext) private var context
    @Environment(\.scenePhase) private var scene
    @Query(sort: \PortalReading.capturedAt, order: .reverse) private var history: [PortalReading]
    @State private var date = Date()
    @State private var fields: [String: String] = [:]
    @State private var confirmed = false
    @State private var photos: [PhotosPickerItem] = []
    @State private var calendars: [CalendarParseResult] = []
    @State private var calendar: CalendarParseResult?
    @State private var message = ""
    @State private var issues: Set<String> = []
    @State private var manual = false
    @State private var processing = false
    @State private var recording = false
    @State private var packetID: UUID?
    @State private var captured: Date?
    @State private var expanded = false

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                KXHeader(title: "Kurýrní portál", subtitle: "Сводка и календарь «Moje bloky»")
                capture
                if processing { ProgressView("Читаю снимки…") }
                if !message.isEmpty {
                    Text(message).font(.subheadline).foregroundStyle(Color.kxGreen)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                ForEach(calendars) { result in
                    KXSecondaryButton(title: "\(KXFormat.monthTitle(result.month)) · блоков \(result.entries.count)",
                                      icon: "calendar.badge.plus") { calendar = result }
                }
                if manual || !fields.isEmpty {
                    review
                } else {
                    KXSecondaryButton(title: "Ввести показания вручную", icon: "pencil") { manual = true }
                }
                PortalComparisonCard()
                if !history.isEmpty { archive }
            }.padding(16)
        }
        .navigationTitle("Сверка с порталом")
        .navigationBarTitleDisplayMode(.inline)
        .scrollDismissesKeyboard(.interactively)
        .kxPageBackground()
        .sheet(item: $calendar) { result in CalendarImportReviewSheet(result: result) }
        .onChange(of: photos) { _, selected in
            guard !selected.isEmpty else { return }
            Task { await read(selected) }
        }
        .task(id: scene) {
            #if KX_BROADCAST
            guard scene == .active else { return }
            repeat {
                checkBroadcast()
                if !recording { return }
                try? await Task.sleep(for: .seconds(1))
            } while !Task.isCancelled
            #endif
        }
    }

    private var capture: some View {
        KXCard {
            VStack(alignment: .leading, spacing: 12) {
                #if KX_BROADCAST
                HStack(spacing: 14) {
                    PortalBroadcastButton().frame(width: 52, height: 52).background(Color.kxGreen, in: Circle())
                        .accessibilityLabel("Трансляция экрана KurierX")
                    Text(recording ? "Остановите трансляцию" : "Захват экрана").font(.headline)
                }
                Text("Нажмите на значок, подтвердите трансляцию и откройте портал. Покажите сводку и «Moje bloky». Вернитесь и остановите трансляцию. До остановки iOS передаёт всё изображение экрана. Лимит сеанса 3 минуты.")
                    .font(.footnote).foregroundStyle(.secondary)
                Button("Проверить захват") { checkBroadcast(force: true) }
                    .foregroundStyle(Color.kxGreen)
                #endif
                Text("Выберите снимки сводки или календаря. Распознавание выполняется на iPhone. Сверьте значения перед сохранением.")
                    .font(.subheadline).foregroundStyle(.secondary)
                PhotosPicker(selection: $photos, maxSelectionCount: 12, selectionBehavior: .ordered, matching: .images) {
                    Label("Выбрать снимки", systemImage: "photo.on.rectangle")
                        .frame(maxWidth: .infinity).frame(height: 52)
                        .foregroundStyle(Color.kxBackground).fontWeight(.semibold)
                        .background(Color.kxGreen, in: RoundedRectangle(cornerRadius: 16))
                }.disabled(processing || recording)
            }
        }
    }

    private var review: some View {
        KXCard {
            VStack(alignment: .leading, spacing: 12) {
                DatePicker("Данные по", selection: $date, in: ...Date.now, displayedComponents: .date)
                Text("Первое значение задаёт начало сверки. Оставьте поле пустым, чтобы пропустить показатель.")
                    .font(.footnote).foregroundStyle(.secondary)
                if !issues.isEmpty {
                    Label("Нашлись разные значения. Уточните выделенные поля.", systemImage: "exclamationmark.triangle.fill")
                        .font(.footnote).foregroundStyle(.orange)
                }
                ForEach(KXPortalField.all) { field in
                    if manual || fields[field.id] != nil {
                        fieldRow(field)
                    }
                }
                if !manual { Button("Все показатели") { manual = true }.foregroundStyle(Color.kxGreen) }
                if KXPortalField.all.contains(where: { $0.money && !(fields[$0.id] ?? "").isEmpty }) {
                    Toggle("Суммы указаны с начала месяца", isOn: $confirmed)
                    Text("Только подтверждённые суммы участвуют в сверке. Начисления и штрафы автоматически не добавляются.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                KXPrimaryButton(title: "Сохранить показания", icon: "checkmark", disabled: processing || !issues.isEmpty || recording) { save() }
                KXSecondaryButton(title: "Очистить", icon: "trash", destructive: true) { reset() }
            }
        }
    }

    private func fieldRow(_ field: KXPortalField) -> some View {
        HStack {
            Text(field.title + (field.money ? ", Kč" : field.id == "delay" ? ", %" : ""))
                .font(.subheadline)
                .foregroundStyle(issues.contains(field.id) ? Color.orange : Color.primary)
            Spacer()
            TextField("—", text: Binding(get: { fields[field.id] ?? "" }, set: {
                fields[field.id] = $0
                issues.remove(field.id)
            })).multilineTextAlignment(.trailing).textFieldStyle(.roundedBorder)
                .frame(maxWidth: 140).autocorrectionDisabled()
            if issues.contains(field.id) {
                Button { issues.remove(field.id) } label: { Image(systemName: "checkmark.circle").foregroundStyle(.orange) }
                    .accessibilityLabel("Оставить это значение")
            }
        }
    }

    private var archive: some View {
        KXCard {
            DisclosureGroup("История · \(history.count)", isExpanded: $expanded) {
                LazyVStack(alignment: .leading, spacing: 12) {
                    ForEach(history) { reading in
                        Divider()
                        Text(KXFormat.date(reading.through)).font(.headline)
                        Text("Сохранено \(KXFormat.shortDate(reading.capturedAt)) · \(KXFormat.time(reading.capturedAt))")
                            .font(.caption).foregroundStyle(.secondary)
                        ForEach(KXPortalField.all) { field in
                            if let value = reading.values[field.id] {
                                LabeledContent(field.title, value: value + (field.money ? " Kč" : field.id == "delay" ? " %" : ""))
                                    .font(.subheadline)
                            }
                        }
                    }
                }
            }
        }
    }

    @MainActor private func read(_ items: [PhotosPickerItem]) async {
        processing = true
        defer { photos = []; processing = false }
        var packet = KXPortalPacket()
        var parsed: [CalendarParseResult] = []
        for item in items {
            do {
                guard let data = try await item.loadTransferable(type: Data.self),
                      let image = UIImage(data: data) else { packet.failed = true; continue }
                let doc = try await OCRService.recognize(image)
                packet.add(doc.lines.map { KXBox(text: $0.text, rect: $0.rect, confidence: $0.confidence) })
                if doc.text.range(of: #"(?i)(?:CH|HP|L|OP)\s*\d{1,2}[:.]\d\d"#, options: .regularExpression) != nil {
                    let result = CalendarOCRParser.parse(doc, fallbackMonth: date)
                    if !result.entries.isEmpty { parsed.append(result) }
                }
            } catch { packet.failed = true }
        }
        if !parsed.isEmpty { packet.calendars.removeAll() }
        apply(packet, extra: parsed)
    }

    #if KX_BROADCAST
    private func checkBroadcast(force: Bool = false) {
        guard let url = KXPortalPacket.file, let data = try? Data(contentsOf: url),
              let packet = try? JSONDecoder().decode(KXPortalPacket.self, from: data) else {
            if force { message = "Нет результатов. Проверьте App Groups или выберите снимки." }
            recording = false
            return
        }
        let age = Date().timeIntervalSince(packet.started)
        if age > 3600 { try? FileManager.default.removeItem(at: url); recording = false; return }
        recording = !packet.finished && age < 185
        if recording {
            message = "Трансляция активна. Полей \(packet.values.count), сеток календаря \(packet.calendars.count)."
            return
        }
        guard packetID != packet.id else { return }
        packetID = packet.id
        apply(packet)
        if let latest = try? Data(contentsOf: url), latest == data { try? FileManager.default.removeItem(at: url) }
    }
    #endif

    private func apply(_ packet: KXPortalPacket, extra: [CalendarParseResult] = []) {
        captured = packet.started
        confirmed = false
        issues.formUnion(packet.conflicts)
        for (key, value) in packet.values {
            if let previous = fields[key], previous != value { issues.insert(key) }
            fields[key] = value
        }
        var parsed = extra
        for grid in packet.calendars {
            let lines = grid.map { OCRLine(text: $0.text, confidence: $0.confidence, rect: $0.rect) }
            let doc = OCRDocument(lines: lines, text: lines.map(\.text).joined(separator: "\n"), confidence: 1)
            let result = CalendarOCRParser.parse(doc, fallbackMonth: date)
            if !result.entries.isEmpty { parsed.append(result) }
        }
        for result in parsed {
            if let i = calendars.firstIndex(where: { $0.month.monthKey == result.month.monthKey }) {
                for draft in result.entries {
                    if !calendars[i].entries.contains(where: { $0.date.sameDay(as: draft.date) && $0.startMinutes == draft.startMinutes && $0.warehouse == draft.warehouse }) {
                        calendars[i].entries.append(draft)
                    }
                }
            } else { calendars.append(result) }
        }
        let status = "Найдено показателей \(packet.values.count), календарей \(calendars.count)."
        message = packet.failed ? status + " Часть изображений прочитать не удалось." : status
    }

    private func reset() {
        fields.removeAll()
        confirmed = false
        manual = false
        issues.removeAll()
        captured = nil
        message = ""
    }

    private func save() {
        var normalized: [String: String] = [:]
        for field in KXPortalField.all {
            guard let raw = fields[field.id], !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
            guard let value = field.parse(raw, explicit: true) else {
                message = "Проверьте поле «\(field.title)»."
                return
            }
            normalized[field.id] = value
        }
        guard !normalized.isEmpty else { message = "Заполните хотя бы одно поле."; return }
        let relevant = history.first { prior in
            prior.through.sameDay(as: date) && !Set(prior.values.keys).isDisjoint(with: normalized.keys)
        }
        let at = captured ?? Date()
        if let prior = relevant, prior.moneyConfirmed == confirmed,
           normalized.allSatisfy({ prior.values[$0.key] == $0.value }),
           (prior.capturedAt.startOfDay > prior.through) == (at.startOfDay > date.startOfDay) {
            message = "Эти показания за выбранную дату уже сохранены."
            return
        }
        let reading = PortalReading(through: date, capturedAt: at, values: normalized, moneyConfirmed: confirmed)
        context.insert(reading)
        audit(context, action: "import", entityType: "portal", entityID: reading.id.uuidString,
              details: "Принято показателей \(normalized.count) по \(KXFormat.shortDate(date))")
        do {
            try context.save()
            reset()
            message = "Показания сохранены."
        } catch { context.rollback(); message = error.localizedDescription }
    }
}
