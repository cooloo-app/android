#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "noise_xx.h"

static void zero_mem(void *p, size_t n) {
    volatile uint8_t *vp = (volatile uint8_t *)p;
    while (n--) {
        *vp++ = 0;
    }
}

static jbyteArray to_jbytes(JNIEnv *env, const uint8_t *buf, size_t len) {
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
    if (!arr) return NULL;
    if (len > 0) {
        (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)buf);
    }
    return arr;
}

JNIEXPORT jbyteArray JNICALL
Java_app_cooloo_android_crypto_NoiseNative_publicKey(
        JNIEnv *env, jclass clazz, jbyteArray privArr) {
    (void)clazz;
    if (!privArr || (*env)->GetArrayLength(env, privArr) != NOISE_KEY_LEN) return NULL;
    uint8_t priv[NOISE_KEY_LEN];
    uint8_t pub[NOISE_KEY_LEN];
    (*env)->GetByteArrayRegion(env, privArr, 0, NOISE_KEY_LEN, (jbyte *)priv);
    noise_public_key(pub, priv);
    zero_mem(priv, sizeof(priv));
    jbyteArray out = to_jbytes(env, pub, NOISE_KEY_LEN);
    zero_mem(pub, sizeof(pub));
    return out;
}

JNIEXPORT jstring JNICALL
Java_app_cooloo_android_crypto_NoiseNative_fingerprintHex(
        JNIEnv *env, jclass clazz, jbyteArray pubArr) {
    (void)clazz;
    if (!pubArr || (*env)->GetArrayLength(env, pubArr) != NOISE_KEY_LEN) return NULL;
    uint8_t pub[NOISE_KEY_LEN];
    char hex[65];
    (*env)->GetByteArrayRegion(env, pubArr, 0, NOISE_KEY_LEN, (jbyte *)pub);
    noise_fingerprint_hex(hex, pub);
    return (*env)->NewStringUTF(env, hex);
}

JNIEXPORT jlong JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsCreateInitiator(
        JNIEnv *env, jclass clazz, jbyteArray privArr, jbyteArray prologueArr) {
    (void)clazz;
    if (!privArr || (*env)->GetArrayLength(env, privArr) != NOISE_KEY_LEN) return 0;
    noise_hs *hs = (noise_hs *)calloc(1, sizeof(noise_hs));
    if (!hs) return 0;

    uint8_t priv[NOISE_KEY_LEN];
    (*env)->GetByteArrayRegion(env, privArr, 0, NOISE_KEY_LEN, (jbyte *)priv);

    size_t plen = prologueArr ? (size_t)(*env)->GetArrayLength(env, prologueArr) : 0;
    jbyte *pbytes = (plen > 0) ? (*env)->GetByteArrayElements(env, prologueArr, NULL) : NULL;

    noise_hs_init_initiator(hs, priv, (const uint8_t *)pbytes, plen);

    if (pbytes) {
        (*env)->ReleaseByteArrayElements(env, prologueArr, pbytes, JNI_ABORT);
    }
    zero_mem(priv, sizeof(priv));
    return (jlong)(uintptr_t)hs;
}

JNIEXPORT jlong JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsCreateResponder(
        JNIEnv *env, jclass clazz, jbyteArray privArr, jbyteArray prologueArr) {
    (void)clazz;
    if (!privArr || (*env)->GetArrayLength(env, privArr) != NOISE_KEY_LEN) return 0;
    noise_hs *hs = (noise_hs *)calloc(1, sizeof(noise_hs));
    if (!hs) return 0;

    uint8_t priv[NOISE_KEY_LEN];
    (*env)->GetByteArrayRegion(env, privArr, 0, NOISE_KEY_LEN, (jbyte *)priv);

    size_t plen = prologueArr ? (size_t)(*env)->GetArrayLength(env, prologueArr) : 0;
    jbyte *pbytes = (plen > 0) ? (*env)->GetByteArrayElements(env, prologueArr, NULL) : NULL;

    noise_hs_init_responder(hs, priv, (const uint8_t *)pbytes, plen);

    if (pbytes) {
        (*env)->ReleaseByteArrayElements(env, prologueArr, pbytes, JNI_ABORT);
    }
    zero_mem(priv, sizeof(priv));
    return (jlong)(uintptr_t)hs;
}

JNIEXPORT void JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsSetEphemeral(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray ephArr) {
    (void)clazz;
    noise_hs *hs = (noise_hs *)(uintptr_t)handle;
    if (!hs || !ephArr || (*env)->GetArrayLength(env, ephArr) != NOISE_KEY_LEN) return;
    uint8_t e[NOISE_KEY_LEN];
    (*env)->GetByteArrayRegion(env, ephArr, 0, NOISE_KEY_LEN, (jbyte *)e);
    noise_hs_set_ephemeral(hs, e);
    zero_mem(e, sizeof(e));
}

