package com.secondeye.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

object ImagePrep {
    fun prepare(context: Context, uri: Uri): ByteArray {
        val temp = File(context.cacheDir, "import-${UUID.randomUUID()}")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { out ->
                    val buf = ByteArray(8192); var total = 0L
                    while (true) {
                        val n = input.read(buf); if (n == -1) break
                        total += n; require(total <= 32L * 1024 * 1024) { "Image too large" }
                        out.write(buf, 0, n)
                    }
                }
            } ?: error("Cannot open image")
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.path, opts)
            require(opts.outWidth > 0 && opts.outHeight > 0 && opts.outWidth.toLong() * opts.outHeight <= 100_000_000L)
            var sample = 1
            while (maxOf(opts.outWidth, opts.outHeight) / sample > 3200) sample *= 2
            val bitmap = BitmapFactory.decodeFile(temp.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: error("Invalid image")
            val exif = runCatching { ExifInterface(temp.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
            val m = Matrix().apply {
                when (exif) {
                    2 -> setScale(-1f, 1f)
                    3 -> setRotate(180f)
                    4 -> setScale(1f, -1f)
                    5 -> { setRotate(90f); postScale(-1f, 1f) }
                    6 -> setRotate(90f)
                    7 -> { setRotate(-90f); postScale(-1f, 1f) }
                    8 -> setRotate(-90f)
                }
            }
            val oriented = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
            val ratio = minOf(1f, 1600f / maxOf(oriented.width, oriented.height))
            val scaled = Bitmap.createScaledBitmap(oriented, (oriented.width * ratio).toInt().coerceAtLeast(1), (oriented.height * ratio).toInt().coerceAtLeast(1), true)
            val bytes = ByteArrayOutputStream().use { out -> check(scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)); out.toByteArray() }
            require(bytes.size <= 5 * 1024 * 1024)
            listOf(bitmap, oriented, scaled).distinct().forEach { it.recycle() }
            return bytes
        } finally { temp.delete() }
    }
}
