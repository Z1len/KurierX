import SwiftUI
import SwiftData

struct MoreView: View {
    let isOwner: Bool
    @Binding var position: Int?
    @EnvironmentObject private var session: SessionStore
    var body: some View {
        ScrollView {
            LazyVStack(spacing:9) {
                HStack {
                    Text("Ещё").font(.system(size:28,weight:.bold))
                    Spacer()
                    NavigationLink { SettingsView() } label: { Image(systemName:"gearshape.fill") }
                        .buttonStyle(KXIconButtonStyle()).accessibilityLabel("Настройки")
                        .accessibilityIdentifier("kx.more.settings")
                }.id(0)
                row(1,"Аккаунт","Профиль, лицензия и устройство","person.crop.circle.fill") { AccountView() }
                row(2,"Мой прогресс","Горилла, звания, гардероб и мемы","gift.fill") { KXProgressView() }
                row(3,"Мои месяцы","Итоги, награды и личные рекорды","calendar") { MonthlyArchiveView() }
                row(4,"Kurýrní portál","Сверка и график из Moje bloky","scope") { PortalImportView() }
                if session.isTrainer || isOwner {
                    row(5,"Школение","Školitel · ученики, инструкции и тест A2","shield.fill") { TrainingView() }
                }
                if isOwner {
                    row(6,"KurierX Control","Ключи, пользователи и блокировки","person.badge.key.fill") { OwnerControlView() }
                }
                Divider().padding(.vertical,4)
                row(7,"Закрытые трассы","Заказы, начисления и километраж","point.topleft.down.to.point.bottomright.curvepath") { ClosedTripsView() }
                row(8,"Метки адресов","Личные заметки и предупреждения курьеров","exclamationmark.triangle.fill") { AddressBookView() }
                row(9,"Клиенты","Все клиенты и история","person") { ClientsView() }
                row(10,"Смены","Все смены и их параметры","calendar") { ShiftsView() }
                row(11,"Бонусы и компенсации","Бонусы, компенсации и доплаты","gift.fill") { FinanceListView(filter:.positive) }
                row(12,"Штрафы","Просмотр и добавление штрафов","exclamationmark.triangle.fill") { FinanceListView(filter:.penalty) }
                row(13,"Сверка с Rohlík","Сравнение итогов, история и сканер","checkmark.rectangle.stack.fill") { PortalImportView() }
                row(14,"Авансы","Полученные авансы и возвраты","wallet.bifold.fill") { AdvancesView() }
                Divider().padding(.vertical,4)
                row(15,"Километраж","Маршруты и расстояния","speedometer") { KilometerOverviewView() }
                row(16,"Зарплата","Выплаты и сверка с фактом","banknote.fill") { SalaryView() }
                row(17,"Цели","Планирование и цели","target") { GoalsView() }
                row(18,"Авторасходы","Дизель, парковка и ремонт","fuelpump.fill") { AutoExpensesView() }
                row(19,"Импорт по фото","Трассы, заказники, статистика и финансы","photo.on.rectangle") { ScannerView() }
                Divider().padding(.vertical,4)
                row(20,"Резервные копии","Создание и восстановление данных","externaldrive.badge.icloud") { BackupView() }
                row(21,"Журнал","История действий в приложении","list.bullet.rectangle.fill") { AuditLogView() }
                row(22,"Корзина","Удалённые данные и восстановление","trash") { TrashView() }
                Divider().padding(.vertical,4)
                row(23,"Расширенный режим","PIN и биометрия","shield.fill") { DeveloperModeView() }
                row(24,"Настройки","Параметры приложения","gearshape.fill") { SettingsView() }
                row(25,"Как пользоваться","От начала смены до сверки","questionmark.circle") { TutorialView() }
            }.scrollTargetLayout().padding(16)
        }.scrollPosition(id:$position,anchor:.top).kxPageBackground().navigationBarHidden(true)
    }
    private func row<V:View>(_ id:Int,_ name:String,_ text:String,_ symbol:String,@ViewBuilder view:()->V) -> some View {
        NavigationLink(destination:view().toolbar(.visible,for:.navigationBar)) { KXSectionRow(title:name,subtitle:text,icon:symbol) }
            .buttonStyle(.plain).id(id)
    }
}

struct ShiftOptions: View {
    @AppStorage("kxSimple") private var simple = false
    @AppStorage("kxTripAutoNext") private var autoNext = true
    @AppStorage("kxTripArrival") private var arrival = false
    @AppStorage("kxReminders") private var reminders = false
    @AppStorage("kxHumor") private var humor = true
    @AppStorage("kxCrowd") private var crowd = true
    @AppStorage("kxMemeSound") private var memeSound = true
    @AppStorage("kxSplash") private var splash = true
    var body: some View {
        KXCard {
            VStack(alignment:.leading,spacing:12) {
                Text("Стиль учёта").font(.headline)
                Picker("Стиль учёта",selection:$simple) {
                    Text("Полный").tag(false)
                    Text("Упрощённый").tag(true)
                }.pickerStyle(.segmented)
                Text(simple ? "Со следующей смены достаточно считать историю заказов в конце дня." : "Очередь, рампа, трасса и возвращение на склад. Изменения действуют со следующей смены.").font(.caption).foregroundStyle(.secondary)
                Toggle("Напоминания о смене и очереди",isOn:$reminders)
                Toggle("Подсказка о возврате на склад",isOn:$arrival)
                if arrival { Toggle("Следующий клиент по GPS",isOn:$autoNext) }
                TripNavigationPicker()
                Divider()
                Toggle("Юмор",isOn:$humor)
                if humor {
                    Toggle("Звук мемов",isOn:$memeSound)
                    Toggle("Звук толпы при рекорде",isOn:$crowd)
                }
                Toggle("Заставка при запуске",isOn:$splash)
                NavigationLink { TutorialView() } label: {
                    KXSectionRow(title: "Как пользоваться", subtitle: "От начала смены до сверки", icon: "questionmark.circle")
                }.buttonStyle(.plain)
            }
        }
    }
}

