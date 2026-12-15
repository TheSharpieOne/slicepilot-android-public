export const SITE_URL = "https://slicepilot.eu"
export const PLAY_URL = "https://play.google.com/store/apps/details?id=world.yemyat.slicepilot"
export const APP_STORE_URL = "https://apps.apple.com/app/slicepilot/id6844750901"
export const REPO_URL = "https://github.com/yemyatthu1990/slicepilot-android-public"
export const VERSION = "1.18.3"
export const IOS_VERSION = "1.0.0"

export const FAQS = [
  {
    q: "Can SlicePilot slice 3MF and STL files directly on iPhone, iPad, or Android without a PC?",
    a: "Yes. SlicePilot embeds a full native C++ slicing engine (libslic3r) that runs 100% locally on your iPhone, iPad, or Android device. You do not need a desktop computer, remote desktop, or cloud slicing server to slice STL, OBJ, or multi-part, multi-colour 3MF projects.",
  },
  {
    q: "Is SlicePilot available on iPhone and iPad (iOS)?",
    a: "Yes. SlicePilot is free on the App Store for iPhone and iPad (iOS 17+). It includes the same native on-device libslic3r slicer, hardware-accelerated Metal 3D model and G-code preview, 3D text engraving & embossing, multi-colour AMS spool mapping, unified 4-community search, and live Cloud/LAN/COSMOS/Klipper printer control.",
  },
  {
    q: "Does SlicePilot work with the Elegoo Centauri Carbon 2 and Canvas AMS?",
    a: "Yes. SlicePilot connects to the Elegoo Centauri Carbon 1 & 2 over both Elegoo Cloud and local Wi-Fi (LAN) on iOS and Android. It reads your loaded Canvas / AMS filament spools, automatically maps multi-colour 3MF colours to matching slots, places a compact waste-chute prime tower strictly inside the 256×256 mm build plate, and streams the live printer camera.",
  },
  {
    q: "Does SlicePilot support OpenCentauri COSMOS and Klipper / Moonraker printers?",
    a: "Yes. SlicePilot connects directly over local Wi-Fi to Elegoo Centauri Carbon 1 & 2 printers flashed with OpenCentauri COSMOS firmware as well as standard Klipper / Moonraker printers. It auto-discovers Moonraker over mDNS or connects by IP/hostname (port 80 on COSMOS or 7125 on standard Klipper), uploads & starts G-code, streams uStreamer MJPEG video, controls temperatures, fans, and LED, and supports mid-print part skipping.",
  },
  {
    q: "Can I skip or cancel a single failed part mid-print from my phone?",
    a: "Yes on OpenCentauri COSMOS and Klipper / Moonraker printers with [exclude_object] enabled. SlicePilot automatically embeds Klipper EXCLUDE_OBJECT tags during on-device slicing (so it works even with COSMOS's low-RAM Moonraker config) and gives you a live Skip a Part sheet with a 2D build plate map to cancel a detached part without stopping the rest of the job. Stock Elegoo CC1/CC2 firmware does not expose mid-print object exclusion.",
  },
  {
    q: "Can I customize MakerWorld parametric models or engrave 3D text on my phone?",
    a: "Yes. SlicePilot includes an in-app MakerWorld parametric customizer for OpenSCAD models (48+ curated fonts, 20-swatch + RGB colour picker, live 3D preview) as well as tap-to-place 3D text engraving and embossing on any model surface — including curved surfaces — straight into multi-colour slicing.",
  },
  {
    q: "Which 3D model websites can I search inside SlicePilot?",
    a: "SlicePilot lets you search and browse MakerWorld, Printables, Thingiverse, and Nexprint from a single app — including trending models, comments, photos, print profiles, and local STL/3MF/OBJ files opened from Files, AirDrop, iCloud Drive, or Android storage.",
  },
  {
    q: "Can I use SlicePilot with 3D printers other than the Centauri Carbon 2?",
    a: "Yes. In addition to Elegoo Centauri Carbon 1 & 2 (stock cloud/LAN and OpenCentauri COSMOS), SlicePilot supports any Klipper printer running Moonraker on your local network (Voron, Neptune 4, rooted K1, and more). You can also slice STL/3MF files on-device without a printer and save or export the G-code file for any other printer.",
  },
  {
    q: "Does SlicePilot support local LAN printing as well as cloud printing?",
    a: "Yes. You can connect over Elegoo Cloud (including Sign in with Google) on stock Elegoo firmware, or connect directly over local Wi-Fi (LAN) on stock CC1/CC2, OpenCentauri COSMOS, or any Klipper / Moonraker printer.",
  },
  {
    q: "Is SlicePilot free, and is it affiliated with Elegoo, OpenCentauri, or Bambu Lab?",
    a: "SlicePilot is free on the App Store (iPhone & iPad) and Google Play (Android). It is an independent open-source project and is not affiliated with, endorsed by, or sponsored by Apple, Google, Elegoo, OpenCentauri, MakerWorld, Bambu Lab, Printables, Prusa Research, Thingiverse, or Nexprint.",
  },
]

