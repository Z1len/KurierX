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

struct SettingsView: View {
  @EnvironmentObject private var session: SessionStore
  @EnvironmentObject private var developerAccess: DeveloperAccess

  @AppStorage("kxWeekdayRateHellers") private var weekdayRate = 5_000
  @AppStorage("kxWeekendRateHellers") private var weekendRate = 8_000
  @AppStorage("kxRegionBonusHellers") private var regionBonus = 25_000
  @AppStorage("kxDefaultWarehouse") private var defaultWarehouse = Warehouse.liboc.rawValue

  @State private var weekdayText = ""
  @State private var weekendText = ""
  @State private var regionText = ""
  @State private var testAddress = ""
  @State private var testResult = ""
  @State private var testingAddress = false
  @State private var errorMessage = ""
  @State private var rateNotice = ""

  private var warehouseBinding: Binding<Warehouse> {
    Binding(get: { Warehouse(rawValue: defaultWarehouse) ?? .liboc },
            set: { defaultWarehouse = $0.rawValue })
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 14) {
        KXHeader(title: "Настройки")
        KXCard {
          VStack(alignment: .leading, spacing: 12) {
            Label("Ставка за заказ, Kč", systemImage: "banknote").font(.headline)
            HStack(spacing: 10) {
              VStack(alignment: .leading, spacing: 7) {
                Text("Пн — чт").font(.caption).foregroundStyle(.secondary)
                KXInput(title: "Kč за заказ", text: $weekdayText, keyboard: .decimalPad)
              }
              VStack(alignment: .leading, spacing: 7) {
                Text("Пт — вс").font(.caption).foregroundStyle(.secondary)
                KXInput(title: "Kč за заказ", text: $weekendText, keyboard: .decimalPad)
              }
            }
            KXInput(title: "Доплата Region, Kč", text: $regionText, keyboard: .decimalPad)
            KXSecondaryButton(title: "Применить с сегодняшнего дня", icon: "checkmark") {
              KXKeyboard.dismiss()
              saveRates()
            }
            if !rateNotice.isEmpty { Text(rateNotice).font(.footnote).foregroundStyle(Color.kxGreen) }
            KXErrorText(text: errorMessage)
          }
        }

        KXCard {
          VStack(alignment: .leading, spacing: 12) {
            KXWarehouseChoices(selection: warehouseBinding, title: "Склад по умолчанию")
            Text("Используется для новых смен, если склад не указан в календаре.")
              .font(.footnote).foregroundStyle(.secondary)
          }
        }

        ShiftOptions()

        KXCard {
          VStack(alignment: .leading, spacing: 12) {
            Text("Проверка RÚIAN").font(.title3.bold())
            KXInput(title: "Адрес для проверки", text: $testAddress)
            KXSecondaryButton(title: testingAddress ? "Проверяю…" : "Проверить адрес", icon: "mappin.and.ellipse",
                              disabled: testingAddress || testAddress.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
              KXKeyboard.dismiss()
              testingAddress = true
              Task {
                defer { testingAddress = false }
                do {
                  testResult =
                    try await RuianAddressService.shared.validate(testAddress) ?? "Адрес не найден"
                } catch {
                  testResult = error.localizedDescription
                }
              }
            }
            if !testResult.isEmpty {
              Text(testResult).font(.caption).foregroundStyle(Color.kxGreen)
            }
          }
        }

        if session.isOwner || developerAccess.hasPIN {
        KXSecondaryButton(
          title: session.isOwner ? "Выйти из OWNER" : "Заблокировать приложение",
          icon: "rectangle.portrait.and.arrow.right",
          destructive: true
        ) {
          Task {
            if session.isOwner {
              await session.leaveOwnerToActivation()
            } else {
              await session.signOutUser()
            }
          }
        }
        }
      }
      .padding(18)
    }
    .scrollDismissesKeyboard(.interactively)
    .kxDismissKeyboardOnTap()
    .navigationTitle("Настройки")
    .navigationBarTitleDisplayMode(.inline)
    .kxBackButton()
    .kxPageBackground()
    .toolbar { KeyboardDoneToolbar() }
    .onAppear {
      weekdayText = String(Double(weekdayRate) / 100)
      weekendText = String(Double(weekendRate) / 100)
      regionText = String(Double(regionBonus) / 100)
    }
  }

  private func saveRates() {
    rateNotice = ""
    guard let weekday = Double(weekdayText.replacingOccurrences(of: ",", with: ".")), weekday > 0,
      let weekend = Double(weekendText.replacingOccurrences(of: ",", with: ".")), weekend > 0,
      let region = Double(regionText.replacingOccurrences(of: ",", with: ".")), region >= 0
    else {
      errorMessage = "Проверьте значения ставок."
      return
    }
    guard weekday < 10000, weekend < 10000, region < 10000 else { errorMessage = "Ставка слишком высокая"; return }
    KXRate.save(weekday, weekend, region)
    weekdayRate = Int((weekday * 100).rounded())
    weekendRate = Int((weekend * 100).rounded())
    regionBonus = Int((region * 100).rounded())
    rateNotice = "Ставки сохранены. Предыдущие дни не меняются."
    errorMessage = ""
  }
}
