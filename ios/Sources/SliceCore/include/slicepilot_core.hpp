// SlicePilot iOS — C++ boundary of the app (Phase 2 of ios/PORTING.md).
//
// This header is the iOS counterpart of `android/app/src/main/java/world/yemyat/slicepilot/NativeLib.kt`,
// backed by `core/src/slice_engine.cpp` compiled into `libslice_core_ios.a`.

#pragma once

#include <string>
#include <vector>

namespace slicepilot {

/// Progress callback for a running slice: `step` is the libslic3r stage index, `text` its
/// name, `percent` 0..100. Backed by `NativeLib.SliceCallback` on Android.
using SliceProgressFn = void (*)(int step, const char *text, int percent, void *context);

/// Streaming STL/3MF preview mesh returned by `parsePreview`.
struct PreviewMeshResult {
    bool ok = false;
    std::string error;
    std::vector<float> positions;
    std::vector<float> normals;
    std::vector<int> indices;
    std::vector<float> bbox;         // 6 floats: minX, minY, minZ, maxX, maxY, maxZ
    std::vector<float> partRows;     // 10 floats per part (MeshPart.rowFloats)
    std::vector<std::string> partNames;
    std::vector<int> triExt;         // 1-based extruder per triangle (optional)
};

/// Preview mesh of one text stamp (text-local mm) and its surface fit, returned by
/// `buildTextPreview`. Backed by `NativeLib.nativeBuildTextMesh` on Android.
struct TextPreviewResult {
    bool ok = false;
    std::string error;
    std::vector<float> positions;
    std::vector<float> normals;
    std::vector<int> indices;
    std::vector<float> bbox;         // 6 floats: minX, minY, minZ, maxX, maxY, maxZ
    std::vector<float> fit;          // 6 floats (TextFitReport::to_array); empty when not placed
};

/// True once the linked native engine has been initialized with bundled profiles.
bool isLoaded();

// --- lifecycle ---------------------------------------------------------------

bool initialize(const std::string &dataDir, const std::string &resDir);

std::string version();
std::string lastError();

// --- presets (JSON string arrays) --------------------------------------------

std::string printersJson();
std::string filamentsJson();
std::string processesJson();
std::string compatiblePrintersJson();
std::string compatibleProcessesJson();
std::string compatibleFilamentsJson();

bool selectPrinter(const std::string &printerName);
bool selectProcess(const std::string &processName);

// --- model inspection & streaming preview ------------------------------------

std::string inspectModel(const std::string &modelPath);
PreviewMeshResult parsePreview(const std::string &modelPath, int targetTris);

// --- slicing -----------------------------------------------------------------

bool slice(const std::string &modelPath,
           const std::string &iniConfig,
           const std::string &outPath,
           SliceProgressFn onProgress,
           void *context);

bool sliceWithPreset(const std::string &modelPath,
                     const std::string &printerName,
                     const std::string &filamentName,
                     const std::string &processName,
                     const std::string &outPath,
                     SliceProgressFn onProgress,
                     void *context);

bool sliceWithOverrides(const std::string &modelPath,
                        const std::string &printerName,
                        const std::string &filamentName,
                        const std::string &processName,
                        const std::string &overridesIni,
                        const std::string &supportFilamentName,
                        const std::string &outPath,
                        SliceProgressFn onProgress,
                        void *context);

/// Multi-filament slice (`NativeLib.nativeSliceWithOverrides` on Android): one filament preset
/// per model colour (newline-separated), and `multiColour` for an AMS/Canvas colour print.
bool sliceWithFilamentList(const std::string &modelPath,
                           const std::string &printerName,
                           const std::string &filamentNamesNl,
                           const std::string &processName,
                           const std::string &overridesIni,
                           bool multiColour,
                           const std::string &outPath,
                           SliceProgressFn onProgress,
                           void *context);

/// Flush volumes (mm³) a slice would use for these filaments and colours before user edits
/// (`NativeLib.nativeComputeFlushMatrix` on Android): row-major n x n, row = from, column = to,
/// first nozzle. Filament presets and `#RRGGBB` colours are newline-separated; empty on failure.
std::vector<float> computeFlushMatrix(const std::string &printerName,
                                      const std::string &filamentNamesNl,
                                      const std::string &coloursNl);

/// Lightweight pre-slice estimate of whether the prime tower fits beside the placed model
/// (no 3MF reload). Returns 5 floats: `[status (0=ok, 1=will_shift, 2=no_room), shiftDx,
/// shiftDy, towerW, towerD]`; empty on preset failure.
std::vector<float> checkPrimeTowerFit(const std::string &printerName,
                                      const std::string &filamentNamesNl,
                                      const std::string &processName,
                                      const std::string &overridesIni,
                                      bool multiColour,
                                      float modelW,
                                      float modelD,
                                      float modelH,
                                      float modelOffsetX,
                                      float modelOffsetY,
                                      bool allowModelShift);

void cancel();
bool isRunning();

// --- placement ---------------------------------------------------------------

void setModelTransform(float rotX,
                       float rotY,
                       float rotZ,
                       bool mirrorX,
                       bool mirrorY,
                       bool mirrorZ,
                       float offsetX,
                       float offsetY);

void setModelTransformWithScale(float rotX,
                                float rotY,
                                float rotZ,
                                bool mirrorX,
                                bool mirrorY,
                                bool mirrorZ,
                                float offsetX,
                                float offsetY,
                                float scaleX,
                                float scaleY,
                                float scaleZ);

void setPartPoses(const float *poses, int rowCount);
void setPartPosesWithScale(const float *poses, int rowCount);
/// Whether the next slice may slide the whole model aside for the prime tower
/// (`nativeSetAllowModelShift`): true only for a layout nobody placed by hand.
void setAllowModelShift(bool allow);

// --- text engraving / embossing ----------------------------------------------

/// Drop every text stamp the next slice would attach (`nativeSetTextModifiers(null, ...)`).
void clearTextModifiers();

/// Append one stamp for the next slice. `matrix16` is the column-major text-local -> centered
/// object matrix (`TextStamp.localCenteredMatrix`). Returns false when it was not accepted
/// (empty text/font, or the 64-stamp limit).
bool addTextModifier(int partIndex,
                     const std::string &text,
                     const std::string &fontPath,
                     float sizeMm,
                     float depthMm,
                     bool engrave,
                     int extruder,
                     const float *matrix16);

/// The model mesh preview stamps are wrapped onto (`nativeSetTextSurface`); null clears it.
void setTextSurface(const float *positions, int positionCount, const int *indices, int indexCount);

/// `nativeBuildTextMesh`: when `localMatrix16` is non-null the text is wrapped onto the surface
/// set by `setTextSurface` (triangle index range [indexOffset, indexOffset + indexCount),
/// indexCount < 0 = whole mesh) and `fit` is filled.
TextPreviewResult buildTextPreview(const std::string &text,
                                   const std::string &fontPath,
                                   float sizeMm,
                                   float depthMm,
                                   bool engrave,
                                   const float *localMatrix16,
                                   float pivotX,
                                   float pivotY,
                                   float pivotZ,
                                   int indexOffset,
                                   int indexCount);

}  // namespace slicepilot
