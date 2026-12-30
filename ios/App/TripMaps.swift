import SwiftUI
import CoreLocation
import MapKit

extension Warehouse {
  var tripAddress: String {
    switch self {
    case .liboc: return "U Prioru 884/4, 161 00 Praha 6"
    case .chrastany: return "Severní 253, 252 19 Chrášťany"
    case .horniPocernice: return "U Tabulky 3091, 193 00 Praha 20"
    case .opatovice: return UserDefaults.standard.string(forKey: "kxOpatoviceDepot").flatMap { $0.isEmpty ? nil : $0 } ?? "Opatovice nad Labem"
    }
  }
}

struct KXPoint: Codable, Hashable, Sendable {
  let lat: Double
  let lon: Double
  var coordinate: CLLocationCoordinate2D { .init(latitude: lat, longitude: lon) }
  var valid: Bool { CLLocationCoordinate2DIsValid(coordinate) }
  var location: CLLocation { CLLocation(latitude: lat, longitude: lon) }
  func meters(_ other: KXPoint) -> Double { location.distance(from: other.location) }

  static func resolve(_ address: String) async throws -> KXPoint {
    try Task.checkCancellation()
    let parts = address.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
    if parts.count == 2, let lat = Double(parts[0]), let lon = Double(parts[1]) {
      let point = KXPoint(lat: lat, lon: lon)
      if point.valid { return point }
    }
    return try await KXGeocoding.shared.resolve(address)
  }
}

/// A hit updates eviction order, but never extends the original lifetime.
/// Coordinates and addresses are kept in process memory only.
struct KXMapCache<Key: Hashable, Value> {
  private struct Entry { let value: Value; let expires: Date; var used: UInt64 }
  private var entries: [Key: Entry] = [:]
  private var sequence: UInt64 = 0
  let capacity: Int
  let lifetime: TimeInterval
  init(capacity: Int, lifetime: TimeInterval) {
    self.capacity = capacity
    self.lifetime = lifetime
  }
  mutating func value(for key: Key, now: Date = .now) -> Value? {
    guard var entry = entries[key] else { return nil }
    guard now < entry.expires else { entries.removeValue(forKey: key); return nil }
    sequence &+= 1; entry.used = sequence; entries[key] = entry
    return entry.value
  }
  mutating func insert(_ value: Value, for key: Key, now: Date = .now) {
    guard capacity > 0, lifetime > 0 else { return }
    sequence &+= 1
    entries[key] = Entry(value: value, expires: now.addingTimeInterval(lifetime), used: sequence)
    if entries.count > capacity, let oldest = entries.min(by: { $0.value.used < $1.value.used })?.key {
      entries.removeValue(forKey: oldest)
    }
  }
}

/// Cancellation removes queued work instead of leaving invisible requests in front of a new search.
actor KXMapSlots {
  private struct Waiter { let id: UUID; let continuation: CheckedContinuation<Void, Error> }
  private var active = 0
  private var waiting: [Waiter] = []
  private let limit: Int
  init(limit: Int) { self.limit = max(1, limit) }
  func acquire() async throws {
    let id = UUID()
    try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
        if Task.isCancelled { continuation.resume(throwing: CancellationError()) }
        else if active < limit { active += 1; continuation.resume() }
        else { waiting.append(Waiter(id: id, continuation: continuation)) }
      }
    } onCancel: { Task { await self.cancel(id) } }
  }
  func release() {
    if !waiting.isEmpty { waiting.removeFirst().continuation.resume() }
    else { active = max(0, active - 1) }
  }
  private func cancel(_ id: UUID) {
    guard let index = waiting.firstIndex(where: { $0.id == id }) else { return }
    waiting.remove(at: index).continuation.resume(throwing: CancellationError())
  }
}

