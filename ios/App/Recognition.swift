import Charts
import CryptoKit
import FirebaseCore
import LocalAuthentication
import PhotosUI
import Security
import SwiftData
import SwiftUI
import UIKit
import UniformTypeIdentifiers
import Vision

// MARK: - OCR engine

struct OCRLine: Identifiable, Hashable {
  let id = UUID()
  let text: String
  let confidence: Float
  /// Normalized rectangle with origin at the top-left.
  let rect: CGRect

  var centerX: CGFloat { rect.midX }
  var centerY: CGFloat { rect.midY }
}

struct OCRDocument {
  let lines: [OCRLine]
  let text: String
  let confidence: Double
}

enum OCRService {
  static func recognize(_ image: UIImage) async throws -> OCRDocument {
    guard let cgImage = image.cgImage else { throw OCRError.invalidImage }

    return try await withCheckedThrowingContinuation { continuation in
      let request = VNRecognizeTextRequest { request, error in
        if let error {
          continuation.resume(throwing: error)
          return
        }

        let observations = (request.results as? [VNRecognizedTextObservation]) ?? []
        let lines = observations.compactMap { observation -> OCRLine? in
          guard let candidate = observation.topCandidates(1).first else { return nil }
          let box = observation.boundingBox
          let topOrigin = CGRect(
            x: box.minX,
            y: 1.0 - box.maxY,
            width: box.width,
            height: box.height
          )
          return OCRLine(
            text: candidate.string.trimmingCharacters(in: .whitespacesAndNewlines),
            confidence: candidate.confidence,
            rect: topOrigin
          )
        }
        .filter { !$0.text.isEmpty }
        .sorted {
          if abs($0.rect.minY - $1.rect.minY) > 0.012 {
            return $0.rect.minY < $1.rect.minY
          }
          return $0.rect.minX < $1.rect.minX
        }

        let text = lines.map(\.text).joined(separator: "\n")
        let confidence =
          lines.isEmpty
          ? 0
          : Double(lines.map { $0.confidence }.reduce(0, +)) / Double(lines.count)
        continuation.resume(
          returning: OCRDocument(
            lines: lines,
            text: text,
            confidence: confidence
          )
        )
      }

      request.recognitionLevel = .accurate
      request.usesLanguageCorrection = true
      let supported = (try? request.supportedRecognitionLanguages()) ?? []
      let preferred = ["ru-RU", "uk-UA", "cs-CZ", "en-US"].filter { supported.contains($0) }
      if !preferred.isEmpty { request.recognitionLanguages = preferred }
      request.minimumTextHeight = 0.008

      let handler = VNImageRequestHandler(
        cgImage: cgImage, orientation: cgOrientation(image.imageOrientation))
      do {
        try handler.perform([request])
      } catch {
        continuation.resume(throwing: error)
      }
    }
  }

  private static func cgOrientation(_ orientation: UIImage.Orientation)
    -> CGImagePropertyOrientation
  {
    switch orientation {
    case .up: return .up
    case .down: return .down
    case .left: return .left
    case .right: return .right
    case .upMirrored: return .upMirrored
    case .downMirrored: return .downMirrored
    case .leftMirrored: return .leftMirrored
    case .rightMirrored: return .rightMirrored
    @unknown default: return .up
    }
  }
}

enum OCRError: LocalizedError {
  case invalidImage
  case noText

  var errorDescription: String? {
    switch self {
    case .invalidImage: return "Не удалось прочитать изображение."
    case .noText: return "На изображении не найден текст."
    }
  }
}

struct CalendarImportDraft: Identifiable, Hashable {
  var id = UUID()
  var date: Date
  var startMinutes: Int
  var rings: Int
  var warehouse: Warehouse
  var confidence: Double
}

struct CalendarParseResult {
  var month: Date
  var entries: [CalendarImportDraft]
  var warnings: [String]
  var rawText: String
}

