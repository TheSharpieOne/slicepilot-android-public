// DesignSystem.swift — the SwiftUI port of the Android design system (ios/PORTING.md Phase 3).
//
// Ported from, and the source of truth for every token below:
//   android/app/src/main/java/world/yemyat/slicepilot/ui/theme/Color.kt   → the named palette
//   android/app/src/main/java/world/yemyat/slicepilot/ui/theme/Theme.kt    → light/dark schemes,
//                                                                             SpiritedShapes, ElegooSlicerTheme
//   android/app/src/main/java/world/yemyat/slicepilot/ui/theme/Type.kt     → the type scale
//   android/app/src/main/java/world/yemyat/slicepilot/ui/theme/Design.kt   → Radius, Space,
//                                                                             brand gradients,
//                                                                             ButtonRole/ButtonSize/ButtonPaint,
//                                                                             BrandButton, BrandIconButton,
//                                                                             BrandCard, BrandSectionLabel,
//                                                                             BrandWordmark, SettingsRow,
//                                                                             DetailRow, SwitchRow,
//                                                                             SegmentedControl, DropdownRow,
//                                                                             MenuOption, SwatchDot,
//                                                                             filamentColor
//   android/app/src/main/java/world/yemyat/slicepilot/ui/LibraryScreen.kt  → EmptyShelf
//   android/app/src/main/java/world/yemyat/slicepilot/ui/components/WavyDots.kt → WavyDots
//
// The rule Design.kt itself states ("one component per shape", v1.9.7) is kept here: nothing
// in this file is a component the Android app does not have. Compose measures in dp/sp; the
// port keeps the same numbers as points, which is what every fixed size in Design.kt means
// once SwiftUI has no density-independent unit.

import SwiftUI
import UIKit

// MARK: - Palette (ui/theme/Color.kt)

public extension Color {
    /// Compose's `Color(0xFFRRGGBB)`: the 8-digit ARGB literal every Colour.kt value uses.
    public init(argb: UInt32) {
        self.init(
            .sRGB,
            red: Double((argb >> 16) & 0xFF) / 255,
            green: Double((argb >> 8) & 0xFF) / 255,
            blue: Double(argb & 0xFF) / 255,
            opacity: Double(argb >> 24) / 255
        )
    }

    /// The `android.graphics.Color.parseColor` half of `Design.kt:filamentColor`.
    /// Android accepts `#RRGGBB` and `#AARRGGBB` (not the `#RGB` shorthand), and returns
    /// nothing for a blank or malformed value; a printer profile or spool can report either.
    public init?(hex string: String) {
        let text = string.hasPrefix("#") ? String(string.dropFirst()) : string
        guard text.count == 6 || text.count == 8, let value = UInt32(text, radix: 16) else { return nil }
        self.init(argb: text.count == 6 ? (0xFF00_0000 | value) : value)
    }

    // The "Spirited-away-inspired cartoon palette", named exactly as Color.kt names it.
    static public let PaperCream = Color(argb: 0xFFFFF7E8)
    static public let WashiWhite = Color(argb: 0xFFFFFBF2)
    static public let SumiInk = Color(argb: 0xFF1F1B1A)
    static public let Vermillion = Color(argb: 0xFFD94F3D)
    static public let LanternGold = Color(argb: 0xFFE8B84B)
    static public let RiverTeal = Color(argb: 0xFF2E7D74)
    static public let IndigoNight = Color(argb: 0xFF243B53)
    static public let SakuraPink = Color(argb: 0xFFF6C6CE)
    static public let MossGreen = Color(argb: 0xFF7A9A6D)
    static public let PlumMist = Color(argb: 0xFF7A5C86)

    static public let LightSurfaceWarm = Color(argb: 0xFFF1E4D2)
    static public let LightOnSurfaceWarm = Color(argb: 0xFF6B5B4F)
    static public let LightOutlineWarm = Color(argb: 0xFF8A7565)

    static public let NightBackground = Color(argb: 0xFF121418)
    static public let NightSurface = Color(argb: 0xFF1B1F24)
    static public let NightSurfaceVariant = Color(argb: 0xFF2A2F36)
    static public let NightOnBackground = Color(argb: 0xFFF5E9D8)
    static public let NightOnSurfaceVariant = Color(argb: 0xFFD5C5B2)
    static public let NightOutline = Color(argb: 0xFF9A8A78)

    // "Compatibility aliases for existing screens" — kept so a ported screen that references
    // Blue600 or Green200 resolves to the same colour it does on Android.
    static public let Blue800 = IndigoNight
    static public let Blue600 = Vermillion
    static public let Blue400 = LanternGold
    static public let Blue200 = SakuraPink
    static public let Blue100 = Color(argb: 0xFFFFE8C8)

    static public let Cyan700 = RiverTeal
    static public let Cyan200 = Color(argb: 0xFFBFE7E1)

    static public let Violet500 = PlumMist
    static public let Violet200 = Color(argb: 0xFFEADCF2)

    static public let Green600 = MossGreen
    static public let Green200 = Color(argb: 0xFFD8EAD1)
    static public let SuccessLight = Color(argb: 0xFF2E6B3E)
    static public let SuccessDark = Color(argb: 0xFFA7D9A0)

    static public let Red600 = Vermillion
    static public let Red200 = Color(argb: 0xFFFFDAD2)

