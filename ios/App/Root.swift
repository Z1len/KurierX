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

// MARK: - Root and activation

struct KXStartupScreen: View {
  let error: String?
  let retry: () -> Void

  var body: some View {
    VStack(spacing: 20) {
      KXBrand()
      if let error {
        Image(systemName: "exclamationmark.triangle")
          .font(.largeTitle).foregroundStyle(.orange)
        Text("Не удалось открыть данные")
          .font(.headline)
        Text(error).font(.footnote).foregroundStyle(.secondary)
        Button("Повторить", action: retry)
          .buttonStyle(.borderedProminent)
      } else {
        ProgressView().tint(.kxGreen)
        Text("Открываем данные…")
          .font(.headline)
        Text("Подготавливаем смены и заказы")
          .font(.subheadline).foregroundStyle(.secondary)
      }
    }
    .multilineTextAlignment(.center)
    .padding(28)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .background(Color.kxBackground.ignoresSafeArea())
  }
}

struct RootView: View {
  let recoveryMessage: String?
  @EnvironmentObject private var session: SessionStore
  @State private var showRecoveryNotice = true

  var body: some View {
    ZStack {
      Color.kxBackground.ignoresSafeArea()

      switch session.state {
      case .loading:
        VStack(spacing: 18) {
          KXBrand().frame(maxWidth: 260)
          ProgressView()
          Text("Загрузка KurierX…").foregroundStyle(.secondary)
        }
      case .needsFirebase:
        KXBlockedView(
          title: "Firebase не настроен",
          message: "Добавь GoogleService-Info.plist в ресурсы выбранной схемы и пересобери приложение.",
          icon: "flame.fill"
        )
      case .registration:
        ActivationView()
      case .active:
        MainShell(isOwner: false)
      case .owner:
        MainShell(isOwner: true)
      case .frozen:
        KXBlockedView(
          title: "Аккаунт заморожен",
          message: "Обратитесь к владельцу KurierX.",
          icon: "snowflake"
        )
      case .revoked:
        KXBlockedView(
          title: "Лицензия недействительна",
          message: "Необходимо выполнить новую активацию.",
          icon: "lock.fill"
        )
      }
    }
    .modifier(TeamBridge())
    .safeAreaInset(edge: .top, spacing: 0) {
      if showRecoveryNotice,
        let message = recoveryMessage,
        session.state != .loading
      {
        HStack(alignment: .top, spacing: 10) {
          Image(systemName: "exclamationmark.triangle.fill")
            .foregroundStyle(.orange)
          Text(message)
            .font(.caption)
            .foregroundStyle(.orange)
            .frame(maxWidth: .infinity, alignment: .leading)
          Button {
            withAnimation(.easeOut(duration: 0.2)) { showRecoveryNotice = false }
          } label: {
            Image(systemName: "xmark.circle.fill")
              .foregroundStyle(Color.orange.opacity(0.9))
          }
          .buttonStyle(.plain)
          .accessibilityLabel("Закрыть уведомление")
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 9)
        .background(Color.orange.opacity(0.12))
        .overlay(alignment: .bottom) {
          Rectangle().fill(Color.orange.opacity(0.28)).frame(height: 1)
        }
        .task {
          try? await Task.sleep(for: .seconds(8))
          guard !Task.isCancelled else { return }
          withAnimation(.easeOut(duration: 0.2)) { showRecoveryNotice = false }
        }
      }
    }
  }
}

#if DEBUG && targetEnvironment(simulator)
// Rendering the real screens with an isolated, fictional store lets CI inspect
// scanner/review controls without a camera or a user's customer records.
@MainActor
enum KXUIVerification {
  static var screen: String? {
    let args = ProcessInfo.processInfo.arguments
    guard let index = args.firstIndex(of: "-kxVerifyScreen"), args.indices.contains(index + 1) else { return nil }
    let value = args[index + 1]
    return ["scan-plan", "scan-list", "scan-review", "order-editor", "more", "reports", "interaction"].contains(value) ? value : nil
  }

  static func seed(_ context: ModelContext) {
    if screen == "interaction" { return }
    let now = Date.now
    let shift = Shift(date: now.startOfDay, warehouse: .liboc, status: .active, plannedRings: 4,
                      startedAt: now.addingTimeInterval(-7200))
    context.insert(shift)
    guard screen != "scan-plan", screen != "scan-list" else { try! context.save(); return }
    let route = Route(shiftID: shift.id, date: now.startOfDay, sequence: 1, type: .ot,
                      factualOrders: 18, distanceKm: 25, confirmed: false)
    route.startedAt = now.addingTimeInterval(-3600)
    route.returnedAt = now.addingTimeInterval(-300)
    context.insert(route)
    for index in 0..<18 {
      let first = index == 0 ? "Adam" : index == 1 ? "Eva" : "Klient"
      let last = index == 0 ? "Novák" : index == 1 ? "Malá" : "Test \(index + 1)"
      let address = index == 0 ? "Testovací 12, Praha" : index == 1 ? "Ukázková 7, Praha" : "Testovací \(index + 20), Praha"
      let row = Customer(routeID: route.id, date: route.date, routeSequence: 1, position: index + 1,
                         photoOrder: index + 1, firstName: first, lastName: last, address: address,
                         addressVerified: true, bags: index == 0 ? 3 : 4, tipsHellers: 0)
      if index == 0 { row.isRohlikPoint = true }
      context.insert(row)
    }
    try! context.save()
  }
}

struct KXUIVerificationView: View {
  let screen: String
  @Query(sort: \Route.sequence) private var routes: [Route]
  @Query(sort: \Customer.position) private var customers: [Customer]

  var body: some View {
    Group {
      switch screen {
      case "scan-plan", "scan-list": NavigationStack { LiveScanView() }
      case "scan-review":
        if let route = routes.first { NavigationStack { LiveScanView(route: route, purpose: .reconciliation) } }
      case "order-editor":
        if let route = routes.first, let customer = customers.first {
          TripOrderEditor(route: route, customer: customer, reviewing: true)
        }
      case "more": NavigationStack { MoreView(isOwner: false, position: .constant(nil)) }
      case "reports": NavigationStack { StatisticsView() }
      case "interaction": NavigationStack { KXInteractionVerificationView() }
      default: EmptyView()
      }
    }.background(Color.kxBackground.ignoresSafeArea())
  }
}
#endif