enum CalendarOCRParser {
  private static let monthNames: [String: Int] = [
    "january": 1, "jan": 1, "январ": 1, "leden": 1,
    "february": 2, "feb": 2, "феврал": 2, "unor": 2,
    "march": 3, "mar": 3, "март": 3, "brezen": 3,
    "april": 4, "apr": 4, "апрел": 4, "duben": 4,
    "may": 5, "май": 5, "kveten": 5,
    "june": 6, "jun": 6, "июн": 6, "cerven": 6,
    "july": 7, "jul": 7, "июл": 7, "cervenec": 7,
    "august": 8, "aug": 8, "август": 8, "srpen": 8,
    "september": 9, "sep": 9, "сентябр": 9, "zari": 9,
    "october": 10, "oct": 10, "октябр": 10, "rijen": 10,
    "november": 11, "nov": 11, "ноябр": 11, "listopad": 11,
    "december": 12, "dec": 12, "декабр": 12, "prosinec": 12,
  ]

  private static let compactSchedule = try! NSRegularExpression(
    pattern: #"(?i)(?:(CH|HP|L)\s*)?(\d{1,2})\s*[:.]\s*(\d{2})\s*[-–—]?\s*(\d{1,2})\s*[kк]"#
  )
  private static let timeRegex = try! NSRegularExpression(
    pattern: #"(?i)(CH|HP|L)?\s*(\d{1,2})\s*[:.]\s*(\d{2})"#
  )
  private static let ringsRegex = try! NSRegularExpression(
    pattern: #"(?i)(\d{1,2})\s*[kк]"#
  )

  static func parse(_ document: OCRDocument, fallbackMonth: Date = Date.now) -> CalendarParseResult
  {
    let detectedMonth =
      findMonth(document) ?? Calendar.current.dateInterval(of: .month, for: fallbackMonth)?.start
      ?? fallbackMonth
    let monthStart =
      Calendar.current.dateInterval(of: .month, for: detectedMonth)?.start ?? detectedMonth
    let numberOfDays = Calendar.current.range(of: .day, in: .month, for: monthStart)?.count ?? 31
    let monthLine = document.lines.first { line in
      let normalized = ascii(line.text).lowercased()
      return monthNames.keys.contains { normalized.contains($0) }
    }
    let monthBottom = monthLine?.rect.maxY ?? 0

    let dayLines: [(day: Int, line: OCRLine)] = document.lines.compactMap { line in
      guard line.rect.minY > monthBottom,
        let day = Int(line.text.trimmingCharacters(in: .whitespacesAndNewlines)),
        (1...numberOfDays).contains(day)
      else { return nil }
      return (day, line)
    }

    var entries: [CalendarImportDraft] = []
    var warnings: [String] = []

    if !dayLines.isEmpty {
      let firstWeekday = mondayBasedWeekday(monthStart)
      let detected = dayLines.map { item -> DetectedDay in
        let index = firstWeekday + item.day - 1
        return DetectedDay(day: item.day, column: index % 7, row: index / 7, line: item.line)
      }

      let xStep = inferXStep(detected: detected, document: document)
      let yStep = inferYStep(detected: detected)
      let xOrigin = estimateOrigin(
        values: Dictionary(grouping: detected, by: \.column)
          .compactMapValues { average($0.map { Double($0.line.centerX) }) },
        step: xStep
      )
      let yOrigin = estimateOrigin(
        values: Dictionary(grouping: detected, by: \.row)
          .compactMapValues { average($0.map { Double($0.line.centerY) }) },
        step: yStep
      )

      for day in 1...numberOfDays {
        let index = firstWeekday + day - 1
        let column = index % 7
        let row = index / 7
        let known = detected.first { $0.day == day }
        let centerX = known.map { Double($0.line.centerX) } ?? xOrigin + Double(column) * xStep
        let dayY = known.map { Double($0.line.centerY) } ?? yOrigin + Double(row) * yStep
        let left = centerX - xStep * 0.54
        let right = centerX + xStep * 0.54
        let top = (known.map { Double($0.line.rect.maxY) } ?? dayY) - 0.005
        let bottom = dayY + yStep * 0.85

        let cellLines = document.lines
          .filter {
            Double($0.centerX) >= left && Double($0.centerX) <= right
              && Double($0.centerY) >= top && Double($0.centerY) <= bottom
          }
          .filter { $0.text.trimmingCharacters(in: .whitespacesAndNewlines) != String(day) }
          .sorted {
            if abs($0.rect.minY - $1.rect.minY) > 0.008 {
              return $0.rect.minY < $1.rect.minY
            }
            return $0.rect.minX < $1.rect.minX
          }

        let cellText = cellLines.map { cleanup($0.text) }.joined(separator: " ")
        let schedules = parseSchedules(cellText)
        for schedule in schedules {
          guard let date = Calendar.current.date(byAdding: .day, value: day - 1, to: monthStart)
          else { continue }
          entries.append(
            CalendarImportDraft(
              date: date,
              startMinutes: schedule.hour * 60 + schedule.minute,
              rings: schedule.rings,
              warehouse: schedule.warehouse,
              confidence: min(
                1,
                document.confidence * 0.75 + (known == nil ? 0.04 : 0.14)
                  + (schedule.exact ? 0.08 : 0.03))
            )
          )
        }
      }
    }

    if entries.isEmpty {
      entries = sequentialFallback(
        document: document, monthStart: monthStart, numberOfDays: numberOfDays)
      if !entries.isEmpty {
        warnings.append(
          "График распознан запасным способом. Обязательно проверьте каждую дату перед сохранением."
        )
      }
    }

    let unique = Dictionary(grouping: entries) {
      "\(KXFormat.shortDate($0.date))|\($0.startMinutes)|\($0.warehouse.rawValue)"
    }
    .compactMap { $0.value.first }
    .sorted {
      if $0.date != $1.date { return $0.date < $1.date }
      return $0.startMinutes < $1.startMinutes
    }

    if unique.isEmpty {
      warnings.append(
        "OCR не нашёл рабочие блоки вида 06:00 · 4K. Сделайте скрин без обрезки и повторите импорт."
      )
    }
    if dayLines.count < max(7, numberOfDays / 3) {
      warnings.append("OCR увидел мало номеров дней. Проверьте, что весь календарь попал в кадр.")
    }

    return CalendarParseResult(
      month: monthStart,
      entries: unique,
      warnings: warnings,
      rawText: document.text
    )
  }