/// The map and FuelFinder share successful lookups and one in-flight request per address.
actor KXGeocoding {
  static let shared = KXGeocoding()
  private struct Ticket {
    let id: UUID
    let task: Task<Void, Never>
    var users: [UUID: CheckedContinuation<KXPoint, Error>]
  }
  private var cache = KXMapCache<String, KXPoint>(capacity: 256, lifetime: 30 * 60)
  private var pending: [String: Ticket] = [:]
  private let slots = KXMapSlots(limit: 2)
  private let lookup: @Sendable (String) async throws -> KXPoint
  init() { lookup = { try await KXGeocodeRequest.resolve($0) } }
  init(lookup: @escaping @Sendable (String) async throws -> KXPoint) { self.lookup = lookup }
  nonisolated static func key(_ query: String) -> String {
    query.components(separatedBy: .whitespacesAndNewlines).filter { !$0.isEmpty }.joined(separator: " ").lowercased()
  }
  func seed(_ points: [String: KXPoint]) {
    for (address, point) in points where point.valid && !Self.key(address).isEmpty {
      cache.insert(point, for: Self.key(address))
    }
  }
  func resolve(_ query: String) async throws -> KXPoint {
    try Task.checkCancellation()
    let pair = query.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
    if pair.count == 2, let lat = Double(pair[0]), let lon = Double(pair[1]) {
      let point = KXPoint(lat: lat, lon: lon)
      if point.valid { return point }
    }
    let key = Self.key(query)
    guard !key.isEmpty else { throw TripMapError.address }
    if let hit = cache.value(for: key) { return hit }
    let user = UUID()
    return try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { continuation in
        if Task.isCancelled { continuation.resume(throwing: CancellationError()); return }
        if var ticket = pending[key] {
          ticket.users[user] = continuation; pending[key] = ticket
        } else {
          // Do not turn an accidental long list into an unbounded provider queue.
          guard pending.count < 64 else { continuation.resume(throwing: TripMapError.address); return }
          let id = UUID()
          let job = Task {
            let result: Result<KXPoint, Error>
            do { result = .success(try await self.load(key)) } catch { result = .failure(error) }
            self.complete(key, id: id, result: result)
          }
          pending[key] = Ticket(id: id, task: job, users: [user: continuation])
        }
      }
    } onCancel: { Task { await self.cancel(key, user: user) } }
  }
  private func load(_ key: String) async throws -> KXPoint {
    try await slots.acquire()
    do {
      try Task.checkCancellation()
      let value = try await lookup(key)
      try Task.checkCancellation()
      guard value.valid else { throw TripMapError.address }
      cache.insert(value, for: key)
      await slots.release()
      return value
    } catch { await slots.release(); throw error }
  }
  private func complete(_ key: String, id: UUID, result: Result<KXPoint, Error>) {
    guard let ticket = pending[key], ticket.id == id else { return }
    pending.removeValue(forKey: key)
    for continuation in ticket.users.values { continuation.resume(with: result) }
  }
  private func cancel(_ key: String, user: UUID) {
    guard var ticket = pending[key], let continuation = ticket.users.removeValue(forKey: user) else { return }
    continuation.resume(throwing: CancellationError())
    if ticket.users.isEmpty { pending.removeValue(forKey: key); ticket.task.cancel() }
    else { pending[key] = ticket }
  }
  /// Resolve only unique addresses, with two workers, then restore exact route order.
  /// The deadline keeps a slow provider from holding a fuel search indefinitely.
  func resolveAll(_ addresses: [String], timeout: TimeInterval = 16) async throws -> [KXPoint] {
    guard !addresses.isEmpty else { return [] }
    let originalKeys = addresses.map(Self.key)
    var unique: [String] = [], seen = Set<String>()
    for key in originalKeys where seen.insert(key).inserted { unique.append(key) }
    let queries = unique
    return try await withThrowingTaskGroup(of: [KXPoint].self) { race in
      race.addTask {
        let found = try await withThrowingTaskGroup(of: (String, KXPoint).self) { group in
          var cursor = 0, found: [String: KXPoint] = [:]
          for _ in 0..<min(2, queries.count) {
            let key = queries[cursor]; cursor += 1
            group.addTask { (key, try await self.resolve(key)) }
          }
          while let (key, point) = try await group.next() {
            try Task.checkCancellation()
            found[key] = point
            if cursor < queries.count {
              let next = queries[cursor]; cursor += 1
              group.addTask { (next, try await self.resolve(next)) }
            }
          }
          return found
        }
        return try originalKeys.map { key in
          guard let point = found[key] else { throw TripMapError.address }
          return point
        }
      }
      race.addTask { try await Task.sleep(for: .seconds(max(0.1, timeout))); throw TripMapError.address }
      defer { race.cancelAll() }
      guard let result = try await race.next() else { throw TripMapError.address }
      return result
    }
  }
}

