#include <jni.h>

#include <atomic>
#include <cstdint>
#include <mutex>
#include <unordered_map>

namespace {

struct JobState {
    std::atomic<bool> cancelled{false};
};

std::mutex g_jobs_mutex;
std::unordered_map<jlong, JobState*> g_jobs;
std::atomic<jlong> g_next_job_id{1};

void throwIllegalArgument(JNIEnv* env, const char* message) {
    jclass exception_class = env->FindClass("java/lang/IllegalArgumentException");
    if (exception_class != nullptr) {
        env->ThrowNew(exception_class, message);
    }
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeBuildInfo(
    JNIEnv* env,
    jobject /* receiver */) {
    return env->NewStringUTF(
        "DirectorXNativeMedia/0.1.0;phase=1;jni=ready;ffmpeg=not-linked");
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeCreateJob(
    JNIEnv* /* env */,
    jobject /* receiver */) {
    const jlong id = g_next_job_id.fetch_add(1, std::memory_order_relaxed);
    auto* state = new JobState();

    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    g_jobs.emplace(id, state);
    return id;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeCancelJob(
    JNIEnv* env,
    jobject /* receiver */,
    jlong job_id) {
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    const auto it = g_jobs.find(job_id);
    if (it == g_jobs.end()) {
        throwIllegalArgument(env, "Unknown native media job");
        return JNI_FALSE;
    }

    it->second->cancelled.store(true, std::memory_order_release);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_directorx_editor_nativeengine_NativeMediaBridge_nativeReleaseJob(
    JNIEnv* env,
    jobject /* receiver */,
    jlong job_id) {
    std::lock_guard<std::mutex> lock(g_jobs_mutex);
    const auto it = g_jobs.find(job_id);
    if (it == g_jobs.end()) {
        throwIllegalArgument(env, "Unknown native media job");
        return JNI_FALSE;
    }

    delete it->second;
    g_jobs.erase(it);
    return JNI_TRUE;
}
