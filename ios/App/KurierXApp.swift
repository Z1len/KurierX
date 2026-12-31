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

// MARK: - Application

@main
struct KurierXApp: App {
  @StateObject private var startup = KXApplicationStartup()

  var body: some Scene {
    WindowGroup {
      Group {
        if let ready = startup.ready {
          Group {
            #if DEBUG && targetEnvironment(simulator)
            if let screen = KXUIVerification.screen {
              KXUIVerificationView(screen: screen)
            } else {
              RootView(recoveryMessage: ready.recoveryMessage).modifier(KXMediaOverlay())
            }
            #else
            RootView(recoveryMessage: ready.recoveryMessage).modifier(KXMediaOverlay())
            #endif
          }
            .environmentObject(ready.session)
            .environmentObject(ready.developerAccess)
            .modelContainer(ready.modelContainer)
        } else {
          KXStartupScreen(error: startup.error, retry: startup.start)
        }
      }
        .preferredColorScheme(.dark)
        .tint(.kxGreen)
        .task { startup.start() }
    }
  }
}

@MainActor
final class KXApplicationStartup: ObservableObject {
  struct Ready {
    let modelContainer: ModelContainer
    let recoveryMessage: String?
    let session: SessionStore
    let developerAccess: DeveloperAccess
  }

  @Published private(set) var ready: Ready?
  @Published private(set) var error: String?
  private var startupTask: Task<Void, Never>?

  func start() {
    guard ready == nil, startupTask == nil else { return }
    error = nil
    #if DEBUG && targetEnvironment(simulator)
    let inMemory = KXUIVerification.screen != nil
    #else
    let inMemory = false
    #endif
    let trace = KXStartupTrace()

    // The initial view has no database, account or media dependency. Opening
    // a store and reading the device binding must not occupy the main actor.
    // Retain one operation across view reappearances, so two stores cannot race.
    startupTask = Task { [weak self] in
      guard let self else { return }
      do {
        let (opened, initialBoundUID) = try await Task.detached(priority: .userInitiated) {
          let opened = try trace.measure("open-store") {
            try PersistenceFactory.makeContainer(inMemory: inMemory)
          }
          let initialBoundUID = try trace.measure("binding-read") {
            try KeychainStore.readChecked(service: "cz.courierledger.ios.device", account: "boundUID")
          }
          return (opened, initialBoundUID)
        }.value

        // ModelContainer is Sendable; its mainContext and all UI/session objects
        // remain on the main actor. No managed model crosses the task boundary.
        trace.measure("main-context/seed") {
          #if DEBUG && targetEnvironment(simulator)
          if inMemory { KXUIVerification.seed(opened.container.mainContext) }
          #endif
        }
        if let file = Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist"),
          NSDictionary(contentsOfFile: file)?["BUNDLE_ID"] as? String == Bundle.main.bundleIdentifier,
          FirebaseApp.app() == nil
        {
          FirebaseApp.configure()
        }
        let session = trace.measure("session-init") {
          SessionStore(initialBoundUID: initialBoundUID)
        }
        ready = Ready(
          modelContainer: opened.container,
          recoveryMessage: opened.recoveryMessage,
          session: session,
          developerAccess: DeveloperAccess()
        )
        trace.mark("ready.publish")
      } catch {
        self.error = error.localizedDescription
      }
      startupTask = nil
    }
  }
}

private struct KXStartupTrace: Sendable {
  #if DEBUG
  private let startedAt = ProcessInfo.processInfo.systemUptime
  #endif

  func mark(_ stage: String) {
    #if DEBUG
    let milliseconds = (ProcessInfo.processInfo.systemUptime - startedAt) * 1000
    print("[KXStartup] \(stage) ms=\(String(format: "%.1f", milliseconds)) main=\(Thread.isMainThread)")
    #endif
  }

