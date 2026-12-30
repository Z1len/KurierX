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
    let parts = address.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
    if parts.count == 2, let lat = Double(parts[0]), let lon = Double(parts[1]) {
      let point = KXPoint(lat: lat, lon: lon)
      if point.valid { return point }
    }
    guard !address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw TripMapError.address }
    let places = try await CLGeocoder().geocodeAddressString(address + ", Česko")
    guard let hit = places.first(where: { $0.isoCountryCode == "CZ" }),
          let c = hit.location?.coordinate else { throw TripMapError.address }
    return KXPoint(lat: c.latitude, lon: c.longitude)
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

  override init() {
    super.init()
    manager.delegate = self
    manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
    manager.distanceFilter = 25
  }
  func request(continuous: Bool = false) {
    self.continuous = continuous
    pending = true
    failure = nil
    fix = nil
    if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() }
    else { locationManagerDidChangeAuthorization(manager) }
  }
  func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
    guard pending else { return }
    switch manager.authorizationStatus {
    case .authorizedAlways, .authorizedWhenInUse:
      if continuous { manager.startUpdatingLocation() } else { manager.requestLocation() }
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
  func stop() { pending = false; manager.stopUpdatingLocation() }
}

struct TripShape: Sendable { var line: [KXPoint] = []; var meters = 0.0 }

/// Coordinates only. Keep the route cache in memory, and share request slots with FuelFinder.
actor TripRoad {
  static let shared = TripRoad()
  private var next = Date.distantPast
  private let session = URLSession(configuration: .ephemeral)
  private var cache: [[KXPoint]: TripShape] = [:]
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
            let d = distances[a][b], let s = durations[a][b], d >= 0, s >= 0 else { return nil }
      return (d, s)
    }
  }

  private func request<T: Decodable>(_ path: String, _ points: [KXPoint], _ query: String) async throws -> T {
    let coords = points.map { String(format: "%.5f,%.5f", locale: Locale(identifier: "en_US_POSIX"), $0.lon, $0.lat) }
      .joined(separator: ";")
    guard let url = URL(string: "https://router.project-osrm.org/\(path)/v1/driving/\(coords)?\(query)") else { throw TripMapError.route }
    let pause = max(0, next.timeIntervalSinceNow)
    next = Date().addingTimeInterval(pause + 1.1)
    if pause > 0 { try await Task.sleep(nanoseconds: UInt64(pause * 1_000_000_000)) }
    try Task.checkCancellation()
    var request = URLRequest(url: url, timeoutInterval: 12)
    request.setValue("KurierX (iOS; github.com/Z1len/KurierX)", forHTTPHeaderField: "User-Agent")
    let (data, response) = try await session.data(for: request)
    guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw TripMapError.route }
    return try JSONDecoder().decode(T.self, from: data)
  }

  func table(_ points: [KXPoint], nearby: Bool) async throws -> Matrix {
    try await request("table", points, "annotations=distance,duration" + (nearby ? "&sources=0" : ""))
  }

  func route(_ points: [KXPoint]) async throws -> TripShape {
    if let hit = cache[points] { return hit }
    guard points.count > 1 else { throw TripMapError.route }
    var result = TripShape()
    for i in stride(from: 0, to: points.count - 1, by: 55) {
      let block = Array(points[i..<min(i + 56, points.count)])
      let response: PathResponse = try await request("route", block, "overview=simplified&geometries=geojson&steps=false")
      guard let hit = response.routes.first else { throw TripMapError.route }
      result.meters += hit.distance
      for pair in hit.geometry.coordinates where pair.count >= 2 {
        let p = KXPoint(lat: pair[1], lon: pair[0])
        if p.valid { result.line.append(p) }
      }
    }
    if cache.count >= 8 { cache.removeAll() }
    cache[points] = result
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
