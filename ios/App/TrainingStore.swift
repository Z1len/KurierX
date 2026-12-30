import SwiftUI
import FirebaseFirestore
import CryptoKit

struct TrainingRecord: Identifiable, Codable, Equatable {
    let id:String
    var trainer = "", student = "", warehouse = Warehouse.liboc.rawValue
    var date = Date()
    var cycle = "OT", rounds = 0
    var variant:Int?, score:Int?, finished:Date?
    var answers = [String](repeating:"",count:20)
    var created = Date()
    var revision = 0, pending = false, uploaded = false
    init(id:String = UUID().uuidString) { self.id = id }
    init?(_ doc:DocumentSnapshot) {
        guard let fields = doc.data(), fields["state"] as? String != "DELETED",
              let origin = fields["createdAt"] as? Timestamp,
              let day = TeamDate.parse(fields["date"] as? String ?? ""),
              let time = fields["start"] as? String else { return nil }
        let parts = time.split(separator:":").compactMap { Int($0) }
        guard parts.count == 2, let when = TeamDate.prague.date(bySettingHour:parts[0],minute:parts[1],second:0,of:day) else { return nil }
        id = doc.documentID
        date = when
        trainer = fields["trainerName"] as? String ?? ""
        student = fields["studentName"] as? String ?? ""
        warehouse = fields["warehouse"] as? String ?? ""
        cycle = fields["cycle"] as? String ?? ""
        rounds = fields["rounds"] as? Int ?? 0
        created = origin.dateValue()
        variant = fields["variant"] as? Int
        score = fields["score"] as? Int
        finished = (fields["finishedAt"] as? Timestamp)?.dateValue()
        revision = fields["rev"] as? Int ?? 0
        uploaded = true
        if let variant, !(1...100).contains(variant) { return nil }
    }
    var day:String { TeamDate.day(date) }
    var time:String {
        let c = TeamDate.prague.dateComponents([.hour,.minute],from:date)
        return TeamDate.clock((c.hour ?? 0) * 60 + (c.minute ?? 0))
    }
    var stage:Int { score != nil ? 2 : variant != nil ? 1 : 0 }
    var progress:Int { answers.filter { !$0.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty }.count }
    var summary:String {
        if let score { return "\(score) / 20 · \(score * 5) %" }
        if let variant { return "Вариант \(variant) · \(progress)/20" }
        return "Тест не начат"
    }
    var valid:Bool {
        func validName(_ s:String) -> Bool {
            let parts = s.split(separator:" ")
            return (3...100).contains(s.count) && parts.count >= 2 && parts.allSatisfy { $0.contains(where:\.isLetter) }
                && s.allSatisfy { $0.isLetter || " .-’'".contains($0) }
        }
        return validName(student) && validName(trainer) && (2...60).contains(warehouse.count) && ["OT","REG"].contains(cycle) && (0...99).contains(rounds)
    }
    var fields:KXFields {
        ["trainerName":trainer,"studentName":student,"warehouse":warehouse,"date":day,"start":time,"cycle":cycle,"rounds":rounds]
    }
    var examFields:KXFields {
        var out:KXFields = [:]
        if let variant { out["variant"] = variant }
        if let score, let finished { out["score"] = score; out["finishedAt"] = Timestamp(date:finished) }
        return out
    }
    func matches(_ remote:TrainingRecord) -> Bool {
        revision == remote.revision && stage == remote.stage && variant == remote.variant && score == remote.score &&
            trainer == remote.trainer && student == remote.student && warehouse == remote.warehouse &&
            day == remote.day && time == remote.time && cycle == remote.cycle && rounds == remote.rounds
    }
}

struct TrainingLinks: Codable {
    var form = "", guide = "", notes = ""
    var valid:Bool { notes.count <= 2000 && [form,guide].allSatisfy { $0.isEmpty || Self.https($0) != nil } }
    static func https(_ text:String) -> URL? {
        guard text.count <= 2048, let url = URL(string:text), url.scheme?.lowercased() == "https",
              url.host?.contains(".") == true, url.user == nil, url.password == nil else { return nil }
        return url
    }
}

