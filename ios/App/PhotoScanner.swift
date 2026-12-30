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

struct ScannerView: View {
  enum Mode: String, CaseIterable, Identifiable {
    case route = "Трасса"
    case customers = "Заказники"
    case courierStats = "Статистика курьера"
    case finance = "Бонусы / штрафы"

    var id: String { rawValue }
    var subtitle: String {
      switch self {
      case .route: return "Фото сообщения после завершения трассы"
      case .customers: return "Одна или несколько фотографий списка клиентов"
      case .courierStats: return "Снимок накопительной статистики"
      case .finance: return "Бонус, компенсация или штраф"
      }
    }
    var icon: String {
      switch self {
      case .route: return "point.topleft.down.to.point.bottomright.curvepath"
      case .customers: return "person.2.fill"
      case .courierStats: return "chart.bar.doc.horizontal.fill"
      case .finance: return "banknote.fill"
      }
    }
  }

  @Environment(\.modelContext) private var context
  @Query(sort: \Shift.date, order: .reverse) private var shifts: [Shift]
  @Query(sort: \Route.date, order: .reverse) private var routes: [Route]
  @Query private var preferences: [AppPreference]

  @State private var mode: Mode = .route
  @State private var selectedPhotos: [PhotosPickerItem] = []
  @State private var showCamera = false
  @State private var busy = false
  @State private var message = ""
  @State private var errorMessage = ""
  @State private var rawOCR = ""

  @State private var routeType: RouteType = .ot
  @State private var routeOrders = ""
  @State private var routeKilometers = ""
  @State private var routeExternalID = ""

  @State private var customerDrafts: [CustomerDraft] = []
  @State private var showCustomerReview = false

  @State private var cumulativeOrders = ""
  @State private var cumulativeTips = ""

  @State private var financeKind: FinancialKind = .bonus
  @State private var financeAmount = ""
  @State private var financeDescription = ""

  private var activeShift: Shift? {
    shifts.first { $0.deletedAt == nil && $0.status == .active }
  }

  private var previewMoney: RouteMoney {
    EarningsCalculator.preview(
      date: Date.now,
      type: routeType,
      orders: Int(routeOrders) ?? 0,
      tips: 0
    )
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 14) {
        KXHeader(
          title: "Сканер",
          subtitle: "Каждый тип экрана распознаётся отдельно — так надёжнее."
        )
        .padding(.top, 10)

        ForEach(Mode.allCases) { item in
          Button {
            switchMode(item)
          } label: {
            HStack(spacing: 14) {
              Image(systemName: item.icon)
                .font(.system(size: 24, weight: .semibold))
              VStack(alignment: .leading, spacing: 4) {
                Text(item.rawValue).font(.headline)
                Text(item.subtitle)
                  .font(.caption)
                  .foregroundStyle(
                    mode == item ? Color.white.opacity(0.8) : .secondary
                  )
              }
              Spacer()
            }
            .padding(17)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
              mode == item ? Color.kxPurple : Color.kxSurface2,
              in: RoundedRectangle(cornerRadius: 17, style: .continuous)
            )
            .overlay {
              RoundedRectangle(cornerRadius: 17)
                .stroke(Color.white.opacity(0.05), lineWidth: 1)
            }
          }
          .buttonStyle(.plain)
        }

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
          .overlay { RoundedRectangle(cornerRadius: 16).stroke(Color.white.opacity(0.13)) }

