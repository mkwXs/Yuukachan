package com.smartledger.prototype.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.time.format.DateTimeParseException

internal enum class UpdateProblem(val message: String) {
    NETWORK("网络不可用或请求超时，请重试。"),
    API("GitHub Release 请求失败，请稍后重试。"),
    RELEASE("正式版发布信息不完整或格式异常。"),
    APK_MISSING("Release 中没有可下载的 APK。"),
    DOWNLOAD("APK 下载失败，请重试。"),
    STORAGE("无法保存 APK，请检查可用存储空间。"),
    CHECKSUM("更新文件校验失败，请重新下载。"),
    SIGNATURE("APK 签名与当前安装版本不兼容，无法覆盖升级。"),
    PACKAGE("APK 包名或版本与发布信息不一致。"),
    INSTALLER("无法启动系统安装程序。"),
}

internal class UpdateException(val problem: UpdateProblem) : IOException(problem.message)

internal data class UpdateInfo(
    val versionName: String,
    val versionCode: Int,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val sha256: String,
    val releaseNotes: String,
    val publishedAt: Instant,
    val releaseUrl: URI,
    val downloadUrl: URI,
)

internal sealed interface UpdateCheck {
    data object Current : UpdateCheck
    data class Available(val info: UpdateInfo) : UpdateCheck
    data class Failed(val problem: UpdateProblem) : UpdateCheck
}

internal fun UpdateInfo.compareToInstalled(installedCode: Int): UpdateCheck =
    if (versionCode > installedCode) UpdateCheck.Available(this) else UpdateCheck.Current

internal const val MAX_APK_BYTES = 512L * 1024 * 1024
private const val MAX_RELEASE_BYTES = 2 * 1024 * 1024
private const val MAX_METADATA_BYTES = 64 * 1024
private val stableTag = Regex("v(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)")
private val repoName = Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")
private val apkName = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,110}\\.apk")
private val sha256Pattern = Regex("[a-fA-F0-9]{64}")

internal class UpdateRepository(private val repository: String) {
    suspend fun check(installedCode: Int): UpdateCheck = withContext(Dispatchers.IO) {
        try {
            if (!repository.matches(repoName)) throw UpdateException(UpdateProblem.RELEASE)
            val api = URI("https://api.github.com/repos/$repository/releases/latest")
            val response = readJson(api, MAX_RELEASE_BYTES, UpdateProblem.API, acceptJson = true)
            val release = StableRelease.parse(response, repository)
            val metadata = release.asset("update.json") ?: throw UpdateException(UpdateProblem.RELEASE)
            if (metadata.size !in 1L..MAX_METADATA_BYTES.toLong()) throw UpdateException(UpdateProblem.RELEASE)
            val info = release.updateInfo(
                readJson(metadata.url, MAX_METADATA_BYTES, UpdateProblem.RELEASE),
            )
            info.compareToInstalled(installedCode)
        } catch (failure: UpdateException) {
            UpdateCheck.Failed(failure.problem)
        } catch (_: IOException) {
            UpdateCheck.Failed(UpdateProblem.NETWORK)
        }
    }
}

internal data class ReleaseAsset(val url: URI, val size: Long)

