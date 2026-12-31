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

/// Same explicit warehouse choice used by Android's calendar and shift forms.
struct KXWarehouseChoices: View {
  @Binding var selection: Warehouse
  var title = "Склад"

  var body: some View {
    VStack(alignment: .leading, spacing: 9) {
      Text(title).font(.headline)
      ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 7) {
          ForEach(Warehouse.allCases) { warehouse in
            KXChip(title: warehouse == .liboc ? "Liboc" : warehouse.shortCode,
                   selected: selection == warehouse) { selection = warehouse }
              .accessibilityLabel(warehouse.rawValue)
          }
        }
      }
      Text(selection.rawValue).font(.caption).foregroundStyle(.secondary)
    }
  }
}

struct GoalProgressCard: View {
  let completed: Int
  let target: Int

  var body: some View {
    KXCard {
      VStack(spacing: 8) {
        HStack {
          Text("\(completed)")
            .bold()
            .foregroundStyle(Color.kxGreen)
          Text("/ \(target)")
          Spacer()
          Text("Цель: \(target) заказов")
            .font(.caption.bold())
        }
        ProgressView(value: Double(completed), total: Double(max(1, target)))
          .tint(Color.kxGreen)
        Text(
          completed >= target
            ? "Цель выполнена ✓"
            : "Осталось \(max(0, target - completed)) заказов"
        )
        .font(.caption)
        .foregroundStyle(completed >= target ? Color.kxGreen : .secondary)
        .frame(maxWidth: .infinity, alignment: .leading)
      }
    }
  }
}

struct RouteSummaryCard: View {
  let route: Route
  let customers: [Customer]

  var body: some View {
    let money = EarningsCalculator.route(route, customers: customers)
    KXCard {
      VStack(alignment: .leading, spacing: 7) {
        HStack {
          Text("✓ \(route.type.rawValue) · \(route.warehouse.rawValue)")
            .font(.headline)
          Spacer()
          Text(KXFormat.money(money.gross)).bold()
        }
        Text(
          "\(route.type.rings) колечко · трасса #\(route.sequence) · \(route.factualOrders) заказов"
            + (route.distanceKm.map { " · \(KXFormat.number($0)) км" } ?? "")
        )
        .font(.caption)
        .foregroundStyle(.secondary)
        if money.tips > 0 {
          Text("Чаевые \(KXFormat.money(money.tips))")
            .font(.caption)
            .foregroundStyle(Color.kxGreen)
        }
      }
    }
  }
}

extension EarningsCalculator {
  static func preview(
    date: Date,
    type: RouteType,
    orders: Int,
    tips: Int64
  ) -> RouteMoney {
    let weekday = Calendar.current.component(.weekday, from: date)
    let highRate = weekday == 1 || weekday == 6 || weekday == 7
    let rates = KXRate.at(date)
    let rate = highRate ? rates.weekend : rates.weekday
    return RouteMoney(
      base: Int64(max(0, orders)) * rate,
      regionBonus: type == .region ? rates.region : 0,
      tips: tips
    )
  }
}

struct StartShiftSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context

  @Query(sort: \CalendarPlan.startMinutes) private var plans: [CalendarPlan]
  @State private var warehouse: Warehouse = .liboc
  @State private var plannedRings = 4
  @State private var queueOdometer = ""
  @State private var errorMessage = ""

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 18) {
          KXHeader(
            title: "Начать смену",
            subtitle: "Выберите склад и план колечек"
          )

          KXCard {
            VStack(spacing: 16) {
              KXWarehouseChoices(selection: $warehouse)

              Divider()

              HStack {
                Text("План: \(plannedRings) колечка")
                  .font(.headline)
                Spacer()
                Stepper("", value: $plannedRings, in: 1...20)
                  .labelsHidden()
              }

              KXInput(
                title: "Спидометр при входе",
                text: $queueOdometer,
                keyboard: .decimalPad
              )
            }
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
      .safeAreaInset(edge: .bottom, spacing: 0) {
        VStack(spacing: 10) {
          KXErrorText(text: errorMessage)
          KXPrimaryButton(title: "Начать смену", icon: "play.fill") { KXKeyboard.dismiss(); save() }
        }
        .padding(18)
        .background(Color.kxBackground)
      }
      .onAppear {
        let today = plans.filter { $0.deletedAt == nil && $0.date.sameDay(as: .now) }
        let stored = UserDefaults.standard.string(forKey: "kxDefaultWarehouse") ?? ""
        warehouse = today.first?.warehouse ?? Warehouse(rawValue: stored) ?? .liboc
        if !today.isEmpty { plannedRings = max(1, today.reduce(0) { $0 + $1.plannedRings }) }
      }
    }
  }

  private func save() {
    errorMessage = ""
    let odometer = Double(queueOdometer.replacingOccurrences(of: ",", with: "."))
    if !queueOdometer.isEmpty && (odometer == nil || !(odometer?.isFinite ?? false) || (odometer ?? 0) < 0) {
      errorMessage = "Введите корректный километраж."
      return
    }
    let shift = Shift(
      warehouse: warehouse,
      status: .active,
      plannedRings: plannedRings,
      startedAt: Date.now,
      queueOdometer: odometer,
      source: .manual
    )
    shift.simple = UserDefaults.standard.bool(forKey: "kxSimple")
    shift.queuedAt = shift.simple ? nil : shift.startedAt
    context.insert(shift)
    audit(
      context,
      action: "create",
      entityType: "shift",
      entityID: shift.id.uuidString,
      details: "Начата смена: \(warehouse.rawValue), план \(plannedRings)K"
    )
    do {
      try context.save()
      dismiss()
    } catch {
      errorMessage = "Не удалось сохранить смену: \(error.localizedDescription)"
    }
  }
}

