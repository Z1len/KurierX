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

enum FinanceFilter: Equatable {
  case positive
  case penalty
}

struct FinanceListView: View {
  @Environment(\.modelContext) private var context
  @Query(sort: \FinancialEntry.date, order: .reverse) private var entries: [FinancialEntry]

  let filter: FinanceFilter

  @State private var showManual = false
  @State private var showOCR = false
  @State private var selectedEntry: FinancialEntry?

  private var visibleEntries: [FinancialEntry] {
    entries.filter {
      $0.deletedAt == nil
        && (filter == .positive ? $0.kind.positive : $0.kind == .penalty)
    }
  }

  private var title: String {
    filter == .positive ? "Бонусы и компенсации" : "Штрафы"
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 12) {
        KXHeader(title: title)

        KXCard {
          VStack(alignment: .leading, spacing: 12) {
            Text(filter == .penalty ? "Всего удержаний" : "Всего").foregroundStyle(.secondary)
            Text((filter == .penalty ? "− " : "") + KXFormat.money(visibleEntries.reduce(Int64(0)) { $0 + $1.amountHellers }))
              .font(.system(size: 32, weight: .bold))
              .foregroundStyle(filter == .penalty ? Color.kxDanger : Color.kxGreen)
            KXPrimaryButton(title: "Добавить вручную", icon: "plus") { showManual = true }
            KXSecondaryButton(title: "Импортировать фото", icon: "photo.on.rectangle") { showOCR = true }
            if filter == .positive {
              Text("Компенсации хранятся здесь вместе с бонусами. Напоминание о компенсации само по себе не начисляет деньги.")
                .font(.caption).foregroundStyle(.secondary)
            }
          }
        }

        if visibleEntries.isEmpty {
          KXCard { Text("Операций пока нет.").foregroundStyle(.secondary) }
        }

        ForEach(visibleEntries) { entry in
          Button {
            selectedEntry = entry
          } label: {
            KXCard {
              HStack {
                VStack(alignment: .leading, spacing: 4) {
                  Text(entry.kind.rawValue).font(.headline)
                  Text("\(KXFormat.date(entry.date)) · \(entry.source)")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                  if !entry.note.isEmpty {
                    Text(entry.note).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                  }
                }
                Spacer()
                Text((entry.kind.positive ? "+ " : "− ") + KXFormat.money(entry.amountHellers))
                  .font(.headline)
                  .foregroundStyle(entry.kind.positive ? Color.kxGreen : .red)
                Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(.secondary)
              }
            }
          }
          .buttonStyle(.plain)
        }
      }
      .padding(18)
    }
    .navigationTitle(title)
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton()
    .kxPageBackground()
    .sheet(isPresented: $showManual) {
      FinancialEditorSheet(entry: nil, defaultKind: filter == .positive ? .bonus : .penalty)
    }
    .sheet(isPresented: $showOCR) {
      FinanceOCRImportSheet(defaultKind: filter == .positive ? .bonus : .penalty)
    }
    .sheet(item: $selectedEntry) { entry in
      FinancialEditorSheet(entry: entry, defaultKind: entry.kind)
    }
  }
}

