import SliceKit
import SwiftUI

/// Port of Android `OwnedPrinterDialog` + `AppViewModel.answerOwnedPrinter`: on first launch with
/// no printer connected, one tap on which printer the user owns. Nearly half of new installs never
/// connect a printer, and nothing said whether they own an Elegoo at all; the answer also picks
/// the profile slicing starts from.
enum OwnedPrinter {
    static let prefKey = "slicepilot.owned_printer"

    /// Keys match Android's `OWNED_*` constants so both platforms report the same values.
    static let options: [(key: String, label: String)] = [
        ("elegoo_cc2", "Elegoo Centauri Carbon 2"),
        ("elegoo_cc1", "Elegoo Centauri Carbon"),
        ("elegoo_centauri", "Elegoo Centauri 2"),
        ("elegoo_other", String(localized: "Another Elegoo printer")),
        ("bambu", "Bambu Lab"),
        ("prusa", "Prusa"),
        ("creality", "Creality"),
        ("anycubic", "Anycubic"),
        ("other", String(localized: "Another brand")),
        ("none", String(localized: "I don't have one yet")),
    ]

    static var answer: String? { UserDefaults.standard.string(forKey: prefKey) }

    /// The bundled 0.4 mm profile for an answer, or nil when it is not an Elegoo we ship.
    static func profile(for key: String) -> String? {
        switch key {
        case "elegoo_cc2": return "Elegoo Centauri Carbon 2 0.4 nozzle"
        case "elegoo_cc1": return "Elegoo Centauri Carbon 0.4 nozzle"
        case "elegoo_centauri": return "Elegoo Centauri 2 0.4 nozzle"
        default: return nil
        }
    }

    static func record(_ key: String) {
        UserDefaults.standard.set(key, forKey: prefKey)
        FirebaseTelemetry.logEvent("owned_printer_answered", parameters: ["printer": key, "platform": "ios"])
    }
}

struct OwnedPrinterQuestion: View {
    var onAnswer: (String) -> Void
    var onSkip: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        ZStack {
            Color.black.opacity(0.45)
                .ignoresSafeArea()
                .onTapGesture { onSkip() }
            BrandCard(contentPadding: Space.lg, background: colors.surface) {
                ScrollView {
                    VStack(spacing: Space.xs) {
                        Text("Which printer do you have?")
                            .font(.system(size: 22, weight: .bold))
                            .foregroundStyle(colors.onSurface)
                            .multilineTextAlignment(.center)
                        Text("We'll set slicing up for it. You can connect it any time.")
                            .font(.system(size: 14))
                            .foregroundStyle(colors.onSurfaceVariant)
                            .multilineTextAlignment(.center)
                            .padding(.bottom, Space.sm)
                        ForEach(Array(OwnedPrinter.options.enumerated()), id: \.element.key) { index, option in
                            BrandButton(
                                text: option.label,
                                onClick: { onAnswer(option.key) },
                                role: index == 0 ? .Primary : .Secondary,
                                height: 46,
                                fullWidth: true
                            )
                        }
                        Button("Skip") { onSkip() }
                            .font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(colors.onSurfaceVariant)
                            .padding(.top, Space.xs)
                    }
                }
                .frame(maxHeight: 620)
            }
            .frame(maxWidth: 440)
            .padding(.horizontal, Space.lg)
        }
        .transition(.opacity)
    }
}