  func measure<Value>(_ stage: String, _ operation: () throws -> Value) rethrows -> Value {
    mark(stage + ".begin")
    defer { mark(stage + ".end") }
    return try operation()
  }
}

enum PersistenceFactory {
  struct OpenedStore: Sendable {
    let container: ModelContainer
    let recoveryMessage: String?
  }

  static func makeContainer(inMemory: Bool = false) throws -> OpenedStore {
    let schema = Schema([
      Shift.self,
      Route.self,
      Customer.self,
      CalendarPlan.self,
      FinancialEntry.self,
      FuelEntry.self,
      AdvanceEntry.self,
      SalaryPayment.self,
      Goal.self,
      StatisticsSnapshot.self,
      AuditEntry.self,
      AppPreference.self, AddressMark.self, PortalReading.self,
    ])

    // Verification screens must never read or write an installed user's store.
    if inMemory {
      let config = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
      return OpenedStore(
        container: try ModelContainer(for: schema, configurations: [config]),
        recoveryMessage: nil
      )
    }

    do {
      return OpenedStore(container: try ModelContainer(for: schema), recoveryMessage: nil)
    } catch {
      // Never terminate the app because an older test database cannot be migrated.
      // A separate recovery store is opened and the original store remains untouched.
      let recoveryConfiguration = ModelConfiguration(
        "KurierX-Recovery-v1",
        schema: schema
      )
      do {
        return OpenedStore(
          container: try ModelContainer(for: schema, configurations: [recoveryConfiguration]),
          recoveryMessage: "Старая локальная база несовместима с новой схемой. KurierX открыл чистую восстановительную базу; старая база не удалена."
        )
      } catch {
        let memory = ModelConfiguration(
          "KurierX-Memory",
          schema: schema,
          isStoredInMemoryOnly: true
        )
        return OpenedStore(
          container: try ModelContainer(for: schema, configurations: [memory]),
          recoveryMessage: "Постоянное хранилище недоступно. Данные этой сессии временные."
        )
      }
    }
  }
}

// MARK: - Domain types

enum Warehouse: String, Codable, CaseIterable, Identifiable, Equatable {
  case opatovice = "Opatovice nad Labem"
  case liboc = "Liboc"
  case chrastany = "Chrášťany"
  case horniPocernice = "Horní Počernice"

  var id: String { rawValue }
  var shortCode: String {
    switch self {
    case .opatovice: return "OP"
    case .liboc: return "L"
    case .chrastany: return "CH"
    case .horniPocernice: return "HP"
    }
  }
}

enum RouteType: String, Codable, CaseIterable, Identifiable, Equatable {
  case ot = "OT"
  case region = "Region"
  case express = "Express"

  var id: String { rawValue }
  var rings: Int { self == .region ? 2 : 1 }
}

enum ShiftStatus: String, Codable, CaseIterable, Identifiable {
  case planned = "PLANNED"
  case active = "ACTIVE"
  case complete = "COMPLETE"
  case partial = "PARTIAL"

  var id: String { rawValue }
  var displayName: String {
    switch self {
    case .planned: return "Запланирована"
    case .active: return "Активна"
    case .complete: return "Завершена"
    case .partial: return "Закрыта досрочно"
    }
  }
}

enum FinancialKind: String, Codable, CaseIterable, Identifiable {
  case bonus = "Бонус"
  case compensation = "Компенсация"
  case penalty = "Штраф"

  var id: String { rawValue }
  var positive: Bool { self != .penalty }
}

enum AutoExpenseKind: String, Codable, CaseIterable, Identifiable {
  case fuel = "Дизель / топливо"
  case parking = "Парковка"
  case toll = "Платная дорога"
  case service = "Ремонт / сервис"
  case wash = "Мойка"
  case other = "Другой авторасход"

  var id: String { rawValue }
}

enum DataSource: String, Codable {
  case ocr = "OCR"
  case manual = "Ручной ввод"
  case automatic = "Авторасчёт"
  case importData = "Импорт"
  case correction = "Исправление"
}

