// In-memory data and synthetic coordinates only. Nothing here starts OCR, a camera or a network request.
@main
enum TripChecks {
  @MainActor static func main() throws {
    let schema = Schema([Shift.self, Route.self, Customer.self, CalendarPlan.self, FinancialEntry.self,
                         FuelEntry.self, AdvanceEntry.self, SalaryPayment.self, Goal.self, StatisticsSnapshot.self,
                         AuditEntry.self, AppPreference.self, AddressMark.self, PortalReading.self])
    let memory = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
    let container = try ModelContainer(for: schema, configurations: [memory])
    let context = container.mainContext
    let shift = Shift(status: .active, startedAt: .now)
    shift.queuedAt = Date(timeIntervalSinceNow: -800)
    shift.rampAt = Date(timeIntervalSinceNow: -500)
    let route = Route(shiftID: shift.id, sequence: 1, type: .region, factualOrders: 3, distanceKm: 11.9, confirmed: false)
    route.startedAt = Date(timeIntervalSinceNow: -400)
    context.insert(shift)
    context.insert(route)
    let a = Customer(routeID: route.id, position: 1, firstName: "A", address: "Č 15/3", bags: 2, tipsHellers: 100)
    let b = Customer(routeID: route.id, position: 2, firstName: "B", address: "C 15/3", bags: 3, tipsHellers: 200)
    let c = Customer(routeID: route.id, position: 3, firstName: "C", address: "C 3/15", bags: 1, tipsHellers: 300)
    let customers = [a,b,c]
    for customer in customers { context.insert(customer) }
    precondition(a.tripAddressKey == b.tripAddressKey && a.tripAddressKey != c.tripAddressKey)
    a.cargo = "X-05"; b.cargo = "x05"
    let rejected = try? TripLedger.validate(route, shift: shift, all: customers, closing: true)
    precondition(rejected == nil)
    b.cargo = "X-06"; c.cancelled = true
    TripLedger.updateHistoryCheck(a, reviewing: false, factsChanged: false)
    precondition(a.historyCheckedAt == nil, "Editing a note during a route must not verify provisional OCR tips")
    TripLedger.updateHistoryCheck(a, reviewing: true, factsChanged: false)
    let checkedAt = a.historyCheckedAt
    TripLedger.updateHistoryCheck(a, reviewing: false, factsChanged: false)
    precondition(a.historyCheckedAt == checkedAt && checkedAt != nil)
    TripLedger.updateHistoryCheck(a, reviewing: false, factsChanged: true)
    precondition(a.historyCheckedAt == nil, "Changing the facts invalidates an earlier history check")
    precondition((try? TripLedger.validate(route, shift: shift, all: customers, closing: true)) == nil,
                 "List OCR tips are provisional until history/manual review")
    for customer in customers { customer.historyCheckedAt = .now }
    try TripLedger.finish(route, shift: shift, all: customers, context: context)
    precondition(route.confirmed && route.factualOrders == 2 && route.queuedAt != nil && shift.rampAt == nil)
    precondition(EarningsCalculator.route(route, customers: customers).tips == 300)
    let duplicate = try? TripLedger.validate(route, shift: shift, all: customers, closing: true)
    precondition(duplicate == nil)
    try DataIntegrityService.changeOrder(a, routes: [route], restore: false)
    precondition(route.factualOrders == 1)
    DataIntegrityService.softDeleteShift(shift, routes: [route], customers: customers, at: Date(timeIntervalSinceNow: 1))
    DataIntegrityService.restoreShift(shift, routes: [route], customers: customers)
    precondition(a.deletedAt != nil && b.deletedAt == nil && c.deletedAt != nil)
    try DataIntegrityService.changeOrder(a, routes: [route], restore: true)
    precondition(route.factualOrders == 2)
    let note = AddressMark(key: AddressMark.keyFor(a.address), address: a.address)
    note.labels = ["NO_LIFT"]; note.note = "Test"
    context.insert(note)
    context.insert(PortalReading(through: .now, values: ["value":"1000"], moneyConfirmed: true))
    try context.save()

    let stored = try KXArchive(context: context)
    let target = URL(fileURLWithPath: CommandLine.arguments[1]).appendingPathComponent("test.kxbackup")
    let pass = UUID().uuidString
    let sealed = try KXArchiveCodec.encode(stored, password: pass)
    try sealed.write(to: target)
    let archive = try KXArchiveCodec.read(target, password: pass)
    let restored = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
    let targetContext = restored.mainContext
    let preview = try archive.merge(targetContext, commit: false)
    precondition(preview == stored.count && !targetContext.hasChanges)
    let inserted = try archive.merge(targetContext, commit: true)
    try targetContext.save()
    let duplicateCount = try archive.merge(targetContext, commit: true)
    precondition(inserted == stored.count && duplicateCount == 0)
    let loaded = try targetContext.fetch(FetchDescriptor<Customer>())
    let loadedNotes = try targetContext.fetch(FetchDescriptor<AddressMark>())
    let loadedPortal = try targetContext.fetch(FetchDescriptor<PortalReading>())
    precondition(loaded.count == 3 && loaded.contains(where: { $0.cargo == "X-06" && $0.routeID == route.id }))
    precondition(loaded.first(where: { $0.id == b.id })?.historyCheckedAt == b.historyCheckedAt,
                 "Backup must retain the history-review state")
    precondition(loadedNotes.first?.flags == [.noLift] && loadedPortal.first?.values["value"] == "1000")

    // A courier's explicit 18-order plan cannot grow through manual additions.
    let activeShift = Shift(status: .active, startedAt: .now)
    let planned = Route(shiftID: activeShift.id, sequence: 2, type: .ot, factualOrders: 18,
                        distanceKm: 25, confirmed: false)
    context.insert(activeShift); context.insert(planned)
    let plannedRows = (1...18).map { number in
      Customer(routeID: planned.id, position: number, photoOrder: number,
               firstName: "Client \(number)", address: "Testovací \(number)/1, Praha", bags: 2, tipsHellers: 0)
    }
    for row in plannedRows { context.insert(row) }
    try context.save()
    do {
      try TripLedger.validateAddition(to: planned, all: plannedRows, address: "Nová 99", bags: 1, tips: 0)
      preconditionFailure("A nineteenth order must not silently increase an 18-order plan")
    } catch { precondition(planned.factualOrders == 18 && plannedRows.count == 18) }
    planned.factualOrders = 19
    do {
      try TripLedger.validateAddition(to: planned, all: plannedRows,
                                     address: "Testovaci 1/1, Praha", bags: 2, tips: 0)
      preconditionFailure("Diacritics cannot turn the same address/bags/tips into a new order")
    } catch {}
    planned.factualOrders = 18
    planned.startedAt = .now
    for row in plannedRows { row.historyCheckedAt = .now }
    planned.selectedStop = 10
    let selectedID = plannedRows[10].id
    try TripLedger.removeOrder(plannedRows[4], from: planned, all: plannedRows, context: context)
    let remaining = TripLedger.orders(planned, in: plannedRows)
    precondition(remaining.count == 17 && plannedRows[4].deletedAt != nil && planned.factualOrders == 18)
    precondition(remaining[planned.selectedStop].id == selectedID && remaining.map(\.position) == Array(1...17))
    precondition((try? TripLedger.validate(planned, shift: activeShift, all: plannedRows, closing: true)) == nil,
                 "Deletion must expose the plan mismatch instead of changing the plan")
    try TripLedger.restoreOrder(plannedRows[4], to: planned, all: plannedRows, context: context)
    let afterRestore = TripLedger.orders(planned, in: plannedRows)
    precondition(afterRestore.count == 18 && planned.factualOrders == 18 && plannedRows[4].deletedAt == nil)
    precondition(afterRestore[planned.selectedStop].id == selectedID && afterRestore.map(\.position) == Array(1...18))
    try TripLedger.removeOrder(plannedRows[4], from: planned, all: plannedRows, context: context)
    planned.factualOrders = 17 // Explicit plan correction by the courier.
    try TripLedger.finish(planned, shift: activeShift, all: plannedRows, context: context)
    precondition(planned.confirmed && planned.factualOrders == 17 && planned.distanceKm == 25)
    do {
      try TripLedger.removeOrder(remaining[0], from: planned, all: plannedRows, context: context)
      preconditionFailure("A closed route cannot be changed through the live editor")
    } catch {}

    let start = KXPoint(lat: 50, lon: 14)
    struct Fixture: Decodable { let stations: [FuelStation] }
    let file = URL(fileURLWithPath: CommandLine.arguments[1]).appendingPathComponent("stations.json")
    let stations = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: file)).stations
    precondition(stations.count == 284)
    let nearby = FuelRanking.nearby(start, stations: stations)
    precondition(nearby.count == 24 && zip(nearby, nearby.dropFirst()).allSatisfy { $0.0.distance <= $0.1.distance })
    let leg = KXPoint(lat: 50.003, lon: 14)
    let corridor = FuelRanking.corridor([start, leg, start], stations: stations)
    precondition(corridor.count == 36 && Set(corridor.map(\.id)).count == 36)
    var motion = TripMotion()
    let clock = Date()
    var duration: TimeInterval?
    var advanced = false
    for (i, lat) in [50.0,50.0,50.0,50.0013,50.0016,50.0019].enumerated() {
      let fix = CLLocation(coordinate: .init(latitude: lat, longitude: 14), altitude: 0,
                           horizontalAccuracy: 5, verticalAccuracy: 5, timestamp: clock.addingTimeInterval(Double(i * 25)))
      let update = motion.receive(fix, key: "test", point: start, next: leg)
      if let value = update.duration { duration = value }
      if update.advance { advanced = true }
    }
    precondition(duration == 100 && advanced)
    print("Trip checks passed: cargo, totals, trash, restore, encrypted archive, fuel search and GPS.")
  }
}
