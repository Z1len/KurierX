import SwiftUI
import SwiftData
import MapKit

struct TripPlanEditor: View {
  let route: Route
  let count: Int
  @Environment(\.modelContext) private var context
  @Environment(\.dismiss) private var dismiss
  @State private var orders = ""
  @State private var km = ""
  @State private var warehouse = Warehouse.liboc
  @State private var type = RouteType.ot
  @State private var warning = ""
  @AppStorage("kxOpatoviceDepot") private var depot = ""

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(alignment: .leading, spacing: 16) {
          if !route.confirmed {
            Text("Заказов на трассе").font(.headline)
            KXInput(title: "От 1 до 999", text: $orders, keyboard: .numberPad)
            Text("В списке · \(count)").font(.caption).foregroundStyle(.secondary)
            Picker("Тип трассы", selection: $type) {
              ForEach(RouteType.allCases) { value in Text(value == .region ? "Region ×2" : value.rawValue).tag(value) }
            }.pickerStyle(.segmented).disabled(route.startedAt != nil)
            Picker("Склад", selection: $warehouse) {
              ForEach(Warehouse.allCases) { Text($0.rawValue).tag($0) }
            }.disabled(route.startedAt != nil)
            if warehouse == .opatovice {
              KXInput(title: "Адрес склада в Opatovice", text: $depot)
              Text("Без адреса навигатор покажет центр города.").font(.footnote)
            }
          }
          Text("Километраж трассы").font(.headline)
          KXInput(title: "Можно пропустить", text: $km, keyboard: .decimalPad)
          if !warning.isEmpty { Text(warning).font(.footnote).foregroundStyle(.orange) }
          KXPrimaryButton(title: route.confirmed ? "Сохранить километры" : "Задать норму") { save() }
        }.padding(16)
      }
      .background(Color.kxBackground)
      .navigationTitle(route.confirmed ? "Изменить км" : "План трассы")
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .kxKeyboardDismissal()
      .onAppear {
        orders = String(route.factualOrders)
        km = route.distanceKm.map { String($0) } ?? ""
        warehouse = route.warehouse; type = route.type
      }
    }
  }

  private func save() {
    KXKeyboard.dismiss()
    guard route.deletedAt == nil else { warning = "Трасса уже удалена."; return }
    let distance = Double(km.replacingOccurrences(of: ",", with: "."))
    if !km.isEmpty && !(0.0...5000.0).contains(distance ?? -1) { warning = "Проверь километраж трассы."; return }
    if !route.confirmed {
      guard let total = Int(orders), (1...999).contains(total), total >= count else {
        warning = "Проверь план. В списке уже \(count) заказов."; return
      }
      route.factualOrders = total
      if route.startedAt == nil { route.warehouse = warehouse; route.type = type }
    }
    route.distanceKm = distance
    audit(context, action: "ROUTE_PLAN_EDIT", entityType: "Route", entityID: route.id.uuidString,
          details: "Трасса №\(route.sequence), \(distance.map { KXFormat.number($0) + " км" } ?? "без километража")")
    do { try context.save(); dismiss() }
    catch { context.rollback(); warning = error.localizedDescription }
  }
}

