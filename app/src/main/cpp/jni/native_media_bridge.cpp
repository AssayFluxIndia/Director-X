#include <jni.h>
#include <atomic>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <utility>
#include <sys/types.h>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <unistd.h>
#ifndef DIRECTORX_FFMPEG_AVAILABLE
#define DIRECTORX_FFMPEG_AVAILABLE 0
#endif
#if DIRECTORX_FFMPEG_AVAILABLE
#include <sys/stat.h>
extern "C" {
#include <libavformat/avformat.h>
#include <libavformat/avio.h>
#include <libavutil/error.h>
}
#endif

namespace {
struct JobState { std::atomic<bool> cancelled{false}; };
std::mutex g_jobs_mutex;
std::unordered_map<jlong, std::shared_ptr<JobState>> g_jobs;
std::atomic<jlong> g_next_job_id{1};

void throwIllegalArgument(JNIEnv* env, const char* message) {
    jclass cls = env->FindClass("java/lang/IllegalArgumentException");
    if (cls != nullptr) env->ThrowNew(cls, message);
}
std::shared_ptr<JobState> findJob(JNIEnv* env, jlong id) {
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    const auto it = g_jobs.find(id);
    if (it == g_jobs.end()) {
        throwIllegalArgument(env, "Unknown native media job");
        return {};
    }
    return it->second;
}
#if DIRECTORX_FFMPEG_AVAILABLE
int interruptJob(void* opaque) {
    const auto* state = static_cast<JobState*>(opaque);
    return state != nullptr && state->cancelled.load(std::memory_order_acquire) ? 1 : 0;
}
std::string failureResult(int code) {
    return "{\\"success\\":false,\\"errorCode\\":" + std::to_string(code) + "}";
}
std::string probeResult(AVFormatContext* format) {
    const int vi = av_find_best_stream(format, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
    const int ai = av_find_best_stream(format, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    int width = 0, height = 0;
    if (vi >= 0) {
        const AVCodecParameters* p = format->streams[vi]->codecpar;
        width = p->width;
        height = p->height;
    }
    const int64_t duration = format->duration == AV_NOPTS_VALUE ? -1 :
        av_rescale_q(format->duration, AV_TIME_BASE_Q, AVRational{1, 1000});
    return "{\\"success\\":true,\\"durationMs\\":" + std::to_string(duration) +
        ",\\"width\\":" + std::to_string(width) + ",\\"height\\":" + std::to_string(height) +
        ",\\"hasVideo\\":" + (vi >= 0 ? "true" : "false") +
        ",\\"hasAudio\\":" + (ai >= 0 ? "true" : "false") + "}";
}
std::string probePath(const std::string& path, const std::shared_ptr<JobState>& job) {
    if (interruptJob(job.get())) return failureResult(AVERROR_EXIT);
    AVFormatContext* format = avformat_alloc_context();
    if (format == nullptr) return failureResult(AVERROR(ENOMEM));
    format->interrupt_callback.callback = interruptJob;
    format->interrupt_callback.opaque = job.get();
    int status = avformat_open_input(&format, path.c_str(), nullptr, nullptr);
    if (status >= 0) status = avformat_find_stream_info(format, nullptr);
    const std::string result = status < 0 ? failureResult(status) : probeResult(format);
    if (format != nullptr) avformat_close_input(&format);
    return result;
}
struct DescriptorIo {
    int fd;
    int64_t length;
    int64_t position;
    JobState* job;
};
int readDescriptor(void* opaque, uint8_t* buffer, int buffer_size) {
    auto* io = static_cast<DescriptorIo*>(opaque);
    if (interruptJob(io->job)) return AVERROR_EXIT;
    if (buffer_size <= 0) return AVERROR(EINVAL);
    ssize_t count;
    do {
        count = pread(io->fd, buffer, static_cast<size_t>(buffer_size),
                      static_cast<off_t>(io->position));
    } while (count < 0 && errno == EINTR && !interruptJob(io->job));
    if (count == 0) return AVERROR_EOF;
    if (count < 0) return (errno == EINTR && interruptJob(io->job)) ? AVERROR_EXIT : AVERROR(errno);
    io->position += count;
    return static_cast<int>(count);
}
int64_t seekDescriptor(void* opaque, int64_t offset, int whence) {
    auto* io = static_cast<DescriptorIo*>(opaque);
    if (interruptJob(io->job)) return AVERROR_EXIT;
    if ((whence & AVSEEK_SIZE) != 0) return io->length;
    const int origin = whence & ~AVSEEK_FORCE;
    int64_t next = 0;
    if (origin == SEEK_SET) next = offset;
    else if (origin == SEEK_CUR) next = io->position + offset;
    else if (origin == SEEK_END) next = io->length + offset;
    else return AVERROR(EINVAL);
    if (next < 0 || next > io->length) return AVERROR(EINVAL);
    io->position = next;
    return next;
}
std::string probeDescriptor(int borrowed_fd, const std::shared_ptr<JobState>& job) {
    if (interruptJob(job.get())) return failureResult(AVERROR_EXIT);
    const int owned_fd = dup(borrowed_fd);
    if (owned_fd < 0) return failureResult(AVERROR(errno));
    struct stat metadata {};
    if (fstat(owned_fd, &metadata) != 0 || !S_ISREG(metadata.st_mode)) {
        close(owned_fd);
        return failureResult(AVERROR(ESPIPE));
    }
    DescriptorIo io{owned_fd, static_cast<int64_t>(metadata.st_size), 0, job.get()};
    constexpr int kBufferSize = 32 * 1024;
    auto* buffer = static_cast<unsigned char*>(av_malloc(kBufferSize));
    if (buffer == nullptr) {
        close(owned_fd);
        return failureResult(AVERROR(ENOMEM));
    }
    AVIOContext* avio = avio_alloc_context(buffer, kBufferSize, 0, &io,
                                           readDescriptor, nullptr, seekDescriptor);
    if (avio == nullptr) {
        av_free(buffer);
        close(owned_fd);
        return failureResult(AVERROR(ENOMEM));
    }
    AVFormatContext* format = avformat_alloc_context();
    if (format == nullptr) {
        avio_context_free(&avio);
        close(owned_fd);
        return failureResult(AVERROR(ENOMEM));
    }
    format->pb = avio;
    format->flags |= AVFMT_FLAG_CUSTOM_IO;
    format->interrupt_callback.callback = interruptJob;
    format->interrupt_callback.opaque = job.get();
    int status = avformat_open_input(&format, nullptr, nullptr, nullptr);
    if (status >= 0) status = avformat_find_stream_info(format, nullptr);
    const std::string result = status < 0 ? failureResult(status) : probeResult(format);
    if (format != nullptr) avformat_close_input(&format);
    avio_context_free(&avio);
    close(owned_fd);
    return result;
}
#endif
} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeBuildInfo(JNIEnv* env, jobject) {
#if DIRECTORX_FFMPEG_AVAILABLE
    return env->NewStringUTF("DirectorXNativeMedia/0.3.2;phase=3;jni=ready;ffmpeg=c-api-linked;saf=fd-avio;cancel=interrupt");
#else
    return env->NewStringUTF("DirectorXNativeMedia/0.3.2;phase=3;jni=ready;ffmpeg=runtime-not-installed");
#endif
}
extern "C" JNIEXPORT jlong JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeCreateJob(JNIEnv*, jobject) {
    const jlong id = g_next_job_id.fetch_add(1, std::memory_order_relaxed);
    auto state = std::make_shared<JobState>();
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    g_jobs.emplace(id, std::move(state));
    return id;
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeCancelJob(JNIEnv* env, jobject, jlong id) {
    auto state = findJob(env, id);
    if (!state) return JNI_FALSE;
    state->cancelled.store(true, std::memory_order_release);
    return JNI_TRUE;
}
extern "C" JNIEXPORT jboolean JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeReleaseJob(JNIEnv* env, jobject, jlong id) {
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    const auto it = g_jobs.find(id);
    if (it == g_jobs.end()) {
        throwIllegalArgument(env, "Unknown native media job");
        return JNI_FALSE;
    }
    g_jobs.erase(it);
    return JNI_TRUE;
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeProbeFile(JNIEnv* env, jobject, jlong job_id, jstring java_path) {
    if (java_path == nullptr) {
        throwIllegalArgument(env, "Media path must not be null");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
    const char* chars = env->GetStringUTFChars(java_path, nullptr);
    if (chars == nullptr) return nullptr;
    const std::string path(chars);
    env->ReleaseStringUTFChars(java_path, chars);
#if DIRECTORX_FFMPEG_AVAILABLE
    const std::string result = probePath(path, job);
    return env->NewStringUTF(result.c_str());
#else
    return env->NewStringUTF("{\\"success\\":false,\\"errorCode\\":-1}");
#endif
}
extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeProbeFd(JNIEnv* env, jobject, jlong job_id, jint fd) {
    if (fd < 0) {
        throwIllegalArgument(env, "Input descriptor must be valid");
        return nullptr;
    }
    auto job = findJob(env, job_id);
    if (!job) return nullptr;
#if DIRECTORX_FFMPEG_AVAILABLE
    const std::string result = probeDescriptor(fd, job);
    return env->NewStringUTF(result.c_str());
#else
    return env->NewStringUTF("{\\"success\\":false,\\"errorCode\\":-1}");
#endif
}
