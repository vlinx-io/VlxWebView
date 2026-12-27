# VlxWebView native host process. Seven targets: Windows x86/x64/arm64, macOS x64/arm64, Linux x64/arm64.
#
# macOS:
#   mkdir build && cd build
#   cmake -G Ninja -DPROJECT_ARCH=arm64 -DCMAKE_BUILD_TYPE=Release ..
#   ninja vlxhost
#   Output: build/Release/vlxhost.app
#
# Windows (inside a matching Visual Studio vcvars environment):
#   mkdir build && cd build
#   cmake -G Ninja -DPROJECT_ARCH=x86_64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release ..
#   ninja -j2 vlxhost
#   Output: build/Release/vlxhost.exe (official bootstrap), vlxhost.dll, CEF binaries, and resources
#
# Linux (use Makefile if Ninja is not installed):
#   mkdir build && cd build
#   cmake -DPROJECT_ARCH=x86_64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release ..
#   make -j2 vlxhost
#   Output: build/Release/vlxhost alongside libcef.so and resource files

cmake_minimum_required(VERSION 3.21)

set(CMAKE_CONFIGURATION_TYPES Debug Release CACHE STRING "Supported configurations" FORCE)

# Normalize explicit architecture aliases before compiler probing so macOS -arch matches the selected CEF distribution.
if(PROJECT_ARCH STREQUAL "x64" OR PROJECT_ARCH STREQUAL "amd64")
  set(PROJECT_ARCH "x86_64")
elseif(PROJECT_ARCH STREQUAL "aarch64")
  set(PROJECT_ARCH "arm64")
endif()

# Configure CMAKE_OSX_ARCHITECTURES before project() so cross-architecture builds do not probe the host CPU.
if(CMAKE_HOST_APPLE AND (NOT CMAKE_SYSTEM_NAME OR CMAKE_SYSTEM_NAME STREQUAL "Darwin") AND DEFINED PROJECT_ARCH)
  if(PROJECT_ARCH STREQUAL "arm64" OR PROJECT_ARCH STREQUAL "x86_64")
    set(CMAKE_OSX_ARCHITECTURES "${PROJECT_ARCH}" CACHE STRING "Target macOS architecture" FORCE)
  endif()
endif()
project(vlxhost)

# Select among the seven supported targets via PROJECT_ARCH; never default an unknown CPU to x64.
if(NOT DEFINED PROJECT_ARCH)
  if(APPLE AND CMAKE_OSX_ARCHITECTURES)
    set(PROJECT_ARCH "${CMAKE_OSX_ARCHITECTURES}")
  elseif(CMAKE_CXX_COMPILER_ARCHITECTURE_ID MATCHES "ARM64")
    set(PROJECT_ARCH "arm64")
  elseif(WIN32 AND CMAKE_SIZEOF_VOID_P EQUAL 4)
    set(PROJECT_ARCH "x86")
  elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "^(arm64|aarch64|ARM64)$")
    set(PROJECT_ARCH "arm64")
  elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "^(x86_64|AMD64|amd64|x64)$")
    set(PROJECT_ARCH "x86_64")
  elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "^(x86|i[3-6]86)$")
    set(PROJECT_ARCH "x86")
  else()
    message(FATAL_ERROR "Unrecognized target architecture ${CMAKE_SYSTEM_PROCESSOR}; please set PROJECT_ARCH explicitly")
  endif()
endif()
set(PROJECT_ARCH "${PROJECT_ARCH}" CACHE STRING "Target architecture: x86, x86_64, arm64" FORCE)
if(APPLE)
  if(PROJECT_ARCH STREQUAL "arm64")
    set(_cef_platform "macosarm64")
  elseif(PROJECT_ARCH STREQUAL "x86_64")
    set(_cef_platform "macosx64")
  else()
    message(FATAL_ERROR "macOS only supports single-architecture x86_64 or arm64 builds; build each architecture separately")
  endif()
