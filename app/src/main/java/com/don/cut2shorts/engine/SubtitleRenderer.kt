package com.don.cut2shorts.engine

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

object SubtitleRenderer {

    /**
     * 한글 폰트 깨짐 없이 자막을 투명 PNG 이미지로 렌더링합니다.
     */
    fun renderSubtitlePng(
        text: String,
        videoWidth: Int,
        videoHeight: Int,
        outFile: File
    ): Boolean {
        if (text.isBlank()) return false
        return try {
            val bitmap = Bitmap.createBitmap(videoWidth, videoHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)

            val maxTextWidth = (videoWidth * 0.84f).toInt().coerceAtLeast(100)
            val fontSize = (videoWidth * 0.052f).coerceIn(28f, 64f)

            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = fontSize
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }

            val strokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = fontSize
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                style = Paint.Style.STROKE
                strokeWidth = (fontSize * 0.14f).coerceAtLeast(4f)
                strokeJoin = Paint.Join.ROUND
            }

            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, textPaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(6f, 1.15f)
                .setIncludePad(true)
                .build()

            val strokeLayout = StaticLayout.Builder
                .obtain(text, 0, text.length, strokePaint, maxTextWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(6f, 1.15f)
                .setIncludePad(true)
                .build()

            val boxPadX = fontSize * 0.55f
            val boxPadY = fontSize * 0.35f
            val boxWidth = maxTextWidth + boxPadX * 2f
            val boxHeight = layout.height + boxPadY * 2f

            val left = (videoWidth - boxWidth) / 2f
            // 하단 UI(쇼츠 제목/버튼 영역)를 피한 위치
            val bottomMargin = videoHeight * 0.16f
            val top = (videoHeight - bottomMargin - boxHeight).coerceAtLeast(40f)

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(165, 8, 13, 26)
            }
            val rect = RectF(left, top, left + boxWidth, top + boxHeight)
            canvas.drawRoundRect(rect, 20f, 20f, bgPaint)

            canvas.save()
            canvas.translate(left + boxPadX, top + boxPadY)
            strokeLayout.draw(canvas)
            layout.draw(canvas)
            canvas.restore()

            outFile.outputStream().use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            bitmap.recycle()
            outFile.exists() && outFile.length() > 0L
        } catch (_: Throwable) {
            false
        }
    }
}
