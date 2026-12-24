package app.cooloo.android.data.repo

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import app.cooloo.android.crypto.IdentityStore
import app.cooloo.android.crypto.KnownServersStore
import app.cooloo.android.data.db.CoolooDatabase
import app.cooloo.android.data.db.DraftEntity
import app.cooloo.android.data.db.MessageEntity
import app.cooloo.android.data.db.PendingSendEntity
import app.cooloo.android.data.db.RoomEntity
import app.cooloo.android.protocol.CoolooConnection
import app.cooloo.android.protocol.CoolooMessage
import app.cooloo.android.protocol.CoolooProtocolException
import app.cooloo.android.protocol.IdentityInfo
import app.cooloo.android.protocol.ReadStateCodec
import app.cooloo.android.protocol.ThreadConvention
import app.cooloo.android.protocol.ThreadMessage
import app.cooloo.android.protocol.TofuFingerprintChangedException
import app.cooloo.android.protocol.TofuRejectedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data class Connecting(val host: String, val port: Int) : ConnectionState
    data class TofuPrompt(val host: String, val port: Int, val fingerprint: String) : ConnectionState
    data class TofuMismatch(
        val endpoint: String,
        val expectedFingerprint: String,
        val actualFingerprint: String
    ) : ConnectionState
    data class Unregistered(
        val host: String,
        val port: Int,
        val serverFp: String,
        val authenticatedId: String
    ) : ConnectionState
    data class Connected(
        val host: String,
        val port: Int,
        val serverFp: String,
        val identity: IdentityInfo,
        val nick: String?
    ) : ConnectionState
    data class Error(val message: String) : ConnectionState
}

data class SessionScopeKey(
    val serverFp: String,
    val effectiveId: String
)

data class IncomingAlert(
    val roomId: String,
    val roomName: String,
    val senderShort: String,
    val preview: String
)

data class JoinApplicant(
    val applicantId: String,
    val requestedAt: Long
)

