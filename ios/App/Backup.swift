import SwiftUI
import SwiftData
import CryptoKit
import CommonCrypto
import Security
import UniformTypeIdentifiers

// Keep the portable representation independent of SwiftData store files and OS versions.
private protocol KXStoredRow: Codable, Sendable {
  associatedtype Item: PersistentModel
  associatedtype Key: Hashable
  var identity: Key { get }
  static func identify(_ item: Item) -> Key
  func instantiate() -> Item
}

private struct BXShift: KXStoredRow {
  let simple: Bool
  let queuedAt: Date?
  let rampAt: Date?
  let id: UUID
  let date: Date
  let warehouseRaw: String
  let statusRaw: String
  let plannedRings: Int
  let startedAt: Date?
  let endedAt: Date?
  let morningOdometer: Double?
  let queueOdometer: Double?
  let closingOdometer: Double?
  let closeReason: String
  let note: String
  let sourceRaw: String?
  let deletedAt: Date?
  var identity: UUID { id }
  static func identify(_ item: Shift) -> UUID { item.id }
  init(_ item: Shift) {
    simple = item.simple
    queuedAt = item.queuedAt
    rampAt = item.rampAt
    id = item.id
    date = item.date
    warehouseRaw = item.warehouseRaw
    statusRaw = item.statusRaw
    plannedRings = item.plannedRings
    startedAt = item.startedAt
    endedAt = item.endedAt
    morningOdometer = item.morningOdometer
    queueOdometer = item.queueOdometer
    closingOdometer = item.closingOdometer
    closeReason = item.closeReason
    note = item.note
    sourceRaw = item.sourceRaw
    deletedAt = item.deletedAt
  }
  func instantiate() -> Shift {
    let item = Shift(id: id)
    item.simple = simple
    item.queuedAt = queuedAt
    item.rampAt = rampAt
    item.date = date
    item.warehouseRaw = warehouseRaw
    item.statusRaw = statusRaw
    item.plannedRings = plannedRings
    item.startedAt = startedAt
    item.endedAt = endedAt
    item.morningOdometer = morningOdometer
    item.queueOdometer = queueOdometer
    item.closingOdometer = closingOdometer
    item.closeReason = closeReason
    item.note = note
    item.sourceRaw = sourceRaw
    item.deletedAt = deletedAt
    return item
  }
}

private struct BXRoute: KXStoredRow {
  let selectedStop: Int
  let returnedAt: Date?
  let queuedAt: Date?
  let rampAt: Date?
  let id: UUID
  let shiftID: UUID
  let date: Date
  let sequence: Int
  let typeRaw: String
  let warehouseRaw: String
  let factualOrders: Int
  let distanceKm: Double?
  let externalRouteID: String?
  let startedAt: Date?
  let finishedAt: Date?
  let confirmed: Bool
  let sourceRaw: String?
  let note: String
  let deletedAt: Date?
  var identity: UUID { id }
  static func identify(_ item: Route) -> UUID { item.id }
  init(_ item: Route) {
    selectedStop = item.selectedStop
    returnedAt = item.returnedAt
    queuedAt = item.queuedAt
    rampAt = item.rampAt
    id = item.id
    shiftID = item.shiftID
    date = item.date
    sequence = item.sequence
    typeRaw = item.typeRaw
    warehouseRaw = item.warehouseRaw
    factualOrders = item.factualOrders
    distanceKm = item.distanceKm
    externalRouteID = item.externalRouteID
    startedAt = item.startedAt
    finishedAt = item.finishedAt
    confirmed = item.confirmed
    sourceRaw = item.sourceRaw
    note = item.note
    deletedAt = item.deletedAt
  }
  func instantiate() -> Route {
    let item = Route(id: id, shiftID: shiftID, sequence: sequence, type: .ot)
    item.selectedStop = selectedStop
    item.returnedAt = returnedAt
    item.queuedAt = queuedAt
    item.rampAt = rampAt
    item.date = date
    item.typeRaw = typeRaw
    item.warehouseRaw = warehouseRaw
    item.factualOrders = factualOrders
    item.distanceKm = distanceKm
    item.externalRouteID = externalRouteID
    item.startedAt = startedAt
    item.finishedAt = finishedAt
    item.confirmed = confirmed
    item.sourceRaw = sourceRaw
    item.note = note
    item.deletedAt = deletedAt
    return item
  }
}

