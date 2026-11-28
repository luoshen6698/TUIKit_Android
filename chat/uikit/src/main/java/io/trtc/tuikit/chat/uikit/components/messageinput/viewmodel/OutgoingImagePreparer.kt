package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import java.io.File

internal object OutgoingImagePreparer {
    data class Prepared(val file: File, val width: Int, val height: Int)

    fun prepare(source: File, cacheDirectory: File): Prepared? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.absolutePath, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null

        val orientation = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                source.inputStream().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            } else {
                ExifInterface(source.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return Prepared(source, width, height)
        }
        val swapsAxes = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
        val original = if (swapsAxes) Prepared(source, height, width) else Prepared(source, width, height)
        if (source.length() > IMAGE_MAX_SIZE || !OutgoingJpegCache.fitsRotationBudget(width, height, Runtime.getRuntime().maxMemory())) return original

        // Only one rotation owns full-size pixel buffers at a time. On failure, retain the original file and its EXIF.
        val result = synchronized(this) {
            try {
                rotate(source, cacheDirectory, matrix)
            } catch (_: OutOfMemoryError) {
                null
            } catch (_: Exception) {
                null
            }
        }
        return if (result != null) original.copy(file = result) else original
    }

    private fun rotate(source: File, directory: File, matrix: Matrix): File? {
        val bitmap = BitmapFactory.decodeFile(source.absolutePath) ?: return null
        try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated === bitmap) return null
            try {
                return OutgoingJpegCache.write(directory, "rotated-") { rotated.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            } finally {
                rotated.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
