import SwiftUI
import SwiftData
import UserNotifications

struct MainShell: View {
    let isOwner: Bool
    @Environment(\.modelContext) private var context
    @Environment(\.scenePhase) private var phase
    @Environment(\.kxLaunchFinished) private var launchFinished
    @State private var tab = 0
    @State private var morePosition: Int?
    @State private var guide = false
    @AppStorage("kxGuideSeen") private var seen = false
    @Query(sort: \Route.date, order: .reverse) private var routes: [Route]
    @Query private var shifts: [Shift]
    @Query private var plans: [CalendarPlan]
    @AppStorage("kxReminders") private var notify = false
    private var draft: Route? {
        guard let shift = shifts.first(where: { $0.deletedAt == nil && $0.status == .active }) else { return nil }
        return routes.first { $0.shiftID == shift.id && $0.deletedAt == nil && !$0.confirmed }
    }
    private let tabs = [("Смена","square.grid.2x2.fill"),("Трасса","point.topleft.down.to.point.bottomright.curvepath"),("FuelFinder","fuelpump.fill"),("Отчёты","chart.bar.fill"),("Ещё","ellipsis")]
    var body: some View {
        VStack(spacing: 0) {
            Group {
                switch tab {
                case 0: NavigationStack { ShiftHome(openTrip: { tab = 1 }, fuel: { tab = 2 }) }
                case 1: NavigationStack {
                    if let draft {
                        if draft.startedAt == nil { LiveScanView(route: draft, onBack: { tab = 0 }).id(draft.id) }
                        else { LiveTripView(route: draft, onBack: { tab = 0 }).id(draft.id) }
                    }
                    else { LiveScanView(onBack: { tab = 0 }) }
                }
                case 2: NavigationStack { FuelFinderView() }
                case 3: NavigationStack { StatisticsView() }
                default: NavigationStack { MoreView(isOwner: isOwner, position: $morePosition) }
                }
            }.frame(maxWidth: .infinity, maxHeight: .infinity)
            HStack(spacing: 0) {
                ForEach(tabs.indices, id: \.self) { i in
                    Button { KXKeyboard.dismiss(); tab = i } label: {
                        VStack(spacing: 4) {
                            Capsule().frame(width: 32, height: 3).opacity(tab == i ? 1 : 0).padding(.bottom,5)
                            Image(systemName: tabs[i].1).font(.system(size: 21,weight:.semibold)).frame(height:25)
                            Text(tabs[i].0).font(.system(size: 10,weight: tab == i ? .bold : .medium))
                                .lineLimit(1).minimumScaleFactor(0.75)
                        }
                        .frame(maxWidth:.infinity).padding(.bottom,6).contentShape(Rectangle())
                        .foregroundStyle(tab == i ? Color.kxGreen : Color(red:0.65,green:0.69,blue:0.75))
                    }.buttonStyle(.plain).accessibilityAddTraits(tab == i ? .isSelected : [])
                }
            }.background(Color(red:0.063, green:0.075, blue:0.094).ignoresSafeArea(edges:.bottom))
        }
        .background(Color.kxBackground.ignoresSafeArea())
        .onAppear {
            DataIntegrityService.repairSoftDeleteCascades(in: context)
        }
        .onChange(of:launchFinished,initial:true) { _, finished in
            if finished && !seen { guide = true }
        }
        .fullScreenCover(isPresented: $guide) {
            NavigationStack { TutorialView(firstLaunch:true) }
                .preferredColorScheme(.dark)
                .tint(.kxGreen)
                .onAppear { seen = true }
        }
        .onChange(of: phase) { _, value in
            if value == .background { try? context.save() }
        }
        .task { await KXAutoBackup.daily(context) }
        .task(id: notificationKey) {
            await ShiftNotifications.update(notify, plans: plans, shifts: shifts)
        }
    }
    private var notificationKey: String {
        String(notify) + plans.map { "\($0.date.timeIntervalSince1970):\($0.startMinutes):\($0.deletedAt == nil)" }.joined()
        + shifts.filter { $0.status == .active }.map { "\($0.queuedAt?.timeIntervalSince1970 ?? 0):\($0.rampAt == nil)" }.joined()
    }
}

