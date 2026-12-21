import SliceKit
import SwiftUI

/// Port of Android `ui/WhatsNewDialog.kt`: shown once after an update that added features.
struct WhatsNewSheet: View {
    let presentation: WhatsNewPresentation
    var onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors
    @Environment(\.openURL) private var openURL

    private static let discordInviteURL = URL(string: "https://discord.gg/CszyhdSh3a")!
    private static let discordBlurple = Color(red: 0x58 / 255.0, green: 0x65 / 255.0, blue: 0xF2 / 255.0)

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: Space.md) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("What's new")
                            .font(.system(size: 28, weight: .bold))
                            .foregroundStyle(colors.onSurface)
                        Text(subtitle)
                            .font(.system(size: 14))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                    .padding(.top, Space.lg)

                    ForEach(Array(presentation.entries.enumerated()), id: \.offset) { _, entry in
                        HStack(alignment: .top, spacing: Space.sm) {
                            Image(systemName: entry.symbol)
                                .font(.system(size: 18, weight: .semibold))
                                .foregroundStyle(colors.primary)
                                .frame(width: 40, height: 40)
                                .background(colors.primary.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
                            VStack(alignment: .leading, spacing: 4) {
                                HStack(spacing: 6) {
                                    Text(entry.title)
                                        .font(.system(size: 16, weight: .semibold))
                                        .foregroundStyle(colors.onSurface)
                                    if let badge = entry.badge {
                                        Text(badge)
                                            .font(.system(size: 10, weight: .bold))
                                            .foregroundStyle(colors.primary)
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(colors.primary.opacity(0.12), in: Capsule())
                                    }
                                }
                                Text(entry.description)
                                    .font(.system(size: 13))
                                    .foregroundStyle(colors.onSurfaceVariant)
                                    .fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                }
                .padding(.horizontal, Space.lg)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            VStack(spacing: Space.sm) {
                Button {
                    openURL(Self.discordInviteURL)
                } label: {
                    HStack(spacing: Space.sm) {
                        Image(systemName: "bubble.left.and.bubble.right.fill")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundStyle(Self.discordBlurple)
                            .frame(width: 34, height: 34)
                            .background(Self.discordBlurple.opacity(0.18), in: Circle())
                        VStack(alignment: .leading, spacing: 1) {
                            Text("Join our Discord")
                                .font(.system(size: 14, weight: .bold))
                                .foregroundStyle(colors.onSurface)
                            Text("Share feedback and feature ideas")
                                .font(.system(size: 12))
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                        Spacer(minLength: 0)
                        Image(systemName: "arrow.up.right")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(Self.discordBlurple)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Self.discordBlurple.opacity(0.12), in: RoundedRectangle(cornerRadius: Radius.md))
                    .overlay(
                        RoundedRectangle(cornerRadius: Radius.md)
                            .stroke(Self.discordBlurple.opacity(0.32), lineWidth: 1)
                    )
                }
                .buttonStyle(.plain)

                BrandButton(text: String(localized: "Got it"), onClick: onDismiss, role: .Primary, height: ButtonSize.Large, fullWidth: true)
            }
            .padding(Space.lg)
        }
        .background(colors.background)
        .presentationDetents([.medium, .large])
    }

    private var subtitle: String {
        if let previous = presentation.previousVersion {
            return String(localized: "Updated from v\(previous) to v\(presentation.currentVersion)")
        }
        return "SlicePilot v\(presentation.currentVersion)"
    }
}
