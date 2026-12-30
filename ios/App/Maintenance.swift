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

struct AuditLogView: View {
  @Query(sort: \AuditEntry.createdAt, order: .reverse) private var entries: [AuditEntry]

  var body: some View {
    ScrollView {
      VStack(spacing: 10) {
        KXHeader(title: "Журнал", subtitle: "История действий в приложении")
        if entries.isEmpty {
          KXCard { Text("Журнал пока пуст.").foregroundStyle(.secondary) }
        }
        ForEach(entries) { entry in
          KXCard {
            VStack(alignment: .leading, spacing: 4) {
              HStack {
                Text(entry.action.uppercased()).font(.caption.bold()).foregroundStyle(Color.kxGreen)
                Spacer()
                Text(KXFormat.shortDate(entry.createdAt)).font(.caption).foregroundStyle(.secondary)
              }
              Text(entry.entityType).font(.headline)
              Text(entry.details).font(.caption).foregroundStyle(.secondary)
            }
          }
        }
      }
      .padding(18)
    }
    .navigationTitle("Журнал")
    .navigationBarTitleDisplayMode(.inline)
    .kxPageBackground()
  }
}

// MARK: Trash

struct TrashView: View {
  @Environment(\.modelContext) private var context
  @EnvironmentObject private var developerAccess: DeveloperAccess

  @Query private var shifts: [Shift]
  @Query private var routes: [Route]
  @Query private var customers: [Customer]
  @Query private var finances: [FinancialEntry]
  @Query private var expenses: [FuelEntry]
  @Query private var advances: [AdvanceEntry]
  @Query private var goals: [Goal]

  var body: some View {
    ScrollView {
      VStack(spacing: 12) {
        KXHeader(title: "Корзина", subtitle: "Удалённые объекты не участвуют в расчётах")
        trashSection(title: "Трассы", count: routes.filter { $0.deletedAt != nil }.count) {
          ForEach(routes.filter { $0.deletedAt != nil }) { route in
            restoreRow("Трасса #\(route.sequence) · \(route.type.rawValue)") {
              route.deletedAt = nil
              try? context.save()
            }
          }
        }
        trashSection(title: "Клиенты", count: customers.filter { $0.deletedAt != nil }.count) {
          ForEach(customers.filter { $0.deletedAt != nil }) { customer in
            restoreRow(customer.displayName) {
              customer.deletedAt = nil
              try? context.save()
            }
          }
        }
        trashSection(title: "Смены", count: shifts.filter { $0.deletedAt != nil }.count) {
          ForEach(shifts.filter { $0.deletedAt != nil }) { shift in
            restoreRow(KXFormat.date(shift.date)) {
              DataIntegrityService.restoreShift(
                shift,
                routes: routes,
                customers: customers
              )
              try? context.save()
            }
          }
        }
        trashSection(title: "Финансы", count: finances.filter { $0.deletedAt != nil }.count) {
          ForEach(finances.filter { $0.deletedAt != nil }) { entry in
            restoreRow("\(entry.kind.rawValue) · \(KXFormat.money(entry.amountHellers))") {
              entry.deletedAt = nil
              try? context.save()
            }
          }
        }
        trashSection(title: "Авторасходы", count: expenses.filter { $0.deletedAt != nil }.count) {
          ForEach(expenses.filter { $0.deletedAt != nil }) { entry in
            restoreRow("\(entry.kind.rawValue) · \(KXFormat.money(entry.amountHellers))") {
              entry.deletedAt = nil
              try? context.save()
            }
          }
        }
        trashSection(title: "Авансы", count: advances.filter { $0.deletedAt != nil }.count) {
          ForEach(advances.filter { $0.deletedAt != nil }) { entry in
            restoreRow(KXFormat.money(entry.amountHellers)) {
              entry.deletedAt = nil
              try? context.save()
            }
          }
        }
        trashSection(title: "Цели", count: goals.filter { $0.deletedAt != nil }.count) {
          ForEach(goals.filter { $0.deletedAt != nil }) { goal in
            restoreRow("\(goal.month) · \(goal.targetOrders) заказов") {
              goal.deletedAt = nil
              try? context.save()
            }
          }
        }
        if developerAccess.isUnlocked {
          KXCard {
            Text("Окончательное удаление рекомендуется выполнять только после резервной копии.")
              .font(.caption)
              .foregroundStyle(.orange)
          }
        }
      }
      .padding(18)
    }
    .navigationTitle("Корзина")
    .navigationBarTitleDisplayMode(.inline)
    .kxPageBackground()
  }

