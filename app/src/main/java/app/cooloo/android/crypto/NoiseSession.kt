package app.cooloo.android.crypto

import java.io.Closeable

class NoiseSession internal constructor(private var handle: Long) : Closeable {
    companion object {
        const val FRAME_MAX_PT = 16384
        const val FRAME_HDR_LEN = 2
        const val FRAME_OVERHEAD = 2 + 16
    }

    private val sendLock = Any()
    private val recvLock = Any()

    fun encryptFrame(plaintext: ByteArray): ByteArray {
        require(plaintext.size <= FRAME_MAX_PT) { "Plaintext exceeds $FRAME_MAX_PT bytes" }
        synchronized(sendLock) {
            check(handle != 0L) { "NoiseSession is closed" }
            return NoiseNative.sessionEncrypt(handle, plaintext)
                ?: throw NoiseCryptoException("Noise frame encryption failed")
        }
    }

    fun decryptFrame(frame: ByteArray): ByteArray {
        synchronized(recvLock) {
            check(handle != 0L) { "NoiseSession is closed" }
            return NoiseNative.sessionDecrypt(handle, frame)
                ?: throw NoiseCryptoException("Noise frame decryption or tag verification failed")
        }
    }

    override fun close() {
        synchronized(sendLock) {
            synchronized(recvLock) {
                val h = handle
                if (h != 0L) {
                    handle = 0L
                    NoiseNative.sessionDestroy(h)
                }
            }
        }
    }
}
