package app.cooloo.android

import app.cooloo.android.crypto.IdentityStore
import app.cooloo.android.crypto.KnownServersStore
import app.cooloo.android.crypto.PlainFileCipher
import app.cooloo.android.protocol.CoolooConnection
import app.cooloo.android.protocol.NoiseSocket
import app.cooloo.android.protocol.ReadStateCodec
import app.cooloo.android.protocol.ThreadConvention
import app.cooloo.android.protocol.TofuFingerprintChangedException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files

class CoolooIntegrationTest {
    private fun findServerBinary(name: String): File? {
        val candidates = listOf(
            File("../server/$name"),
            File("server/$name"),
            File("/mnt/d/1_Workspace/cooloo-planner/server/$name")
        )
        return candidates.firstOrNull { it.isFile && it.canExecute() }
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun waitForPort(host: String, port: Int) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            try {
                Socket(host, port).use { return }
            } catch (_: Throwable) {
                Thread.sleep(50)
            }
        }
        throw AssertionError("Timed out waiting for $host:$port")
    }

    @Test
    fun `full Protocol 3 lifecycle against live coolood`() = runBlocking {
        val coolood = findServerBinary("coolood")
        val coolooCli = findServerBinary("cooloo")
        assumeTrue("Skipping live integration test: server/coolood not available", coolood != null && coolooCli != null)

        val tempDir = Files.createTempDirectory("cooloo-android-it-").toFile()
        val serverHome = File(tempDir, "server").apply { mkdirs() }
        val port = freePort()

        val proc = ProcessBuilder(coolood!!.absolutePath, "-b", "127.0.0.1", "-p", port.toString())
            .apply {
                environment()["COOLOO_HOME"] = serverHome.absolutePath
                redirectErrorStream(true)
            }
            .start()

        try {
            waitForPort("127.0.0.1", port)

            val aliceIdStore = IdentityStore(File(tempDir, "alice.key"), PlainFileCipher())
            val aliceKnown = KnownServersStore(File(tempDir, "alice_known"))
            val aliceId = aliceIdStore.ensureIdentity()

            // 1. TOFU prompt & registration
            var promptedFp: String? = null
            val aliceConn = CoolooConnection.connect(
                host = "127.0.0.1",
                port = port,
                privateKey = aliceIdStore.privateKey(),
                knownServers = aliceKnown,
                onUnknownFingerprint = { _, _, fp ->
                    promptedFp = fp
                    true
                }
            )
            assertNotNull(promptedFp)
            assertEquals(aliceId, aliceConn.identity.authenticatedId)
            assertEquals("alice", aliceConn.hello("alice"))

            // 2. TOFU mismatch hard block
            aliceKnown.pin("127.0.0.1", port, "0".repeat(64))
            var caughtMismatch = false
            try {
                CoolooConnection.connect(
                    host = "127.0.0.1",
                    port = port,
                    privateKey = aliceIdStore.privateKey(),
                    knownServers = aliceKnown,
                    onUnknownFingerprint = { _, _, _ -> true }
                ).close()
            } catch (_: TofuFingerprintChangedException) {
                caughtMismatch = true
            }
            assertTrue("Expected TofuFingerprintChangedException on mismatched pin", caughtMismatch)
            aliceKnown.pin("127.0.0.1", port, promptedFp!!)

            // 3. Create room, idempotent SEND, READ, and live FOLLOW
            val room = aliceConn.createRoom("mobile-room")
            val roomsList = aliceConn.rooms()
            assertTrue(roomsList.any { it.id == room.id })

            val msgUuid = ThreadConvention.newMessageUuid()
            val ack1 = aliceConn.send(room.id, msgUuid, "hello from android")
            val ack2 = aliceConn.send(room.id, msgUuid, "hello from android")
            assertEquals(ack1.endOffset, ack2.endOffset)
            assertEquals(ack1.uuid, ack2.uuid)

            val readBack = aliceConn.read(room.id, 0L)
            assertEquals(1, readBack.size)
            assertEquals("hello from android", readBack[0].content)

            // Live FOLLOW on separate connection
            val followerConn = CoolooConnection.connect(
                host = "127.0.0.1",
                port = port,
                privateKey = aliceIdStore.privateKey(),
                knownServers = aliceKnown,
                onUnknownFingerprint = { _, _, _ -> false }
            )
            val gotFollow = CompletableDeferred<String>()
            val followJob = launch {
                followerConn.follow(room.id, ack1.endOffset).take(1).collect {
                    gotFollow.complete(it.content)
                }
            }
            // Send thread reply while following
            val replyPayload = ThreadConvention.formatHeader(msgUuid, "thread reply")
            val replyUuid = ThreadConvention.newMessageUuid()
            aliceConn.send(room.id, replyUuid, replyPayload)
            val liveContent = withTimeout(5_000L) { gotFollow.await() }
            assertEquals(replyPayload, liveContent)
            followJob.cancel()
            followerConn.close()
            followJob.join()

            // 4. Shared read-state sync via FLIST/FGET/FPUT self
            val streamInfo = aliceConn.stream(room.id)
            val readPath = ReadStateCodec.remotePath(streamInfo.generation)
            val readPayload = ReadStateCodec.encode(ack1.endOffset, streamInfo.generation).toByteArray()
            val putEntry = aliceConn.fputSelf(readPath, 0L, readPayload)
            assertTrue(putEntry.revision >= 1L)
            val fetched = aliceConn.fgetSelf(readPath)
            assertNotNull(fetched)
            val decodedRead = ReadStateCodec.decode(String(fetched!!.second))
            assertEquals(ack1.endOffset, decodedRead!!.readOffset)

            // 5. Mirror credential binding & effective identity switch
            val phoneStore = IdentityStore(File(tempDir, "phone.key"), PlainFileCipher())
            val phoneKnown = KnownServersStore(File(tempDir, "phone_known"))
            val phoneId = phoneStore.ensureIdentity()

            val mirrorRc = ProcessBuilder(
                coolooCli!!.absolutePath, "--as", aliceId,
                "mirror", "001", phoneId, "pixel"
            ).apply {
                environment()["COOLOO_HOME"] = serverHome.absolutePath
            }.start().waitFor()
            assertEquals(0, mirrorRc)

            val phoneConn = CoolooConnection.connect(
                host = "127.0.0.1",
                port = port,
                privateKey = phoneStore.privateKey(),
                knownServers = phoneKnown,
                onUnknownFingerprint = { _, _, _ -> true }
            )
            assertEquals(phoneId, phoneConn.identity.authenticatedId)
            assertEquals(aliceId, phoneConn.identity.effectiveId)
            assertTrue(phoneConn.identity.isMirror)
            assertTrue(phoneConn.rooms().any { it.id == room.id })

            // Shared read-state must be visible and writable across primary and mirror using identical path
            val mirrorListed = phoneConn.flistSelf()
            assertTrue(mirrorListed.any { it.path == readPath && !it.deleted })
            val mirrorFetched = phoneConn.fgetSelf(readPath)
            assertNotNull(mirrorFetched)
            val mirrorDecoded = ReadStateCodec.decode(String(mirrorFetched!!.second))
            assertEquals(ack1.endOffset, mirrorDecoded!!.readOffset)

            val updatedReadPayload = ReadStateCodec.encode(ack1.endOffset + 100L, streamInfo.generation).toByteArray()
            val mirrorPut = phoneConn.fputSelf(readPath, mirrorFetched.first, updatedReadPayload)
            assertTrue(mirrorPut.revision > mirrorFetched.first)
            val primaryFetched = aliceConn.fgetSelf(readPath)
            assertNotNull(primaryFetched)
            assertEquals(ack1.endOffset + 100L, ReadStateCodec.decode(String(primaryFetched!!.second))!!.readOffset)

            // 6. Private room mode + join-request / join-approve
            val bobStore = IdentityStore(File(tempDir, "bob.key"), PlainFileCipher())
            val bobId = bobStore.ensureIdentity()
            val bobConn = CoolooConnection.connect(
                host = "127.0.0.1",
                port = port,
                privateKey = bobStore.privateKey(),
                knownServers = phoneKnown,
                onUnknownFingerprint = { _, _, _ -> true }
            )
            assertEquals("bob", bobConn.hello("bob"))
            aliceConn.roomMode(room.id, "private")

            val reqUuid = ThreadConvention.newMessageUuid()
            bobConn.send(room.id, reqUuid, "@${room.id} join-request")
            val appUuid = ThreadConvention.newMessageUuid()
            aliceConn.send(room.id, appUuid, "@${room.id} join-approve $bobId")
            assertTrue(bobConn.rooms().any { it.id == room.id })

            bobConn.close()
            phoneConn.close()
            aliceConn.close()
        } finally {
            proc.destroyForcibly()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `probe succeeds against live coolood and fails after server stops`() = runBlocking {
        val coolood = findServerBinary("coolood")
        assumeTrue("Skipping live integration test: server/coolood not available", coolood != null)

        val tempDir = Files.createTempDirectory("cooloo-android-probe-").toFile()
        val serverHome = File(tempDir, "server").apply { mkdirs() }
        val port = freePort()

        val proc = ProcessBuilder(coolood!!.absolutePath, "-b", "127.0.0.1", "-p", port.toString())
            .apply {
                environment()["COOLOO_HOME"] = serverHome.absolutePath
                redirectErrorStream(true)
            }
            .start()

        var conn: CoolooConnection? = null
        try {
            waitForPort("127.0.0.1", port)
            val idStore = IdentityStore(File(tempDir, "probe.key"), PlainFileCipher())
            val known = KnownServersStore(File(tempDir, "probe_known"))
            idStore.ensureIdentity()

            conn = CoolooConnection.connect(
                host = "127.0.0.1",
                port = port,
                privateKey = idStore.privateKey(),
                knownServers = known,
                onUnknownFingerprint = { _, _, _ -> true }
            )
            conn.probe(timeoutMs = 2_000)

            proc.destroyForcibly()
            proc.waitFor()

            try {
                conn.probe(timeoutMs = 500)
                fail("Expected probe to fail after server stopped")
            } catch (_: IOException) {
                // Expected
            }
        } finally {
            runCatching { conn?.close() }
            proc.destroyForcibly()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `NoiseSocket connect times out when server stays silent`() = runBlocking {
        val tempDir = Files.createTempDirectory("cooloo-android-timeout-").toFile()
        val server = ServerSocket(0)
        val port = server.localPort
        val accepted = mutableListOf<Socket>()
        val acceptThread = Thread {
            try {
                val client = server.accept()
                accepted.add(client)
                // Read msg1 and stay silent without sending msg2
                client.getInputStream().read(ByteArray(256))
            } catch (_: Throwable) {
            }
        }.apply { isDaemon = true; start() }

        try {
            val idStore = IdentityStore(File(tempDir, "silent.key"), PlainFileCipher())
            val known = KnownServersStore(File(tempDir, "silent_known"))
            idStore.ensureIdentity()

            val start = System.currentTimeMillis()
            try {
                NoiseSocket.connect(
                    host = "127.0.0.1",
                    port = port,
                    privateKey = idStore.privateKey(),
                    knownServers = known,
                    onUnknownFingerprint = { _, _, _ -> true }
                ).close()
                fail("Expected SocketTimeoutException on silent server")
            } catch (e: SocketTimeoutException) {
                val elapsed = System.currentTimeMillis() - start
                assertTrue("Expected timeout within 15s, took ${elapsed}ms", elapsed < 15_000L)
                assertNotNull(e.message)
            }
        } finally {
            accepted.forEach { runCatching { it.close() } }
            runCatching { server.close() }
            acceptThread.interrupt()
            tempDir.deleteRecursively()
        }
    }
}
