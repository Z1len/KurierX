import SwiftUI
import FirebaseFirestore
import FirebaseAuth

struct CapacityView: View {
    @EnvironmentObject private var session: SessionStore
    var body: some View {
        Group {
            if let p = session.profile, session.state == .active { CapacityMonth(profile:p) }
            else {
                VStack(spacing:16) {
                    KXHeader(title:"Планирование",subtitle:session.isLocal ? "Для заявок и опубликованных смен подключи Firebase. Личный календарь работает без сети." : "Все склады и демо доступны в панели координатора.")
                    Link(destination:TeamCloud.calendarURL) {
                        Label("Открыть панель",systemImage:"arrow.up.right.square")
                    }.buttonStyle(KXActionButtonStyle(tone:.primary))
                    Spacer()
                }.padding(18)
            }
        }.navigationTitle("Запросить блоки").navigationBarTitleDisplayMode(.inline).kxPageBackground().kxBackButton()
    }
}

private struct CapacityMonth: View {
    let profile: UserProfile
    @StateObject private var model = CapacityStore()
    @State private var date = TeamDate.prague.date(byAdding:.month,value:1,to:Date()) ?? Date()
    @State private var selected = Set<Date>()
    @State private var kind = "WORK"
    @State private var reason = ""
    @State private var outcome = ""
    @State private var slot = 390
    @State private var rings = 4
    @State private var busy = false
    @State private var contacts = false
    @State private var coordinator = false
    private var month:String { TeamDate.month(date) }
    private var days:[Date] {
        let c = TeamDate.prague
        guard let start = TeamDate.parse(month + "-01"), let range = c.range(of:.day,in:.month,for:date) else { return [] }
        return range.compactMap { c.date(byAdding:.day,value:$0 - 1,to:start) }
    }
    private var times:[Int] {
        let custom = days.flatMap { model.slots($0) }.compactMap { $0["start"] as? Int }.filter { (0...1439).contains($0) }
        return Set(custom + [300,330,360,390,420,450]).sorted()
    }
    private let kinds = ["WORK","OFF","IMPORTANT","CLEAR"]
    private let labels = ["WORK":"Хочу рабочий блок","OFF":"Предпочитаю выходной","IMPORTANT":"Очень нужен выходной","CLEAR":"Убрать пожелание"]
    private var missing:Bool { (model.person["phone"] as? String ?? "").isEmpty || (model.person["email"] as? String ?? "").isEmpty }
    private var full:Bool { kind == "WORK" && selected.contains { model.full($0,slot) } }

