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

struct ClientsView: View {
  @Environment(\.modelContext) private var context
  @Query(sort: \Customer.date, order: .reverse) private var customers: [Customer]
  @Query private var routes: [Route]
  @Query private var shifts: [Shift]

  @State private var searchText = ""
  @State private var selectedCustomer: Customer?
  @State private var showAdd = false
  @State private var navigationError = ""

  private struct DaySection: Identifiable {
    let id: Date
    let routes: [RouteSection]
  }

  private struct RouteSection: Identifiable {
    let id: String
    let route: Route?
    let customers: [Customer]
  }

  private var visibleRouteIDs: Set<UUID> {
    let visibleShiftIDs = Set(shifts.filter { $0.deletedAt == nil }.map(\.id))
    return Set(
      routes
        .filter { $0.confirmed && $0.deletedAt == nil && visibleShiftIDs.contains($0.shiftID) }
        .map(\.id)
    )
  }

  private var visibleCustomers: [Customer] {
    let allowed = visibleRouteIDs
    return customers.filter { customer in
      guard !customer.cancelled, customer.deletedAt == nil else { return false }
      if let routeID = customer.routeID, !allowed.contains(routeID) { return false }
      if searchText.isEmpty { return true }
      return (customer.displayName + " " + customer.address)
        .localizedCaseInsensitiveContains(searchText)
    }
  }

  private var sections: [DaySection] {
    let routeIndex = Dictionary(uniqueKeysWithValues: routes.map { ($0.id, $0) })
    let days = Dictionary(grouping: visibleCustomers) { customer in
      (customer.routeID.flatMap { routeIndex[$0]?.date } ?? customer.date).startOfDay
    }
    return days.keys.sorted(by: >).map { day in
      let groups = Dictionary(grouping: days[day] ?? []) { $0.routeID }
      let routeSections = groups.map { routeID, rows in
        RouteSection(
          id: routeID?.uuidString ?? "manual",
          route: routeID.flatMap { routeIndex[$0] },
          customers: rows.sorted {
            if $0.position != $1.position { return $0.position < $1.position }
            return $0.id.uuidString < $1.id.uuidString
          }
        )
      }.sorted {
        let left = $0.route?.sequence ?? Int.max
        let right = $1.route?.sequence ?? Int.max
        return left == right ? $0.id < $1.id : left < right
      }
      return DaySection(id: day, routes: routeSections)
    }
  }

  var body: some View {
    ScrollView {
      LazyVStack(spacing: 12) {
        KXHeader(
          title: "Клиенты",
          subtitle: "История по дням и колечкам"
        )
        KXInput(title: "Поиск по имени или адресу", text: $searchText)

        KXSecondaryButton(title: "Добавить клиента вручную", icon: "person.badge.plus") {
          showAdd = true
        }

        let filtered = visibleCustomers
        if filtered.isEmpty {
          KXCard {
            Text("Клиенты не найдены.")
              .foregroundStyle(.secondary)
          }
        }

        KXErrorText(text: navigationError)
        ForEach(sections) { day in
          Text(KXFormat.date(day.id))
            .font(.title2.bold())
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.top, 8)
          ForEach(day.routes) { group in
            HStack {
              Text(group.route.map { "\($0.sequence) kolo · \($0.type.rawValue)" } ?? "Добавлены вручную")
                .font(.headline).foregroundStyle(Color.kxGreen)
              Spacer()
              if let route = group.route {
                Text(route.warehouse.rawValue).font(.caption).foregroundStyle(.secondary)
              }
            }
            ForEach(group.customers) { customer in
              clientCard(customer)
            }
          }
        }
      }
      .padding(18)
    }
    .scrollDismissesKeyboard(.interactively)
    .kxDismissKeyboardOnTap()
    .navigationTitle("Клиенты")
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton()
    .kxPageBackground()
    .toolbar { KeyboardDoneToolbar() }
    .sheet(isPresented: $showAdd) {
      CustomerEditorSheet(customer: nil, preferredRouteID: nil)
    }
    .sheet(item: $selectedCustomer) { customer in
      CustomerEditorSheet(customer: customer, preferredRouteID: customer.routeID)
    }
  }

  private func clientCard(_ customer: Customer) -> some View {
    KXCard {
      VStack(alignment: .leading, spacing: 10) {
        HStack(spacing: 10) {
          Image(systemName: "person.fill")
            .foregroundStyle(Color.kxGreen)
            .frame(width: 36, height: 36)
            .background(Color.kxGreen.opacity(0.12), in: RoundedRectangle(cornerRadius: 11))
          Text(customer.displayName).font(.headline)
          Spacer(minLength: 0)
          KXIconButton(title: "Изменить клиента", icon: "pencil") { selectedCustomer = customer }
        }
        if customer.isRohlikPoint == true { KXRohlikPointBadge() }
        Button {
          navigationError = ""
          TripNavigator.open(customer.address, point: customer.tripCoordinate) { navigationError = $0 }
        } label: {
          HStack(spacing: 8) {
            Image(systemName: "mappin.and.ellipse")
            Text(customer.address).multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
            Image(systemName: "arrow.up.right").font(.caption.bold())
          }
        }
        .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true))
        HStack {
          Label(customer.bags < 0 ? "Пакеты —" : "Пакеты \(customer.bags)", systemImage: "bag")
          Spacer()
          Text("Чаевые \(customer.tipsHellers.map(KXFormat.money) ?? "—")")
        }
        .font(.caption)
        .foregroundStyle(.secondary)
      }
    }
  }
}