struct FinancialEditorSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context

  let entry: FinancialEntry?
  let defaultKind: FinancialKind

  @State private var kind: FinancialKind = .bonus
  @State private var date = Date.now
  @State private var amount = ""
  @State private var note = ""
  @State private var errorMessage = ""
  @State private var confirmDelete = false

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 15) {
          KXHeader(title: entry == nil ? "Новая операция" : "Изменить операцию")
          KXCard {
            VStack(spacing: 14) {
              Picker("Тип", selection: $kind) {
                ForEach(FinancialKind.allCases) { Text($0.rawValue).tag($0) }
              }
              .pickerStyle(.segmented)
              DatePicker("Дата", selection: $date, displayedComponents: .date)
              KXInput(title: "Сумма Kč", text: $amount, keyboard: .decimalPad)
              KXInput(title: "Комментарий", text: $note)
            }
          }
          KXErrorText(text: errorMessage)
          KXPrimaryButton(title: "Сохранить", icon: "checkmark") { save() }
          if entry != nil {
            KXSecondaryButton(title: "Удалить", icon: "trash", destructive: true) {
              confirmDelete = true
            }
          }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .toolbar { KeyboardDoneToolbar() }
      .onAppear {
        kind = entry?.kind ?? defaultKind
        date = entry?.date ?? Date.now
        amount = entry.map { String(Double($0.amountHellers) / 100) } ?? ""
        note = entry?.note ?? ""
      }
      .alert("Удалить операцию?", isPresented: $confirmDelete) {
        Button("Удалить", role: .destructive) {
          guard let entry else { return }
          entry.deletedAt = Date.now
          audit(
            context, action: "delete", entityType: "finance", entityID: entry.id.uuidString,
            details: entry.kind.rawValue)
          try? context.save()
          dismiss()
        }
        Button("Отмена", role: .cancel) {}
      }
    }
  }

  private func save() {
    guard let value = Double(amount.replacingOccurrences(of: ",", with: ".")), value > 0, value < 100_000_000 else {
      errorMessage = "Введите корректную сумму."
      return
    }
    if let entry {
      entry.kind = kind
      entry.date = date.startOfDay
      entry.amountHellers = Int64((value * 100).rounded())
      entry.note = note
      entry.source = DataSource.correction.rawValue
      audit(
        context, action: "edit", entityType: "finance", entityID: entry.id.uuidString,
        details: "\(kind.rawValue) \(value) Kč")
    } else {
      let newEntry = FinancialEntry(
        date: date.startOfDay,
        kind: kind,
        amountHellers: Int64((value * 100).rounded()),
        note: note,
        source: DataSource.manual.rawValue
      )
      context.insert(newEntry)
      audit(
        context, action: "create", entityType: "finance", entityID: newEntry.id.uuidString,
        details: "\(kind.rawValue) \(value) Kč")
    }
    do {
      try context.save()
      dismiss()
    } catch {
      errorMessage = "Не удалось сохранить операцию: \(error.localizedDescription)"
    }
  }
}

struct FinanceOCRImportSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context

  let defaultKind: FinancialKind

  @State private var kind: FinancialKind = .bonus
  @State private var date = Date.now
  @State private var amount = ""
  @State private var note = ""
  @State private var photoItem: PhotosPickerItem?
  @State private var showCamera = false
  @State private var rawText = ""
  @State private var busy = false
  @State private var errorMessage = ""

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 15) {
          KXHeader(
            title: "Добавить по фото / OCR", subtitle: "Распознанные данные сначала проверяются")
          HStack(spacing: 12) {
            KXSecondaryButton(title: "Камера", icon: "camera.fill", disabled: busy) { showCamera = true }
            PhotosPicker(selection: $photoItem, matching: .images) {
              Label("Галерея", systemImage: "photo.fill")
            }
            .buttonStyle(KXActionButtonStyle(tone: .primary))
            .disabled(busy)
          }
          if busy { ProgressView("Распознаю…") }
          KXCard {
            VStack(spacing: 14) {
              Picker("Тип", selection: $kind) {
                ForEach(FinancialKind.allCases) { Text($0.rawValue).tag($0) }
              }
              .pickerStyle(.segmented)
              DatePicker("Дата", selection: $date, displayedComponents: .date)
              KXInput(title: "Сумма Kč", text: $amount, keyboard: .decimalPad)
              KXInput(title: "Комментарий", text: $note)
            }
          }
          if !rawText.isEmpty {
            KXCard {
              Text(rawText).font(.caption).textSelection(.enabled)
            }
          }
          KXErrorText(text: errorMessage)
          KXPrimaryButton(
            title: "Сохранить", icon: "checkmark",
            disabled: (Double(amount.replacingOccurrences(of: ",", with: ".")) ?? 0) <= 0
          ) {
            save()
          }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .toolbar { KeyboardDoneToolbar() }
      .onAppear { kind = defaultKind }
      .onChange(of: photoItem) { _, item in
        guard let item else { return }
        Task {
          if let data = try? await item.loadTransferable(type: Data.self),
            let image = UIImage(data: data)
          {
            await process(image)
          }
          photoItem = nil
        }
      }
      .sheet(isPresented: $showCamera) {
        CameraPicker { image in Task { await process(image) } }
      }
    }
  }

  private func process(_ image: UIImage) async {
    busy = true
    errorMessage = ""
    defer { busy = false }
    do {
      let document = try await OCRService.recognize(image)
      rawText = document.text
      let parsed = FinanceOCRParser.parse(document.text)
      if let value = parsed.amountHellers { amount = String(Double(value) / 100) }
      if let parsedDate = parsed.date { date = parsedDate }
      note = parsed.description
    } catch {
      errorMessage = error.localizedDescription
    }
  }

  private func save() {
    guard let value = Double(amount.replacingOccurrences(of: ",", with: ".")), value > 0, value < 100_000_000 else {
      errorMessage = "Введите корректную сумму."
      return
    }
    let entry = FinancialEntry(
      date: date.startOfDay,
      kind: kind,
      amountHellers: Int64((value * 100).rounded()),
      note: note,
      source: DataSource.ocr.rawValue
    )
    context.insert(entry)
    audit(
      context, action: "import", entityType: "finance", entityID: entry.id.uuidString,
      details: "\(kind.rawValue) \(value) Kč")
    do {
      try context.save()
      dismiss()
    } catch {
      errorMessage = "Не удалось сохранить: \(error.localizedDescription)"
    }
  }
}

