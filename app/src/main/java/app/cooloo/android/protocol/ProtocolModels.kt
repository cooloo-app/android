package app.cooloo.android.protocol

import org.json.JSONObject

data class CoolooMessage(
    val id: String,
    val ts: Long,
    val from: String,
    val to: String,
    val content: String,
    val endOffset: Long
) {
    companion object {
        fun fromJson(json: String, endOffset: Long): CoolooMessage {
            val obj = JSONObject(json)
            return CoolooMessage(
                id = obj.getString("id"),
                ts = obj.getLong("ts"),
                from = obj.getString("from"),
                to = obj.getString("to"),
                content = obj.getString("content"),
                endOffset = endOffset
            )
        }
    }
}

data class RoomInfo(
    val id: String,
    val nickname: String
)

data class RoomMeta(
    val id: String,
    val type: String,
    val owner: String?,
    val slot: Int,
    val nickname: String,
    val mirror: Boolean = false,
    val access: Int = 0
)

data class IdentityInfo(
    val authenticatedId: String,
    val effectiveId: String
) {
    val isMirror: Boolean get() = authenticatedId != effectiveId
}

data class StreamInfo(
    val canonicalId: String,
    val generation: String
)

data class SendAck(
    val endOffset: Long,
    val uuid: String,
    val originalTs: Long
)

data class SyncFileEntry(
    val path: String,
    val revision: Long,
    val rawSize: Long,
    val deleted: Boolean
)

class CoolooProtocolException(
    val code: String,
    override val message: String
) : RuntimeException("$code: $message")

class TofuRejectedException(message: String) : RuntimeException(message)

class TofuFingerprintChangedException(
    val endpoint: String,
    val expectedFingerprint: String,
    val actualFingerprint: String
) : RuntimeException("Server fingerprint changed for $endpoint")
