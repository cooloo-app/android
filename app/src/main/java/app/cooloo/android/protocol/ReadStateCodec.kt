package app.cooloo.android.protocol

import org.json.JSONObject

data class ReadStateRecord(
    val version: Int,
    val generation: String?,
    val readOffset: Long
)

object ReadStateCodec {
    private val HEX64 = Regex("^[0-9a-f]{64}$")

    fun decode(raw: String): ReadStateRecord? = runCatching {
        val obj = JSONObject(raw.trim())
        val version = obj.getInt("version")
        val offset = obj.getLong("read_offset")
        if (offset < 0 || offset > 9007199254740991L) return null
        when (version) {
            1 -> ReadStateRecord(version = 1, generation = null, readOffset = offset)
            2 -> {
                val gen = obj.getString("generation")
                if (!HEX64.matches(gen)) return null
                ReadStateRecord(version = 2, generation = gen, readOffset = offset)
            }
            else -> null
        }
    }.getOrNull()

    fun encode(offset: Long, generation: String?): String {
        val safeOffset = maxOf(0L, offset)
        return if (generation != null) {
            "{\"version\":2,\"generation\":\"$generation\",\"read_offset\":$safeOffset}\n"
        } else {
            "{\"version\":1,\"read_offset\":$safeOffset}\n"
        }
    }

    fun remotePath(generation: String): String = "self/read/$generation/read-state.json"

    fun mergeOffsets(local: Long, remote: Long?): Long =
        if (remote == null) local else maxOf(local, remote)
}