    // Light / dark neutrals, then the brand aliases Design.kt declares on top of Color.kt.
    static public let LightBackground = PaperCream
    static public let LightSurface = WashiWhite
    static public let LightSurfaceVariant = LightSurfaceWarm
    static public let LightOnBackground = SumiInk
    static public let LightOnSurface = SumiInk
    static public let LightOnSurfaceVariant = LightOnSurfaceWarm
    static public let LightOutline = LightOutlineWarm

    static public let DarkBackground = NightBackground
    static public let DarkSurface = NightSurface
    static public let DarkSurfaceVariant = NightSurfaceVariant
    static public let DarkOnBackground = NightOnBackground
    static public let DarkOnSurface = NightOnBackground
    static public let DarkOnSurfaceVariant = NightOnSurfaceVariant
    static public let DarkOutline = NightOutline

    static public let BrandNavy = IndigoNight
    static public let BrandBlue = Vermillion
    static public let BrandSky = LanternGold
    static public let BrandCyan = RiverTeal
    static public let BrandInk = SumiInk
}

/// `Design.kt:filamentColor` — a filament colour hex as the menus and spool rows resolve it.
func filamentColor(_ colorHex: String?) -> Color? {
    guard let colorHex else { return nil }
    return Color(hex: colorHex)
}

// MARK: - Colour scheme (ui/theme/Theme.kt)

/// The `MaterialTheme.colorScheme` half of Theme.kt (`LightColors` / `DarkColors`). Compose
/// publishes it through a composition local; here it is an environment value, so every
/// component in this file resolves the same palette a `@Composable` would.
///
/// The roles are exactly the ones Theme.kt sets. `outlineVariant` is the one exception:
/// Theme.kt leaves it at the Material 3 baseline value (the `lightColorScheme`/`darkColorScheme`
/// defaults), which `SwatchDot` reads, so the baseline values are carried here.
/// Material's `inverse*`/`scrim` roles are not ported — no Design.kt component reads them.
/// Swift 6 requires `Sendable` here: with the palette exposed as `public static let`s, a
/// non-Sendable type would be shared mutable state, and the compiler reports every one of them.
/// The struct is purely immutable tokens, so the conformance is factual rather than asserted.
public struct AppColorScheme: Sendable {
    public var primary: Color
    public var onPrimary: Color
    public var primaryContainer: Color
    public var onPrimaryContainer: Color
    public var secondary: Color
    public var onSecondary: Color
    public var secondaryContainer: Color
    public var onSecondaryContainer: Color
    public var tertiary: Color
    public var onTertiary: Color
    public var tertiaryContainer: Color
    public var onTertiaryContainer: Color
    public var error: Color
    public var onError: Color
    public var errorContainer: Color
    public var onErrorContainer: Color
    public var background: Color
    public var onBackground: Color
    public var surface: Color
    public var onSurface: Color
    public var surfaceVariant: Color
    public var onSurfaceVariant: Color
    public var outline: Color
    public var outlineVariant: Color

    /// Theme.kt `LightColors`.
    static public let light = AppColorScheme(
        primary: .Vermillion,
        onPrimary: .white,
        primaryContainer: Color(argb: 0xFFFFE0D8),
        onPrimaryContainer: Color(argb: 0xFF410B05),
        secondary: .RiverTeal,
        onSecondary: .white,
        secondaryContainer: Color(argb: 0xFFC9EFE8),
        onSecondaryContainer: Color(argb: 0xFF00201D),
        tertiary: .LanternGold,
        onTertiary: Color(argb: 0xFF2A1A00),
        tertiaryContainer: Color(argb: 0xFFFFE7B8),
        onTertiaryContainer: Color(argb: 0xFF2A1A00),
        error: .Red600,
        onError: .white,
        errorContainer: .Red200,
        onErrorContainer: Color(argb: 0xFF410002),
        background: .PaperCream,
        onBackground: .SumiInk,
        surface: .WashiWhite,
        onSurface: .SumiInk,
        surfaceVariant: .LightSurfaceWarm,
        onSurfaceVariant: .LightOnSurfaceWarm,
        outline: .LightOutlineWarm,
        outlineVariant: Color(argb: 0xFFCAC4D0)
    )

    /// Theme.kt `DarkColors`.
    static public let dark = AppColorScheme(
        primary: Color(argb: 0xFFFFB49E),
        onPrimary: Color(argb: 0xFF5C1A0F),
        primaryContainer: Color(argb: 0xFF7A2A1C),
        onPrimaryContainer: Color(argb: 0xFFFFDAD2),
        secondary: Color(argb: 0xFF7FD8CB),
        onSecondary: Color(argb: 0xFF003731),
        secondaryContainer: Color(argb: 0xFF11514A),
        onSecondaryContainer: Color(argb: 0xFFBFE7E1),
        tertiary: Color(argb: 0xFFF3C96B),
        onTertiary: Color(argb: 0xFF422D00),
        tertiaryContainer: Color(argb: 0xFF604300),
        onTertiaryContainer: Color(argb: 0xFFFFE7B8),
        error: Color(argb: 0xFFFFB4AB),
        onError: Color(argb: 0xFF690005),
        errorContainer: Color(argb: 0xFF93000A),
        onErrorContainer: .Red200,
        background: .NightBackground,
        onBackground: .NightOnBackground,
        surface: .NightSurface,
        onSurface: .NightOnBackground,
        surfaceVariant: .NightSurfaceVariant,
        onSurfaceVariant: .NightOnSurfaceVariant,
        outline: .NightOutline,
        outlineVariant: Color(argb: 0xFF49454F)
    )