private struct TrainingDisk {
    private let uid:String, path:URL
    private let key:SymmetricKey
    init(uid:String) throws {
        self.uid = uid
        let base = try FileManager.default.url(for:.applicationSupportDirectory,in:.userDomainMask,appropriateFor:nil,create:true)
        path = base.appendingPathComponent("training-" + TeamCloud.digest(uid),isDirectory:true)
        try FileManager.default.createDirectory(at:path,withIntermediateDirectories:true)
        let service = "cz.courierledger.ios.training"
        if KeychainStore.read(service:service,account:uid) == nil {
            guard try FileManager.default.contentsOfDirectory(atPath:path.path).isEmpty else {
                throw TeamError("Ключ обучения недоступен. Проверь разблокировку iPhone.")
            }
            let value = SymmetricKey(size:.bits256).withUnsafeBytes { Data($0).base64EncodedString() }
            KeychainStore.save(value,service:service,account:uid)
        }
        guard let value = KeychainStore.read(service:service,account:uid), let data = Data(base64Encoded:value), data.count == 32
        else { throw TeamError("Не удалось открыть хранилище обучения.") }
        key = SymmetricKey(data:data)
    }
    private func url(_ id:String) -> URL { path.appendingPathComponent(TeamCloud.digest(id)).appendingPathExtension("kxlesson") }
    private func aad(_ file:URL) -> Data { Data((uid + "/" + file.lastPathComponent).utf8) }
    func save(_ record:TrainingRecord) throws {
        let file = url(record.id), plain = try JSONEncoder().encode(record)
        guard let data = try AES.GCM.seal(plain,using:key,authenticating:aad(file)).combined else { throw TeamError("Не удалось сохранить тест.") }
        try data.write(to:file,options:[.atomic,.completeFileProtection])
    }
    func load() throws -> [URL] {
        try FileManager.default.contentsOfDirectory(at:path,includingPropertiesForKeys:nil).filter { $0.pathExtension == "kxlesson" }
    }
    func read(_ file:URL) throws -> TrainingRecord {
        let data = try Data(contentsOf:file)
        let plain = try AES.GCM.open(AES.GCM.SealedBox(combined:data),using:key,authenticating:aad(file))
        let record = try JSONDecoder().decode(TrainingRecord.self,from:plain)
        guard record.answers.count == 20, url(record.id).lastPathComponent == file.lastPathComponent else { throw TeamError("Повреждённая запись обучения.") }
        return record
    }
    func remove(_ id:String) throws {
        let file = url(id)
        if FileManager.default.fileExists(atPath:file.path) { try FileManager.default.removeItem(at:file) }
    }
}

