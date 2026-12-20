// SlicePilot — platform-neutral C++ engine implementation (Phase 2 of ios/PORTING.md).
//
// Ported directly from core/jni/slice_jni.cpp + core/host-build/tools/slice_cli.cpp with all
// JNI/Android plumbing replaced by C function-pointer callbacks and stderr logging.

#include "slice_engine.hpp"

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cfloat>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <filesystem>
#include <functional>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <system_error>
#include <thread>
#include <typeinfo>
#include <vector>

#include "libslic3r/AppConfig.hpp"
#include "libslic3r/Color.hpp"
#include "libslic3r/Config.hpp"
#include "libslic3r/Exception.hpp"
#include "libslic3r/FlushVolCalc.hpp"
#include "libslic3r/Format/bbs_3mf.hpp"
#include "libslic3r/GCode/WipeTower.hpp"
#include "libslic3r/Model.hpp"
#include "libslic3r/Preset.hpp"
#include "libslic3r/PresetBundle.hpp"
#include "libslic3r/SlicePilotPrinterSupport.hpp"
#include "libslic3r/Print.hpp"
#include "libslic3r/PrintConfig.hpp"
#include "libslic3r/Utils.hpp"
#include "libslic3r_version.h"

#include "jni/preview_parse.h"
#include "jni/text_emboss.h"

#define SLICE_LOGI(fmt, ...) std::fprintf(stderr, "[SliceCore] " fmt "\n", ##__VA_ARGS__)
#define SLICE_LOGE(fmt, ...) std::fprintf(stderr, "[SliceCore ERROR] " fmt "\n", ##__VA_ARGS__)

namespace slicepilot {

namespace {

using namespace Slic3r;

struct EngineState {
    std::mutex mutex;
    std::mutex status_mutex;
    std::string last_status_text;
    std::unique_ptr<Print> print;
    Print *print_raw = nullptr;
    std::thread worker;
    std::atomic<bool> running{false};
    std::atomic<bool> cancel_requested{false};
    std::string error;
    bool cancelled = false;
    SliceProgressFn progress_fn = nullptr;
    void *progress_ctx = nullptr;
};

EngineState g_state;

// Safely destroy a Print without letting Print::~Print() -> Print::clear() ->
// invalidate_all_steps() invoke a throwing cancel callback out of the noexcept
// destructor (which calls std::terminate() / SIGABRT).
void destroy_print(std::unique_ptr<Print> p) noexcept {
    if (!p) return;
    p->set_cancel_callback([] {});
    p->set_status_callback([](const PrintBase::SlicingStatus &) {});
    p.reset();
}

// Arm a throwing cancel callback only while Print::apply() is executing (apply()
// checks call_cancel_callback() rather than throw_if_canceled()), and always
// disarm it on scope exit so process(), export_gcode(), and ~Print() can never
// throw through m_cancel_callback.
struct ScopedApplyCancelCallback {
    Print *print;
    explicit ScopedApplyCancelCallback(Print *p) : print(p) {
        if (print) {
            print->set_cancel_callback([] {
                if (g_state.cancel_requested.load(std::memory_order_acquire))
                    throw CanceledException();
            });
        }
    }
    ~ScopedApplyCancelCallback() {
        if (print) print->set_cancel_callback([] {});
    }
    ScopedApplyCancelCallback(const ScopedApplyCancelCallback &) = delete;
    ScopedApplyCancelCallback &operator=(const ScopedApplyCancelCallback &) = delete;
};

struct TransformState {
    float rotX = 0.0f;
    float rotY = 0.0f;
    float rotZ = 0.0f;
    bool mirrorX = false;
    bool mirrorY = false;
    bool mirrorZ = false;
    float offsetX = 0.0f;
    float offsetY = 0.0f;
    float scaleX = 1.0f;
    float scaleY = 1.0f;
    float scaleZ = 1.0f;
};

TransformState g_model_transform;

struct PartPose {
    float rotX = 0.0f;
    float rotY = 0.0f;
    float rotZ = 0.0f;
    bool mirrorX = false;
    bool mirrorY = false;
    bool mirrorZ = false;
    float offsetX = 0.0f;
    float offsetY = 0.0f;
    float scaleX = 1.0f;
    float scaleY = 1.0f;
    float scaleZ = 1.0f;
    bool print = true;
};

constexpr int kPartPoseRowSize = 9;  // [rotX, rotY, rotZ, mirrorX, mirrorY, mirrorZ, offsetX, offsetY, print]
constexpr size_t kMaxPartPoses = 512;
std::vector<PartPose> g_part_poses;
// Set by setAllowModelShift: the app allows the slicer to slide the whole model aside for the
// prime tower only when nobody placed it by hand.
bool g_allow_model_shift = false;

// Text stamps attached to the model on the next slice (`g_text_modifiers` in slice_jni.cpp),
// guarded by g_state.mutex.
constexpr size_t kMaxTextModifiers = 64;
std::vector<TextModifierSpec> g_text_modifiers;

// Model mesh the preview wraps text stamps onto (raw positions xyz + triangle indices, the same
// buffers the app renders). `TextSurfaceMesh` in slice_jni.cpp.
struct TextSurfaceMesh {
    std::vector<float> positions;
    std::vector<int> indices;
};
std::mutex g_text_surface_mutex;
std::shared_ptr<const TextSurfaceMesh> g_text_surface;

std::unique_ptr<AppConfig> g_app_config;
std::unique_ptr<PresetBundle> g_preset_bundle;
std::mutex g_preset_mutex;
std::atomic<bool> g_initialized{false};

void set_error(const std::string &msg) {
    std::lock_guard<std::mutex> lock(g_state.mutex);
    g_state.error = msg;
}

void report_progress(int step, const std::string &text, int percent) {
    SliceProgressFn fn = nullptr;
    void *ctx = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_state.mutex);
        fn = g_state.progress_fn;
        ctx = g_state.progress_ctx;
    }
    if (fn) fn(step, text.c_str(), percent, ctx);
}

std::string json_escape(const std::string &in) {
    std::string out;
    out.reserve(in.size() + 8);
    for (char c : in) {
        switch (c) {
            case '"':  out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n";  break;
            case '\r': out += "\\r";  break;
            case '\t': out += "\\t";  break;
            default:
                if (static_cast<unsigned char>(c) < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += c;
                }
        }
    }
    return out;
}

std::string presets_to_json(PresetCollection &collection, bool only_compatible_visible = false) {
    std::string out = "[";
    bool first = true;
    for (const Preset &p : collection) {
        if (only_compatible_visible && !(p.is_compatible && p.is_visible)) continue;
        if (!first) out += ",";
        out += "\"";
        out += json_escape(p.name);
        out += "\"";
        first = false;
    }
    out += "]";
    return out;
}

// Seeds <dataDir>/system from <resDir>/profiles so PresetBundle::load_system_presets_from_json
// finds <dataDir>/system/<Vendor>.json and <dataDir>/system/<Vendor>/* even when the app only
// ships one copy of profiles/ inside its read-only bundle (see core/host-build/tools/slice_cli.cpp).
bool seed_system_presets(const std::string &res_dir, const std::string &data_dir, std::string &err) {
    namespace fs = std::filesystem;
    std::error_code ec;
    const fs::path profiles = fs::weakly_canonical(fs::path(res_dir) / "profiles", ec);
    if (ec || !fs::is_directory(profiles, ec)) {
        err = "profiles directory not found under " + res_dir;
        return false;
    }
    const fs::path system = fs::path(data_dir) / "system";
    fs::create_directories(system, ec);
    if (ec) {
        err = "cannot create " + system.string() + ": " + ec.message();
        return false;
    }

    for (fs::directory_iterator it(profiles, ec), end; it != end; it.increment(ec)) {
        if (ec) {
            err = "cannot list " + profiles.string() + ": " + ec.message();
            return false;
        }
        const fs::path src = it->path();
        const fs::path dst = system / src.filename();

        std::error_code sec;
        const bool is_dir = fs::is_directory(src, sec);
        if (sec) continue;
        if (!is_dir && (!fs::is_regular_file(src, sec) || src.extension() != ".json")) continue;

        const fs::file_status dst_status = fs::symlink_status(dst, sec);
        const bool is_dangling =
            dst_status.type() == fs::file_type::symlink && !fs::exists(dst, sec);
        if (dst_status.type() != fs::file_type::not_found && !is_dangling) {
            // Re-copy root vendor JSON if bundle updated; leave valid symlink/dir intact.
            if (!is_dir) {
                fs::copy_file(src, dst, fs::copy_options::overwrite_existing, sec);
            }
            continue;
        }
        if (is_dangling) {
            fs::remove(dst, sec);
        }

        if (is_dir) {
            fs::create_symlink(src, dst, ec);
            if (ec) {
                // Fall back to recursive copy if symlinks are disallowed in sandbox.
                ec.clear();
                fs::copy(src, dst, fs::copy_options::recursive | fs::copy_options::overwrite_existing, ec);
                if (ec) {
                    err = "cannot seed vendor dir " + dst.string() + ": " + ec.message();
                    return false;
                }
            }
        } else {
            fs::copy_file(src, dst, fs::copy_options::overwrite_existing, ec);
            if (ec) {
                err = "cannot copy vendor json " + dst.string() + ": " + ec.message();
                return false;
            }
        }
    }
    return true;
}

Vec3d bed_center_from_config(const DynamicPrintConfig &config) {
    Points pts = get_bed_shape(config, false);
    if (pts.empty()) return Vec3d(128.0, 128.0, 0.0);
    BoundingBox bb = get_extents(pts);
    Vec2d c = unscale(bb.center());
    return Vec3d(c.x(), c.y(), 0.0);
}

BoundingBoxf3 instance_world_bbox(const ModelObject *obj, const ModelInstance *inst) {
    BoundingBoxf3 bb;
    const Transform3d inst_mat = inst->get_matrix();
    for (const ModelVolume *vol : obj->volumes) {
        if (!vol->is_model_part()) continue;
        bb.merge(vol->mesh().transformed_bounding_box(inst_mat * vol->get_matrix()));
    }
    return bb;
}

double sanitize_scale_factor(float s) {
    if (!std::isfinite(s)) return 1.0;
    return std::clamp(static_cast<double>(s), 0.05, 50.0);
}

Eigen::Matrix3d build_pose_linear(float rotX, float rotY, float rotZ,
                                  bool mirrorX, bool mirrorY, bool mirrorZ,
                                  float scaleX, float scaleY, float scaleZ) {
    const double deg2rad = PI / 180.0;
    const Eigen::Matrix3d rot =
        (Eigen::AngleAxisd(rotZ * deg2rad, Vec3d::UnitZ()) *
         Eigen::AngleAxisd(rotY * deg2rad, Vec3d::UnitY()) *
         Eigen::AngleAxisd(rotX * deg2rad, Vec3d::UnitX())).toRotationMatrix();
    const Eigen::DiagonalMatrix<double, 3> mirror(
        mirrorX ? -1.0 : 1.0,
        mirrorY ? -1.0 : 1.0,
        mirrorZ ? -1.0 : 1.0);
    const Eigen::DiagonalMatrix<double, 3> scale(
        sanitize_scale_factor(scaleX),
        sanitize_scale_factor(scaleY),
        sanitize_scale_factor(scaleZ));
    return mirror * rot * scale;
}

Transform3d matrix_from_column_major(const float m[16]) {
    Transform3d out = Transform3d::Identity();
    for (int c = 0; c < 4; ++c) {
        for (int r = 0; r < 4; ++r) {
            const float v = m[c * 4 + r];
            out.matrix()(r, c) = std::isfinite(v) ? static_cast<double>(v) : (r == c ? 1.0 : 0.0);
        }
    }
    return out;
}

