package app.cooloo.android.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.cooloo.android.data.db.DraftEntity
import app.cooloo.android.data.db.PendingSendEntity
import app.cooloo.android.data.db.RoomEntity
import app.cooloo.android.data.repo.AppChatItem
import app.cooloo.android.data.repo.JoinApplicant
import app.cooloo.android.protocol.ThreadConvention
import app.cooloo.android.protocol.ThreadMessage
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    roomId: String,
    room: RoomEntity?,
    effectiveId: String,
    items: List<AppChatItem>,
    pendingList: List<PendingSendEntity>,
    draft: DraftEntity?,
    nickCache: Map<String, String>,
    onEnter: () -> Unit,
    onLeave: () -> Unit,
    onBack: () -> Unit,
    onSend: (rawText: String, replyToRootId: String?, targetOverrideId: String?, onAccepted: () -> Unit) -> Unit,
    onSaveDraft: (text: String, replyToRootId: String?) -> Unit,
    onRetryPending: (PendingSendEntity) -> Unit,
    onDeletePending: (String) -> Unit,
    onToggleMute: () -> Unit,
    onSetRoomMode: (Boolean) -> Unit,
    onLoadApplicants: suspend () -> List<JoinApplicant>,
    onApproveApplicant: (String, () -> Unit) -> Unit,
    onCopied: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var inputText by remember(roomId) { mutableStateOf("") }
    var replyRoot by remember(roomId) { mutableStateOf<ThreadMessage?>(null) }
    var draftLoaded by remember(roomId) { mutableStateOf(false) }
    var dmTargetId by remember(roomId) { mutableStateOf("") }
    var selectedMsg by remember { mutableStateOf<ThreadMessage?>(null) }
    var showRoomSheet by remember { mutableStateOf(false) }
    var applicants by remember { mutableStateOf<List<JoinApplicant>>(emptyList()) }

    val isInbox = roomId == effectiveId

    DisposableEffect(roomId) {
        onEnter()
        onDispose { onLeave() }
    }

    LaunchedEffect(draft) {
        if (!draftLoaded && draft != null) {
            inputText = draft.text
            if (draft.replyToRootId != null) {
                replyRoot = items.firstOrNull { it.message.id == draft.replyToRootId }?.message
            }
            draftLoaded = true
        } else if (!draftLoaded) {
            draftLoaded = true
        }
    }

    LaunchedEffect(items.size) {
        if (items.isNotEmpty()) {
            listState.scrollToItem(items.lastIndex)
        }
    }

    val pendingByUuid = remember(pendingList) { pendingList.associateBy { it.uuid } }

    Scaffold(
        contentWindowInsets = WindowInsets.statusBars,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = if (isInbox) "${room?.nickname ?: "收件箱"} (私聊)" else (room?.nickname ?: roomId.take(10)),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = roomId.take(16),
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onToggleMute) {
                        Icon(
                            imageVector = if (room?.muted == true) {
                                Icons.AutoMirrored.Filled.VolumeOff
                            } else {
                                Icons.AutoMirrored.Filled.VolumeUp
                            },
                            contentDescription = "静音切换"
                        )
                    }
                    IconButton(onClick = {
                        showRoomSheet = true
                        scope.launch { applicants = onLoadApplicants() }
                    }) {
                        Icon(Icons.Default.Info, contentDescription = "房间信息")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(items, key = { it.message.id }) { item ->
                    val m = item.message
                    val senderNick = nickCache[m.from]
                    val senderLabel = if (!senderNick.isNullOrBlank()) {
                        "$senderNick · ${m.from.take(6)}"
                    } else {
                        m.from.take(10)
                    }
                    val (_, bodyText) = ThreadConvention.parse(m.text)
                    val pendingEntity = if (m.isPending) pendingByUuid[m.id] else null

                    MessageRow(
                        msg = m,
                        displayBody = bodyText,
                        senderLabel = senderLabel,
                        isMine = m.from == effectiveId,
                        isReply = item.isReply,
                        problem = item.problem,
                        pending = pendingEntity,
                        onLongClick = { selectedMsg = m },
                        onRetry = { pendingEntity?.let(onRetryPending) },
                        onDiscard = { pendingEntity?.let { onDeletePending(it.uuid) } }
                    )
                }
            }

            if (isInbox && replyRoot == null) {
                OutlinedTextField(
                    value = dmTargetId,
                    onValueChange = { dmTargetId = it },
                    label = { Text("私聊目标 User ID（64 位 hex，留空发给自己收件箱）") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            replyRoot?.let { root ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Reply,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        val (_, rootBody) = ThreadConvention.parse(root.text)
                        Text(
                            text = "回复话题: ${rootBody.lineSequence().firstOrNull().orEmpty()}",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                replyRoot = null
                                onSaveDraft(inputText, null)
                            },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "取消回复", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = {
                        inputText = it
                        onSaveDraft(it, replyRoot?.id)
                    },
                    placeholder = { Text("输入消息…") },
                    maxLines = 5,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                val byteCount = remember(inputText) { inputText.toByteArray(Charsets.UTF_8).size }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (byteCount > 4096) {
                        Text(
                            "${byteCount / 1024}K",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (byteCount > 65000) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = {
                            val targetOverride = when {
                                isInbox && replyRoot != null -> {
                                    val r = replyRoot!!
                                    if (r.from == effectiveId) r.to else r.from
                                }
                                isInbox && dmTargetId.trim().length == 64 -> dmTargetId.trim().lowercase()
                                else -> null
                            }
                            onSend(inputText, replyRoot?.id, targetOverride) {
                                inputText = ""
                                replyRoot = null
                            }
                        },
                        enabled = inputText.isNotBlank()
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = "发送",
                            tint = if (inputText.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    selectedMsg?.let { msg ->
        ModalBottomSheet(onDismissRequest = { selectedMsg = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val (parsedRoot, body) = ThreadConvention.parse(msg.text)
                TextButton(
                    onClick = {
                        val targetRoot = if (parsedRoot != null) {
                            items.firstOrNull { it.message.id == parsedRoot }?.message ?: msg
                        } else {
                            msg
                        }
                        replyRoot = targetRoot
                        onSaveDraft(inputText, targetRoot.id)
                        selectedMsg = null
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.AutoMirrored.Filled.Reply, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("在此话题下回复", modifier = Modifier.weight(1f))
                }
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(body))
                        onCopied("已复制正文")
                        selectedMsg = null
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("复制正文", modifier = Modifier.weight(1f))
                }
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(msg.text))
                        onCopied("已复制原始消息内容")
                        selectedMsg = null
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("复制原文 (含 @thread 头)", modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showRoomSheet) {
        ModalBottomSheet(onDismissRequest = { showRoomSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("房间信息与访问控制", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Room ID:\n$roomId",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace
                )
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(roomId))
                        onCopied("已复制 Room ID")
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("复制 Room ID")
                }

                if (!isInbox) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("私有房间模式 (ROOMMODE)", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "转为私有仅允许现有成员及历史发言者访问",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = room?.isPrivate == true,
                            onCheckedChange = { onSetRoomMode(it) }
                        )
                    }
                }

                if (applicants.isNotEmpty()) {
                    HorizontalDivider()
                    Text("待批准加入申请 (${applicants.size})", style = MaterialTheme.typography.titleMedium)
                    applicants.forEach { app ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                app.applicantId.take(16) + "…",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace
                            )
                            Button(onClick = {
                                onApproveApplicant(app.applicantId) {
                                    scope.launch { applicants = onLoadApplicants() }
                                }
                            }) {
                                Text("批准")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageRow(
    msg: ThreadMessage,
    displayBody: String,
    senderLabel: String,
    isMine: Boolean,
    isReply: Boolean,
    problem: String?,
    pending: PendingSendEntity?,
    onLongClick: () -> Unit,
    onRetry: () -> Unit,
    onDiscard: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(start = if (isReply) 14.dp else 0.dp)
    ) {
        if (isReply) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.65f))
            )
            Spacer(Modifier.width(10.dp))
        }

        Surface(
            color = if (isMine) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            } else {
                MaterialTheme.colorScheme.surface
            },
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = {},
                    onLongClick = onLongClick
                )
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = senderLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isMine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = formatTimestamp(msg.ts),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (problem != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "[$problem]",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = displayBody,
                    style = MaterialTheme.typography.bodyLarge
                )
                if (pending != null) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (pending.status == "FAILED") "发送失败: ${pending.errorMsg ?: ""}" else "发送中…",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (pending.status == "FAILED") {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.weight(1f)
                        )
                        if (pending.status == "FAILED") {
                            IconButton(onClick = onRetry, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Default.Refresh, contentDescription = "重试", modifier = Modifier.size(16.dp))
                            }
                            IconButton(onClick = onDiscard, modifier = Modifier.size(24.dp)) {
                                Icon(Icons.Default.Delete, contentDescription = "删除", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatTimestamp(tsSec: Long): String {
    if (tsSec <= 0L) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(tsSec * 1000L))
}
