#ifndef slic3r_SlicePilotPrinterSupport_hpp_
#define slic3r_SlicePilotPrinterSupport_hpp_

// SlicePilot helpers shared by the Android JNI and iOS engine wrappers.

#include <string>

#include "PresetBundle.hpp"
#include "PrintConfig.hpp"

namespace Slic3r {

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
