package app.cooloo.android

import app.cooloo.android.updater.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test
    fun `compares semantic versions with optional v prefix and debug suffix`() {
        assertTrue(AppUpdater.compareVersions("0.2.0", "0.1.0") > 0)
        assertTrue(AppUpdater.compareVersions("v0.1.1", "0.1.0-debug") > 0)
        assertEquals(0, AppUpdater.compareVersions("v0.1.0", "0.1.0-debug"))
        assertTrue(AppUpdater.compareVersions("0.1.0", "0.1.1") < 0)
        assertTrue(AppUpdater.compareVersions("0.10.0", "0.2.0") > 0)
    }

    @Test
    fun `parses release json selecting signed apk and sha256sums`() {
        val json = """
            {
              "tag_name": "v0.2.0",
              "body": "Bug fixes",
              "html_url": "https://github.com/cooloo-app/android/releases/tag/v0.2.0",
              "draft": false,
              "assets": [
                {
                  "name": "cooloo-android-v0.2.0-unsigned.apk",
                  "browser_download_url": "https://example.com/unsigned.apk",
                  "size": 100
                },
                {
                  "name": "cooloo-android-v0.2.0.apk",
                  "browser_download_url": "https://example.com/signed.apk",
                  "size": 12345
                },
                {
                  "name": "SHA256SUMS",
                  "browser_download_url": "https://example.com/SHA256SUMS",
                  "size": 128
                }
              ]
            }
        """.trimIndent()
        val info = AppUpdater.parseReleaseJson(json)
        assertNotNull(info)
        assertEquals("v0.2.0", info!!.tagName)
        assertEquals("0.2.0", info.versionName)
        assertEquals("cooloo-android-v0.2.0.apk", info.apkName)
        assertEquals("https://example.com/signed.apk", info.apkUrl)
        assertEquals("https://example.com/SHA256SUMS", info.sha256SumsUrl)
    }

    @Test
    fun `parses SHA256SUMS for matching apk filename`() {
        val hash = "a".repeat(64)
        val sums = """
            ${"b".repeat(64)}  other.apk
            $hash  cooloo-android-v0.2.0.apk
        """.trimIndent()
        assertEquals(hash, AppUpdater.parseSha256Sums(sums, "cooloo-android-v0.2.0.apk"))
        assertNull(AppUpdater.parseSha256Sums(sums, "missing.apk"))
    }
}