struct CustomerEditorSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context

  @Query(sort: \Route.date, order: .reverse) private var routes: [Route]

  @EnvironmentObject private var developerAccess: DeveloperAccess
  @State private var unlock = false
  @State private var initialized = false
  @State private var verifiedText = ""
  @State private var tagging = false
  @State private var moveMarks = false
  @State private var cargo = ""
  @State private var window = ""
  @State private var floor = ""
  @State private var rohlikPoint = false
  let customer: Customer?
  let preferredRouteID: UUID?

  @State private var firstName = ""
  @State private var lastName = ""
  @State private var address = ""
  @State private var bags = 0
  @State private var tips = ""
  @State private var selectedRouteID: UUID?
  @State private var suggestions: [RuianSuggestion] = []
  @State private var selectedMagicKey: String?
  @State private var addressVerified = false
  @State private var searching = false
  @State private var saving = false
  @State private var errorMessage = ""
  @State private var confirmDelete = false

  private var availableRoutes: [Route] {
    let all = routes.filter { $0.confirmed && $0.deletedAt == nil }
    var result = Array(all.prefix(30))
    if let current = all.first(where: { $0.id == customer?.routeID }), !result.contains(where: { $0.id == current.id }) {
      result.append(current)
    }
    return result
  }

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 15) {
          KXHeader(
            title: customer == nil ? "Новый клиент" : "Изменить клиента",
            subtitle: "Имя, адрес, пакеты и чаевые"
          )
          KXCard {
            VStack(spacing: 12) {
              KXInput(title: "Имя", text: $firstName)
              KXInput(title: "Фамилия", text: $lastName)
              KXInput(title: "Адрес", text: $address)
              Toggle("Доставка в Rohlík Point", isOn: $rohlikPoint)
              if rohlikPoint { KXRohlikPointBadge() }

              if searching {
                HStack {
                  ProgressView()
                  Text("Поиск в RÚIAN…")
                }
                .frame(maxWidth: .infinity, alignment: .leading)
              }
              ForEach(suggestions) { suggestion in
                Button {
                  address = suggestion.text
                  verifiedText = suggestion.text
                  selectedMagicKey = suggestion.magicKey
                  addressVerified = true
                  suggestions = []
                } label: {
                  HStack {
                    Image(systemName: "mappin.and.ellipse")
                      .foregroundStyle(Color.kxGreen)
                    Text(suggestion.text)
                      .multilineTextAlignment(.leading)
                      .foregroundStyle(.white)
                    Spacer()
                  }
                  .padding(11)
                  .background(Color.kxSurface2, in: RoundedRectangle(cornerRadius: 11))
                }
                .buttonStyle(.plain)
              }

              if addressVerified {
                Label("Адрес выбран из RÚIAN", systemImage: "checkmark.seal.fill")
                  .font(.caption)
                  .foregroundStyle(Color.kxGreen)
                  .frame(maxWidth: .infinity, alignment: .leading)
              }

              if !addressVerified && !searching && address.count >= 3 && suggestions.isEmpty {
                Label(
                  "RÚIAN не нашёл совпадение. Адрес всё равно можно сохранить как введённый.",
                  systemImage: "exclamationmark.triangle.fill"
                )
                .font(.caption)
                .foregroundStyle(.orange)
                .frame(maxWidth: .infinity, alignment: .leading)
              }

              KXInput(
                title: "Количество пакетов",
                text: Binding(
                  get: { bags == 0 ? "" : String(bags) },
                  set: { value in
                    let digits = value.filter(\.isNumber)
                    bags = min(999, Int(digits) ?? 0)
                  }
                ),
                keyboard: .numberPad
              )
              KXInput(title: "Чаевые Kč", text: $tips, keyboard: .decimalPad)
              KXInput(title: "Карго", text: $cargo)
              KXInput(title: "Этаж", text: $floor)
              KXInput(title: "Интервал доставки", text: $window)
              if let customer, customer.tripAddressKey != AddressMark.canonical(address) {
                Toggle("Перенести мои личные метки", isOn: $moveMarks)
              } else {
                KXSecondaryButton(title: "Метки и заметка адреса", icon: "note.text",
                                  disabled: AddressMark.canonical(address).isEmpty) { tagging = true }
              }

              if !availableRoutes.isEmpty {
                HStack {
                  Text("Трасса")
                  Spacer()
                  Picker("Трасса", selection: $selectedRouteID) {
                    Text("Без трассы").tag(Optional<UUID>.none)
                    ForEach(availableRoutes) { route in
                      Text(KXFormat.shortDate(route.date) + " · №\(route.sequence) · \(route.type.rawValue)")
                        .tag(Optional(route.id))
                    }
                  }
                }
              }
            }
          }

          KXErrorText(text: errorMessage)
          KXPrimaryButton(
            title: saving ? "Сохраняю…" : "Сохранить",
            icon: "checkmark",
            disabled: saving
          ) {
            if (customer?.routeID != nil || selectedRouteID != nil) && !developerAccess.isUnlocked { unlock = true }
            else { Task { await save() } }
          }
          if customer != nil {
            KXSecondaryButton(title: "Удалить клиента", icon: "trash", destructive: true) {
              if developerAccess.isUnlocked { confirmDelete = true } else { unlock = true }
            }
          }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .toolbar { KeyboardDoneToolbar() }
      .sheet(isPresented: $unlock) { InlineDeveloperAccess() }
      .sheet(isPresented: $tagging) { TripAddressEditor(address: address, position: customer?.tripCoordinate) }
      .onAppear {
        guard !initialized else { return }
        initialized = true
        firstName = customer?.firstName ?? ""
        lastName = customer?.lastName ?? ""
        address = customer?.address ?? ""
        bags = customer?.bags ?? 0
        tips = customer.map { String(Double($0.tipValue) / 100) } ?? ""
        selectedRouteID = customer?.routeID ?? preferredRouteID
        addressVerified = customer?.addressVerified ?? false
        verifiedText = addressVerified ? address : ""
        cargo = customer?.cargo ?? ""
        floor = customer?.deliveryFloor ?? ""
        window = customer?.deliveryWindow ?? ""
        rohlikPoint = customer?.isRohlikPoint == true
      }
      .task(id: address) {
        if address != verifiedText { addressVerified = false; selectedMagicKey = nil }
        suggestions = []
        searching = false
        guard !addressVerified, address.count >= 3, address != customer?.address else { return }
        try? await Task.sleep(for: .milliseconds(350))
        guard !Task.isCancelled else { return }
        searching = true
        let items = (try? await RuianAddressService.shared.suggest(address)) ?? []
        guard !Task.isCancelled else { return }
        suggestions = items
        searching = false
      }
      .alert("Удалить клиента?", isPresented: $confirmDelete) {
        Button("Удалить", role: .destructive) {
          guard let customer, developerAccess.isUnlocked, !saving else { return }
          do {
            try DataIntegrityService.changeOrder(customer, routes: routes, restore: false)
            audit(context, action: "delete", entityType: "customer", entityID: customer.id.uuidString,
                  details: "Заказ перенесён в корзину")
            try context.save()
            dismiss()
          } catch { context.rollback(); errorMessage = error.localizedDescription }
        }
        Button("Отмена", role: .cancel) {}
      }
    }
  }

  private func save() async {
    errorMessage = ""
    let first = firstName.trimmingCharacters(in: .whitespacesAndNewlines)
    let enteredAddress = address.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !first.isEmpty else {
      errorMessage = "Введите имя клиента."
      return
    }
    guard !enteredAddress.isEmpty else {
      errorMessage = "Введите адрес клиента."
      return
    }

    guard !saving else { return }
    saving = true
    defer { saving = false }

    var storedAddress = enteredAddress
    var storedAddressVerified = addressVerified
    do {
      if selectedMagicKey != nil, let result = try await RuianAddressService.shared.validate(
        enteredAddress, magicKey: selectedMagicKey)
      {
        storedAddress = result
        storedAddressVerified = true
      }
    } catch {
      // A temporary RÚIAN/network failure must never block adding a client.
    }

    guard customer?.deletedAt == nil, customer?.cancelled != true, address.trimmingCharacters(in: .whitespacesAndNewlines) == enteredAddress else {
      errorMessage = "Запись изменилась. Проверь данные."; return
    }
    let amount = tips.isEmpty ? 0 : Double(tips.replacingOccurrences(of: ",", with: ".")) ?? -1
    guard (0...999_999.99).contains(amount) else { errorMessage = "Проверь сумму чаевых."; return }
    let tipHellers = Int64((amount * 100).rounded())
    let route = availableRoutes.first { $0.id == selectedRouteID }
    if (customer?.routeID != nil || selectedRouteID != nil) && !developerAccess.isUnlocked { unlock = true; return }
    if selectedRouteID != nil && route == nil { errorMessage = "Выбранная трасса больше недоступна."; return }
    let previous = customer?.routeID
    if let previous, !availableRoutes.contains(where: { $0.id == previous }) { errorMessage = "Исходная трасса больше недоступна."; return }
    if let customer, moveMarks {
      do { try AddressMark.transfer(from: customer.address, to: storedAddress, context: context) }
      catch { context.rollback(); errorMessage = error.localizedDescription; return }
    }
    if previous != route?.id {
      if let from = availableRoutes.first(where: { $0.id == previous }) {
        from.factualOrders = max(0, from.factualOrders - 1)
      }
      if let route { route.factualOrders += 1 }
    }
    if let customer {
      if customer.address != storedAddress { customer.latitude = nil; customer.longitude = nil; customer.geocodedAddress = nil }
      customer.cargo = cargo; customer.deliveryWindow = window; customer.deliveryFloor = floor
      customer.firstName = first
      customer.lastName = lastName.trimmingCharacters(in: .whitespacesAndNewlines)
      customer.address = storedAddress
      customer.normalizedAddress = RuianAddressService.normalize(storedAddress)
      customer.addressVerified = storedAddressVerified
      customer.bags = bags
      customer.tipsHellers = tipHellers
      customer.isRohlikPoint = rohlikPoint ? true : (customer.isRohlikPoint == true ? false : customer.isRohlikPoint)
      customer.routeID = route?.id
      if let route {
        customer.routeSequence = route.sequence
        customer.routeType = route.type
        customer.date = route.date
      }
      customer.sourceRaw = DataSource.correction.rawValue
      audit(
        context, action: "edit", entityType: "customer", entityID: customer.id.uuidString,
        details: customer.displayName)
    } else {
      let newCustomer = Customer(
        routeID: route?.id,
        date: route?.date ?? Date.now,
        routeSequence: route?.sequence ?? 0,
        routeType: route?.type ?? .ot,
        position: 0,
        photoOrder: 0,
        firstName: first,
        lastName: lastName.trimmingCharacters(in: .whitespacesAndNewlines),
        address: storedAddress,
        normalizedAddress: RuianAddressService.normalize(storedAddress),
        addressVerified: storedAddressVerified,
        bags: bags,
        tipsHellers: tipHellers,
        source: .manual
      )
      newCustomer.cargo = cargo; newCustomer.deliveryWindow = window; newCustomer.deliveryFloor = floor
      newCustomer.isRohlikPoint = rohlikPoint ? true : nil
      context.insert(newCustomer)
      audit(
        context, action: "create", entityType: "customer", entityID: newCustomer.id.uuidString,
        details: newCustomer.displayName)
    }

    do {
      if rohlikPoint { try AddressMark.recordRohlikPoint(storedAddress, context: context) }
      try context.save()
      dismiss()
    } catch {
      context.rollback()
      errorMessage = "Не удалось сохранить клиента: \(error.localizedDescription)"
    }
  }
}

