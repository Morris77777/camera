package com.example.multicamera.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils

/**
 * 水印渲染器
 *
 * 在合成图右下角绘制半透明渐变底栏，上面叠加：
 *  - 标题 (粗体)
 *  - 时间戳
 *  - 位置 (地址 / 经纬度)
 *  - Logo 文字 / 装饰边框
 */
object WatermarkRenderer {

    data class WatermarkConfig(
        val title: String,
        val timestamp: String,
        val location: String? = null,
        val latitude: Double? = null,
        val longitude: Double? = null,
        val logoText: String = "MultiCamera",
        val showGrid: Boolean = true,
        val accentColor: Int = Color.parseColor("#FFB300")
    )

    fun apply(canvas: Canvas, bitmap: Bitmap, cfg: WatermarkConfig) {
        drawOuterFrame(canvas, bitmap, cfg)
        drawWatermarkBar(canvas, bitmap, cfg)
        drawCornerLogo(canvas, bitmap, cfg)
    }

    private fun drawOuterFrame(canvas: Canvas, bitmap: Bitmap, cfg: WatermarkConfig) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = bitmap.width.coerceAtMost(bitmap.height) * 0.006f
        }
        val inset = paint.strokeWidth / 2
        canvas.drawRect(inset, inset, bitmap.width - inset, bitmap.height - inset, paint)

        if (cfg.showGrid) {
            val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(60, 255, 255, 255)
                strokeWidth = bitmap.width.coerceAtMost(bitmap.height) * 0.002f
            }
            val w = bitmap.width.toFloat()
            val h = bitmap.height.toFloat()
            // 三分线
            canvas.drawLine(w / 3, gridPaint.strokeWidth, w / 3, h - gridPaint.strokeWidth, gridPaint)
            canvas.drawLine(w * 2 / 3, gridPaint.strokeWidth, w * 2 / 3, h - gridPaint.strokeWidth, gridPaint)
            canvas.drawLine(gridPaint.strokeWidth, h / 3, w - gridPaint.strokeWidth, h / 3, gridPaint)
            canvas.drawLine(gridPaint.strokeWidth, h * 2 / 3, w - gridPaint.strokeWidth, h * 2 / 3, gridPaint)
        }
    }

    private fun drawWatermarkBar(canvas: Canvas, bitmap: Bitmap, cfg: WatermarkConfig) {
        val baseUnit = bitmap.width.coerceAtMost(bitmap.height).toFloat()
        val barHeight = baseUnit * 0.22f
        val barTop = bitmap.height - barHeight

        // 半透明渐变背景
        val gradient = LinearGradient(
            0f, barTop, 0f, bitmap.height.toFloat(),
            Color.argb(0, 0, 0, 0),
            Color.argb(190, 0, 0, 0),
            Shader.TileMode.CLAMP
        )
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = gradient }
        canvas.drawRect(0f, barTop, bitmap.width.toFloat(), bitmap.height.toFloat(), bgPaint)

        // 左侧强调色条
        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cfg.accentColor }
        val accentW = baseUnit * 0.012f
        val accentH = baseUnit * 0.08f
        val accentLeft = baseUnit * 0.03f
        val accentTop = bitmap.height - barHeight * 0.7f
        canvas.drawRoundRect(
            RectF(accentLeft, accentTop, accentLeft + accentW, accentTop + accentH),
            accentW, accentW, accentPaint
        )

        // 文本
        val textX = accentLeft + accentW + baseUnit * 0.02f
        val textRight = bitmap.width - baseUnit * 0.03f
        val maxWidth = (textRight - textX).toInt()

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = baseUnit * 0.055f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isFakeBoldText = true
        }

        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 255, 255, 255)
            textSize = baseUnit * 0.035f
            typeface = Typeface.DEFAULT
        }

        val accentBodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cfg.accentColor
            textSize = baseUnit * 0.035f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val titleLayout = StaticLayout.Builder.obtain(
            cfg.title, 0, cfg.title.length, titlePaint, maxWidth
        ).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()

        val timeText = buildString {
            append(cfg.timestamp)
            if (cfg.latitude != null && cfg.longitude != null) {
                append(String.format("  %.4f,%.4f", cfg.latitude, cfg.longitude))
            }
        }
        val timeLayout = StaticLayout.Builder.obtain(
            timeText, 0, timeText.length, accentBodyPaint, maxWidth
        ).setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setMaxLines(1).build()

        val locText = cfg.location ?: "未知位置"
        val locLayout = StaticLayout.Builder.obtain(
            locText, 0, locText.length, bodyPaint, maxWidth
        ).setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setMaxLines(1).build()

        // 由底向上排版
        var y = bitmap.height - baseUnit * 0.03f - locLayout.height.toFloat()
        canvas.save()
        canvas.translate(textX, y)
        locLayout.draw(canvas)
        canvas.restore()

        y -= timeLayout.height.toFloat() + baseUnit * 0.01f
        canvas.save()
        canvas.translate(textX, y)
        timeLayout.draw(canvas)
        canvas.restore()

        y -= titleLayout.height.toFloat() + baseUnit * 0.01f
        canvas.save()
        canvas.translate(textX, y)
        titleLayout.draw(canvas)
        canvas.restore()
    }

    private fun drawCornerLogo(canvas: Canvas, bitmap: Bitmap, cfg: WatermarkConfig) {
        val baseUnit = bitmap.width.coerceAtMost(bitmap.height).toFloat()
        val size = baseUnit * 0.11f
        val margin = baseUnit * 0.03f
        val cx = bitmap.width - margin - size / 2
        val cy = margin + size / 2

        // 圆形 logo 底
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cfg.accentColor }
        canvas.drawCircle(cx, cy, size / 2, bgPaint)

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = size * 0.06f
        }
        canvas.drawCircle(cx, cy, size / 2, strokePaint)

        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = size * 0.32f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val text = if (cfg.logoText.length > 4) cfg.logoText.substring(0, 4) else cfg.logoText
        val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2
        canvas.drawText(text, cx, baseline, textPaint)
    }
}
