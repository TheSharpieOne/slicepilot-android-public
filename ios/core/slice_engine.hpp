// SlicePilot — platform-neutral C++ engine façade (Phase 2 of ios/PORTING.md).
//
// Shared entry point over core/libslic3r and core/jni/preview_parse.cpp with zero JNI or
// Android-specific dependencies. Used directly by the iOS SwiftPM target (SliceCore ->
// libslice_core_ios.a) and designed to match the exact behaviour of core/jni/slice_jni.cpp.

#pragma once

#include <string>
#include <vector>

namespace slicepilot {

using SliceProgressFn = void (*)(int step, const char *text, int percent, void *context);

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

// Flat-shaded preview mesh of one text stamp in text-local mm, plus how well it fits the surface
// under it (`nativeBuildTextMesh` in core/jni/slice_jni.cpp).
struct TextPreviewResult {
    bool ok = false;
    std::string error;
    std::vector<float> positions;
    std::vector<float> normals;
    std::vector<int> indices;
    std::vector<float> bbox;         // 6 floats: minX, minY, minZ, maxX, maxY, maxZ
    std::vector<float> fit;          // 6 floats (TextFitReport::to_array); empty when not placed
};

bool isLoaded();

bool initialize(const std::string &dataDir, const std::string &resDir);

std::string version();
std::string lastError();

std::string printersJson();
std::string filamentsJson();
std::string processesJson();
std::string compatiblePrintersJson();
std::string compatibleProcessesJson();
std::string compatibleFilamentsJson();

bool selectPrinter(const std::string &printerName);
bool selectProcess(const std::string &processName);

std::string inspectModel(const std::string &modelPath);

PreviewMeshResult parsePreview(const std::string &modelPath, int targetTris);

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

void setModelTransform(float rotX,
                       float rotY,
                       float rotZ,
                       bool mirrorX,
                       bool mirrorY,
                       bool mirrorZ,
                       float offsetX,
                       float offsetY);

void setPartPoses(const float *poses, int rowCount);
void setPartPosesWithScale(const float *poses, int rowCount);
/// Whether the next slice may slide the whole model aside for the prime tower
/// (`nativeSetAllowModelShift`): true only for a layout nobody placed by hand.
void setAllowModelShift(bool allow);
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

// Text engraving / embossing (`nativeSetTextModifiers`, `nativeSetTextSurface`,
// `nativeBuildTextMesh` in core/jni/slice_jni.cpp). The JNI call takes parallel arrays; here the
// list is rebuilt with clearTextModifiers() followed by one addTextModifier() per stamp.
void clearTextModifiers();
bool addTextModifier(int partIndex,
                     const std::string &text,
                     const std::string &fontPath,
                     float sizeMm,
                     float depthMm,
                     bool engrave,
                     int extruder,
                     const float *matrix16);
void setTextSurface(const float *positions, int positionCount, const int *indices, int indexCount);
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