// Port of `attach_text_volumes_for_object` (core/jni/slice_jni.cpp): build each stamp's mesh,
// wrap it onto the object's own solid parts in text-local space, and add it as a negative volume
// (engrave) or a model part (emboss) carrying the pose the object was given.
void attach_text_volumes_for_object(ModelObject *obj,
                                    int object_index,
                                    bool single_object_fallback,
                                    const Eigen::Matrix3d &lin,
                                    const Vec3d &centered_offset,
                                    const std::vector<TextModifierSpec> &modifiers) {
    if (!obj || modifiers.empty()) return;
    // The object's own solid parts, captured before any text volume joins them: the surface the
    // text is wrapped onto (the same raw mesh the app preview wraps it onto).
    std::vector<const ModelVolume *> solid_parts;
    for (const ModelVolume *v : obj->volumes) {
        if (v->is_model_part()) solid_parts.push_back(v);
    }
    int attached = 0;
    for (const TextModifierSpec &spec : modifiers) {
        const bool match =
            (spec.part_index >= 0 && spec.part_index == object_index) ||
            (spec.part_index < 0 && (object_index == 0 || (single_object_fallback && spec.engrave)));
        if (!match) continue;

        const float d = std::clamp(std::isfinite(spec.depth_mm) ? spec.depth_mm : 1.0f, 0.2f, 20.0f);
        const float z_min = spec.engrave ? -d : -kTextSurfaceOverlapMm;
        const float z_max = spec.engrave ? kTextSurfaceOverlapMm : d;

        indexed_triangle_set its;
        std::string err;
        if (!build_text_mesh(spec.text, spec.font_path, spec.size_mm, z_min, z_max, its, err)) {
            SLICE_LOGE("Skipping text modifier \"%s\": %s", spec.text.c_str(), err.c_str());
            continue;
        }

        Transform3d pose_lin = Transform3d::Identity();
        pose_lin.linear() = lin;
        pose_lin.translation() = centered_offset;
        const Transform3d local_mat = matrix_from_column_major(spec.matrix);
        const Transform3d text_mat = pose_lin * local_mat;

        // Wrap the text onto the object's surface in text-local space. Solid volumes already
        // carry the pose, so text-local = text_mat^-1 * volume matrix: the pose cancels out and
        // the result matches the preview, which wraps against the unposed raw mesh.
        if (std::abs(text_mat.linear().determinant()) > 1e-12) {
            const Transform3d to_local_base = text_mat.inverse();
            TextSurface surface = make_text_surface(its, d);
            for (const ModelVolume *part : solid_parts) {
                const Transform3d to_local = to_local_base * part->get_matrix();
                const bool flip = to_local.linear().determinant() < 0.0;
                const indexed_triangle_set &src = part->mesh().its;
                for (const Vec3i32 &f : src.indices) {
                    surface.add(to_local * src.vertices[f[0]].cast<double>(),
                                to_local * src.vertices[f[1]].cast<double>(),
                                to_local * src.vertices[f[2]].cast<double>(),
                                flip);
                }
            }
            TextFitReport fit;
            conform_text_mesh(its, surface, spec.size_mm, fit);
            SLICE_LOGI("Text \"%s\" on object #%d: %s, %d/%d samples off the face, sag %.2f mm, "
                       "min cos %.2f, thinnest wall %.2f mm",
                       spec.text.c_str(), object_index, fit.conformed ? "wrapped" : "flat",
                       fit.off_surface, fit.samples, fit.max_sag_mm, fit.min_normal_z, fit.min_wall_mm);
        }

        const ModelVolumeType vol_type =
            spec.engrave ? ModelVolumeType::NEGATIVE_VOLUME : ModelVolumeType::MODEL_PART;
        ModelVolume *vol = obj->add_volume(TriangleMesh(std::move(its)), vol_type, /*modify_to_center_geometry=*/false);
        if (!vol) continue;
        vol->set_transformation(text_mat);
        vol->name = spec.engrave ? ("engrave_" + std::to_string(attached + 1))
                                 : ("emboss_" + std::to_string(attached + 1));
        if (!spec.engrave && spec.extruder > 0) {
            vol->config.set_key_value("extruder", new ConfigOptionInt(spec.extruder));
        }
        ++attached;
    }
    if (attached > 0) {
        obj->invalidate_bounding_box();
        SLICE_LOGI("Attached %d text volume(s) to object #%d (%s)", attached, object_index, obj->name.c_str());
    }
}

void apply_part_poses(Model &model, const Vec3d &bedCenter, const std::vector<PartPose> &poses,
                      const std::vector<TextModifierSpec> &text_modifiers) {
    std::vector<size_t> dropped;
    for (size_t i = 0; i < model.objects.size(); ++i) {
        ModelObject *obj = model.objects[i];
        const PartPose &pose = poses[i];
        if (!pose.print) {
            dropped.push_back(i);
            continue;
        }
        BoundingBoxf3 bb = obj->raw_mesh_bounding_box();
        if (!bb.defined) continue;
        const Vec3d pivot = bb.center();
        const Eigen::Matrix3d lin = build_pose_linear(
            pose.rotX, pose.rotY, pose.rotZ,
            pose.mirrorX, pose.mirrorY, pose.mirrorZ,
            pose.scaleX, pose.scaleY, pose.scaleZ);
        Transform3d pose_mat = Transform3d::Identity();
        pose_mat.linear() = lin;
        pose_mat.translation() = -(lin * pivot);
        for (ModelVolume *vol : obj->volumes) {
            vol->set_transformation(pose_mat * vol->get_matrix());
        }
        attach_text_volumes_for_object(obj, static_cast<int>(i), false, lin, Vec3d::Zero(), text_modifiers);
        obj->invalidate_bounding_box();
        for (ModelInstance *inst : obj->instances) {
            const BoundingBoxf3 posed = instance_world_bbox(obj, inst);
            if (!posed.defined) continue;
            const Vec3d center = posed.center();
            const Vec3d delta(bedCenter.x() + pose.offsetX - center.x(),
                              bedCenter.y() + pose.offsetY - center.y(),
                              -posed.min.z());
            inst->set_offset(inst->get_offset() + delta);
        }
        obj->invalidate_bounding_box();
    }
    for (auto it = dropped.rbegin(); it != dropped.rend(); ++it) model.delete_object(*it);
}

void apply_model_transform(Model &model, const Vec3d &bedCenter,
                           const std::vector<TextModifierSpec> &text_modifiers) {
    TransformState t;
    std::vector<PartPose> poses;
    {
        std::lock_guard<std::mutex> lock(g_state.mutex);
        t = g_model_transform;
        poses = g_part_poses;
    }
    if (!poses.empty() && poses.size() == model.objects.size()) {
        apply_part_poses(model, bedCenter, poses, text_modifiers);
        return;
    }
    const Eigen::Matrix3d lin = build_pose_linear(
        t.rotX, t.rotY, t.rotZ,
        t.mirrorX, t.mirrorY, t.mirrorZ,
        t.scaleX, t.scaleY, t.scaleZ);

    BoundingBoxf3 orig_global_bb;
    if (model.objects.size() > 1) {
        for (ModelObject *obj : model.objects) {
            for (ModelInstance *inst : obj->instances) {
                BoundingBoxf3 bb = instance_world_bbox(obj, inst);
                if (bb.defined) orig_global_bb.merge(bb);
            }
        }
    }

    for (size_t obj_idx = 0; obj_idx < model.objects.size(); ++obj_idx) {
        ModelObject *obj = model.objects[obj_idx];
        BoundingBoxf3 bb = obj->raw_mesh_bounding_box();
        if (!bb.defined) continue;
        const Vec3d pivot = bb.center();
        std::vector<Vec3d> orig_inst_centers;
        if (model.objects.size() > 1 && orig_global_bb.defined) {
            orig_inst_centers.reserve(obj->instances.size());
            for (ModelInstance *inst : obj->instances) {
                BoundingBoxf3 ibb = instance_world_bbox(obj, inst);
                orig_inst_centers.push_back(ibb.defined ? ibb.center() : Vec3d::Zero());
            }
        }
        Transform3d pose_mat = Transform3d::Identity();
        pose_mat.linear() = lin;
        pose_mat.translation() = -(lin * pivot);
        for (ModelVolume *vol : obj->volumes) {
            vol->set_transformation(pose_mat * vol->get_matrix());
        }
        Vec3d centered_offset = Vec3d::Zero();
        if (model.objects.size() > 1 && orig_global_bb.defined && !orig_inst_centers.empty()) {
            centered_offset = lin * (orig_global_bb.center() - orig_inst_centers[0]);
        }
        attach_text_volumes_for_object(
            obj,
            static_cast<int>(obj_idx),
            model.objects.size() > 1,
            lin,
            centered_offset,
            text_modifiers);
        obj->invalidate_bounding_box();
        if (model.objects.size() > 1 && orig_global_bb.defined) {
            const Vec3d global_center = orig_global_bb.center();
            for (size_t idx = 0; idx < obj->instances.size(); ++idx) {
                ModelInstance *inst = obj->instances[idx];
                const BoundingBoxf3 posed = instance_world_bbox(obj, inst);
                if (!posed.defined) continue;
                const Vec3d target_center = lin * (orig_inst_centers[idx] - global_center);
                inst->set_offset(inst->get_offset() + (target_center - posed.center()));
            }
            obj->invalidate_bounding_box();
        }
    }

    BoundingBoxf3 global_bb;
    for (ModelObject *obj : model.objects) {
        for (ModelInstance *inst : obj->instances) {
            BoundingBoxf3 bb = instance_world_bbox(obj, inst);
            if (bb.defined) global_bb.merge(bb);
        }
    }
    if (global_bb.defined) {
        const Vec3d center = global_bb.center();
        const Vec3d delta(bedCenter.x() + t.offsetX - center.x(),
                          bedCenter.y() + t.offsetY - center.y(),
                          -global_bb.min.z());
        for (ModelObject *obj : model.objects) {
            for (ModelInstance *inst : obj->instances) {
                inst->set_offset(inst->get_offset() + delta);
            }
            obj->invalidate_bounding_box();
        }
    }
}

void merge_embedded_print_settings(DynamicPrintConfig &config, const DynamicPrintConfig &embedded, bool multi) {
    if (embedded.empty()) return;
    static const std::set<std::string> always_skip = {
        "support_filament", "support_interface_filament", "filament_type",
        "filament_colour", "filament_multi_colour", "filament_ids",
        "filament_settings_id", "filament_map",
        "wipe_tower_x", "wipe_tower_y", "wipe_tower_rotation_angle",
    };
    static const std::set<std::string> single_only_skip = {
        "outer_wall_filament_id", "inner_wall_filament_id", "sparse_infill_filament_id",
        "internal_solid_filament_id", "top_surface_filament_id", "bottom_surface_filament_id",
        "wipe_tower_filament",
    };
    for (const std::string &key : Preset::print_options()) {
        if (always_skip.count(key) > 0) continue;
        if (!multi && single_only_skip.count(key) > 0) continue;
        if (const ConfigOption *opt = embedded.option(key)) {
            config.set_key_value(key, opt->clone());
        }
    }
}

size_t embedded_filament_count(const DynamicPrintConfig &embedded) {
    size_t n = 1;
    if (const auto *fc = embedded.option<ConfigOptionStrings>("filament_colour"))
        n = std::max(n, fc->values.size());
    if (const auto *ft = embedded.option<ConfigOptionStrings>("filament_type"))
        n = std::max(n, ft->values.size());
    return n;
}

