package app.cooloo.android

import app.cooloo.android.protocol.ThreadConvention
import app.cooloo.android.protocol.ThreadMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadConventionTest {
    private val rootUuid = "550e8400e29b41d4a716446655440000"
    private val replyUuid1 = "550e8400e29b41d4a716446655440001"
    private val replyUuid2 = "550e8400e29b41d4a716446655440002"

    @Test
    fun `validates canonical lowercase UUIDv4 only`() {
        assertTrue(ThreadConvention.isValidUuid(rootUuid))
        assertFalse(ThreadConvention.isValidUuid(rootUuid.uppercase()))
        assertFalse(ThreadConvention.isValidUuid("550e8400e29b11d4a716446655440000")) // version 1
        assertFalse(ThreadConvention.isValidUuid("550e8400e29b41d40716446655440000")) // variant 0
        assertFalse(ThreadConvention.isValidUuid("short"))
    }

    @Test
    fun `parses LF and CRLF headers and rejects escaped or malformed`() {
        val (idLf, bodyLf) = ThreadConvention.parse("@thread/1 msg:$rootUuid\n\nhello\nworld")
        assertEquals(rootUuid, idLf)
        assertEquals("hello\nworld", bodyLf)

        val (idCrlf, bodyCrlf) = ThreadConvention.parse("@thread/1 msg:$rootUuid\r\n\r\nhi")
        assertEquals(rootUuid, idCrlf)
        assertEquals("hi", bodyCrlf)

        val escaped = "\\@thread/1 msg:$rootUuid\n\nliteral"
        val (idEsc, bodyEsc) = ThreadConvention.parse(escaped)
        assertNull(idEsc)
        assertEquals(escaped, bodyEsc)

        val noSep = "@thread/1 msg:$rootUuid\nmissing blank line"
        assertNull(ThreadConvention.parse(noSep).first)
    }

    @Test
    fun `prepareForSend trims outer whitespace without losing header`() {
        val res = ThreadConvention.prepareForSend("  @thread/1 msg:$rootUuid\n\n  hello  \n\n").getOrThrow()
        assertEquals("@thread/1 msg:$rootUuid\n\nhello", res.first)
        assertEquals(rootUuid, res.second)

        val emptyReply = ThreadConvention.prepareForSend("@thread/1 msg:$rootUuid\n\n   ")
        assertTrue(emptyReply.isFailure)
    }

    @Test
    fun `flat projection groups replies under root and enforces peer isolation`() {
        val messages = listOf(
            ThreadMessage(id = rootUuid, ts = 100, from = "a".repeat(64), to = "r".repeat(64), text = "root", context = "room1"),
            ThreadMessage(id = replyUuid2, ts = 120, from = "b".repeat(64), to = "r".repeat(64), text = "@thread/1 msg:$rootUuid\n\nr2", context = "room1"),
            ThreadMessage(id = replyUuid1, ts = 110, from = "c".repeat(64), to = "r".repeat(64), text = "@thread/1 msg:$rootUuid\n\nr1", context = "room1"),
            ThreadMessage(id = "550e8400e29b41d4a716446655440003", ts = 130, from = "d".repeat(64), to = "r".repeat(64), text = "@thread/1 msg:$rootUuid\n\nwrong peer", context = "peer2")
        )
        val projected = ThreadConvention.projectFlat(messages)
        assertEquals(4, projected.size)
        assertEquals(rootUuid, projected[0].message.id)
        assertFalse(projected[0].isReply)
        assertEquals(replyUuid1, projected[1].message.id)
        assertTrue(projected[1].isReply)
        assertEquals(replyUuid2, projected[2].message.id)
        assertTrue(projected[2].isReply)
        assertEquals("无法归组：无效线程引用", projected[3].problem)
    }

    @Test
    fun `enforces 9 reply local soft limit including pending sends`() {
        val root = ThreadMessage(id = rootUuid, ts = 100, from = "a".repeat(64), to = "r".repeat(64), text = "root", context = "room1")
        val replies = (1..8).map { i ->
            ThreadMessage(
                id = "550e8400e29b41d4a71644665544001$i",
                ts = 100L + i,
                from = "b".repeat(64),
                to = "r".repeat(64),
                text = "@thread/1 msg:$rootUuid\n\nr$i",
                context = "room1"
            )
        }
        val list = listOf(root) + replies
        assertEquals(8, ThreadConvention.replyCount(root, list))
        val pending = listOf("550e8400e29b41d4a716446655440099" to "@thread/1 msg:$rootUuid\n\npending")
        assertEquals(9, ThreadConvention.replyCount(root, list, pending))
    }
}
