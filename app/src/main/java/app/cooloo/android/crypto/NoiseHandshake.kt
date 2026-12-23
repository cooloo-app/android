package app.cooloo.android.crypto

import java.io.Closeable

class NoiseCryptoException(message: String) : RuntimeException(message)

class NoiseHandshake private constructor(private var handle: Long) : Closeable {
    companion object {
        const val KEY_LEN = 32
        const val MSG1_LEN = 32
        const val MSG2_LEN = 96
        const val MSG3_LEN = 64
        val COOLOO_PROLOGUE: ByteArray = "cooloo-v2".toByteArray(Charsets.US_ASCII)

        fun createInitiator(
            staticPriv: ByteArray,
            prologue: ByteArray = COOLOO_PROLOGUE
        ): NoiseHandshake {
            require(staticPriv.size == KEY_LEN) { "staticPriv must be 32 bytes" }
            val h = NoiseNative.hsCreateInitiator(staticPriv, prologue)
            if (h == 0L) throw NoiseCryptoException("Failed to initialize Noise initiator")
            return NoiseHandshake(h)
        }

        fun createResponder(
            staticPriv: ByteArray,
            prologue: ByteArray = COOLOO_PROLOGUE
        ): NoiseHandshake {
            require(staticPriv.size == KEY_LEN) { "staticPriv must be 32 bytes" }
            val h = NoiseNative.hsCreateResponder(staticPriv, prologue)
            if (h == 0L) throw NoiseCryptoException("Failed to initialize Noise responder")
            return NoiseHandshake(h)
        }

        fun derivePublicKey(priv: ByteArray): ByteArray {
            require(priv.size == KEY_LEN) { "priv must be 32 bytes" }
            return NoiseNative.publicKey(priv)
                ?: throw NoiseCryptoException("Failed to derive public key")
        }

        fun fingerprintHex(pub: ByteArray): String {
            require(pub.size == KEY_LEN) { "pub must be 32 bytes" }
            return NoiseNative.fingerprintHex(pub)
                ?: throw NoiseCryptoException("Failed to compute fingerprint")
        }

        fun toLowerHex(bytes: ByteArray): String =
            bytes.joinToString("") { "%02x".format(it) }
    }

    data class Msg2Result(
        val remoteStaticPub: ByteArray,
        val payload: ByteArray
    ) {
        val serverFingerprint: String get() = fingerprintHex(remoteStaticPub)
    }

    internal fun setEphemeralForTest(ephemeral: ByteArray) {
        checkHandle()
        NoiseNative.hsSetEphemeral(handle, ephemeral)
    }

    fun writeMsg1(payload: ByteArray? = null): ByteArray {
        checkHandle()
        return NoiseNative.hsWriteMsg1(handle, payload)
            ?: throw NoiseCryptoException("Failed to write Noise msg1 (RNG or state error)")
    }

    fun readMsg1(msg1: ByteArray): ByteArray {
        checkHandle()
        return NoiseNative.hsReadMsg1(handle, msg1)
            ?: throw NoiseCryptoException("Failed to read Noise msg1")
    }

    fun writeMsg2(payload: ByteArray? = null): ByteArray {
        checkHandle()
        return NoiseNative.hsWriteMsg2(handle, payload)
            ?: throw NoiseCryptoException("Failed to write Noise msg2")
    }

    fun readMsg2(msg2: ByteArray): Msg2Result {
        checkHandle()
        val combined = NoiseNative.hsReadMsg2(handle, msg2)
            ?: throw NoiseCryptoException("Failed to read or authenticate Noise msg2")
        if (combined.size < KEY_LEN) {
            throw NoiseCryptoException("Corrupt msg2 output")
        }
        val remoteStatic = combined.copyOfRange(0, KEY_LEN)
        val payload = combined.copyOfRange(KEY_LEN, combined.size)
        return Msg2Result(remoteStatic, payload)
    }

    fun writeMsg3(payload: ByteArray? = null): ByteArray {
        checkHandle()
        return NoiseNative.hsWriteMsg3(handle, payload)
            ?: throw NoiseCryptoException("Failed to write Noise msg3")
    }

    fun readMsg3(msg3: ByteArray): ByteArray {
        checkHandle()
        return NoiseNative.hsReadMsg3(handle, msg3)
            ?: throw NoiseCryptoException("Failed to read Noise msg3")
    }

    internal fun handshakeHashForTest(): ByteArray {
        checkHandle()
        return NoiseNative.hsHash(handle)
            ?: throw NoiseCryptoException("Failed to read handshake hash")
    }

    fun splitAndClose(): NoiseSession {
        checkHandle()
        val sessHandle = NoiseNative.hsSplit(handle)
        close()
        if (sessHandle == 0L) throw NoiseCryptoException("Failed to split Noise session")
        return NoiseSession(sessHandle)
    }

    private fun checkHandle() {
        check(handle != 0L) { "NoiseHandshake already closed" }
    }

    override fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            NoiseNative.hsDestroy(h)
        }
    }
}
