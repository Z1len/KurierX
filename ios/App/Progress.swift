import SwiftUI
import SwiftData

private struct KXProgress {
    var scores: [String:Int] = [:]
    var total:Int { scores["TOTAL"] ?? 0 }
    var monthly = 0
    var rank:Int? { KXCatalog.ranks.lastIndex { $0.0 <= total } }
    var level:Int { min(22,max(1,monthly / 50)) }
    init(shifts:[Shift],routes:[Route],customers:[Customer],marks:[AddressMark],baseline:Int) {
        let active = Set(shifts.filter { $0.deletedAt == nil }.map(\.id))
        let completed = Set(shifts.filter { $0.status == .complete || $0.status == .partial }.map(\.id))
        let rows = routes.filter { $0.confirmed && $0.deletedAt == nil && active.contains($0.shiftID) && $0.factualOrders > 0 }
        let ids = Set(rows.map(\.id))
        scores["TOTAL"] = max(0,baseline) + rows.reduce(0) { $0+$1.factualOrders }
        scores["SHIFTS"] = completed.intersection(Set(rows.map(\.shiftID))).count
        scores["OT"] = rows.filter { $0.type == .ot }.count
        scores["REGION"] = rows.filter { $0.type == .region }.count
        scores["BOTH"] = min(scores["OT"] ?? 0,scores["REGION"] ?? 0)
        scores["DISTANCE"] = Int(min(1e8,max(0,rows.reduce(0.0) { $0+($1.distanceKm ?? 0) })))
        let key = Date.now.monthKey
        monthly = rows.filter { $0.date.monthKey == key }.reduce(0) { $0+$1.factualOrders }
        var visits:[String:Int] = [:], tips = Set<Date>(), tagged = Set<String>()
        let scope = AddressMark.scope
        let tags = Dictionary(grouping:marks.filter { $0.key.hasPrefix(scope) },by:{AddressMark.canonical($0.address)})
        for c in customers where c.deletedAt == nil && !c.cancelled && c.routeID.map(ids.contains) == true {
            scores["BAGS",default:0] += max(0,c.bags)
            if c.tipValue > 0 { scores["TIPPED",default:0] += 1; tips.insert(c.date.startOfDay) }
            let name = AddressMark.canonical(c.address)
            guard !name.isEmpty else { continue }
            visits[name,default:0] += 1
            if let mark = tags[name]?.first, !mark.labels.isEmpty {
                tagged.insert(name)
                if mark.flags.contains(.noLift) { scores["STAIRS",default:0] += 1 }
            }
        }
        scores["MARKED"] = tagged.count
        scores["TIPDAYS"] = tips.count
        scores["REPEAT"] = visits.values.max() ?? 0
    }
}

struct KXProgressView: View {
    @Environment(\.dismiss) private var dismiss
    @Query private var routes:[Route]
    @Query private var customers:[Customer]
    @Query private var shifts:[Shift]
    @Query private var marks:[AddressMark]
    @Query private var prefs:[AppPreference]
    @State private var category = 0
    @State private var section = 0
    @State private var preview:Int?
    @State private var worn = Set<Int>()
    @State private var unlocked = Set<Int>()
    @State private var action = false
    @State private var history = KXMoment.history
    @AppStorage("kxHumor") private var humor = true
    @AppStorage("kxProfileSound") private var sound = true
    @AppStorage("kxMemeSound") private var memeSound = true
    private var storage:String { "kxWardrobe." + AddressMark.scope }

