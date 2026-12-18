#include <jni.h>
#include <algorithm>
#include <atomic>
#include <new>
#include <string>
#include <vector>
#include "whisper.h"

extern "C" JNIEXPORT jlong JNICALL
Java_com_devlyon_oaflixanalyst_WhisperNative_initContext(
        JNIEnv *env, jobject, jstring model_path) {
    if (model_path == nullptr) return 0;
    const char *path = env->GetStringUTFChars(model_path, nullptr);
    if (path == nullptr) return 0;
    whisper_context_params params = whisper_context_default_params();
    whisper_context *context = whisper_init_from_file_with_params(path, params);
    env->ReleaseStringUTFChars(model_path, path);
    return reinterpret_cast<jlong>(context);
}

extern "C" JNIEXPORT void JNICALL
Java_com_devlyon_oaflixanalyst_WhisperNative_freeContext(
        JNIEnv *, jobject, jlong context_ptr) {
    auto *context = reinterpret_cast<whisper_context *>(context_ptr);
    if (context != nullptr) whisper_free(context);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_devlyon_oaflixanalyst_WhisperNative_createCancelFlag(JNIEnv *, jobject) {
    return reinterpret_cast<jlong>(new (std::nothrow) std::atomic_bool(false));
}

extern "C" JNIEXPORT void JNICALL
Java_com_devlyon_oaflixanalyst_WhisperNative_requestCancel(JNIEnv *, jobject, jlong flag_ptr) {
    auto *flag = reinterpret_cast<std::atomic_bool *>(flag_ptr);
    if (flag != nullptr) flag->store(true, std::memory_order_relaxed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_devlyon_oaflixanalyst_WhisperNative_freeCancelFlag(JNIEnv *, jobject, jlong flag_ptr) {
    delete reinterpret_cast<std::atomic_bool *>(flag_ptr);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_devlyon_oaflixanalyst_WhisperNative_transcribe(
        JNIEnv *env, jobject, jlong context_ptr, jfloatArray audio, jstring language, jint threads, jlong flag_ptr) {
    auto *context = reinterpret_cast<whisper_context *>(context_ptr);
    auto *cancel_flag = reinterpret_cast<std::atomic_bool *>(flag_ptr);
    if (context == nullptr || audio == nullptr || cancel_flag == nullptr) return -1;
    if (cancel_flag->load(std::memory_order_relaxed)) return -3;

    jfloat *samples = env->GetFloatArrayElements(audio, nullptr);
    if (samples == nullptr) return -2;
    const jsize sample_count = env->GetArrayLength(audio);

    std::string language_value = "auto";
    if (language != nullptr) {
        const char *value = env->GetStringUTFChars(language, nullptr);
        if (value != nullptr) {
            language_value = value;
            env->ReleaseStringUTFChars(language, value);
        }
    }

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.language = language_value.c_str();
    params.n_threads = std::max(1, std::min(static_cast<int>(threads), 8));
    params.offset_ms = 0;
    params.no_context = true;
    params.single_segment = false;
    // ggml checks this in its native computation loop, even while a
    // 30-second chunk is executing. The flag contains no JNI references.
    params.abort_callback = [](void *data) -> bool {
        return static_cast<std::atomic_bool *>(data)->load(std::memory_order_relaxed);
    };
    params.abort_callback_user_data = cancel_flag;

    const int result = whisper_full(context, params, samples, sample_count);
    env->ReleaseFloatArrayElements(audio, samples, JNI_ABORT);
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_devlyon_oaflixanalyst_WhisperNative_getSegmentCount(
        JNIEnv *, jobject, jlong context_ptr) {
    auto *context = reinterpret_cast<whisper_context *>(context_ptr);
    return context == nullptr ? 0 : whisper_full_n_segments(context);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_devlyon_oaflixanalyst_WhisperNative_getSegmentText(
        JNIEnv *env, jobject, jlong context_ptr, jint index) {
    auto *context = reinterpret_cast<whisper_context *>(context_ptr);
    if (context == nullptr || index < 0 || index >= whisper_full_n_segments(context)) {
        return env->NewStringUTF("");
    }
    const char *text = whisper_full_get_segment_text(context, index);
    return env->NewStringUTF(text == nullptr ? "" : text);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_devlyon_oaflixanalyst_WhisperNative_getSegmentStartMs(
        JNIEnv *, jobject, jlong context_ptr, jint index) {
    auto *context = reinterpret_cast<whisper_context *>(context_ptr);
    if (context == nullptr || index < 0 || index >= whisper_full_n_segments(context)) return 0;
    return whisper_full_get_segment_t0(context, index) * 10;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_devlyon_oaflixanalyst_WhisperNative_getSegmentEndMs(
        JNIEnv *, jobject, jlong context_ptr, jint index) {
    auto *context = reinterpret_cast<whisper_context *>(context_ptr);
    if (context == nullptr || index < 0 || index >= whisper_full_n_segments(context)) return 0;
    return whisper_full_get_segment_t1(context, index) * 10;
}
