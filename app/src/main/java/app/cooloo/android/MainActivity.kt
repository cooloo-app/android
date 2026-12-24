package app.cooloo.android

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.cooloo.android.data.repo.ConnectionState
import app.cooloo.android.ui.chat.ChatScreen
import app.cooloo.android.ui.onboarding.OnboardingScreen
import app.cooloo.android.ui.onboarding.TofuConfirmDialog
import app.cooloo.android.ui.onboarding.TofuMismatchDialog
import app.cooloo.android.ui.rooms.RoomListScreen
import app.cooloo.android.ui.settings.SettingsScreen
import app.cooloo.android.ui.theme.CoolooTheme

class MainActivity : ComponentActivity() {
    private val viewModel: CoolooViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        val initialRoomId = intent?.getStringExtra("open_room_id")

        setContent {
            val settings by viewModel.settings.collectAsState()
            CoolooTheme(themeMode = settings.themeMode) {
                CoolooAppRoot(viewModel = viewModel, initialRoomId = initialRoomId)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.onAppForeground()
    }

    override fun onStop() {
        viewModel.onAppBackground()
        super.onStop()
    }
}

@Composable
private fun CoolooAppRoot(
    viewModel: CoolooViewModel,
    initialRoomId: String?
) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val connectionState by viewModel.connectionState.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val rooms by viewModel.rooms.collectAsState(initial = emptyList())
    val syncing by viewModel.syncing.collectAsState()
    val nickCache by viewModel.nickCache.collectAsState()
    val toastMsg by viewModel.toastMessage.collectAsState()
    val isRegistering by viewModel.isRegistering.collectAsState()
    val sessionKey by viewModel.repo.sessionKey.collectAsState()

    val ownId = remember { viewModel.ownPublicId() }

    LaunchedEffect(toastMsg) {
        toastMsg?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearToast()
        }
    }

    val startDest = if (sessionKey != null || settings.cachedNick != null) "rooms" else "onboarding"

    LaunchedEffect(connectionState) {
        when (connectionState) {
            is ConnectionState.Connected -> {
                if (navController.currentDestination?.route == "onboarding") {
                    navController.navigate("rooms") {
                        popUpTo("onboarding") { inclusive = true }
                    }
                }
            }
            is ConnectionState.Unregistered -> {
                if (navController.currentDestination?.route != "onboarding") {
                    navController.navigate("onboarding") {
                        popUpTo(0) { inclusive = true }
                    }
                }
            }
            else -> Unit
        }
    }

    LaunchedEffect(initialRoomId, sessionKey) {
        if (!initialRoomId.isNullOrBlank() && sessionKey != null) {
            navController.navigate("chat/$initialRoomId")
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        NavHost(navController = navController, startDestination = startDest) {
            composable("onboarding") {
                OnboardingScreen(
                    connectionState = connectionState,
                    ownPublicId = ownId,
                    currentHost = settings.host,
                    currentPort = settings.port,
                    isRegistering = isRegistering,
                    onUpdateServer = { h, p -> viewModel.updateServer(h, p) },
                    onReconnect = { viewModel.reconnect() },
                    onRegisterNick = { nick -> viewModel.register(nick) },
                    onCopied = { viewModel.showToast(it) }
                )
            }

            composable("rooms") {
                RoomListScreen(
                    connectionState = connectionState,
                    rooms = rooms,
                    syncing = syncing,
                    onRefresh = { viewModel.refreshRooms() },
                    onOpenRoom = { id -> navController.navigate("chat/$id") },
                    onOpenSettings = { navController.navigate("settings") },
                    onCreateRoom = { name ->
                        viewModel.createRoom(name) { id ->
                            navController.navigate("chat/$id")
                        }
                    },
                    onJoinRoom = { id -> viewModel.joinRoomById(id) }
                )
            }

            composable(
                route = "chat/{roomId}",
                arguments = listOf(navArgument("roomId") { type = NavType.StringType })
            ) { backStack ->
                val roomId = backStack.arguments?.getString("roomId") ?: return@composable
                val room by viewModel.repo.observeRoom(roomId).collectAsState(initial = null)
                val items by viewModel.repo.observeProjectedChat(roomId).collectAsState(initial = emptyList())
                val pending by viewModel.repo.observePending(roomId).collectAsState(initial = emptyList())
                val draft by viewModel.repo.observeDraft(roomId).collectAsState(initial = null)

                ChatScreen(
                    roomId = roomId,
                    room = room,
                    effectiveId = sessionKey?.effectiveId ?: ownId,
                    items = items,
                    pendingList = pending,
                    draft = draft,
                    nickCache = nickCache,
                    onEnter = { viewModel.enterRoom(roomId) },
                    onLeave = { viewModel.enterRoom(null) },
                    onBack = { navController.popBackStack() },
                    onSend = { text, rootId, targetOverride, onOk ->
                        viewModel.sendMessage(roomId, text, rootId, targetOverride, onOk)
                    },
                    onSaveDraft = { text, rootId -> viewModel.saveDraft(roomId, text, rootId) },
                    onRetryPending = { viewModel.retryPending(it) },
                    onDeletePending = { viewModel.deletePending(it) },
                    onToggleMute = { viewModel.toggleMute(roomId) },
                    onSetRoomMode = { isPriv -> viewModel.setRoomMode(roomId, isPriv) },
                    onLoadApplicants = { viewModel.loadJoinApplicants(roomId) },
                    onApproveApplicant = { applicantId, done ->
                        viewModel.approveJoin(roomId, applicantId, done)
                    },
                    onCopied = { viewModel.showToast(it) }
                )
            }

            composable("settings") {
                val updateState by viewModel.updateState.collectAsState()
                SettingsScreen(
                    connectionState = connectionState,
                    ownPublicId = ownId,
                    settings = settings,
                    pinnedServers = viewModel.pinnedServers(),
                    updateState = updateState,
                    onBack = { navController.popBackStack() },
                    onUpdateServer = { h, p -> viewModel.updateServer(h, p) },
                    onUnpinServer = { ep -> viewModel.unpinServer(ep) },
                    onToggleKeepAlive = { enabled -> viewModel.setKeepAliveEnabled(enabled) },
                    onChangeTheme = { mode -> viewModel.setThemeMode(mode) },
                    onCheckUpdates = { viewModel.checkForUpdates() },
                    onDownloadUpdate = { rel -> viewModel.downloadUpdate(rel) },
                    onCopied = { viewModel.showToast(it) }
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
        )
    }

    when (val st = connectionState) {
        is ConnectionState.TofuPrompt -> {
            TofuConfirmDialog(
                host = st.host,
                port = st.port,
                fingerprint = st.fingerprint,
                onTrust = { viewModel.respondToTofu(true) },
                onReject = { viewModel.respondToTofu(false) }
            )
        }
        is ConnectionState.TofuMismatch -> {
            TofuMismatchDialog(
                endpoint = st.endpoint,
                expectedFingerprint = st.expectedFingerprint,
                actualFingerprint = st.actualFingerprint,
                onResetAndReconnect = { viewModel.resetChangedPin(st.endpoint) },
                onDismiss = { viewModel.reconnect() }
            )
        }
        else -> Unit
    }
}
