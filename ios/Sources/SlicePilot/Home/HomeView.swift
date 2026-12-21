import SwiftUI
import SliceKit
import UniformTypeIdentifiers

/// `ui/HomeScreen.kt` — "Home: the state of the current project (printer, loaded model, live
/// print) on top, the model feed (search + one block per source) below it."
///
/// The port keeps Compose's structure and, where Kotlin used a raw dp value instead of a
/// `Design.kt` token, the same number (the list's 20-point gutter and its 104-point bottom
/// padding exist to clear the floating button, so they are literals here too). Compose's
/// comment about the local-file entry point still describes this screen: "browsing is the page
/// itself, so the only action that needs to float is opening a file from this device."
struct HomeView: View {
    @ObservedObject var vm: HomeViewModel
    var animateBackground: Bool = true
    @Environment(\.appColorScheme) private var colors

    /// Compose derives the button's shape from the list:
    /// `fabExpanded = firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset < 80`
    /// ("collapses to icon-only while scrolling down so feed cards and 'See more' stay clear").
    @State private var scrollOffset: CGFloat = 0
    private var fabExpanded: Bool { scrollOffset < 80 }

    var body: some View {
        NavigationStack {
            ZStack(alignment: .bottomTrailing) {
                scrollContent
                LocalModelFloatingButton(expanded: fabExpanded) { vm.pickLocalFile() }
                    .padding(.trailing, 20)
                    .padding(.bottom, 16)
            }
            // Home paints its own header row (the wordmark), so there is no nav bar: MainActivity's
            // root Scaffold sets contentWindowInsets = 0 and every screen draws its own chrome.
            .toolbar(.hidden, for: .navigationBar)
        }
    }

    /// The LazyColumn: every Kotlin `item { }` in order, in the same order, with the same
    /// conditions. Adapts column count, horizontal padding, and max width for iPhone and iPad
    /// portrait/landscape using `AdaptiveLayout.feedSpec(for:)`.
    private var scrollContent: some View {
        GeometryReader { proxy in
            let spec = AdaptiveLayout.feedSpec(for: proxy.size.width)
            ScrollView {
                VStack(alignment: .leading, spacing: 20) {
                    // 1. A print this app started: the banner owns the screen while the job runs.
                    if vm.printLive, let status = vm.printStatus {
                        PrintInProgressBanner(status: status) { vm.openPrintMonitor() }
                    }

                    // 2. Wordmark, printer pill, theme toggle.
                    HomeHeader(vm: vm, compact: spec.widthClass == .compact)

                    // 3. No native library → say so instead of showing an empty shell.
                    if !SliceEngine.isLoaded {
                        BigCard(
                            icon: "exclamationmark.triangle.fill",
                            iconBackground: colors.errorContainer,
                            title: String(localized: "Slicing engine missing"),
                            subtitle: String(localized: "The native library failed to load. Reinstall SlicePilot from the App Store."),
                            action: nil
                        )
                    }

                    // 4. Parsing progress, with Kotlin's elapsed-based estimate.
                    if vm.modelLoading {
                        ModelLoadingCard(progress: vm.modelLoadProgress)
                    }

                    // 5. A failed load, dismissible.
                    if let error = vm.modelError {
                        ModelErrorCard(error: error, onDismiss: { vm.dismissModelError() })
                    }

                    // 6. "The Find tab's feed, inline: search + one block per source."
                    ModelFindFeed(browser: vm.browser, layoutSpec: spec) { vm.seeMore($0) }
                }
                .padding(.horizontal, spec.horizontalPadding)
                .padding(.top, spec.widthClass == .compact ? 8 : 16)
                .padding(.bottom, 104)
                .frame(maxWidth: spec.maxContentWidth, alignment: .leading)
                .frame(maxWidth: .infinity)
                .background(
                    GeometryReader { inner in
                        Color.clear.preference(
                            key: ScrollOffsetKey.self,
                            value: -inner.frame(in: .named("homeScroll")).origin.y
                        )
                    }
                )
            }
            .coordinateSpace(name: "homeScroll")
            .onPreferenceChange(ScrollOffsetKey.self) { scrollOffset = $0 }
            .background {
                SpiritedBackground(darkTheme: vm.darkTheme, animate: animateBackground)
            }
        }
    }
}

// MARK: - Header (HomeScreen.kt's header row)

