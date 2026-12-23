package app.cooloo.android.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "rooms",
    primaryKeys = ["serverFp", "effectiveId", "roomId"]
)
data class RoomEntity(
    val serverFp: String,
    val effectiveId: String,
    val roomId: String,
    val nickname: String,
    val type: String, // "room" or "user"
    val owner: String? = null,
    val isPrivate: Boolean = false,
    val generation: String? = null,
    val lastOffset: Long = 0L,
    val readWatermark: Long = 0L,
    val readStateRevision: Long = 0L,
    val sentScanOffset: Long = 0L,
    val unreadCount: Int = 0,
    val muted: Boolean = false,
    val lastMessageTs: Long = 0L,
    val lastMessagePreview: String = "",
    val lastSyncedAt: Long = 0L
)

@Entity(
    tableName = "messages",
    primaryKeys = ["serverFp", "effectiveId", "roomId", "id"],
    indices = [
        Index(value = ["serverFp", "effectiveId", "roomId", "ts"]),
        Index(value = ["serverFp", "effectiveId", "roomId", "endOffset"])
    ]
)
data class MessageEntity(
    val serverFp: String,
    val effectiveId: String,
    val roomId: String,
    val id: String,
    val ts: Long,
    val senderId: String,
    val toId: String,
    val content: String,
    val endOffset: Long,
    val isSentRecovery: Boolean = false
)

@Entity(
    tableName = "drafts",
    primaryKeys = ["serverFp", "effectiveId", "roomId"]
)
data class DraftEntity(
    val serverFp: String,
    val effectiveId: String,
    val roomId: String,
    val text: String,
    val replyToRootId: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "pending_sends",
    indices = [Index(value = ["serverFp", "effectiveId", "roomId"])]
)
data class PendingSendEntity(
    @PrimaryKey val uuid: String,
    val serverFp: String,
    val effectiveId: String,
    val roomId: String,
    val payload: String,
    val createdAt: Long,
    val status: String, // "SENDING", "FAILED"
    val errorMsg: String? = null
)