enum ShiftNotifications {
    @MainActor static func update(_ enabled: Bool, plans: [CalendarPlan], shifts: [Shift]) async {
        let center = UNUserNotificationCenter.current()
        let existing = await center.pendingNotificationRequests()
        guard !Task.isCancelled else { return }
        center.removePendingNotificationRequests(withIdentifiers: existing.map(\.identifier).filter { $0.hasPrefix("kx.shift.") })
        guard enabled, (try? await center.requestAuthorization(options: [.alert,.sound])) == true else { return }
        func add(_ id: String, _ date: Date, _ message: String) async {
            let when = date.timeIntervalSinceNow
            guard !Task.isCancelled, when > 1 else { return }
            let content = UNMutableNotificationContent()
            content.title = "KurierX"; content.body = message; content.sound = .default
            let trigger = UNTimeIntervalNotificationTrigger(timeInterval: when, repeats: false)
            try? await center.add(UNNotificationRequest(identifier: "kx.shift."+id, content:content, trigger:trigger))
        }
        for shift in shifts where shift.status == .active && shift.deletedAt == nil && shift.rampAt == nil {
            if let queued = shift.queuedAt { await add("queue",queued.addingTimeInterval(3600),"Час в очереди. Проверь рампу.") }
        }
        for plan in plans.filter({ $0.deletedAt == nil && $0.date >= Date.now.startOfDay }).sorted(by: { $0.date < $1.date }).prefix(48) {
            if let start = Calendar.current.date(byAdding:.minute,value:plan.startMinutes,to:plan.date.startOfDay) {
                await add(plan.id.uuidString,start.addingTimeInterval(-3600),"Через час смена в \(plan.warehouse.rawValue) · \(plan.plannedRings) кол.")
            }
        }
    }
}

struct ShiftHome: View {
    let openTrip: () -> Void
    let fuel: () -> Void
    @Environment(\.modelContext) private var context
    @Query(sort: \Shift.date, order: .reverse) private var shifts: [Shift]
    @Query(sort: \Route.sequence) private var routes: [Route]
    @Query private var customers: [Customer]
    @Query private var goals: [Goal]
    @Query(sort: \CalendarPlan.startMinutes) private var plans: [CalendarPlan]
    @AppStorage("kxDefaultWarehouse") private var warehouse = Warehouse.liboc.rawValue
    @AppStorage("kxSimple") private var simple = false
    @State private var start = false
    @State private var close = false
    @State private var edit = false
    @State private var confirmRemove = false
    @State private var error = ""
    @State private var summaryRouteID: UUID?
    @State private var captureSummary: KXScanDraftFiles.Summary?
    @State private var captureSummaryFailed = false
    private var active: Shift? { shifts.first { $0.status == .active && $0.deletedAt == nil } }
    private var today: Shift? { active ?? shifts.first { $0.date.sameDay(as: .now) && $0.deletedAt == nil } }
    private var plan: [CalendarPlan] { plans.filter { $0.deletedAt == nil && $0.date.sameDay(as: .now) } }
    private var trips: [Route] { routes.filter { $0.shiftID == today?.id && $0.deletedAt == nil } }
    private var closed: [Route] { trips.filter(\.confirmed) }
    private var draft: Route? { trips.first { !$0.confirmed } }
    private var done: Int { closed.reduce(0) { $0 + $1.type.rings } }
    private var total: Int { today?.plannedRings ?? plan.reduce(0) { $0 + $1.plannedRings } }
    private var monthOrders: Int { routes.filter { $0.deletedAt == nil && $0.confirmed && $0.date.monthKey == Date.now.monthKey }.reduce(0) { $0 + $1.factualOrders } }

