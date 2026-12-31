import SwiftUI
import MapKit
import CoreLocation

struct FuelStation: Decodable, Identifiable, Sendable {
  let id, name, brand, address: String
  let lat, lon: Double
  var point: KXPoint { KXPoint(lat: lat, lon: lon) }
}

struct FuelResult: Identifiable, Sendable {
  let station: FuelStation
  let distance: Double
  var travel: Double?
  var detour: Double?
  var extra: Double?
  var leg: Int?
  var id: String { station.id }
  var rank: Double { detour ?? travel ?? distance }
}

enum FuelRanking {
  private static let cachedCatalog: Result<[FuelStation], Error> = Result {
    struct Catalog: Decodable { let stations: [FuelStation] }
    guard let url = Bundle.main.url(forResource: "stations", withExtension: "json") else { throw TripMapError.station }
    return try JSONDecoder().decode(Catalog.self, from: Data(contentsOf: url)).stations.filter { $0.point.valid }
  }
  static func catalog() throws -> [FuelStation] { try cachedCatalog.get() }

  static func nearby(_ start: KXPoint, stations: [FuelStation]) -> [FuelResult] {
    var results: [FuelResult] = stations.map { station in
      FuelResult(station: station, distance: station.point.meters(start))
    }
    results.sort { (left: FuelResult, right: FuelResult) -> Bool in
      if left.distance != right.distance { return left.distance < right.distance }
      return left.id < right.id
    }
    return Array(results.prefix(24))
  }

  /// Pick a candidate on every leg, then fill the remaining slots by extra distance.
  static func corridor(_ path: [KXPoint], stations: [FuelStation]) -> [FuelStation] {
    guard path.count > 1, stations.count > 36 else { return stations }
    let distance = path.map { p in stations.map { p.meters($0.point) } }
    var score = [Double](repeating: .infinity, count: stations.count)
    var chosen = [Int]()
    for i in 0..<(path.count - 1) {
      let direct = path[i].meters(path[i + 1])
      var nearest = 0, cost = Double.infinity
      for j in stations.indices {
        let extra = distance[i][j] + distance[i + 1][j] - direct
        score[j] = min(score[j], extra)
        if extra < cost { nearest = j; cost = extra }
      }
      if !chosen.contains(nearest) { chosen.append(nearest) }
    }
    let closest = stations.indices.sorted { distance[0][$0] < distance[0][$1] }
    for i in closest.prefix(5) where !chosen.contains(i) { chosen.append(i) }
    for i in stations.indices.sorted(by: { score[$0] < score[$1] }) where !chosen.contains(i) {
      if chosen.count >= 36 { break }
      chosen.append(i)
    }
    return chosen.prefix(36).map { stations[$0] }
  }

  static func rank(_ path: [KXPoint], stations: [FuelStation],
                   progress: (@Sendable ([FuelResult]) async -> Void)? = nil) async throws -> [FuelResult] {
    try Task.checkCancellation()
    guard let start = path.first else { throw TripMapError.address }
    guard !stations.isEmpty else { return [] }
    if path.count == 1 {
      let hits = nearby(start, stations: stations)
      let table = try await TripRoad.shared.table([start] + hits.map { $0.station.point }, nearby: true)
      try Task.checkCancellation()
      let results = hits.indices.compactMap { i -> FuelResult? in
        guard let leg = table.edge(0, i + 1) else { return nil }
        return FuelResult(station: hits[i].station, distance: leg.meters, travel: leg.seconds)
      }
      if results.isEmpty { throw TripMapError.route }
      return ordered(results)
    }
    var found = [String: FuelResult]()
    var meters = 0.0, seconds = 0.0
    for first in stride(from: 0, to: path.count - 1, by: 24) {
      try Task.checkCancellation()
      let part = Array(path[first..<min(first + 25, path.count)])
      let candidates = corridor(part, stations: stations)
      let matrix = try await TripRoad.shared.table(part + candidates.map(\.point), nearby: false)
      try Task.checkCancellation()
      for i in 0..<(part.count - 1) {
        guard let direct = matrix.edge(i, i + 1) else { throw TripMapError.route }
        for j in candidates.indices {
          let station = candidates[j]
          guard let to = matrix.edge(i, part.count + j), let back = matrix.edge(part.count + j, i + 1) else { continue }
          let hit = FuelResult(station: station, distance: meters + to.meters, travel: seconds + to.seconds,
                               detour: max(0, to.seconds + back.seconds - direct.seconds) + 300,
                               extra: max(0, to.meters + back.meters - direct.meters), leg: first + i)
          if let current = found[station.id], current.rank <= hit.rank { continue }
          found[station.id] = hit
        }
        meters += direct.meters
        seconds += direct.seconds
      }
      if let progress, !found.isEmpty { await progress(ordered(Array(found.values))) }
    }
    if found.isEmpty { throw TripMapError.route }
    return ordered(Array(found.values))
  }