// MARK: Shifts

struct ShiftsView: View {
  @Query(sort: \Shift.date, order: .reverse) private var shifts: [Shift]
  @Query(sort: \Route.date, order: .reverse) private var routes: [Route]

  @State private var selectedShift: Shift?

  var body: some View {
    ScrollView {
      VStack(spacing: 12) {
        KXHeader(
          title: "Смены",
          subtitle: "Все смены и входящие в них трассы"
        )

        if shifts.filter({ $0.deletedAt == nil }).isEmpty {
          KXCard { Text("Смен пока нет.").foregroundStyle(.secondary) }
        }

        ForEach(shifts.filter { $0.deletedAt == nil }) { shift in
          let shiftRoutes =
            routes
            .filter { $0.confirmed && $0.deletedAt == nil && $0.shiftID == shift.id }
            .sorted { $0.sequence < $1.sequence }
          Button {
            selectedShift = shift
          } label: {
            KXCard {
              VStack(alignment: .leading, spacing: 7) {
                HStack {
                  Text(KXFormat.date(shift.date)).font(.headline)
                  Spacer()
                  Text(shift.status.displayName)
                    .font(.caption.bold())
                    .foregroundStyle(shift.status == .active ? Color.kxGreen : .secondary)
                }
                Text(
                  "\(shift.warehouse.rawValue) · план \(shift.plannedRings)K · факт \(shiftRoutes.reduce(0) { $0 + $1.type.rings })K"
                )
                .foregroundStyle(.secondary)
                if let started = shift.startedAt {
                  Text(
                    "\(KXFormat.time(started)) — \(shift.endedAt.map(KXFormat.time) ?? "сейчас") · \(KXFormat.duration(shift.durationMinutes))"
                  )
                  .font(.caption)
                  .foregroundStyle(.secondary)
                }
                if !shiftRoutes.isEmpty {
                  Text(
                    "Трассы: "
                      + shiftRoutes.map { "#\($0.sequence) \($0.type.rawValue)" }.joined(
                        separator: ", ")
                  )
                  .font(.caption)
                  .foregroundStyle(Color.kxGreen)
                  .lineLimit(2)
                }
                if !shift.closeReason.isEmpty {
                  Text("Причина: \(shift.closeReason)")
                    .font(.caption)
                    .foregroundStyle(.orange)
                }
              }
            }
          }
          .buttonStyle(.plain)
        }
      }
      .padding(18)
    }
    .navigationTitle("Смены")
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton()
    .kxPageBackground()
    .sheet(item: $selectedShift) { shift in
      ShiftDetailSheet(shift: shift)
    }
  }
}

