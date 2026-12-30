import Combine
import SwiftUI
import SwiftData
import FirebaseFirestore
import CryptoKit

extension SessionStore {
    func didImportSchedule(_ dates:[Date]) {
        guard let uid, !pendingRequest.isEmpty, dates.contains(where:{ TeamDate.month($0) == pendingMonth }) else { return }
        UserDefaults.standard.set(pendingRequest,forKey:"kxImported.\(uid)")
    }
}

struct TeamBridge: ViewModifier {
    @EnvironmentObject private var session: SessionStore
    @EnvironmentObject private var developer: DeveloperAccess
    @Environment(\.scenePhase) private var phase
    @Environment(\.modelContext) private var context
    @State private var listeners:[ListenerRegistration] = []
    @State private var generation = UUID()
    @State private var revision = 0
    private var activeID:String { phase == .active && !session.isOwner ? session.uid ?? "" : "" }
    func body(content: Content) -> some View {
        Group {
            if session.locked && (session.state == .active || session.isOwner) {
                TeamPIN().onAppear { developer.lock() }
            } else { content }
        }
        .onChange(of:activeID,initial:true) { _, uid in listen(uid) }
        .onDisappear { detach() }
        .onReceive(NotificationCenter.default.publisher(for:ModelContext.didSave).receive(on:RunLoop.main)) { _ in
            if !activeID.isEmpty && session.teamSync { revision &+= 1 }
        }
        .onChange(of:session.pendingRequest) { _, _ in revision &+= 1 }
        .task(id:activeID + String(session.teamSync)) {
            let uid = activeID
            guard !uid.isEmpty, session.teamSync else { return }
            // Single writer: retries and new snapshots never race an outstanding commit.
            var synced = -1
            var refresh = Date.distantPast
            while !Task.isCancelled && session.uid == uid && session.teamSync {
                var delay = 2
                do {
                    if synced != revision || Date() >= refresh {
                        let current = revision
                        try await TeamSender.sync(uid:uid,context:context,session:session)
                        synced = current
                        refresh = Date().addingTimeInterval(300)
                        if session.uid == uid && session.teamSync { session.teamStatus = "Рабочие данные синхронизированы" }
                    }
                } catch {
                    delay = 30
                    if !Task.isCancelled && session.uid == uid && session.teamSync {
                        session.teamStatus = "Повторим через 30 секунд. " + error.localizedDescription
                    }
                }
                try? await Task.sleep(for:.seconds(delay))
            }
        }
        .alert("KurierX",isPresented:Binding(get:{ !session.notice.isEmpty && !session.locked },set:{ if !$0 { session.notice = "" } })) {
            Button("Понятно") { session.notice = "" }
        } message: { Text(session.notice) }
    }
    private func detach() {
        generation = UUID()
        listeners.forEach { $0.remove() }
        listeners.removeAll()
    }
    private func listen(_ uid:String) {
        detach()
        guard !uid.isEmpty else { return }
        let token = generation
        let person = TeamCloud.capacity.collection("people").document(uid)
        let months = person.collection("months").order(by:FieldPath.documentID(),descending:true).limit(to:24)
        listeners.append(months.addSnapshotListener(includeMetadataChanges:true) { snapshot,error in
            guard generation == token, session.uid == uid, snapshot?.metadata.hasPendingWrites != true else { return }
            if let error { session.teamStatus = error.localizedDescription; return }
            for doc in snapshot?.documents ?? [] {
                do { try TeamBlock.apply(doc,uid:uid,container:context.container) }
                catch { session.teamStatus = error.localizedDescription }
            }
        })
        let notices = person.collection("notices").order(by:"createdAt",descending:true).limit(to:30)
        listeners.append(notices.addSnapshotListener { snapshot, _ in
            guard generation == token, session.uid == uid, let doc = snapshot?.documents.first,
                  doc.get("read") as? Bool != true else { return }
            let key = "kxNotice.\(uid)"
            guard UserDefaults.standard.string(forKey:key) != doc.documentID else { return }
            session.notice = "График обновлён. Открой календарь за " + (doc.get("month") as? String ?? "текущий месяц") + "."
            UserDefaults.standard.set(doc.documentID,forKey:key)
        })
        listeners.append(TeamCloud.db.collection("teamRequests").document(uid).addSnapshotListener { doc,error in
            guard generation == token, session.uid == uid, error == nil, doc?.metadata.hasPendingWrites != true else { return }
            if doc?.get("status") as? String == "OPEN", let id = doc?.get("id") as? String,
               let month = doc?.get("month") as? String, TeamDate.parse(month + "-01") != nil {
                if session.pendingRequest != id {
                    session.notice = "Владелец запросил график за \(month). Импортируй его в календарь и проверь синхронизацию в аккаунте."
                }
                session.pendingRequest = id; session.pendingMonth = month
            } else {
                session.pendingRequest = ""; session.pendingMonth = ""
            }
        })
    }
}