// MARK: - SwiftData models

@Model
final class Shift {
  var simple: Bool = false
  var queuedAt: Date?
  var rampAt: Date?
  @Attribute(.unique) var id: UUID
  var date: Date
  var warehouseRaw: String
  var statusRaw: String
  var plannedRings: Int
  var startedAt: Date?
  var endedAt: Date?
  var morningOdometer: Double?
  var queueOdometer: Double?
  var closingOdometer: Double?
  var closeReason: String
  var note: String
  var sourceRaw: String?
  var deletedAt: Date?

  init(
    id: UUID = UUID(),
    date: Date = Date.now,
    warehouse: Warehouse = .liboc,
    status: ShiftStatus = .planned,
    plannedRings: Int = 4,
    startedAt: Date? = nil,
    endedAt: Date? = nil,
    queueOdometer: Double? = nil,
    closingOdometer: Double? = nil,
    closeReason: String = "",
    note: String = "",
    source: DataSource = .manual
  ) {
    self.id = id
    self.date = date
    warehouseRaw = warehouse.rawValue
    statusRaw = status.rawValue
    self.plannedRings = plannedRings
    self.startedAt = startedAt
    self.endedAt = endedAt
    self.queueOdometer = queueOdometer
    self.closingOdometer = closingOdometer
    self.closeReason = closeReason
    self.note = note
    sourceRaw = source.rawValue
  }

  var warehouse: Warehouse {
    get { Warehouse(rawValue: warehouseRaw) ?? .liboc }
    set { warehouseRaw = newValue.rawValue }
  }

  var status: ShiftStatus {
    get { ShiftStatus(rawValue: statusRaw) ?? .planned }
    set { statusRaw = newValue.rawValue }
  }

  var durationMinutes: Int {
    guard let startedAt, let endedAt else { return 0 }
    return max(0, Int(endedAt.timeIntervalSince(startedAt) / 60))
  }
}

@Model
final class Route {
  var selectedStop: Int = 0
  var returnedAt: Date?
  var queuedAt: Date?
  var rampAt: Date?
  @Attribute(.unique) var id: UUID
  var shiftID: UUID
  var date: Date
  var sequence: Int
  var typeRaw: String
  var warehouseRaw: String
  var factualOrders: Int
  var distanceKm: Double?
  var externalRouteID: String?
  var startedAt: Date?
  var finishedAt: Date?
  var confirmed: Bool
  var sourceRaw: String?
  var note: String
  var deletedAt: Date?

  init(
    id: UUID = UUID(),
    shiftID: UUID,
    date: Date = Date.now,
    sequence: Int,
    type: RouteType,
    warehouse: Warehouse = .liboc,
    factualOrders: Int = 0,
    distanceKm: Double? = nil,
    externalRouteID: String? = nil,
    confirmed: Bool = true,
    source: DataSource = .manual,
    note: String = ""
  ) {
    self.id = id
    self.shiftID = shiftID
    self.date = date
    self.sequence = sequence
    typeRaw = type.rawValue
    warehouseRaw = warehouse.rawValue
    self.factualOrders = factualOrders
    self.distanceKm = distanceKm
    self.externalRouteID = externalRouteID
    self.confirmed = confirmed
    sourceRaw = source.rawValue
    self.note = note
  }

  var type: RouteType {
    get { RouteType(rawValue: typeRaw) ?? .ot }
    set { typeRaw = newValue.rawValue }
  }

  var warehouse: Warehouse {
    get { Warehouse(rawValue: warehouseRaw) ?? .liboc }
    set { warehouseRaw = newValue.rawValue }
  }
}