    var body: some View {
        let base = Int(prefs.first { $0.key == "ordersBaseline" }?.value ?? "") ?? 0
        let state = KXProgress(shifts:shifts,routes:routes,customers:customers,marks:marks,baseline:base)
        VStack(spacing:0) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 7) {
                    ForEach(Array(["Горилла", "Гардероб", "Звания", "Мемы"].enumerated()), id: \.offset) { index, title in
                        KXChip(title: title, selected: section == index) { section = index }
                    }
                }.padding(.horizontal,16)
            }.padding(.vertical,12)

            ScrollView {
                LazyVStack(alignment:.leading,spacing:14) {
                    switch section {
                    case 1:
                        wardrobe(state)
                    case 2:
                        achievements(state)
                        ranks(state)
                    case 3:
                        moments
                    default:
                        avatar(state)
                        Button { section = 2 } label: { achievements(state) }.buttonStyle(.plain)
                            .accessibilityHint("Открыть все звания")
                        Button { section = 1 } label: {
                            KXSectionRow(title:"Гардероб",subtitle:"Открыто \(unlocked.count) из \(KXCatalog.gifts.count) · надето \(worn.count)",icon:"tshirt.fill")
                        }
                        .buttonStyle(.plain)
                    }
                }.padding(.horizontal,16).padding(.bottom,16)
            }.id(section)
        }.kxPageBackground().navigationTitle("Мой прогресс").navigationBarTitleDisplayMode(.inline)
        .kxBackButton {
            if section == 0 { dismiss() }
            else { section = 0 }
        }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                KXIconButton(title: sound ? "Выключить звук профиля" : "Включить звук профиля",
                             icon: sound ? "speaker.wave.2.fill" : "speaker.slash.fill") { sound.toggle() }
            }
        }
        .onChange(of:section) { _, value in
            action = false
            if value == 3 { history = KXMoment.history }
        }
        .onAppear {
            let defaults = UserDefaults.standard
            worn = Set(defaults.array(forKey:storage) as? [Int] ?? [])
            var saved = Set(defaults.array(forKey:storage+".earned") as? [Int] ?? [])
            for gift in KXCatalog.gifts where state.scores[gift.metric,default:0] >= gift.target { saved.insert(gift.id) }
            unlocked = saved
            defaults.set(Array(saved),forKey:storage+".earned")
            history = KXMoment.history
        }
    }

    private func wardrobe(_ state:KXProgress) -> some View {
        VStack(alignment:.leading,spacing:14) {
            KXDressing(worn:preview.map { change($0) } ?? worn)
            ScrollView(.horizontal,showsIndicators:false) {
                HStack {
                    ForEach(KXCatalog.categories.indices,id:\.self) { i in
                        KXChip(title:KXCatalog.categories[i],selected:category == i) { category = i }
                    }
                }
            }
            ForEach(KXCatalog.gifts.filter { category == 0 || $0.category == category }) { gift in
                garment(gift,points:state.scores[gift.metric] ?? 0)
            }
        }
    }

    private func ranks(_ state:KXProgress) -> some View {
        ForEach(KXCatalog.ranks.indices,id:\.self) { i in
            let rank = KXCatalog.ranks[i]
            let earned = state.total >= rank.0
            KXCard {
                HStack(spacing:12) {
                    KXArtwork(name:"medals/\(i)").scaledToFit().frame(width:58,height:58)
                        .saturation(earned ? 1 : 0).opacity(earned ? 1 : 0.45)
                    VStack(alignment:.leading,spacing:5) {
                        Text(rank.1).font(.headline)
                        Text("\(rank.0) заказов").font(.subheadline).foregroundStyle(.secondary)
                        if !earned {
                            Text("Осталось \(rank.0 - state.total)").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    Spacer(minLength:0)
                    Image(systemName:earned ? "checkmark.seal.fill" : "lock.fill")
                        .foregroundStyle(earned ? Color.kxGreen : Color.secondary)
                }
            }
        }
    }

    private var moments: some View {
        VStack(alignment:.leading,spacing:14) {
            KXCard {
                VStack(alignment:.leading,spacing:12) {
                    Toggle("Юмор",isOn:$humor)
                    Toggle("Звук мемов",isOn:$memeSound)
                    Text("Награды и реакции сохраняются здесь. Нажми на запись, чтобы посмотреть её снова.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            Text("История мемов").font(.title2.bold())
            if history.isEmpty {
                KXCard {
                    Label("Мемы появятся после достижений и событий на смене.",systemImage:"play.rectangle")
                        .foregroundStyle(.secondary).fixedSize(horizontal:false,vertical:true)
                }
            }
            ForEach(history) { moment in
                Button { KXReaction.play(moment) } label: {
                    KXSectionRow(title:moment.title,subtitle:KXFormat.shortDate(moment.time),icon:"play.circle.fill")
                }.buttonStyle(.plain)
            }
        }
    }

    private func avatar(_ state:KXProgress) -> some View {
        let form = state.level
        let pose = KXCatalog.forms[form-1]
        return VStack(alignment:.leading,spacing:9) {
            KXAvatar(level:form,worn:worn,muted:!sound,action:$action)
                .clipShape(RoundedRectangle(cornerRadius:18)).contentShape(Rectangle())
                .onTapGesture { action.toggle() }
            HStack {
                Text("Форма \(form) / 22").font(.headline)
                Spacer()
                Text("\(state.monthly) в этом месяце").font(.caption.bold())
            }
            Text(action ? pose.1 : pose.0).font(.subheadline).foregroundStyle(.secondary)
        }.task(id:action) {
            guard !action else { return }
            try? await Task.sleep(for:.seconds(8))
            if !Task.isCancelled { action = true }
        }
    }
    private func achievements(_ state:KXProgress) -> some View {
        KXCard {
            VStack(alignment:.leading,spacing:10) {
                HStack {
                    if let index = state.rank {
                        KXArtwork(name:"medals/\(index)").scaledToFit().frame(width:58,height:58)
                    }
                    VStack(alignment:.leading,spacing:5) {
                        Text(state.rank.map { KXCatalog.ranks[$0].1 } ?? "До первого звания").font(.headline)
                        Text("\(state.total) заказов").foregroundStyle(Color.kxGreen)
                    }
                }
                if let next = KXCatalog.ranks.first(where:{ $0.0 > state.total }) {
                    ProgressView(value:Double(state.total),total:Double(next.0))
                    Text("Ещё \(next.0 - state.total) · \(next.1)").font(.caption).foregroundStyle(.secondary)
                }
            }
        }
    }
    private func change(_ id:Int) -> Set<Int> {
        if worn.contains(id) { return worn.subtracting([id]) }
        let slot = KXCatalog.gifts[id-1].slot
        let valid = KXCatalog.gifts.filter { $0.slot != slot && worn.contains($0.id) }.map(\.id)
        return Set(valid + [id])
    }
    private func garment(_ gift:KXGift,points:Int) -> some View {
        let available = unlocked.contains(gift.id)
        return KXCard {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 12) {
                    KXTile(index:gift.id).scaledToFit().frame(width:55,height:60)
                    VStack(alignment:.leading,spacing:4) {
                        Text(gift.name).font(.subheadline.bold())
                        Text(gift.title).font(.caption).foregroundStyle(Color.kxGreen)
                        Text(gift.rule).font(.caption).foregroundStyle(.secondary)
                        if !available { ProgressView(value:Double(max(0,min(gift.target,points))),total:Double(gift.target)) }
                    }
                }
                KXSecondaryButton(title: available ? (worn.contains(gift.id) ? "Снять" : "Надеть") : (preview == gift.id ? "Убрать примерку" : "Примерить"),
                                  icon: available && worn.contains(gift.id) ? "checkmark" : "tshirt", compact: true) {
                    if available {
                        worn = change(gift.id); preview = nil
                        UserDefaults.standard.set(Array(worn),forKey:storage)
                    } else { preview = preview == gift.id ? nil : gift.id }
                }
            }
        }
    }
}
private struct KXTile: View {
    let index:Int
    static let atlas: [UIImage?] = {
        let image = KXMedia.image("dressing/atelier")?.cgImage
        return KXCatalog.sprites.map { s -> UIImage? in
            guard let crop = image?.cropping(to:CGRect(x:s[0],y:s[1],width:s[2],height:s[3])) else { return nil }
            return UIImage(cgImage:crop)
        }
    }()
    var body: some View {
        if let source = Self.atlas[index] { Image(uiImage:source).resizable() }
    }
}
private struct KXDressing: View {
    let worn:Set<Int>
    var body: some View {
        GeometryReader { geo in
            let k = geo.size.width/640
            ZStack(alignment:.topLeading) {
                Color.kxSurface
                ForEach((worn.contains(30) ? [31,0] : [0]) + KXCatalog.layers.filter(worn.contains),id:\.self) { i in
                    let s = KXCatalog.sprites[i]
                    KXTile(index:i).frame(width:s[2]*k,height:s[3]*k).offset(x:s[4]*k,y:s[5]*k)
                }
            }
        }.aspectRatio(640.0/540.0,contentMode:.fit).clipShape(RoundedRectangle(cornerRadius:16))
    }
}
private struct KXAvatar: View {
    let level:Int, worn:Set<Int>, muted:Bool
    @Binding var action:Bool
    @State private var seconds:Double = 0
    @State private var visible = true
    var body: some View {
        let name = String(format:"ape/%02d-",level)+(action ? "action" : "idle")
        KXFilm(name:name,loop:!action,muted:muted || !visible,clock:{ value in
            if !worn.isEmpty && !action { seconds = value }
        }, completion:{ action = false })
        .aspectRatio(16.0/9.0,contentMode:.fit)
        .overlay {
            if !action && !worn.isEmpty {
                GeometryReader { geo in
                    ForEach(KXCatalog.layers.filter(worn.contains),id:\.self) { id in
                        let rect = frame(id,geo.size)
                        KXTile(index:id).frame(width:rect.width,height:rect.height).position(x:rect.midX,y:rect.midY)
                    }
                }
            }
        }
        .onAppear { visible = true }
        .onDisappear { visible = false }
    }
    private func frame(_ id:Int,_ size:CGSize) -> CGRect {
        let growth = CGFloat(level-1)/21, samples = KXCatalog.anchors[level-1]
        let t = CGFloat((max(0,seconds)*5 + 23.5).truncatingRemainder(dividingBy:24))
        let a = Int(t), b = (a+1)%24, q = t-CGFloat(a)
        let crown = samples[a*2+1]*(1-q) + samples[b*2+1]*q
        let face = samples[a*2]*(1-q) + samples[b*2]*q
        let s = KXCatalog.sprites[id], head = [1,11,15].contains(id)
        let sx = (head ? 0.69+0.11*growth : 0.55+0.27*growth) * size.width/960
        let floor = size.height*0.867, sy = (floor-crown*size.height/540)/412
        let cx = (head ? face : 477+(face-477)*0.46) * size.width/960
        let y = head ? (crown+(s[5]-70)*0.93)*size.height/540 : floor+(s[5]-482)*sy
        return CGRect(x:cx+(s[4]-320)*sx,y:y,width:s[2]*sx,height:s[3]*sy)
    }
}
