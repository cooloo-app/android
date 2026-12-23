package app.cooloo.android.protocol

import app.cooloo.android.crypto.KnownServersStore
import app.cooloo.android.crypto.NoiseHandshake
import app.cooloo.android.crypto.NoiseSession
import app.cooloo.android.crypto.TofuCheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

class NoiseSocket private constructor(
    private val socket: Socket,
    private val input: InputStream,
    private val output: OutputStream,
    private val session: NoiseSession,
    val serverFingerprint: String
) : Closeable {
    private val writeMutex = Mutex()
    private val readMutex = Mutex()
    private val plainBuffer = ByteArrayOutputStream()
    private var plainReadPos = 0
    private var plainBytes = ByteArray(0)

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val HANDSHAKE_TIMEOUT_MS = 10_000

        suspend fun connect(
            host: String,
            port: Int,
            privateKey: ByteArray,
            knownServers: KnownServersStore,
            onUnknownFingerprint: suspend (host: String, port: Int, fingerprint: String) -> Boolean
        ): NoiseSocket = withContext(Dispatchers.IO) {
            val socket = Socket()
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = HANDSHAKE_TIMEOUT_MS

                val inp = socket.getInputStream()
                val out = socket.getOutputStream()

                val hs = NoiseHandshake.createInitiator(privateKey, NoiseHandshake.COOLOO_PROLOGUE)
                try {
                    val msg1 = hs.writeMsg1()
                    out.write(msg1)
                    out.flush()

                    val msg2 = readExactBytes(inp, NoiseHandshake.MSG2_LEN)
                    val msg2Res = hs.readMsg2(msg2)
                    val serverFp = msg2Res.serverFingerprint

                    when (val tofu = knownServers.check(host, port, serverFp)) {
                        is TofuCheckResult.Trusted -> Unit
                        is TofuCheckResult.Changed -> {
                            throw TofuFingerprintChangedException(
                                "$host:$port",
                                tofu.expectedFingerprint,
                                tofu.actualFingerprint
                            )
                        }
                        is TofuCheckResult.Unknown -> {
                            val accepted = onUnknownFingerprint(host, port, tofu.fingerprint)
                            if (!accepted) {
                                throw TofuRejectedException("User rejected server fingerprint $serverFp")
                            }
                            knownServers.pin(host, port, serverFp)
                        }
                    }

                    val msg3 = hs.writeMsg3()
                    out.write(msg3)
                    out.flush()

                    val session = hs.splitAndClose()
                    socket.soTimeout = 0
                    NoiseSocket(socket, inp, out, session, serverFp)
                } catch (t: Throwable) {
                    hs.close()
                    throw t
                }
            } catch (t: Throwable) {
                runCatching { socket.close() }
                throw t
            }
        }

        private fun readExactBytes(inp: InputStream, count: Int): ByteArray {
            val buf = ByteArray(count)
            var off = 0
            while (off < count) {
                val n = inp.read(buf, off, count - off)
                if (n <= 0) throw EOFException("Unexpected EOF while reading $count bytes")
                off += n
            }
            return buf
        }
    }

    suspend fun writeLine(line: String) {
        require(!line.contains('\r') && !line.contains('\u0000')) {
            "Protocol lines cannot contain CR or NUL"
        }
        val terminated = if (line.endsWith('\n')) line else "$line\n"
        writeBytes(terminated.toByteArray(Charsets.UTF_8))
    }

    suspend fun writeBytes(bytes: ByteArray) = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            var offset = 0
            while (offset < bytes.size) {
                val chunkLen = minOf(NoiseSession.FRAME_MAX_PT, bytes.size - offset)
                val chunk = bytes.copyOfRange(offset, offset + chunkLen)
                val frame = session.encryptFrame(chunk)
                output.write(frame)
                offset += chunkLen
            }
            if (bytes.isEmpty()) {
                val frame = session.encryptFrame(ByteArray(0))
                output.write(frame)
            }
            output.flush()
        }
    }

    suspend fun readLine(maxLength: Int = 1024 * 1024): String = withContext(Dispatchers.IO) {
        readMutex.withLock {
            val lineOut = ByteArrayOutputStream()
            while (true) {
                if (plainReadPos >= plainBytes.size) {
                    fillPlainBufferLocked()
                }
                while (plainReadPos < plainBytes.size) {
                    val b = plainBytes[plainReadPos++]
                    if (b == '\n'.code.toByte()) {
                        return@withLock lineOut.toString(Charsets.UTF_8.name())
                    }
                    if (lineOut.size() >= maxLength) {
                        throw IOException("Protocol line exceeded $maxLength bytes")
                    }
                    lineOut.write(b.toInt() and 0xFF)
                }
            }
            @Suppress("UNREACHABLE_CODE")
            ""
        }
    }

    suspend fun readExact(count: Int): ByteArray = withContext(Dispatchers.IO) {
        readMutex.withLock {
            val result = ByteArray(count)
            var offset = 0
            while (offset < count) {
                if (plainReadPos >= plainBytes.size) {
                    fillPlainBufferLocked()
                }
                val avail = plainBytes.size - plainReadPos
                val take = minOf(avail, count - offset)
                System.arraycopy(plainBytes, plainReadPos, result, offset, take)
                plainReadPos += take
                offset += take
            }
            result
        }
    }

    private fun fillPlainBufferLocked() {
        val hdr = readExactBytes(input, NoiseSession.FRAME_HDR_LEN)
        val ptLen = (hdr[0].toInt() and 0xFF) or ((hdr[1].toInt() and 0xFF) shl 8)
        if (ptLen > NoiseSession.FRAME_MAX_PT) {
            throw IOException("Invalid Noise frame length: $ptLen")
        }
        val frame = ByteArray(NoiseSession.FRAME_HDR_LEN + ptLen + 16)
        frame[0] = hdr[0]
        frame[1] = hdr[1]
        val rest = readExactBytes(input, ptLen + 16)
        System.arraycopy(rest, 0, frame, 2, rest.size)
        val pt = session.decryptFrame(frame)
        plainBytes = pt
        plainReadPos = 0
    }

    fun setReadTimeout(timeoutMs: Int) {
        socket.soTimeout = timeoutMs
    }

    override fun close() {
        runCatching { socket.close() }
        runCatching { session.close() }
        runCatching { plainBuffer.close() }
    }
}
