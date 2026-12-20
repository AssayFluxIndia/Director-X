cmake_minimum_required(VERSION 3.22.1)
project(directorx_media LANGUAGES CXX)
add_library(directorx_media SHARED jni/native_media_bridge.cpp)
target_compile_features(directorx_media PRIVATE cxx_std_20)
target_compile_options(directorx_media PRIVATE -Wall -Wextra -Werror -fvisibility=hidden)
target_link_options(directorx_media PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
set(DIRECTORX_FFMPEG_LIB_DIR "${CMAKE_CURRENT_LIST_DIR}/../jniLibs/${ANDROID_ABI}")
set(DIRECTORX_FFMPEG_INCLUDE_DIR "${CMAKE_CURRENT_LIST_DIR}/third_party/ffmpeg/${ANDROID_ABI}/include")
set(DIRECTORX_FFMPEG_COMPONENTS avutil swresample swscale avcodec avformat avfilter)
set(DIRECTORX_FFMPEG_RUNTIME_READY TRUE)
foreach(component IN LISTS DIRECTORX_FFMPEG_COMPONENTS)
    set(library_path "${DIRECTORX_FFMPEG_LIB_DIR}/lib${component}.so")
    if(EXISTS "${library_path}")
        add_library(directorx_ffmpeg_${component} SHARED IMPORTED GLOBAL)
        set_target_properties(directorx_ffmpeg_${component} PROPERTIES IMPORTED_LOCATION "${library_path}")
    else()
        set(DIRECTORX_FFMPEG_RUNTIME_READY FALSE)
    endif()
endforeach()
if(DIRECTORX_FFMPEG_RUNTIME_READY)
    if(NOT EXISTS "${DIRECTORX_FFMPEG_INCLUDE_DIR}/config.h")
        message(FATAL_ERROR "FFmpeg runtime libraries exist but configured headers are missing.")
    endif()
    # Validate every public API family used by the JNI bridge. A partial header
    # package must never pass configuration and fail later in an ABI compile.
    foreach(header IN ITEMS
        libavformat/avformat.h
        libavcodec/avcodec.h
        libavutil/avutil.h
        libavfilter/avfilter.h
        libswresample/swresample.h
        libswscale/swscale.h
    )
        if(NOT EXISTS "${DIRECTORX_FFMPEG_INCLUDE_DIR}/${header}")
            message(FATAL_ERROR "Required FFmpeg public header missing: ${header}")
        endif()
    endforeach()
    target_include_directories(directorx_media PRIVATE "${DIRECTORX_FFMPEG_INCLUDE_DIR}")
    target_compile_definitions(directorx_media PRIVATE DIRECTORX_FFMPEG_AVAILABLE=1)
    target_link_libraries(directorx_media PRIVATE directorx_ffmpeg_avfilter directorx_ffmpeg_avformat directorx_ffmpeg_avcodec directorx_ffmpeg_swscale directorx_ffmpeg_swresample directorx_ffmpeg_avutil)
    message(STATUS "Director X FFmpeg C runtime linked for ${ANDROID_ABI}")
else()
    # A diagnostic-only stub is useful for source-only debug/test configurations,
    # but must never be shipped as a production release. Release builds require
    # the complete standalone C runtime for the selected Android ABI.
    if(CMAKE_BUILD_TYPE STREQUAL "Release")
        message(FATAL_ERROR
            "Standalone FFmpeg C runtime is required for Release (\${ANDROID_ABI}); "
            "install the pinned headers and six shared libraries before building.")
    endif()
    target_compile_definitions(directorx_media PRIVATE DIRECTORX_FFMPEG_AVAILABLE=0)
    message(STATUS "Director X FFmpeg runtime absent; debug-only JNI diagnostic stub enabled.")
endif()
