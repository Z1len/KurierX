import Charts
import CryptoKit
import FirebaseCore
import LocalAuthentication
import PhotosUI
import Security
import SwiftData
import SwiftUI
import UIKit
import UniformTypeIdentifiers
import Vision

struct CalendarViewKX: View {
  @Environment(\.modelContext) private var context
  @Query(sort: \CalendarPlan.date) private var plans: [CalendarPlan]

  @State private var visibleMonth =
    Calendar.current.dateInterval(of: .month, for: Date.now)?.start ?? Date.now
  @State private var selectedDate = Date.now.startOfDay
  @State private var photoItem: PhotosPickerItem?
  @State private var showCamera = false
  @State private var importResult: CalendarParseResult?
  @State private var importBusy = false
  @State private var importError = ""
  @State private var showManualAdd = false
  @State private var editingPlan: CalendarPlan?

  private let columns = Array(repeating: GridItem(.flexible(), spacing: 5), count: 7)

  private var dayHeight: CGFloat { monthDays.count > 35 ? 62 : 70 }

  private var monthDays: [Date?] {
    let calendar = Calendar.current
    guard let interval = calendar.dateInterval(of: .month, for: visibleMonth) else { return [] }
    let first = interval.start
    let leading = (calendar.component(.weekday, from: first) + 5) % 7
    let count = calendar.range(of: .day, in: .month, for: first)?.count ?? 30
    return Array(repeating: nil, count: leading)
      + (0..<count).compactMap { calendar.date(byAdding: .day, value: $0, to: first) }
  }

  private var selectedPlans: [CalendarPlan] {
    plans
      .filter { $0.deletedAt == nil && $0.date.sameDay(as: selectedDate) }
      .sorted { $0.startMinutes < $1.startMinutes }
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 16) {
        NavigationLink { CapacityView() } label: {
          Label("Запросить блоки / изменить график", systemImage: "calendar.badge.plus")
        }
        .buttonStyle(KXActionButtonStyle(tone: .primary))

        HStack(alignment: .top) {
          KXHeader(title: "Календарь", subtitle: "План смен и колечек")
          Button("Сегодня") {
            visibleMonth =
              Calendar.current.dateInterval(of: .month, for: Date.now)?.start ?? Date.now
            selectedDate = Date.now.startOfDay
          }
          .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true, fullWidth: false))
        }
        .padding(.top, 10)

        KXCard {
          VStack(spacing: 14) {
            HStack {
              KXIconButton(title: "Предыдущий месяц", icon: "chevron.left") {
                visibleMonth =
                  Calendar.current.date(byAdding: .month, value: -1, to: visibleMonth)
                  ?? visibleMonth
              }
              Spacer()
              Text(KXFormat.monthTitle(visibleMonth))
                .font(.system(size: 21, weight: .bold))
                .lineLimit(1)
                .minimumScaleFactor(0.75)
              Spacer()
              KXIconButton(title: "Следующий месяц", icon: "chevron.right") {
                visibleMonth =
                  Calendar.current.date(byAdding: .month, value: 1, to: visibleMonth)
                  ?? visibleMonth
              }
            }

            LazyVGrid(columns: columns, spacing: 7) {
              ForEach(["ПН", "ВТ", "СР", "ЧТ", "ПТ", "СБ", "ВС"], id: \.self) { title in
                Text(title)
                  .font(.caption.bold())
                  .foregroundStyle(.secondary)
              }

              ForEach(Array(monthDays.enumerated()), id: \.offset) { _, day in
                if let day {
                  let dayPlans = plans.filter { $0.deletedAt == nil && $0.date.sameDay(as: day) }
                  Button {
                    selectedDate = day.startOfDay
                  } label: {
                    CalendarDayCell(
                      day: day,
                      plans: dayPlans,
                      selected: day.sameDay(as: selectedDate),
                      height: dayHeight
                    )
                  }
                  .buttonStyle(.plain)
                } else {
                  Color.clear.frame(height: dayHeight)
                }
              }
            }
          }
        }

        SelectedCalendarDayCard(
          date: selectedDate,
          plans: selectedPlans,
          onAdd: { showManualAdd = true },
          onEdit: { editingPlan = $0 },
          onDelete: { plan in
            plan.deletedAt = Date.now
            audit(
              context,
              action: "delete",
              entityType: "calendar",
              entityID: plan.id.uuidString,
              details: KXFormat.date(plan.date)
            )
            try? context.save()
          }
        )

        HStack(spacing: 12) {
          KXSecondaryButton(title: "Камера", icon: "camera.fill", disabled: importBusy) {
            showCamera = true
          }

          PhotosPicker(selection: $photoItem, matching: .images) {
            Label("Импорт скриншота", systemImage: "photo.fill")
          }
          .buttonStyle(KXActionButtonStyle(tone: .primary))
          .disabled(importBusy)
        }

        NavigationLink { PortalImportView() } label: {
          KXSectionRow(title: "Импорт из Moje bloky", subtitle: "Перенести график из портала", icon: "rectangle.stack.badge.plus")
        }
        .buttonStyle(.plain)

        if importBusy {
          KXCard {
            HStack {
              ProgressView()
              Text("Распознаю график…")
            }
          }
        }
        KXErrorText(text: importError)

        Text(
          "После OCR график всегда открывается на проверку. Каждый рабочий блок сохраняется на свою дату."
        )
        .font(.footnote)
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, alignment: .leading)

        KXCard {
          VStack(alignment: .leading, spacing: 7) {
            Text("Цвета плана").font(.headline)
            Text(
              "Liboc 06:00 — зелёный · 06:30 — красный · 07:30 — фиолетовый. Коды CH и HP обозначают другие склады."
            )
            .foregroundStyle(.secondary)
          }
        }
      }
      .padding(.horizontal, 18)
      .padding(.bottom, 24)
    }
    .kxPageBackground()
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton()
    .onChange(of: photoItem) { _, newItem in
      guard let newItem else { return }
      Task { await importPhotoItem(newItem) }
    }
    .sheet(isPresented: $showCamera) {
      CameraPicker { image in
        Task { await processCalendarImage(image) }
      }
    }
    .sheet(item: $importResult) { result in
      CalendarImportReviewSheet(result: result)
    }
    .sheet(isPresented: $showManualAdd) {
      CalendarPlanEditorSheet(date: selectedDate, plan: nil)
    }
    .sheet(item: $editingPlan) { plan in
      CalendarPlanEditorSheet(date: plan.date, plan: plan)
    }
  }

  private func importPhotoItem(_ item: PhotosPickerItem) async {
    importBusy = true
    importError = ""
    defer {
      importBusy = false
      photoItem = nil
    }
    do {
      guard let data = try await item.loadTransferable(type: Data.self),
        let image = UIImage(data: data)
      else { throw OCRError.invalidImage }
      await processCalendarImage(image)
    } catch {
      importError = error.localizedDescription
    }
  }

  private func processCalendarImage(_ image: UIImage) async {
    importBusy = true
    importError = ""
    defer { importBusy = false }
    do {
      let document = try await OCRService.recognize(image)
      guard !document.lines.isEmpty else { throw OCRError.noText }
      let result = CalendarOCRParser.parse(document, fallbackMonth: visibleMonth)
      importResult = result
    } catch {
      importError = error.localizedDescription
    }
  }
}