          PhotosPicker(
            selection: $selectedPhotos,
            maxSelectionCount: mode == .customers ? 12 : 1,
            matching: .images
          ) {
            Label("Галерея", systemImage: "photo.on.rectangle.angled")
              .fontWeight(.semibold)
              .foregroundStyle(Color.kxBackground)
              .frame(maxWidth: .infinity)
              .frame(height: 52)
              .background(Color.kxGreen, in: RoundedRectangle(cornerRadius: 16))
          }
        }

        if busy {
          KXCard {
            HStack {
              ProgressView()
              Text("Распознаю выбранные изображения…")
            }
          }
        }

        modeContent

        KXErrorText(text: errorMessage)
        if !message.isEmpty {
          Label(message, systemImage: "checkmark.circle.fill")
            .foregroundStyle(Color.kxGreen)
            .frame(maxWidth: .infinity, alignment: .leading)
        }

        if !rawOCR.isEmpty {
          DisclosureGroup("Распознанный текст") {
            Text(rawOCR)
              .font(.system(.caption, design: .monospaced))
              .textSelection(.enabled)
              .frame(maxWidth: .infinity, alignment: .leading)
              .padding(.top, 8)
          }
          .padding(16)
          .background(Color.kxSurface, in: RoundedRectangle(cornerRadius: 18))
        }
      }
      .padding(.horizontal, 18)
      .padding(.bottom, 24)
    }
    .scrollDismissesKeyboard(.interactively)
    .kxDismissKeyboardOnTap()
    .kxPageBackground()
    .navigationBarTitleDisplayMode(.inline)
    .toolbar { KeyboardDoneToolbar() }
    .onChange(of: selectedPhotos) { _, items in
      guard !items.isEmpty else { return }
      Task { await processPhotoItems(items) }
    }
    .sheet(isPresented: $showCamera) {
      CameraPicker { image in
        Task { await processImages([image]) }
      }
    }
    .sheet(isPresented: $showCustomerReview) {
      CustomerImportReviewSheet(drafts: customerDrafts, availableRoutes: routesForCurrentShift)
    }
  }

  @ViewBuilder
  private var modeContent: some View {
    switch mode {
    case .route:
      routeSection
    case .customers:
      customersSection
    case .courierStats:
      statsSection
    case .finance:
      financeSection
    }
  }

  private var routeSection: some View {
    VStack(spacing: 14) {
      Text("Проверка трассы")
        .font(.title2.bold())
        .frame(maxWidth: .infinity, alignment: .leading)
      Text("Тип трассы всегда выбирается вручную. Чаевые и итог рассчитываются приложением.")
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, alignment: .leading)

      Picker("Тип трассы", selection: $routeType) {
        ForEach(RouteType.allCases) { Text($0.rawValue).tag($0) }
      }
      .pickerStyle(.segmented)

      KXInput(title: "Количество заказов", text: $routeOrders, keyboard: .numberPad)
      KXInput(title: "Километраж", text: $routeKilometers, keyboard: .decimalPad)
      if !routeExternalID.isEmpty {
        KXInput(title: "ID трассы", text: $routeExternalID)
      }

      KXCard {
        VStack(alignment: .leading, spacing: 6) {
          Text("Автоматический расчёт").font(.headline)
          LabeledContent("Базовая оплата", value: KXFormat.money(previewMoney.base))
          LabeledContent("Region", value: KXFormat.money(previewMoney.regionBonus))
          LabeledContent("Итог без чаевых", value: KXFormat.money(previewMoney.gross))
          Text("Чаевые добавятся из заказников, привязанных к этой трассе.")
            .font(.caption)
            .foregroundStyle(.secondary)
        }
      }

      KXPrimaryButton(
        title: "Сохранить закрытую трассу",
        icon: "checkmark.circle.fill",
        disabled: activeShift == nil
          || (Int(routeOrders) ?? 0) <= 0
          || (Double(routeKilometers.replacingOccurrences(of: ",", with: ".")) ?? 0) <= 0
      ) {
        saveRoute()
      }

      if activeShift == nil {
        Text("Сначала начните смену на Главной.")
          .font(.footnote)
          .foregroundStyle(.orange)
      }
    }
  }

  private var customersSection: some View {
    VStack(spacing: 14) {
      KXCard {
        VStack(alignment: .leading, spacing: 8) {
          Text("Импорт заказников").font(.title3.bold())
          Text(
            "Выберите одно или несколько фото. Порядок фотографий и клиентов внутри каждого фото будет сохранён."
          )
          .foregroundStyle(.secondary)
          Text(
            "После OCR откроется экран проверки с ручным добавлением, изменением адресов, пакетов и чаевых."
          )
          .font(.caption)
          .foregroundStyle(.secondary)
        }
      }

      if !customerDrafts.isEmpty {
        KXPrimaryButton(
          title: "Проверить \(customerDrafts.count) клиентов",
          icon: "person.2.badge.gearshape"
        ) {
          showCustomerReview = true
        }
      }

      if routesForCurrentShift.isEmpty {
        Text("Для привязки заказников сначала сохраните закрытую трассу этой смены.")
          .font(.footnote)
          .foregroundStyle(.orange)
      }
    }
  }

  private var statsSection: some View {
    VStack(spacing: 14) {
      KXCard {
        VStack(alignment: .leading, spacing: 8) {
          Text("Накопительная статистика").font(.title3.bold())
          Text("Первое значение становится baseline. Следующие импорты считают разницу с baseline.")
            .foregroundStyle(.secondary)
          if let baseline = ordersBaseline {
            LabeledContent("Baseline", value: "\(baseline) заказов")
          } else {
            Text("Baseline ещё не установлен.").foregroundStyle(.orange)
          }
        }
      }
      KXInput(
        title: "Накопительное количество заказов", text: $cumulativeOrders, keyboard: .numberPad)
      KXInput(
        title: "Накопительные чаевые Kč (необязательно)", text: $cumulativeTips,
        keyboard: .decimalPad)
      if let current = Int(cumulativeOrders), let baseline = ordersBaseline {
        KXCard {
          LabeledContent("Новых заказов", value: "\(max(0, current - baseline))")
            .font(.headline)
        }
      }
      KXPrimaryButton(
        title: "Сохранить статистику",
        icon: "chart.bar.doc.horizontal.fill",
        disabled: (Int(cumulativeOrders) ?? 0) <= 0
      ) {
        saveStatistics()
      }
    }
  }

  private var financeSection: some View {
    VStack(spacing: 14) {
      Picker("Тип", selection: $financeKind) {
        ForEach(FinancialKind.allCases) { Text($0.rawValue).tag($0) }
      }
      .pickerStyle(.segmented)
      KXInput(title: "Сумма Kč", text: $financeAmount, keyboard: .decimalPad)
      KXInput(title: "Комментарий", text: $financeDescription)
      KXPrimaryButton(
        title: "Сохранить операцию",
        icon: "banknote.fill",
        disabled: (Double(financeAmount.replacingOccurrences(of: ",", with: ".")) ?? 0) <= 0
      ) {
        saveFinance()
      }
      Text("Фото сначала распознаётся, затем сумма и описание показываются здесь для проверки.")
        .font(.footnote)
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
  }

  private var routesForCurrentShift: [Route] {
    guard let shift = activeShift else { return [] }
    return
      routes
      .filter { $0.deletedAt == nil && $0.shiftID == shift.id }
      .sorted { $0.sequence > $1.sequence }
  }

  private var ordersBaseline: Int? {
    preferences.first { $0.key == "ordersBaseline" }.flatMap { Int($0.value) }
  }

  private func switchMode(_ newMode: Mode) {
    mode = newMode
    errorMessage = ""
    message = ""
    rawOCR = ""
    selectedPhotos = []
  }

  private func processPhotoItems(_ items: [PhotosPickerItem]) async {
    busy = true
    errorMessage = ""
    message = ""
    defer {
      busy = false
      selectedPhotos = []
    }
    var images: [UIImage] = []
    for item in items {
      if let data = try? await item.loadTransferable(type: Data.self),
        let image = UIImage(data: data)
      {
        images.append(image)
      }
    }
    guard !images.isEmpty else {
      errorMessage = "Не удалось открыть выбранные изображения."
      return
    }
    await processImages(images)
  }

  private func processImages(_ images: [UIImage]) async {
    busy = true
    errorMessage = ""
    message = ""
    defer { busy = false }
    do {
      var documents: [OCRDocument] = []
      for image in images {
        documents.append(try await OCRService.recognize(image))
      }
      guard documents.contains(where: { !$0.lines.isEmpty }) else { throw OCRError.noText }
      rawOCR = documents.map(\.text).joined(separator: "\n\n--- ФОТО ---\n\n")

      switch mode {
      case .route:
        let parsed = RouteOCRParser.parse(rawOCR)
        if let orders = parsed.orders { routeOrders = String(orders) }
        if let km = parsed.distanceKm { routeKilometers = KXFormat.number(km) }
        routeExternalID = parsed.externalRouteID ?? ""
        message = "Данные трассы распознаны. Проверьте поля и сохраните."
      case .customers:
        customerDrafts = CustomerOCRParser.parse(documents: documents)
        if customerDrafts.isEmpty {
          errorMessage = "Не удалось выделить клиентов. Откройте проверку и добавьте их вручную."
          customerDrafts = []
        }
        showCustomerReview = true
      case .courierStats:
        let parsed = StatsOCRParser.parse(rawOCR)
        if let orders = parsed.cumulativeOrders { cumulativeOrders = String(orders) }
        if let tips = parsed.cumulativeTipsHellers { cumulativeTips = String(Double(tips) / 100) }
        message =
          parsed.cumulativeOrders == nil
          ? "OCR завершён. Введите накопительное число вручную."
          : "Статистика распознана. Проверьте значение."
      case .finance:
        let parsed = FinanceOCRParser.parse(rawOCR)
        if let amount = parsed.amountHellers { financeAmount = String(Double(amount) / 100) }
        financeDescription = parsed.description
        message = "Операция распознана. Проверьте сумму и тип."
      }
    } catch {
      errorMessage = error.localizedDescription
    }
  }

  private func saveRoute() {
    errorMessage = ""
    message = ""
    guard let shift = activeShift else {
      errorMessage = "Сначала начните смену."
      return
    }
    guard let orders = Int(routeOrders), orders > 0 else {
      errorMessage = "Введите количество заказов."
      return
    }
    guard let km = Double(routeKilometers.replacingOccurrences(of: ",", with: ".")), km > 0 else {
      errorMessage = "Введите километраж трассы."
      return
    }
    let nextSequence =
      routes.filter { $0.shiftID == shift.id && $0.deletedAt == nil }.map(\.sequence).max().map {
        $0 + 1
      } ?? 1
    let route = Route(
      shiftID: shift.id,
      sequence: nextSequence,
      type: routeType,
      warehouse: shift.warehouse,
      factualOrders: orders,
      distanceKm: km,
      externalRouteID: routeExternalID.isEmpty ? nil : routeExternalID,
      confirmed: true,
      source: rawOCR.isEmpty ? .manual : .ocr
    )
    route.finishedAt = Date.now
    context.insert(route)
    audit(
      context, action: "create", entityType: "route", entityID: route.id.uuidString,
      details: "\(routeType.rawValue), \(orders) заказов, \(km) км")
    do {
      try context.save()
      routeOrders = ""
      routeKilometers = ""
      routeExternalID = ""
      rawOCR = ""
      message = "Трасса #\(nextSequence) сохранена."
    } catch {
      errorMessage = "Не удалось сохранить трассу: \(error.localizedDescription)"
    }
  }

  private func saveStatistics() {
    errorMessage = ""
    guard let current = Int(cumulativeOrders), current > 0 else {
      errorMessage = "Введите накопительное количество заказов."
      return
    }
    let baseline: Int
    if let existing = ordersBaseline {
      baseline = existing
    } else {
      baseline = current
      let preference = AppPreference(key: "ordersBaseline", value: String(current))
      context.insert(preference)
    }
    let tips = Int64((Double(cumulativeTips.replacingOccurrences(of: ",", with: ".")) ?? 0) * 100)
    let snapshot = StatisticsSnapshot(
      cumulativeOrders: current,
      cumulativeTipsHellers: tips > 0 ? tips : nil,
      deltaOrders: max(0, current - baseline),
      rawText: rawOCR
    )
    context.insert(snapshot)
    audit(
      context, action: "import", entityType: "statistics", entityID: snapshot.id.uuidString,
      details: "Накопительно \(current), delta \(snapshot.deltaOrders)")
    do {
      try context.save()
      message =
        ordersBaseline == nil
        ? "Baseline установлен: \(current)."
        : "Сохранено новых заказов: \(snapshot.deltaOrders)."
      cumulativeOrders = ""
      cumulativeTips = ""
      rawOCR = ""
    } catch {
      errorMessage = "Не удалось сохранить статистику: \(error.localizedDescription)"
    }
  }

  private func saveFinance() {
    errorMessage = ""
    guard let amount = Double(financeAmount.replacingOccurrences(of: ",", with: ".")), amount > 0
    else {
      errorMessage = "Введите корректную сумму."
      return
    }
    let entry = FinancialEntry(
      kind: financeKind,
      amountHellers: Int64(amount * 100),
      note: financeDescription,
      source: rawOCR.isEmpty ? DataSource.manual.rawValue : DataSource.ocr.rawValue
    )
    context.insert(entry)
    audit(
      context, action: "create", entityType: "finance", entityID: entry.id.uuidString,
      details: "\(financeKind.rawValue) \(amount) Kč")
    do {
      try context.save()
      financeAmount = ""
      financeDescription = ""
      rawOCR = ""
      message = "Операция сохранена."
    } catch {
      errorMessage = "Не удалось сохранить операцию: \(error.localizedDescription)"
    }
  }
}

