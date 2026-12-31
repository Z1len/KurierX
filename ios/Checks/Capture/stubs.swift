enum RouteType: String, Codable { case ot }
enum Warehouse: String, Codable { case liboc }
enum KXFormat {
    static func money(_ amount: Int64) -> String { "\(amount / 100) Kč" }
    static func number(_ number: Double) -> String { String(number) }
}
final class Customer {
    let id: UUID
    var address: String
    var displayName: String
    var bags: Int
    var tipsHellers: Int64?
    var cargo: String?
    var deliveredAt: Date?
    var isRohlikPoint: Bool?
    var position: Int = 0
    init(address: String, name: String, bags: Int = -1, tip: Int64? = nil, cargo: String? = nil, deliveredAt: Date? = nil, isRohlikPoint: Bool? = nil) {
        id = UUID(); self.address = address; displayName = name
        self.bags = bags; tipsHellers = tip; self.cargo = cargo; self.deliveredAt = deliveredAt
        self.isRohlikPoint = isRohlikPoint
    }
}
