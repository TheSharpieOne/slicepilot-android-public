# SlicePilot iOS — App Store Connect Metadata & Release Guide

## App Store Connect Record

| Field | Value |
|---|---|
| **App Name** | SlicePilot |
| **Subtitle** (≤ 30 chars) | 3D Slicer & Printer Control |
| **Bundle ID** | `world.yemyat.slicepilot` |
| **Apple Team ID** | `8BC4Z7G48G` |
| **Primary Category** | Utilities |
| **Secondary Category** | Graphics & Design |
| **Age Rating** | 4+ |
| **Price** | Free |
| **Initial Version** | `1.0.0` (Build `22`) |
| **Minimum iOS** | iOS 17.0 (iPhone & iPad) |
| **Privacy Policy URL** | `https://slicepilot.eu/privacy` |
| **Support URL** | `https://slicepilot.eu` |
| **Marketing URL** | `https://slicepilot.eu` |
| **Copyright** | `2026 Ye Myat Thu` |

## Promotional Text (≤ 170 chars)
Slice STL & 3MF models right on your iPhone or iPad, preview every G-code layer in Metal 3D, and print directly to Centauri Carbon 1 & 2, COSMOS, or Klipper printers.

## Keywords (≤ 100 chars)
3d printer,slicer,3d printing,gcode,g-code viewer,stl,3mf,obj,filament,multicolor,klipper,moonraker

## Description
SlicePilot brings a full desktop-class 3D slicer, interactive Metal 3D preview, MakerWorld parametric customizer, multi-colour AMS/Canvas printing, and OpenCentauri COSMOS / Klipper (Moonraker) control straight to your iPhone and iPad.

ON-DEVICE 3D SLICING & METAL 3D PREVIEW
- Import local STL, 3MF, OBJ, or G-code files from the Files app, AirDrop, or iCloud Drive
- Position, rotate, auto-orient, resize, arrange plates, and map multi-colour 3MF parts to printer filament slots
- Slice right on your iPhone or iPad with real desktop-grade slicing profiles (no cloud slicing queue required)
- Inspect every G-code layer in hardware-accelerated Metal 3D with Line Type & Speed views, travel lines, and chronological nozzle scrubbing

DISCOVER & CUSTOMIZE MODELS
- Browse and search Printables, MakerWorld, Thingiverse, and Nexprint from one unified feed
- Customize parametric MakerWorld models directly in the app and send them straight to Print setup
- Save favourites and keep an archive of sliced G-code files ready to re-print anytime

CLOUD & LOCAL WI-FI PRINTING (CENTAURI CARBON 1 & 2)
- Connect to stock Elegoo Centauri Carbon 1 & Centauri Carbon 2 printers over Elegoo Cloud or direct local Wi-Fi
- Watch live printer camera streams with pinch-to-zoom, fullscreen viewing, and snapshots
- Monitor temperatures, layers, and ETA, control nozzle/bed temps, fans, and chamber light, and start, pause, or stop prints

OPENCENTAURI COSMOS & KLIPPER (MOONRAKER) + SKIP PART
- Auto-discover COSMOS / Klipper printers on your local Wi-Fi or connect by IP/hostname
- Mid-print Skip Part (Klipper exclude_object): view a live 2D build plate map and cancel a detached part without stopping the rest of your print

SlicePilot is an independent application and is not affiliated with Elegoo, Bambu Lab, Prusa Research, or MakerBot.

## What's New (1.0.0)
Initial iOS and iPadOS release of SlicePilot: on-device 3D slicing, Metal 3D model and G-code toolpath preview, multi-colour spool mapping, MakerWorld/Printables/Thingiverse/Nexprint browsing, and live Cloud & LAN printer control for Centauri Carbon 1 & 2, OpenCentauri COSMOS, and Klipper/Moonraker.

## App Privacy (App Store Connect Nutrition Label)
- **Tracking:** No (`NSPrivacyTracking = false`, no IDFA, no ATT prompt required)
- **Data Not Linked to You:**
  - **Diagnostics → Crash Data** (App Functionality — Firebase Crashlytics)
  - **Usage Data → Product Interaction** (Analytics — Firebase Analytics)
  - **Diagnostics → Performance Data, Other Diagnostic Data** (App Functionality — Crashlytics)
  - **Identifiers → Device ID** (Analytics — Firebase app instance ID; no user ID is ever set)
  - **Location → Coarse Location** (Analytics — region derived from IP by Firebase)
- **Not collected:** Elegoo / Printables / MakerWorld sign-in credentials go directly to those services
- **Set by hand in the ASC web UI** — the App Store Connect API has no endpoint for App Privacy
- **Export Compliance:** `ITSAppUsesNonExemptEncryption = false` (uses only standard Apple OS HTTPS/TLS)