struct CustomerImportReviewSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context

  let initialDrafts: [CustomerDraft]
  let availableRoutes: [Route]

  @State private var drafts: [CustomerDraft]
  @State private var selectedRouteID: UUID?
  @State private var editingDraft: CustomerDraft?
  @State private var showManualAdd = false
  @State private var errorMessage = ""
  @State private var saving = false

  init(drafts: [CustomerDraft], availableRoutes: [Route]) {
    initialDrafts = drafts
    self.availableRoutes = availableRoutes
    _drafts = State(initialValue: drafts)
    _selectedRouteID = State(initialValue: availableRoutes.first?.id)
  }

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 15) {
          KXHeader(
            title: "Проверка заказников",
            subtitle: "Проверьте порядок, адреса, пакеты и чаевые"
          )

          if availableRoutes.isEmpty {
            KXCard {
              Label(
                "Нет закрытой трассы текущей смены. Сначала сохраните трассу.",
                systemImage: "exclamationmark.triangle.fill"
              )
              .foregroundStyle(.orange)
            }
          } else {
            KXCard {
              HStack {
                Text("Привязать к трассе").font(.headline)
                Spacer()
                Picker("Трасса", selection: $selectedRouteID) {
                  ForEach(availableRoutes) { route in
                    Text("#\(route.sequence) \(route.type.rawValue)")
                      .tag(Optional(route.id))
                  }
                }
              }
            }
          }

          HStack(spacing: 12) {
            KXSecondaryButton(title: "Добавить вручную", icon: "person.badge.plus") {
              showManualAdd = true
            }
            KXSecondaryButton(title: "Очистить", icon: "trash", destructive: true) {
              drafts = []
            }
          }

          if drafts.isEmpty {
            KXCard {
              Text("OCR не создал ни одной карточки. Нажмите «Добавить вручную».")
                .foregroundStyle(.secondary)
            }
          }

          ForEach(Array(drafts.enumerated()), id: \.element.id) { index, draft in
            CustomerDraftCard(
              draft: draft,
              index: index,
              total: drafts.count,
              onEdit: { editingDraft = draft },
              onUp: { move(index, by: -1) },
              onDown: { move(index, by: 1) },
              onDelete: { drafts.removeAll { $0.id == draft.id } }
            )
          }

          KXErrorText(text: errorMessage)
          KXPrimaryButton(
            title: saving ? "Проверяю адреса…" : "Добавить \(drafts.count) клиентов",
            icon: "checkmark.circle.fill",
            disabled: drafts.isEmpty || selectedRouteID == nil || saving
          ) {
            Task { await save() }
          }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .kxPageBackground()
      .navigationBarHidden(true)
      .sheet(item: $editingDraft) { draft in
        CustomerDraftEditorSheet(draft: draft) { updated in
          if let index = drafts.firstIndex(where: { $0.id == updated.id }) {
            drafts[index] = updated
          }
        }
      }
      .sheet(isPresented: $showManualAdd) {
        CustomerDraftEditorSheet(
          draft: CustomerDraft(
            photoOrder: drafts.map(\.photoOrder).max().map { $0 + 1 } ?? 0,
            position: drafts.count,
            firstName: "",
            lastName: "",
            address: "",
            bags: 0,
            tipsHellers: 0
          )
        ) { newDraft in
          drafts.append(newDraft)
        }
      }
    }
  }

  private func move(_ index: Int, by delta: Int) {
    let destination = index + delta
    guard drafts.indices.contains(index), drafts.indices.contains(destination) else { return }
    drafts.swapAt(index, destination)
    for i in drafts.indices { drafts[i].position = i }
  }

  private func save() async {
    guard let selectedRouteID,
      let route = availableRoutes.first(where: { $0.id == selectedRouteID })
    else {
      errorMessage = "Выберите трассу."
      return
    }
    saving = true
    errorMessage = ""
    defer { saving = false }

    var verifiedDrafts = drafts
    var unverifiedCount = 0
    for index in verifiedDrafts.indices {
      let name = verifiedDrafts[index].firstName.trimmingCharacters(in: .whitespacesAndNewlines)
      let enteredAddress = verifiedDrafts[index].address.trimmingCharacters(in: .whitespacesAndNewlines)
      guard !name.isEmpty, !enteredAddress.isEmpty else {
        errorMessage = "У клиента №\(index + 1) не заполнено имя или адрес."
        return
      }

      verifiedDrafts[index].firstName = name
      verifiedDrafts[index].address = enteredAddress
      verifiedDrafts[index].normalizedAddress = RuianAddressService.normalize(enteredAddress)
      verifiedDrafts[index].addressVerified = false

      do {
        if let official = try await RuianAddressService.shared.validate(enteredAddress) {
          verifiedDrafts[index].address = official
          verifiedDrafts[index].normalizedAddress = RuianAddressService.normalize(official)
          verifiedDrafts[index].addressVerified = true
        } else {
          unverifiedCount += 1
        }
      } catch {
        // RÚIAN is a helper, not a gate. Keep the address exactly as the user entered it.
        unverifiedCount += 1
      }
    }

    for (index, draft) in verifiedDrafts.enumerated() {
      context.insert(
        Customer(
          routeID: route.id,
          date: route.date,
          routeSequence: route.sequence,
          routeType: route.type,
          position: index,
          photoOrder: draft.photoOrder,
          firstName: draft.firstName,
          lastName: draft.lastName,
          address: draft.address,
          normalizedAddress: draft.normalizedAddress,
          addressVerified: draft.addressVerified,
          bags: draft.bags,
          tipsHellers: draft.tipsHellers,
          source: .ocr
        )
      )
    }
    audit(
      context, action: "import", entityType: "customers", entityID: route.id.uuidString,
      details: "Добавлено \(verifiedDrafts.count) клиентов к трассе #\(route.sequence); без подтверждения RÚIAN: \(unverifiedCount)")
    do {
      try context.save()
      dismiss()
    } catch {
      errorMessage = "Не удалось сохранить клиентов: \(error.localizedDescription)"
    }
  }
}

