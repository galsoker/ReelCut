// JNI bridge between Kotlin (il.reelcut.app.whisper.WhisperLib) and whisper.cpp.
// Token text is returned as raw bytes: Hebrew characters are often split across
// several BPE tokens, so a single token may hold an incomplete UTF-8 sequence.
// Converting such bytes with NewStringUTF would crash, so Kotlin joins the bytes first.

#include <jni.h>
#ifdef __ANDROID__
#include <android/log.h>
#else
#include <cstdio>
#endif
#include <atomic>
#include <string>
#include <thread>
#include <cstring>
#include "whisper.h"
#include <vector>
extern "C" {
#include "rnnoise.h"
}

#define TAG "WhisperJNI"
#ifdef __ANDROID__
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#else
#define LOGI(...) do { fprintf(stderr, "[" TAG "] " __VA_ARGS__); fprintf(stderr, "\n"); } while (0)
#define LOGE(...) LOGI(__VA_ARGS__)
#endif

namespace {

struct Engine {
    whisper_context *ctx = nullptr;
    std::atomic<bool> abort{false};
};

struct CallbackData {
    JNIEnv *env = nullptr;
    jobject listener = nullptr;
    jmethodID onProgress = nullptr;
    Engine *engine = nullptr;
};

Engine *asEngine(jlong ptr) { return reinterpret_cast<Engine *>(ptr); }

void progressCallback(whisper_context *, whisper_state *, int progress, void *user) {
    auto *cb = static_cast<CallbackData *>(user);
    if (cb && cb->listener && cb->onProgress) {
        cb->env->CallVoidMethod(cb->listener, cb->onProgress, progress);
        if (cb->env->ExceptionCheck()) cb->env->ExceptionClear();
    }
}

bool abortCallback(void *user) {
    auto *cb = static_cast<CallbackData *>(user);
    return cb && cb->engine && cb->engine->abort.load();
}

std::string toStd(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_il_reelcut_app_whisper_WhisperLib_initContext(JNIEnv *env, jobject, jstring modelPath, jboolean dtw) {
    std::string path = toStd(env, modelPath);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    if (dtw) {
        // Word-accurate timestamps from cross-attention (DTW). Works for any model size.
        cparams.dtw_token_timestamps = true;
        cparams.dtw_aheads_preset = WHISPER_AHEADS_N_TOP_MOST;
        cparams.dtw_n_top = 2;
    }
    whisper_context *ctx = whisper_init_from_file_with_params(path.c_str(), cparams);
    if (!ctx) {
        LOGE("Failed to load model: %s", path.c_str());
        return 0;
    }
    auto *engine = new Engine();
    engine->ctx = ctx;
    LOGI("Model loaded: %s", path.c_str());
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT void JNICALL
Java_il_reelcut_app_whisper_WhisperLib_freeContext(JNIEnv *, jobject, jlong ptr) {
    Engine *e = asEngine(ptr);
    if (!e) return;
    if (e->ctx) whisper_free(e->ctx);
    delete e;
}

JNIEXPORT void JNICALL
Java_il_reelcut_app_whisper_WhisperLib_requestAbort(JNIEnv *, jobject, jlong ptr) {
    Engine *e = asEngine(ptr);
    if (e) e->abort.store(true);
}

JNIEXPORT jint JNICALL
Java_il_reelcut_app_whisper_WhisperLib_transcribe(
        JNIEnv *env, jobject, jlong ptr, jfloatArray samples, jstring language,
        jint threads, jint beamSize, jstring initialPrompt, jobject listener) {
    Engine *e = asEngine(ptr);
    if (!e || !e->ctx) return -100;
    e->abort.store(false);

    std::string lang = toStd(env, language);
    std::string prompt = toStd(env, initialPrompt);

    whisper_full_params params = whisper_full_default_params(
            beamSize > 1 ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    params.n_threads = threads > 0 ? threads : 4;
    params.translate = false;
    params.language = lang.empty() ? "auto" : lang.c_str();
    params.detect_language = false;
    params.no_context = true;          // prevents repeated-phrase hallucinations between windows
    params.single_segment = false;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_special = false;
    params.print_timestamps = false;
    params.token_timestamps = true;    // per-token times -> per-word times for word highlighting
    params.thold_pt = 0.01f;
    params.suppress_blank = true;
    params.temperature = 0.0f;
    params.temperature_inc = 0.2f;     // fallback when decoding fails quality checks
    if (beamSize > 1) params.beam_search.beam_size = beamSize;
    else params.greedy.best_of = 5;
    if (!prompt.empty()) params.initial_prompt = prompt.c_str();

    CallbackData cb;
    cb.env = env;
    cb.engine = e;
    if (listener) {
        cb.listener = listener;
        jclass cls = env->GetObjectClass(listener);
        cb.onProgress = env->GetMethodID(cls, "onProgress", "(I)V");
        env->DeleteLocalRef(cls);
    }
    params.progress_callback = progressCallback;
    params.progress_callback_user_data = &cb;
    params.abort_callback = abortCallback;
    params.abort_callback_user_data = &cb;

    jsize n = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);
    int rc = whisper_full(e->ctx, params, data, n);
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);

    if (e->abort.load()) return -2;
    return rc;
}

JNIEXPORT jint JNICALL
Java_il_reelcut_app_whisper_WhisperLib_segmentCount(JNIEnv *, jobject, jlong ptr) {
    return whisper_full_n_segments(asEngine(ptr)->ctx);
}

JNIEXPORT jlong JNICALL
Java_il_reelcut_app_whisper_WhisperLib_segmentStartMs(JNIEnv *, jobject, jlong ptr, jint i) {
    return (jlong) whisper_full_get_segment_t0(asEngine(ptr)->ctx, i) * 10;
}

JNIEXPORT jlong JNICALL
Java_il_reelcut_app_whisper_WhisperLib_segmentEndMs(JNIEnv *, jobject, jlong ptr, jint i) {
    return (jlong) whisper_full_get_segment_t1(asEngine(ptr)->ctx, i) * 10;
}

JNIEXPORT jint JNICALL
Java_il_reelcut_app_whisper_WhisperLib_tokenCount(JNIEnv *, jobject, jlong ptr, jint i) {
    return whisper_full_n_tokens(asEngine(ptr)->ctx, i);
}

JNIEXPORT jboolean JNICALL
Java_il_reelcut_app_whisper_WhisperLib_tokenIsText(JNIEnv *, jobject, jlong ptr, jint i, jint j) {
    whisper_context *ctx = asEngine(ptr)->ctx;
    whisper_token id = whisper_full_get_token_id(ctx, i, j);
    return id < whisper_token_eot(ctx) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_il_reelcut_app_whisper_WhisperLib_tokenBytes(JNIEnv *env, jobject, jlong ptr, jint i, jint j) {
    const char *text = whisper_full_get_token_text(asEngine(ptr)->ctx, i, j);
    jsize len = text ? (jsize) strlen(text) : 0;
    jbyteArray out = env->NewByteArray(len);
    if (len > 0) env->SetByteArrayRegion(out, 0, len, reinterpret_cast<const jbyte *>(text));
    return out;
}

JNIEXPORT jlong JNICALL
Java_il_reelcut_app_whisper_WhisperLib_tokenStartMs(JNIEnv *, jobject, jlong ptr, jint i, jint j) {
    return (jlong) whisper_full_get_token_data(asEngine(ptr)->ctx, i, j).t0 * 10;
}

JNIEXPORT jlong JNICALL
Java_il_reelcut_app_whisper_WhisperLib_tokenEndMs(JNIEnv *, jobject, jlong ptr, jint i, jint j) {
    return (jlong) whisper_full_get_token_data(asEngine(ptr)->ctx, i, j).t1 * 10;
}

JNIEXPORT jlong JNICALL
Java_il_reelcut_app_whisper_WhisperLib_tokenDtwMs(JNIEnv *, jobject, jlong ptr, jint i, jint j) {
    int64_t t = whisper_full_get_token_data(asEngine(ptr)->ctx, i, j).t_dtw;
    return t < 0 ? (jlong) -1 : (jlong) t * 10;
}

JNIEXPORT jfloat JNICALL
Java_il_reelcut_app_whisper_WhisperLib_tokenProbability(JNIEnv *, jobject, jlong ptr, jint i, jint j) {
    return whisper_full_get_token_data(asEngine(ptr)->ctx, i, j).p;
}

JNIEXPORT jstring JNICALL
Java_il_reelcut_app_whisper_WhisperLib_systemInfo(JNIEnv *env, jobject) {
    return env->NewStringUTF(whisper_print_system_info());
}

/** RNNoise over a whole 48 kHz mono recording. mix: 1 = fully cleaned, 0 = original. */
JNIEXPORT jfloatArray JNICALL
Java_il_reelcut_app_whisper_WhisperLib_rnnoise(JNIEnv *env, jobject, jfloatArray input, jfloat mix) {
    const jsize n = env->GetArrayLength(input);
    std::vector<float> in(n), out(n, 0.0f);
    env->GetFloatArrayRegion(input, 0, n, in.data());
    DenoiseState *st = rnnoise_create(nullptr);
    float frame[480];
    for (jsize off = 0; off < n; off += 480) {
        const jsize len = (n - off < 480) ? (n - off) : 480;
        for (int i = 0; i < 480; i++) frame[i] = i < len ? in[off + i] * 32768.0f : 0.0f;
        rnnoise_process_frame(st, frame, frame);
        for (int i = 0; i < len; i++) out[off + i] = mix * (frame[i] / 32768.0f) + (1.0f - mix) * in[off + i];
    }
    rnnoise_destroy(st);
    jfloatArray res = env->NewFloatArray(n);
    env->SetFloatArrayRegion(res, 0, n, out.data());
    return res;
}

} // extern "C"