// MARK: Auto expenses

struct AutoExpensesView: View {
  @Query(sort: \FuelEntry.date, order: .reverse) private var entries: [FuelEntry]

  @State private var showAdd = false
  @State private var selectedEntry: FuelEntry?

  private var visible: [FuelEntry] { entries.filter { $0.deletedAt == nil } }
  private var total: Int64 { visible.reduce(Int64(0)) { $0 + $1.amountHellers } }

  var body: some View {
    ScrollView {
      VStack(spacing: 12) {
        KXHeader(
          title: "Дизель и авторасходы",
          subtitle: "Топливо и другие расходы автомобиля"
        )
        KXCard {
          VStack(alignment: .leading, spacing: 7) {
            Text("Всего расходов").foregroundStyle(.secondary)
            Text(KXFormat.money(total)).font(.system(size: 34, weight: .bold, design: .rounded))
            let liters = visible.filter { $0.kind == .fuel }.reduce(0.0) { $0 + $1.liters }
            let km = visible.reduce(0.0) { $0 + $1.distanceKm }
            Text("Топливо: \(KXFormat.number(liters)) л · учтено \(KXFormat.number(km)) км")
              .font(.caption)
              .foregroundStyle(.secondary)
          }
        }
        KXPrimaryButton(title: "Добавить расход", icon: "plus.circle.fill") {
          showAdd = true
        }

        if visible.isEmpty {
          KXCard { Text("Расходов пока нет.").foregroundStyle(.secondary) }
        }

        ForEach(visible) { entry in
          Button {
            selectedEntry = entry
          } label: {
            KXCard {
              HStack {
                VStack(alignment: .leading, spacing: 4) {
                  Text(entry.kind.rawValue).font(.headline)
                  Text(KXFormat.date(entry.date))
                    .font(.caption)
                    .foregroundStyle(.secondary)
                  if entry.kind == .fuel {
                    Text(
                      "\(KXFormat.number(entry.liters)) л · \(KXFormat.number(entry.distanceKm)) км"
                    )
                    .font(.caption)
                    .foregroundStyle(.secondary)
                  }
                  if !entry.note.isEmpty {
                    Text(entry.note).font(.caption).foregroundStyle(.secondary)
                  }
                }
                Spacer()
                Text(KXFormat.money(entry.amountHellers)).font(.headline)
                Image(systemName: "chevron.right").foregroundStyle(.secondary)
              }
            }
          }
          .buttonStyle(.plain)
        }
      }
      .padding(18)
    }
    .navigationTitle("Авторасходы")
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton()
    .kxPageBackground()
    .sheet(isPresented: $showAdd) {
      AutoExpenseEditorSheet(entry: nil)
    }
    .sheet(item: $selectedEntry) { entry in
      AutoExpenseEditorSheet(entry: entry)
    }
  }
}

