#!/usr/bin/env bash
# Build the prebuilt native dependency prefix for arm64-apple-ios.
#
# Supports BOTH macOS (Xcode iPhoneOS SDK, e.g. local Mac or GitHub Actions macos-15)
# and Linux (xtool Darwin SDK cross-compilation).
#
# Usage:
#   ./build-deps.sh {headers|tbb|boost|expat|qhull|nlopt|libnoise|jpeg|png|freetype|blosc|openssl|occt|openvdb|quick|all}
#   DEPS_SRC_DIR=/path/to/src ./build-deps.sh all
#
# Output: prefix/ios-arm64/{include,lib}  (gitignored; ios/core/CMakeLists.txt links it)

set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
TOOLCHAIN_FILE="$HERE/toolchain-arm64-apple-ios.cmake"
PREFIX="$HERE/prefix/ios-arm64"
SRC="${DEPS_SRC_DIR:-$HERE/deps-src}"
OS_NAME="$(uname -s)"

if [ "$OS_NAME" = "Darwin" ]; then
  JOBS="${JOBS:-$(sysctl -n hw.ncpu)}"
  CLANG="${CLANG:-$(xcrun --sdk iphoneos --find clang)}"
  CLANGXX="${CLANGXX:-$(xcrun --sdk iphoneos --find clang++)}"
  SDK="${IOS_SDK:-$(xcrun --sdk iphoneos --show-sdk-path)}"