private struct BXCustomer: KXStoredRow {
  let deliveredAt: Date?
  let isRohlikPoint: Bool?
  let historyCheckedAt: Date?
  let cargo: String?
  let deliveryWindow: String?
  let deliveryFloor: String?
  let latitude: Double?
  let longitude: Double?
  let geocodedAddress: String?
  let cancelled: Bool
  let id: UUID
  let routeID: UUID?
  let date: Date
  let routeSequence: Int
  let routeTypeRaw: String
  let position: Int
  let photoOrder: Int
  let firstName: String
  let lastName: String
  let address: String
  let normalizedAddress: String?
  let addressVerified: Bool
  let bags: Int
  let tipsHellers: Int64?
  let sourceRaw: String?
  let note: String
  let deletedAt: Date?
  var identity: UUID { id }
  static func identify(_ item: Customer) -> UUID { item.id }
  init(_ item: Customer) {
    deliveredAt = item.deliveredAt
    isRohlikPoint = item.isRohlikPoint
    historyCheckedAt = item.historyCheckedAt
    cargo = item.cargo
    deliveryWindow = item.deliveryWindow
    deliveryFloor = item.deliveryFloor
    latitude = item.latitude
    longitude = item.longitude
    geocodedAddress = item.geocodedAddress
    cancelled = item.cancelled
    id = item.id
    routeID = item.routeID
    date = item.date
    routeSequence = item.routeSequence
    routeTypeRaw = item.routeTypeRaw
    position = item.position
    photoOrder = item.photoOrder
    firstName = item.firstName
    lastName = item.lastName
    address = item.address
    normalizedAddress = item.normalizedAddress
    addressVerified = item.addressVerified
    bags = item.bags
    tipsHellers = item.tipsHellers
    sourceRaw = item.sourceRaw
    note = item.note
    deletedAt = item.deletedAt
  }
  func instantiate() -> Customer {
    let item = Customer(id: id, firstName: firstName, address: address)
    item.deliveredAt = deliveredAt
    item.isRohlikPoint = isRohlikPoint
    item.historyCheckedAt = historyCheckedAt
    item.cargo = cargo
    item.deliveryWindow = deliveryWindow
    item.deliveryFloor = deliveryFloor
    item.latitude = latitude
    item.longitude = longitude
    item.geocodedAddress = geocodedAddress
    item.cancelled = cancelled
    item.routeID = routeID
    item.date = date
    item.routeSequence = routeSequence
    item.routeTypeRaw = routeTypeRaw
    item.position = position
    item.photoOrder = photoOrder
    item.lastName = lastName
    item.normalizedAddress = normalizedAddress
    item.addressVerified = addressVerified
    item.bags = bags
    item.tipsHellers = tipsHellers
    item.sourceRaw = sourceRaw
    item.note = note
    item.deletedAt = deletedAt
    return item
  }
}

private struct BXCalendarPlan: KXStoredRow {
  let id: UUID
  let date: Date
  let warehouseRaw: String
  let startMinutes: Int
  let plannedRings: Int
  let sourceRaw: String?
  let confidence: Double?
  let note: String
  let deletedAt: Date?
  var identity: UUID { id }
  static func identify(_ item: CalendarPlan) -> UUID { item.id }
  init(_ item: CalendarPlan) {
    id = item.id
    date = item.date
    warehouseRaw = item.warehouseRaw
    startMinutes = item.startMinutes
    plannedRings = item.plannedRings
    sourceRaw = item.sourceRaw
    confidence = item.confidence
    note = item.note
    deletedAt = item.deletedAt
  }
  func instantiate() -> CalendarPlan {
    let item = CalendarPlan(id: id, date: date, warehouse: .liboc, startMinutes: startMinutes, plannedRings: plannedRings)
    item.warehouseRaw = warehouseRaw
    item.sourceRaw = sourceRaw
    item.confidence = confidence
    item.note = note
    item.deletedAt = deletedAt
    return item
  }
}

private struct BXFinancialEntry: KXStoredRow {
  let id: UUID
  let date: Date
  let kindRaw: String
  let amountHellers: Int64
  let note: String
  let source: String
  let linkedRouteID: UUID?
  let deletedAt: Date?
  var identity: UUID { id }
  static func identify(_ item: FinancialEntry) -> UUID { item.id }
  init(_ item: FinancialEntry) {
    id = item.id
    date = item.date
    kindRaw = item.kindRaw
    amountHellers = item.amountHellers
    note = item.note
    source = item.source
    linkedRouteID = item.linkedRouteID
    deletedAt = item.deletedAt
  }
  func instantiate() -> FinancialEntry {
    let item = FinancialEntry(id: id, kind: .bonus, amountHellers: amountHellers)
    item.date = date
    item.kindRaw = kindRaw
    item.note = note
    item.source = source
    item.linkedRouteID = linkedRouteID
    item.deletedAt = deletedAt
    return item
  }
}

private struct BXFuelEntry: KXStoredRow {
  let id: UUID
  let date: Date
  let amountHellers: Int64
  let liters: Double
  let distanceKm: Double
  let odometer: Double?
  let kindRaw: String?
  let note: String
  let deletedAt: Date?
  var identity: UUID { id }
  static func identify(_ item: FuelEntry) -> UUID { item.id }
  init(_ item: FuelEntry) {
    id = item.id
    date = item.date
    amountHellers = item.amountHellers
    liters = item.liters
    distanceKm = item.distanceKm
    odometer = item.odometer
    kindRaw = item.kindRaw
    note = item.note
    deletedAt = item.deletedAt
  }
  func instantiate() -> FuelEntry {
    let item = FuelEntry(id: id)
    item.date = date
    item.amountHellers = amountHellers
    item.liters = liters
    item.distanceKm = distanceKm
    item.odometer = odometer
    item.kindRaw = kindRaw
    item.note = note
    item.deletedAt = deletedAt
    return item
  }
}