struct AutoExpenseEditorSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context

  let entry: FuelEntry?

  @State private var kind: AutoExpenseKind = .fuel
  @State private var date = Date.now
  @State private var amount = ""
  @State private var liters = ""
  @State private var distanceKm = ""
  @State private var odometer = ""
  @State private var note = ""
  @State private var errorMessage = ""
  @State private var confirmDelete = false

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 15) {
          KXHeader(
            title: entry == nil ? "Новый авторасход" : "Изменить авторасход",
            subtitle: "Топливо отделено от парковки, сервиса и других расходов"
          )
          KXCard {
            VStack(spacing: 14) {
              HStack {
                Text("Тип")
                Spacer()
                Picker("Тип", selection: $kind) {
                  ForEach(AutoExpenseKind.allCases) { Text($0.rawValue).tag($0) }
                }
              }
              DatePicker("Дата", selection: $date, displayedComponents: .date)
              KXInput(title: "Сумма Kč", text: $amount, keyboard: .decimalPad)
              if kind == .fuel {
                KXInput(title: "Литры", text: $liters, keyboard: .decimalPad)
              }
              KXInput(title: "Километраж поездки", text: $distanceKm, keyboard: .decimalPad)
              KXInput(
                title: "Показание одометра (необязательно)", text: $odometer, keyboard: .decimalPad)
              KXInput(title: "Комментарий", text: $note)
            }
          }
          KXErrorText(text: errorMessage)
          KXPrimaryButton(title: "Сохранить", icon: "checkmark") { save() }
          if entry != nil {
            KXSecondaryButton(title: "Удалить", icon: "trash", destructive: true) {
              confirmDelete = true
            }
          }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .toolbar { KeyboardDoneToolbar() }
      .onAppear {
        kind = entry?.kind ?? .fuel
        date = entry?.date ?? Date.now
        amount = entry.map { String(Double($0.amountHellers) / 100) } ?? ""
        liters = entry.map { String($0.liters) } ?? ""
        distanceKm = entry.map { String($0.distanceKm) } ?? ""
        odometer = entry?.odometer.map { String($0) } ?? ""
        note = entry?.note ?? ""
      }
      .alert("Удалить расход?", isPresented: $confirmDelete) {
        Button("Удалить", role: .destructive) {
          guard let entry else { return }
          entry.deletedAt = Date.now
          audit(
            context, action: "delete", entityType: "autoExpense", entityID: entry.id.uuidString,
            details: entry.kind.rawValue)
          try? context.save()
          dismiss()
        }
        Button("Отмена", role: .cancel) {}
      }
    }
  }

  private func save() {
    errorMessage = ""
    guard let amountValue = Double(amount.replacingOccurrences(of: ",", with: ".")), amountValue > 0, amountValue < 100_000_000
    else {
      errorMessage = "Введите корректную сумму."
      return
    }
    let litersValue = Double(liters.replacingOccurrences(of: ",", with: ".")) ?? 0
    if kind == .fuel && litersValue <= 0 {
      errorMessage = "Для топлива укажите количество литров."
      return
    }
    let distanceValue = Double(distanceKm.replacingOccurrences(of: ",", with: ".")) ?? 0
    let odometerValue = Double(odometer.replacingOccurrences(of: ",", with: "."))

    guard (0...1_000_000).contains(litersValue), (0...100_000_000).contains(distanceValue), (0...100_000_000).contains(odometerValue ?? 0) else { errorMessage = "Проверь литры и километраж."; return }
    if let entry {
      entry.kind = kind
      entry.date = date.startOfDay
      entry.amountHellers = Int64((amountValue * 100).rounded())
      entry.liters = litersValue
      entry.distanceKm = distanceValue
      entry.odometer = odometerValue
      entry.note = note
      audit(
        context, action: "edit", entityType: "autoExpense", entityID: entry.id.uuidString,
        details: kind.rawValue)
    } else {
      let newEntry = FuelEntry(
        date: date.startOfDay,
        amountHellers: Int64((amountValue * 100).rounded()),
        liters: litersValue,
        distanceKm: distanceValue,
        odometer: odometerValue,
        kind: kind,
        note: note
      )
      context.insert(newEntry)
      audit(
        context, action: "create", entityType: "autoExpense", entityID: newEntry.id.uuidString,
        details: kind.rawValue)
    }
    do {
      try context.save()
      dismiss()
    } catch {
      errorMessage = "Не удалось сохранить расход: \(error.localizedDescription)"
    }
  }
}