  private static func ordered(_ results: [FuelResult]) -> [FuelResult] {
    results.sorted {
      if $0.rank != $1.rank { return $0.rank < $1.rank }
      if $0.distance != $1.distance { return $0.distance < $1.distance }
      return $0.id < $1.id
    }
  }
}

struct FuelFinderView: View {
  private let depot: String?
  private let knownPoints: [String: KXPoint]
  private let stopNumbers: [Int]
  private struct SearchInput: Sendable {
    let id: UUID
    let start: String
    let destinations: [String]
    let euro, robin: Bool
  }
  @State private var mode: Int
  @State private var stops: [String]
  @State private var includeDepot = true
  @State private var start = ""
  @State private var end = ""
  @State private var euro = true
  @State private var robin = true
  @State private var limit = 0
  @State private var results: [FuelResult] = []
  @State private var waypoints: [String] = []
  @State private var path: [KXPoint] = []
  @State private var warning = ""
  @State private var busy = false
  @State private var stage = ""
  @State private var generation = UUID()
  @State private var waitingForGPS: SearchInput?
  @State private var task: Task<Void, Never>?
  @State private var chosen: String?
  @State private var expanded = true
  @State private var otherStations = false
  @AppStorage("kxMapProvider") private var mapProvider = "Apple"
  @StateObject private var gps = TripGPS()

  init(stops: [String] = [], depot: String? = nil, knownPoints: [String: KXPoint] = [:], stopNumbers: [Int] = []) {
    self.depot = depot
    self.knownPoints = knownPoints
    self.stopNumbers = stopNumbers
    _stops = State(initialValue: stops)
    _mode = State(initialValue: stops.isEmpty ? 0 : 2)
  }

  private var shown: [FuelResult] { results.filter { limit == 0 || $0.distance <= Double(limit) * 1000 } }
  private var destinations: [String] {
    if mode == 0 { return [] }
    if mode == 1 { return [end] }
    if let depot, includeDepot { return stops + [depot] }
    return stops
  }
  var body: some View {
    ScrollView {
      LazyVStack(alignment: .leading, spacing: 14) {
        HStack {
          KXHeader(title: "FuelFinder")
          KXIconButton(title: "Адреса и навигатор", icon: "slider.horizontal.3", disabled: busy) {
            expanded.toggle()
          }
        }
        HStack {
          Text(stops.isEmpty ? "ПОИСК АЗС" : "ТРАССА / \(stops.count) ТОЧЕК")
            .font(.caption.bold()).tracking(1).foregroundStyle(Color.kxGreen)
          Spacer()
          Text(stops.isEmpty ? "Отдельный поиск" : "В пути")
            .font(.caption).foregroundStyle(.secondary)
        }
        if stops.isEmpty || expanded {
          Picker("Режим", selection: $mode) {
            Text("Рядом").tag(0)
            Text("По пути").tag(1)
            if !stops.isEmpty { Text("Кольцо").tag(2) }
          }
          .pickerStyle(.segmented)
          .disabled(busy)
        }
        brandFilters
        if expanded || results.isEmpty { controls }
        if busy {
          KXCard {
            VStack(alignment: .leading, spacing: 10) {
              HStack { ProgressView(); Text(stage).font(.subheadline.bold()) }
              if !results.isEmpty && results.allSatisfy({ $0.travel == nil }) {
                Text("Пока показаны ближайшие АЗС по прямой.").font(.caption).foregroundStyle(.secondary)
              }
              KXSecondaryButton(title: "Остановить поиск", icon: "stop.fill", compact: true) { stop() }
            }
          }
        }
        if !warning.isEmpty { Text(warning).font(.footnote).foregroundStyle(.orange) }
        if let hit = shown.first(where: { $0.id == chosen }) ?? shown.first {
          result(hit)
          if otherStations {
            Text("Другие АЗС").font(.title3.bold())
            ForEach(shown.filter { $0.id != hit.id }) { row in
              Button { chosen = row.id; otherStations = false } label: { summary(row) }.buttonStyle(.plain)
            }
          }
        } else if !results.isEmpty {
          KXCard {
            VStack(alignment: .leading, spacing: 12) {
              Text("В пределах \(limit) км среди найденных АЗС нет подходящих.").foregroundStyle(.secondary)
              KXSecondaryButton(title: "Показать без ограничения", icon: "line.3.horizontal.decrease.circle") { limit = 0 }
            }
          }
        }
        Text("Каталог ČEPRO от 29.04.2026").font(.caption).foregroundStyle(.secondary)
      }.padding(18)
    }
    .kxPageBackground()
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton(enabled: !stops.isEmpty || depot != nil)
    .toolbar(stops.isEmpty && depot == nil ? .hidden : .visible, for: .navigationBar)
    .kxKeyboardDismissal()
    .onDisappear { stop() }
    .onChange(of: mode) { _, _ in resetResults() }
    .onChange(of: euro) { _, _ in resetResults() }
    .onChange(of: robin) { _, _ in resetResults() }
    .onChange(of: start) { _, _ in resetResults() }
    .onChange(of: end) { _, _ in resetResults() }
    .onChange(of: stops) { _, _ in resetResults() }
    .onChange(of: includeDepot) { _, _ in resetResults() }
    .onChange(of: limit) { _, _ in chosen = nil; otherStations = false }
    .onReceive(gps.$fix) { fix in
      guard busy, let input = waitingForGPS, generation == input.id, let c = fix?.coordinate else { return }
      waitingForGPS = nil; gps.stop()
      search(from: KXPoint(lat: c.latitude, lon: c.longitude), input: input)
    }
    .onReceive(gps.$failure) { message in
      if let message, busy, waitingForGPS != nil { warning = message; stop() }
    }
  }

