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
    try checkStartFromClientList(schema: schema)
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
    b.isRohlikPoint = true
    c.isRohlikPoint = false
    try AddressMark.recordRohlikPoint(b.address, context: context)
    try AddressMark.recordRohlikPoint(b.address, context: context)
    precondition(note.isRohlikPoint && note.note == "Test\nRohlík Point")
    precondition(note.labels.filter { $0 == AddressMark.rohlikPointTag }.count == 1,
                 "Repeated scans must not duplicate the local Point tag or overwrite the courier's note")
    precondition(KXFlag(rawValue: AddressMark.rohlikPointTag) == nil,
                 "The automatically recognised Point tag must stay out of public shared-flag reports")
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
    precondition(loaded.first(where: { $0.id == b.id })?.isRohlikPoint == true &&
                 loaded.first(where: { $0.id == a.id })?.isRohlikPoint == nil &&
                 loaded.first(where: { $0.id == c.id })?.isRohlikPoint == false,
                 "Backup must preserve true, false and unknown Point states")
    precondition(loadedNotes.first?.flags == [.noLift] && loadedPortal.first?.values["value"] == "1000")
    precondition(loadedNotes.first?.isRohlikPoint == true && loadedNotes.first?.note == "Test\nRohlík Point")

    // Older backups have no Point key. Decode the actual archive with only that optional field removed.
    var legacyJSON = try JSONSerialization.jsonObject(with: JSONEncoder().encode(stored)) as! [String: Any]
    var legacyCustomers = legacyJSON["customers"] as! [[String: Any]]
    for index in legacyCustomers.indices { legacyCustomers[index].removeValue(forKey: "isRohlikPoint") }
    legacyJSON["customers"] = legacyCustomers
    let legacyArchive = try JSONDecoder().decode(KXArchive.self, from: JSONSerialization.data(withJSONObject: legacyJSON))
    let legacyContainer = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
    _ = try legacyArchive.merge(legacyContainer.mainContext, commit: true)
    let legacyRows = try legacyContainer.mainContext.fetch(FetchDescriptor<Customer>())
    precondition(legacyRows.count == 3 && legacyRows.allSatisfy { $0.isRohlikPoint == nil },
                 "An older archive must remain readable and must not invent Point classification")

    // Distinct recipients at a shared locker remain separate; ordinary hard deduplication remains strict.
    let pointA = KXOrderIdentity(address: "Testovací box 12, Praha", bags: 10, tips: 0,
                                 name: "Álfa Test", isRohlikPoint: true)
    let pointB = KXOrderIdentity(address: "Testovaci box 12, Praha", bags: 10, tips: 0,
                                 name: "Beta Test", isRohlikPoint: true)
    let pointAgain = KXOrderIdentity(address: "Testovaci box 12, Praha", bags: 10, tips: 0,
                                     name: "TEST ALFA", isRohlikPoint: nil)
    precondition(pointA.comparison(with: pointB) == .distinct)
    precondition(pointA.comparison(with: pointAgain) == .duplicate,
                 "Case, accents and name order do not make a new locker recipient")
    let pointUnknown = KXOrderIdentity(address: "Testovaci box 12, Praha", bags: 10, tips: 0,
                                      isRohlikPoint: true)
    precondition(pointA.comparison(with: pointUnknown) == .unresolved)
    let ordinaryA = KXOrderIdentity(address: "Testovací 12", bags: 10, tips: 0, name: "Alfa Test")
    let ordinaryB = KXOrderIdentity(address: "Testovaci 12", bags: 10, tips: 0, name: "Beta Test")
    precondition(ordinaryA.comparison(with: ordinaryB) == .duplicate,
                 "Different names must not bypass ordinary address/bags/tips deduplication")
    let cargoA = KXOrderIdentity(address: "Testovací box 12", bags: 10, tips: 0,
                                 name: "Alfa Test", cargo: "TEST-101", isRohlikPoint: true)
    let cargoB = KXOrderIdentity(address: "Testovací box 12", bags: 10, tips: 0,
                                 name: "Alfa Test", cargo: "TEST-102", isRohlikPoint: true)
    precondition(cargoA.comparison(with: cargoB) == .distinct)
    precondition(cargoA.comparison(with: KXOrderIdentity(address: "Jiná 9", bags: 1, tips: 100,
                                                       name: "Beta Test", cargo: "test101")) == .duplicate)

    let pointShift = Shift(status: .active, startedAt: .now)
    let pointRoute = Route(shiftID: pointShift.id, sequence: 3, type: .ot, factualOrders: 2, confirmed: false)
    let pointFirst = Customer(routeID: pointRoute.id, position: 1, firstName: "Alfa", lastName: "Test",
                              address: "Testovací box 12, Praha", bags: 10, tipsHellers: 0)
    let pointSecond = Customer(routeID: pointRoute.id, position: 2, firstName: "Beta", lastName: "Test",
                               address: "Testovací box 12, Praha", bags: 10, tipsHellers: 0)
    pointFirst.isRohlikPoint = true; pointSecond.isRohlikPoint = true
    context.insert(pointShift); context.insert(pointRoute); context.insert(pointFirst); context.insert(pointSecond)
    try TripLedger.validateAddition(to: pointRoute, all: [pointFirst], address: pointSecond.address,
                                   bags: 10, tips: 0, name: pointSecond.displayName, isRohlikPoint: true)
    do {
      try TripLedger.validateAddition(to: pointRoute, all: [pointFirst], address: pointFirst.address,
                                     bags: 10, tips: 0, name: "Test Alfa", isRohlikPoint: true)
      preconditionFailure("The same Point recipient must not be added twice")
    } catch {}
    do {
      try TripLedger.validateAddition(to: pointRoute, all: [pointFirst], address: pointFirst.address,
                                     bags: 10, tips: 0, isRohlikPoint: true)
      preconditionFailure("A Point without recipient evidence must require review")
    } catch {}
    let pointRows = [pointFirst, pointSecond]
    pointRoute.startedAt = .now
    for row in pointRows { row.historyCheckedAt = .now }
    let verifiedRecipient = pointFirst.tripIdentity
    let verifiedTimestamp = pointFirst.historyCheckedAt
    pointFirst.firstName = "TEST"; pointFirst.lastName = "ÁLFA"
    TripLedger.updateHistoryCheck(pointFirst, reviewing: false,
      factsChanged: pointFirst.tripIdentity.hasChangedPointRecipient(from: verifiedRecipient))
    precondition(pointFirst.historyCheckedAt == verifiedTimestamp && verifiedTimestamp != nil,
                 "Case, accents and name order must preserve a Point recipient's history check")
    let sameRecipient = pointFirst.tripIdentity
    pointFirst.firstName = "Gamma"; pointFirst.lastName = "Test"
    TripLedger.updateHistoryCheck(pointFirst, reviewing: false,
      factsChanged: pointFirst.tripIdentity.hasChangedPointRecipient(from: sameRecipient))
    precondition(pointFirst.historyCheckedAt == nil,
                 "Changing a Point recipient outside history review must invalidate the old check")
    precondition((try? TripLedger.validate(pointRoute, shift: pointShift, all: pointRows, closing: true)) == nil,
                 "The route must not close using the previous Point recipient's history check")
    TripLedger.updateHistoryCheck(pointFirst, reviewing: true,
      factsChanged: pointFirst.tripIdentity.hasChangedPointRecipient(from: sameRecipient))
    precondition(pointFirst.historyCheckedAt != nil,
                 "Explicit history review may verify the corrected Point recipient")
    try TripLedger.removeOrder(pointSecond, from: pointRoute, all: pointRows, context: context)
    try TripLedger.restoreOrder(pointSecond, to: pointRoute, all: pointRows, context: context)
    try TripLedger.finish(pointRoute, shift: pointShift, all: pointRows, context: context)
    precondition(pointRoute.confirmed && pointRoute.factualOrders == 2,
                 "Both real Point recipients must survive restore and route closure")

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
    print("Trip checks passed: cargo, Point recipients, local notes, legacy backups, totals, trash, restore, encrypted archive, fuel search and GPS.")
  }

  @MainActor private static func checkStartFromClientList(schema: Schema) throws {
    let container = try ModelContainer(for: schema, configurations: [
      ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
    ])
    let context = container.mainContext
    var fixtureNumber = 0

    @MainActor func fixture() -> (shift: Shift, route: Route, rows: [Customer]) {
      fixtureNumber += 1
      let shift = Shift(status: .active, startedAt: .now)
      let route = Route(shiftID: shift.id, sequence: 1, type: .ot, factualOrders: 2,
                        distanceKm: 25, confirmed: false)
      route.selectedStop = 1
      let rows = (1...2).map { number in
        let row = Customer(routeID: route.id, position: number, photoOrder: number,
                           firstName: "Start test \(number)",
                           address: "Testovací \(fixtureNumber * 10 + number)/1, Praha", bags: 2)
        row.tipsHellers = nil
        row.historyCheckedAt = nil
        return row
      }
      context.insert(shift); context.insert(route)
      for row in rows { context.insert(row) }
      return (shift, route, rows)
    }

    @MainActor func startEntries(_ route: Route) throws -> [AuditEntry] {
      try context.fetch(FetchDescriptor<AuditEntry>()).filter {
        $0.action == "TRIP_START" && $0.entityType == "Route" && $0.entityID == route.id.uuidString
      }
    }

    @MainActor func expectRejected(_ route: Route, shift: Shift?, rows: [Customer], reason: String) throws {
      let selectedStop = route.selectedStop
      do {
        try TripLedger.start(route, shift: shift, all: rows, context: context)
        preconditionFailure("Start must reject \(reason)")
      } catch is TripIssue {}
      precondition(route.startedAt == nil && route.selectedStop == selectedStop && !route.confirmed,
                   "Rejected start must not change the route: \(reason)")
      precondition(rows.allSatisfy { $0.tipsHellers == nil && $0.historyCheckedAt == nil },
                   "Rejected start must not invent history evidence: \(reason)")
      try context.save()
      let entries = try startEntries(route)
      precondition(entries.isEmpty, "Rejected start must not add an audit entry: \(reason)")
    }

    // The wizard passes newly inserted customers before its transaction saves.
    let complete = fixture()
    try TripLedger.start(complete.route, shift: complete.shift, all: complete.rows, context: context)
    let startedAt = complete.route.startedAt
    precondition(startedAt != nil && complete.route.selectedStop == 0 && !complete.route.confirmed)
    precondition(complete.route.factualOrders == 2 && complete.route.distanceKm == 25)
    precondition(complete.rows.allSatisfy { $0.tipsHellers == nil && $0.historyCheckedAt == nil },
                 "A complete client list may start without converting unknown tips or history to zero/verified")
    try context.save()
    let firstEntries = try startEntries(complete.route)
    precondition(firstEntries.count == 1, "A successful start must create exactly one audit entry")

    complete.route.selectedStop = 1
    try TripLedger.start(complete.route, shift: complete.shift, all: complete.rows, context: context)
    try context.save()
    let repeatedEntries = try startEntries(complete.route)
    precondition(complete.route.startedAt == startedAt && complete.route.selectedStop == 1,
                 "A repeated start must preserve the original departure and selected customer")
    precondition(repeatedEntries.count == 1 && repeatedEntries.first?.id == firstEntries.first?.id,
                 "A double tap must not duplicate or replace the start audit entry")
    precondition(complete.rows.allSatisfy { $0.tipsHellers == nil && $0.historyCheckedAt == nil })

    do {
      try TripLedger.finish(complete.route, shift: complete.shift, all: complete.rows, context: context)
      preconditionFailure("Starting with unknown tips must not allow closing without history")
    } catch is TripIssue {}
    precondition(!complete.route.confirmed && complete.route.finishedAt == nil)
    for row in complete.rows { row.tipsHellers = 0 }
    do {
      try TripLedger.finish(complete.route, shift: complete.shift, all: complete.rows, context: context)
      preconditionFailure("Known zero tips alone must not replace explicit history review")
    } catch is TripIssue {}
    precondition(!complete.route.confirmed && complete.route.finishedAt == nil)
    for row in complete.rows { TripLedger.updateHistoryCheck(row, reviewing: true, factsChanged: false) }
    try TripLedger.finish(complete.route, shift: complete.shift, all: complete.rows, context: context)
    precondition(complete.route.confirmed && complete.route.factualOrders == 2,
                 "The same route may close after every order has explicit history review")

    let incomplete = fixture()
    incomplete.rows[1].deletedAt = .now
    try expectRejected(incomplete.route, shift: incomplete.shift, rows: incomplete.rows,
                       reason: "an incomplete plan; a deleted customer cannot fill the missing slot")

    let duplicate = fixture()
    duplicate.rows[0].cargo = "ST-42"
    duplicate.rows[1].cargo = "st42"
    try expectRejected(duplicate.route, shift: duplicate.shift, rows: duplicate.rows,
                       reason: "duplicate cargo despite different addresses and unknown tips")

    for invalid in ["missing", "mismatched", "closed", "deleted"] {
      let item = fixture()
      var suppliedShift: Shift? = item.shift
      switch invalid {
      case "missing": suppliedShift = nil
      case "mismatched":
        let other = Shift(status: .active, startedAt: .now)
        context.insert(other)
        suppliedShift = other
      case "closed": item.shift.status = .complete
      default: item.shift.deletedAt = .now
      }
      try expectRejected(item.route, shift: suppliedShift, rows: item.rows, reason: "a \(invalid) shift")
    }
    print("Trip start checks passed: pending client list, unknown tips/history, double tap, invalid starts and required closing review.")
  }
}