  private func trashSection<Content: View>(
    title: String,
    count: Int,
    @ViewBuilder content: () -> Content
  ) -> some View {
    Group {
      if count > 0 {
        VStack(alignment: .leading, spacing: 8) {
          Text("\(title) · \(count)").font(.title3.bold())
          content()
        }
      }
    }
  }

  private func restoreRow(_ title: String, action: @escaping () -> Void) -> some View {
    KXCard {
      HStack {
        Text(title)
        Spacer()
        Button("Восстановить", action: action)
          .foregroundStyle(Color.kxGreen)
      }
    }
  }
}

// MARK: Расширенный режим

struct DeveloperModeView: View {
  @Environment(\.modelContext) private var context
  @EnvironmentObject private var access: DeveloperAccess
  @Query private var preferences: [AppPreference]

  @State private var pin = ""
  @State private var repeatedPIN = ""
  @State private var baseline = ""
  @State private var showResetConfirmation = false
  @State private var localMessage = ""

  private var baselinePreference: AppPreference? {
    preferences.first { $0.key == "ordersBaseline" }
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 15) {
        KXHeader(
          title: "Расширенный режим",
          subtitle: "PIN, \(access.biometricName) и служебные функции"
        )

        if access.isUnlocked {
          KXCard {
            VStack(alignment: .leading, spacing: 13) {
              Label("Расширенный режим активен", systemImage: "checkmark.shield.fill")
                .font(.headline)
                .foregroundStyle(Color.kxGreen)

              Toggle(
                "Вход через \(access.biometricName)",
                isOn: Binding(
                  get: { access.faceEnabled },
                  set: { newValue in
                    access.faceEnabled = newValue
                    if newValue {
                      Task { await access.authenticateBiometrics() }
                    }
                  }
                ))

              KXSecondaryButton(title: "Заблокировать режим", icon: "lock.fill") {
                access.lock()
              }

              KXSecondaryButton(title: "Сбросить PIN", icon: "trash", destructive: true) {
                showResetConfirmation = true
              }
            }
          }

          KXCard {
            VStack(alignment: .leading, spacing: 12) {
              Text("Baseline заказов").font(.title3.bold())
              Text(
                "Первый импорт статистики сохраняется как baseline. Здесь его можно изменить или сбросить."
              )
              .font(.caption)
              .foregroundStyle(.secondary)
              KXInput(title: "Baseline", text: $baseline, keyboard: .numberPad)
              HStack(spacing: 12) {
                KXPrimaryButton(title: "Сохранить") { saveBaseline() }
                KXSecondaryButton(title: "Сбросить", destructive: true) { resetBaseline() }
              }
            }
          }

          KXCard {
            VStack(alignment: .leading, spacing: 7) {
              Text("Доступные возможности").font(.title3.bold())
              Label("Редактирование закрытых трасс", systemImage: "pencil")
              Label("Изменение количества заказов и километража", systemImage: "ruler")
              Label("Редактирование завершённых смен", systemImage: "calendar.badge.clock")
              Label("Управление baseline", systemImage: "chart.bar.doc.horizontal")
              Label("Восстановление данных из корзины", systemImage: "arrow.uturn.backward")
            }
          }
        } else if !access.hasPIN {
          KXCard {
            VStack(alignment: .leading, spacing: 12) {
              Text("Первичная настройка")
                .font(.title3.bold())
              Text(
                "PIN ещё не создавался. Установите новый PIN, после чего сможете включить Face ID."
              )
              .foregroundStyle(.secondary)
              KXSecureInput(title: "Новый PIN", text: $pin)
              KXSecureInput(title: "Повторите PIN", text: $repeatedPIN)
              KXPrimaryButton(title: "Создать PIN", icon: "key.fill") {
                if access.createPIN(pin, repeat: repeatedPIN) {
                  pin = ""
                  repeatedPIN = ""
                }
              }
            }
          }
        } else {
          KXCard {
            VStack(alignment: .leading, spacing: 12) {
              Text("Разблокировка")
                .font(.title3.bold())
              KXSecureInput(title: "PIN", text: $pin)
              KXPrimaryButton(title: "Подтвердить", icon: "lock.open.fill") {
                if access.verify(pin) { pin = "" }
              }
              if access.faceEnabled {
                KXSecondaryButton(title: "Войти через \(access.biometricName)", icon: "faceid") {
                  Task { await access.authenticateBiometrics() }
                }
              }
            }
          }
        }

        KXErrorText(text: access.errorMessage)
        if !localMessage.isEmpty {
          Label(localMessage, systemImage: "checkmark.circle.fill")
            .foregroundStyle(Color.kxGreen)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
      }
      .padding(18)
    }
    .scrollDismissesKeyboard(.interactively)
    .kxDismissKeyboardOnTap()
    .navigationTitle("Расширенный режим")
    .navigationBarTitleDisplayMode(.inline)
    .kxPageBackground()
    .toolbar { KeyboardDoneToolbar() }
    .onAppear {
      baseline = baselinePreference?.value ?? ""
    }
    .alert("Сбросить PIN?", isPresented: $showResetConfirmation) {
      Button("Сбросить", role: .destructive) {
        access.resetPIN()
        pin = ""
        repeatedPIN = ""
      }
      Button("Отмена", role: .cancel) {}
    } message: {
      Text("После сброса нужно будет создать новый PIN. Биометрия также отключится.")
    }
  }

  private func saveBaseline() {
    guard let value = Int(baseline), value >= 0 else {
      access.errorMessage = "Введите корректный baseline."
      return
    }
    if let preference = baselinePreference {
      preference.value = String(value)
    } else {
      context.insert(AppPreference(key: "ordersBaseline", value: String(value)))
    }
    audit(
      context, action: "edit", entityType: "baseline", entityID: "ordersBaseline",
      details: String(value))
    try? context.save()
    localMessage = "Baseline сохранён."
    access.errorMessage = ""
  }

  private func resetBaseline() {
    if let preference = baselinePreference { context.delete(preference) }
    try? context.save()
    baseline = ""
    localMessage = "Baseline сброшен. Следующий импорт станет новым baseline."
  }
}