@MainActor
final class TrainingStore:ObservableObject {
    @Published private(set) var rows:[String:TrainingRecord] = [:]
    @Published private(set) var links = TrainingLinks()
    @Published var warning = ""
    private(set) var account = ""
    private var disk:TrainingDisk?
    private var inFlight = Set<String>()
    private var listener:ListenerRegistration?
    deinit { listener?.remove() }
    var local:Bool { account == "local" }
    var canEditLinks:Bool { local || account == TeamCloud.owner }
    var records:[TrainingRecord] { rows.values.sorted { $0.date > $1.date } }
    private func persist(_ row:TrainingRecord) throws {
        guard let disk else { throw TeamError("Хранилище обучения недоступно.") }
        try disk.save(row)
        rows[row.id] = row
    }
    private func remove(_ id:String) throws {
        try disk?.remove(id)
        rows[id] = nil
    }
    func close() { listener?.remove(); listener = nil }
    func start(uid:String) {
        close()
        if account != uid { rows = [:]; links = TrainingLinks(); disk = nil; account = uid; inFlight = [] }
        warning = ""
        do {
            let files = try TrainingDisk(uid:uid)
            disk = files
            for file in try files.load() {
                do { let row = try files.read(file); rows[row.id] = row }
                catch { warning = error.localizedDescription }
            }
        } catch { warning = error.localizedDescription; return }
        if local {
            if let data = UserDefaults.standard.data(forKey:"kxLocalTrainingConfig"),
               let value = try? JSONDecoder().decode(TrainingLinks.self,from:data) { links = value }
            return
        }
        guard (try? TeamCloud.require(uid)) != nil else { return }
        for item in records where item.pending { upload(item) }
        let ref = TeamCloud.db.collection("training").document(uid).collection("records")
        listener = ref.addSnapshotListener(includeMetadataChanges:true) { [weak self] snapshot,error in
            guard let self, self.account == uid else { return }
            if let error { self.warning = error.localizedDescription; return }
            guard let snapshot, !snapshot.metadata.isFromCache, !snapshot.metadata.hasPendingWrites else { return }
            self.receive(snapshot.documents)
        }
        TeamCloud.db.document("trainingConfig/main").getDocument { [weak self] doc,error in
            guard let self, self.account == uid else { return }
            if let error { self.warning = error.localizedDescription; return }
            let config = TrainingLinks(form:doc?.get("formUrl") as? String ?? "",guide:doc?.get("guideUrl") as? String ?? "",notes:doc?.get("notes") as? String ?? "")
            if config.valid { self.links = config }
        }
    }
    func updateLinks(_ value:TrainingLinks) async throws {
        guard canEditLinks, value.valid else { throw TeamError("Нужны ссылки https и до 2000 символов описания.") }
        if local { UserDefaults.standard.set(try JSONEncoder().encode(value),forKey:"kxLocalTrainingConfig") }
        else {
            try TeamCloud.require(TeamCloud.owner)
            try await TeamCloud.db.document("trainingConfig/main").setData(["formUrl":value.form,"guideUrl":value.guide,"notes":value.notes])
        }
        links = value
    }
    private func receive(_ docs:[QueryDocumentSnapshot]) {
        let known = Set(docs.map(\.documentID))
        do {
            for item in records where item.uploaded && !known.contains(item.id) && !inFlight.contains(item.id) { try remove(item.id) }
            for doc in docs where !inFlight.contains(doc.documentID) {
                if doc.get("state") as? String == "DELETED" { try remove(doc.documentID); continue }
                guard var next = TrainingRecord(doc) else { warning = "Проверь данные в журнале обучения."; continue }
                if let old = rows[next.id] {
                    if old.revision > next.revision || (old.pending && old.stage > next.stage && old.revision == next.revision) { continue }
                    if old.variant == next.variant && old.score == next.score { next.answers = old.answers }
                    if next == old { continue }
                }
                try persist(next)
            }
        } catch { warning = error.localizedDescription }
    }
    func create(_ record:TrainingRecord) throws {
        guard record.valid, rows[record.id] == nil else { throw TeamError("Проверь имена, склад и номер кольца.") }
        var next = record
        next.pending = !local
        try persist(next)
        upload(next)
    }
    func begin(_ id:String) throws {
        guard var row = rows[id], row.valid, row.score == nil else { throw TeamError("Запись изменилась.") }
        if row.variant == nil {
            row.variant = Int.random(in:1...100)
            row.pending = !local
            try persist(row)
            upload(row)
        }
    }
    func answer(_ id:String, index:Int, text:String) throws {
        guard var row = rows[id], row.variant != nil, row.score == nil, row.answers.indices.contains(index) else { throw TeamError("Запись изменилась.") }
        row.answers[index] = String(text.prefix(180))
        try persist(row)
    }
    func submit(_ id:String) throws {
        guard var row = rows[id], let variant = row.variant, row.score == nil, row.progress == 20 else { throw TeamError("Vyplňte všechny odpovědi.") }
        let questions = TrainingQuestions.variant(variant)
        guard questions.count == 20 else { throw TeamError("Chyba varianty.") }
        row.score = questions.indices.filter { questions[$0].correct(row.answers[$0]) }.count
        row.finished = Date()
        row.pending = !local
        try persist(row)
        upload(row)
    }

