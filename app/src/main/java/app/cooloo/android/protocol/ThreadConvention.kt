package app.cooloo.android.protocol

import java.util.UUID

data class ThreadMessage(
    val id: String,
    val ts: Long,
    val from: String,
    val to: String,
    val text: String,
    val context: String,
    val endOffset: Long = 0L,
    val isPending: Boolean = false,
    val failedReason: String? = null
)

data class ProjectedMessage(
    val message: ThreadMessage,
    val isReply: Boolean = false,
    val problem: String? = null
)

object ThreadConvention {
    const val MAX_LOCAL_REPLIES = 9
    const val REPLY_LIMIT_MESSAGE = "此讨论已有 9 条跟帖，建议整理后作为新消息发送"
    private val HEADER_REGEX = Regex("^@thread/1 msg:([0-9a-f]{32})(?:\\r?\\n\\r?\\n)([\\s\\S]*)$")

    fun newMessageUuid(): String = UUID.randomUUID().toString().replace("-", "")

    fun isValidUuid(id: String?): Boolean {
        if (id == null || id.length != 32) return false
        for (i in id.indices) {
            val c = id[i]
            if (c !in '0'..'9' && c !in 'a'..'f') return false
        }
        if (id[12] != '4') return false
        return id[16] in setOf('8', '9', 'a', 'b')
    }

    fun parse(text: String): Pair<String?, String> {
        val m = HEADER_REGEX.matchEntire(text) ?: return null to text
        val rootId = m.groupValues[1]
        val body = m.groupValues[2]
        return if (isValidUuid(rootId)) rootId to body else null to text
    }

    fun formatHeader(rootId: String, body: String): String = "@thread/1 msg:$rootId\n\n$body"

    fun prepareForSend(rawText: String): Result<Pair<String, String?>> {
        val leadingTrimmed = rawText.trimStart()
        val (rootId, parsedBody) = parse(leadingTrimmed)
        if (rootId != null) {
            val body = parsedBody.trim()
            if (body.isEmpty()) {
                return Result.failure(IllegalArgumentException("消息正文不能为空"))
            }
            val payload = formatHeader(rootId, body)
            if (payload.toByteArray(Charsets.UTF_8).size > 65536) {
                return Result.failure(IllegalArgumentException("消息超过 65536 字节上限"))
            }
            return Result.success(payload to rootId)
        }
        val clean = rawText.trim()
        if (clean.isEmpty()) {
            return Result.failure(IllegalArgumentException("消息正文不能为空"))
        }
        if (clean.toByteArray(Charsets.UTF_8).size > 65536) {
            return Result.failure(IllegalArgumentException("消息超过 65536 字节上限"))
        }
        return Result.success(clean to null)
    }

    fun replyCount(
        root: ThreadMessage,
        messages: List<ThreadMessage>,
        pendingPayloads: List<Pair<String, String>> = emptyList()
    ): Int {
        val index = buildIndex(messages)
        val ids = hashSetOf<String>()
        index.replies[root.id]?.forEach { m ->
            if (resolveRoot(m, index) == root) {
                ids.add(m.id)
            }
        }
        pendingPayloads.forEach { (uuid, payload) ->
            val (ref, _) = parse(payload)
            if (ref == root.id) ids.add(uuid)
        }
        return ids.size
    }

    fun projectFlat(messages: List<ThreadMessage>): List<ProjectedMessage> {
        val index = buildIndex(messages)
        val visibleIds = messages.map { it.id }.toHashSet()
        val emitted = hashSetOf<String>()
        val out = mutableListOf<ProjectedMessage>()

        fun emit(m: ThreadMessage, isReply: Boolean = false, problem: String? = null) {
            if (emitted.add(m.id)) {
                out.add(ProjectedMessage(message = m, isReply = isReply, problem = problem))
            }
        }

        fun emitGroup(root: ThreadMessage) {
            val resolvedRoot = index.byId[root.id] ?: root
            emit(resolvedRoot)
            val replies = (index.replies[resolvedRoot.id] ?: emptyList())
                .filter { resolveRoot(it, index) == resolvedRoot }
                .sortedWith(compareBy<ThreadMessage> { it.ts }.thenBy { it.id })
            replies.forEach { emit(it, isReply = true) }
        }

        for (m in messages) {
            val (ref, _) = parse(m.text)
            if (ref == null) {
                emitGroup(m)
            } else {
                val (root, err) = resolveRootWithError(m, index)
                if (root != null) {
                    if (root.id !in visibleIds) {
                        emitGroup(root)
                    }
                } else {
                    emit(m, isReply = false, problem = err)
                }
            }
        }
        return out
    }

    private class Index(
        val byId: Map<String, ThreadMessage>,
        val replies: Map<String, List<ThreadMessage>>
    )

    private fun buildIndex(messages: List<ThreadMessage>): Index {
        val byId = linkedMapOf<String, ThreadMessage>()
        val replies = linkedMapOf<String, MutableList<ThreadMessage>>()
        for (m in messages) {
            if (byId.containsKey(m.id)) continue
            byId[m.id] = m
            val (ref, _) = parse(m.text)
            if (ref != null) {
                replies.getOrPut(ref) { mutableListOf() }.add(m)
            }
        }
        return Index(byId, replies)
    }

    private fun resolveRoot(m: ThreadMessage, index: Index): ThreadMessage? =
        resolveRootWithError(m, index).first

    private fun resolveRootWithError(
        m: ThreadMessage,
        index: Index
    ): Pair<ThreadMessage?, String?> {
        if (!isValidUuid(m.id)) return null to "该来源尚不支持稳定消息引用"
        val (ref, _) = parse(m.text)
        if (ref == null) return (index.byId[m.id] ?: m) to null
        val root = index.byId[ref] ?: return null to "原消息未加载/不可用"
        if (ref == m.id || parse(root.text).first != null || root.context != m.context) {
            return null to "无法归组：无效线程引用"
        }
        return root to null
    }
}