elseif(WIN32)
  if(PROJECT_ARCH STREQUAL "arm64")
    set(_cef_platform "windowsarm64")
  elseif(PROJECT_ARCH STREQUAL "x86_64")
    set(_cef_platform "windows64")
  elseif(PROJECT_ARCH STREQUAL "x86")
    set(_cef_platform "windows32")
  else()
    message(FATAL_ERROR "Windows PROJECT_ARCH must be x86, x86_64, or arm64")
  endif()
  if((PROJECT_ARCH STREQUAL "x86" AND NOT CMAKE_SIZEOF_VOID_P EQUAL 4) OR
     (NOT PROJECT_ARCH STREQUAL "x86" AND NOT CMAKE_SIZEOF_VOID_P EQUAL 8))
    message(FATAL_ERROR "Windows compiler bitness does not match PROJECT_ARCH; launch CMake from the matching Visual Studio developer environment")
  endif()
  if(CMAKE_CXX_COMPILER_ARCHITECTURE_ID MATCHES "ARM64" AND NOT PROJECT_ARCH STREQUAL "arm64")
    message(FATAL_ERROR "Windows ARM64 compiler cannot link against the selected x86/x64 CEF distribution")
  elseif(PROJECT_ARCH STREQUAL "arm64" AND NOT CMAKE_CXX_COMPILER_ARCHITECTURE_ID MATCHES "ARM64")
    message(FATAL_ERROR "Windows arm64 requires an ARM64 compiler; x64 emulated builds are not supported")
  endif()
elseif(CMAKE_SYSTEM_NAME STREQUAL "Linux")
  if(PROJECT_ARCH STREQUAL "arm64")
    set(_cef_platform "linuxarm64")
  elseif(PROJECT_ARCH STREQUAL "x86_64")
    set(_cef_platform "linux64")
  else()
    message(FATAL_ERROR "Linux PROJECT_ARCH must be x86_64 or arm64")
  endif()
else()
  message(FATAL_ERROR "Host only supports macOS, Windows, and Linux")
endif()

# Both the downloader and CMake read the same lock file rather than picking the first glob match when multiple distributions exist.
set(VLX_CEF_LOCK_FILE "${CMAKE_CURRENT_SOURCE_DIR}/cef-build/cef-lock.json" CACHE FILEPATH "CEF version lock")
file(READ "${VLX_CEF_LOCK_FILE}" _vlx_cef_lock)
string(JSON _vlx_cef_version GET "${_vlx_cef_lock}" cef version)
if(NOT CEF_ROOT)
  set(CEF_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/cef_binary_${_vlx_cef_version}_${_cef_platform}")
endif()
# Convert explicit Windows paths to CMake forward slashes so upstream macros do not interpret backslashes as escapes.
file(TO_CMAKE_PATH "${CEF_ROOT}" CEF_ROOT)
if(NOT IS_DIRECTORY "${CEF_ROOT}")
  message(FATAL_ERROR "Locked CEF distribution for ${_cef_platform} not found: ${CEF_ROOT}. Run python3 fetch_cef.py ${_cef_platform} first")
endif()
find_package(Python3 REQUIRED COMPONENTS Interpreter)
execute_process(
  COMMAND "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_SOURCE_DIR}/cef-build/distribution.py"
          --root "${CEF_ROOT}" --target "${_cef_platform}" --lock "${VLX_CEF_LOCK_FILE}"
  RESULT_VARIABLE _vlx_cef_validation OUTPUT_VARIABLE _vlx_cef_identity ERROR_VARIABLE _vlx_cef_error)
if(NOT _vlx_cef_validation EQUAL 0)
  message(FATAL_ERROR "${_vlx_cef_error}")
endif()
message(STATUS "CEF target ${_cef_platform}, architecture ${PROJECT_ARCH}, locked version ${_vlx_cef_version}")
message(STATUS "CEF distribution check: ${_vlx_cef_identity}")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS
  "${VLX_CEF_LOCK_FILE}" "${CEF_ROOT}/include/cef_version.h")
if(EXISTS "${CEF_ROOT}/VLX_DISTRIBUTION.json")
  set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${CEF_ROOT}/VLX_DISTRIBUTION.json")
endif()
if(APPLE)
  set(_vlx_cef_binary "${CEF_ROOT}/Release/Chromium Embedded Framework.framework/Chromium Embedded Framework")
elseif(WIN32)
  set(_vlx_cef_binary "${CEF_ROOT}/Release/libcef.dll")
else()
  set(_vlx_cef_binary "${CEF_ROOT}/Release/libcef.so")
endif()
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${_vlx_cef_binary}")
set(CMAKE_MODULE_PATH ${CMAKE_MODULE_PATH} "${CEF_ROOT}/cmake")
find_package(CEF REQUIRED)

