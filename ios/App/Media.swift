import AVFoundation
import SwiftUI
import SwiftData

enum KXMedia {
    static func url(_ path:String, _ ext:String) -> URL? {
        Bundle.main.url(forResource:path,withExtension:ext,subdirectory:"Media")
    }
    static func image(_ name:String) -> UIImage? {
        guard let url = url(name,"webp") else { return nil }
        return UIImage(contentsOfFile:url.path)
    }
}
@MainActor
private enum KXArtworkImages {
    private static let images: NSCache<NSString, UIImage> = {
        let cache = NSCache<NSString, UIImage>()
        cache.countLimit = 32
        cache.totalCostLimit = 48 * 1024 * 1024
        return cache
    }()
    private static var pending: [String: Task<UIImage?, Never>] = [:]
    // Decode one bundled image at a time; a grid must not create a burst of
    // competing decoder threads while the user is scrolling or tapping.
    private static let decoder = DispatchQueue(label: "cz.courierledger.artwork", qos: .userInitiated)

    static func cached(_ name: String) -> UIImage? {
        images.object(forKey: name as NSString)
    }

    static func load(_ name: String) async -> UIImage? {
        if let image = cached(name) { return image }
        if let task = pending[name] { return await task.value }
        guard let url = KXMedia.url(name, "webp") else { return nil }
        let task = Task<UIImage?, Never> {
            await withCheckedContinuation { continuation in
                decoder.async {
                    guard let image = UIImage(contentsOfFile: url.path) else {
                        continuation.resume(returning: nil)
                        return
                    }
                    // This synchronous UIKit decode runs on our serial queue,
                    // never in a SwiftUI body or on the main actor.
                    continuation.resume(returning: image.preparingForDisplay() ?? image)
                }
            }
        }
        pending[name] = task
        let image = await task.value
        pending[name] = nil
        if let image {
            let cost = image.cgImage.map { $0.bytesPerRow * $0.height } ?? 0
            images.setObject(image, forKey: name as NSString, cost: cost)
        }
        return image
    }
}

@MainActor
struct KXArtwork: View {
    let name:String
    @State private var displayedName: String?
    @State private var displayedImage: UIImage?

    var body: some View {
        Group {
            if let source = displayedName == name ? displayedImage : KXArtworkImages.cached(name) {
                Image(uiImage:source).resizable()
            } else {
                Color.kxBackground
            }
        }
        .task(id: name) {
            let requestedName = name
            let image = await KXArtworkImages.load(requestedName)
            guard !Task.isCancelled else { return }
            displayedImage = image
            displayedName = requestedName
        }
    }
}

@MainActor private enum KXAudioPlayback {
    private static var owners = Set<UUID>()

    static func begin(_ owner: UUID) {
        guard !owners.contains(owner) else { return }
        do {
            if owners.isEmpty {
                let session = AVAudioSession.sharedInstance()
                try session.setCategory(.playback, mode:.moviePlayback, options:[.mixWithOthers])
                try session.setActive(true)
            }
            owners.insert(owner)
        } catch {
            // A call or another higher-priority session can prevent activation.
            // Keep the clip dismissible and let the next playback try again.
        }
    }

    static func end(_ owner: UUID) {
        guard owners.remove(owner) != nil, owners.isEmpty else { return }
        try? AVAudioSession.sharedInstance().setActive(false, options:.notifyOthersOnDeactivation)
    }
}