// MARK: Advances

struct AdvancesView: View {
  @Query(sort: \AdvanceEntry.date, order: .reverse) private var entries: [AdvanceEntry]
  @State private var showAdd = false
  @State private var selectedEntry: AdvanceEntry?

  private var visible: [AdvanceEntry] { entries.filter { $0.deletedAt == nil } }

  var body: some View {
    ScrollView {
      VStack(spacing: 12) {
        KXHeader(title: "Авансы", subtitle: "Полученные авансы и возвраты")
        KXCard {
          VStack(alignment: .leading, spacing: 12) {
            Text("Получено авансами").foregroundStyle(.secondary)
            Text(KXFormat.money(visible.reduce(Int64(0)) { $0 + $1.amountHellers }))
              .font(.system(size: 32, weight: .bold))
            Text("Аванс уменьшает только сумму, которую ещё должны выплатить.")
              .font(.caption).foregroundStyle(.secondary)
            KXPrimaryButton(title: "Добавить аванс", icon: "plus") { showAdd = true }
          }
        }
        if visible.isEmpty {
          KXCard { Text("Авансов пока нет.").foregroundStyle(.secondary) }
        }
        ForEach(visible) { entry in
          Button {
            selectedEntry = entry
          } label: {
            KXCard {
              HStack {
                VStack(alignment: .leading, spacing: 4) {
                  Text(KXFormat.date(entry.date)).font(.headline)
                  Text(entry.note).font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                Text(KXFormat.money(entry.amountHellers)).font(.headline)
                Image(systemName: "chevron.right").font(.caption.bold()).foregroundStyle(.secondary)
              }
            }
          }
          .buttonStyle(.plain)
        }
      }
      .padding(18)
    }
    .navigationTitle("Авансы")
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton()
    .kxPageBackground()
    .sheet(isPresented: $showAdd) { AdvanceEditorSheet(entry: nil) }
    .sheet(item: $selectedEntry) { AdvanceEditorSheet(entry: $0) }
  }
}

struct AdvanceEditorSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context
  let entry: AdvanceEntry?