void clamp_filament_selection(DynamicPrintConfig &config, int num_filaments, bool multi_colour) {
    if (num_filaments < 1) num_filaments = 1;
    auto clamp_opt = [&config, num_filaments, multi_colour](const char *key, int lo, int hi) {
        ConfigOptionInt *opt = config.option<ConfigOptionInt>(key, false);
        if (!opt) return;
        if (opt->value < lo || opt->value > hi) {
            opt->value = (opt->value < lo) ? lo : (multi_colour ? hi : 0);
        }
    };
    clamp_opt("support_filament", 0, num_filaments);
    clamp_opt("support_interface_filament", 0, num_filaments);
    clamp_opt("wipe_tower_filament", 0, num_filaments);
    clamp_opt("outer_wall_filament_id", 0, num_filaments);
    clamp_opt("inner_wall_filament_id", 0, num_filaments);
    clamp_opt("sparse_infill_filament_id", 0, num_filaments);
    clamp_opt("internal_solid_filament_id", 0, num_filaments);
    clamp_opt("top_surface_filament_id", 0, num_filaments);
    clamp_opt("bottom_surface_filament_id", 0, num_filaments);
}

// Ensures the prime/wipe tower is placed strictly inside the active printer's
// build plate and clear of both bed exclusion zones and the placed model(s).
// libslic3r's built-in defaults (wipe_tower_x=15, wipe_tower_y=220, width=60)
// extend past Y=256 on 256x256 beds like the Centauri Carbon 2, and foreign
// 3MF files can carry tower coordinates from larger/different beds.
void place_wipe_tower_on_bed(DynamicPrintConfig &config, Model &model, bool allow_model_shift) {
    const auto *enabled = config.option<ConfigOptionBool>("enable_prime_tower", false);
    if (!enabled || !enabled->value) return;

    double bed_min_x = 0.0, bed_min_y = 0.0, bed_max_x = 256.0, bed_max_y = 256.0;
    const Points bed_pts = get_bed_shape(config, false);
    if (!bed_pts.empty()) {
        const BoundingBox bed_bb = get_extents(bed_pts);
        bed_min_x = unscale<double>(bed_bb.min.x());
        bed_min_y = unscale<double>(bed_bb.min.y());
        bed_max_x = unscale<double>(bed_bb.max.x());
        bed_max_y = unscale<double>(bed_bb.max.y());
    }
    slicepilot_clamp_to_shared_printable_area(config, bed_min_x, bed_min_y, bed_max_x, bed_max_y);
    const double bed_w = bed_max_x - bed_min_x;
    const double bed_h = bed_max_y - bed_min_y;
    if (bed_w < 60.0 || bed_h < 60.0) return;

    // Active printer exclusion area (e.g. front-left filament cutter / purge corner).
    using Rect2 = SlicePilotRect2;
    std::vector<Rect2> exclude_rects;
    if (const auto *excl = config.option<ConfigOptionPoints>("bed_exclude_area", false)) {
        if (excl->values.size() >= 3) {
            double ex0 = DBL_MAX, ey0 = DBL_MAX, ex1 = -DBL_MAX, ey1 = -DBL_MAX;
            for (const Vec2d &pt : excl->values) {
                ex0 = std::min(ex0, pt.x());
                ey0 = std::min(ey0, pt.y());
                ex1 = std::max(ex1, pt.x());
                ey1 = std::max(ey1, pt.y());
            }
            if (ex1 > ex0 && ey1 > ey0) {
                exclude_rects.push_back(Rect2{ex0 - 4.0, ey0 - 4.0, ex1 + 4.0, ey1 + 4.0});
            }
        }
    }

    // Placed model footprints expanded by 6 mm clearance, plus unpadded union bbox for auto-shift.
    std::vector<Rect2> model_rects;
    Rect2 model_union{DBL_MAX, DBL_MAX, -DBL_MAX, -DBL_MAX};
    double max_object_height = 0.0;
    for (const ModelObject *obj : model.objects) {
        for (const ModelInstance *inst : obj->instances) {
            const BoundingBoxf3 bb = instance_world_bbox(obj, inst);
            if (bb.defined) {
                max_object_height = std::max(max_object_height, bb.max.z() - bb.min.z());
                model_union.min_x = std::min(model_union.min_x, bb.min.x());
                model_union.min_y = std::min(model_union.min_y, bb.min.y());
                model_union.max_x = std::max(model_union.max_x, bb.max.x());
                model_union.max_y = std::max(model_union.max_y, bb.max.y());
                model_rects.push_back(Rect2{
                    bb.min.x() - 6.0, bb.min.y() - 6.0,
                    bb.max.x() + 6.0, bb.max.y() + 6.0,
                });
            }
        }
    }

    const auto *w_opt = config.option<ConfigOptionFloat>("prime_tower_width", false);
    double width = (w_opt && w_opt->value > 2.0) ? w_opt->value : 35.0;
    const double max_width = std::max(25.0, bed_w * 0.35);
    if (width > max_width) {
        width = max_width;
        config.set_key_value("prime_tower_width", new ConfigOptionFloat(width));
    }
    const SlicePilotTowerExtents ext = slicepilot_estimate_wipe_tower_extents(config, model, max_object_height, width);
    const double brim = ext.brim;
    const double est_w = ext.max_x - ext.min_x;
    const double est_depth = ext.max_y - ext.min_y;
    const double pad = brim + 8.0;

    const double min_x = bed_min_x + pad - ext.min_x;
    const double max_x = std::max(min_x, bed_max_x - ext.max_x - pad);
    const double min_y = bed_min_y + pad - ext.min_y;
    const double max_y = std::max(min_y, bed_max_y - ext.max_y - pad);
    const double mid_x = std::clamp((bed_min_x + bed_max_x - ext.min_x - ext.max_x) * 0.5, min_x, max_x);
    const double mid_y = std::clamp((bed_min_y + bed_max_y - ext.min_y - ext.max_y) * 0.5, min_y, max_y);

    auto tower_rect = [&](double x, double y) -> Rect2 {
        return Rect2{x + ext.min_x - brim, y + ext.min_y - brim, x + ext.max_x + brim, y + ext.max_y + brim};
    };
    auto score = [&](double x, double y) -> std::pair<double, double> {
        const Rect2 r = tower_rect(x, y);
        double excl_ov = 0.0;
        for (const Rect2 &e : exclude_rects) excl_ov += r.overlap_area(e);
        double model_ov = 0.0;
        for (const Rect2 &m : model_rects) model_ov += r.overlap_area(m);
        return {excl_ov, model_ov};
    };

    // Keep current position only if rotation is 0, strictly in-bounds, and collision-free.
    const auto *tx_opt = config.option<ConfigOptionFloats>("wipe_tower_x", false);
    const auto *ty_opt = config.option<ConfigOptionFloats>("wipe_tower_y", false);
    const auto *rot_opt = config.option<ConfigOptionFloat>("wipe_tower_rotation_angle", false);
    if (tx_opt && !tx_opt->values.empty() && ty_opt && !ty_opt->values.empty() &&
        (!rot_opt || std::abs(rot_opt->value) < 0.01)) {
        const double cx = tx_opt->values.front();
        const double cy = ty_opt->values.front();
        if (cx >= min_x && cx <= max_x && cy >= min_y && cy <= max_y) {
            const auto [e_ov, m_ov] = score(cx, cy);
            if (e_ov == 0.0 && m_ov == 0.0) {
                SLICE_LOGI("Keeping prime tower at (%.1f, %.1f) inside bed", cx, cy);
                return;
            }
        }
    }

    // Evaluate perimeter candidates inside the build plate (rear-right preferred).
    const std::vector<std::pair<double, double>> candidates = {
        {max_x, max_y},
        {min_x, max_y},
        {max_x, min_y},
        {min_x, min_y},
        {mid_x, max_y},
        {max_x, mid_y},
        {min_x, mid_y},
        {mid_x, min_y},
    };
    double best_x = max_x;
    double best_y = max_y;
    std::pair<double, double> best_score = {DBL_MAX, DBL_MAX};
    for (const auto &[cx, cy] : candidates) {
        const auto sc = score(cx, cy);
        if (sc < best_score) {
            best_score = sc;
            best_x = cx;
            best_y = cy;
            if (sc.first == 0.0 && sc.second == 0.0) break;
        }
    }

    if (allow_model_shift && (best_score.first > 0.0 || best_score.second > 0.0) &&
        model_union.min_x <= model_union.max_x && model_union.min_y <= model_union.max_y) {
        const SlicePilotTowerShiftPlan plan = slicepilot_find_shift_for_prime_tower(
            bed_min_x, bed_min_y, bed_max_x, bed_max_y, ext, model_union, exclude_rects, 6.0);
        if (plan.found) {
            for (ModelObject *obj : model.objects) {
                for (ModelInstance *inst : obj->instances)
                    inst->set_offset(inst->get_offset() + Vec3d(plan.model_dx, plan.model_dy, 0.0));
                obj->invalidate_bounding_box();
            }
            best_x = plan.tower_x;
            best_y = plan.tower_y;
            best_score = {0.0, 0.0};
            SLICE_LOGI("Auto-shifted model by (%.1f, %.1f) mm to fit prime tower at (%.1f, %.1f)",
                 plan.model_dx, plan.model_dy, best_x, best_y);
            report_progress(0, "Shifted model to fit prime tower", 4);
        }
    }

    config.set_key_value("wipe_tower_x", new ConfigOptionFloats{best_x});
    config.set_key_value("wipe_tower_y", new ConfigOptionFloats{best_y});
    config.set_key_value("wipe_tower_rotation_angle", new ConfigOptionFloat(0.0));
    SLICE_LOGI("Placed prime tower at (%.1f, %.1f) size=%.0fx%.0fmm inside bed [%.0f..%.0f]x[%.0f..%.0f] (excl_ov=%.1f model_ov=%.1f)",
         best_x, best_y, est_w, est_depth, bed_min_x, bed_max_x, bed_min_y, bed_max_y,
         best_score.first, best_score.second);
}