private struct BXAdvanceEntry: KXStoredRow {
  let id: UUID
  let date: Date
  let amountHellers: Int64
  let note: String
  let deletedAt: Date?
  var identity: UUID { id }
  static func identify(_ item: AdvanceEntry) -> UUID { item.id }
  init(_ item: AdvanceEntry) {
    id = item.id
    date = item.date
    amountHellers = item.amountHellers
    note = item.note
    deletedAt = item.deletedAt
  }
  func instantiate() -> AdvanceEntry {
    let item = AdvanceEntry(id: id, amountHellers: amountHellers)
    item.date = date
    item.note = note
    item.deletedAt = deletedAt
    return item
  }
}

private struct BXSalaryPayment: KXStoredRow {
  let id: UUID
  let receivedDate: Date
  let amountHellers: Int64
  let periodStart: Date
  let periodEnd: Date
  let note: String
  let deletedAt: Date?
  var identity: UUID { id }
  static func identify(_ item: SalaryPayment) -> UUID { item.id }
  init(_ item: SalaryPayment) {
    id = item.id
    receivedDate = item.receivedDate
    amountHellers = item.amountHellers
    periodStart = item.periodStart
    periodEnd = item.periodEnd
    note = item.note
    deletedAt = item.deletedAt
  }
  func instantiate() -> SalaryPayment {
    let item = SalaryPayment(id: id, amountHellers: amountHellers, periodStart: periodStart, periodEnd: periodEnd)
    item.receivedDate = receivedDate
    item.note = note
    item.deletedAt = deletedAt
    return item
  }
}

private struct BXGoal: KXStoredRow {
  let id: UUID
  let month: String
  let targetOrders: Int
  let targetHellers: Int64
  let deletedAt: Date?
  var identity: UUID { id }
  static func identify(_ item: Goal) -> UUID { item.id }
  init(_ item: Goal) {
    id = item.id
    month = item.month
    targetOrders = item.targetOrders
    targetHellers = item.targetHellers
    deletedAt = item.deletedAt
  }
  func instantiate() -> Goal {
    let item = Goal(id: id, month: month, targetOrders: targetOrders)
    item.targetHellers = targetHellers
    item.deletedAt = deletedAt
    return item
  }
}

private struct BXStatisticsSnapshot: KXStoredRow {
  let id: UUID
  let capturedAt: Date
  let cumulativeOrders: Int
  let cumulativeTipsHellers: Int64?
  let deltaOrders: Int
  let rawText: String
  var identity: UUID { id }
  static func identify(_ item: StatisticsSnapshot) -> UUID { item.id }
  init(_ item: StatisticsSnapshot) {
    id = item.id
    capturedAt = item.capturedAt
    cumulativeOrders = item.cumulativeOrders
    cumulativeTipsHellers = item.cumulativeTipsHellers
    deltaOrders = item.deltaOrders
    rawText = item.rawText
  }
  func instantiate() -> StatisticsSnapshot {
    let item = StatisticsSnapshot(id: id, cumulativeOrders: cumulativeOrders, deltaOrders: deltaOrders, rawText: rawText)
    item.capturedAt = capturedAt
    item.cumulativeTipsHellers = cumulativeTipsHellers
    return item
  }
}

private struct BXAuditEntry: KXStoredRow {
  let id: UUID
  let createdAt: Date
  let action: String
  let entityType: String
  let entityID: String
  let details: String
  var identity: UUID { id }
  static func identify(_ item: AuditEntry) -> UUID { item.id }
  init(_ item: AuditEntry) {
    id = item.id
    createdAt = item.createdAt
    action = item.action
    entityType = item.entityType
    entityID = item.entityID
    details = item.details
  }
  func instantiate() -> AuditEntry {
    let item = AuditEntry(id: id, action: action, entityType: entityType, entityID: entityID, details: details)
    item.createdAt = createdAt
    return item
  }
}

private struct BXAppPreference: KXStoredRow {
  let key: String
  let value: String
  var identity: String { key }
  static func identify(_ item: AppPreference) -> String { item.key }
  init(_ item: AppPreference) {
    key = item.key
    value = item.value
  }
  func instantiate() -> AppPreference {
    let item = AppPreference(key: key, value: value)
    return item
  }
}