/// The header row: wordmark, ambient printer-status pill, theme toggle.
private struct HomeHeader: View {
    @ObservedObject var vm: HomeViewModel
    var compact: Bool = true
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        HStack(spacing: 8) {
            BrandWordmark(dark: vm.darkTheme)
            Spacer()
            PrinterStatusPill(
                printer: vm.selectedPrinter,
                maxLabelWidth: compact ? 128 : 220
            ) { vm.openConnect() }
            BrandIconButton(
                icon: vm.darkTheme ? "sun.max.fill" : "moon.fill",
                contentDescription: vm.darkTheme ? String(localized: "Light mode") : String(localized: "Dark mode"),
                onClick: { vm.toggleTheme() },
                role: .Secondary
            )
        }
    }
}

/// `HomeScreen.kt:PrinterStatusPill` — "compact header pill showing whether a printer is
/// connected (green/gold dot + model) or disconnected ('Connect')". Tapping opens connect.
private struct PrinterStatusPill: View {
    let printer: ConnectedPrinter?
    var maxLabelWidth: CGFloat = 128
    let onClick: () -> Void
    @Environment(\.appColorScheme) private var colors

    /// Compose: grey when nothing is connected, MossGreen when it is online, LanternGold for a
    /// printer that is paired but offline.
    private var dotColor: Color {
        guard let printer else { return colors.outline }
        return printer.online ? Color.MossGreen : Color.LanternGold
    }

    /// Compose prefers the machine model over the user's nickname, then falls back to "Connected".
    private var label: String {
        guard let printer else { return String(localized: "Connect") }
        return printer.model.isEmpty ? String(localized: "Connected") : printer.model
    }

    var body: some View {
        Button(action: onClick) {
            HStack(spacing: 7) {
                Circle()
                    .fill(dotColor)
                    .frame(width: 8, height: 8)
                Text(label)
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.onSurface)
                    .lineLimit(1)
                    .truncationMode(.tail)
                    .frame(maxWidth: maxLabelWidth)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .frame(minHeight: 38)
            .background(colors.surface.opacity(0.92), in: Capsule())
            .overlay(Capsule().stroke(Color.LanternGold.opacity(0.25), lineWidth: 1))
        }
        .buttonStyle(.plain)
    }
}

// MARK: - BigCard (HomeScreen.kt:BigCard)

/// `HomeScreen.kt:BigCard` — the icon-title-subtitle card Home uses twice (engine missing, connect
/// your printer). Kotlin's signature takes a composable icon; the port takes an SF Symbol name,
/// and an optional action because the iOS copy of the Play-store deep link is not available yet.
struct BigCard: View {
    let icon: String
    let iconBackground: Color
    let title: String
    let subtitle: String
    var action: (() -> Void)?
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        Button {
            action?()
        } label: {
            VStack(alignment: .leading, spacing: 12) {
                ZStack {
                    Circle().fill(iconBackground)
                    Image(systemName: icon)
                        .font(.system(size: 22, weight: .semibold))
                        .foregroundStyle(colors.onSurfaceVariant)
                }
                .frame(width: 58, height: 58)
                .overlay(Circle().stroke(Color.LanternGold.opacity(0.18), lineWidth: 1))

                Text(title)
                    .styled(Typography.titleLarge)
                    .foregroundStyle(colors.onSurface)
                Text(subtitle)
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.onSurfaceVariant)
                    .lineLimit(2)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(18)
            .background(colors.surface.opacity(0.92), in: RoundedRectangle(cornerRadius: Radius.lg))
            .overlay(
                RoundedRectangle(cornerRadius: Radius.lg)
                    .stroke(Color.LanternGold.opacity(0.22), lineWidth: 1)
            )
        }
        .buttonStyle(.plain)
        .disabled(action == nil)
    }
}

// MARK: - Parsing progress (HomeScreen.kt's modelLoading block)

/// The 160-pt `surfaceVariant` placeholder with the progress ring, including Kotlin's
/// elapsed-based "roughly N s left" line: it appears from 5 % and only when the estimate exceeds
/// two seconds, so a fast parse never flashes a number.
struct ModelLoadingCard: View {
    let progress: Int?
    @Environment(\.appColorScheme) private var colors
    @State private var started = Date()

    /// `(elapsedRealtime() - loadStart) / 1000.0`, then `elapsed * (100 - p) / p`.
    private var secondsLeft: Int? {
        guard let progress, progress > 0, progress >= 5 else { return nil }
        let elapsed = Date().timeIntervalSince(started)
        let remaining = elapsed * Double(100 - progress) / Double(progress)
        return remaining > 2 ? Int(remaining) : nil
    }

