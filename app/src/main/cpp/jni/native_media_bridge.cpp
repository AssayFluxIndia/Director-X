#include <jni.h>
#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <unordered_map>
#ifndef DIRECTORX_FFMPEG_AVAILABLE
#define DIRECTORX_FFMPEG_AVAILABLE 0
#endif
#if DIRECTORX_FFMPEG_AVAILABLE
extern "C" {
#include <libavformat/avformat.h>
#include <libavutil/error.h>
}
#endif
namespace {
struct JobState { std::atomic<bool> cancelled{false}; };
std::mutex g_jobs_mutex;
std::unordered_map<jlong, JobState*> g_jobs;
std::atomic<jlong> g_next_job_id{1};
void throwIllegalArgument(JNIEnv* env, const char* message) {
    jclass cls = env->FindClass("java/lang/IllegalArgumentException");
    if (cls != nullptr) env->ThrowNew(cls, message);
}
std::string jsonEscape(const std::string& value) {
    std::string out;
    for (const unsigned char c : value) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default: if (c >= 0x20) out += static_cast<char>(c); break;
        }
    }
    return out;
}
#if DIRECTORX_FFMPEG_AVAILABLE
std::string ffmpegError(int error) {
    char buffer[AV_ERROR_MAX_STRING_SIZE] = {};
    av_strerror(error, buffer, sizeof(buffer));
    return std::string(buffer);
}
#endif
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeBuildInfo(JNIEnv* env, jobject) {
#if DIRECTORX_FFMPEG_AVAILABLE
    return env->NewStringUTF("DirectorXNativeMedia/0.3.0;phase=3;jni=ready;ffmpeg=c-api-linked");
#else
    return env->NewStringUTF("DirectorXNativeMedia/0.3.0;phase=3;jni=ready;ffmpeg=runtime-not-installed");
#endif
}
extern "C" JNIEXPORT jlong JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeCreateJob(JNIEnv*, jobject) {
    const jlong id = g_next_job_id.fetch_add(1, std::memory_order_relaxed);
    auto* state = new JobState();
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    g_jobs.emplace(id, state);
    return id;
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeCancelJob(JNIEnv* env, jobject, jlong id) {
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    const auto it = g_jobs.find(id);
    if (it == g_jobs.end()) { throwIllegalArgument(env, "Unknown native media job"); return JNI_FALSE; }
    it->second->cancelled.store(true, std::memory_order_release);
    return JNI_TRUE;
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeReleaseJob(JNIEnv* env, jobject, jlong id) {
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    const auto it = g_jobs.find(id);
    if (it == g_jobs.end()) { throwIllegalArgument(env, "Unknown native media job"); return JNI_FALSE; }
    delete it->second;
    g_jobs.erase(it);
    return JNI_TRUE;
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeProbeFile(JNIEnv* env, jobject, jstring java_path) {
    if (java_path == nullptr) { throwIllegalArgument(env, "Media path must not be null"); return nullptr; }
    const char* chars = env->GetStringUTFChars(java_path, nullptr);
    if (chars == nullptr) return nullptr;
    const std::string path(chars);
    env->ReleaseStringUTFChars(java_path, chars);
#if DIRECTORX_FFMPEG_AVAILABLE
    AVFormatContext* format = nullptr;
    int status = avformat_open_input(&format, path.c_str(), nullptr, nullptr);
    if (status < 0) {
        const std::string result = "{\"success\":false,\"error\":\"" + jsonEscape(ffmpegError(status)) + "\"}";
        return env->NewStringUTF(result.c_str());
    }
    status = avformat_find_stream_info(format, nullptr);
    if (status < 0) {
        avformat_close_input(&format);
        const std::string result = "{\"success\":false,\"error\":\"" + jsonEscape(ffmpegError(status)) + "\"}";
        return env->NewStringUTF(result.c_str());
    }
    const int vi = av_find_best_stream(format, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    const int ai = av_find_best_stream(format, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    int width = 0, height = 0;
    if (vi >= 0) {
        const AVCodecParameters* p = format->streams[vi]->codecpar;
        width = p->width; height = p->height;
    }
    const int64_t duration = format->duration == AV_NOPTS_VALUE ? -1 :
        av_rescale_q(format->duration, AV_TIME_BASE_Q, AVRational{1, 1000});
    const std::string result = "{\"success\":true,\"durationMs\":" + std::to_string(duration) +
        ",\"width\":" + std::to_string(width) + ",\"height\":" + std::to_string(height) +
        ",\"hasVideo\":" + (vi >= 0 ? "true" : "false") +
        ",\"hasAudio\":" + (ai >= 0 ? "true" : "false") + "}";
    avformat_close_input(&format);
    return env->NewStringUTF(result.c_str());
#else
    return env->NewStringUTF("{\"success\":false,\"error\":\"FFmpeg native runtime is not installed for this ABI\"}");
#endif
}