struct CalendarDayCell: View {
  let day: Date
  let plans: [CalendarPlan]
  let selected: Bool
  var height: CGFloat = 70

  private var firstPlan: CalendarPlan? {
    plans.sorted { $0.startMinutes < $1.startMinutes }.first
  }

  private var accent: Color {
    guard let plan = firstPlan else { return Color.white.opacity(0.12) }
    if plan.warehouse == .chrastany { return .orange }
    if plan.warehouse == .horniPocernice { return .cyan }
    switch plan.startMinutes {
    case 360: return .green
    case 390: return .red
    case 450: return .purple
    default: return .blue
    }
  }

  var body: some View {
    VStack(alignment: .leading, spacing: 3) {
      HStack(spacing: 0) {
        Text("\(Calendar.current.component(.day, from: day))")
          .font(.system(size: 15, weight: .bold))
          .foregroundStyle(.white)
        Spacer(minLength: 0)
        if plans.count > 1 {
          Text("+\(plans.count - 1)").font(.system(size: 9, weight: .semibold)).foregroundStyle(.secondary)
        }
      }

      if let plan = firstPlan {
        Text(KXFormat.minutesToTime(plan.startMinutes))
          .font(.system(size: 10, weight: .medium))
          .foregroundStyle(accent)
          .lineLimit(1)

          .minimumScaleFactor(0.72)
        Text("\(plans.reduce(0) { $0 + $1.plannedRings })K")
          .font(.system(size: 11, weight: .bold))
          .foregroundStyle(.white)
          .lineLimit(1)
      }
      Spacer(minLength: 0)
    }
    .padding(5)
    .frame(maxWidth: .infinity, minHeight: height, maxHeight: height, alignment: .topLeading)
    .background(firstPlan == nil ? Color.kxSurface2.opacity(0.65) : accent.opacity(0.18), in: RoundedRectangle(cornerRadius: 8))
    .overlay {
      RoundedRectangle(cornerRadius: 8)
        .stroke(
          selected
            ? Color.kxGreen : (firstPlan == nil ? Color.white.opacity(0.055) : accent.opacity(0.8)),
          lineWidth: selected ? 2.2 : 1)
    }
  }
}

