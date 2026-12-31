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

extension Color {
  static let kxGreen = Color(red: 1.000000, green: 0.419608, blue: 0.211765)
  static let kxGreenDim = Color(red: 0.274510, green: 0.145098, blue: 0.105882)
  static let kxBackground = Color(red: 0.043137, green: 0.050980, blue: 0.066667)
  static let kxSurface = Color(red: 0.098039, green: 0.109804, blue: 0.133333)
  static let kxSurface2 = Color(red: 0.133333, green: 0.149020, blue: 0.176471)
  static let kxSurface3 = Color(red: 0.176471, green: 0.196078, blue: 0.235294)
  static let kxPurple = Color(red: 0.400000, green: 0.196078, blue: 0.117647)
  static let kxDanger = Color(red: 1.000000, green: 0.470588, blue: 0.509804)
  // Shared with Android AppDarkColors (CourierApp.kt).
  static let kxOnAccent = Color(red: 0.062745, green: 0.050980, blue: 0.047059)
  static let kxText = Color(red: 0.964706, green: 0.968627, blue: 0.980392)
  static let kxMuted = Color(red: 0.658824, green: 0.690196, blue: 0.741176)
  static let kxOutline = Color(red: 0.180392, green: 0.200000, blue: 0.235294)
}

struct KXCard<Content: View>: View {
  let content: Content

  init(@ViewBuilder content: () -> Content) {
    self.content = content()
  }

  var body: some View {
    content
      .padding(16)
      .frame(maxWidth: .infinity, alignment: .leading)
      .background(
        Color.kxSurface,
        in: RoundedRectangle(cornerRadius: 18, style: .continuous)
      )
      .overlay {
        RoundedRectangle(cornerRadius: 18, style: .continuous)
          .stroke(Color.white.opacity(0.055), lineWidth: 1)
          .allowsHitTesting(false)
      }
  }
}

struct KXHeader: View {
  let title: String
  var subtitle: String? = nil

  var body: some View {
    VStack(alignment: .leading, spacing: 5) {
      Text(title)
        .font(.system(size: 28, weight: .bold))
        .foregroundStyle(.white)

      if let subtitle {
        Text(subtitle)
          .font(.system(size: 17))
          .foregroundStyle(.secondary)
      }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
  }
}

struct KXBrand: View {
  var body: some View {
    HStack(spacing: 0) {
      Text("KURIER").foregroundStyle(.white)
      Text("X").foregroundStyle(Color.kxGreen)
    }.font(.system(size: 24, weight: .black)).italic().tracking(-1.1)
     .accessibilityElement(children: .ignore).accessibilityLabel("KurierX")
  }
}

struct KXSectionRow: View {
  let title: String
  let subtitle: String
  let icon: String
  var accent: Color = .kxGreen

  var body: some View {
    HStack(spacing: 14) {
      ZStack {
        Circle()
          .fill(accent.opacity(0.12))
        Image(systemName: icon)
          .font(.system(size: 26, weight: .semibold))
          .foregroundStyle(accent)
      }
      .frame(width: 48, height: 48)

      VStack(alignment: .leading, spacing: 3) {
        Text(title)
          .font(.system(size: 17, weight: .semibold))
          .foregroundStyle(.white)
        Text(subtitle)
          .font(.system(size: 14))
          .foregroundStyle(.secondary)
          .lineLimit(2)
      }

      Spacer()

      Image(systemName: "chevron.right")
        .font(.system(size: 14, weight: .bold))
        .foregroundStyle(.secondary)
    }
    .padding(.horizontal, 14)
    .padding(.vertical, 12)
    .background(
      Color.kxSurface2.opacity(0.72),
      in: RoundedRectangle(cornerRadius: 18, style: .continuous)
    )
    .overlay {
      RoundedRectangle(cornerRadius: 18, style: .continuous)
        .stroke(Color.white.opacity(0.05), lineWidth: 1)
        .allowsHitTesting(false)
    }
    .contentShape(Rectangle())
  }
}

struct KXInput: View {
  let title: String
  @Binding var text: String
  var keyboard: UIKeyboardType = .default
  var capitalization: TextInputAutocapitalization = .sentences
  var disabled = false
  var accessibilityID = ""

  var body: some View {
    TextField(title, text: $text)
      .accessibilityIdentifier(accessibilityID)
      .keyboardType(keyboard)
      .textInputAutocapitalization(capitalization)
      .disabled(disabled)
      .padding(.horizontal, 14)
      .frame(height: 54)
      .background(
        disabled ? Color.kxSurface2.opacity(0.6) : Color.black.opacity(0.48),
        in: RoundedRectangle(cornerRadius: 12, style: .continuous)
      )
      .overlay {
        RoundedRectangle(cornerRadius: 12, style: .continuous)
          .stroke(Color.white.opacity(disabled ? 0.04 : 0.08), lineWidth: 1)
          .allowsHitTesting(false)
      }
  }
}

struct KXSecureInput: View {
  let title: String
  @Binding var text: String

