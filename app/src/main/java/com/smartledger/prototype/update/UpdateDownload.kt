package com.smartledger.prototype.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal class UpdateDownload(private val context: Context) {
    suspend fun download(info: UpdateInfo, progress: (Long) -> Unit): File = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "updates")
        if (!directory.isDirectory && !directory.mkdirs()) throw UpdateException(UpdateProblem.STORAGE)
        val result = File(directory, "${info.versionCode}-${info.sha256}.apk")
        if (result.isFile && matchesUpdateFile(result, info.apkSizeBytes, info.sha256)) {
            progress(info.apkSizeBytes)
            return@withContext result
        }
        if (result.exists() && !result.delete()) throw UpdateException(UpdateProblem.STORAGE)
        if (info.apkSizeBytes !in 1..MAX_APK_BYTES || directory.usableSpace < info.apkSizeBytes) {
            throw UpdateException(UpdateProblem.STORAGE)
        }
        val partial = try {
            File.createTempFile("update-", ".part", directory)
        } catch (_: IOException) {
            throw UpdateException(UpdateProblem.STORAGE)
        }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            withGitHubResponse(info.downloadUrl, UpdateProblem.DOWNLOAD) { connection, stream ->
                val length = connection.contentLengthLong
                if (length >= 0 && length != info.apkSizeBytes) throw UpdateException(UpdateProblem.CHECKSUM)
                partial.outputStream().buffered().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var received = 0L
                    var lastReport = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = stream.read(buffer)
                        if (count == -1) break
                        received += count
                        if (received > info.apkSizeBytes) throw UpdateException(UpdateProblem.CHECKSUM)
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        if (received - lastReport >= 128 * 1024 || received == info.apkSizeBytes) {
                            lastReport = received
                            progress(received)
                        }
                    }
                    if (received != info.apkSizeBytes) throw UpdateException(UpdateProblem.DOWNLOAD)
                }
            }
            if (digest.digest().hex() != info.sha256) throw UpdateException(UpdateProblem.CHECKSUM)
            currentCoroutineContext().ensureActive()
            if (!partial.renameTo(result)) throw UpdateException(UpdateProblem.STORAGE)
            result
        } finally {
            partial.delete()
        }
    }
}

internal suspend fun matchesUpdateFile(file: File, length: Long, expectedSha256: String): Boolean {
    if (file.length() != length) return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { stream ->
        val buffer = ByteArray(32 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = stream.read(buffer)
            if (count == -1) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().hex() == expectedSha256
}

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }

internal class UpdateInstaller(private val context: Context) {
    suspend fun verify(file: File, update: UpdateInfo) = withContext(Dispatchers.IO) {
        val manager = context.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        @Suppress("DEPRECATION")
        val archive = manager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw UpdateException(UpdateProblem.PACKAGE)
        @Suppress("DEPRECATION")
        val installed = manager.getPackageInfo(context.packageName, flags)
        if (archive.packageName != context.packageName || archive.versionName != update.versionName ||
            archive.updateVersionCode() != update.versionCode.toLong() ||
            archive.updateVersionCode() <= installed.updateVersionCode()
        ) throw UpdateException(UpdateProblem.PACKAGE)
        val installedSigners = installed.signerDigests()
        if (installedSigners.isEmpty() || archive.signerDigests() != installedSigners) {
            throw UpdateException(UpdateProblem.SIGNATURE)
        }
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun permissionSettings(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null))

    @Suppress("DEPRECATION")
    fun systemInstaller(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        return Intent(Intent.ACTION_INSTALL_PACKAGE, uri).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("APK", uri)
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
        }
    }
}

@Suppress("DEPRECATION")
private fun PackageInfo.updateVersionCode(): Long =
    if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

@Suppress("DEPRECATION")
private fun PackageInfo.signerDigests(): Set<String> {
    val signers = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    return signers.orEmpty().map {
        MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).hex()
    }.toSet()
}