final class KXFilmLayer: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var surface: AVPlayerLayer { layer as! AVPlayerLayer }
    var current = ""
    var listeners: [NSObjectProtocol] = []
    var observations: [NSKeyValueObservation] = []
    var periodic: Any?
    var generation = UUID()
    private let audioOwner = UUID()
    var finished = false
    var ready: () -> Void = {}
    var completion: () -> Void = {}
    func setMuted(_ muted: Bool) {
        surface.player?.isMuted = muted
        if muted { KXAudioPlayback.end(audioOwner) }
        else if surface.player != nil { KXAudioPlayback.begin(audioOwner) }
    }
    func stop() {
        generation = UUID()
        observations.forEach { $0.invalidate() }
        observations.removeAll()
        if let periodic { surface.player?.removeTimeObserver(periodic); self.periodic = nil }
        listeners.forEach { NotificationCenter.default.removeObserver($0) }
        listeners.removeAll()
        surface.player?.pause(); surface.player = nil
        KXAudioPlayback.end(audioOwner)
    }
    func finishOnce(_ token: UUID) {
        guard generation == token, !finished else { return }
        finished = true
        stop()
        completion()
    }
}
struct KXFilm: UIViewRepresentable {
    let name:String
    var loop = false
    var muted = false
    var cover = false
    var clock: ((Double) -> Void)? = nil
    var ready: () -> Void = {}
    var completion: () -> Void = {}
    func makeUIView(context:Context) -> KXFilmLayer { KXFilmLayer() }
    func updateUIView(_ view:KXFilmLayer,context:Context) {
        view.completion = completion
        view.ready = ready
        view.surface.videoGravity = cover ? .resizeAspectFill : .resizeAspect
        if view.current == name { view.setMuted(muted); return }
        view.stop()
        view.current = name
        view.finished = false
        let token = view.generation
        guard let url = KXMedia.url(name,"mp4") else {
            DispatchQueue.main.async { [weak view] in view?.finishOnce(token) }
            return
        }
        let item = AVPlayerItem(url:url)
        let player = AVPlayer()
        view.observations.append(item.observe(\.status, options:[.initial,.new]) { [weak view] item, _ in
            guard item.status == .failed else { return }
            DispatchQueue.main.async { [weak view] in view?.finishOnce(token) }
        })
        view.observations.append(player.observe(\.status, options:[.initial,.new]) { [weak view] player, _ in
            guard player.status == .failed else { return }
            DispatchQueue.main.async { [weak view] in view?.finishOnce(token) }
        })
        view.observations.append(view.surface.observe(\.isReadyForDisplay, options:[.initial,.new]) { [weak view] layer, _ in
            guard layer.isReadyForDisplay else { return }
            DispatchQueue.main.async { [weak view] in
                guard let view, view.generation == token, !view.finished else { return }
                view.ready()
            }
        })
        player.isMuted = muted; view.surface.player = player
        view.setMuted(muted)
        if let clock {
            view.periodic = player.addPeriodicTimeObserver(forInterval: CMTime(value:1,timescale:15),queue:.main) { [weak view] time in
                if view?.generation == token, time.isNumeric { clock(time.seconds) }
            }
        }
        view.listeners.append(NotificationCenter.default.addObserver(forName:.AVPlayerItemDidPlayToEndTime,object:item,queue:.main) { [weak view] _ in
            guard view?.generation == token else { return }
            if loop { view?.surface.player?.seek(to:.zero); view?.surface.player?.play() }
            else { view?.finishOnce(token) }
        })
        view.listeners.append(NotificationCenter.default.addObserver(forName:.AVPlayerItemFailedToPlayToEndTime,object:item,queue:.main) { [weak view] _ in
            view?.finishOnce(token)
        })
        player.replaceCurrentItem(with:item)
        player.play()
    }
    static func dismantleUIView(_ uiView:KXFilmLayer,coordinator:()) { uiView.stop() }
}

