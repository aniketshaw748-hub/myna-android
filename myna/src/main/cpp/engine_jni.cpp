// SPDX-License-Identifier: GPL-3.0-only
// JNI bridge: open a model, transcribe 16 kHz mono float PCM, close.
#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>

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

// jwords: the user's own words. The engine favours them while it listens (transcribe.cpp,
// docs/prompting.md: once the model has begun one, the rest of it gets a bonus). A model that
// cannot take them ignores them.
extern "C" JNIEXPORT jstring JNICALL
Java_com_aniket_voicebubble_Engine_nativeRun(JNIEnv * env, jobject, jlong handle, jfloatArray jpcm, jobjectArray jwords, jboolean timed) {
    auto * session = reinterpret_cast<transcribe_session *>(handle);
    if (!session) return env->NewStringUTF("");

    std::vector<std::string> words;
    const jsize count = jwords ? env->GetArrayLength(jwords) : 0;
    words.reserve(count);
    for (jsize i = 0; i < count; i++) {
        auto jword = static_cast<jstring>(env->GetObjectArrayElement(jwords, i));
        if (!jword) continue;
        if (const char * utf = env->GetStringUTFChars(jword, nullptr)) {
            words.emplace_back(utf);
            env->ReleaseStringUTFChars(jword, utf);
        }
        env->DeleteLocalRef(jword);
    }
    std::vector<const char *> terms;
    terms.reserve(words.size());
    for (const std::string & word : words) terms.push_back(word.c_str());

    transcribe_run_params params;
    transcribe_run_params_init(&params);
    if (timed) params.timestamps = TRANSCRIBE_TIMESTAMPS_WORD;
    params.vocabulary = terms.empty() ? nullptr : terms.data();
    params.n_vocabulary = static_cast<int32_t>(terms.size());

    jsize n = env->GetArrayLength(jpcm);
    jfloat * pcm = env->GetFloatArrayElements(jpcm, nullptr);
    transcribe_status st = transcribe_run(session, pcm, n, &params);
    env->ReleaseFloatArrayElements(jpcm, pcm, JNI_ABORT);
    if (st != TRANSCRIBE_OK) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "run failed: %s", transcribe_status_string(st));
        return env->NewStringUTF("");
    }
    const char * text = transcribe_full_text(session);
    return env->NewStringUTF(text ? text : "");
}

// Read only while Engine holds its session lock. No audio crosses JNI twice.
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_aniket_voicebubble_Engine_nativeAlignment(JNIEnv * env, jobject, jlong handle) {
    auto * session = reinterpret_cast<transcribe_session *>(handle);
    const int count = session ? transcribe_n_words(session) : 0;
    auto cls = env->FindClass("java/lang/String");
    if (!cls) return nullptr;
    auto out = env->NewObjectArray(count > 0 ? count : 0, cls, nullptr);
    if (!out) return nullptr;
    for (int i = 0; i < count; ++i) {
        transcribe_word w;
        transcribe_word_init(&w);
        if (transcribe_get_word(session, i, &w) != TRANSCRIBE_OK || !w.text) continue;
        auto row = std::to_string(w.t0_ms) + "\t" + std::to_string(w.t1_ms) + "\t" + w.text;
        auto value = env->NewStringUTF(row.c_str());
        if (!value) return nullptr;
        env->SetObjectArrayElement(out, i, value);
        env->DeleteLocalRef(value);
        if (env->ExceptionCheck()) return nullptr;
    }
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_com_aniket_voicebubble_Engine_nativeClose(JNIEnv *, jobject, jlong handle) {
    if (handle) transcribe_close(reinterpret_cast<transcribe_session *>(handle));
}