    /// `Theme.kt: LocalIsDarkTheme` — which palette the app is currently rendering.
    static public func resolving(_ scheme: SwiftUI.ColorScheme) -> AppColorScheme {
        scheme == .dark ? .dark : .light
    }
}

private struct AppColorSchemeEnvironmentKey: EnvironmentKey {
    /// Same default as Compose's `staticCompositionLocalOf { false }`: light.
    static let defaultValue = AppColorScheme.light
}

public extension EnvironmentValues {
    /// The iOS counterpart of reading `MaterialTheme.colorScheme` inside a Composable.
    public var appColorScheme: AppColorScheme {
        get { self[AppColorSchemeEnvironmentKey.self] }
        set { self[AppColorSchemeEnvironmentKey.self] = newValue }
    }
}

/// `Theme.kt: ElegooSlicerTheme`, as a view modifier: resolve the palette for the active
/// colour scheme, publish it to the tree, and set the status-bar appearance the way the
/// Composable's `SideEffect` does (`isAppearanceLightStatusBars = !darkTheme`).
/// `dynamicColor` (Android 12+ Material You) has no iOS equivalent and is not ported;
/// neither is MainActivity's animated `SpiritedBackground` canvas — the flat `background`
/// role stands in for it until the screen that needs it is ported.
public struct ElegooSlicerThemeModifier: ViewModifier {
    @Environment(\.colorScheme) private var systemScheme

    /// Theme.kt's `darkTheme` parameter; `nil` follows the system, like its default argument.
    public var darkTheme: Bool? = nil

    public func body(content: Content) -> some View {
        let dark = darkTheme ?? (systemScheme == .dark)
        let palette = dark ? AppColorScheme.dark : AppColorScheme.light
        content
            .environment(\.appColorScheme, palette)
            .tint(palette.primary)
            .background(palette.background)
            .preferredColorScheme(dark ? .dark : .light)
    }
}

public extension View {
    /// Replaces `ElegooSlicerTheme(darkTheme:) { … }` around the app's root content.
    public func elegooSlicerTheme(darkTheme: Bool? = nil) -> some View {
        modifier(ElegooSlicerThemeModifier(darkTheme: darkTheme))
    }
}

// MARK: - Shapes and spacing (ui/theme/Design.kt, ui/theme/Theme.kt)

/// `Design.kt: Radius` — the corner radii the components below actually use.
public enum Radius {
    static public let sm: CGFloat = 14
    static public let md: CGFloat = 20
    static public let lg: CGFloat = 28
    static public let xl: CGFloat = 36
}

/// `Design.kt: Space` — the spacing scale every component pads with.
public enum Space {
    static public let xs: CGFloat = 6
    static public let sm: CGFloat = 10
    static public let md: CGFloat = 16
    static public let lg: CGFloat = 24
    static public let xl: CGFloat = 32
}

/// `Theme.kt: SpiritedShapes`, the Material `shapes` scale. Design.kt's components use
/// `Radius`; this scale is ported for parity with the Android theme (M3 screens reach for
/// `MaterialTheme.shapes.small` where Design.kt would say `Radius.sm`).
public enum SpiritedShapes {
    static public let extraSmall: CGFloat = 12
    static public let small: CGFloat = 16
    static public let medium: CGFloat = 22
    static public let large: CGFloat = 28
    static public let extraLarge: CGFloat = 36
}

/// `Design.kt: brandPrimaryGradient`. Compose's `Brush.linearGradient(colors:)` runs
/// top-leading → bottom-trailing by default, which is what this `LinearGradient` does.
let brandPrimaryGradient = LinearGradient(
    colors: [.LanternGold, .Vermillion, .RiverTeal],
    startPoint: .topLeading,
    endPoint: .bottomTrailing
)

/// `Design.kt: brandDeepGradient`.
let brandDeepGradient = LinearGradient(
    colors: [.IndigoNight, .Vermillion],
    startPoint: .topLeading,
    endPoint: .bottomTrailing
)

// MARK: - Type scale (ui/theme/Type.kt)

/// One entry of the Type.kt scale: the font plus the letter spacing Compose pairs with it.
/// SwiftUI keeps tracking on `Text` rather than on `Font`, so a style is the pair and
/// `Text.styled(_:)` applies both — the counterpart of `Text(text, style =
/// MaterialTheme.typography.bodySmall)`.
/// `Sendable` for the same reason as `AppColorScheme`: `Typography` hands out nine `public static
/// let`s of this type, and Swift 6 rejects non-Sendable public static state.
public struct TextStyle: Sendable {
    public var font: Font
    public var tracking: CGFloat
}

public extension Text {
    /// Applies a `Typography` style (its font and its tracking) to this text.
    public func styled(_ style: TextStyle) -> some View {
        font(style.font).tracking(style.tracking)
    }
}