@MainActor
private final class KXGeocodeRequest {
  private let geocoder = CLGeocoder()
  private var continuation: CheckedContinuation<KXPoint, Error>?
  private var deadline: Task<Void, Never>?
  static func resolve(_ address: String) async throws -> KXPoint {
    try await KXGeocodeRequest().run(address)
  }
  private func run(_ address: String) async throws -> KXPoint {
    try Task.checkCancellation()
    return try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { continuation in
        self.continuation = continuation
        geocoder.geocodeAddressString(address + ", Česko", in: nil, preferredLocale: Locale(identifier: "cs_CZ")) { [weak self] places, error in
          Task { @MainActor in
            guard let self else { return }
            if let error { self.finish(.failure(error)); return }
            guard let place = places?.first(where: { $0.isoCountryCode == "CZ" }),
                  let c = place.location?.coordinate else { self.finish(.failure(TripMapError.address)); return }
            self.finish(.success(KXPoint(lat: c.latitude, lon: c.longitude)))
          }
        }
        deadline = Task { [weak self] in
          do { try await Task.sleep(for: .seconds(8)) } catch { return }
          self?.finish(.failure(TripMapError.address))
        }
      }
    } onCancel: { Task { @MainActor [weak self] in self?.finish(.failure(CancellationError())) } }
  }
  private func finish(_ result: Result<KXPoint, Error>) {
    guard let continuation else { return }
    self.continuation = nil
    deadline?.cancel(); deadline = nil
    geocoder.cancelGeocode()
    continuation.resume(with: result)
  }
}

enum TripMapError: LocalizedError {
  case address, provider, location, station, route
  var errorDescription: String? {
    switch self {
    case .address: return "Адрес не найден. Проверь город и номер дома."
    case .provider: return "Не удалось открыть навигатор."
    case .location: return "GPS недоступен. Разреши геолокацию или введи точку старта."
    case .station: return "Не удалось прочитать каталог АЗС."
    case .route: return "Сервис маршрутов недоступен."
    }
  }
}

struct TripNavigationPicker: View {
  @AppStorage("kxMapProvider") private var provider = "Apple"
  var body: some View {
    Picker("Навигатор", selection: $provider) {
      ForEach(["Apple", "Google", "Waze", "Mapy.com"], id: \.self) { Text($0) }
    }
  }
}

/// Same rounded Material Warehouse glyph and badge as Android's StreetMap.kt.
struct KXWarehouseMarker: View {
  var body: some View {
    KXWarehouseGlyph()
      .fill(Color(red: 11 / 255, green: 13 / 255, blue: 17 / 255))
      .frame(width: 16, height: 16)
      .padding(.horizontal, 5).padding(.vertical, 3)
      .frame(minWidth: 25, minHeight: 25)
      .background(Color(red: 1, green: 107 / 255, blue: 54 / 255), in: RoundedRectangle(cornerRadius: 9))
      .overlay(RoundedRectangle(cornerRadius: 9).stroke(Color(red: 11 / 255, green: 13 / 255, blue: 17 / 255), lineWidth: 1.5))
      .accessibilityLabel("Склад")
  }
}

