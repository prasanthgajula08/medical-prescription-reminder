package com.rxpulse.app

import com.rxpulse.app.update.GitHubAppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAppUpdaterTest {

    @Test
    fun semverComparisonWorksAcrossMajorMinorPatch() {
        assertTrue(GitHubAppUpdater.isNewerVersion("1.0.1", "1.0.0"))
        assertTrue(GitHubAppUpdater.isNewerVersion("v1.2.0", "1.1.9"))
        assertTrue(GitHubAppUpdater.isNewerVersion("2.0.0", "1.9.9"))
        assertFalse(GitHubAppUpdater.isNewerVersion("1.0.0", "1.0.0"))
        assertFalse(GitHubAppUpdater.isNewerVersion("1.0.0", "1.0.1"))
    }

    @Test
    fun parsesReleaseJsonWithApkAsset() {
        val updater = GitHubAppUpdater()
        val payload = """
            {
              "tag_name": "v1.1.0",
              "draft": false,
              "body": "Improved handwritten Rx extraction",
              "assets": [
                {
                  "name": "RxPulse.apk",
                  "size": 7340032,
                  "browser_download_url": "https://github.com/prasanthgajula08/medical-prescription-reminder/releases/download/v1.1.0/RxPulse.apk"
                }
              ]
            }
        """.trimIndent()

        val info = updater.parseLatestReleaseJson(payload, "1.0.0")
        assertNotNull(info)
        assertEquals("v1.1.0", info?.tagName)
        assertEquals("1.1.0", info?.versionName)
        assertEquals("Improved handwritten Rx extraction", info?.releaseNotes)
        assertEquals(7340032L, info?.assetSizeBytes)
    }

    @Test
    fun ignoresDraftOrSameVersionRelease() {
        val updater = GitHubAppUpdater()
        val sameVersion = """
            {
              "tag_name": "v1.0.0",
              "draft": false,
              "assets": [{"name": "RxPulse.apk", "browser_download_url": "https://example.com/RxPulse.apk"}]
            }
        """.trimIndent()
        val draftRelease = """
            {
              "tag_name": "v2.0.0",
              "draft": true,
              "assets": [{"name": "RxPulse.apk", "browser_download_url": "https://example.com/RxPulse.apk"}]
            }
        """.trimIndent()

        assertNull(updater.parseLatestReleaseJson(sameVersion, "1.0.0"))
        assertNull(updater.parseLatestReleaseJson(draftRelease, "1.0.0"))
    }
}
