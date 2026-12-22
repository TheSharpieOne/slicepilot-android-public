import SliceKit
import SwiftUI
import UIKit

/// The iOS port of `ui/LibraryScreen.kt` (`LibraryScreen`) — "The Files tab: everything the app
/// keeps on this device, in three shelves — the models you saved, the g-code you sliced, and the
/// pictures the printer's camera took. The shelves are a segmented control rather than chips
/// because the tab has nothing else to navigate. Each segment carries its own count, so the tab
/// says what is inside — before and after — without a second heading repeating it per shelf."
///
/// Compose's signature is `LibraryScreen(vm, favorites, onFindModels)`. The port takes `vm` (the
/// view model that owns everything the three shelves read) and `onFindModels`, Compose's third
/// argument, which `RootView` wires to the tab switch Android's callback performs (it opens
/// `BrowseScreen`). `favorites` and `gcodeHistory` are observed by the shelves that use them, the
/// way Compose collects `favorites.entries` / `vm.gcodeHistory.entries` with `collectAsState()`.
///
/// Every size below is Compose's number: 26sp for the title, 20dp of horizontal padding, 16dp of
/// vertical spacing (`Space.md`), 10dp between rows (`Space.sm`), a 60pt tile, a 42pt delete button.
struct LibraryView: View {
    @ObservedObject var vm: LibraryViewModel

    /// Compose's `onFindModels: () -> Unit` — the one action every empty shelf offers.
    var onFindModels: () -> Void = {}
    var animateBackground: Bool = true

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        GeometryReader { proxy in
            let width = proxy.size.width
            let spec = AdaptiveLayout.feedSpec(for: width)
            let listCols = AdaptiveLayout.libraryListColumns(for: width)
            let photoCols = AdaptiveLayout.photoGridColumns(for: width)

            VStack(alignment: .leading, spacing: Space.md) {
                Spacer().frame(height: spec.widthClass == .compact ? Space.xs : Space.sm)

                Text("Files")
                    .font(.system(size: 26, weight: .bold))
                    .foregroundStyle(colors.onBackground)

                segmentedShelf
                    .frame(maxWidth: AdaptiveLayout.mediumSingleColumnMaxWidth)

                switch vm.libraryTab {
                case .models:
                    SavedModels(vm: vm, columns: listCols, onFindModels: onFindModels)
                case .gcode:
                    SlicedGcode(vm: vm, columns: listCols, onFindModels: onFindModels)
                case .photos:
                    CameraPhotos(vm: vm, columns: photoCols)
                }
            }
            .padding(.horizontal, spec.horizontalPadding)
            .frame(maxWidth: spec.maxContentWidth, maxHeight: .infinity, alignment: .topLeading)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .background {
                SpiritedBackground(darkTheme: vm.home.darkTheme, animate: animateBackground)
            }
        }
    }

    /// `LibraryScreen.kt:127 SegmentedShelf` — "Models | G-code | Photos as one control. Each half
    /// carries its own count, so the tab says what is inside without opening either shelf."
    private var segmentedShelf: some View {
        SegmentedControl(
            options: LibraryTab.allCases.map { "\($0.label) · \(vm.counts[$0] ?? 0)" },
            selectedIndex: LibraryTab.allCases.firstIndex(of: vm.libraryTab) ?? 0,
            onSelect: { vm.selectLibraryTab(LibraryTab.allCases[$0]) }
        )
    }
}

// MARK: - The Models shelf (`LibraryScreen.kt:151 SavedModels`)

/// "The 'Models' shelf: the saved models list, or the reason it is empty." Compose keeps the
/// delete confirmation in a `remember { mutableStateOf<FavoriteModel?>(null) }`; SwiftUI's
/// presentation binding is the same piece of local state, and the alert's text is Compose's.
private struct SavedModels: View {
    private let vm: LibraryViewModel
    private let columns: Int
    private let onFindModels: () -> Void
    @ObservedObject private var favorites: FavoritesStore
    @State private var confirmRemove: FavoriteModel?