  var body: some View {
    SecureField(title, text: $text)
      .keyboardType(.numberPad)
      .padding(.horizontal, 14)
      .frame(height: 54)
      .background(
        Color.black.opacity(0.48),
        in: RoundedRectangle(cornerRadius: 12, style: .continuous)
      )
      .overlay {
        RoundedRectangle(cornerRadius: 12, style: .continuous)
          .stroke(Color.white.opacity(0.08), lineWidth: 1)
          .allowsHitTesting(false)
      }
  }
}

/// Explicit action styling, based on Android RouteBoard.Action: a 16 pt corner,
/// a filled primary action, and a quiet surfaced/outlined secondary action.
/// Navigation rows use their own card treatment instead of inheriting this.
struct KXActionButtonStyle: ButtonStyle {
  enum Tone: Equatable { case primary, secondary, destructive }
  @Environment(\.isEnabled) private var isEnabled
  let tone: Tone
  let compact: Bool
  let fullWidth: Bool

  init(tone: Tone = .primary, compact: Bool = false, fullWidth: Bool = true) {
    self.tone = tone; self.compact = compact; self.fullWidth = fullWidth
  }

  private var foreground: Color {
    guard isEnabled else { return .kxMuted.opacity(0.55) }
    switch tone {
    case .primary: return .kxOnAccent
    case .secondary: return .kxText
    case .destructive: return .kxDanger
    }
  }
  private var fill: Color {
    guard isEnabled else { return .kxSurface2.opacity(0.65) }
    switch tone {
    case .primary: return .kxGreen
    case .secondary: return .kxSurface2
    case .destructive: return .kxDanger.opacity(0.10)
    }
  }

  func makeBody(configuration: Configuration) -> some View {
    configuration.label
      .font(.system(size: compact ? 14 : 16, weight: .semibold))
      .multilineTextAlignment(.center)
      .padding(.horizontal, compact ? 12 : 14)
      .padding(.vertical, 10)
      .frame(maxWidth: fullWidth ? .infinity : nil)
      .frame(minHeight: compact ? 44 : (tone == .primary ? 54 : 50))
      .foregroundStyle(foreground)
      .background(fill, in: RoundedRectangle(cornerRadius: compact ? 12 : 16, style: .continuous))
      .overlay {
        RoundedRectangle(cornerRadius: compact ? 12 : 16, style: .continuous)
          .stroke(tone == .destructive ? Color.kxDanger.opacity(isEnabled ? 0.4 : 0.12) :
                    (tone == .secondary ? Color.kxOutline : .clear), lineWidth: 1)
          .allowsHitTesting(false)
      }
      .contentShape(Rectangle())
      .opacity(configuration.isPressed && isEnabled ? 0.72 : 1)
  }
}

struct KXIconButtonStyle: ButtonStyle {
  @Environment(\.isEnabled) private var isEnabled
  var destructive = false

  init(destructive: Bool = false) { self.destructive = destructive }

  func makeBody(configuration: Configuration) -> some View {
    configuration.label
      .font(.system(size: 18, weight: .semibold))
      .frame(width: 44, height: 44)
      .foregroundStyle(isEnabled ? (destructive ? Color.kxDanger : Color.kxText) : Color.kxMuted.opacity(0.4))
      .background(Color.kxSurface, in: Circle())
      .overlay { Circle().stroke(Color.kxOutline, lineWidth: 1).allowsHitTesting(false) }
      // Keep the entire 44 pt control tappable, including the visual circle's corners.
      .contentShape(Rectangle())
      .opacity(configuration.isPressed && isEnabled ? 0.65 : 1)
  }
}

struct KXIconButton: View {
  let title: String
  let icon: String
  var destructive = false
  var disabled = false
  let action: () -> Void

  var body: some View {
    Button(action: action) { Image(systemName: icon) }
      .buttonStyle(KXIconButtonStyle(destructive: destructive))
      .disabled(disabled)
      .accessibilityLabel(title)
  }
}

struct KXPrimaryButton: View {
  let title: String
  var icon: String? = nil
  var disabled = false
  let action: () -> Void

