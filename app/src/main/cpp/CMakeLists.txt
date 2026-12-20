cmake_minimum_required(VERSION 3.22.1)

project(directorx_media LANGUAGES CXX)

add_library(
    directorx_media
    SHARED
    jni/native_media_bridge.cpp
)

target_compile_features(directorx_media PRIVATE cxx_std_20)

target_compile_options(
    directorx_media
    PRIVATE
    -Wall
    -Wextra
    -Werror
    -fvisibility=hidden
)

# NDK r27 does not enable 16 KB ELF segment alignment by default.
# Keep this on the app's own JNI library; the runtime packaging gate checks
# every imported FFmpeg library separately with readelf.
target_link_options(
    directorx_media
    PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)

# Phase 2 runtime artifact installation layout:
#   app/src/main/jniLibs/<abi>/libav*.so
#   app/src/main/cpp/third_party/ffmpeg/<abi>/include/
# The standalone runtime artifact intentionally contains no FFmpegKit JNI
# wrapper. Imported targets are declared here for Phase 3 C API integration;
# they are not linked until the C++ operation layer is implemented.
set(DIRECTORX_FFMPEG_LIB_DIR "${CMAKE_CURRENT_LIST_DIR}/../jniLibs/${ANDROID_ABI}")
set(DIRECTORX_FFMPEG_INCLUDE_DIR
    "${CMAKE_CURRENT_LIST_DIR}/third_party/ffmpeg/${ANDROID_ABI}/include"
)
set(DIRECTORX_FFMPEG_COMPONENTS avutil swresample swscale avcodec avformat avfilter)
set(DIRECTORX_FFMPEG_RUNTIME_READY TRUE)

foreach(component IN LISTS DIRECTORX_FFMPEG_COMPONENTS)
    set(library_path "${DIRECTORX_FFMPEG_LIB_DIR}/lib${component}.so")
    if(EXISTS "${library_path}")
        add_library(directorx_ffmpeg_${component} SHARED IMPORTED GLOBAL)
        set_target_properties(directorx_ffmpeg_${component} PROPERTIES
            IMPORTED_LOCATION "${library_path}"
        )
    else()
        set(DIRECTORX_FFMPEG_RUNTIME_READY FALSE)
    endif()
endforeach()

if(DIRECTORX_FFMPEG_RUNTIME_READY)
    if(NOT EXISTS "${DIRECTORX_FFMPEG_INCLUDE_DIR}/config.h")
        message(FATAL_ERROR "FFmpeg runtime libraries exist but configured headers are missing.")
    endif()
    target_include_directories(directorx_media PRIVATE "${DIRECTORX_FFMPEG_INCLUDE_DIR}")
    message(STATUS "Director X FFmpeg C runtime detected for ${ANDROID_ABI}")
else()
    message(STATUS "Director X FFmpeg runtime not installed yet; Phase 1 JNI skeleton remains buildable.")
endif()