/// Google Material Icons, warehouse/materialiconsround/24px.svg (Apache-2.0).
/// https://github.com/google/material-design-icons/tree/master/src/maps/warehouse/materialiconsround
private struct KXWarehouseGlyph: Shape {
  func path(in rect: CGRect) -> Path {
    var path = Path()
    path.move(to: CGPoint(x: 22, y: 19)); path.addLine(to: CGPoint(x: 22, y: 8.35))
    path.addCurve(to: CGPoint(x: 20.74, y: 6.49), control1: CGPoint(x: 22, y: 7.53), control2: CGPoint(x: 21.5, y: 6.8))
    path.addLine(to: CGPoint(x: 12.74, y: 3.29))
    path.addCurve(to: CGPoint(x: 11.25, y: 3.29), control1: CGPoint(x: 12.26, y: 3.1), control2: CGPoint(x: 11.73, y: 3.1))
    path.addLine(to: CGPoint(x: 3.25, y: 6.49))
    path.addCurve(to: CGPoint(x: 2, y: 8.35), control1: CGPoint(x: 2.5, y: 6.8), control2: CGPoint(x: 2, y: 7.54))
    path.addLine(to: CGPoint(x: 2, y: 19))
    path.addCurve(to: CGPoint(x: 4, y: 21), control1: CGPoint(x: 2, y: 20.1), control2: CGPoint(x: 2.9, y: 21))
    for point in [CGPoint(x: 7, y: 21), CGPoint(x: 7, y: 12), CGPoint(x: 17, y: 12), CGPoint(x: 17, y: 21), CGPoint(x: 20, y: 21)] {
      path.addLine(to: point)
    }
    path.addCurve(to: CGPoint(x: 22, y: 19), control1: CGPoint(x: 21.1, y: 21), control2: CGPoint(x: 22, y: 20.1))
    path.closeSubpath()
    path.addRect(CGRect(x: 9, y: 19, width: 2, height: 2))
    path.addRect(CGRect(x: 11, y: 16, width: 2, height: 2))
    path.addRect(CGRect(x: 13, y: 19, width: 2, height: 2))
    return path.applying(CGAffineTransform(a: rect.width / 24, b: 0, c: 0, d: rect.height / 24, tx: rect.minX, ty: rect.minY))
  }
}

@MainActor
enum TripNavigator {
  static func open(_ address: String, point: KXPoint? = nil, failed: @escaping (String) -> Void) {
    let provider = UserDefaults.standard.string(forKey: "kxMapProvider") ?? "Apple"
    let destination = point.map { "\($0.lat),\($0.lon)" } ?? address
    var base = "https://maps.apple.com/"
    var items = ["daddr": destination, "dirflg": "d"]
    switch provider {
    case "Google":
      base = "https://www.google.com/maps/dir/"
      items = ["api": "1", "destination": destination, "travelmode": "driving"]
    case "Waze":
      base = "https://waze.com/ul"
      items = [point == nil ? "q" : "ll": destination, "navigate": "yes"]
    case "Mapy.com":
      if let point {
        base = "https://mapy.com/fnc/v1/showmap"
        items = ["center": "\(point.lon),\(point.lat)", "zoom": "18", "marker": "true"]
      } else {
        base = "https://mapy.com/fnc/v1/search"
        items = ["query": address]
      }
    default: break
    }
    var components = URLComponents(string: base)
    components?.queryItems = items.map { URLQueryItem(name: $0.key, value: $0.value) }
    guard let url = components?.url else { failed(TripMapError.provider.localizedDescription); return }
    UIApplication.shared.open(url) { ok in
      if !ok { failed(TripMapError.provider.localizedDescription) }
    }
  }
}

/// One-shot GPS for FuelFinder. Repeated fixes are used only on the visible active trip.
final class TripGPS: NSObject, ObservableObject, CLLocationManagerDelegate {
  @Published var fix: CLLocation?
  @Published var failure: String?
  private let manager = CLLocationManager()
  private var continuous = false
  private var pending = false
  private var deadline: Task<Void, Never>?