// MARK: Kilometer overview

struct KilometerOverviewView: View {
  @Query private var shifts: [Shift]
  @Query private var routes: [Route]
  @Query private var expenses: [FuelEntry]

  private var routeKm: Double {
    let visibleShiftIDs = Set(shifts.filter { $0.deletedAt == nil }.map(\.id))
    return routes
      .filter { $0.confirmed && $0.deletedAt == nil && visibleShiftIDs.contains($0.shiftID) }
      .compactMap(\.distanceKm)
      .reduce(0, +)
  }

  private var shiftKm: Double {
    shifts.filter { $0.deletedAt == nil }.reduce(0) { result, shift in
      guard let start = shift.queueOdometer, let end = shift.closingOdometer else { return result }
      return result + max(0, end - start)
    }
  }

  var body: some View {
    ScrollView {
      VStack(spacing: 14) {
        KXHeader(title: "Километраж", subtitle: "Сводка по трассам, сменам и расходам")
        KXCard {
          VStack(alignment: .leading, spacing: 9) {
            Text("\(KXFormat.number(routeKm)) км")
              .font(.system(size: 36, weight: .bold, design: .rounded))
            Text("Сумма километража закрытых трасс")
              .foregroundStyle(.secondary)
          }
        }
        KXCard {
          VStack(alignment: .leading, spacing: 9) {
            LabeledContent("По одометрам смен", value: "\(KXFormat.number(shiftKm)) км")
            LabeledContent(
              "В авторасходах",
              value:
                "\(KXFormat.number(expenses.filter { $0.deletedAt == nil }.reduce(0) { $0 + $1.distanceKm })) км"
            )
            LabeledContent("Расхождение", value: "\(KXFormat.number(abs(shiftKm - routeKm))) км")
          }
        }
        KXCard {
          Text(
            "Километраж закрытой трассы редактируется в её карточке после разблокировки Расширенный режим."
          )
          .foregroundStyle(.secondary)
        }
      }
      .padding(18)
    }
    .navigationTitle("Километраж")
    .navigationBarTitleDisplayMode(.inline)
    .kxPageBackground()
  }
}

// MARK: Tutorial