struct KXMoment: Codable, Identifiable {
    let id:String, path:String, title:String, time:Date
    static var history:[KXMoment] {
        let data = UserDefaults.standard.data(forKey:"kxHistory") ?? Data()
        return (try? JSONDecoder().decode([KXMoment].self,from:data)) ?? []
    }
}
@MainActor enum KXReaction {
    static let event = Notification.Name("kx.play")
    static func play(_ clip:KXMoment) {
        NotificationCenter.default.post(name:event,object:clip)
    }
    static func send(_ id:String, _ path:String, _ title:String) {
        let defaults = UserDefaults.standard
        var clips = KXMoment.history
        guard !clips.contains(where:{ $0.id == id }) else { return }
        let clip = KXMoment(id:id,path:path,title:title,time:Date.now)
        clips.insert(clip,at:0)
        if let data = try? JSONEncoder().encode(Array(clips.prefix(100))) { defaults.set(data,forKey:"kxHistory") }
        if defaults.object(forKey:"kxHumor") as? Bool ?? true {
            DispatchQueue.main.asyncAfter(deadline:.now()+0.55) { play(clip) }
        }
    }
    static func queue(_ shift:Shift,time:Date) {
        send("q\(shift.id)\(time.timeIntervalSince1970)","memes/queue","Час в очереди")
    }
    static func order(_ customer:Customer,context:ModelContext) {
        let id = customer.id.uuidString
        guard !customer.cancelled, customer.deletedAt == nil,
              customer.historyCheckedAt != nil, let tips = customer.tipsHellers else { return }
        if tips >= 20000 { send(id,"memes/totem","Чаевые от 200 Kč") }
        else if tips >= 10000 { send(id,"memes/sotka","Чаевые от 100 Kč") }
        else if tips == 0 {
            let from = customer.date.startOfDay, to = from.adding(days:1)
            let descriptor = FetchDescriptor<Customer>(predicate:#Predicate {
                $0.date >= from && $0.date < to && $0.deletedAt == nil &&
                $0.historyCheckedAt != nil && $0.tipsHellers != nil && !$0.cancelled
            },sortBy:[SortDescriptor(\.historyCheckedAt,order:.reverse)])
            let list = (try? context.fetch(descriptor)) ?? []
            let count = list.prefix { $0.tipsHellers == 0 }.count
            if count == 5 { send(id,"memes/coffee","Пять без чаевых подряд") }
        }
    }
    static func closed(_ route:Route,context:ModelContext) {
        closed([route],context:context)
    }
    static func closed(_ batch:[Route],context:ModelContext) {
        let fresh = batch.filter { $0.confirmed && $0.deletedAt == nil }
        guard !fresh.isEmpty else { return }
        let rows = ((try? context.fetch(FetchDescriptor<Route>())) ?? []).filter { $0.confirmed && $0.deletedAt == nil }
        let delta = fresh.reduce(0) { $0 + $1.factualOrders }
        let total = rows.reduce(0) { $0 + $1.factualOrders }
        if total >= 100 && total-delta < 100 { send("first100","memes/cat","Первые 100 заказов") }
        let newIDs = Set(fresh.map(\.id))
        let all = (try? context.fetch(FetchDescriptor<Customer>())) ?? []
        let byRoute = Dictionary(grouping:all.filter { $0.deletedAt == nil && !$0.cancelled },by:\.routeID)
        let chronological = rows.sorted {
            if $0.date != $1.date { return $0.date < $1.date }
            if $0.sequence != $1.sequence { return $0.sequence < $1.sequence }
            return $0.id.uuidString < $1.id.uuidString
        }
        var zeros = 0
        var moments:[(Int,String,String,String)] = []
        for trip in chronological {
            for c in (byRoute[trip.id] ?? []).sorted(by:{ $0.position < $1.position }) {
                if newIDs.contains(trip.id) {
                    let id = c.id.uuidString
                    if c.tipValue >= 20000 { moments.append((6,id,"memes/totem","Чаевые от 200 Kč")) }
                    else if c.tipValue >= 10000 { moments.append((3,id,"memes/sotka","Чаевые от 100 Kč")) }
                    else if c.tipValue == 0 && zeros == 4 { moments.append((1,id,"memes/coffee","Пять без чаевых подряд")) }
                }
                zeros = c.tipValue == 0 ? zeros+1 : 0
            }
        }
        for shift in Set(fresh.map(\.shiftID)) {
            let count = rows.filter { $0.shiftID == shift }.reduce(0) { $0+$1.factualOrders }
            let added = fresh.filter { $0.shiftID == shift }.reduce(0) { $0+$1.factualOrders }
            if count >= 50 && count-added < 50 { moments.append((5,"f\(shift)","memes/fifty","50 за смену")) }
        }
        for event in moments.sorted(by:{ $0.0 > $1.0 }) { send(event.1,event.2,event.3) }
        for (index,rank) in KXCatalog.ranks.enumerated().reversed() where total >= rank.0 && total - delta < rank.0 {
            send("rank\(index)","medals/\(index)",rank.1)
            break
        }
    }
    static func finishDay(_ shift:Shift,context:ModelContext) {
        let shifts = ((try? context.fetch(FetchDescriptor<Shift>())) ?? []).filter {
            $0.deletedAt == nil && ($0.status == .complete || $0.status == .partial)
        }
        let dates = Dictionary(uniqueKeysWithValues:shifts.map { ($0.id,$0.date.startOfDay) })
        var totals:[Date:Int] = [:]
        for row in (try? context.fetch(FetchDescriptor<Route>())) ?? [] where row.confirmed && row.deletedAt == nil {
            if let date = dates[row.shiftID] { totals[date,default:0] += row.factualOrders }
        }
        let day = shift.date.startOfDay
        let peak = totals.filter { $0.key < day }.values.max() ?? 0
        if peak > 0 && (totals[day] ?? 0) > peak {
            send("r\(day)","memes/record","Личный рекорд дня")
        }
    }
}

