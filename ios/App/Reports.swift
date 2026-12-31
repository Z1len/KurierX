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

// MARK: - Statistics

struct StatisticsView: View {
  enum Period: String, CaseIterable, Identifiable {
    case day = "День"
    case week = "Неделя"
    case month = "Месяц"
    case custom = "Период"
    case all = "Всё"
    var id: String { rawValue }
  }

  @Query(sort: \Shift.date, order: .reverse) private var shifts: [Shift]
  @Query(sort: \Route.date, order: .reverse) private var routes: [Route]
  @Query(sort: \Customer.date, order: .reverse) private var customers: [Customer]
  @Query(sort: \FinancialEntry.date, order: .reverse) private var finances: [FinancialEntry]
  @Query(sort: \FuelEntry.date, order: .reverse) private var expenses: [FuelEntry]
  @Query(sort: \AdvanceEntry.date, order: .reverse) private var advances: [AdvanceEntry]

  @State private var period: Period = .month
  @State private var customStart =
    Calendar.current.date(byAdding: .day, value: -30, to: Date.now) ?? Date.now
  @State private var customEnd = Date.now
  @State private var showDateRange = false

  private var visibleShiftIDs: Set<UUID> {
    Set(shifts.filter { $0.deletedAt == nil }.map(\.id))
  }

  private var filteredRoutes: [Route] {
    routes.filter {
      $0.confirmed && $0.deletedAt == nil && visibleShiftIDs.contains($0.shiftID) && included($0.date)
    }
  }

  private var filteredShifts: [Shift] {
    shifts.filter { $0.deletedAt == nil && included($0.date) }
  }

  private var routeResults: [(Route, RouteMoney)] {
    filteredRoutes.map { ($0, EarningsCalculator.route($0, customers: customers)) }
  }

