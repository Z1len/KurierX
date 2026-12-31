import SwiftUI
import SwiftData
import MapKit
import CoreLocation

extension Customer {
  var tripCoordinate: KXPoint? {
    guard address == geocodedAddress, let lat = latitude, let lon = longitude else { return nil }
    let p = KXPoint(lat: lat, lon: lon)
    return p.valid ? p : nil
  }
  var tripAddressKey: String { AddressMark.canonical(address) }
  var tripCargoKey: String { (cargo ?? "").uppercased().filter { !$0.isWhitespace && $0 != "-" } }
  var tripIdentity: KXOrderIdentity {
    KXOrderIdentity(address: address, bags: bags, tips: tipsHellers, name: displayName,
                    cargo: cargo, isRohlikPoint: isRohlikPoint)
  }
}

/// A shared Point can receive separate orders with identical bags and tips.
/// Recipient evidence distinguishes those orders without weakening ordinary address deduplication.
struct KXOrderIdentity {
  enum Match: Equatable { case distinct, duplicate, unresolved }
  let addressKey: String
  let bags: Int
  let tips: Int64?
  let nameKey: String
  let cargoKey: String
  let isRohlikPoint: Bool

  init(address: String, bags: Int, tips: Int64?, name: String = "", cargo: String? = nil,
       isRohlikPoint: Bool? = nil) {
    addressKey = AddressMark.canonical(address)
    self.bags = bags
    self.tips = tips
    nameKey = Self.nameKey(name)
    cargoKey = (cargo ?? "").uppercased().filter { !$0.isWhitespace && $0 != "-" }
    self.isRohlikPoint = isRohlikPoint == true
  }

  static func nameKey(_ name: String) -> String {
    name.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "cs_CZ"))
      .components(separatedBy: CharacterSet.alphanumerics.inverted)
      .filter { !$0.isEmpty }.sorted().joined(separator: " ")
  }

  var hasRecipient: Bool { !nameKey.isEmpty || !cargoKey.isEmpty }

  func hasChangedPointRecipient(from previous: KXOrderIdentity) -> Bool {
    (isRohlikPoint || previous.isRohlikPoint) && nameKey != previous.nameKey
  }

  func comparison(with other: KXOrderIdentity) -> Match {
    if !cargoKey.isEmpty && cargoKey == other.cargoKey { return .duplicate }
    guard !addressKey.isEmpty, addressKey == other.addressKey,
          bags >= 0, bags == other.bags, let tips, tips == other.tips else { return .distinct }
    guard isRohlikPoint || other.isRohlikPoint else { return .duplicate }
    if !cargoKey.isEmpty && !other.cargoKey.isEmpty {
      return cargoKey == other.cargoKey ? .duplicate : .distinct
    }
    guard !nameKey.isEmpty, !other.nameKey.isEmpty else { return .unresolved }
    return nameKey == other.nameKey ? .duplicate : .distinct
  }
}

struct TripIssue: LocalizedError {
  let reason: String
  init(_ message: String) { reason = message }
  var errorDescription: String? { reason }
}

@MainActor
enum TripLedger {
  static func orders(_ route: Route, in all: [Customer]) -> [Customer] {
    all.filter { $0.routeID == route.id && $0.deletedAt == nil }.sorted {
      if $0.position != $1.position { return $0.position < $1.position }
      return $0.photoOrder < $1.photoOrder
    }
  }

  static func removeOrder(_ customer: Customer, from route: Route, all: [Customer], context: ModelContext) throws {
    guard !route.confirmed, route.deletedAt == nil, customer.routeID == route.id,
          customer.deletedAt == nil else { throw TripIssue("Заказ или трасса уже изменились.") }
    let before = orders(route, in: all)
    let selectedID = before.indices.contains(route.selectedStop) ? before[route.selectedStop].id : nil
    customer.deletedAt = .now
    let remaining = before.filter { $0.id != customer.id }
    for (index, row) in remaining.enumerated() {
      row.position = index + 1
      row.photoOrder = index + 1
    }
    if let selectedID, let index = remaining.firstIndex(where: { $0.id == selectedID }) {
      route.selectedStop = index
    } else { route.selectedStop = max(0, min(route.selectedStop, remaining.count - 1)) }
    // Removing a mistaken scan never silently changes the courier's plan.
    audit(context, action: "TRIP_ORDER_REMOVE", entityType: "Customer", entityID: customer.id.uuidString,
          details: "Удалена ошибочная строка трассы №\(route.sequence). Норма \(route.factualOrders).")
    try context.save()
  }

  static func validateAddition(to route: Route, all: [Customer], address: String, bags: Int, tips: Int64?,
                               name: String = "", cargo: String? = nil, isRohlikPoint: Bool? = nil) throws {
    let rows = orders(route, in: all)
    guard !route.confirmed, route.deletedAt == nil, route.startedAt == nil,
          route.factualOrders > 0, rows.count < route.factualOrders else {
      throw TripIssue("Норма \(route.factualOrders) заказов уже заполнена. Измени норму явно, если она указана неверно.")
    }
    let identity = KXOrderIdentity(address: address, bags: bags, tips: tips, name: name,
                                   cargo: cargo, isRohlikPoint: isRohlikPoint)
    try validateIdentity(identity, against: rows.map(\.tripIdentity))
  }

  static func restoreOrder(_ customer: Customer, to route: Route, all: [Customer], context: ModelContext) throws {
    guard !route.confirmed, route.deletedAt == nil, customer.routeID == route.id,
          customer.deletedAt != nil, !customer.cancelled else { throw TripIssue("Заказ или трасса уже изменились.") }
    var rows = orders(route, in: all)
    guard rows.count < route.factualOrders else {
      throw TripIssue("Норма трассы уже заполнена. Сначала удали ошибочную строку или явно измени норму.")
    }
    try validateIdentity(customer.tripIdentity, against: rows.map(\.tripIdentity))
    let selectedID = rows.indices.contains(route.selectedStop) ? rows[route.selectedStop].id : nil
    rows.insert(customer, at: max(0, min(customer.position - 1, rows.count)))
    customer.deletedAt = nil
    for (index, row) in rows.enumerated() { row.position = index + 1; row.photoOrder = index + 1 }
    if let selectedID, let index = rows.firstIndex(where: { $0.id == selectedID }) { route.selectedStop = index }
    audit(context, action: "TRIP_ORDER_RESTORE", entityType: "Customer", entityID: customer.id.uuidString,
          details: "Восстановлен заказ трассы №\(route.sequence). Норма \(route.factualOrders).")
    try context.save()
  }