  @State private var date = Date.now
  @State private var amount = ""
  @State private var note = ""
  @State private var errorMessage = ""
  @State private var confirmDelete = false

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 15) {
          KXHeader(title: entry == nil ? "Добавить аванс" : "Изменить аванс")
          KXCard {
            VStack(spacing: 14) {
              DatePicker("Дата", selection: $date, displayedComponents: .date)
              KXInput(title: "Сумма Kč", text: $amount, keyboard: .decimalPad)
              KXInput(title: "Комментарий", text: $note)
            }
          }
          KXErrorText(text: errorMessage)
          KXPrimaryButton(title: "Сохранить", icon: "checkmark") { save() }
          if entry != nil {
            KXSecondaryButton(title: "Удалить", icon: "trash", destructive: true) {
              confirmDelete = true
            }
          }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .toolbar { KeyboardDoneToolbar() }
      .onAppear {
        date = entry?.date ?? Date.now
        amount = entry.map { String(Double($0.amountHellers) / 100) } ?? ""
        note = entry?.note ?? ""
      }
      .alert("Удалить аванс?", isPresented: $confirmDelete) {
        Button("Удалить", role: .destructive) {
          guard let entry else { return }
          entry.deletedAt = Date.now
          try? context.save()
          dismiss()
        }
        Button("Отмена", role: .cancel) {}
      }
    }
  }

  private func save() {
    guard let value = Double(amount.replacingOccurrences(of: ",", with: ".")), value > 0, value < 100_000_000 else {
      errorMessage = "Введите корректную сумму."
      return
    }
    if let entry {
      entry.date = date.startOfDay
      entry.amountHellers = Int64((value * 100).rounded())
      entry.note = note
    } else {
      context.insert(
        AdvanceEntry(date: date.startOfDay, amountHellers: Int64((value * 100).rounded()), note: note))
    }
    do {
      try context.save()
      dismiss()
    } catch {
      errorMessage = "Не удалось сохранить аванс: \(error.localizedDescription)"
    }
  }
}

// MARK: Salary

struct SalaryView: View {
  @Query(sort: \SalaryPayment.receivedDate, order: .reverse) private var payments: [SalaryPayment]
  @Query private var shifts: [Shift]
  @Query(sort: \Route.date, order: .reverse) private var routes: [Route]
  @Query(sort: \Customer.date, order: .reverse) private var customers: [Customer]
  @Query(sort: \FinancialEntry.date, order: .reverse) private var finances: [FinancialEntry]
  @Query(sort: \FuelEntry.date, order: .reverse) private var expenses: [FuelEntry]
  @Query(sort: \AdvanceEntry.date, order: .reverse) private var advances: [AdvanceEntry]

  @State private var showAdd = false
  @State private var selectedPayment: SalaryPayment?

  private var monthRoutes: [Route] {
    let visibleShiftIDs = Set(shifts.filter { $0.deletedAt == nil }.map(\.id))
    return routes.filter {
      $0.deletedAt == nil
        && $0.confirmed && visibleShiftIDs.contains($0.shiftID)
        && $0.date.monthKey == Date.now.monthKey
    }
  }
  private var expected: Int64 {
    let routeTotal = monthRoutes.reduce(Int64(0)) {
      $0 + EarningsCalculator.route($1, customers: customers).gross
    }
    let extra = finances.filter { $0.deletedAt == nil && $0.date.monthKey == Date.now.monthKey }
      .reduce(Int64(0)) { $0 + ($1.kind.positive ? $1.amountHellers : -$1.amountHellers) }
    let expense = expenses.filter { $0.deletedAt == nil && $0.date.monthKey == Date.now.monthKey }
      .reduce(Int64(0)) { $0 + $1.amountHellers }
    let advance = advances.filter { $0.deletedAt == nil && $0.date.monthKey == Date.now.monthKey }
      .reduce(Int64(0)) { $0 + $1.amountHellers }
    return routeTotal + extra - expense - advance
  }
  private var paid: Int64 {
    payments.filter { $0.deletedAt == nil && $0.receivedDate.monthKey == Date.now.monthKey }
      .reduce(Int64(0)) { $0 + $1.amountHellers }
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 12) {
        KXHeader(title: "Зарплата", subtitle: "Выплаты и сверка с расчётом KurierX")
        KXCard {
          VStack(alignment: .leading, spacing: 9) {
            LabeledContent("Расчёт приложения", value: KXFormat.money(expected))
            LabeledContent("Выплачено", value: KXFormat.money(paid))
            Divider()
            LabeledContent("Разница", value: KXFormat.money(expected - paid))
              .font(.headline)
          }
        }
        KXPrimaryButton(title: "Добавить выплату", icon: "plus.circle.fill") { showAdd = true }
        ForEach(payments.filter { $0.deletedAt == nil }) { payment in
          Button {
            selectedPayment = payment
          } label: {
            KXCard {
              HStack {
                VStack(alignment: .leading, spacing: 4) {
                  Text(KXFormat.date(payment.receivedDate)).font(.headline)
                  Text(
                    "\(KXFormat.shortDate(payment.periodStart)) — \(KXFormat.shortDate(payment.periodEnd))"
                  )
                  .font(.caption)
                  .foregroundStyle(.secondary)
                  Text(payment.note).font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                Text(KXFormat.money(payment.amountHellers)).font(.headline)
              }
            }
          }
          .buttonStyle(.plain)
        }
      }
      .padding(18)
    }
    .navigationTitle("Зарплата")
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton()
    .kxPageBackground()
    .sheet(isPresented: $showAdd) { SalaryPaymentEditorSheet(payment: nil) }
    .sheet(item: $selectedPayment) { SalaryPaymentEditorSheet(payment: $0) }
  }
}