    var body:some View {
        ScrollView {
            LazyVStack(alignment:.leading,spacing:16) {
                heading
                if !model.error.isEmpty { KXErrorText(text:model.error) }
                if !outcome.isEmpty { Text(outcome).foregroundStyle(Color.kxGreen) }
                grid
                controls
                if !model.transfers.isEmpty { Text("Предложения другого склада").font(.title3.bold()) }
                ForEach(model.transfers) { offer in transfer(offer) }
                Text("Мои заявки").font(.title3.bold())
                if model.requests.isEmpty { Text("Заявок за этот месяц пока нет").foregroundStyle(.secondary) }
                ForEach(model.requests) { item in request(item) }
                notifications
            }.padding(16).disabled(busy)
        }
        .scrollDismissesKeyboard(.interactively)
        .toolbar { KeyboardDoneToolbar() }
        .onChange(of:month,initial:true) { _, value in
            selected.removeAll()
            outcome = ""
            model.connect(uid:profile.uid,month:value)
        }
        .onDisappear { model.close() }
        .sheet(isPresented:$contacts) { TeamContacts(profile:profile,store:model) }
        .sheet(isPresented:$coordinator) { CoordinatorEntry(profile:profile,mail:model.person["email"] as? String ?? "") }
        .overlay { if busy { ProgressView().padding().background(.ultraThinMaterial,in:RoundedRectangle(cornerRadius:16)) } }
    }
    private var heading:some View {
        VStack(alignment:.leading,spacing:10) {
            HStack {
                Text("Основной склад · " + (TeamCloud.warehouses[model.home]?.rawValue ?? model.home)).font(.headline)
                Spacer()
                KXIconButton(title:"Контакты",icon:"person.crop.circle") { contacts = true }
            }
            if missing {
                KXSecondaryButton(title:"Указать телефон и email",icon:"person.crop.circle") { contacts = true }
            }
            if model.person["coordinator"] as? Bool == true {
                KXSecondaryButton(title:"Панель координатора",icon:"rectangle.on.rectangle") { coordinator = true }
            }
            HStack {
                KXIconButton(title:"Предыдущий месяц",icon:"chevron.left") { move(-1) }
                Spacer()
                Text(month).font(.title2.bold().monospacedDigit())
                Spacer()
                KXIconButton(title:"Следующий месяц",icon:"chevron.right") { move(1) }
            }
            Text(TeamDate.initial(month) ? "Пожелания на следующий месяц принимаются до конца 20-го по чешскому времени." : "Запрос на изменение. Решение принимает координатор.")
            Text("Заявка не бронирует место автоматически. Важный выходной имеет высокий приоритет, но не гарантирован.").font(.caption).foregroundStyle(.secondary)
        }
    }
    private var grid:some View {
        let first = (TeamDate.prague.component(.weekday,from:days.first ?? date) + 5) % 7
        return LazyVGrid(columns:Array(repeating:GridItem(.flexible(),spacing:4),count:7),spacing:5) {
            ForEach(["Пн","Вт","Ср","Чт","Пт","Сб","Вс"],id:\.self) { Text($0).font(.caption).foregroundStyle(.secondary) }
            ForEach(0..<first,id:\.self) { _ in Color.clear.frame(height:50) }
            ForEach(days,id:\.self) { item in cell(item) }
        }
    }
    private func cell(_ item:Date) -> some View {
        let chosen = selected.contains(item)
        let block = model.blocks.first { $0.id == TeamDate.day(item) }
        let filled = kind == "WORK" && model.full(item,slot)
        return Button {
            if chosen { selected.remove(item) } else { selected.insert(item) }
        } label: {
            VStack(spacing:2) {
                Text("\(TeamDate.prague.component(.day,from:item))").font(.callout.bold())
                if let block { Text(TeamDate.clock(block.start)).font(.caption2.monospacedDigit()) }
                if filled { Text("Нет мест").font(.system(size:10)).foregroundStyle(chosen ? Color.black : Color.orange) }
            }.lineLimit(1).minimumScaleFactor(0.65)
            .frame(maxWidth:.infinity,minHeight:54)
            .foregroundStyle(chosen ? Color.black : Color.white)
            .background(chosen ? Color.kxGreen : Color.kxSurface2,in:RoundedRectangle(cornerRadius:10))
        }.buttonStyle(.plain)
    }
    private var controls:some View {
        KXCard {
            VStack(alignment:.leading,spacing:12) {
                ForEach(kinds,id:\.self) { value in
                    Button { kind = value } label: {
                        Label(labels[value] ?? value,systemImage:kind == value ? "checkmark.circle.fill" : "circle")
                            .foregroundStyle(kind == value ? Color.kxGreen : Color.primary)
                    }.padding(.vertical,3)
                }
                if kind == "WORK" {
                    LazyVGrid(columns:Array(repeating:GridItem(.flexible()),count:3)) {
                        ForEach(times,id:\.self) { t in
                            Button(TeamDate.clock(t)) { slot = t; if t != 390 { rings = 4 } }
                                .buttonStyle(.bordered).tint(t == slot ? Color.kxGreen : Color.white)
                        }
                    }
                    if slot == 390 && model.person["threeRings"] as? Bool == true {
                        Picker("Кольца",selection:$rings) { Text("4 кольца").tag(4); Text("3 кольца").tag(3) }.pickerStyle(.segmented)
                    }
                }
                if full { Text("На части дат время заполнено. Укажи причину для рассмотрения исключения.").font(.caption).foregroundStyle(.orange) }
                TextField(full || kind == "IMPORTANT" ? "Обязательная причина" : "Комментарий",text:$reason,axis:.vertical)
                    .lineLimit(1...4).textFieldStyle(.roundedBorder)
                if !model.error.isEmpty { KXErrorText(text:model.error) }
                KXPrimaryButton(title:"Отправить запрос · \(selected.count)",disabled:selected.isEmpty) {
                    if missing { contacts = true; return }
                    perform {
                        try await model.send(profile.uid,month:month,selected:selected,kind:kind,time:slot,rings:rings,reason:reason)
                        reason = ""; selected.removeAll(); outcome = "Заявка отправлена"
                    }
                }
            }
        }
    }
    private func transfer(_ offer:TeamEntry) -> some View {
        let rows = try? TeamBlock.decode(offer.data["after"],month:offer.string("month"))
        return KXCard {
            VStack(alignment:.leading,spacing:10) {
                Text(offer.string("month")).font(.headline)
                Text(rows?.map(\.description).joined(separator:"\n") ?? "Не удалось прочитать предложение.").font(.caption)
                Text("Исходный график сохранится до подтверждения.").foregroundStyle(.secondary)
                HStack {
                    KXPrimaryButton(title:"Подтвердить",icon:"checkmark",disabled:rows == nil) { respond(offer,true) }
                    KXSecondaryButton(title:"Отклонить",icon:"xmark",destructive:true) { respond(offer,false) }
                }
            }
        }
    }
    private func description(_ encoded:String) -> String {
        let parts = encoded.split(separator:"|",maxSplits:4,omittingEmptySubsequences:false).map(String.init)
        guard parts.count == 5 else { return "Повреждённая строка заявки" }
        let main = parts[1] == "WORK" ? "\(TeamDate.clock(Int(parts[2]) ?? 0)) · \(parts[3]) кольца" : (labels[parts[1]] ?? parts[1])
        return [parts[0],main,parts[4]].filter { !$0.isEmpty }.joined(separator:" · ")
    }
    private func request(_ item:TeamEntry) -> some View {
        let status = item.string("status")
        let names = ["APPROVED":"Одобрена","ADJUSTED":"Есть изменения","REJECTED":"Отклонена","WITHDRAWN":"Отозвана"]
        let days = (item.data["days"] as? [String] ?? []).map(description)
        return KXCard {
            VStack(alignment:.leading,spacing:8) {
                Text(names[status] ?? "Ожидает решения").font(.headline)
                Text(days.joined(separator:"\n")).font(.subheadline)
                if !item.string("comment").isEmpty { Text(item.string("comment")).foregroundStyle(.secondary) }
                if status == "PENDING" {
                    KXSecondaryButton(title:"Отозвать запрос",icon:"arrow.uturn.backward",destructive:true,compact:true) {
                        perform {
                            try TeamCloud.require(profile.uid)
                            try await TeamCloud.capacity.collection("requests").document(item.id).updateData(["status":"WITHDRAWN"])
                        }
                    }
                }
            }
        }
    }
    @ViewBuilder private var notifications:some View {
        if !model.notices.isEmpty { Text("Уведомления").font(.headline) }
        ForEach(model.notices) { item in
            let seen = item.data["read"] as? Bool == true
            Button {
                perform {
                    try TeamCloud.require(profile.uid)
                    try await TeamCloud.capacity.collection("people").document(profile.uid).collection("notices").document(item.id).updateData(["read":true])
                    if let day = TeamDate.parse(item.string("month") + "-01") { date = day }
                }
            } label: { Label(item.string("title") + " · " + item.string("month"),systemImage:seen ? "envelope.open" : "envelope.badge.fill") }
                .buttonStyle(KXActionButtonStyle(tone:.secondary,compact:true))
        }
    }
    private func move(_ step:Int) { date = TeamDate.prague.date(byAdding:.month,value:step,to:date) ?? date }
    private func respond(_ offer:TeamEntry, _ accepted:Bool) {
        perform { try await model.respond(profile.uid,id:offer.id,accepted:accepted) }
    }
    private func perform(_ action:@escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true; model.error = ""; outcome = ""
        Task {
            defer { busy = false }
            do { try await action() } catch { model.error = error.localizedDescription }
        }
    }
}