struct KXRate: Codable {
    let from: Date, weekday: Int64, weekend: Int64, region: Int64
    static let key = "kxRateHistory"
    private static var list: [KXRate] {
        let data = UserDefaults.standard.data(forKey:key) ?? Data()
        return (try? JSONDecoder().decode([KXRate].self,from:data)) ?? []
    }
    static func at(_ date:Date) -> KXRate {
        list.last { $0.from <= date } ?? KXRate(from:.distantPast,weekday:EarningsCalculator.weekdayRate,weekend:EarningsCalculator.weekendRate,region:EarningsCalculator.regionBonus)
    }
    static func save(_ weekday:Double,_ weekend:Double,_ region:Double) {
        let first = Date.now.startOfDay
        var rows = list.filter { $0.from < first }
        if rows.isEmpty { rows = [at(.distantPast)] }
        rows.append(KXRate(from:first,weekday:Int64((weekday*100).rounded()),weekend:Int64((weekend*100).rounded()),region:Int64((region*100).rounded())))
        if let data = try? JSONEncoder().encode(rows) { UserDefaults.standard.set(data,forKey:key) }
    }
}

struct TutorialView: View {
    @Environment(\.dismiss) private var dismiss
    var firstLaunch = false
    private let steps = [
        ("Начни смену","В шапке открой календарь и проверь план. Нажми «Встать во фронту», выбери склад и укажи количество колец.","calendar"),
        ("Задай норму трассы","После вызова нажми «Упала рампа», затем «Сканировать заказы». Укажи число заказов и километры, подтверди норму и открой сканер списка.","number.square"),
        ("Сканируй карточки","Держи в кадре карточку клиента целиком: имя, адрес, ташки и чаевые. Внизу видны последние четыре заказа. Повторный кадр не должен увеличивать счётчик.","viewfinder"),
        ("Проверь трассу","Открой список адресов, проверь дубли и метки, расставь остановки. Старт трассы фиксирует время выезда.","point.topleft.down.to.point.bottomright.curvepath"),
        ("Выполни трассу","Открой навигацию из карточки клиента. Незакрытая трасса остаётся во вкладке «Трасса». Факт выполнения заказов проверяется по истории рабочего телефона.","location.fill"),
        ("Сверь историю","После возвращения на склад нажми «Сверить», затем «Сканировать историю». Сверка сопоставляет историю с уже сохранёнными заказами трассы. Проверь расхождения и удали ошибочные записи перед закрытием.","checkmark.circle.fill"),
        ("Работа с историей","Для упрощённого учёта включи этот режим в настройках до начала смены. В конце дня считай Historie zakázek и проверь разбиение по трассам.","clock.arrow.circlepath"),
        ("Сверка с порталом","В «Ещё» выбери Kurýrní portál и загрузи снимки экрана. В версии Portal можно начать системную трансляцию. Заверши её сразу после просмотра нужных страниц и проверь импорт.","rectangle.inset.filled.and.person.filled"),
        ("Закрытие и расчёт","Нажми «Закрыть смену». Когда план не выполнен, укажи причину. Отчёты учитывают закрытые трассы, доплаты, штрафы и авансы.","chart.bar.fill")
    ]
    var body: some View {
        ScrollView {
            VStack(spacing:12) {
                KXArtwork(name:"kx_van").scaledToFit().clipShape(RoundedRectangle(cornerRadius:18))
                    .aspectRatio(16.0/7.0,contentMode:.fit)
                ForEach(steps.indices,id:\.self) { i in
                    KXCard {
                        VStack(alignment:.leading,spacing:8) {
                            Label("\(i+1). "+steps[i].0,systemImage:steps[i].2).font(.headline).foregroundStyle(Color.kxGreen)
                            Text(steps[i].1).font(.subheadline).fixedSize(horizontal:false,vertical:true)
                        }
                    }
                }
            }.padding(16)
        }.navigationTitle("Как пользоваться").navigationBarTitleDisplayMode(.inline).kxPageBackground()
            .kxBackButton()
            .safeAreaInset(edge:.bottom,spacing:0) {
                if firstLaunch {
                    KXPrimaryButton(title:"Понятно, начать работу",icon:"checkmark") { dismiss() }
                        .padding(16).background(Color.kxBackground)
                }
            }
    }
}
