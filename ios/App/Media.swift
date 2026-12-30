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
struct KXArtwork: View {
    let name:String
    var body: some View {
        if let source = KXMedia.image(name) { Image(uiImage:source).resizable() }
        else { Color.kxBackground }
    }
}
final class KXFilmLayer: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var surface: AVPlayerLayer { layer as! AVPlayerLayer }
    var current = ""
    var listener: NSObjectProtocol?
    var periodic: Any?
    var completion: () -> Void = {}
    func stop() {
        if let periodic { surface.player?.removeTimeObserver(periodic); self.periodic = nil }
        if let listener { NotificationCenter.default.removeObserver(listener); self.listener = nil }
        surface.player?.pause(); surface.player = nil
    }
}
struct KXFilm: UIViewRepresentable {
    let name:String
    var loop = false
    var muted = false
    var cover = false
    var clock: ((Double) -> Void)? = nil
    var completion: () -> Void = {}
    func makeUIView(context:Context) -> KXFilmLayer { KXFilmLayer() }
    func updateUIView(_ view:KXFilmLayer,context:Context) {
        view.completion = completion
        view.surface.videoGravity = cover ? .resizeAspectFill : .resizeAspect
        if view.current == name { view.surface.player?.isMuted = muted; return }
        view.stop()
        view.current = name
        guard let url = KXMedia.url(name,"mp4") else { DispatchQueue.main.async { view.completion() }; return }
        let player = AVPlayer(url:url)
        player.isMuted = muted; view.surface.player = player
        if let clock {
            view.periodic = player.addPeriodicTimeObserver(forInterval: CMTime(value:1,timescale:15),queue:.main) { time in
                if time.isNumeric { clock(time.seconds) }
            }
        }
        view.listener = NotificationCenter.default.addObserver(forName:.AVPlayerItemDidPlayToEndTime,object:player.currentItem,queue:.main) { [weak view] _ in
            if loop { view?.surface.player?.seek(to:.zero); view?.surface.player?.play() }
            else { view?.completion() }
        }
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
        if defaults.object(forKey:"kxHumor") as? Bool ?? true { play(clip) }
    }
    static func queue(_ shift:Shift,time:Date) {
        send("q\(shift.id)\(time.timeIntervalSince1970)","memes/queue","Час в очереди")
    }
    static func order(_ customer:Customer,context:ModelContext) {
        let id = customer.id.uuidString
        guard !customer.cancelled else { return }
        if customer.tipValue >= 20000 { send(id,"memes/totem","Чаевые от 200 Kč") }
        else if customer.tipValue >= 10000 { send(id,"memes/sotka","Чаевые от 100 Kč") }
        else if customer.tipValue == 0 {
            let from = customer.date.startOfDay, to = from.adding(days:1)
            let descriptor = FetchDescriptor<Customer>(predicate:#Predicate { $0.date >= from && $0.date < to && $0.deletedAt == nil && $0.deliveredAt != nil },sortBy:[SortDescriptor(\.deliveredAt,order:.reverse)])
            let list = (try? context.fetch(descriptor)) ?? []
            let count = list.prefix { $0.tipValue == 0 && !$0.cancelled }.count
            if count == 5 { send(id,"memes/coffee","Пять без чаевых подряд") }
        }
    }
    static func closed(_ route:Route,context:ModelContext) {
        guard route.confirmed else { return }
        let rows = ((try? context.fetch(FetchDescriptor<Route>())) ?? []).filter { $0.confirmed && $0.deletedAt == nil }
        let daily = Dictionary(grouping:rows,by: { $0.date.startOfDay }).mapValues { $0.reduce(0) { $0 + $1.factualOrders } }
        let day = route.date.startOfDay
        let now = daily[day] ?? 0, prior = daily.filter { $0.key < day }.values.max() ?? 0
        let before = now-route.factualOrders, total = daily.values.reduce(0,+)
        if prior > 0 && prior < now && prior >= before { send("r\(day)","memes/record","Личный рекорд дня") }
        if before < 50 && now >= 50 { send("f\(day)","memes/fifty","50 за смену") }
        if total >= 100 && total-route.factualOrders < 100 { send("first100","memes/cat","Первые 100 заказов") }
        for (index,rank) in KXCatalog.ranks.enumerated() where total >= rank.0 && total - route.factualOrders < rank.0 {
            send("rank\(index)","medals/\(index)",rank.1)
        }
    }
}

struct KXMediaOverlay: ViewModifier {
    @State private var launch = UserDefaults.standard.object(forKey:"kxSplash") as? Bool ?? true
    @State private var clip:KXMoment?
    @AppStorage("kxCrowd") private var crowd = true
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    func body(content: Content) -> some View {
        content
            .onReceive(NotificationCenter.default.publisher(for:KXReaction.event)) { event in
                if clip == nil { clip = event.object as? KXMoment }
            }
            .overlay {
                if launch && !reduceMotion {
                    ZStack(alignment:.topTrailing) {
                        Color.black.ignoresSafeArea()
                        KXFilm(name:"kurierx_launch",muted:true,cover:true,completion:{ launch = false }).ignoresSafeArea()
                        Button("Пропустить") { launch = false }.buttonStyle(.bordered).tint(.white).padding()
                    }.task { try? await Task.sleep(for:.seconds(5.3)); if !Task.isCancelled { launch = false } }
                }
            }
            .fullScreenCover(item:$clip) { item in
                ZStack(alignment:.topTrailing) {
                    Color.black.ignoresSafeArea()
                    KXFilm(name: !crowd && item.path == "memes/record" ? "memes/record-music" : item.path, completion:{clip = nil})
                        .onTapGesture { clip = nil }
                    Button { clip = nil } label: { Image(systemName:"xmark.circle.fill").font(.largeTitle).foregroundStyle(.white).padding() }.accessibilityLabel("Закрыть")
                }.task { try? await Task.sleep(for:.seconds(35)); if !Task.isCancelled { clip = nil } }
            }
    }
}
