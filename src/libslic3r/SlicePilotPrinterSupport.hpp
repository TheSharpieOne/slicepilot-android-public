#ifndef slic3r_SlicePilotPrinterSupport_hpp_
#define slic3r_SlicePilotPrinterSupport_hpp_

// SlicePilot helpers shared by the Android JNI and iOS engine wrappers.

#include <algorithm>
#include <cmath>
#include <set>
#include <string>
#include <vector>

#include "BoundingBox.hpp"
#include "GCode/WipeTowerEstimate.hpp"
#include "Model.hpp"
#include "Polygon.hpp"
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

struct SlicePilotTowerExtents {
    double min_x = 0.0;
    double min_y = 0.0;
    double max_x = 35.0;
    double max_y = 45.0;
    double brim  = 5.0;
};

// Pre-slice wipe-tower footprint in tower-local mm using Orca's real estimator
// (active filament count, SEMM flush matrix, rib walls/diagonal extension, Type 2 cone base,
// and height-based auto brim) instead of a fixed single-colour depth cap.
inline SlicePilotTowerExtents slicepilot_estimate_wipe_tower_extents(const DynamicPrintConfig &config,
                                                                      const Model              &model,
                                                                      double                    max_object_height,
                                                                      double                    fallback_width)
{
    SlicePilotTowerExtents ext;
    ext.max_x = fallback_width;

    const auto *diam = config.option<ConfigOptionFloats>("filament_diameter");
    const size_t n_slots = (diam && !diam->values.empty()) ? diam->values.size() : 1;

    std::set<unsigned int> slot_set;
    bool has_painted = false;
    for (const ModelObject *obj : model.objects) {
        for (const ModelVolume *vol : obj->volumes) {
            if (!vol->is_model_part())
                continue;
            if (vol->is_mm_painted())
                has_painted = true;
            const int eid = vol->extruder_id();
            if (eid > 0 && static_cast<size_t>(eid - 1) < n_slots)
                slot_set.insert(static_cast<unsigned int>(eid - 1));
        }
    }
    // Painted 3MFs can assign colours on triangles while keeping one volume extruder id.
    std::vector<unsigned int> filament_ids;
    if (has_painted || slot_set.size() < 2) {
        filament_ids.reserve(n_slots);
        for (unsigned int i = 0; i < static_cast<unsigned int>(n_slots); ++i)
            filament_ids.push_back(i);
    } else {
        filament_ids.assign(slot_set.begin(), slot_set.end());
    }

    double layer_height = 0.2;
    if (const auto *lh = config.option<ConfigOptionFloat>("layer_height"); lh && lh->value > EPSILON)
        layer_height = lh->value;

    const WipeTowerType tower_type = resolve_wipe_tower_type(config);
    const WipeTowerFootprint fp = estimate_wipe_tower_footprint(config, tower_type, filament_ids, layer_height,
                                                                std::max(0.0, max_object_height));

    const double body_w = std::max(fallback_width, fp.width);
    const double body_d = std::max(38.0, fp.depth);
    ext.brim = std::max(3.0, fp.brim_width > 0.0 ? fp.brim_width : 5.0);

    const Polygon outline = estimate_wipe_tower_first_layer_outline(config, tower_type, body_w, body_d,
                                                                    std::max(0.0, max_object_height));
    if (!outline.points.empty()) {
        const BoundingBox bb = get_extents(outline);
        ext.min_x = std::min(0.0, unscale<double>(bb.min.x()));
        ext.min_y = std::min(0.0, unscale<double>(bb.min.y()));
        ext.max_x = std::max(body_w, unscale<double>(bb.max.x()));
        ext.max_y = std::max(body_d, unscale<double>(bb.max.y()));
    } else {
        ext.max_x = body_w;
        ext.max_y = body_d;
    }
    return ext;
}

} // namespace Slic3r

#endif