struct SalaryPaymentEditorSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context
  let payment: SalaryPayment?

  @State private var receivedDate = Date.now
  @State private var periodStart =
    Calendar.current.date(byAdding: .month, value: -1, to: Date.now) ?? Date.now
  @State private var periodEnd = Date.now
  @State private var amount = ""
  @State private var note = ""
  @State private var errorMessage = ""
  @State private var confirmDelete = false

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 15) {
          KXHeader(title: payment == nil ? "Новая выплата" : "Изменить выплату")
          KXCard {
            VStack(spacing: 14) {
              DatePicker("Дата получения", selection: $receivedDate, displayedComponents: .date)
              DatePicker("Период от", selection: $periodStart, displayedComponents: .date)
              DatePicker("Период до", selection: $periodEnd, displayedComponents: .date)
              KXInput(title: "Сумма Kč", text: $amount, keyboard: .decimalPad)
              KXInput(title: "Комментарий", text: $note)
            }
          }
          KXErrorText(text: errorMessage)
          KXPrimaryButton(title: "Сохранить", icon: "checkmark") { save() }
          if payment != nil {
            KXSecondaryButton(title: "Удалить", icon: "trash", destructive: true) {
              confirmDelete = true
            }
          }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .toolbar { KeyboardDoneToolbar() }
      .onAppear {
        receivedDate = payment?.receivedDate ?? Date.now
        periodStart = payment?.periodStart ?? periodStart
        periodEnd = payment?.periodEnd ?? Date.now
        amount = payment.map { String(Double($0.amountHellers) / 100) } ?? ""
        note = payment?.note ?? ""
      }
      .alert("Удалить выплату?", isPresented: $confirmDelete) {
        Button("Удалить", role: .destructive) {
          guard let payment else { return }
          payment.deletedAt = Date.now
          try? context.save()
          dismiss()
        }
        Button("Отмена", role: .cancel) {}
      }
    }
  }

  private func save() {
    guard periodEnd >= periodStart else {
      errorMessage = "Конец периода не может быть раньше начала."
      return
    }
    guard let value = Double(amount.replacingOccurrences(of: ",", with: ".")), value > 0, value < 100_000_000 else {
      errorMessage = "Введите корректную сумму."
      return
    }
    if let payment {
      payment.receivedDate = receivedDate.startOfDay
      payment.periodStart = periodStart.startOfDay
      payment.periodEnd = periodEnd.startOfDay
      payment.amountHellers = Int64((value * 100).rounded())
      payment.note = note
    } else {
      context.insert(
        SalaryPayment(
          receivedDate: receivedDate.startOfDay,
          amountHellers: Int64((value * 100).rounded()),
          periodStart: periodStart.startOfDay,
          periodEnd: periodEnd.startOfDay,
          note: note
        )
      )
    }
    do {
      try context.save()
      dismiss()
    } catch {
      errorMessage = "Не удалось сохранить выплату: \(error.localizedDescription)"
    }
  }
}

