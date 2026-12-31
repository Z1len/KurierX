#if DEBUG && targetEnvironment(simulator)
import SwiftUI

/// A native touch check for the production controls. The app supplies only the
/// isolated verification store; none of these counters or text enter user data.
struct KXInteractionVerificationView: View {
  @State private var count = 0
  @State private var text = ""
  @State private var morePosition: Int?

  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 14) {
        Text("Проверка касаний").font(.title2.bold())
        Text("Нажатий: \(count)")
          .font(.headline).monospacedDigit()
          .accessibilityIdentifier("interaction.counter")

        KXInput(title: "Тестовое поле", text: $text, capitalization: .never,
                accessibilityID: "interaction.text")

        HStack {
          KXIconButton(title: "Тестовая иконка", icon: "plus") { count += 1 }
            .accessibilityIdentifier("interaction.icon")
          Spacer()
        }

        KXPrimaryButton(title: "Добавить касание", icon: "hand.tap") { count += 1 }
          .accessibilityIdentifier("interaction.primary")

        NavigationLink {
          MoreView(isOwner: false, position: $morePosition)
        } label: {
          KXSectionRow(title: "Открыть Ещё", subtitle: "Проверка обычного перехода", icon: "ellipsis")
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("interaction.more")
      }
      .padding(16)
    }
    .kxKeyboardDismissal()
    .kxDismissKeyboardOnTap()
    .kxPageBackground()
    .navigationBarTitleDisplayMode(.inline)
  }
}
#endif
