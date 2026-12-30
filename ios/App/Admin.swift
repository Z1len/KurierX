import SwiftUI
import FirebaseFirestore

private enum OwnerChanges {
    static func audit(_ tx:FirebaseFirestore.Transaction, _ action:String, _ target:String, _ detail:String = "") {
        let ref = TeamCloud.db.collection("audit_log").document()
        tx.setData(["actor":TeamCloud.owner,"action":action,"target":target,"detail":detail,
                    "createdAt":FieldValue.serverTimestamp()],forDocument:ref)
    }
    static func issue(trainer:Bool,three:Bool,demo:Bool,coordinator:Bool) async throws -> String {
        let alphabet = Array("ABCDEFGHJKLMNPQRSTUVWXYZ23456789")
        func part() -> String { String((0..<4).map { _ in alphabet.randomElement()! }) }
        let code = "KX-\(part())-\(part())-\(part())"
        let hash = TeamCloud.digest(code.replacingOccurrences(of:"-",with:""))
        let ref = TeamCloud.db.collection("activation_keys").document(hash)
        try await TeamCloud.write(TeamCloud.owner) { tx in
            guard try !tx.getDocument(ref).exists else { throw TeamError("Такой ключ уже есть. Повтори попытку.") }
            var fields:KXFields = ["displayKey":code,"trainer":trainer,"status":"UNUSED","createdBy":TeamCloud.owner,
                                   "createdAt":FieldValue.serverTimestamp(),"keySuffix":String(code.suffix(4)),
                                   "test":demo,"coordinator":coordinator,"threeRings":three,"requireContacts":!demo && !coordinator]
            if demo {
                let counter = TeamCloud.db.document("capacityMeta/testCounter")
                let next = (try tx.getDocument(counter).get("next") as? Int ?? 0) + 1
                fields["testIndex"] = next
                fields["demoId"] = "default"
                fields["homeWarehouse"] = "LIBOC"
                tx.setData(["next":next],forDocument:counter)
            }
            tx.setData(fields,forDocument:ref)
            audit(tx,"KEY_CREATED",hash,String(code.suffix(4)))
        }
        return code
    }
    static func changeKey(_ key:TeamEntry,trainer:Bool?) async throws {
        let ref = TeamCloud.db.collection("activation_keys").document(key.id)
        try await TeamCloud.write(TeamCloud.owner) { tx in
            let current = try tx.getDocument(ref)
            let uid = current.get("userId") as? String ?? ""
            let conflict = TeamError("Ключ изменился. Открой карточку заново.")
            guard current.exists, uid == key.string("userId"), current.get("status") as? String == key.string("status") else { throw conflict }
            guard let trainer else {
                guard key.string("status") == "UNUSED" && uid.isEmpty else { throw conflict }
                tx.deleteDocument(ref)
                audit(tx,"KEY_DELETED",key.id,key.string("keySuffix"))
                return
            }
            if !uid.isEmpty {
                guard !uid.contains("/"), key.string("status") == "USED" else { throw conflict }
                let person = TeamCloud.db.collection("users").document(uid)
                guard try tx.getDocument(person).get("activationKeyId") as? String == key.id else { throw conflict }
                tx.updateData(["role":trainer ? "SKOLITEL" : "USER","updatedAt":FieldValue.serverTimestamp()],forDocument:person)
            } else if key.string("status") != "UNUSED" { throw conflict }
            tx.updateData(["trainer":trainer],forDocument:ref)
            audit(tx,trainer ? "TRAINER_GRANTED" : "TRAINER_REMOVED",uid.isEmpty ? key.id : uid)
        }
    }
    static func changeUser(_ user:TeamEntry,profile:KXFields = [:],status:String? = nil,reason:String = "") async throws {
        let db = TeamCloud.db, ref = db.collection("users").document(user.id)
        let key = user.string("activationKeyId"), device = user.string("deviceId")
        guard !key.isEmpty, !device.isEmpty, !device.contains("/"), !key.contains("/") else { throw TeamError("Некорректный профиль.") }
        try await TeamCloud.write(TeamCloud.owner) { tx in
            let conflict = TeamError("Профиль изменился. Открой его заново.")
            let current = try tx.getDocument(ref)
            guard current.get("activationKeyId") as? String == key, current.get("deviceId") as? String == device,
                  current.get("status") as? String == user.string("status") else { throw conflict }
            let keyRef = db.collection("activation_keys").document(key), deviceRef = db.collection("devices").document(device)
            let keyDoc = try tx.getDocument(keyRef)
            guard keyDoc.get("userId") as? String == user.id,
                  try tx.getDocument(deviceRef).get("uid") as? String == user.id else { throw conflict }
            let demo = keyDoc.get("test") as? Bool == true
            let group = demo ? "demo-" + (keyDoc.get("demoId") as? String ?? "default") : "live"
            guard !group.contains("/") else { throw conflict }
            let person = db.collection("capacity").document(group).collection("people").document(user.id)
            let now = FieldValue.serverTimestamp()
            var fields = profile
            fields["updatedAt"] = now
            if let status { fields["status"] = status }
            if try tx.getDocument(person).exists { tx.updateData(fields,forDocument:person) }
            if status == "DELETED" {
                tx.deleteDocument(ref)
                tx.deleteDocument(keyRef)
                tx.deleteDocument(deviceRef)
                audit(tx,"USER_DELETED",user.id,device)
                return
            }
            tx.updateData(fields,forDocument:ref)
            if let status {
                tx.updateData(["status":status],forDocument:deviceRef)
                let blacklist = db.collection("blacklist").document(device)
                if status == "BLACKLISTED" {
                    tx.setData(["uid":user.id,"deviceId":device,"reason":reason,"createdAt":now],forDocument:blacklist)
                } else if user.string("status") == "BLACKLISTED" {
                    tx.deleteDocument(blacklist)
                }
                audit(tx,"USER_STATUS",user.id,status + " " + reason)
            } else { audit(tx,"USER_UPDATED",user.id) }
        }
    }
}

