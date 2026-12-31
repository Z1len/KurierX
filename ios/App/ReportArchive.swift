import SwiftUI
import SwiftData
import Charts
import MapKit
import FirebaseCore
import FirebaseAuth
import FirebaseFirestore

private let reportMint = Color(red: 0.46, green: 0.88, blue: 0.69)

private enum KXReportMetric: String, CaseIterable, Identifiable {
    case income = "Доход по трассам"
    case orders = "Заказы"
    case tips = "Чаевые"
    case work = "Время работы"
    case rings = "Колечки"
    case km = "Километры"
    var id: String { rawValue }

    func display(_ value: Int64) -> String {
        switch self {
        case .income, .tips: return KXFormat.money(value)
        case .orders, .rings: return String(value)
        case .work: return KXFormat.duration(Int(value / 60))
        case .km: return KXFormat.number(Double(value) / 1000) + " км"
        }
    }
    func graph(_ value: Int64) -> Double {
        switch self {
        case .income, .tips: return Double(value) / 100
        case .work: return Double(value) / 3600
        case .km: return Double(value) / 1000
        default: return Double(value)
        }
    }
}

private struct KXReportDay: Identifiable {
    let date: Date
    var id: Date { date }
    var gross: Int64 = 0
    var tips: Int64 = 0
    var seconds: Int64 = 0
    var deliveries: Int64 = 0
    var rings: Int64 = 0
    var meters: Int64 = 0
    var count = 0

    func amount(_ metric: KXReportMetric) -> Int64 {
        switch metric {
        case .income: return gross
        case .tips: return tips
        case .orders: return deliveries
        case .rings: return rings
        case .work: return seconds
        case .km: return meters
        }
    }
}

private struct KXReportData {
    let routes: [Route]
    let days: [KXReportDay]
    let orders: [UUID: [Customer]]
    let months: [Date]
    init(shifts: [Shift], trips: [Route], customers: [Customer]) {
        let eligible = shifts.filter { $0.deletedAt == nil && $0.status != .planned }
        let ids = Set(eligible.map(\.id))
        let valid = trips.filter { $0.confirmed && $0.deletedAt == nil && ids.contains($0.shiftID) }
        self.routes = valid
        let tripIDs = Set(valid.map(\.id))
        var groups: [UUID: [Customer]] = [:]
        for c in customers {
            guard c.deletedAt == nil, !c.cancelled, let rid = c.routeID, tripIDs.contains(rid) else { continue }
            groups[rid, default: []].append(c)
        }
        self.orders = groups
        var totals: [Date: KXReportDay] = [:]
        for trip in valid {
            let d = trip.date.startOfDay
            var day = totals[d] ?? KXReportDay(date: d)
            let money = EarningsCalculator.route(trip, customers: groups[trip.id] ?? [])
            day.gross += money.gross
            day.tips += money.tips
            day.deliveries += Int64(trip.factualOrders)
            day.rings += Int64(trip.type.rings)
            day.count += 1
            if let km = trip.distanceKm, (0...100_000).contains(km) { day.meters += Int64((km * 1000).rounded()) }
            totals[d] = day
        }
        for shift in eligible {
            let d = shift.date.startOfDay
            guard let start = shift.startedAt, let end = shift.endedAt, end >= start else { continue }
            totals[d, default: KXReportDay(date: d)].seconds += Int64(end.timeIntervalSince(start))
        }
        self.days = totals.values.sorted { $0.date < $1.date }
        let anchors = totals.values.filter { $0.count > 0 }.compactMap { Calendar.current.dateInterval(of: .month, for: $0.date)?.start }
        self.months = Set(anchors).sorted(by: >)
    }
}

private struct KXReportLane: Identifiable {
    let label: String
    let dates: [Date]
    let amounts: [Int64]
    var id: String { label }
    var total: Int64 { amounts.last ?? 0 }

    init(label: String, start: Date, end: Date, metric: KXReportMetric, data: KXReportData, monthly: Bool = false) {
        self.label = label
        let calendar = Calendar.current
        let first = start.startOfDay, last = end.startOfDay
        var totals: [Date: Int64] = [:]
        for day in data.days where day.date >= first && day.date <= last {
            let d = monthly ? calendar.dateInterval(of: .month, for: day.date)?.start ?? day.date : day.date
            totals[d, default: 0] += day.amount(metric)
        }
        var dates: [Date] = []
        var cursor = monthly ? calendar.dateInterval(of: .month, for: first)?.start ?? first : first
        while cursor <= last, dates.count < 1200 {
            dates.append(cursor)
            guard let next = calendar.date(byAdding: monthly ? .month : .day, value: 1, to: cursor), next > cursor else { break }
            cursor = next
        }
        if cursor <= last, dates.count == 1200 { dates = totals.keys.sorted() }
        self.dates = dates
        var sum: Int64 = 0
        self.amounts = dates.map { day in
            sum += totals[day] ?? 0
            return sum
        }
    }

    static func month(_ date: Date, cutoff: Int, metric: KXReportMetric, data: KXReportData) -> KXReportLane {
        let c = Calendar.current
        let length = c.range(of: .day, in: .month, for: date)?.count ?? 31
        let maximum = date.monthKey == Date.now.monthKey ? c.component(.day, from: Date.now) : length
        let limit = min(length, maximum, max(1, cutoff))
        let first = c.dateInterval(of: .month, for: date)?.start ?? date.startOfDay
        return KXReportLane(label: KXFormat.monthTitle(date), start: first, end: first.adding(days: limit - 1), metric: metric, data: data)
    }
}

private struct KXHistoryChart: View {
    let lanes: [KXReportLane]
    let metric: KXReportMetric
    var monthly = false
    @State private var selected: Int?
    init(lanes: [KXReportLane], metric: KXReportMetric, monthly: Bool = false) {
        self.lanes = lanes
        self.metric = metric
        self.monthly = monthly
    }