@OptIn(ExperimentalCoroutinesApi::class)
class CoolooRepository(
    context: Context,
    val preferences: AppPreferences,
    val identityStore: IdentityStore = IdentityStore(File(context.filesDir, "identity.enc")),
    val knownServersStore: KnownServersStore = KnownServersStore(File(context.filesDir, "known_servers")),
    private val db: CoolooDatabase = CoolooDatabase.getInstance(context)
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectMutex = Mutex()
    private val readStateMutex = Mutex()
    private val syncMutex = Mutex()

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _sessionKey = MutableStateFlow<SessionScopeKey?>(null)
    val sessionKey: StateFlow<SessionScopeKey?> = _sessionKey.asStateFlow()

    private val _incomingAlerts = MutableSharedFlow<IncomingAlert>(extraBufferCapacity = 32)
    val incomingAlerts: SharedFlow<IncomingAlert> = _incomingAlerts.asSharedFlow()

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    private val _nickCache = MutableStateFlow<Map<String, String>>(emptyMap())
    val nickCache: StateFlow<Map<String, String>> = _nickCache.asStateFlow()

    private var ctrlConn: CoolooConnection? = null
    private var followJob: Job? = null
    private var followConn: CoolooConnection? = null
    private var activeRoomId: String? = null
    private var reconnectJob: Job? = null
    private var identityPollJob: Job? = null
    private var tofuDeferred: CompletableDeferred<Boolean>? = null
    private var networkCallbackRegistered = false
    private var activeNetwork: Network? = null
    private var foregroundCheckJob: Job? = null
    private var foregroundPollJob: Job? = null
    @Volatile
    private var isInForeground = false
    @Volatile
    private var hasStarted = false
    @Volatile
    private var lastConnectedAtMs = 0L

    val roomsFlow: Flow<List<RoomEntity>> = _sessionKey.flatMapLatest { key ->
        if (key == null) flowOf(emptyList())
        else db.roomDao().observeRooms(key.serverFp, key.effectiveId)
    }

    fun observeRoom(roomId: String): Flow<RoomEntity?> = _sessionKey.flatMapLatest { key ->
        if (key == null) flowOf(null)
        else db.roomDao().observeRoom(key.serverFp, key.effectiveId, roomId)
    }

    fun observeMessages(roomId: String): Flow<List<MessageEntity>> = _sessionKey.flatMapLatest { key ->
        if (key == null) flowOf(emptyList())
        else db.messageDao().observeMessages(key.serverFp, key.effectiveId, roomId)
    }

    fun observePending(roomId: String): Flow<List<PendingSendEntity>> = _sessionKey.flatMapLatest { key ->
        if (key == null) flowOf(emptyList())
        else db.pendingSendDao().observePending(key.serverFp, key.effectiveId, roomId)
    }

    fun observeDraft(roomId: String): Flow<DraftEntity?> = _sessionKey.flatMapLatest { key ->
        if (key == null) flowOf(null)
        else db.draftDao().observeDraft(key.serverFp, key.effectiveId, roomId)
    }

    fun observeProjectedChat(roomId: String): Flow<List<AppChatItem>> {
        return combine(
            observeMessages(roomId),
            observePending(roomId),
            _sessionKey
        ) { msgs, pending, key ->
            val myId = key?.effectiveId ?: ""
            val list = msgs.map { m ->
                val ctx = if (m.roomId == myId) peerOf(m, myId) else m.roomId
                ThreadMessage(
                    id = m.id,
                    ts = m.ts,
                    from = m.senderId,
                    to = m.toId,
                    text = m.content,
                    context = ctx,
                    endOffset = m.endOffset
                )
            }.toMutableList()

            pending.forEach { p ->
                val ctx = if (p.roomId == myId) myId else p.roomId
                list.add(
                    ThreadMessage(
                        id = p.uuid,
                        ts = p.createdAt / 1000L,
                        from = myId,
                        to = p.roomId,
                        text = p.payload,
                        context = ctx,
                        isPending = true,
                        failedReason = if (p.status == "FAILED") (p.errorMsg ?: "发送失败") else null
                    )
                )
            }

            ThreadConvention.projectFlat(list).map { proj ->
                AppChatItem(
                    message = proj.message,
                    isReply = proj.isReply,
                    problem = proj.problem
                )
            }
        }
    }

    private fun peerOf(m: MessageEntity, myId: String): String =
        if (m.senderId == myId) m.toId else m.senderId

    fun start() {
        hasStarted = true
        registerNetworkCallback()
        scope.launch {
            identityStore.ensureIdentity()
            connectNow()
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val prev = activeNetwork
                    activeNetwork = network
                    val st = _connectionState.value
                    if (st is ConnectionState.TofuPrompt || st is ConnectionState.TofuMismatch) return
                    if (prev != null && prev != network) {
                        scope.launch { connectNow(forceReconnect = true) }
                    } else if (
                        st is ConnectionState.Disconnected ||
                        st is ConnectionState.Error ||
                        (st is ConnectionState.Connecting && !connectMutex.isLocked)
                    ) {
                        scope.launch { connectNow(forceReconnect = true) }
                    }
                }

                override fun onLost(network: Network) {
                    if (activeNetwork == network) {
                        activeNetwork = null
                    }
                }
            })
            networkCallbackRegistered = true
        }
    }

    /** Checks connection liveness when the app returns to foreground, reconnecting if stale. */
    fun onAppForeground() {
        isInForeground = true
        if (!hasStarted) return
        startForegroundPolling()
        foregroundCheckJob?.cancel()
        foregroundCheckJob = scope.launch {
            val st = _connectionState.value
            if (st is ConnectionState.TofuPrompt || st is ConnectionState.TofuMismatch) return@launch
            if (st is ConnectionState.Connecting && connectMutex.isLocked) return@launch
            if (st is ConnectionState.Connected) {
                if (System.currentTimeMillis() - lastConnectedAtMs < 3_000L) return@launch
                val conn = ctrlConn
                if (conn == null) {
                    connectNow(forceReconnect = true)
                    return@launch
                }
                try {
                    conn.probe(5_000)
                    _sessionKey.value?.let { key -> syncAllRoomsInternal(conn, key) }
                    activeRoomId?.let { startFollowLoop(it) }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    connectNow(forceReconnect = true)
                }
            } else {
                connectNow(forceReconnect = true)
            }
        }
    }

    /** Stops foreground-only polling when the UI leaves the foreground. */
    fun onAppBackground() {
        isInForeground = false
        foregroundPollJob?.cancel()
        foregroundPollJob = null
    }

    private fun startForegroundPolling() {
        if (foregroundPollJob?.isActive == true) return
        foregroundPollJob = scope.launch {
            while (isActive && isInForeground) {
                delay(15_000L)
                if (!isInForeground) break
                if (!preferences.settings.value.keepAliveEnabled &&
                    _connectionState.value is ConnectionState.Connected &&
                    !_syncing.value
                ) {
                    runCatching { refreshRooms() }
                }
            }
        }
    }

    fun respondToTofu(accept: Boolean) {
        tofuDeferred?.complete(accept)
    }

    fun resetPinnedServerAndReconnect(endpoint: String) {
        knownServersStore.unpinKey(endpoint)
        scope.launch { connectNow(forceReconnect = true) }
    }

    fun updateServerAndReconnect(host: String, port: Int) {
        preferences.updateServer(host, port)
        scope.launch { connectNow(forceReconnect = true) }
    }

    suspend fun connectNow(forceReconnect: Boolean = false) {
        reconnectJob?.cancel()
        reconnectJob = null
        connectInternal(forceReconnect = forceReconnect, fromReconnectLoop = false)
    }

    private suspend fun connectInternal(
        forceReconnect: Boolean,
        fromReconnectLoop: Boolean
    ) = connectMutex.withLock {
        if (forceReconnect) {
            closeConnectionsLocked()
        } else if (ctrlConn != null && _connectionState.value is ConnectionState.Connected) {
            return@withLock
        }

        identityPollJob?.cancel()

        val settings = preferences.settings.value
        val host = settings.host
        val port = settings.port
        _connectionState.value = ConnectionState.Connecting(host, port)

        try {
            val priv = identityStore.privateKey()
            val conn = openAuthenticatedConnection(host, port, priv)
            ctrlConn = conn
            conn.startKeepalive { err ->
                scope.launch { handleConnectionLost(conn, err) }
            }

            val who = conn.whoami()
            val idInfo = conn.identity
            if (who == null && !idInfo.isMirror) {
                _connectionState.value = ConnectionState.Unregistered(
                    host = host,
                    port = port,
                    serverFp = conn.serverFingerprint,
                    authenticatedId = idInfo.authenticatedId
                )
                startMirrorBindPolling(conn, host, port)
            } else {
                enterConnectedState(host, port, conn, idInfo, who)
            }
        } catch (t: TofuFingerprintChangedException) {
            _connectionState.value = ConnectionState.TofuMismatch(
                endpoint = t.endpoint,
                expectedFingerprint = t.expectedFingerprint,
                actualFingerprint = t.actualFingerprint
            )
        } catch (t: TofuRejectedException) {
            _connectionState.value = ConnectionState.Error(t.message ?: "未信任服务器指纹")
        } catch (ce: CancellationException) {
            if (_connectionState.value is ConnectionState.Connecting && ctrlConn == null) {
                _connectionState.value = ConnectionState.Disconnected
            }
            throw ce
        } catch (t: Throwable) {
            closeConnectionsLocked()
            _connectionState.value = ConnectionState.Error(t.message ?: "连接失败")
            if (!fromReconnectLoop) {
                scheduleReconnect()
            }
        }
    }

    private suspend fun openAuthenticatedConnection(
        host: String,
        port: Int,
        priv: ByteArray
    ): CoolooConnection {
        return CoolooConnection.connect(
            host = host,
            port = port,
            privateKey = priv,
            knownServers = knownServersStore,
            onUnknownFingerprint = { h, p, fp ->
                val deferred = CompletableDeferred<Boolean>()
                tofuDeferred = deferred
                _connectionState.value = ConnectionState.TofuPrompt(h, p, fp)
                try {
                    deferred.await()
                } finally {
                    tofuDeferred = null
                }
            }
        )
    }

    private fun startMirrorBindPolling(conn: CoolooConnection, host: String, port: Int) {
        identityPollJob?.cancel()
        identityPollJob = scope.launch {
            while (isActive && _connectionState.value is ConnectionState.Unregistered) {
                delay(3_000L)
                try {
                    val freshId = conn.identity()
                    val who = conn.whoami()
                    if (freshId.isMirror || who != null) {
                        enterConnectedState(host, port, conn, freshId, who)
                        break
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    break
                }
            }
        }
    }

    private suspend fun enterConnectedState(
        host: String,
        port: Int,
        conn: CoolooConnection,
        idInfo: IdentityInfo,
        nick: String?
    ) {
        identityPollJob?.cancel()
        val effectiveNick = nick ?: runCatching { conn.meta(idInfo.effectiveId).nickname }.getOrNull()
        preferences.setCachedNick(effectiveNick)
        val key = SessionScopeKey(conn.serverFingerprint, idInfo.effectiveId)
        _sessionKey.value = key
        lastConnectedAtMs = System.currentTimeMillis()
        _connectionState.value = ConnectionState.Connected(
            host = host,
            port = port,
            serverFp = conn.serverFingerprint,
            identity = idInfo,
            nick = effectiveNick
        )
        syncAllRoomsInternal(conn, key)
        activeRoomId?.let { startFollowLoop(it) }
    }

    suspend fun registerAccount(nickname: String): Result<String> {
        val conn = ctrlConn ?: return Result.failure(IllegalStateException("尚未连接服务器"))
        return runCatching {
            val boundNick = conn.hello(nickname.trim())
            val idInfo = conn.identity()
            val settings = preferences.settings.value
            enterConnectedState(settings.host, settings.port, conn, idInfo, boundNick)
            boundNick
        }
    }

    suspend fun refreshRooms(): Result<Unit> {
        val conn = ctrlConn
        val key = _sessionKey.value
        if (conn == null || key == null || _connectionState.value !is ConnectionState.Connected) {
            connectNow(forceReconnect = true)
            return when (val st = _connectionState.value) {
                is ConnectionState.Connected -> Result.success(Unit)
                is ConnectionState.Error -> Result.failure(IllegalStateException(st.message))
                is ConnectionState.TofuPrompt -> Result.failure(IllegalStateException("请先确认服务器指纹"))
                is ConnectionState.TofuMismatch -> Result.failure(IllegalStateException("服务器指纹不匹配"))
                is ConnectionState.Unregistered -> Result.failure(IllegalStateException("未登录"))
                else -> Result.failure(IllegalStateException("尚未连接服务器"))
            }
        }
        return try {
            syncAllRoomsInternal(conn, key)
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: IOException) {
            connectNow(forceReconnect = true)
            if (_connectionState.value is ConnectionState.Connected) {
                Result.success(Unit)
            } else {
                Result.failure(t)
            }
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun syncAllRoomsInternal(conn: CoolooConnection, key: SessionScopeKey) {
        var switchedIdentity: Pair<IdentityInfo, String?>? = null
        syncMutex.withLock {
            _syncing.value = true
            try {
                // Check if mirror/detach changed effective identity mid-session
                val currentId = conn.identity()
                if (currentId.effectiveId != key.effectiveId) {
                    switchedIdentity = currentId to conn.whoami()
                    return@withLock
                }

                val remoteRooms = conn.rooms()
                val remoteReadFiles = runCatching { conn.flistSelf() }.getOrDefault(emptyList())
                    .associateBy { it.path }

                for (r in remoteRooms) {
                    val existing = db.roomDao().getRoom(key.serverFp, key.effectiveId, r.id)
                    val meta = runCatching { conn.metafile(r.id) }.getOrNull()
                    val streamInfo = runCatching { conn.stream(r.id) }.getOrNull()
                    val newGen = streamInfo?.generation

                    var offset = existing?.lastOffset ?: 0L
                    var watermark = existing?.readWatermark ?: 0L
                    var rev = existing?.readStateRevision ?: 0L

                    if (existing != null && existing.generation != null && newGen != null && existing.generation != newGen) {
                        // Stream generation rotated: archive/reset local cache and watermark
                        db.messageDao().deleteForRoom(key.serverFp, key.effectiveId, r.id)
                        offset = 0L
                        watermark = 0L
                        rev = 0L
                    }

                    // Sync shared read-state if generation is known
                    var remoteOffset: Long? = null
                    var baseRev = rev
                    if (newGen != null) {
                        val path = ReadStateCodec.remotePath(newGen)
                        val remoteEntry = remoteReadFiles[path]
                        if (remoteEntry != null && !remoteEntry.deleted) {
                            val fetched = runCatching { conn.fgetSelf(path) }.getOrNull()
                            if (fetched != null) {
                                baseRev = fetched.first
                                rev = fetched.first
                                val decoded = ReadStateCodec.decode(String(fetched.second, Charsets.UTF_8))
                                if (decoded != null) {
                                    remoteOffset = decoded.readOffset
                                    watermark = ReadStateCodec.mergeOffsets(watermark, decoded.readOffset)
                                }
                            }
                        } else if (remoteEntry != null && remoteEntry.deleted) {
                            baseRev = remoteEntry.revision
                            rev = remoteEntry.revision
                        } else {
                            baseRev = 0L
                        }
                    }

                    val newMsgs = runCatching { conn.read(r.id, offset) }.getOrDefault(emptyList())
                    if (newMsgs.isNotEmpty()) {
                        val entities = newMsgs.map { it.toEntity(key, r.id) }
                        db.messageDao().insertAll(entities)
                        offset = maxOf(offset, newMsgs.maxOf { it.endOffset })
                        // First-time baseline for existing history if never initialized
                        if (existing == null && watermark == 0L) {
                            watermark = offset
                        }
                        cacheSenderNicks(conn, newMsgs.map { it.from })
                    }

                    if (newGen != null && watermark > 0L && (remoteOffset == null || watermark > remoteOffset)) {
                        val pushed = readStateMutex.withLock {
                            runCatching { pushReadStateLocked(conn, newGen, watermark, baseRev) }.getOrNull()
                        }
                        if (pushed != null) {
                            watermark = maxOf(watermark, pushed.first)
                            rev = pushed.second
                        }
                    }

                    val unread = db.messageDao().countUnread(key.serverFp, key.effectiveId, r.id, watermark)
                    val allMsgs = db.messageDao().getMessages(key.serverFp, key.effectiveId, r.id)
                    val lastMsg = allMsgs.lastOrNull()
                    val isPrivate = (meta?.access ?: 0) > 0 && isRoomPrivate(conn, r.id)

                    val roomEntity = RoomEntity(
                        serverFp = key.serverFp,
                        effectiveId = key.effectiveId,
                        roomId = r.id,
                        nickname = meta?.nickname?.ifEmpty { r.nickname } ?: r.nickname,
                        type = meta?.type ?: if (r.id == key.effectiveId) "user" else "room",
                        owner = meta?.owner,
                        isPrivate = isPrivate,
                        generation = newGen ?: existing?.generation,
                        lastOffset = offset,
                        readWatermark = watermark,
                        readStateRevision = rev,
                        sentScanOffset = existing?.sentScanOffset ?: 0L,
                        unreadCount = if (r.id == activeRoomId) 0 else unread,
                        muted = existing?.muted ?: false,
                        lastMessageTs = lastMsg?.ts ?: existing?.lastMessageTs ?: 0L,
                        lastMessagePreview = lastMsg?.content?.lineSequence()?.firstOrNull()?.take(80)
                            ?: existing?.lastMessagePreview.orEmpty(),
                        lastSyncedAt = System.currentTimeMillis()
                    )
                    db.roomDao().upsert(roomEntity)

                    if (r.id != activeRoomId && newMsgs.isNotEmpty() && !roomEntity.muted) {
                        val newestExternal = newMsgs.lastOrNull { it.from != key.effectiveId }
                        if (newestExternal != null && newestExternal.endOffset > watermark) {
                            _incomingAlerts.tryEmit(
                                IncomingAlert(
                                    roomId = r.id,
                                    roomName = roomEntity.nickname,
                                    senderShort = displayNameFor(newestExternal.from),
                                    preview = newestExternal.content.take(100)
                                )
                            )
                        }
                    }
                }

                // SENT recovery for discovered inbox peers
                syncInboxSentHistory(conn, key)
            } finally {
                _syncing.value = false
            }
        }
        val switched = switchedIdentity
        if (switched != null) {
            val settings = preferences.settings.value
            enterConnectedState(settings.host, settings.port, conn, switched.first, switched.second)
        }
    }

    private suspend fun syncInboxSentHistory(conn: CoolooConnection, key: SessionScopeKey) {
        val inboxRoom = db.roomDao().getRoom(key.serverFp, key.effectiveId, key.effectiveId) ?: return
        val inboxMsgs = db.messageDao().getMessages(key.serverFp, key.effectiveId, key.effectiveId)
        val peers = inboxMsgs.map { if (it.senderId == key.effectiveId) it.toId else it.senderId }
            .filter { it != key.effectiveId && it.length == 64 }
            .distinct()
        for (peer in peers) {
            val (sentMsgs, _) = runCatching { conn.sent(peer, 0L) }.getOrNull() ?: continue
            if (sentMsgs.isNotEmpty()) {
                val entities = sentMsgs.map {
                    MessageEntity(
                        serverFp = key.serverFp,
                        effectiveId = key.effectiveId,
                        roomId = key.effectiveId,
                        id = it.id,
                        ts = it.ts,
                        senderId = it.from,
                        toId = it.to,
                        content = it.content,
                        endOffset = 0L,
                        isSentRecovery = true
                    )
                }
                db.messageDao().insertAll(entities)
            }
        }
        val refreshedLast = db.messageDao().getMessages(key.serverFp, key.effectiveId, key.effectiveId).lastOrNull()
        if (refreshedLast != null && refreshedLast.ts > inboxRoom.lastMessageTs) {
            db.roomDao().upsert(
                inboxRoom.copy(
                    lastMessageTs = refreshedLast.ts,
                    lastMessagePreview = refreshedLast.content.lineSequence().firstOrNull()?.take(80).orEmpty()
                )
            )
        }
    }

    private fun isRoomPrivate(conn: CoolooConnection, roomId: String): Boolean {
        // Note: server does not expose room mode directly in METAFILE; access=1 indicates access-aware schema.
        // We track UI private hint optimistically via roomMode calls and local state.
        return false
    }

    private suspend fun cacheSenderNicks(conn: CoolooConnection, senderIds: List<String>) {
        val current = _nickCache.value.toMutableMap()
        var changed = false
        for (id in senderIds.distinct()) {
            if (id in current) continue
            val meta = runCatching { conn.meta(id) }.getOrNull()
            if (meta != null && meta.nickname.isNotBlank()) {
                current[id] = meta.nickname
                changed = true
            }
        }
        if (changed) _nickCache.value = current
    }

    fun displayNameFor(userId: String): String {
        val nick = _nickCache.value[userId]
        return if (!nick.isNullOrBlank()) "$nick (${userId.take(6)})" else userId.take(8)
    }

    fun setActiveRoom(roomId: String?) {
        activeRoomId = roomId
        if (roomId == null) {
            stopFollowLoop()
        } else {
            scope.launch {
                markRoomRead(roomId)
                startFollowLoop(roomId)
            }
        }
    }

    private fun stopFollowLoop() {
        followJob?.cancel()
        followJob = null
        runCatching { followConn?.close() }
        followConn = null
    }

    private fun startFollowLoop(roomId: String) {
        stopFollowLoop()
        val key = _sessionKey.value ?: return
        val settings = preferences.settings.value
        followJob = scope.launch {
            while (isActive && activeRoomId == roomId) {
                var conn: CoolooConnection? = null
                try {
                    val priv = identityStore.privateKey()
                    conn = CoolooConnection.connect(
                        host = settings.host,
                        port = settings.port,
                        privateKey = priv,
                        knownServers = knownServersStore,
                        onUnknownFingerprint = { _, _, _ -> false }
                    )
                    followConn = conn
                    conn.startKeepalive(streamMode = true) {
                        runCatching { conn.close() }
                    }
                    val room = db.roomDao().getRoom(key.serverFp, key.effectiveId, roomId)
                    val startOffset = room?.lastOffset ?: 0L
                    conn.follow(roomId, startOffset).collect { msg ->
                        db.messageDao().insert(msg.toEntity(key, roomId))
                        cacheSenderNicks(conn, listOf(msg.from))
                        val latestRoom = db.roomDao().getRoom(key.serverFp, key.effectiveId, roomId)
                        if (latestRoom != null) {
                            val newOffset = maxOf(latestRoom.lastOffset, msg.endOffset)
                            val newWatermark = if (activeRoomId == roomId) {
                                maxOf(latestRoom.readWatermark, newOffset)
                            } else {
                                latestRoom.readWatermark
                            }
                            db.roomDao().upsert(
                                latestRoom.copy(
                                    lastOffset = newOffset,
                                    readWatermark = newWatermark,
                                    unreadCount = 0,
                                    lastMessageTs = maxOf(latestRoom.lastMessageTs, msg.ts),
                                    lastMessagePreview = msg.content.lineSequence().firstOrNull()?.take(80).orEmpty()
                                )
                            )
                            if (activeRoomId == roomId && newWatermark > latestRoom.readWatermark) {
                                pushReadStateAsync(latestRoom.generation, newWatermark, latestRoom.readStateRevision, key, roomId)
                            }
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    delay(3_000L)
                } finally {
                    runCatching { conn?.close() }
                    if (followConn == conn) followConn = null
                }
            }
        }
    }

    suspend fun markRoomRead(roomId: String) {
        val key = _sessionKey.value ?: return
        val room = db.roomDao().getRoom(key.serverFp, key.effectiveId, roomId) ?: return
        if (room.lastOffset > room.readWatermark || room.unreadCount > 0) {
            val newWatermark = maxOf(room.readWatermark, room.lastOffset)
            db.roomDao().updateReadState(
                serverFp = key.serverFp,
                effectiveId = key.effectiveId,
                roomId = roomId,
                watermark = newWatermark,
                unreadCount = 0,
                rev = room.readStateRevision
            )
            pushReadStateAsync(room.generation, newWatermark, room.readStateRevision, key, roomId)
        }
    }

    private suspend fun pushReadStateLocked(
        conn: CoolooConnection,
        generation: String,
        watermark: Long,
        baseRev: Long
    ): Pair<Long, Long>? {
        val path = ReadStateCodec.remotePath(generation)
        val body = ReadStateCodec.encode(watermark, generation).toByteArray(Charsets.UTF_8)
        return try {
            val entry = conn.fputSelf(path, baseRev, body)
            watermark to entry.revision
        } catch (e: CoolooProtocolException) {
            if (e.code != "conflict") return null
            val fetched = conn.fgetSelf(path) ?: return null
            val remoteRec = ReadStateCodec.decode(String(fetched.second, Charsets.UTF_8))
            val merged = ReadStateCodec.mergeOffsets(watermark, remoteRec?.readOffset)
            if (remoteRec == null || merged > remoteRec.readOffset) {
                val mergedBody = ReadStateCodec.encode(merged, generation).toByteArray(Charsets.UTF_8)
                val entry = conn.fputSelf(path, fetched.first, mergedBody)
                merged to entry.revision
            } else {
                merged to fetched.first
            }
        }
    }

    private fun pushReadStateAsync(
        generation: String?,
        watermark: Long,
        baseRev: Long,
        key: SessionScopeKey,
        roomId: String
    ) {
        if (generation == null) return
        val conn = ctrlConn ?: return
        scope.launch {
            readStateMutex.withLock {
                runCatching {
                    val currentRoom = db.roomDao().getRoom(key.serverFp, key.effectiveId, roomId)
                    val targetWatermark = maxOf(watermark, currentRoom?.readWatermark ?: 0L)
                    val effectiveBaseRev = currentRoom?.readStateRevision ?: baseRev
                    val result = pushReadStateLocked(conn, generation, targetWatermark, effectiveBaseRev)
                    if (result != null) {
                        val (finalWatermark, finalRev) = result
                        val unread = if (roomId == activeRoomId) {
                            0
                        } else {
                            db.messageDao().countUnread(key.serverFp, key.effectiveId, roomId, finalWatermark)
                        }
                        db.roomDao().updateReadState(
                            key.serverFp, key.effectiveId, roomId, finalWatermark, unread, finalRev
                        )
                    }
                }
            }
        }
    }

    suspend fun saveDraft(roomId: String, text: String, replyToRootId: String?) {
        val key = _sessionKey.value ?: return
        if (text.isEmpty() && replyToRootId == null) {
            db.draftDao().delete(key.serverFp, key.effectiveId, roomId)
        } else {
            db.draftDao().upsert(
                DraftEntity(
                    serverFp = key.serverFp,
                    effectiveId = key.effectiveId,
                    roomId = roomId,
                    text = text,
                    replyToRootId = replyToRootId
                )
            )
        }
    }

    suspend fun sendMessage(
        roomId: String,
        rawText: String,
        replyToRootId: String? = null,
        targetOverrideId: String? = null
    ): Result<Unit> {
        val key = _sessionKey.value ?: return Result.failure(IllegalStateException("未登录"))
        val conn = ctrlConn ?: return Result.failure(IllegalStateException("未连接服务器"))

        val preparedInput = if (replyToRootId != null && !rawText.trimStart().startsWith("@thread/1 ")) {
            ThreadConvention.formatHeader(replyToRootId, rawText.trim())
        } else {
            rawText
        }

        val prepared = ThreadConvention.prepareForSend(preparedInput)
            .getOrElse { return Result.failure(it) }
        val (payload, rootId) = prepared

        // Enforce local 9-reply soft limit
        if (rootId != null) {
            val msgs = db.messageDao().getMessages(key.serverFp, key.effectiveId, roomId).map {
                ThreadMessage(it.id, it.ts, it.senderId, it.toId, it.content, roomId, it.endOffset)
            }
            val rootMsg = msgs.firstOrNull { it.id == rootId }
            if (rootMsg != null) {
                val pending = db.pendingSendDao().getPending(key.serverFp, key.effectiveId, roomId)
                    .filter { it.status != "FAILED" }
                    .map { it.uuid to it.payload }
                val count = ThreadConvention.replyCount(rootMsg, msgs, pending)
                if (count >= ThreadConvention.MAX_LOCAL_REPLIES) {
                    return Result.failure(IllegalStateException(ThreadConvention.REPLY_LIMIT_MESSAGE))
                }
            }
        }

        val uuid = ThreadConvention.newMessageUuid()
        val sendTarget = targetOverrideId ?: roomId
        val pending = PendingSendEntity(
            uuid = uuid,
            serverFp = key.serverFp,
            effectiveId = key.effectiveId,
            roomId = roomId,
            payload = payload,
            createdAt = System.currentTimeMillis(),
            status = "SENDING"
        )
        db.pendingSendDao().upsert(pending)

        return try {
            val ack = conn.send(sendTarget, uuid, payload)
            db.pendingSendDao().delete(uuid)
            db.draftDao().delete(key.serverFp, key.effectiveId, roomId)
            db.messageDao().insert(
                MessageEntity(
                    serverFp = key.serverFp,
                    effectiveId = key.effectiveId,
                    roomId = roomId,
                    id = ack.uuid,
                    ts = ack.originalTs,
                    senderId = key.effectiveId,
                    toId = sendTarget,
                    content = payload,
                    endOffset = if (roomId == sendTarget) ack.endOffset else 0L
                )
            )
            val room = db.roomDao().getRoom(key.serverFp, key.effectiveId, roomId)
            if (room != null && roomId == sendTarget) {
                val newOff = maxOf(room.lastOffset, ack.endOffset)
                val newWatermark = maxOf(room.readWatermark, newOff)
                db.roomDao().upsert(
                    room.copy(
                        lastOffset = newOff,
                        readWatermark = newWatermark,
                        lastMessageTs = maxOf(room.lastMessageTs, ack.originalTs),
                        lastMessagePreview = payload.lineSequence().firstOrNull()?.take(80).orEmpty()
                    )
                )
                if (newWatermark > room.readWatermark) {
                    pushReadStateAsync(room.generation, newWatermark, room.readStateRevision, key, roomId)
                }
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            db.pendingSendDao().upsert(pending.copy(status = "FAILED", errorMsg = t.message))
            if (t is IOException) {
                scope.launch { handleConnectionLost(conn, t) }
            }
            Result.failure(t)
        }
    }

    suspend fun retryPending(pending: PendingSendEntity): Result<Unit> {
        val key = _sessionKey.value ?: return Result.failure(IllegalStateException("未登录"))
        val conn = ctrlConn ?: return Result.failure(IllegalStateException("未连接服务器"))
        db.pendingSendDao().upsert(pending.copy(status = "SENDING", errorMsg = null))
        return try {
            val ack = conn.send(pending.roomId, pending.uuid, pending.payload)
            db.pendingSendDao().delete(pending.uuid)
            db.messageDao().insert(
                MessageEntity(
                    serverFp = key.serverFp,
                    effectiveId = key.effectiveId,
                    roomId = pending.roomId,
                    id = ack.uuid,
                    ts = ack.originalTs,
                    senderId = key.effectiveId,
                    toId = pending.roomId,
                    content = pending.payload,
                    endOffset = ack.endOffset
                )
            )
            Result.success(Unit)
        } catch (t: Throwable) {
            db.pendingSendDao().upsert(pending.copy(status = "FAILED", errorMsg = t.message))
            if (t is IOException) {
                scope.launch { handleConnectionLost(conn, t) }
            }
            Result.failure(t)
        }
    }

    suspend fun deletePending(uuid: String) {
        db.pendingSendDao().delete(uuid)
    }

    suspend fun createRoom(nickname: String): Result<RoomEntity> {
        val key = _sessionKey.value ?: return Result.failure(IllegalStateException("未登录"))
        val conn = ctrlConn ?: return Result.failure(IllegalStateException("未连接服务器"))
        return runCatching {
            val created = conn.createRoom(nickname)
            val entity = RoomEntity(
                serverFp = key.serverFp,
                effectiveId = key.effectiveId,
                roomId = created.id,
                nickname = created.nickname,
                type = "room",
                owner = key.effectiveId
            )
            db.roomDao().upsert(entity)
            entity
        }.onFailure { t ->
            if (t is IOException) {
                scope.launch { handleConnectionLost(conn, t) }
            }
        }
    }

    suspend fun sendJoinRequest(roomId: String): Result<Unit> {
        val conn = ctrlConn ?: return Result.failure(IllegalStateException("未连接服务器"))
        val cleanId = roomId.trim().lowercase()
        return runCatching {
            val uuid = ThreadConvention.newMessageUuid()
            conn.send(cleanId, uuid, "@$cleanId join-request")
            Unit
        }.onFailure { t ->
            if (t is IOException) {
                scope.launch { handleConnectionLost(conn, t) }
            }
        }
    }

    suspend fun approveJoinRequest(roomId: String, applicantId: String): Result<Unit> {
        val conn = ctrlConn ?: return Result.failure(IllegalStateException("未连接服务器"))
        return runCatching {
            val uuid = ThreadConvention.newMessageUuid()
            conn.send(roomId, uuid, "@$roomId join-approve $applicantId")
            Unit
        }.onFailure { t ->
            if (t is IOException) {
                scope.launch { handleConnectionLost(conn, t) }
            }
        }
    }

    suspend fun setRoomMode(roomId: String, isPrivate: Boolean): Result<Unit> {
        val key = _sessionKey.value ?: return Result.failure(IllegalStateException("未登录"))
        val conn = ctrlConn ?: return Result.failure(IllegalStateException("未连接服务器"))
        return runCatching {
            conn.roomMode(roomId, if (isPrivate) "private" else "public")
            val existing = db.roomDao().getRoom(key.serverFp, key.effectiveId, roomId)
            if (existing != null) {
                db.roomDao().upsert(existing.copy(isPrivate = isPrivate))
            }
        }.onFailure { t ->
            if (t is IOException) {
                scope.launch { handleConnectionLost(conn, t) }
            }
        }
    }

    suspend fun toggleMute(roomId: String) {
        val key = _sessionKey.value ?: return
        val room = db.roomDao().getRoom(key.serverFp, key.effectiveId, roomId) ?: return
        db.roomDao().setMuted(key.serverFp, key.effectiveId, roomId, !room.muted)
    }

    suspend fun pendingJoinApplicants(roomId: String): List<JoinApplicant> {
        val key = _sessionKey.value ?: return emptyList()
        val msgs = db.messageDao().getMessages(key.serverFp, key.effectiveId, roomId)
        val pending = linkedMapOf<String, Long>()
        val reqText = "@$roomId join-request"
        val appPrefix = "@$roomId join-approve "
        for (m in msgs) {
            val text = m.content.trim()
            if (text == reqText) {
                pending[m.senderId] = m.ts
            } else if (text.startsWith(appPrefix)) {
                val target = text.removePrefix(appPrefix).trim()
                pending.remove(target)
            }
        }
        return pending.map { (id, ts) -> JoinApplicant(id, ts) }.sortedByDescending { it.requestedAt }
    }

    private suspend fun handleConnectionLost(failedConn: CoolooConnection, cause: Throwable? = null) {
        var shouldReconnect = false
        connectMutex.withLock {
            if (ctrlConn === failedConn) {
                closeConnectionsLocked()
                _connectionState.value = ConnectionState.Error(cause?.message ?: "连接已断开")
                shouldReconnect = true
            }
        }
        if (shouldReconnect) {
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            var backoff = 2_000L
            while (isActive) {
                delay(backoff)
                connectInternal(forceReconnect = true, fromReconnectLoop = true)
                if (_connectionState.value is ConnectionState.Connected ||
                    _connectionState.value is ConnectionState.TofuPrompt ||
                    _connectionState.value is ConnectionState.TofuMismatch ||
                    _connectionState.value is ConnectionState.Unregistered
                ) {
                    break
                }
                backoff = minOf(backoff * 2, 30_000L)
            }
        }
    }

    private fun closeConnectionsLocked() {
        stopFollowLoop()
        runCatching { ctrlConn?.close() }
        ctrlConn = null
    }

    private fun CoolooMessage.toEntity(key: SessionScopeKey, roomId: String) = MessageEntity(
        serverFp = key.serverFp,
        effectiveId = key.effectiveId,
        roomId = roomId,
        id = id,
        ts = ts,
        senderId = from,
        toId = to,
        content = content,
        endOffset = endOffset
    )
}

data class AppChatItem(
    val message: ThreadMessage,
    val isReply: Boolean,
    val problem: String?
)
