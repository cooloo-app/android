package app.cooloo.android.protocol

import app.cooloo.android.crypto.KnownServersStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException

class CoolooConnection private constructor(
    private val socket: NoiseSocket,
    val initialNick: String?,
    val identity: IdentityInfo
) : Closeable {
    private val cmdMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null
    @Volatile
    private var closed = false

    val serverFingerprint: String get() = socket.serverFingerprint

    companion object {
        const val DEFAULT_HOST = "123.206.215.121"
        const val DEFAULT_PORT = 4222
        const val KEEPALIVE_INTERVAL_MS = 30_000L
        const val COMMAND_READ_TIMEOUT_MS = 15_000
        const val FOLLOW_READ_TIMEOUT_MS = 60_000

        suspend fun connect(
            host: String,
            port: Int,
            privateKey: ByteArray,
            knownServers: KnownServersStore,
            onUnknownFingerprint: suspend (host: String, port: Int, fingerprint: String) -> Boolean
        ): CoolooConnection {
            val socket = NoiseSocket.connect(host, port, privateKey, knownServers, onUnknownFingerprint)
            try {
                val greeting = socket.readLine()
                if (!greeting.startsWith("COOLOO 3 ")) {
                    throw IOException("Unsupported server greeting: $greeting")
                }
                val nickPart = greeting.removePrefix("COOLOO 3 ").trim()
                val initialNick = if (nickPart == "-" || nickPart.isEmpty()) null else nickPart

                // Always confirm IDENTITY immediately so mirror credentials do not fail with identity-required.
                socket.writeLine("IDENTITY")
                val idLine = socket.readLine()
                val idInfo = parseIdentityLine(idLine)
                socket.setReadTimeout(COMMAND_READ_TIMEOUT_MS)

                return CoolooConnection(socket, initialNick, idInfo)
            } catch (t: Throwable) {
                socket.close()
                throw t
            }
        }

        private fun parseIdentityLine(line: String): IdentityInfo {
            if (!line.startsWith("IDENTITY ")) {
                throw parseErrorOrIO(line)
            }
            val parts = line.split(' ')
            if (parts.size < 3) throw IOException("Malformed IDENTITY line: $line")
            return IdentityInfo(authenticatedId = parts[1], effectiveId = parts[2])
        }

        internal fun parseErrorOrIO(line: String): Throwable {
            if (line.startsWith("ERR ")) {
                val rest = line.removePrefix("ERR ")
                val space = rest.indexOf(' ')
                val code = if (space > 0) rest.substring(0, space) else rest
                val msg = if (space > 0) rest.substring(space + 1) else code
                return CoolooProtocolException(code, msg)
            }
            return IOException("Unexpected protocol line: $line")
        }

        internal fun parseMsgHeader(line: String): Pair<Long, Int> {
            val parts = line.split(' ')
            if (parts.size != 3 || parts[0] != "MSG") {
                throw IOException("Expected MSG header, got: $line")
            }
            return parts[1].toLong() to parts[2].toInt()
        }
    }

    fun startKeepalive(streamMode: Boolean = false, onError: (Throwable) -> Unit = {}) {
        if (heartbeatJob != null) return
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(KEEPALIVE_INTERVAL_MS)
                try {
                    if (streamMode) {
                        socket.writeLine("PING")
                    } else {
                        ping()
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    if (!closed) {
                        onError(t)
                    }
                    break
                }
            }
        }
    }

    private suspend fun nextNonPongLine(): String {
        while (true) {
            val line = socket.readLine()
            if (line == "PONG") continue
            return line
        }
    }

    suspend fun ping() {
        cmdMutex.withLock {
            socket.writeLine("PING")
            val line = socket.readLine()
            if (line != "PONG") throw parseErrorOrIO(line)
        }
    }

    /** Probes connection liveness with a bounded read timeout, restoring command timeout afterwards. */
    suspend fun probe(timeoutMs: Int = 5_000) {
        cmdMutex.withLock {
            socket.setReadTimeout(timeoutMs)
            try {
                socket.writeLine("PING")
                val line = socket.readLine()
                if (line != "PONG") throw parseErrorOrIO(line)
            } finally {
                runCatching { socket.setReadTimeout(COMMAND_READ_TIMEOUT_MS) }
            }
        }
    }

    suspend fun identity(): IdentityInfo = cmdMutex.withLock {
        socket.writeLine("IDENTITY")
        parseIdentityLine(nextNonPongLine())
    }

    suspend fun whoami(): String? = cmdMutex.withLock {
        socket.writeLine("WHOAMI")
        val line = nextNonPongLine()
        if (!line.startsWith("NICK ")) throw parseErrorOrIO(line)
        val nick = line.removePrefix("NICK ")
        if (nick == "-") null else nick
    }

    suspend fun hello(nickname: String): String = cmdMutex.withLock {
        val clean = nickname.trim()
        socket.writeLine("HELLO $clean")
        val line = nextNonPongLine()
        if (!line.startsWith("NICK ")) throw parseErrorOrIO(line)
        line.removePrefix("NICK ")
    }

    suspend fun rooms(): List<RoomInfo> = cmdMutex.withLock {
        socket.writeLine("ROOMS")
        val list = mutableListOf<RoomInfo>()
        while (true) {
            val line = nextNonPongLine()
            when {
                line == "END" -> return@withLock list
                line.startsWith("ROOM ") -> {
                    val rest = line.removePrefix("ROOM ")
                    val sp = rest.indexOf(' ')
                    if (sp <= 0) throw IOException("Malformed ROOM line: $line")
                    list.add(RoomInfo(id = rest.substring(0, sp), nickname = rest.substring(sp + 1)))
                }
                else -> throw parseErrorOrIO(line)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        emptyList()
    }

    suspend fun createRoom(nickname: String): RoomInfo = cmdMutex.withLock {
        socket.writeLine("CREATE ${nickname.trim()}")
        val line = nextNonPongLine()
        if (!line.startsWith("ROOM ")) throw parseErrorOrIO(line)
        val rest = line.removePrefix("ROOM ")
        val sp = rest.indexOf(' ')
        if (sp <= 0) throw IOException("Malformed ROOM line: $line")
        RoomInfo(id = rest.substring(0, sp), nickname = rest.substring(sp + 1))
    }

    suspend fun meta(idOrAlias: String): RoomMeta = cmdMutex.withLock {
        socket.writeLine("META $idOrAlias")
        val line = nextNonPongLine()
        if (!line.startsWith("INFO ")) throw parseErrorOrIO(line)
        val parts = line.split(' ', limit = 6)
        if (parts.size < 6) throw IOException("Malformed INFO line: $line")
        RoomMeta(
            id = parts[1],
            type = parts[2],
            owner = parts[3].takeIf { it != "-" },
            slot = parts[4].toIntOrNull() ?: 0,
            nickname = parts[5]
        )
    }

    suspend fun metafile(idOrAlias: String): RoomMeta = cmdMutex.withLock {
        socket.writeLine("METAFILE $idOrAlias")
        val line = nextNonPongLine()
        if (!line.startsWith("META ")) throw parseErrorOrIO(line)
        val obj = JSONObject(line.removePrefix("META "))
        RoomMeta(
            id = obj.getString("id"),
            type = obj.getString("type"),
            owner = obj.optString("owner").takeIf { it.isNotEmpty() },
            slot = obj.optInt("slot", 0),
            nickname = obj.optString("nickname", ""),
            mirror = obj.optInt("mirror", 0) == 1,
            access = obj.optInt("access", 0)
        )
    }

    suspend fun stream(idOrAlias: String): StreamInfo = cmdMutex.withLock {
        socket.writeLine("STREAM $idOrAlias")
        val line = nextNonPongLine()
        if (!line.startsWith("STREAM ")) throw parseErrorOrIO(line)
        val parts = line.split(' ')
        if (parts.size != 3) throw IOException("Malformed STREAM line: $line")
        StreamInfo(canonicalId = parts[1], generation = parts[2])
    }

    suspend fun roomMode(roomId: String, mode: String) = cmdMutex.withLock {
        require(mode == "public" || mode == "private")
        socket.writeLine("ROOMMODE $roomId $mode")
        val line = nextNonPongLine()
        if (line != "OK") throw parseErrorOrIO(line)
    }

    suspend fun send(idOrAlias: String, uuid: String, text: String): SendAck = cmdMutex.withLock {
        val payload = text.toByteArray(Charsets.UTF_8)
        require(payload.size in 1..65536) { "Payload must be 1..65536 UTF-8 bytes" }
        socket.writeBytes("SEND $idOrAlias $uuid ${payload.size}\n".toByteArray(Charsets.UTF_8) + payload)
        val line = nextNonPongLine()
        if (!line.startsWith("OK ")) throw parseErrorOrIO(line)
        val parts = line.split(' ')
        if (parts.size < 4) throw IOException("Malformed OK line: $line")
        SendAck(
            endOffset = parts[1].toLong(),
            uuid = parts[2],
            originalTs = parts[3].toLong()
        )
    }

    suspend fun read(idOrAlias: String, offset: Long = 0): List<CoolooMessage> = cmdMutex.withLock {
        require(offset >= 0) { "Protocol 3 requires non-negative offset" }
        socket.writeLine("READ $idOrAlias $offset")
        val out = mutableListOf<CoolooMessage>()
        while (true) {
            val line = nextNonPongLine()
            if (line == "END") return@withLock out
            if (!line.startsWith("MSG ")) throw parseErrorOrIO(line)
            val (endOffset, jsonLen) = parseMsgHeader(line)
            val jsonBytes = socket.readExact(jsonLen)
            val trailingLf = socket.readExact(1)
            if (trailingLf[0] != '\n'.code.toByte()) {
                throw IOException("Expected LF after MSG JSON body")
            }
            out.add(CoolooMessage.fromJson(String(jsonBytes, Charsets.UTF_8), endOffset))
        }
        @Suppress("UNREACHABLE_CODE")
        emptyList()
    }

    suspend fun sent(peerUserId: String, scanOffset: Long = 0): Pair<List<CoolooMessage>, Long> =
        cmdMutex.withLock {
            require(scanOffset >= 0)
            socket.writeLine("SENT $peerUserId $scanOffset")
            val out = mutableListOf<CoolooMessage>()
            while (true) {
                val line = nextNonPongLine()
                if (line == "END" || line.startsWith("END ")) {
                    val newOff = line.removePrefix("END").trim().toLongOrNull() ?: scanOffset
                    return@withLock out to newOff
                }
                if (!line.startsWith("MSG ")) throw parseErrorOrIO(line)
                val (endOffset, jsonLen) = parseMsgHeader(line)
                val jsonBytes = socket.readExact(jsonLen)
                val trailingLf = socket.readExact(1)
                if (trailingLf[0] != '\n'.code.toByte()) {
                    throw IOException("Expected LF after MSG JSON body")
                }
                out.add(CoolooMessage.fromJson(String(jsonBytes, Charsets.UTF_8), endOffset))
            }
            @Suppress("UNREACHABLE_CODE")
            emptyList<CoolooMessage>() to scanOffset
        }

    fun follow(idOrAlias: String, offset: Long? = null): Flow<CoolooMessage> = flow {
        val cmd = if (offset != null) "FOLLOW $idOrAlias $offset" else "FOLLOW $idOrAlias"
        cmdMutex.withLock {
            try {
                socket.setReadTimeout(FOLLOW_READ_TIMEOUT_MS)
                socket.writeLine(cmd)
                while (currentCoroutineContext().isActive) {
                    val line = nextNonPongLine()
                    if (!line.startsWith("MSG ")) throw parseErrorOrIO(line)
                    val (endOffset, jsonLen) = parseMsgHeader(line)
                    val jsonBytes = socket.readExact(jsonLen)
                    val trailingLf = socket.readExact(1)
                    if (trailingLf[0] != '\n'.code.toByte()) {
                        throw IOException("Expected LF after MSG JSON body")
                    }
                    emit(CoolooMessage.fromJson(String(jsonBytes, Charsets.UTF_8), endOffset))
                }
            } catch (e: IOException) {
                if (closed || !currentCoroutineContext().isActive) {
                    throw CancellationException("Follow stream closed", e)
                }
                throw e
            }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun flistSelf(): List<SyncFileEntry> = cmdMutex.withLock {
        socket.writeLine("FLIST self")
        val entries = mutableListOf<SyncFileEntry>()
        while (true) {
            val line = nextNonPongLine()
            when {
                line == "END" -> return@withLock entries
                line.startsWith("FILE ") -> {
                    val parts = line.split(' ')
                    if (parts.size >= 4) {
                        entries.add(
                            SyncFileEntry(
                                path = parts[1],
                                revision = parts[2].toLong(),
                                rawSize = parts[3].toLong(),
                                deleted = false
                            )
                        )
                    }
                }
                line.startsWith("DELETED ") -> {
                    val parts = line.split(' ')
                    if (parts.size >= 3) {
                        entries.add(
                            SyncFileEntry(
                                path = parts[1],
                                revision = parts[2].toLong(),
                                rawSize = 0L,
                                deleted = true
                            )
                        )
                    }
                }
                else -> throw parseErrorOrIO(line)
            }
        }
        @Suppress("UNREACHABLE_CODE")
        emptyList()
    }

    suspend fun fgetSelf(path: String): Pair<Long, ByteArray>? = cmdMutex.withLock {
        socket.writeLine("FGET self $path")
        val line = nextNonPongLine()
        if (line.startsWith("ERR not-found")) return@withLock null
        if (line.startsWith("DELETED ")) {
            val endLine = nextNonPongLine()
            if (endLine != "END") throw parseErrorOrIO(endLine)
            return@withLock null
        }
        if (!line.startsWith("FILE ")) throw parseErrorOrIO(line)
        val parts = line.split(' ')
        if (parts.size < 5) throw IOException("Malformed FILE line: $line")
        val rev = parts[2].toLong()
        val hexOrDash = parts[4]
        val bytes = if (hexOrDash == "-") ByteArray(0) else hexToBytes(hexOrDash)
        val endLine = nextNonPongLine()
        if (endLine != "END") throw parseErrorOrIO(endLine)
        rev to bytes
    }

    suspend fun fputSelf(path: String, baseRevision: Long, content: ByteArray): SyncFileEntry =
        cmdMutex.withLock {
            val hex = if (content.isEmpty()) "-" else content.joinToString("") { "%02x".format(it) }
            socket.writeLine("FPUT self $path $baseRevision $hex")
            val line = nextNonPongLine()
            if (!line.startsWith("FILE ")) throw parseErrorOrIO(line)
            val parts = line.split(' ')
            val endLine = nextNonPongLine()
            if (endLine != "END") throw parseErrorOrIO(endLine)
            SyncFileEntry(
                path = parts[1],
                revision = parts[2].toLong(),
                rawSize = parts[3].toLong(),
                deleted = false
            )
        }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Odd hex length" }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    override fun close() {
        closed = true
        heartbeatJob?.cancel()
        scope.cancel()
        socket.close()
    }
}