    private var colors: [Color] {
        let series: [Color] = [.kxGreen, reportMint, .cyan, .purple, .yellow, .pink, .indigo]
        return lanes.indices.map { series[$0 % series.count] }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Chart {
                ForEach(lanes) { lane in
                    ForEach(lane.amounts.indices, id: \.self) { i in
                        LineMark(x: .value("Период", i + 1), y: .value("Сумма", metric.graph(lane.amounts[i])))
                            .foregroundStyle(by: .value("Период", lane.label))
                            .lineStyle(StrokeStyle(lineWidth: lane.id == lanes.first?.id ? 3 : 1.5))
                            .symbol(.circle)
                            .symbolSize(lane.amounts.count == 1 ? 64 : 1)
                    }
                }
                if let selected {
                    RuleMark(x: .value("Позиция", selected)).foregroundStyle(Color.secondary)
                }
            }
            .chartForegroundStyleScale(domain: lanes.map(\.label), range: colors)
            .chartLegend(.hidden)
            .chartXSelection(value: $selected)
            .frame(height: 180)
            Text(monthly ? "Накопительно по месяцам" : "Накопительно по дням")
                .font(.caption).foregroundStyle(.secondary)
            ForEach(lanes) { lane in
                let pos = selected.map { $0 - 1 } ?? (lane.amounts.count - 1)
                if lane.amounts.indices.contains(pos) {
                    let date = lane.dates[pos]
                    let when = monthly ? KXFormat.monthTitle(date) : KXFormat.shortDate(date)
                    HStack {
                        Circle().fill(colors[lanes.firstIndex(where: { $0.id == lane.id }) ?? 0]).frame(width: 8, height: 8)
                        LabeledContent(selected == nil ? lane.label : when, value: metric.display(lane.amounts[pos]))
                    }
                        .font(.subheadline.monospacedDigit())
                }
            }
            if selected != nil {
                KXSecondaryButton(title: "Итоги периода", icon: "chart.bar", compact: true) { selected = nil }
            }
        }.onChange(of: lanes.map(\.id)) { _, _ in selected = nil }
    }
}

struct ReportHeader: View {
    let payout: Int64
    let routes: [Route]
    let customers: [Customer]
    var period: StatisticsView.Period = .month
    var customStart: Date = .now
    var customEnd: Date = .now
    @SwiftData.Query private var shifts: [Shift]
    @SwiftData.Query private var allRoutes: [Route]
    @State private var metric = KXReportMetric.income
    @State private var compare = true

    init(payout: Int64, routes: [Route], customers: [Customer], period: StatisticsView.Period = .month,
         customStart: Date = .now, customEnd: Date = .now) {
        self.payout = payout
        self.routes = routes
        self.customers = customers
        self.period = period
        self.customStart = customStart
        self.customEnd = customEnd
    }

    private struct Window {
        let start: Date
        let end: Date
        let previousStart: Date?
        let previousEnd: Date?
    }
    private func dateWindow(_ data: KXReportData) -> Window {
        let today = Date.now.startOfDay
        let calendar = Calendar.current
        switch period {
        case .day:
            return Window(start: today, end: today, previousStart: today.adding(days: -1), previousEnd: today.adding(days: -1))
        case .week:
            let start = calendar.dateInterval(of: .weekOfYear, for: today)?.start ?? today
            return Window(start: start, end: today, previousStart: start.adding(days: -7), previousEnd: today.adding(days: -7))
        case .month:
            let start = calendar.dateInterval(of: .month, for: today)?.start ?? today
            let previous = calendar.date(byAdding: .month, value: -1, to: start) ?? start
            let day = calendar.component(.day, from: today)
            let limit = calendar.range(of: .day, in: .month, for: today)?.count ?? 31
            let end = day == limit ? start.adding(days: -1) : min(previous.adding(days: day - 1), start.adding(days: -1))
            return Window(start: start, end: today, previousStart: previous, previousEnd: end)
        case .custom:
            let start = customStart.startOfDay
            let n = 1 + max(0, calendar.dateComponents([.day], from: start, to: customEnd.startOfDay).day ?? 0)
            return Window(start: start, end: customEnd.startOfDay, previousStart: start.adding(days: -n), previousEnd: start.adding(days: -1))
        case .all:
            return Window(start: data.days.first?.date ?? today, end: data.days.last?.date ?? today, previousStart: nil, previousEnd: nil)
        }
    }

