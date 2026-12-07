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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Response
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext

private const val DOWNLOAD_LANES = 6
private const val PARALLEL_MIN_BYTES = 3L * 1024 * 1024
private const val DOWNLOAD_BUFFER = 64 * 1024
private const val TRANSFER_SAMPLE_BYTES = 256 * 1024
private const val SLOW_SAMPLE_NANOS = 1_350_000_000L
private val partialName = Regex("[0-9]+-[a-f0-9]{64}\\.(?:(?:single|[0-5])\\.part|combining)")
private val updateDownloadLock = Mutex()
private val updateTransferHttp = UpdateHttp(forDownload = true)
private class NoRangeSupport : IOException()

internal class UpdateDownload(private val directory: File, private val http: UpdateHttp = updateTransferHttp) {
    suspend fun download(info: UpdateInfo, progress: (Long) -> Unit): File = updateDownloadLock.withLock {
        withContext(Dispatchers.IO) { downloadLocked(info, progress) }
    }

    private suspend fun downloadLocked(info: UpdateInfo, progress: (Long) -> Unit): File {
        if (!directory.isDirectory && !directory.mkdirs()) throw UpdateException(UpdateProblem.STORAGE)
        val key = "${info.versionCode}-${info.sha256}"
        val result = File(directory, "$key.apk")
        if (result.isFile && matchesUpdateFile(result, info.apkSizeBytes, info.sha256)) {
            progress(info.apkSizeBytes)
            return result
        }
        if (result.exists() && !result.delete()) throw UpdateException(UpdateProblem.STORAGE)
        if (info.apkSizeBytes !in 1..MAX_APK_BYTES) throw UpdateException(UpdateProblem.STORAGE)
        val single = File(directory, "$key.single.part")
        val pieces = updateDownloadRanges(info.apkSizeBytes).mapIndexed { index, range ->
            DownloadPiece(range, File(directory, "$key.$index.part")).also { it.discardInvalid() }
        }
        val combined = File(directory, "$key.combining")
        combined.delete()
        discardOtherPartialDownloads(key)
        val singlePiece = DownloadPiece(0L until info.apkSizeBytes, single).also { it.discardInvalid() }
        val remainingParallel = info.apkSizeBytes - pieces.sumOf { it.file.length() }
        val supportsParallel = single.length() == 0L && info.apkSizeBytes >= PARALLEL_MIN_BYTES &&
            directory.usableSpace >= remainingParallel + info.apkSizeBytes
        try {
            val partial = when {
                !supportsParallel -> {
                    pieces.forEach { it.file.delete() }
                    downloadSingle(info, singlePiece, progress)
                    single
                }
                remainingParallel < info.apkSizeBytes ->
                    downloadWithParallelFallback(info, pieces, singlePiece, combined, progress)
                downloadSingle(info, singlePiece, progress, sampleSpeed = true) -> single
                else -> {
                    if (!single.renameTo(pieces.first().file)) throw UpdateException(UpdateProblem.STORAGE)
                    downloadWithParallelFallback(info, pieces, singlePiece, combined, progress)
                }
            }
            if (!matchesUpdateFile(partial, info.apkSizeBytes, info.sha256)) throw UpdateException(UpdateProblem.CHECKSUM)
            currentCoroutineContext().ensureActive()
            if (!partial.renameTo(result)) throw UpdateException(UpdateProblem.STORAGE)
            pieces.forEach { it.file.delete() }
            single.delete()
            return result
        } catch (failure: UpdateException) {
            if (failure.problem == UpdateProblem.CHECKSUM) {
                pieces.forEach { it.file.delete() }
                single.delete()
            }
            throw failure
        } finally {
            combined.delete()
        }
    }

    private suspend fun downloadWithParallelFallback(
        info: UpdateInfo,
        pieces: List<DownloadPiece>,
        single: DownloadPiece,
        combined: File,
        progress: (Long) -> Unit,
    ): File = try {
        downloadParallel(info, pieces, single, combined, progress)
    } catch (failure: IOException) {
        currentCoroutineContext().ensureActive()
        if (failure is UpdateException && failure.problem !in setOf(UpdateProblem.NETWORK, UpdateProblem.DOWNLOAD)) throw failure
        // Keep the contiguous prefix for a sequential retry when the CDN rejects or stalls ranged transfers.
        keepPrefix(pieces, single.file)
        downloadSingle(info, single, progress)
        single.file
    }

