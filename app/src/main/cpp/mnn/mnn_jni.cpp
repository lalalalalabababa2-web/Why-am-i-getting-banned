// The bridge between MnnEngine.kt and mnn_engine.cpp. Text crosses as UTF-8 byte arrays.
#include "mnn_engine.h"

#include <jni.h>

#include <string>
#include <vector>

namespace {

std::string bytes(JNIEnv * env, jbyteArray a) {
    if (!a) return {};
    jsize n = env->GetArrayLength(a);
    std::string s(n, '\0');
    env->GetByteArrayRegion(a, 0, n, reinterpret_cast<jbyte *>(s.data()));
    return s;
}

jbyteArray to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray a = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(a, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return a;
}

}  // namespace

extern "C" {

JNIEXPORT jbyteArray JNICALL
Java_app_offlineai_chat_engine_MnnEngine_nativeLoad(JNIEnv * env, jclass, jbyteArray config, jint n_ctx, jint threads, jboolean gpu,
                                                    jbyteArray cache_dir) {
    std::string err = mnn_lite::load(bytes(env, config), n_ctx, threads, gpu, bytes(env, cache_dir));
    return err.empty() ? nullptr : to_bytes(env, err);
}

JNIEXPORT jbyteArray JNICALL
Java_app_offlineai_chat_engine_MnnEngine_nativeChat(JNIEnv * env, jclass, jobjectArray roles, jobjectArray contents, jfloat temp,
                                                    jfloat top_p, jint top_k, jfloat min_p, jfloat repeat, jint max_tokens,
                                                    jboolean thinking, jobject listener) {
    std::vector<mnn_lite::Msg> msgs;
    jsize n = env->GetArrayLength(roles);
    for (jsize i = 0; i < n; i++) {
        auto r = (jbyteArray) env->GetObjectArrayElement(roles, i);
        auto c = (jbyteArray) env->GetObjectArrayElement(contents, i);
        msgs.push_back({bytes(env, r), bytes(env, c)});
        env->DeleteLocalRef(r);
        env->DeleteLocalRef(c);
    }
    mnn_lite::Params p;
    p.temp = temp;
    p.top_p = top_p;
    p.top_k = top_k;
    p.min_p = min_p;
    p.repeat = repeat;
    p.max_tokens = max_tokens;
    p.thinking = thinking;
    jclass cls = listener ? env->GetObjectClass(listener) : nullptr;
    jmethodID on_prompt = cls ? env->GetMethodID(cls, "onPrompt", "(II)V") : nullptr;
    jmethodID on_text = cls ? env->GetMethodID(cls, "onText", "([BI)V") : nullptr;
    std::string out = mnn_lite::chat(
        msgs, p,
        [&](int done, int total) {
            if (on_prompt) env->CallVoidMethod(listener, on_prompt, done, total);
        },
        [&](const std::string & text, int generated) {
            if (!on_text) return;
            jbyteArray a = to_bytes(env, text);
            env->CallVoidMethod(listener, on_text, a, generated);
            env->DeleteLocalRef(a);
        });
    return to_bytes(env, out);
}

JNIEXPORT void JNICALL Java_app_offlineai_chat_engine_MnnEngine_nativeStop(JNIEnv *, jclass) { mnn_lite::stop(); }

JNIEXPORT void JNICALL Java_app_offlineai_chat_engine_MnnEngine_nativeReset(JNIEnv *, jclass) { mnn_lite::reset(); }

JNIEXPORT void JNICALL Java_app_offlineai_chat_engine_MnnEngine_nativeUnload(JNIEnv *, jclass) { mnn_lite::unload(); }

}  // extern "C"
