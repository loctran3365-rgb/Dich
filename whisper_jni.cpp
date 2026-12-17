#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <cstring>
#include <string>
#include <vector>
#include "whisper.h"

#define TAG "WhisperSRT"

static std::atomic<bool> g_abort(false);

struct CbData {
    JNIEnv *env;
    jobject listener;
    jmethodID mid;
};

static void on_new_segment(struct whisper_context * /*ctx*/, struct whisper_state *state,
                           int n_new, void *user_data) {
    CbData *d = static_cast<CbData *>(user_data);
    const int n = whisper_full_n_segments_from_state(state);
    for (int i = n - n_new; i < n; ++i) {
        const char *text = whisper_full_get_segment_text_from_state(state, i);
        if (!text) continue;
        jsize len = (jsize) strlen(text);
        jbyteArray arr = d->env->NewByteArray(len);
        d->env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte *>(text));
        d->env->CallVoidMethod(d->listener, d->mid,
                               (jlong) whisper_full_get_segment_t0_from_state(state, i),
                               (jlong) whisper_full_get_segment_t1_from_state(state, i),
                               arr);
        d->env->DeleteLocalRef(arr);
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_whispersrt_WhisperLib_initContext(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    struct whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    struct whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    env->ReleaseStringUTFChars(path, p);
    return (jlong) ctx;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_whispersrt_WhisperLib_freeContext(JNIEnv *, jobject, jlong ctx) {
    if (ctx) whisper_free(reinterpret_cast<struct whisper_context *>(ctx));
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_whispersrt_WhisperLib_abort(JNIEnv *, jobject) {
    g_abort = true;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_whispersrt_WhisperLib_transcribe(JNIEnv *env, jobject, jlong ctxPtr,
                                                  jshortArray pcm, jstring lang, jint threads,
                                                  jobject listener) {
    auto *ctx = reinterpret_cast<struct whisper_context *>(ctxPtr);
    if (!ctx) return -1;
    g_abort = false;

    jsize n = env->GetArrayLength(pcm);
    std::vector<float> samples(n);
    jshort *s = env->GetShortArrayElements(pcm, nullptr);
    for (jsize i = 0; i < n; ++i) samples[i] = s[i] / 32768.0f;
    env->ReleaseShortArrayElements(pcm, s, JNI_ABORT);

    const char *l = env->GetStringUTFChars(lang, nullptr);
    std::string language(l);
    env->ReleaseStringUTFChars(lang, l);

    jclass cls = env->GetObjectClass(listener);
    jmethodID mid = env->GetMethodID(cls, "onSegment", "(JJ[B)V");
    CbData d{env, listener, mid};

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_BEAM_SEARCH);
    p.beam_search.beam_size = 5;
    p.language = language.c_str();
    p.translate = false;
    p.n_threads = threads;
    p.no_context = true;  // giam hien tuong lap / ao giac keo dai
    p.print_progress = false;
    p.print_realtime = false;
    p.print_timestamps = false;
    p.print_special = false;
    p.new_segment_callback = on_new_segment;
    p.new_segment_callback_user_data = &d;
    p.abort_callback = [](void *) -> bool { return g_abort.load(); };
    p.abort_callback_user_data = nullptr;

    int rc = whisper_full(ctx, p, samples.data(), (int) samples.size());
    __android_log_print(ANDROID_LOG_INFO, TAG, "whisper_full rc=%d", rc);
    return rc;
}