/// `Type.kt: ElegooTypography`. `AppFont` there is `FontFamily.SansSerif` — the platform's
/// default sans face, which on iOS is San Francisco, i.e. what `.system` resolves to.
/// Type.kt sets these nine styles and no others, so this enum has no `displayLarge` etc.
/// Compose sizes are sp (they scale with the OS text size); a fixed SwiftUI font size is
/// what the same numbers mean once Dynamic Type styles are not in play, which is what
/// Design.kt uses everywhere except `MaterialTheme.typography`.
public enum Typography {
    static public let headlineSmall = TextStyle(font: .system(size: 22, weight: .bold), tracking: 0)
    static public let titleLarge = TextStyle(font: .system(size: 20, weight: .semibold), tracking: 0)
    static public let titleMedium = TextStyle(font: .system(size: 16, weight: .semibold), tracking: 0.1)
    static public let titleSmall = TextStyle(font: .system(size: 14, weight: .medium), tracking: 0.1)
    static public let bodyLarge = TextStyle(font: .system(size: 16, weight: .regular), tracking: 0.2)
    static public let bodyMedium = TextStyle(font: .system(size: 14, weight: .regular), tracking: 0.2)
    static public let bodySmall = TextStyle(font: .system(size: 12, weight: .regular), tracking: 0.3)

    /// The eyebrow every section header uses. Type.kt sizes its tracking for the type size
    /// instead of the old fixed 1.2sp, which spread mixed-case names apart.
    static public let labelSmall = TextStyle(font: .system(size: 13, weight: .bold), tracking: 0.4)
    static public let labelLarge = TextStyle(font: .system(size: 15, weight: .semibold), tracking: 0.4)
}

// MARK: - Buttons (ui/theme/Design.kt)

/// `Design.kt: ButtonRole` — "what a button is for, spelled in how it looks".
public enum ButtonRole {
    /// The one thing to do on this screen. The only role that floats.
    case Primary
    /// A real alternative to Primary — the card surface with its gold hairline.
    case Secondary
    /// A quiet action next to a Primary one — flat tint, no edge.
    case Tonal
    /// Destroys something (Stop, Delete) — the error container.
    case Destructive
}

/// `Design.kt: ButtonSize` — the three heights buttons come in (the app used to invent
/// 50/54/56/62/64 dp per screen).
public enum ButtonSize {
    static public let Small: CGFloat = 44
    static public let Medium: CGFloat = 52
    static public let Large: CGFloat = 60
}

/// `Design.kt: ButtonPaint`. The fill is an `AnyShapeStyle` because Compose types every
/// role's background as a `Brush` (always a `SolidColor` for these roles); `ring` is the
/// optional `BorderStroke`. Ported names kept verbatim, so Kotlin's `ButtonSize.Small` is
/// `ButtonSize.Small` here too.
private struct ButtonPaint {
    var fill: AnyShapeStyle
    var content: Color
    var ring: (width: CGFloat, color: Color)? = nil
    var elevated: Bool = false
}

/// `Design.kt: buttonPaint` — the paint for a role, resolved against the active theme.
private func buttonPaint(role: ButtonRole, enabled: Bool, colors: AppColorScheme) -> ButtonPaint {
    if !enabled {
        return ButtonPaint(
            fill: AnyShapeStyle(colors.onSurface.opacity(0.10)),
            content: colors.onSurface.opacity(0.38)
        )
    }
    switch role {
    // Vermillion with a gold hairline: the wordmark's colour pair. Compose notes the old
    // three-stop gold→vermillion→teal fill went muddy brown at button size, so Primary is
    // flat even though `brandPrimaryGradient` exists.
    case .Primary:
        return ButtonPaint(
            fill: AnyShapeStyle(colors.primary),
            content: colors.onPrimary,
            ring: (width: 1, color: Color.LanternGold.opacity(0.55)),
            elevated: true
        )
    // Matches BrandCard exactly, so a secondary action looks like it belongs to the card.
    case .Secondary:
        return ButtonPaint(
            fill: AnyShapeStyle(colors.surface),
            content: colors.onSurface,
            ring: (width: 1, color: Color.LanternGold.opacity(0.22))
        )
    case .Tonal:
        return ButtonPaint(
            fill: AnyShapeStyle(colors.secondaryContainer),
            content: colors.onSecondaryContainer
        )
    case .Destructive:
        return ButtonPaint(
            fill: AnyShapeStyle(colors.errorContainer),
            content: colors.onErrorContainer
        )
    }
}

/// `Design.kt: buttonShape` — the corner a button of a given height gets; small buttons
/// are less round.
private func buttonShape(_ height: CGFloat) -> CGFloat {
    height <= ButtonSize.Small ? Radius.sm : Radius.md
}

/// The chrome Compose builds inline on every clickable control (`buttonPaint` + `clickable`
/// + the `graphicsLayer` press scale from `animateFloatAsState(spring(dampingRatio = 0.55f))`)
/// as one ButtonStyle, so BrandButton, BrandIconButton, SettingsRow and SwitchRow cannot
/// drift apart the way the app's five hand-drawn buttons did before Design.kt existed.
///
/// Compose shadows take an ambient and a spot colour; SwiftUI takes one, so each call site
/// passes the pair's stronger (spot) colour at Compose's elevation.
private struct RoleButtonStyle<Corner: InsettableShape>: ButtonStyle {
    var paint: ButtonPaint
    var corner: Corner
    var pressedScale: CGFloat = 0.97
    var shadow: (radius: CGFloat, color: Color)? = nil

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(paint.content)
            .background(paint.fill, in: corner)
            .overlay {
                if let ring = paint.ring {
                    corner.strokeBorder(ring.color, lineWidth: ring.width)
                }
            }
            // A role with no elevation passes `.clear`/0 instead of omitting the modifier.
            .shadow(color: shadow?.color ?? .clear, radius: shadow?.radius ?? 0)
            .scaleEffect(configuration.isPressed ? pressedScale : 1)
            .animation(.spring(response: 0.3, dampingFraction: 0.55), value: configuration.isPressed)
    }
}