    var body: some View {
        ScrollView {
            VStack(alignment:.leading,spacing:12) {
                header
                if let shift = active {
                    stage(shift)
                    if let draft { routePlan(draft) }
                } else {
                    KXPrimaryButton(title: simple ? "Начать упрощённую смену" : "Встать во фронту", icon:"play.fill") { start = true }
                    if let previous = shifts.first(where: { $0.status != .active && $0.endedAt != nil && $0.deletedAt == nil }) {
                        NavigationLink { ShiftsView() } label: {
                            KXSectionRow(title:"Итоги прошлой смены",subtitle:KXFormat.shortDate(previous.date)+" · "+KXFormat.duration(previous.durationMinutes), icon:"clock.arrow.circlepath")
                        }.buttonStyle(.plain)
                    }
                }
                if !error.isEmpty { KXErrorText(text: error) }
                PortalComparisonCard()
                if let goal = goals.first(where: { $0.deletedAt == nil && $0.month == Date.now.monthKey && $0.targetOrders > 0 }) {
                    GoalProgressCard(completed: monthOrders, target: goal.targetOrders)
                }
                NavigationLink { ClosedTripsView(shiftID: today?.id) } label: { rings }.buttonStyle(.plain)
                Text("Быстрый доступ").font(.title3.bold())
                HStack(spacing:10) {
                    Button(action:fuel) { quick("FuelFinder","Поиск АЗС","fuelpump.fill") }
                    NavigationLink { AddressBookView() } label: { quick("Адреса","Метки курьеров","point.topleft.down.to.point.bottomright.curvepath") }
                }.buttonStyle(.plain)
                if let shift = active {
                    KXCard {
                        VStack(alignment:.leading,spacing:12) {
                            HStack {
                                Text("Смена активна").font(.title3.bold())
                                Spacer()
                                Button { edit = true } label: { Label("\(shift.plannedRings) кол.", systemImage: "pencil") }
                                    .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true, fullWidth: false))
                            }
                            if draft != nil { Text("Сначала заверши открытую трассу.").foregroundStyle(.secondary) }
                            KXPrimaryButton(title: "Закрыть смену", icon: "stop.fill", disabled: draft != nil) { close = true }
                        }
                    }
                }
            }.padding(.horizontal,16).padding(.vertical,14)
        }.kxPageBackground().navigationBarHidden(true)
        .sheet(isPresented:$start) { StartShiftSheet() }
        .sheet(isPresented:$close) { if let active { CloseShiftSheet(shift:active,routes:closed) } }
        .sheet(isPresented:$edit) { if let active { StageEditor(shift:active) } }
        .confirmationDialog("Убрать незавершённую трассу в корзину?", isPresented:$confirmRemove,titleVisibility:.visible) {
            Button("Убрать в корзину",role:.destructive) {
                if let draft {
                    DataIntegrityService.softDeleteRoute(draft,customers:customers)
                    audit(context,action:"delete",entityType:"route",entityID:draft.id.uuidString,details:"Снят незавершённый маршрут")
                    save()
                }
            }
        }
        .task(id: draft?.id) {
            captureSummary = nil
            captureSummaryFailed = false
            summaryRouteID = draft?.id
            guard let draft else { return }
            let routeID = draft.id
            let shiftID = draft.shiftID
            do {
                let summary = try await Task.detached(priority: .userInitiated) {
                    try KXScanDraftFiles.summary(shiftID: shiftID, routeID: routeID)
                }.value
                guard !Task.isCancelled, self.draft?.id == routeID else { return }
                captureSummary = summary
            } catch {
                guard !Task.isCancelled, self.draft?.id == routeID else { return }
                captureSummaryFailed = true
            }
        }
        .task(id: active?.queuedAt) {
            guard let shift = active, let time = shift.queuedAt else { return }
            let delay = max(0,3600 + time.timeIntervalSinceNow)
            try? await Task.sleep(for:.seconds(delay))
            guard !Task.isCancelled, shift.rampAt == nil, shift.status == .active, shift.queuedAt == time, draft == nil else { return }
            KXReaction.queue(shift, time:time)
        }
    }
    private var header: some View {
        VStack(spacing:6) {
            HStack {
                KXBrand()
                Spacer()
                Text(Date.now.formatted(.dateTime.weekday(.abbreviated).day().month(.wide).locale(Locale(identifier:"ru_RU"))))
                    .font(.subheadline).foregroundStyle(.secondary)
                NavigationLink { CalendarViewKX() } label: {
                    Image(systemName:"calendar")
                }.buttonStyle(KXIconButtonStyle()).accessibilityLabel("Календарь смен")
            }
            HStack {
                Text(active == nil ? "Моя смена" : draft == nil ? "Смена идёт" : "Трасса открыта")
                    .font(.system(size:26,weight:.bold)).minimumScaleFactor(0.8).lineLimit(1)
                Spacer()
                NavigationLink { PortalImportView() } label: {
                    Label("Сверка Rohlík", systemImage: "checkmark.rectangle")
                }.buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true, fullWidth: false))
            }
            Color.kxBackground.aspectRatio(2.45,contentMode:.fit)
                .overlay { KXArtwork(name:"kx_van").scaledToFill() }.clipped()
                .overlay { LinearGradient(colors:[.kxBackground, .kxBackground.opacity(0.55),.clear,.clear],startPoint:.leading,endPoint:.trailing) }
                .overlay(alignment:.leading) {
                    VStack(alignment:.leading,spacing:2) {
                        Text("НАЧАЛО СМЕНЫ").font(.caption2.weight(.semibold)).foregroundStyle(.secondary)
                        Text(active?.startedAt.map { KXFormat.time($0) } ?? plan.first.map { KXFormat.minutesToTime($0.startMinutes) } ?? "—")
                            .font(.system(size:40,weight:.black)).monospacedDigit()
                        Text(active?.warehouse.rawValue ?? plan.first?.warehouse.rawValue ?? warehouse)
                            .font(.subheadline).lineLimit(2).frame(maxWidth:150,alignment:.leading)
                    }.padding(.leading,4)
                }
        }
    }
    @ViewBuilder private func stage(_ shift: Shift) -> some View {
        if shift.simple {
            if draft == nil {
                KXCard {
                    VStack(alignment:.leading,spacing:12) {
                        Text("Упрощённая смена").font(.headline)
                        if closed.isEmpty { KXPrimaryButton(title:"Считать историю за день",action:openTrip) }
                        else { NavigationLink { ClosedTripsView(shiftID: today?.id) } label: {
                            KXSectionRow(title: "История подтверждена", subtitle: "Открыть закрытые трассы", icon: "checkmark.circle.fill")
                        }.buttonStyle(.plain) }
                    }
                }
            }
        } else if draft?.startedAt == nil {
            KXCard {
                VStack(alignment:.leading,spacing:12) {
                    if let date = shift.rampAt ?? shift.queuedAt {
                        HStack {
                            Text((shift.rampAt == nil ? "В очереди с " : "Погрузка с ") + KXFormat.time(date)).font(.headline)
                            Spacer()
                            Text(date,style:.timer).monospacedDigit().foregroundStyle(Color.kxGreen).fixedSize()
                        }
                    }
                    if shift.queuedAt == nil {
                        KXPrimaryButton(title:"Встать во фронту") { shift.queuedAt = .now; save() }
                    } else if shift.rampAt == nil {
                        KXPrimaryButton(title:"Упала рампа") { shift.rampAt = .now; save() }
                    } else if let draft {
                        NavigationLink { LiveScanView(route:draft, onStarted:openTrip) } label: {
                            Label("К списку заказов", systemImage: "list.bullet")
                        }.buttonStyle(KXActionButtonStyle())
                    } else {
                        KXPrimaryButton(title:"Сканировать заказы",icon:"viewfinder", action:openTrip)
                    }
                    HStack(spacing: 10) {
                        KXSecondaryButton(title: "Исправить время", icon: "clock", compact: true) { edit = true }
                        if !closed.isEmpty {
                            NavigationLink { ClosedTripsView(shiftID: today?.id) } label: {
                                Label("Прошлая трасса", systemImage: "clock.arrow.circlepath")
                            }.buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true))
                        }
                    }
                }
            }
        }
    }
    private func routePlan(_ route: Route) -> some View {
        let savedCount = customers.lazy.filter { $0.routeID == route.id && $0.deletedAt == nil }.count
        let pending = summaryRouteID == route.id ? captureSummary?.newCount : nil
        let count = route.startedAt != nil ? String(savedCount) : pending.map { String(savedCount + $0) } ?? "…"
        let distance = route.distanceKm.map { KXFormat.number($0) + " км" } ?? "—"
        return KXCard {
            VStack(alignment:.leading,spacing:12) {
                HStack {
                    Text("План трассы").font(.headline)
                    Spacer()
                    Text("\(count) / \(route.factualOrders)")
                        .font(.headline).monospacedDigit().foregroundStyle(Color.kxGreen)
                }
                Text("Километраж · " + distance).font(.subheadline).foregroundStyle(.secondary)
                if route.startedAt == nil && captureSummaryFailed {
                    Text("Не удалось прочитать черновик списка. Открой список клиентов для проверки.")
                        .font(.footnote).foregroundStyle(.orange)
                }
                if route.startedAt != nil {
                    Text("Трасса в пути").font(.subheadline).foregroundStyle(.secondary)
                }
                KXPrimaryButton(title:"Вернуться к незаконченной трассе",action:openTrip)
                HStack(spacing: 10) {
                    NavigationLink { LiveScanView(route:route, onStarted:openTrip) } label: {
                        Label("К списку клиентов", systemImage: "list.bullet")
                    }.buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true))
                    KXSecondaryButton(title: "Удалить трассу", icon: "trash", destructive: true, compact: true) { confirmRemove = true }
                }
            }
        }
    }
    private var rings: some View {
        let closedRoutes = closed
        let byRoute = closedRoutes.isEmpty ? [:] : Dictionary(grouping: customers, by: { $0.routeID })
        let money = closedRoutes.map { EarningsCalculator.route($0,customers:byRoute[$0.id] ?? []) }
        let km = closedRoutes.reduce(0.0) { $0 + ($1.distanceKm ?? 0) }
        return KXCard {
            VStack(spacing:13) {
                HStack { Text("Кольца за смену"); Spacer(); Text("\(done) / \(total)") }.font(.headline)
                HStack(spacing:4) {
                    ForEach(0..<min(30,max(1,max(total,done))),id:\.self) { n in
                        Capsule().fill(n < done ? Color.kxGreen : Color.white.opacity(0.15)).frame(height:6)
                    }
                }
                HStack(spacing:6) {
                    metric(KXFormat.money(money.reduce(Int64(0)) { $0+$1.gross }),"Начислено")
                    metric(String(closedRoutes.reduce(0) { $0+$1.factualOrders }),"Заказов")
                    metric(KXFormat.money(money.reduce(Int64(0)) { $0+$1.tips }),"Чаевые")
                    if km > 0 { metric(KXFormat.number(km),"км") }
                }
            }
        }
    }
    private func metric(_ value:String,_ title:String) -> some View {
        VStack(alignment:.leading,spacing:4) {
            Text(value).font(.headline).lineLimit(1).minimumScaleFactor(0.65)
            Text(title).font(.caption).foregroundStyle(.secondary)
        }.frame(maxWidth:.infinity,alignment:.leading)
    }
    private func quick(_ title:String,_ detail:String,_ symbol:String) -> some View {
        KXCard {
            VStack(alignment:.leading,spacing:4) {
                HStack { Image(systemName:symbol).foregroundStyle(Color.kxGreen); Spacer(); Image(systemName:"arrow.up.right").font(.caption).foregroundStyle(.secondary) }.padding(.bottom,8)
                Text(title).font(.headline)
                Text(detail).font(.caption).foregroundStyle(.secondary)
            }
        }
    }
    private func save() {
        do { try context.save(); error = "" } catch { context.rollback(); self.error = error.localizedDescription }
    }
}