  private var brandFilters: some View {
    HStack(spacing: 7) {
      KXChip(title: "EuroOil", selected: euro) { euro.toggle() }
      KXChip(title: "RoBiN OIL", selected: robin) { robin.toggle() }
      Spacer(minLength: 0)
      Menu {
        Picker("Максимум до АЗС", selection: $limit) {
          ForEach([0,5,10,20,30,50,100], id: \.self) { value in
            Text(value == 0 ? "Без ограничения" : "\(value) км").tag(value)
          }
        }
      } label: {
        HStack(spacing: 4) {
          Image(systemName: "speedometer")
          Text(limit == 0 ? "∞ км" : "\(limit) км")
          Image(systemName: "chevron.down").font(.caption2.bold())
        }
      }
      .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true, fullWidth: false))
    }
    .disabled(busy)
  }

  private var controls: some View {
    VStack(alignment: .leading, spacing: 12) {
      KXInput(title: "Старт · пусто для GPS", text: $start)
      if mode == 1 { KXInput(title: "Куда едем", text: $end) }
      if mode == 2 {
        KXCard {
          DisclosureGroup {
            VStack(spacing: 10) {
              ForEach(stops.indices, id: \.self) { i in KXInput(title: "Точка \(i+1)", text: $stops[i]) }
              Text("Правки действуют только для поиска АЗС.").font(.caption).foregroundStyle(.secondary)
            }.padding(.top, 10)
          } label: {
            Label("Проверить адреса · \(stops.count)", systemImage: "point.topleft.down.curvedto.point.bottomright.up")
              .font(.subheadline.bold()).foregroundStyle(.white)
          }
        }
        if depot != nil { Toggle("Учесть возврат на склад", isOn: $includeDepot) }
      }
      HStack {
        Label("Навигатор", systemImage: "location.fill").font(.subheadline.bold())
        Spacer()
        TripNavigationPicker().labelsHidden()
      }
      .padding(12)
      .background(Color.kxSurface, in: RoundedRectangle(cornerRadius: 14))
      Text("Адреса обрабатывает Apple, координаты для расчёта дорог получает OSRM.").font(.caption).foregroundStyle(.secondary)
      KXPrimaryButton(title: busy ? "Ищу АЗС…" : (mode == 2 ? "Найти по кольцу" : mode == 1 ? "Найти по пути" : "Найти рядом"), icon: "fuelpump.fill", disabled: (!euro && !robin) || destinations.contains { $0.trimmingCharacters(in: .whitespaces).isEmpty }) {
        stop()
        KXKeyboard.dismiss()
        warning = ""; results = []; chosen = nil; otherStations = false; path = []; busy = true
        let input = SearchInput(id: UUID(), start: start.trimmingCharacters(in: .whitespacesAndNewlines),
                                destinations: destinations, euro: euro, robin: robin)
        generation = input.id; waypoints = input.destinations
        if input.start.isEmpty {
          stage = "Определяю местоположение…"; waitingForGPS = input; gps.request()
        } else { search(from: nil, input: input) }
      }
      if !euro && !robin { Text("Выбери хотя бы одну сеть АЗС.").font(.caption).foregroundStyle(Color.kxGreen) }
    }.disabled(busy)
  }

  private func result(_ hit: FuelResult) -> some View {
    VStack(alignment: .leading, spacing: 12) {
      FuelMap(hit: hit, path: path).frame(height: 226).clipShape(RoundedRectangle(cornerRadius: 16)).id(hit.id)
      if let leg = hit.leg, waypoints.indices.contains(leg) {
        HStack {
          Text(legTitle(leg)).font(.title3.bold())
          Spacer(minLength: 0)
          Label("По пути", systemImage: "checkmark")
            .font(.caption.bold())
            .foregroundStyle(Color(red: 83 / 255, green: 222 / 255, blue: 178 / 255))
            .padding(.horizontal, 10).padding(.vertical, 5)
            .background(Color(red: 17 / 255, green: 43 / 255, blue: 37 / 255), in: RoundedRectangle(cornerRadius: 8))
        }
        Text("Дальше · \(waypoints[leg])").font(.caption).foregroundStyle(.secondary)
      } else {
        HStack {
          Text("Ближайшие АЗС").font(.title3.bold())
          Spacer()
          Text(hit.travel == nil ? "По прямой" : "По дороге").font(.caption).foregroundStyle(.secondary)
        }
      }
      KXCard {
        VStack(alignment: .leading, spacing: 12) {
          stationLabel(hit, selected: true)
          if let detour = hit.detour {
            Divider()
            HStack {
              metric("+" + km(hit.extra ?? 0), title: "К маршруту")
              Spacer()
              metric("5 мин", title: "Заправка")
              Spacer()
              metric(km(hit.distance), title: "До АЗС")
            }
            Label("В \(minutes(detour)) включены заезд и заправка.", systemImage: "clock")
              .font(.caption).foregroundStyle(.secondary)
          }
        }
      }
      HStack(spacing: 9) {
        if shown.count > 1 {
          KXSecondaryButton(title: otherStations ? "Свернуть" : "Другие АЗС", icon: "list.bullet") { otherStations.toggle() }
        }
        KXPrimaryButton(title: "Открыть в \(mapProvider)", icon: "location.fill") {
          TripNavigator.open(hit.station.address, point: hit.station.point) { warning = $0 }
        }
      }
      Text("Навигатор откроет только АЗС. Сменить навигатор можно в фильтрах.")
        .font(.caption).foregroundStyle(.secondary)
    }
  }

  private func legTitle(_ leg: Int) -> String {
    if mode == 1 { return "По пути к цели" }
    if leg == 0 { return "Перед доставкой №\(stopNumbers.first ?? 1)" }
    let number = stopNumbers.indices.contains(leg - 1) ? stopNumbers[leg - 1] : leg
    return "После доставки №\(number)"
  }

  private func metric(_ value: String, title: String) -> some View {
    VStack(alignment: .leading, spacing: 4) {
      Text(value).font(.subheadline.bold())
      Text(title).font(.caption).foregroundStyle(.secondary)
    }
  }

  private func summary(_ row: FuelResult) -> some View {
    stationLabel(row, selected: false)
      .padding(14).background(Color.kxSurface, in: RoundedRectangle(cornerRadius: 14))
      .overlay(RoundedRectangle(cornerRadius: 14).stroke(Color.kxOutline, lineWidth: 1))
  }

  private func stationLabel(_ row: FuelResult, selected: Bool) -> some View {
    HStack(spacing: 10) {
      Image(systemName: "fuelpump.fill")
        .font(.system(size: 21))
        .foregroundStyle(selected ? Color.kxGreen : .blue)
        .frame(width: 42, height: 42)
        .background((selected ? Color.kxGreen : .blue).opacity(0.11), in: RoundedRectangle(cornerRadius: 13))
      VStack(alignment: .leading, spacing: 4) {
        Text("\(row.station.brand == "RobinOil" ? "RoBiN OIL" : row.station.brand) · \(row.station.name)")
          .font(.subheadline.bold()).lineLimit(2)
        Text(row.station.address).font(.caption).foregroundStyle(.secondary).lineLimit(selected ? 3 : 2)
      }
      Spacer(minLength: 0)
      VStack(alignment: .trailing, spacing: 4) {
        if let delay = row.detour {
          Text("+\(minutes(delay))")
            .foregroundStyle(Color(red: 83 / 255, green: 222 / 255, blue: 178 / 255)).bold()
        }
        Text(km(row.distance)).font(.subheadline.bold())
        Text(row.travel.map(minutes) ?? "по прямой").font(.caption)
      }.fixedSize()
    }
  }

  private func stop() {
    generation = UUID(); waitingForGPS = nil
    task?.cancel(); task = nil; gps.stop(); busy = false; stage = ""
  }
  private func resetResults() {
    stop()
    results = []; chosen = nil; path = []; warning = ""
    otherStations = false; expanded = true
  }
  private func km(_ meters: Double) -> String { KXFormat.number(meters / 1000) + " км" }
  private func minutes(_ seconds: Double) -> String { "\(Int(ceil(seconds / 60))) мин" }

  private func search(from gpsPoint: KXPoint?, input: SearchInput) {
    stage = gpsPoint == nil ? "Нахожу точку старта…" : "Показываю ближайшие АЗС…"
    task = Task { @MainActor in
      defer { if generation == input.id { busy = false; stage = ""; task = nil } }
      do {
        await KXGeocoding.shared.seed(knownPoints)
        let origin: KXPoint
        if let gpsPoint { origin = gpsPoint } else { origin = try await KXPoint.resolve(input.start) }
        try Task.checkCancellation()
        guard generation == input.id else { return }
        let stations = try FuelRanking.catalog().filter { ($0.brand == "EuroOil" && input.euro) || ($0.brand == "RobinOil" && input.robin) }
        path = [origin]
        results = FuelRanking.nearby(origin, stations: stations)
        // The bundled catalog is usable immediately; these rows explicitly say "по прямой".
        expanded = false
        guard !stations.isEmpty else { warning = "В каталоге нет АЗС выбранных сетей."; return }
        stage = input.destinations.isEmpty ? "Уточняю расстояния по дорогам…" : "Нахожу адреса трассы…"
        let stops = try await KXGeocoding.shared.resolveAll(input.destinations)
        try Task.checkCancellation()
        guard generation == input.id else { return }
        let route = [origin] + stops
        path = route
        stage = "Уточняю расстояния по дорогам…"
        let hits = try await FuelRanking.rank(route, stations: stations) { partial in
          await MainActor.run {
            guard generation == input.id, !Task.isCancelled else { return }
            results = partial
            if let selected = chosen, !partial.contains(where: { $0.id == selected }) { chosen = nil }
          }
        }
        try Task.checkCancellation()
        guard generation == input.id else { return }
        results = hits
        if let selected = chosen, !hits.contains(where: { $0.id == selected }) { chosen = nil }
      } catch {
        if !Task.isCancelled, generation == input.id {
          if results.isEmpty { warning = "Проверь старт, GPS и каталог АЗС."; expanded = true }
          else if results.contains(where: { $0.travel != nil }) {
            warning = "Уточнена только часть трассы. Показаны рассчитанные заезды; попробуй обновить поиск."
          } else if !input.destinations.isEmpty, path.count == 1 {
            warning = "Не удалось найти все адреса трассы. Сейчас показаны ближайшие к старту АЗС по прямой. Проверь адреса и повтори поиск."
          } else {
            warning = "Сервис дорог не ответил. Сейчас показаны ближайшие к старту АЗС по прямой."
          }
        }
      }
    }
  }
}

private struct FuelMap: View {
  let hit: FuelResult
  let path: [KXPoint]
  @State private var line: [KXPoint] = []
  private struct Request: Hashable { let points: [KXPoint]; let road: Bool }
  private var segment: [KXPoint] {
    guard let first = path.first else { return [] }
    if let leg = hit.leg, path.indices.contains(leg+1) { return [path[leg], hit.station.point, path[leg+1]] }
    return [first, hit.station.point]
  }
  var body: some View {
    Map {
      if let start = segment.first { Marker("Отсюда", coordinate: start.coordinate).tint(.blue) }
      if segment.count == 3 { Marker("Далее", coordinate: segment[2].coordinate).tint(.purple) }
      Marker(hit.station.brand, systemImage: "fuelpump.fill", coordinate: hit.station.point.coordinate).tint(.green)
      if !line.isEmpty { MapPolyline(coordinates: line.map(\.coordinate)).stroke(.blue, lineWidth: 2.5) }
    }.task(id: Request(points: segment, road: hit.travel != nil)) {
      line = []
      if hit.travel != nil, let route = try? await TripRoad.shared.route(segment), !Task.isCancelled { line = route.line }
    }
  }
}
