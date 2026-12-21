import SwiftUI

/// Selector row styled like `DropdownRow` that opens a searchable `PrinterProfilePickerSheet`
/// so users can choose across all bundled multi-vendor slicer profiles (Snapmaker, Bambu Lab,
/// Creality, Prusa, FlashForge, Anycubic, Elegoo, Voron, Qidi, Generic Klipper/Marlin).
struct PrinterProfileSelectorRow: View {
    let label: String
    let selected: String?
    let recommended: [String]
    let allProfiles: [String]
    let enabled: Bool
    let onSelect: (String) -> Void

    @State private var open = false
    @Environment(\.appColorScheme) private var colors

    var body: some View {
        VStack(alignment: .leading, spacing: Space.xs) {
            BrandSectionLabel(text: label)
            Button {
                if enabled { open = true }
            } label: {
                HStack(spacing: 8) {
                    Text(selected ?? String(localized: "Not set"))
                        .font(.system(size: 14))
                        .foregroundStyle(enabled ? colors.onSurface : colors.onSurfaceVariant)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Image(systemName: "chevron.down")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(colors.onSurfaceVariant)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 12)
                .background(
                    RoundedRectangle(cornerRadius: Radius.md, style: .circular)
                        .fill(colors.surface)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: Radius.md, style: .circular)
                        .strokeBorder(colors.outline.opacity(0.6), lineWidth: 1)
                )
            }
            .buttonStyle(.plain)
            .disabled(!enabled)
        }
        .sheet(isPresented: $open) {
            PrinterProfilePickerSheet(
                selected: selected,
                recommended: recommended,
                allProfiles: allProfiles,
                onSelect: { profile in
                    onSelect(profile)
                    open = false
                }
            )
        }
    }
}

/// Searchable modal sheet listing recommended profiles for the connected printer alongside all
/// bundled OrcaSlicer profiles.
struct PrinterProfilePickerSheet: View {
    let selected: String?
    let recommended: [String]
    let allProfiles: [String]
    let onSelect: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.appColorScheme) private var colors
    @State private var query = ""

    private var trimmedQuery: String {
        query.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private var recommendedSet: Set<String> { Set(recommended) }

    private var filteredRecommended: [String] {
        guard !trimmedQuery.isEmpty else { return recommended }
        return recommended.filter { matches($0, query: trimmedQuery) }
    }

    private var filteredOther: [String] {
        let base = allProfiles.filter { !recommendedSet.contains($0) }
        guard !trimmedQuery.isEmpty else { return base }
        return base.filter { matches($0, query: trimmedQuery) }
    }

    var body: some View {
        NavigationStack {
            List {
                if !filteredRecommended.isEmpty && filteredRecommended.count < allProfiles.count {
                    Section("For this printer") {
                        ForEach(filteredRecommended, id: \.self) { profile in
                            row(profile)
                        }
                    }
                    if !filteredOther.isEmpty {
                        Section("All profiles") {
                            ForEach(filteredOther, id: \.self) { profile in
                                row(profile)
                            }
                        }
                    }
                } else {
                    let list = filteredRecommended.count == allProfiles.count
                        ? filteredRecommended
                        : filteredOther
                    ForEach(list, id: \.self) { profile in
                        row(profile)
                    }
                }
            }
            .searchable(text: $query, prompt: "Search Snapmaker, Bambu, Creality, Klipper…")
            .navigationTitle("Slicer printer profile")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
    }

    @ViewBuilder
    private func row(_ profile: String) -> some View {
        Button {
            onSelect(profile)
            dismiss()
        } label: {
            HStack(spacing: 10) {
                Text(profile)
                    .font(.system(size: 14, weight: profile == selected ? .semibold : .regular))
                    .foregroundStyle(profile == selected ? colors.primary : colors.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
                if profile == selected {
                    Image(systemName: "checkmark")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(colors.primary)
                }
            }
        }
    }

    private func matches(_ profile: String, query: String) -> Bool {
        let tokens = query.lowercased().split(whereSeparator: { $0.isWhitespace }).map(String.init)
        let hay = profile.lowercased()
        return tokens.allSatisfy { hay.contains($0) }
    }
}
