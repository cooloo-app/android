package app.cooloo.android.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface RoomDao {
    @Query(
        "SELECT * FROM rooms WHERE serverFp = :serverFp AND effectiveId = :effectiveId " +
            "ORDER BY lastMessageTs DESC, nickname ASC"
    )
    fun observeRooms(serverFp: String, effectiveId: String): Flow<List<RoomEntity>>

    @Query(
        "SELECT * FROM rooms WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId"
    )
    fun observeRoom(serverFp: String, effectiveId: String, roomId: String): Flow<RoomEntity?>

    @Query(
        "SELECT * FROM rooms WHERE serverFp = :serverFp AND effectiveId = :effectiveId"
    )
    suspend fun getAll(serverFp: String, effectiveId: String): List<RoomEntity>

    @Query(
        "SELECT * FROM rooms WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId"
    )
    suspend fun getRoom(serverFp: String, effectiveId: String, roomId: String): RoomEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(room: RoomEntity)

    @Query(
        "UPDATE rooms SET muted = :muted WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId"
    )
    suspend fun setMuted(serverFp: String, effectiveId: String, roomId: String, muted: Boolean)

    @Query(
        "UPDATE rooms SET readWatermark = MAX(readWatermark, :watermark), unreadCount = :unreadCount, readStateRevision = :rev " +
            "WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId"
    )
    suspend fun updateReadState(
        serverFp: String,
        effectiveId: String,
        roomId: String,
        watermark: Long,
        unreadCount: Int,
        rev: Long
    )
}

@Dao
interface MessageDao {
    @Query(
        "SELECT * FROM messages WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId " +
            "ORDER BY ts ASC, endOffset ASC, id ASC"
    )
    fun observeMessages(serverFp: String, effectiveId: String, roomId: String): Flow<List<MessageEntity>>

    @Query(
        "SELECT * FROM messages WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId " +
            "ORDER BY ts ASC, endOffset ASC, id ASC"
    )
    suspend fun getMessages(serverFp: String, effectiveId: String, roomId: String): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(messages: List<MessageEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(message: MessageEntity)

    @Query(
        "DELETE FROM messages WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId"
    )
    suspend fun deleteForRoom(serverFp: String, effectiveId: String, roomId: String)

    @Query(
        "SELECT COUNT(*) FROM messages WHERE serverFp = :serverFp AND effectiveId = :effectiveId " +
            "AND roomId = :roomId AND endOffset > :watermark AND senderId != :effectiveId AND isSentRecovery = 0"
    )
    suspend fun countUnread(
        serverFp: String,
        effectiveId: String,
        roomId: String,
        watermark: Long
    ): Int
}

@Dao
interface DraftDao {
    @Query(
        "SELECT * FROM drafts WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId"
    )
    fun observeDraft(serverFp: String, effectiveId: String, roomId: String): Flow<DraftEntity?>

    @Query(
        "SELECT * FROM drafts WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId"
    )
    suspend fun getDraft(serverFp: String, effectiveId: String, roomId: String): DraftEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(draft: DraftEntity)

    @Query(
        "DELETE FROM drafts WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId"
    )
    suspend fun delete(serverFp: String, effectiveId: String, roomId: String)
}

@Dao
interface PendingSendDao {
    @Query(
        "SELECT * FROM pending_sends WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId " +
            "ORDER BY createdAt ASC"
    )
    fun observePending(serverFp: String, effectiveId: String, roomId: String): Flow<List<PendingSendEntity>>

    @Query(
        "SELECT * FROM pending_sends WHERE serverFp = :serverFp AND effectiveId = :effectiveId AND roomId = :roomId " +
            "ORDER BY createdAt ASC"
    )
    suspend fun getPending(serverFp: String, effectiveId: String, roomId: String): List<PendingSendEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pending: PendingSendEntity)

    @Query("DELETE FROM pending_sends WHERE uuid = :uuid")
    suspend fun delete(uuid: String)
}
