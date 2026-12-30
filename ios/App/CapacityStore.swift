import SwiftUI
import SwiftData
import FirebaseFirestore

enum TeamDate {
    static var prague: Calendar {
        var c = Calendar(identifier:.gregorian)
        c.timeZone = TimeZone(identifier:"Europe/Prague")!
        return c
    }
    static func day(_ date:Date) -> String {
        let c = prague.dateComponents([.year,.month,.day],from:date)
        return String(format:"%04d-%02d-%02d",c.year ?? 0,c.month ?? 0,c.day ?? 0)
    }
    static func parse(_ day:String) -> Date? {
        let c = day.split(separator:"-").compactMap { Int($0) }
        guard c.count == 3, let value = prague.date(from:DateComponents(year:c[0],month:c[1],day:c[2])),
              Self.day(value) == day else { return nil }
        return value
    }
    static func month(_ date:Date) -> String { String(day(date).prefix(7)) }
    static func clock(_ t:Int) -> String { String(format:"%02d:%02d",t/60,t%60) }
    static func initial(_ month:String) -> Bool {
        let now = Date()
        return prague.component(.day,from:now) <= 20 && Self.month(prague.date(byAdding:.month,value:1,to:now) ?? now) == month
    }
}

struct TeamBlock: Identifiable {
    let id: String
    let day: Date
    let warehouse: Warehouse
    let start, rings: Int
    var description:String { "\(id) · \(TeamDate.clock(start)) · \(rings) · \(warehouse.rawValue)" }
    static func decode(_ value:Any?, month:String) throws -> [TeamBlock] {
        let invalid = TeamError("Некорректный график. Свяжись с координатором.")
        guard let rows = value as? [KXFields], rows.count <= 31 else { throw invalid }
        var seen = Set<String>()
        return try rows.map { row in
            guard let key = row["date"] as? String, key.hasPrefix(month + "-"), seen.insert(key).inserted,
                  let date = TeamDate.parse(key), let wh = TeamCloud.warehouses[row["warehouse"] as? String ?? ""],
                  let time = row["start"] as? Int, (0...1439).contains(time),
                  let rings = row["rings"] as? Int, rings == 4 || (rings == 3 && time == 390) else { throw invalid }
            return TeamBlock(id:key,day:date,warehouse:wh,start:time,rings:rings)
        }
    }

