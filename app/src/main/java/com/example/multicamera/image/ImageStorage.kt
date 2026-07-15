package com.example.multicamera.image

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 把合成的 Bitmap 保存到相册 Pictures/MultiCameraShot。
 * Android 10+ 走 MediaStore；老版本写入外部存储目录。
 */
object ImageStorage {

    fun save(context: Context, bitmap: Bitmap): Uri? {
        val name = "MC_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())}.jpg"
        val fos: OutputStream
        val uri: Uri?

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MultiCameraShot")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            fos = resolver.openOutputStream(uri) ?: return null
        } else {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "MultiCameraShot"
            ).apply { if (!exists()) mkdirs() }
            val file = File(dir, name)
            uri = Uri.fromFile(file)
            fos = FileOutputStream(file)
        }

        fos.use {
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, values, null, null)
        }
        return uri
    }
}