struct TripOrderEditor: View {
  let route: Route
  let customer: Customer?
  var reviewing = false
  @Environment(\.modelContext) private var context
  @Environment(\.dismiss) private var dismiss
  @Query private var all: [Customer]
  @State private var first = ""
  @State private var last = ""
  @State private var address = ""
  @State private var floor = ""
  @State private var window = ""
  @State private var cargo = ""
  @State private var bags = ""
  @State private var tips = ""
  @State private var note = ""
  @State private var rohlikPoint = false
  @State private var addressNotes = false
  @State private var cancelled = false
  @State private var transfer = false
  @State private var warning = ""
  @State private var remove = false
  @State private var suggestions: [RuianSuggestion] = []
  @State private var checked = ""
  @State private var loading = false
  @State private var installed = false
  private var active: Bool { route.startedAt != nil }
  private var checkingHistory: Bool { active && reviewing }
  private var editedAddress: Bool {
    guard let customer else { return false }
    return customer.tripAddressKey != AddressMark.canonical(address)
  }
  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(alignment: .leading, spacing: 12) {
          HStack { KXInput(title: "Имя", text: $first); KXInput(title: "Фамилия", text: $last) }
          KXInput(title: "Адрес", text: $address)
          Toggle("Доставка в Rohlík Point", isOn: $rohlikPoint)
          if rohlikPoint { KXRohlikPointBadge() }
          KXSecondaryButton(title: "Метки и заметка адреса", icon: "note.text",
                            disabled: AddressMark.canonical(address).isEmpty, compact: true) { addressNotes = true }
          addressActions
          if editedAddress {
            Toggle("Перенести мои личные метки, заметки и точки", isOn: $transfer)
            Text("Общие метки останутся по прежнему адресу.").font(.caption).foregroundStyle(.secondary)
          }
          HStack {
            KXInput(title: "Пакеты", text: $bags, keyboard: .numberPad)
            KXInput(title: "Этаж", text: $floor)
          }
          KXInput(title: "Интервал доставки", text: $window)
          KXInput(title: "Карго", text: $cargo)
          HStack {
            KXInput(title: "Чаевые, Kč", text: $tips, keyboard: .decimalPad)
            KXSecondaryButton(title: "Без чаевых", icon: "0.circle", compact: true) {
              tips = "0"; cancelled = false
            }
          }
          KXInput(title: "Заметка заказа", text: $note)
          if active { Toggle("Заказ отменён", isOn: $cancelled) }
          if !warning.isEmpty { Text(warning).foregroundStyle(.orange).font(.footnote) }
        }.padding(16)
      }
      .navigationTitle(checkingHistory ? "Сверка доставки" : "Детали заказа")
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .kxKeyboardDismissal()
      .background(Color.kxBackground)
      .safeAreaInset(edge: .bottom, spacing: 0) {
        VStack(spacing: 10) {
          KXPrimaryButton(title: checkingHistory ? "Сохранить сверку" : "Сохранить", icon: "checkmark") { save() }
          if customer != nil {
            KXSecondaryButton(title: "Удалить заказ", icon: "trash", destructive: true) {
              KXKeyboard.dismiss()
              remove = true
            }
          }
        }
        .padding(16)
        .background(Color.kxBackground)
        .overlay(alignment: .top) { Divider() }
      }
      .onAppear { install() }
      .sheet(isPresented: $addressNotes) {
        TripAddressEditor(address: address.trimmingCharacters(in: .whitespacesAndNewlines),
                          position: customer?.tripCoordinate)
      }
      .alert("Удалить ошибочный заказ из трассы?", isPresented: $remove) {
        Button("Удалить", role: .destructive) { deleteOrder() }
        Button("Назад", role: .cancel) {}
      } message: { Text("Остальные заказы сохранятся. Норма трассы не изменится автоматически.") }
    }
  }

  @ViewBuilder private var addressActions: some View {
    if address == checked && !checked.isEmpty {
      Label("Адрес подтверждён RÚIAN", systemImage: "checkmark.circle.fill").font(.footnote).foregroundStyle(Color.kxGreen)
    } else {
      KXSecondaryButton(title: "Уточнить через RÚIAN", icon: "mappin.and.ellipse",
                        disabled: loading || address.count < 3, compact: true) {
        loading = true
        let query = address
        Task { @MainActor in
          defer { loading = false }
          do {
            let hits = try await RuianAddressService.shared.suggest(query)
            guard address == query else { return }
            suggestions = hits
            warning = hits.isEmpty ? "Проверь улицу, дом и город." : ""
          } catch { warning = "Сервис RÚIAN временно недоступен." }
        }
      }
      if loading { ProgressView() }
      ForEach(suggestions) { suggestion in
        Button(suggestion.text) {
          address = suggestion.text; checked = address; suggestions = []
        }.buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true))
      }
    }
  }
  private func install() {
    guard !installed else { return }
    installed = true
    guard let row = customer else { return }
    first = row.firstName; last = row.lastName; address = row.address
    if row.addressVerified { checked = row.address }
    bags = row.bags < 0 ? "" : String(row.bags)
    if let value = row.tipsHellers { tips = KXFormat.number(Double(value) / 100, digits: 2) }
    floor = row.deliveryFloor ?? ""; window = row.deliveryWindow ?? ""; cargo = row.cargo ?? ""
    note = row.note; cancelled = row.cancelled; rohlikPoint = row.isRohlikPoint == true
  }
  private func deleteOrder() {
    guard let customer else { return }
    do { try TripLedger.removeOrder(customer, from: route, all: all, context: context); dismiss() }
    catch { context.rollback(); warning = error.localizedDescription }
  }
  private func save() {
    KXKeyboard.dismiss()
    guard !route.confirmed, route.deletedAt == nil, customer?.deletedAt == nil,
          customer == nil || customer?.routeID == route.id else { warning = "Трасса уже изменилась."; return }
    let text = address.trimmingCharacters(in: .whitespacesAndNewlines)
    let count = bags.isEmpty ? -1 : Int(bags) ?? -2
    let amount = Double(tips.replacingOccurrences(of: ",", with: "."))
    guard !AddressMark.canonical(text).isEmpty, text.count <= 200 else { warning = "Проверь адрес."; return }
    guard (-1...999).contains(count) else { warning = "Проверь количество пакетов."; return }
    guard cancelled || tips.isEmpty || (0...999_999.99).contains(amount ?? -1) else {
      warning = "Введи чаевые или выбери «Без чаевых»."; return
    }
    let list = TripLedger.orders(route, in: all)
    let index = list.count + 1
    let wasChecked = customer?.historyCheckedAt != nil
    let updatedTip = amount.map { Int64(($0 * 100).rounded()) }
    let updatedCargo = cargo.trimmingCharacters(in: .whitespacesAndNewlines)
    let updatedPoint: Bool? = rohlikPoint ? true : (customer?.isRohlikPoint == true ? false : customer?.isRohlikPoint)
    let identity = KXOrderIdentity(address: text, bags: count, tips: updatedTip,
                                   name: first + " " + last, cargo: updatedCargo, isRohlikPoint: updatedPoint)
    let changedFacts = customer.map {
      $0.tripAddressKey != AddressMark.canonical(text) || $0.bags != count ||
      $0.tipsHellers != updatedTip || ($0.cargo ?? "") != updatedCargo || $0.cancelled != cancelled ||
      $0.isRohlikPoint != updatedPoint || identity.hasChangedPointRecipient(from: $0.tripIdentity)
    } ?? true
    do {
      if customer == nil {
        try TripLedger.validateAddition(to: route, all: all, address: text, bags: count,
                                        tips: updatedTip, name: first + " " + last,
                                        cargo: updatedCargo, isRohlikPoint: updatedPoint)
      } else {
        try TripLedger.validateIdentity(identity, against: list.filter { $0.id != customer?.id }.map(\.tripIdentity))
      }
      if transfer, editedAddress, let original = customer?.address { try AddressMark.transfer(from: original, to: text, context: context) }
      let row = customer ?? Customer(routeID: route.id, date: route.date, routeSequence: route.sequence,
        routeType: route.type, position: index, photoOrder: index, firstName: first, address: text)
      if customer == nil {
        context.insert(row)
      }
      if row.address != text { row.latitude = nil; row.longitude = nil; row.geocodedAddress = nil }
      row.firstName = first.trimmingCharacters(in: .whitespaces); row.lastName = last.trimmingCharacters(in: .whitespaces)
      row.address = text; row.addressVerified = text == checked; row.normalizedAddress = RuianAddressService.normalize(text)
      row.bags = count; row.deliveryFloor = floor; row.deliveryWindow = window; row.note = note
      row.cargo = updatedCargo
      row.isRohlikPoint = updatedPoint
      if rohlikPoint { try AddressMark.recordRohlikPoint(text, context: context) }
      row.cancelled = cancelled
      if cancelled {
        row.tipsHellers = nil; row.deliveredAt = nil
      }
      else {
        row.tipsHellers = updatedTip
      }
      TripLedger.updateHistoryCheck(row, reviewing: checkingHistory, factsChanged: changedFacts)
      row.sourceRaw = DataSource.correction.rawValue
      audit(context, action: "TRIP_ORDER_EDIT", entityType: "Customer", entityID: row.id.uuidString,
            details: "Трасса №\(route.sequence), заказ №\(row.position)")
      try context.save()
      if checkingHistory && row.historyCheckedAt != nil && !cancelled && !wasChecked { KXReaction.order(row, context: context) }
      dismiss()
    } catch { context.rollback(); warning = error.localizedDescription }
  }
}

