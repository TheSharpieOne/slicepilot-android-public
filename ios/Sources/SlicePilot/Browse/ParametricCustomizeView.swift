//
//  ParametricCustomizeView.swift
//
//  Port of `android/app/src/main/java/world/yemyat/slicepilot/ui/ParametricCustomizeScreen.kt`.
//  Dynamic OpenSCAD customizer form (Text, curated MakerWorld Font picker, Color swatches,
//  Choice dropdowns, Sliders, Numbers, Booleans) with MakerWorld `scad/modelv2` cloud
//  rendering + WebView fallback for protected/non-SCAD designs.
//

import SliceKit
import SwiftUI

private struct MakerFont: Hashable, Identifiable {
    var id: String { name }
    let name: String
    let style: String
}

private let makerworldFonts: [MakerFont] = [
    MakerFont(name: "Lobster", style: "Script"),
    MakerFont(name: "Pacifico", style: "Script"),
    MakerFont(name: "Dancing Script", style: "Script"),
    MakerFont(name: "Satisfy", style: "Script"),
    MakerFont(name: "Great Vibes", style: "Script"),
    MakerFont(name: "Caveat", style: "Script"),
    MakerFont(name: "Fredoka", style: "Bold"),
    MakerFont(name: "Bangers", style: "Bold"),
    MakerFont(name: "Bungee", style: "Bold"),
    MakerFont(name: "Righteous", style: "Bold"),
    MakerFont(name: "Lilita One", style: "Bold"),
    MakerFont(name: "Bebas Neue", style: "Bold"),
    MakerFont(name: "Anton", style: "Bold"),
    MakerFont(name: "Baloo 2", style: "Rounded"),
    MakerFont(name: "Comfortaa", style: "Rounded"),
    MakerFont(name: "Quicksand", style: "Rounded"),
    MakerFont(name: "Nunito", style: "Rounded"),
    MakerFont(name: "Roboto", style: "Modern"),
    MakerFont(name: "Montserrat", style: "Modern"),
    MakerFont(name: "Poppins", style: "Modern"),
    MakerFont(name: "Oswald", style: "Modern"),
    MakerFont(name: "Open Sans", style: "Modern"),
    MakerFont(name: "Playfair Display", style: "Classic"),
    MakerFont(name: "Cinzel", style: "Classic"),
    MakerFont(name: "Merriweather", style: "Classic"),
    MakerFont(name: "Orbitron", style: "Tech"),
    MakerFont(name: "Press Start 2P", style: "Tech"),
    MakerFont(name: "JetBrains Mono", style: "Tech"),
]

private let customizerColors: [(hex: String, name: String)] = [
    ("#FFFFFF", "White"), ("#212121", "Black"), ("#E53935", "Red"),
    ("#1E88E5", "Blue"), ("#43A047", "Green"), ("#FB8C00", "Orange"),
    ("#FDD835", "Yellow"), ("#8E24AA", "Purple"), ("#00ACC1", "Cyan"),
    ("#D4AF37", "Gold"),
]

struct ParametricCustomizeView: View {
    let modelTitle: String
    var coverImageUrl: String? = nil
    let initialInfo: ParametricInfo
    let browser: ModelBrowser
    let onLoadModel: (String) -> Void
    let onDismiss: () -> Void

    private struct GeneratedPreview {
        let filePath: String
        let mesh: MeshData
        let filamentColors: [String]
        let snapshot: String
        let volume: PrintVolume
    }

    @Environment(\.appColorScheme) private var colors

    @State private var activeInfo: ParametricInfo
    @State private var scadSource: String? = nil
    @State private var fusionParams: [FusionCustomizer.Param] = []
    @State private var fusionLabels: [String: String] = [:]
    @State private var params: [ScadCustomizer.Param] = []
    @State private var loadingSource = true
    @State private var loadError: String? = nil

    @State private var generating = false
    @State private var previewBusy = false
    @State private var statusText = ""
    @State private var renderError: String? = nil
    @State private var preview: GeneratedPreview? = nil