    /// Keep revision and plans in one save. A replayed notification cannot duplicate a published month.
    @MainActor static func apply(_ doc: QueryDocumentSnapshot, uid:String, container:ModelContainer) throws {
        try TeamCloud.require(uid)
        let month = doc.documentID
        guard TeamDate.parse(month + "-01") != nil, let rev = doc.get("revision") as? Int, rev > 0 else { return }
        let rows = try decode(doc.get("blocks"),month:month)
        let context = ModelContext(container)
        let key = "capacity.\(uid).\(month)"
        let descriptor = FetchDescriptor<AppPreference>(predicate:#Predicate<AppPreference> { $0.key == key })
        let saved = try context.fetch(descriptor).first
        guard (Int(saved?.value ?? "") ?? 0) < rev else { return }
        let old = try context.fetch(FetchDescriptor<CalendarPlan>()).filter { $0.deletedAt == nil && TeamDate.month($0.date) == month }
        let shifts = try context.fetch(FetchDescriptor<Shift>()).filter { $0.deletedAt == nil && $0.status == .planned && TeamDate.month($0.date) == month }
        old.forEach { $0.deletedAt = .now }
        for row in rows {
            let plan = CalendarPlan(date:row.day,warehouse:row.warehouse,startMinutes:row.start,plannedRings:row.rings,source:.importData)
            context.insert(plan)
        }
        for shift in shifts {
            if let block = rows.first(where:{ $0.id == TeamDate.day(shift.date) }) {
                shift.warehouse = block.warehouse
                shift.plannedRings = block.rings
            } else { shift.deletedAt = .now }
        }
        if let saved { saved.value = String(rev) }
        else { context.insert(AppPreference(key:key,value:String(rev))) }
        audit(context,action:"CAPACITY_PUBLISHED",entityType:"CapacityMonth",entityID:month,details:"График №\(rev) · \(rows.count) блоков")
        try TeamCloud.require(uid)
        try context.save()
    }
}

struct TeamEntry: Identifiable {
    let id:String
    let data:KXFields
    init(_ doc:QueryDocumentSnapshot) { id = doc.documentID; data = doc.data() }
    func string(_ key:String) -> String { data[key] as? String ?? "" }
    var created: Date { (data["createdAt"] as? Timestamp)?.dateValue() ?? .distantPast }
}

@MainActor
final class CapacityStore: ObservableObject {
    @Published var person:KXFields = [:]
    @Published var config:[String:KXFields] = [:]
    @Published var counts:KXFields = [:]
    @Published var requests:[TeamEntry] = []
    @Published var transfers:[TeamEntry] = []
    @Published var blocks:[TeamBlock] = []
    @Published var notices:[TeamEntry] = []
    @Published var error = ""
    var home:String { person["homeWarehouse"] as? String ?? "LIBOC" }
    private var regs:[ListenerRegistration] = []
    private var generation = UUID()
    func close() {
        generation = UUID()
        regs.forEach { $0.remove() }
        regs.removeAll()
    }
    func connect(uid:String, month:String) {
        close()
        let root = TeamCloud.capacity, person = root.collection("people").document(uid)
        let token = generation
        blocks = []; requests = []; counts = [:]; error = ""
        func record(_ ref:DocumentReference, _ callback:@escaping (CapacityStore,KXFields)->Void) {
            regs.append(ref.addSnapshotListener { [weak self] snapshot, error in
                guard let self, self.generation == token else { return }
                if let error { self.error = error.localizedDescription; return }
                callback(self,snapshot?.data() ?? [:])
            })
        }
        func list(_ ref:FirebaseFirestore.Query, _ callback:@escaping (CapacityStore,[TeamEntry])->Void) {
            regs.append(ref.addSnapshotListener { [weak self] snapshot, error in
                guard let self, self.generation == token else { return }
                if let error { self.error = error.localizedDescription; return }
                callback(self,(snapshot?.documents.map(TeamEntry.init) ?? []).sorted { $0.created > $1.created })
            })
        }
        record(person) { $0.person = $1 }
        record(person.collection("months").document(month)) { store, fields in
            guard !fields.isEmpty else { store.blocks = []; return }
            do { store.blocks = try TeamBlock.decode(fields["blocks"],month:month) }
            catch { store.error = error.localizedDescription }
        }
        record(root.collection("availability").document(month)) { $0.counts = $1["counts"] as? KXFields ?? [:] }
        list(root.collection("requests").whereField("uid",isEqualTo:uid).whereField("month",isEqualTo:month)) { $0.requests = $1 }
        list(root.collection("transfers").whereField("uid",isEqualTo:uid)) { store, rows in
            store.transfers = rows.filter { $0.string("status") == "PENDING" }
        }
        list(root.collection("config")) { store, rows in store.config = Dictionary(uniqueKeysWithValues:rows.map { ($0.id,$0.data) }) }
        list(person.collection("notices").order(by:"createdAt",descending:true).limit(to:30)) { $0.notices = $1 }
    }
    func slots(_ date:Date) -> [KXFields] {
        let settings = config[home] ?? [:]
        let weekday = (TeamDate.prague.component(.weekday,from:date) + 5) % 7 + 1
        let custom = (settings["dates"] as? [String:KXFields])?[TeamDate.day(date)]
        let regular = (settings["weekdays"] as? [String:KXFields])?[String(weekday)]
        return (custom ?? regular)?["slots"] as? [KXFields] ?? []
    }
    func full(_ date:Date, _ time:Int) -> Bool {
        guard let target = slots(date).first(where:{ $0["start"] as? Int == time }) else { return true }
        guard let limit = target["limit"] as? Int else { return false }
        let day = counts[home + "|" + TeamDate.day(date)] as? KXFields
        return ((day?["times"] as? KXFields)?[String(time)] as? Int ?? 0) >= limit
    }
    func contact(_ p: UserProfile, phone:String, mail:String, home:String) async throws {
        let fields = try TeamCloud.contact(phone,mail)
        let ref = TeamCloud.capacity.collection("people").document(p.uid)
        try await TeamCloud.write(p.uid) { tx in
            if try tx.getDocument(ref).exists { tx.updateData(fields,forDocument:ref) }
            else {
                let key = try tx.getDocument(TeamCloud.db.collection("activation_keys").document(p.keyID))
                tx.setData(p.person(contact:fields,home:home,key:key.data() ?? [:]),forDocument:ref)
            }
        }
    }
    func send(_ uid:String, month:String, selected:Set<Date>, kind:String, time:Int, rings:Int, reason:String) async throws {
        try TeamCloud.require(uid)
        let work = kind == "WORK"
        let text = reason.replacingOccurrences(of:"\u{1f}",with:" ").trimmingCharacters(in:.whitespacesAndNewlines)
        guard !selected.isEmpty, selected.count <= 31, selected.allSatisfy({ TeamDate.month($0) == month }) else { throw TeamError("Выбери дни месяца.") }
        guard text.count <= 600 else { throw TeamError("Сократи причину до 600 символов.") }
        if (kind == "IMPORTANT" || work && selected.contains(where:{ full($0,time) })) && text.isEmpty {
            throw TeamError("Укажи причину для координатора.")
        }
        if work && rings == 3 && (time != 390 || person["threeRings"] as? Bool != true) { throw TeamError("Этот блок недоступен.") }
        let days = selected.sorted().map { "\(TeamDate.day($0))|\(kind)|\(work ? time : 0)|\(work ? rings : 0)|\(text)" }
        let fields:KXFields = ["uid":uid,"month":month,"homeWarehouse":home,"status":"PENDING","days":days,
                               "phase":TeamDate.initial(month) ? "INITIAL" : "CHANGE","createdAt":FieldValue.serverTimestamp()]
        try await TeamCloud.capacity.collection("requests").document().setData(fields)
    }