@Model
final class Customer {
  var deliveredAt: Date?
  // Optional so existing iPhone databases and older backups keep their unknown state.
  var isRohlikPoint: Bool? = nil
  // A list scan may contain suggested tips; only history/manual review verifies them.
  var historyCheckedAt: Date?
  var cargo: String?
  var deliveryWindow: String?
  var deliveryFloor: String?
  var latitude: Double?
  var longitude: Double?
  var geocodedAddress: String?
  var cancelled: Bool = false
  @Attribute(.unique) var id: UUID
  var routeID: UUID?
  var date: Date
  var routeSequence: Int
  var routeTypeRaw: String
  var position: Int
  var photoOrder: Int
  var firstName: String
  var lastName: String
  var address: String
  var normalizedAddress: String?
  var addressVerified: Bool
  var bags: Int
  var tipsHellers: Int64?
  var sourceRaw: String?
  var note: String
  var deletedAt: Date?

  init(
    id: UUID = UUID(),
    routeID: UUID? = nil,
    date: Date = Date.now,
    routeSequence: Int = 1,
    routeType: RouteType = .ot,
    position: Int = 0,
    photoOrder: Int = 0,
    firstName: String,
    lastName: String = "",
    address: String,
    normalizedAddress: String? = nil,
    addressVerified: Bool = false,
    bags: Int = 0,
    tipsHellers: Int64 = 0,
    source: DataSource = .manual,
    note: String = ""
  ) {
    self.id = id
    self.routeID = routeID
    self.date = date
    self.routeSequence = routeSequence
    routeTypeRaw = routeType.rawValue
    self.position = position
    self.photoOrder = photoOrder
    self.firstName = firstName
    self.lastName = lastName
    self.address = address
    self.normalizedAddress = normalizedAddress
    self.addressVerified = addressVerified
    self.bags = bags
    self.tipsHellers = tipsHellers
    sourceRaw = source.rawValue
    self.note = note
  }

  var routeType: RouteType {
    get { RouteType(rawValue: routeTypeRaw) ?? .ot }
    set { routeTypeRaw = newValue.rawValue }
  }

  var tipValue: Int64 { tipsHellers ?? 0 }
  var displayName: String {
    (firstName + " " + lastName).trimmingCharacters(in: .whitespacesAndNewlines)
  }
}

@Model
final class CalendarPlan {
  @Attribute(.unique) var id: UUID
  var date: Date
  var warehouseRaw: String
  var startMinutes: Int
  var plannedRings: Int
  var sourceRaw: String?
  var confidence: Double?
  var note: String
  var deletedAt: Date?

  init(
    id: UUID = UUID(),
    date: Date,
    warehouse: Warehouse,
    startMinutes: Int,
    plannedRings: Int,
    source: DataSource = .manual,
    confidence: Double? = nil,
    note: String = ""
  ) {
    self.id = id
    self.date = date
    warehouseRaw = warehouse.rawValue
    self.startMinutes = startMinutes
    self.plannedRings = plannedRings
    sourceRaw = source.rawValue
    self.confidence = confidence
    self.note = note
  }

  var warehouse: Warehouse {
    get { Warehouse(rawValue: warehouseRaw) ?? .liboc }
    set { warehouseRaw = newValue.rawValue }
  }
}

@Model
final class FinancialEntry {
  @Attribute(.unique) var id: UUID
  var date: Date
  var kindRaw: String
  var amountHellers: Int64
  var note: String
  var source: String
  var linkedRouteID: UUID?
  var deletedAt: Date?

  init(
    id: UUID = UUID(),
    date: Date = Date.now,
    kind: FinancialKind,
    amountHellers: Int64,
    note: String = "",
    source: String = DataSource.manual.rawValue,
    linkedRouteID: UUID? = nil
  ) {
    self.id = id
    self.date = date
    kindRaw = kind.rawValue
    self.amountHellers = amountHellers
    self.note = note
    self.source = source
    self.linkedRouteID = linkedRouteID
  }

  var kind: FinancialKind {
    get { FinancialKind(rawValue: kindRaw) ?? .bonus }
    set { kindRaw = newValue.rawValue }
  }
}

