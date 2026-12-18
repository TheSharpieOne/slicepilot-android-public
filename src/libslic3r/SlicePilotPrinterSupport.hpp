#ifndef slic3r_SlicePilotPrinterSupport_hpp_
#define slic3r_SlicePilotPrinterSupport_hpp_

// SlicePilot policy, shared by the Android JNI and iOS engine wrappers: printers whose bundled
// machine G-code templates use placeholders this engine does not provide yet. Bambu's nozzle-changer
// era templates (H2D / H2D Pro / H2C / X2D / A2L, plus H2S and P2S) reference current/next nozzle
// ids, nozzle_diameter_at_nozzle_id, hotend heating rates, wipe-tower centre, cooling_filter_enabled
// and similar values added to OrcaSlicer after the engine snapshot. Without them the G-code either
// fails to expand or comes out wrong, so slicing is refused with a clear reason instead.

#include <array>
#include <string>

#include "PresetBundle.hpp"
#include "PrintConfig.hpp"

namespace Slic3r {

// Empty when the printer can be sliced; otherwise a user-facing reason.
inline std::string slicepilot_unsupported_printer_reason(const DynamicPrintConfig &printer_config)
{
    static const std::array<const char *, 7> unsupported = {
        "Bambu Lab H2D", "Bambu Lab H2D Pro", "Bambu Lab H2C", "Bambu Lab H2S",
        "Bambu Lab P2S", "Bambu Lab X2D",     "Bambu Lab A2L",
    };
    const auto *model = printer_config.option<ConfigOptionString>("printer_model");
    if (model == nullptr)
        return {};
    for (const char *name : unsupported)
        if (model->value == name)
            return model->value + " can't be sliced in SlicePilot yet: its G-code needs a newer slicing engine. "
                                  "Slice it in Bambu Studio or OrcaSlicer for now.";
    return {};
}

// Bambu Studio / OrcaSlicer set Print::is_BBL_printer() from PresetBundle::is_bbl_vendor() before
// every slice: true when the printer model belongs to the BBL vendor. It gates Bambu-specific G-code
// (Bambu's own wipe tower instead of the generic one, timelapse insertion, filament grouping on dual
// nozzles). Same lookup here, but on the config being sliced so the raw-config entry point is covered.
inline bool slicepilot_is_bbl_printer(const PresetBundle *bundle, const DynamicPrintConfig &config)
{
    const auto *model = config.option<ConfigOptionString>("printer_model");
    if (bundle == nullptr || model == nullptr || model->value.empty())
        return false;
    const auto vendor = bundle->vendors.find("BBL");
    if (vendor == bundle->vendors.end())
        return false;
    for (const auto &m : vendor->second.models)
        if (m.name == model->value)
            return true;
    return false;
}

} // namespace Slic3r

#endif