  static func updateHistoryCheck(_ row: Customer, reviewing: Bool, factsChanged: Bool) {
    if reviewing { row.historyCheckedAt = row.cancelled || row.tipsHellers != nil ? .now : nil }
    else if factsChanged { row.historyCheckedAt = nil }
  }

  static func validateIdentity(_ identity: KXOrderIdentity, against existing: [KXOrderIdentity]) throws {
    guard !identity.isRohlikPoint || identity.hasRecipient else {
      throw TripIssue("Для Rohlík Point нужно имя получателя или карго. Уточни карточку заказа.")
    }
    for other in existing {
      switch identity.comparison(with: other) {
      case .duplicate:
        throw TripIssue(identity.isRohlikPoint || other.isRohlikPoint
          ? "Этот получатель или карго уже есть в Rohlík Point. Проверь повторную карточку."
          : "Такой заказ уже есть: совпадают карго или адрес, пакеты и чаевые.")
      case .unresolved:
        throw TripIssue("На Rohlík Point есть похожий заказ. Уточни имя получателя или карго, чтобы отличить заказы.")
      case .distinct: break
      }
    }
  }

  static func validate(_ route: Route, shift: Shift?, all: [Customer], closing: Bool) throws -> [Customer] {
    guard !route.confirmed, route.deletedAt == nil, let shift, shift.id == route.shiftID,
      shift.deletedAt == nil, shift.status == .active else { throw TripIssue("Смена или трасса уже изменилась.") }
    let rows = orders(route, in: all)
    guard (1...999).contains(route.factualOrders), rows.count == route.factualOrders else {
      throw TripIssue("В списке \(rows.count) из \(route.factualOrders). Проверь количество и пропуски.")
    }
    var cargos = Set(all.filter { $0.routeID != nil && $0.routeID != route.id && $0.deletedAt == nil &&
      !$0.cancelled && $0.date.sameDay(as: route.date) }.map(\.tripCargoKey).filter { !$0.isEmpty })
    var identities: [KXOrderIdentity] = []
    for (i, row) in rows.enumerated() {
      guard !row.tripAddressKey.isEmpty && (-1...999).contains(row.bags) else {
        throw TripIssue("Проверь адрес и пакеты заказа №\(i + 1).")
      }
      if let cargo = row.cargo, !cargo.isEmpty {
        guard !row.tripCargoKey.isEmpty, cargos.insert(row.tripCargoKey).inserted else {
          throw TripIssue("Проверь карго заказа №\(i + 1). Такой номер уже есть или он пустой.")
        }
      }
      if closing && !row.cancelled {
        guard row.historyCheckedAt != nil, let tips = row.tipsHellers, (0...99_999_999).contains(tips) else {
          throw TripIssue("Сверь чаевые заказа №\(i + 1). Если чаевых нет, укажи 0.")
        }
      }
      try validateIdentity(row.tripIdentity, against: identities)
      identities.append(row.tripIdentity)
    }
    let paid = rows.filter { !$0.cancelled }
    if paid.isEmpty { throw TripIssue("Нет выполненных заказов. Можно удалить черновик.") }
    return paid
  }

  static func start(_ route: Route, shift: Shift?, all: [Customer], context: ModelContext) throws {
    guard route.startedAt == nil else { return }
    _ = try validate(route, shift: shift, all: all, closing: false)
    route.startedAt = .now
    route.selectedStop = 0
    audit(context, action: "TRIP_START", entityType: "Route", entityID: route.id.uuidString,
          details: "Трасса №\(route.sequence), заказов \(route.factualOrders)")
  }

  static func finish(_ route: Route, shift: Shift, all: [Customer], context: ModelContext) throws {
    guard route.startedAt != nil else { throw TripIssue("Сначала начни трассу.") }
    let paid = try validate(route, shift: shift, all: all, closing: true)
    let rows = orders(route, in: all)
    let timestamp = Date()
    for row in rows {
      if row.cancelled { row.deletedAt = timestamp }
      row.routeType = route.type
      row.routeSequence = route.sequence
    }
    route.factualOrders = paid.count
    route.confirmed = true
    route.finishedAt = timestamp
    route.queuedAt = shift.queuedAt
    route.rampAt = shift.rampAt
    shift.queuedAt = nil; shift.rampAt = nil
    audit(context, action: "TRIP_COMPLETE", entityType: "Route", entityID: route.id.uuidString,
          details: "Доставлено \(paid.count) из \(rows.count). Отменено \(rows.count - paid.count).")
    try context.save()
    KXReaction.closed(route, context: context)
  }
}

private enum TripPanel: Int { case overview, list, review }
private enum TripFilter: Int { case all, hard, repeated, pending }