# Presence of the four headers indicates patched interface headers exist; full availability still requires linking and runtime acceptance tests.
if(EXISTS "${CEF_ROOT}/include/cef_spell_checker.h"
   AND EXISTS "${CEF_ROOT}/include/cef_autofill_store.h"
   AND EXISTS "${CEF_ROOT}/include/cef_extension_manager.h"
   AND EXISTS "${CEF_ROOT}/include/cef_autofill_suggestions.h")
  set(VLX_CEF_PATCHED ON)
  # Custom interfaces are declared under CEF_EXPERIMENTAL. Windows bootstrap defaults to LAST, which compiles them out.
  if(DEFINED api_version)
    message(FATAL_ERROR "Patched CEF interfaces require experimental CEF API; unset api_version and use matching engine, wrapper, and host")
  endif()
  list(FILTER CEF_COMPILER_DEFINES EXCLUDE REGEX "^CEF_API_VERSION=")
  list(APPEND CEF_COMPILER_DEFINES CEF_API_VERSION=999999)
  message(STATUS "Detected patched CEF interfaces; EngineAcceptance and persistence verification are still required")
  # Detect whether the autofill store header exposes IsDataLoaded (absent in earlier patched builds).
  file(READ "${CEF_ROOT}/include/cef_autofill_store.h" _vlx_autofill_header)
  string(FIND "${_vlx_autofill_header}" "IsDataLoaded" _vlx_data_loaded_at)
  if(NOT _vlx_data_loaded_at EQUAL -1)
    set(VLX_CEF_AUTOFILL_DATA_LOADED ON)
    message(STATUS "CEF includes autofill data load query (IsDataLoaded)")
  endif()
else()
  set(VLX_CEF_PATCHED OFF)
  message(STATUS "Official CEF lacks patched extension interfaces; patched engine capabilities will report unsupported")
endif()
option(VLX_REQUIRE_PATCHED_CEF "Fail configuration when business patch interfaces are absent" OFF)
if(VLX_REQUIRE_PATCHED_CEF AND NOT VLX_CEF_PATCHED)
  message(FATAL_ERROR "VLX_REQUIRE_PATCHED_CEF=ON requires a patched CEF distribution; official standard distributions cannot be substituted")
endif()
add_subdirectory(${CEF_LIBCEF_DLL_WRAPPER_PATH} libcef_dll_wrapper)

set(CEF_TARGET "vlxhost")

SET_CEF_TARGET_OUT_DIR()

# Browser-process sources shared across all three operating systems.
set(VLXHOST_COMMON_SOURCES
  src/browser_client.cc
  src/browser_ops.cc
  src/capture_service.cc
  src/cast_service.cc
  src/browser_settings_spec.cc
  src/capture_sources.cc
  src/control_channel.cc
  src/dom_ops.cc
  src/engine_spec.cc
  src/devtools_service.cc
  src/dom_service.cc
  src/download_service.cc
  src/engine_host.cc
  src/dom_value.cc
  src/focus_service.cc
  src/frame_ops.cc
  src/frame_writer.cc
  src/host_options.cc
  src/js_dialog_service.cc
  src/js_service.cc
  src/js_value.cc
  src/net_service.cc
  src/platform.cc
  src/profile_services.cc
  src/protocol.cc
  src/scheme_service.cc
  src/touch_input.cc
  )

# Renderer-process sources. Built into helper bundles on macOS, or into the single host DLL/executable on Windows and Linux.
set(VLXHOST_RENDER_SOURCES
  src/render_app.cc
  src/capture_shim.cc
  src/dom_runtime.cc
  src/sandbox_probe.cc
  )

