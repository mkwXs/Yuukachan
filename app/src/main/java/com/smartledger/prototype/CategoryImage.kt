package com.smartledger.prototype

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.util.Base64
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val CATEGORY_IMAGE_PREFIX = "image:png:"
private const val ICON_SIDE = 96
private const val MAX_ICON_BYTES = 48 * 1024
private const val MAX_DECODED_SIDE = 256
private const val MAX_SOURCE_SIDE = 24_000
private const val MAX_SOURCE_PIXELS = 64_000_000L

internal class CategoryImageException(message: String) : IllegalArgumentException(message)

internal fun isCustomCategoryIcon(icon: String): Boolean = icon.startsWith(CATEGORY_IMAGE_PREFIX)

internal suspend fun importCategoryImage(resolver: ContentResolver, uri: Uri): String = withContext(Dispatchers.IO) {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
        throw CategoryImageException("无法打开此图片，请重新选择。")
    }
    val source = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        decodeModern(resolver, uri)
    } else {
        decodeLegacy(resolver, uri)
    }
    try {
        val thumbnail = Bitmap.createBitmap(ICON_SIDE, ICON_SIDE, Bitmap.Config.ARGB_8888)
        try {
            val side = minOf(source.width, source.height)
            val left = (source.width - side) / 2
            val top = (source.height - side) / 2
            Canvas(thumbnail).drawBitmap(
                source,
                Rect(left, top, left + side, top + side),
                Rect(0, 0, ICON_SIDE, ICON_SIDE),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            val output = ByteArrayOutputStream()
            if (!thumbnail.compress(Bitmap.CompressFormat.PNG, 100, output) || output.size() > MAX_ICON_BYTES) {
                throw CategoryImageException("无法生成图片图标，请换一张图片。")
            }
            CATEGORY_IMAGE_PREFIX + Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
        } finally {
            thumbnail.recycle()
        }
    } finally {
        source.recycle()
    }
}

internal fun decodeCategoryImage(icon: String): Bitmap? {
    if (!isCustomCategoryIcon(icon) || icon.length > CATEGORY_IMAGE_PREFIX.length + MAX_ICON_BYTES / 3 * 4) {
        return null
    }
    val bytes = try {
        Base64.decode(icon.substring(CATEGORY_IMAGE_PREFIX.length), Base64.NO_WRAP)
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (bytes.isEmpty() || bytes.size > MAX_ICON_BYTES) return null
    val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, dimensions)
    if (dimensions.outWidth != ICON_SIDE || dimensions.outHeight != ICON_SIDE || dimensions.outMimeType != "image/png") {
        return null
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}

@RequiresApi(Build.VERSION_CODES.P)
private fun decodeModern(resolver: ContentResolver, uri: Uri): Bitmap {
    val source = ImageDecoder.createSource(resolver, uri)
    return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val width = info.size.width
        val height = info.size.height
        validateSourceSize(width, height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val scale = minOf(1f, MAX_DECODED_SIDE.toFloat() / maxOf(width, height))
        decoder.setTargetSize(
            (width * scale).roundToInt().coerceAtLeast(1),
            (height * scale).roundToInt().coerceAtLeast(1),
        )
    }
}

private fun decodeLegacy(resolver: ContentResolver, uri: Uri): Bitmap {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    validateSourceSize(options.outWidth, options.outHeight)
    options.inJustDecodeBounds = false
    val longerSide = maxOf(options.outWidth, options.outHeight)
    var sample = 1
    while (longerSide / sample > MAX_DECODED_SIDE) sample *= 2
    options.inSampleSize = sample
    return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: throw CategoryImageException("无法读取此图片，请重新选择。")
}

private fun validateSourceSize(width: Int, height: Int) {
    if (width <= 0 || height <= 0) throw CategoryImageException("无法读取此图片，请重新选择。")
    if (width > MAX_SOURCE_SIDE || height > MAX_SOURCE_SIDE || width.toLong() * height > MAX_SOURCE_PIXELS) {
        throw CategoryImageException("图片尺寸过大，请选择较小的图片。")
    }
}

