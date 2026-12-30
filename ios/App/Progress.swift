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
    @Query private var routes:[Route]
    @Query private var customers:[Customer]
    @Query private var shifts:[Shift]
    @Query private var marks:[AddressMark]
    @Query private var prefs:[AppPreference]
    @State private var category = 0
    @State private var preview:Int?
    @State private var worn = Set<Int>()
    @State private var unlocked = Set<Int>()
    @State private var action = false
    @State private var history = KXMoment.history
    @AppStorage("kxHumor") private var humor = true
    @AppStorage("kxProfileSound") private var sound = true
    private var storage:String { "kxWardrobe." + AddressMark.scope }

    var body: some View {
        let base = Int(prefs.first { $0.key == "ordersBaseline" }?.value ?? "") ?? 0
        let state = KXProgress(shifts:shifts,routes:routes,customers:customers,marks:marks,baseline:base)
        ScrollView {
            LazyVStack(alignment:.leading,spacing:14) {
                avatar(state)
                achievements(state)
                Text("Гардероб").font(.title2.bold())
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
                Text("Моменты").font(.title2.bold())
                Toggle("Юмор",isOn:$humor)
                if history.isEmpty { Text("Здесь сохраняются награды и реакции на доставку.").foregroundStyle(.secondary) }
                ForEach(history) { moment in
                    Button { KXReaction.play(moment) } label: {
                        KXSectionRow(title:moment.title,subtitle:KXFormat.shortDate(moment.time),icon:"play.circle.fill")
                    }.buttonStyle(.plain)
                }
            }.padding(16)
        }.kxPageBackground().navigationTitle("Мой прогресс").navigationBarTitleDisplayMode(.inline)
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
                Button { sound.toggle() } label: { Image(systemName:sound ? "speaker.wave.2.fill" : "speaker.slash.fill") }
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
            HStack {
                KXTile(index:gift.id).scaledToFit().frame(width:55,height:60)
                VStack(alignment:.leading,spacing:4) {
                    Text(gift.name).font(.subheadline.bold())
                    Text(gift.title).font(.caption).foregroundStyle(Color.kxGreen)
                    Text(gift.rule).font(.caption).foregroundStyle(.secondary)
                    if !available { ProgressView(value:Double(max(0,min(gift.target,points))),total:Double(gift.target)) }
                }
                Spacer()
                Button(available ? (worn.contains(gift.id) ? "Снять" : "Надеть") : (preview == gift.id ? "Убрать" : "Примерить")) {
                    if available {
                        worn = change(gift.id); preview = nil
                        UserDefaults.standard.set(Array(worn),forKey:storage)
                    } else { preview = preview == gift.id ? nil : gift.id }
                }.font(.caption.weight(.bold))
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
    var body: some View {
        let name = String(format:"ape/%02d-",level)+(action ? "action" : "idle")
        KXFilm(name:name,loop:!action,muted:muted,clock:{ value in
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
