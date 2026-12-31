import Foundation
import CoreGraphics
import ImageIO

private func check(_ condition: @autoclosure () -> Bool, _ message: String) {
    if !condition() { fatalError("Point symbol regression: \(message)") }
}

private struct Canvas {
    let width: Int
    let height: Int
    var rgba: [UInt8]
    init(width: Int = 512, height: Int = 512) {
        self.width = width; self.height = height
        rgba = Array(repeating: [UInt8(20), 23, 28, 255], count: width * height).flatMap { $0 }
    }
    mutating func rectangle(_ x: Int, _ y: Int, _ w: Int, _ h: Int, _ rgb: [UInt8]) {
        for yy in y..<(y + h) { for xx in x..<(x + w) {
            let offset = (yy * width + xx) * 4
            rgba[offset] = rgb[0]; rgba[offset + 1] = rgb[1]; rgba[offset + 2] = rgb[2]
        } }
    }
    mutating func locker(atX x: Int, y: Int, color: [UInt8] = [170, 235, 80], missingCell: Bool = false) {
        rectangle(x, y, 32, 4, color)
        rectangle(x + 3, y + 3, 26, 29, color)
        for row in 0..<3 { for column in 0..<2 {
            if missingCell && row == 2 && column == 1 { continue }
            rectangle(x + 7 + column * 13, y + 8 + row * 8, 6, 4, [20, 23, 28])
        } }
    }
    mutating func paste(_ source: [UInt8], width w: Int, height h: Int, x: Int, y: Int) {
        for row in 0..<h {
            let destination = ((row + y) * width + x) * 4
            rgba.replaceSubrange(destination..<(destination + w * 4), with: source[(row * w * 4)..<((row + 1) * w * 4)])
        }
    }
    func detect() -> [KXPointSymbol.Match] {
        KXPointSymbol.detect(rgba: rgba, width: width, height: height, rowBytes: width * 4)
    }
    func image() -> CGImage {
        let provider = CGDataProvider(data: Data(rgba) as CFData)!
        return CGImage(width: width, height: height, bitsPerComponent: 8, bitsPerPixel: 32,
                       bytesPerRow: width * 4, space: CGColorSpaceCreateDeviceRGB(),
                       bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue),
                       provider: provider, decode: nil, shouldInterpolate: false, intent: .defaultIntent)!
    }
}

private struct IconFixture: Decodable {
    let name: String
    let width: Int
    let height: Int
    let expected: Int
    let rgba: String
}

@main private struct PointChecks {
    static func main() throws {
        var image = Canvas()
        image.locker(atX: 112, y: 72)
        let positive = image.detect()
        check(positive.count == 1, "six-cell locker is recognised")
        check(abs(positive[0].rect.midX - 128.0 / 512) < 0.006 && abs(positive[0].rect.midY - 88.0 / 512) < 0.006,
              "pure detector reports the icon in normalized top-left coordinates")
        var mint = Canvas(); mint.locker(atX: 112, y: 72, color: [80, 220, 170])
        check(mint.detect().count == 1, "a cooler camera tint still recognises the same locker structure")
        let otherColors: [[UInt8]] = [[235, 80, 170], [60, 170, 255], [230, 230, 230]]
        for color in otherColors {
            var other = Canvas(); other.locker(atX: 112, y: 72, color: color)
            check(other.detect().isEmpty, "non-green identical geometry is not the Point symbol")
        }
        var incomplete = Canvas(); incomplete.locker(atX: 112, y: 72, missingCell: true)
        check(incomplete.detect().isEmpty, "a partial five-cell shape is not claimed as a Point")
        var card = Canvas()
        card.rectangle(112, 72, 32, 28, [80, 220, 170])
        card.rectangle(116, 77, 24, 4, [20, 23, 28]); card.rectangle(116, 86, 24, 10, [20, 23, 28])
        check(card.detect().isEmpty, "payment card holes are not a six-cell grid")
        check(KXPointSymbol.detect(rgba: [0], width: 512, height: 512, rowBytes: 2048).isEmpty,
              "invalid pixel buffers are rejected")

        // Test the actual Core Image / Core Graphics path used by gallery/camera,
        // especially row orientation. The fixture is synthetic and off-centre.
        let up = KXVision.symbols(in: image.image(), orientation: .up)
        check(up.count == 1 && up[0].symbol == "rohlikPoint" && up[0].text.isEmpty,
              "shared Vision entry emits a separate symbol instead of fabricated OCR text")
        check(abs(up[0].rect.midX - 0.25) < 0.01 && abs(up[0].rect.midY - 88.0 / 512) < 0.01,
              "image materialisation does not vertically mirror symbol coordinates")
        let right = KXVision.symbols(in: image.image(), orientation: .right)
        check(right.count == 1 && abs(right[0].rect.midX - (1 - 88.0 / 512)) < 0.01 && abs(right[0].rect.midY - 0.25) < 0.01,
              "EXIF right orientation aligns symbol coordinates with Vision text")
        let down = KXVision.symbols(in: image.image(), orientation: .down)
        check(down.count == 1 && abs(down[0].rect.midX - 0.75) < 0.01 && abs(down[0].rect.midY - (1 - 88.0 / 512)) < 0.01,
              "upside-down imagery retains correct normalized coordinates")

        // These are tiny icon-only crops: no names, addresses, text or full phone
        // screens. Their raw RGB values exercise camera blur and similar symbols.
        let fixtures = try JSONDecoder().decode([IconFixture].self, from: Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1])))
        for fixture in fixtures {
            let pixels = Array(Data(base64Encoded: fixture.rgba)!)
            check(pixels.count == fixture.width * fixture.height * 4, "fixture buffer dimensions")
            var canvas = Canvas()
            canvas.paste(pixels, width: fixture.width, height: fixture.height, x: 180, y: 100)
            check(canvas.detect().count == fixture.expected, "real icon crop: \(fixture.name)")
            check(KXVision.symbols(in: canvas.image()).count == fixture.expected,
                  "shared image pipeline with real icon crop: \(fixture.name)")
        }
        print("Point checks passed: six-cell geometry, tint, negative shapes, image orientation, 4 real lockers and 6 similar non-Point icons.")
    }
}
