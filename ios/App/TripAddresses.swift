import SwiftUI
import SwiftData
import MapKit
import CryptoKit
import FirebaseCore
import FirebaseAuth
import FirebaseFirestore

enum KXFlag: String, CaseIterable, Identifiable {
  case noLift = "NO_LIFT", lift = "LIFT", flats = "FLATS", house = "HOUSE", parking = "PARKING", walk = "WALK"
  var id: String { rawValue }
  var label: String {
    switch self {
    case .noLift: return "🚫 Нет лифта"
    case .lift: return "🛗 Есть лифт"
    case .flats: return "🏢 Многоквартирный"
    case .house: return "🏡 Частный дом"
    case .parking: return "🅿️ Сложная парковка"
    case .walk: return "🚶 Далеко пешком"
    }
  }
  var opposite: KXFlag? {
    switch self {
    case .noLift: return .lift
    case .lift: return .noLift
    case .flats: return .house
    case .house: return .flats
    default: return nil
    }
  }
  var warning: Bool { self == .walk || self == .noLift || self == .parking }

  static func merged(_ groups: Set<KXFlag>...) -> Set<KXFlag> {
    var answer: Set<KXFlag> = []
    for group in groups {
      for flag in group {
        if let opposite = flag.opposite, answer.contains(opposite) || group.contains(opposite) { continue }
        answer.insert(flag)
      }
    }
    return answer
  }
  static func caption(_ flags: Set<KXFlag>) -> String {
    allCases.filter(flags.contains).map(\.label).joined(separator: "  ·  ")
  }
}

struct KXPin: Codable, Identifiable, Hashable {
  var id = UUID().uuidString.lowercased()
  var kind: String
  var point: KXPoint
  var shared = false
  var own = true
  var label: String { kind == "ENTRANCE" ? "🚪 Вход" : "🅿️ Парковка" }
}

@Model
final class AddressMark {
  // Point recognition is a personal address tag; it is never sent with shared KXFlag reports.
  static let rohlikPointTag = "ROHLIK_POINT"
  @Attribute(.unique) var key: String
  var address: String
  var labels: [String] = []
  var note: String = ""
  var pins: Data?

  init(key: String, address: String) {
    self.key = key
    self.address = address
  }
  var flags: Set<KXFlag> { Set(labels.compactMap(KXFlag.init(rawValue:))) }
  var isRohlikPoint: Bool { labels.contains(Self.rohlikPointTag) }
  var points: [KXPin] {
    guard let pins else { return [] }
    return (try? JSONDecoder().decode([KXPin].self, from: pins)) ?? []
  }

