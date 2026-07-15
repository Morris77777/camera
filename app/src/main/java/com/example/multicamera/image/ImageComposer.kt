package com.example.multicamera.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.exifinterface.media.ExifInterface
import com.example.multicamera.camera.LocationHelper
import java.io.ByteArrayInputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 图像合成器：
 *
 * 1. 接收多张 JPEG 字节数据，按"前视 + 后视 + 其它镜头"的网格布局拼接为一张大图。
 * 2. 自适应竖向 / 横向布局。
 * 3. 统一处理 EXIF 旋转。
 * 4. 调用 [WatermarkRenderer] 加水印。
 */
object ImageComposer {

    data class LabeledImage(
        val label: String,            // 例如 "前视" / "后视"
        val jpegBytes: ByteArray,
        val facing: Int               // CameraCharacteristics.LENS_FACING
    )

    /**
     * 合成结果
     */
    fun compose(
        images: List<LabeledImage>,
        watermark: WatermarkRenderer.WatermarkConfig,
        gapPx: Int = 16,
        paddingPx: Int = 16,
        background: Int = Color.BLACK
    ): Bitmap {
        require(images.isNotEmpty()) { "无图可合成" }

        // 1. 解码 + 旋转校正
        val decoded = images.map { decodeWithExif(it) }

        // 2. 统一缩放为同一高度
        val targetHeight = decoded.minOf { it.bitmap.height }
        val scaled = decoded.map { scaleToHeight(it.bitmap, targetHeight) }

        // 3. 计算网格布局：行优先，每行最多 2 张
        val columns = when {
            scaled.size <= 1 -> 1
            scaled.size <= 2 -> 2
            scaled.size <= 4 -> 2
            else -> 3
        }
        val rows = (scaled.size + columns - 1) / columns

        // 每列宽度取该列最大宽度
        val colWidths = IntArray(columns) { 0 }
        for ((i, b) in scaled.withIndex()) {
            val c = i % columns
            if (b.width > colWidths[c]) colWidths[c] = b.width
        }
        val rowHeights = IntArray(rows) { 0 }
        for ((i, b) in scaled.withIndex()) {
            val r = i / columns
            if (b.height > rowHeights[r]) rowHeights[r] = b.height
        }

        val totalWidth = colWidths.sum() + gapPx * (columns - 1) + paddingPx * 2
        val totalHeight = rowHeights.sum() + gapPx * (rows - 1) + paddingPx * 2

        val composed = Bitmap.createBitmap(totalWidth, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(composed)
        canvas.drawColor(background)

        // 绘制每张图
        for ((i, labeled) in decoded.withIndex()) {
            val b = scaled[i]
            val c = i % columns
            val r = i / columns
            val left = paddingPx + (0 until c).sumOf { colWidths[it] + gapPx }
            val top = paddingPx + (0 until r).sumOf { rowHeights[it] + gapPx }
            val dst = Rect(left, top, left + b.width, top + b.height)
            canvas.drawBitmap(b, null, dst, null)
            drawLabel(canvas, labeled.label, dst)
        }

        // 加水印
        WatermarkRenderer.apply(canvas, composed, watermark)

        return composed
    }

    private fun drawLabel(canvas: Canvas, label: String, dst: Rect) {
        if (label.isBlank()) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dst.height() * 0.06f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(8f, 2f, 2f, Color.BLACK)
        }
        val pad = paint.textSize * 0.4f
        val bgPaint = Paint().apply {
            color = Color.argb(120, 0, 0, 0)
        }
        val textWidth = paint.measureText(label)
        val textHeight = paint.descent() - paint.ascent()
        val rect = RectF(
            dst.left + pad,
            dst.top + pad,
            dst.left + pad * 2 + textWidth,
            dst.top + pad * 2 + textHeight
        )
        canvas.drawRoundRect(rect, 8f, 8f, bgPaint)
        canvas.drawText(label, dst.left + pad * 1.5f, dst.top + pad * 2 - paint.ascent(), paint)
    }

    private fun scaleToHeight(src: Bitmap, height: Int): Bitmap {
        if (src.height == height) return src
        val ratio = height.toFloat() / src.height
        val width = (src.width * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, width, height, true)
    }

    private data class Decoded(val bitmap: Bitmap, val label: String)

    private fun decodeWithExif(labeled: LabeledImage): Decoded {
        val original = BitmapFactory.decodeStream(ByteArrayInputStream(labeled.jpegBytes))
            ?: throw IllegalStateException("解码失败: ${labeled.label}")
        val rotated = applyExifOrientation(labeled.jpegBytes, original)
        return Decoded(rotated, labeled.label)
    }

    private fun applyExifOrientation(jpegBytes: ByteArray, bitmap: Bitmap): Bitmap {
        return try {
            val exif = ExifInterface(ByteArrayInputStream(jpegBytes))
            val orientation = exif.getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
            val matrix = android.graphics.Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                else -> return bitmap
            }
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (e: IOException) {
            bitmap
        }
    }

    /** 便捷工厂：从拍照结果生成默认水印配置 */
    fun defaultWatermark(
        customText: String,
        location: LocationHelper.LocationInfo?
    ): WatermarkRenderer.WatermarkConfig {
        return WatermarkRenderer.WatermarkConfig(
            title = customText.ifBlank { "MultiCamera Shot" },
            timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()),
            location = location?.address,
            latitude = location?.latitude,
            longitude = location?.longitude,
            logoText = "前·后视",
            showGrid = true
        )
    }
}