/// `Design.kt: BrandButton` — the text button. Compose takes an icon composable, which
/// every caller fills with a Material icon; the port takes the SF Symbol name instead.
/// Compose callers size the width with `Modifier.fillMaxWidth()`; here the button fixes the
/// height only, so add `.frame(maxWidth: .infinity)` the same way.
public struct BrandButton: View {
    public var text: String
    public var onClick: () -> Void
    public var role: ButtonRole = .Primary
    public var enabled: Bool = true
    public var icon: String? = nil
    public var loading: Bool = false
    public var height: CGFloat = ButtonSize.Medium
    public var fullWidth: Bool = false

    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        let paint = buttonPaint(role: role, enabled: enabled, colors: colors)
        Button(action: onClick) {
            Group {
                if loading {
                    // Compose draws a 20.dp ring at 2.dp stroke; the SwiftUI ring's size is
                    // its control size, so `.small` (≈22 pt) is the closest one.
                    ProgressView()
                        .controlSize(.small)
                        .tint(paint.content)
                } else {
                    HStack(spacing: 8) {
                        if let icon {
                            Image(systemName: icon)
                        }
                        Text(text)
                            .styled(labelStyle)
                            .lineLimit(1)
                    }
                }
            }
            .padding(.horizontal, 16)
            .frame(maxWidth: fullWidth ? .infinity : nil)
            .frame(height: height)
        }
        .disabled(!(enabled && !loading))
        .buttonStyle(
            RoleButtonStyle(
                paint: paint,
                corner: RoundedRectangle(cornerRadius: buttonShape(height), style: .circular),
                pressedScale: 0.97,
                // Compose: 12.dp with LanternGold 0.30 ambient + Vermillion 0.36 spot.
                shadow: paint.elevated ? (radius: 12, color: Color.Vermillion.opacity(0.36)) : nil
            )
        )
    }

    /// Compose picks the label size from the button height (16 / 15 / 14 sp, SemiBold,
    /// 0.1 tracking).
    private var labelStyle: TextStyle {
        if height >= ButtonSize.Large { return TextStyle(font: .system(size: 16, weight: .semibold), tracking: 0.1) }
        if height >= ButtonSize.Medium { return TextStyle(font: .system(size: 15, weight: .semibold), tracking: 0.1) }
        return TextStyle(font: .system(size: 14, weight: .semibold), tracking: 0.1)
    }
}

/// `Design.kt: BrandIconButton` — the icon-sized sibling of `BrandButton`: "the trash icon in
/// a row, the header's settings gear and the sheet's back arrow stop each being their own
/// one-off shape".
public struct BrandIconButton: View {
    public var icon: String
    public var contentDescription: String
    public var onClick: () -> Void
    public var size: CGFloat = 44
    public var role: ButtonRole = .Tonal
    public var enabled: Bool = true

    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        let paint = buttonPaint(role: role, enabled: enabled, colors: colors)
        Button(action: onClick) {
            // Compose sizes the glyph with `Modifier.size(size * 0.45f)`; an SF Symbol takes
            // its rendered size from its font, so the same ratio goes there.
            Image(systemName: icon)
                .font(.system(size: size * 0.45))
                .frame(width: size, height: size)
        }
        .disabled(!enabled)
        .buttonStyle(
            RoleButtonStyle(
                paint: paint,
                corner: Circle(),
                pressedScale: 0.90,
                // Compose: 10.dp, LanternGold 0.30 ambient + Vermillion 0.36 spot.
                shadow: paint.elevated ? (radius: 10, color: Color.Vermillion.opacity(0.36)) : nil
            )
        )
    }
}

// MARK: - Cards, rows and headers (ui/theme/Design.kt)

/// `Design.kt: BrandCard` — the surface every screen builds on: Radius.lg, a gold hairline
/// and a soft shadow. Compose defaults the fill to `colorScheme.surface` at 0.92 alpha;
/// that default is resolved from the environment here, so an override stays possible.
public struct BrandCard<Content: View>: View {
    public var contentPadding: CGFloat = 20
    public var background: Color? = nil
    @ViewBuilder public var content: () -> Content

    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        let shape = RoundedRectangle(cornerRadius: Radius.lg, style: .circular)
        content()
            // Compose: LocalContentColor provides colorScheme.onSurface.
            .foregroundStyle(colors.onSurface)
            .padding(contentPadding)
            .background(background ?? colors.surface.opacity(0.92), in: shape)
            .overlay(shape.strokeBorder(Color.LanternGold.opacity(0.18), lineWidth: 1))
            // Compose: 10.dp, LanternGold 0.16 ambient + Vermillion 0.12 spot.
            .shadow(color: Color.Vermillion.opacity(0.12), radius: 10)
    }
}