struct TripStopDetail: View {
  let customer: Customer
  let remote: TripHints?
  let repeated: Bool
  let active: Bool
  let choose: () -> Void
  let edit: () -> Void
  @Environment(\.dismiss) private var dismiss
  @AppStorage("kxRouteMaps") private var maps = true
  @Query private var marks: [AddressMark]
  @State private var tagging = false
  @State private var issue = ""
  @State private var updated: TripHints?

  private var local: AddressMark? {
    let identity = AddressMark.keyFor(customer.address)
    return marks.first { $0.key == identity }
  }
  private var shared: TripHints { updated ?? remote ?? TripHints() }
  private var pins: [KXPin] { (local?.points ?? []) + shared.pins }
  private var destination: KXPoint? { pins.first(where: { $0.kind == "ENTRANCE" })?.point ?? customer.tripCoordinate }
  private var parking: KXPoint? {
    let possible = pins.filter { $0.kind == "PARKING" }.map(\.point)
    guard let destination else { return possible.first }
    return possible.min { $0.meters(destination) < $1.meters(destination) }
  }
  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(alignment: .leading, spacing: 14) {
          TripOrderSummary(row: customer)
          if maps && (customer.tripCoordinate != nil || !pins.isEmpty) { map }
          if let parking, let destination {
            Text("До входа · \(Int(parking.meters(destination))) м по прямой").font(.footnote)
          }
          flags
          if repeated { Text("Другой заказ на тот же адрес. Оплата считается отдельно.").foregroundStyle(.cyan) }
          if active { Button("Сделать текущей точкой") { choose(); dismiss() } }
          Button("Изменить заказ") { edit() }
          if !issue.isEmpty { Text(issue).font(.caption).foregroundStyle(.orange) }
        }.padding(16).frame(maxWidth: .infinity, alignment: .leading)
      }
      .background(Color.kxBackground)
      .navigationTitle("Карточка адреса")
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Назад") { dismiss() } }
        ToolbarItem(placement: .confirmationAction) { Button(action: edit) { Image(systemName: "pencil") } }
      }
      .safeAreaInset(edge: .bottom) {
        HStack {
          KXSecondaryButton(title: "Метки и заметки", icon: "note.text") { tagging = true }
          KXPrimaryButton(title: parking == nil ? "В навигатор" : "К парковке", icon: "location.fill") {
            if active { choose() }
            TripNavigator.open(customer.address, point: parking ?? destination) { issue = $0 }
          }
        }.font(.subheadline).lineLimit(1).minimumScaleFactor(0.7).padding(14).background(.ultraThinMaterial)
      }
      .sheet(isPresented: $tagging, onDismiss: {
        if UserDefaults.standard.object(forKey: "kxReadShared") as? Bool != false {
          Task { updated = try? await TripHints.load(customer.address) }
        }
      }) { TripAddressEditor(address: customer.address, position: customer.tripCoordinate) }
    }
  }
  private var flags: some View {
    let labels = KXFlag.merged(local?.flags ?? [], shared.mine, shared.others)
    return KXCard {
      VStack(alignment: .leading, spacing: 6) {
        Text("Метки адреса").font(.headline)
        if local?.isRohlikPoint == true { KXRohlikPointBadge() }
        Text(labels.isEmpty ? "Добавить метку" : KXFlag.caption(labels)).font(.subheadline)
        if let note = local?.note, !note.isEmpty { Text(note).font(.footnote).foregroundStyle(.secondary) }
      }
    }.onTapGesture { tagging = true }
  }
  private var map: some View {
    Map {
      if let point = customer.tripCoordinate { Marker("Дом", coordinate: point.coordinate) }
      ForEach(pins) { pin in
        Marker(pin.label, coordinate: pin.point.coordinate).tint(pin.kind == "ENTRANCE" ? Color.green : Color.purple)
      }
      if let parking, let destination {
        MapPolyline(coordinates: [parking.coordinate, destination.coordinate]).stroke(Color.blue, lineWidth: 3)
      }
    }.frame(height: 220).clipShape(RoundedRectangle(cornerRadius: 16))
  }
}