JNIEXPORT jbyteArray JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsWriteMsg1(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray payloadArr) {
    (void)clazz;
    noise_hs *hs = (noise_hs *)(uintptr_t)handle;
    if (!hs) return NULL;
    size_t plen = payloadArr ? (size_t)(*env)->GetArrayLength(env, payloadArr) : 0;
    if (plen > NOISE_HS_MAX_PAYLOAD) return NULL;

    uint8_t out[NOISE_MSG1_LEN + NOISE_HS_MAX_PAYLOAD];
    jbyte *pbytes = (plen > 0) ? (*env)->GetByteArrayElements(env, payloadArr, NULL) : NULL;
    size_t n = noise_hs_write_msg1(hs, out, sizeof(out), (const uint8_t *)pbytes, plen);
    if (pbytes) {
        (*env)->ReleaseByteArrayElements(env, payloadArr, pbytes, JNI_ABORT);
    }
    if (n == 0) return NULL;
    return to_jbytes(env, out, n);
}

JNIEXPORT jbyteArray JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsReadMsg1(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray msg1Arr) {
    (void)clazz;
    noise_hs *hs = (noise_hs *)(uintptr_t)handle;
    if (!hs || !msg1Arr) return NULL;
    jsize inLen = (*env)->GetArrayLength(env, msg1Arr);
    jbyte *inBytes = (*env)->GetByteArrayElements(env, msg1Arr, NULL);
    if (!inBytes) return NULL;

    uint8_t pt[NOISE_HS_MAX_PAYLOAD];
    size_t ptLen = 0;
    int rc = noise_hs_read_msg1(hs, (const uint8_t *)inBytes, (size_t)inLen, pt, sizeof(pt), &ptLen);
    (*env)->ReleaseByteArrayElements(env, msg1Arr, inBytes, JNI_ABORT);
    if (rc != 0) return NULL;
    return to_jbytes(env, pt, ptLen);
}

JNIEXPORT jbyteArray JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsWriteMsg2(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray payloadArr) {
    (void)clazz;
    noise_hs *hs = (noise_hs *)(uintptr_t)handle;
    if (!hs) return NULL;
    size_t plen = payloadArr ? (size_t)(*env)->GetArrayLength(env, payloadArr) : 0;
    if (plen > NOISE_HS_MAX_PAYLOAD) return NULL;

    uint8_t out[NOISE_MSG2_LEN + NOISE_HS_MAX_PAYLOAD];
    jbyte *pbytes = (plen > 0) ? (*env)->GetByteArrayElements(env, payloadArr, NULL) : NULL;
    size_t n = noise_hs_write_msg2(hs, out, sizeof(out), (const uint8_t *)pbytes, plen);
    if (pbytes) {
        (*env)->ReleaseByteArrayElements(env, payloadArr, pbytes, JNI_ABORT);
    }
    if (n == 0) return NULL;
    return to_jbytes(env, out, n);
}

JNIEXPORT jbyteArray JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsReadMsg2(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray msg2Arr) {
    (void)clazz;
    noise_hs *hs = (noise_hs *)(uintptr_t)handle;
    if (!hs || !msg2Arr) return NULL;
    jsize inLen = (*env)->GetArrayLength(env, msg2Arr);
    jbyte *inBytes = (*env)->GetByteArrayElements(env, msg2Arr, NULL);
    if (!inBytes) return NULL;

    uint8_t pt[NOISE_HS_MAX_PAYLOAD];
    size_t ptLen = 0;
    int rc = noise_hs_read_msg2(hs, (const uint8_t *)inBytes, (size_t)inLen, pt, sizeof(pt), &ptLen);
    (*env)->ReleaseByteArrayElements(env, msg2Arr, inBytes, JNI_ABORT);
    if (rc != 0 || !hs->has_rs) return NULL;

    /* Return 32-byte remote static public key + extracted payload */
    uint8_t combined[NOISE_KEY_LEN + NOISE_HS_MAX_PAYLOAD];
    memcpy(combined, hs->rs, NOISE_KEY_LEN);
    if (ptLen > 0) {
        memcpy(combined + NOISE_KEY_LEN, pt, ptLen);
    }
    return to_jbytes(env, combined, NOISE_KEY_LEN + ptLen);
}

JNIEXPORT jbyteArray JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsWriteMsg3(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray payloadArr) {
    (void)clazz;
    noise_hs *hs = (noise_hs *)(uintptr_t)handle;
    if (!hs) return NULL;
    size_t plen = payloadArr ? (size_t)(*env)->GetArrayLength(env, payloadArr) : 0;
    if (plen > NOISE_HS_MAX_PAYLOAD) return NULL;

    uint8_t out[NOISE_MSG3_LEN + NOISE_HS_MAX_PAYLOAD];
    jbyte *pbytes = (plen > 0) ? (*env)->GetByteArrayElements(env, payloadArr, NULL) : NULL;
    size_t n = noise_hs_write_msg3(hs, out, sizeof(out), (const uint8_t *)pbytes, plen);
    if (pbytes) {
        (*env)->ReleaseByteArrayElements(env, payloadArr, pbytes, JNI_ABORT);
    }
    if (n == 0) return NULL;
    return to_jbytes(env, out, n);
}

