// Orca 2.5 texture import / texture-to-colour paths need assimp and OpenCV, which are not
// built for mobile. These stubs keep the API linkable: glTF/FBX import reports failure, and
// texture painting is a no-op. OBJ/STL/3MF/STEP loading does not go through here.
#include "libslic3r/TexturePainting.hpp"
#include "libslic3r/Format/AssimpImport.hpp"

namespace Slic3r {

bool load_assimp_textured_model(const std::string &, TexturedMesh &, std::string *error_message)
{
    if (error_message) *error_message = "glTF/FBX import is not supported in this build";
    return false;
}

bool texture_to_painting(const TexturedMesh &, PaintedMesh &, const TexturePaintingSettings &,
                         PaintProgressCallback, PaintCancelCallback)
{
    return false;
}

bool face_colors_to_painting(const TexturedMesh &, PaintedMesh &, const TexturePaintingSettings &,
                             PaintProgressCallback, PaintCancelCallback)
{
    return false;
}

std::vector<FilamentMatch> match_clusters_to_filaments(const std::vector<std::array<std::size_t, 3>> &,
                                                       const std::vector<std::array<float, 4>> &,
                                                       const std::vector<std::string> &)
{
    return {};
}

double compute_delta_e(const std::array<std::size_t, 3> &, const std::array<float, 4> &) { return 0.0; }

bool apply_painted_mesh_to_volume(const PaintedMesh &, const std::vector<FilamentMatch> &, ModelVolume &)
{
    return false;
}

bool decode_texture_to_pixels(const TextureImage &, std::vector<unsigned char> &, int &out_w, int &out_h)
{
    out_w = out_h = 0;
    return false;
}

bool sample_original_face_colors(const TexturedMesh &, std::vector<std::array<std::size_t, 3>> &out)
{
    out.clear();
    return false;
}

} // namespace Slic3r