struct LiveTripView: View {
  let route: Route
  let onBack: (() -> Void)?
  @Environment(\.modelContext) private var context
  @Environment(\.dismiss) private var dismiss
  @Environment(\.scenePhase) private var phase
  @Query private var all: [Customer]
  init(route: Route, onBack: (() -> Void)? = nil) {
    self.route = route
    self.onBack = onBack
    let identity: UUID? = route.id
    _all = Query(filter: #Predicate<Customer> { $0.routeID == identity })
  }
  @Query private var shifts: [Shift]
  @Query private var marks: [AddressMark]
  @StateObject private var gps = TripGPS()
  @AppStorage("kxRouteMaps") private var maps = true
  @AppStorage("kxReadShared") private var read = true
  @AppStorage("kxTripArrival") private var arrival = false
  @State private var panel: TripPanel = .overview
  @State private var filter: TripFilter = .all
  @State private var detail: Customer?
  @State private var edit: Customer?
  @State private var newOrder = false
  @State private var plan = false
  @State private var scan = false
  @State private var fuel = false
  @State private var discard = false
  @State private var finish = false
  @State private var expanded = false
  @State private var issue = ""
  @State private var common: [String: TripHints] = [:]
  @State private var depot: KXPoint?
  @State private var road: TripShape?
  @State private var finding = false
  @State private var refresh = 0
  @State private var arrived = false
  @State private var leftDepot = false
  @AppStorage("kxTripAutoNext") private var autoNext = true
  @AppStorage("kxManualStopToken") private var manual = ""
  @State private var motion = TripMotion()
  @State private var showing = false
  @State private var committed = false

  private var rows: [Customer] { TripLedger.orders(route, in: all) }
  private var shift: Shift? { shifts.first { $0.id == route.shiftID && $0.deletedAt == nil } }
  private var started: Bool { route.startedAt != nil }
  private var current: Int { max(0, min(route.selectedStop, rows.count - 1)) }
  private var stop: Customer? { let list = rows; return list.indices.contains(current) ? list[current] : nil }
  private var remaining: [String] {
    rows.dropFirst(started ? current : 0).filter { !$0.cancelled }.map(\.address)
  }
  private var knownPoints: [String: KXPoint] {
    var points: [String: KXPoint] = [:]
    for row in rows {
      if let point = row.tripCoordinate { points[row.address] = point }
    }
    if let depot { points[route.warehouse.tripAddress] = depot }
    return points
  }
  private var repeated: Set<String> {
    Set(Dictionary(grouping: rows, by: \.tripAddressKey).filter { $0.value.count > 1 }.keys)
  }
  private var hard: [Customer] { rows.filter { flags($0).contains(where: \.warning) } }
  private var pending: [Customer] { rows.filter { !$0.cancelled && ($0.tipsHellers == nil || $0.historyCheckedAt == nil) } }
  private var duplicates: [Customer] { let keys = repeated; return rows.filter { keys.contains($0.tripAddressKey) } }
  private var paid: [Customer] { rows.filter { !$0.cancelled } }
  private var bags: String {
    let count = paid.reduce(0) { $0 + max(0, $1.bags) }
    return String(count) + (paid.contains(where: { $0.bags < 0 }) ? " + ?" : "")
  }
  private var mapID: [String] { rows.map(\.address) + [route.warehouse.tripAddress, String(maps), String(refresh)] }
  private var title: String {
    switch panel {
    case .overview: return String(format: "Трасса %02d", route.sequence)
    case .list: return "Адреса трассы"
    case .review: return "История заказов"
    }
  }
  private var monitor: Bool {
    guard let start = route.startedAt else { return false }
    let age = Date.now.timeIntervalSince(start)
    return showing && phase == .active && maps && arrival && route.returnedAt == nil && !route.confirmed &&
      route.deletedAt == nil && !committed && (0..<43_200).contains(age)
  }
  private func mark(_ row: Customer) -> AddressMark? {
    let key = AddressMark.keyFor(row.address)
    return marks.first { $0.key == key }
  }
  private func flags(_ row: Customer) -> Set<KXFlag> {
    let remote = read ? common[row.address] : nil
    return KXFlag.merged(mark(row)?.flags ?? [], remote?.mine ?? [], remote?.others ?? [])
  }
  private func pins(_ row: Customer) -> [KXPin] {
    (mark(row)?.points ?? []) + (read ? common[row.address]?.pins ?? [] : [])
  }
  private func destination(_ row: Customer) -> KXPoint? {
    pins(row).first { $0.kind == "ENTRANCE" }?.point ?? row.tripCoordinate
  }

  var body: some View {
    presentation
      .navigationTitle(title)
      .navigationBarTitleDisplayMode(.inline)
      .navigationBarBackButtonHidden(true)
      .toolbar(.visible, for: .navigationBar)
      .toolbar {
        ToolbarItem(placement: .topBarLeading) {
          KXIconButton(title: "Назад", icon: "arrow.left") {
            if panel != .overview { panel = .overview }
            else if let onBack { onBack() }
            else { dismiss() }
          }
        }
        ToolbarItem(placement: .topBarTrailing) {
          KXIconButton(title: panel == .overview ? "Адреса трассы" : "Обзор",
                       icon: panel == .overview ? "list.bullet" : "map") {
            if panel == .overview { list(.all) } else { panel = .overview }
          }
        }
      }
      .task(id: mapID) { await geocode() }
      .task(id: rows.map(\.address) + [String(read), String(refresh)]) { await loadHints() }
      .onAppear { showing = true }
      .onDisappear { showing = false; gps.stop() }
      .onChange(of: monitor, initial: true) { _, enabled in
        if enabled { gps.request(continuous: true) } else { gps.stop() }
      }
      .onReceive(gps.$fix) { fix in observeReturn(fix) }
      .onReceive(gps.$failure) { if let message = $0 { issue = message } }
      .alert("Неподалёку склад", isPresented: $arrived) {
        Button("Я уже на складе") { returned() }
        Button("Продолжить путь", role: .cancel) { leftDepot = false }
      } message: { Text("Отметить возвращение и перейти к сверке?") }
      .alert("Перенести незакрытую трассу в корзину?", isPresented: $discard) {
        Button("В корзину", role: .destructive) { removeDraft() }
        Button("Назад", role: .cancel) {}
      } message: { Text("Её заказы не попадут в расчёт. Предыдущие трассы сохранятся.") }
      .alert("Закрыть трассу?", isPresented: $finish) {
        Button("Подтвердить") { complete() }
        Button("Назад", role: .cancel) {}
      } message: { Text("Доставок · \(paid.count). Отменено · \(rows.count - paid.count).") }
  }

  private var presentation: some View {
    content
      .sheet(item: $detail, onDismiss: { refresh += 1 }) { customer in
        TripStopDetail(customer: customer, remote: read ? common[customer.address] : nil,
                       repeated: repeated.contains(customer.tripAddressKey), active: started) {
          if let index = rows.firstIndex(where: { $0.id == customer.id }) { choose(index); panel = .overview }
        } edit: { detail = nil; edit = customer }
      }
      .sheet(item: $edit) { customer in
        TripOrderEditor(route: route, customer: customer, reviewing: panel == .review)
      }
      .sheet(isPresented: $newOrder) { TripOrderEditor(route: route, customer: nil) }
      .sheet(isPresented: $plan) { TripPlanEditor(route: route, count: rows.count) }
      .fullScreenCover(isPresented: $scan) {
        NavigationStack {
          LiveScanView(route: route, purpose: panel == .review ? .reconciliation : .capture,
                       onBack: { scan = false }, onStarted: { scan = false })
        }
      }
      .navigationDestination(isPresented: $fuel) {
        FuelFinderView(stops: remaining, depot: route.warehouse.tripAddress, knownPoints: knownPoints,
                       stopNumbers: rows.enumerated().dropFirst(started ? current : 0)
                         .filter { !$0.element.cancelled }.map { $0.offset + 1 })
      }
      .fullScreenCover(isPresented: $expanded) {
        NavigationStack {
          mapView.navigationTitle("Карта трассы").navigationBarTitleDisplayMode(.inline)
            .kxBackButton()
            .toolbar { ToolbarItem(placement: .confirmationAction) {
              KXIconButton(title: "Закрыть карту", icon: "checkmark") { expanded = false }
            } }
        }
      }
  }

  private var content: some View {
    ScrollView {
      LazyVStack(alignment: .leading, spacing: 13) {
        if route.deletedAt != nil || route.confirmed || committed {
          Text("Трасса закрыта или удалена.").foregroundStyle(.secondary)
        } else {
          HStack {
            Text("\(route.type.rawValue)   /   \(rows.count) ЗАК.").font(.caption.bold()).foregroundStyle(Color.kxGreen)
            Spacer()
            if let date = route.startedAt {
              if let end = route.returnedAt { Text("Склад · \(KXFormat.time(end))") }
              else { Text("● В пути").foregroundStyle(.mint); Text(date, style: .timer).monospacedDigit().fixedSize() }
            } else { Text(route.warehouse.rawValue) }
          }.font(.subheadline)
          if !issue.isEmpty {
            HStack(alignment: .top) {
              Label(issue, systemImage: "exclamationmark.triangle").foregroundStyle(.orange).font(.footnote)
              Spacer(minLength: 4)
              KXIconButton(title: "Скрыть сообщение", icon: "xmark") { issue = "" }
            }
          }
          if panel == .overview { overview }
          else {
            if panel == .review { review }
            orderList
          }
        }
      }.padding(.horizontal, 16).padding(.vertical, 10)
    }
    .id(panel)
    .kxPageBackground()
    .safeAreaInset(edge: .bottom) {
      if !route.confirmed && !committed && route.deletedAt == nil {
        actions.padding(14).background(Color.kxBackground)
          .overlay(alignment: .top) { Rectangle().fill(Color.kxOutline).frame(height: 1) }
      }
    }
  }

  @ViewBuilder private var overview: some View {
    if maps {
      mapView.aspectRatio(1.48, contentMode: .fit)
        .clipShape(RoundedRectangle(cornerRadius: 18))
        .overlay(alignment: .topTrailing) {
          KXIconButton(title: "Карта на весь экран", icon: "arrow.up.left.and.arrow.down.right") {
            expanded = true
          }.padding(9)
        }
      HStack {
        if finding { ProgressView().controlSize(.small) }
        Text(mapCaption).font(.caption).foregroundStyle(.secondary)
        Spacer()
        KXIconButton(title: "Обновить карту", icon: "arrow.clockwise") { refresh += 1 }
      }
    } else {
      KXSecondaryButton(title: "Включить карту", icon: "map") { maps = true }
    }
    if started, let stop {
      KXCard { customerLine(stop, index: current) }
      if monitor && autoNext && manual == route.id.uuidString {
        KXSecondaryButton(title: "Включить автопереход", icon: "location.circle", compact: true) {
          manual = ""; motion = TripMotion()
        }
      }
      HStack {
        KXIconButton(title: "Предыдущий адрес", icon: "arrow.left", disabled: current == 0) { choose(current - 1) }
        Spacer()
        Text("Точка \(current + 1) из \(rows.count)").font(.subheadline)
        Spacer()
        Button { choose(current + 1) } label: { Label("Далее", systemImage: "arrow.right") }
          .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true, fullWidth: false))
          .disabled(current + 1 >= rows.count)
      }
    } else {
      HStack(spacing: 5) {
        metric("\(rows.count) / \(route.factualOrders)", "Заказов")
        Rectangle().fill(Color.kxOutline).frame(width: 1, height: 36)
        metric(bags, "Пакетов")
        Rectangle().fill(Color.kxOutline).frame(width: 1, height: 36)
        metric(distance, route.distanceKm == nil ? "По дорогам" : "План")
      }
    }
    VStack(spacing: 0) {
      if let index = rows.firstIndex(where: { !$0.cancelled && $0.bags < 0 }) {
        link("Уточнить пакеты", "pencil", "№\(index + 1)", .yellow) { edit = rows[index] }
        Divider()
      }
      link("Сложные адреса", "exclamationmark.triangle", String(hard.count), .orange) { list(.hard) }
      Divider()
      link("Одинаковый адрес", "square.on.square", String(duplicates.count), .cyan) { list(.repeated) }
      Divider()
      link("АЗС по пути", "fuelpump.fill", "FuelFinder", .kxGreen) { fuel = true }
    }.padding(.horizontal, 14).background(Color.kxSurface, in: RoundedRectangle(cornerRadius: 15))
    if started {
      if route.returnedAt == nil {
        KXSecondaryButton(title: "Я уже на складе", icon: "building.2") { returned(openReview: false) }
      } else { Text("Приезд отмечен. Можно сверить позже.").font(.footnote).foregroundStyle(.secondary) }
      HStack(spacing: 10) {
        KXSecondaryButton(title: "Сверить сейчас", icon: "checkmark.rectangle", compact: true) { returned() }
        KXSecondaryButton(title: "Отмена трассы", icon: "trash", destructive: true, compact: true) { discard = true }
      }
    } else {
      KXSecondaryButton(title: "Изменить план и склад", icon: "slider.horizontal.3", compact: true) { plan = true }
      HStack(spacing: 10) {
        KXSecondaryButton(title: "Сканировать", icon: "viewfinder", compact: true) { scan = true }
        KXSecondaryButton(title: "Вручную", icon: "plus", disabled: rows.count >= route.factualOrders, compact: true) { newOrder = true }
      }
      KXSecondaryButton(title: "Удалить черновик", icon: "trash", destructive: true, compact: true) { discard = true }
    }
    if maps { Text("Карты Apple обрабатывают адреса, OSRM получает координаты остановок.").font(.caption2).foregroundStyle(.secondary) }
  }

  private var distance: String {
    if let km = route.distanceKm { return KXFormat.number(km) + " км" }
    if let road { return KXFormat.number(road.meters / 1000) + " км" }
    return "—"
  }
  private func metric(_ value: String, _ label: String) -> some View {
    VStack(spacing: 5) {
      Text(value).font(.title3.bold()).lineLimit(1).minimumScaleFactor(0.65)
      Text(label).font(.caption).foregroundStyle(.secondary)
    }.frame(maxWidth: .infinity).padding(.vertical, 10)
  }
  private func link(_ title: String, _ icon: String, _ value: String, _ color: Color, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      HStack(spacing: 10) {
        Image(systemName: icon).foregroundStyle(color).frame(width: 24)
        Text(title).font(.subheadline.weight(.semibold))
        Spacer()
        Text(value).foregroundStyle(color).font(.subheadline.bold())
        Image(systemName: "chevron.right").foregroundStyle(.secondary).font(.caption)
      }.frame(minHeight: 52).contentShape(Rectangle())
    }.buttonStyle(.plain)
  }

  private var actions: some View {
    HStack(spacing: 9) {
      if panel == .review {
        KXSecondaryButton(title: "К трассе", icon: "arrow.left") { panel = .overview }
        KXPrimaryButton(title: "Закрыть трассу", icon: "checkmark", disabled: !pending.isEmpty || paid.isEmpty || rows.count != route.factualOrders) { finish = true }
      } else if panel == .list {
        KXSecondaryButton(title: "Обзор", icon: "map") { panel = .overview }
        if started { KXPrimaryButton(title: "Сверить", icon: "checkmark.rectangle") { returned() } }
        else { KXPrimaryButton(title: "Вручную", icon: "plus", disabled: rows.count >= route.factualOrders) { newOrder = true } }
      } else if started {
        KXSecondaryButton(title: "К складу", icon: "building.2") {
          TripNavigator.open(route.warehouse.tripAddress, point: depot) { issue = $0 }
        }
        KXPrimaryButton(title: "В навигатор", icon: "location.fill", disabled: stop == nil) {
          guard let stop else { return }
          TripNavigator.open(stop.address, point: destination(stop)) { issue = $0 }
        }
      } else {
        KXSecondaryButton(title: "Адреса", icon: "list.bullet") { list(.all) }
        KXPrimaryButton(title: "Начать трассу", icon: "play.fill", disabled: rows.isEmpty || rows.count != route.factualOrders) { depart() }
      }
    }.font(.subheadline)
  }

  @ViewBuilder private var orderList: some View {
    ScrollView(.horizontal, showsIndicators: false) {
      HStack(spacing: 8) {
        KXChip(title: "Все \(rows.count)", selected: filter == .all) { filter = .all }
        if panel == .review {
          KXChip(title: "Проверить \(pending.count)", selected: filter == .pending) { filter = .pending }
        } else {
          KXChip(title: "Сложные \(hard.count)", selected: filter == .hard) { filter = .hard }
        }
        if !duplicates.isEmpty || filter == .repeated {
          KXChip(title: "Один адрес", selected: filter == .repeated) { filter = .repeated }
        }
      }
    }
    let candidates = filteredRows
    if candidates.isEmpty { Text("Нет заказов по этому фильтру.").font(.footnote).foregroundStyle(.secondary) }
    ForEach(candidates) { row in
      let index = rows.firstIndex(where: { $0.id == row.id }) ?? 0
      HStack {
        customerLine(row, index: index)
        if !started && filter == .all && rows.count > 1 {
          VStack(spacing: 6) {
            KXIconButton(title: "Заказ \(index + 1) выше", icon: "chevron.up", disabled: index == 0) { move(index, -1) }
            KXIconButton(title: "Заказ \(index + 1) ниже", icon: "chevron.down", disabled: index == rows.count - 1) { move(index, 1) }
          }
        }
      }
      .padding(14)
      .background(Color.kxSurface, in: RoundedRectangle(cornerRadius: 16))
      .overlay { RoundedRectangle(cornerRadius: 16).stroke(Color.kxOutline, lineWidth: 1) }
    }
  }
  private var filteredRows: [Customer] {
    switch filter { case .all: return rows; case .hard: return hard; case .repeated: return duplicates; case .pending: return pending }
  }

  private func customerLine(_ row: Customer, index: Int) -> some View {
    let tags = flags(row)
    let warning = tags.contains(where: \.warning)
    return Button {
      if panel == .review { edit = row } else { detail = row }
    } label: {
      HStack(alignment: .top, spacing: 10) {
        Text(String(format: "%02d", index + 1)).font(.headline.bold())
          .foregroundStyle(warning ? Color.orange : Color.kxGreen).padding(8)
          .background(Color.kxSurface2, in: RoundedRectangle(cornerRadius: 10))
        VStack(alignment: .leading, spacing: 5) {
          TripOrderSummary(row: row)
          if panel == .review {
            Label(row.cancelled ? "Отменён" : row.historyCheckedAt == nil ? "Ожидает сверки" : "Сверен",
                  systemImage: row.cancelled ? "xmark.circle" : row.historyCheckedAt == nil ? "clock" : "checkmark.circle.fill")
              .font(.caption.weight(.semibold))
              .foregroundStyle(row.cancelled ? Color.orange : row.historyCheckedAt == nil ? Color.kxMuted : Color.mint)
          }
          if !tags.isEmpty { Text(KXFlag.caption(tags)).font(.caption).foregroundStyle(warning ? Color.orange : Color.secondary) }
          if let note = mark(row)?.note, !note.isEmpty { Text(note).lineLimit(2).font(.caption) }
          if repeated.contains(row.tripAddressKey) {
            Text(row.isRohlikPoint == true ? "В этом постамате есть другие заказы" : "Повтор адреса · проверь пакеты и чаевые")
              .font(.caption).foregroundStyle(.cyan)
          }
          if !pins(row).isEmpty { Text("📍 Точек · \(pins(row).count)").font(.caption) }
        }.frame(maxWidth: .infinity, alignment: .leading)
        Image(systemName: "chevron.right").foregroundStyle(.secondary).font(.caption)
      }.contentShape(Rectangle()).padding(.vertical, 5)
    }.buttonStyle(.plain)
  }

  private var review: some View {
    let tips = paid.reduce(Int64.zero) { $0 + $1.tipValue }
    let bill = EarningsCalculator.preview(date: route.date, type: route.type, orders: paid.count, tips: tips)
    return VStack(alignment: .leading, spacing: 12) {
      KXCard {
        VStack(alignment: .leading, spacing: 10) {
          HStack(alignment: .firstTextBaseline) {
            Text("\(rows.count - pending.count) / \(route.factualOrders)")
              .font(.system(size: 32, weight: .bold)).monospacedDigit()
            Spacer()
            Text("Чаевые  " + KXFormat.money(tips)).font(.subheadline).foregroundStyle(Color.kxMuted)
          }
          ProgressView(value: Double(rows.count - pending.count), total: Double(max(1, route.factualOrders)))
            .tint(.kxGreen)
          Text("Сверено \(rows.count - pending.count) из \(route.factualOrders) · План \(distance)")
            .font(.subheadline).foregroundStyle(Color.kxMuted)
        }
      }
      KXPrimaryButton(title: "Сканировать историю", icon: "viewfinder") {
        KXKeyboard.dismiss()
        scan = true
      }
      if !pending.isEmpty {
        KXSecondaryButton(title: "Показать пропуски · \(pending.count)", icon: "line.3.horizontal.decrease", compact: true) {
          filter = .pending
        }
      }
      Text("Открой заказ, чтобы проверить чаевые, карго или отмену.")
        .font(.footnote).foregroundStyle(Color.kxMuted)
      if pending.isEmpty {
        KXCard {
          VStack(alignment: .leading, spacing: 7) {
            Text("ИТОГ ТРАССЫ  ·  \(route.type.rings) К").font(.caption.bold()).foregroundStyle(Color.kxGreen)
            Text(KXFormat.money(bill.gross)).font(.largeTitle.bold())
            LabeledContent("Заказы \(paid.count) / \(route.factualOrders)", value: KXFormat.money(bill.base))
            LabeledContent("Пакеты", value: bags)
            LabeledContent("Километраж", value: distance)
            if bill.regionBonus > 0 { LabeledContent("Region", value: KXFormat.money(bill.regionBonus)) }
            LabeledContent("Чаевые", value: KXFormat.money(bill.tips))
            if paid.count < rows.count { Text("Отменено · \(rows.count - paid.count)").foregroundStyle(.orange) }
          }
        }
      }
      if rows.count != route.factualOrders {
        Text("В списке \(rows.count) заказов при норме \(route.factualOrders). Проверь ошибочные строки и план.")
          .font(.footnote).foregroundStyle(.orange)
      }
      KXSecondaryButton(title: "Изменить план", icon: "slider.horizontal.3", compact: true) { plan = true }
      if paid.isEmpty { Text("Все заказы отменены. Вернись к трассе и удали черновик.").foregroundStyle(.orange) }
    }
  }

  private var known: [TripDot] {
    let repeatedKeys = repeated
    return rows.enumerated().compactMap { i, row in
      guard let point = destination(row) else { return nil }
      let warning = flags(row).contains(where: \.warning)
      let color: Color = warning ? .orange : (repeatedKeys.contains(row.tripAddressKey) ? .cyan : .kxGreen)
      return TripDot(id: row.id, index: i, point: point, color: color)
    }
  }
  private var mapCaption: String {
    if finding { return "Ищем точки · \(known.count) / \(rows.count)" }
    if route.warehouse == .opatovice && route.warehouse.tripAddress == "Opatovice nad Labem" {
      return "Уточни адрес склада в «Метки адресов»."
    }
    if road != nil { return "Маршрут · OSRM · © OpenStreetMap" }
    if known.count < rows.count { return "Найдено точек · \(known.count) / \(rows.count). Проверь адреса." }
    return "Схема по прямой"
  }
  private var mapView: some View {
    let dots = known
    let warehouse = depot.map { [$0] } ?? []
    let path = road?.line ?? (warehouse + dots.map(\.point) + warehouse)
    return Map {
      if path.count >= 2 {
        MapPolyline(coordinates: path.map(\.coordinate))
          .stroke(Color.blue.opacity(0.85), style: StrokeStyle(lineWidth: 2.5, dash: road == nil ? [5, 5] : []))
      }
      if let depot {
        Annotation("Склад", coordinate: depot.coordinate) {
          Button { TripNavigator.open(route.warehouse.tripAddress, point: depot) { issue = $0 } } label: {
            KXWarehouseMarker()
          }
        }
      }
      if monitor, let fix = gps.fix { Marker("Я", systemImage: "location.fill", coordinate: fix.coordinate).tint(.blue) }
      ForEach(dots) { dot in
        Annotation("", coordinate: dot.point.coordinate) {
          Button {
            expanded = false
            if let order = rows.first(where: { $0.id == dot.id }) { detail = order }
          } label: {
            Text("\(dot.index + 1)").font(.caption.bold()).foregroundStyle(.black)
              .frame(width: 32, height: 32).background(dot.color, in: Circle())
              .overlay { Circle().stroke(Color.white, lineWidth: started && current == dot.index ? 4 : 1) }
          }
        }
      }
    }
    .mapControls { MapCompass(); MapScaleView() }
  }

  private func list(_ selected: TripFilter) { filter = selected; panel = .list }
  private func observeReturn(_ location: CLLocation?) {
    guard monitor, let location, let start = route.startedAt, location.timestamp >= start,
          location.horizontalAccuracy >= 0, location.horizontalAccuracy <= 120 else { return }
    if autoNext && manual != route.id.uuidString, let row = stop, !row.cancelled, let point = destination(row) {
      let list = rows
      let neighbor = list.indices.contains(current + 1) ? list[current + 1] : nil
      let next = neighbor.flatMap { $0.cancelled || $0.tripAddressKey == row.tripAddressKey ? nil : destination($0) }
      let update = motion.receive(location, key: row.id.uuidString + row.tripAddressKey, point: point, next: next)
      if let duration = update.duration {
        let identity = "kxVisit." + row.id.uuidString
        let query = FetchDescriptor<AppPreference>(predicate: #Predicate { $0.key == identity })
        if (try? context.fetchCount(query)) == 0 {
          transact { context.insert(AppPreference(key: identity, value: String(duration))) }
        }
      }
      if update.advance { choose(current + 1, automatic: true) }
    }
    guard let depot else { return }
    if route.warehouse == .opatovice && route.warehouse.tripAddress == "Opatovice nad Labem" { return }
    let distance = location.distance(from: depot.location)
    if distance - location.horizontalAccuracy > 800 { leftDepot = true }
    if leftDepot && distance + location.horizontalAccuracy < 300 { arrived = true }
  }

  @MainActor private func geocode() async {
    road = nil; depot = nil; finding = maps
    guard maps, !committed, route.deletedAt == nil, !route.confirmed else { return }
    defer { if !Task.isCancelled { finding = false } }
    let snapshot = rows
    let warehouse = route.warehouse.tripAddress
    let origin = try? await KXPoint.resolve(warehouse)
    guard !Task.isCancelled, maps, warehouse == route.warehouse.tripAddress else { return }
    depot = origin
    var cache: [String: KXPoint] = [:]
    for customer in snapshot {
      guard !Task.isCancelled, !committed, maps, route.deletedAt == nil, !route.confirmed else { return }
      let original = customer.address
      if let point = customer.tripCoordinate { cache[original] = point; continue }
      let found: KXPoint?
      if let cached = cache[original] { found = cached }
      else { found = try? await KXPoint.resolve(original) }
      guard !Task.isCancelled, !committed, maps, route.deletedAt == nil, !route.confirmed else { return }
      if let found, customer.address == original, customer.deletedAt == nil {
        customer.geocodedAddress = original
        customer.latitude = found.lat; customer.longitude = found.lon
        cache[original] = found
      }
    }
    guard let origin, !snapshot.isEmpty, cache.count == Set(snapshot.map(\.address)).count else { return }
    let path = [origin] + snapshot.compactMap { cache[$0.address] } + [origin]
    let shape = try? await TripRoad.shared.route(path)
    if !Task.isCancelled && maps { road = shape }
  }

  @MainActor private func loadHints() async {
    guard read, AddressMark.uid != nil else { common = [:]; return }
    let addresses = Set(rows.map(\.address))
    for address in addresses {
      guard !Task.isCancelled, !committed, read else { return }
      let hint = try? await TripHints.load(address)
      if let hint, !Task.isCancelled, read { common[address] = hint }
    }
  }

  private func transact(_ work: () throws -> Void) {
    guard !committed, !route.confirmed, route.deletedAt == nil else { return }
    do {
      issue = ""
      try work()
      if context.hasChanges { try context.save() }
    } catch { context.rollback(); issue = error.localizedDescription }
  }
  private func move(_ from: Int, _ delta: Int) {
    var ordered = rows
    let to = from + delta
    guard !started, ordered.indices.contains(from), ordered.indices.contains(to) else { return }
    transact {
      ordered.swapAt(from, to)
      for (i, row) in ordered.enumerated() { row.position = i + 1; row.photoOrder = i + 1 }
    }
  }
  private func choose(_ index: Int, automatic: Bool = false) {
    guard rows.indices.contains(index) else { return }
    if !automatic { manual = route.id.uuidString }
    transact { route.selectedStop = index }
  }
  private func todaysCustomers() throws -> [Customer] {
    let identity: UUID? = route.id
    let start = route.date.startOfDay
    let end = start.adding(days: 1)
    let query = FetchDescriptor<Customer>(predicate: #Predicate {
      $0.routeID == identity || ($0.date >= start && $0.date < end)
    })
    return try context.fetch(query)
  }
  private func depart() {
    transact {
      try TripLedger.start(route, shift: shift, all: todaysCustomers(), context: context)
    }
  }
  private func returned(openReview: Bool = true) {
    guard started else { return }
    transact { if route.returnedAt == nil { route.returnedAt = .now } }
    if openReview && issue.isEmpty { filter = .all; panel = .review }
  }
  private func complete() {
    guard !committed, let shift else { issue = "Смена недоступна."; return }
    do {
      try TripLedger.finish(route, shift: shift, all: todaysCustomers(), context: context)
      committed = true; gps.stop(); dismiss()
    } catch { context.rollback(); issue = error.localizedDescription }
  }
  private func removeDraft() {
    guard !committed, !route.confirmed, route.deletedAt == nil else { return }
    let related = all.filter { $0.routeID == route.id }
    do {
      audit(context, action: "TRIP_DISCARD", entityType: "Route", entityID: route.id.uuidString,
            details: "Черновик №\(route.sequence) удалён без начислений.")
      DataIntegrityService.softDeleteRoute(route, customers: related)
      try context.save()
      committed = true; gps.stop(); dismiss()
    } catch { context.rollback(); issue = error.localizedDescription }
  }
}