// Verifies the *actual* generated wipe-tower geometry (including ribs, rib_offset,
// brim, stabilization cone, and every extrusion move) against the active bed bounds
// right after Print::process() and before G-code export. If any part of the generated
// tower still extends past the build plate or enters an exclusion zone, snaps
// wipe_tower_x/y using the exact local extents and re-runs only psSkirtBrim (~1 ms).
void ensure_generated_wipe_tower_on_bed(Print *print, DynamicPrintConfig &config, const Model &model) {
    if (!print || !print->has_wipe_tower()) return;
    const auto &wt_data = print->wipe_tower_data();
    if (wt_data.tool_changes.empty()) return;

    double bed_min_x = 0.0, bed_min_y = 0.0, bed_max_x = 256.0, bed_max_y = 256.0;
    const Points bed_pts = get_bed_shape(config, false);
    if (!bed_pts.empty()) {
        const BoundingBox bed_bb = get_extents(bed_pts);
        bed_min_x = unscale<double>(bed_bb.min.x());
        bed_min_y = unscale<double>(bed_bb.min.y());
        bed_max_x = unscale<double>(bed_bb.max.x());
        bed_max_y = unscale<double>(bed_bb.max.y());
    }
    slicepilot_clamp_to_shared_printable_area(config, bed_min_x, bed_min_y, bed_max_x, bed_max_y);
    const double bed_w = bed_max_x - bed_min_x;
    const double bed_h = bed_max_y - bed_min_y;
    if (bed_w < 60.0 || bed_h < 60.0) return;

    const int plate_idx = print->get_plate_index();
    const Vec3d origin = print->get_plate_origin();
    const double cur_x = print->config().wipe_tower_x.get_at(plate_idx);
    const double cur_y = print->config().wipe_tower_y.get_at(plate_idx);
    const bool is_type2 = print->wipe_tower_type() == WipeTowerType::Type2;
    const Vec2f rib_off = is_type2 ? Vec2f::Zero() : print->get_rib_offset();
    const double rot_rad = print->config().wipe_tower_rotation_angle.value * (M_PI / 180.0);
    const double ca = std::cos(rot_rad);
    const double sa = std::sin(rot_rad);

    double wt_min_x = DBL_MAX, wt_min_y = DBL_MAX;
    double wt_max_x = -DBL_MAX, wt_max_y = -DBL_MAX;
    auto expand = [&](double x, double y) {
        if (!std::isfinite(x) || !std::isfinite(y)) return;
        wt_min_x = std::min(wt_min_x, x);
        wt_min_y = std::min(wt_min_y, y);
        wt_max_x = std::max(wt_max_x, x);
        wt_max_y = std::max(wt_max_y, y);
    };

    // 1. Exact first-layer corners (includes brim, rib_offset, and stabilization cone).
    for (const Point &pt : print->first_layer_wipe_tower_corners(true)) {
        expand(unscale<double>(pt.x()), unscale<double>(pt.y()));
    }

    // 2. Every actual prime-tower extrusion move as transformed by WipeTowerIntegration.
    for (const auto &layer_tcrs : wt_data.tool_changes) {
        for (const auto &tcr : layer_tcrs) {
            if (tcr.priming) continue;
            for (const auto &ext : tcr.extrusions) {
                const double rx = ext.pos.x() * ca - ext.pos.y() * sa;
                const double ry = ext.pos.x() * sa + ext.pos.y() * ca;
                const double wx = rx + cur_x + rib_off.x() + origin.x();
                const double wy = ry + cur_y + rib_off.y() + origin.y();
                const double hw = std::max(0.25, static_cast<double>(ext.width) * 0.5);
                expand(wx - hw, wy - hw);
                expand(wx + hw, wy + hw);
            }
        }
    }

    if (wt_min_x > wt_max_x || wt_min_y > wt_max_y) return;

    constexpr double kEdgeMargin = 0.0;
    const double safe_min_x = bed_min_x + kEdgeMargin;
    const double safe_max_x = bed_max_x - kEdgeMargin;
    const double safe_min_y = bed_min_y + kEdgeMargin;
    const double safe_max_y = bed_max_y - kEdgeMargin;

    struct Rect2 {
        double min_x, min_y, max_x, max_y;
        double overlap_area(const Rect2 &o) const {
            const double ox = std::max(0.0, std::min(max_x, o.max_x) - std::max(min_x, o.min_x));
            const double oy = std::max(0.0, std::min(max_y, o.max_y) - std::max(min_y, o.min_y));
            return ox * oy;
        }
    };
    std::vector<Rect2> exclude_rects;
    if (const auto *excl = config.option<ConfigOptionPoints>("bed_exclude_area", false)) {
        if (excl->values.size() >= 3) {
            double ex0 = DBL_MAX, ey0 = DBL_MAX, ex1 = -DBL_MAX, ey1 = -DBL_MAX;
            for (const Vec2d &pt : excl->values) {
                ex0 = std::min(ex0, pt.x());
                ey0 = std::min(ey0, pt.y());
                ex1 = std::max(ex1, pt.x());
                ey1 = std::max(ey1, pt.y());
            }
            if (ex1 > ex0 && ey1 > ey0) {
                exclude_rects.push_back(Rect2{ex0 - 4.0, ey0 - 4.0, ex1 + 4.0, ey1 + 4.0});
            }
        }
    }
    std::vector<Rect2> model_rects;
    for (const ModelObject *obj : model.objects) {
        for (const ModelInstance *inst : obj->instances) {
            const BoundingBoxf3 bb = instance_world_bbox(obj, inst);
            if (bb.defined) {
                model_rects.push_back(Rect2{
                    bb.min.x() - 4.0, bb.min.y() - 4.0,
                    bb.max.x() + 4.0, bb.max.y() + 4.0,
                });
            }
        }
    }

    const Rect2 cur_rect{wt_min_x, wt_min_y, wt_max_x, wt_max_y};
    double cur_excl_ov = 0.0;
    for (const Rect2 &e : exclude_rects) cur_excl_ov += cur_rect.overlap_area(e);
    const bool in_bounds =
        wt_min_x >= safe_min_x && wt_max_x <= safe_max_x &&
        wt_min_y >= safe_min_y && wt_max_y <= safe_max_y;
    if (in_bounds && cur_excl_ov == 0.0) {
        SLICE_LOGI("Verified prime tower bbox [%.1f..%.1f]x[%.1f..%.1f] strictly inside bed [%.0f..%.0f]x[%.0f..%.0f]",
             wt_min_x, wt_max_x, wt_min_y, wt_max_y, bed_min_x, bed_max_x, bed_min_y, bed_max_y);
        return;
    }

    // Exact local extents relative to current (cur_x, cur_y).
    const double local_min_x = wt_min_x - cur_x;
    const double local_max_x = wt_max_x - cur_x;
    const double local_min_y = wt_min_y - cur_y;
    const double local_max_y = wt_max_y - cur_y;
    const double exact_w = local_max_x - local_min_x;
    const double exact_h = local_max_y - local_min_y;

    double min_x = safe_min_x - local_min_x;
    double max_x = safe_max_x - local_max_x;
    if (min_x > max_x) {
        const double center_x = (bed_min_x + bed_max_x) * 0.5 - (local_min_x + local_max_x) * 0.5;
        min_x = max_x = center_x;
    }
    double min_y = safe_min_y - local_min_y;
    double max_y = safe_max_y - local_max_y;
    if (min_y > max_y) {
        const double center_y = (bed_min_y + bed_max_y) * 0.5 - (local_min_y + local_max_y) * 0.5;
        min_y = max_y = center_y;
    }
    const double mid_x = (min_x + max_x) * 0.5;
    const double mid_y = (min_y + max_y) * 0.5;

    auto score = [&](double cx, double cy) -> std::pair<double, double> {
        const Rect2 r{cx + local_min_x, cy + local_min_y, cx + local_max_x, cy + local_max_y};
        double excl_ov = 0.0;
        for (const Rect2 &e : exclude_rects) excl_ov += r.overlap_area(e);
        double model_ov = 0.0;
        for (const Rect2 &m : model_rects) model_ov += r.overlap_area(m);
        return {excl_ov, model_ov};
    };

    const std::vector<std::pair<double, double>> candidates = {
        {std::clamp(cur_x, min_x, max_x), std::clamp(cur_y, min_y, max_y)},
        {max_x, max_y},
        {min_x, max_y},
        {max_x, min_y},
        {min_x, min_y},
        {mid_x, max_y},
        {max_x, mid_y},
        {min_x, mid_y},
        {mid_x, min_y},
    };
    double best_x = candidates.front().first;
    double best_y = candidates.front().second;
    std::pair<double, double> best_score = {DBL_MAX, DBL_MAX};
    for (const auto &[cx, cy] : candidates) {
        const auto sc = score(cx, cy);
        if (sc < best_score) {
            best_score = sc;
            best_x = cx;
            best_y = cy;
            if (sc.first == 0.0 && sc.second == 0.0) break;
        }
    }

    if (best_score.first > 0.0 || best_score.second > 0.0) {
        SLICE_LOGI("Skipping post-generation prime tower snap because no collision-free spot exists (excl_ov=%.1f model_ov=%.1f)",
             best_score.first, best_score.second);
        return;
    }

    SLICE_LOGI("Snapping prime tower from (%.1f, %.1f) [%.1f..%.1f]x[%.1f..%.1f] to (%.1f, %.1f) [%.1f..%.1f]x[%.1f..%.1f] (exact %.1fx%.1fmm, excl_ov=%.1f model_ov=%.1f)",
         cur_x, cur_y, wt_min_x, wt_max_x, wt_min_y, wt_max_y,
         best_x, best_y,
         best_x + local_min_x, best_x + local_max_x,
         best_y + local_min_y, best_y + local_max_y,
         exact_w, exact_h, best_score.first, best_score.second);

    config.set_key_value("wipe_tower_x", new ConfigOptionFloats{best_x});
    config.set_key_value("wipe_tower_y", new ConfigOptionFloats{best_y});
    config.set_key_value("wipe_tower_rotation_angle", new ConfigOptionFloat(0.0));
    {
        ScopedApplyCancelCallback apply_cancel_guard(print);
        print->apply(model, config);
    }
    print->process();
}

bool same_filament_colours(const DynamicPrintConfig &config, size_t n) {
    const auto *fc = config.option<ConfigOptionStrings>("filament_colour");
    if (!fc || fc->values.size() < 2) return true;
    auto norm = [](std::string s) {
        std::transform(s.begin(), s.end(), s.begin(),
                       [](unsigned char ch) { return static_cast<char>(std::toupper(ch)); });
        return s;
    };
    const std::string first = norm(fc->values.front());
    for (size_t i = 1; i < std::min(n, fc->values.size()); ++i)
        if (norm(fc->values[i]) != first) return false;
    return true;
}

// Per-filament minimum flush volume for one nozzle (port of Slic3r::GUI::get_min_flush_volumes,
// same as `min_flush_volumes_for` in core/jni/slice_jni.cpp).
std::vector<int> min_flush_volumes_for(const DynamicPrintConfig &config, size_t nozzle_id) {
    const ConfigOptionFloatsNullable *nozzle_volume = config.option<ConfigOptionFloatsNullable>("nozzle_volume");
    int nozzle_volume_val = 0;
    if (nozzle_volume && !nozzle_volume->values.empty())
        nozzle_volume_val = static_cast<int>(nozzle_volume->get_at(std::min(nozzle_id, nozzle_volume->values.size() - 1)));

    const ConfigOptionInt *enable = config.option<ConfigOptionInt>("enable_long_retraction_when_cut");
    const int machine_level = enable ? enable->value : 0;
    const ConfigOptionBools *machine_flags = config.option<ConfigOptionBools>("long_retractions_when_cut");
    const bool machine_activated = machine_flags && nozzle_id < machine_flags->values.size() && machine_flags->values[nozzle_id];

    const ConfigOptionFloats *diameters = config.option<ConfigOptionFloats>("filament_diameter");
    if (!diameters || diameters->values.empty()) return {};
    const size_t n = diameters->values.size();

    std::vector<double> filament_retract(n, 18.0);
    if (const ConfigOptionFloats *o = config.option<ConfigOptionFloats>("filament_retraction_distances_when_cut"))
        if (!o->values.empty()) filament_retract = o->values;
    filament_retract.resize(n, 18.0);

    std::vector<double> printer_retract;
    if (const ConfigOptionFloats *o = config.option<ConfigOptionFloats>("retraction_distances_when_cut"))
        printer_retract = o->values;
    const double machine_retract = printer_retract.empty() ? 18.0
        : printer_retract[std::min(nozzle_id, printer_retract.size() - 1)];

    std::vector<unsigned char> filament_long(n, 0);
    if (const ConfigOptionBools *o = config.option<ConfigOptionBools>("filament_long_retractions_when_cut"))
        for (size_t i = 0; i < n && i < o->values.size(); ++i) filament_long[i] = o->values[i] ? 1 : 0;

    std::vector<int> out;
    out.reserve(n);
    for (size_t i = 0; i < n; ++i) {
        int retract = (machine_level && machine_activated) ? static_cast<int>(machine_retract) : 0;
        const unsigned char filament_activated = filament_long[i];
        if (filament_activated == 0)
            retract = 0;
        else if (filament_activated == 1 && machine_level == LongRectrationLevel::EnableFilament)
            retract = std::isnan(filament_retract[i]) ? static_cast<int>(machine_retract) : static_cast<int>(filament_retract[i]);
        out.emplace_back(nozzle_volume_val - static_cast<int>(PI * 1.75 * 1.75 / 4.0 * retract));
    }
    return out;
}