private struct BXAddressMark: KXStoredRow {
  let key: String
  let address: String
  let labels: [String]
  let note: String
  let pins: Data?
  var identity: String { key }
  static func identify(_ item: AddressMark) -> String { item.key }
  init(_ item: AddressMark) {
    key = item.key
    address = item.address
    labels = item.labels
    note = item.note
    pins = item.pins
  }
  func instantiate() -> AddressMark {
    let item = AddressMark(key: key, address: address)
    item.labels = labels
    item.note = note
    item.pins = pins
    return item
  }
}

private struct BXPortalReading: KXStoredRow {
  let id: UUID
  let through: Date
  let capturedAt: Date
  let values: [String: String]
  let moneyConfirmed: Bool
  var identity: UUID { id }
  static func identify(_ item: PortalReading) -> UUID { item.id }
  init(_ item: PortalReading) {
    id = item.id
    through = item.through
    capturedAt = item.capturedAt
    values = item.values
    moneyConfirmed = item.moneyConfirmed
  }
  func instantiate() -> PortalReading {
    let item = PortalReading(id: id, through: through, capturedAt: capturedAt, values: values, moneyConfirmed: moneyConfirmed)
    item.through = through
    return item
  }
}

private struct KXArchive: Codable, Sendable {
  let version: Int
  let created: Date
  let settings: [String: String]
  let scope: String
  let shifts: [BXShift]
  let routes: [BXRoute]
  let customers: [BXCustomer]
  let plans: [BXCalendarPlan]
  let financial: [BXFinancialEntry]
  let fuel: [BXFuelEntry]
  let advances: [BXAdvanceEntry]
  let salary: [BXSalaryPayment]
  let goals: [BXGoal]
  let snapshots: [BXStatisticsSnapshot]
  let journal: [BXAuditEntry]
  let preferences: [BXAppPreference]
  let marks: [BXAddressMark]
  let portal: [BXPortalReading]

  var count: Int {
    var total = 0
    total += shifts.count
    total += routes.count
    total += customers.count
    total += plans.count
    total += financial.count
    total += fuel.count
    total += advances.count
    total += salary.count
    total += goals.count
    total += snapshots.count
    total += journal.count
    total += preferences.count
    total += marks.count
    total += portal.count
    return total
  }

  @MainActor init(context: ModelContext) throws {
    version = 1
    created = Date()
    settings = ArchiveSettings.capture()
    let owner = AddressMark.scope
    scope = owner
    shifts = try context.fetch(FetchDescriptor<Shift>()).map(BXShift.init)
    routes = try context.fetch(FetchDescriptor<Route>()).map(BXRoute.init)
    customers = try context.fetch(FetchDescriptor<Customer>()).map(BXCustomer.init)
    plans = try context.fetch(FetchDescriptor<CalendarPlan>()).map(BXCalendarPlan.init)
    financial = try context.fetch(FetchDescriptor<FinancialEntry>()).map(BXFinancialEntry.init)
    fuel = try context.fetch(FetchDescriptor<FuelEntry>()).map(BXFuelEntry.init)
    advances = try context.fetch(FetchDescriptor<AdvanceEntry>()).map(BXAdvanceEntry.init)
    salary = try context.fetch(FetchDescriptor<SalaryPayment>()).map(BXSalaryPayment.init)
    goals = try context.fetch(FetchDescriptor<Goal>()).map(BXGoal.init)
    snapshots = try context.fetch(FetchDescriptor<StatisticsSnapshot>()).map(BXStatisticsSnapshot.init)
    journal = try context.fetch(FetchDescriptor<AuditEntry>()).map(BXAuditEntry.init)
    preferences = try context.fetch(FetchDescriptor<AppPreference>()).map(BXAppPreference.init)
    marks = try context.fetch(FetchDescriptor<AddressMark>()).filter { $0.key.hasPrefix(owner) }.map(BXAddressMark.init)
    portal = try context.fetch(FetchDescriptor<PortalReading>()).map(BXPortalReading.init)
  }

  @MainActor func merge(_ context: ModelContext, commit: Bool) throws -> Int {
    try validate(context)
    var added = 0
    func append<Row: KXStoredRow>(_ rows: [Row]) throws {
      let existing = Set(try context.fetch(FetchDescriptor<Row.Item>()).map(Row.identify))
      var seen = Set<Row.Key>()
      for row in rows {
        guard seen.insert(row.identity).inserted else { throw ArchiveError.corrupt }
        if existing.contains(row.identity) { continue }
        added += 1
        if commit { context.insert(row.instantiate()) }
      }
    }
    try append(shifts)
    try append(routes)
    try append(customers)
    try append(plans)
    try append(financial)
    try append(fuel)
    try append(advances)
    try append(salary)
    try append(goals)
    try append(snapshots)
    try append(journal)
    try append(preferences)
    try append(marks)
    try append(portal)
    return added
  }