## App Review Information (Notes for Apple Reviewer)
Paste into **App Review Information → Notes**:

> **Testing without a physical 3D printer:**
> SlicePilot's full on-device 3D slicer and Metal 3D preview work without connecting a physical printer or signing in:
> 1. On first launch, answer **Which printer do you have?** with any printer (for example Centauri Carbon 2). This only picks the slicing profile; no printer needs to be connected.
> 2. On the **Home** tab, open any model from Printables, Thingiverse or MakerWorld and tap **Download & slice** (or tap **Local model** to open an STL/3MF from Files).
> 3. Rotate or scale the model in the 3D view if you like, pick a material, then tap **Slice**.
> 4. When on-device slicing finishes (a few seconds), scrub through the 3D G-code layers, check print time and filament use, and tap **Save G-code**.
>
> Printing, the live camera and printer controls need a Centauri Carbon or Klipper printer on the same network; an attached screen recording shows them on a real printer.
>
> **Third-party sign-in (Guideline 4.8):**
> SlicePilot does not create or manage SlicePilot user accounts. All core features (model browsing, local STL/3MF import, on-device slicing, Metal 3D G-code preview, and local Wi-Fi printer control) work without signing in. Optional email/password and Google Sign-In options are provided solely so existing owners of Elegoo Cloud, Nexprint, or MakerWorld (Bambu Lab) accounts can connect their existing third-party printer/model services.
>
> **Permissions:**
> - **Local Network:** Used to discover and send G-code files to 3D printers on the user's Wi-Fi network (Elegoo Centauri Carbon, Moonraker/Klipper).
> - **Camera:** Used exclusively to scan the pairing QR code displayed on a 3D printer's touchscreen.
> - **Microphone:** Audio capture is disabled (`disableAudio()`); the usage description is included because the bundled Agora RTC SDK (used solely to receive remote printer camera video) references AVAudioSession symbols.

## Required Screenshots (App Store Connect)
- **iPhone 6.9" (1320×2868 or 1290×2796):** 5–7 screens (Home feed, 3D Print setup, Slicing / Metal 3D G-code cutaway, Multi-colour spool mapping, Printer live dashboard + camera, Files / G-code archive)
- **iPad 13" (2064×2752 or 2048×2732):** 3–5 screens (Adaptive split-view Print setup, Printer dashboard, Browse grid)

## One-Time App Store Connect & GitHub Actions Setup
1. **Register Bundle ID** in Apple Developer Portal (`developer.apple.com` → Certificates, Identifiers & Profiles → Identifiers):
   - Explicit App ID: `world.yemyat.slicepilot` (Team `8BC4Z7G48G`).
2. **Create App Record** in App Store Connect (`appstoreconnect.apple.com` → Apps → `+ New App`):
   - Platform: iOS · Name: `SlicePilot` · Primary Language: English (U.S.) · Bundle ID: `world.yemyat.slicepilot` · SKU: `world.yemyat.slicepilot`.
3. **Create an App Store Connect API Key** (`Users and Access → Integrations → App Store Connect API → Generate API Key`, role: **App Manager**):
   - Download `AuthKey_<KEY_ID>.p8`, note the **Key ID** and **Issuer ID**.
4. **Add GitHub Actions secrets** on `yemyatthu1990/slicepilot-android-public`:
   ```bash
   gh secret set ASC_API_KEY_ID -R yemyatthu1990/slicepilot-android-public --body "<KEY_ID>"
   gh secret set ASC_API_ISSUER_ID -R yemyatthu1990/slicepilot-android-public --body "<ISSUER_ID>"
   base64 -w0 AuthKey_<KEY_ID>.p8 | gh secret set ASC_API_KEY_P8_BASE64 -R yemyatthu1990/slicepilot-android-public
   # Optional (recommended so CI reuses one Apple Distribution cert instead of minting new ones):
   # base64 -w0 AppleDistribution.p12 | gh secret set APPLE_DISTRIBUTION_CERT_P12_B64 -R yemyatthu1990/slicepilot-android-public
   # gh secret set APPLE_DISTRIBUTION_CERT_PASSWORD -R yemyatthu1990/slicepilot-android-public --body "<P12_PASSWORD>"
   ```
   (`BUILD_PROPERTIES` and `GOOGLE_SERVICE_INFO_PLIST` are already set on the repository.)
5. **Trigger TestFlight build**:
   - Run **Actions → iOS Release CI → Run workflow** with `upload_to_testflight: true` (or push tag `ios-v1.0.0`).
