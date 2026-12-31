import SwiftUI
import CryptoKit
import FirebaseCore
import FirebaseAuth
import FirebaseFirestore

typealias KXFields = [String: Any]

struct TeamError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

enum TeamCloud {
    static let owner: String = {
        guard let file = Bundle.main.url(forResource:"GoogleService-Info",withExtension:"plist"),
              let data = try? Data(contentsOf:file),
              let fields = try? PropertyListSerialization.propertyList(from:data,format:nil) as? [String:Any],
              let uid = (fields["KXOwnerUID"] as? String)?.trimmingCharacters(in:.whitespacesAndNewlines),
              !uid.isEmpty, !uid.contains("/") else { return "" }
        return uid
    }()
    static let calendarURL = URL(string: "https://z1len.github.io/KurierX/capacity.html")!
    static let warehouses: [String: Warehouse] = [
        "LIBOC": .liboc, "CHRASTANY": .chrastany, "HORNI_POCERNICE": .horniPocernice
    ]
    static func code(_ wh: Warehouse) -> String {
        warehouses.first { $0.value == wh }?.key ?? "OPATOVICE"
    }
    static func contact(_ phone: String, _ email: String) throws -> KXFields {
        var number = phone.replacingOccurrences(of: #"[\s()-]"#, with: "", options: .regularExpression)
        if number.hasPrefix("00420") { number.removeFirst(5) }
        if number.hasPrefix("+420") { number.removeFirst(4) }
        if number.count == 12 && number.hasPrefix("420") { number.removeFirst(3) }
        let mail = email.trimmingCharacters(in: .whitespacesAndNewlines)
        guard number.range(of: "^[0-9]{9}$", options: .regularExpression) != nil,
              mail.count <= 254, mail.range(of: #"^[^\s@]+@[^\s@]+\.[^\s@]+$"#, options: .regularExpression) != nil
        else { throw TeamError("Укажи чешский телефон и правильный email.") }
        return ["phone": "+420" + number, "email": mail, "updatedAt": FieldValue.serverTimestamp()]
    }
    static var db: Firestore { Firestore.firestore() }
    static var capacity: DocumentReference { db.document("capacity/live") }
    static func require(_ uid: String) throws {
        guard !uid.isEmpty, FirebaseApp.app() != nil, Auth.auth().currentUser?.uid == uid else {
            throw TeamError("Сессия изменилась. Открой приложение заново.")
        }
    }
    static func write(_ uid: String, _ operation: @escaping (FirebaseFirestore.Transaction) throws -> Void) async throws {
        try require(uid)
        _ = try await db.runTransaction { transaction, errorPointer -> Any? in
            do {
                try require(uid)
                try operation(transaction)
                return true
            } catch {
                errorPointer?.pointee = error as NSError
                return nil
            }
        }
    }
    static func digest(_ value: String) -> String {
        SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
    }
}

struct UserProfile: Equatable {
    let uid, firstName, lastName, courierID, deviceID, keyID, status: String
    init(uid: String, data: KXFields) {
        self.uid = uid
        firstName = data["firstName"] as? String ?? ""
        lastName = data["lastName"] as? String ?? ""
        courierID = data["courierId"] as? String ?? ""
        deviceID = data["deviceId"] as? String ?? ""
        keyID = data["activationKeyId"] as? String ?? ""
        status = data["status"] as? String ?? "REVOKED"
    }
    func person(contact: KXFields, home: String, key: KXFields) -> KXFields {
        let data: KXFields = ["uid":uid, "firstName":firstName, "lastName":lastName,
                            "courierId":courierID, "homeWarehouse":home, "status":status,
                            "threeRings":key["threeRings"] as? Bool ?? false,
                            "coordinator":key["coordinator"] as? Bool ?? false]
        return data.merging(contact) { _, rhs in rhs }
    }
}

@MainActor
final class SessionStore: ObservableObject {
    enum State: Equatable { case loading, needsFirebase, registration, active, frozen, revoked, owner }
    @Published var state: State = .loading
    @Published private(set) var profile: UserProfile?
    @Published private(set) var isTrainer = false
    @Published private(set) var warning = ""
    @Published var locked = UserDefaults.standard.bool(forKey:"kxLocked") || UserDefaults.standard.bool(forKey:"kxExam")
    @Published var teamStatus = ""
    @Published var pendingMonth = ""
    @Published var pendingRequest = ""
    @Published var teamSync = false
    @Published var notice = ""
    let ownerUID = TeamCloud.owner
    var isOwner: Bool { state == .owner }
    var isLocal: Bool { FirebaseApp.app() == nil }
    var uid: String? { isOwner ? ownerUID : state == .active ? profile?.uid : nil }
    private var profileReg: ListenerRegistration?
    private var keyReg: ListenerRegistration?
    private var authReg: NSObjectProtocol?
    private var authenticating = false
    private var bound: String? {
        KeychainStore.read(service:"cz.courierledger.ios.device",account:"boundUID")
    }
    var ownerOnly: Bool { !ownerUID.isEmpty && bound == ownerUID }
    var ownerConfigured: Bool { !ownerUID.isEmpty }
    var mayActivate: Bool { bound == nil && warning.isEmpty }
    private func bind(_ uid:String) {
        if bound == nil { KeychainStore.save(uid,service:"cz.courierledger.ios.device",account:"boundUID") }
    }
    static func deviceID() -> String {
        let service = "cz.courierledger.ios.device"
        if let value = KeychainStore.read(service: service, account: "stableID") { return value }
        let source = UIDevice.current.identifierForVendor?.uuidString ?? UUID().uuidString
        let value = TeamCloud.digest("IOS|" + source)
        KeychainStore.save(value, service: service, account: "stableID")
        return value
    }
    init(initialBoundUID: String?) {
        if isLocal {
            if initialBoundUID == nil {
                state = .active
                isTrainer = true // Local training records only, no Firestore access.
            } else { state = .needsFirebase }
        } else {
            authReg = Auth.auth().addStateDidChangeListener { [weak self] _, _ in
                Task { @MainActor in self?.refresh() }
            }
        }
    }
    func refresh() {
        guard !isLocal, !authenticating else { return }
        profileReg?.remove()
        keyReg?.remove()
        isTrainer = false
        warning = ""
        profile = nil
        let current = Auth.auth().currentUser
        if let bound, current?.uid != bound {
            if !ownerOnly { warning = "Сессия недоступна. Данные сохранены. Повтори вход или сообщи владельцу код устройства. Не удаляй приложение." }
            state = .registration
            return
        }
        guard let user = current else { state = .registration; return }
        let uid = user.uid
        if !ownerUID.isEmpty && uid == ownerUID { bind(uid); state = .owner; return }
        guard user.isAnonymous || bound == uid else { warning = "Этот аккаунт не принадлежит владельцу."; state = .registration; return }
        profileReg = TeamCloud.db.collection("users").document(uid)
            .addSnapshotListener(includeMetadataChanges:true) { [weak self] doc, error in
                Task { @MainActor in
                    guard let self, !self.authenticating, Auth.auth().currentUser?.uid == uid,
                          doc?.metadata.hasPendingWrites != true else { return }
                    if let error {
                        self.isTrainer = false
                        self.warning = error.localizedDescription
                        if self.profile == nil { self.state = .registration }
                        return
                    }
                    guard let doc, let fields = doc.data() else {
                        if doc?.metadata.isFromCache == true && self.bound != nil {
                            if self.profile == nil { self.warning = "Подключись к интернету для проверки лицензии."; self.state = .registration }
                            return
                        }
                        self.isTrainer = false
                        self.profile = nil
                        self.state = self.bound == nil ? .registration : .revoked
                        return
                    }
                    let p = UserProfile(uid:uid,data:fields)
                    guard p.deviceID == Self.deviceID(), !p.keyID.isEmpty, !p.keyID.contains("/") else {
                        self.warning = "Устройство не совпадает с зарегистрированным. Свяжись с владельцем."
                        self.state = .registration
                        return
                    }
                    self.warning = ""
                    self.bind(uid)
                    if self.profile == p { return }
                    self.profile = p
                    self.keyReg?.remove()
                    self.isTrainer = false
                    self.state = p.status == "ACTIVE" ? .active : p.status == "FROZEN" ? .frozen : .revoked
                    guard self.state == .active else { return }
                    self.teamSync = UserDefaults.standard.bool(forKey:"kxTeam.\(uid)")
                    self.keyReg = TeamCloud.db.collection("activation_keys").document(p.keyID)
                        .addSnapshotListener(includeMetadataChanges:true) { [weak self] key, _ in
                            Task { @MainActor in
                                guard let self, self.profile == p, self.uid == uid else { return }
                                self.isTrainer = key?.metadata.isFromCache == false && key?.metadata.hasPendingWrites == false &&
                                    key?.get("status") as? String == "USED" && key?.get("trainer") as? Bool == true &&
                                    key?.get("userId") as? String == uid && key?.get("deviceId") as? String == p.deviceID
                                if !self.isTrainer && UserDefaults.standard.bool(forKey:"kxExam") { self.locked = true }
                            }
                        }
                }
            }
    }

    func activate(first: String, last: String, id: String, key: String, phone: String, email: String, home: String, workSync: Bool) async throws {
        guard mayActivate, !authenticating, !isLocal, state == .registration else { throw TeamError("На устройстве уже есть профиль.") }
        let contact = try TeamCloud.contact(phone,email)
        let normalized = key.uppercased().filter { $0.isLetter || $0.isNumber }
        guard normalized.range(of:"^KX[A-Z0-9]{12}$",options:.regularExpression) != nil,
              TeamCloud.warehouses[home] != nil else { throw TeamError("Проверь склад и формат ключа.") }
        authenticating = true
        defer { authenticating = false; refresh() }
        if Auth.auth().currentUser == nil { _ = try await Auth.auth().signInAnonymously() }
        guard let user = Auth.auth().currentUser, user.isAnonymous else { throw TeamError("Ошибка регистрации устройства.") }
        let uid = user.uid, device = Self.deviceID(), hash = TeamCloud.digest(normalized)
        let model = UIDevice.current.model, system = UIDevice.current.systemVersion
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "iOS"
        try await TeamCloud.write(uid) { tx in
            let db = TeamCloud.db
            let ref = db.collection("activation_keys").document(hash)
            guard let data = try tx.getDocument(ref).data(), data["status"] as? String == "UNUSED" else {
                throw TeamError("Ключ уже использован или недействителен.")
            }
            guard data["test"] as? Bool != true, data["coordinator"] as? Bool != true else {
                throw TeamError("Этот ключ предназначен для сайта планирования.")
            }
            let now = FieldValue.serverTimestamp()
            let account: KXFields = ["uid":uid,"firstName":first,"lastName":last,"courierId":id,"deviceId":device,
                                     "activationKeyId":hash,"status":"ACTIVE","role":"USER","createdAt":now,"updatedAt":now]
            let person = UserProfile(uid:uid,data:account).person(contact:contact,home:home,key:data)
            tx.setData(person,forDocument:TeamCloud.capacity.collection("people").document(uid))
            tx.updateData(["status":"USED","userId":uid,"deviceId":device,"activatedAt":now],forDocument:ref)
            tx.setData(account,forDocument:db.collection("users").document(uid))
            tx.setData(["uid":uid,"deviceId":device,"platform":"IOS","manufacturer":"Apple","model":model,
                        "iosVersion":system,"appVersion":version,"status":"ACTIVE","createdAt":now,"lastSeenAt":now],
                        forDocument:db.collection("devices").document(device))
        }
        UserDefaults.standard.set(workSync, forKey:"kxTeam.\(uid)")
        bind(uid)
        state = .loading
    }

    func ownerLogin(email:String,password:String) async throws {
        guard !ownerUID.isEmpty, !authenticating, !isLocal, state == .registration, ownerOnly || mayActivate else { throw TeamError("Проверь сессию.") }
        authenticating = true
        defer { authenticating = false; refresh() }
        let result = try await Auth.auth().signIn(withEmail:email,password:password)
        guard result.user.uid == ownerUID else {
            try Auth.auth().signOut()
            throw TeamError("Этот аккаунт не имеет прав владельца.")
        }
        bind(ownerUID)
    }
    func leaveOwnerToActivation() async {
        guard isOwner else { return }
        do { try Auth.auth().signOut(); refresh() } catch { warning = error.localizedDescription }
    }
    func signOutUser() async {
        guard KeychainStore.read(service:"cz.courierledger.ios.developer",account:"pinHash") != nil else {
            notice = "Сначала создай PIN в расширенном режиме."
            return
        }
        UserDefaults.standard.set(true,forKey:"kxLocked")
        locked = true
    }
}