  @MainActor private func validate(_ context: ModelContext) throws {
    guard version == 1, count <= 400_000 else { throw ArchiveError.corrupt }
    guard scope == AddressMark.scope else { throw ArchiveError.account }
    let oldShifts = try context.fetch(FetchDescriptor<Shift>())
    let oldRoutes = try context.fetch(FetchDescriptor<Route>())
    let shiftIDs = Set(oldShifts.map(\.id))
    let routeIDs = Set(oldRoutes.map(\.id))
    let availableShifts = shiftIDs.union(shifts.map(\.id))
    let availableRoutes = routeIDs.union(routes.map(\.id))
    var active = Set(oldShifts.filter { $0.deletedAt == nil && $0.status == .active }.map(\.id))
    var drafts = Set(oldRoutes.filter { $0.deletedAt == nil && !$0.confirmed }.map(\.shiftID))
    for row in shifts {
      guard (0...1000).contains(row.plannedRings), ShiftStatus(rawValue: row.statusRaw) != nil,
            Warehouse(rawValue: row.warehouseRaw) != nil else { throw ArchiveError.corrupt }
      if !shiftIDs.contains(row.id), row.deletedAt == nil, row.statusRaw == ShiftStatus.active.rawValue {
        active.insert(row.id)
      }
    }
    guard active.count <= 1 else { throw ArchiveError.active }
    for row in routes {
      guard availableShifts.contains(row.shiftID), (0...10_000).contains(row.factualOrders),
            (-1...100_000).contains(row.sequence), (0...10_000).contains(row.selectedStop),
            RouteType(rawValue: row.typeRaw) != nil, Warehouse(rawValue: row.warehouseRaw) != nil
      else { throw ArchiveError.corrupt }
      if !routeIDs.contains(row.id), !row.confirmed, row.deletedAt == nil {
        guard active.contains(row.shiftID), drafts.insert(row.shiftID).inserted else { throw ArchiveError.active }
      }
    }
    for row in customers {
      if let id = row.routeID, !availableRoutes.contains(id) { throw ArchiveError.corrupt }
      guard (-1...9999).contains(row.bags), (0...9_999_999_999).contains(row.tipsHellers ?? 0),
            (-90...90).contains(row.latitude ?? 0), (-180...180).contains(row.longitude ?? 0)
      else { throw ArchiveError.corrupt }
    }
    for row in marks {
      guard row.key == scope + AddressMark.hashFor(row.address) else { throw ArchiveError.corrupt }
      if let data = row.pins {
        let pins = try JSONDecoder().decode([KXPin].self, from: data)
        guard pins.allSatisfy({ $0.point.valid }) else { throw ArchiveError.corrupt }
      }
    }
    let money: ClosedRange<Int64> = -1_000_000_000_000...1_000_000_000_000
    guard financial.allSatisfy({ money.contains($0.amountHellers) }),
          fuel.allSatisfy({ money.contains($0.amountHellers) }),
          advances.allSatisfy({ money.contains($0.amountHellers) }),
          salary.allSatisfy({ money.contains($0.amountHellers) }),
          goals.allSatisfy({ money.contains($0.targetHellers) && (0...100_000_000).contains($0.targetOrders) }),
          plans.allSatisfy({ (0...1440).contains($0.startMinutes) && (0...1_000).contains($0.plannedRings) })
    else { throw ArchiveError.corrupt }
  }
}

private enum ArchiveSettings {
  static let numbers = ["kxWeekdayRateHellers", "kxWeekendRateHellers", "kxRegionBonusHellers"]
  static let strings = ["kxDefaultWarehouse", "kxMapProvider", "kxOpatoviceDepot"]
  static let toggles = ["kxReminders", "kxSimple", "kxRouteMaps", "kxReadShared", "kxTripArrival", "kxTripAutoNext", "kxHumor", "kxCrowd", "kxSplash"]

  static func capture() -> [String: String] {
    var values: [String: String] = [:]
    let defaults = UserDefaults.standard
    for key in numbers + strings + toggles where defaults.object(forKey: key) != nil {
      if toggles.contains(key) { values[key] = defaults.bool(forKey: key) ? "1" : "0" }
      else { values[key] = defaults.string(forKey: key) }
    }
    if let history = defaults.data(forKey: KXRate.key) { values[KXRate.key] = history.base64EncodedString() }
    return values
  }
  static func restoreMissing(_ values: [String: String]) {
    let defaults = UserDefaults.standard
    for (key, value) in values where defaults.object(forKey: key) == nil {
      if key == KXRate.key, let data = Data(base64Encoded: value),
         let history = try? JSONDecoder().decode([KXRate].self, from: data),
         history.allSatisfy({ row in [row.weekday, row.weekend, row.region].allSatisfy { (0...1_000_000_000).contains($0) } }) {
        defaults.set(data, forKey: key)
      } else if numbers.contains(key), let rate = Int(value), (0...1_000_000_000).contains(rate) {
        defaults.set(rate, forKey: key)
      } else if strings.contains(key), value.count <= 300 {
        defaults.set(value, forKey: key)
      } else if toggles.contains(key) { defaults.set(value == "1", forKey: key) }
    }
  }
}