  private struct DetectedDay {
    let day: Int
    let column: Int
    let row: Int
    let line: OCRLine
  }

  private struct Schedule {
    let hour: Int
    let minute: Int
    let rings: Int
    let warehouse: Warehouse
    let exact: Bool
  }

  private static func findMonth(_ document: OCRDocument) -> Date? {
    let normalized = ascii(document.text).lowercased()
    guard let month = monthNames.first(where: { normalized.contains($0.key) })?.value else {
      return nil
    }
    let yearRegex = try! NSRegularExpression(pattern: #"\b(20\d{2})\b"#)
    let range = NSRange(normalized.startIndex..<normalized.endIndex, in: normalized)
    guard let match = yearRegex.firstMatch(in: normalized, range: range),
      let yearRange = Range(match.range(at: 1), in: normalized),
      let year = Int(normalized[yearRange])
    else { return nil }
    return Calendar.current.date(from: DateComponents(year: year, month: month, day: 1))
  }

  private static func parseSchedules(_ text: String) -> [Schedule] {
    let range = NSRange(text.startIndex..<text.endIndex, in: text)
    let compact = compactSchedule.matches(in: text, range: range).compactMap { match -> Schedule? in
      func group(_ index: Int) -> String {
        guard let r = Range(match.range(at: index), in: text) else { return "" }
        return String(text[r])
      }
      guard let hour = Int(group(2)), let minute = Int(group(3)), let rings = Int(group(4)),
        (0...23).contains(hour), (0...59).contains(minute), (1...20).contains(rings)
      else { return nil }
      return Schedule(
        hour: hour,
        minute: minute,
        rings: rings,
        warehouse: warehouse(code: group(1)),
        exact: true
      )
    }
    if !compact.isEmpty { return compact }

    let times = timeRegex.matches(in: text, range: range).compactMap {
      match -> (Int, Int, Warehouse)? in
      func group(_ index: Int) -> String {
        guard let r = Range(match.range(at: index), in: text) else { return "" }
        return String(text[r])
      }
      guard let hour = Int(group(2)), let minute = Int(group(3)),
        (0...23).contains(hour), (0...59).contains(minute)
      else { return nil }
      return (hour, minute, warehouse(code: group(1)))
    }
    let rings = ringsRegex.matches(in: text, range: range).compactMap { match -> Int? in
      guard let r = Range(match.range(at: 1), in: text), let value = Int(text[r]),
        (1...20).contains(value)
      else { return nil }
      return value
    }
    return zip(times, rings).map {
      Schedule(hour: $0.0.0, minute: $0.0.1, rings: $0.1, warehouse: $0.0.2, exact: false)
    }
  }

  private static func sequentialFallback(document: OCRDocument, monthStart: Date, numberOfDays: Int)
    -> [CalendarImportDraft]
  {
    var currentDay: Int?
    var result: [CalendarImportDraft] = []
    for line in document.lines {
      let value = cleanup(line.text)
      if let day = Int(value), (1...numberOfDays).contains(day) {
        currentDay = day
        continue
      }
      guard let day = currentDay else { continue }
      let schedules = parseSchedules(value)
      for schedule in schedules {
        guard let date = Calendar.current.date(byAdding: .day, value: day - 1, to: monthStart)
        else { continue }
        result.append(
          CalendarImportDraft(
            date: date,
            startMinutes: schedule.hour * 60 + schedule.minute,
            rings: schedule.rings,
            warehouse: schedule.warehouse,
            confidence: max(0.35, document.confidence * 0.55)
          )
        )
      }
    }
    return result
  }

  private static func mondayBasedWeekday(_ date: Date) -> Int {
    let weekday = Calendar.current.component(.weekday, from: date)
    return (weekday + 5) % 7
  }

  private static func inferXStep(detected: [DetectedDay], document: OCRDocument) -> Double {
    let centers = Dictionary(grouping: detected, by: \.column)
      .compactMapValues { average($0.map { Double($0.line.centerX) }) }
      .sorted { $0.key < $1.key }
      .map(\.value)
    let diffs = zip(centers, centers.dropFirst()).map { $1 - $0 }.filter { $0 > 0.02 }.sorted()
    if !diffs.isEmpty { return diffs[diffs.count / 2] }
    let minX = document.lines.map { Double($0.rect.minX) }.min() ?? 0
    let maxX = document.lines.map { Double($0.rect.maxX) }.max() ?? 1
    return max(0.09, (maxX - minX) / 7.0)
  }

  private static func inferYStep(detected: [DetectedDay]) -> Double {
    let centers = Dictionary(grouping: detected, by: \.row)
      .compactMapValues { average($0.map { Double($0.line.centerY) }) }
      .sorted { $0.key < $1.key }
      .map(\.value)
    let diffs = zip(centers, centers.dropFirst()).map { $1 - $0 }.filter { $0 > 0.03 }.sorted()
    return diffs.isEmpty ? 0.13 : diffs[diffs.count / 2]
  }

  private static func estimateOrigin(values: [Int: Double], step: Double) -> Double {
    let estimates = values.map { Double($0.key) * -step + $0.value }
    return average(estimates) ?? 0
  }

  private static func average(_ values: [Double]) -> Double? {
    guard !values.isEmpty else { return nil }
    return values.reduce(0, +) / Double(values.count)
  }

  private static func warehouse(code: String) -> Warehouse {
    switch code.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
    case "OP": return .opatovice
    case "CH": return .chrastany
    case "HP": return .horniPocernice
    default: return .liboc
    }
  }

