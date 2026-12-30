import Foundation
import CoreMedia
import ImageIO
import Vision

struct KXBox: Codable, Equatable {
    let text: String
    let rect: CGRect
    var confidence: Float = 1
}

enum KXVision {
    static func read(_ buffer: CMSampleBuffer, orientation: CGImagePropertyOrientation, fast: Bool = false) throws -> [KXBox] {
        guard let pixel = CMSampleBufferGetImageBuffer(buffer) else { return [] }
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = fast ? .fast : .accurate
        request.usesLanguageCorrection = false
        let supported = (try? request.supportedRecognitionLanguages()) ?? []
        let preferred = ["cs-CZ", "en-US", "ru-RU", "uk-UA"].filter { supported.contains($0) }
        if !preferred.isEmpty { request.recognitionLanguages = preferred }
        request.minimumTextHeight = 0.007
        try VNImageRequestHandler(cvPixelBuffer: pixel, orientation: orientation, options: [:]).perform([request])
        return (request.results ?? []).compactMap { observation -> KXBox? in
            guard let word = observation.topCandidates(1).first else { return nil }
            let b = observation.boundingBox
            let rect = CGRect(x: b.minX, y: 1 - b.maxY, width: b.width, height: b.height)
            return KXBox(text: word.string, rect: rect, confidence: word.confidence)
        }
    }
}

enum KXText {
    static func clean(_ s: String) -> String {
        s.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "cs_CZ"))
            .replacingOccurrences(of: #"[−–—]"#, with: "-", options: .regularExpression)
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }
    static func groups(_ s: String, _ pattern: String) -> [String] {
        guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]),
              let match = regex.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) else { return [] }
        return (0..<match.numberOfRanges).map { i in
            Range(match.range(at: i), in: s).map { String(s[$0]) } ?? ""
        }
    }
    static func first(_ s: String, _ pattern: String) -> String? {
        groups(s, pattern).dropFirst().first
    }

    // Work in lines, then sort each line left to right. A tolerance in the sort
    // comparator itself would not define a strict ordering for slanted screens.
    static func rows(_ boxes: [KXBox]) -> [[KXBox]] {
        var result: [[KXBox]] = []
        for box in boxes.sorted(by: { $0.rect.midY < $1.rect.midY }) {
            if let first = result.last?.first,
               box.rect.midY - first.rect.midY < max(first.rect.height, box.rect.height) * 0.51 {
                result[result.count - 1].append(box)
            } else {
                result.append([box])
            }
        }
        return result.map { row in row.sorted { $0.rect.minX < $1.rect.minX } }
    }
}