private enum ArchiveError: LocalizedError {
  case account, active, corrupt, password, key, size, changed
  var errorDescription: String? {
    switch self {
    case .account: return "Этот архив создан в другом профиле. Открой тот же профиль в KurierX."
    case .active: return "При восстановлении появится конфликт активных смен или незакрытых трасс. Сначала заверши текущую смену."
    case .corrupt: return "Архив повреждён или создан в другом формате. Выбери копию KurierX для iOS."
    case .password: return "Пароль не подходит или данные архива повреждены."
    case .key: return "Защищённое хранилище ключей недоступно. Разблокируй iPhone и повтори."
    case .size: return "Архив превышает лимит в 64 МБ."
    case .changed: return "Данные успели измениться. Открой копию заново и проверь итог."
    }
  }
}

private struct KXBackupFile: FileDocument {
  static var readableContentTypes: [UTType] { [.data] }
  let bytes: Data
  init(_ bytes: Data) { self.bytes = bytes }
  init(configuration: ReadConfiguration) throws {
    guard let bytes = configuration.file.regularFileContents else { throw ArchiveError.corrupt }
    self.bytes = bytes
  }
  func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
    FileWrapper(regularFileWithContents: bytes)
  }
}

/// Version 1 fixes the KDF parameters. Header and salt are authenticated with the ciphertext.
private enum KXArchiveCodec {
  static let signature = Data("KXIOS01\n".utf8)
  static let maximum = 64 * 1024 * 1024

  static func random(_ length: Int) throws -> Data {
    var bytes = [UInt8](repeating: 0, count: length)
    guard SecRandomCopyBytes(kSecRandomDefault, length, &bytes) == errSecSuccess else { throw ArchiveError.key }
    return Data(bytes)
  }
  static func derive(_ password: String, salt: Data) throws -> SymmetricKey {
    let encoded = password.precomposedStringWithCanonicalMapping
    guard !encoded.isEmpty, encoded.utf8.count <= 4096 else { throw ArchiveError.password }
    let seed = [UInt8](salt)
    var output = [UInt8](repeating: 0, count: 32)
    defer { _ = output.withUnsafeMutableBytes { $0.initializeMemory(as: UInt8.self, repeating: 0) } }
    let status = encoded.withCString { text in
      CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), text, encoded.utf8.count,
                            seed, seed.count, CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256),
                            600_000, &output, 32)
    }
    guard status == kCCSuccess else { throw ArchiveError.key }
    return SymmetricKey(data: Data(output))
  }
  static func encode(_ archive: KXArchive, password: String) throws -> Data {
    let salt = try random(16)
    let header = signature + salt
    let key = try derive(password, salt: salt)
    let data = try JSONEncoder().encode(archive)
    guard data.count + header.count + 28 <= maximum else { throw ArchiveError.size }
    let box = try AES.GCM.seal(data, using: key, authenticating: header)
    guard let combined = box.combined else { throw ArchiveError.key }
    return header + combined
  }
  static func read(_ url: URL, password: String) throws -> KXArchive {
    let access = url.startAccessingSecurityScopedResource()
    defer { if access { url.stopAccessingSecurityScopedResource() } }
    let handle = try FileHandle(forReadingFrom: url)
    defer { try? handle.close() }
    guard try handle.seekToEnd() <= UInt64(maximum) else { throw ArchiveError.size }
    try handle.seek(toOffset: 0)
    guard let data = try handle.read(upToCount: maximum + 1), data.count <= maximum,
          data.count > signature.count + 16 + 28, data.starts(with: signature)
    else { throw ArchiveError.corrupt }
    let header = Data(data.prefix(signature.count + 16))
    let key = try derive(password, salt: Data(header.suffix(16)))
    let payload: Data
    do {
      let box = try AES.GCM.SealedBox(combined: Data(data.dropFirst(header.count)))
      payload = try AES.GCM.open(box, using: key, authenticating: header)
    } catch { throw ArchiveError.password }
    do { return try JSONDecoder().decode(KXArchive.self, from: payload) }
    catch { throw ArchiveError.corrupt }
  }
}