    init(vm: LibraryViewModel, columns: Int = 1, onFindModels: @escaping () -> Void) {
        self.vm = vm
        self.columns = max(1, columns)
        self.onFindModels = onFindModels
        self._favorites = ObservedObject(wrappedValue: vm.favorites)   // Compose: `favorites` param
    }

    var body: some View {
        let gridCols = Array(repeating: GridItem(.flexible(), spacing: Space.sm), count: columns)
        Group {
            if favorites.entries.isEmpty {
                EmptyShelf(
                    icon: "bookmark",                              // Compose: Icons.Filled.CollectionsBookmark
                    title: String(localized: "Nothing kept yet"),
                    message: String(localized: "Star a model's download button in the feed to save it here."),
                    action: (label: String(localized: "Find models"), onClick: onFindModels)
                )
            } else {
                ScrollView {
                    LazyVGrid(columns: gridCols, spacing: Space.sm) {
                        ForEach(favorites.entries) { entry in
                            ModelRow(
                                entry: entry,
                                onOpen: { vm.openModel(path: entry.path) },   // Compose: vm.requestLoadModel
                                onRemove: { confirmRemove = entry }
                            )
                        }
                    }
                    .padding(.bottom, Space.lg)
                }
            }
        }
        .alert(
            "Remove from My models?",
            isPresented: Binding(get: { confirmRemove != nil }, set: { if !$0 { confirmRemove = nil } }),
            presenting: confirmRemove
        ) { entry in
            Button("Remove", role: .destructive) {
                confirmRemove = nil
                vm.removeFavorite(entry.id)
            }
            Button("Keep", role: .cancel) { confirmRemove = nil }
        } message: { entry in
            Text("\"\(entry.name)\" will be deleted from the app.")
        }
    }
}

/// "One saved model: thumbnail, name, where it came from, and its size and date."
private struct ModelRow: View {
    let entry: FavoriteModel
    let onOpen: () -> Void
    let onRemove: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        // Compose: `val missing = !File(entry.path).exists()` — a favourite whose copy is gone is
        // listed but inert, and says so in the detail line instead of hiding itself.
        let missing = !FileManager.default.fileExists(atPath: entry.path)
        FileRow(
            title: entry.name,
            detail: missing
                ? String(localized: "File missing — download it again")
                : "\(capitalizedFirst(entry.source)) · \(fileSize(entry.sizeBytes)) · \(fileDate(entry.addedAt))",
            // Compose: `if (missing) colorScheme.error else colorScheme.onSurfaceVariant`; the row's
            // own default *is* onSurfaceVariant, so the port passes nil for the else-branch.
            detailColor: missing ? colors.error : nil,
            enabled: !missing,
            onClick: onOpen,
            onDelete: onRemove,
            leading: FileTile(path: entry.thumbPath)                 // Compose: FileTile(entry.thumbPath)
        )
    }
}

// MARK: - The G-code shelf (`LibraryScreen.kt:224 SlicedGcode`)

/// "The 'G-code' shelf: every slice the app finished, newest first. Tapping one reopens its
/// preview, which is also the screen a print starts from — so a job that was sliced but never
/// printed is no longer gone the moment its model is left behind on Home."
private struct SlicedGcode: View {
    private let vm: LibraryViewModel
    private let columns: Int
    private let onFindModels: () -> Void
    @ObservedObject private var gcodeHistory: GcodeHistoryStore      // Compose: vm.gcodeHistory
    @State private var confirmDelete: GcodeHistoryEntry?

    init(vm: LibraryViewModel, columns: Int = 1, onFindModels: @escaping () -> Void) {
        self.vm = vm
        self.columns = max(1, columns)
        self.onFindModels = onFindModels
        self._gcodeHistory = ObservedObject(wrappedValue: vm.gcodeHistory)
    }