    @State private var showWebEditor = false
    @State private var fontPickerParamName: String? = nil

    private var isFusionNative: Bool {
        activeInfo.modelType == "f3d" && !fusionParams.isEmpty
    }

    private var hasForm: Bool {
        isFusionNative || scadSource != nil
    }

    private var currentSnapshot: String? {
        if isFusionNative {
            return FusionCustomizer.toParametersJson(
                params: fusionParams,
                values: Dictionary(uniqueKeysWithValues: params.map { ($0.name, $0.value) })
            )
        }
        return scadSource.map { ScadCustomizer.apply($0, params: params) }
    }

    private var previewIsCurrent: Bool {
        guard let preview, let snap = currentSnapshot else { return false }
        return preview.snapshot == snap && FileManager.default.fileExists(atPath: preview.filePath)
    }

    init(
        modelTitle: String,
        coverImageUrl: String? = nil,
        initialInfo: ParametricInfo,
        browser: ModelBrowser,
        onLoadModel: @escaping (String) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        self.modelTitle = modelTitle
        self.coverImageUrl = coverImageUrl
        self.initialInfo = initialInfo
        self.browser = browser
        self.onLoadModel = onLoadModel
        self.onDismiss = onDismiss
        _activeInfo = State(initialValue: initialInfo)
    }