    private func trends(_ data: KXReportData, _ window: Window) -> some View {
        let length = Calendar.current.dateComponents([.day], from: window.start, to: window.end).day ?? 0
        let monthly = period == .all || length >= 62
        var lanes = [KXReportLane(label: "Выбранный период", start: window.start, end: window.end, metric: metric, data: data, monthly: monthly)]
        if compare, let start = window.previousStart, let end = window.previousEnd,
           data.days.contains(where: { $0.date >= start && $0.date <= end }) {
            lanes.append(KXReportLane(label: "Предыдущий период", start: start, end: end, metric: metric, data: data, monthly: monthly))
        }
        let difference = lanes.count > 1 ? lanes[0].total - lanes[1].total : nil
        return KXCard {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Picker("Показатель", selection: $metric) {
                        ForEach(KXReportMetric.allCases) { item in Text(item.rawValue).tag(item) }
                    }.labelsHidden().tint(Color.primary)
                    Spacer()
                    if period != .all {
                        Toggle("Сравнить", isOn: $compare).labelsHidden().tint(Color.kxGreen)
                    }
                }
                Text(metric.display(lanes[0].total))
                    .font(.system(size: 33, weight: .bold, design: .rounded)).minimumScaleFactor(0.65).lineLimit(1)
                if let difference {
                    let relation = difference == 0 ? "Без изменений" : (difference > 0 ? "Больше на " : "Меньше на ") + metric.display(abs(difference))
                    Text(relation).font(.subheadline.bold()).foregroundStyle(difference >= 0 ? reportMint : Color.red)
                } else if period != .all && compare {
                    Text("В предыдущем периоде нет смен для сравнения.").font(.caption).foregroundStyle(.secondary)
                }
                if !data.days.isEmpty { KXHistoryChart(lanes: lanes, metric: metric, monthly: monthly) }
                Divider()
                LabeledContent("К выплате", value: KXFormat.money(payout)).font(.headline)
            }
        }
    }

    var body: some View {
        let data = KXReportData(shifts: shifts, trips: allRoutes, customers: customers)
        let window = dateWindow(data)
        VStack(spacing: 10) {
            trends(data, window)
            HStack(spacing: 10) {
                NavigationLink { MonthlyArchiveView() } label: { action("Мои месяцы", "calendar") }
                NavigationLink { DistrictArchiveView() } label: { action("Карта районов", "map.fill") }
            }
            NavigationLink { PhaseArchiveView(initial: routes.map(\.date).max() ?? window.end) } label: {
                action("Куда ушло время", "clock")
            }
            NavigationLink { PortalImportView() } label: { action("Сверка с порталом", "checkmark.seal") }
            PortalComparisonCard(from: window.start, through: window.end)
        }
    }

    private func action(_ title: String, _ symbol: String) -> some View {
        Label(title, systemImage: symbol).font(.subheadline.bold()).lineLimit(1).minimumScaleFactor(0.68)
            .frame(maxWidth: .infinity).frame(minHeight: 44)
            .background(Color.kxSurface2, in: RoundedRectangle(cornerRadius: 13))
    }
}

private enum ArchivePair: String, CaseIterable, Identifiable {
    case alone = "Один"
    case pair = "Сравнить"
    case all = "Все месяцы"
    var id: String { rawValue }
}

struct MonthlyArchiveView: View {
    @SwiftData.Query private var shifts: [Shift]
    @SwiftData.Query private var routes: [Route]
    @SwiftData.Query private var customers: [Customer]
    @SwiftData.Query private var marks: [AddressMark]
    @SwiftData.Query private var preferences: [AppPreference]
    @State private var focus: Date?
    @State private var other: Date?
    @State private var pair = ArchivePair.pair
    @State private var full = false
    @State private var metric = KXReportMetric.income
    @State private var issue = ""