@Model
final class FuelEntry {
  @Attribute(.unique) var id: UUID
  var date: Date
  var amountHellers: Int64
  var liters: Double
  var distanceKm: Double
  var odometer: Double?
  var kindRaw: String?
  var note: String
  var deletedAt: Date?

  init(
    id: UUID = UUID(),
    date: Date = Date.now,
    amountHellers: Int64 = 0,
    liters: Double = 0,
    distanceKm: Double = 0,
    odometer: Double? = nil,
    kind: AutoExpenseKind = .fuel,
    note: String = ""
  ) {
    self.id = id
    self.date = date
    self.amountHellers = amountHellers
    self.liters = liters
    self.distanceKm = distanceKm
    self.odometer = odometer
    kindRaw = kind.rawValue
    self.note = note
  }

  var kind: AutoExpenseKind {
    get { AutoExpenseKind(rawValue: kindRaw ?? "") ?? .fuel }
    set { kindRaw = newValue.rawValue }
  }
}

@Model
final class AdvanceEntry {
  @Attribute(.unique) var id: UUID
  var date: Date
  var amountHellers: Int64
  var note: String
  var deletedAt: Date?

  init(
    id: UUID = UUID(),
    date: Date = Date.now,
    amountHellers: Int64,
    note: String = ""
  ) {
    self.id = id
    self.date = date
    self.amountHellers = amountHellers
    self.note = note
  }
}

@Model
final class SalaryPayment {
  @Attribute(.unique) var id: UUID
  var receivedDate: Date
  var amountHellers: Int64
  var periodStart: Date
  var periodEnd: Date
  var note: String
  var deletedAt: Date?

  init(
    id: UUID = UUID(),
    receivedDate: Date = Date.now,
    amountHellers: Int64,
    periodStart: Date,
    periodEnd: Date,
    note: String = ""
  ) {
    self.id = id
    self.receivedDate = receivedDate
    self.amountHellers = amountHellers
    self.periodStart = periodStart
    self.periodEnd = periodEnd
    self.note = note
  }
}

@Model
final class Goal {
  @Attribute(.unique) var id: UUID
  var month: String
  var targetOrders: Int
  var targetHellers: Int64
  var deletedAt: Date?

  init(
    id: UUID = UUID(),
    month: String,
    targetOrders: Int,
    targetHellers: Int64 = 0
  ) {
    self.id = id
    self.month = month
    self.targetOrders = targetOrders
    self.targetHellers = targetHellers
  }
}

@Model
final class StatisticsSnapshot {
  @Attribute(.unique) var id: UUID
  var capturedAt: Date
  var cumulativeOrders: Int
  var cumulativeTipsHellers: Int64?
  var deltaOrders: Int
  var rawText: String

  init(
    id: UUID = UUID(),
    capturedAt: Date = Date.now,
    cumulativeOrders: Int,
    cumulativeTipsHellers: Int64? = nil,
    deltaOrders: Int,
    rawText: String
  ) {
    self.id = id
    self.capturedAt = capturedAt
    self.cumulativeOrders = cumulativeOrders
    self.cumulativeTipsHellers = cumulativeTipsHellers
    self.deltaOrders = deltaOrders
    self.rawText = rawText
  }
}

@Model
final class AuditEntry {
  @Attribute(.unique) var id: UUID
  var createdAt: Date
  var action: String
  var entityType: String
  var entityID: String
  var details: String

  init(
    id: UUID = UUID(),
    createdAt: Date = Date.now,
    action: String,
    entityType: String,
    entityID: String,
    details: String
  ) {
    self.id = id
    self.createdAt = createdAt
    self.action = action
    self.entityType = entityType
    self.entityID = entityID
    self.details = details
  }
}

@Model
final class AppPreference {
  @Attribute(.unique) var key: String
  var value: String

  init(key: String, value: String) {
    self.key = key
    self.value = value
  }
}

