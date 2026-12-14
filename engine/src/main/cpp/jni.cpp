// Android glue. Strings cross as UTF-8 byte arrays, not jstring: JNI's NewStringUTF wants "modified" UTF-8 and
// mishandles characters outside the basic plane (emoji), which models produce all the time.
#include <android/log.h>
#include <jni.h>

#include <string>

#include "engine_core.h"

#define TAG "kamal-engine"

static std::string to_string(JNIEnv * env, jbyteArray a) {
    const jsize n = env->GetArrayLength(a);
    std::string s((size_t) n, '\0');
    env->GetByteArrayRegion(a, 0, n, reinterpret_cast<jbyte *>(s.data()));
    return s;
}

static jbyteArray to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray a = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(a, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return a;
}

extern "C" JNIEXPORT void JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeInit(JNIEnv * env, jobject, jbyteArray dir, jbyteArray cache_dir) {
    kamal_backend_init(to_string(env, dir), to_string(env, cache_dir));
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeBackendLog(JNIEnv * env, jobject) {
    return to_bytes(env, kamal_backend_log());
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeLoad(JNIEnv * env, jobject, jbyteArray path, jint n_ctx, jint threads, jboolean use_gpu) {
    std::string error;
    kamal_engine * e = kamal_load(to_string(env, path), n_ctx, threads, use_gpu == JNI_TRUE, error);
    if (!e) {
        jclass cls = env->FindClass("com/barelyhuman/kamal/engine/EngineException");
        env->ThrowNew(cls, error.c_str());
        return 0;
    }
    return reinterpret_cast<jlong>(e);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeChat(JNIEnv * env, jobject, jlong handle, jbyteArray messages, jbyteArray tools,
                                                    jfloat temperature, jint max_tokens, jboolean think, jobject callback) {
    auto * e = reinterpret_cast<kamal_engine *>(handle);
    jclass cb_class = env->GetObjectClass(callback);
    jmethodID on_bytes = env->GetMethodID(cb_class, "onBytes", "(I[B)Z");

    const std::string result = kamal_chat(e, to_string(env, messages), to_string(env, tools), temperature, max_tokens, think,
        [&](int channel, const std::string & piece) {
            jbyteArray bytes = to_bytes(env, piece);
            const jboolean keep_going = env->CallBooleanMethod(callback, on_bytes, (jint) channel, bytes);
            env->DeleteLocalRef(bytes);
            return keep_going == JNI_TRUE && !env->ExceptionCheck();
        });
    return to_bytes(env, result);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeCountTokens(JNIEnv * env, jobject, jlong handle, jbyteArray messages, jbyteArray tools, jboolean think) {
    return kamal_count_tokens(reinterpret_cast<kamal_engine *>(handle), to_string(env, messages), to_string(env, tools), think == JNI_TRUE);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeGpuLayers(JNIEnv *, jobject, jlong handle) {
    return kamal_gpu_layers(reinterpret_cast<kamal_engine *>(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeSetLogFile(JNIEnv * env, jobject, jbyteArray path) {
    kamal_set_log_file(to_string(env, path));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeRecurrent(JNIEnv *, jobject, jlong handle) {
    return kamal_recurrent(reinterpret_cast<kamal_engine *>(handle)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeRecentLog(JNIEnv * env, jobject) {
    return to_bytes(env, kamal_recent_log());
}

extern "C" JNIEXPORT void JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeInterrupt(JNIEnv *, jobject, jlong handle) {
    kamal_interrupt(reinterpret_cast<kamal_engine *>(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeFree(JNIEnv *, jobject, jlong handle) {
    kamal_free(reinterpret_cast<kamal_engine *>(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_com_barelyhuman_kamal_engine_JniApi_nativeClearInterrupt(JNIEnv *, jobject, jlong handle) {
    kamal_clear_interrupt(reinterpret_cast<kamal_engine *>(handle));
}