if(OS_MAC)
  set(CEF_HELPER_TARGET "vlxhost_Helper")
  set(CEF_HELPER_OUTPUT_NAME "vlxhost Helper")

  set(CEF_APP "${CEF_TARGET_OUT_DIR}/${CEF_TARGET}.app")
  set(EXECUTABLE_NAME "${CEF_TARGET}")
  set(PRODUCT_NAME "${CEF_TARGET}")
  # Bundle version string (matches the Java product version without -SNAPSHOT; required for packaging and notarization).
  set(VLX_HOST_VERSION "0.1.0" CACHE STRING "Host bundle version (digits and dots only)")
  set(VERSION_SHORT "${VLX_HOST_VERSION}")

  set(VLXHOST_SOURCES
    src/main.mm
    src/gpu_surface_mac.mm
    src/external_app_mac.mm
    ${VLXHOST_COMMON_SOURCES}
    )

  # Helper process bundle sources. Renderer-side JS and DOM services live here in a separate executable from the main app.
  set(VLXHOST_HELPER_SOURCES
    src/process_helper_mac.cc
    src/dom_ops.cc
  src/engine_spec.cc
    src/dom_value.cc
    src/js_value.cc
    src/platform.cc
    src/protocol.cc
    ${VLXHOST_RENDER_SOURCES}
    )

  add_executable(${CEF_TARGET} MACOSX_BUNDLE ${VLXHOST_SOURCES})
  target_include_directories(${CEF_TARGET} PRIVATE src)
  SET_EXECUTABLE_TARGET_PROPERTIES(${CEF_TARGET})
  add_dependencies(${CEF_TARGET} libcef_dll_wrapper)
  # Metal is linked for GPU shared texture support (blitting CEF's IOSurface into host-owned triple buffers).
  # IOSurface.framework is already included in CEF_STANDARD_LIBS.
  target_link_libraries(${CEF_TARGET} libcef_dll_wrapper ${CEF_STANDARD_LIBS} "-framework Metal")
  set_target_properties(${CEF_TARGET} PROPERTIES
    MACOSX_BUNDLE_INFO_PLIST ${CMAKE_CURRENT_SOURCE_DIR}/mac/Info.plist.in
    )
  if(VLX_CEF_PATCHED)
    target_compile_definitions(${CEF_TARGET} PRIVATE VLX_CEF_PATCHED=1)
  endif()
  if(VLX_CEF_AUTOFILL_DATA_LOADED)
    target_compile_definitions(${CEF_TARGET} PRIVATE VLX_CEF_AUTOFILL_DATA_LOADED=1)
  endif()

  # Copy the CEF framework (which bundles all resource files) into Contents/Frameworks/.
  COPY_MAC_FRAMEWORK("${CEF_TARGET}" "${CEF_BINARY_DIR}" "${CEF_APP}")

  # COPY_MAC_FRAMEWORK corrupts the framework layout on incremental rebuilds: it creates symlinks
  # with `ln -sf`, which follows existing directory symlinks on subsequent runs and leaves dangling
  # Versions/A/A, Versions/A/Libraries/Libraries, and Versions/A/Resources/Resources links inside
  # the target directories. The app still runs, but `codesign --verify --strict` fails with
  # "No such file or directory". Remove those stray links and recreate Current with create_symlink
  # (which calls symlink(2) directly without dereferencing existing directories).
  set(_cef_framework "${CEF_APP}/Contents/Frameworks/Chromium Embedded Framework.framework")
  add_custom_command(
    TARGET ${CEF_TARGET}
    POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E rm -f "${_cef_framework}/Versions/A/A"
    COMMAND ${CMAKE_COMMAND} -E rm -f "${_cef_framework}/Versions/A/Libraries/Libraries"
    COMMAND ${CMAKE_COMMAND} -E rm -f "${_cef_framework}/Versions/A/Resources/Resources"
    COMMAND ${CMAKE_COMMAND} -E rm -f "${_cef_framework}/Versions/Current"
    COMMAND ${CMAKE_COMMAND} -E create_symlink "A" "${_cef_framework}/Versions/Current"
    VERBATIM
    )

  # Native JNI library loaded into the Java process only in HARDWARE_ACCELERATED mode on macOS:
  # attaches a CALayer to the UI widget's NSView to display IOSurfaces received from the host over
  # Mach ports (src/mac_layer_jni.mm). Packaged inside the host bundle's Contents/Frameworks so it
  # is distributed and signed alongside vlxhost, and located by Java relative to the host path.
  find_package(JNI REQUIRED COMPONENTS JVM)
  add_library(vlxwebview-mac SHARED src/mac_layer_jni.mm)
  target_include_directories(vlxwebview-mac PRIVATE src ${JNI_INCLUDE_DIRS})
  target_compile_options(vlxwebview-mac PRIVATE -fobjc-arc)
  target_link_libraries(vlxwebview-mac PRIVATE "-framework AppKit" "-framework QuartzCore" "-framework IOSurface")
  add_dependencies(${CEF_TARGET} vlxwebview-mac)
  add_custom_command(TARGET vlxwebview-mac POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E make_directory "${CEF_APP}/Contents/Frameworks"
    COMMAND ${CMAKE_COMMAND} -E copy_if_different "$<TARGET_FILE:vlxwebview-mac>"
            "${CEF_APP}/Contents/Frameworks/libvlxwebview-mac.dylib"
    VERBATIM)

  # Five helper process app bundles built from the same sources, differing only by CFBundleIdentifier in Info.plist.
  foreach(_suffix_list ${CEF_HELPER_APP_SUFFIXES})
    string(REPLACE ":" ";" _suffix_list ${_suffix_list})
    list(GET _suffix_list 0 _name_suffix)
    list(GET _suffix_list 1 _target_suffix)
    list(GET _suffix_list 2 _plist_suffix)

    set(_helper_target "${CEF_HELPER_TARGET}${_target_suffix}")
    set(_helper_output_name "${CEF_HELPER_OUTPUT_NAME}${_name_suffix}")

    set(_helper_info_plist "${CMAKE_CURRENT_BINARY_DIR}/helper-Info${_target_suffix}.plist")
    file(READ "${CMAKE_CURRENT_SOURCE_DIR}/mac/helper-Info.plist.in" _plist_contents)
    string(REPLACE "\${EXECUTABLE_NAME}" "${_helper_output_name}" _plist_contents ${_plist_contents})
    string(REPLACE "\${PRODUCT_NAME}" "${_helper_output_name}" _plist_contents ${_plist_contents})
    string(REPLACE "\${BUNDLE_ID_SUFFIX}" "${_plist_suffix}" _plist_contents ${_plist_contents})
    string(REPLACE "\${VERSION_SHORT}" "${VERSION_SHORT}" _plist_contents ${_plist_contents})
    file(WRITE ${_helper_info_plist} ${_plist_contents})

    add_executable(${_helper_target} MACOSX_BUNDLE ${VLXHOST_HELPER_SOURCES})
    target_include_directories(${_helper_target} PRIVATE src)
    SET_EXECUTABLE_TARGET_PROPERTIES(${_helper_target})
    add_dependencies(${_helper_target} libcef_dll_wrapper)
    target_link_libraries(${_helper_target} libcef_dll_wrapper ${CEF_STANDARD_LIBS})
    set_target_properties(${_helper_target} PROPERTIES
      MACOSX_BUNDLE_INFO_PLIST ${_helper_info_plist}
      OUTPUT_NAME ${_helper_output_name}
      )

    add_dependencies(${CEF_TARGET} "${_helper_target}")

    # Attach the bundle copy to each helper's own POST_BUILD rather than the main executable.
    # Otherwise, editing helper-only sources (such as render_app.cc or dom_runtime.cc) rebuilds
    # the helper without relinking the main target, leaving a stale helper bundle inside vlxhost.app.
    add_custom_command(
      TARGET ${_helper_target}
      POST_BUILD
      COMMAND ${CMAKE_COMMAND} -E copy_directory
              "${CEF_TARGET_OUT_DIR}/${_helper_output_name}.app"
              "${CEF_APP}/Contents/Frameworks/${_helper_output_name}.app"
      VERBATIM
      )
  endforeach()