    var body: some View {
        VStack(spacing: 12) {
            if let progress, progress > 0 {
                ProgressView(value: Double(progress), total: 100)
                    .progressViewStyle(.circular)
                    .frame(width: 48, height: 48)
                Text("Loading model… \(progress)%")
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.onSurface)
                if let secondsLeft {
                    Text("~\(secondsLeft) s left")
                        .styled(Typography.bodySmall)
                        .foregroundStyle(colors.onSurfaceVariant)
                }
            } else {
                ProgressView()
                    .frame(width: 48, height: 48)
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: 160)
        .background(colors.surfaceVariant, in: RoundedRectangle(cornerRadius: 24))
    }
}

// MARK: - Failed load (HomeScreen.kt's mErr block)

/// The dismissible error surface: `errorContainer` background, warning glyph, `code · message`.
struct ModelErrorCard: View {
    let error: ModelError
    let onDismiss: () -> Void
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(colors.onErrorContainer)
            VStack(alignment: .leading, spacing: 2) {
                Text("Model failed to load")
                    .styled(Typography.titleSmall)
                    .foregroundStyle(colors.onErrorContainer)
                Text("\(error.code) · \(error.message)")
                    .styled(Typography.bodySmall)
                    .foregroundStyle(colors.onErrorContainer)
                    .lineLimit(3)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Button(action: onDismiss) {
                Text("Dismiss").styled(Typography.titleSmall).foregroundStyle(colors.onErrorContainer)
            }
            .buttonStyle(.plain)
        }
        .padding(16)
        .background(colors.errorContainer, in: RoundedRectangle(cornerRadius: Radius.md))
    }
}

// MARK: - Live print banner (HomeScreen.kt:PrintInProgressBanner)

/// "Home banner for a live print (started via this app): state, progress, file and remaining
/// time; tapping opens the print monitor screen."
struct PrintInProgressBanner: View {
    let status: PrintStatus
    let onClick: () -> Void
    @Environment(\.appColorScheme) private var colors

    /// Kotlin's state → wording table, `else -> "Printing"`.
    private var title: String {
        switch status.state {
        case .paused: String(localized: "Print paused")
        case .pausing: String(localized: "Pausing…")
        case .resuming: String(localized: "Resuming…")
        case .connecting: String(localized: "Connecting to printer…")
        default: String(localized: "Printing")
        }
    }

    /// `filename · Layer 3/120 · 1h 12m left` — each part only when the printer reported it.
    private var detail: String {
        var parts: [String] = []
        if !status.filename.isEmpty { parts.append(status.filename) }
        if status.currentLayer > 0, status.totalLayer > 0 {
            parts.append(String(localized: "Layer \(status.currentLayer)/\(status.totalLayer)"))
        }
        if let remaining = status.remainingSec, remaining > 0 {
            let roundedMin = (remaining + 30) / 60
            if roundedMin <= 0 {
                parts.append(String(localized: "< 1m left"))
            } else if roundedMin >= 60 {
                parts.append(String(localized: "\(roundedMin / 60)h \(roundedMin % 60)m left"))
            } else {
                parts.append(String(localized: "\(roundedMin)m left"))
            }
        }
        return parts.joined(separator: " · ")
    }

    var body: some View {
        Button(action: onClick) {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    Image(systemName: "printer.fill")
                        .font(.system(size: 15))
                        .foregroundStyle(colors.onPrimaryContainer)
                    Text(title)
                        .styled(Typography.titleSmall)
                        .foregroundStyle(colors.onPrimaryContainer)
                    Spacer()
                    if (1...100).contains(status.progress) {
                        // Kotlin asks for tabular figures ("tnum") so the counter does not jitter.
                        Text("\(status.progress)%")
                            .styled(Typography.titleSmall)
                            .monospacedDigit()
                            .foregroundStyle(colors.onPrimaryContainer)
                    }
                }
                if !detail.isEmpty {
                    Text(detail)
                        .styled(Typography.bodySmall)
                        .foregroundStyle(colors.onPrimaryContainer)
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
                // CONNECTING has no progress to show, so the bar is indeterminate there.
                if status.state == .connecting {
                    ProgressView()
                        .progressViewStyle(.linear)
                        .frame(height: 6)
                        .tint(colors.primary)
                } else {
                    ProgressView(value: min(max(Double(status.progress), 0), 100), total: 100)
                        .progressViewStyle(.linear)
                        .frame(height: 6)
                        .tint(colors.primary)
                }
            }
            .padding(14)
            .background(colors.primaryContainer, in: RoundedRectangle(cornerRadius: 18))
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Floating "Local model" button (HomeScreen.kt's ExtendedFloatingActionButton)

/// The extended FAB. Expanded it carries the label; collapsed it is the icon alone, which is what
/// keeps the feed's "See more" targets reachable while scrolling.
private struct LocalModelFloatingButton: View {
    let expanded: Bool
    let onClick: () -> Void
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        Button(action: onClick) {
            Group {
                if expanded {
                    Label {
                        Text("Local model").styled(Typography.labelLarge)
                    } icon: {
                        Image(systemName: "folder")
                    }
                    .foregroundStyle(colors.onPrimary)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 12)
                } else {
                    Image(systemName: "folder")
                        .font(.system(size: 18, weight: .semibold))
                        .foregroundStyle(colors.onPrimary)
                        .padding(12)
                }
            }
            .background(colors.primary, in: RoundedRectangle(cornerRadius: 18))
        }
        .buttonStyle(.plain)
        .animation(.easeInOut(duration: 0.2), value: expanded)
    }
}

/// Feeds the ScrollView's content offset to `HomeView`, replacing Compose's
/// `LazyListState.firstVisibleItemScrollOffset`.
private struct ScrollOffsetKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = min(value, nextValue())
    }
}