internal class StableRelease private constructor(
    private val repository: String,
    private val tag: String,
    private val url: URI,
    private val publishedAt: Instant,
    private val assets: JSONArray,
) {
    fun asset(name: String): ReleaseAsset? {
        val matches = (0 until assets.length()).mapNotNull(assets::optJSONObject)
            .filter { it.optString("name") == name }
        val match = matches.singleOrNull() ?: return null
        if (match.optString("state") != "uploaded") return null
        val uri = parseGitHubUrl(match.optString("browser_download_url")) ?: return null
        if (!uri.path.equals("/$repository/releases/download/$tag/$name", ignoreCase = false) ||
            uri.rawQuery != null
        ) return null
        val size = (match.opt("size") as? Number)?.toString()?.toLongOrNull() ?: return null
        return ReleaseAsset(uri, size)
    }

    fun updateInfo(metadata: JSONObject): UpdateInfo {
        val name = metadata.optString("versionName")
        val code = (metadata.opt("versionCode") as? Number)?.toString()?.toIntOrNull() ?: invalidRelease()
        val file = metadata.optString("apkFileName")
        val size = (metadata.opt("apkSizeBytes") as? Number)?.toString()?.toLongOrNull() ?: invalidRelease()
        val checksum = metadata.optString("sha256")
        val notes = metadata.opt("releaseNotes") as? String ?: invalidRelease()
        val metadataTime = parseTime(metadata.optString("publishedAt"))
        if ("v$name" != tag || code <= 0 || !file.matches(apkName) || !checksum.matches(sha256Pattern) ||
            size !in 1L..MAX_APK_BYTES || parseGitHubUrl(metadata.optString("releaseUrl")) != url ||
            metadataTime == null || notes.length > 16_000
        ) invalidRelease()
        val apk = asset(file) ?: throw UpdateException(UpdateProblem.APK_MISSING)
        if (apk.size != size) invalidRelease()
        return UpdateInfo(name, code, file, size, checksum.lowercase(), notes, publishedAt, url, apk.url)
    }

    companion object {
        fun parse(json: JSONObject, repository: String): StableRelease {
            val tag = json.optString("tag_name")
            if (!repository.matches(repoName) || !tag.matches(stableTag) ||
                json.opt("draft") != false || json.opt("prerelease") != false
            ) invalidRelease()
            val url = parseGitHubUrl(json.optString("html_url")) ?: invalidRelease()
            if (url.path != "/$repository/releases/tag/$tag" || url.rawQuery != null) invalidRelease()
            val publishedAt = parseTime(json.optString("published_at")) ?: invalidRelease()
            val assets = json.optJSONArray("assets") ?: invalidRelease()
            return StableRelease(repository, tag, url, publishedAt, assets)
        }
    }
}

private fun invalidRelease(): Nothing = throw UpdateException(UpdateProblem.RELEASE)

private fun parseTime(value: String): Instant? = try {
    Instant.parse(value)
} catch (_: DateTimeParseException) {
    null
}

private fun parseGitHubUrl(value: String): URI? = try {
    URI(value).takeIf { it.host == "github.com" && it.isAllowedUpdateUrl() }
} catch (_: IllegalArgumentException) {
    null
} catch (_: java.net.URISyntaxException) {
    null
}

private fun URI.isAllowedUpdateUrl(): Boolean = scheme == "https" && port in setOf(-1, 443) &&
    rawUserInfo == null && rawFragment == null && host in setOf(
        "api.github.com", "github.com", "release-assets.githubusercontent.com",
        "objects.githubusercontent.com", "github-releases.githubusercontent.com",
    )

private suspend fun readJson(
    url: URI,
    limit: Int,
    problem: UpdateProblem,
    acceptJson: Boolean = false,
): JSONObject = withGitHubResponse(url, problem, acceptJson) { _, stream ->
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = stream.read(buffer)
        if (count == -1) break
        if (bytes.size() + count > limit) invalidRelease()
        bytes.write(buffer, 0, count)
    }
    try {
        JSONObject(bytes.toString(Charsets.UTF_8.name()))
    } catch (_: JSONException) {
        invalidRelease()
    }
}

internal suspend fun <T> withGitHubResponse(
    url: URI,
    problem: UpdateProblem,
    acceptJson: Boolean = false,
    consume: suspend (HttpURLConnection, InputStream) -> T,
): T {
    var target = url
    repeat(6) {
        currentCoroutineContext().ensureActive()
        if (!target.isAllowedUpdateUrl()) throw UpdateException(problem)
        val connection = target.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "Yuukachan-Android")
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (acceptJson && target.host == "api.github.com") {
                connection.setRequestProperty("Accept", "application/vnd.github+json")
            }
            when (connection.responseCode) {
                200 -> return connection.inputStream.use { consume(connection, it) }
                301, 302, 303, 307, 308 -> {
                    val next = connection.getHeaderField("Location") ?: throw UpdateException(problem)
                    target = try { target.resolve(next) } catch (_: IllegalArgumentException) {
                        throw UpdateException(problem)
                    }
                }
                404, 410 -> throw UpdateException(if (problem == UpdateProblem.DOWNLOAD) UpdateProblem.APK_MISSING else problem)
                else -> throw UpdateException(problem)
            }
        } finally {
            connection.disconnect()
        }
    }
    throw UpdateException(problem)
}
