import SwiftData
import SwiftUI

struct KXBlockedView: View {
    @EnvironmentObject private var session: SessionStore
    let title: String, message: String, icon: String
    var body: some View {
        VStack(spacing:18) {
            Image(systemName:icon).font(.system(size:58)).foregroundStyle(Color.kxGreen)
            Text(title).font(.title.bold())
            Text(message).multilineTextAlignment(.center).foregroundStyle(.secondary)
            Text("KX-" + SessionStore.deviceID().prefix(8).uppercased()).textSelection(.enabled)
            if !session.isLocal {
                KXPrimaryButton(title:"Повторить",icon:"arrow.clockwise") { session.refresh() }
            }
        }.padding(28)
    }
}

struct ActivationView: View {
    @EnvironmentObject private var session: SessionStore
    @State private var first = ""
    @State private var last = ""
    @State private var id = ""
    @State private var phone = ""
    @State private var email = ""
    @State private var home = "LIBOC"
    @Environment(\.modelContext) private var context
    @State private var workSync = false
    @State private var key = ""
    @State private var ownerEmail = ""
    @State private var password = ""
    @State private var error = ""
    @State private var next = false
    @State private var owner = false
    @State private var busy = false
    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing:18) {
                    KXBrand().frame(maxWidth:240).padding(.top,40)
                    if session.ownerOnly || owner {
                        KXCard {
                            VStack(spacing:12) {
                                Text("Вход владельца").font(.title3.bold())
                                KXInput(title:"Email",text:$ownerEmail,keyboard:.emailAddress,capitalization:.never)
                                    .textContentType(.username).autocorrectionDisabled()
                                SecureField("Пароль",text:$password).textContentType(.password).padding()
                                    .background(.black.opacity(0.5),in:RoundedRectangle(cornerRadius:12))
                                KXPrimaryButton(title:"Войти",disabled:ownerEmail.isEmpty || password.isEmpty) { submit(true) }
                                if !session.ownerOnly {
                                    KXSecondaryButton(title:"Назад",icon:"arrow.left") { owner = false; error = ""; password = "" }
                                }
                            }
                        }
                    } else if session.mayActivate {
                        KXCard {
                            VStack(spacing:12) {
                                if next {
                                    Text("Ключ доступа").font(.title3.bold())
                                    Text("\(first) \(last) · #\(id)").font(.headline)
                                    Text(UIDevice.current.model).foregroundStyle(.secondary)
                                    KXInput(title:"KX-XXXX-XXXX-XXXX",text:$key,capitalization:.characters).autocorrectionDisabled()
                                    Toggle("Синхронизация рабочих данных",isOn:$workSync)
                                    Text("Владелец увидит блоки календаря и сводки закрытых трасс с этого телефона, включая время, число заказов и пакетов, чаевые. Имена, адреса и заметки клиентов остаются на iPhone. Настройку можно изменить в аккаунте.").font(.caption).foregroundStyle(.secondary)
                                    KXPrimaryButton(title:"Активировать KurierX",disabled:key.isEmpty) { submit(false) }
                                    KXSecondaryButton(title:"Изменить данные",icon:"pencil") { next = false; error = "" }
                                } else {
                                    Text("Регистрация устройства").font(.title3.bold())
                                    KXInput(title:"Имя латиницей",text:$first,capitalization:.words)
                                    KXInput(title:"Фамилия латиницей",text:$last,capitalization:.words)
                                    KXInput(title:"Код курьера",text:$id,capitalization:.never)
                                    KXInput(title:"+420 123 456 789",text:$phone,keyboard:.phonePad)
                                    KXInput(title:"Email",text:$email,keyboard:.emailAddress,capitalization:.never)
                                    HomeWarehousePicker(home:$home)
                                    KXPrimaryButton(title:"Продолжить") { validate() }
                                }
                            }.autocorrectionDisabled()
                        }
                        if session.ownerConfigured {
                            KXSecondaryButton(title:"Вход владельца",icon:"person.badge.key") { owner = true; error = "" }
                        }
                    }
                    if !session.warning.isEmpty {
                        KXErrorText(text:session.warning)
                        Text("KX-" + SessionStore.deviceID().prefix(8).uppercased()).textSelection(.enabled)
                        KXSecondaryButton(title:"Повторить",icon:"arrow.clockwise") { session.refresh() }
                    }
                    KXErrorText(text:error)
                    if busy { ProgressView() }
                    Link(destination:TeamCloud.calendarURL) {
                        Label("Планирование и демо",systemImage:"arrow.up.right.square")
                    }.buttonStyle(KXActionButtonStyle(tone:.secondary,compact:true))
                }.padding(18).disabled(busy)
            }.kxPageBackground().scrollDismissesKeyboard(.interactively).toolbar { KeyboardDoneToolbar() }
        }
    }
    private func validate() {
        first = first.trimmingCharacters(in:.whitespacesAndNewlines)
        last = last.trimmingCharacters(in:.whitespacesAndNewlines)
        id = id.trimmingCharacters(in:.whitespacesAndNewlines)
        guard first.range(of:"^[A-Za-z][A-Za-z '-]{1,39}$",options:.regularExpression) != nil,
              last.range(of:"^[A-Za-z][A-Za-z '-]{1,49}$",options:.regularExpression) != nil,
              id.range(of:"^[A-Za-z0-9_-]{2,30}$",options:.regularExpression) != nil else {
            error = "Проверь код курьера, имя и фамилию латиницей."; return
        }
        do { _ = try TeamCloud.contact(phone,email); self.error = ""
            let routes = try context.fetchCount(FetchDescriptor<Route>())
            let plans = try context.fetchCount(FetchDescriptor<CalendarPlan>())
            workSync = routes == 0 && plans == 0
            next = true }
        catch { self.error = error.localizedDescription }
    }
    private func submit(_ asOwner:Bool) {
        busy = true
        error = ""
        Task {
            defer { busy = false }
            do {
                if asOwner { try await session.ownerLogin(email:ownerEmail.trimmingCharacters(in:.whitespaces),password:password) }
                else { try await session.activate(first:first,last:last,id:id,key:key,phone:phone,email:email,home:home,workSync:workSync) }
            } catch { self.error = error.localizedDescription }
        }
    }
}

struct HomeWarehousePicker: View {
    @Binding var home: String
    var body: some View {
        Picker("Основной склад",selection:$home) {
            ForEach(TeamCloud.warehouses.keys.sorted(),id:\.self) { code in
                Text(TeamCloud.warehouses[code]?.rawValue ?? code).tag(code)
            }
        }.pickerStyle(.menu)
    }
}
