import Foundation
import CoreMedia
import CoreImage
import ImageIO
import Vision

struct KXBox: Codable, Equatable {
    let text: String
    let rect: CGRect
    var confidence: Float = 1
    var symbol: String? = nil
}

enum KXVision {
    private static let imageContext = CIContext(options: [.cacheIntermediates: false])

    static func read(_ buffer: CMSampleBuffer, orientation: CGImagePropertyOrientation, fast: Bool = false) throws -> [KXBox] {
        guard let pixel = CMSampleBufferGetImageBuffer(buffer) else { return [] }
        return try read(VNImageRequestHandler(cvPixelBuffer: pixel, orientation: orientation, options: [:]),
                        image: CIImage(cvPixelBuffer: pixel).oriented(orientation), fast: fast, correctLanguage: false)
    }

    static func read(_ image: CGImage, orientation: CGImagePropertyOrientation, fast: Bool = false,
                     correctLanguage: Bool = false) throws -> [KXBox] {
        try read(VNImageRequestHandler(cgImage: image, orientation: orientation, options: [:]),
                 image: CIImage(cgImage: image).oriented(orientation), fast: fast, correctLanguage: correctLanguage)
    }

    private static func read(_ handler: VNImageRequestHandler, image: CIImage, fast: Bool, correctLanguage: Bool) throws -> [KXBox] {
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = fast ? .fast : .accurate
        request.usesLanguageCorrection = correctLanguage
        let supported = (try? request.supportedRecognitionLanguages()) ?? []
        let languages = correctLanguage ? ["ru-RU", "uk-UA", "cs-CZ", "en-US"] : ["cs-CZ", "en-US", "ru-RU", "uk-UA"]
        let preferred = languages.filter { supported.contains($0) }
        if !preferred.isEmpty { request.recognitionLanguages = preferred }
        request.minimumTextHeight = 0.007
        try handler.perform([request])
        let text = (request.results ?? []).compactMap { observation -> KXBox? in
            guard let word = observation.topCandidates(1).first else { return nil }
            let b = observation.boundingBox
            let rect = CGRect(x: b.minX, y: 1 - b.maxY, width: b.width, height: b.height)
            return KXBox(text: word.string, rect: rect, confidence: word.confidence)
        }
        return text + symbols(in: image)
    }

    static func symbols(in image: CGImage, orientation: CGImagePropertyOrientation = .up) -> [KXBox] {
        symbols(in: CIImage(cgImage: image).oriented(orientation))
    }

    private static func symbols(in image: CIImage) -> [KXBox] {
        let extent = image.extent
        guard !extent.isEmpty, extent.width.isFinite, extent.height.isFinite else { return [] }
        let scale = min(1, 1280 / max(extent.width, extent.height))
        let width = max(1, Int((extent.width * scale).rounded())), height = max(1, Int((extent.height * scale).rounded()))
        let prepared = image.transformed(by: CGAffineTransform(translationX: -extent.minX, y: -extent.minY))
            .transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        guard let raster = imageContext.createCGImage(prepared, from: CGRect(x: 0, y: 0, width: CGFloat(width), height: CGFloat(height))) else { return [] }
        let rowBytes = width * 4
        var rgba = [UInt8](repeating: 0, count: rowBytes * height)
        let rendered = rgba.withUnsafeMutableBytes { data -> Bool in
            guard let context = CGContext(data: data.baseAddress, width: width, height: height,
                bitsPerComponent: 8, bytesPerRow: rowBytes, space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue) else { return false }
            context.interpolationQuality = .high
            context.draw(raster, in: CGRect(x: 0, y: 0, width: CGFloat(width), height: CGFloat(height)))
            return true
        }
        guard rendered else { return [] }
        return KXPointSymbol.detect(rgba: rgba, width: width, height: height, rowBytes: rowBytes).map {
            KXBox(text: "", rect: $0.rect, confidence: $0.confidence, symbol: "rohlikPoint")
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