private struct KXLaunchFinishedKey: EnvironmentKey {
    static let defaultValue = true
}
extension EnvironmentValues {
    var kxLaunchFinished: Bool {
        get { self[KXLaunchFinishedKey.self] }
        set { self[KXLaunchFinishedKey.self] = newValue }
    }
}

struct KXMediaOverlay: ViewModifier {
    @State private var launch = UserDefaults.standard.object(forKey:"kxSplash") as? Bool ?? true
    @State private var videoReady = false
    @State private var launchDeadline: Date?
    @State private var clip:KXMoment?
    @AppStorage("kxCrowd") private var crowd = true
    @AppStorage("kxMemeSound") private var memeSound = true
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var phase
    func body(content: Content) -> some View {
        content
            .environment(\.kxLaunchFinished, !launch || reduceMotion)
            .task {
                guard launch && !reduceMotion else { finishLaunch(); return }
                // Keep the deadline on the root, independent of player/overlay lifetime.
                let deadline = launchDeadline ?? Date().addingTimeInterval(5.3)
                launchDeadline = deadline
                do { try await Task.sleep(for:.seconds(max(0,deadline.timeIntervalSinceNow))) }
                catch { return }
                finishLaunch()
            }
            .onChange(of:reduceMotion) { _, value in if value { finishLaunch() } }
            .onChange(of:phase) { _, value in
                if value == .background { clip = nil; finishLaunch() }
            }
            .onReceive(NotificationCenter.default.publisher(for:KXReaction.event)) { event in
                if clip == nil { clip = event.object as? KXMoment }
            }
            .overlay {
                if launch && !reduceMotion {
                    ZStack(alignment:.topTrailing) {
                        if videoReady { Color.black.ignoresSafeArea().allowsHitTesting(false) }
                        KXFilm(name:"kurierx_launch",muted:true,cover:true,ready:{
                            if launch { videoReady = true }
                        },completion:finishLaunch)
                            .opacity(videoReady ? 1 : 0)
                            .ignoresSafeArea()
                            .allowsHitTesting(false)
                        Button("Пропустить",action:finishLaunch)
                            .buttonStyle(.borderedProminent).tint(.black.opacity(0.7))
                            .foregroundStyle(.white).padding()
                    }
                }
            }
            .fullScreenCover(item:$clip) { item in
                ZStack(alignment:.topTrailing) {
                    Color.black.ignoresSafeArea()
                    KXFilm(name: !crowd && item.path == "memes/record" ? "memes/record-music" : item.path,
                           muted:!memeSound, completion:{clip = nil})
                        .onTapGesture { clip = nil }
                    HStack {
                        Button { memeSound.toggle() } label: {
                            Image(systemName:memeSound ? "speaker.wave.2.fill" : "speaker.slash.fill")
                                .font(.title2).frame(width:48,height:48)
                        }.accessibilityLabel(memeSound ? "Выключить звук" : "Включить звук")
                        Spacer()
                        Button { clip = nil } label: {
                            Image(systemName:"xmark.circle.fill").font(.largeTitle).frame(width:48,height:48)
                        }.accessibilityLabel("Закрыть")
                    }.foregroundStyle(.white).padding()
                }.task { try? await Task.sleep(for:.seconds(35)); if !Task.isCancelled { clip = nil } }
            }
    }
    private func finishLaunch() {
        launch = false
        videoReady = false
    }
}
