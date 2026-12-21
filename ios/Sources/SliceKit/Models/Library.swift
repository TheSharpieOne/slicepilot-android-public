import Foundation

/// `ui/AppViewModel.kt:221 LibraryTab` — the Files tab's three shelves.
///
/// Kotlin declares this at file level in `AppViewModel.kt` (not in `repo/`), because it is the
/// screen's own navigation state rather than something the repositories persist; `LibraryScreen`
/// uses it both as the selected shelf (`AppViewModel.kt:1239 libraryTab`) and as the key of the
/// per-shelf count map the segmented control renders (`LibraryScreen.kt:103 counts`).
///
/// The raw values keep the Kotlin constant spellings so a persisted preference written by either
/// platform reads the same; the labels are Compose's constructor arguments verbatim.
public enum LibraryTab: String, CaseIterable, Hashable, Sendable {
    case models = "MODELS"
    case gcode = "GCODE"
    case photos = "PHOTOS"

    /// `LibraryTab.label` — "Models" / "G-code" / "Photos", the exact segment titles Compose
    /// renders (as `"${it.label} · ${counts[it]}"`, see `LibraryScreen.kt:132`).
    public var label: String {
        switch self {
        case .models: return String(localized: "Models")
        case .gcode: return "G-code"
        case .photos: return String(localized: "Photos")
        }
    }
}

/// `ui/AppViewModel.kt:1221 AppViewModel.CameraPhoto` — one picture the printer's camera took.
///
/// Kotlin nests it inside `AppViewModel` and its storage members are Android types (`file: File?`,
/// `bitmap: android.graphics.Bitmap?`, `galleryUri: String?` for the MediaStore entry). The port
/// keeps what means something on iOS: a file path replaces `file`, and `bitmap` is dropped —
/// Android caches the decoded bitmap next to the entry, whereas iOS decodes the image from the
/// file where it is shown. The two derived members are ported as written.
///
/// The grid that shows these (`ui/CameraPhotoGallery.kt`) belongs to the print phase and is not
/// ported yet; the Files shelf needs only the list, which is why this type arrives with
/// `LibraryScreen` rather than with the camera work.
public struct CameraPhoto: Hashable, Sendable {
    public let name: String
    public let takenAt: Int64

    /// Compose: `file: File?` — the picture in the app's own storage.
    public var filePath: String?

    /// Compose: `galleryUri: String?` — where the picture was published outside the app.
    public var galleryURI: String?

    public init(name: String, takenAt: Int64, filePath: String? = nil, galleryURI: String? = nil) {
        self.name = name
        self.takenAt = takenAt
        self.filePath = filePath
        self.galleryURI = galleryURI
    }

    /// `CameraPhoto.savedTo` — "where the picture lives outside the app, shown under the photo".
    /// A `content://` uri is Android's MediaStore handle; the app names the location instead,
    /// which on iOS is the folder the share sheet exported it to.
    public var savedTo: String? {
        guard let galleryURI else { return nil }
        return galleryURI.hasPrefix("content://") ? "Pictures/SlicePilot/\(name)" : galleryURI
    }

    /// `CameraPhoto.exists()` — "whether the picture is still there". Compose counts a gallery
    /// uri as existence without stat-ing it; the port also stats the file, since on iOS the file
    /// is the only storage there is.
    public func exists() -> Bool {
        if let filePath, FileManager.default.fileExists(atPath: filePath) { return true }
        return galleryURI != nil
    }
}