struct CustomerDraftCard: View {
  let draft: CustomerDraft
  let index: Int
  let total: Int
  let onEdit: () -> Void
  let onUp: () -> Void
  let onDown: () -> Void
  let onDelete: () -> Void

  var body: some View {
    KXCard {
      HStack(alignment: .top, spacing: 12) {
        Text("\(index + 1)")
          .font(.headline)
          .foregroundStyle(Color.kxGreen)
          .frame(width: 28, height: 28)
          .background(Color.kxGreen.opacity(0.12), in: Circle())
        VStack(alignment: .leading, spacing: 5) {
          Text((draft.firstName + " " + draft.lastName).trimmingCharacters(in: .whitespaces))
            .font(.headline)
          Text(draft.address)
            .foregroundStyle(.secondary)
          Text("Пакеты: \(draft.bags) · чаевые \(KXFormat.money(draft.tipsHellers))")
            .font(.caption)
            .foregroundStyle(Color.kxGreen)
          Text("Фото \(draft.photoOrder + 1)")
            .font(.caption2)
            .foregroundStyle(.tertiary)
        }
        Spacer()
        VStack(spacing: 12) {
          Button(action: onEdit) { Image(systemName: "pencil") }
          Button(action: onUp) { Image(systemName: "chevron.up") }.disabled(index == 0)
          Button(action: onDown) { Image(systemName: "chevron.down") }.disabled(index == total - 1)
          Button(role: .destructive, action: onDelete) { Image(systemName: "trash") }
        }
      }
    }
  }
}