  override init() {
    super.init()
    manager.delegate = self
    manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
    manager.distanceFilter = 25
  }
  func request(continuous: Bool = false) {
    stop()
    self.continuous = continuous
    pending = true
    failure = nil
    fix = nil
    if !continuous, [.authorizedAlways, .authorizedWhenInUse].contains(manager.authorizationStatus),
       let recent = manager.location, (0...65).contains(recent.horizontalAccuracy),
       abs(recent.timestamp.timeIntervalSinceNow) < 10 {
      fix = recent; pending = false; return
    }
    if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
    else { locationManagerDidChangeAuthorization(manager) }
  }
  func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
    guard pending else { return }
    switch manager.authorizationStatus {
    case .authorizedAlways, .authorizedWhenInUse:
      if continuous { manager.startUpdatingLocation() }
      else {
        manager.requestLocation()
        deadline?.cancel()
        deadline = Task { @MainActor [weak self] in
          do { try await Task.sleep(for: .seconds(10)) } catch { return }
          guard let self, self.pending else { return }
          self.stop(); self.failure = TripMapError.location.localizedDescription
        }
      }
    case .denied, .restricted: stop(); failure = TripMapError.location.localizedDescription
    default: break
    }
  }
  func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
    guard pending, let recent = locations.last, recent.horizontalAccuracy >= 0,
          abs(recent.timestamp.timeIntervalSinceNow) < 60 else {
      if pending && !continuous { stop(); failure = TripMapError.location.localizedDescription }
      return
    }
    fix = recent
    if !continuous { stop() }
  }
  func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
    guard pending else { return }
    failure = TripMapError.location.localizedDescription
    if !continuous { stop() }
  }
  func stop() { pending = false; deadline?.cancel(); deadline = nil; manager.stopUpdatingLocation() }
}

struct TripShape: Sendable { var line: [KXPoint] = []; var meters = 0.0 }

/// Coordinates only. Keep the route cache in memory, and share request slots with FuelFinder.
actor TripRoad {
  static let shared = TripRoad()
  private var lastStart = Date.distantPast
  private let requestSlots = KXMapSlots(limit: 2)
  private let startSlot = KXMapSlots(limit: 1)
  private let session = URLSession(configuration: .ephemeral)
  private struct MatrixKey: Hashable { let points: [KXPoint]; let nearby: Bool }
  private var routeCache = KXMapCache<[KXPoint], TripShape>(capacity: 12, lifetime: 10 * 60)
  private var matrixCache = KXMapCache<MatrixKey, Matrix>(capacity: 12, lifetime: 3 * 60)
  private struct PathResponse: Decodable {
    struct Path: Decodable {
      struct Shape: Decodable { let coordinates: [[Double]] }
      let geometry: Shape
      let distance: Double
    }
    let routes: [Path]
  }
  struct Matrix: Decodable, Sendable {
    let distances: [[Double?]]
    let durations: [[Double?]]
    func edge(_ a: Int, _ b: Int) -> (meters: Double, seconds: Double)? {
      guard distances.indices.contains(a), durations.indices.contains(a),
            distances[a].indices.contains(b), durations[a].indices.contains(b),
            let d = distances[a][b], let s = durations[a][b], d.isFinite, s.isFinite, d >= 0, s >= 0 else { return nil }
      return (d, s)
    }
  }

  private func request<T: Decodable>(_ path: String, _ points: [KXPoint], _ query: String) async throws -> T {
    try Task.checkCancellation()
    guard !points.isEmpty, points.allSatisfy(\.valid) else { throw TripMapError.route }
    let coords = points.map { String(format: "%.5f,%.5f", locale: Locale(identifier: "en_US_POSIX"), $0.lon, $0.lat) }
      .joined(separator: ";")
    guard let url = URL(string: "https://router.project-osrm.org/\(path)/v1/driving/\(coords)?\(query)") else { throw TripMapError.route }
    try await requestSlots.acquire()
    do {
      try await startSlot.acquire()
      do {
        // Reserve a start only after waiting. A canceled search cannot delay the next one.
        let pause = max(0, lastStart.addingTimeInterval(1.1).timeIntervalSinceNow)
        if pause > 0 { try await Task.sleep(for: .seconds(pause)) }
        try Task.checkCancellation()
        lastStart = .now
        await startSlot.release()
      } catch { await startSlot.release(); throw error }
      var request = URLRequest(url: url, timeoutInterval: 12)
      request.setValue("KurierX (iOS; github.com/Z1len/KurierX)", forHTTPHeaderField: "User-Agent")
      let (data, response) = try await session.data(for: request)
      try Task.checkCancellation()
      guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw TripMapError.route }
      let result = try JSONDecoder().decode(T.self, from: data)
      await requestSlots.release()
      return result
    } catch { await requestSlots.release(); throw error }
  }

  private func cachePoints(_ points: [KXPoint]) -> [KXPoint] {
    points.map { KXPoint(lat: ($0.lat * 100_000).rounded() / 100_000, lon: ($0.lon * 100_000).rounded() / 100_000) }
  }

  func table(_ points: [KXPoint], nearby: Bool) async throws -> Matrix {
    try Task.checkCancellation()
    let key = MatrixKey(points: cachePoints(points), nearby: nearby)
    if let hit = matrixCache.value(for: key) { return hit }
    let result: Matrix = try await request("table", points, "annotations=distance,duration" + (nearby ? "&sources=0" : ""))
    try Task.checkCancellation()
    matrixCache.insert(result, for: key)
    return result
  }

  func route(_ points: [KXPoint]) async throws -> TripShape {
    try Task.checkCancellation()
    let key = cachePoints(points)
    if let hit = routeCache.value(for: key) { return hit }
    guard points.count > 1 else { throw TripMapError.route }
    var result = TripShape()
    for i in stride(from: 0, to: points.count - 1, by: 55) {
      let block = Array(points[i..<min(i + 56, points.count)])
      let response: PathResponse = try await request("route", block, "overview=simplified&geometries=geojson&steps=false")
      try Task.checkCancellation()
      guard let hit = response.routes.first, hit.distance.isFinite, hit.distance >= 0 else { throw TripMapError.route }
      result.meters += hit.distance
      for pair in hit.geometry.coordinates where pair.count >= 2 {
        let p = KXPoint(lat: pair[1], lon: pair[0])
        if p.valid { result.line.append(p) }
      }
    }
    guard result.line.count >= 2 else { throw TripMapError.route }
    routeCache.insert(result, for: key)
    return result
  }
}