private struct TripDot: Identifiable {
  let id: UUID
  let index: Int
  let point: KXPoint
  let color: Color
}

struct TripOrderSummary: View {
  let row: Customer
  private var facts: String {
    if row.cancelled { return "Заказ отменён" }
    let bags = row.bags < 0 ? "?" : String(row.bags)
    let tips = row.tipsHellers.map(KXFormat.money) ?? "?"
    let floor = row.deliveryFloor.flatMap { $0.isEmpty ? nil : " · \($0)" } ?? ""
    return "Пакеты \(bags)\(floor) · Чаевые \(tips)"
  }
  var body: some View {
    VStack(alignment: .leading, spacing: 4) {
      HStack {
        Text(row.displayName.isEmpty ? "Добавить имя" : row.displayName).font(.headline)
        if let window = row.deliveryWindow, !window.isEmpty { Spacer(); Text(window).font(.caption) }
      }
      Text(facts).font(.subheadline.weight(.semibold)).foregroundStyle(row.cancelled ? Color.orange : Color.kxGreen)
      if row.isRohlikPoint == true { KXRohlikPointBadge() }
      Text(row.address).font(.subheadline)
      if let cargo = row.cargo, !cargo.isEmpty { Text("Карго · " + cargo).font(.caption).foregroundStyle(.secondary) }
      if !row.note.isEmpty { Text(row.note).font(.footnote).foregroundStyle(.secondary) }
    }
  }
}