endif()

if(OS_WINDOWS)
  # Browser and helper processes share the entry point; sandbox builds load the host DLL via the official CEF bootstrap.
  set(VLXHOST_SOURCES
    src/main_win.cc
    ${VLXHOST_COMMON_SOURCES}
    ${VLXHOST_RENDER_SOURCES}
    )

  # Logical target wrapping libcef.lib per CEF CMake conventions.
  ADD_LOGICAL_TARGET("libcef_lib" "${CEF_LIB_DEBUG}" "${CEF_LIB_RELEASE}")

  if(USE_SANDBOX)
    # CEF_BINARY_DIR contains generator expressions on Windows and cannot be checked with EXISTS at configure time.
    set(_vlx_cef_check_dir "${CEF_BINARY_DIR_RELEASE}")
    if(CMAKE_BUILD_TYPE STREQUAL "Debug")
      set(_vlx_cef_check_dir "${CEF_BINARY_DIR_DEBUG}")
    endif()
    if(NOT EXISTS "${_vlx_cef_check_dir}/bootstrap.exe" OR
       NOT EXISTS "${_vlx_cef_check_dir}/chrome_elf.dll")
      message(FATAL_ERROR "Windows sandbox requires bootstrap.exe and chrome_elf.dll from the same CEF distribution")
    endif()
    add_library(${CEF_TARGET} SHARED ${VLXHOST_SOURCES})
    SET_LIBRARY_TARGET_PROPERTIES(${CEF_TARGET})
    COPY_SINGLE_FILE(${CEF_TARGET} "${CEF_BINARY_DIR}/bootstrap.exe"
                     "${CEF_TARGET_OUT_DIR}/vlxhost.exe")
  else()
    add_executable(${CEF_TARGET} WIN32 ${VLXHOST_SOURCES})
    SET_EXECUTABLE_TARGET_PROPERTIES(${CEF_TARGET})
    ADD_WINDOWS_MANIFEST("${CMAKE_CURRENT_SOURCE_DIR}/win" "${CEF_TARGET}" "exe")
  endif()
  target_include_directories(${CEF_TARGET} PRIVATE src)
  # CEF's default compile flags enable /WX (warnings as errors). Keep /WX on libcef_dll_wrapper
  # while emitting warnings without failing compilation on the host target.
  get_target_property(_host_options ${CEF_TARGET} COMPILE_OPTIONS)
  list(REMOVE_ITEM _host_options "/WX")
  set_target_properties(${CEF_TARGET} PROPERTIES COMPILE_OPTIONS "${_host_options}")
  add_dependencies(${CEF_TARGET} libcef_dll_wrapper)
  target_link_libraries(${CEF_TARGET} libcef_lib libcef_dll_wrapper ${CEF_STANDARD_LIBS} advapi32)
  if(VLX_CEF_PATCHED)
    target_compile_definitions(${CEF_TARGET} PRIVATE VLX_CEF_PATCHED=1)
  endif()
  if(VLX_CEF_AUTOFILL_DATA_LOADED)
    target_compile_definitions(${CEF_TARGET} PRIVATE VLX_CEF_AUTOFILL_DATA_LOADED=1)
  endif()

  # Copy libcef.dll, chrome_elf.dll, resource files, and locales into the output directory.
  COPY_FILES("${CEF_TARGET}" "${CEF_BINARY_FILES}" "${CEF_BINARY_DIR}" "${CEF_TARGET_OUT_DIR}")
  COPY_FILES("${CEF_TARGET}" "${CEF_RESOURCE_FILES}" "${CEF_RESOURCE_DIR}" "${CEF_TARGET_OUT_DIR}")
  if(USE_SANDBOX)
    # Required by CEF sandbox: grant LPAC read and execute permissions to the runtime directory.
    SET_LPAC_ACLS(${CEF_TARGET})
  endif()
