#ifndef slic3r_SlicePilotPrinterSupport_hpp_
#define slic3r_SlicePilotPrinterSupport_hpp_

// SlicePilot helpers shared by the Android JNI and iOS engine wrappers.

#include <algorithm>
#include <cfloat>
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

// Core estimator taking explicit active filament indices (shared by pre-slice fit warning
// and post-load placement).
inline SlicePilotTowerExtents slicepilot_estimate_wipe_tower_extents(const DynamicPrintConfig        &config,
                                                                      const std::vector<unsigned int> &filament_ids,
                                                                      double                           max_object_height,
                                                                      double                           fallback_width)
{
    SlicePilotTowerExtents ext;
    ext.max_x = fallback_width;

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

// Pre-slice wipe-tower footprint in tower-local mm using Orca's real estimator
// (active filament count, SEMM flush matrix, rib walls/diagonal extension, Type 2 cone base,
// and height-based auto brim) instead of a fixed single-colour depth cap.
inline SlicePilotTowerExtents slicepilot_estimate_wipe_tower_extents(const DynamicPrintConfig &config,
                                                                      const Model              &model,
                                                                      double                    max_object_height,
                                                                      double                    fallback_width)
{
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

    return slicepilot_estimate_wipe_tower_extents(config, filament_ids, max_object_height, fallback_width);
}

struct SlicePilotRect2 {
    double min_x = 0.0;
    double min_y = 0.0;
    double max_x = 0.0;
    double max_y = 0.0;
    double overlap_area(const SlicePilotRect2 &o) const
    {
        const double ox = std::max(0.0, std::min(max_x, o.max_x) - std::max(min_x, o.min_x));
        const double oy = std::max(0.0, std::min(max_y, o.max_y) - std::max(min_y, o.min_y));
        return ox * oy;
    }
};

struct SlicePilotTowerShiftPlan {
    bool   found   = false;
    double model_dx = 0.0;
    double model_dy = 0.0;
    double tower_x  = 0.0;
    double tower_y  = 0.0;
};

// Finds the smallest rigid (dx, dy) shift for the model group so the estimated prime tower
// fits strictly inside the shared printable area, clear of bed exclusion zones and the model.
// Preserves relative multi-part layout, orientation, and Z=0.
inline SlicePilotTowerShiftPlan slicepilot_find_shift_for_prime_tower(
    double                              bed_min_x,
    double                              bed_min_y,
    double                              bed_max_x,
    double                              bed_max_y,
    const SlicePilotTowerExtents       &ext,
    const SlicePilotRect2              &model_bb,
    const std::vector<SlicePilotRect2> &exclude_rects,
    double                              gap = 6.0)
{
    SlicePilotTowerShiftPlan best;
    double best_dist2 = DBL_MAX;

    const double tx0 = ext.min_x - ext.brim;
    const double tx1 = ext.max_x + ext.brim;
    const double ty0 = ext.min_y - ext.brim;
    const double ty1 = ext.max_y + ext.brim;

    auto overlaps_any = [](const SlicePilotRect2 &r, const std::vector<SlicePilotRect2> &rects) {
        for (const SlicePilotRect2 &e : rects)
            if (r.overlap_area(e) > 0.0)
                return true;
        return false;
    };

    const double margins[][2] = {{4.0, 4.0}, {1.0, 0.0}};
    for (const auto &m : margins) {
        const double tower_edge = m[0];
        const double model_edge = m[1];

        const double t_min_x = bed_min_x + tower_edge - tx0;
        const double t_max_x = bed_max_x - tower_edge - tx1;
        const double t_min_y = bed_min_y + tower_edge - ty0;
        const double t_max_y = bed_max_y - tower_edge - ty1;
        if (t_min_x > t_max_x || t_min_y > t_max_y)
            continue;

        const double t_mid_x = (t_min_x + t_max_x) * 0.5;
        const double t_mid_y = (t_min_y + t_max_y) * 0.5;

        const double m_dx_min = (bed_min_x + model_edge) - model_bb.min_x;
        const double m_dx_max = (bed_max_x - model_edge) - model_bb.max_x;
        const double m_dy_min = (bed_min_y + model_edge) - model_bb.min_y;
        const double m_dy_max = (bed_max_y - model_edge) - model_bb.max_y;
        if (m_dx_min > m_dx_max || m_dy_min > m_dy_max)
            continue;

        auto consider = [&](double dx, double dy, double tx, double ty) {
            if (dx < m_dx_min - 1e-6 || dx > m_dx_max + 1e-6) return;
            if (dy < m_dy_min - 1e-6 || dy > m_dy_max + 1e-6) return;
            if (tx < t_min_x - 1e-6 || tx > t_max_x + 1e-6) return;
            if (ty < t_min_y - 1e-6 || ty > t_max_y + 1e-6) return;
            const SlicePilotRect2 mrect{model_bb.min_x + dx, model_bb.min_y + dy,
                                        model_bb.max_x + dx, model_bb.max_y + dy};
            const SlicePilotRect2 mrect_gap{mrect.min_x - gap, mrect.min_y - gap,
                                            mrect.max_x + gap, mrect.max_y + gap};
            const SlicePilotRect2 trect{tx + tx0, ty + ty0, tx + tx1, ty + ty1};
            if (trect.overlap_area(mrect_gap) > 0.0) return;
            if (overlaps_any(trect, exclude_rects)) return;
            if (overlaps_any(mrect, exclude_rects)) return;
            const double dist2 = dx * dx + dy * dy;
            if (!best.found || dist2 + 1e-6 < best_dist2) {
                best = {true, dx, dy, tx, ty};
                best_dist2 = dist2;
            }
        };

        const double ys[] = {t_max_y, t_min_y, t_mid_y};
        const double xs[] = {t_max_x, t_min_x, t_mid_x};

        // 1D shifts along X or Y (smallest move to clear the tower).
        for (double ty : ys) {
            const double dx_left  = std::min(0.0, (t_max_x + tx0) - gap - model_bb.max_x);
            const double dx_right = std::max(0.0, (t_min_x + tx1) + gap - model_bb.min_x);
            consider(dx_left,  0.0, t_max_x, ty);
            consider(dx_right, 0.0, t_min_x, ty);
        }
        for (double tx : xs) {
            const double dy_front = std::min(0.0, (t_max_y + ty0) - gap - model_bb.max_y);
            const double dy_back  = std::max(0.0, (t_min_y + ty1) + gap - model_bb.min_y);
            consider(0.0, dy_front, tx, t_max_y);
            consider(0.0, dy_back,  tx, t_min_y);
        }

        // Opposite-corner shifts when a single-axis shift still clips an edge or exclusion zone.
        if (!best.found) {
            consider(std::min(0.0, (t_max_x + tx0) - gap - model_bb.max_x),
                     std::min(0.0, (t_max_y + ty0) - gap - model_bb.max_y),
                     t_max_x, t_max_y);
            consider(std::max(0.0, (t_min_x + tx1) + gap - model_bb.min_x),
                     std::min(0.0, (t_max_y + ty0) - gap - model_bb.max_y),
                     t_min_x, t_max_y);
            consider(std::min(0.0, (t_max_x + tx0) - gap - model_bb.max_x),
                     std::max(0.0, (t_min_y + ty1) + gap - model_bb.min_y),
                     t_max_x, t_min_y);
            consider(std::max(0.0, (t_min_x + tx1) + gap - model_bb.min_x),
                     std::max(0.0, (t_min_y + ty1) + gap - model_bb.min_y),
                     t_min_x, t_min_y);
        }

        if (best.found)
            return best;
    }

    return best;
}

enum class SlicePilotTowerFitStatus : int {
    Ok        = 0,  // fits as-is (or tower disabled / single filament)
    WillShift = 1,  // fits after auto-shifting model by (shift_dx, shift_dy)
    NoRoom    = 2,  // estimated tower overlaps model or exclusion zone even after auto-shift
};

struct SlicePilotTowerFitResult {
    SlicePilotTowerFitStatus status   = SlicePilotTowerFitStatus::Ok;
    double                   shift_dx = 0.0;
    double                   shift_dy = 0.0;
    double                   tower_w  = 0.0;
    double                   tower_d  = 0.0;
};

// Lightweight pre-slice check (< 1 ms, no 3MF reload) mirroring place_wipe_tower_on_bed().
inline SlicePilotTowerFitResult slicepilot_check_prime_tower_fit(
    const DynamicPrintConfig &config,
    size_t                    active_filaments,
    double                    model_w,
    double                    model_d,
    double                    model_h,
    double                    model_offset_x,
    double                    model_offset_y,
    bool                      allow_model_shift)
{
    SlicePilotTowerFitResult res;
    if (active_filaments < 2 || model_w <= 0.0 || model_d <= 0.0)
        return res;
    const auto *enabled = config.option<ConfigOptionBool>("enable_prime_tower");
    if (!enabled || !enabled->value)
        return res;

    double full_min_x = 0.0, full_min_y = 0.0, full_max_x = 256.0, full_max_y = 256.0;
    if (const auto *pa = config.option<ConfigOptionPoints>("printable_area"); pa && pa->values.size() >= 3) {
        full_min_x = full_min_y = DBL_MAX;
        full_max_x = full_max_y = -DBL_MAX;
        for (const Vec2d &pt : pa->values) {
            full_min_x = std::min(full_min_x, pt.x());
            full_min_y = std::min(full_min_y, pt.y());
            full_max_x = std::max(full_max_x, pt.x());
            full_max_y = std::max(full_max_y, pt.y());
        }
    }
    double bed_min_x = full_min_x, bed_min_y = full_min_y;
    double bed_max_x = full_max_x, bed_max_y = full_max_y;
    slicepilot_clamp_to_shared_printable_area(config, bed_min_x, bed_min_y, bed_max_x, bed_max_y);
    const double bed_w = bed_max_x - bed_min_x;
    const double bed_h = bed_max_y - bed_min_y;
    if (bed_w < 60.0 || bed_h < 60.0)
        return res;

    std::vector<SlicePilotRect2> exclude_rects;
    if (const auto *excl = config.option<ConfigOptionPoints>("bed_exclude_area"); excl && excl->values.size() >= 3) {
        double ex0 = DBL_MAX, ey0 = DBL_MAX, ex1 = -DBL_MAX, ey1 = -DBL_MAX;
        for (const Vec2d &pt : excl->values) {
            ex0 = std::min(ex0, pt.x());
            ey0 = std::min(ey0, pt.y());
            ex1 = std::max(ex1, pt.x());
            ey1 = std::max(ey1, pt.y());
        }
        if (ex1 > ex0 && ey1 > ey0)
            exclude_rects.push_back(SlicePilotRect2{ex0 - 4.0, ey0 - 4.0, ex1 + 4.0, ey1 + 4.0});
    }

    const auto *w_opt = config.option<ConfigOptionFloat>("prime_tower_width");
    double width = (w_opt && w_opt->value > 2.0) ? w_opt->value : 35.0;
    width = std::min(width, std::max(25.0, bed_w * 0.35));

    std::vector<unsigned int> filament_ids;
    filament_ids.reserve(active_filaments);
    for (unsigned int i = 0; i < static_cast<unsigned int>(active_filaments); ++i)
        filament_ids.push_back(i);

    const SlicePilotTowerExtents ext = slicepilot_estimate_wipe_tower_extents(config, filament_ids, model_h, width);
    const double brim = ext.brim;
    res.tower_w = (ext.max_x - ext.min_x) + 2.0 * brim;
    res.tower_d = (ext.max_y - ext.min_y) + 2.0 * brim;

    const double pad = brim + 8.0;
    const double min_x = bed_min_x + pad - ext.min_x;
    const double max_x = std::max(min_x, bed_max_x - ext.max_x - pad);
    const double min_y = bed_min_y + pad - ext.min_y;
    const double max_y = std::max(min_y, bed_max_y - ext.max_y - pad);
    const double mid_x = std::clamp((bed_min_x + bed_max_x - ext.min_x - ext.max_x) * 0.5, min_x, max_x);
    const double mid_y = std::clamp((bed_min_y + bed_max_y - ext.min_y - ext.max_y) * 0.5, min_y, max_y);

    const double cx = (full_min_x + full_max_x) * 0.5 + model_offset_x;
    const double cy = (full_min_y + full_max_y) * 0.5 + model_offset_y;
    const SlicePilotRect2 model_union{cx - model_w * 0.5, cy - model_d * 0.5, cx + model_w * 0.5, cy + model_d * 0.5};
    const SlicePilotRect2 model_pad{model_union.min_x - 6.0, model_union.min_y - 6.0, model_union.max_x + 6.0, model_union.max_y + 6.0};

    auto tower_rect = [&](double x, double y) -> SlicePilotRect2 {
        return SlicePilotRect2{x + ext.min_x - brim, y + ext.min_y - brim, x + ext.max_x + brim, y + ext.max_y + brim};
    };
    const std::vector<std::pair<double, double>> candidates = {
        {max_x, max_y}, {min_x, max_y}, {max_x, min_y}, {min_x, min_y},
        {mid_x, max_y}, {max_x, mid_y}, {min_x, mid_y}, {mid_x, min_y},
    };
    for (const auto &[tx, ty] : candidates) {
        const SlicePilotRect2 tr = tower_rect(tx, ty);
        bool excl_hit = false;
        for (const SlicePilotRect2 &e : exclude_rects)
            if (tr.overlap_area(e) > 0.0) { excl_hit = true; break; }
        if (!excl_hit && tr.overlap_area(model_pad) == 0.0) {
            res.status = SlicePilotTowerFitStatus::Ok;
            return res;
        }
    }

    if (allow_model_shift) {
        const SlicePilotTowerShiftPlan plan = slicepilot_find_shift_for_prime_tower(
            bed_min_x, bed_min_y, bed_max_x, bed_max_y, ext, model_union, exclude_rects, 6.0);
        if (plan.found) {
            res.status = SlicePilotTowerFitStatus::WillShift;
            res.shift_dx = plan.model_dx;
            res.shift_dy = plan.model_dy;
            return res;
        }
    }

    res.status = SlicePilotTowerFitStatus::NoRoom;
    return res;
}

} // namespace Slic3r

#endif
