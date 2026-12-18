#ifndef slic3r_SlicePilotPrinterSupport_hpp_
#define slic3r_SlicePilotPrinterSupport_hpp_

// SlicePilot helpers shared by the Android JNI and iOS engine wrappers.

#include <algorithm>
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

// Shrinks bed bounds to the area every extruder can reach (Print::get_extruder_shared_printable_polygon):
// on an H2D the left nozzle covers x 0..325 and the right 25..350, and since Orca 2.5 a prime tower
// outside the shared area fails the slice. Single-extruder printers keep the full bed.
inline void slicepilot_clamp_to_shared_printable_area(const DynamicPrintConfig &config, double &min_x, double &min_y,
                                                      double &max_x, double &max_y)
{
    const auto *nozzles = config.option<ConfigOptionFloats>("nozzle_diameter");
    const auto *areas   = config.option<ConfigOptionPointsGroups>("extruder_printable_area");
    if (nozzles == nullptr || nozzles->values.size() < 2 || areas == nullptr || areas->values.empty())
        return;
    for (const Vec2ds &area : areas->values) {
        if (area.size() < 3)
            return;
    }
    for (const Vec2ds &area : areas->values) {
        double ax0 = area.front().x(), ay0 = area.front().y(), ax1 = ax0, ay1 = ay0;
        for (const Vec2d &pt : area) {
            ax0 = std::min(ax0, pt.x()); ay0 = std::min(ay0, pt.y());
            ax1 = std::max(ax1, pt.x()); ay1 = std::max(ay1, pt.y());
        }
        min_x = std::max(min_x, ax0); min_y = std::max(min_y, ay0);
        max_x = std::min(max_x, ax1); max_y = std::min(max_y, ay1);
    }
}

} // namespace Slic3r

#endif