    var body: some View {
        VStack(spacing: 0) {
            // Top bar
            HStack(spacing: 10) {
                Button(action: onDismiss) {
                    Image(systemName: "chevron.left")
                        .font(.system(size: 17, weight: .semibold))
                        .foregroundStyle(colors.onBackground)
                        .frame(width: 36, height: 36)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Back")

                VStack(alignment: .leading, spacing: 1) {
                    Text("Customize model")
                        .font(.system(size: 17, weight: .bold))
                        .foregroundStyle(colors.onBackground)
                    Text(modelTitle)
                        .font(.system(size: 12))
                        .foregroundStyle(colors.onSurfaceVariant)
                        .lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                Button {
                    showWebEditor = true
                } label: {
                    Image(systemName: "safari")
                        .font(.system(size: 17))
                        .foregroundStyle(colors.primary)
                        .frame(width: 36, height: 36)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Open in MakerWorld web editor")
            }
            .padding(.horizontal, Space.md)
            .padding(.vertical, 8)
            .background(colors.surface)

            Divider()

            // Pinned live 3D preview card above the scrollable form so users can orbit
            // without scroll conflicts while tweaking parameters.
            if hasForm && !params.filter(\.isVisibleInForm).isEmpty {
                previewCard
                    .padding(.horizontal, Space.lg)
                    .padding(.top, Space.sm)
                    .padding(.bottom, Space.xs)
            }

            ScrollView {
                VStack(alignment: .leading, spacing: Space.md) {
                    // Source file picker when a design ships multiple SCAD/F3D files
                    if activeInfo.sourceFiles.count > 1 {
                        VStack(alignment: .leading, spacing: Space.xs) {
                            BrandSectionLabel(text: String(localized: "Source file"))
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: 8) {
                                    ForEach(activeInfo.sourceFiles) { file in
                                        let active = file.unikey == activeInfo.unikey
                                        Button {
                                            activeInfo = activeInfo.selecting(file)
                                            Task { await loadSource() }
                                        } label: {
                                            Text(file.modelName.isEmpty ? file.modelFileName : file.modelName)
                                                .font(.system(size: 12, weight: active ? .bold : .medium))
                                                .foregroundStyle(active ? colors.onPrimaryContainer : colors.onSurface)
                                                .padding(.horizontal, 12)
                                                .padding(.vertical, 6)
                                                .background(
                                                    active ? colors.primaryContainer : colors.surfaceVariant,
                                                    in: RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                                )
                                                .overlay(
                                                    RoundedRectangle(cornerRadius: Radius.sm, style: .circular)
                                                        .strokeBorder(active ? colors.primary : colors.outlineVariant, lineWidth: 1)
                                                )
                                        }
                                        .buttonStyle(.plain)
                                    }
                                }
                            }
                        }
                    }

                    if loadingSource {
                        HStack(spacing: 10) {
                            ProgressView().tint(colors.primary)
                            Text("Loading OpenSCAD parameters…")
                                .font(.system(size: 14))
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                        .frame(maxWidth: .infinity, alignment: .center)
                        .padding(.vertical, 40)
                    } else if let err = loadError {
                        BrandCard {
                            VStack(alignment: .leading, spacing: Space.sm) {
                                Text("Open in MakerWorld editor")
                                    .font(.system(size: 16, weight: .bold))
                                    .foregroundStyle(colors.onSurface)
                                Text(err)
                                    .font(.system(size: 13))
                                    .foregroundStyle(colors.onSurfaceVariant)
                                BrandButton(
                                    text: String(localized: "Open MakerWorld Customizer"),
                                    onClick: { showWebEditor = true },
                                    role: .Primary,
                                    icon: "slider.horizontal.3",
                                    height: ButtonSize.Medium,
                                    fullWidth: true
                                )
                            }
                        }
                    } else {
                        let visible = params.filter(\.isVisibleInForm)
                        if visible.isEmpty {
                            BrandCard {
                                VStack(alignment: .leading, spacing: Space.sm) {
                                    Text("No editable OpenSCAD parameters found")
                                        .font(.system(size: 15, weight: .semibold))
                                        .foregroundStyle(colors.onSurface)
                                    Text("You can customize this design in MakerWorld's web editor and load the generated model straight back into SlicePilot.")
                                        .font(.system(size: 13))
                                        .foregroundStyle(colors.onSurfaceVariant)
                                    BrandButton(
                                        text: String(localized: "Open MakerWorld Customizer"),
                                        onClick: { showWebEditor = true },
                                        role: .Tonal,
                                        icon: "safari",
                                        height: ButtonSize.Medium,
                                        fullWidth: true
                                    )
                                }
                            }
                        } else {
                            let sections = groupedSections(visible)
                            ForEach(sections, id: \.title) { section in
                                BrandCard {
                                    VStack(alignment: .leading, spacing: Space.md) {
                                        if !section.title.isEmpty {
                                            BrandSectionLabel(text: section.title)
                                        }
                                        ForEach(section.params) { param in
                                            paramControl(for: param)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if let renderError {
                        Text(renderError)
                            .font(.system(size: 13))
                            .foregroundStyle(colors.error)
                            .padding(12)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(colors.errorContainer.opacity(0.45), in: RoundedRectangle(cornerRadius: Radius.sm))
                    }
                }
                .padding(.horizontal, Space.lg)
                .padding(.vertical, Space.md)
            }

            if hasForm && !params.filter(\.isVisibleInForm).isEmpty {
                VStack(spacing: 0) {
                    Divider()
                    VStack(spacing: 6) {
                        if generating && !statusText.isEmpty {
                            Text(statusText)
                                .font(.system(size: 12))
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                        BrandButton(
                            text: {
                                if generating { return statusText.isEmpty ? String(localized: "Generating…") : statusText }
                                return previewIsCurrent ? String(localized: "Use preview & slice") : String(localized: "Generate & slice")
                            }(),
                            onClick: {
                                if previewIsCurrent, let existing = preview {
                                    onLoadModel(existing.filePath)
                                } else {
                                    generateAndLoad()
                                }
                            },
                            role: .Primary,
                            enabled: !generating && !previewBusy,
                            icon: generating ? nil : "wand.and.stars",
                            loading: generating,
                            height: ButtonSize.Large,
                            fullWidth: true
                        )
                    }
                    .padding(.horizontal, Space.lg)
                    .padding(.vertical, Space.sm)
                    .background(colors.surface)
                }
            }
        }
        .background(colors.background)
        .task {
            await loadSource()
        }
        .sheet(item: Binding(
            get: { fontPickerParamName.map { FontPickerTarget(id: $0) } },
            set: { fontPickerParamName = $0?.id }
        )) { target in
            let currentVal = params.first(where: { $0.name == target.id }).map { ScadCustomizer.unquoteScadString($0.value) } ?? ""
            FontPickerSheet(
                selectedFont: currentVal,
                onPick: { chosen in
                    updateParam(target.id, value: ScadCustomizer.quoteScadString(chosen))
                    fontPickerParamName = nil
                },
                onDismiss: { fontPickerParamName = nil }
            )
        }
        .fullScreenCover(isPresented: $showWebEditor) {
            let targetString = activeInfo.mobileUrl.isEmpty ? activeInfo.customizerUrl : activeInfo.mobileUrl
            if let url = URL(string: targetString) {
                MakerWorldWebViewScreen(
                    url: url,
                    title: modelTitle,
                    bannerHint: String(localized: "Customize and tap Generate — SlicePilot will offer a one-tap Load model button as soon as it's ready."),
                    customizer: browser.customizer,
                    parametricInfo: activeInfo,
                    accessToken: browser.customizer.accessToken,
                    tokenPayload: browser.customizer.signedIn
                        ? { await browser.customizer.appBridgePayload() }
                        : nil,
                    onCookies: { browser.customizer.setWebCookies($0) },
                    onWebSession: { access, refresh, uid in
                        browser.setBambuWebSession(accessToken: access, refreshToken: refresh, uid: uid)
                    },
                    onHarvestedScad: { harvested in
                        browser.customizer.cacheScad(for: activeInfo, text: harvested)
                        if scadSource == nil {
                            scadSource = harvested
                            params = ScadCustomizer.parse(harvested)
                            loadError = nil
                            if !activeInfo.isProtected {
                                showWebEditor = false
                            }
                        }
                    },
                    onHarvestedPayload: { body in
                        browser.customizer.cachePayload(for: activeInfo, body: body)
                        if activeInfo.modelType == "scad",
                           let data = body.data(using: .utf8),
                           let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
                           let codeB64 = obj["code"] as? String,
                           let codeData = Data(base64Encoded: codeB64, options: .ignoreUnknownCharacters),
                           let decoded = String(data: codeData, encoding: .utf8),
                           decoded.count > 40, decoded.contains("=")
                        {
                            browser.customizer.cacheScad(for: activeInfo, text: decoded)
                            scadSource = decoded
                            params = ScadCustomizer.parse(decoded)
                            loadError = nil
                            showWebEditor = false
                        }
                    },
                    onLoadGeneratedModel: { path in
                        showWebEditor = false
                        onLoadModel(path)
                    },
                    onDismiss: { showWebEditor = false }
                )
            }
        }
    }

    // MARK: - Live Preview Card

    private var previewCard: some View {
        let shape = RoundedRectangle(cornerRadius: Radius.md, style: .continuous)
        return shape
            .fill(colors.surfaceVariant.opacity(0.55))
            .frame(maxWidth: .infinity)
            .frame(height: 200)
            .overlay {
                if let p = preview {
                    ModelPreview3DView(
                        mesh: p.mesh,
                        volume: p.volume,
                        modelColorHex: p.filamentColors.first ?? "#D94F3D",
                        extruderColors: p.filamentColors
                    )
                } else if let urlStr = coverImageUrl, let url = URL(string: urlStr) {
                    ZStack {
                        AsyncImage(url: url) { phase in
                            if let img = phase.image {
                                img.resizable().scaledToFill()
                            } else {
                                Color.clear
                            }
                        }
                        Color.black.opacity(0.28)
                    }
                } else {
                    VStack(spacing: 6) {
                        Image(systemName: "cube.transparent")
                            .font(.system(size: 32))
                            .foregroundStyle(colors.onSurfaceVariant.opacity(0.6))
                        Text("Tap Preview to render 3D model")
                            .font(.system(size: 12))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                }
            }
            .clipShape(shape)
            .overlay {
                if previewBusy {
                    ZStack {
                        shape.fill(Color.black.opacity(0.55))
                        VStack(spacing: 8) {
                            ProgressView().tint(.white)
                            Text(statusText.isEmpty ? String(localized: "Generating 3D preview…") : statusText)
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(.white)
                        }
                    }
                }
            }
            .overlay(alignment: .topLeading) {
                if let p = preview, !p.filamentColors.isEmpty {
                    HStack(spacing: 5) {
                        ForEach(Array(p.filamentColors.prefix(5).enumerated()), id: \.offset) { _, hex in
                            Circle()
                                .fill(Color(hex: hex) ?? .gray)
                                .frame(width: 10, height: 10)
                                .overlay(Circle().strokeBorder(.white.opacity(0.8), lineWidth: 0.8))
                        }
                        Text(p.filamentColors.count == 1 ? "1 colour" : "\(p.filamentColors.count) colours")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(.white)
                    }
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .background(Color.black.opacity(0.55), in: Capsule())
                    .padding(10)
                    .allowsHitTesting(false)
                } else if preview != nil {
                    Text("Drag to rotate")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(Color.black.opacity(0.5), in: Capsule())
                        .padding(10)
                        .allowsHitTesting(false)
                }
            }
            .overlay(alignment: .bottomTrailing) {
                if !previewBusy {
                    let highlighted = preview == nil || !previewIsCurrent
                    Button(action: requestPreview) {
                        HStack(spacing: 5) {
                            Image(systemName: preview == nil ? "cube" : "arrow.clockwise")
                                .font(.system(size: 11, weight: .semibold))
                            Text(preview == nil ? "Preview 3D" : (previewIsCurrent ? "Refresh" : "Update preview"))
                                .font(.system(size: 12, weight: .semibold))
                        }
                        .foregroundStyle(.white)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 7)
                        .background(highlighted ? colors.primary : Color.black.opacity(0.65), in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .disabled(generating)
                    .padding(10)
                }
            }
            .overlay(
                shape.strokeBorder(colors.outlineVariant.opacity(0.6), lineWidth: 1)
                    .allowsHitTesting(false)
            )
    }

    // MARK: - Form Controls

    @ViewBuilder
    private func paramControl(for param: ScadCustomizer.Param) -> some View {
        let label = fusionLabels[param.name]
            ?? scadSource.map { ScadCustomizer.label(in: $0, for: param.name) }
            ?? ScadCustomizer.humanizeName(param.name)

        switch param.kind {
        case .bool:
            Toggle(isOn: Binding(
                get: { param.boolValue },
                set: { updateParam(param.name, value: $0 ? "true" : "false") }
            )) {
                Text(label)
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(colors.onSurface)
            }
            .tint(colors.primary)

        case .slider(let minV, let maxV, let step, let isInt):
            let current = Double(param.value) ?? minV
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text(label)
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                    Spacer()
                    Text(param.value)
                        .font(.system(size: 13, weight: .bold).monospacedDigit())
                        .foregroundStyle(colors.primary)
                }
                Slider(
                    value: Binding(
                        get: { min(max(current, minV), maxV) },
                        set: { next in
                            let formatted = ScadCustomizer.formatSliderValue(next, step: step, isInt: isInt)
                            updateParam(param.name, value: formatted)
                        }
                    ),
                    in: minV...max(minV + step, maxV),
                    step: step
                )
                .tint(colors.primary)
            }

        case .choice(let options, _):
            let currentLabel = options.first(where: { $0.value == param.value })?.label ?? param.value
            VStack(alignment: .leading, spacing: 4) {
                Text(label)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(colors.onSurface)
                Menu {
                    ForEach(options, id: \.value) { opt in
                        Button(opt.label) {
                            updateParam(param.name, value: opt.value)
                        }
                    }
                } label: {
                    HStack {
                        Text(currentLabel)
                            .font(.system(size: 14))
                            .foregroundStyle(colors.onSurface)
                        Spacer()
                        Image(systemName: "chevron.down")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(colors.surfaceVariant.opacity(0.6), in: RoundedRectangle(cornerRadius: Radius.sm))
                }
            }

        case .text(let isQuoted, let isFont, let isColor):
            let displayVal = isQuoted ? ScadCustomizer.unquoteScadString(param.value) : param.value
            if isFont {
                VStack(alignment: .leading, spacing: 4) {
                    Text(label)
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                    Button {
                        fontPickerParamName = param.name
                    } label: {
                        HStack {
                            Image(systemName: "textformat")
                                .foregroundStyle(colors.primary)
                            Text(displayVal.isEmpty ? String(localized: "Pick font") : displayVal)
                                .font(.system(size: 14, weight: .medium))
                                .foregroundStyle(colors.onSurface)
                            Spacer()
                            Image(systemName: "chevron.right")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 10)
                        .background(colors.surfaceVariant.opacity(0.6), in: RoundedRectangle(cornerRadius: Radius.sm))
                    }
                    .buttonStyle(.plain)
                }
            } else if isColor {
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text(label)
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(colors.onSurface)
                        Spacer()
                        Text(displayVal)
                            .font(.system(size: 12).monospaced())
                            .foregroundStyle(colors.onSurfaceVariant)
                    }
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 10) {
                            ForEach(customizerColors, id: \.hex) { swatch in
                                let selected = displayVal.caseInsensitiveCompare(swatch.hex) == .orderedSame
                                Button {
                                    updateParam(param.name, value: isQuoted ? ScadCustomizer.quoteScadString(swatch.hex) : swatch.hex)
                                } label: {
                                    Circle()
                                        .fill(Color(hex: swatch.hex) ?? .gray)
                                        .frame(width: 30, height: 30)
                                        .overlay(
                                            Circle().strokeBorder(
                                                selected ? colors.primary : colors.outlineVariant,
                                                lineWidth: selected ? 3 : 1
                                            )
                                        )
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                }
            } else {
                VStack(alignment: .leading, spacing: 4) {
                    Text(label)
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(colors.onSurface)
                    TextField(label, text: Binding(
                        get: { displayVal },
                        set: { next in
                            updateParam(param.name, value: isQuoted ? ScadCustomizer.quoteScadString(next) : next)
                        }
                    ))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 9)
                    .background(colors.surfaceVariant.opacity(0.55), in: RoundedRectangle(cornerRadius: Radius.sm))
                }
            }

        case .number(let isInt):
            VStack(alignment: .leading, spacing: 4) {
                Text(label)
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(colors.onSurface)
                TextField(label, text: Binding(
                    get: { param.value },
                    set: { updateParam(param.name, value: $0) }
                ))
                .keyboardType(isInt ? .numberPad : .decimalPad)
                .padding(.horizontal, 12)
                .padding(.vertical, 9)
                .background(colors.surfaceVariant.opacity(0.55), in: RoundedRectangle(cornerRadius: Radius.sm))
            }

        case .raw:
            EmptyView()
        }
    }

    // MARK: - Actions

    private func loadSource() async {
        loadingSource = true
        loadError = nil
        scadSource = nil
        fusionParams = []
        fusionLabels = [:]
        params = []
        preview = nil
        if activeInfo.modelType == "f3d" {
            let parsed = FusionCustomizer.parse(activeInfo.fusionParameters)
            if !parsed.isEmpty {
                fusionParams = parsed
                fusionLabels = Dictionary(uniqueKeysWithValues: parsed.map { ($0.name, Self.fusionLabel($0)) })
                params = parsed.map(Self.fusionToScadParam)
                loadingSource = false
                return
            }
            loadingSource = false
            loadError = String(localized: "This parametric design uses MakerWorld's web customizer (\(activeInfo.modelType.uppercased())).")
            return
        }
        if activeInfo.modelType != "scad" {
            loadingSource = false
            loadError = String(localized: "This parametric design uses MakerWorld's web customizer (\(activeInfo.modelType.uppercased())).")
            return
        }
        let fetched = await browser.customizer.loadScad(info: activeInfo)
        if let fetched {
            scadSource = fetched
            params = ScadCustomizer.parse(fetched)
        } else {
            loadError = activeInfo.isProtected
                ? String(localized: "This is a protected MakerWorld design. Open it in MakerWorld's editor once to customize and send directly back to SlicePilot.")
                : String(localized: "Could not download the OpenSCAD source directly. You can customize it in MakerWorld's web editor instead.")
            if activeInfo.isProtected {
                showWebEditor = true
            }
        }
        loadingSource = false
    }

    private static func fusionToScadParam(_ fp: FusionCustomizer.Param) -> ScadCustomizer.Param {
        let kind: ScadCustomizer.Param.Kind
        if fp.hasSlider, let minV = fp.min, let maxV = fp.max {
            kind = .slider(min: minV, max: maxV, step: fp.step ?? (fp.isInt ? 1.0 : 0.1), isInt: fp.isInt)
        } else if fp.isString {
            kind = .text(isQuoted: false, isFont: false, isColor: false)
        } else {
            kind = .number(isInt: fp.isInt)
        }
        return ScadCustomizer.Param(name: fp.name, value: fp.defaultValue, section: String(localized: "Parameters"), kind: kind)
    }

    private static func fusionLabel(_ fp: FusionCustomizer.Param) -> String {
        let base = fp.comment.isEmpty ? ScadCustomizer.humanizeName(fp.name) : fp.comment
        if !fp.unit.isEmpty, base.range(of: fp.unit, options: .caseInsensitive) == nil {
            return "\(base) (\(fp.unit))"
        }
        return base
    }

    private func requestPreview() {
        guard !generating && !previewBusy, let snap = currentSnapshot else { return }
        previewBusy = true
        renderError = nil
        statusText = String(localized: "Generating 3D preview…")
        let fusionMode = isFusionNative
        let info = activeInfo
        let stem = activeInfo.modelName.isEmpty ? modelTitle : activeInfo.modelName
        Task {
            do {
                let job: MakerworldRenderJob
                if fusionMode {
                    job = try await browser.customizer.renderFusion(parametersJson: snap, info: info) { msg in
                        Task { @MainActor in statusText = msg }
                    }
                } else {
                    job = try await browser.customizer.render(scad: snap, info: info) { msg in
                        Task { @MainActor in statusText = msg }
                    }
                }
                await MainActor.run { statusText = String(localized: "Downloading preview…") }
                let localURL = try await browser.customizer.downloadResult(job: job, stem: stem)
                let built: GeneratedPreview? = await Task.detached(priority: .userInitiated) { () -> GeneratedPreview? in
                    guard let mesh = SliceEngine.parsePreview(path: localURL.path, targetTriangles: 120_000) else {
                        return nil
                    }
                    let colors: [String]
                    if localURL.pathExtension.lowercased() == "3mf" {
                        let rawJson = SliceEngine.inspectModel(at: localURL.path)
                        let inspected = MultiColourMapping.parseInspectJson(rawJson, triExtruders: mesh.triExtruders)
                        colors = inspected?.isMultiColour == true ? inspected!.filaments.map(\.colorHex) : []
                    } else {
                        colors = []
                    }
                    let span = max(
                        max(mesh.maxX - mesh.minX, mesh.maxY - mesh.minY) * 1.4,
                        80
                    )
                    let vol = PrintVolume(
                        width: max(span, 100),
                        depth: max(span, 100),
                        height: max((mesh.maxZ - mesh.minZ) * 1.4, 80)
                    )
                    return GeneratedPreview(
                        filePath: localURL.path,
                        mesh: mesh,
                        filamentColors: colors,
                        snapshot: snap,
                        volume: vol
                    )
                }.value
                await MainActor.run {
                    previewBusy = false
                    if let built {
                        preview = built
                    } else {
                        renderError = String(localized: "Could not parse the generated 3D preview.")
                    }
                }
            } catch {
                await MainActor.run {
                    previewBusy = false
                    renderError = error.localizedDescription
                }
            }
        }
    }

    private func generateAndLoad() {
        guard !generating else { return }
        let fusionMode = isFusionNative
        if !fusionMode && scadSource == nil { return }
        generating = true
        renderError = nil
        statusText = String(localized: "Submitting to MakerWorld…")
        let info = activeInfo
        let stem = activeInfo.modelName.isEmpty ? modelTitle : activeInfo.modelName
        let fusionJSON = fusionMode
            ? FusionCustomizer.toParametersJson(
                params: fusionParams,
                values: Dictionary(uniqueKeysWithValues: params.map { ($0.name, $0.value) })
            )
            : ""
        let updatedScad = scadSource.map { ScadCustomizer.apply($0, params: params) } ?? ""
        Task {
            do {
                let job: MakerworldRenderJob
                if fusionMode {
                    job = try await browser.customizer.renderFusion(parametersJson: fusionJSON, info: info) { msg in
                        Task { @MainActor in statusText = msg }
                    }
                } else {
                    job = try await browser.customizer.render(scad: updatedScad, info: info) { msg in
                        Task { @MainActor in statusText = msg }
                    }
                }
                await MainActor.run { statusText = String(localized: "Downloading customized 3D mesh…") }
                let localURL = try await browser.customizer.downloadResult(job: job, stem: stem)
                await MainActor.run {
                    generating = false
                    onLoadModel(localURL.path)
                }
            } catch {
                await MainActor.run {
                    generating = false
                    renderError = error.localizedDescription
                }
            }
        }
    }

    private func updateParam(_ name: String, value: String) {
        if let idx = params.firstIndex(where: { $0.name == name }) {
            params[idx].value = value
        }
    }

    private struct SectionGroup {
        let title: String
        let params: [ScadCustomizer.Param]
    }

    private func groupedSections(_ list: [ScadCustomizer.Param]) -> [SectionGroup] {
        var order: [String] = []
        var map: [String: [ScadCustomizer.Param]] = [:]
        for p in list {
            if map[p.section] == nil { order.append(p.section) }
            map[p.section, default: []].append(p)
        }
        return order.map { SectionGroup(title: $0, params: map[$0] ?? []) }
    }
}

private struct FontPickerTarget: Identifiable {
    let id: String
}

private struct FontPickerSheet: View {
    let selectedFont: String
    let onPick: (String) -> Void
    let onDismiss: () -> Void

    @Environment(\.appColorScheme) private var colors
    @State private var query = ""

    var body: some View {
        let filtered = query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? makerworldFonts
            : makerworldFonts.filter {
                $0.name.localizedCaseInsensitiveContains(query) || $0.style.localizedCaseInsensitiveContains(query)
            }

        VStack(spacing: 0) {
            HStack {
                Text("Choose font")
                    .font(.system(size: 18, weight: .bold))
                    .foregroundStyle(colors.onSurface)
                Spacer()
                Button("Close", action: onDismiss)
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(colors.primary)
                    .buttonStyle(.plain)
            }
            .padding(.horizontal, Space.lg)
            .padding(.top, Space.md)
            .padding(.bottom, Space.sm)

            TextField("Search fonts…", text: $query)
                .padding(.horizontal, 12)
                .padding(.vertical, 9)
                .background(colors.surfaceVariant.opacity(0.6), in: RoundedRectangle(cornerRadius: Radius.sm))
                .padding(.horizontal, Space.lg)
                .padding(.bottom, Space.sm)

            List(filtered) { font in
                let active = font.name.caseInsensitiveCompare(selectedFont) == .orderedSame
                Button {
                    onPick(font.name)
                } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(font.name)
                                .font(.system(size: 15, weight: active ? .bold : .medium))
                                .foregroundStyle(colors.onSurface)
                            Text(LocalizedStringKey(font.style))
                                .font(.system(size: 12))
                                .foregroundStyle(colors.onSurfaceVariant)
                        }
                        Spacer()
                        if active {
                            Image(systemName: "checkmark")
                                .foregroundStyle(colors.primary)
                        }
                    }
                }
                .listRowBackground(colors.surface)
            }
            .listStyle(.plain)
        }
        .background(colors.surface)
    }
}