  private var orders: Int { filteredRoutes.reduce(0) { $0 + $1.factualOrders } }
  private var rings: Int { filteredRoutes.reduce(0) { $0 + $1.type.rings } }
  private var minutes: Int { filteredShifts.reduce(0) { $0 + $1.durationMinutes } }
  private var base: Int64 { routeResults.reduce(Int64(0)) { $0 + $1.1.base } }
  private var regionBonus: Int64 { routeResults.reduce(Int64(0)) { $0 + $1.1.regionBonus } }
  private var tips: Int64 { routeResults.reduce(Int64(0)) { $0 + $1.1.tips } }
  private var routeGross: Int64 { routeResults.reduce(Int64(0)) { $0 + $1.1.gross } }
  private var bonuses: Int64 {
    finances.filter { $0.deletedAt == nil && included($0.date) && $0.kind == .bonus }
      .reduce(Int64(0)) { $0 + $1.amountHellers }
  }
  private var compensations: Int64 {
    finances.filter { $0.deletedAt == nil && included($0.date) && $0.kind == .compensation }
      .reduce(Int64(0)) { $0 + $1.amountHellers }
  }
  private var penalties: Int64 {
    finances.filter { $0.deletedAt == nil && included($0.date) && $0.kind == .penalty }
      .reduce(Int64(0)) { $0 + $1.amountHellers }
  }
  private var diesel: Int64 {
    expenses.filter { $0.deletedAt == nil && included($0.date) }
      .reduce(Int64(0)) { $0 + $1.amountHellers }
  }
  private var advance: Int64 {
    advances.filter { $0.deletedAt == nil && included($0.date) }
      .reduce(Int64(0)) { $0 + $1.amountHellers }
  }
  private var total: Int64 {
    routeGross + bonuses + compensations - penalties - diesel - advance
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 16) {
        periodHeader.padding(.top, 8)

        if period == .custom {
          Button {
            showDateRange = true
          } label: {
            Label(
              "\(KXFormat.shortDate(customStart)) — \(KXFormat.shortDate(customEnd))",
              systemImage: "calendar.badge.clock"
            )
          }
          .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true))
        }

        ReportHeader(payout: total, routes: filteredRoutes, customers: customers, period: period, customStart: customStart, customEnd: customEnd)
        KXCard {
          VStack(alignment: .leading, spacing: 10) {
            Text("\(orders) заказов")
              .font(.system(size: 34, weight: .bold, design: .rounded))
            Text("\(rings) колечек · \(filteredShifts.count) смен · \(KXFormat.duration(minutes))")
              .foregroundStyle(.secondary)
            Divider()
            Text(
              "OT \(filteredRoutes.filter { $0.type == .ot }.count) · Region \(filteredRoutes.filter { $0.type == .region }.count) · Express \(filteredRoutes.filter { $0.type == .express }.count)"
            )
            Text("Базовая оплата \(KXFormat.money(base))")
            Text("Region \(KXFormat.money(regionBonus)) · чаевые \(KXFormat.money(tips))")
            Text("По трассам \(KXFormat.money(routeGross))")
              .font(.title2.bold())
          }
        }

        LazyVGrid(
          columns: [GridItem(.flexible()), GridItem(.flexible())],
          spacing: 12
        ) {
          metric(KXFormat.money(orders > 0 ? total / Int64(orders) : 0), "Kč / заказ")
          metric(KXFormat.money(minutes > 0 ? total * 60 / Int64(minutes) : 0), "Kč / час")
          metric(
            String(format: "%.2f", minutes > 0 ? Double(orders) * 60 / Double(minutes) : 0),
            "Заказов / час")
          metric(
            String(format: "%.2f", minutes > 0 ? Double(rings) * 60 / Double(minutes) : 0),
            "Колечек / час")
          metric(KXFormat.money(orders > 0 ? tips / Int64(orders) : 0), "Чаевые / заказ")
          metric(KXFormat.money(total), "Итого")
        }

        KXCard {
          VStack(alignment: .leading, spacing: 9) {
            Text("Финансы за выбранный период")
              .font(.title2.bold())
            LabeledContent("Трассы", value: KXFormat.money(routeGross))
            LabeledContent("Бонусы", value: KXFormat.money(bonuses))
            LabeledContent("Компенсации", value: KXFormat.money(compensations))
            LabeledContent("Штрафы", value: "− \(KXFormat.money(penalties))")
            LabeledContent("Дизель и авторасходы", value: "− \(KXFormat.money(diesel))")
            LabeledContent("Авансы", value: "− \(KXFormat.money(advance))")
            Divider()
            LabeledContent("Итог", value: KXFormat.money(total))
              .font(.headline)
          }
        }

        if !filteredRoutes.isEmpty {
          KXCard {
            VStack(alignment: .leading, spacing: 10) {
              Text("Заработок по трассам")
                .font(.headline)
              Chart(filteredRoutes) { route in
                BarMark(
                  x: .value("Дата", route.date, unit: .day),
                  y: .value(
                    "Kč", Double(EarningsCalculator.route(route, customers: customers).gross) / 100)
                )
                .foregroundStyle(Color.kxGreen.gradient)
              }
              .frame(height: 190)
            }
          }
        }
      }
      .padding(.horizontal, 18)
      .padding(.bottom, 24)
    }
    .kxPageBackground()
    .navigationBarHidden(true)
    .sheet(isPresented: $showDateRange) {
      CustomPeriodSheet(start: $customStart, end: $customEnd) { period = .custom }
        .presentationDetents([.large])
    }
  }

  private var periodTitle: String {
    switch period {
    case .day: return "Сегодня"
    case .week: return "Эта неделя"
    case .month: return KXFormat.monthTitle(.now)
    case .custom: return "Свой период"
    case .all: return "Всё время"
    }
  }

  // ReportsDashboard.ReportHeader: a calendar control above four underlined tabs.
  // The range calendar remains transactional: cancel/back never changes the report.
  private var periodHeader: some View {
    VStack(spacing: 9) {
      HStack(spacing: 12) {
        Text("Отчёты").font(.system(size: 30, weight: .bold)).layoutPriority(1)
        Spacer(minLength: 0)
        Menu {
          Button("Сегодня") { period = .day }
          Button("Эта неделя") { period = .week }
          Button("Текущий месяц") { period = .month }
          Button("Выбрать период") { showDateRange = true }
          Button("Всё время") { period = .all }
        } label: {
          HStack(spacing: 7) {
            Image(systemName: "calendar").foregroundStyle(Color.kxGreen)
            Text(periodTitle)
            Image(systemName: "chevron.down").font(.caption2.weight(.bold)).foregroundStyle(Color.kxMuted)
          }
        }
        .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true, fullWidth: false))
        .accessibilityLabel("Период отчёта: " + periodTitle)
      }
      HStack(spacing: 0) {
        ForEach([Period.day, .week, .month, .all]) { item in
          Button { period = item } label: {
            VStack(spacing: 0) {
              Text(item == .all ? "Всё время" : item.rawValue)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(period == item ? Color.kxGreen : Color.kxMuted)
                .frame(maxWidth: .infinity, minHeight: 46)
              Capsule().fill(period == item ? Color.kxGreen : .clear).frame(height: 3).padding(.horizontal, 7)
            }
            .contentShape(Rectangle())
          }
          .buttonStyle(.plain)
          .accessibilityAddTraits(period == item ? .isSelected : [])
        }
      }
      .overlay(alignment: .bottom) { Rectangle().fill(Color.kxOutline).frame(height: 1) }
    }
  }

  private func included(_ date: Date) -> Bool {
    let calendar = Calendar.current
    let now = Date.now
    switch period {
    case .day:
      return calendar.isDateInToday(date)
    case .week:
      return calendar.dateInterval(of: .weekOfYear, for: now)?.contains(date) ?? true
    case .month:
      return date.monthKey == now.monthKey
    case .custom:
      let start = customStart.startOfDay
      let end = customEnd.adding(days: 1).startOfDay
      return date >= start && date < end
    case .all:
      return true
    }
  }

  private func metric(_ value: String, _ title: String) -> some View {
    KXCard {
      VStack(alignment: .leading, spacing: 5) {
        Text(value)
          .font(.title2.bold())
          .lineLimit(1)
          .minimumScaleFactor(0.72)
        Text(title)
          .font(.caption)
          .foregroundStyle(.secondary)
      }
    }
  }
}