struct OwnerControlView: View {
    @EnvironmentObject private var session:SessionStore
    @State private var keys:[TeamEntry] = []
    @State private var users:[TeamEntry] = []
    @State private var devices:[String:TeamEntry] = [:]
    @State private var listeners:[ListenerRegistration] = []
    @State private var selected:TeamEntry?
    @State private var deleting:TeamEntry?
    @State private var issued = ""
    @State private var error = ""
    @State private var search = ""
    @State private var trainer = false
    @State private var three = false
    @State private var demo = false
    @State private var coordinator = false
    @State private var busy = false
    @State private var tab = 0
    var body:some View {
        ScrollView {
            LazyVStack(alignment:.leading,spacing:15) {
                KXHeader(title:"KurierX Control",subtitle:"Пользователи, лицензии и устройства")
                Link("Планирование и демо",destination:TeamCloud.calendarURL)
                Link("Панель владельца",destination:URL(string:"https://z1len.github.io/KurierX/")!)
                KXErrorText(text:error)
                Picker("Раздел",selection:$tab) {
                    Text("Ключи · \(keys.count)").tag(0)
                    Text("Профили · \(users.count)").tag(1)
                }.pickerStyle(.segmented)
                if tab == 0 {
                    generator
                    ForEach(keys.filter { search.isEmpty || $0.string("displayKey").localizedCaseInsensitiveContains(search) }) { key in keyRow(key) }
                } else {
                    ForEach(users.filter(matches)) { user in
                        Button { selected = user } label: {
                            KXSectionRow(title:user.string("firstName") + " " + user.string("lastName"),
                                         subtitle:"#\(user.string("courierId")) · \(user.string("status"))",icon:"person.fill")
                        }.buttonStyle(.plain)
                    }
                }
            }.padding(16).disabled(busy)
        }
        .navigationTitle("Управление").navigationBarTitleDisplayMode(.inline).kxPageBackground()
        .searchable(text:$search,prompt:"Имя, код курьера или ключ")
        .onAppear { attach() }
        .onDisappear { listeners.forEach { $0.remove() }; listeners.removeAll() }
        .sheet(item:$selected) { user in UserAdminSheet(user:user,device:devices[user.string("deviceId")]) }
        .alert("Удалить неиспользованный ключ?",isPresented:Binding(get:{ deleting != nil },set:{ if !$0 { deleting = nil } })) {
            Button("Удалить",role:.destructive) {
                if let key = deleting { run { try await OwnerChanges.changeKey(key,trainer:nil) } }
            }
            Button("Отмена",role:.cancel) {}
        }
    }
    private var generator:some View {
        KXCard {
            VStack(spacing:10) {
                Toggle("Školitel",isOn:$trainer).disabled(demo || coordinator)
                Toggle("Три кольца в 06:30",isOn:$three)
                Toggle("Демо",isOn:$demo)
                Toggle("Координатор",isOn:$coordinator)
                KXPrimaryButton(title:"Создать ключ",icon:"key.fill") {
                    run { issued = try await OwnerChanges.issue(trainer:trainer && !demo && !coordinator,three:three,demo:demo,coordinator:coordinator) }
                }
                if !issued.isEmpty { Text(issued).monospaced().textSelection(.enabled).foregroundStyle(Color.kxGreen) }
            }
        }
    }
    private func keyRow(_ key:TeamEntry) -> some View {
        let enabled = key.data["trainer"] as? Bool == true
        let code = key.string("displayKey")
        return KXCard {
            VStack(alignment:.leading,spacing:8) {
                HStack {
                    Text(code.isEmpty ? "••••-" + key.string("keySuffix") : code).monospaced().lineLimit(1).minimumScaleFactor(0.7)
                    Spacer()
                    if !code.isEmpty {
                        Button { UIPasteboard.general.setItems([["public.utf8-plain-text":code]],options:[.localOnly:true,.expirationDate:Date().addingTimeInterval(120)]) }
                        label: { Image(systemName:"doc.on.doc") }.accessibilityLabel("Скопировать ключ")
                    }
                    if key.string("status") == "UNUSED" {
                        Button(role:.destructive) { deleting = key } label: { Image(systemName:"trash") }
                    }
                }
                Text(key.string("status")).font(.caption).foregroundStyle(.secondary)
                if key.data["test"] as? Bool == true { Text("Демо") }
                if key.data["coordinator"] as? Bool == true { Text("Координатор") }
                if key.data["threeRings"] as? Bool == true { Text("3 кольца") }
                if key.data["test"] as? Bool != true && key.data["coordinator"] as? Bool != true {
                    Button(enabled ? "Снять права Školitel" : "Дать права Školitel") {
                        run { try await OwnerChanges.changeKey(key,trainer:!enabled) }
                    }
                }
            }
        }
    }
    private func matches(_ user:TeamEntry) -> Bool {
        search.isEmpty || ["firstName","lastName","courierId","status","deviceId"].map(user.string).joined(separator:" ").localizedCaseInsensitiveContains(search)
    }
    private func run(_ job:@escaping @MainActor () async throws -> Void) {
        busy = true; error = ""
        Task {
            defer { busy = false }
            do { try await job() } catch { self.error = error.localizedDescription }
        }
    }
    private func attach() {
        guard session.isOwner, listeners.isEmpty else { return }
        for name in ["users","activation_keys","devices"] {
            listeners.append(TeamCloud.db.collection(name).addSnapshotListener { snap, err in
                guard session.isOwner else { return }
                if let err { error = err.localizedDescription; return }
                let entries = snap?.documents.map(TeamEntry.init) ?? []
                switch name {
                case "users": users = entries.sorted { $0.string("firstName") < $1.string("firstName") }
                case "devices": devices = Dictionary(uniqueKeysWithValues:entries.map { ($0.id,$0) })
                default: keys = entries.sorted { $0.created > $1.created }
                }
            })
        }
    }
}

