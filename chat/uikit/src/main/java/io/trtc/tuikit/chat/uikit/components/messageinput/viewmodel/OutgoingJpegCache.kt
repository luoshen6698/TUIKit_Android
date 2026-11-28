package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import java.io.File
import java.io.IOException
import java.io.OutputStream

internal object OutgoingJpegCache {
    fun write(directory: File, prefix: String, encode: (OutputStream) -> Boolean): File? {
        var output: File? = null
        var saved = false
        try {
            directory.mkdirs()
            val file = File.createTempFile(prefix, ".jpg", directory)
            output = file
            val encoded = file.outputStream().buffered().use(encode)
            saved = encoded && file.length() > 0
            return if (saved) file else null
        } catch (_: IOException) {
            return null
        } finally {
            if (!saved) output?.delete()
        }
    }

    fun fitsRotationBudget(width: Int, height: Int, heapLimit: Long): Boolean {
        // A four-byte source and destination may coexist. Reserve three quarters
        // of the app heap for the timeline, SDK, and other active work.
        return width > 0 && height > 0 && width.toLong() * height <= heapLimit / 32
    }
}