    var body: some View {
        let gridCols = Array(repeating: GridItem(.flexible(), spacing: Space.sm), count: columns)
        Group {
            if gcodeHistory.entries.isEmpty {
                EmptyShelf(
                    icon: "printer",                                 // Compose: Icons.Filled.Print
                    title: String(localized: "Nothing sliced yet"),
                    message: String(localized: "Slice a model and its g-code is filed here until it prints."),
                    action: (label: String(localized: "Find models"), onClick: onFindModels)
                )
            } else {
                ScrollView {
                    LazyVGrid(columns: gridCols, spacing: Space.sm) {
                        ForEach(gcodeHistory.entries) { entry in
                            GcodeRow(
                                entry: entry,
                                onOpen: { vm.openGcode(entry) },
                                onDelete: { confirmDelete = entry }
                            )
                        }
                    }
                    .padding(.bottom, Space.lg)
                }
            }
        }
        .alert(
            "Delete this g-code?",
            isPresented: Binding(get: { confirmDelete != nil }, set: { if !$0 { confirmDelete = nil } }),
            presenting: confirmDelete
        ) { entry in
            Button("Delete", role: .destructive) {
                confirmDelete = nil
                vm.deleteGcode(entry)
            }
            Button("Keep", role: .cancel) { confirmDelete = nil }
        } message: { entry in
            Text("Sliced from \"\(entry.modelName)\" \(fileDate(entry.slicedAt)) — it cannot be printed after this.")
        }
    }
}

/// "One archived slice. The profile it was cut for is not on this line: \"Elegoo Centauri Carbon 2
/// 0 · 3.3 MB · Nov 22, 2026\" truncates the date on a 1080dp-wide phone, and the preview the row
/// opens already names the profile."
private struct GcodeRow: View {
    let entry: GcodeHistoryEntry
    let onOpen: () -> Void
    let onDelete: () -> Void

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        let missing = !FileManager.default.fileExists(atPath: entry.gcodePath)
        FileRow(
            title: entry.modelName,
            detail: missing
                ? String(localized: "File missing")
                : "\(fileSize(entry.sizeBytes)) · \(fileDate(entry.slicedAt))",
            detailColor: missing ? colors.error : nil,
            enabled: !missing,
            shareURL: missing ? nil : URL(fileURLWithPath: entry.gcodePath),
            onClick: onOpen,
            onDelete: onDelete,
            leading: FileTile(path: entry.thumbPath, systemName: "printer")
        )
    }
}

// MARK: - The Photos shelf (`LibraryScreen.kt:283 CameraPhotos`)

private struct CameraPhotos: View {
    @ObservedObject var vm: LibraryViewModel
    var columns: Int = 3
    @Environment(\.appColorScheme) private var colors
    @State private var selectedPhoto: CameraPhoto?
    @State private var confirmDelete: CameraPhoto?

    var body: some View {
        let gridCols = Array(repeating: GridItem(.flexible(), spacing: 8), count: max(2, columns))
        Group {
            if vm.photos.isEmpty {
                EmptyShelf(
                    icon: "camera",
                    title: String(localized: "No photos yet"),
                    message: String(localized: "Take one with the shutter on the printer camera."),
                    action: nil
                )
            } else {
                ScrollView {
                    LazyVGrid(columns: gridCols, spacing: 8) {
                        ForEach(vm.photos, id: \.name) { photo in
                            PhotoGridCell(photo: photo) {
                                selectedPhoto = photo
                            }
                        }
                    }
                    .padding(.bottom, Space.lg)
                }
            }
        }
        .onAppear { vm.refreshPhotos() }
        .fullScreenCover(item: Binding(
            get: { selectedPhoto.map { IdentifiablePhoto(photo: $0) } },
            set: { if $0 == nil { selectedPhoto = nil } }
        )) { item in
            PhotoViewerSheet(
                photo: item.photo,
                onClose: { selectedPhoto = nil },
                onDelete: {
                    let target = item.photo
                    selectedPhoto = nil
                    confirmDelete = target
                }
            )
        }
        .alert(
            "Delete this photo?",
            isPresented: Binding(get: { confirmDelete != nil }, set: { if !$0 { confirmDelete = nil } }),
            presenting: confirmDelete
        ) { photo in
            Button("Delete", role: .destructive) {
                confirmDelete = nil
                vm.deletePhoto(photo)
            }
            Button("Keep", role: .cancel) { confirmDelete = nil }
        } message: { photo in
            Text("\"\(photo.name)\" will be permanently removed.")
        }
    }
}