// MARK: Goals

struct GoalsView: View {
  @Environment(\.modelContext) private var context
  @Query(sort: \Goal.month, order: .reverse) private var goals: [Goal]

  @State private var showAdd = false
  @State private var selectedGoal: Goal?

  var body: some View {
    ScrollView {
      VStack(spacing: 12) {
        KXHeader(title: "Цели", subtitle: "План заказов и заработка")
        KXPrimaryButton(title: "Добавить цель", icon: "plus.circle.fill") { showAdd = true }

        ForEach(goals.filter { $0.deletedAt == nil }) { goal in
          Button {
            selectedGoal = goal
          } label: {
            KXCard {
              HStack {
                VStack(alignment: .leading, spacing: 5) {
                  Text(goal.month).font(.headline)
                  Text("\(goal.targetOrders) заказов")
                    .foregroundStyle(.secondary)
                }
                Spacer()
                Text(KXFormat.money(goal.targetHellers)).font(.headline)
                Image(systemName: "chevron.right").foregroundStyle(.secondary)
              }
            }
          }
          .buttonStyle(.plain)
        }
      }
      .padding(18)
    }
    .navigationTitle("Цели")
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton()
    .kxPageBackground()
    .sheet(isPresented: $showAdd) { GoalEditorSheet(goal: nil) }
    .sheet(item: $selectedGoal) { GoalEditorSheet(goal: $0) }
  }
}

struct GoalEditorSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context
  let goal: Goal?

  @State private var monthDate = Date.now
  @State private var targetOrders = ""
  @State private var targetMoney = ""
  @State private var errorMessage = ""
  @State private var confirmDelete = false

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 15) {
          KXHeader(title: goal == nil ? "Новая цель" : "Изменить цель")
          KXCard {
            VStack(spacing: 14) {
              DatePicker("Месяц", selection: $monthDate, displayedComponents: .date)
              KXInput(title: "Цель заказов", text: $targetOrders, keyboard: .numberPad)
              KXInput(title: "Цель заработка Kč", text: $targetMoney, keyboard: .decimalPad)
            }
          }
          KXErrorText(text: errorMessage)
          KXPrimaryButton(title: "Сохранить", icon: "checkmark") { save() }
          if goal != nil {
            KXSecondaryButton(title: "Удалить цель", icon: "trash", destructive: true) {
              confirmDelete = true
            }
          }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .toolbar { KeyboardDoneToolbar() }
      .onAppear {
        if let goal {
          let components = goal.month.split(separator: "-").compactMap { Int($0) }
          if components.count == 2 {
            monthDate =
              Calendar.current.date(
                from: DateComponents(year: components[0], month: components[1], day: 1)) ?? Date.now
          }
          targetOrders = String(goal.targetOrders)
          targetMoney = String(Double(goal.targetHellers) / 100)
        }
      }
      .alert("Удалить цель?", isPresented: $confirmDelete) {
        Button("Удалить", role: .destructive) {
          guard let goal else { return }
          goal.deletedAt = Date.now
          try? context.save()
          dismiss()
        }
        Button("Отмена", role: .cancel) {}
      }
    }
  }

  private func save() {
    guard let orders = Int(targetOrders), orders > 0 else {
      errorMessage = "Введите цель по заказам."
      return
    }
    let money = Double(targetMoney.replacingOccurrences(of: ",", with: ".")) ?? 0
    guard money >= 0 && money < 100_000_000 && orders <= 100_000_000 else { errorMessage = "Проверь цель."; return }
    let key = monthDate.monthKey
    if let goal {
      goal.month = key
      goal.targetOrders = orders
      goal.targetHellers = Int64((money * 100).rounded())
    } else {
      context.insert(Goal(month: key, targetOrders: orders, targetHellers: Int64((money * 100).rounded())))
    }
    do {
      try context.save()
      dismiss()
    } catch {
      errorMessage = "Не удалось сохранить цель: \(error.localizedDescription)"
    }
  }
}
