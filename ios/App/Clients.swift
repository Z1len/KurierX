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

  private var visibleRouteIDs: Set<UUID> {
    let visibleShiftIDs = Set(shifts.filter { $0.deletedAt == nil }.map(\.id))
    return Set(
      routes
        .filter { $0.confirmed && $0.deletedAt == nil && visibleShiftIDs.contains($0.shiftID) }
        .map(\.id)
    )
  }

  private var visibleCustomers: [Customer] {
    customers.filter { customer in
      guard customer.deletedAt == nil else { return false }
      if let routeID = customer.routeID, !visibleRouteIDs.contains(routeID) { return false }
      if searchText.isEmpty { return true }
      return (customer.displayName + " " + customer.address)
        .localizedCaseInsensitiveContains(searchText)
    }
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 12) {
        KXHeader(
          title: "Клиенты",
          subtitle: "Адреса проверяются через RÚIAN"
        )
        KXInput(title: "Поиск по имени или адресу", text: $searchText)

        KXPrimaryButton(title: "Добавить клиента вручную", icon: "person.badge.plus") {
          showAdd = true
        }

        if visibleCustomers.isEmpty {
          KXCard {
            Text("Клиенты не найдены.")
              .foregroundStyle(.secondary)
          }
        }

        ForEach(visibleCustomers) { customer in
          Button {
            selectedCustomer = customer
          } label: {
            KXCard {
              HStack(spacing: 12) {
                ZStack {
                  Circle().fill(Color.kxGreen.opacity(0.12))
                  Image(systemName: "person.fill")
                    .foregroundStyle(Color.kxGreen)
                }
                .frame(width: 46, height: 46)

                VStack(alignment: .leading, spacing: 4) {
                  Text(customer.displayName).font(.headline)
                  Text(customer.address)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                  Text("Пакеты: \(customer.bags) · чаевые \(KXFormat.money(customer.tipValue))")
                    .font(.caption)
                    .foregroundStyle(Color.kxGreen)
                }
                Spacer()
                Image(systemName: "chevron.right").foregroundStyle(.secondary)
              }
            }
          }
          .buttonStyle(.plain)
        }
      }
      .padding(18)
    }
    .scrollDismissesKeyboard(.interactively)
    .kxDismissKeyboardOnTap()
    .navigationTitle("Клиенты")
    .navigationBarTitleDisplayMode(.inline)
    .kxPageBackground()
    .sheet(isPresented: $showAdd) {
      CustomerEditorSheet(customer: nil, preferredRouteID: nil)
    }
    .sheet(item: $selectedCustomer) { customer in
      CustomerEditorSheet(customer: customer, preferredRouteID: customer.routeID)
    }
  }
}

struct CustomerEditorSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context

  @Query(sort: \Route.date, order: .reverse) private var routes: [Route]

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
    routes.filter { $0.deletedAt == nil }.prefix(30).map { $0 }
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

              if !availableRoutes.isEmpty {
                HStack {
                  Text("Трасса")
                  Spacer()
                  Picker("Трасса", selection: $selectedRouteID) {
                    Text("Без трассы").tag(Optional<UUID>.none)
                    ForEach(availableRoutes) { route in
                      Text("#\(route.sequence) · \(route.type.rawValue)")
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
            Task { await save() }
          }
          if customer != nil {
            KXSecondaryButton(title: "Удалить клиента", icon: "trash", destructive: true) {
              confirmDelete = true
            }
          }
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .navigationBarHidden(true)
      .toolbar { KeyboardDoneToolbar() }
      .onAppear {
        firstName = customer?.firstName ?? ""
        lastName = customer?.lastName ?? ""
        address = customer?.address ?? ""
        bags = customer?.bags ?? 0
        tips = customer.map { String(Double($0.tipValue) / 100) } ?? ""
        selectedRouteID = customer?.routeID ?? preferredRouteID
        addressVerified = customer?.addressVerified ?? false
      }
      .task(id: address) {
        guard !addressVerified, address.count >= 3 else { return }
        try? await Task.sleep(for: .milliseconds(350))
        guard !Task.isCancelled else { return }
        searching = true
        suggestions = (try? await RuianAddressService.shared.suggest(address)) ?? []
        searching = false
      }
      .alert("Удалить клиента?", isPresented: $confirmDelete) {
        Button("Удалить", role: .destructive) {
          guard let customer else { return }
          customer.deletedAt = Date.now
          audit(
            context, action: "delete", entityType: "customer", entityID: customer.id.uuidString,
            details: customer.displayName)
          try? context.save()
          dismiss()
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

    saving = true
    defer { saving = false }

    var storedAddress = enteredAddress
    var storedAddressVerified = false
    do {
      if let result = try await RuianAddressService.shared.validate(
        enteredAddress, magicKey: selectedMagicKey)
      {
        storedAddress = result
        storedAddressVerified = true
      }
    } catch {
      // A temporary RÚIAN/network failure must never block adding a client.
    }

    let tipHellers = Int64((Double(tips.replacingOccurrences(of: ",", with: ".")) ?? 0) * 100)
    let route = availableRoutes.first { $0.id == selectedRouteID }

    if let customer {
      customer.firstName = first
      customer.lastName = lastName.trimmingCharacters(in: .whitespacesAndNewlines)
      customer.address = storedAddress
      customer.normalizedAddress = RuianAddressService.normalize(storedAddress)
      customer.addressVerified = storedAddressVerified
      customer.bags = bags
      customer.tipsHellers = tipHellers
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
      context.insert(newCustomer)
      audit(
        context, action: "create", entityType: "customer", entityID: newCustomer.id.uuidString,
        details: newCustomer.displayName)
    }

    do {
      try context.save()
      dismiss()
    } catch {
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
                .disabled(!mayEdit)
              HStack {
                Text("Склад")
                Spacer()
                Picker("Склад", selection: $warehouse) {
                  ForEach(Warehouse.allCases) { Text($0.rawValue).tag($0) }
                }
                .disabled(!mayEdit)
              }
              Stepper("План: \(plannedRings)K", value: $plannedRings, in: 1...20)
                .disabled(!mayEdit)
              KXInput(title: "Комментарий", text: $note, disabled: !mayEdit)
              LabeledContent("Статус", value: shift.status.displayName)
              if let start = shift.startedAt {
                LabeledContent("Начало", value: KXFormat.time(start))
              }
              if let end = shift.endedAt {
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

          if mayEdit {
            KXErrorText(text: errorMessage)
            KXPrimaryButton(title: "Сохранить смену", icon: "checkmark") { save() }
          } else {
            KXCard {
              Label(
                "Завершённую смену можно изменять после разблокировки Расширенный режим.",
                systemImage: "lock.fill"
              )
              .foregroundStyle(.secondary)
            }
          }

          if developerAccess.isUnlocked || shift.status != .complete {
            KXSecondaryButton(title: "Удалить смену", icon: "trash", destructive: true) {
              confirmDelete = true
            }
          }
        }
        .padding(18)
      }
      .scrollDismissesKeyboard(.interactively)
      .kxDismissKeyboardOnTap()
      .kxPageBackground()
      .toolbar {
        KeyboardDoneToolbar()
        ToolbarItem(placement: .cancellationAction) {
          Button("Закрыть") { dismiss() }
        }
      }
      .onAppear {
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
          try? context.save()
          dismiss()
        }
        Button("Отмена", role: .cancel) {}
      }
    }
  }

  private func save() {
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
      errorMessage = "Не удалось сохранить смену: \(error.localizedDescription)"
    }
  }
}

// MARK: Finance
