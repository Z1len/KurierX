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

struct AccountView: View {
  @EnvironmentObject private var session: SessionStore
  @EnvironmentObject private var developerAccess: DeveloperAccess

  var body: some View {
    ScrollView {
      VStack(spacing: 16) {
        KXHeader(title: "Аккаунт")
        if session.isLocal { Text("Локальный профиль на этом iPhone").foregroundStyle(.secondary) }
        TeamStatusView()
        KXCard {
          VStack(alignment: .leading, spacing: 10) {
            if session.isOwner {
              Label("OWNER", systemImage: "person.badge.shield.checkmark.fill")
                .font(.title2.bold())
                .foregroundStyle(Color.kxGreen)
              Text("OWNER использует обычный KurierX и открывает Control через раздел «Ещё».")
                .foregroundStyle(.secondary)
            } else if let profile = session.profile {
              Text(profile.firstName + " " + profile.lastName)
                .font(.title2.bold())
              LabeledContent("Courier ID", value: profile.courierID)
              LabeledContent("Статус", value: profile.status)
            }
          }
        }
        KXCard {
          VStack(alignment: .leading, spacing: 8) {
            Text("Устройство").font(.headline)
            LabeledContent("Модель", value: UIDevice.current.model)
            LabeledContent("Система", value: "iOS \(UIDevice.current.systemVersion)")
            Text(SessionStore.deviceID())
              .font(.system(.caption2, design: .monospaced))
              .foregroundStyle(.secondary)
              .textSelection(.enabled)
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
    .navigationTitle("Аккаунт")
    .navigationBarTitleDisplayMode(.inline)
    .kxPageBackground()
  }
}

// MARK: Clients