struct CustomPeriodSheet: View {
  @Environment(\.dismiss) private var dismiss
  @Binding var start: Date
  @Binding var end: Date
  let onApply: () -> Void
  @State private var draftStart: Date
  @State private var draftEnd: Date
  @State private var editingStart = true
  @State private var errorMessage = ""

  init(start: Binding<Date>, end: Binding<Date>, onApply: @escaping () -> Void = {}) {
    _start = start
    _end = end
    self.onApply = onApply
    _draftStart = State(initialValue: start.wrappedValue.startOfDay)
    _draftEnd = State(initialValue: max(start.wrappedValue, end.wrappedValue).startOfDay)
  }

  var body: some View {
    NavigationStack {
      ScrollView {
        VStack(alignment: .leading, spacing: 18) {
          Text("Выбери начало и конец периода в календаре.")
            .font(.subheadline)
            .foregroundStyle(.secondary)

          HStack(spacing: 10) {
            dateButton("Начало", date: draftStart, selected: editingStart) { editingStart = true }
            Image(systemName: "arrow.right").foregroundStyle(.secondary)
            dateButton("Конец", date: draftEnd, selected: !editingStart) { editingStart = false }
          }

          KXCard {
            Group {
              if editingStart {
                DatePicker("Начало периода", selection: $draftStart, displayedComponents: .date)
              } else {
                DatePicker("Конец периода", selection: $draftEnd, in: draftStart..., displayedComponents: .date)
              }
            }
            .datePickerStyle(.graphical)
            .labelsHidden()
            .tint(.kxGreen)
            .environment(\.locale, Locale(identifier: "ru_RU"))
          }

          Text("\(KXFormat.shortDate(draftStart)) — \(KXFormat.shortDate(draftEnd)) · включительно")
            .font(.subheadline.weight(.semibold))
            .frame(maxWidth: .infinity, alignment: .center)
          KXErrorText(text: errorMessage)
        }
        .padding(18)
      }
      .kxPageBackground()
      .navigationTitle("Выбрать период")
      .navigationBarTitleDisplayMode(.inline)
      .kxBackButton()
      .safeAreaInset(edge: .bottom, spacing: 0) {
        VStack(spacing: 10) {
          KXPrimaryButton(title: "Применить период", icon: "checkmark", action: apply)
          KXSecondaryButton(title: "Отмена") { dismiss() }
        }
        .padding(18)
        .background(Color.kxBackground)
      }
      .onChange(of: draftStart) { _, value in
        if draftEnd < value { draftEnd = value }
        errorMessage = ""
      }
    }
  }

  private func dateButton(_ title: String, date: Date, selected: Bool, action: @escaping () -> Void) -> some View {
    Button(action: action) {
      VStack(alignment: .leading, spacing: 6) {
        Text(title).font(.caption).foregroundStyle(.secondary)
        Text(date.formatted(.dateTime.day().month(.abbreviated).year().locale(Locale(identifier: "ru_RU"))))
          .font(.subheadline.weight(.semibold))
          .lineLimit(1)
          .minimumScaleFactor(0.75)
      }
      .frame(maxWidth: .infinity, alignment: .leading)
      .padding(12)
      .background(selected ? Color.kxGreen.opacity(0.16) : Color.kxSurface, in: RoundedRectangle(cornerRadius: 14))
      .overlay {
        RoundedRectangle(cornerRadius: 14)
          .stroke(selected ? Color.kxGreen : Color.clear, lineWidth: 1.5)
      }
    }
    .buttonStyle(.plain)
    .accessibilityLabel("\(title): \(KXFormat.shortDate(date))")
    .accessibilityAddTraits(selected ? .isSelected : [])
  }

  private func apply() {
    guard draftEnd.startOfDay >= draftStart.startOfDay else {
      errorMessage = "Дата окончания не может быть раньше начала."
      return
    }
    start = draftStart.startOfDay
    end = draftEnd.startOfDay
    onApply()
    dismiss()
  }
}

// MARK: - Scanner
