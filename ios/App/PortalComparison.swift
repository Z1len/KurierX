import SwiftUI
import SwiftData

struct PortalComparisonCard: View {
    @Query(sort: \PortalReading.capturedAt, order: .reverse) private var rows: [PortalReading]
    @Query private var routes: [Route]
    @Query private var shifts: [Shift]
    @Query private var customers: [Customer]
    @Query private var finances: [FinancialEntry]

    private let lower: Date
    private let upper: Date

    init(from: Date? = nil, through: Date? = nil) {
        lower = from?.startOfDay ?? .distantPast
        upper = min(through?.startOfDay ?? .now, Date.now.startOfDay)
    }

    private struct Result: Identifiable {
        let id: String
        let title: String
        let period: String
        let provisional: Bool
        let summary: String
        let discrepancy: Bool
    }

    private struct Point {
        let through: Date
        let capturedAt: Date
        let amount: Int64
        var provisional: Bool { through >= Date.now.startOfDay || capturedAt.startOfDay <= through }
    }

    private var results: [Result] {
        guard !rows.isEmpty else { return [] }
        let keys = ["orders_month", "orders_total", "tips", "bonuses", "penalties", "earnings"]
        var series: [String: [Date: Point]] = [:]
        for row in rows where row.through <= upper {
            for (key, value) in row.values where keys.contains(key) {
                guard series[key]?[row.through] == nil else { continue }
                let amount: Int64
                if key.hasPrefix("orders") {
                    guard let n = Int64(value), (0...999_999_999).contains(n) else { continue }
                    amount = n
                } else {
                    guard row.moneyConfirmed, let n = Decimal(string: value, locale: Locale(identifier: "en_US_POSIX")) else { continue }
                    let n100 = NSDecimalNumber(decimal: n * 100).int64Value
                    guard (-99_999_999_999...99_999_999_999).contains(n100) else { continue }
                    amount = key == "penalties" ? abs(n100) : n100
                }
                series[key, default: [:]][row.through] = Point(through: row.through, capturedAt: row.capturedAt, amount: amount)
            }
        }
        guard !series.isEmpty else { return [] }
        let month = series["orders_month"]?.keys.max() ?? Date.distantPast
        let lifetime = series["orders_total"]?.keys.max() ?? Date.distantPast
        let preferred = lifetime > month ? "orders_total" : "orders_month"
        let validOrders = customers.filter { $0.deletedAt == nil && !$0.cancelled && $0.routeID != nil }
        let byRoute = Dictionary(grouping: validOrders, by: { $0.routeID })
        return keys.compactMap { key -> Result? in
            let orders = key.hasPrefix("orders")
            guard !orders || key == preferred, let points = series[key],
                  let field = KXPortalField.all.first(where: { $0.id == key }) else { return nil }
            let sorted = points.values.sorted { $0.through > $1.through }
            guard let last = sorted.first, last.through >= lower else { return nil }
            func display(_ value: Int64) -> String { orders ? String(value) : KXFormat.money(value) }
            guard let start = sorted.dropFirst().first,
                  key == "orders_total" || start.through.monthKey == last.through.monthKey,
                  !orders || start.amount <= last.amount else {
                return Result(id: key, title: field.title, period: KXFormat.shortDate(last.through),
                              provisional: last.provisional, summary: "Начало сверки · \(display(last.amount))", discrepancy: false)
            }
            let from = start.through.adding(days: 1)
            guard from >= lower else { return nil }
            let period = KXFormat.shortDate(from) + " – " + KXFormat.shortDate(last.through)
            let delta = last.amount - start.amount
            let shiftsInPeriod = shifts.filter { $0.deletedAt == nil && $0.date.startOfDay >= from && $0.date.startOfDay <= last.through }
            let completed = shiftsInPeriod.filter { $0.status == .complete || $0.status == .partial }
            let pending = last.provisional || start.provisional || shiftsInPeriod.contains(where: { $0.status == .active })
            guard !completed.isEmpty else {
                return Result(id: key, title: field.title, period: period, provisional: pending,
                              summary: "Портал \(display(delta)) · нет закрытых смен", discrepancy: false)
            }
            let ids = Set(completed.map(\.id))
            let dates = Set(completed.map { $0.date.startOfDay })
            let eligible = routes.filter { ids.contains($0.shiftID) && $0.confirmed && $0.deletedAt == nil }
            let money = eligible.map { EarningsCalculator.route($0, customers: byRoute[$0.id] ?? []) }
            let entries = finances.filter { dates.contains($0.date.startOfDay) && $0.deletedAt == nil }
            let plus = entries.filter { $0.kind.positive }.reduce(Int64.zero) { $0 + $1.amountHellers }
            let minus = entries.filter { !$0.kind.positive }.reduce(Int64.zero) { $0 + abs($1.amountHellers) }
            let local: Int64
            switch key {
            case "tips": local = money.reduce(Int64.zero) { $0 + $1.tips }
            case "bonuses": local = plus
            case "penalties": local = minus
            case "earnings": local = money.reduce(Int64.zero) { $0 + $1.gross } + plus - minus
            default: local = eligible.reduce(Int64.zero) { $0 + Int64($1.factualOrders) }
            }
            var summary = "Портал \(display(delta)) · KurierX \(display(local))"
            if !pending { summary += local == delta ? " · совпало" : " · разница \(display(delta - local))" }
            return Result(id: key, title: field.title, period: period,
                          provisional: pending, summary: summary, discrepancy: local != delta && !pending)
        }
    }

    var body: some View {
        let visible = results
        if !visible.isEmpty {
            KXCard {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Сверка с порталом").font(.headline)
                    ForEach(visible) { result in
                        Divider()
                        Text(result.title).font(.subheadline.bold())
                        Text(result.period + (result.provisional ? " · предварительно" : ""))
                            .font(.caption).foregroundStyle(.secondary)
                        Text(result.summary).font(.subheadline).foregroundStyle(result.discrepancy ? Color.orange : Color.kxGreen)
                    }
                    if visible.contains(where: \.provisional) {
                        Text("Для точной сверки сохраните итог за закрытый день на следующий день.")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
        }
    }
}