struct CloseShiftSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context

  let shift: Shift
  let routes: [Route]

  @State private var reason = ""
  @State private var closingOdometer = ""
  @State private var errorMessage = ""

  private var completedRings: Int {
    routes.filter { $0.deletedAt == nil }.reduce(0) { $0 + $1.type.rings }
  }

  private var isEarly: Bool { completedRings < shift.plannedRings }

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 18) {
          KXHeader(
            title: "Закрыть смену",
            subtitle: isEarly
              ? "План не выполнен: \(completedRings)/\(shift.plannedRings)K"
              : "План выполнен"
          )

          KXCard {
            VStack(alignment: .leading, spacing: 14) {
              if isEarly {
                Text("Причина досрочного закрытия")
                  .font(.headline)
                KXInput(
                  title: "Например: закончились трассы / личная причина",
                  text: $reason
                )
                Text("Причина обязательна, поскольку план колечек не выполнен.")
                  .font(.caption)
                  .foregroundStyle(.orange)
              }

              Text("Километраж при закрытии")
                .font(.headline)
              KXInput(
                title: "Показание спидометра, если известно",
                text: $closingOdometer,
                keyboard: .decimalPad
              )
            }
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
      .safeAreaInset(edge: .bottom, spacing: 0) {
        VStack(spacing: 10) {
          KXErrorText(text: errorMessage)
          KXPrimaryButton(title: "Закрыть смену", icon: "stop.fill") { KXKeyboard.dismiss(); closeShift() }
        }
        .padding(18)
        .background(Color.kxBackground)
      }
    }
  }

  private func closeShift() {
    errorMessage = ""
    let trimmedReason = reason.trimmingCharacters(in: .whitespacesAndNewlines)
    let odometer = Double(closingOdometer.replacingOccurrences(of: ",", with: "."))

    if isEarly && trimmedReason.isEmpty {
      errorMessage = "Укажите причину досрочного закрытия смены."
      return
    }
    if !closingOdometer.isEmpty && (odometer == nil || !(odometer?.isFinite ?? false) || (odometer ?? 0) < 0) {
      errorMessage = "Укажите корректный километраж при закрытии."
      return
    }
    if let start = shift.queueOdometer, let odometer, odometer < start {
      errorMessage = "Конечный километраж не может быть меньше начального."
      return
    }

    shift.endedAt = Date.now
    shift.closingOdometer = odometer
    shift.closeReason = trimmedReason
    shift.status = isEarly ? .partial : .complete
    audit(
      context,
      action: "close",
      entityType: "shift",
      entityID: shift.id.uuidString,
      details: isEarly ? "Досрочно: \(trimmedReason)" : "Смена завершена по плану"
    )
    do {
      try context.save()
      dismiss()
      KXReaction.finishDay(shift,context:context)
    } catch {
      context.rollback()
      errorMessage = "Не удалось закрыть смену: \(error.localizedDescription)"
    }
  }
}

