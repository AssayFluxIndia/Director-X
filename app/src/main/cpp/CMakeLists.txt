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

# FFmpeg is deliberately not linked in Phase 1. Phase 2 will add pinned,
# ABI-specific shared-library imports and explicit dependency validation.