    func respond(_ uid:String, id:String, accepted:Bool) async throws {
        let root = TeamCloud.capacity, ref = root.collection("transfers").document(id)
        try await TeamCloud.write(uid) { tx in
            let doc = try tx.getDocument(ref)
            let stamp = FieldValue.serverTimestamp()
            guard doc.get("uid") as? String == uid, doc.get("status") as? String == "PENDING" else { throw TeamError("Предложение изменилось.") }
            if !accepted {
                tx.updateData(["status":"REJECTED","respondedAt":stamp],forDocument:ref)
                return
            }
            guard let month = doc.get("month") as? String, TeamDate.parse(month + "-01") != nil,
                  let afterCounts = doc.get("afterCounts") as? KXFields, let after = doc.get("after") as? [KXFields],
                  let before = doc.get("before") as? [KXFields] else { throw TeamError("Проверь данные перевода.") }
            _ = try TeamBlock.decode(after,month:month)
            let available = root.collection("availability").document(month)
            let old = try tx.getDocument(available), limits = try tx.getDocument(root.collection("config").document("_revision"))
            let rev = old.get("revision") as? Int ?? 0
            guard doc.get("expectedRevision") as? Int == rev,
                  (doc.get("configRevision") as? Int ?? 0) == (limits.get("revision") as? Int ?? 0) else {
                throw TeamError("График или лимиты изменились. Попроси новое предложение.")
            }
            let person = root.collection("people").document(uid), next = rev + 1
            tx.updateData(["status":"ACCEPTED","respondedAt":stamp],forDocument:ref)
            let changes:[AnyHashable:Any] = [FieldPath(["assignments",uid]):after,FieldPath(["revision"]):next,
                                               FieldPath(["transferId"]):id,FieldPath(["updatedAt"]):stamp]
            tx.updateData(changes,forDocument:root.collection("months").document(month))
            tx.setData(["month":month,"revision":next,"counts":afterCounts,"transferId":id,"updatedAt":stamp],forDocument:available)
            tx.setData(["month":month,"revision":next,"blocks":after,"updatedAt":stamp],forDocument:person.collection("months").document(month))
            let notice:KXFields = ["type":"SCHEDULE","month":month,"revision":next,"title":"Перевод на другой склад подтверждён",
                                   "before":before,"after":after,"createdAt":stamp,"read":false]
            tx.setData(notice,forDocument:person.collection("notices").document("\(next)-\(month)"))
            let log = root.collection("logs").document()
            var event:KXFields = ["action":"TRANSFER_ACCEPTED","displayUid":uid,"at":stamp,"details":["id":id,"month":month]]
            tx.setData(event,forDocument:log)
            event["actorUid"] = uid
            tx.setData(event,forDocument:TeamCloud.db.collection("capacityAudit/live/entries").document(log.documentID))
        }
    }
}