@MainActor
enum KXAutoBackup {
  private static var writing = false
  private static func folder(_ owner: String) throws -> URL {
    let root = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                           appropriateFor: nil, create: true)
    var path = root.appendingPathComponent("Daily-" + String(owner.prefix(64)), isDirectory: true)
    try FileManager.default.createDirectory(at: path, withIntermediateDirectories: true)
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    try path.setResourceValues(values)
    return path
  }
  static func entries() -> [URL] {
    guard let path = try? folder(AddressMark.scope) else { return [] }
    let files = (try? FileManager.default.contentsOfDirectory(at: path, includingPropertiesForKeys: nil)) ?? []
    return files.filter { $0.pathExtension == "kxlocal" }.sorted { $0.lastPathComponent > $1.lastPathComponent }
  }
  static func password(create: Bool) throws -> String {
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrService as String: "KurierX.local-archive.v1",
      kSecAttrAccount as String: AddressMark.scope
    ]
    var read = query
    read[kSecReturnData as String] = true
    read[kSecMatchLimit as String] = kSecMatchLimitOne
    var value: CFTypeRef?
    let status = SecItemCopyMatching(read as CFDictionary, &value)
    if status == errSecSuccess, let bytes = value as? Data { return bytes.base64EncodedString() }
    guard status == errSecItemNotFound && create else { throw ArchiveError.key }
    let key = try KXArchiveCodec.random(32)
    var insert = query
    insert[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
    insert[kSecValueData as String] = key
    guard SecItemAdd(insert as CFDictionary, nil) == errSecSuccess else { throw ArchiveError.key }
    return key.base64EncodedString()
  }

  static func daily(_ context: ModelContext) async {
    guard UserDefaults.standard.bool(forKey: "kxDailyBackups"), !writing else { return }
    writing = true
    defer { writing = false }
    let owner = AddressMark.scope
    let messageKey = "kxBackupStatus" + owner
    do {
      let formatter = DateFormatter()
      formatter.locale = Locale(identifier: "en_US_POSIX")
      formatter.dateFormat = "yyyy-MM-dd"
      let name = formatter.string(from: Date()) + ".kxlocal"
      let target = try folder(owner).appendingPathComponent(name)
      guard !FileManager.default.fileExists(atPath: target.path) else { return }
      let archive = try KXArchive(context: context)
      guard archive.count > 0 else { return }
      let secret = try password(create: true)
      let data = try await Task.detached(priority: .utility) {
        try KXArchiveCodec.encode(archive, password: secret)
      }.value
      guard owner == AddressMark.scope, UserDefaults.standard.bool(forKey: "kxDailyBackups") else { return }
      try data.write(to: target, options: [.atomic, .completeFileProtection])
      for expired in entries().dropFirst(7) { try FileManager.default.removeItem(at: expired) }
      UserDefaults.standard.removeObject(forKey: messageKey)
    } catch { UserDefaults.standard.set("Последняя автокопия не создана. " + error.localizedDescription, forKey: messageKey) }
  }
}