private struct TeamPIN: View {
    @EnvironmentObject private var developer:DeveloperAccess
    @EnvironmentObject private var session:SessionStore
    @State private var pin = ""
    @State private var error = ""
    @AppStorage("kxPINTries") private var tries = 0
    @AppStorage("kxPINRetry") private var retry = 0.0
    var body:some View {
        VStack(spacing:16) {
            KXBrand()
            Text("Приложение заблокировано").font(.title2.bold())
            KXSecureInput(title:"PIN",text:$pin)
            KXErrorText(text:error)
            KXPrimaryButton(title:"Разблокировать",disabled:pin.isEmpty) {
                let t = Date().timeIntervalSince1970
                guard t >= retry else { error = "Повтори через \(Int(ceil(retry - t))) с"; return }
                if developer.verify(pin) {
                    developer.lock()
                    tries = 0; retry = 0
                    UserDefaults.standard.removeObject(forKey:"kxExam")
                    UserDefaults.standard.removeObject(forKey:"kxLocked")
                    session.locked = false
                } else {
                    tries += 1
                    if tries >= 5 { retry = t + 30 }
                    error = developer.errorMessage; pin = ""
                }
            }
        }.padding(24).kxPageBackground()
    }
}

struct TeamStatusView: View {
    @EnvironmentObject private var session:SessionStore
    var body:some View {
        KXCard {
            VStack(alignment:.leading,spacing:10) {
                if session.isLocal {
                    Label("Локальный режим",systemImage:"iphone").font(.headline)
                    Text("График и смены хранятся на iPhone. Для командных функций добавь GoogleService-Info.plist и пересобери приложение.").font(.subheadline)
                } else if let uid = session.uid, !session.isOwner {
                    Toggle("Синхронизация рабочих данных",isOn:$session.teamSync)
                        .onChange(of:session.teamSync) { _, enabled in
                            UserDefaults.standard.set(enabled,forKey:"kxTeam.\(uid)")
                            session.teamStatus = enabled ? "Ждём подтверждения сервера…" : "Синхронизация выключена"
                        }
                    Text("Владелец увидит блоки календаря и итог по каждому подтверждённому кольцу на этом устройстве, включая количество заказов и пакетов, время и чаевые. Имена, адреса клиентов и личные заметки не передаются. Отключение остановит новые отправки.").font(.caption).foregroundStyle(.secondary)
                    if !session.pendingMonth.isEmpty { Text("Запрошен график за " + session.pendingMonth).foregroundStyle(.orange) }
                    Text(session.teamStatus).font(.footnote)
                    NavigationLink("Контакты и заявки на блоки") { CapacityView() }
                } else { Label("Управление командой в KurierX Control",systemImage:"person.2") }
                if !session.warning.isEmpty { KXErrorText(text:session.warning) }
            }
        }
    }
}

