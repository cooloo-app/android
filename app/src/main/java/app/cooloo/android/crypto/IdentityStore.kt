package app.cooloo.android.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface KeyCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(blob: ByteArray): ByteArray
}

class AndroidKeystoreCipher(
    private val alias: String = "cooloo_identity_wrap_key"
) : KeyCipher {
    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(alias, null) as? SecretKey
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain)
        return byteArrayOf(iv.size.toByte()) + iv + ct
    }

    override fun decrypt(blob: ByteArray): ByteArray {
        require(blob.size > 2) { "Corrupt encrypted identity blob" }
        val ivLen = blob[0].toInt() and 0xFF
        require(ivLen in 12..32 && blob.size > 1 + ivLen) { "Invalid GCM IV length" }
        val iv = blob.copyOfRange(1, 1 + ivLen)
        val ct = blob.copyOfRange(1 + ivLen, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ct)
    }
}

class PlainFileCipher : KeyCipher {
    override fun encrypt(plain: ByteArray): ByteArray = plain.copyOf()
    override fun decrypt(blob: ByteArray): ByteArray = blob.copyOf()
}

class IdentityStore(
    private val identityFile: File,
    private val cipher: KeyCipher = AndroidKeystoreCipher()
) {
    private val lock = Any()
    private val random = SecureRandom()

    @Volatile
    private var cachedPriv: ByteArray? = null

    @Volatile
    private var cachedPubHex: String? = null

    fun ensureIdentity(): String {
        synchronized(lock) {
            val priv = loadOrCreatePrivateKeyLocked()
            return cachedPubHex ?: computePubHex(priv).also { cachedPubHex = it }
        }
    }

    fun publicKeyHex(): String = ensureIdentity()

    fun privateKey(): ByteArray {
        synchronized(lock) {
            return loadOrCreatePrivateKeyLocked().copyOf()
        }
    }

    fun hasIdentity(): Boolean = identityFile.isFile

    private fun loadOrCreatePrivateKeyLocked(): ByteArray {
        cachedPriv?.let { return it }
        if (identityFile.isFile) {
            val blob = identityFile.readBytes()
            val priv = cipher.decrypt(blob)
            require(priv.size == NoiseHandshake.KEY_LEN) { "Invalid private key length: ${priv.size}" }
            cachedPriv = priv
            cachedPubHex = computePubHex(priv)
            return priv
        }

        val priv = ByteArray(NoiseHandshake.KEY_LEN)
        random.nextBytes(priv)
        identityFile.parentFile?.mkdirs()
        val encrypted = cipher.encrypt(priv)
        val tmp = File(identityFile.parentFile, "${identityFile.name}.tmp")
        tmp.writeBytes(encrypted)
        if (!tmp.renameTo(identityFile)) {
            identityFile.writeBytes(encrypted)
            tmp.delete()
        }
        cachedPriv = priv
        cachedPubHex = computePubHex(priv)
        return priv
    }

    private fun computePubHex(priv: ByteArray): String {
        val pub = NoiseHandshake.derivePublicKey(priv)
        return NoiseHandshake.toLowerHex(pub)
    }
}
