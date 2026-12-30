import Foundation
import CoreMedia
import ImageIO
import ReplayKit

/// ReplayKit delivers these callbacks serially. Consume video only, in-process.
/// The host imports the validated counters after review. No networking, no audio.
final class SampleHandler: RPBroadcastSampleHandler {
    private var packet = KXPortalPacket()
    private var lastTime: TimeInterval = -100
    private var stopping = false
    private var paused = false
    private var lastSize = 0

    override func broadcastStarted(withSetupInfo setupInfo: [String : NSObject]?) {
        packet = KXPortalPacket()
        stopping = false
        paused = false
        lastTime = -100
        lastSize = 0
        do { try packet.write() }
        catch { end("Откройте настройки App Groups для обоих компонентов KurierX.") }
    }

    override func processSampleBuffer(_ sampleBuffer: CMSampleBuffer, with sampleBufferType: RPSampleBufferType) {
        guard sampleBufferType == .video, !stopping, !paused else { return }
        guard Date().timeIntervalSince(packet.started) < 180 else {
            end("Прошло три минуты. Вернитесь в KurierX для проверки данных.")
            return
        }
        let now = ProcessInfo.processInfo.systemUptime
        guard now - lastTime >= 0.85 else { return }
        lastTime = now
        let raw = CMGetAttachment(sampleBuffer, key: RPVideoSampleOrientationKey as CFString,
                                  attachmentModeOut: nil) as? NSNumber
        let orientation = CGImagePropertyOrientation(rawValue: raw?.uint32Value ?? 1) ?? .up
        autoreleasepool {
            do {
                // Fast Vision reduces memory pressure in a broadcast extension.
                let cells = try KXVision.read(sampleBuffer, orientation: orientation, fast: true)
                if cells.contains(where: { $0.text.lowercased().contains("kurierx") }) { return }
                let previous = packet.values
                packet.add(cells)
                if previous != packet.values || packet.calendars.count != lastSize {
                    lastSize = packet.calendars.count
                    try packet.write()
                }
            } catch {
                packet.failed = true
                try? packet.write()
            }
        }
    }

    override func broadcastPaused() { paused = true }
    override func broadcastResumed() { paused = false }
    override func broadcastFinished() {
        stopping = true
        packet.finished = true
        try? packet.write()
    }

    private func end(_ message: String) {
        guard !stopping else { return }
        stopping = true
        packet.finished = true
        try? packet.write()
        finishBroadcastWithError(NSError(domain: "KurierX.Portal", code: 1,
                                         userInfo: [NSLocalizedDescriptionKey: message]))
    }
}