    /// The server only gets the variant and final score, never individual answers.
    private func upload(_ item:TrainingRecord) {
        guard !local, item.pending, inFlight.insert(item.id).inserted else { return }
        let uid = account
        Task {
            var handedOff = false
            defer { if !handedOff { inFlight.remove(item.id) } }
            do {
                let root = TeamCloud.db.collection("training").document(uid)
                let ref = root.collection("records").document(item.id)
                try await TeamCloud.write(uid) { tx in
                    let snap = try tx.getDocument(ref)
                    let conflict = TeamError("Карточка изменилась на сервере. Обнови журнал.")
                    if !snap.exists {
                        guard !item.uploaded, try !tx.getDocument(root.collection("retired").document(item.id)).exists else { throw conflict }
                        var fields = item.fields.merging(item.examFields) { _, rhs in rhs }
                        fields["createdAt"] = Timestamp(date:item.created)
                        tx.setData(fields,forDocument:ref)
                    } else {
                        guard let remote = TrainingRecord(snap), remote.variant == nil || remote.variant == item.variant,
                              remote.score == nil || remote.score == item.score else { throw conflict }
                        if remote.stage < item.stage {
                            guard remote.revision == item.revision || remote.variant != nil else { throw conflict }
                            tx.updateData(item.examFields,forDocument:ref)
                        }
                    }
                }
                guard uid == account, var current = rows[item.id] else { return }
                current.uploaded = true
                current.pending = current.stage > item.stage
                try persist(current)
                if current.pending {
                    inFlight.remove(item.id)
                    handedOff = true
                    upload(current)
                    return
                }
                let cloud = try await ref.getDocument(source:.server)
                guard uid == account, let active = rows[item.id] else { return }
                if active.pending {
                    inFlight.remove(item.id)
                    handedOff = true
                    upload(active)
                    return
                }
                if var remote = TrainingRecord(cloud) {
                    if active.variant == remote.variant && active.score == remote.score { remote.answers = active.answers }
                    try persist(remote)
                } else if !cloud.exists || cloud.get("state") as? String == "DELETED" { try remove(item.id) }
            } catch { warning = error.localizedDescription }
        }
    }

    func change(_ old: TrainingRecord, to revised:TrainingRecord?, reason:String) async throws {
        let reason = reason.trimmingCharacters(in:.whitespacesAndNewlines)
        guard (1...500).contains(reason.count), reason.contains(where:{ $0.isLetter || $0.isNumber }),
              rows[old.id] == old, !old.pending, !inFlight.contains(old.id) else {
            throw TeamError("Проверь причину изменения и дождись синхронизации.")
        }
        if let revised, !revised.valid || revised.matches(old) { throw TeamError("Проверь заполнение полей и внеси изменения.") }
        inFlight.insert(old.id)
        defer { inFlight.remove(old.id) }
        let uid = account
        if !local {
            let group = TeamCloud.db.collection("training").document(uid)
            let ref = group.collection("records").document(old.id), history = group.collection("history").document(old.id)
            try await TeamCloud.write(uid) { tx in
                let snap = try tx.getDocument(ref)
                guard let before = snap.data(), let current = TrainingRecord(snap), old.matches(current) else { throw TeamError("Обнови запись перед изменением.") }
                var after = before
                after["updatedAt"] = nil
                if let revised { after.merge(revised.fields) { _, new in new } }
                after["state"] = revised == nil ? "DELETED" : "ACTIVE"
                after["action"] = revised == nil ? "DELETE" : "EDIT"
                after["reason"] = reason; after["actor"] = uid; after["rev"] = current.revision + 1
                let event:KXFields = ["before":before,"after":after,"at":Timestamp(date:Date()),"fromUid":uid,"toUid":uid]
                tx.setData(["events":FieldValue.arrayUnion([event])],forDocument:history,merge:true)
                after["updatedAt"] = FieldValue.serverTimestamp()
                tx.setData(after,forDocument:ref)
            }
        }
        if var revised { revised.revision += 1; try persist(revised) }
        else { try remove(old.id) }
    }
}