struct CustomerDraftEditorSheet: View {
  @Environment(\.dismiss) private var dismiss
  let original: CustomerDraft
  let onSave: (CustomerDraft) -> Void

  @State private var draft: CustomerDraft
  @State private var tips = ""
  @State private var suggestions: [RuianSuggestion] = []
  @State private var searching = false
  @State private var errorMessage = ""

  init(draft: CustomerDraft, onSave: @escaping (CustomerDraft) -> Void) {
    original = draft
    self.onSave = onSave
    _draft = State(initialValue: draft)
    _tips = State(
      initialValue: draft.tipsHellers == 0 ? "" : String(Double(draft.tipsHellers) / 100))
  }

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 14) {
          KXHeader(title: original.firstName.isEmpty ? "Добавить клиента" : "Изменить клиента")
          KXCard {
            VStack(spacing: 12) {
              KXInput(title: "Имя", text: $draft.firstName)
              KXInput(title: "Фамилия", text: $draft.lastName)
              KXInput(title: "Адрес", text: $draft.address)
              if searching { ProgressView().frame(maxWidth: .infinity, alignment: .leading) }
              ForEach(suggestions.prefix(6)) { suggestion in
                Button {
                  draft.address = suggestion.text
                  draft.normalizedAddress = RuianAddressService.normalize(suggestion.text)
                  draft.addressVerified = true
                  suggestions = []
                } label: {
                  HStack {
                    Image(systemName: "mappin.and.ellipse")
                    Text(suggestion.text)
                      .multilineTextAlignment(.leading)
                    Spacer()
                  }
                  .foregroundStyle(.white)
                  .padding(10)
                  .background(Color.kxSurface2, in: RoundedRectangle(cornerRadius: 10))
                }
                .buttonStyle(.plain)
              }
              if !draft.addressVerified && !searching && draft.address.count >= 3 && suggestions.isEmpty {
                Label(
                  "RÚIAN не нашёл совпадение. Адрес всё равно можно сохранить как введённый.",
                  systemImage: "exclamationmark.triangle.fill"
                )
                .font(.caption)
                .foregroundStyle(.orange)
                .frame(maxWidth: .infinity, alignment: .leading)
              }

              KXInput(
                title: "Количество пакетов",
                text: Binding(
                  get: { draft.bags == 0 ? "" : String(draft.bags) },
                  set: { value in
                    let digits = value.filter(\.isNumber)
                    draft.bags = min(999, Int(digits) ?? 0)
                  }
                ),
                keyboard: .numberPad
              )
              KXInput(title: "Чаевые Kč", text: $tips, keyboard: .decimalPad)
            }
          }
          KXErrorText(text: errorMessage)
          KXPrimaryButton(title: "Сохранить", icon: "checkmark") { save() }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .navigationBarHidden(true)
      .toolbar { KeyboardDoneToolbar() }
      .task(id: draft.address) {
        guard !draft.addressVerified, draft.address.count >= 3 else { return }
        try? await Task.sleep(for: .milliseconds(350))
        guard !Task.isCancelled else { return }
        searching = true
        suggestions = (try? await RuianAddressService.shared.suggest(draft.address)) ?? []
        searching = false
      }
    }
  }

  private func save() {
    errorMessage = ""
    guard !draft.firstName.trimmingCharacters(in: .whitespaces).isEmpty else {
      errorMessage = "Введите имя клиента."
      return
    }
    guard !draft.address.trimmingCharacters(in: .whitespaces).isEmpty else {
      errorMessage = "Введите адрес клиента."
      return
    }
    draft.tipsHellers = Int64((Double(tips.replacingOccurrences(of: ",", with: ".")) ?? 0) * 100)
    onSave(draft)
    dismiss()
  }
}