private struct IdentifiablePhoto: Identifiable {
    let photo: CameraPhoto
    var id: String { photo.filePath ?? photo.name }
}

private struct PhotoGridCell: View {
    let photo: CameraPhoto
    let onTap: () -> Void
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        let image = photo.filePath.flatMap { UIImage(contentsOfFile: $0) }
        Button(action: onTap) {
            Color.clear
                .aspectRatio(1, contentMode: .fit)
                .background(colors.surfaceVariant)
                .overlay {
                    if let image {
                        Image(uiImage: image)
                            .resizable()
                            .scaledToFill()
                    } else {
                        Image(systemName: "photo")
                            .font(.system(size: 24))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                }
                .clipped()
                .clipShape(RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
                .overlay(
                    RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                        .strokeBorder(Color.LanternGold.opacity(0.2), lineWidth: 1)
                )
        }
        .buttonStyle(.plain)
    }
}

private struct PhotoViewerSheet: View {
    let photo: CameraPhoto
    let onClose: () -> Void
    let onDelete: () -> Void

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let path = photo.filePath, let image = UIImage(contentsOfFile: path) {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFit()
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            VStack {
                HStack(spacing: 12) {
                    Button(action: onClose) {
                        Image(systemName: "xmark")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundStyle(.white)
                            .frame(width: 40, height: 40)
                            .background(.white.opacity(0.16), in: Circle())
                    }
                    .buttonStyle(.plain)

                    Spacer()

                    if let path = photo.filePath {
                        ShareLink(item: URL(fileURLWithPath: path)) {
                            Image(systemName: "square.and.arrow.up")
                                .font(.system(size: 16, weight: .semibold))
                                .foregroundStyle(.white)
                                .frame(width: 40, height: 40)
                                .background(.white.opacity(0.16), in: Circle())
                        }
                    }

                    Button(action: onDelete) {
                        Image(systemName: "trash")
                            .font(.system(size: 16, weight: .semibold))
                            .foregroundStyle(Color(argb: 0xFFFF8A80))
                            .frame(width: 40, height: 40)
                            .background(.white.opacity(0.16), in: Circle())
                    }
                    .buttonStyle(.plain)
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)

                Spacer()

                Text("\(photo.name) · \(fileDate(photo.takenAt))")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.white.opacity(0.85))
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(.black.opacity(0.6), in: Capsule())
                    .padding(.bottom, 20)
            }
        }
    }
}

// MARK: - The row shape every shelf shares (`LibraryScreen.kt:200 FileRow`, `:255 FileTile`)

/// "The Files tab's row shape: a 60dp tile, a title, one line of detail, and a delete. Every shelf
/// uses it, so a saved model and a g-code read the same way, and the destructive tap always looks
/// destructive."
private struct FileRow<Leading: View>: View {
    let title: String
    let detail: String