    var body: some View {
        let data = KXReportData(shifts: shifts, trips: routes, customers: customers)
        let selected = data.months.first(where: { $0 == focus }) ?? data.months.first
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 14) {
                KXHeader(title: "Мои месяцы", subtitle: "Подтверждённые доставки")
                if let selected {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(data.months, id: \.self) { month in
                                KXChip(title: KXFormat.monthTitle(month), selected: month == selected) {
                                    focus = month
                                    if month == other { other = nil }
                                }
                            }
                        }
                    }
                    comparison(data, month: selected)
                    details(data, month: selected)
                } else {
                    ContentUnavailableView("Пока нет закрытых трасс", systemImage: "calendar.badge.clock")
                }
            }.padding(16)
        }
        .navigationTitle("Архив")
        .navigationBarTitleDisplayMode(.inline)
        .kxPageBackground()
    }

    private func comparison(_ data: KXReportData, month: Date) -> some View {
        let rest = data.months.filter { $0 != month }
        let base = rest.first(where: { $0 == other }) ?? rest.first(where: { $0 < month }) ?? rest.first
        var shown = [month]
        if pair == .all { shown.append(contentsOf: rest) }
        if pair == .pair, let base { shown.append(base) }
        let day = Calendar.current.component(.day, from: Date.now)
        let laneData = shown.map { KXReportLane.month($0, cutoff: full ? 31 : day, metric: metric, data: data) }
        return KXCard {
            VStack(alignment: .leading, spacing: 10) {
                if !rest.isEmpty {
                    Picker("Сравнение", selection: $pair) {
                        ForEach(ArchivePair.allCases) { mode in Text(mode.rawValue).tag(mode) }
                    }.pickerStyle(.segmented)
                    if pair == .pair, let base {
                        Picker("Сравнить с", selection: Binding(get: { base }, set: { other = $0 })) {
                            ForEach(rest, id: \.self) { date in Text(KXFormat.monthTitle(date)).tag(date) }
                        }.pickerStyle(.menu)
                    }
                }
                HStack {
                    Picker("Показатель", selection: $metric) {
                        ForEach(KXReportMetric.allCases) { item in Text(item.rawValue).tag(item) }
                    }.labelsHidden().tint(Color.primary)
                    Spacer()
                    Menu {
                        Button("По \(day)-е число") { full = false }
                        Button("Полные месяцы") { full = true }
                    } label: {
                        Label(full ? "Полностью" : "По \(day)-е", systemImage: "chevron.down").font(.subheadline)
                    }
                    .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true, fullWidth: false))
                }
                KXHistoryChart(lanes: laneData, metric: metric)
                if pair == .pair && laneData.count == 2 {
                    let delta = laneData[0].total - laneData[1].total
                    let sign = delta == 0 ? "" : delta > 0 ? "+" : "−"
                    LabeledContent("Разница", value: sign + metric.display(abs(delta))).font(.headline)
                        .foregroundStyle(delta < 0 ? Color.red : reportMint)
                }
            }
        }
    }

    private func honors(_ data: KXReportData, month: Date, count: Int64) -> some View {
        let level = max(1, min(22, Int(count / 50)))
        let baseline = Int64(preferences.first(where: { $0.key == "ordersBaseline" })?.value ?? "") ?? 0
        let earlier = data.days.filter { $0.date < month }.reduce(max(0, min(baseline, 999_999_999))) { $0 + $1.deliveries }
        let awards = KXCatalog.ranks.filter { Int64($0.0) > earlier && Int64($0.0) <= earlier + count }.map { $0.1 }
        return KXCard {
            VStack(alignment: .leading, spacing: 9) {
                LabeledContent("Горилла месяца", value: "\(level) / 22").font(.headline)
                Text(KXCatalog.forms[level - 1].0).font(.subheadline)
                Text(awards.isEmpty ? "Новых званий нет" : awards.joined(separator: " · ")).font(.footnote).foregroundStyle(reportMint)
            }
        }
    }

    private func details(_ data: KXReportData, month: Date) -> some View {
        let trips = data.routes.filter { $0.date.monthKey == month.monthKey }
        let orders = trips.flatMap { data.orders[$0.id] ?? [] }
        let days = data.days.filter { $0.date.monthKey == month.monthKey && $0.count > 0 }
        let count = days.reduce(Int64.zero) { $0 + $1.deliveries }
        let gross = days.reduce(Int64.zero) { $0 + $1.gross }
        let tips = days.reduce(Int64.zero) { $0 + $1.tips }
        let meters = days.reduce(Int64.zero) { $0 + $1.meters }
        let missing = trips.filter { $0.distanceKm == nil }.count
        let peak = orders.map(\.tipValue).max() ?? 0
        let winners = orders.filter { $0.tipValue == peak && peak > 0 }.sorted { $0.date < $1.date }
        let areas = Dictionary(grouping: orders.compactMap { KXDistrict.label($0) }, by: { $0 })
        let mainArea = areas.max { $0.value.count < $1.value.count }?.key
        let noLift = Set(marks.filter { $0.flags.contains(.noLift) && $0.key.hasPrefix(AddressMark.scope) }.map(\.key))
        let stairs = orders.filter { noLift.contains(AddressMark.keyFor($0.address)) }.count
        return VStack(alignment: .leading, spacing: 12) {
            KXCard {
                VStack(alignment: .leading, spacing: 8) {
                    Text(KXFormat.monthTitle(month)).font(.headline)
                    Text(KXFormat.money(gross - tips)).font(.title.bold()).foregroundStyle(reportMint)
                    Text("По трассам без чаевых").font(.caption).foregroundStyle(.secondary)
                    LabeledContent("Чаевые", value: KXFormat.money(tips))
                    LabeledContent("Итого по трассам", value: KXFormat.money(gross)).font(.headline)
                    Divider()
                    LabeledContent("Заказы", value: String(count))
                    LabeledContent("Смены", value: String(Set(trips.map(\.shiftID)).count))
                    LabeledContent("Трассы", value: String(trips.count))
                    LabeledContent("Колечки", value: String(days.reduce(Int64.zero) { $0 + $1.rings }))
                    LabeledContent("Рекорд за день", value: String(days.map(\.deliveries).max() ?? 0))
                    LabeledContent("Пробег", value: missing == trips.count ? "—" : KXReportMetric.km.display(meters))
                    if missing > 0 { Text("Без пробега · \(missing) из \(trips.count)").font(.caption).foregroundStyle(.secondary) }
                    LabeledContent("Ташки", value: String(orders.reduce(0) { $0 + max(0, $1.bags) }))
                    LabeledContent("Без числа ташек", value: String(orders.filter { $0.bags < 0 }.count))
                    LabeledContent("Без лифта", value: String(stairs))
                    LabeledContent("Частый район", value: mainArea ?? "—")
                }
            }
            KXCard {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Рекорд чаевых за заказ").font(.headline)
                    if winners.isEmpty { Text("В этом месяце без чаевых").foregroundStyle(.secondary) }
                    else { Text(KXFormat.money(peak)).font(.title2.bold()).foregroundStyle(reportMint) }
                    ForEach(winners) { customer in
                        Divider()
                        Text(customer.displayName.isEmpty ? "Без имени" : customer.displayName).bold()
                        Text(KXFormat.shortDate(customer.date)).font(.caption)
                        Button(customer.address) {
                            TripNavigator.open(customer.address, point: customer.tripCoordinate) { issue = $0 }
                        }
                    }
                    if !issue.isEmpty { Text(issue).font(.footnote).foregroundStyle(.orange) }
                }
            }
            honors(data, month: month, count: count)
            Text("Дни месяца").font(.headline)
            ForEach(days.reversed()) { day in
                NavigationLink { PhaseArchiveView(initial: day.date) } label: {
                    KXCard {
                        HStack {
                            VStack(alignment: .leading, spacing: 5) {
                                Text(KXFormat.shortDate(day.date)).bold()
                                Text("\(day.deliveries) зак. · \(day.count) трасс").font(.caption).foregroundStyle(.secondary)
                            }
                            Spacer()
                            Text(KXFormat.money(day.gross)).foregroundStyle(Color.kxGreen)
                            Image(systemName: "chevron.right").foregroundStyle(.secondary)
                        }
                    }
                }.buttonStyle(.plain)
            }
        }
    }
}

private struct KXPhase: Identifiable {
    static let captions = ["Ожидание", "Погрузка", "Вне склада", "Мимо фронты"]
    static let stamps = ["В очереди", "Рампа", "Выезд", "Возврат"]
    let trip: Route
    let final: Bool
    let times: [Date?]
    var id: UUID { trip.id }
    var parts: [Int?] {
        (0..<4).map { i in
            guard let start = times[i], let end = times[i+1], end >= start else { return nil }
            return Int(end.timeIntervalSince(start))
        }
    }