// MARK: - Destinations

/// What a `HomeRoute` presents. Hosted at `RootView` so ConnectSheet and overlays work from any tab.
struct HomeRouteDestination: View {
    let route: HomeRoute
    @ObservedObject var vm: HomeViewModel
    var onLocalFilePicked: ((URL) -> Void)? = nil
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        switch route {
        case .localFilePicker:
            LocalModelPicker(
                onPick: { url in
                    if let onLocalFilePicked {
                        onLocalFilePicked(url)
                    } else {
                        vm.importExternalFile(from: url)
                    }
                    dismiss()
                },
                onCancel: { dismiss() }
            )
        case .browse(let source):
            // The route the feed's "See more" sets. Kotlin opens `SourceListOverlay` for that
            // source above the Scaffold; the port presents the same overlay, and falls back to the
            // placeholder only while the source has no section yet — which is every source until
            // Phase 5 gives `ModelBrowser` a client to fetch with.
            if let section = vm.browser.state.sections.first(where: { $0.source == source }) {
                SourceListOverlay(
                    section: section,
                    onBack: { dismiss() },
                    favoritedListings: Set(vm.browser.favorites.compactMap { favorite in
                        favorite.listingId.isEmpty ? nil : "\(favorite.source)|\(favorite.listingId)"
                    }),
                    onLoadMore: { vm.browser.loadMore(source) }
                ) { listing in
                    dismiss()
                    vm.browser.openDetail(listing)
                }
            } else {
                VStack(spacing: Space.md) {
                    ProgressView().tint(colors.primary)
                    Text("Loading \(source.label)…")
                        .font(.system(size: 13))
                        .foregroundStyle(colors.onSurfaceVariant)
                    Button("Close") { dismiss() }
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(colors.primary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(colors.background)
            }
        case .connect:
            ConnectSheet(
                home: vm,
                onDismiss: { dismiss() }
            )
        case .printMonitor:
            PrintMonitorView(
                printerVM: vm.printer,
                gcodeFileName: vm.printStatus?.filename ?? (vm.modelPath.map { URL(fileURLWithPath: $0).lastPathComponent } ?? String(localized: "Print job")),
                totalLayers: vm.printStatus?.totalLayer ?? 1,
                onBack: { dismiss() },
                onDone: { dismiss() }
            )
        case .printSetup:
            Color.clear.onAppear { dismiss() }
        }
    }
}

/// The iOS counterpart of the SAF picker Android's `onPickLocalFile` opens.
struct LocalModelPicker: UIViewControllerRepresentable {
    let onPick: (URL) -> Void
    var onCancel: () -> Void = {}

    /// The formats the app accepts — the same set Android's picker filters to (3mf, stl, gcode).
    static let modelTypes: [UTType] = ["3mf", "stl", "gcode", "gco", "g", "obj"].compactMap {
        UTType(filenameExtension: $0)
    }

    func makeCoordinator() -> Coordinator { Coordinator(onPick: onPick, onCancel: onCancel) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: Self.modelTypes)
        picker.delegate = context.coordinator
        picker.allowsMultipleSelection = false
        return picker
    }

    func updateUIViewController(_ uiViewController: UIDocumentPickerViewController, context: Context) {
        context.coordinator.onPick = onPick
        context.coordinator.onCancel = onCancel
    }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        var onPick: (URL) -> Void
        var onCancel: () -> Void

        init(onPick: @escaping (URL) -> Void, onCancel: @escaping () -> Void) {
            self.onPick = onPick
            self.onCancel = onCancel
        }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            guard let url = urls.first else { return }
            onPick(url)
        }

        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
            onCancel()
        }
    }
}
