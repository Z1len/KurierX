// A narrow native OCR smoke test. All text is fictional, drawn here at runtime.
// It tests production Vision boxes and parser geometry, not camera/photo quality.
private struct VisionLayoutIssue: Error, CustomStringConvertible {
    let description: String
}

private func requireLayout(_ condition: @autoclosure () -> Bool, _ message: String) throws {
    guard condition() else { throw VisionLayoutIssue(description: "Vision layout smoke: " + message) }
}

private final class MockScreen {
    let context: CGContext
    let width: Int
    let height: Int

    init(width: Int, height: Int) throws {
        self.width = width; self.height = height
        guard let context = CGContext(data: nil, width: width, height: height,
            bitsPerComponent: 8, bytesPerRow: width * 4, space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue | CGBitmapInfo.byteOrder32Big.rawValue)
        else { throw VisionLayoutIssue(description: "Could not create the fictional screen") }
        self.context = context
        context.setFillColor(CGColor(gray: 0.96, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: CGFloat(width), height: CGFloat(height)))
        context.setAllowsAntialiasing(true)
        context.setShouldAntialias(true)
        context.textMatrix = .identity
    }

    func text(_ value: String, x: CGFloat, top: CGFloat, size: CGFloat = 32,
              bold: Bool = false, right: Bool = false, centered: Bool = false) {
        let font = CTFontCreateWithName((bold ? "HelveticaNeue-Bold" : "HelveticaNeue") as CFString, size, nil)
        let attributes: [NSAttributedString.Key: Any] = [
            NSAttributedString.Key(rawValue: kCTFontAttributeName as String): font,
            NSAttributedString.Key(rawValue: kCTForegroundColorAttributeName as String): CGColor(gray: 0.08, alpha: 1)
        ]
        let line = CTLineCreateWithAttributedString(NSAttributedString(string: value, attributes: attributes))
        let length = CGFloat(CTLineGetTypographicBounds(line, nil, nil, nil))
        let offset = right ? length : centered ? length / 2 : 0
        context.textPosition = CGPoint(x: x - offset, y: CGFloat(height) - top - CTFontGetAscent(font))
        CTLineDraw(line, context)
    }

    func card(top: CGFloat, name: String, address: String, delivered: String, window: String,
              packages: String, price: String, tip: String) {
        let rect = CGRect(x: 32, y: CGFloat(height) - top - 660, width: CGFloat(width) - 64, height: 660)
        context.setFillColor(CGColor(gray: 1, alpha: 1))
        context.setStrokeColor(CGColor(gray: 0.78, alpha: 1))
        context.setLineWidth(2)
        context.addPath(CGPath(roundedRect: rect, cornerWidth: 18, cornerHeight: 18, transform: nil))
        context.drawPath(using: .fillStroke)

        // Two independent columns; their values are below their labels.
        text("Doručeno v", x: 70, top: top + 28, size: 30)
        text("Objednáno na", x: 580, top: top + 28, size: 30)
        text(delivered, x: 70, top: top + 78, size: 30)
        text(window, x: 580, top: top + 78, size: 30)
        text(name, x: 70, top: top + 158, size: 40, bold: true)
        text(address, x: 70, top: top + 219, size: 32)
        text("Tašky: " + packages, x: 70, top: top + 294, size: 34)

        // Labels form the left column, monetary values the right column.
        // Nonzero prices deliberately differ from both zero and nonzero tips.
        text("Cena", x: 70, top: top + 410, size: 34)
        text(price, x: 920, top: top + 410, size: 34, right: true)
        text("Dýško", x: 70, top: top + 474, size: 34)
        text(tip, x: 920, top: top + 474, size: 34, right: true)
    }

    func image() throws -> CGImage {
        guard let image = context.makeImage() else { throw VisionLayoutIssue(description: "Mock image creation failed") }
        return image
    }
}

private func saveMock(_ image: CGImage, to url: URL) throws {
    guard let destination = CGImageDestinationCreateWithURL(url as CFURL, "public.png" as CFString, 1, nil)
    else { throw VisionLayoutIssue(description: "Mock PNG destination failed") }
    CGImageDestinationAddImage(destination, image, nil)
    guard CGImageDestinationFinalize(destination) else { throw VisionLayoutIssue(description: "Mock PNG save failed") }
}

private func logBoxes(_ boxes: [KXBox], title: String) -> String {
    let lines = boxes.sorted { $0.rect.midY < $1.rect.midY }.map { box in
        String(format: "x=%.3f y=%.3f w=%.3f h=%.3f %@", Double(box.rect.minX), Double(box.rect.minY),
               Double(box.rect.width), Double(box.rect.height), box.symbol ?? box.text)
    }
    return title + "\n" + lines.joined(separator: "\n") + "\n"
}

