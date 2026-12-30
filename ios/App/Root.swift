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

struct RootView: View {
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
        let message = PersistenceFactory.recoveryMessage,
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