// MARK: - Formatting and calculations

enum KXFormat {
  static let russianMonths = [
    "Январь", "Февраль", "Март", "Апрель", "Май", "Июнь",
    "Июль", "Август", "Сентябрь", "Октябрь", "Ноябрь", "Декабрь",
  ]

  static func money(_ hellers: Int64) -> String {
    let formatter = NumberFormatter()
    formatter.numberStyle = .currency
    formatter.currencyCode = "CZK"
    formatter.currencySymbol = "Kč"
    formatter.locale = Locale(identifier: "cs_CZ")
    formatter.maximumFractionDigits = hellers % 100 == 0 ? 0 : 2
    return formatter.string(from: NSNumber(value: Double(hellers) / 100.0))
      ?? "\(Double(hellers) / 100.0) Kč"
  }

  static func number(_ value: Double, digits: Int = 1) -> String {
    String(format: "%.*f", digits, value)
  }

  static func date(_ date: Date) -> String {
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "ru_RU")
    formatter.dateFormat = "d MMMM yyyy"
    return formatter.string(from: date)
  }

  static func shortDate(_ date: Date) -> String {
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "ru_RU")
    formatter.dateFormat = "dd.MM.yyyy"
    return formatter.string(from: date)
  }

  static func time(_ date: Date) -> String {
    let formatter = DateFormatter()
    formatter.locale = Locale(identifier: "ru_RU")
    formatter.dateFormat = "HH:mm"
    return formatter.string(from: date)
  }

  static func monthTitle(_ date: Date) -> String {
    let c = Calendar.current.dateComponents([.year, .month], from: date)
    let month = max(1, min(12, c.month ?? 1))
    return "\(russianMonths[month - 1]) \(c.year ?? 0)"
  }

  static func minutesToTime(_ minutes: Int) -> String {
    String(format: "%02d:%02d", max(0, minutes) / 60, max(0, minutes) % 60)
  }

  static func duration(_ minutes: Int) -> String {
    let h = max(0, minutes) / 60
    let m = max(0, minutes) % 60
    return h > 0 ? "\(h) ч \(m) мин" : "\(m) мин"
  }
}

extension Date {
  var startOfDay: Date { Calendar.current.startOfDay(for: self) }

  var monthKey: String {
    let c = Calendar.current.dateComponents([.year, .month], from: self)
    return String(format: "%04d-%02d", c.year ?? 0, c.month ?? 0)
  }

  func sameDay(as other: Date) -> Bool {
    Calendar.current.isDate(self, inSameDayAs: other)
  }

  func adding(days: Int) -> Date {
    Calendar.current.date(byAdding: .day, value: days, to: self) ?? self
  }
}

struct RouteMoney {
  let base: Int64
  let regionBonus: Int64
  let tips: Int64
  var gross: Int64 { base + regionBonus + tips }
}

enum EarningsCalculator {
  static var weekdayRate: Int64 {
    let value = UserDefaults.standard.integer(forKey: "kxWeekdayRateHellers")
    return value == 0 ? 5_000 : Int64(value)
  }

  static var weekendRate: Int64 {
    let value = UserDefaults.standard.integer(forKey: "kxWeekendRateHellers")
    return value == 0 ? 8_000 : Int64(value)
  }

  static var regionBonus: Int64 {
    Int64(UserDefaults.standard.object(forKey: "kxRegionBonusHellers") as? Int ?? 25_000)
  }

  static func route(_ route: Route, customers: [Customer]) -> RouteMoney {
    let weekday = Calendar.current.component(.weekday, from: route.date)
    // Calendar: Sunday = 1. Friday/Saturday/Sunday have the high Android rate.
    let highRate = weekday == 1 || weekday == 6 || weekday == 7
    let rates = KXRate.at(route.date)
    let rate = highRate ? rates.weekend : rates.weekday
    let tips =
      customers
      .filter { !$0.cancelled && $0.deletedAt == nil && $0.routeID == route.id }
      .reduce(Int64(0)) { $0 + $1.tipValue }
    return RouteMoney(
      base: Int64(max(0, route.factualOrders)) * rate,
      regionBonus: route.type == .region ? rates.region : 0,
      tips: tips
    )
  }
}