struct ShiftDetailSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context
  @EnvironmentObject private var developerAccess: DeveloperAccess

  @Query(sort: \Route.sequence) private var allRoutes: [Route]
  @Query(sort: \Customer.position) private var customers: [Customer]

  let shift: Shift

  @State private var unlock = false
  @State private var initialized = false
  @State private var begin: Date = .now
  @State private var finish: Date = .now
  @State private var date = Date.now
  @State private var warehouse: Warehouse = .liboc
  @State private var plannedRings = 4
  @State private var note = ""
  @State private var selectedRoute: Route?
  @State private var errorMessage = ""
  @State private var confirmDelete = false

  private var routes: [Route] {
    allRoutes.filter { $0.confirmed && $0.deletedAt == nil && $0.shiftID == shift.id }
  }

  private var mayEdit: Bool {
    shift.status == .active || shift.status == .planned || developerAccess.isUnlocked
  }

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 16) {
          KXHeader(title: "Смена", subtitle: KXFormat.date(shift.date))

          KXCard {
            VStack(spacing: 14) {
              DatePicker("Дата", selection: $date, displayedComponents: .date)
                .disabled(!mayEdit || shift.status == .active)
              if developerAccess.isUnlocked, shift.endedAt != nil {
                DatePicker("Начало", selection: $begin, displayedComponents: [.date, .hourAndMinute])
                DatePicker("Окончание", selection: $finish, displayedComponents: [.date, .hourAndMinute])
              }
              KXWarehouseChoices(selection: $warehouse).disabled(!mayEdit)
              Stepper("План: \(plannedRings)K", value: $plannedRings, in: 1...20)
                .disabled(!mayEdit)
              KXInput(title: "Комментарий", text: $note, disabled: !mayEdit)
              LabeledContent("Статус", value: shift.status.displayName)
              if let start = shift.startedAt, !developerAccess.isUnlocked || shift.endedAt == nil {
                LabeledContent("Начало", value: KXFormat.time(start))
              }
              if let end = shift.endedAt, !developerAccess.isUnlocked {
                LabeledContent("Окончание", value: KXFormat.time(end))
              }
              if !shift.closeReason.isEmpty {
                LabeledContent("Причина закрытия", value: shift.closeReason)
              }
              if let queue = shift.queueOdometer {
                LabeledContent("Одометр при входе", value: KXFormat.number(queue))
              }
              if let closing = shift.closingOdometer {
                LabeledContent("Одометр при закрытии", value: KXFormat.number(closing))
              }
            }
          }

          VStack(alignment: .leading, spacing: 10) {
            Text("Трассы смены").font(.title2.bold())
            if routes.isEmpty {
              KXCard { Text("В этой смене нет трасс.").foregroundStyle(.secondary) }
            }
            ForEach(routes) { route in
              Button {
                selectedRoute = route
              } label: {
                RouteSummaryCard(
                  route: route,
                  customers: customers.filter { $0.routeID == route.id && $0.deletedAt == nil }
                )
              }
              .buttonStyle(.plain)
            }
          }

          KXErrorText(text: errorMessage)
          if mayEdit { KXPrimaryButton(title: "Сохранить смену", icon: "checkmark") { save() } }
          else { KXPrimaryButton(title: "Разблокировать правки", icon: "lock.open") { unlock = true } }
          KXSecondaryButton(title: "Удалить смену", icon: "trash", destructive: true) {
            if developerAccess.isUnlocked { confirmDelete = true } else { unlock = true }
          }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .toolbar { KeyboardDoneToolbar() }
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .sheet(isPresented: $unlock) { InlineDeveloperAccess() }
      .onAppear {
        guard !initialized else { return }
        initialized = true
        begin = shift.startedAt ?? shift.date
        finish = shift.endedAt ?? .now
        date = shift.date
        warehouse = shift.warehouse
        plannedRings = shift.plannedRings
        note = shift.note
      }
      .sheet(item: $selectedRoute) { route in
        RouteDetailSheet(route: route)
      }
      .alert("Удалить смену?", isPresented: $confirmDelete) {
        Button("Удалить", role: .destructive) {
          guard developerAccess.isUnlocked else { unlock = true; return }
          if allRoutes.contains(where: { $0.shiftID == shift.id && $0.deletedAt == nil && !$0.confirmed }) {
            errorMessage = "Сначала заверши открытую трассу или убери её в корзину."; return
          }
          let deletionDate = Date.now
          DataIntegrityService.softDeleteShift(
            shift,
            routes: allRoutes,
            customers: customers,
            at: deletionDate
          )
          audit(
            context, action: "delete", entityType: "shift", entityID: shift.id.uuidString,
            details: "\(KXFormat.date(shift.date)); вместе с трассами и клиентами")
          do { try context.save(); dismiss() }
          catch { context.rollback(); errorMessage = error.localizedDescription }
        }
        Button("Отмена", role: .cancel) {}
      }
    }
  }

  private func save() {
    guard mayEdit, shift.deletedAt == nil else { return }
    if developerAccess.isUnlocked, shift.endedAt != nil {
      let earliest = routes.compactMap { $0.queuedAt ?? $0.startedAt }.min()
      let latest = routes.compactMap { $0.returnedAt ?? $0.startedAt }.max()
      guard begin <= finish, finish <= .now, begin <= (earliest ?? finish), finish >= (latest ?? begin) else {
        errorMessage = "Проверь время смены и границы трасс."; return
      }
      shift.startedAt = begin; shift.endedAt = finish
    }
    if !shift.date.sameDay(as: date) {
      let linked = allRoutes.filter { $0.shiftID == shift.id }
      let ids = Set(linked.map(\.id))
      for item in linked { item.date = date.startOfDay }
      for row in customers where row.routeID.map(ids.contains) == true { row.date = date.startOfDay }
    }
    shift.date = date.startOfDay
    shift.warehouse = warehouse
    shift.plannedRings = plannedRings
    shift.note = note
    audit(
      context, action: "edit", entityType: "shift", entityID: shift.id.uuidString,
      details: "План \(plannedRings)K")
    do {
      try context.save()
      dismiss()
    } catch {
      context.rollback()
      errorMessage = "Не удалось сохранить смену: \(error.localizedDescription)"
    }
  }
}

// MARK: Finance