@main private struct VisionLayoutChecks {
    static func main() throws {
        let output = URL(fileURLWithPath: CommandLine.arguments[1], isDirectory: true)
        let screen = try MockScreen(width: 1000, height: 1660)
        screen.text("Historie zakázek", x: 70, top: 28, size: 38, bold: true)
        screen.card(top: 110, name: "Alena Testova", address: "Testovaci 12, Praha 160 00",
                    delivered: "31.12.2026 10:15", window: "10:00 - 11:00",
                    packages: "A(2) - C(1) - F(1) - (4)", price: "1 257 Kč", tip: "25 Kč")
        screen.card(top: 850, name: "Boris Ukazkovy", address: "Ukazkova 24, Praha 169 00",
                    delivered: "31.12.2026 10:27", window: "10:15 - 11:15",
                    packages: "A(0) - C(2) - F(1) - (3)", price: "846 Kč", tip: "0 Kč")
        screen.text("Historie zakázek", x: 70, top: 1580, size: 30)
        let image = try screen.image()
        try saveMock(image, to: output.appendingPathComponent("vision-layout-history.png"))
        let boxes = try KXVision.read(image, orientation: .up)
        let batch = KXScanBatch(boxes: boxes)
        let debug = output.appendingPathComponent("vision-layout-observed.txt")
        try logBoxes(boxes, title: "FICTIONAL HISTORY MOCK — production Vision observations")
            .write(to: debug, atomically: true, encoding: .utf8)

        try requireLayout(batch.cards.count == 2, "expected two cards; headings and prices must not create orders (got \(batch.cards.count))")
        let first = batch.cards[0], second = batch.cards[1]
        try requireLayout(KXOrderIdentity.nameKey(first.name) == "alena testova" &&
                          KXOrderIdentity.nameKey(second.name) == "boris ukazkovy", "top-to-bottom client order or names changed")
        try requireLayout(first.key == KXScanCard.canonical("Testovaci 12, Praha 160 00") &&
                          second.key == KXScanCard.canonical("Ukazkova 24, Praha 169 00"), "an address crossed into the next card")
        try requireLayout(first.bags == 4 && second.bags == 3, "A/C/F totals were lost or mixed between clients")
        try requireLayout(first.tip == 2_500 && second.tip == 0, "Cena was mistaken for Dýško, or explicit zero tip was lost")
        try requireLayout(first.completedDay == "2026-12-31" && second.completedDay == "2026-12-31",
                          "the actual delivery date was not retained from the left column")
        try requireLayout(first.completedMinute == 615 && second.completedMinute == 627,
                          "the planned delivery window replaced the actual delivered time")
        try requireLayout(KXText.clean(first.window).replacingOccurrences(of: " ", with: "") == "10:00-11:00" &&
                          KXText.clean(second.window).replacingOccurrences(of: " ", with: "") == "10:15-11:15",
                          "the planned window must remain separate from the actual delivered time")
        try requireLayout(batch.frames.count == 2 && batch.frames[0].maxY < batch.frames[1].minY,
                          "the two complete client rectangles overlap")
        try requireLayout(batch.cards.allSatisfy { $0.isRohlikPoint != true }, "plain text/white cards must not create Point symbols")

        // A second tiny mock checks the same real OCR path for the route's columnar norm grid.
        let norm = try MockScreen(width: 1000, height: 500)
        norm.text("Trasa", x: 70, top: 30, size: 38, bold: true)
        norm.text("Zbýv. zakázek", x: 255, top: 130, size: 32, centered: true)
        norm.text("Zbývající trasa", x: 745, top: 130, size: 32, centered: true)
        norm.text("18", x: 255, top: 205, size: 54, bold: true, centered: true)
        norm.text("44 km", x: 745, top: 205, size: 54, bold: true, centered: true)
        let normImage = try norm.image()
        try saveMock(normImage, to: output.appendingPathComponent("vision-layout-norm.png"))
        let normBoxes = try KXVision.read(normImage, orientation: .up)
        let normBatch = KXScanBatch(boxes: normBoxes)
        let originalLog = try String(contentsOf: debug, encoding: .utf8)
        try (originalLog + "\n" + logBoxes(normBoxes, title: "FICTIONAL NORM MOCK — production Vision observations"))
            .write(to: debug, atomically: true, encoding: .utf8)
        try requireLayout(normBatch.orders == 18 && normBatch.kilometers == 44, "the norm grid did not retain 18 orders / 44 km")
        try requireLayout(normBatch.cards.isEmpty, "norm-grid captions or amounts were accepted as customers")
        print("Native Vision layout smoke passed: 2 fictional cards, actual dates/times, A/C/F totals, separate Cena/Dýško and 18-order / 44-km grid.")
    }
}
