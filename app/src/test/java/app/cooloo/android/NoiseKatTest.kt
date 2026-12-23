package app.cooloo.android

import app.cooloo.android.crypto.NoiseHandshake
import app.cooloo.android.crypto.NoiseSession
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class NoiseKatTest {
    private fun unhex(hex: String): ByteArray {
        if (hex.isEmpty()) return ByteArray(0)
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    @Test
    fun `passes official cacophony Noise_XX_25519_ChaChaPoly_BLAKE2b vectors through JNI`() {
        val stream = javaClass.classLoader!!.getResourceAsStream("vectors/noise_xx_25519_chachapoly_blake2b.json")
        assertNotNull("Missing noise vector JSON", stream)
        val doc = JSONObject(stream!!.bufferedReader().use { it.readText() })
        val vectors = doc.getJSONArray("vectors")
        assertTrueNonEmpty(vectors.length())

        for (vIdx in 0 until vectors.length()) {
            val vec = vectors.getJSONObject(vIdx)
            val initStatic = unhex(vec.getString("init_static"))
            val initEph = unhex(vec.getString("init_ephemeral"))
            val respStatic = unhex(vec.getString("resp_static"))
            val respEph = unhex(vec.getString("resp_ephemeral"))
            val prologue = unhex(vec.optString("init_prologue", ""))
            val msgs = vec.getJSONArray("messages")

            val initHs = NoiseHandshake.createInitiator(initStatic, prologue)
            val respHs = NoiseHandshake.createResponder(respStatic, prologue)
            try {
                initHs.setEphemeralForTest(initEph)
                respHs.setEphemeralForTest(respEph)

                // msg1: i -> r
                val m0 = msgs.getJSONObject(0)
                val p0 = unhex(m0.getString("payload"))
                val c0 = unhex(m0.getString("ciphertext"))
                val gotM1 = initHs.writeMsg1(p0)
                assertArrayEquals("msg1 ciphertext mismatch", c0, gotM1)
                val gotP0 = respHs.readMsg1(gotM1)
                assertArrayEquals("msg1 payload mismatch", p0, gotP0)

                // msg2: r -> i
                val m1 = msgs.getJSONObject(1)
                val p1 = unhex(m1.getString("payload"))
                val c1 = unhex(m1.getString("ciphertext"))
                val gotM2 = respHs.writeMsg2(p1)
                assertArrayEquals("msg2 ciphertext mismatch", c1, gotM2)
                val res2 = initHs.readMsg2(gotM2)
                assertArrayEquals("msg2 payload mismatch", p1, res2.payload)
                assertEquals(
                    NoiseHandshake.fingerprintHex(NoiseHandshake.derivePublicKey(respStatic)),
                    res2.serverFingerprint
                )

                // msg3: i -> r
                val m2 = msgs.getJSONObject(2)
                val p2 = unhex(m2.getString("payload"))
                val c2 = unhex(m2.getString("ciphertext"))
                val gotM3 = initHs.writeMsg3(p2)
                assertArrayEquals("msg3 ciphertext mismatch", c2, gotM3)
                val gotP2 = respHs.readMsg3(gotM3)
                assertArrayEquals("msg3 payload mismatch", p2, gotP2)

                // Split into transport sessions
                val initSess = initHs.splitAndClose()
                val respSess = respHs.splitAndClose()
                try {
                    for (i in 3 until msgs.length()) {
                        val m = msgs.getJSONObject(i)
                        val pt = unhex(m.getString("payload"))
                        val wantCt = unhex(m.getString("ciphertext"))
                        val fromInit = (i % 2 == 0)
                        val sender = if (fromInit) initSess else respSess
                        val receiver = if (fromInit) respSess else initSess

                        val frame = sender.encryptFrame(pt)
                        val frameCt = frame.copyOfRange(NoiseSession.FRAME_HDR_LEN, frame.size)
                        assertArrayEquals("transport msg $i ct mismatch", wantCt, frameCt)
                        val dec = receiver.decryptFrame(frame)
                        assertArrayEquals("transport msg $i pt mismatch", pt, dec)
                    }
                } finally {
                    initSess.close()
                    respSess.close()
                }
            } finally {
                initHs.close()
                respHs.close()
            }
        }
    }

    private fun assertTrueNonEmpty(n: Int) {
        if (n <= 0) throw AssertionError("Expected non-empty vectors")
    }
}