// One nozzle's n_active x n_active flush block from FlushVolCalculator (`resolve_flush_block` in
// core/jni/slice_jni.cpp).
bool resolve_flush_block(const DynamicPrintConfig &config, size_t nozzle_id, size_t n_active,
                         std::vector<double> &block, std::string &reason) {
    const ConfigOptionStrings *colours = config.option<ConfigOptionStrings>("filament_colour");
    if (!colours || colours->values.size() < n_active) {
        reason = "filament_colour has " + std::to_string(colours ? colours->values.size() : 0) + " entries, " +
                 std::to_string(n_active) + " slots need colours";
        return false;
    }
    std::vector<ColorRGBA> rgb;
    for (size_t i = 0; i < n_active; ++i) {
        ColorRGBA c;
        if (!decode_color(colours->values[i], c)) {
            reason = "undecodable filament_colour \"" + colours->values[i] + "\"";
            return false;
        }
        rgb.push_back(c);
    }

    const std::vector<int> mins = min_flush_volumes_for(config, nozzle_id);
    if (mins.size() < n_active) {
        reason = "min_flush_volumes resolved " + std::to_string(mins.size()) + " of " + std::to_string(n_active) + " slots";
        return false;
    }

    const ConfigOptionBools *is_support = config.option<ConfigOptionBools>("filament_is_support");
    const ConfigOptionString *printer_id = config.option<ConfigOptionString>("printer_settings_id");
    const std::string printer_settings_id = printer_id ? printer_id->value : std::string();
    const ConfigOptionIntsNullable *datasets = config.option<ConfigOptionIntsNullable>("nozzle_flush_dataset");
    int dataset = 0;
    if (datasets && nozzle_id < datasets->values.size()) dataset = datasets->values[nozzle_id];

    const auto byte = [](float v) { return static_cast<unsigned char>(std::lround(v * 255.0f)); };
    block.assign(n_active * n_active, 0.0);
    for (size_t from = 0; from < n_active; ++from) {
        const bool from_is_support = is_support && from < is_support->values.size() && is_support->values[from];
        const unsigned char from_rgba[4] = { byte(rgb[from].r()), byte(rgb[from].g()), byte(rgb[from].b()), byte(rgb[from].a()) };
        for (size_t to = 0; to < n_active; ++to) {
            double volume = 0.0;
            if (from != to) {
                const bool to_is_support = is_support && to < is_support->values.size() && is_support->values[to];
                if (to_is_support) {
                    volume = g_flush_volume_to_support;
                } else {
                    const unsigned char to_rgba[4] = { byte(rgb[to].r()), byte(rgb[to].g()), byte(rgb[to].b()), byte(rgb[to].a()) };
                    FlushVolCalculator calculator(from_is_support ? g_min_flush_volume_from_support : mins[from],
                                                  g_max_flush_volume, dataset);
                    volume = calculator.calc_flush_vol(from_rgba[0], from_rgba[1], from_rgba[2], from_rgba[3],
                                                       to_rgba[0], to_rgba[1], to_rgba[2], to_rgba[3], printer_settings_id);
                    if (from_is_support) volume = std::max<int>(g_min_flush_volume_from_support, static_cast<int>(volume));
                }
            }
            block[from * n_active + to] = volume;
        }
    }
    return true;
}

// Full flush_volumes_matrix before user edits (`compute_flush_matrix` in core/jni/slice_jni.cpp):
// FlushVolCalculator per nozzle, a dissimilar-material floor on single-nozzle printers, or safe
// defaults when a slot has no decodable colour. Shared by the slice and computeFlushMatrix so the
// flush editor's defaults are the volumes the slice would use.
std::vector<double> compute_flush_matrix(const DynamicPrintConfig &config, size_t n_active, size_t heads,
                                         bool &complete) {
    const size_t need = n_active * n_active * heads;
    const auto *ftypes = config.option<ConfigOptionStrings>("filament_type");
    auto norm_type = [&](size_t idx) -> std::string {
        if (!ftypes || ftypes->values.empty()) return "";
        std::string t = idx < ftypes->values.size() ? ftypes->values[idx] : ftypes->values.back();
        for (char &ch : t) ch = static_cast<char>(std::toupper(static_cast<unsigned char>(ch)));
        return t;
    };
    auto dissimilar = [&](size_t r, size_t c) {
        const std::string tr = norm_type(r);
        const std::string tc = norm_type(c);
        return heads == 1 && !tr.empty() && !tc.empty() && tr != tc;
    };
    std::vector<double> resolved(need, 0.0);
    complete = true;
    for (size_t head = 0; head < heads; ++head) {
        std::vector<double> block;
        std::string reason;
        if (!resolve_flush_block(config, head, n_active, block, reason)) {
            complete = false;
            SLICE_LOGE("Flush volumes unresolved for nozzle %zu: %s", head, reason.c_str());
            break;
        }
        for (size_t i = 0; i < block.size(); ++i)
            resolved[head * block.size() + i] = block[i];
    }
    for (size_t h = 0; h < heads; ++h) {
        for (size_t r = 0; r < n_active; ++r) {
            for (size_t c = 0; c < n_active; ++c) {
                const size_t idx = (h * n_active + r) * n_active + c;
                if (r == c)
                    resolved[idx] = 0.0;
                else if (!complete)
                    resolved[idx] = dissimilar(r, c) ? 500.0 : (heads == 1 ? 200.0 : 140.0);
                else if (dissimilar(r, c))
                    resolved[idx] = std::max(resolved[idx], 500.0);
            }
        }
    }
    return resolved;
}

// Overlay the app's per-pair flush editor (`apply_user_flush_cells` in core/jni/slice_jni.cpp):
// `flush_volumes_matrix=` in the override INI is one n x n block with -1 for auto cells; an edited
// cell replaces that pair on every nozzle. Read from the INI, not the merged config, so a
// 3MF-embedded matrix never counts as a user edit.
size_t apply_user_flush_cells(const std::string &overrides_ini, size_t n_active, size_t heads,
                              std::vector<double> &resolved) {
    if (overrides_ini.find("flush_volumes_matrix") == std::string::npos) return 0;
    std::vector<double> user;
    try {
        DynamicPrintConfig parsed;
        parsed.load_from_ini_string(overrides_ini, ForwardCompatibilitySubstitutionRule::EnableSilent);
        if (const auto *m = parsed.option<ConfigOptionFloats>("flush_volumes_matrix")) user = m->values;
    } catch (const std::exception &e) {
        SLICE_LOGE("User flush_volumes_matrix unreadable: %s", e.what());
        return 0;
    }
    if (user.size() != n_active * n_active) {
        SLICE_LOGE("User flush_volumes_matrix has %zu cells, slice needs %zu; ignored",
                   user.size(), n_active * n_active);
        return 0;
    }
    size_t applied = 0;
    for (size_t r = 0; r < n_active; ++r) {
        for (size_t c = 0; c < n_active; ++c) {
            const double v = user[r * n_active + c];
            if (r == c || !(v >= 0.0)) continue;
            const double clamped = std::min(v, static_cast<double>(g_max_flush_volume));
            for (size_t h = 0; h < heads; ++h)
                resolved[(h * n_active + r) * n_active + c] = clamped;
            ++applied;
        }
    }
    return applied;
}

// Multi-filament / multi-nozzle vector invariants after embedded 3MF settings and INI overrides
// (the block after `sanitize_nozzle_flow_bounds` in core/jni/slice_jni.cpp): ToolOrdering and
// WipeTower take the filament count from filament_colour and index flush_volumes_matrix as
// n * n per nozzle, so every per-filament vector has to match the preset bundle size.
void normalize_multi_filament(DynamicPrintConfig &config, size_t n_active, size_t heads,
                              const std::string &overrides_ini) {
    auto normalize_colours = [&config, n_active](const char *key) {
        auto *opt = config.option<ConfigOptionStrings>(key, false);
        std::vector<std::string> vals = opt ? opt->values : std::vector<std::string>{};
        if (vals.size() != n_active) {
            const std::string fallback = vals.empty() ? "#26A69A" : vals.back();
            vals.resize(n_active, fallback);
            config.set_key_value(key, new ConfigOptionStrings(std::move(vals)));
            SLICE_LOGI("Normalized %s to %zu entries", key, n_active);
        }
    };
    normalize_colours("filament_colour");
    normalize_colours("filament_multi_colour");

    auto *fmap = config.option<ConfigOptionInts>("filament_map", false);
    std::vector<int> fmaps = fmap ? fmap->values : std::vector<int>{};
    if (fmaps.size() != n_active || (heads > 1 && n_active > 1)) {
        fmaps.resize(n_active, 1);
        if (heads > 1) {
            for (size_t i = 0; i < n_active; ++i)
                fmaps[i] = static_cast<int>(std::min<size_t>(i + 1, heads));
        }
        config.set_key_value("filament_map", new ConfigOptionInts(std::move(fmaps)));
    }

    auto *mult = config.option<ConfigOptionFloats>("flush_multiplier", false);
    std::vector<double> mults = mult ? mult->values : std::vector<double>{};
    // A single app override (flush_multiplier=1.5) applies to every nozzle.
    if (mults.size() != heads) mults.resize(heads, mults.empty() ? 1.0 : mults.back());
    const bool uniform_colour = same_filament_colours(config, n_active);
    for (double &m : mults) {
        if (!(m >= 1.0) && !uniform_colour) m = 1.0;
    }
    config.set_key_value("flush_multiplier", new ConfigOptionFloats(std::move(mults)));

    bool complete = true;
    std::vector<double> resolved = compute_flush_matrix(config, n_active, heads, complete);
    const size_t user_cells = apply_user_flush_cells(overrides_ini, n_active, heads, resolved);
    if (user_cells > 0) SLICE_LOGI("flush_volumes_matrix: %zu user-edited cells applied", user_cells);
    config.set_key_value("flush_volumes_matrix", new ConfigOptionFloats(resolved));
}

