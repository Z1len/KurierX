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
        HStack(alignment: .top) {
          KXHeader(title: "Календарь", subtitle: "План смен и колечек")
          Button("Сегодня") {
            visibleMonth =
              Calendar.current.dateInterval(of: .month, for: Date.now)?.start ?? Date.now
            selectedDate = Date.now.startOfDay
          }
          .foregroundStyle(Color.kxGreen)
          .fontWeight(.semibold)
        }
        .padding(.top, 10)
        NavigationLink { CapacityView() } label: {
          KXSectionRow(title: "Бронирование блоков", subtitle: "Пожелания на месяц и статус заявок", icon: "calendar.badge.plus")
        }.buttonStyle(.plain)
        NavigationLink { PortalImportView() } label: {
          Label("Импорт из Moje bloky", systemImage: "rectangle.stack.badge.plus")
        }

        Group {
          VStack(spacing: 14) {
            HStack {
              Button {
                visibleMonth =
                  Calendar.current.date(byAdding: .month, value: -1, to: visibleMonth)
                  ?? visibleMonth
              } label: {
                Image(systemName: "chevron.left.circle.fill")
                  .font(.system(size: 31))
              }
              Spacer()
              Text(KXFormat.monthTitle(visibleMonth))
                .font(.system(size: 25, weight: .bold, design: .rounded))
                .lineLimit(1)
                .minimumScaleFactor(0.75)
              Spacer()
              Button {
                visibleMonth =
                  Calendar.current.date(byAdding: .month, value: 1, to: visibleMonth)
                  ?? visibleMonth
              } label: {
                Image(systemName: "chevron.right.circle.fill")
                  .font(.system(size: 31))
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
                      selected: day.sameDay(as: selectedDate)
                    )
                  }
                  .buttonStyle(.plain)
                } else {
                  Color.clear.frame(height: 90)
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
          Button {
            showCamera = true
          } label: {
            Label("Камера", systemImage: "camera.fill")
              .frame(maxWidth: .infinity)
              .frame(height: 52)
          }
          .buttonStyle(.plain)
          .background(Color.kxSurface2, in: RoundedRectangle(cornerRadius: 16))
          .overlay {
            RoundedRectangle(cornerRadius: 16)
              .stroke(Color.white.opacity(0.14), lineWidth: 1)
          }

          PhotosPicker(selection: $photoItem, matching: .images) {
            Label("Импорт скриншота", systemImage: "photo.fill")
              .fontWeight(.semibold)
              .foregroundStyle(Color.kxBackground)
              .frame(maxWidth: .infinity)
              .frame(height: 52)
              .background(Color.kxGreen, in: RoundedRectangle(cornerRadius: 16))
          }
        }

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
      Text("\(Calendar.current.component(.day, from: day))")
        .font(.system(size: 18, weight: .bold))
        .foregroundStyle(.white)

      if let plan = firstPlan {
        Text(KXFormat.minutesToTime(plan.startMinutes))
          .font(.system(size: 12, weight: .medium, design: .rounded))
          .foregroundStyle(accent)
          .lineLimit(1)

          .minimumScaleFactor(0.72)
        Text("\(plans.reduce(0) { $0 + $1.plannedRings })K")
          .font(.system(size: 13, weight: .bold, design: .rounded))
          .foregroundStyle(.white)
          .lineLimit(1)
        if plans.count > 1 {
          Text("+\(plans.count - 1)")
            .font(.caption2.bold())
            .foregroundStyle(.secondary)
        }
      }
      Spacer(minLength: 0)
    }
    .padding(3)
    .frame(maxWidth: .infinity, minHeight: 76, alignment: .topLeading)
    .background(Color.kxSurface2, in: RoundedRectangle(cornerRadius: 12))
    .overlay {
      RoundedRectangle(cornerRadius: 12)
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
          Button(action: onAdd) {
            Image(systemName: "plus.circle.fill")
              .font(.title2)
              .foregroundStyle(Color.kxGreen)
          }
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
            Button {
              onEdit(plan)
            } label: {
              Image(systemName: "pencil")
            }
            Button(role: .destructive) {
              onDelete(plan)
            } label: {
              Image(systemName: "trash")
            }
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
            subtitle: "Время вводится одним полем — без отдельного пункта «Минуты»"
          )
          KXCard {
            VStack(spacing: 16) {
              DatePicker("День", selection: $selectedDate, displayedComponents: .date)
                .datePickerStyle(.compact)
              DatePicker("Время", selection: $time, displayedComponents: .hourAndMinute)
                .datePickerStyle(.compact)
              HStack {
                Text("Склад")
                Spacer()
                Picker("Склад", selection: $warehouse) {
                  ForEach(Warehouse.allCases) { item in
                    Text(item.rawValue).tag(item)
                  }
                }
              }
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
                Button("Показать распознанный текст") {
                  showRawText.toggle()
                }
                .foregroundStyle(Color.kxGreen)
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
          Button(role: .destructive, action: onDelete) {
            Image(systemName: "trash")
          }
        }
        DatePicker("Время", selection: timeBinding, displayedComponents: .hourAndMinute)
        HStack {
          Picker("Склад", selection: $draft.warehouse) {
            ForEach(Warehouse.allCases) { Text($0.rawValue).tag($0) }
          }
          Spacer()
          Stepper("\(draft.rings)K", value: $draft.rings, in: 1...20)
            .fixedSize()
        }
        ProgressView(value: draft.confidence)
          .tint(draft.confidence >= 0.65 ? Color.kxGreen : .orange)
      }
    }
  }
}