endif()

if(OS_LINUX)
  # Linux uses a single executable containing both browser and renderer process sources.
  set(VLXHOST_SOURCES
    src/main_linux.cc
    ${VLXHOST_COMMON_SOURCES}
    ${VLXHOST_RENDER_SOURCES}
    )

  ADD_LOGICAL_TARGET("libcef_lib" "${CEF_LIB_DEBUG}" "${CEF_LIB_RELEASE}")

  add_executable(${CEF_TARGET} ${VLXHOST_SOURCES})
  target_include_directories(${CEF_TARGET} PRIVATE src)
  SET_EXECUTABLE_TARGET_PROPERTIES(${CEF_TARGET})
  if(USE_SANDBOX)
    target_compile_definitions(${CEF_TARGET} PRIVATE VLX_USE_SANDBOX=1)
  endif()
  add_dependencies(${CEF_TARGET} libcef_dll_wrapper)
  # Xrandr is used to enumerate display capture sources per monitor; X11 itself is in CEF_STANDARD_LIBS.
  target_link_libraries(${CEF_TARGET} libcef_lib libcef_dll_wrapper ${CEF_STANDARD_LIBS} Xrandr)
  # libcef.so sits next to the executable, so set RPATH to $ORIGIN.
  set_target_properties(${CEF_TARGET} PROPERTIES
    INSTALL_RPATH "$ORIGIN"
    BUILD_WITH_INSTALL_RPATH TRUE
    RUNTIME_OUTPUT_DIRECTORY ${CEF_TARGET_OUT_DIR}
    )
  if(VLX_CEF_PATCHED)
    target_compile_definitions(${CEF_TARGET} PRIVATE VLX_CEF_PATCHED=1)
  endif()
  if(VLX_CEF_AUTOFILL_DATA_LOADED)
    target_compile_definitions(${CEF_TARGET} PRIVATE VLX_CEF_AUTOFILL_DATA_LOADED=1)
  endif()

  COPY_FILES("${CEF_TARGET}" "${CEF_BINARY_FILES}" "${CEF_BINARY_DIR}" "${CEF_TARGET_OUT_DIR}")
  COPY_FILES("${CEF_TARGET}" "${CEF_RESOURCE_FILES}" "${CEF_RESOURCE_DIR}" "${CEF_TARGET_OUT_DIR}")
  if(EXISTS "${CEF_BINARY_DIR}/libminigbm.so")
    COPY_FILES("${CEF_TARGET}" "libminigbm.so" "${CEF_BINARY_DIR}" "${CEF_TARGET_OUT_DIR}")
  endif()