void run_slice_worker(std::string model_path, DynamicPrintConfig config, std::string overrides_ini,
                      std::string out_path, size_t bundle_filaments, bool multi_colour) {
    try {
        report_progress(0, "Loading model", 0);
        DynamicPrintConfig embedded;
        ConfigSubstitutionContext subs(ForwardCompatibilitySubstitutionRule::EnableSilent);
        Model model;

        auto on_import = [](int stage, int current, int total, bool &cancel_flag) {
            if (g_state.cancel_requested.load(std::memory_order_relaxed)) {
                cancel_flag = true;
                return;
            }
            int base = 2, span = 0;
            switch (stage) {
                case IMPORT_STAGE_OPEN:            base = 2;  span = 1; break;
                case IMPORT_STAGE_READ_FILES:      base = 3;  span = 2; break;
                case IMPORT_STAGE_EXTRACT:         base = 5;  span = 4; break;
                case IMPORT_STAGE_LOADING_OBJECTS: base = 9;  span = 4; break;
                case IMPORT_STAGE_LOADING_PLATES:  base = 13; span = 1; break;
                default: return;
            }
            const int pct = total > 0 ? base + span * std::min(current, total) / total : base;
            report_progress(0, "Loading model", pct);
        };
        model = Model::read_from_file(
            model_path, &embedded, &subs,
            LoadStrategy::AddDefaultInstances | LoadStrategy::LoadModel | LoadStrategy::LoadConfig,
            nullptr, nullptr, nullptr, nullptr, on_import);
        if (g_state.cancel_requested.load(std::memory_order_acquire)) {
            throw CanceledException();
        }

        merge_embedded_print_settings(config, embedded, multi_colour);
        if (!overrides_ini.empty()) {
            config.load_from_ini_string(overrides_ini, ForwardCompatibilitySubstitutionRule::EnableSilent);
            DynamicPrintConfig parsed_overrides;
            parsed_overrides.load_from_ini_string(overrides_ini, ForwardCompatibilitySubstitutionRule::EnableSilent);
            static const char *kObjectAdhesionKeys[] = {"brim_type", "brim_width", "raft_layers"};
            for (const char *key : kObjectAdhesionKeys) {
                if (!parsed_overrides.has(key)) continue;
                for (ModelObject *obj : model.objects) obj->config.erase(key);
            }
        }

        const size_t heads = config.option<ConfigOptionFloats>("nozzle_diameter")
            ? std::max<size_t>(1, config.option<ConfigOptionFloats>("nozzle_diameter")->values.size())
            : 1;
        const size_t n_active = std::max<size_t>(std::max<size_t>(1, bundle_filaments), heads);
        if (n_active > 1 || heads > 1) normalize_multi_filament(config, n_active, heads, overrides_ini);
        clamp_filament_selection(config, static_cast<int>(n_active), multi_colour);

        Vec3d bedCenter = bed_center_from_config(config);
        std::vector<TextModifierSpec> text_modifiers;
        {
            std::lock_guard<std::mutex> lock(g_state.mutex);
            text_modifiers = g_text_modifiers;
        }
        const size_t n_objects_before_poses = model.objects.size();
        apply_model_transform(model, bedCenter, text_modifiers);
        {
            const auto *pip = config.option<ConfigOptionBool>("purge_in_prime_tower", false);
            const auto *semm = config.option<ConfigOptionBool>("single_extruder_multi_material", false);
            const auto *pv = config.option<ConfigOptionFloat>("prime_volume", false);
            const auto *pw = config.option<ConfigOptionFloat>("prime_tower_width", false);
            const auto *ef = config.option<ConfigOptionPercent>("wipe_tower_extra_flow", false);
            const auto *es = config.option<ConfigOptionPercent>("wipe_tower_extra_spacing", false);
            const ConfigOption *wt = config.option("wipe_tower_wall_type", false);
            const auto *lh = config.option<ConfigOptionFloat>("layer_height", false);
            const auto *fm = config.option<ConfigOptionFloats>("flush_multiplier", false);
            SLICE_LOGI("Prime tower cfg: n=%zu purge_in_tower=%d semm=%d prime_vol=%.1f width=%.1f wall=%d extra_flow=%.0f%% extra_spacing=%.0f%% lh=%.3f flush_mult=%.2f",
                 n_active, pip ? int(pip->value) : -1, semm ? int(semm->value) : -1,
                 pv ? pv->value : -1.0, pw ? pw->value : -1.0, wt ? wt->getInt() : -1,
                 ef ? ef->value : -1.0, es ? es->value : -1.0, lh ? lh->value : -1.0,
                 (fm && !fm->values.empty()) ? fm->values.front() : -1.0);
        }
        bool allow_model_shift = false;
        {
            std::lock_guard<std::mutex> lock(g_state.mutex);
            // Poses that do not match the model fall back to the single transform, so a
            // dragged transform still pins the model in that case.
            const bool poses_applied =
                !g_part_poses.empty() && g_part_poses.size() == n_objects_before_poses;
            allow_model_shift =
                g_allow_model_shift &&
                (poses_applied ||
                 (std::abs(g_model_transform.offsetX) < 1e-3 &&
                  std::abs(g_model_transform.offsetY) < 1e-3));
        }
        place_wipe_tower_on_bed(config, model, allow_model_shift);

        {
            std::lock_guard<std::mutex> status_lock(g_state.status_mutex);
            g_state.last_status_text.clear();
        }
        if (g_state.cancel_requested.load(std::memory_order_acquire)) {
            throw CanceledException();
        }
        auto print = std::make_unique<Print>();
        print->set_status_callback([](const PrintBase::SlicingStatus &status) {
            bool changed = false;
            {
                std::lock_guard<std::mutex> status_lock(g_state.status_mutex);
                if (status.text != g_state.last_status_text) {
                    g_state.last_status_text = status.text;
                    changed = true;
                }
            }
            if (changed) SLICE_LOGI("Slice stage: %s (%d%%)", status.text.c_str(), status.percent);
            report_progress(0, status.text, status.percent);
        });
        std::unique_ptr<Print> prev_print;
        bool already_cancelled = false;
        {
            std::lock_guard<std::mutex> lock(g_state.mutex);
            prev_print = std::move(g_state.print);
            g_state.print = std::move(print);
            g_state.print_raw = g_state.print.get();
            already_cancelled = g_state.cancel_requested.load(std::memory_order_acquire);
            if (already_cancelled) {
                g_state.print_raw->cancel();
            }
        }
        destroy_print(std::move(prev_print));
        if (already_cancelled) {
            throw CanceledException();
        }

        {
            {
                std::lock_guard<std::mutex> preset_lock(g_preset_mutex);
                g_state.print_raw->is_BBL_printer() = slicepilot_is_bbl_printer(g_preset_bundle.get(), config);
            }
            ScopedApplyCancelCallback apply_cancel_guard(g_state.print_raw);
            g_state.print_raw->apply(model, config);
        }
        g_state.print_raw->process();
        ensure_generated_wipe_tower_on_bed(g_state.print_raw, config, model);
        g_state.print_raw->export_gcode(out_path, nullptr);
        SLICE_LOGI("G-code exported to %s", out_path.c_str());

        std::lock_guard<std::mutex> lock(g_state.mutex);
        g_state.error.clear();
    } catch (const CanceledException &) {
        SLICE_LOGI("Slice cancelled");
        std::lock_guard<std::mutex> lock(g_state.mutex);
        g_state.cancelled = true;
    } catch (const Slic3r::SlicingErrors &e) {
        constexpr size_t kMaxMessages = 3;
        std::string reason;
        size_t shown = 0;
        for (const auto &err : e.errors_) {
            if (shown > 0) reason += "; ";
            reason += err.what();
            if (++shown >= kMaxMessages) break;
        }
        if (e.errors_.size() > kMaxMessages) {
            reason += "; +" + std::to_string(e.errors_.size() - kMaxMessages) + " more";
        }
        SLICE_LOGE("Slice failed: %s", reason.c_str());
        set_error(reason);
    } catch (const std::exception &e) {
        SLICE_LOGE("Slice failed (%s): %s", typeid(e).name(), e.what());
        set_error(e.what());
    }
    std::unique_ptr<Print> done_print;
    {
        std::lock_guard<std::mutex> lock(g_state.mutex);
        g_state.print_raw = nullptr;
        done_print = std::move(g_state.print);
    }
    destroy_print(std::move(done_print));
    g_state.running = false;
}

bool launch_slice(const std::string &model_path, DynamicPrintConfig config,
                  const std::string &overrides_ini, const std::string &out_path,
                  size_t bundle_filaments, bool multi_colour,
                  SliceProgressFn onProgress, void *context) {
    std::thread old;
    {
        std::lock_guard<std::mutex> lock(g_state.mutex);
        if (g_state.running) {
            g_state.error = "A slice is already running";
            return false;
        }
        old = std::move(g_state.worker);
        g_state.progress_fn = onProgress;
        g_state.progress_ctx = context;
        g_state.error.clear();
        g_state.cancelled = false;
        g_state.cancel_requested = false;
        g_state.running = true;
    }
    if (old.joinable()) old.join();
    {
        std::lock_guard<std::mutex> lock(g_state.mutex);
        g_state.worker = std::thread(run_slice_worker, model_path, std::move(config),
                                     overrides_ini, out_path, bundle_filaments, multi_colour);
    }
    return true;
}

}  // namespace

// MARK: - Public façade

bool isLoaded() {
    return g_initialized.load(std::memory_order_acquire);
}

bool initialize(const std::string &dataDir, const std::string &resDir) {
    std::lock_guard<std::mutex> lock(g_preset_mutex);
    try {
        std::error_code ec;
        std::filesystem::create_directories(dataDir, ec);
        std::filesystem::create_directories(dataDir + "/tmp", ec);

        std::string seed_err;
        if (!seed_system_presets(resDir, dataDir, seed_err)) {
            SLICE_LOGE("initialize seed failed: %s", seed_err.c_str());
            set_error(seed_err);
            return false;
        }

        Slic3r::set_data_dir(dataDir);
        Slic3r::set_resources_dir(resDir);
        Slic3r::set_temporary_dir(dataDir + "/tmp");

        g_app_config = std::make_unique<AppConfig>();
        g_preset_bundle = std::make_unique<PresetBundle>();
        g_preset_bundle->setup_directories();
        g_preset_bundle->load_presets(*g_app_config, ForwardCompatibilitySubstitutionRule::EnableSilent);

        for (Preset &p : g_preset_bundle->printers) p.is_visible = true;
        for (Preset &p : g_preset_bundle->prints) p.is_visible = true;
        for (Preset &p : g_preset_bundle->filaments) p.is_visible = true;

        size_t n_printers = 0, n_filaments = 0, n_prints = 0;
        for (const Preset &p : g_preset_bundle->printers) { (void)p; ++n_printers; }
        for (const Preset &p : g_preset_bundle->filaments) { (void)p; ++n_filaments; }
        for (const Preset &p : g_preset_bundle->prints) { (void)p; ++n_prints; }
        SLICE_LOGI("PresetBundle loaded: printers=%zu filaments=%zu processes=%zu",
                   n_printers, n_filaments, n_prints);

        // Select the first printer so compatible processes & filaments are immediately populated.
        if (n_printers > 0) {
            g_preset_bundle->printers.select_preset_by_name(g_preset_bundle->printers.begin()->name, true);
            g_preset_bundle->update_compatible(PresetSelectCompatibleType::Never);
        }

        g_initialized.store(true, std::memory_order_release);
        set_error("");
        return true;
    } catch (const std::exception &e) {
        SLICE_LOGE("PresetBundle load failed: %s", e.what());
        g_preset_bundle.reset();
        set_error(e.what());
        return false;
    }
}

std::string version() {
    return SLIC3R_APP_NAME " " SLIC3R_VERSION;
}

std::string lastError() {
    std::lock_guard<std::mutex> lock(g_state.mutex);
    return g_state.error;
}

std::string printersJson() {
    std::lock_guard<std::mutex> lock(g_preset_mutex);
    if (!g_preset_bundle) return "[]";
    return presets_to_json(g_preset_bundle->printers);
}

std::string filamentsJson() {
    std::lock_guard<std::mutex> lock(g_preset_mutex);
    if (!g_preset_bundle) return "[]";
    return presets_to_json(g_preset_bundle->filaments);
}

std::string processesJson() {
    std::lock_guard<std::mutex> lock(g_preset_mutex);
    if (!g_preset_bundle) return "[]";
    return presets_to_json(g_preset_bundle->prints);
}

std::string compatiblePrintersJson() {
    std::lock_guard<std::mutex> lock(g_preset_mutex);
    if (!g_preset_bundle) return "[]";
    return presets_to_json(g_preset_bundle->printers, true);
}

std::string compatibleProcessesJson() {
    std::lock_guard<std::mutex> lock(g_preset_mutex);
    if (!g_preset_bundle) return "[]";
    return presets_to_json(g_preset_bundle->prints, true);
}