  var body: some View {
    Button(action: action) {
      HStack(spacing: 8) {
        if let icon { Image(systemName: icon) }
        Text(title)
      }
    }
    .buttonStyle(KXActionButtonStyle(tone: .primary))
    .disabled(disabled)
  }
}

struct KXSecondaryButton: View {
  let title: String
  var icon: String? = nil
  var destructive = false
  var disabled = false
  var compact = false
  let action: () -> Void

  var body: some View {
    Button(role: destructive ? .destructive : nil, action: action) {
      HStack(spacing: 8) {
        if let icon { Image(systemName: icon) }
        Text(title)
      }
    }
    .buttonStyle(KXActionButtonStyle(tone: destructive ? .destructive : .secondary, compact: compact))
    .disabled(disabled)
  }
}

struct KXChip: View {
  let title: String
  let selected: Bool
  let action: () -> Void

  var body: some View {
    Button(action: action) {
      Text(title)
        .font(.system(size: 15, weight: .semibold))
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(minHeight: 44)
    }
    .buttonStyle(KXChipButtonStyle(selected: selected))
    .accessibilityAddTraits(selected ? .isSelected : [])
  }
}

private struct KXChipButtonStyle: ButtonStyle {
  let selected: Bool
  @Environment(\.isEnabled) private var isEnabled

  init(selected: Bool) { self.selected = selected }

  func makeBody(configuration: Configuration) -> some View {
    configuration.label
      .foregroundStyle(selected ? Color.kxGreen : Color.kxMuted)
      .background(selected ? Color.kxGreenDim : Color.kxSurface,
                  in: RoundedRectangle(cornerRadius: 10, style: .continuous))
      .overlay {
        RoundedRectangle(cornerRadius: 10, style: .continuous)
          .stroke(selected ? Color.kxGreen.opacity(0.6) : Color.kxOutline, lineWidth: 1)
          .allowsHitTesting(false)
      }
      .contentShape(Rectangle())
      .opacity(!isEnabled ? 0.45 : configuration.isPressed ? 0.65 : 1)
  }
}

struct KXErrorText: View {
  let text: String

  var body: some View {
    if !text.isEmpty {
      Label(text, systemImage: "exclamationmark.triangle.fill")
        .font(.footnote)
        .foregroundStyle(.red)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
  }
}

struct KeyboardDoneToolbar: ToolbarContent {
  var body: some ToolbarContent {
    ToolbarItemGroup(placement: .keyboard) {
      Spacer()
      Button("Готово") { KXKeyboard.dismiss() }
        .buttonStyle(KXActionButtonStyle(tone: .secondary, compact: true, fullWidth: false))
    }
  }
}

enum KXKeyboard {
  @MainActor static func dismiss() {
    UIApplication.shared.sendAction(
      #selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil
    )
  }
}

private struct KXBackNavigation: ViewModifier {
  @Environment(\.dismiss) private var dismiss
  var action: (() -> Void)?

  func body(content: Content) -> some View {
    content
      .navigationBarBackButtonHidden(true)
      .toolbar(.visible, for: .navigationBar)
      .toolbar {
        ToolbarItem(placement: .topBarLeading) {
          KXIconButton(title: "Назад", icon: "arrow.left") {
            KXKeyboard.dismiss()
            if let action { action() } else { dismiss() }
          }
        }
      }
  }
}

extension View {
  @ViewBuilder func kxBackButton(enabled: Bool = true, action: (() -> Void)? = nil) -> some View {
    if enabled { modifier(KXBackNavigation(action: action)) }
    else { self }
  }

  func kxKeyboardDismissal() -> some View {
    scrollDismissesKeyboard(.interactively)
      .toolbar { KeyboardDoneToolbar() }
  }

  func kxDismissKeyboardOnTap() -> some View {
    // A gesture on the whole ScrollView participates in every descendant's
    // touch sequence, including buttons and text fields. Only empty background
    // space should dismiss the keyboard; controls keep their native single tap.
    background {
      Color.clear
        .contentShape(Rectangle())
        .onTapGesture { KXKeyboard.dismiss() }
        .accessibilityHidden(true)
    }
  }

  func kxPageBackground() -> some View {
    background(Color.kxBackground.ignoresSafeArea())
      .toolbar(.visible, for: .navigationBar)
      .toolbarBackground(Color.kxBackground, for: .navigationBar)
      .toolbarBackground(.visible, for: .navigationBar)
  }
}

// MARK: - Keychain and Developer Mode

enum KeychainStore {
  enum ReadError: Error, LocalizedError, Equatable {
    case status(OSStatus)
    case invalidResult
    case invalidUTF8

    var errorDescription: String? {
      switch self {
      case .status(let status):
        return "Не удалось прочитать защищённые данные устройства (код \(status)). Повтори попытку."
      case .invalidResult, .invalidUTF8:
        return "Не удалось прочитать защищённые данные устройства: неверный формат записи."
      }
    }
  }