    var detailColor: Color? = nil
    var enabled: Bool = true
    var shareURL: URL? = nil
    let onClick: () -> Void
    let onDelete: () -> Void
    let leading: Leading

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Radius.md, style: .circular)
        HStack(spacing: 12) {
            leading
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(enabled ? colors.onSurface : colors.onSurfaceVariant)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                Text(detail)
                    .font(.system(size: 11))
                    .foregroundStyle(detailColor ?? colors.onSurfaceVariant)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if let shareURL {
                ShareLink(item: shareURL) {
                    Image(systemName: "square.and.arrow.up")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                        .frame(width: 42, height: 42)
                        .background(colors.surfaceVariant.opacity(0.65), in: Circle())
                }
                .accessibilityLabel("Share")
            }

            BrandIconButton(
                icon: "trash",
                contentDescription: String(localized: "Delete"),
                onClick: onDelete,
                size: 42,
                role: .Destructive
            )
        }
        .padding(12)                                                   // Compose: padding(12.dp)
        .background(colors.surface.opacity(0.92), in: shape)            // Compose: surface.copy(alpha = .92f)
        .overlay(
            shape.strokeBorder(
                // Compose: LanternGold at 0.22 alpha, dimmed to 0.12 when the row is inert.
                Color.LanternGold.opacity(enabled ? 0.22 : 0.12),
                lineWidth: 1
            )
        )
        .contentShape(shape)
        .onTapGesture { if enabled { onClick() } }                      // Compose: clickable(enabled, onClick)
    }
}

/// "A file shelf's 60dp tile: the picture at [path] when there is one, otherwise a glyph for the
/// kind. Both shelves go through here, so a model and its g-code are drawn the same way and decode
/// the same way (small, so a list of ten costs ten tiles and not ten big bitmaps)."
private struct FileTile: View {
    var path: String?

    /// Compose: `icon: ImageVector = Icons.Filled.FolderOpen`; the SF Symbol counterpart.
    var systemName: String = "folder"

    @Environment(\.appColorScheme) private var colors

    var body: some View {
        // Compose decodes with `inSampleSize = 4` so a list of ten tiles costs ten small bitmaps;
        // `UIImage(contentsOfFile:)` has no sampling option, so the file is decoded at full size
        // and scaled here. A file that fails to decode falls back to the glyph, as Compose's
        // `runCatching { ... }.getOrNull()` does.
        let image = path.flatMap { UIImage(contentsOfFile: $0) }
        ZStack {
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .aspectRatio(contentMode: .fill)                   // Compose: ContentScale.Crop
            } else {
                Image(systemName: systemName)
                    .font(.system(size: 22))                           // Compose: Modifier.size(22.dp)
                    .foregroundStyle(colors.primary)                   // Compose: tint = colorScheme.primary
            }
        }
        .frame(width: 60, height: 60)                                  // Compose: Modifier.size(60.dp)
        .background(colors.surfaceVariant)
        .clipShape(RoundedRectangle(cornerRadius: Radius.sm, style: .circular))
        .clipped()
    }
}

// MARK: - Formatting (`LibraryScreen.kt:618 fileSize`, `:624 fileDate`)

/// `LibraryScreen.kt:618 fileSize` — "\"1.4 MB\" / \"820 KB\" — the size the file on this device
/// actually is." Kotlin's `String.format("%.1f MB", …)` and integer division for KB are kept
/// verbatim, so a 1,500,000-byte file reads "1.4 MB" on both platforms.
private func fileSize(_ bytes: Int64) -> String {
    if bytes >= 1_048_576 { return "\(displayDecimal(Double(bytes) / 1_048_576.0, digits: 1)) MB" }
    if bytes >= 1024 { return "\(bytes / 1024) KB" }
    return "\(bytes) B"
}

/// `LibraryScreen.kt:624 fileDate` — "\"24 Oct 2026\" — when the app took or downloaded it."
/// Kotlin uses `DateFormat.getDateInstance(MEDIUM)`; Foundation's medium date style is the same
/// localised format, and the time is dropped exactly as Compose's date-only instance does.
private func fileDate(_ millis: Int64) -> String {
    let formatter = DateFormatter()
    formatter.dateStyle = .medium
    formatter.timeStyle = .none
    return formatter.string(from: Date(timeIntervalSince1970: Double(millis) / 1000))
}

/// Compose's `entry.source.replaceFirstChar { it.uppercase() }` in `ModelRow` — the source is
/// stored lower-case (`"makerworld"`) and the row shows "MakerWorld".
private func capitalizedFirst(_ value: String) -> String {
    guard let first = value.first else { return value }
    return String(String(first).uppercased() + value.dropFirst())
}
