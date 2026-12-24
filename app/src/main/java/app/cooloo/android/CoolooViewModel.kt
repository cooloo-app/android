package app.cooloo.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.cooloo.android.data.db.PendingSendEntity
import app.cooloo.android.data.repo.JoinApplicant
import app.cooloo.android.data.repo.ThemeMode
import app.cooloo.android.protocol.ThreadConvention
import app.cooloo.android.service.CoolooForegroundService
import app.cooloo.android.updater.AppUpdater
import app.cooloo.android.updater.ReleaseInfo
import app.cooloo.android.updater.UpdateCheckResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val latestTag: String) : UpdateUiState
    data class Available(val release: ReleaseInfo) : UpdateUiState
    data class Downloading(val release: ReleaseInfo, val progress: Float) : UpdateUiState
    data class ReadyToInstall(val release: ReleaseInfo, val apkFile: File) : UpdateUiState
    data class Error(val message: String) : UpdateUiState
}

class CoolooViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as CoolooApplication
    val repo = app.repository
    val prefs = app.preferences

    val connectionState = repo.connectionState
    val settings = prefs.settings
    val rooms = repo.roomsFlow
    val syncing = repo.syncing
    val nickCache = repo.nickCache

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _isRegistering = MutableStateFlow(false)
    val isRegistering: StateFlow<Boolean> = _isRegistering.asStateFlow()

    private val _updateState = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    fun checkForUpdates() {
        if (_updateState.value is UpdateUiState.Checking ||
            _updateState.value is UpdateUiState.Downloading
        ) return
        viewModelScope.launch {
            _updateState.value = UpdateUiState.Checking
            runCatching { AppUpdater.checkLatestRelease(BuildConfig.VERSION_NAME) }
                .onSuccess { res ->
                    _updateState.value = when (res) {
                        is UpdateCheckResult.UpToDate -> UpdateUiState.UpToDate(res.latestTag)
                        is UpdateCheckResult.UpdateAvailable -> UpdateUiState.Available(res.release)
                    }
                }
                .onFailure { err ->
                    _updateState.value = UpdateUiState.Error(err.message ?: "检查更新失败")
                }
        }
    }

    fun downloadUpdate(release: ReleaseInfo) {
        if (_updateState.value is UpdateUiState.Downloading) return
        viewModelScope.launch {
            _updateState.value = UpdateUiState.Downloading(release, 0f)
            runCatching {
                AppUpdater.downloadAndVerifyApk(release, app.cacheDir) { p ->
                    _updateState.value = UpdateUiState.Downloading(release, p)
                }
            }.onSuccess { file ->
                _updateState.value = UpdateUiState.ReadyToInstall(release, file)
            }.onFailure { err ->
                _updateState.value = UpdateUiState.Error(err.message ?: "下载失败")
            }
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    fun showToast(msg: String) {
        _toastMessage.value = msg
    }

    fun ownPublicId(): String = repo.identityStore.publicKeyHex()

    fun pinnedServers(): Map<String, String> = repo.knownServersStore.listAll()

    fun unpinServer(endpoint: String) {
        repo.knownServersStore.unpinKey(endpoint)
        showToast("已移除服务器指纹绑定：$endpoint")
    }

    fun respondToTofu(accept: Boolean) = repo.respondToTofu(accept)

    fun resetChangedPin(endpoint: String) = repo.resetPinnedServerAndReconnect(endpoint)

    fun updateServer(host: String, portText: String) {
        val port = portText.trim().toIntOrNull() ?: 4222
        repo.updateServerAndReconnect(host, port)
    }

    fun reconnect() {
        viewModelScope.launch { repo.connectNow(forceReconnect = true) }
    }

    fun onAppForeground() {
        repo.onAppForeground()
    }

    fun onAppBackground() {
        repo.onAppBackground()
    }

    fun register(nickname: String) {
        val clean = nickname.trim()
        if (clean.isEmpty()) {
            showToast("请输入昵称")
            return
        }
        viewModelScope.launch {
            _isRegistering.value = true
            repo.registerAccount(clean)
                .onFailure { showToast(it.message ?: "注册失败") }
            _isRegistering.value = false
        }
    }

    fun refreshRooms() {
        viewModelScope.launch {
            repo.refreshRooms().onFailure { showToast(it.message ?: "刷新失败") }
        }
    }

    fun createRoom(nickname: String, onCreated: (String) -> Unit) {
        val clean = nickname.trim()
        if (clean.isEmpty()) {
            showToast("请输入房间名称")
            return
        }
        viewModelScope.launch {
            repo.createRoom(clean)
                .onSuccess { onCreated(it.roomId) }
                .onFailure { showToast(it.message ?: "创建房间失败") }
        }
    }

    fun joinRoomById(roomId: String) {
        val clean = roomId.trim().lowercase()
        if (!clean.matches(Regex("^[0-9a-f]{64}$"))) {
            showToast("房间 ID 必须是 64 位小写十六进制字符串")
            return
        }
        viewModelScope.launch {
            repo.sendJoinRequest(clean)
                .onSuccess { showToast("已发送加入申请，等待成员批准") }
                .onFailure { showToast(it.message ?: "加入申请发送失败") }
        }
    }

    fun enterRoom(roomId: String?) {
        repo.setActiveRoom(roomId)
    }

    fun sendMessage(
        roomId: String,
        rawText: String,
        replyToRootId: String?,
        targetOverrideId: String?,
        onAccepted: () -> Unit
    ) {
        viewModelScope.launch {
            repo.sendMessage(roomId, rawText, replyToRootId, targetOverrideId)
                .onSuccess { onAccepted() }
                .onFailure {
                    if (it.message == ThreadConvention.REPLY_LIMIT_MESSAGE ||
                        it is IllegalArgumentException
                    ) {
                        showToast(it.message ?: "发送无效")
                    } else {
                        showToast(it.message ?: "发送失败，可在消息旁点击重试")
                    }
                }
        }
    }

    fun saveDraft(roomId: String, text: String, replyToRootId: String?) {
        viewModelScope.launch { repo.saveDraft(roomId, text, replyToRootId) }
    }

    fun retryPending(pending: PendingSendEntity) {
        viewModelScope.launch {
            repo.retryPending(pending).onFailure { showToast(it.message ?: "重试失败") }
        }
    }

    fun deletePending(uuid: String) {
        viewModelScope.launch { repo.deletePending(uuid) }
    }

    fun toggleMute(roomId: String) {
        viewModelScope.launch { repo.toggleMute(roomId) }
    }

    fun setRoomMode(roomId: String, isPrivate: Boolean) {
        viewModelScope.launch {
            repo.setRoomMode(roomId, isPrivate)
                .onSuccess { showToast(if (isPrivate) "已切换为私有房间" else "已切换为公开房间") }
                .onFailure { showToast(it.message ?: "切换失败") }
        }
    }

    fun approveJoin(roomId: String, applicantId: String, onDone: () -> Unit) {
        viewModelScope.launch {
            repo.approveJoinRequest(roomId, applicantId)
                .onSuccess {
                    showToast("已批准 ${applicantId.take(8)}")
                    onDone()
                }
                .onFailure { showToast(it.message ?: "批准失败") }
        }
    }

    suspend fun loadJoinApplicants(roomId: String): List<JoinApplicant> =
        repo.pendingJoinApplicants(roomId)

    fun setKeepAliveEnabled(enabled: Boolean) {
        prefs.setKeepAliveEnabled(enabled)
        runCatching { CoolooForegroundService.syncServiceState(app, enabled) }
            .onFailure { showToast(it.message ?: "后台服务切换失败") }
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.setThemeMode(mode)
    }
}