struct BackupView: View {
  @Environment(\.modelContext) private var context
  @AppStorage("kxDailyBackups") private var automatic = false
  @State private var password = ""
  @State private var confirmation = ""
  @State private var writing = true
  @State private var busy = false
  @State private var exporting = false
  @State private var importing = false
  @State private var document: KXBackupFile?
  @State private var pending: KXArchive?
  @State private var previewCount = 0
  @State private var settings = true
  @State private var confirm = false
  @State private var message = ""
  @State private var daily: [URL] = []
  @State private var localMessage = ""
  @State private var filename = ""

  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 16) {
        Text("Копия KurierX для iOS включает смены, заказы, календарь, финансы, историю портала и личные метки. Для восстановления нужен тот же профиль.")
          .font(.subheadline).foregroundStyle(.secondary)
        if busy { ProgressView("Обрабатываю архив…") }
        if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(.orange) }
        if let archive = pending { preview(archive) }
        else { portable; local }
      }.padding(16).disabled(busy)
    }
    .navigationTitle("Резервные копии")
    .navigationBarTitleDisplayMode(.inline)
    .kxPageBackground()
    .kxBackButton()
    .kxKeyboardDismissal()
    .onAppear { reload() }
    .fileExporter(isPresented: $exporting, document: document, contentType: .data, defaultFilename: filename) { result in
      document = nil
      switch result {
      case .success: message = "Копия сохранена. Держи пароль отдельно от файла."
      case .failure(let error): message = error.localizedDescription
      }
    }
    .fileImporter(isPresented: $importing, allowedContentTypes: [.data]) { result in
      switch result {
      case .success(let url): open(url, password: password)
      case .failure(let error): message = error.localizedDescription
      }
    }
    .alert("Добавить \(previewCount) записей?", isPresented: $confirm) {
      Button("Восстановить") { restore() }
      Button("Назад", role: .cancel) {}
    } message: { Text("При совпадении идентификаторов останутся текущие данные iPhone.") }
  }

  private var portable: some View {
    KXCard {
      VStack(alignment: .leading, spacing: 12) {
        Picker("Архив", selection: $writing) {
          Text("Создать").tag(true)
          Text("Восстановить").tag(false)
        }.pickerStyle(.segmented)
        SecureField("Пароль архива", text: $password)
          .textContentType(writing ? .newPassword : .password).textFieldStyle(.roundedBorder)
        if writing {
          SecureField("Повтори пароль", text: $confirmation).textContentType(.newPassword).textFieldStyle(.roundedBorder)
          Text("Не менее 10 символов. Забытый пароль восстановить нельзя.").font(.caption).foregroundStyle(.secondary)
          KXPrimaryButton(title: "Создать копию", icon: "lock.shield", disabled: password.count < 10 || confirmation != password) {
            create()
          }
        } else {
          Text("Выбери файл .kxbackup и проверь состав копии. Импорт потребуется подтвердить.").font(.caption).foregroundStyle(.secondary)
          KXPrimaryButton(title: "Выбрать файл", icon: "folder", disabled: password.isEmpty) { importing = true }
        }
        Text("PIN-код, Face ID, сессия входа и несохранённые кадры сканера в архив не входят.")
          .font(.caption).foregroundStyle(.secondary)
      }
    }
  }

  private var local: some View {
    KXCard {
      VStack(alignment: .leading, spacing: 12) {
        Toggle("Копия при первом запуске за день", isOn: $automatic).font(.headline)
          .onChange(of: automatic) { _, enabled in
            if enabled { Task { await KXAutoBackup.daily(context); reload() } }
          }
        Text("До 7 последних копий хранятся на этом iPhone. Для переноса на другое устройство создай копию с паролем.")
          .font(.caption).foregroundStyle(.secondary)
        if !localMessage.isEmpty { Text(localMessage).font(.caption).foregroundStyle(.orange) }
        ForEach(daily, id: \.self) { url in
          Button {
            do { open(url, password: try KXAutoBackup.password(create: false)) }
            catch { message = error.localizedDescription }
          } label: {
            Label(url.deletingPathExtension().lastPathComponent, systemImage: "clock.arrow.circlepath")
          }
          .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true))
        }
      }
    }
  }

  private func preview(_ archive: KXArchive) -> some View {
    KXCard {
      VStack(alignment: .leading, spacing: 12) {
        Text("Копия от " + KXFormat.shortDate(archive.created) + " · " + KXFormat.time(archive.created)).font(.headline)
        LabeledContent("Смены", value: String(archive.shifts.count))
        LabeledContent("Трассы", value: String(archive.routes.count))
        LabeledContent("Заказы", value: String(archive.customers.count))
        LabeledContent("Календарь", value: String(archive.plans.count))
        LabeledContent("Личные адреса", value: String(archive.marks.count))
        LabeledContent("Записей в архиве", value: String(archive.count))
        Divider()
        LabeledContent("Добавится", value: String(previewCount)).font(.headline)
        LabeledContent("Уже есть", value: String(archive.count - previewCount))
        Toggle("Добавить отсутствующие настройки и ставки", isOn: $settings)
        KXPrimaryButton(title: "Восстановить", disabled: previewCount == 0 && !settings) { confirm = true }
        KXSecondaryButton(title: "Отмена", icon: "xmark") { pending = nil; message = "" }
      }
    }
  }

  private func reload() {
    daily = KXAutoBackup.entries()
    localMessage = UserDefaults.standard.string(forKey: "kxBackupStatus" + AddressMark.scope) ?? ""
  }
  private func create() {
    guard !busy && password == confirmation && password.count >= 10 else { return }
    busy = true; message = ""
    let secret = password
    Task { @MainActor in
      defer { busy = false }
      do {
        let archive = try KXArchive(context: context)
        let bytes = try await Task.detached(priority: .userInitiated) {
          try KXArchiveCodec.encode(archive, password: secret)
        }.value
        guard archive.scope == AddressMark.scope else { throw ArchiveError.account }
        filename = "KurierX-" + KXFormat.shortDate(archive.created) + "-" + String(UUID().uuidString.prefix(6)) + ".kxbackup"
        document = KXBackupFile(bytes)
        password = ""; confirmation = ""; exporting = true
      } catch { message = error.localizedDescription }
    }
  }
  private func open(_ url: URL, password secret: String) {
    guard !busy else { return }
    busy = true; pending = nil; message = ""
    Task { @MainActor in
      defer { busy = false }
      do {
        let archive = try await Task.detached(priority: .userInitiated) {
          try KXArchiveCodec.read(url, password: secret)
        }.value
        previewCount = try archive.merge(context, commit: false)
        pending = archive; password = ""; confirmation = ""
      } catch { message = error.localizedDescription }
    }
  }
  private func restore() {
    guard !busy, let archive = pending else { return }
    do {
      // Flush prior edits before the atomic merge, so a failed import cannot undo them.
      if context.hasChanges { try context.save() }
      let inserted: Int
      do {
        inserted = try archive.merge(context, commit: true)
        guard inserted == previewCount else { throw ArchiveError.changed }
        if inserted > 0 {
          audit(context, action: "RESTORE", entityType: "Archive", entityID: UUID().uuidString,
                details: "Добавлено записей из копии · \(inserted)")
          try context.save()
        }
      } catch { context.rollback(); throw error }
      if settings { ArchiveSettings.restoreMissing(archive.settings) }
      message = "Добавлено записей · \(inserted). Текущие записи сохранены."
      pending = nil
    } catch { message = error.localizedDescription; pending = nil }
  }
}
