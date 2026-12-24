package com.bslab.dshmuscle.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

sealed interface QrImageResult {
    data class Found(val text: String) : QrImageResult
    data object NotFound : QrImageResult
    data object Unreadable : QrImageResult
}

/**
 * 从相册图片本地识别二维码：二次采样、限制像素、仅识别 QR_CODE。
 * 图片只在内存中处理，不保存、不上传，也不记录识别内容。请在后台线程调用。
 */
object QrImageDecoder {
    private const val MAX_EDGE = 2048
    private const val MAX_PIXELS = 4_000_000L

    fun decode(resolver: ContentResolver, uri: Uri): QrImageResult {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val readable = try {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            true
        } catch (e: Exception) {
            false
        }
        if (!readable || bounds.outWidth <= 0 || bounds.outHeight <= 0) return QrImageResult.Unreadable

        val sample = computeQrSampleSize(bounds.outWidth, bounds.outHeight, MAX_EDGE, MAX_PIXELS)
        if (bounds.outWidth / sample > MAX_EDGE || bounds.outHeight / sample > MAX_EDGE) {
            return QrImageResult.Unreadable
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap: Bitmap = try {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        } catch (e: OutOfMemoryError) {
            null
        } catch (e: Exception) {
            null
        } ?: return QrImageResult.Unreadable

        return try {
            decodeBitmap(bitmap)
        } catch (e: OutOfMemoryError) {
            QrImageResult.Unreadable
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeBitmap(bitmap: Bitmap): QrImageResult {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_PIXELS) return QrImageResult.Unreadable
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val source = RGBLuminanceSource(width, height, pixels)
        val hints = mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8",
        )
        val attempts: List<() -> BinaryBitmap> = listOf(
            { BinaryBitmap(HybridBinarizer(source)) },
            { BinaryBitmap(GlobalHistogramBinarizer(source)) },
            { BinaryBitmap(HybridBinarizer(source.invert())) },
        )
        for (attempt in attempts) {
            val text = try {
                QRCodeReader().decode(attempt(), hints).text
            } catch (e: Exception) {
                null
            }
            if (!text.isNullOrEmpty()) return QrImageResult.Found(text)
        }
        return QrImageResult.NotFound
    }
}