struct SelectedCalendarDayCard: View {
  let date: Date
  let plans: [CalendarPlan]
  let onAdd: () -> Void
  let onEdit: (CalendarPlan) -> Void
  let onDelete: (CalendarPlan) -> Void

  var body: some View {
    KXCard {
      VStack(alignment: .leading, spacing: 12) {
        HStack {
          VStack(alignment: .leading, spacing: 3) {
            Text(KXFormat.date(date)).font(.title3.bold())
            Text(plans.isEmpty ? "На этот день план не добавлен" : "Рабочих блоков: \(plans.count)")
              .font(.caption)
              .foregroundStyle(.secondary)
          }
          Spacer()
          KXIconButton(title: "Добавить блок", icon: "plus", action: onAdd)
        }

        ForEach(plans) { plan in
          HStack(spacing: 10) {
            VStack(alignment: .leading, spacing: 3) {
              Text("\(KXFormat.minutesToTime(plan.startMinutes)) · \(plan.plannedRings)K")
                .font(.headline)
      
              Text(plan.warehouse.rawValue)
                .font(.caption)
                .foregroundStyle(.secondary)
            }
            Spacer()
            KXIconButton(title: "Изменить блок", icon: "pencil") { onEdit(plan) }
            KXIconButton(title: "Удалить блок", icon: "trash", destructive: true) { onDelete(plan) }
          }
          .padding(12)
          .background(Color.kxSurface2, in: RoundedRectangle(cornerRadius: 13))
        }
      }
    }
  }
}

struct CalendarPlanEditorSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context

  let date: Date
  let plan: CalendarPlan?

  @State private var selectedDate = Date.now
  @State private var time = Date.now
  @State private var warehouse: Warehouse = .liboc
  @State private var rings = 4
  @State private var errorMessage = ""

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 18) {
          KXHeader(
            title: plan == nil ? "Добавить план" : "Изменить план",
            subtitle: "Склад, начало и число колечек"
          )
          KXCard {
            VStack(spacing: 16) {
              DatePicker("День", selection: $selectedDate, displayedComponents: .date)
                .datePickerStyle(.graphical)
                .tint(Color.kxGreen)
                .environment(\.locale, Locale(identifier: "ru_RU"))
              DatePicker("Время", selection: $time, displayedComponents: .hourAndMinute)
                .datePickerStyle(.compact)
              KXWarehouseChoices(selection: $warehouse)
              HStack {
                Text("Колечек: \(rings)")
                Spacer()
                Stepper("", value: $rings, in: 1...20).labelsHidden()
              }
            }
          }
          KXErrorText(text: errorMessage)
          KXPrimaryButton(title: "Сохранить", icon: "checkmark") { save() }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .kxPageBackground()
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .onAppear {
        selectedDate = plan?.date ?? date
        warehouse = plan?.warehouse ?? .liboc
        rings = plan?.plannedRings ?? 4
        let minutes = plan?.startMinutes ?? 360
        time =
          Calendar.current.date(
            bySettingHour: minutes / 60,
            minute: minutes % 60,
            second: 0,
            of: selectedDate
          ) ?? selectedDate
      }
    }
  }

  private func save() {
    let components = Calendar.current.dateComponents([.hour, .minute], from: time)
    let minutes = (components.hour ?? 0) * 60 + (components.minute ?? 0)
    guard (0..<1440).contains(minutes) else {
      errorMessage = "Выберите корректное время."
      return
    }
    if let plan {
      plan.date = selectedDate.startOfDay
      plan.startMinutes = minutes
      plan.plannedRings = rings
      plan.warehouse = warehouse
      plan.sourceRaw = DataSource.correction.rawValue
      audit(
        context, action: "edit", entityType: "calendar", entityID: plan.id.uuidString,
        details: KXFormat.date(selectedDate))
    } else {
      let newPlan = CalendarPlan(
        date: selectedDate.startOfDay,
        warehouse: warehouse,
        startMinutes: minutes,
        plannedRings: rings,
        source: .manual
      )
      context.insert(newPlan)
      audit(
        context, action: "create", entityType: "calendar", entityID: newPlan.id.uuidString,
        details: KXFormat.date(selectedDate))
    }
    do {
      try context.save()
      dismiss()
    } catch {
      errorMessage = "Не удалось сохранить план: \(error.localizedDescription)"
    }
  }
}

