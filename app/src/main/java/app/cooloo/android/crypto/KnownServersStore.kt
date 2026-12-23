package app.cooloo.android.crypto

import java.io.File

sealed interface TofuCheckResult {
    data object Trusted : TofuCheckResult
    data class Unknown(val fingerprint: String) : TofuCheckResult
    data class Changed(val expectedFingerprint: String, val actualFingerprint: String) : TofuCheckResult
}

class KnownServersStore(private val knownServersFile: File) {
    private val lock = Any()

    fun check(host: String, port: Int, actualFingerprint: String): TofuCheckResult {
        val normalizedActual = actualFingerprint.lowercase()
        val pinned = getPinnedFingerprint(host, port) ?: return TofuCheckResult.Unknown(normalizedActual)
        return if (pinned == normalizedActual) {
            TofuCheckResult.Trusted
        } else {
            TofuCheckResult.Changed(pinned, normalizedActual)
        }
    }

    fun getPinnedFingerprint(host: String, port: Int): String? {
        synchronized(lock) {
            val key = endpointKey(host, port)
            return readAllLocked()[key]
        }
    }

    fun listAll(): Map<String, String> {
        synchronized(lock) {
            return readAllLocked()
        }
    }

    fun pin(host: String, port: Int, fingerprint: String) {
        val normalized = fingerprint.lowercase()
        require(normalized.length == 64 && normalized.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Invalid 64-char hex fingerprint"
        }
        synchronized(lock) {
            val entries = readAllLocked().toMutableMap()
            entries[endpointKey(host, port)] = normalized
            writeAllLocked(entries)
        }
    }

    fun unpin(host: String, port: Int) {
        synchronized(lock) {
            val entries = readAllLocked().toMutableMap()
            if (entries.remove(endpointKey(host, port)) != null) {
                writeAllLocked(entries)
            }
        }
    }

    fun unpinKey(endpointKey: String) {
        synchronized(lock) {
            val entries = readAllLocked().toMutableMap()
            if (entries.remove(endpointKey) != null) {
                writeAllLocked(entries)
            }
        }
    }

    private fun endpointKey(host: String, port: Int): String = "${host.trim()}:$port"

    private fun readAllLocked(): Map<String, String> {
        if (!knownServersFile.isFile) return emptyMap()
        val map = linkedMapOf<String, String>()
        knownServersFile.readLines(Charsets.UTF_8).forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val idx = line.indexOf(' ')
            if (idx > 0 && idx + 1 < line.length) {
                val ep = line.substring(0, idx).trim()
                val fp = line.substring(idx + 1).trim().lowercase()
                if (fp.length == 64) {
                    map[ep] = fp
                }
            }
        }
        return map
    }

    private fun writeAllLocked(entries: Map<String, String>) {
        knownServersFile.parentFile?.mkdirs()
        val content = buildString {
            entries.forEach { (ep, fp) ->
                append(ep).append(' ').append(fp).append('\n')
            }
        }
        val tmp = File(knownServersFile.parentFile, "${knownServersFile.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(knownServersFile)) {
            knownServersFile.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