struct RouteDetailSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Environment(\.modelContext) private var context
  @EnvironmentObject private var developerAccess: DeveloperAccess

  @Query(sort: \Customer.position) private var allCustomers: [Customer]

  let route: Route

  @State private var routeType: RouteType = .ot
  @State private var factualOrders = ""
  @State private var distanceKm = ""
  @State private var note = ""
  @State private var errorMessage = ""
  @State private var selectedCustomer: Customer?
  @State private var editTimes = false
  @State private var unlock = false
  @State private var confirmDelete = false

  private var routeCustomers: [Customer] {
    allCustomers
      .filter { !$0.cancelled && $0.deletedAt == nil && $0.routeID == route.id }
      .sorted {
        if $0.photoOrder != $1.photoOrder { return $0.photoOrder < $1.photoOrder }
        return $0.position < $1.position
      }
  }

  private var money: RouteMoney {
    EarningsCalculator.preview(
      date: route.date,
      type: routeType,
      orders: Int(factualOrders) ?? route.factualOrders,
      tips: routeCustomers.reduce(Int64(0)) { $0 + $1.tipValue }
    )
  }

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(spacing: 16) {
          KXHeader(
            title: "Трасса #\(route.sequence)",
            subtitle: KXFormat.date(route.date)
          )

          KXCard {
            VStack(spacing: 14) {
              Picker("Тип трассы", selection: $routeType) {
                ForEach(RouteType.allCases) { type in
                  Text(type.rawValue).tag(type)
                }
              }
              .pickerStyle(.segmented)
              .disabled(!developerAccess.isUnlocked)

              KXInput(
                title: "Количество заказов",
                text: $factualOrders,
                keyboard: .numberPad,
                disabled: !developerAccess.isUnlocked
              )
              KXInput(
                title: "Километраж",
                text: $distanceKm,
                keyboard: .decimalPad,
                disabled: !developerAccess.isUnlocked
              )
              KXInput(
                title: "Комментарий",
                text: $note,
                disabled: !developerAccess.isUnlocked
              )
            }
          }

          KXCard {
            VStack(alignment: .leading, spacing: 9) {
              Text("Расчёт")
                .font(.title3.bold())
              LabeledContent("Базовая оплата", value: KXFormat.money(money.base))
              LabeledContent("Region", value: KXFormat.money(money.regionBonus))
              LabeledContent("Чаевые клиентов", value: KXFormat.money(money.tips))
              Divider()
              LabeledContent("Итог по трассе", value: KXFormat.money(money.gross))
                .font(.headline)
              Text("Чаевые и итог по трассе рассчитываются автоматически.")
                .font(.caption)
                .foregroundStyle(.secondary)
            }
          }

          if route.confirmed {
            Button { editTimes = true } label: {
              KXSectionRow(title: "Время трассы", subtitle: "Очередь, рампа, выезд, возврат, закрытие", icon: "clock")
            }.buttonStyle(.plain)
          }

          if !routeCustomers.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
              Text("Заказы")
                .font(.title2.bold())
              ForEach(routeCustomers) { customer in
                Button {
                  selectedCustomer = customer
                } label: {
                  KXCard {
                    HStack {
                      TripOrderSummary(row: customer)
                      Spacer()
                      Image(systemName: "chevron.right")
                        .foregroundStyle(.secondary)
                    }
                  }
                }
                .buttonStyle(.plain)
              }
            }
          }

          if developerAccess.isUnlocked {
            KXErrorText(text: errorMessage)
            KXPrimaryButton(title: "Сохранить изменения", icon: "checkmark") {
              save()
            }
            KXSecondaryButton(title: "Удалить трассу", icon: "trash", destructive: true) {
              confirmDelete = true
            }
          } else {
            KXSecondaryButton(title: "Разблокировать правки", icon: "lock.open") { unlock = true }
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
      .onAppear {
        routeType = route.type
        factualOrders = String(route.factualOrders)
        distanceKm = route.distanceKm.map { KXFormat.number($0) } ?? ""
        note = route.note
      }
      .onChange(of: route.factualOrders) { _, value in factualOrders = String(value) }
      .sheet(isPresented: $unlock) { InlineDeveloperAccess() }
      .sheet(isPresented: $editTimes) { RoutePhaseEditor(route: route) }
      .sheet(item: $selectedCustomer) { customer in
        CustomerEditorSheet(customer: customer, preferredRouteID: route.id)
      }
      .alert("Удалить трассу?", isPresented: $confirmDelete) {
        Button("Удалить", role: .destructive) {
          guard developerAccess.isUnlocked else { unlock = true; return }
          let deletionDate = Date.now
          DataIntegrityService.softDeleteRoute(
            route,
            customers: allCustomers,
            at: deletionDate
          )
          audit(
            context,
            action: "delete",
            entityType: "route",
            entityID: route.id.uuidString,
            details: "Трасса и связанные клиенты перемещены в корзину"
          )
          do { try context.save(); dismiss() }
          catch { context.rollback(); errorMessage = error.localizedDescription }
        }
        Button("Отмена", role: .cancel) {}
      }
    }
  }

  private func save() {
    errorMessage = ""
    guard developerAccess.isUnlocked, route.confirmed, route.deletedAt == nil else { return }
    guard let orders = Int(factualOrders), (0...999).contains(orders), orders >= routeCustomers.count else {
      errorMessage = "Проверь число заказов. В списке уже \(routeCustomers.count)."
      return
    }
    let km = Double(distanceKm.replacingOccurrences(of: ",", with: "."))
    guard distanceKm.isEmpty || (0...5000).contains(km ?? -1) else {
      errorMessage = "Введите корректный километраж."
      return
    }
    route.type = routeType
    for customer in routeCustomers { customer.routeType = routeType }
    route.factualOrders = orders
    route.distanceKm = km
    route.note = note
    route.sourceRaw = DataSource.correction.rawValue
    audit(
      context,
      action: "edit",
      entityType: "route",
      entityID: route.id.uuidString,
      details: "\(routeType.rawValue), \(orders) заказов, \(km.map { KXFormat.number($0) + " км" } ?? "без километража")"
    )
    do {
      try context.save()
      dismiss()
    } catch {
      context.rollback()
      errorMessage = "Не удалось сохранить: \(error.localizedDescription)"
    }
  }
}

// MARK: - Calendar