    static func timelines(shifts: [Shift], routes: [Route]) -> [KXPhase] {
        let map = Dictionary(grouping: routes.filter { $0.confirmed && $0.deletedAt == nil }, by: \.shiftID)
        var result: [KXPhase] = []
        for shift in shifts where shift.deletedAt == nil && shift.status != .planned {
            let trips = (map[shift.id] ?? []).sorted { $0.sequence < $1.sequence }
            for (index, trip) in trips.enumerated() {
                let last = index + 1 == trips.count
                let end = last ? shift.endedAt : trips[index + 1].queuedAt
                let input = [trip.queuedAt, trip.rampAt, trip.startedAt, trip.returnedAt, end]
                result.append(KXPhase(trip: trip, final: last, times: input))
            }
        }
        return result
    }

    static func insight(_ today: [KXPhase], history: [KXPhase]) -> String {
        var largest = 4
        var hint = ""
        for now in today {
            let past = history.filter { $0.trip.warehouse == now.trip.warehouse && $0.trip.type == now.trip.type }
            for i in 0..<4 {
                guard let current = now.parts[i] else { continue }
                let seconds = past.compactMap { $0.parts[i] }.sorted()
                guard seconds.count >= 5 else { continue }
                let typical = (seconds[(seconds.count - 1) / 2] + seconds[seconds.count / 2]) / 2
                let change = (current - typical) / 60
                if abs(change) > largest {
                    largest = abs(change)
                    let diff = change > 0 ? "дольше" : "меньше"
                    hint = "Трасса №\(now.trip.sequence) · \(captions[i]) на \(abs(change)) мин \(diff) обычного. Медиана \(typical / 60) мин по \(seconds.count) похожим трассам."
                }
            }
        }
        if !hint.isEmpty { return hint }
        if today.contains(where: { $0.times[1] == nil }) { return "Без времени рампы нельзя разделить очередь и погрузку." }
        if today.contains(where: { $0.times[3] == nil }) { return "Отметьте время возврата. Время закрытия не заменяет возврат на склад." }
        return "Для сравнения нужно пять похожих трасс за предыдущие 90 дней с разницей от пяти минут."
    }
}

private struct PhaseArchiveView: View {
    @SwiftData.Query private var shifts: [Shift]
    @SwiftData.Query private var routes: [Route]
    @SwiftData.Query private var customers: [Customer]
    @State private var date: Date
    @State private var edit: Route?
    @State private var details: Route?
    init(initial: Date) { _date = State(initialValue: initial.startOfDay) }

    var body: some View {
        let phases = KXPhase.timelines(shifts: shifts.sorted { $0.date < $1.date }, routes: routes)
        let day = phases.filter { $0.trip.date.sameDay(as: date) }
        let history = phases.filter { $0.trip.date >= date.adding(days: -90) && $0.trip.date < date.startOfDay }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                DatePicker("Дата", selection: $date, displayedComponents: .date)
                if day.isEmpty {
                    ContentUnavailableView("Нет подтверждённых трасс", systemImage: "clock")
                } else {
                    phaseSummary(day, history: history)
                    ForEach(day) { row in phaseCard(row) }
                }
            }.padding(16)
        }
        .navigationTitle("Куда ушло время")
        .navigationBarTitleDisplayMode(.inline)
        .kxPageBackground()
        .sheet(item: $edit) { trip in RoutePhaseEditor(route: trip) }
        .sheet(item: $details) { trip in RouteDetailSheet(route: trip) }
    }

    private func phaseSummary(_ rows: [KXPhase], history: [KXPhase]) -> some View {
        let totals: [Int?] = (0..<4).map { i in
            let values = rows.compactMap { $0.parts[i] }
            return values.count == rows.count ? values.reduce(0,+) : nil
        }
        return KXCard {
            VStack(alignment: .leading, spacing: 10) {
                Text("За смену").font(.headline)
                ForEach(0..<4, id: \.self) { i in
                    let duration = totals[i].map { KXFormat.duration($0 / 60) } ?? "—"
                    LabeledContent(KXPhase.captions[i], value: duration)
                }
                if totals.contains(where: { $0 == nil }) {
                    Text("Прочерк означает, что есть пропущенные отметки.").foregroundStyle(.secondary).font(.footnote)
                }
                Divider()
                Text(KXPhase.insight(rows, history: history)).foregroundStyle(reportMint).font(.subheadline)
            }
        }
    }

    private func phaseCard(_ row: KXPhase) -> some View {
        let labels = KXPhase.stamps + [row.final ? "Конец смены" : "Следующая очередь"]
        let money = EarningsCalculator.route(row.trip, customers: customers)
        return KXCard {
            VStack(alignment: .leading, spacing: 9) {
                HStack {
                    Text("№\(row.trip.sequence) · \(row.trip.type.rawValue)").font(.headline)
                    Spacer()
                    Text(KXFormat.money(money.gross)).foregroundStyle(reportMint)
                }
                Text("\(row.trip.warehouse.rawValue) · \(row.trip.factualOrders) зак.").font(.subheadline).foregroundStyle(.secondary)
                ForEach(0..<5, id: \.self) { i in
                    LabeledContent(labels[i], value: row.times[i].map { KXFormat.time($0) } ?? "—")
                    if i < 4, let seconds = row.parts[i] {
                        Text("\(KXPhase.captions[i]) · \(KXFormat.duration(seconds / 60))")
                            .font(.caption).foregroundStyle(.secondary).padding(.leading, 14)
                    }
                }
                Divider()
                HStack {
                    KXSecondaryButton(title: "Трасса", icon: "point.topleft.down.to.point.bottomright.curvepath", compact: true) { details = row.trip }
                    KXSecondaryButton(title: "Изменить время", icon: "clock", compact: true) { edit = row.trip }
                }
            }
        }
    }
}