/// `Design.kt: BrandSectionLabel` — the eyebrow above a group of cards. Both the type and
/// the colour come from the theme, so a label matches whichever theme draws it (the old
/// hardcoded 12sp/1.2sp/BrandBlue version sank into the dark background).
public struct BrandSectionLabel: View {
    public var text: String
    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        Text(text)
            .styled(Typography.labelSmall)
            .foregroundStyle(colors.primary)
    }
}

/// `Design.kt: DetailRow` — a label with its value on one line, "the shape every summary
/// card in the app drew by hand".
public struct DetailRow: View {
    public var label: String
    public var value: String
    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        // Compose: Row(horizontalArrangement = SpaceBetween), label padded 16.dp from the
        // value, value `weight(1f, fill = false)` — take only the width it needs.
        HStack(alignment: .firstTextBaseline, spacing: Space.md) {
            Text(label)
                .styled(Typography.bodySmall)
                .foregroundStyle(colors.onSurfaceVariant)
            // Compose reuses bodySmall but adds `fontWeight = FontWeight.SemiBold` on the value.
            Text(value)
                .styled(TextStyle(font: .system(size: 12, weight: .semibold), tracking: 0.3))
                .frame(maxWidth: .infinity, alignment: .trailing)
                .multilineTextAlignment(.trailing)
        }
        .frame(maxWidth: .infinity)
    }
}

/// `Design.kt: SettingsRow` — a row that opens something: icon, title, subtitle, chevron.
/// "It replaces the stacked icon-over-text tile whenever the action takes the full width".
public struct SettingsRow: View {
    /// Compose takes a Material `ImageVector`; the iOS counterpart is an SF Symbol name.
    public var icon: String
    public var title: String
    public var subtitle: String
    public var onClick: () -> Void
    public var role: ButtonRole = .Secondary

    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        let paint = buttonPaint(role: role, enabled: true, colors: colors)
        Button(action: onClick) {
            HStack(alignment: .center, spacing: 12) {
                IconTile(icon: icon)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 15, weight: .semibold))
                        .lineLimit(1)
                    Text(subtitle)
                        .styled(Typography.bodySmall)
                        .foregroundStyle(colors.onSurfaceVariant)
                        .lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "chevron.right")
                    .font(.system(size: 18))
                    .foregroundStyle(colors.onSurfaceVariant)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .frame(maxWidth: .infinity, minHeight: 64)   // Compose: fillMaxWidth().heightIn(min = 64.dp)
        }
        .buttonStyle(
            RoleButtonStyle(
                paint: paint,
                corner: RoundedRectangle(cornerRadius: Radius.md, style: .circular),
                pressedScale: 0.99,
                shadow: paint.elevated ? (radius: 12, color: Color.Vermillion.opacity(0.36)) : nil
            )
        )
    }
}

/// `Design.kt: SwitchRow` — a boolean setting with the same body as `SettingsRow`, so no
/// two switch rows differ. The row owns the tap ("the 64.dp row is the touch target instead
/// of the small control") and the switch only shows the state.
public struct SwitchRow: View {
    public var icon: String
    public var title: String
    public var subtitle: String
    public var checked: Bool
    /// Marked `@Sendable` because SwiftUI's `Binding` setter is: Compose's `onCheckedChange`
    /// is a plain lambda, and the row hands it to the `Toggle` it renders.
    public var onCheckedChange: @Sendable (Bool) -> Void
    public var role: ButtonRole = .Secondary

    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        let paint = buttonPaint(role: role, enabled: true, colors: colors)
        Button(action: { onCheckedChange(!checked) }) {
            HStack(alignment: .center, spacing: 12) {
                IconTile(icon: icon)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 15, weight: .semibold))
                        .lineLimit(1)
                    Text(subtitle)
                        .styled(Typography.bodySmall)
                        .foregroundStyle(colors.onSurfaceVariant)
                        .lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Toggle(isOn: Binding(get: { checked }, set: onCheckedChange)) {
                    EmptyView()
                }
                .toggleStyle(.switch)
                .labelsHidden()
                .allowsHitTesting(false)   // Compose: Switch(checked, onCheckedChange = null)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .frame(maxWidth: .infinity, minHeight: 64)
        }
        .buttonStyle(
            RoleButtonStyle(
                paint: paint,
                corner: RoundedRectangle(cornerRadius: Radius.md, style: .circular),
                pressedScale: 0.99,
                shadow: paint.elevated ? (radius: 12, color: Color.Vermillion.opacity(0.36)) : nil
            )
        )
    }
}

/// The 34.dp tinted circle behind a row's icon: Compose draws it in both `SettingsRow` and
/// `SwitchRow` from `colorScheme.primary` at 0.12 with an 18.dp glyph, so it is spelled once.
private struct IconTile: View {
    var icon: String
    var size: CGFloat = 34
    var glyph: CGFloat = 18

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        ZStack {
            Circle()
                .fill(colors.primary.opacity(0.12))
                .frame(width: size, height: size)
            Image(systemName: icon)
                .font(.system(size: glyph))
                .foregroundStyle(colors.primary)
        }
    }
}

