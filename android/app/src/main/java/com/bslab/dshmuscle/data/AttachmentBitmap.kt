package com.bslab.dshmuscle.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build

/**
 * API 26-safe bitmap decoder for chat image attachments.
 * Uses [ImageDecoder] on API 28+ and falls back to [BitmapFactory] + system [ExifInterface]
 * on Android 8.0/8.1 (API 26-27) while bounding memory and dimensions.
 */
internal object AttachmentBitmap {
    const val DEFAULT_MAX_EDGE = 1600

    fun decode(resolver: ContentResolver, uri: Uri, maxEdge: Int = DEFAULT_MAX_EDGE): Bitmap {
        val safeEdge = requireValidMaxEdge(maxEdge)
        return if (Build.VERSION.SDK_INT >= 28) {
            val src = ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                val (tw, th) = targetSize(info.size.width, info.size.height, safeEdge)
                decoder.setTargetSize(tw, th)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            decodeLegacy(resolver, uri, safeEdge)
        }
    }

    internal fun decodeLegacy(resolver: ContentResolver, uri: Uri, maxEdge: Int = DEFAULT_MAX_EDGE): Bitmap {
        val safeEdge = requireValidMaxEdge(maxEdge)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = resolver.openInputStream(uri)
            ?: throw IllegalStateException("无法读取所选图片")
        boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }

        val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, safeEdge)

        val orientation = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        val sampled = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: throw IllegalStateException("图片解码失败")

        val matrix = buildExifMatrix(orientation)
        val rotated = try {
            if (matrix.isIdentity) {
                sampled
            } else {
                Bitmap.createBitmap(sampled, 0, 0, sampled.width, sampled.height, matrix, true).also {
                    if (it !== sampled) sampled.recycle()
                }
            }
        } catch (t: Throwable) {
            if (!sampled.isRecycled) sampled.recycle()
            throw t
        }

        val (tw, th) = targetSize(rotated.width, rotated.height, safeEdge)
        if (rotated.width == tw && rotated.height == th) {
            return rotated
        }
        return try {
            Bitmap.createScaledBitmap(rotated, tw, th, true).also {
                if (it !== rotated) rotated.recycle()
            }
        } catch (t: Throwable) {
            if (!rotated.isRecycled) rotated.recycle()
            throw t
        }
    }

    internal fun requireValidMaxEdge(maxEdge: Int): Int {
        require(maxEdge > 0) { "最大边长必须大于 0" }
        return maxEdge
    }

    internal fun targetSize(width: Int, height: Int, maxEdge: Int): Pair<Int, Int> {
        val safeEdge = requireValidMaxEdge(maxEdge)
        require(width > 0 && height > 0) { "图片尺寸无效（${width}x${height}）" }
        val longest = maxOf(width, height)
        if (longest <= safeEdge) return width to height
        val scale = safeEdge.toFloat() / longest.toFloat()
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }

    internal fun calculateInSampleSize(width: Int, height: Int, maxEdge: Int): Int {
        val safeEdge = requireValidMaxEdge(maxEdge)
        require(width > 0 && height > 0) { "图片尺寸无效（${width}x${height}）" }
        val limit = safeEdge.toLong() * 2L
        var sample = 1
        while (maxOf(width.toLong() / sample, height.toLong() / sample) > limit) {
            if (sample >= Int.MAX_VALUE / 2) break
            sample *= 2
        }
        return sample
    }

    private fun buildExifMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                postRotate(90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                postRotate(-90f)
                postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
        }
    }
}