std::string compatibleFilamentsJson() {
    std::lock_guard<std::mutex> lock(g_preset_mutex);
    if (!g_preset_bundle) return "[]";
    return presets_to_json(g_preset_bundle->filaments, true);
}

bool selectPrinter(const std::string &printerName) {
    std::lock_guard<std::mutex> lock(g_preset_mutex);
    if (!g_preset_bundle) return false;
    try {
        bool ok = g_preset_bundle->printers.select_preset_by_name(printerName, true);
        if (ok) g_preset_bundle->update_compatible(PresetSelectCompatibleType::Never);
        return ok;
    } catch (const std::exception &e) {
        SLICE_LOGE("selectPrinter failed: %s", e.what());
        return false;
    }
}

bool selectProcess(const std::string &processName) {
    std::lock_guard<std::mutex> lock(g_preset_mutex);
    if (!g_preset_bundle) return false;
    try {
        bool ok = g_preset_bundle->prints.select_preset_by_name(processName, true);
        if (ok) g_preset_bundle->update_compatible(PresetSelectCompatibleType::Never);
        return ok;
    } catch (const std::exception &e) {
        SLICE_LOGE("selectProcess failed: %s", e.what());
        return false;
    }
}

std::string inspectModel(const std::string &modelPath) {
    try {
        DynamicPrintConfig cfg;
        ConfigSubstitutionContext subs(ForwardCompatibilitySubstitutionRule::EnableSilent);
        try {
            Model::read_from_file(modelPath, &cfg, &subs, LoadStrategy::LoadConfig | LoadStrategy::Silence);
        } catch (const std::exception &) {
            if (cfg.empty()) throw;
        }
        const size_t n = embedded_filament_count(cfg);
        const auto *colors = cfg.option<ConfigOptionStrings>("filament_colour");
        const auto *types = cfg.option<ConfigOptionStrings>("filament_type");
        const auto *presets = cfg.option<ConfigOptionStrings>("filament_settings_id");
        std::string arr;
        for (size_t i = 0; i < n; ++i) {
            std::string color = (colors && i < colors->values.size()) ? colors->values[i] : "";
            std::string type = (types && i < types->values.size()) ? types->values[i] : "";
            std::string preset = (presets && i < presets->values.size()) ? presets->values[i] : "";
            if (!color.empty() && color[0] != '#') color = "#" + color;
            if (!arr.empty()) arr += ",";
            arr += "{\"type\":\"" + json_escape(type) + "\",\"color\":\"" + json_escape(color) +
                   "\",\"preset\":\"" + json_escape(preset) + "\"}";
        }
        return "{\"multi\":" + std::string(n > 1 ? "true" : "false") + ",\"filaments\":[" + arr + "]}";
    } catch (const std::exception &e) {
        return "{\"error\":\"" + json_escape(e.what()) + "\"}";
    }
}

PreviewMeshResult parsePreview(const std::string &modelPath, int targetTris) {
    PreviewMeshResult out;
    try {
        preview::Preview pv;
        std::string err;
        if (!preview::parse_preview(modelPath, targetTris, pv, err)) {
            out.error = err;
            return out;
        }
        const size_t vc = pv.positions.size() / 3;
        const size_t tc = pv.indices.size() / 3;
        if (vc == 0 || tc == 0) {
            out.error = "Empty mesh";
            return out;
        }
        float mn[3] = {FLT_MAX, FLT_MAX, FLT_MAX};
        float mx[3] = {-FLT_MAX, -FLT_MAX, -FLT_MAX};
        for (size_t v = 0; v < vc; ++v) {
            for (int k = 0; k < 3; ++k) {
                const float f = pv.positions[v * 3 + k];
                if (f < mn[k]) mn[k] = f;
                if (f > mx[k]) mx[k] = f;
            }
        }
        out.ok = true;
        out.positions = std::move(pv.positions);
        out.normals = std::move(pv.normals);
        out.indices = std::move(pv.indices);
        out.bbox = {mn[0], mn[1], mn[2], mx[0], mx[1], mx[2]};
        out.partRows.reserve(pv.parts.size() * 10);
        out.partNames.reserve(pv.parts.size());
        for (const preview::PartGeometry &p : pv.parts) {
            out.partRows.insert(out.partRows.end(), {
                static_cast<float>(p.vertex_start),
                static_cast<float>(p.vertex_count),
                static_cast<float>(p.index_start),
                static_cast<float>(p.index_count),
                p.bbox[0], p.bbox[1], p.bbox[2], p.bbox[3], p.bbox[4], p.bbox[5],
            });
            out.partNames.push_back(p.name);
        }
        if (pv.tri_ext.size() == tc) {
            out.triExt = std::move(pv.tri_ext);
        }
        return out;
    } catch (const std::exception &e) {
        out.error = e.what();
        return out;
    }
}

bool slice(const std::string &modelPath,
           const std::string &iniConfig,
           const std::string &outPath,
           SliceProgressFn onProgress,
           void *context) {
    DynamicPrintConfig config = DynamicPrintAndCLIConfig::full_print_config();
    return launch_slice(modelPath, std::move(config), iniConfig, outPath, 1, false, onProgress, context);
}

bool sliceWithPreset(const std::string &modelPath,
                     const std::string &printerName,
                     const std::string &filamentName,
                     const std::string &processName,
                     const std::string &outPath,
                     SliceProgressFn onProgress,
                     void *context) {
    return sliceWithOverrides(modelPath, printerName, filamentName, processName,
                              "", "", outPath, onProgress, context);
}

bool sliceWithFilaments(const std::string &modelPath,
                        const std::string &printerName,
                        const std::vector<std::string> &filamentNames,
                        const std::string &processName,
                        const std::string &overridesIni,
                        bool multiColour,
                        const std::string &outPath,
                        SliceProgressFn onProgress,
                        void *context) {
    std::vector<std::string> requested;
    for (const std::string &f : filamentNames)
        if (!f.empty()) requested.push_back(f);
    if (requested.empty()) {
        set_error("No filament preset provided");
        return false;
    }
    DynamicPrintConfig config;
    size_t active_presets = 1;
    {
        std::lock_guard<std::mutex> lock(g_preset_mutex);
        if (!g_preset_bundle) {
            set_error("PresetBundle not loaded");
            return false;
        }
        try {
            bool ok_p = g_preset_bundle->printers.select_preset_by_name(printerName, true);
            bool ok_f = g_preset_bundle->filaments.select_preset_by_name(requested[0], true);
            bool ok_r = g_preset_bundle->prints.select_preset_by_name(processName, true);
            if (!ok_p || !ok_f || !ok_r) {
                set_error("Preset not found (printer=" + std::to_string(ok_p) +
                          " filament=" + std::to_string(ok_f) +
                          " process=" + std::to_string(ok_r) + ")");
                return false;
            }
            const std::string primary = g_preset_bundle->filaments.get_selected_preset_name();
            std::vector<std::string> filaments = {primary};
            for (size_t i = 1; i < requested.size(); ++i) {
                const std::string &req = requested[i];
                if (req == primary) {
                    filaments.push_back(primary);
                } else if (g_preset_bundle->filaments.select_preset_by_name(req, true)) {
                    filaments.push_back(g_preset_bundle->filaments.get_selected_preset_name());
                } else {
                    SLICE_LOGE("Filament preset #%zu not found: %s (falling back to %s)",
                               i + 1, req.c_str(), primary.c_str());
                    filaments.push_back(primary);
                }
            }
            g_preset_bundle->filaments.select_preset_by_name(primary, true);
            const auto *nozzles = g_preset_bundle->printers.get_edited_preset().config
                .option<ConfigOptionFloats>("nozzle_diameter", false);
            const size_t heads = nozzles ? std::max<size_t>(1, nozzles->values.size()) : 1;
            while (filaments.size() < heads) filaments.push_back(primary);
            active_presets = filaments.size();
            g_preset_bundle->filament_presets = std::move(filaments);
            SLICE_LOGI("Slice presets: printer=%s process=%s filaments=%zu multi=%d",
                       printerName.c_str(), processName.c_str(), active_presets, multiColour ? 1 : 0);
            config = g_preset_bundle->full_config();
        } catch (const std::exception &e) {
            set_error(std::string("Slice config failed: ") + e.what());
            return false;
        }
    }
    return launch_slice(modelPath, std::move(config), overridesIni, outPath,
                        active_presets, multiColour, onProgress, context);
}

bool sliceWithFilamentList(const std::string &modelPath,
                           const std::string &printerName,
                           const std::string &filamentNamesNl,
                           const std::string &processName,
                           const std::string &overridesIni,
                           bool multiColour,
                           const std::string &outPath,
                           SliceProgressFn onProgress,
                           void *context) {
    std::vector<std::string> names;
    size_t pos = 0;
    while (pos <= filamentNamesNl.size()) {
        const size_t nl = filamentNamesNl.find('\n', pos);
        const size_t stop = nl == std::string::npos ? filamentNamesNl.size() : nl;
        if (stop > pos) names.push_back(filamentNamesNl.substr(pos, stop - pos));
        if (nl == std::string::npos) break;
        pos = nl + 1;
    }
    return sliceWithFilaments(modelPath, printerName, names, processName, overridesIni,
                              multiColour, outPath, onProgress, context);
}

bool sliceWithOverrides(const std::string &modelPath,
                        const std::string &printerName,
                        const std::string &filamentName,
                        const std::string &processName,
                        const std::string &overridesIni,
                        const std::string &supportFilamentName,
                        const std::string &outPath,
                        SliceProgressFn onProgress,
                        void *context) {
    std::vector<std::string> names = {filamentName};
    if (!supportFilamentName.empty()) names.push_back(supportFilamentName);
    return sliceWithFilaments(modelPath, printerName, names, processName, overridesIni,
                              names.size() > 1, outPath, onProgress, context);
}

