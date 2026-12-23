package app.cooloo.android.updater

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val notes: String,
    val apkName: String,
    val apkUrl: String,
    val apkSize: Long,
    val sha256SumsUrl: String?,
    val htmlUrl: String
)

sealed interface UpdateCheckResult {
    data class UpToDate(val currentVersion: String, val latestTag: String) : UpdateCheckResult
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult
}

object AppUpdater {
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/cooloo-app/android/releases/latest"

    fun compareVersions(v1: String, v2: String): Int {
        val p1 = normalizeParts(v1)
        val p2 = normalizeParts(v2)
        val maxLen = maxOf(p1.size, p2.size)
        for (i in 0 until maxLen) {
            val a = p1.getOrElse(i) { 0 }
            val b = p2.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    private fun normalizeParts(raw: String): List<Int> {
        val core = raw.trim().removePrefix("v").removePrefix("V").substringBefore('-')
        if (core.isEmpty()) return listOf(0)
        return core.split('.').map { it.toIntOrNull() ?: 0 }
    }

    fun parseReleaseJson(json: String): ReleaseInfo? {
        val obj = JSONObject(json)
        if (obj.optBoolean("draft", false)) return null
        val tag = obj.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val version = tag.removePrefix("v").removePrefix("V")
        val notes = obj.optString("body", "")
        val htmlUrl = obj.optString("html_url", "https://github.com/cooloo-app/android/releases")
        val assets = obj.optJSONArray("assets") ?: return null

        var apkName: String? = null
        var apkUrl: String? = null
        var apkSize = 0L
        var shaUrl: String? = null

        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            val url = asset.optString("browser_download_url")
            if (name.endsWith(".apk") && !name.contains("unsigned", ignoreCase = true) && apkUrl == null) {
                apkName = name
                apkUrl = url
                apkSize = asset.optLong("size", 0L)
            } else if (name == "SHA256SUMS") {
                shaUrl = url
            }
        }

        if (apkName == null || apkUrl == null) return null
        return ReleaseInfo(
            tagName = tag,
            versionName = version,
            notes = notes,
            apkName = apkName,
            apkUrl = apkUrl,
            apkSize = apkSize,
            sha256SumsUrl = shaUrl,
            htmlUrl = htmlUrl
        )
    }

    fun parseSha256Sums(text: String, fileName: String): String? {
        val hex64 = Regex("^[0-9a-f]{64}$")
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"), limit = 2)
            if (parts.size == 2) {
                val hash = parts[0].lowercase()
                val name = parts[1].trim().removePrefix("*").substringAfterLast('/')
                if (name == fileName && hex64.matches(hash)) {
                    return hash
                }
            }
        }
        return null
    }

    suspend fun checkLatestRelease(currentVersion: String): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            val body = httpGetText(LATEST_RELEASE_API)
            val release = parseReleaseJson(body)
                ?: throw IOException("未找到可用的已签名 Release 安装包")
            if (compareVersions(release.versionName, currentVersion) > 0) {
                UpdateCheckResult.UpdateAvailable(release)
            } else {
                UpdateCheckResult.UpToDate(currentVersion, release.tagName)
            }
        }

    suspend fun downloadAndVerifyApk(
        release: ReleaseInfo,
        cacheDir: File,
        onProgress: (Float) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val updatesDir = File(cacheDir, "updates").apply { mkdirs() }
        updatesDir.listFiles()?.forEach { old ->
            if (old.name != release.apkName) old.delete()
        }

        val targetFile = File(updatesDir, release.apkName)
        val tmpFile = File(updatesDir, "${release.apkName}.part")
        tmpFile.delete()

        val expectedSha = release.sha256SumsUrl?.let { sumsUrl ->
            val sumsText = httpGetText(sumsUrl)
            parseSha256Sums(sumsText, release.apkName)
                ?: throw IOException("SHA256SUMS 中缺少 ${release.apkName} 的校验值")
        }

        val conn = openConnection(release.apkUrl)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("下载 APK 失败 (HTTP $code)")
            }
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSize
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            val buf = ByteArray(16 * 1024)

            conn.inputStream.use { inp ->
                FileOutputStream(tmpFile).use { out ->
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        downloaded += n
                        if (total > 0L) {
                            onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }

            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha != null && actualSha != expectedSha) {
                tmpFile.delete()
                throw IOException("APK SHA-256 校验失败，已中止安装")
            }

            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            onProgress(1f)
            targetFile
        } finally {
            conn.disconnect()
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun httpGetText(urlStr: String): String {
        val conn = openConnection(urlStr)
        return try {
            val code = conn.responseCode
            if (code == 404) {
                throw IOException("尚无已发布的 Release 版本")
            }
            if (code !in 200..299) {
                throw IOException("请求 GitHub 失败 (HTTP $code)")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnection(urlStr: String): HttpURLConnection {
        var current = urlStr
        repeat(5) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "cooloo-android")
            }
            val code = conn.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("重定向缺少 Location")
                current = loc
            } else {
                return conn
            }
        }
        throw IOException("重定向次数过多")
    }
}
