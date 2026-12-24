package app.cooloo.android

import app.cooloo.android.protocol.ReadStateCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ReadStateCodecTest {
    private val gen = "a".repeat(64)

    @Test
    fun `encodes and decodes v2 generation read state`() {
        val json = ReadStateCodec.encode(12345L, gen)
        val decoded = ReadStateCodec.decode(json)
        assertNotNull(decoded)
        assertEquals(2, decoded!!.version)
        assertEquals(gen, decoded.generation)
        assertEquals(12345L, decoded.readOffset)
    }

    @Test
    fun `decodes legacy v1 read state and rejects malformed generation`() {
        val v1 = ReadStateCodec.decode("{\"version\":1,\"read_offset\":99}\n")
        assertNotNull(v1)
        assertEquals(1, v1!!.version)
        assertNull(v1.generation)
        assertEquals(99L, v1.readOffset)

        assertNull(ReadStateCodec.decode("{\"version\":2,\"generation\":\"short\",\"read_offset\":1}"))
        assertNull(ReadStateCodec.decode("{\"version\":2,\"generation\":\"$gen\",\"read_offset\":-5}"))
    }

    @Test
    fun `merges offsets monotonically`() {
        assertEquals(500L, ReadStateCodec.mergeOffsets(500L, 300L))
        assertEquals(800L, ReadStateCodec.mergeOffsets(500L, 800L))
        assertEquals(500L, ReadStateCodec.mergeOffsets(500L, null))
    }

    @Test
    fun `remote path matches desktop self scope convention`() {
        assertEquals("read/$gen/read-state.json", ReadStateCodec.remotePath(gen))
    }
}
