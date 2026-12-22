import Foundation
import Security

/// LAN printers that have connected successfully, so a relaunch can offer and reconnect them.
/// Connection details live in `UserDefaults`; the access code / API key lives in the keychain.
@MainActor
final class SavedLanPrinterStore {
    private struct Record: Codable, Equatable {
        let id: String
        let ip: String
        let port: Int
        let serial: String
        let model: String
        let name: String
        let lanProtocol: String
        let hasCredential: Bool
    }

    private static let printersKey = "slicepilot.lan.saved_printers"
    private static let lastSelectedKey = "slicepilot.lan.last_selected"
    private static let keychainService = "world.yemyat.slicepilot.lan-printer"

    private let defaults: UserDefaults
    /// Most recently added first, credentials included.
    private(set) var printers: [DiscoveredPrinter] = []

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        guard let data = defaults.data(forKey: Self.printersKey),
              let records = try? JSONDecoder().decode([Record].self, from: data)
        else { return }
        printers = records.compactMap { record in
            guard let proto = PrinterProtocol(rawValue: record.lanProtocol) else { return nil }
            return DiscoveredPrinter(
                id: record.id,
                ip: record.ip,
                port: record.port,
                serial: record.serial,
                model: record.model,
                name: record.name,
                needsAccessCode: record.hasCredential,
                lanProtocol: proto,
                apiKey: record.hasCredential ? Self.readCredential(id: record.id) : ""
            )
        }
    }

    /// The printer to reconnect at launch; nil after an explicit disconnect or a switch to cloud.
    var lastSelectedId: String? {
        get { defaults.string(forKey: Self.lastSelectedKey) }
        set { defaults.set(newValue, forKey: Self.lastSelectedKey) }
    }

    func printer(id: String) -> DiscoveredPrinter? {
        printers.first { $0.id == id }
    }

    /// Returns false when the same details were already saved.
    @discardableResult
    func save(_ printer: ConnectedPrinter) -> Bool {
        guard printer.isLocal, let ip = printer.ip, !ip.isEmpty else { return false }
        let entry = DiscoveredPrinter(
            id: printer.id,
            ip: ip,
            port: printer.port,
            serial: printer.serial ?? "",
            model: printer.model,
            name: printer.name,
            needsAccessCode: !printer.apiKey.isEmpty,
            lanProtocol: printer.lanProtocol,
            apiKey: printer.apiKey
        )
        let existing = printers.firstIndex { $0.id == entry.id }
        if let existing, printers[existing] == entry { return false }
        let previousKey = existing.map { printers[$0].apiKey } ?? ""
        if entry.apiKey != previousKey || existing == nil {
            Self.writeCredential(entry.apiKey, id: entry.id)
        }
        if let existing {
            printers[existing] = entry
        } else {
            printers.insert(entry, at: 0)
        }
        persist()
        return true
    }

    func remove(id: String) {
        printers.removeAll { $0.id == id }
        Self.writeCredential("", id: id)
        if lastSelectedId == id { lastSelectedId = nil }
        persist()
    }

    private func persist() {
        let records = printers.map {
            Record(
                id: $0.id, ip: $0.ip, port: $0.port, serial: $0.serial, model: $0.model, name: $0.name,
                lanProtocol: $0.lanProtocol.rawValue, hasCredential: !$0.apiKey.isEmpty
            )
        }
        guard let data = try? JSONEncoder().encode(records) else { return }
        defaults.set(data, forKey: Self.printersKey)
    }

    // MARK: - Keychain

    private static func query(id: String) -> [CFString: Any] {
        [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: keychainService,
            kSecAttrAccount: id,
        ]
    }

    private static func readCredential(id: String) -> String {
        var request = query(id: id)
        request[kSecReturnData] = true
        request[kSecMatchLimit] = kSecMatchLimitOne
        var out: CFTypeRef?
        let status = SecItemCopyMatching(request as CFDictionary, &out)
        guard status == errSecSuccess, let data = out as? Data else {
            NSLog("[SavedLanPrinterStore] credential read failed (\(status))")
            return ""
        }
        return String(decoding: data, as: UTF8.self)
    }

    /// An empty value deletes the stored credential.
    private static func writeCredential(_ value: String, id: String) {
        SecItemDelete(query(id: id) as CFDictionary)
        guard !value.isEmpty else { return }
        var item = query(id: id)
        item[kSecValueData] = Data(value.utf8)
        item[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let status = SecItemAdd(item as CFDictionary, nil)
        if status != errSecSuccess {
            NSLog("[SavedLanPrinterStore] credential write failed (\(status))")
        }
    }
}