std::vector<float> computeFlushMatrix(const std::string &printerName,
                                      const std::string &filamentNamesNl,
                                      const std::string &coloursNl) {
    auto split = [](const std::string &s) {
        std::vector<std::string> out;
        size_t pos = 0;
        while (pos <= s.size()) {
            const size_t nl = s.find('\n', pos);
            const size_t stop = nl == std::string::npos ? s.size() : nl;
            if (stop > pos) out.push_back(s.substr(pos, stop - pos));
            if (nl == std::string::npos) break;
            pos = nl + 1;
        }
        return out;
    };
    const std::vector<std::string> filaments = split(filamentNamesNl);
    std::vector<std::string> hexes = split(coloursNl);
    const size_t n = hexes.size();
    if (n < 2 || filaments.empty()) return {};

    DynamicPrintConfig config;
    size_t heads = 1;
    {
        std::lock_guard<std::mutex> lock(g_preset_mutex);
        if (!g_preset_bundle) return {};
        try {
            if (!g_preset_bundle->printers.select_preset_by_name(printerName, true)) return {};
            if (!g_preset_bundle->filaments.select_preset_by_name(filaments[0], true)) return {};
            const std::string primary = g_preset_bundle->filaments.get_selected_preset_name();
            std::vector<std::string> resolved;
            for (size_t i = 0; i < n; ++i) {
                const std::string &req = i < filaments.size() ? filaments[i] : filaments.back();
                resolved.push_back(req != primary && g_preset_bundle->filaments.select_preset_by_name(req, true)
                                       ? g_preset_bundle->filaments.get_selected_preset_name()
                                       : primary);
            }
            g_preset_bundle->filaments.select_preset_by_name(primary, true);
            const auto *nozzles = g_preset_bundle->printers.get_edited_preset().config
                .option<ConfigOptionFloats>("nozzle_diameter", false);
            heads = nozzles ? std::max<size_t>(1, nozzles->values.size()) : 1;
            while (resolved.size() < heads) resolved.push_back(primary);
            g_preset_bundle->filament_presets = std::move(resolved);
            config = g_preset_bundle->full_config();
        } catch (const std::exception &e) {
            SLICE_LOGE("computeFlushMatrix presets failed: %s", e.what());
            return {};
        }
    }
    const size_t n_active = std::max(n, heads);
    hexes.resize(n_active, hexes.back());
    config.set_key_value("filament_colour", new ConfigOptionStrings(hexes));
    bool complete = true;
    const std::vector<double> matrix = compute_flush_matrix(config, n_active, heads, complete);
    std::vector<float> block(n * n);
    for (size_t r = 0; r < n; ++r)
        for (size_t c = 0; c < n; ++c)
            block[r * n + c] = static_cast<float>(matrix[r * n_active + c]);
    return block;
}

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
                                      bool allowModelShift) {
    std::vector<std::string> requested;
    size_t pos = 0;
    while (pos <= filamentNamesNl.size()) {
        const size_t nl = filamentNamesNl.find('\n', pos);
        const size_t stop = nl == std::string::npos ? filamentNamesNl.size() : nl;
        if (stop > pos) requested.push_back(filamentNamesNl.substr(pos, stop - pos));
        if (nl == std::string::npos) break;
        pos = nl + 1;
    }
    if (!multiColour || requested.size() < 2 || modelW <= 0.0f || modelD <= 0.0f) {
        return {0.f, 0.f, 0.f, 0.f, 0.f};
    }

    DynamicPrintConfig config;
    size_t heads = 1;
    size_t n_active = requested.size();
    {
        std::lock_guard<std::mutex> lock(g_preset_mutex);
        if (!g_preset_bundle) return {};
        try {
            if (!g_preset_bundle->printers.select_preset_by_name(printerName, true)) return {};
            if (!processName.empty()) g_preset_bundle->prints.select_preset_by_name(processName, true);
            if (!g_preset_bundle->filaments.select_preset_by_name(requested[0], true)) return {};
            const std::string primary = g_preset_bundle->filaments.get_selected_preset_name();
            std::vector<std::string> resolved;
            for (const std::string &req : requested) {
                resolved.push_back(req != primary && g_preset_bundle->filaments.select_preset_by_name(req, true)
                                       ? g_preset_bundle->filaments.get_selected_preset_name()
                                       : primary);
            }
            g_preset_bundle->filaments.select_preset_by_name(primary, true);
            const auto *nozzles = g_preset_bundle->printers.get_edited_preset().config
                .option<ConfigOptionFloats>("nozzle_diameter", false);
            heads = nozzles ? std::max<size_t>(1, nozzles->values.size()) : 1;
            while (resolved.size() < heads) resolved.push_back(primary);
            n_active = resolved.size();
            g_preset_bundle->filament_presets = std::move(resolved);
            config = g_preset_bundle->full_config();
        } catch (const std::exception &e) {
            SLICE_LOGE("checkPrimeTowerFit presets failed: %s", e.what());
            return {};
        }
    }

    if (!overridesIni.empty()) {
        try {
            config.load_from_ini_string(overridesIni, ForwardCompatibilitySubstitutionRule::EnableSilent);
        } catch (const std::exception &e) {
            SLICE_LOGE("checkPrimeTowerFit overrides failed: %s", e.what());
        }
    }
    bool complete = true;
    std::vector<double> flush = compute_flush_matrix(config, n_active, heads, complete);
    if (!flush.empty()) {
        apply_user_flush_cells(overridesIni, n_active, heads, flush);
        config.set_key_value("flush_volumes_matrix", new ConfigOptionFloats(flush));
    }

    const SlicePilotTowerFitResult res = slicepilot_check_prime_tower_fit(
        config, requested.size(), modelW, modelD, modelH, modelOffsetX, modelOffsetY, allowModelShift);
    return {
        static_cast<float>(static_cast<int>(res.status)),
        static_cast<float>(res.shift_dx),
        static_cast<float>(res.shift_dy),
        static_cast<float>(res.tower_w),
        static_cast<float>(res.tower_d),
    };
}

void cancel() {
    g_state.cancel_requested.store(true, std::memory_order_release);
    std::lock_guard<std::mutex> lock(g_state.mutex);
    if (g_state.print_raw) g_state.print_raw->cancel();
}

bool isRunning() {
    return g_state.running.load(std::memory_order_acquire);
}

static float clamp_scale_factor(float s) {
    if (!std::isfinite(s) || s <= 0.0f) return 1.0f;
    return std::max(0.05f, std::min(10.0f, s));
}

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
                                float scaleZ) {
    std::lock_guard<std::mutex> lock(g_state.mutex);
    g_model_transform = TransformState{
        rotX, rotY, rotZ, mirrorX, mirrorY, mirrorZ, offsetX, offsetY,
        clamp_scale_factor(scaleX), clamp_scale_factor(scaleY), clamp_scale_factor(scaleZ)
    };
}

void setModelTransform(float rotX,
                       float rotY,
                       float rotZ,
                       bool mirrorX,
                       bool mirrorY,
                       bool mirrorZ,
                       float offsetX,
                       float offsetY) {
    setModelTransformWithScale(rotX, rotY, rotZ, mirrorX, mirrorY, mirrorZ, offsetX, offsetY, 1.0f, 1.0f, 1.0f);
}

void setPartPoses(const float *poses, int rowCount) {
    std::vector<PartPose> parsed;
    if (poses != nullptr && rowCount > 0 && static_cast<size_t>(rowCount) <= kMaxPartPoses) {
        parsed.reserve(static_cast<size_t>(rowCount));
        for (int r = 0; r < rowCount; ++r) {
            const float *row = poses + r * kPartPoseRowSize;
            PartPose p;
            p.rotX = row[0];
            p.rotY = row[1];
            p.rotZ = row[2];
            p.mirrorX = row[3] != 0.f;
            p.mirrorY = row[4] != 0.f;
            p.mirrorZ = row[5] != 0.f;
            p.offsetX = row[6];
            p.offsetY = row[7];
            p.print = row[8] != 0.f;
            parsed.push_back(p);
        }
    }
    std::lock_guard<std::mutex> lock(g_state.mutex);
    g_part_poses.swap(parsed);
}

void setPartPosesWithScale(const float *poses, int rowCount) {
    constexpr int kScaledRowSize = 12;
    std::vector<PartPose> parsed;
    if (poses != nullptr && rowCount > 0 && static_cast<size_t>(rowCount) <= kMaxPartPoses) {
        parsed.reserve(static_cast<size_t>(rowCount));
        for (int r = 0; r < rowCount; ++r) {
            const float *row = poses + r * kScaledRowSize;
            PartPose p;
            p.rotX = row[0];
            p.rotY = row[1];
            p.rotZ = row[2];
            p.mirrorX = row[3] != 0.f;
            p.mirrorY = row[4] != 0.f;
            p.mirrorZ = row[5] != 0.f;
            p.offsetX = row[6];
            p.offsetY = row[7];
            p.scaleX = clamp_scale_factor(row[8]);
            p.scaleY = clamp_scale_factor(row[9]);
            p.scaleZ = clamp_scale_factor(row[10]);
            p.print = row[11] != 0.f;
            parsed.push_back(p);
        }
    }
    std::lock_guard<std::mutex> lock(g_state.mutex);
    g_part_poses.swap(parsed);
}

void setAllowModelShift(bool allow) {
    std::lock_guard<std::mutex> lock(g_state.mutex);
    g_allow_model_shift = allow;
}

void clearTextModifiers() {
    std::lock_guard<std::mutex> lock(g_state.mutex);
    g_text_modifiers.clear();
    SLICE_LOGI("Text modifiers cleared");
}

bool addTextModifier(int partIndex,
                     const std::string &text,
                     const std::string &fontPath,
                     float sizeMm,
                     float depthMm,
                     bool engrave,
                     int extruder,
                     const float *matrix16) {
    if (text.empty() || fontPath.empty() || matrix16 == nullptr) return false;
    TextModifierSpec spec;
    spec.part_index = partIndex;
    spec.text = text;
    spec.font_path = fontPath;
    spec.size_mm = sizeMm;
    spec.depth_mm = depthMm;
    spec.engrave = engrave;
    spec.extruder = extruder;
    for (int k = 0; k < 16; ++k) spec.matrix[k] = matrix16[k];
    size_t count = 0;
    {
        std::lock_guard<std::mutex> lock(g_state.mutex);
        if (g_text_modifiers.size() >= kMaxTextModifiers) return false;
        g_text_modifiers.push_back(std::move(spec));
        count = g_text_modifiers.size();
    }
    SLICE_LOGI("Text modifiers set: %zu stamp(s)", count);
    return true;
}

void setTextSurface(const float *positions, int positionCount, const int *indices, int indexCount) {
    std::shared_ptr<const TextSurfaceMesh> next;
    if (positions != nullptr && indices != nullptr && positionCount >= 0 && indexCount >= 0) {
        auto mesh = std::make_shared<TextSurfaceMesh>();
        mesh->positions.assign(positions, positions + positionCount);
        mesh->indices.assign(indices, indices + indexCount);
        next = std::move(mesh);
    }
    std::lock_guard<std::mutex> lock(g_text_surface_mutex);
    g_text_surface = std::move(next);
}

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
                                   int indexCount) {
    TextPreviewResult result;
    try {
        std::shared_ptr<const TextSurfaceMesh> surface;
        double raw_to_local[16];
        bool have_matrix = false;
        if (localMatrix16 != nullptr) {
            const Transform3d local = matrix_from_column_major(localMatrix16);
            if (std::abs(local.linear().determinant()) > 1e-12) {
                // raw -> text-local = local^-1 * T(-pivot), matching the preview's
                // world = objWorld * T(pivot) * local.
                Transform3d to_local = local.inverse() * Eigen::Translation3d(-pivotX, -pivotY, -pivotZ);
                for (int c = 0; c < 4; ++c)
                    for (int r = 0; r < 4; ++r) raw_to_local[c * 4 + r] = to_local.matrix()(r, c);
                have_matrix = true;
            }
        }
        if (have_matrix) {
            std::lock_guard<std::mutex> lock(g_text_surface_mutex);
            surface = g_text_surface;
        }
        size_t begin = 0;
        size_t end = 0;
        if (surface) {
            const size_t total = surface->indices.size();
            begin = indexOffset > 0 ? std::min(static_cast<size_t>(indexOffset), total) : 0;
            end = indexCount >= 0 ? std::min(begin + static_cast<size_t>(indexCount), total) : total;
        }

        float bbox[6] = {0};
        TextFitReport fit;
        std::string err;
        if (!build_text_preview_arrays(
                text, fontPath, sizeMm, depthMm, engrave,
                surface ? &surface->positions : nullptr,
                surface ? &surface->indices : nullptr,
                begin, end,
                surface ? raw_to_local : nullptr,
                result.positions, result.normals, result.indices, bbox, fit, err)) {
            SLICE_LOGE("buildTextPreview failed: %s", err.c_str());
            result.error = err;
            return result;
        }
        result.bbox.assign(bbox, bbox + 6);
        if (surface) {
            float fit_arr[6];
            fit.to_array(fit_arr);
            result.fit.assign(fit_arr, fit_arr + 6);
        }
        result.ok = true;
    } catch (const std::exception &e) {
        SLICE_LOGE("buildTextPreview crashed: %s", e.what());
        result = TextPreviewResult();
        result.error = e.what();
    }
    return result;
}

}  // namespace slicepilot