  static func save(_ value: String, service: String, account: String) {
    let data = Data(value.utf8)
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrService as String: service,
      kSecAttrAccount as String: account,
    ]
    SecItemDelete(query as CFDictionary)
    var insert = query
    insert[kSecValueData as String] = data
    SecItemAdd(insert as CFDictionary, nil)
  }

  static func read(service: String, account: String) -> String? {
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrService as String: service,
      kSecAttrAccount as String: account,
      kSecReturnData as String: true,
      kSecMatchLimit as String: kSecMatchLimitOne,
    ]
    var result: AnyObject?
    guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
      let data = result as? Data
    else { return nil }
    return String(data: data, encoding: .utf8)
  }

  static func readChecked(service: String, account: String) throws -> String? {
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrService as String: service,
      kSecAttrAccount as String: account,
      kSecReturnData as String: true,
      kSecMatchLimit as String: kSecMatchLimitOne,
    ]
    var result: AnyObject?
    let status = SecItemCopyMatching(query as CFDictionary, &result)
    return try decodeReadResult(status: status, result: result)
  }

  static func decodeReadResult(status: OSStatus, result: AnyObject?) throws -> String? {
    if status == errSecItemNotFound { return nil }
    guard status == errSecSuccess else { throw ReadError.status(status) }
    guard let data = result as? Data else { throw ReadError.invalidResult }
    guard let value = String(data: data, encoding: .utf8) else { throw ReadError.invalidUTF8 }
    return value
  }

  static func delete(service: String, account: String) {
    let query: [String: Any] = [
      kSecClass as String: kSecClassGenericPassword,
      kSecAttrService as String: service,
      kSecAttrAccount as String: account,
    ]
    SecItemDelete(query as CFDictionary)
  }
}

@MainActor
final class DeveloperAccess: ObservableObject {
  @Published var isUnlocked = false
  @Published var errorMessage = ""
  @Published var faceEnabled: Bool {
    didSet { UserDefaults.standard.set(faceEnabled, forKey: "kxDeveloperFaceEnabled") }
  }

  private let service = "cz.courierledger.ios.developer"
  private let account = "pinHash"

  init() {
    faceEnabled = UserDefaults.standard.bool(forKey: "kxDeveloperFaceEnabled")
  }

  var hasPIN: Bool {
    KeychainStore.read(service: service, account: account) != nil
  }

  var biometricName: String {
    let context = LAContext()
    _ = context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil)
    switch context.biometryType {
    case .faceID: return "Face ID"
    case .touchID: return "Touch ID"
    default: return "Биометрия"
    }
  }

  @discardableResult
  func createPIN(_ first: String, repeat second: String) -> Bool {
    let pin = first.filter(\.isNumber)
    guard pin.count >= 4 else {
      errorMessage = "PIN должен содержать минимум 4 цифры."
      return false
    }
    guard pin == second.filter(\.isNumber) else {
      errorMessage = "PIN-коды не совпадают."
      return false
    }
    KeychainStore.save(Self.hash(pin), service: service, account: account)
    errorMessage = ""
    isUnlocked = true
    return true
  }

  @discardableResult
  func verify(_ value: String) -> Bool {
    guard let stored = KeychainStore.read(service: service, account: account) else {
      errorMessage = "PIN ещё не создан. Сначала установите новый PIN."
      return false
    }
    let valid = Self.hash(value.filter(\.isNumber)) == stored
    errorMessage = valid ? "" : "Неверный PIN. Попробуйте ещё раз."
    isUnlocked = valid
    return valid
  }

  func authenticateBiometrics() async {
    let context = LAContext()
    var error: NSError?
    guard context.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: &error) else {
      errorMessage = "\(biometricName) недоступен на этом устройстве."
      return
    }
    do {
      let success = try await context.evaluatePolicy(
        .deviceOwnerAuthenticationWithBiometrics,
        localizedReason: "Разблокировать Developer Mode KurierX"
      )
      isUnlocked = success
      errorMessage = success ? "" : "Не удалось подтвердить биометрию."
    } catch {
      errorMessage = "Не удалось подтвердить \(biometricName)."
    }
  }

  func lock() {
    isUnlocked = false
    errorMessage = ""
  }

  func resetPIN() {
    KeychainStore.delete(service: service, account: account)
    faceEnabled = false
    isUnlocked = false
    errorMessage = ""
  }

  private static func hash(_ value: String) -> String {
    SHA256.hash(data: Data(value.utf8))
      .map { String(format: "%02x", $0) }
      .joined()
  }
}