  static func canonical(_ text: String) -> String {
    text.lowercased().decomposedStringWithCanonicalMapping
      .replacingOccurrences(of: #"\p{Mn}+"#, with: "", options: .regularExpression)
      .replacingOccurrences(of: #"\b(\d{3})\s+(\d{2})\b"#, with: "$1$2", options: .regularExpression)
      .replacingOccurrences(of: #"[^a-z0-9]+"#, with: " ", options: .regularExpression)
      .trimmingCharacters(in: .whitespaces)
  }
  private static func digest(_ text: String) -> String {
    SHA256.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
  }
  static var uid: String? { FirebaseApp.app() == nil ? nil : Auth.auth().currentUser?.uid }
  static var scope: String { digest(uid.map { "uid|" + $0 } ?? "local") + "." }
  static func hashFor(_ text: String) -> String { digest("kurierx.hints.v1|" + canonical(text)) }
  static func keyFor(_ text: String) -> String { scope + hashFor(text) }

  @MainActor static func lookup(_ address: String, _ context: ModelContext) throws -> AddressMark? {
    let identity = keyFor(address)
    var query = FetchDescriptor<AddressMark>(predicate: #Predicate { $0.key == identity })
    query.fetchLimit = 1
    return try context.fetch(query).first
  }

  /// Participates in the caller's save transaction so a scan and its local tag stay together.
  @MainActor static func recordRohlikPoint(_ address: String, context: ModelContext) throws {
    guard !canonical(address).isEmpty else { return }
    let existing = try lookup(address, context)
    let mark = existing ?? AddressMark(key: keyFor(address), address: address)
    if existing == nil { context.insert(mark) }
    if !mark.isRohlikPoint { mark.labels.append(rohlikPointTag) }
    if !canonical(mark.note).contains("rohlik point") {
      mark.note = [mark.note, "Rohlík Point"].filter { !$0.isEmpty }.joined(separator: "\n")
    }
  }

  @MainActor static func transfer(from: String, to: String, context: ModelContext) throws {
    guard keyFor(from) != keyFor(to), let old = try lookup(from, context) else { return }
    let existing = try lookup(to, context)
    let target = existing ?? AddressMark(key: keyFor(to), address: to)
    if existing == nil { context.insert(target) }
    let point = target.isRohlikPoint || old.isRohlikPoint
    target.labels = KXFlag.merged(target.flags, old.flags).map(\.rawValue)
    if point { target.labels.append(rohlikPointTag) }
    target.note = [target.note, old.note].filter { !$0.isEmpty }.joined(separator: "\n")
    target.pins = try JSONEncoder().encode(target.points + old.points)
    context.delete(old)
  }
}

struct TripHints {
  var mine = Set<KXFlag>()
  var others = Set<KXFlag>()
  var pins = [KXPin]()

  static func load(_ address: String) async throws -> TripHints {
    guard let user = AddressMark.uid else { return TripHints() }
    let ref = Firestore.firestore().collection("address_hints").document(AddressMark.hashFor(address))
    let reports = try await ref.collection("reports").order(by: "updatedAt", descending: true).limit(to: 80).getDocuments()
    var result = TripHints()
    for doc in reports.documents {
      let tags = (doc.data()["tags"] as? [String] ?? []).compactMap(KXFlag.init(rawValue:))
      if doc.documentID == user { result.mine = Set(tags) } else { result.others.formUnion(tags) }
    }
    let points = try await ref.collection("points").order(by: "updatedAt", descending: true).limit(to: 80).getDocuments()
    for doc in points.documents {
      let row = doc.data()
      guard let lat = row["lat"] as? Double, let lon = row["lon"] as? Double,
            let kind = row["kind"] as? String else { continue }
      let point = KXPoint(lat: lat, lon: lon)
      if point.valid {
        result.pins.append(KXPin(id: doc.documentID, kind: kind, point: point,
                                  shared: true, own: row["author"] as? String == user))
      }
    }
    guard AddressMark.uid == user else { throw AddressError.session }
    return result
  }

  static func publish(_ address: String, flags: Set<KXFlag> = [], pin: KXPin? = nil, remove: Bool = false) async throws {
    guard let user = AddressMark.uid else { throw AddressError.session }
    let hash = AddressMark.hashFor(address)
    let db = Firestore.firestore()
    let ref = db.collection("address_hints").document(hash)
    let batch = db.batch()
    var values = flags.map(\.rawValue)
    var action = values.isEmpty ? "REMOVE" : "PUBLISH"
    if let pin {
      guard pin.own else { throw AddressError.session }
      let target = ref.collection("points").document(pin.id)
      values = [pin.kind]; action = remove ? "POINT_REMOVE" : "POINT"
      if remove { batch.deleteDocument(target) } else {
        batch.setData(["kind": pin.kind, "lat": pin.point.lat, "lon": pin.point.lon,
          "author": user, "updatedAt": FieldValue.serverTimestamp()], forDocument: target)
      }
    } else {
      let target = ref.collection("reports").document(user)
      if values.isEmpty { batch.deleteDocument(target) }
      else { batch.setData(["tags": values, "updatedAt": FieldValue.serverTimestamp()], forDocument: target) }
    }
    batch.setData(["author": user, "action": action, "flags": values, "hash": hash,
      "createdAt": FieldValue.serverTimestamp()], forDocument: db.collection("addressEvents").document())
    try await batch.commit()
  }
}

enum AddressError: LocalizedError {
  case session
  var errorDescription: String? { "Для общих меток войди в аккаунт курьера." }
}

struct KXRohlikPointBadge: View {
  var body: some View {
    Label("Rohlík Point", systemImage: "shippingbox.fill")
      .font(.caption.bold())
      .foregroundStyle(Color(red: 0.56, green: 0.86, blue: 0.30))
      .padding(.horizontal, 10).padding(.vertical, 6)
      .background(Color(red: 0.12, green: 0.21, blue: 0.08), in: Capsule())
      .accessibilityLabel("Rohlík Point, постамат")
  }
}

struct AddressBookView: View {
  @SwiftData.Query(sort: \AddressMark.address) private var marks: [AddressMark]
  @SwiftData.Query(sort: \Customer.date, order: .reverse) private var customers: [Customer]
  @AppStorage("kxRouteMaps") private var maps = true
  @AppStorage("kxReadShared") private var read = true
  @AppStorage("kxTripArrival") private var arrival = false
  @AppStorage("kxTripAutoNext") private var autoNext = true
  @AppStorage("kxOpatoviceDepot") private var depot = ""
  @State private var search = ""
  @State private var onlyHard = false
  @State private var chosen: String?
  private var visible: [AddressMark] {
    let scope = AddressMark.scope
    let query = AddressMark.canonical(search)
    return marks.filter {
      $0.key.hasPrefix(scope) && (!onlyHard || $0.flags.contains(where: \.warning)) &&
      (query.isEmpty || AddressMark.canonical($0.address + " " + $0.note).contains(query))
    }
  }
  private var visits: [String: Int] {
    var result: [String: Int] = [:]
    for customer in customers where customer.deletedAt == nil && !customer.cancelled {
      result[AddressMark.canonical(customer.address), default: 0] += 1
    }
    return result
  }
  var body: some View {
    let history = visits
    ScrollView {
      LazyVStack(alignment: .leading, spacing: 14) {
        DisclosureGroup("Карта и общие метки") {
          VStack(alignment: .leading, spacing: 10) {
            Toggle("Карта трассы", isOn: $maps)
            Text("Карты Apple обрабатывают адреса. OSRM получает координаты остановок.").font(.caption)
            Toggle("Показывать метки курьеров", isOn: $read)
            Toggle("Подсказка о возврате на склад", isOn: $arrival)
            if arrival { Toggle("Автопереход к следующему адресу", isOn: $autoNext) }
            Text("GPS работает, пока открыта активная трасса. Автопереход сохраняет продолжительность остановки без истории перемещений.").font(.caption)
            TripNavigationPicker()
            KXInput(title: "Адрес склада в Opatovice", text: $depot)
            Text("Без адреса на карте показан центр Opatovice nad Labem.").font(.caption)
          }.padding(.top, 12)
        }
        KXInput(title: "Поиск или новый адрес", text: $search)
        if !AddressMark.canonical(search).isEmpty {
          KXPrimaryButton(title: "Открыть адрес", icon: "mappin.and.ellipse") {
            chosen = search.trimmingCharacters(in: .whitespacesAndNewlines)
          }
        }
        Toggle("Только сложные", isOn: $onlyHard)
        if visible.isEmpty { Text("Нет меток. Введи адрес или открой карточку заказа.").foregroundStyle(.secondary) }
        ForEach(visible) { mark in
          Button { chosen = mark.address } label: {
            KXCard {
              VStack(alignment: .leading, spacing: 7) {
                Text(mark.address).font(.headline)
                if mark.isRohlikPoint { KXRohlikPointBadge() }
                if !mark.flags.isEmpty { Text(KXFlag.caption(mark.flags)).font(.subheadline) }
                if !mark.note.isEmpty { Text(mark.note).font(.footnote) }
                Text("Точек · \(mark.points.count)    Заказов · \(history[AddressMark.canonical(mark.address), default: 0])")
                  .font(.caption).foregroundStyle(Color.kxGreen)
              }
            }
          }.buttonStyle(.plain)
        }
      }.padding(16)
    }
    .navigationTitle("Метки адресов")
    .navigationBarTitleDisplayMode(.inline)
    .kxPageBackground()
    .kxBackButton()
    .kxKeyboardDismissal()
    .sheet(isPresented: Binding(get: { chosen != nil }, set: { if !$0 { chosen = nil } })) {
      if let chosen { TripAddressEditor(address: chosen) }
    }
  }
}

struct TripAddressEditor: View {
  let address: String
  var position: KXPoint?
  @Environment(\.modelContext) private var context
  @Environment(\.dismiss) private var dismiss
  @AppStorage("kxRouteMaps") private var maps = true
  @AppStorage("kxReadShared") private var read = true
  @State private var personal = Set<KXFlag>()
  @State private var shared = Set<KXFlag>()
  @State private var note = ""
  @State private var rohlikPoint = false
  @State private var privatePins: [KXPin] = []
  @State private var common = TripHints()
  @State private var publicMode = false
  @State private var busy = false
  @State private var message = ""
  @State private var base: KXPoint?
  @State private var point: KXPoint?
  @State private var kind = "ENTRANCE"
  @State private var deletePin: KXPin?
  @State private var loaded = false
  @State private var owner = ""

  private var allPins: [KXPin] { privatePins + common.pins }
  private var labels: Set<KXFlag> { publicMode ? shared : personal }

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(alignment: .leading, spacing: 14) {
          Text(address).font(.title3.bold())
          if rohlikPoint { KXRohlikPointBadge() }
          if !message.isEmpty { Text(message).font(.footnote).foregroundStyle(.orange) }
          if maps { pinMap }
          if !allPins.isEmpty { pins }
          if AddressMark.uid != nil {
            Picker("Метки", selection: $publicMode) {
              Text("Личные").tag(false); Text("Общие").tag(true)
            }.pickerStyle(.segmented)
          }
          if publicMode {
            Text("Курьеры увидят только опубликованные метки. В Firebase уйдут хеш адреса, ID автора и выбранные метки.").font(.footnote)
            if !common.others.isEmpty { Text("От других курьеров · " + KXFlag.caption(common.others)).font(.footnote) }
            KXSecondaryButton(title: "Выбрать как в личных", icon: "doc.on.doc", compact: true) { shared = personal }
          } else {
            Toggle("Rohlík Point · постамат", isOn: $rohlikPoint)
            TextField("Личная заметка", text: $note, axis: .vertical)
              .lineLimit(2...5).textFieldStyle(.roundedBorder)
            Text("Метка и заметка сохраняются для этого адреса на iPhone.")
              .font(.caption).foregroundStyle(.secondary)
            Text("Не добавляй имена, коды и телефоны.").font(.caption).foregroundStyle(.secondary)
          }
          flags
          if busy { ProgressView() }
          KXPrimaryButton(title: publicMode ? (shared.isEmpty ? "Снять публикацию" : "Опубликовать метки") : "Сохранить у себя", disabled: busy || !loaded) {
            if publicMode { publish() } else { save() }
          }
        }.padding(16).disabled(busy)
      }
      .kxPageBackground()
      .navigationTitle("Метки адреса")
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .kxKeyboardDismissal()
      .task {
        do {
          owner = AddressMark.scope
          let row = try AddressMark.lookup(address, context)
          personal = row?.flags ?? []; note = row?.note ?? ""; privatePins = row?.points ?? []
          rohlikPoint = row?.isRohlikPoint ?? false
          loaded = true
        } catch { message = "Ошибка чтения личных меток."; return }
        base = position
        if maps && base == nil { base = try? await KXPoint.resolve(address) }
        if read, AddressMark.uid != nil {
          do { common = try await TripHints.load(address); shared = common.mine }
          catch { message = "Нет связи с общей базой." }
        }
      }
      .confirmationDialog("Удалить точку?", isPresented: Binding(get: { deletePin != nil }, set: { if !$0 { deletePin = nil } }), presenting: deletePin) { pin in
        Button("Удалить", role: .destructive) {
          if pin.shared { publish(pin: pin, remove: true) }
          else { privatePins.removeAll { $0.id == pin.id }; save(close: false) }
        }
      }
    }
  }

  private var flags: some View {
    LazyVGrid(columns: [GridItem(.adaptive(minimum: 135))], spacing: 8) {
      ForEach(KXFlag.allCases) { flag in
        Button {
          var tags = labels
          if tags.contains(flag) { tags.remove(flag) } else {
            if let other = flag.opposite { tags.remove(other) }
            tags.insert(flag)
          }
          if publicMode { shared = tags } else { personal = tags }
        } label: {
          Text(flag.label).font(.footnote.bold()).padding(10)
            .frame(maxWidth: .infinity, minHeight: 50)
            .background(labels.contains(flag) ? Color.kxGreenDim : Color.kxSurface2,
                        in: RoundedRectangle(cornerRadius: 12))
        }.buttonStyle(.plain)
      }
    }
  }

  @ViewBuilder private var pinMap: some View {
    if let base {
      let region = MKCoordinateRegion(center: base.coordinate, latitudinalMeters: 300, longitudinalMeters: 300)
      MapReader { proxy in
        Map(initialPosition: .region(region)) {
          Marker("Дом", coordinate: base.coordinate).tint(.blue)
          ForEach(allPins) { pin in
            Marker(pin.label, coordinate: pin.point.coordinate).tint(pin.kind == "ENTRANCE" ? Color.green : Color.purple)
          }
          if let point { Marker("Новая точка", coordinate: point.coordinate).tint(.orange) }
        }
        .onTapGesture { location in
          guard let c = proxy.convert(location, from: .local) else { return }
          let hit = KXPoint(lat: c.latitude, lon: c.longitude)
          guard hit.meters(base) <= 800 else { message = "Выбери точку не дальше 800 м от дома."; return }
          point = hit; message = ""
        }
      }.frame(height: 226).clipShape(RoundedRectangle(cornerRadius: 16))
      if let point {
        Picker("Тип точки", selection: $kind) {
          Text("🚪 Вход").tag("ENTRANCE")
          Text("🅿️ Парковка").tag("PARKING")
        }.pickerStyle(.segmented)
        HStack {
          KXSecondaryButton(title: "Сохранить у себя", icon: "bookmark") {
            privatePins.append(KXPin(kind: kind, point: point)); self.point = nil; save(close: false)
          }
          if AddressMark.uid != nil {
            KXPrimaryButton(title: "Опубликовать", icon: "square.and.arrow.up") {
              publish(pin: KXPin(kind: kind, point: point, shared: true))
            }
          }
        }
        Text("При публикации курьеры увидят координаты, Firebase получит хеш адреса и ID автора.").font(.caption)
      } else {
        Text("Коснись карты, чтобы добавить вход или парковку.").font(.caption)
      }
    } else { Text("Проверь адрес и интернет, если карта не появилась.").font(.caption) }
  }
  private var pins: some View {
    ForEach(allPins) { pin in
      HStack {
        Text(pin.label + (pin.shared ? " · общая" : " · моя")).font(.subheadline)
        Spacer()
        if pin.own {
          KXIconButton(title: "Удалить точку", icon: "trash", destructive: true) { deletePin = pin }
        }
        KXIconButton(title: "Открыть точку в навигаторе", icon: "location.fill") {
          TripNavigator.open(address, point: pin.point) { message = $0 }
        }
      }
    }
  }
  private func save(close: Bool = true) {
    do {
      guard loaded, owner == AddressMark.scope else { throw AddressError.session }
      let existing = try AddressMark.lookup(address, context)
      let row = existing ?? AddressMark(key: AddressMark.keyFor(address), address: address)
      if existing == nil { context.insert(row) }
      row.note = String(note.prefix(1200))
      row.labels = personal.map(\.rawValue)
      if rohlikPoint { row.labels.append(AddressMark.rohlikPointTag) }
      row.pins = try JSONEncoder().encode(privatePins)
      if row.labels.isEmpty && row.note.isEmpty && privatePins.isEmpty { context.delete(row) }
      try context.save()
      if close { dismiss() }
    } catch { context.rollback(); message = error.localizedDescription }
  }
  private func publish(pin: KXPin? = nil, remove: Bool = false) {
    guard owner == AddressMark.scope else { message = AddressError.session.localizedDescription; return }
    busy = true
    Task { @MainActor in
      defer { busy = false }
      do {
        try await TripHints.publish(address, flags: shared, pin: pin, remove: remove)
        if let pin {
          common.pins.removeAll { $0.id == pin.id }
          if !remove { common.pins.append(pin); point = nil }
          message = remove ? "Точка удалена." : "Точка опубликована."
        } else { common.mine = shared; message = shared.isEmpty ? "Публикация снята." : "Метки опубликованы." }
      } catch { message = "Не удалось обновить общую базу. " + error.localizedDescription }
    }
  }
}