struct ClosedTripsView: View {
  @Query(sort: \Route.date, order: .reverse) private var routes: [Route]
  @Query private var customers: [Customer]
  @Query private var shifts: [Shift]
  @State private var selected: Route?
  @State private var mileage: Route?
  @State private var term = ""
  var shiftID: UUID? = nil

  private var visible: [Route] {
    let existing = Set(shifts.filter { $0.deletedAt == nil }.map(\.id))
    let matched = Set(customers.filter {
      $0.deletedAt == nil && ($0.address + " " + $0.displayName + " " + ($0.cargo ?? "")).localizedCaseInsensitiveContains(term)
    }.compactMap(\.routeID))
    return routes.filter {
      $0.confirmed && $0.deletedAt == nil && existing.contains($0.shiftID) && (shiftID == nil || $0.shiftID == shiftID) &&
        (term.isEmpty || matched.contains($0.id) || KXFormat.shortDate($0.date).contains(term) || $0.warehouseRaw.localizedCaseInsensitiveContains(term))
    }
  }
  var body: some View {
    let groups = Dictionary(grouping: visible, by: { $0.date.startOfDay })
    let orders = Dictionary(grouping: customers.filter { $0.deletedAt == nil && !$0.cancelled }, by: \.routeID)
    ScrollView {
      LazyVStack(alignment: .leading, spacing: 12) {
        if groups.isEmpty { Text("После сверки и закрытия здесь появятся трассы.").foregroundStyle(.secondary) }
        ForEach(groups.keys.sorted(by: >), id: \.self) { date in
          let day = (groups[date] ?? []).sorted { $0.sequence > $1.sequence }
          Text(KXFormat.date(date)).font(.headline)
          daySummary(day)
          ForEach(day) { row in
            tripCard(row, customers: orders[row.id] ?? [])
          }
        }
      }.padding(16)
    }
    .background(Color.kxBackground)
    .navigationTitle("Закрытые трассы")
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton()
    .searchable(text: $term, prompt: "Дата, клиент, адрес или карго")
    .sheet(item: $selected) { row in RouteDetailSheet(route: row) }
    .sheet(item: $mileage) { row in TripPlanEditor(route: row, count: row.factualOrders) }
  }
  private func daySummary(_ day: [Route]) -> some View {
    let distances = day.compactMap(\.distanceKm)
    let km = distances.isEmpty ? "—" : KXFormat.number(distances.reduce(0, +))
    let rings = day.reduce(0) { $0 + $1.type.rings }
    return Text("Колец · \(rings)    \(km) км    Пробег · \(distances.count) / \(day.count)")
      .font(.footnote).foregroundStyle(.secondary)
  }
  private func tripCard(_ row: Route, customers: [Customer]) -> some View {
    let money = EarningsCalculator.route(row, customers: customers)
    return KXCard {
      VStack(alignment: .leading, spacing: 9) {
        Button { selected = row } label: {
          VStack(alignment: .leading, spacing: 9) {
            HStack {
              Text("\(row.type.rawValue) · \(row.warehouseRaw)").font(.headline)
              Spacer(); Text("№\(row.sequence)").foregroundStyle(.secondary)
            }
            Text(KXFormat.money(money.gross)).font(.title.bold()).foregroundStyle(Color.kxGreen)
            Text("Заказов \(row.factualOrders)  ·  Чаевые \(KXFormat.money(money.tips))").font(.subheadline)
            if let start = row.startedAt, let end = row.returnedAt ?? row.finishedAt {
              Text("\(KXFormat.time(start)) — \(KXFormat.time(end))").font(.caption).foregroundStyle(.secondary)
            }
          }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain)
        Button { mileage = row } label: {
          Label(row.distanceKm.map { KXFormat.number($0) + " км" } ?? "Добавить км", systemImage: "pencil")
        }
        .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true))
      }
    }
  }
}