struct RoutePhaseEditor: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    @EnvironmentObject private var access: DeveloperAccess
    @SwiftData.Query private var shifts: [Shift]
    @SwiftData.Query private var routes: [Route]
    let route: Route
    @State private var marks: [Date?]
    @State private var problem = ""

    init(route: Route) {
        self.route = route
        _marks = State(initialValue: [route.queuedAt, route.rampAt, route.startedAt, route.returnedAt, route.finishedAt])
    }

    var body: some View {
        NavigationStack {
            Group {
                if access.isUnlocked {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 14) {
                            Text(KXFormat.date(route.date) + " · №\(route.sequence)").font(.headline)
                            Text("Укажите фактические отметки. Отключите переключатель для неизвестного времени.")
                                .foregroundStyle(.secondary).font(.subheadline)
                            ForEach(0..<5, id: \.self) { i in editor(i) }
                            KXErrorText(text: problem)
                            KXPrimaryButton(title: "Сохранить время", icon: "checkmark") { apply() }
                        }.padding(16)
                    }.kxPageBackground()
                } else {
                    DeveloperModeView()
                }
            }
            .navigationTitle("Время трассы")
            .navigationBarTitleDisplayMode(.inline)
            .kxBackButton()
        }
    }

    private func editor(_ i: Int) -> some View {
        let labels = KXPhase.stamps + ["Закрытие трассы"]
        let fallback = marks.prefix(i).compactMap { $0 }.last ?? route.date
        return KXCard {
            VStack {
                Toggle(labels[i], isOn: Binding(get: { marks[i] != nil }, set: { marks[i] = $0 ? fallback : nil }))
                if marks[i] != nil {
                    DatePicker(labels[i], selection: Binding(get: { marks[i] ?? fallback }, set: { marks[i] = $0 }),
                               displayedComponents: [.date, .hourAndMinute]).labelsHidden()
                }
            }
        }
    }

    private func apply() {
        guard access.isUnlocked, route.confirmed, route.deletedAt == nil,
              let shift = shifts.first(where: { $0.id == route.shiftID && $0.deletedAt == nil }) else {
            problem = "Проверьте доступ и состояние трассы."
            return
        }
        let neighbours = routes.filter { $0.shiftID == shift.id && $0.deletedAt == nil && $0.confirmed }
        let before = neighbours.filter { $0.sequence < route.sequence }.max { $0.sequence < $1.sequence }
        let after = neighbours.filter { $0.sequence > route.sequence }.min { $0.sequence < $1.sequence }
        let start = before?.returnedAt ?? shift.startedAt ?? shift.date.startOfDay
        let end = after?.queuedAt ?? after?.startedAt ?? shift.endedAt ?? Date.now
        let stamps = [start] + marks.prefix(4).compactMap { $0 } + [end]
        guard zip(stamps, stamps.dropFirst()).allSatisfy({ $0.0 <= $0.1 }) else {
            problem = "Проверьте порядок отметок и границы соседних трасс."
            return
        }
        if let finish = marks[4], finish < stamps[stamps.count - 2] || finish > Date.now {
            problem = "Закрытие должно быть после трассы и не позднее текущего момента."
            return
        }
        let previous = [route.queuedAt, route.rampAt, route.startedAt, route.returnedAt, route.finishedAt]
        route.queuedAt = marks[0]
        route.rampAt = marks[1]
        route.startedAt = marks[2]
        route.returnedAt = marks[3]
        route.finishedAt = marks[4]
        func describe(_ values: [Date?]) -> String {
            values.map { $0.map { KXFormat.shortDate($0) + " " + KXFormat.time($0) } ?? "—" }.joined(separator: ", ")
        }
        audit(context, action: "editTime", entityType: "Route", entityID: route.id.uuidString,
              details: describe(previous) + " → " + describe(marks))
        do { try context.save(); dismiss() }
        catch { context.rollback(); problem = error.localizedDescription }
    }
}

private enum DistrictMetric: String, CaseIterable, Identifiable {
    case tips = "Чаевые"
    case difficulty = "Сложность"
    case visit = "У дома"
    case hourly = "Доход в час"
    var id: String { rawValue }
}

private struct KXDistrict: Identifiable {
    let name: String
    var id: String { name }
    var center: KXPoint?
    var orders = 0
    var tips: Int64 = 0
    var tipped = 0
    var marked = 0
    var difficult = 0
    var median: Int?
    var gross: Int64 = 0
    var seconds: Double = 0
    var serverHourly: Int64?

    func display(_ metric: DistrictMetric) -> String {
        switch metric {
        case .tips: return orders > 0 ? KXFormat.money(tips / Int64(orders)) : "—"
        case .difficulty: return marked > 0 ? "\(100 * difficult / marked)%" : "—"
        case .visit: return median.map { "\($0) мин" } ?? "—"
        case .hourly:
            if let serverHourly { return KXFormat.money(serverHourly) + "/ч" }
            guard seconds >= 1 else { return "—" }
            let rate = Double(gross) * 3600 / seconds
            guard rate.isFinite && abs(rate) < Double(Int64.max) else { return "—" }
            return KXFormat.money(Int64(rate.rounded())) + "/ч"
        }
    }

    static func region(_ point: KXPoint?) -> KXPoint? {
        guard let point, (48.4...51.2).contains(point.lat), (12.0...18.9).contains(point.lon) else { return nil }
        return KXPoint(lat: (point.lat * 20).rounded() / 20, lon: (point.lon * 12).rounded() / 12)
    }