/// Uses anonymous distance samples only. An estimated duration is saved after a distinct departure.
struct TripMotion {
  private var previousTime = Date.distantPast
  private var since: Date?
  private var dwellReadings = 0
  private var awayReadings = 0
  private var near = 0
  private var leaving = false
  private var approach = 0
  private var previousDistance = Double.infinity
  private var address = ""

  mutating func receive(_ location: CLLocation, key: String, point: KXPoint, next: KXPoint?) -> (duration: TimeInterval?, advance: Bool) {
    if key != address { self = TripMotion(); address = key }
    let time = location.timestamp, accuracy = location.horizontalAccuracy
    let stale = time.timeIntervalSince(previousTime)
    guard stale > 0 else { return (nil, false) }
    previousTime = time
    let distance = point.location.distance(from: location)
    var duration: TimeInterval?
    if stale > 60 || !(0...30).contains(accuracy) || !distance.isFinite {
      since = nil; dwellReadings = 0; awayReadings = 0
    }
    if (0...30).contains(accuracy), distance.isFinite {
      if distance + accuracy < 85 {
        if since == nil { since = time }
        dwellReadings += 1; awayReadings = 0
      } else if let start = since, distance - accuracy > 110 {
        awayReadings += 1
        if awayReadings >= 2 {
          let elapsed = time.timeIntervalSince(start)
          if dwellReadings >= 3 && (60...7200).contains(elapsed) { duration = elapsed }
          since = nil; dwellReadings = 0; awayReadings = 0
        }
      }
    }
    if stale > 100 || !(0...35).contains(accuracy) || (next?.meters(point) ?? 0) < 135 {
      near = 0; leaving = false; approach = 0; previousDistance = .infinity
    }
    guard let next, (0...35).contains(accuracy), next.meters(point) >= 135 else { return (duration, false) }
    let ahead = next.location.distance(from: location)
    if distance + accuracy <= 90 {
      near += 1; leaving = false; approach = 0
    } else if near < 2 { near = 0 }
    else if distance - accuracy >= 105 {
      if leaving && ahead < previousDistance - 14 { approach += 1 }
      else if !leaving || ahead > previousDistance + 10 { approach = 0 }
      leaving = true
    }
    previousDistance = ahead
    return (duration, leaving && approach >= 2 && ahead + accuracy < 185 && ahead < distance)
  }
}
