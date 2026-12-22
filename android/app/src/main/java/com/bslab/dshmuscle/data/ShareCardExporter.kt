package com.bslab.dshmuscle.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 将单条 AI 回复渲染成高清、干净的竖版长图 PNG（1080px 宽，自适应高度），
 * 方便直接保存相册或一键转发微信/钉钉。纯 Android 原生 Canvas，零体积负担。
 */
object ShareCardExporter {
    private val LINK_REGEX = Regex("""!?\[([^\]]+)]\([^)]+\)""")

    fun renderReplyCardPng(
        context: Context,
        sessionTitle: String,
        markdownBody: String,
        darkTheme: Boolean,
    ): File {
        val width = 1080
        val outerPad = 48f
        val cardPad = 48f
        val contentWidth = (width - (outerPad + cardPad) * 2).toInt()

        val bgColor = if (darkTheme) Color.parseColor("#0F131A") else Color.parseColor("#F4F6FA")
        val cardColor = if (darkTheme) Color.parseColor("#181E29") else Color.parseColor("#FFFFFF")
        val strokeColor = if (darkTheme) Color.parseColor("#2A3446") else Color.parseColor("#E3E8F2")
        val textColor = if (darkTheme) Color.parseColor("#EEF2F8") else Color.parseColor("#1A202C")
        val mutedColor = if (darkTheme) Color.parseColor("#8D99AE") else Color.parseColor("#64748B")
        val accentColor = if (darkTheme) Color.parseColor("#5BB8FF") else Color.parseColor("#2563EB")

        val cleanText = markdownBody
            .replace(LINK_REGEX, "$1")
            .replace("**", "")
            .replace("```", "")
            .trim()
            .take(12_000)

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            textSize = 42f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = mutedColor
            textSize = 28f
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            textSize = 35f
        }
        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            textSize = 26f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val titleLayout = StaticLayout.Builder.obtain(
            sessionTitle.ifBlank { "DSH Muscle Go · BSLab" }, 0, sessionTitle.ifBlank { "DSH Muscle Go · BSLab" }.length, titlePaint, contentWidth,
        ).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(6f, 1f).build()

        val bodyLayout = StaticLayout.Builder.obtain(
            cleanText, 0, cleanText.length, bodyPaint, contentWidth,
        ).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(14f, 1.05f).build()

        val timeText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val headerBlockH = titleLayout.height + 16f + 36f + 28f
        val footerBlockH = 72f
        val totalHeight = (outerPad * 2 + cardPad * 2 + headerBlockH + bodyLayout.height + footerBlockH)
            .toInt()
            .coerceIn(480, 14_000)

        val bitmap = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(bgColor)

        val cardRect = RectF(outerPad, outerPad, width - outerPad, totalHeight - outerPad)
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cardColor }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(cardRect, 28f, 28f, cardPaint)
        canvas.drawRoundRect(cardRect, 28f, 28f, borderPaint)

        var y = outerPad + cardPad
        val x = outerPad + cardPad

        canvas.save()
        canvas.translate(x, y)
        titleLayout.draw(canvas)
        canvas.restore()
        y += titleLayout.height + 16f

        canvas.drawText(timeText, x, y + 26f, metaPaint)
        y += 42f

        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = strokeColor
            strokeWidth = 2f
        }
        canvas.drawLine(x, y, width - x, y, dividerPaint)
        y += 28f

        canvas.save()
        canvas.translate(x, y)
        bodyLayout.draw(canvas)
        canvas.restore()
        y += bodyLayout.height + 36f

        canvas.drawLine(x, y, width - x, y, dividerPaint)
        y += 38f
        canvas.drawText("DSH Muscle Go · BSLab", x, y, footerPaint)

        val dir = File(context.cacheDir, "downloads").apply { mkdirs() }
        val outFile = File(dir, "dsh-share-${System.currentTimeMillis()}.png")
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, fos)
        }
        bitmap.recycle()
        return outFile
    }
}