    static func valid(_ place: String) -> Bool {
        guard (2...54).contains(place.count), !place.contains("/"), place.contains(where: \.isLetter) else { return false }
        return !place.contains(where: \.isNumber) || place.range(of: #"(?i)^praha\s*\d{1,2}$"#, options: .regularExpression) != nil
    }

    static func label(_ customer: Customer) -> String? {
        let tokens = customer.address.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
        let countries = ["cesko", "czechia", "ceska republika", "czech republic"]
        if let tail = tokens.reversed().first(where: { !$0.isEmpty && !countries.contains(KXText.clean($0)) }) {
            let city = tail.replacingOccurrences(of: #"\b\d{3}\s?\d{2}\b"#, with: "", options: .regularExpression)
                .trimmingCharacters(in: .whitespaces)
            let place = city.components(separatedBy: " - ").last ?? city
            if (tokens.count > 1 || tail != city) && valid(place) { return place }
        }
        guard let coarse = region(customer.tripCoordinate) else { return nil }
        return "Зона \(KXFormat.number(coarse.lat, digits: 2)) · \(KXFormat.number(coarse.lon, digits: 2))"
    }

    static func personal(days: Int, report: KXReportData, marks: [AddressMark], preferences: [AppPreference]) -> [KXDistrict] {
        let start = Date.now.startOfDay.adding(days: 1 - days)
        var areas: [String: KXDistrict] = [:]
        let durations = Dictionary(preferences.map { ($0.key, $0.value) }, uniquingKeysWith: { first, _ in first })
        var dwell: [String: [Double]] = [:]
        let tags = Dictionary(marks.map { ($0.key, $0.flags) }, uniquingKeysWith: { first, _ in first })
        for trip in report.routes where trip.date >= start && trip.date <= .now {
            let customers = report.orders[trip.id] ?? []
            var zones = Set<String?>()
            var visited = Set<String>()
            for item in customers {
                let name = label(item)
                zones.insert(name)
                guard let name else { continue }
                var area = areas[name] ?? KXDistrict(name: name)
                if area.center == nil { area.center = region(item.tripCoordinate) }
                area.orders += 1
                area.tips += item.tipValue
                if item.tipValue > 0 { area.tipped += 1 }
                let key = AddressMark.keyFor(item.address)
                if let value = durations["kxVisit." + item.id.uuidString], let elapsed = Double(value),
                   elapsed > 0, elapsed <= 86400, visited.insert(key).inserted {
                    dwell[name, default: []].append(elapsed)
                }
                let flags = tags[key] ?? []
                if !flags.isDisjoint(with: [.lift, .noLift, .parking]) {
                    area.marked += 1
                    if flags.contains(.noLift) || flags.contains(.parking) { area.difficult += 1 }
                }
                areas[name] = area
            }
            // Never distribute one route's earnings between unrelated districts.
            guard zones.count == 1, let name = zones.compactMap({ $0 }).first, customers.count == trip.factualOrders,
                  let began = trip.queuedAt, let returned = trip.returnedAt, returned > began else { continue }
            let timestamps = [trip.queuedAt, trip.rampAt, trip.startedAt, trip.returnedAt].compactMap { $0 }
            guard timestamps == timestamps.sorted() else { continue }
            areas[name]?.gross += EarningsCalculator.route(trip, customers: customers).gross
            areas[name]?.seconds += returned.timeIntervalSince(began)
        }
        for (name, times) in dwell {
            let sorted = times.sorted()
            let median = (sorted[(sorted.count - 1) / 2] + sorted[sorted.count / 2]) / 2
            areas[name]?.median = max(1, Int((median / 60).rounded()))
        }
        return areas.values.sorted { $0.orders > $1.orders }
    }

    // Only read pre-aggregated server records. Do not query another courier's
    // ledger, send coordinates or put exact addresses in map annotations.
    static func shared(days: Int) async throws -> [KXDistrict] {
        guard FirebaseApp.app() != nil, let uid = Auth.auth().currentUser?.uid else {
            throw TeamError("Для общей сводки нужен вход в аккаунт.")
        }
        let date = Date()
        let slug = date.monthKey + String(format: "-%02d_%d", Calendar.current.component(.day, from: date), days)
        let doc = try await Firestore.firestore().collection("districtSummaries").document(slug).getDocument(source: .server)
        guard Auth.auth().currentUser?.uid == uid else { throw TeamError("Аккаунт изменился.") }
        let raw = doc.data()?["areas"] as? [[String: Any]] ?? []
        var result: [KXDistrict] = []
        var seen = Set<String>()
        for item in raw {
            func count(_ key: String) -> Int {
                guard let n = (item[key] as? NSNumber)?.intValue, (0...1_000_000_000).contains(n) else { return 0 }
                return n
            }
            func amount(_ key: String) -> Int64? {
                guard let value = (item[key] as? NSNumber)?.int64Value, value >= 0 else { return nil }
                return value
            }
            let orders = count("orders"), drivers = count("couriers")
            guard orders >= 30, drivers >= 5, drivers <= orders,
                  let name = item["district"] as? String, valid(name),
                  let lat = (item["lat"] as? NSNumber)?.doubleValue,
                  let lon = (item["lon"] as? NSNumber)?.doubleValue,
                  let center = region(KXPoint(lat: lat, lon: lon)),
                  let money = amount("tipHellers"), seen.insert(name).inserted else { continue }
            var zone = KXDistrict(name: name)
            zone.center = center
            zone.orders = orders
            zone.tips = money
            zone.tipped = min(orders, count("tipped"))
            zone.marked = min(orders, count("marked"))
            zone.difficult = min(zone.marked, count("difficult"))
            let minutes = count("visitMedianMinutes")
            zone.median = minutes > 0 ? minutes : nil
            zone.serverHourly = amount("hourlyHellers")
            result.append(zone)
        }
        return result.sorted { $0.orders > $1.orders }
    }
}

private struct DistrictArchiveView: View {
    @SwiftData.Query private var routes: [Route]
    @SwiftData.Query private var customers: [Customer]
    @SwiftData.Query private var shifts: [Shift]
    @SwiftData.Query private var marks: [AddressMark]
    @SwiftData.Query private var preferences: [AppPreference]
    @AppStorage("kxRouteMaps") private var maps = true
    @AppStorage("kxDefaultWarehouse") private var depot = Warehouse.liboc.rawValue
    @State private var days = 30
    @State private var shared = false
    @State private var country = false
    @State private var metric = DistrictMetric.tips
    @State private var aggregated: [KXDistrict] = []
    @State private var message = ""
    @State private var focus: String?
    @State private var loading = false
    @State private var expanded = false

    private var anchor: KXPoint {
        switch Warehouse(rawValue: depot) ?? .liboc {
        case .liboc: return KXPoint(lat: 50.09, lon: 14.31)
        case .chrastany: return KXPoint(lat: 50.05, lon: 14.24)
        case .horniPocernice: return KXPoint(lat: 50.1, lon: 14.62)
        case .opatovice: return KXPoint(lat: 50.15, lon: 15.79)
        }
    }
    private var taskID: String { "\(days)-\(shared)" }
    private var zones: [KXDistrict] {
        let areas: [KXDistrict]
        if shared { areas = aggregated }
        else {
            let report = KXReportData(shifts: shifts, trips: routes, customers: customers)
            areas = KXDistrict.personal(days: days, report: report, marks: marks, preferences: preferences)
        }
        return areas.filter { country || ($0.center?.meters(anchor) ?? 0) < 40_000 }
    }

    var body: some View {
        let visible = zones
        let current = visible.first(where: { $0.id == focus }) ?? visible.first
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 12) {
                options
                if maps && visible.contains(where: { $0.center != nil }) {
                    map(visible).frame(height: 244).clipShape(RoundedRectangle(cornerRadius: 16))
                        .overlay(alignment: .topTrailing) {
                            Button { expanded = true } label: {
                                Image(systemName: "arrow.up.left.and.arrow.down.right").padding(12)
                                    .background(.regularMaterial, in: Circle())
                            }.padding(8).accessibilityLabel("Развернуть карту")
                        }
                }
                Text(shared ? "Сводки от 30 доставок и 5 курьеров." : "Личная сводка. На карте отмечены районы без точных адресов.")
                    .font(.footnote).foregroundStyle(.secondary)
                if loading { ProgressView() }
                else if !message.isEmpty { Text(message).foregroundStyle(.orange) }
                else if visible.isEmpty { Text("Мало данных за этот период.").foregroundStyle(.secondary) }
                if let current { district(current) }
                ForEach(visible) { area in
                    Button { focus = area.id } label: {
                        LabeledContent(area.name, value: area.display(metric))
                            .foregroundStyle(current?.id == area.id ? reportMint : Color.primary)
                            .padding(.vertical, 7)
                    }
                }
            }.padding(16)
        }
        .navigationTitle("Карта районов")
        .navigationBarTitleDisplayMode(.inline)
        .kxPageBackground()
        .task(id: taskID) { await reload() }
        .fullScreenCover(isPresented: $expanded) {
            NavigationStack {
                map(visible).kxBackButton { expanded = false }
            }
        }
    }

