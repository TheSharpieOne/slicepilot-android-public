# Play Store listing

**v1.20.0 (82) is on the internal track since 2026-12-16** (Play edit `11141011561869973472`, bundle sha1 `c7d5ca349b890313451221c6ab8190e4b1f2deb9`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; adds multi-printer LAN protocols for Bambu Lab, Creality OS, PrusaLink, FlashForge, Anycubic, OctoPrint, and Klipper/Moonraker, bundles 10 new OrcaSlicer vendor profiles including Snapmaker U1 with searchable Slicer profile picker and multi-vendor bed-volume/nozzle selectors, adds custom nozzle/bed temperature controls and live print speed adjustments, fixes Snapmaker U1 / Klipper live cameras, and adds interactive MakerWorld CAPTCHA & 2FA sign-in).
**v1.18.0 (75) went to production at 100 % on 2026-12-10** (Play edit `01047939358864430724`, `inAppUpdatePriority: 3` flexible; internal upload edit `17757318454645405888`, bundle sha1 `32c337b791a0e3170926153966f9978c46b3ecd1`; tag `v1.18.0`, GitHub release; production users jump from v1.16.0 (73), so the What's new dialog shows both the v1.18 and v1.17 entries).
**v1.18.0 (75) is on the internal track since 2026-12-10** (Play edit `17757318454645405888`, bundle sha1 `32c337b791a0e3170926153966f9978c46b3ecd1`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; adds slicing and saving G-code without a printer ("Just slice it"), a first-launch "Which printer do you have?" question that sets the slicing profile, one-tap Google/Facebook reconnect after an Elegoo Cloud session ends, CC1 LAN monitor reconnect with backoff, and fixes for the single-filament prime-tower out-of-bounds read and the ASCII STL `freopen` abort, on top of v1.17.0's curved-surface text).
**v1.15.3 (72) went to production at 100 % on 2026-12-07** (Play edit `00956721343778823951`, `inAppUpdatePriority: 3` flexible; internal upload edit `07002329772062427339`, bundle sha1 `16865ba36d48d6b892830ea589ca47476ca3e5fe`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; adds Firebase Remote Config runtime overrides for Elegoo Cloud `clientId`, MQTT prefix, and Agora source with throttled emergency refresh on session eviction, on top of v1.15.2's web `account` session slot, Android MQTT client ID, and Connect Wi-Fi tip).
**v1.15.2 (71) is on the internal track since 2026-12-07** (Play edit `17694960905167929886`, bundle sha1 `160e3b73eb686fc14c6da69a00fb715f743c5c16`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; switches Elegoo Cloud auth to the web `account` session slot with legacy token refresh migration and updates cloud MQTT to `elegooslicer_android_<uid>` so signing into SlicePilot no longer logs users out of the Elegoo Matrix app, and adds a quick "Use Wi-Fi" Local Network tip in Connect, on top of v1.15.1).
**v1.15.1 (70) is on the internal track since 2026-12-07** (Play edit `09534725350224185520`, bundle sha1 `beeb6dfae97e23e5c8a5e1a4100a7a4f2348be49`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; adds the version-aware "What's new" upgrade dialog covering all 7 main features from v1.12 onward with exact delta detection for tracked upgrades and v1.12+ highlights fallback for older installs; moves 3D Text Engraving to slot #1 on Print setup and Edit 3D; and replaces the scrolling transform strip with an all-6-visible responsive layout: 3×2 grid on phones and 6-across row on wide screens, on top of v1.15.0).
**v1.15.0 (69) is on the internal track since 2026-12-07** (Play edit `14459526464898987224`, bundle sha1 `22457ad81cd80ad13b7f23dde3b14147c4a4a9b3`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; adds on-device 3D Text Engraving & Embossing in Edit 3D powered by `libslic3r::Emboss` (`NEGATIVE_VOLUME` / `MODEL_PART`) with 4 bundled DejaVu fonts, tap-to-place surface raycasting, high-contrast OpenGL overlay preview, Size/Depth/Angle/nudge controls, and optional AMS filament slot assignment; and adds the custom SlicePilot Pro Early Access paywall with 1-tap free Early Access unlock and demand analytics ahead of live RevenueCat billing).
**v1.14.2 (68) went to production at 100 % on 2026-12-06** (Play edit `17329333957935431408`, `inAppUpdatePriority: 3` flexible; internal upload edit `09077945434831917152`, bundle sha1 `05f9560c8b8d787e8dbaab1330a0e4e67a0e1be4`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; fixes `SIGABRT std::terminate()` in `Slic3r::Print::~Print()` when cancelling a slice during model loading by disarming cancel/status callbacks before destruction and scoping the throwing cancel callback strictly to `Print::apply()`; guards 0.2 mm nozzle slicing against embedded 3MF `Flow::with_spacing()` failures via nozzle-mismatch filtering and flow-bound clamping; and fixes Pause/Resume/Stop print control retries, `code 1010` after stop, transitioning button states, and `CHANNEL_RECEIVER_OFFLINE` offline messaging).
**v1.14.1 (67) went to production at 100 % on 2026-12-06** (Play edit `10981547100589752915`, `inAppUpdatePriority: 3` flexible; internal upload edit `04860190213059879487`, bundle sha1 `abcf52434a5eb1aba7cd7701e61abf23692f5562`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; fixes transient "No network connection." failures during MakerWorld Google Sign-In on Android 15/16 by waiting for the `world.yemyat.slicepilot://bambu/callback` foreground return signal and retrying transient DNS/transport errors during ticket exchange, on top of v1.14.0).
**v1.14.0 (66) is on the internal track since 2026-12-06** (Play edit `02208930365335963408`, bundle sha1 `335f9d7ab248ce89996d341d90bee202cdc4beb8`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; adds upgraded 3D G-code preview with Line Type & Speed heatmap modes, active-layer travel lines, 1-layer isolation, chronological nozzle path scrubbing, and G-code safety validator; fixes the Centauri Carbon 2 LAN monitor overlapping `start()` race from PR #3 + `@Volatile` cross-thread visibility; and ships comprehensive security hardening across the MakerWorld WebView origin/bridge policy, per-process nonce-gated `MainActivity` extras, R8 `Log.v/d/i` stripping, analytics PII scrubbing, manifest `file://` + `FileProvider` `external-path` removal, and BuildConfig Bambu AES keys).
**v1.13.2 (65) went to production at 100 % on 2026-12-05** (Play edit `03108897664952337977`, `inAppUpdatePriority: 3` flexible; internal upload edit `13010586077968586457`, bundle sha1 `091cef43f165be815a63060ca7fe1031846fdef7`, AGP 9.0.1, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; fixes the v1.13.1 AGP 9.0 strict R8 full-mode startup crash where `firebase-components-18.0.0`'s consumer rule omitted `{ <init>(); }` on `ComponentRegistrar`, adds explicit `<init>()` keep rules for `ComponentRegistrar` & `VersionedParcelable`, hardens `TrackingBootstrap.ensure()` with `runCatching`, extends `verifyReleaseDexKeeps` to guard `CrashlyticsRegistrar` & `BarcodeRegistrar`, and verifies release APK startup + Crashlytics init on `pixel_tablet_api36` emulator).
**v1.13.1 (64) is on the internal track since 2026-12-05** (Play edit `05095249582350996634`, bundle sha1 `0f42286a42ac76800ae9f0e692507c2687da1e10`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; adds one-tap "Next plate" continuation after multi-plate 3MF prints finish, tight visible-plate 3D preview & slicing camera framing for multi-plate 3MF files, AGP 9.0.1 / Gradle 9.1.0 / built-in Kotlin 2.2.10 R8 optimization upgrade, and `androidx.activity:1.13.0` Android 15+ `EdgeToEdgeApi35` + theme-synced edge-to-edge on top of v1.13.0).
**v1.13.0 (63) is on the internal track since 2026-12-04** (Play edit `03494883788273464593`, bundle sha1 `d780e2bc9c2d2876ddc0c6bb859ad9f71f91aaa1`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; adds multi-plate 3MF plate picker, Auto-orient / lay flat solver, custom saved slicer presets in Advanced Settings, FileProvider G-code sharing on Preview & G-code shelf, AndroidKeyStore AES-256-GCM token encryption + backup/TLS rules, ViewModel/coroutine/OkHttp lifecycle fixes, Gradle 8.11/AGP 8.9/Kotlin 2.1/Compose BOM 2025.04 upgrade, automated JNI/DEX/16 KB ELF release guards, and androidTest smoke suite).
**v1.12.2 (62) went to production at 100 % on 2026-12-03** (Play edit `00509817589758205609`, `inAppUpdatePriority: 3` flexible; bundle sha1 `c5902d32cdb34e4a9a85eb2a7dad6592d777e556`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; fixes the v1.12.1 NaN-bounds STL crash in `PrintSetupScreen`/`preview_parse.cpp`/`MeshData`/`ModelTransform`, cloud camera `ON_RESUME` auth race, Moonraker `webrtc-camerastreamer` MJPEG/snapshot fallback, CC1 LAN WebSocket auto-reconnect + structured Ack handling, CC2 `1009`/`1010` error mapping & control retry stop, 3MF UTF-8 BOM parsing, ZIP model import extraction, and `SliceForegroundService` back-to-back cancel wait).
**v1.12.1 (61) went to production at 100 % on 2026-12-01** (Play edit `04576429223277992720`, `inAppUpdatePriority: 3` flexible; internal upload edit `02592490841189412895`, bundle sha1 `c49f35694322cea3adc2906bc2b9297378188f40`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; surfaces Scale, Rotate, Mirror, Move, and Face directly below the Print setup 3D preview with active transform badges and a labeled "Edit 3D" button, plus v1.12.0 model resizing and bed leveling).
**v1.12.0 (60) is on the internal track since 2026-12-01** (Play edit `10825845352202344987`, bundle sha1 `54369da999c786b90b7347f0a9a325c5fa8ddba9`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; adds uniform & per-axis model/part resizing with Fit to plate plus pre-print Bed leveling for Centauri Carbon 1 & 2, standalone COSMOS/Moonraker Level bed calibration, and live "Leveling bed…" status).
**v1.11.6 (59) went to production at 100 % on 2026-11-30** (Play edit `14009907584442401822`, `inAppUpdatePriority: 5` urgent; internal upload edit `11559352700179018431`, bundle sha1 `5e02566b4e5c20cda8387a57fa54b815ce67382e`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; fixes all 4 active v1.11.5 fatal crash classes + Scudo ANR — zero-regex `FastFloatParser` replacing `String.toFloatOrNull()` in `GcodePreviewParser`/3MF/STL/OBJ parsers and `GcodeThumbnail`, mutex-guarded `slice_jni.cpp` status callback + safe TBB JNI detach, and serialized `AgoraLifecycle` + `rtm-sdk-lite` for RTC/RTM).
**v1.11.5 (58) went to production at 100 % on 2026-11-28** (Play edit `01734480390430182220`, `inAppUpdatePriority: 5` urgent; internal upload edit `09604342293854866702`, bundle sha1 `3864198a80231eca7235160ff784910eaabe13d8`, ProGuard mapping + Play native symbols + Crashlytics NDK symbols uploaded; fixes all 3 Play Vitals native C++ SIGSEGV crashes — 3MF `load_bbs_3mf` null-reference deref in `_extract_project_embedded_presets_from_archive`, Qhull `qh_fprintf` link order causing `fprintf(NULL)`, and `ToolOrdering` flush-matrix/filament-map OOB — plus adds Firebase Crashlytics NDK and Google Play In-App Updates).
**v1.11.4 (57) is on the internal track since 2026-11-27** (Play edit `00739590347569927469`, bundle sha1 `f62bd869df024736ea57eb1839112030e9808648`, ProGuard mapping + native symbols uploaded; adds Elegoo / Nexprint email verification-code sign-in and persisted model-browser search history for the last 10 searches).
**v1.11.3 (56) went to production at 100 % on 2026-11-27** (Play edit `16666210659213987220`; internal upload edit `08958491886613260908`, bundle sha1 `239488eeeef5cb5f5ed8fc69cd467e1762bbf601`, ProGuard mapping + native symbols uploaded; fixes public GitHub #1 where Adhesion → None still generated an auto-brim, fixes Skirt adhesion loops & auto-brim suppression, clears per-object 3MF brim overrides when overriding adhesion, and fixes 3MF project import for `no_brim`/`auto_brim`).
**v1.11.2 (55) went to production at 100 % on 2026-11-27** (Play edit `16136559224094151341`, bundle sha1 `3253037bbd678e0c114060002c3d309d77cf089a`, ProGuard mapping + native symbols uploaded; one-tap Sign in with Google for MakerWorld via Chrome Custom Tabs + loopback ticket exchange, upgraded MakerWorld web sign-in bridge for Apple/Facebook/Google, and Sign in with Google in Nexprint's download sign-in dialog).
**v1.11.1 (54) went to production at 100 % on 2026-11-26** (production + en-US listing + 5 `2560×1440` tablet slides on `tenInchScreenshots` & `sevenInchScreenshots`: Play edit `01741459619850170829`; internal upload edit `15395737918513865419`, bundle sha1 `c2e6692e46e4d4662cb4fb11481802f2505f556e`, ProGuard mapping + native symbols uploaded; Material 3 adaptive tablet layouts across Home, Browse, Printer, Files, Print Setup, and Model Detail).
**en-US Play Store listing updated on 2026-11-26** (Play edit `03106610955606778026`; short description 72 chars + full description 2919 chars adding OpenCentauri COSMOS, Klipper/Moonraker, and mid-print Skip Part SEO).
**v1.11.0 (53) went to production at 100 % on 2026-11-26** (Play edit `12290804424531887166`, bundle sha1 `b4af80e7cb7f326e45e445484f51ba60c9869209`, ProGuard mapping + native symbols uploaded; OpenCentauri COSMOS / Klipper Moonraker LAN support, mid-print Skip Part with 2D build plate map, camera playback diagnostics, and Wi-Fi scanning spinner fix).
Published 2026-11-24 from Play edit `18093862744728633418` (en-US listing + 7 `phone_v1.10.2` promotional screenshots + `1024×500` feature graphic + v1.10.2 production 100%).
**v1.10.2 (49) went to production at 100 % on 2026-11-24** (Play edit `18093862744728633418`; internal upload edit `17281019097205255164`, bundle sha1 `3cd877681e1b6197278f4945b1fae46bc88ce2a3`, ProGuard mapping + native symbols uploaded).
**v1.10.1 (48) is on the internal track since 2026-11-24** (Play edit `07714278245451368962`, bundle sha1 `a80b3f487eecb7b9cd008c4e0d5b4a5a7be2fcfa`, ProGuard mapping + native symbols uploaded).
**v1.10.0 (47) is on the internal track since 2026-11-24** (Play edit `06110040950066223659`, bundle sha1 `fe5b261f0ced31dbbaeafbf422babf474e4c475d`, ProGuard mapping + native symbols uploaded).
**v1.9.13 (46) went to production at 100 % on 2026-11-23** (Play edit `13275814218166966505`; internal upload edit `09303183755892173428`, bundle sha1 `a6c4e1a3869813c4d1ab1739a587de68dd13656e`, ProGuard mapping + native symbols uploaded).
**v1.9.12 (45) is on the internal track since 2026-11-23** (Play edit `12094404409159502249`, bundle sha1 `ea084abd74074b2018a69e465a4350fc4f95020b`, ProGuard mapping + native symbols uploaded).
**v1.9.11 (44) is on the internal track since 2026-11-23** (Play edit `03715875132519618644`, bundle sha1 `0a1fadf3859e6e273292389758f2b8767cb483c3`, ProGuard mapping + native symbols uploaded).
**v1.9.10 (43) went to production at 100 % on 2026-11-22** (Play edit `17732108991673397774`; internal upload edit `14373001468196358516`, bundle sha1 `e61deeb95622a515dd91c2356246aae57830cc27`, ProGuard mapping + native symbols uploaded).
**v1.9.9 (42) went to production at 100 % on 2026-11-22** (Play edit `04999452179185381205`; internal upload edit `01648696905188893446`, internal publish edit `13562093267041175623`, bundle sha1 `20fe9b5c98f9b1cb214eb569afeffdc80fa18e77`, ProGuard mapping + native symbols uploaded).
**v1.9.8 (41) is on the internal track since 2026-11-22** (Play edit `12439253403719215867`, bundle sha1 `b0a0c17f1e61baa2a6c7afecd51a0ad5c59decb7`, ProGuard mapping + native symbols uploaded).
**v1.9.7 (40) is on the internal track since 2026-11-22** (Play edit `00964468449163369777`, bundle sha1 `6786fcf2c1df5bb84cb0dbbd99b8890e384f4e2b`, ProGuard mapping + native symbols uploaded).
**v1.9.6 (39) went to production at 100 % on 2026-11-14** (Play edit `10678779014496414016`);
production had been v1.9.5 (38) for a few hours, and internal matches at 39 (upload edit
`10814106495084609895`).
Earlier: **v1.9.5 (38) went to production at 100 % on 2026-11-14** (Play edit `02924853408639980845`);
production had been v1.8.3 (32) since 2026-10-21.
The first draft of this copy, edit `01915840855682935073`, expired before it could be submitted:
Play edits live about an hour, so an edit is built and committed in one sitting, not parked.
Screenshots: `store_listing/screenshots/phone_v1.10.2/` (7 promotional 1080×1920 phone slides built from live v1.10.2 Pixel 4a captures), `store_listing/screenshots/tablet_v1.11.1/` (5 promotional 2560×1440 16:9 tablet slides uploaded to both 7-inch and 10-inch tablet slots), plus `1024×500` `store_listing/feature_graphic.png`; demo video at `store_listing/videos/customize_multicolour_demo.mp4`; earlier sets live in `phone_v1.9.0/`, `phone_new/`, and `phone/`.

## App name
SlicePilot

## Short description
Customize, slice & print to Centauri Carbon, COSMOS & Klipper on Android

## Full description
SlicePilot brings a full desktop-class 3D slicer, MakerWorld parametric customizer, multi-colour AMS/Canvas printing, and OpenCentauri COSMOS / Klipper (Moonraker) control straight to your Android phone and tablet.

OPENCENTAURI COSMOS & KLIPPER (MOONRAKER) + SKIP PART
Control Centauri Carbon 1 & 2 printers running OpenCentauri COSMOS firmware — or any Klipper / Moonraker printer on your local Wi-Fi:
- Auto-discover Moonraker via mDNS or connect by IP/hostname (port 80 on COSMOS, port 7125 on standard Klipper, with optional API key)
- Mid-print Skip Part (Klipper exclude_object): SlicePilot automatically embeds object tags when slicing on-device and gives you a live 2D build plate map to cancel a failed or detached part without stopping the rest of the print
- Upload and start G-code in one tap, monitor real-time progress, stream uStreamer MJPEG live camera video, and control nozzle/bed temps, fans, and case LED

CLOUD & LOCAL LAN PRINTING FOR CENTAURI CARBON 1 & 2
Connect to your stock Elegoo Centauri Carbon 1 or Centauri Carbon 2 over Elegoo Cloud or local Wi-Fi: monitor live print progress, watch the live printer camera, control temperatures and fans, and send sliced G-code straight from your phone.

CUSTOMIZE PARAMETRIC MODELS IN-APP
Personalize MakerWorld parametric models — like custom name keychains, signs, and tags — without leaving the app:
- Edit text, sizes, and OpenSCAD options with an interactive inline 3D preview
- Browse 48+ curated fonts with quick-pick chips
- Pick filament colours with 20 one-tap swatches or custom RGB sliders
- Automatic multi-colour 3MF export ready for AMS/Canvas slicing

MULTI-COLOUR 3MF & AMS / CANVAS SUPPORT
- Colour 3D model preview for multi-colour 3MF projects
- Automatic spool matching against the filaments loaded in your Centauri Carbon 2 Canvas
- Smart, compact prime tower placement verified inside your build plate
- 3D-shaded layer-by-layer G-code preview with print time, filament weight, and length estimates

DOWNLOAD MODELS FROM 4 COMMUNITIES
Search and browse four 3D model communities right on your phone:
- MakerWorld
- Printables
- Thingiverse
- Nexprint
See what's popular today, filter customizable models, inspect photos and comments, and download straight into the slicer.

DESKTOP-CLASS ON-DEVICE SLICING ENGINE
- Full slicing engine running natively on your device — no PC required
- Fast native 3MF/STL parser with multi-part placement controls
- Supports (including multi-material support interfaces), brim/skirt/raft, seam, speed, and quality settings
- Background slicing with progress notifications
- Warm light and sleek dark themes
- Open STL/3MF files directly from your Files app

SlicePilot is an independent app. SlicePilot is not affiliated with, endorsed by, or sponsored by MakerWorld, Bambu Lab, Printables, Prusa Research, Thingiverse, Nexprint, OpenCentauri, or Elegoo. All trademarks belong to their respective owners.

## What's new (1.22.1)
• Anycubic Kobra 3 / S1 / X LAN mode fixed: discovery, camera, temperatures and printing, plus no false nozzle-heating warning
• Live slicing progress for meshes and multi-colour models instead of pausing at 5%
• Smarter prime tower: auto-shifts models, never overlaps them, and warns before slicing if it won't fit
• Fixed oversized prime towers on Elegoo Centauri Carbon / Carbon 2 profiles
• Scrollable filament chips

## What's new (1.22.0)
• Slicing engine upgraded to OrcaSlicer 2.5.4
• Added Bambu Lab H2C, H2D Pro, A2L and X2D printer profiles
• Sturdier square prime tower for multi-colour prints, kept inside the area both nozzles reach on dual-nozzle printers

## What's new (1.21.4)
• Added Sign in via browser for Printables, letting you sign in through your browser with email, 2FA, Apple, Google, or SSO just like MakerWorld

## What's new (1.21.3)
• Fixed MakerWorld customizer 400 errors when generating OpenSCAD designs
• Fixed multi-file MakerWorld templates downloading the wrong model and blank web editor screens
• Added a native parameter form with live 3D preview for Fusion (.f3d) customizable designs

## What's new (1.21.2)
• Pick the exact filament profile for each spool your printer reports (Rapid PETG, PETG HF, Silk PLA and more), in single- and multi-colour prints
• Bambu Cloud prints send the filaments they really use, with a .gcode.3mf export if the cloud refuses a job
• Removed the Replace button from the loaded model on Home

## What's new (1.21.1)
• Fixed Centauri Carbon 2 print speed mode snapping back to Balanced after switching speed
• Fixed Bambu Lab and Prusa profiles loading their printer-specific start, end, and filament-change G-code templates
• Added Bambu Lab Authorization Control detection with a LAN/cloud hint and cleaner cloud sign-in cards

## What's new (1.21.0)
• Added Bambu Lab Cloud: sign in to see your Bambu printers, follow live status, and print over the cloud
• Local Wi-Fi uploads now show real progress
• Fixed uploads to Klipper / OpenCentauri COSMOS and Centauri Carbon 1 printers looking stuck on large files

## What's new (1.20.0)
• Added LAN support for Bambu Lab, Creality OS, PrusaLink, FlashForge, Anycubic, OctoPrint, and Klipper/Moonraker printers
• Bundled OrcaSlicer profiles for Snapmaker U1, Bambu Lab, Creality, Prusa, FlashForge, Anycubic, Voron, Qidi, and Generic Klipper, plus a searchable Slicer profile picker
• Added custom nozzle & bed temperature controls and live print speed adjustments
• Fixed Snapmaker U1 / Klipper live cameras and added interactive MakerWorld CAPTCHA & 2FA sign-in

## What's new (1.19.2)
• Fixed missing filaments on Centauri Carbon 2 Canvas when a spool is actively loaded or printing, and kept Canvas trays intact during live status updates
• Fixed live status, camera, and controls on OpenCentauri patched Centauri Carbon 1 printers
• Added OpenCentauri COSMOS + CANVAS slicing support and live multi-colour lane syncing over Moonraker

## What's new (1.19.1)
• Fixed "too many clients" errors when starting local Wi-Fi prints on the Centauri Carbon 2: SlicePilot now shares one local connection for status, filament sync, and starting prints, and waits if a slot is clearing
• Fixed the print screen showing "Working…" next to a failed step instead of "Failed"

## What's new (1.19.0)
• Cleaner colour changes: a new Flush multiplier in Advanced settings → Colour changes purges more filament after each swap to help stop dark colours bleeding into light ones
• Edit how much is purged between any two colours, for example only black to white, in a per-colour grid that starts from the slicer's own values

## What's new (1.18.3)
• Printables works again for signed-in users: once your Prusa sign-in expired, browsing, search, model pages and comments all failed. The app now renews the sign-in by itself

## What's new (1.18.2)
• Selected parts now get a thin gold outline instead of turning solid gold, on single-colour and multi-colour models
• Opening Edit 3D no longer adds text to your model on its own; tap + Add or the model to place text

## What's new (1.18.1)
• Multi-colour G-code previews show each filament in its own colour again
• The selected part of a multi-colour model keeps its colours and gets a gold outline
• Parts and plates show the colours they print in, and the AMS filament map lists which plates use each colour

## What's new (1.18.0)
• Slice and save G-code without a printer: tap "Just slice it" when you open a model
• A quick first-launch question sets slicing up for the printer you own
• 3D text wraps onto curved surfaces and warns before slicing if it won't fit
• Signed in with Google? Reconnect to Elegoo Cloud in one tap when your session ends
• Centauri Carbon monitoring keeps reconnecting when the printer drops offline
• Fixed two rare slicing crashes

## What's new (1.17.0)
• 3D text now wraps onto curved surfaces like cups, cylinders and rounded parts instead of floating off them
• The Text tool warns when text runs past the edge of a face, curves too steeply, or an engraving is deeper than the wall
• Slicing asks first when text would visibly ruin the print, with a one-tap way back to fix it

## What's new (1.16.0)
• Printables downloads work again: Printables now requires a Prusa Account, so you can sign in with email and password or with Google right from the model page
• Your Printables sign-in stays active and renews itself, so downloads stop asking

## What's new (1.15.3)
• Fixed Elegoo Cloud sign-in logging users out of the Elegoo Matrix app by using a separate web session slot and Android MQTT client ID
• Added remote cloud session configuration for faster recovery if Elegoo updates cloud client settings
• Added a quick "Use Wi-Fi" tip in Connect for no-login Local Network printing
• Includes 3D Text Engraving & Embossing (free Early Access) and the new "What's new" dialog

## What's new (1.15.2)
• Fixed Elegoo Cloud sign-in logging users out of the Elegoo Matrix app by using a separate web session slot and Android MQTT client ID
• Added a quick "Use Wi-Fi" tip in Connect for no-login Local Network printing
• Includes 3D Text Engraving & Embossing (with free Early Access unlock) and the new "What's new" upgrade dialog

## What's new (1.15.1)
• New 3D Text Engraving & Embossing in Edit 3D (placed first, with all 6 tools visible at once — no scrolling)
• Carve or raise text on any face with 4 print-ready fonts, Size/Depth/Angle sliders, 1 mm nudging, and optional AMS filament colors
• Introducing SlicePilot Pro (Free Early Access): unlock 3D Text Engraving free with one tap — no card needed
• Added a version-aware "What's new" dialog highlighting recent updates from v1.12 onward

## What's new (1.15.0)
• New 3D Text Engraving & Embossing in Edit 3D: tap any surface on your model to carve or raise custom text right on your phone
• Includes 4 print-ready fonts (Sans Bold, Sans, Serif, Mono), Size/Depth/Angle sliders, 1 mm surface nudge arrows, multi-stamp support, and optional AMS filament color assignment for raised text
• Introducing SlicePilot Pro (Free Early Access): unlock 3D Text Engraving free during Early Access with one tap — no payment or card needed

## What's new (1.14.2)
• Fixed a crash when cancelling a slice while a large 3MF model is still loading
• Fixed 0.2 mm nozzle slicing failures when opening 3MF projects authored for a larger nozzle
• Improved Pause, Resume, and Stop print controls: disabled buttons while commands are in flight, prevented false "code 1010" errors after stopping, and added clearer offline printer messages

## What's new (1.14.1)
• Upgraded 3D G-code preview: Line Type & Speed heatmap modes, active-layer travel lines, 1-layer isolation, and chronological nozzle path scrubbing
• Pre-print G-code safety checks for build plate bounds, temperatures, and malformed coordinates
• Fixed Centauri Carbon 2 LAN monitor getting stuck on "Connecting" and MakerWorld Google sign-in transient "No network connection" errors
• Security hardening across WebView, app intents, logs, manifest, and analytics privacy

## What's new (1.14.0)
• Upgraded 3D G-code preview: Line Type & Speed heatmap modes, active-layer travel lines, 1-layer isolation, and chronological nozzle path scrubbing
• Pre-print G-code safety checks for build plate bounds, temperatures, and malformed coordinates
• Fixed Centauri Carbon 2 LAN monitor getting stuck on "Connecting" when reconnects overlap
• Security hardening across the MakerWorld WebView bridge, app intents, logs, manifest, and analytics privacy

## What's new (1.13.2)
• Multi-plate 3MF printing: pick plates on Print setup, zoom-fit each plate cleanly in 3D preview, and jump straight to the next plate in one tap after a print finishes
• Auto-orient (best flat base) in the 3D Face tool & custom saved slicer presets in Advanced settings
• Share sliced G-code directly from Preview and the Files → G-code shelf
• Upgraded Android 15+ edge-to-edge support, R8 optimization, and hardware-backed credential security

## What's new (1.13.1)
• Multi-plate 3MF printing: pick plates on Print setup, zoom-fit each plate cleanly in 3D preview, and jump straight to the next plate in one tap after a print finishes
• Auto-orient (best flat base) in the 3D Face tool & custom saved slicer presets in Advanced settings
• Share sliced G-code directly from Preview and the Files → G-code shelf
• Upgraded Android 15+ edge-to-edge support, R8 optimization, and hardware-backed credential security

## What's new (1.13.0)
• Multi-plate 3MF picker: switch build plates on Print setup and slice one plate at a time
• Auto-orient (best flat base): lay models or parts flat in one tap in the 3D Face tool
• Custom saved slicer presets: save and reuse print overrides in Advanced settings
• Share sliced G-code directly from G-code preview and the Files → G-code shelf
• Hardware-backed credential encryption, smarter camera detection, and stability improvements

## What's new (1.12.2)
• Fixed a crash when opening STL files with corrupted or non-finite coordinates
• Improved cloud camera startup after returning to the app and added snapshot/MJPEG fallback for Moonraker WebRTC webcams
• Added auto-reconnect for Centauri Carbon LAN monitoring and clearer feedback for printer busy/state errors
• Improved 3MF UTF-8 BOM parsing, ZIP model import, and back-to-back slicing stability

## What's new (1.12.1)
• Direct Scale, Rotate, Mirror, Move, and Face shortcuts right below the 3D preview on Print setup, plus a labeled "Edit 3D" button and live transform badges (e.g. "Scale · 150%")
• Resize models and individual 3MF parts uniformly or per-axis (X/Y/Z) with Fit to plate
• Pre-print Bed leveling toggle for Centauri Carbon 1 & 2, standalone Level bed for COSMOS / Moonraker, and live "Leveling bed…" status

## What's new (1.12.0)
• Resize models and individual 3MF parts uniformly or per-axis (X/Y/Z in mm or %) with aspect-ratio lock and one-tap Fit to plate
• Pre-print Bed leveling toggle on Print setup and G-code preview for Centauri Carbon 1 & 2 (Cloud and LAN)
• Standalone Level bed calibration in Printer controls for COSMOS / Moonraker printers
• Live "Leveling bed…" status in the Print monitor, Printer tab, and ongoing print notification

## What's new (1.11.6)
• Fixed native crashes and freezes when loading G-code previews and thumbnails on startup or in Files
• Faster, lower-memory G-code, 3MF, and STL parsing
• Fixed native slicing crash during multi-threaded tree support generation
• Fixed cloud camera crashes when starting or switching away from the printer camera stream

## What's new (1.11.5)
• Fixed crash when opening 3MF project files with embedded slicer presets
• Fixed crash when slicing flat or degenerate meshes during 3D hull generation
• Fixed crash during multi-filament wipe tower tool ordering
• Added Google Play In-App Updates so fixes reach you faster without interrupting prints
• Enabled native crash diagnostics for faster stability fixes

## What's new (1.11.4)
• Added email verification-code sign-in for Elegoo Cloud and Nexprint (send a 6-digit code to your email with a 60s resend countdown)
• Added persisted search history for model browsing (remembers your last 10 searches with instant suggestions, one-tap re-search, and quick remove/clear)

## What's new (1.11.3)
• Fixed Adhesion → None still generating an automatic brim on tall or narrow parts (now explicitly disables auto-brim and clears per-object 3MF brim overrides)
• Fixed Skirt adhesion not emitting skirt loops and prevented auto-brim from running alongside Skirt or Raft
• Fixed 3MF project import so files with no-brim or auto-brim aren't forced to brim

## What's new (1.11.2)
• Added one-tap Sign in with Google for MakerWorld (opens securely in your browser via Chrome Custom Tabs and returns straight to SlicePilot)
• Upgraded MakerWorld web sign-in so Google, Apple, and Facebook hand off to your browser cleanly instead of failing inside a WebView
• Added Sign in with Google directly inside the Nexprint download sign-in dialog

## What's new (1.11.1)
• Adaptive tablet layouts following Material 3 guidelines: leading NavigationRail with pinned Local model button, 3- and 4-column model feeds with 4:3 cards, and inline search & filters on wide screens
• Two-pane tablet workspaces for Print setup (3D build plate beside settings & Slice), Printer dashboard (live camera beside status & controls), and Model detail (gallery beside info & comments)
• 2-column Files shelves, adaptive Photos grid, and fixed dark-mode navigation label contrast

## What's new (1.11.0)
• Added OpenCentauri COSMOS & Klipper (Moonraker) LAN support: auto-discover via mDNS or connect by IP/hostname (port 80 or 7125, optional API key) to upload, monitor, control temps/fans/light, and stream MJPEG camera
• Mid-print Skip Part (Klipper exclude_object): automatically embeds object tags when slicing for COSMOS/Moonraker and adds a live 2D build plate map to cancel failed parts mid-print
• Improved LAN camera error diagnostics & retry UI, plus fixed Wi-Fi scanning spinner alignment

## What's new (1.10.5)
• Fixed supports, support interfaces, brim, and prime tower disappearing from the final G-code preview on large high-detail models (such as 500+ layer prints using adaptive LOD)
• Fixed vertical gaps in tree/normal support previews on medium-large prints while staying within memory limits
• Includes full-height adaptive LOD preview and 3D directional G-code shading

## What's new (1.10.4)
• Fixed G-code preview cutting off the upper half of large, high-detail models (like 500+ layer sculpted figurines): eliminated an odd-layer parser deadlock and added adaptive LOD with outer-wall preservation and segment coalescing so 100% of model height always renders smoothly within memory limits
• Includes v1.10.3's full 3D directional G-code shading, arc toolpath support, and dynamic layer-height rendering

## What's new (1.10.3)
• Fixed G-code preview rendering models flat after slicing: added true 3D directional shading with crisp contrast across top surfaces, curved walls, and layer cutaways
• Improved G-code parser for all layer-change and feature markers, dynamic layer heights/line widths, G2/G3 arc toolpaths, relative positioning, and centered framing without the start-gcode prime line
• Fixed layer slider state when opening a newly sliced preview

## What's new (1.10.2)
<!-- Production rollout (437 chars) covers 1.10.0–1.10.2 since production jumped from 1.9.13:
     • Multi-colour 3MF & AMS/Canvas support on Centauri Carbon 2: colour 3D preview, automatic spool matching, compact waste-chute prime tower strictly inside the build plate, and G-code preview
     • Customize MakerWorld parametric models (like name keychains) right in the app with inline 3D preview, 48+ font & colour pickers, and multi-colour AMS export
     • Fixed post-slice preview navigation, cloud re-auth, camera stability, and LAN uploads
-->
• Multi-colour 3MF & AMS/Canvas support on Centauri Carbon 2: colour 3D preview, automatic spool matching, compact waste-chute prime tower strictly inside the build plate, and G-code preview
• Customize MakerWorld parametric models (like name keychains) right in the app with inline 3D preview, 48+ font & colour pickers, and multi-colour AMS export
• Fixed post-slice preview navigation, cloud re-auth, camera stability, and LAN uploads

## What's new (1.10.1)
• Fixed slice completion sometimes staying on the slicing screen instead of opening the G-code preview & Print screen, and fixed tapping the "Slice complete" notification
• Multi-colour 3MF & AMS/Canvas support on Centauri Carbon 2 with smart prime tower placement inside the build plate
• Customize MakerWorld parametric models right in the app with inline 3D preview, font & colour pickers, and multi-colour AMS export

## What's new (1.10.0)
• Multi-colour 3MF & AMS/Canvas support on Centauri Carbon 2: colour 3D preview, automatic spool matching, multi-colour G-code preview, and smart prime tower placement inside the build plate
• Customize MakerWorld parametric models (like name keychains) right in the app with an inline 3D preview, font & colour pickers, and multi-colour AMS export
• Cloud re-auth, Agora camera, LAN upload, and stability fixes

## What's new (1.9.13)
<!-- Production rollout (471 chars) covers 1.9.11–1.9.13 since production jumped from 1.9.10:
     • Fixed slicing crash when selecting a different support material on Centauri Carbon 2 & Canvas
     • Improved single-nozzle multi-material supports: stays on the single-nozzle profile (no Y offset, proper flushing), defaults to Interface only to cut swaps & waste (with Full support + 0.00 mm Z distance options), and boosts purge for dissimilar materials like PLA/PETG
     • Fixed print notifications flipping to "Starting print…" and reappearing after dismissal when finished
-->
• Improved multi-material support slicing on Centauri Carbon 2 & Canvas: stays on the single-nozzle profile (no Y offset, proper flushing), defaults to Interface only to cut filament swaps & waste (with a Full support option and 0.00 mm Z distance), and boosts purge volume for dissimilar materials like PLA/PETG
• Includes the print-finished notification fix and dual-material support crash fix

## What's new (1.9.12)
• Fixed print notifications flipping to "Starting print…" and reappearing after dismissal when a print finishes
• Fixed slicing crash when selecting a different support material (dual-extruder / multi-spool supports on Centauri Carbon 2 & Canvas)

## What's new (1.9.11)
• Fixed slicing crash when selecting a different support material (dual-extruder / multi-spool supports on Centauri Carbon 2 & Canvas)
• Fixed filament colour list formatting and multi-spool preset/flush-matrix sizing so both different-material and same-material second-spool supports slice cleanly

## What's new (1.9.10)
• Print setup now opens immediately as soon as a model download finishes without pressing Back from Model detail or "See more"
• Fixed out-of-memory crashes during slicing, G-code preview, and remote model image loading (including huge 256 MB MakerWorld bitmaps)
• Fixed Android 15+ 6-hour foreground-service timeout crashes during long prints

## What's new (1.9.9)
<!-- Production rollout ships the 457-character summary below (Play caps notes at 500) covering 1.9.7–1.9.9 since production jumped from 1.9.6:
     • Streamlined Print setup: inline multi-part controls, quick Supports toggle, collapsible Advanced settings, and direct Slice
     • Archived G-code shelf in Files with per-slice thumbnails and model search source filters
     • Stabilized cloud & LAN Centauri Carbon 2 connections with auto-reconnect and reliable case light control
     • Fixed full-screen 3D preview bottom bar insets & Face/Rotate/Mirror/part selection, camera rotation insets, and dark-mode contrast
-->
• Full-screen 3D preview now renders directly in the main edge-to-edge window so the bottom control dock always clears the system navigation bar cleanly
• Fixed Face, Rotate, Mirror, and part selection updates on single-part and rotated models, prevented touches in dock gaps from orbiting the 3D view, and auto-scrolled the selected part into view

## What's new (1.9.8)
• Fixed the full-screen 3D preview tool dock and comments dialog sitting behind the bottom navigation bar on edge-to-edge Android 15/16 screens
• Includes all 1.9.7 updates: streamlined multi-part Print setup, collapsible Advanced settings, archived G-code shelf, stabilized cloud/LAN printer connections, and dark-mode contrast fixes

## What's new (1.9.7)
• Streamlined Print setup: multi-part controls in the 3D card, quick Supports toggle, collapsible Advanced settings, and direct Slice
• Archived G-code shelf in Files with per-slice thumbnails and model search source filter chips
• Stabilized cloud & LAN printer connections with automatic reconnect and reliable case light control
• Fixed full-screen camera rotation insets, dark-mode card titles, and cleaner background styling

## What's new (1.9.6)
• Sign in with Google: the Google login on your Elegoo account now works in the app, so you don't have to type a password
• When you sign in with Google, the ELEGOO Terms and Privacy Policy are confirmed in a dialog instead of leaving the button waiting for a tickbox
• Cloud sign-in failures now name the cause — wrong password, account not configured for this region, expired access token — instead of the server's raw message

## What's new (1.9.5)
<!-- The production rollout ships the 492-character variant below (Play caps notes at 500): a
     production user jumps straight from 1.8.3, so one note has to cover the whole 1.9 line.
     The text above/below is the internal-track wording for 1.9.5 alone.

     Everything since 1.8.3:
     • Home, Printer and Files are now separate tabs, one button style app-wide
     • Full-screen camera with pinch-zoom, a shutter and a photo gallery
     • Comments, photos and votes from MakerWorld, Printables, Thingiverse and Nexprint; in-app sign-in; pair a printer by PIN or QR
     • Multi-part 3MF: pick which pieces print, rotate or move one piece, re-arrange the set — preview and G-code now agree
     • Fixed camera and empty-G-code crashes; 16 KB native libraries for Android 16
-->
• Fixed: the G-code ignored the piece poses you set — a multi-part 3MF sliced wherever the file's author placed the pieces, ignoring rotations, moves and pieces you switched off
• Multi-part files now slice exactly the layout Print setup shows, and the preview matches it piece for piece

## What's new (1.9.4)
• Fixed: the slicing preview ignored the piece poses you set — a multi-part file snapped back to its own layout, and switched-off pieces reappeared, as soon as slicing started
• The slicing preview now matches Print setup and the G-code preview piece for piece, with the selected piece highlighted
• Skipped pieces now stay off the plate while slicing

## What's new (1.9.3)
• Fixed: "Model is larger than the build volume" ignored how the pieces are laid out, so a multi-part file that fits was refused
• Fixed: rotating, skipping or re-arranging a piece left the preview unchanged
• The full-screen viewer's rotate, mirror, move and face controls now act on the selected piece
• The selected piece is highlighted in the preview, and the move arrows follow the view
• Pieces are listed in a compact two-column grid with All / None actions

## What's new (1.9.2)
• Choose which pieces of a multi-part 3MF print — switch any piece off without editing the model
• Rotate a single piece 90°, or re-arrange the whole set on the plate
• Piece names come from the file; unnamed pieces are listed as Part 1, Part 2, …
• The preview draws every piece with its own pose, so what you see is what gets sliced

## What's new (1.9.1)
• Fixed: opening the full-screen camera preview could close the app
• Fixed: the model preview closing the app the same way when it moved between print setup and its full-screen viewer

## What's new (1.9.0)
<!-- What shipped, verbatim: Play caps release notes at 500 characters, so this replaced the
     longer list (the full changelog lives on the GitHub release:
     https://github.com/yemyatthu1990/slicepilot-android-public/releases/tag/v1.9.0). -->
• Home, Printer and Files are separate tabs now, with one button style app-wide
• Full-screen camera: pinch-zoom live view, a shutter, and a photo gallery
• Comments from all four model sites, with their photos and votes
• Sign in to MakerWorld or Nexprint in-app, Bambu Lab code step included
• Fixed: MakerWorld files with no download link, preview/slicer pose mismatch, empty G-code crash

## What's new (1.6.2)
- Search and download models from MakerWorld, Printables, Thingiverse and Nexprint, right inside the app
- Download progress banner so you always know what is downloading
- Much faster previews: huge 3MF models load in seconds with progress and time-left estimates
- Faster slicing: fast 3MF load path, quicker tree supports and brim
- Cancel stops slicing immediately; confirm dialog prevents accidental cancels
- Cloud print to the Centauri Carbon 2
- Light and dark themes, bottom buttons no longer hidden behind the gesture bar
- Crash fixes: seam dropdown, large model preview uploads

## Localized screenshot set (en-US, de-DE, fr-FR, es-ES, it-IT, ru-RU) — 2026-12-22
Built by `store_listing/build_localized_screenshots.py` into `screenshots/localized/android-phone/<play-locale>/`
and `screenshots/localized/iphone-69/<asc-locale>/`. Android raws (`screenshots/phone_raw/<locale>/`) are
emulator captures (`pixel7_api36`, 1080×2400, demo Centauri Carbon 2) pasted into the v1.10.2 bezels; iOS raws
(`ios_screenshots/localized/<locale>/`) are x86Sim iPhone 17 Pro Max captures. Both use the demo printer, with
the camera frame taken from the English real-printer iOS shot. The MakerWorld customizer slides were dropped:

1. `01_edit3d_text.png` — Edit 3D: "BASIL" embossed on the hexagon planter
2. `02_gcode_archive.png` — Files → G-code archive
3. `03_multicolour_ams.png` … 7. `07_themes.png` — as in v1.10.2

## Screenshot set (7) — v1.10.2
Built from live v1.10.2 captures on the wired Pixel 4a (1080×2340, demo Centauri Carbon 2 with 4 loaded AMS spools, MakerWorld #3049453 parametric keychain) and framed into `1080×1920` promotional slides + a `1024×500` feature graphic (`store_listing/feature_graphic.png`), uploaded in Play edit `18093862744728633418`:

1. `01_customize_3d.png` — MakerWorld parametric keychain customizer with live inline 3D preview & font chips (`Fredoka`, `Alex`)
2. `02_colour_picker.png` — One-tap 20-swatch filament colour picker & RGB sliders
3. `03_multicolour_ams.png` — Multi-colour 3MF Print setup with automatic Centauri Carbon 2 AMS/Canvas spool mapping
4. `04_gcode_preview.png` — Multi-colour G-code preview showing the compact prime tower cleanly inside the build plate + layer slider & estimates
5. `05_discover_models.png` — Browse 4 model communities (MakerWorld, Printables, Thingiverse, Nexprint)
6. `06_printer_control.png` — Live Centauri Carbon 2 printer dashboard, live camera, temperatures, fans, and loaded spools
7. `07_themes.png` — Warm light & sleek dark themes side by side

## Screenshot set (max 8) — v1.9.0
Shot on the wired Pixel 4a (1080×2340) off the v1.9.0 debug build, so the two themes and all
three tabs are covered. The real printer was off the network, so frame 5 uses the app's own
demo printer (`demo@demo.com` sign-in → simulated Centauri Carbon 2) instead of an empty
discovery screen; frame 6 is still the honest empty Files tab, and a pairing-sheet frame was
dropped because the sheet renders in its peek state and clipped its own Connect button.

1. `01_home_light` — Home: search, "Popular on MakerWorld" feed, Local model
2. `02_makerworld_grid_light` — MakerWorld source grid
3. `03_model_detail_light` — photos, author, downloads/likes, description, Download & slice
4. `04_makerworld_signin_light` — the MakerWorld (Bambu Lab) sign-in sheet
5. `05_printer_demo_light` — Printer tab on the demo printer: status, temps, filament,
   live camera, controls
6. `06_files_light` — Files tab, Models/Photos with the empty state
7. `07_home_dark` — Home in dark theme
8. `08_nexprint_search_dark` — Nexprint search results in dark theme

## Category
Tools

## Contact
Email: thu.yemyat@gmail.com
Website: http://yemyat.world/apps/slicepilot/privacy.html
Privacy policy: http://yemyat.world/apps/slicepilot/privacy.html

## Data safety draft
Collected:
- Firebase Analytics usage events
- Firebase Crashlytics crash reports
- Cloud sign-in session tokens and basic account information when signed in

Encryption:
- Data is transmitted over HTTPS/TLS where applicable.

Sharing:
- Firebase may process analytics and crash data.
- Cloud sign-in and printer services may process account/session data.

Account deletion:
- Users can sign out in-app, or request deletion by emailing thu.yemyat@gmail.com.