@MainActor private enum TeamSender {
    private static func milliseconds(_ date:Date?) -> Any {
        if let date { return Int64(date.timeIntervalSince1970 * 1000) }
        return NSNull()
    }
    private static func documents(uid:String,context:ModelContext) throws -> [String:KXFields] {
        let routes = try context.fetch(FetchDescriptor<Route>(predicate:#Predicate<Route> { $0.deletedAt == nil && $0.confirmed }))
        let customers = try context.fetch(FetchDescriptor<Customer>(predicate:#Predicate<Customer> { $0.deletedAt == nil }))
        let groups = Dictionary(grouping:customers.filter { !$0.cancelled },by:\.routeID)
        var docs:[String:KXFields] = [:]
        for route in routes {
            let stops = groups[route.id] ?? []
            let id = route.id.uuidString.lowercased()
            let bags = stops.reduce(0) { $0 + max(0,$1.bags) }
            let tips = stops.reduce(Int64(0)) { $0 + $1.tipValue }
            let fields:KXFields = ["uid":uid,"date":TeamDate.day(route.date),"routeId":id,"type":route.type.rawValue.uppercased(),
                                   "warehouse":TeamCloud.code(route.warehouse),"orders":[String](),"orderCount":stops.count,
                                   "packages":bags,"tipHellers":tips,"startedAt":milliseconds(route.startedAt),"finishedAt":milliseconds(route.finishedAt)]
            docs["rings/" + id] = fields
        }
        let plans = try context.fetch(FetchDescriptor<CalendarPlan>(predicate:#Predicate<CalendarPlan> { $0.deletedAt == nil }))
        let sorted = plans.sorted { $0.id.uuidString < $1.id.uuidString }
        for (month,items) in Dictionary(grouping:sorted,by:{ TeamDate.month($0.date) }) {
            let rows:[KXFields] = items.map {
                ["date":TeamDate.day($0.date),"warehouse":TeamCloud.code($0.warehouse),"start":$0.startMinutes,"rings":$0.plannedRings]
            }
            docs["months/" + month] = ["uid":uid,"month":month,"blocks":rows]
        }
        return docs
    }
    static func sync(uid:String,context:ModelContext,session:SessionStore) async throws {
        try TeamCloud.require(uid)
        let key = "kxSynced.\(uid)"
        var sent = UserDefaults.standard.dictionary(forKey:key) as? [String:String] ?? [:]
        let docs = try documents(uid:uid,context:context)
        let versions = try docs.mapValues {
            SHA256.hash(data:try JSONSerialization.data(withJSONObject:$0,options:.sortedKeys)).map { String(format:"%02x",$0) }.joined()
        }
        let request = session.pendingRequest, month = session.pendingMonth
        let close = !request.isEmpty && request == UserDefaults.standard.string(forKey:"kxImported.\(uid)") && docs["months/" + month] != nil
        let names = Set(versions.keys).union(sent.keys).filter { versions[$0] != sent[$0] || close && $0 == "months/" + month }.sorted()
        let root = TeamCloud.db.collection("operations").document(uid)
        for i in stride(from:0,to:names.count,by:40) {
            try Task.checkCancellation()
            try TeamCloud.require(uid)
            guard session.uid == uid && session.teamSync else { return }
            session.teamStatus = "Ожидаем подтверждение сервера…"
            let batch = TeamCloud.db.batch()
            let chunk = names[i..<min(i+40,names.count)]
            for name in chunk {
                let split = name.split(separator:"/").map(String.init)
                guard split.count == 2, ["months","rings"].contains(split[0]) else { continue }
                let ref = root.collection(split[0]).document(split[1])
                if var fields = docs[name] {
                    fields["updatedAt"] = FieldValue.serverTimestamp()
                    batch.setData(fields,forDocument:ref)
                } else { batch.deleteDocument(ref) }
                sent[name] = "pending"
            }
            if close && chunk.contains("months/" + month) {
                let fields:KXFields = ["id":request,"month":month,"status":"DONE","completedAt":FieldValue.serverTimestamp()]
                batch.updateData(fields,forDocument:TeamCloud.db.collection("teamRequests").document(uid))
            }
            UserDefaults.standard.set(sent,forKey:key)
            try await batch.commit()
            for name in chunk { sent[name] = versions[name] }
            UserDefaults.standard.set(sent,forKey:key)
        }
    }
}