  private static func cleanup(_ value: String) -> String {
    value
      .replacingOccurrences(of: "■", with: " ")
      .replacingOccurrences(of: "▪", with: " ")
      .replacingOccurrences(of: "□", with: " ")
      .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
      .trimmingCharacters(in: .whitespacesAndNewlines)
  }

  private static func ascii(_ value: String) -> String {
    value.folding(
      options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "cs_CZ"))
  }
}

struct CustomerDraft: Identifiable, Hashable {
  var id = UUID()
  var photoOrder: Int
  var position: Int
  var firstName: String
  var lastName: String
  var address: String
  var normalizedAddress: String = ""
  var addressVerified = false
  var bags: Int
  var tipsHellers: Int64
}

enum CustomerOCRParser {
  static func parse(documents: [OCRDocument]) -> [CustomerDraft] {
    var drafts: [CustomerDraft] = []
    for (photoIndex, document) in documents.enumerated() {
      let lines = document.lines.map { clean($0.text) }.filter { !$0.isEmpty }
      var used = Set<Int>()
      var localPosition = 0

      for index in lines.indices {
        let line = lines[index]
        guard looksLikeAddress(line) else { continue }
        let nameIndex = stride(from: index - 1, through: max(0, index - 3), by: -1)
          .first { candidate in
            !used.contains(candidate)
              && looksLikeName(lines[candidate])
              && !looksLikeAddress(lines[candidate])
          }
        let name = nameIndex.map { lines[$0] } ?? "Клиент \(drafts.count + 1)"
        if let nameIndex { used.insert(nameIndex) }
        used.insert(index)

        let components = splitName(name)
        let nearby = lines[index...min(lines.count - 1, index + 3)].joined(separator: " ")
        drafts.append(
          CustomerDraft(
            photoOrder: photoIndex,
            position: localPosition,
            firstName: components.first,
            lastName: components.last,
            address: line,
            bags: parseBags(nearby),
            tipsHellers: parseMoney(nearby)
          )
        )
        localPosition += 1
      }

      if localPosition == 0 {
        var index = 0
        while index + 1 < lines.count {
          let name = lines[index]
          let address = lines[index + 1]
          if looksLikeName(name) && address.count > 5 {
            let components = splitName(name)
            drafts.append(
              CustomerDraft(
                photoOrder: photoIndex,
                position: localPosition,
                firstName: components.first,
                lastName: components.last,
                address: address,
                bags: 0,
                tipsHellers: 0
              )
            )
            localPosition += 1
            index += 2
          } else {
            index += 1
          }
        }
      }
    }
    return drafts
  }