private struct TeamContacts:View {
    let profile:UserProfile
    @ObservedObject var store:CapacityStore
    @Environment(\.dismiss) private var dismiss
    @State private var phone = ""
    @State private var mail = ""
    @State private var home = "LIBOC"
    @State private var message = ""
    @State private var busy = false
    var body:some View {
        NavigationStack {
            Form {
                TextField("+420",text:$phone).keyboardType(.phonePad)
                TextField("Email",text:$mail).keyboardType(.emailAddress).textInputAutocapitalization(.never).autocorrectionDisabled()
                if store.person.isEmpty { HomeWarehousePicker(home:$home) }
                KXErrorText(text:message)
                KXPrimaryButton(title:busy ? "Сохраняю…" : "Сохранить",icon:"checkmark",disabled:busy) {
                    busy = true
                    Task {
                        defer { busy = false }
                        do { try await store.contact(profile,phone:phone,mail:mail,home:home); dismiss() }
                        catch { message = error.localizedDescription }
                    }
                }
            }.navigationTitle("Контакты").navigationBarTitleDisplayMode(.inline).kxBackButton().kxKeyboardDismissal()
        }.onAppear {
            phone = store.person["phone"] as? String ?? ""
            mail = store.person["email"] as? String ?? ""
            home = store.home
        }
    }
}

private struct CoordinatorEntry: View {
    let profile:UserProfile
    @State var mail:String
    @State private var password = ""
    @State private var error = ""
    @State private var busy = false
    @Environment(\.openURL) private var openURL
    @Environment(\.dismiss) private var dismiss
    var body:some View {
        NavigationStack {
            Form {
                let linked = Auth.auth().currentUser?.providerData.contains { $0.providerID == "password" } ?? false
                if !linked {
                    Text("Создай вход для панели на компьютере. Твой профиль и календарь сохранятся.")
                    TextField("Email",text:$mail).keyboardType(.emailAddress).textInputAutocapitalization(.never)
                    SecureField("Пароль от 6 символов",text:$password).textContentType(.newPassword)
                }
                KXErrorText(text:error)
                KXPrimaryButton(title:linked ? "Открыть панель" : "Создать вход",icon:linked ? "arrow.up.right.square" : "person.badge.key",
                                disabled:busy || (!linked && password.count < 6)) {
                    busy = true
                    Task {
                        defer { busy = false }
                        do {
                            try TeamCloud.require(profile.uid)
                            if !linked, let user = Auth.auth().currentUser {
                                let credential = EmailAuthProvider.credential(withEmail:mail,password:password)
                                _ = try await user.link(with:credential)
                            }
                            openURL(TeamCloud.calendarURL); dismiss()
                        } catch { self.error = error.localizedDescription }
                    }
                }
            }.navigationTitle("Координатор").navigationBarTitleDisplayMode(.inline).kxBackButton().kxKeyboardDismissal()
        }
    }
}
