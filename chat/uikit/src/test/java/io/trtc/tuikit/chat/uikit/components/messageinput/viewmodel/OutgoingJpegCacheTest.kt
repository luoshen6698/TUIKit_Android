package io.trtc.tuikit.chat.uikit.components.messageinput.viewmodel

import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OutgoingJpegCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun concurrentPhotosWithTheSameNameKeepTheirOwnContents() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val files = pool.invokeAll((1..12).map { index ->
                Callable { OutgoingJpegCache.write(temp.root, "rotated-") { it.write(index); true }!! }
            }).map { it.get() }
            assertEquals(12, files.toSet().size)
            assertEquals((1..12).toList(), files.map { it.readBytes().single().toInt() })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun failedAndEmptyEncodingLeaveNoPartialFiles() {
        assertNull(OutgoingJpegCache.write(temp.root, "video-") { it.write(1); false })
        assertNull(OutgoingJpegCache.write(temp.root, "video-") { throw IOException("storage full") })
        assertNull(OutgoingJpegCache.write(temp.root, "video-") { true })
        assertEquals(0, temp.root.listFiles()!!.size)
    }

    @Test fun rotationBudgetAccountsForBothBitmapsAndHandlesLargeDimensions() {
        val heap = 256L * 1024 * 1024
        assertTrue(OutgoingJpegCache.fitsRotationBudget(2048, 2048, heap))
        assertFalse(OutgoingJpegCache.fitsRotationBudget(8000, 6000, heap))
        assertFalse(OutgoingJpegCache.fitsRotationBudget(Int.MAX_VALUE, Int.MAX_VALUE, heap))
        assertFalse(OutgoingJpegCache.fitsRotationBudget(-1, 4096, heap))
    }
}