extension CalendarParseResult: Identifiable {
  var id: String { "\(month.timeIntervalSince1970)-\(rawText.hashValue)" }
}

struct CalendarImportReviewSheet: View {
  @EnvironmentObject private var session: SessionStore
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context

  let result: CalendarParseResult
  @State private var drafts: [CalendarImportDraft] = []
  @State private var errorMessage = ""
  @State private var showRawText = false

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 16) {
          KXHeader(
            title: "Проверка импорта",
            subtitle: "\(KXFormat.monthTitle(result.month)) · найдено \(drafts.count) блоков"
          )

          ForEach(result.warnings, id: \.self) { warning in
            Label(warning, systemImage: "exclamationmark.triangle.fill")
              .font(.footnote)
              .foregroundStyle(.orange)
              .frame(maxWidth: .infinity, alignment: .leading)
          }

          if drafts.isEmpty {
            KXCard {
              VStack(alignment: .leading, spacing: 10) {
                Text("Ничего не распознано")
                  .font(.title3.bold())
                Text(
                  "Проверьте, что скриншот содержит название месяца, номера дней и блоки времени с количеством колечек."
                )
                .foregroundStyle(.secondary)
                KXSecondaryButton(title: showRawText ? "Скрыть распознанный текст" : "Показать распознанный текст", icon: "text.viewfinder") {
                  showRawText.toggle()
                }
              }
            }
          } else {
            ForEach($drafts) { $draft in
              CalendarDraftCard(draft: $draft) {
                drafts.removeAll { $0.id == draft.id }
              }
            }
          }

          if showRawText {
            KXCard {
              Text(result.rawText.isEmpty ? "OCR не вернул текст." : result.rawText)
                .font(.system(.caption, design: .monospaced))
                .textSelection(.enabled)
            }
          }

          KXErrorText(text: errorMessage)
          KXPrimaryButton(
            title: "Сохранить \(drafts.count) блоков",
            icon: "checkmark.circle.fill",
            disabled: drafts.isEmpty
          ) {
            save()
          }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxPageBackground()
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .onAppear { drafts = result.entries }
    }
  }

  private func save() {
    errorMessage = ""
    for draft in drafts {
      let existingDescriptor = FetchDescriptor<CalendarPlan>()
      let existing = (try? context.fetch(existingDescriptor))?.first {
        $0.deletedAt == nil
          && $0.date.sameDay(as: draft.date)
          && $0.startMinutes == draft.startMinutes
          && $0.warehouse == draft.warehouse
      }
      if let existing {
        existing.plannedRings = draft.rings
        existing.confidence = draft.confidence
        existing.sourceRaw = DataSource.ocr.rawValue
      } else {
        context.insert(
          CalendarPlan(
            date: draft.date.startOfDay,
            warehouse: draft.warehouse,
            startMinutes: draft.startMinutes,
            plannedRings: draft.rings,
            source: .ocr,
            confidence: draft.confidence
          )
        )
      }
    }
    audit(
      context,
      action: "import",
      entityType: "calendar",
      entityID: UUID().uuidString,
      details: "Импортировано \(drafts.count) рабочих блоков"
    )
    do {
      try context.save()
      session.didImportSchedule(drafts.map { $0.date })
      dismiss()
    } catch {
      errorMessage = "Не удалось сохранить импорт: \(error.localizedDescription)"
    }
  }
}

struct CalendarDraftCard: View {
  @Binding var draft: CalendarImportDraft
  let onDelete: () -> Void

  private var timeBinding: Binding<Date> {
    Binding {
      Calendar.current.date(
        bySettingHour: draft.startMinutes / 60,
        minute: draft.startMinutes % 60,
        second: 0,
        of: draft.date
      ) ?? draft.date
    } set: { newValue in
      let components = Calendar.current.dateComponents([.hour, .minute], from: newValue)
      draft.startMinutes = (components.hour ?? 0) * 60 + (components.minute ?? 0)
    }
  }

  var body: some View {
    KXCard {
      VStack(spacing: 12) {
        HStack {
          DatePicker("День", selection: $draft.date, displayedComponents: .date)
          KXIconButton(title: "Удалить блок", icon: "trash", destructive: true, action: onDelete)
        }
        DatePicker("Время", selection: timeBinding, displayedComponents: .hourAndMinute)
        HStack {
          Stepper("\(draft.rings)K", value: $draft.rings, in: 1...20)
        }
        KXWarehouseChoices(selection: $draft.warehouse)
        ProgressView(value: draft.confidence)
          .tint(draft.confidence >= 0.65 ? Color.kxGreen : .orange)
      }
    }
  }
}