struct StageEditor: View {
    let shift: Shift
    @State private var plan = 4
    @State private var queue = Date.now
    @State private var ramp = Date.now
    @State private var notice = ""
    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var context
    var body: some View {
        NavigationStack {
            Form {
                Stepper("План · \(plan) кол.",value:$plan,in:1...20)
                if shift.queuedAt != nil { DatePicker("Очередь",selection:$queue,displayedComponents:[.date,.hourAndMinute]) }
                if shift.rampAt != nil { DatePicker("Рампа",selection:$ramp,displayedComponents:[.date,.hourAndMinute]) }
                KXErrorText(text:notice)
            }.scrollContentBackground(.hidden).kxPageBackground()
                .navigationTitle("Этапы смены").navigationBarTitleDisplayMode(.inline).kxBackButton()
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    KXPrimaryButton(title: "Сохранить", icon: "checkmark", action: saveStage)
                        .padding(16).background(Color.kxBackground)
                }
                .onAppear { plan = shift.plannedRings; queue = shift.queuedAt ?? .now; ramp = shift.rampAt ?? .now }
        }.presentationDetents([.medium,.large])
    }

    private func saveStage() {
        if shift.queuedAt != nil && (queue < (shift.startedAt ?? shift.date).addingTimeInterval(-60) || queue > Date.now || (shift.rampAt != nil && (ramp < queue || ramp > Date.now))) {
            notice = "Проверь порядок отметок в пределах смены."; return
        }
        shift.plannedRings = plan
        if shift.queuedAt != nil { shift.queuedAt = queue }
        if shift.rampAt != nil { shift.rampAt = ramp }
        do { try context.save(); dismiss() } catch { notice = error.localizedDescription }
    }
}

