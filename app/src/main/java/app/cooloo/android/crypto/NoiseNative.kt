package app.cooloo.android.crypto

import java.io.File

internal object NoiseNative {
    init {
        val hostPath = System.getProperty("cooloo.hostJniPath")
        if (!hostPath.isNullOrBlank() && File(hostPath).isFile) {
            System.load(hostPath)
        } else {
            System.loadLibrary("cooloo_noise")
        }
    }

    @JvmStatic
    external fun publicKey(priv: ByteArray): ByteArray?

    @JvmStatic
    external fun fingerprintHex(pub: ByteArray): String?

    @JvmStatic
    external fun hsCreateInitiator(priv: ByteArray, prologue: ByteArray): Long

    @JvmStatic
    external fun hsCreateResponder(priv: ByteArray, prologue: ByteArray): Long

    @JvmStatic
    external fun hsSetEphemeral(handle: Long, ephemeral: ByteArray)

    @JvmStatic
    external fun hsWriteMsg1(handle: Long, payload: ByteArray?): ByteArray?

    @JvmStatic
    external fun hsReadMsg1(handle: Long, msg1: ByteArray): ByteArray?

    @JvmStatic
    external fun hsWriteMsg2(handle: Long, payload: ByteArray?): ByteArray?

    @JvmStatic
    external fun hsReadMsg2(handle: Long, msg2: ByteArray): ByteArray?

    @JvmStatic
    external fun hsWriteMsg3(handle: Long, payload: ByteArray?): ByteArray?

    @JvmStatic
    external fun hsReadMsg3(handle: Long, msg3: ByteArray): ByteArray?

    @JvmStatic
    external fun hsHash(handle: Long): ByteArray?

    @JvmStatic
    external fun hsSplit(handle: Long): Long

    @JvmStatic
    external fun hsDestroy(handle: Long)

    @JvmStatic
    external fun sessionEncrypt(handle: Long, plaintext: ByteArray): ByteArray?

    @JvmStatic
    external fun sessionDecrypt(handle: Long, frame: ByteArray): ByteArray?

    @JvmStatic
    external fun sessionDestroy(handle: Long)
}
