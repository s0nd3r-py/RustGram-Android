// [DICTATION] JNI for tinylid (spoken language identification): org.telegram.ui.Dictation.DictationLid
#include <jni.h>
#include <stdlib.h>
#include "tinylid.h"

JNIEXPORT jlong Java_org_telegram_ui_Dictation_DictationLid_nativeLoad(JNIEnv *env, jclass clazz, jbyteArray model) {
    if (model == NULL) return 0;
    const jsize len = (*env)->GetArrayLength(env, model);
    jbyte *bytes = (*env)->GetByteArrayElements(env, model, NULL);
    if (bytes == NULL) {
        return 0;
    }
    TinylidModel *m = tinylid_load((const uint8_t *) bytes, (size_t) len);
    (*env)->ReleaseByteArrayElements(env, model, bytes, JNI_ABORT);
    return (jlong) (intptr_t) m;
}

JNIEXPORT void Java_org_telegram_ui_Dictation_DictationLid_nativeFree(JNIEnv *env, jclass clazz, jlong model) {
    tinylid_free((TinylidModel *) (intptr_t) model);
}

JNIEXPORT jobjectArray Java_org_telegram_ui_Dictation_DictationLid_nativeLanguages(JNIEnv *env, jclass clazz, jlong model) {
    const TinylidModel *m = (const TinylidModel *) (intptr_t) model;
    const uint32_t n = tinylid_num_languages(m);
    jobjectArray out = (*env)->NewObjectArray(env, (jsize) n, (*env)->FindClass(env, "java/lang/String"), NULL);
    if (out == NULL) return NULL;
    for (uint32_t i = 0; i < n; i++) {
        jstring s = (*env)->NewStringUTF(env, tinylid_language(m, i));
        (*env)->SetObjectArrayElement(env, out, (jsize) i, s);
        (*env)->DeleteLocalRef(env, s);
    }
    return out;
}

/** 16 kHz mono PCM16 little-endian [offset, offset + length) of {@code pcm} → probabilities into {@code probs}. */
JNIEXPORT jboolean Java_org_telegram_ui_Dictation_DictationLid_nativePredict(JNIEnv *env, jclass clazz, jlong model, jbyteArray pcm, jint offset, jint length, jboolean exact, jfloatArray probs) {
    const TinylidModel *m = (const TinylidModel *) (intptr_t) model;
    if (m == NULL || pcm == NULL || probs == NULL || offset < 0 || length < 0 || (length & 1) ||
        (uint32_t) (*env)->GetArrayLength(env, probs) < tinylid_num_languages(m)) return JNI_FALSE;
    const jsize available = (*env)->GetArrayLength(env, pcm);
    if (offset > available || length > available - offset) return JNI_FALSE;
    const size_t n = (size_t) length / 2;
    if (n > (SIZE_MAX - 1) / sizeof(float)) return JNI_FALSE;
    float *audio = (float *) malloc(n * sizeof(float) + 1);
    if (audio == NULL) {
        return JNI_FALSE;
    }
    jbyte *bytes = (*env)->GetByteArrayElements(env, pcm, NULL);
    if (bytes == NULL) {
        free(audio);
        return JNI_FALSE;
    }
    const uint8_t *p = (const uint8_t *) bytes + offset;
    for (size_t i = 0; i < n; i++) {
        audio[i] = (int16_t) (p[i * 2] | (p[i * 2 + 1] << 8)) / 32768.0f;
    }
    (*env)->ReleaseByteArrayElements(env, pcm, bytes, JNI_ABORT);
    jfloat *out = (*env)->GetFloatArrayElements(env, probs, NULL);
    if (out == NULL) {
        free(audio);
        return JNI_FALSE;
    }
    const int32_t r = tinylid_predict(m, audio, n, 16000, exact ? 1 : 0, out);
    (*env)->ReleaseFloatArrayElements(env, probs, out, 0);
    free(audio);
    return r == 0 ? JNI_TRUE : JNI_FALSE;
}

/** {@code probs} (from nativePredict) limited in place to the comma-separated language codes {@code langs} ("ru,en"):
 *  a language outside them gives its probability to its closest listed one (uk → ru), else to "other". */
JNIEXPORT jboolean Java_org_telegram_ui_Dictation_DictationLid_nativeRestrict(JNIEnv *env, jclass clazz, jlong model, jfloatArray probs, jstring langs) {
    const TinylidModel *m = (const TinylidModel *) (intptr_t) model;
    if (m == NULL || probs == NULL || langs == NULL || (uint32_t) (*env)->GetArrayLength(env, probs) < tinylid_num_languages(m)) {
        return JNI_FALSE;
    }
    const char *list = (*env)->GetStringUTFChars(env, langs, NULL);
    if (list == NULL) {
        return JNI_FALSE;
    }
    jfloat *p = (*env)->GetFloatArrayElements(env, probs, NULL);
    const int32_t r = p != NULL ? tinylid_restrict(m, p, list, p) : -1;
    if (p != NULL) {
        (*env)->ReleaseFloatArrayElements(env, probs, p, 0);
    }
    (*env)->ReleaseStringUTFChars(env, langs, list);
    return r == 0 ? JNI_TRUE : JNI_FALSE;
}