  private static func clean(_ text: String) -> String {
    text.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
      .trimmingCharacters(in: .whitespacesAndNewlines)
  }

  private static func looksLikeAddress(_ text: String) -> Bool {
    let lower = text.lowercased()
    let hasNumber = lower.range(of: #"\d{1,5}(?:/\d{1,5})?"#, options: .regularExpression) != nil
    let hasStreetLetters =
      lower.range(
        of: #"[a-záčďéěíňóřšťúůýž]{3,}"#, options: [.regularExpression, .caseInsensitive]) != nil
    let excluded =
      lower.contains("kč") || lower.contains("czk") || lower.contains("objed")
      || lower.contains("заказ")
    return hasNumber && hasStreetLetters && !excluded
  }

  private static func looksLikeName(_ text: String) -> Bool {
    let words = text.split(separator: " ")
    return words.count >= 1 && words.count <= 4 && !text.contains(":") && text.count <= 60
  }

  private static func splitName(_ value: String) -> (first: String, last: String) {
    let words = value.split(separator: " ").map(String.init)
    guard let first = words.first else { return ("", "") }
    return (first, words.dropFirst().joined(separator: " "))
  }

  private static func parseBags(_ value: String) -> Int {
    let regex = try! NSRegularExpression(
      pattern: #"(?i)(\d{1,2})\s*(?:bags?|paket|balik|ta[sš]ek|пакет)"#)
    let range = NSRange(value.startIndex..<value.endIndex, in: value)
    guard let match = regex.firstMatch(in: value, range: range),
      let numberRange = Range(match.range(at: 1), in: value)
    else { return 0 }
    return Int(value[numberRange]) ?? 0
  }

  private static func parseMoney(_ value: String) -> Int64 {
    let regex = try! NSRegularExpression(pattern: #"(?i)(\d{1,5}(?:[.,]\d{1,2})?)\s*(?:k[cč]|czk)"#)
    let range = NSRange(value.startIndex..<value.endIndex, in: value)
    guard let match = regex.firstMatch(in: value, range: range),
      let numberRange = Range(match.range(at: 1), in: value)
    else { return 0 }
    let amount = Double(value[numberRange].replacingOccurrences(of: ",", with: ".")) ?? 0
    return Int64(amount * 100)
  }
}

struct RouteOCRResult {
  var orders: Int?
  var distanceKm: Double?
  var externalRouteID: String?
}

enum RouteOCRParser {
  static func parse(_ text: String) -> RouteOCRResult {
    let orders = firstInteger(
      in: text,
      patterns: [
        #"(?i)(\d{1,3})\s*(?:заказ|objedn|orders?)"#,
        #"(?i)(?:заказ|objedn|orders?)[^\d]{0,12}(\d{1,3})"#,
      ]
    )
    let km = firstDouble(
      in: text,
      patterns: [
        #"(?i)(\d{1,4}(?:[.,]\d+)?)\s*km"#,
        #"(?i)(?:kilometr|километраж)[^\d]{0,12}(\d{1,4}(?:[.,]\d+)?)"#,
      ]
    )
    let routeID = firstString(
      in: text, pattern: #"(?i)(?:route|trasa|трасса)\s*[#:]?\s*([A-Z0-9-]{3,20})"#)
    return RouteOCRResult(orders: orders, distanceKm: km, externalRouteID: routeID)
  }

  private static func firstInteger(in text: String, patterns: [String]) -> Int? {
    for pattern in patterns {
      if let value = firstString(in: text, pattern: pattern), let integer = Int(value) {
        return integer
      }
    }
    return nil
  }

  private static func firstDouble(in text: String, patterns: [String]) -> Double? {
    for pattern in patterns {
      if let value = firstString(in: text, pattern: pattern) {
        return Double(value.replacingOccurrences(of: ",", with: "."))
      }
    }
    return nil
  }

  private static func firstString(in text: String, pattern: String) -> String? {
    let regex = try! NSRegularExpression(pattern: pattern)
    let range = NSRange(text.startIndex..<text.endIndex, in: text)
    guard let match = regex.firstMatch(in: text, range: range),
      let resultRange = Range(match.range(at: 1), in: text)
    else { return nil }
    return String(text[resultRange])
  }
}

struct FinanceOCRResult {
  var amountHellers: Int64?
  var description: String
  var date: Date?
}

enum FinanceOCRParser {
  static func parse(_ text: String) -> FinanceOCRResult {
    let normalized = text.replacingOccurrences(of: " ", with: " ")
    let amountRegex = try! NSRegularExpression(
      pattern: #"(?i)([-+]?\d{1,6}(?:[.,]\d{1,2})?)\s*(?:k[cč]|czk)"#)
    let range = NSRange(normalized.startIndex..<normalized.endIndex, in: normalized)
    var amount: Int64?
    if let match = amountRegex.firstMatch(in: normalized, range: range),
      let r = Range(match.range(at: 1), in: normalized)
    {
      amount = Int64((Double(normalized[r].replacingOccurrences(of: ",", with: ".")) ?? 0) * 100)
    }
    return FinanceOCRResult(
      amountHellers: amount.map(abs),
      description:
        normalized
        .split(separator: "\n")
        .prefix(4)
        .joined(separator: " · "),
      date: parseDate(normalized)
    )
  }

  private static func parseDate(_ text: String) -> Date? {
    let regex = try! NSRegularExpression(pattern: #"\b(\d{1,2})[./-](\d{1,2})[./-](20\d{2})\b"#)
    let range = NSRange(text.startIndex..<text.endIndex, in: text)
    guard let match = regex.firstMatch(in: text, range: range) else { return nil }
    func number(_ index: Int) -> Int? {
      guard let r = Range(match.range(at: index), in: text) else { return nil }
      return Int(text[r])
    }
    guard let day = number(1), let month = number(2), let year = number(3) else { return nil }
    return Calendar.current.date(from: DateComponents(year: year, month: month, day: day))
  }
}

struct StatsOCRResult {
  var cumulativeOrders: Int?
  var cumulativeTipsHellers: Int64?
}

enum StatsOCRParser {
  static func parse(_ text: String) -> StatsOCRResult {
    let orderPatterns = [
      #"(?i)(?:orders?|objedn|заказ)[^\d]{0,20}(\d[\d\s]{1,8})"#,
      #"(?i)(\d[\d\s]{1,8})[^\n]{0,20}(?:orders?|objedn|заказ)"#,
    ]
    var orders: Int?
    for pattern in orderPatterns {
      let regex = try! NSRegularExpression(pattern: pattern)
      let range = NSRange(text.startIndex..<text.endIndex, in: text)
      if let match = regex.firstMatch(in: text, range: range),
        let r = Range(match.range(at: 1), in: text)
      {
        orders = Int(text[r].replacingOccurrences(of: " ", with: ""))
        break
      }
    }
    let finance = FinanceOCRParser.parse(text)
    return StatsOCRResult(cumulativeOrders: orders, cumulativeTipsHellers: finance.amountHellers)
  }
}

// MARK: - Official RÚIAN address service

struct RuianSuggestion: Identifiable, Hashable {
  let id = UUID()
  let text: String
  let magicKey: String?
}

actor RuianAddressService {
  static let shared = RuianAddressService()
  private let root = "https://ags.cuzk.gov.cz/arcgis/rest/services/RUIAN/MapServer/exts/GeocodeSOE"

  func suggest(_ query: String) async throws -> [RuianSuggestion] {
    let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
    guard trimmed.count >= 3 else { return [] }
    var components = URLComponents(string: root + "/suggest")!
    components.queryItems = [
      URLQueryItem(name: "text", value: trimmed),
      URLQueryItem(name: "maxSuggestions", value: "8"),
      URLQueryItem(name: "f", value: "json"),
    ]
    guard let url = components.url else { return [] }
    let (data, response) = try await URLSession.shared.data(from: url)
    guard (response as? HTTPURLResponse)?.statusCode == 200 else { return [] }
    let decoded = try JSONDecoder().decode(SuggestResponse.self, from: data)
    return decoded.suggestions.map { RuianSuggestion(text: $0.text, magicKey: $0.magicKey) }
  }

  func validate(_ address: String, magicKey: String? = nil) async throws -> String? {
    var components = URLComponents(string: root + "/findAddressCandidates")!
    var queryItems = [
      URLQueryItem(name: "SingleLine", value: address),
      URLQueryItem(name: "maxLocations", value: "5"),
      URLQueryItem(name: "outFields", value: "*"),
      URLQueryItem(name: "f", value: "json"),
    ]
    if let magicKey { queryItems.append(URLQueryItem(name: "magicKey", value: magicKey)) }
    components.queryItems = queryItems
    guard let url = components.url else { return nil }
    let (data, response) = try await URLSession.shared.data(from: url)
    guard (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
    let decoded = try JSONDecoder().decode(CandidateResponse.self, from: data)
    return decoded.candidates
      .sorted { $0.score > $1.score }
      .first { $0.score >= 70 }?
      .address
  }

  static func normalize(_ value: String) -> String {
    value.folding(
      options: [.diacriticInsensitive, .caseInsensitive], locale: Locale(identifier: "cs_CZ")
    )
    .lowercased()
    .replacingOccurrences(of: #"[^a-z0-9 ]+"#, with: " ", options: .regularExpression)
    .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
    .trimmingCharacters(in: .whitespacesAndNewlines)
  }

  private struct SuggestResponse: Decodable {
    let suggestions: [Suggestion]
  }

  private struct Suggestion: Decodable {
    let text: String
    let magicKey: String?
  }

  private struct CandidateResponse: Decodable {
    let candidates: [Candidate]
  }

  private struct Candidate: Decodable {
    let address: String
    let score: Double
  }
}

// MARK: - System camera picker

struct CameraPicker: UIViewControllerRepresentable {
  @Environment(\.dismiss) private var dismiss
  let onImage: (UIImage) -> Void

  func makeCoordinator() -> Coordinator { Coordinator(parent: self) }

  func makeUIViewController(context: Context) -> UIImagePickerController {
    let controller = UIImagePickerController()
    controller.sourceType =
      UIImagePickerController.isSourceTypeAvailable(.camera) ? .camera : .photoLibrary
    controller.delegate = context.coordinator
    return controller
  }

  func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}

  final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate
  {
    let parent: CameraPicker
    init(parent: CameraPicker) { self.parent = parent }

    func imagePickerController(
      _ picker: UIImagePickerController,
      didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]
    ) {
      if let image = info[.originalImage] as? UIImage { parent.onImage(image) }
      parent.dismiss()
    }

    func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
      parent.dismiss()
    }
  }
}