func audit(
  _ context: ModelContext,
  action: String,
  entityType: String,
  entityID: String,
  details: String
) {
  context.insert(
    AuditEntry(
      action: action,
      entityType: entityType,
      entityID: entityID,
      details: details
    )
  )
}

@MainActor
enum DataIntegrityService {
  static func softDeleteRoute(_ route: Route, customers: [Customer], at deletionDate: Date = .now) {
    guard route.deletedAt == nil else { return }
    route.deletedAt = deletionDate
    for row in customers where row.routeID == route.id && row.deletedAt == nil && !row.cancelled {
      row.deletedAt = deletionDate
    }
  }

  static func softDeleteShift(_ shift: Shift, routes: [Route], customers: [Customer], at deletionDate: Date = .now) {
    guard shift.deletedAt == nil else { return }
    shift.deletedAt = deletionDate
    for route in routes where route.shiftID == shift.id && route.deletedAt == nil {
      softDeleteRoute(route, customers: customers, at: deletionDate)
    }
  }

  static func restoreRoute(_ route: Route, customers: [Customer]) {
    guard let stamp = route.deletedAt else { return }
    route.deletedAt = nil
    // Restore only the records removed together. Keep earlier manual deletions and cancellations intact.
    for row in customers where row.routeID == route.id && row.deletedAt == stamp && !row.cancelled {
      row.deletedAt = nil
    }
  }

  static func restoreShift(_ shift: Shift, routes: [Route], customers: [Customer]) {
    guard let stamp = shift.deletedAt else { return }
    shift.deletedAt = nil
    for route in routes where route.shiftID == shift.id && route.deletedAt == stamp {
      restoreRoute(route, customers: customers)
    }
  }

  static func changeOrder(_ row: Customer, routes: [Route], restore: Bool) throws {
    guard !row.cancelled, restore == (row.deletedAt != nil) else { throw TripIssue("Состояние заказа изменилось.") }
    if let id = row.routeID {
      guard let route = routes.first(where: { $0.id == id && $0.deletedAt == nil && $0.confirmed }) else {
        throw TripIssue("Сначала восстанови трассу и смену.")
      }
      route.factualOrders = max(0, route.factualOrders + (restore ? 1 : -1))
    }
    row.deletedAt = restore ? nil : Date.now
  }

  static func repairSoftDeleteCascades(in context: ModelContext) {
    let shifts = (try? context.fetch(FetchDescriptor<Shift>())) ?? []
    let routes = (try? context.fetch(FetchDescriptor<Route>())) ?? []
    var changed = false

    let deletedShiftDates = Dictionary(
      uniqueKeysWithValues: shifts.compactMap { shift in
        shift.deletedAt.map { (shift.id, $0) }
      }
    )

    for route in routes {
      if let deletionDate = deletedShiftDates[route.shiftID], route.deletedAt == nil {
        route.deletedAt = deletionDate
        changed = true
      }
    }

    let deletedRouteDates = Dictionary(
      uniqueKeysWithValues: routes.compactMap { route in
        route.deletedAt.map { (route.id, $0) }
      }
    )
    guard !deletedRouteDates.isEmpty else { return }

    let customers = (try? context.fetch(FetchDescriptor<Customer>())) ?? []
    for customer in customers {
      guard customer.deletedAt == nil,
        let routeID = customer.routeID,
        let deletionDate = deletedRouteDates[routeID]
      else { continue }
      customer.deletedAt = deletionDate
      changed = true
    }

    if changed { try? context.save() }
  }
}

// MARK: - Design system
