package com.smartledger.prototype.update

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Files
import java.security.MessageDigest

class UpdateRepositoryTest {
    private val repo = "example/Yuukachan"
    private val url = "https://github.com/$repo/releases/tag/v1.10.0"
    private val file = "Yuukachan-1.10.0.apk"
    private val actualAsset = "https://github.com/$repo/releases/download/v1.10.0/$file"

    private fun github(
        assetUrl: String = actualAsset,
        assetSize: Long = 481,
        prerelease: Boolean = false,
        draft: Boolean = false,
    ): JSONObject = JSONObject().apply {
        put("tag_name", "v1.10.0")
        put("html_url", url)
        put("published_at", "2026-12-04T14:00:00Z")
        put("prerelease", prerelease)
        put("draft", draft)
        put("assets", JSONArray().put(JSONObject().apply {
            put("name", file)
            put("state", "uploaded")
            put("size", assetSize)
            put("browser_download_url", assetUrl)
        }))
    }

    private fun metadata() = JSONObject().apply {
        put("versionName", "1.10.0")
        put("versionCode", 48)
        put("apkFileName", file)
        put("apkSizeBytes", 481)
        put("sha256", "a".repeat(64))
        put("releaseNotes", "通过回归\n更新说明")
        put("publishedAt", "2026-12-04T13:58:00Z")
        put("releaseUrl", url)
    }

    @Test
    fun compareByIntegerCodeAndUseActualBrowserUrl() {
        val info = StableRelease.parse(github(), repo).updateInfo(metadata())
        assertEquals("1.10.0", info.versionName)
        assertEquals(actualAsset, info.downloadUrl.toString())
        assertEquals("2026-12-04T14:00:00Z", info.publishedAt.toString())
        assertEquals(UpdateCheck.Available(info), info.compareToInstalled(47))
        assertEquals(UpdateCheck.Current, info.compareToInstalled(48))
        assertEquals(UpdateCheck.Current, info.compareToInstalled(100))
    }

    @Test
    fun addedMetadataUrlDoesNotReplaceTheTrustedReleaseAsset() {
        val release = StableRelease.parse(github(), repo)
        assertEquals(actualAsset, release.updateInfo(metadata().put("browser_download_url", actualAsset)).downloadUrl.toString())
        val conflictingMetadata = metadata().put("browser_download_url", "https://example.com/fake.apk")
        assertEquals(actualAsset, release.updateInfo(conflictingMetadata).downloadUrl.toString())
    }

    @Test
    fun rejectDraftAndPrerelease() {
        for (release in listOf(github(draft = true), github(prerelease = true))) {
            val failure = assertThrows(UpdateException::class.java) { StableRelease.parse(release, repo) }
            assertEquals(UpdateProblem.RELEASE, failure.problem)
        }
    }

    @Test
    fun rejectTagMismatchInvalidSizeAndTextVersionCode() {
        val release = StableRelease.parse(github(), repo)
        for (invalid in listOf(
            metadata().put("versionName", "1.9.0"),
            metadata().put("versionCode", "48"),
            metadata().put("sha256", "bad"),
            metadata().put("apkSizeBytes", 480),
            metadata().put("apkSizeBytes", MAX_APK_BYTES + 1),
            metadata().put("releaseUrl", "https://example.com/fake"),
        )) {
            val failure = assertThrows(UpdateException::class.java) { release.updateInfo(invalid) }
            assertEquals(UpdateProblem.RELEASE, failure.problem)
        }
    }

    @Test
    fun missingOrSubstitutedApkUrlIsNotCurrent() {
        for (invalid in listOf("", "https://example.com/$file", "https://github.com/example/Other/releases/download/v1.10.0/$file")) {
            val release = StableRelease.parse(github(invalid), repo)
            assertEquals(
                UpdateProblem.APK_MISSING,
                assertThrows(UpdateException::class.java) { release.updateInfo(metadata()) }.problem,
            )
        }
    }

    @Test
    fun sha256DetectsSameLengthCorruptionAndPartialFiles() = runBlocking {
        val temp = Files.createTempFile("yuukachan-update", ".apk").toFile()
        try {
            val bytes = byteArrayOf(1, 2, 3, 4)
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                "%02x".format(it.toInt() and 255)
            }
            temp.writeBytes(bytes)
            assertTrue(matchesUpdateFile(temp, 4, digest))
            temp.writeBytes(byteArrayOf(1, 2, 3, 5))
            assertFalse(matchesUpdateFile(temp, 4, digest))
            temp.writeBytes(byteArrayOf(1, 2))
            assertFalse(matchesUpdateFile(temp, 4, digest))
        } finally {
            temp.delete()
        }
        Unit
    }
}
