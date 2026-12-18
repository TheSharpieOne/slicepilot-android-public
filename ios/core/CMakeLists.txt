# iOS CMake entry point for the shared C++ libslic3r engine (`libslice_core_ios.a`).
#
# Works on BOTH macOS (Xcode iPhoneOS SDK, e.g. local Mac or GitHub Actions macos-15)
# and Linux (xtool Darwin SDK cross-compilation).
#
# Build (from ios/core):
#   cmake -S . -B build -G Ninja \
#         -DCMAKE_TOOLCHAIN_FILE=toolchain-arm64-apple-ios.cmake \
#         -DSLICE_IOS_BUILD_DEPS=ON
#   cmake --build build -j

cmake_minimum_required(VERSION 3.18)
project(slice_core_ios CXX C)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

get_filename_component(REPO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../.." ABSOLUTE)
set(SRC_DIR "${REPO_ROOT}/src")
set(LIBSLIC3R_DIR "${SRC_DIR}/libslic3r")
set(DEPS_SRC "${REPO_ROOT}/deps_src")
set(ANDROID_CORE_DIR "${REPO_ROOT}/android/core")
set(COMPAT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/compat")

# ---------------------------------------------------------------------------
# Dependency prefixes
# ---------------------------------------------------------------------------
# IOS_PREFIX (ios/core/prefix/ios-arm64, built by build-deps.sh) contains all iOS static
# libraries and headers (including header-only cereal/Eigen/CGAL when built via `build-deps.sh all`).
# NATIVE_PREFIX is an optional fallback for header-only deps when reusing an existing Android prefix.
set(IOS_PREFIX "${CMAKE_CURRENT_SOURCE_DIR}/prefix/ios-arm64" CACHE PATH "iOS dependency prefix")

if(NOT NATIVE_PREFIX)
  if(IS_DIRECTORY "${IOS_PREFIX}/include/Eigen" AND IS_DIRECTORY "${IOS_PREFIX}/include/CGAL")
    set(NATIVE_PREFIX "${IOS_PREFIX}")
  else()
    foreach(_candidate IN ITEMS
            "${IOS_PREFIX}"
            "${REPO_ROOT}/android/native-build/prefix/arm64-v8a"
            "${REPO_ROOT}/android/native-build/prefix/x86_64")
      if(IS_DIRECTORY "${_candidate}/include")
        set(NATIVE_PREFIX "${_candidate}")
        break()
      endif()
    endforeach()
  endif()
endif()
if(NOT NATIVE_PREFIX OR NOT IS_DIRECTORY "${NATIVE_PREFIX}/include")
  message(FATAL_ERROR
    "No dependency header prefix found. Run ios/core/build-deps.sh headers (or all), "
    "or pass -DNATIVE_PREFIX=/path/to/prefix/<abi>.")
endif()

# ---------------------------------------------------------------------------
# Version/config header (mirrors android/core/CMakeLists.txt)
# ---------------------------------------------------------------------------
set(SLIC3R_APP_NAME "ElegooSlicer")
set(SLIC3R_APP_KEY "ElegooSlicer")
set(SLIC3R_VERSION "1.5.3-ios")
set(ELEGOOSLICER_VERSION "1.5.3-ios")
set(SoftFever_VERSION "2.5.4")
set(SLIC3R_BUILD_ID "1.5.3-ios")
set(BBL_INTERNAL_TESTING 0)
set(ORCA_CHECK_GCODE_PLACEHOLDERS 0)
set(ORCA_COMPATIBLE_VERSION "2.5.4")
set(ELEGOO_INTERNAL_TESTING 0)
set(BAMBU_COMPATIBLE_VERSION "02.06.00.51")
set(ELEGOO_ENABLE_DEBUG_OUTPUT 0)
foreach(_url_var IN ITEMS
        ELEGOO_CHINA_IOT_URL ELEGOO_GLOBAL_IOT_URL ELEGOO_CHINA_LOGIN_URL ELEGOO_GLOBAL_LOGIN_URL
        ELEGOO_CHINA_UPDATE_URL ELEGOO_GLOBAL_UPDATE_URL ELEGOO_CHINA_ONLINE_MODEL_URL
        ELEGOO_GLOBAL_ONLINE_MODEL_URL ELEGOO_CHINA_PLUGIN_UPDATE_URL ELEGOO_GLOBAL_PLUGIN_UPDATE_URL
        ELEGOO_CHINA_PROFILE_UPDATE_URL ELEGOO_GLOBAL_PROFILE_UPDATE_URL ELEGOO_CHINA_TELEMETRY_URL
        ELEGOO_GLOBAL_TELEMETRY_URL SENTRY_DSN_WIN SENTRY_DSN_MAC SENTRY_DSN_LINUX)
  set(${_url_var} "" CACHE STRING "")
endforeach()
configure_file("${LIBSLIC3R_DIR}/libslic3r_version.h.in"
               "${CMAKE_BINARY_DIR}/gen/libslic3r_version.h" @ONLY)

set(IOS_PREFIX_LIBS "")
if(IS_DIRECTORY "${IOS_PREFIX}/lib")
  file(GLOB IOS_PREFIX_LIBS "${IOS_PREFIX}/lib/*.a")
endif()

# ---------------------------------------------------------------------------
# Vendored deps
# ---------------------------------------------------------------------------
option(SLICE_IOS_BUILD_DEPS "Compile the vendored deps_src libraries for iOS" ON)

set(COMMON_DEFINITIONS
    USE_TBB
    TBB_USE_CAPTURED_EXCEPTION=0
    CGAL_DISABLE_GMP
    BOOST_ALL_NO_LIB
    SLIC3R_NO_WIN_SDL=1)

# Orca 2.5 needs CGAL >= 6.2; a prefix built before the bump still carries 5.6, so an
# unpacked CGAL 6 (CGAL_INCLUDE_DIR, or android/native-build/src/CGAL-6.2.1) goes first.
set(_cgal_src "${REPO_ROOT}/android/native-build/src/CGAL-6.2.1/include")
if(EXISTS "${_cgal_src}/CGAL/version.h")
  set(_cgal_default "${_cgal_src}")
elseif(IS_DIRECTORY "${IOS_PREFIX}/include/CGAL")
  set(_cgal_default "${IOS_PREFIX}/include")
else()
  set(_cgal_default "${NATIVE_PREFIX}/include")
endif()
set(CGAL_INCLUDE_DIR "${_cgal_default}" CACHE PATH "CGAL 6.2 headers")
file(STRINGS "${CGAL_INCLUDE_DIR}/CGAL/version.h" _cgal_nr REGEX "^#define CGAL_VERSION_NR ")
string(REGEX MATCH "[0-9]+" _cgal_nr "${_cgal_nr}")
if(NOT _cgal_nr OR _cgal_nr LESS 1060200000)
  message(FATAL_ERROR "CGAL >= 6.2 required (found ${_cgal_nr} in ${CGAL_INCLUDE_DIR}): "
    "run ios/core/build-deps.sh headers or pass -DCGAL_INCLUDE_DIR=")
endif()

set(COMMON_INCLUDES "${CGAL_INCLUDE_DIR}")
if(IS_DIRECTORY "${IOS_PREFIX}/include")
  list(APPEND COMMON_INCLUDES "${IOS_PREFIX}/include")
endif()
if(IS_DIRECTORY "${IOS_PREFIX}/include/opencascade")
  list(APPEND COMMON_INCLUDES "${IOS_PREFIX}/include/opencascade")
endif()
list(APPEND COMMON_INCLUDES
    "${COMPAT_DIR}"
    "${SRC_DIR}"
    "${LIBSLIC3R_DIR}"
    "${ANDROID_CORE_DIR}"
    "${CMAKE_BINARY_DIR}/gen"
    "${DEPS_SRC}"
    "${NATIVE_PREFIX}/include")
if(IS_DIRECTORY "${NATIVE_PREFIX}/include/opencascade")
  list(APPEND COMMON_INCLUDES "${NATIVE_PREFIX}/include/opencascade")
endif()
list(REMOVE_DUPLICATES COMMON_INCLUDES)
include_directories(${COMMON_INCLUDES})

add_library(libslic3r INTERFACE IMPORTED GLOBAL)
set_target_properties(libslic3r PROPERTIES INTERFACE_INCLUDE_DIRECTORIES "${COMMON_INCLUDES}")

set(SLICE_DEP_TARGETS "")
if(SLICE_IOS_BUILD_DEPS)
  foreach(_shim IN ITEMS Eigen3::Eigen Boost::boost NLopt::nlopt TBB::tbb TBB::tbbmalloc boost_headeronly)
    if(NOT TARGET ${_shim})
      add_library(${_shim} INTERFACE IMPORTED GLOBAL)
      set_target_properties(${_shim} PROPERTIES INTERFACE_INCLUDE_DIRECTORIES "${NATIVE_PREFIX}/include")
    endif()
  endforeach()
  if(NOT TARGET semver_includes)
    add_library(semver_includes INTERFACE IMPORTED GLOBAL)
    set_target_properties(semver_includes PROPERTIES INTERFACE_INCLUDE_DIRECTORIES "${DEPS_SRC}")
  endif()
  foreach(_dep IN ITEMS admesh clipper2 glu-libtess libigl libnest2d mcut miniz qoi semver
                        earcut nlohmann ankerl fast_float stb_dxt nanosvg)
    if(EXISTS "${DEPS_SRC}/${_dep}/CMakeLists.txt")
      add_subdirectory("${DEPS_SRC}/${_dep}" "${CMAKE_BINARY_DIR}/deps/${_dep}")
      list(APPEND SLICE_DEP_TARGETS ${_dep})
    endif()
  endforeach()
  if(TARGET Clipper2 AND NOT "Clipper2" IN_LIST SLICE_DEP_TARGETS)
    list(APPEND SLICE_DEP_TARGETS Clipper2)
  endif()
endif()

# ---------------------------------------------------------------------------
# The engine
# ---------------------------------------------------------------------------
set(CGAL_SOURCES
    "${LIBSLIC3R_DIR}/CutSurface.cpp"
    "${LIBSLIC3R_DIR}/IntersectionPoints.cpp"
    "${LIBSLIC3R_DIR}/MeshBoolean.cpp"
    "${LIBSLIC3R_DIR}/MeshRepair.cpp"
    "${LIBSLIC3R_DIR}/TryCatchSignal.cpp"
    "${LIBSLIC3R_DIR}/Triangulation.cpp")

add_library(libslic3r_cgal STATIC ${CGAL_SOURCES})

file(GLOB_RECURSE SLIC3R_SOURCES "${LIBSLIC3R_DIR}/*.cpp")
list(REMOVE_ITEM SLIC3R_SOURCES
    "${LIBSLIC3R_DIR}/Format/DRC.cpp"
    "${LIBSLIC3R_DIR}/GCodeSender.cpp"
    "${LIBSLIC3R_DIR}/ObjColorUtils.cpp"
    "${LIBSLIC3R_DIR}/TryCatchSignalSEH.cpp"
    "${LIBSLIC3R_DIR}/CutSurface.cpp"
    "${LIBSLIC3R_DIR}/IntersectionPoints.cpp"
    "${LIBSLIC3R_DIR}/MeshBoolean.cpp"
    "${LIBSLIC3R_DIR}/MeshRepair.cpp"
    "${LIBSLIC3R_DIR}/TryCatchSignal.cpp"
    "${LIBSLIC3R_DIR}/Triangulation.cpp"
    "${LIBSLIC3R_DIR}/TexturePainting.cpp"      # OpenCV: stubbed in android/core/stubs
    "${LIBSLIC3R_DIR}/Format/AssimpImport.cpp")  # assimp: stubbed in android/core/stubs
list(FILTER SLIC3R_SOURCES EXCLUDE REGEX "/libslic3r/(TextureToColor|CAD)/")

file(GLOB STUB_SOURCES CONFIGURE_DEPENDS "${ANDROID_CORE_DIR}/stubs/*.cpp")
add_library(slice_core_ios STATIC
    ${SLIC3R_SOURCES}
    ${STUB_SOURCES}
    "${ANDROID_CORE_DIR}/jni/preview_parse.cpp"
    "${ANDROID_CORE_DIR}/jni/text_emboss.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/slice_engine.cpp"
    "${COMPAT_DIR}/ios_stubs.cpp")

foreach(_target IN ITEMS libslic3r_cgal slice_core_ios)
  target_compile_definitions(${_target} PRIVATE ${COMMON_DEFINITIONS})
  target_include_directories(${_target} PUBLIC ${COMMON_INCLUDES})
endforeach()

target_link_libraries(libslic3r_cgal PUBLIC libslic3r ${SLICE_DEP_TARGETS})
target_link_libraries(slice_core_ios PUBLIC libslic3r_cgal ${SLICE_DEP_TARGETS} ${IOS_PREFIX_LIBS})

list(LENGTH SLIC3R_SOURCES SLIC3R_SOURCES_COUNT)
list(LENGTH SLICE_DEP_TARGETS SLICE_DEP_COUNT)
list(LENGTH IOS_PREFIX_LIBS IOS_PREFIX_LIB_COUNT)
message(STATUS "slice_core_ios: repo=${REPO_ROOT}")
message(STATUS "slice_core_ios: headers=${NATIVE_PREFIX} (build deps: ${SLICE_IOS_BUILD_DEPS})")
message(STATUS "slice_core_ios: libslic3r sources=${SLIC3R_SOURCES_COUNT} + 6 CGAL sources, deps linked=${SLICE_DEP_COUNT}, prefix archives=${IOS_PREFIX_LIB_COUNT}")