JNIEXPORT jbyteArray JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsReadMsg3(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray msg3Arr) {
    (void)clazz;
    noise_hs *hs = (noise_hs *)(uintptr_t)handle;
    if (!hs || !msg3Arr) return NULL;
    jsize inLen = (*env)->GetArrayLength(env, msg3Arr);
    jbyte *inBytes = (*env)->GetByteArrayElements(env, msg3Arr, NULL);
    if (!inBytes) return NULL;

    uint8_t pt[NOISE_HS_MAX_PAYLOAD];
    size_t ptLen = 0;
    int rc = noise_hs_read_msg3(hs, (const uint8_t *)inBytes, (size_t)inLen, pt, sizeof(pt), &ptLen);
    (*env)->ReleaseByteArrayElements(env, msg3Arr, inBytes, JNI_ABORT);
    if (rc != 0) return NULL;
    return to_jbytes(env, pt, ptLen);
}

JNIEXPORT jbyteArray JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsHash(
        JNIEnv *env, jclass clazz, jlong handle) {
    (void)clazz;
    noise_hs *hs = (noise_hs *)(uintptr_t)handle;
    if (!hs) return NULL;
    uint8_t h[NOISE_HASH_LEN];
    noise_hs_hash(hs, h);
    return to_jbytes(env, h, NOISE_HASH_LEN);
}

JNIEXPORT jlong JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsSplit(
        JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    noise_hs *hs = (noise_hs *)(uintptr_t)handle;
    if (!hs || hs->step != 3) return 0;
    noise_session *sess = (noise_session *)calloc(1, sizeof(noise_session));
    if (!sess) return 0;
    noise_hs_split(hs, sess);
    return (jlong)(uintptr_t)sess;
}

JNIEXPORT void JNICALL
Java_app_cooloo_android_crypto_NoiseNative_hsDestroy(
        JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    noise_hs *hs = (noise_hs *)(uintptr_t)handle;
    if (!hs) return;
    zero_mem(hs, sizeof(noise_hs));
    free(hs);
}

JNIEXPORT jbyteArray JNICALL
Java_app_cooloo_android_crypto_NoiseNative_sessionEncrypt(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray ptArr) {
    (void)clazz;
    noise_session *sess = (noise_session *)(uintptr_t)handle;
    if (!sess || !ptArr) return NULL;
    jsize ptLen = (*env)->GetArrayLength(env, ptArr);
    if (ptLen < 0 || ptLen > NOISE_FRAME_MAX_PT) return NULL;

    jbyte *ptBytes = (ptLen > 0) ? (*env)->GetByteArrayElements(env, ptArr, NULL) : NULL;
    uint8_t out[NOISE_FRAME_MAX_PT + NOISE_FRAME_OVERHEAD];
    size_t n = noise_session_send(sess, (const uint8_t *)ptBytes, (size_t)ptLen, out, sizeof(out));
    if (ptBytes) {
        (*env)->ReleaseByteArrayElements(env, ptArr, ptBytes, JNI_ABORT);
    }
    if (n == 0) return NULL;
    return to_jbytes(env, out, n);
}

JNIEXPORT jbyteArray JNICALL
Java_app_cooloo_android_crypto_NoiseNative_sessionDecrypt(
        JNIEnv *env, jclass clazz, jlong handle, jbyteArray frameArr) {
    (void)clazz;
    noise_session *sess = (noise_session *)(uintptr_t)handle;
    if (!sess || !frameArr) return NULL;
    jsize frameLen = (*env)->GetArrayLength(env, frameArr);
    if (frameLen < NOISE_FRAME_OVERHEAD || frameLen > NOISE_FRAME_MAX_PT + NOISE_FRAME_OVERHEAD) {
        return NULL;
    }

    jbyte *frameBytes = (*env)->GetByteArrayElements(env, frameArr, NULL);
    if (!frameBytes) return NULL;
    uint8_t out[NOISE_FRAME_MAX_PT];
    long n = noise_session_recv(sess, (const uint8_t *)frameBytes, (size_t)frameLen, out, sizeof(out));
    (*env)->ReleaseByteArrayElements(env, frameArr, frameBytes, JNI_ABORT);
    if (n < 0) return NULL;
    return to_jbytes(env, out, (size_t)n);
}

JNIEXPORT void JNICALL
Java_app_cooloo_android_crypto_NoiseNative_sessionDestroy(
        JNIEnv *env, jclass clazz, jlong handle) {
    (void)env;
    (void)clazz;
    noise_session *sess = (noise_session *)(uintptr_t)handle;
    if (!sess) return;
    zero_mem(sess, sizeof(noise_session));
    free(sess);
}