endif()

# Replacing the CEF distribution changes the identity digest, triggering relinking and POST_BUILD resource copies.
# Also relink macOS helper bundles so their sandbox libraries and frameworks stay consistent with the new engine.
string(SHA256 _vlx_cef_identity_hash "${_vlx_cef_identity}")
set(_vlx_cef_stamp "${CMAKE_CURRENT_BINARY_DIR}/vlx-cef-identity.txt")
file(CONFIGURE OUTPUT "${_vlx_cef_stamp}" CONTENT "${_vlx_cef_identity_hash}\n" @ONLY)
set_property(TARGET ${CEF_TARGET} APPEND PROPERTY LINK_DEPENDS "${_vlx_cef_stamp}")
if(OS_MAC)
  foreach(_suffix_list ${CEF_HELPER_APP_SUFFIXES})
    string(REPLACE ":" ";" _suffix_list ${_suffix_list})
    list(GET _suffix_list 1 _target_suffix)
    set_property(TARGET "${CEF_HELPER_TARGET}${_target_suffix}" APPEND PROPERTY LINK_DEPENDS "${_vlx_cef_stamp}")
  endforeach()
endif()
# Write engine version metadata alongside the host so Java's VersionInfo.chromiumVersion() can read it without launching vlxhost.
# Stored in Contents/Resources on macOS, and next to the host executable on Windows and Linux.
file(STRINGS "${CEF_ROOT}/include/cef_version.h" _vlx_version_lines
     REGEX "^#define (CEF_VERSION|CHROME_VERSION_(MAJOR|MINOR|BUILD|PATCH)) ")
foreach(_vlx_line IN LISTS _vlx_version_lines)
  if(_vlx_line MATCHES "^#define ([A-Z_]+) \"?([^\"]+)\"?$")
    set(_vlx_ver_${CMAKE_MATCH_1} "${CMAKE_MATCH_2}")
  endif()
endforeach()
set(_vlx_engine_version "${CMAKE_CURRENT_BINARY_DIR}/engine-version.properties")
file(CONFIGURE OUTPUT "${_vlx_engine_version}" CONTENT
  "cef=${_vlx_ver_CEF_VERSION}\nchromium=${_vlx_ver_CHROME_VERSION_MAJOR}.${_vlx_ver_CHROME_VERSION_MINOR}.${_vlx_ver_CHROME_VERSION_BUILD}.${_vlx_ver_CHROME_VERSION_PATCH}\n")
if(OS_MAC)
  set(_vlx_engine_version_dest "${CEF_APP}/Contents/Resources/engine-version.properties")
else()
  set(_vlx_engine_version_dest "${CEF_TARGET_OUT_DIR}/engine-version.properties")
endif()
add_custom_command(TARGET ${CEF_TARGET} POST_BUILD
  COMMAND ${CMAKE_COMMAND} -E copy_if_different "${_vlx_engine_version}" "${_vlx_engine_version_dest}"
  VERBATIM)
set_property(TARGET ${CEF_TARGET} APPEND PROPERTY LINK_DEPENDS "${_vlx_engine_version}")
PRINT_CEF_CONFIG()
