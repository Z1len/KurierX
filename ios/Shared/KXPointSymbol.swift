import Foundation
import CoreGraphics

/// Local visual evidence for the Rohlík Point locker symbol. This does not read
/// customer text or infer a delivery location from an address. The icon has six
/// enclosed cells in two columns and three rows; payment/plus/receipt icons do not.
enum KXPointSymbol {
    struct Match {
        let rect: CGRect // normalized coordinates, origin at the top-left
        let confidence: Float
    }

    private struct Hole {
        let area: Int
        let x: Double
        let y: Double
    }

    /// RGBA8 rows in display order. The caller limits the longer side to 1280 px.
    /// Kept separate from Vision so the exact detector can run against small,
    /// nonpersonal icon fixtures and synthetic shapes on CI.
    static func detect(rgba: [UInt8], width: Int, height: Int, rowBytes: Int) -> [Match] {
        guard width >= 10, height >= 10, width <= 2048, height <= 2048,
              rowBytes >= width * 4, rgba.count >= rowBytes * height else { return [] }
        let size = width * height
        var green = [UInt8](repeating: 0, count: size)
        var light = [UInt8](repeating: 0, count: size)
        for y in 0..<height {
            for x in 0..<width {
                let offset = y * rowBytes + x * 4
                let r = Int(rgba[offset]), g = Int(rgba[offset + 1]), b = Int(rgba[offset + 2])
                let index = y * width + x
                light[index] = UInt8(g)
                if g >= 80, g - r >= 10, g - b >= 8, 100 * g >= 106 * r, 100 * g >= 103 * b {
                    green[index] = 1
                }
            }
        }

        var visited = [UInt8](repeating: 0, count: size)
        var queue: [Int] = []
        var results: [Match] = []
        let maximum = Int(Double(min(width, height)) * 0.13)
        for start in 0..<size where green[start] == 1 && visited[start] == 0 {
            queue.removeAll(keepingCapacity: true)
            queue.append(start); visited[start] = 1
            var cursor = 0
            var minX = start % width, maxX = minX, minY = start / width, maxY = minY
            while cursor < queue.count {
                let index = queue[cursor]; cursor += 1
                let x = index % width, y = index / width
                minX = min(minX, x); maxX = max(maxX, x)
                minY = min(minY, y); maxY = max(maxY, y)
                for dy in -1...1 {
                    let yy = y + dy
                    guard yy >= 0, yy < height else { continue }
                    for dx in -1...1 {
                        let xx = x + dx
                        guard xx >= 0, xx < width else { continue }
                        let next = yy * width + xx
                        if green[next] == 1 && visited[next] == 0 {
                            visited[next] = 1; queue.append(next)
                        }
                    }
                }
            }
            let w = maxX - minX + 1, h = maxY - minY + 1
            let ratio = Double(w) / Double(h)
            guard min(w, h) >= 10, max(w, h) <= maximum, (0.55...1.8).contains(ratio), queue.count >= 30 else { continue }
            var brightness: [UInt8] = []
            var localGreen = [UInt8](repeating: 0, count: w * h)
            var localLight = [UInt8](repeating: 0, count: w * h)
            for y in 0..<h {
                for x in 0..<w {
                    let global = (minY + y) * width + minX + x, local = y * w + x
                    localGreen[local] = green[global]; localLight[local] = light[global]
                    if green[global] == 1 { brightness.append(light[global]) }
                }
            }
            brightness.sort()
            guard !brightness.isEmpty else { continue }
            let peak = Double(brightness[Int(Double(brightness.count - 1) * 0.93)])
            var passes = 0
            // Screen glare and camera blur fill the small cells at low thresholds.
            // Test a bounded set of relative thresholds instead of one screen tint.
            for fraction in [0.58, 0.65, 0.72, 0.79, 0.86] {
                let ink = localGreen.indices.map { localGreen[$0] == 1 && Double(localLight[$0]) >= peak * fraction }
                if isGrid(holes(in: ink, width: w, height: h), width: w, height: h) { passes += 1 }
            }
            guard passes >= 2 else { continue }
            results.append(Match(rect: CGRect(x: Double(minX) / Double(width), y: Double(minY) / Double(height),
                                               width: Double(w) / Double(width), height: Double(h) / Double(height)),
                                 confidence: min(0.96, 0.72 + Float(passes) * 0.045)))
        }
        return results
    }

    private static func holes(in ink: [Bool], width: Int, height: Int) -> [Hole] {
        var visited = [Bool](repeating: false, count: ink.count)
        var queue: [Int] = []
        var result: [Hole] = []
        for start in ink.indices where !ink[start] && !visited[start] {
            queue.removeAll(keepingCapacity: true)
            queue.append(start); visited[start] = true
            var cursor = 0, sumX = 0, sumY = 0
            var edge = false
            while cursor < queue.count {
                let index = queue[cursor]; cursor += 1
                let x = index % width, y = index / width
                sumX += x; sumY += y
                if x == 0 || y == 0 || x == width - 1 || y == height - 1 { edge = true }
                for (xx, yy) in [(x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)] {
                    guard xx >= 0, yy >= 0, xx < width, yy < height else { continue }
                    let next = yy * width + xx
                    if !ink[next] && !visited[next] { visited[next] = true; queue.append(next) }
                }
            }
            if !edge && queue.count >= 2 {
                result.append(Hole(area: queue.count, x: Double(sumX) / Double(queue.count), y: Double(sumY) / Double(queue.count)))
            }
        }
        return result
    }

    private static func isGrid(_ holes: [Hole], width: Int, height: Int) -> Bool {
        guard holes.count == 6 else { return false }
        for swap in [false, true] {
            let points = holes.map { hole -> (x: Double, y: Double, area: Double) in
                let x = hole.x / Double(width), y = hole.y / Double(height)
                return (swap ? y : x, swap ? x : y, Double(hole.area) / Double(width * height))
            }.sorted { $0.y < $1.y }
            let rows = stride(from: 0, to: 6, by: 2).map { Array(points[$0..<($0 + 2)]).sorted { $0.x < $1.x } }
            if rows.contains(where: { abs($0[0].y - $0[1].y) > 0.10 }) { continue }
            let ys = rows.map { ($0[0].y + $0[1].y) / 2 }
            if !(0.10..<0.36).contains(ys[1] - ys[0]) || !(0.10..<0.36).contains(ys[2] - ys[1]) { continue }
            let xs = [0, 1].map { column in rows.reduce(0.0) { $0 + $1[column].x } / 3 }
            if !(0.20..<0.60).contains(xs[1] - xs[0]) { continue }
            if rows.contains(where: { abs($0[0].x - xs[0]) > 0.10 || abs($0[1].x - xs[1]) > 0.10 }) { continue }
            let areas = points.map { $0.area }
            guard let smallest = areas.min(), let largest = areas.max(), smallest >= 0.0025, largest <= 0.11,
                  largest / smallest <= 5 else { continue }
            return true
        }
        return false
    }
}