    private var options: some View {
        VStack(spacing: 10) {
            Picker("Доставки", selection: $shared) {
                Text("Мои доставки").tag(false)
                Text("Все курьеры").tag(true)
            }.pickerStyle(.segmented)
            HStack {
                KXChip(title: "7 дней", selected: days == 7) { days = 7 }
                KXChip(title: "30 дней", selected: days == 30) { days = 30 }
                KXChip(title: "Вся Чехия", selected: country) { country.toggle() }
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack {
                    ForEach(DistrictMetric.allCases) { layer in
                        KXChip(title: layer.rawValue, selected: layer == metric) { metric = layer }
                    }
                }
            }
        }
    }

    private func map(_ visible: [KXDistrict]) -> some View {
        Map {
            ForEach(visible) { area in
                if let point = area.center {
                    Annotation(area.name, coordinate: point.coordinate) {
                        Button { focus = area.id } label: {
                            Text(area.display(metric)).font(.caption.bold()).padding(6)
                                .foregroundStyle(Color.black)
                                .background(area.id == focus ? Color.kxGreen : reportMint, in: Capsule())
                        }
                    }
                }
            }
        }.id(taskID + String(country))
    }

    private func district(_ area: KXDistrict) -> some View {
        KXCard {
            VStack(alignment: .leading, spacing: 9) {
                Text(area.name).font(.headline)
                LabeledContent(metric.rawValue, value: area.display(metric)).foregroundStyle(reportMint)
                LabeledContent("Заказы", value: String(area.orders))
                switch metric {
                case .tips: LabeledContent("С чаевыми", value: "\(100 * area.tipped / max(1, area.orders))%")
                case .difficulty: LabeledContent("С метками", value: "\(100 * area.marked / max(1, area.orders))%")
                case .visit:
                    Text(area.median == nil ? "Нет надёжных отметок прибытия и отъезда." : "Медиана времени у дома. Несколько заказов за визит считаются один раз.")
                        .font(.footnote).foregroundStyle(.secondary)
                case .hourly:
                    Text("Только трассы в одном районе с полным временем от очереди до возврата.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
        }
    }

    @MainActor private func reload() async {
        focus = nil
        message = ""
        aggregated = []
        loading = shared
        guard shared else { return }
        do {
            let result = try await KXDistrict.shared(days: days)
            guard !Task.isCancelled else { return }
            aggregated = result
        } catch {
            guard !Task.isCancelled else { return }
            message = "Общая сводка пока недоступна. Выберите свои доставки."
        }
        loading = false
    }
}