else
  JOBS="${JOBS:-$(nproc)}"
  if ! command -v cmake >/dev/null 2>&1; then
    for _bin in "$HOME"/Android/Sdk/cmake/*/bin; do
      [ -x "$_bin/cmake" ] && export PATH="$_bin:$PATH"
    done
  fi
  CLANG="${CLANG:-$(command -v clang || echo "$HOME/.local/bin/clang")}"
  CLANGXX="${CLANGXX:-$(command -v clang++ || echo "$HOME/.local/bin/clang++")}"
  SDK="${IOS_SDK:-}"
  if [ -z "$SDK" ]; then
    for bundle in "$HOME"/.swiftpm/swift-sdks/*.artifactbundle; do
      [ -d "$bundle" ] || continue
      for sdk in "$bundle"/Developer/Platforms/iPhoneOS.platform/Developer/SDKs/iPhoneOS*.sdk; do
        [ -d "$sdk" ] && SDK="$sdk"
      done
    done
  fi
fi

command -v cmake >/dev/null 2>&1 || { echo "no cmake found (set PATH or install cmake)"; exit 1; }
[ -n "$SDK" ] || { echo "no iPhoneOS SDK found (set IOS_SDK)"; exit 1; }
[ -x "$CLANG" ] || { echo "no clang found (set CLANG)"; exit 1; }
TARGET="arm64-apple-ios17.0"

# --- upstream versions (aligned with android/native-build/build.sh) ---
V_CEREAL=1.3.0
V_EIGEN=5.0.1
V_CGAL=6.2.1
V_ONETBB=2021.5.0
V_BOOST=1.84.0
V_EXPAT=2.5.0
V_QHULL=8.0.2
V_NLOPT=2.5.0
V_LIBNOISE=Orca-deps-libnoise-1.0
V_JPEG=libjpeg-turbo-3.0.1
V_LIBPNG=1.6.44
V_FREETYPE=freetype-2.12.1
V_BLOSC=c-blosc-1.17.0-tm
V_OPENSSL=openssl-openssl-3.1.8
V_OCCT=occt-7.6.0
V_OPENVDB=openvdb-a68fd58d0e2b85f01adeb8b13d7555183ab10aa5

fetch() {
  local dir="$1" url="$2" kind="$3" extracted="${4:-$1}"
  [ -d "$SRC/$dir" ] && return 0
  mkdir -p "$SRC"
  echo "  downloading $dir"
  case "$kind" in
    tar)    curl -fsSL --retry 3 -o "$SRC/$dir.tar.gz" "$url" && tar xzf "$SRC/$dir.tar.gz" -C "$SRC" ;;
    tarxz)  curl -fsSL --retry 3 -o "$SRC/$dir.tar.xz" "$url" && tar xJf "$SRC/$dir.tar.xz" -C "$SRC" ;;
    zip)    curl -fsSL --retry 3 -o "$SRC/$dir.zip" "$url" && unzip -q "$SRC/$dir.zip" -d "$SRC" ;;
  esac
  [ -d "$SRC/$dir" ] || [ ! -d "$SRC/$extracted" ] || mv "$SRC/$extracted" "$SRC/$dir"
  [ -d "$SRC/$dir" ] || { echo "  ERROR: $url did not provide $SRC/$dir" >&2; return 1; }
}

common_cmake() {
  local src="$1" build="$2"; shift 2
  rm -rf "$build" && mkdir -p "$build"
  cmake -S "$src" -B "$build" \
    -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN_FILE" \
    -DIOS_SDK="$SDK" \
    -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_INSTALL_PREFIX="$PREFIX" \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DCMAKE_POLICY_VERSION_MINIMUM=3.5 \
    -DCMAKE_POLICY_DEFAULT_CMP0057=NEW \
    -DCMAKE_PREFIX_PATH="$PREFIX" \
    -DCMAKE_FIND_ROOT_PATH="$SDK;$PREFIX" \
    "$@"
}

build_header_only() {
  echo ">>> header-only: cereal $V_CEREAL, eigen $V_EIGEN, cgal $V_CGAL"
  fetch "cereal-$V_CEREAL" "https://github.com/USCiLab/cereal/archive/refs/tags/v${V_CEREAL}.zip" zip "cereal-${V_CEREAL}"
  fetch "eigen-$V_EIGEN" "https://gitlab.com/libeigen/eigen/-/archive/${V_EIGEN}/eigen-${V_EIGEN}.tar.gz" tar "eigen-${V_EIGEN}"
  fetch "CGAL-$V_CGAL" "https://github.com/CGAL/cgal/releases/download/v${V_CGAL}/CGAL-${V_CGAL}.tar.xz" tarxz "CGAL-${V_CGAL}"
  mkdir -p "$PREFIX/include"
  cp -R "$SRC/cereal-$V_CEREAL/include/cereal" "$PREFIX/include/"
  cp -R "$SRC/eigen-$V_EIGEN/Eigen" "$PREFIX/include/"
  rm -rf "$PREFIX/include/CGAL" && cp -R "$SRC/CGAL-$V_CGAL/include/CGAL" "$PREFIX/include/"
}

build_tbb() {
  echo ">>> tbb $V_ONETBB"
  fetch "oneTBB-$V_ONETBB" "https://github.com/oneapi-src/oneTBB/archive/refs/tags/v$V_ONETBB.tar.gz" tar
  common_cmake "$SRC/oneTBB-$V_ONETBB" "$SRC/oneTBB-$V_ONETBB/build" \
    -DTBB_TEST=OFF -DBUILD_SHARED_LIBS=OFF -DTBB_INSTALL=ON -DTBBMALLOC_BUILD=ON
  cmake --build "$SRC/oneTBB-$V_ONETBB/build" -j"$JOBS" && cmake --install "$SRC/oneTBB-$V_ONETBB/build"
}

build_boost() {
  echo ">>> boost $V_BOOST"
  fetch "boost-$V_BOOST" "https://archives.boost.io/release/${V_BOOST}/source/boost_${V_BOOST//./_}.tar.gz" tar "boost_1_84_0"
  cd "$SRC/boost-$V_BOOST"
  [ -x ./b2 ] || ./bootstrap.sh --with-toolset=clang >/dev/null
  cat > "$HERE/boost-user-config.jam" <<EOF
using clang : ios : $CLANGXX :
    <arch>arm
    <address-model>64
    <target-os>iphone
    <cflags>"-target $TARGET -isysroot $SDK"
    <cxxflags>"-target $TARGET -isysroot $SDK"
    ;
EOF
  ./b2 --user-config="$HERE/boost-user-config.jam" \
    toolset=clang-ios target-os=iphone address-model=64 \
    variant=release link=static runtime-link=static \
    cflags=-fPIC cxxflags=-fPIC \
    --with-system --with-filesystem --with-thread --with-log --with-locale \
    --with-regex --with-chrono --with-atomic --with-date_time --with-iostreams \
    --with-program_options --with-nowide \
    -j"$JOBS" -q install --prefix="$PREFIX"
  cd "$HERE"
}

build_expat() {
  echo ">>> expat $V_EXPAT"
  fetch "expat-$V_EXPAT" "https://github.com/libexpat/libexpat/releases/download/R_${V_EXPAT//./_}/expat-$V_EXPAT.tar.gz" tar
  common_cmake "$SRC/expat-$V_EXPAT" "$SRC/expat-$V_EXPAT/build" \
    -DEXPAT_BUILD_TESTS=OFF -DEXPAT_BUILD_TOOLS=OFF -DEXPAT_BUILD_EXAMPLES=OFF \
    -DEXPAT_SHARED_LIBS=OFF
  cmake --build "$SRC/expat-$V_EXPAT/build" -j"$JOBS" && cmake --install "$SRC/expat-$V_EXPAT/build"
}

build_qhull() {
  echo ">>> qhull $V_QHULL"
  fetch "qhull-$V_QHULL" "https://github.com/qhull/qhull/archive/refs/tags/v${V_QHULL}.tar.gz" tar
  common_cmake "$SRC/qhull-$V_QHULL" "$SRC/qhull-$V_QHULL/build-ios" \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_STATIC_LIBS=ON -DBUILD_TESTING=OFF \
    -DBUNDLEDIR=bin -DCMAKE_INSTALL_BUNDLEDIR=bin -DCMAKE_MACOSX_BUNDLE=OFF
  cmake --build "$SRC/qhull-$V_QHULL/build-ios" -j"$JOBS" --target qhullstatic qhullstatic_r qhullcpp
  mkdir -p "$PREFIX/lib" "$PREFIX/include/libqhull" "$PREFIX/include/libqhull_r" "$PREFIX/include/libqhullcpp"
  for _lib in libqhullstatic.a libqhullstatic_r.a libqhullcpp.a; do
    _found="$(find "$SRC/qhull-$V_QHULL/build-ios" -name "$_lib" -print -quit)"
    if [ -n "$_found" ]; then cp -f "$_found" "$PREFIX/lib/$_lib"; fi
  done
  for _d in libqhull libqhull_r libqhullcpp; do
    if [ -d "$SRC/qhull-$V_QHULL/src/$_d" ]; then
      find "$SRC/qhull-$V_QHULL/src/$_d" -maxdepth 1 -name '*.h' -exec cp -f {} "$PREFIX/include/$_d/" \;
    fi
  done
}

build_nlopt() {
  echo ">>> nlopt $V_NLOPT"
  fetch "nlopt-$V_NLOPT" "https://github.com/stevengj/nlopt/archive/refs/tags/v${V_NLOPT}.tar.gz" tar
  common_cmake "$SRC/nlopt-$V_NLOPT" "$SRC/nlopt-$V_NLOPT/build" \
    -DNLOPT_CXX=OFF -DNLOPT_PYTHON=OFF -DNLOPT_OCTAVE=OFF -DNLOPT_GUILE=OFF -DNLOPT_TESTS=OFF \
    -DBUILD_SHARED_LIBS=OFF
  cmake --build "$SRC/nlopt-$V_NLOPT/build" -j"$JOBS" --target nlopt && cmake --install "$SRC/nlopt-$V_NLOPT/build"
}

build_libnoise() {
  echo ">>> libnoise"
  fetch "$V_LIBNOISE" "https://github.com/SoftFever/Orca-deps-libnoise/archive/refs/tags/1.0.tar.gz" tar "Orca-deps-libnoise-1.0"
  common_cmake "$SRC/$V_LIBNOISE" "$SRC/$V_LIBNOISE/build"
  cmake --build "$SRC/$V_LIBNOISE/build" -j"$JOBS" && cmake --install "$SRC/$V_LIBNOISE/build"
}

build_libpng() {
  echo ">>> libpng $V_LIBPNG"
  fetch "libpng-$V_LIBPNG" "https://download.sourceforge.net/libpng/libpng16/${V_LIBPNG}/libpng-${V_LIBPNG}.tar.gz" tar
  common_cmake "$SRC/libpng-$V_LIBPNG" "$SRC/libpng-$V_LIBPNG/build" \
    -DPNG_SHARED=OFF -DPNG_TESTS=OFF -DPNG_TOOLS=OFF
  cmake --build "$SRC/libpng-$V_LIBPNG/build" -j"$JOBS" --target png_static
  mkdir -p "$PREFIX/lib" "$PREFIX/include"
  cp -f "$SRC/libpng-$V_LIBPNG/build/libpng16.a" "$PREFIX/lib/libpng16.a"
  cp -f "$SRC/libpng-$V_LIBPNG/build/libpng.a"    "$PREFIX/lib/libpng.a"
  for _h in png.h pngconf.h pnglibconf.h; do
    if [ -f "$SRC/libpng-$V_LIBPNG/$_h" ]; then cp -f "$SRC/libpng-$V_LIBPNG/$_h" "$PREFIX/include/$_h"; fi
    if [ -f "$SRC/libpng-$V_LIBPNG/build/$_h" ]; then cp -f "$SRC/libpng-$V_LIBPNG/build/$_h" "$PREFIX/include/$_h"; fi
  done
}

build_jpeg() {
  echo ">>> jpeg (libjpeg-turbo)"
  fetch "$V_JPEG" "https://github.com/libjpeg-turbo/libjpeg-turbo/archive/refs/tags/3.0.1.zip" zip
  common_cmake "$SRC/$V_JPEG" "$SRC/$V_JPEG/build" \
    -DENABLE_SHARED=OFF -DENABLE_STATIC=ON -DWITH_JPEG8=ON -DWITH_TESTS=OFF
  cmake --build "$SRC/$V_JPEG/build" -j"$JOBS" --target jpeg-static turbojpeg-static
  mkdir -p "$PREFIX/lib" "$PREFIX/include"
  cp -f "$SRC/$V_JPEG/build/libjpeg.a" "$PREFIX/lib/libjpeg.a"
  if [ -f "$SRC/$V_JPEG/build/libturbojpeg.a" ]; then
    cp -f "$SRC/$V_JPEG/build/libturbojpeg.a" "$PREFIX/lib/libturbojpeg.a"
  fi
  for _h in jconfig.h jerror.h jmorecfg.h jpeglib.h turbojpeg.h; do
    if [ -f "$SRC/$V_JPEG/$_h" ]; then cp -f "$SRC/$V_JPEG/$_h" "$PREFIX/include/$_h"; fi
    if [ -f "$SRC/$V_JPEG/build/$_h" ]; then cp -f "$SRC/$V_JPEG/build/$_h" "$PREFIX/include/$_h"; fi
  done
}

build_freetype() {
  echo ">>> freetype"
  fetch "$V_FREETYPE" "https://github.com/SoftFever/orca_deps/releases/download/freetype-2.12.1.tar.gz/freetype-2.12.1.tar.gz" tar
  common_cmake "$SRC/$V_FREETYPE" "$SRC/$V_FREETYPE/build" \
    -DFT_DISABLE_BZIP2=ON -DFT_DISABLE_BROTLI=ON -DFT_DISABLE_HARFBUZZ=ON -DFT_DISABLE_PNG=ON \
    -DBUILD_SHARED_LIBS=OFF -DSKIP_PROGRAMS=ON
  cmake --build "$SRC/$V_FREETYPE/build" -j"$JOBS" && cmake --install "$SRC/$V_FREETYPE/build"
}

build_blosc() {
  echo ">>> blosc"
  fetch "$V_BLOSC" "https://github.com/tamasmeszaros/c-blosc/archive/refs/heads/v1.17.0_tm.zip" zip "c-blosc-1.17.0_tm"
  local sp_flags="-target $TARGET -miphoneos-version-min=${DEPLOYMENT:-17.0}"
  common_cmake "$SRC/$V_BLOSC" "$SRC/$V_BLOSC/build" \
    -DBUILD_SHARED=OFF -DBUILD_STATIC=ON -DBUILD_TESTS=OFF -DBUILD_BENCHMARKS=OFF \
    -DDEPRECATE_HARD=OFF -DPREFER_EXTERNAL_ZLIB=ON -DCMAKE_C_STANDARD=11 \
    -DCMAKE_C_FLAGS="-D_GNU_SOURCE -Dfdopen=fdopen $sp_flags -Wno-implicit-function-declaration -Wno-int-conversion -Wno-implicit-int"
  cmake --build "$SRC/$V_BLOSC/build" -j"$JOBS" && cmake --install "$SRC/$V_BLOSC/build"
}

build_openssl() {
  echo ">>> openssl"
  fetch "$V_OPENSSL" "https://github.com/openssl/openssl/archive/refs/tags/openssl-3.1.8.tar.gz" tar
  cd "$SRC/$V_OPENSSL"
  rm -rf "$PREFIX/ssl"
  ./Configure ios64 --prefix="$PREFIX" --openssldir="$PREFIX/ssl" no-shared no-tests no-engine 1>/dev/null
  make -j"$JOBS" build_libs 1>/dev/null
  make -j1 install_sw 1>/dev/null
  cd "$HERE"
}

build_occt() {
  echo ">>> occt"
  fetch "$V_OCCT" "https://github.com/Open-Cascade-SAS/OCCT/archive/refs/tags/V7_6_0.zip" zip "OCCT-7_6_0"
  common_cmake "$SRC/$V_OCCT" "$SRC/$V_OCCT/build" \
    -DCMAKE_CXX_STANDARD=17 -DBUILD_LIBRARY_TYPE=Static \
    -DUSE_TBB=OFF -DUSE_FFMPEG=OFF -DUSE_VTK=OFF -DBUILD_DOC_Overview=OFF \
    -DBUILD_MODULE_ApplicationFramework=OFF -DBUILD_MODULE_Draw=OFF \
    -DBUILD_MODULE_FoundationClasses=OFF -DBUILD_MODULE_ModelingAlgorithms=OFF \
    -DBUILD_MODULE_ModelingData=OFF -DBUILD_MODULE_Visualization=OFF \
    -DUSE_FREETYPE=ON -DFREETYPE_DIR="$PREFIX" -DBUILD_TESTING=OFF
  cmake --build "$SRC/$V_OCCT/build" -j"$JOBS" && cmake --install "$SRC/$V_OCCT/build"
}

build_openvdb() {
  echo ">>> openvdb"
  fetch "$V_OPENVDB" "https://github.com/AcademySoftwareFoundation/openvdb/archive/a68fd58d0e2b85f01adeb8b13d7555183ab10aa5.tar.gz" tar
  ( cd "$SRC/$V_OPENVDB" && git apply --verbose --ignore-space-change --whitespace=fix \
      "$HERE/patches/0001-openvdb-clang19.patch" ) 2>/dev/null || echo "(patch already applied or skipped)"
  common_cmake "$SRC/$V_OPENVDB" "$SRC/$V_OPENVDB/build" \
    -DOPENVDB_BUILD_PYTHON_MODULE=OFF -DOPENVDB_CORE_SHARED=OFF \
    -DTBB_ROOT="$PREFIX" \
    -DCMAKE_FIND_ROOT_PATH_MODE_INCLUDE=BOTH -DCMAKE_FIND_ROOT_PATH_MODE_LIBRARY=BOTH \
    -DUSE_BLOSC="$([ -f "$PREFIX/lib/libblosc.a" ] && echo ON || echo OFF)" \
    -DOPENVDB_CORE_STATIC=ON -DOPENVDB_ENABLE_RPATH=OFF -DTBB_STATIC=ON \
    -DOPENVDB_BUILD_VDB_PRINT=OFF -DDISABLE_DEPENDENCY_VERSION_CHECKS=ON \
    -DBoost_DIR="$PREFIX/lib/cmake/Boost-1.84.0" \
    -DBoost_USE_STATIC_LIBS=ON -DBoost_USE_STATIC_RUNTIME=ON
  cmake --build "$SRC/$V_OPENVDB/build" -j"$JOBS" && cmake --install "$SRC/$V_OPENVDB/build"
}

target="${1:-}"
[ -n "$target" ] || { echo "usage: $0 {headers|tbb|boost|expat|qhull|nlopt|libnoise|jpeg|png|freetype|blosc|openssl|occt|openvdb|quick|all}"; exit 1; }
mkdir -p "$PREFIX/lib" "$PREFIX/include"
case "$target" in
  headers) build_header_only ;;
  tbb) build_tbb ;;
  boost) build_boost ;;
  expat) build_expat ;;
  qhull) build_qhull ;;
  nlopt) build_nlopt ;;
  libnoise) build_libnoise ;;
  jpeg) build_jpeg ;;
  png) build_libpng ;;
  freetype) build_freetype ;;
  blosc) build_blosc ;;
  openssl) build_openssl ;;
  occt) build_occt ;;
  openvdb) build_openvdb ;;
  quick) build_header_only; build_tbb; build_expat; build_qhull; build_nlopt; build_libnoise; build_jpeg; build_libpng; build_freetype; build_blosc ;;
  all) build_header_only; build_tbb; build_expat; build_qhull; build_nlopt; build_libnoise; build_jpeg; build_libpng; build_freetype; build_blosc; build_boost; build_occt; build_openvdb ;;
  *) echo "unknown target: $target"; exit 1 ;;
esac
echo ">>> $target OK -> $PREFIX"