export const GUIDES = [
  {
    slug: "ios-3d-slicer",
    shortTitle: "iPhone & iPad 3D Slicer",
    title: "iPhone & iPad 3D Slicer for STL & Multi-Colour 3MF — Native Metal 3D | SlicePilot",
    description:
      "Slice STL, OBJ, and multi-colour 3MF files natively on iPhone and iPad with SlicePilot's embedded libslic3r engine and Metal 3D G-code preview. Free on the App Store.",
    eyebrow: "On-device slicing · iPhone & iPad",
    h1: "Desktop-class 3D slicing with Metal 3D preview on iPhone & iPad",
    lead:
      "SlicePilot brings the full C++ libslic3r engine and hardware-accelerated Metal 3D rendering directly to iOS and iPadOS. Import files from Files, AirDrop, or iCloud Drive, engrave 3D text, map multi-colour AMS spools, slice offline, and print over Cloud or local Wi-Fi.",
    screenshot: "/screenshots/ios-v1.0.0/02_gcode_preview.webp",
    screenshotAlt: "SlicePilot Metal 3D multi-colour G-code layer preview on iPhone",
    aspect: "aspect-[9/19.5]",
    highlights: [
      {
        title: "Native libslic3r engine on iOS & iPadOS",
        body: "Runs 100% locally on your iPhone or iPad (iOS 17+) with zero cloud slicing queue. Slice STL, OBJ, and multi-part / multi-colour 3MF projects anywhere — even without a connected printer.",
      },
      {
        title: "Hardware-accelerated Metal 3D G-code preview",
        body: "Scrub every sliced layer in smooth Metal 3D with Filament, Line Type, Speed, Travel, and single-layer cutaway views plus print time, gram weight, and filament length estimates.",
      },
      {
        title: "3D text engraving, AirDrop & adaptive iPad split view",
        body: "Open models from Files, AirDrop, or iCloud Drive, tap any surface to engrave or emboss 3D text, and use the full side-by-side split-view layout on iPad.",
      },
      {
        title: "Centauri Carbon 1 & 2, COSMOS & Klipper control",
        body: "Auto-map Canvas / AMS spools, watch live printer cameras with pinch-to-zoom, control temperatures, fans, and chamber light, and skip failed parts mid-print on COSMOS / Klipper.",
      },
    ],
    faqSubset: [1, 0, 2],
  },
  {
    slug: "elegoo-centauri-carbon-2",
    shortTitle: "Centauri Carbon 2 & AMS",
    title: "Elegoo Centauri Carbon 2 App (iOS & Android) — Cloud, LAN & Canvas AMS Slicer | SlicePilot",
    description:
      "Slice multi-colour 3MFs on iPhone, iPad, or Android, auto-map Canvas / AMS spools, watch the live camera, and print to your Elegoo Centauri Carbon 2 over cloud or local Wi-Fi with SlicePilot.",
    eyebrow: "Printer guide · Centauri Carbon 2",
    h1: "The on-device iOS & Android slicer and controller for Elegoo Centauri Carbon 2",
    lead:
      "SlicePilot pairs native libslic3r slicing with direct Elegoo Cloud and local LAN control on iPhone, iPad, and Android — including automatic Canvas / AMS multi-colour spool matching, compact waste-chute prime towers, and live printer camera viewing.",
    screenshot: "/screenshots/ios-v1.0.0/01_multicolour_ams.webp",
    screenshotAlt: "SlicePilot multi-colour AMS filament mapping for Elegoo Centauri Carbon 2",
    aspect: "aspect-[9/19.5]",
    highlights: [
      {
        title: "Automatic Canvas / AMS spool mapping",
        body: "SlicePilot reads the filaments loaded in your Centauri Carbon 2 Canvas slots and automatically maps each colour in a multi-colour 3MF project to the closest loaded spool — with one-tap manual overrides.",
      },
      {
        title: "Compact prime tower verified inside the 256×256 mm bed",
        body: "Uses the Centauri Carbon 2 waste chute (M6211) for colour purging instead of oversized purge blocks, and verifies the generated prime tower bounding box stays strictly inside the build plate.",
      },
      {
        title: "Cloud & local Wi-Fi (LAN) printing",
        body: "Send sliced G-code from anywhere via Elegoo Cloud (email/password or Sign in with Google) or upload directly over your local network with live print progress notifications.",
      },
      {
        title: "Live camera, temperatures & fan control",
        body: "Watch the full-screen pinch-to-zoom camera feed with photo capture, adjust nozzle/bed/chamber temperatures, control cooling and auxiliary fans, and toggle the case light from your iPhone, iPad, or Android phone.",
      },
    ],
    faqSubset: [2, 8, 3],
  },
  {
    slug: "opencentauri-cosmos",
    shortTitle: "OpenCentauri COSMOS & Klipper",
    title: "OpenCentauri COSMOS & Klipper Moonraker App (iOS & Android) — On-Device Slicer & Skip Object | SlicePilot",
    description:
      "Slice STL/3MF on iOS or Android and print directly to OpenCentauri COSMOS (Centauri Carbon 1 & 2) and Klipper / Moonraker printers. Includes automatic exclude_object slicing, mid-print Skip Part with 2D bed map, and uStreamer live camera.",
    eyebrow: "Custom firmware guide · COSMOS & Klipper",
    h1: "The mobile 3D slicer built for OpenCentauri COSMOS & Klipper (Moonraker)",
    lead:
      "Flashed OpenCentauri COSMOS on your Centauri Carbon — or running Klipper and Moonraker? SlicePilot connects straight to Moonraker over local Wi-Fi on iPhone, iPad, and Android, bakes Klipper EXCLUDE_OBJECT tags right in the slicer, and lets you skip a failed part mid-print.",
    screenshot: "/screenshots/ios-v1.0.0/04_printer_camera.webp",
    screenshotAlt: "SlicePilot live printer dashboard and camera view",
    aspect: "aspect-[9/19.5]",
    highlights: [
      {
        title: "Mid-print Skip Part (Klipper exclude_object) with 2D build plate map",
        body: "When one part on a multi-part plate detaches, tap Skip a part to see every object on a top-down 2D bed map and cancel just the failed object via EXCLUDE_OBJECT without aborting the rest of the print.",
      },
      {
        title: "Automatic exclude_object=1 slicing for low-RAM COSMOS boards",
        body: "COSMOS disables Moonraker's on-printer object processor to save memory on the R528 board. SlicePilot automatically enables exclude_object in its native libslic3r engine whenever you slice for a Moonraker/COSMOS printer.",
      },
      {
        title: "Zero-config COSMOS & Klipper Moonraker discovery",
        body: "Auto-discovers Moonraker over mDNS or connects by IP/hostname (port 80 on COSMOS, port 7125 on standard Klipper, with optional API key). Automatically maps COSMOS fans (aux_fan, case_fan), dimmable case LED, and chamber sensor.",
      },
      {
        title: "Direct upload, live telemetry & uStreamer MJPEG camera",
        body: "Uploads sliced G-code directly to /server/files/upload and starts printing in one tap, tracks real-time progress over Moonraker WebSocket, and streams uStreamer MJPEG video with pinch-to-zoom and photo capture.",
      },
    ],
    faqSubset: [3, 4, 7],
  },
  {
    slug: "android-3d-slicer",
    shortTitle: "Android 3D Slicer",
    title: "Android 3D Slicer for STL & Multi-Colour 3MF — No PC Required | SlicePilot",
    description:
      "Slice STL and multi-colour 3MF files natively on Android with SlicePilot's embedded desktop-class libslic3r engine. Multi-part placement, 3D text engraving, supports, G-code preview, and background slicing.",
    eyebrow: "On-device slicing · Android",
    h1: "Desktop-class 3D slicing running natively on Android — no PC needed",
    lead:
      "Most mobile 3D printing apps only send pre-sliced files or forward jobs to a remote server. SlicePilot runs the full C++ libslic3r slicing engine locally on your phone (and on iPhone & iPad too), giving you real slicer controls anywhere.",
    screenshot: "/screenshots/v1.10.2/04_gcode_preview.webp",
    screenshotAlt: "SlicePilot multi-colour G-code layer preview on Android",
    highlights: [
      {
        title: "100% local native libslic3r engine",
        body: "Compiled natively for Android (arm64-v8a, 16 KB page aligned) so your STL and 3MF projects slice fast right on your phone, even offline or without a printer.",
      },
      {
        title: "Full 3MF, multi-part & 3D text engraving controls",
        body: "Respects embedded 3MF printer, filament, and process settings. Toggle individual parts on or off, scale, rotate, mirror, lay flat on a face, engrave/emboss 3D text, or auto-arrange multi-part plates.",
      },
      {
        title: "Supports, multi-material interfaces & brim",
        body: "Configure normal or tree supports (including dedicated multi-material support interface spools for easy removal), brim/skirt/raft adhesion, seam position, infill, and quality profiles.",
      },
      {
        title: "Layer-by-layer G-code preview & background slicing",
        body: "Keep using your phone while SlicePilot slices in the background with live progress notifications, then scrub every G-code layer with print time, gram weight, and filament length estimates.",
      },
    ],
    faqSubset: [0, 6, 7],
  },
  {
    slug: "makerworld-customizer-android",
    shortTitle: "MakerWorld Customizer",
    title: "Customize MakerWorld Parametric Models on iOS & Android (Keychains, Fonts & Colours) | SlicePilot",
    description:
      "Edit MakerWorld OpenSCAD parametric models like custom name keychains right on iPhone, iPad, or Android. Inline 3D preview, 48+ curated fonts, 20-swatch + RGB colour picker, and multi-colour 3MF export.",
    eyebrow: "Parametric design · Mobile",
    h1: "Customize MakerWorld parametric models right on your phone",
    lead:
      "Skip the desktop browser and awkward mobile web forms. SlicePilot brings MakerWorld OpenSCAD parametric customization into a fast native workflow on iOS and Android — from typing a name to slicing a multi-colour 3MF.",
    screenshot: "/screenshots/v1.10.2/01_customize_3d.webp",
    screenshotAlt: "SlicePilot in-app MakerWorld parametric keychain customizer with 3D preview",
    highlights: [
      {
        title: "Live inline 3D preview",
        body: "Edit text, dimensions, ring holes, thicknesses, and OpenSCAD options, tap Preview 3D, and orbit the updated multi-colour model right inside the customizer.",
      },
      {
        title: "48+ curated fonts with quick-pick chips",
        body: "Browse popular display, bold, and playful fonts with one-tap chips instead of typing font names manually.",
      },
      {
        title: "20-swatch + RGB filament colour picker",
        body: "Choose base and raised-text colours visually using 20 common filament swatches or fine-tune any colour with RGB sliders — no hex codes required.",
      },
      {
        title: "One-tap multi-colour 3MF export to AMS",
        body: "Tap 'Use preview & slice' to pack your customized multi-colour 3MF directly into Print setup with automatic Centauri Carbon 2 AMS / Canvas spool matching.",
      },
    ],
    faqSubset: [5, 2, 6],
  },
  {
    slug: "compare",
    shortTitle: "Compare Workflows",
    title: "SlicePilot vs. Elegoo Matrix vs. Desktop Slicers — Honest Comparison",
    description:
      "Compare SlicePilot (iOS & Android) with the official Elegoo Matrix app and desktop slicers (OrcaSlicer / Elegoo Slicer) across on-device slicing, multi-colour 3MF, MakerWorld customizer, and LAN/cloud control.",
    eyebrow: "Comparison · Choose your workflow",
    h1: "SlicePilot vs. Elegoo Matrix vs. Desktop Slicers",
    lead:
      "Every tool has a sweet spot. Here is an honest, factual breakdown of where SlicePilot shines on iPhone, iPad, and Android — and when you should still reach for a desktop slicer.",
    screenshot: "/screenshots/ios-v1.0.0/04_printer_camera.webp",
    screenshotAlt: "SlicePilot live Centauri Carbon 2 printer dashboard and controls",
    aspect: "aspect-[9/19.5]",
    comparisonRows: [
      ["Native on-device STL / 3MF slicing on mobile", "Yes (libslic3r on iOS & Android)", "No (pre-sliced / cloud)", "Desktop only (PC/Mac)"],
      ["3D text engraving & embossing on models", "Yes (flat & curved surfaces)", "No", "Yes (desktop)"],
      ["In-app MakerWorld parametric customizer", "Yes (3D preview, 48+ fonts, colour picker)", "No", "Via web browser"],
      ["Search 4 model communities (MakerWorld, Printables, Thingiverse, Nexprint)", "Yes (unified search)", "Nexprint only", "Separate browser tabs"],
      ["Centauri Carbon 1 & 2 Cloud + Local LAN printing", "Yes (Cloud & LAN)", "Yes", "Yes (desktop)"],
      ["OpenCentauri COSMOS & Klipper (Moonraker) LAN + Mid-Print Skip Part", "Yes (Moonraker + 2D bed map)", "No (stock firmware only)", "Yes (desktop + web UI)"],
      ["Multi-colour 3MF & Canvas / AMS spool mapping", "Yes (auto-map + compact prime tower)", "Pre-sliced multi-colour", "Yes (full desktop control)"],
      ["Live printer camera, temps & fan controls", "Yes", "Yes", "Yes"],
      ["Advanced mesh painting & manual modifier meshes", "Multi-part / 3MF colours + 3D text", "No", "Best on desktop"],
      ["Platform availability", "iOS (App Store) & Android (Google Play)", "iOS & Android", "Windows, macOS, Linux"],
    ],
    highlights: [
      {
        title: "Best for phone- and tablet-first 3D printing",
        body: "Choose SlicePilot when you want to find a model, customize a keychain or sign, engrave 3D text, slice a multi-colour 3MF, and start a print on your Centauri Carbon 1 & 2, OpenCentauri COSMOS, or Klipper/Moonraker printer directly from your iPhone, iPad, or Android device.",
      },
      {
        title: "When to use a desktop slicer",
        body: "Choose OrcaSlicer or Elegoo Slicer on a computer when you need freehand brush painting on single-body STLs, complex CAD modifier meshes, or deep custom printer profile engineering.",
      },
    ],
    faqSubset: [0, 1, 9],
  },
]
