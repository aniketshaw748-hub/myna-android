// SPDX-License-Identifier: GPL-3.0-only
// JNI bridge: open a model, transcribe 16 kHz mono float PCM, close.
#include <jni.h>
#include <android/log.h>
#include <string>

#include "transcribe.h"

#define TAG "VoiceBubbleEngine"

extern "C" JNIEXPORT jlong JNICALL
Java_com_aniket_voicebubble_Engine_nativeOpen(JNIEnv * env, jobject, jstring jpath, jint threads) {
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    transcribe_session_params sp;
    transcribe_session_params_init(&sp);
    sp.n_threads = threads;
    transcribe_session * session = nullptr;
    transcribe_status st = transcribe_open(path, nullptr, &sp, &session);
    env->ReleaseStringUTFChars(jpath, path);
    if (st != TRANSCRIBE_OK) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "open failed: %s", transcribe_status_string(st));
        return 0;
    }
    return reinterpret_cast<jlong>(session);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_aniket_voicebubble_Engine_nativeRun(JNIEnv * env, jobject, jlong handle, jfloatArray jpcm) {
    auto * session = reinterpret_cast<transcribe_session *>(handle);
    if (!session) return env->NewStringUTF("");
    jsize n = env->GetArrayLength(jpcm);
    jfloat * pcm = env->GetFloatArrayElements(jpcm, nullptr);
    transcribe_status st = transcribe_run(session, pcm, n, nullptr);
    env->ReleaseFloatArrayElements(jpcm, pcm, JNI_ABORT);
    if (st != TRANSCRIBE_OK) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "run failed: %s", transcribe_status_string(st));
        return env->NewStringUTF("");
    }
    const char * text = transcribe_full_text(session);
    return env->NewStringUTF(text ? text : "");
}

extern "C" JNIEXPORT void JNICALL
Java_com_aniket_voicebubble_Engine_nativeClose(JNIEnv *, jobject, jlong handle) {
    if (handle) transcribe_close(reinterpret_cast<transcribe_session *>(handle));
}
