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

struct ScannerView: View {
  enum Mode: String, CaseIterable, Identifiable {
    case courierStats = "Статистика курьера"
    case finance = "Бонусы / штрафы"

    var id: String { rawValue }
    var subtitle: String {
      switch self {
      case .courierStats: return "Снимок накопительной статистики"
      case .finance: return "Бонус, компенсация или штраф"
      }
    }
    var icon: String {
      switch self {
      case .courierStats: return "chart.bar.doc.horizontal.fill"
      case .finance: return "banknote.fill"
      }
    }
  }

  @Environment(\.modelContext) private var context
  @Query private var preferences: [AppPreference]

  @State private var mode: Mode = .courierStats
  @State private var selectedPhotos: [PhotosPickerItem] = []
  @State private var showCamera = false
  @State private var busy = false
  @State private var message = ""
  @State private var errorMessage = ""
  @State private var rawOCR = ""

  @State private var cumulativeOrders = ""
  @State private var cumulativeTips = ""

  @State private var financeKind: FinancialKind = .bonus
  @State private var financeAmount = ""
  @State private var financeDescription = ""

  var body: some View {
    ScrollView {
      VStack(spacing: 14) {
        KXHeader(
          title: "Сканер",
          subtitle: "Каждый тип экрана распознаётся отдельно — так надёжнее."
        )
        .padding(.top, 10)

        NavigationLink { LiveScanView() } label: {
          KXSectionRow(title:"Трасса и заказы", subtitle:"Камера, фото из галереи и ручной ввод", icon:"viewfinder")
        }.buttonStyle(.plain)
        ForEach(Mode.allCases) { item in
          Button {
            switchMode(item)
          } label: {
            HStack(spacing: 14) {
              Image(systemName: item.icon)
                .font(.system(size: 24, weight: .semibold))
              VStack(alignment: .leading, spacing: 4) {
                Text(item.rawValue).font(.headline)
                Text(item.subtitle)
                  .font(.caption)
                  .foregroundStyle(
                    mode == item ? Color.white.opacity(0.8) : .secondary
                  )
              }
              Spacer()
            }
            .padding(17)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
              mode == item ? Color.kxPurple : Color.kxSurface2,
              in: RoundedRectangle(cornerRadius: 17, style: .continuous)
            )
            .overlay {
              RoundedRectangle(cornerRadius: 17)
                .stroke(Color.white.opacity(0.05), lineWidth: 1)
            }
          }
          .buttonStyle(.plain)
        }

        HStack(spacing: 12) {
          Button {
            KXKeyboard.dismiss()
            showCamera = true
          } label: {
            Label("Камера", systemImage: "camera.fill")
              .frame(maxWidth: .infinity)
              .frame(height: 52)
          }
          .buttonStyle(.plain)
          .background(Color.kxSurface2, in: RoundedRectangle(cornerRadius: 16))
          .overlay { RoundedRectangle(cornerRadius: 16).stroke(Color.white.opacity(0.13)) }

          PhotosPicker(
            selection: $selectedPhotos,
            maxSelectionCount: 1,
            matching: .images
          ) {
            Label("Галерея", systemImage: "photo.on.rectangle.angled")
              .fontWeight(.semibold)
              .foregroundStyle(Color.kxBackground)
              .frame(maxWidth: .infinity)
              .frame(height: 52)
              .background(Color.kxGreen, in: RoundedRectangle(cornerRadius: 16))
          }
        }

        if busy {
          KXCard {
            HStack {
              ProgressView()
              Text("Распознаю выбранные изображения…")
            }
          }
        }

        modeContent

        KXErrorText(text: errorMessage)
        if !message.isEmpty {
          Label(message, systemImage: "checkmark.circle.fill")
            .foregroundStyle(Color.kxGreen)
            .frame(maxWidth: .infinity, alignment: .leading)
        }

        if !rawOCR.isEmpty {
          DisclosureGroup("Распознанный текст") {
            Text(rawOCR)
              .font(.system(.caption, design: .monospaced))
              .textSelection(.enabled)
              .frame(maxWidth: .infinity, alignment: .leading)
              .padding(.top, 8)
          }
          .padding(16)
          .background(Color.kxSurface, in: RoundedRectangle(cornerRadius: 18))
        }
      }
      .padding(.horizontal, 18)
      .padding(.bottom, 24)
    }
    .kxKeyboardDismissal()
    .kxBackButton()
    .kxDismissKeyboardOnTap()
    .kxPageBackground()
    .navigationBarTitleDisplayMode(.inline)
    .onChange(of: selectedPhotos) { _, items in
      guard !items.isEmpty else { return }
      KXKeyboard.dismiss()
      Task { await processPhotoItems(items) }
    }
    .sheet(isPresented: $showCamera) {
      CameraPicker { image in
        Task { await processImages([image]) }
      }
    }
  }

  @ViewBuilder
  private var modeContent: some View {
    switch mode {
    case .courierStats:
      statsSection
    case .finance:
      financeSection
    }
  }

  private var statsSection: some View {
    VStack(spacing: 14) {
      KXCard {
        VStack(alignment: .leading, spacing: 8) {
          Text("Накопительная статистика").font(.title3.bold())
          Text("Запиши число заказов на момент начала учёта. Оно прибавится к заказам из закрытых трасс.")
            .foregroundStyle(.secondary)
          if let baseline = ordersBaseline {
            LabeledContent("На старте", value: "\(baseline) заказов")
          } else {
            Text("Начальное значение ещё не установлено.").foregroundStyle(.orange)
          }
        }
      }
      KXInput(
        title: "Накопительное количество заказов", text: $cumulativeOrders, keyboard: .numberPad)
      KXInput(
        title: "Накопительные чаевые Kč (необязательно)", text: $cumulativeTips,
        keyboard: .decimalPad)
      if let current = Int(cumulativeOrders), let baseline = ordersBaseline {
        KXCard {
          LabeledContent("Новых заказов", value: "\(max(0, current - baseline))")
            .font(.headline)
        }
      }
      KXPrimaryButton(
        title: "Сохранить статистику",
        icon: "chart.bar.doc.horizontal.fill",
        disabled: (Int(cumulativeOrders) ?? 0) <= 0
      ) {
        KXKeyboard.dismiss()
        saveStatistics()
      }
    }
  }

  private var financeSection: some View {
    VStack(spacing: 14) {
      Picker("Тип", selection: $financeKind) {
        ForEach(FinancialKind.allCases) { Text($0.rawValue).tag($0) }
      }
      .pickerStyle(.segmented)
      KXInput(title: "Сумма Kč", text: $financeAmount, keyboard: .decimalPad)
      KXInput(title: "Комментарий", text: $financeDescription)
      KXPrimaryButton(
        title: "Сохранить операцию",
        icon: "banknote.fill",
        disabled: (Double(financeAmount.replacingOccurrences(of: ",", with: ".")) ?? 0) <= 0
      ) {
        KXKeyboard.dismiss()
        saveFinance()
      }
      Text("Фото сначала распознаётся, затем сумма и описание показываются здесь для проверки.")
        .font(.footnote)
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
  }

  private var ordersBaseline: Int? {
    preferences.first { $0.key == "ordersBaseline" }.flatMap { Int($0.value) }
  }

  private func switchMode(_ newMode: Mode) {
    KXKeyboard.dismiss()
    mode = newMode
    errorMessage = ""
    message = ""
    rawOCR = ""
    selectedPhotos = []
  }

  private func processPhotoItems(_ items: [PhotosPickerItem]) async {
    busy = true
    errorMessage = ""
    message = ""
    defer {
      busy = false
      selectedPhotos = []
    }
    var images: [UIImage] = []
    for item in items {
      if let data = try? await item.loadTransferable(type: Data.self),
        let image = UIImage(data: data)
      {
        images.append(image)
      }
    }
    guard !images.isEmpty else {
      errorMessage = "Не удалось открыть выбранные изображения."
      return
    }
    await processImages(images)
  }

  private func processImages(_ images: [UIImage]) async {
    busy = true
    errorMessage = ""
    message = ""
    defer { busy = false }
    do {
      var documents: [OCRDocument] = []
      for image in images {
        documents.append(try await OCRService.recognize(image))
      }
      guard documents.contains(where: { !$0.lines.isEmpty }) else { throw OCRError.noText }
      rawOCR = documents.map(\.text).joined(separator: "\n\n--- ФОТО ---\n\n")

      switch mode {
      case .courierStats:
        let parsed = StatsOCRParser.parse(rawOCR)
        if let orders = parsed.cumulativeOrders { cumulativeOrders = String(orders) }
        if let tips = parsed.cumulativeTipsHellers { cumulativeTips = String(Double(tips) / 100) }
        message =
          parsed.cumulativeOrders == nil
          ? "OCR завершён. Введите накопительное число вручную."
          : "Статистика распознана. Проверьте значение."
      case .finance:
        let parsed = FinanceOCRParser.parse(rawOCR)
        if let amount = parsed.amountHellers { financeAmount = String(Double(amount) / 100) }
        financeDescription = parsed.description
        message = "Операция распознана. Проверьте сумму и тип."
      }
    } catch {
      errorMessage = error.localizedDescription
    }
  }

  private func saveStatistics() {
    errorMessage = ""
    guard let current = Int(cumulativeOrders), (1...100_000_000).contains(current) else {
      errorMessage = "Введите накопительное количество заказов."
      return
    }
    let entered = Double(cumulativeTips.replacingOccurrences(of: ",", with: ".")) ?? (cumulativeTips.isEmpty ? 0 : -1)
    guard entered >= 0 && entered < 100_000_000 else { errorMessage = "Проверь сумму чаевых."; return }
    let baseline: Int
    if let existing = ordersBaseline {
      baseline = existing
    } else {
      baseline = current
      let preference = AppPreference(key: "ordersBaseline", value: String(current))
      context.insert(preference)
    }
    let tips = Int64((entered * 100).rounded())
    let snapshot = StatisticsSnapshot(
      cumulativeOrders: current,
      cumulativeTipsHellers: tips > 0 ? tips : nil,
      deltaOrders: max(0, current - baseline),
      rawText: rawOCR
    )
    context.insert(snapshot)
    audit(
      context, action: "import", entityType: "statistics", entityID: snapshot.id.uuidString,
      details: "Накопительно \(current), delta \(snapshot.deltaOrders)")
    do {
      try context.save()
      message =
        ordersBaseline == nil
        ? "Начальное значение сохранено · \(current)."
        : "Сохранено новых заказов: \(snapshot.deltaOrders)."
      cumulativeOrders = ""
      cumulativeTips = ""
      rawOCR = ""
    } catch {
      errorMessage = "Не удалось сохранить статистику: \(error.localizedDescription)"
    }
  }

  private func saveFinance() {
    errorMessage = ""
    guard let amount = Double(financeAmount.replacingOccurrences(of: ",", with: ".")), amount > 0, amount < 100_000_000
    else {
      errorMessage = "Введите корректную сумму."
      return
    }
    let entry = FinancialEntry(
      kind: financeKind,
      amountHellers: Int64((amount * 100).rounded()),
      note: financeDescription,
      source: rawOCR.isEmpty ? DataSource.manual.rawValue : DataSource.ocr.rawValue
    )
    context.insert(entry)
    audit(
      context, action: "create", entityType: "finance", entityID: entry.id.uuidString,
      details: "\(financeKind.rawValue) \(amount) Kč")
    do {
      try context.save()
      financeAmount = ""
      financeDescription = ""
      rawOCR = ""
      message = "Операция сохранена."
    } catch {
      errorMessage = "Не удалось сохранить операцию: \(error.localizedDescription)"
    }
  }
}