/// `Design.kt: BrandWordmark` — the gradient tile with the layers glyph and the word.
/// Compose defaults `dark` to `LocalIsDarkTheme.current`; `nil` here reads the same thing
/// from the environment, while an explicit value still overrides it.
public struct BrandWordmark: View {
    public var dark: Bool? = nil
    @Environment(\.colorScheme) private var systemScheme

    public var body: some View {
        let isDark = dark ?? (systemScheme == .dark)
        HStack(spacing: 8) {
            ZStack {
                // The SF Symbol counterpart of Material's `Icons.Filled.Layers`.
                Image(systemName: "square.stack.3d.up.fill")
                    .font(.system(size: 19))
                    .foregroundStyle(.white)
            }
            .frame(width: 34, height: 34)
            .background(brandPrimaryGradient, in: RoundedRectangle(cornerRadius: 11, style: .circular))
            .overlay(
                RoundedRectangle(cornerRadius: 11, style: .circular)
                    .strokeBorder(Color.LanternGold.opacity(0.55), lineWidth: 1.5)
            )
            // Compose: 8.dp, LanternGold 0.35 ambient + Vermillion 0.35 spot.
            .shadow(color: Color.Vermillion.opacity(0.35), radius: 8)

            Text(verbatim: "SLICEPILOT")
                .font(.system(size: 15, weight: .black))
                .tracking(1.2)
                .foregroundStyle(isDark ? Color.PaperCream : Color.BrandInk)
                .lineLimit(1)
                .fixedSize(horizontal: true, vertical: false)  // requiredWidth(IntrinsicSize.Max)
        }
    }
}

// MARK: - Choosers (ui/theme/Design.kt)

/// `Design.kt: SegmentedControl` — "one choice out of a short list, drawn as a single
/// control with the chosen segment raised", shared by the Files shelf switcher and the
/// printer's nozzle picker so one screen does not draw chips and another draws tabs.
public struct SegmentedControl: View {
    public var options: [String]
    public var selectedIndex: Int
    public var onSelect: (Int) -> Void

    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        let shell = RoundedRectangle(cornerRadius: Radius.md, style: .circular)
        if options.isEmpty {
            // Compose: `if (options.isEmpty()) return`.
            EmptyView()
        } else {
            HStack(spacing: 3) {
                ForEach(options.indices, id: \.self) { index in
                    let active = index == selectedIndex
                    Text(options[index])
                        .font(.system(size: 14, weight: active ? .bold : .medium))
                        .foregroundStyle(active ? colors.onSurface : colors.onSurfaceVariant)
                        .lineLimit(1)
                        .padding(.vertical, 9)
                        .frame(maxWidth: .infinity)            // Compose: Modifier.weight(1f)
                        .background(active ? colors.surface : .clear,
                                    in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                        .contentShape(RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                        .onTapGesture { onSelect(index) }
                }
            }
            .padding(3)
            .frame(maxWidth: .infinity)
            .background(colors.surfaceVariant.opacity(0.55), in: shell)
            .overlay(shell.strokeBorder(Color.LanternGold.opacity(0.18), lineWidth: 1))
        }
    }
}

/// `Design.kt: MenuOption` — the words a field and its menu row show, the value picking it
/// selects, and the colour to draw next to it. Carrying the value is what lets Print setup
/// hand back a real key instead of guessing which identically named spool was meant.
/// SwiftUI needs the element hashable to render the list, so `Value` is `Hashable` where
/// Kotlin only needed `==`.
public struct MenuOption<Value: Hashable>: Hashable {
    public var label: String
    public var value: Value
    public var swatch: Color? = nil
}

/// `Design.kt: SwatchDot` — a filament colour as every menu and spool row draws it: the
/// colour inside a thin ring.
public struct SwatchDot: View {
    public var color: Color?
    public var size: CGFloat = 18
    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        Circle()
            .fill(color ?? colors.outline)
            .frame(width: size, height: size)
            .overlay(Circle().strokeBorder(colors.outlineVariant, lineWidth: 1))
    }
}

/// A swatch as a system menu can draw it. iOS `Menu` items render only their text and one image
/// (a SwiftUI shape inside the label is dropped), and a template image is tinted to the menu's
/// text colour, so the dot is drawn into a bitmap and marked `.alwaysOriginal` to keep its colour.
/// Android's menus draw `SwatchDot` as each item's `leadingIcon`.
public func swatchMenuImage(_ color: Color, diameter: CGFloat = 18) -> Image {
    let fill = UIColor(color)
    let bitmap = UIGraphicsImageRenderer(size: CGSize(width: diameter, height: diameter)).image { _ in
        let dot = UIBezierPath(ovalIn: CGRect(x: 0.5, y: 0.5, width: diameter - 1, height: diameter - 1))
        fill.setFill()
        dot.fill()
        // The thin ring SwatchDot draws, so white and near-background spools stay visible.
        UIColor.systemGray3.setStroke()
        dot.lineWidth = 1
        dot.stroke()
    }
    return Image(uiImage: bitmap.withRenderingMode(.alwaysOriginal))
}