    private suspend fun keepPrefix(pieces: List<DownloadPiece>, target: File) {
        val first = pieces.first()
        if (first.file.length() > 0 && !first.file.renameTo(target)) throw UpdateException(UpdateProblem.STORAGE)
        val context = currentCoroutineContext()
        if (target.length() == first.size) storageAction {
            FileOutputStream(target, true).buffered().use { output ->
                val buffer = ByteArray(DOWNLOAD_BUFFER)
                for (piece in pieces.drop(1)) {
                    if (!piece.file.exists()) break
                    piece.file.inputStream().use { input ->
                        while (true) {
                            context.ensureActive()
                            val count = input.read(buffer)
                            if (count == -1) break
                            output.write(buffer, 0, count)
                        }
                    }
                    if (piece.file.length() != piece.size) break
                }
            }
        }
        pieces.forEach { it.file.delete() }
    }

    private suspend fun downloadParallel(
        info: UpdateInfo,
        pieces: List<DownloadPiece>,
        single: DownloadPiece,
        combined: File,
        progress: (Long) -> Unit,
    ): File {
        val initial = pieces.sumOf { it.file.length() }
        progress(initial)
        if (initial < info.apkSizeBytes) {
            // Follow the stable Release URL once. Signed CDN URLs are only reused within this attempt.
            val source = retryNetwork {
                http.get(info.downloadUrl, UpdateProblem.DOWNLOAD, 0L..0L) { response, context ->
                    when (response.code) {
                        206 -> {
                            requireRange(response, 0L..0L, info.apkSizeBytes)
                            URI(response.request.url.toString())
                        }
                        200 -> {
                            pieces.forEach { it.file.delete() }
                            writeResponse(response, context, single, info.apkSizeBytes, 0L, progress)
                            null
                        }
                        416 -> throw NoRangeSupport()
                        else -> throwResponse(response)
                    }
                }
            } ?: return single.file
            val progressLock = Any()
            var received = initial
            coroutineScope {
                pieces.forEach { piece ->
                    launch {
                        retryNetwork { attempt ->
                            val offset = piece.file.length()
                            if (offset == piece.size) return@retryNetwork
                            val range = (piece.range.first + offset)..piece.range.last
                            val url = if (attempt == 0) source else info.downloadUrl
                            http.get(url, UpdateProblem.DOWNLOAD, range) { response, context ->
                                if (response.code == 200 || response.code == 416) throw NoRangeSupport()
                                if (response.code in setOf(403, 404, 410) && url != info.downloadUrl) {
                                    throw IOException("Refresh expired download address")
                                }
                                if (response.code != 206) throwResponse(response)
                                requireRange(response, range, info.apkSizeBytes)
                                var last = offset
                                writeResponse(response, context, piece, piece.size, offset, progress = { written ->
                                    synchronized(progressLock) {
                                        received += written - last
                                        last = written
                                        progress(received)
                                    }
                                })
                            }
                        }
                    }
                }
            }
        }
        val context = currentCoroutineContext()
        try {
            combined.outputStream().buffered().use { output ->
                val buffer = ByteArray(DOWNLOAD_BUFFER)
                for (piece in pieces) {
                    piece.file.inputStream().use { input ->
                        while (true) {
                            context.ensureActive()
                            val count = input.read(buffer)
                            if (count == -1) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
        } catch (_: IOException) {
            throw UpdateException(UpdateProblem.STORAGE)
        }
        return combined
    }

    private suspend fun downloadSingle(
        info: UpdateInfo,
        piece: DownloadPiece,
        progress: (Long) -> Unit,
        sampleSpeed: Boolean = false,
    ): Boolean {
        progress(piece.file.length())
        var allowsRange = true
        return retryNetwork {
            val offset = piece.file.length()
            if (offset == piece.size) return@retryNetwork true
            if (directory.usableSpace < piece.size - offset) throw UpdateException(UpdateProblem.STORAGE)
            val range = (offset until piece.size).takeIf { allowsRange && (offset > 0L || sampleSpeed) }
            http.get(info.downloadUrl, UpdateProblem.DOWNLOAD, range) { response, context ->
                when (response.code) {
                    206 -> {
                        if (range == null) throw UpdateException(UpdateProblem.DOWNLOAD)
                        requireRange(response, range, info.apkSizeBytes)
                        writeResponse(response, context, piece, piece.size, offset, progress, sampleSpeed && offset == 0L)
                    }
                    200 -> writeResponse(response, context, piece, piece.size, 0L, progress)
                    416 -> {
                        if (range == null) throw UpdateException(UpdateProblem.DOWNLOAD)
                        allowsRange = false
                        throw IOException("Restart unsupported resume")
                    }
                    else -> throwResponse(response)
                }
            }
        }
    }

    private fun discardOtherPartialDownloads(key: String) {
        directory.listFiles()?.filter {
            it.name.matches(partialName) &&
                !it.name.startsWith("$key.")
        }?.forEach { it.delete() }
    }
}

private data class DownloadPiece(val range: LongRange, val file: File) {
    val size: Long get() = range.last - range.first + 1

    fun discardInvalid() {
        if (file.length() > size && !file.delete()) throw UpdateException(UpdateProblem.STORAGE)
    }
}

internal fun updateDownloadRanges(size: Long): List<LongRange> {
    val lanes = minOf(size, DOWNLOAD_LANES.toLong()).toInt()
    return (0 until lanes).map { index ->
        (size * index / lanes) until (size * (index + 1L) / lanes)
    }
}

private fun requireRange(response: Response, range: LongRange, total: Long) {
    if (response.header("Content-Range") != "bytes ${range.first}-${range.last}/$total") {
        throw UpdateException(UpdateProblem.CHECKSUM)
    }
}

private fun writeResponse(
    response: Response,
    context: CoroutineContext,
    piece: DownloadPiece,
    limit: Long,
    offset: Long,
    progress: (Long) -> Unit,
    sampleSpeed: Boolean = false,
): Boolean {
    val body = response.body ?: throw UpdateException(UpdateProblem.DOWNLOAD)
    val length = body.contentLength()
    if ((length >= 0L && length != limit - offset) ||
        response.header("Content-Encoding")?.equals("identity", ignoreCase = true) == false
    ) throw UpdateException(UpdateProblem.CHECKSUM)
    val stream = body.byteStream()
    val output = storageAction { RandomAccessFile(piece.file, "rw") }
    output.use {
        storageAction {
            if (offset == 0L) output.setLength(0L)
            output.seek(offset)
        }
        var received = offset
        var sampling = sampleSpeed
        val started = System.nanoTime()
        if (offset == 0L) progress(0L)
        val buffer = ByteArray(DOWNLOAD_BUFFER)
        while (received < limit) {
            context.ensureActive()
            val count = stream.read(buffer, 0, minOf(buffer.size.toLong(), limit - received).toInt())
            if (count == -1) throw EOFException("Incomplete update body")
            storageAction { output.write(buffer, 0, count) }
            received += count
            progress(received)
            if (sampling && received >= TRANSFER_SAMPLE_BYTES) {
                if (System.nanoTime() - started >= SLOW_SAMPLE_NANOS) return false
                sampling = false
            }
        }
        if (stream.read() != -1) throw UpdateException(UpdateProblem.CHECKSUM)
    }
    return true
}

private inline fun <T> storageAction(action: () -> T): T = try {
    action()
} catch (_: IOException) {
    throw UpdateException(UpdateProblem.STORAGE)
}

private fun throwResponse(response: Response): Nothing = when (response.code) {
    404, 410 -> throw UpdateException(UpdateProblem.APK_MISSING)
    408, 429, in 500..599 -> throw IOException("Temporary download response")
    else -> throw UpdateException(UpdateProblem.DOWNLOAD)
}

private suspend fun <T> retryNetwork(block: suspend (Int) -> T): T {
    repeat(3) { attempt ->
        try {
            return block(attempt)
        } catch (failure: IOException) {
            currentCoroutineContext().ensureActive()
            if (failure is UpdateException || failure is NoRangeSupport || attempt == 2) throw failure
            delay(300L * (attempt + 1))
        }
    }
    error("Retry loop exhausted")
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