private struct UserAdminSheet:View {
    @Environment(\.dismiss) private var dismiss
    let user:TeamEntry, device:TeamEntry?
    @State private var first = ""
    @State private var last = ""
    @State private var code = ""
    @State private var reason = ""
    @State private var error = ""
    @State private var command = ""
    @State private var confirm = false
    @State private var busy = false
    @State private var date = Date()
    var body:some View {
        NavigationStack {
            Form {
                Section("Профиль") {
                    TextField("Имя",text:$first)
                    TextField("Фамилия",text:$last)
                    TextField("Код курьера",text:$code)
                    Button("Сохранить профиль") { apply("PROFILE") }.disabled(first.isEmpty || last.isEmpty || code.isEmpty)
                }
                Section("Устройство") {
                    Text(user.string("deviceId")).font(.caption.monospaced()).textSelection(.enabled)
                    if let device {
                        Text(["manufacturer","model","platform","iosVersion","androidVersion","appVersion"].map(device.string).filter { !$0.isEmpty }.joined(separator:" · "))
                    }
                }
                Section("Запросить блоки") {
                    DatePicker("Месяц",selection:$date,displayedComponents:.date)
                    Button("Запросить календарь за " + TeamDate.month(date)) { apply("REQUEST") }
                }
                Section(user.string("status")) {
                    TextField("Причина блокировки",text:$reason)
                    Button("Активировать и снять блокировку") { ask("ACTIVE") }
                    Button("Заморозить") { ask("FROZEN") }.disabled(user.string("status") == "BLACKLISTED")
                    Button("Добавить в чёрный список",role:.destructive) { ask("BLACKLISTED") }
                        .disabled(reason.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty)
                    Button("Удалить пользователя и его ключ",role:.destructive) { ask("DELETED") }
                }
                if busy { ProgressView() }
                KXErrorText(text:error)
            }.disabled(busy)
            .navigationTitle("Пользователь").toolbar { Button("Закрыть") { dismiss() } }
            .onAppear { first = user.string("firstName"); last = user.string("lastName"); code = user.string("courierId") }
            .alert("Изменить статус на \(command)?",isPresented:$confirm) {
                Button("Подтвердить",role:.destructive) { apply(command) }
                Button("Отмена",role:.cancel) {}
            }
        }
    }
    private func ask(_ status:String) { command = status; confirm = true }
    private func apply(_ action:String) {
        busy = true
        Task {
            defer { busy = false }
            do {
                switch action {
                case "PROFILE": try await OwnerChanges.changeUser(user,profile:["firstName":first,"lastName":last,"courierId":code])
                case "REQUEST":
                    let target = user.id, month = TeamDate.month(date)
                    try await TeamCloud.write(TeamCloud.owner) { tx in
                        let ref = TeamCloud.db.collection("teamRequests").document(target)
                        let prior = try tx.getDocument(ref)
                        guard prior.get("status") as? String != "OPEN" else { throw TeamError("Уже есть открытый запрос.") }
                        tx.setData(["id":UUID().uuidString,"uid":target,"month":month,"status":"OPEN","createdAt":FieldValue.serverTimestamp()],forDocument:ref)
                        OwnerChanges.audit(tx,"REQUEST_CALENDAR",target,month)
                    }
                default: try await OwnerChanges.changeUser(user,status:action,reason:reason)
                }
                dismiss()
            } catch { self.error = error.localizedDescription }
        }
    }
}