/// `Design.kt: DropdownRow` — a labelled setting whose value opens a menu (the third shape a
/// setting comes in, after `SegmentedControl` and the AdvancedSettings steppers). Compose
/// builds it from `ExposedDropdownMenuBox` + `OutlinedTextField`; SwiftUI's counterpart is a
/// `Menu` whose label is the field. `enabled` covers the states where the field exists but
/// has nothing to offer — a printer with no processes, a process with no filaments.
public struct DropdownRow<Value: Hashable>: View {
    public var label: String
    public var options: [MenuOption<Value>]
    public var selected: Value?
    public var onSelect: (Value) -> Void
    public var enabled: Bool = true
    public var placeholder: String = String(localized: "Not set")

    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        let field = RoundedRectangle(cornerRadius: Radius.md, style: .circular)
        let selectedOption = options.first { $0.value == selected }
        VStack(alignment: .leading, spacing: Space.xs) {
            BrandSectionLabel(text: label)
            // Compose keeps the open state in `expanded` to drive
            // `ExposedDropdownMenuDefaults.TrailingIcon(expanded)`; SwiftUI's `Menu` has no
            // open-state binding on iOS, so the trailing icon is the static chevron form and
            // `enabled` is enforced with `.disabled` instead of `onExpandedChange`.
            Menu {
                ForEach(options, id: \.self) { option in
                    Button {
                        onSelect(option.value)
                    } label: {
                        // Compose: `leadingIcon = option.swatch?.let { SwatchDot(it) }` — the
                        // dot only appears for an option that actually has a colour. A menu item
                        // shows only text + one image, so the dot goes in as a bitmap icon.
                        if let swatch = option.swatch {
                            Label {
                                Text(option.label)
                            } icon: {
                                swatchMenuImage(swatch)
                            }
                        } else {
                            Text(option.label)
                        }
                    }
                }
            } label: {
                HStack(spacing: Space.sm) {
                    if let swatch = selectedOption?.swatch {
                        SwatchDot(color: swatch)
                    }
                    Text(selectedOption?.label ?? placeholder)
                        .styled(Typography.bodyLarge)      // OutlinedTextField's text style
                        .foregroundStyle(selectedOption == nil && enabled
                                         ? colors.onSurfaceVariant
                                         : colors.onSurface)
                        .lineLimit(2)                          // Compose: maxLines = 2
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Image(systemName: "chevron.down")          // ExposedDropdownMenuDefaults.TrailingIcon
                        .font(.system(size: 14))
                        .foregroundStyle(colors.onSurfaceVariant)
                }
                .padding(Space.md)                             // the field's 16.dp content padding
                .frame(maxWidth: .infinity)
                .background(colors.surface, in: field)
                .overlay(field.strokeBorder(colors.outline, lineWidth: 1))
            }
            .buttonStyle(.plain)
            .disabled(!enabled)
        }
        .frame(maxWidth: .infinity)
    }
}

// MARK: - Empty and loading states

/// `ui/LibraryScreen.kt: EmptyShelf` — "an empty shelf: icon, what would fill it, and the
/// one tap that does". Design.kt itself has no empty state, and this is the only one the
/// Android app has (Files draws it for an empty G-code or photo shelf), so it is ported with
/// the rest of the system for Phase 4's LibraryScreen. Compose names the body text `body`,
/// which is Swift's reserved name for the view, so it is `message` here.
public struct EmptyShelf: View {
    public var icon: String
    public var title: String
    public var message: String
    /// Compose: `action: Pair<String, () -> Unit>?`.
    public var action: (label: String, onClick: () -> Void)? = nil

    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        BrandCard {
            VStack(spacing: 12) {
                IconTile(icon: icon, size: 56, glyph: 26)
                Text(title)
                    .font(.system(size: 16, weight: .bold))
                    .foregroundStyle(colors.onSurface)
                Text(message)
                    .font(.system(size: 13))
                    .foregroundStyle(colors.onSurfaceVariant)
                    .multilineTextAlignment(.center)
                if let action {
                    BrandButton(text: action.label, onClick: action.onClick, fullWidth: true)
                }
            }
            .frame(maxWidth: .infinity)
        }
        .frame(maxWidth: .infinity)
    }
}

/// `ui/components/WavyDots.kt` — "three dots rising and falling one after another… for
/// 'a fetch is in flight and its content will replace this'". Compose drives them from one
/// shared 1100 ms `rememberInfiniteTransition`; `TimelineView(.animation)` is the same
/// continuous clock, so the sine and the third-cycle offsets port unchanged.
public struct WavyDots: View {
    public var dotSize: CGFloat = 7
    public var waveHeight: CGFloat = 5
    /// Compose: `color = MaterialTheme.colorScheme.primary`.
    public var color: Color? = nil

    @Environment(\.appColorScheme) private var colors

    public var body: some View {
        let tint = color ?? colors.primary
        TimelineView(.animation) { context in
            // One shared looping 0→1 phase over the 1100 ms cycle.
            let phase = context.date.timeIntervalSinceReferenceDate
                .truncatingRemainder(dividingBy: 1.1) / 1.1
            HStack(spacing: 6) {
                ForEach(0..<3, id: \.self) { dot in
                    // Sine over the shared phase: continuous across the loop restart.
                    let wave = (sin((phase + Double(dot) / 3) * 2 * .pi) + 1) / 2
                    Circle()
                        .fill(tint)
                        .frame(width: dotSize, height: dotSize)
                        .offset(y: waveHeight * CGFloat(wave * 2 - 1))
                        .opacity(wave * 0.5 + 0.5)
                }
            }
        }
    }
}
