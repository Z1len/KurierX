// Deterministic fixtures; no customer data or network requests.
private func require(_ value: Bool, _ message: String) {
  if !value { fatalError(message) }
}

private actor LookupProbe {
  private var calls: [String: Int] = [:]
  private var active = 0
  private var peak = 0
  private let delay: UInt64
  init(delay: UInt64 = 20_000_000) { self.delay = delay }
  func lookup(_ key: String) async throws -> KXPoint {
    calls[key, default: 0] += 1
    active += 1; peak = max(peak, active)
    defer { active -= 1 }
    try await Task.sleep(nanoseconds: key == "b" ? delay / 2 : delay)
    if key == "bad" { throw TripMapError.address }
    let offset = Double(key.utf8.first ?? 0) / 10_000
    return KXPoint(lat: 50 + offset, lon: 14)
  }
  func snapshot() -> (calls: [String: Int], active: Int, peak: Int) { (calls, active, peak) }
}

private func waitUntil(_ condition: @escaping () async -> Bool) async throws {
  for _ in 0..<200 {
    if await condition() { return }
    try await Task.sleep(nanoseconds: 5_000_000)
  }
  fatalError("Asynchronous operation did not settle within the test deadline")
}

@main
struct MapChecks {
  static func main() async throws {
    var cache = KXMapCache<String, Int>(capacity: 2, lifetime: 10)
    let now = Date(timeIntervalSince1970: 100)
    cache.insert(1, for: "a", now: now)
    cache.insert(2, for: "b", now: now)
    require(cache.value(for: "a", now: now.addingTimeInterval(9)) == 1, "Cache hit before TTL")
    cache.insert(3, for: "c", now: now.addingTimeInterval(9))
    require(cache.value(for: "b", now: now.addingTimeInterval(9)) == nil, "Evict least recently used entry")
    require(cache.value(for: "a", now: now.addingTimeInterval(10)) == nil, "Reading must not extend cache lifetime")
    require(cache.value(for: "c", now: now.addingTimeInterval(10)) == 3, "New entry retains its own lifetime")

    let probe = LookupProbe()
    let geocoding = KXGeocoding(lookup: { try await probe.lookup($0) })
    let ordered = try await geocoding.resolveAll([" A ", "b", "a", "C", "b"])
    let expected = [97.0, 98, 97, 99, 98].map { KXPoint(lat: 50 + $0 / 10_000, lon: 14) }
    require(ordered == expected, "Keep original route order and duplicate stop positions despite out-of-order geocoder completions")
    let recorded = await probe.snapshot()
    require(recorded.calls == ["a": 1, "b": 1, "c": 1], "Only resolve each normalized address once")
    require(recorded.peak == 2, "Geocoding is parallel but bounded to two requests")
    _ = try await geocoding.resolve("  A\n")
    let afterCache = await probe.snapshot()
    require(afterCache.calls["a"] == 1, "Repeated search should reuse successful address lookup")
    let literal = try await geocoding.resolveAll(["50.1,14.4"])
    require(literal == [KXPoint(lat: 50.1, lon: 14.4)], "Coordinate input also works for route stops")
    await geocoding.seed(["Warehouse": KXPoint(lat: 50, lon: 14)])
    let seeded = try await geocoding.resolve("warehouse")
    require(seeded == KXPoint(lat: 50, lon: 14), "Reuse known customer/warehouse coordinates")
    for _ in 0..<2 {
      do { _ = try await geocoding.resolve("bad"); fatalError("Expected lookup failure") }
      catch is CancellationError { fatalError("Unexpected cancellation") }
      catch { }
    }
    let afterFailure = await probe.snapshot()
    require(afterFailure.calls["bad"] == 2, "Do not cache a provider failure")

    let sharedProbe = LookupProbe(delay: 500_000_000)
    let shared = KXGeocoding(lookup: { try await sharedProbe.lookup($0) })
    let first = Task { try await shared.resolve("shared") }
    let second = Task { try await shared.resolve("shared") }
    try await waitUntil { (await sharedProbe.snapshot()).active == 1 }
    // Let both clients register before canceling one of the shared waiters.
    try await Task.sleep(nanoseconds: 50_000_000)
    first.cancel()
    do { _ = try await first.value; fatalError("Canceled waiter returned a value") }
    catch is CancellationError { }
    let stillRunning = await sharedProbe.snapshot()
    require(stillRunning.active == 1, "Canceling one waiter returns promptly and preserves another client's request")
    _ = try await second.value
    let sharedDone = await sharedProbe.snapshot()
    require(sharedDone.calls["shared"] == 1, "Shared clients must use a single provider lookup")

    let cancelProbe = LookupProbe(delay: 1_000_000_000)
    let cancelable = KXGeocoding(lookup: { try await cancelProbe.lookup($0) })
    let oldSearch = Task { try await cancelable.resolveAll(["a", "b", "c", "d"]) }
    try await waitUntil { (await cancelProbe.snapshot()).active == 2 }
    oldSearch.cancel()
    do { _ = try await oldSearch.value; fatalError("Canceled search returned results") }
    catch is CancellationError { }
    try await waitUntil { (await cancelProbe.snapshot()).active == 0 }
    let cancelled = await cancelProbe.snapshot()
    require(cancelled.calls["c"] == nil && cancelled.calls["d"] == nil, "Canceled search must not start queued addresses")
    do { _ = try await cancelable.resolveAll(["late"], timeout: 0.02); fatalError("Expected lookup deadline") }
    catch is CancellationError { fatalError("Deadline must report a lookup error") }
    catch { }
    try await waitUntil { (await cancelProbe.snapshot()).active == 0 }

    let start = KXPoint(lat: 50, lon: 14)
    let stations = (0..<40).reversed().map { i in
      FuelStation(id: String(format: "%02d", i), name: "Fixture", brand: "EuroOil", address: "Fixture", lat: 50, lon: 14 + Double(i) / 1_000)
    }
    let preview = FuelRanking.nearby(start, stations: stations)
    require(preview.count == 24 && preview.first?.id == "00" && preview.last?.id == "23", "Local catalog preview is immediately ordered by proximity")
    require(preview.allSatisfy { $0.travel == nil && $0.detour == nil && $0.leg == nil }, "Straight-line preview must never pretend to be road routing")
    require(FuelRanking.corridor([start, KXPoint(lat: 50.1, lon: 14.1)], stations: []).isEmpty, "An empty catalog is safe")

    let matrix = TripRoad.Matrix(distances: [[0, 100, Double.nan, -1]], durations: [[0, 25, 30, 40]])
    require(matrix.edge(0, 1)?.meters == 100 && matrix.edge(0, 1)?.seconds == 25, "Read a real road measurement")
    require(matrix.edge(0, 2) == nil && matrix.edge(0, 3) == nil && matrix.edge(1, 0) == nil, "Reject invalid, negative and out-of-bounds road values")
    print("Map/FuelFinder regression checks passed: cache TTL/LRU, shared geocoding, route order, cancellation, deadline and honest local preview.")
  }
}
