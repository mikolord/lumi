package club.netcraze.phototv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class GridJpegDeviceTest {
    @Test fun highDensityCropsKeepFineDetailAtEveryGridSize() {
        val image = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.BLACK }
        for (x in 0 until 1600 step 12) canvas.drawRect(x.toFloat(), 0f, x + 6f, 1200f, paint)
        val source = ByteArrayOutputStream().also {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        image.recycle()
        for (target in listOf(GridSize.MOBILE, GridSize.tv(1920), GridSize.tv(3840))) {
            val encoded = GridJpeg.make(source, target)
            val decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size)
            assertEquals(target.dimensions(1600,1200), decoded.width to decoded.height)
            val sample = (0 until decoded.width).map { Color.red(decoded.getPixel(it, decoded.height / 2)) }
            assertTrue("Black/white bars blurred at $target", sample.count { it < 42 } > sample.size / 5)
            assertTrue(sample.count { it > 213 } > sample.size / 5)
            assertTrue(encoded.size < ThumbnailCache.MAX_JPEG)
            decoded.recycle()
        }
    }

    @Test fun detailed4kPreviewFitsDiskCacheWithoutLosingResolution() {
        val width = 2560
        val height = 1440
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val random = java.util.Random(43)
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in row.indices) row[x] = random.nextInt() or Color.BLACK
            image.setPixels(row, 0, width, 0, y, width, 1)
        }
        val source = ByteArrayOutputStream().also {
            image.compress(Bitmap.CompressFormat.JPEG, 98, it)
        }.toByteArray()
        image.recycle()
        assertTrue(source.size > ThumbnailCache.MAX_JPEG)
        val encoded = GridJpeg.make(source, GridSize.tv(3840))
        assertTrue(encoded.size in 1..ThumbnailCache.MAX_JPEG)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        assertEquals(width to height, bounds.outWidth to bounds.outHeight)
    }

    @Test fun corruptedInputNeverProducesACachedImage() {
        assertTrue(runCatching { GridJpeg.make(byteArrayOf(1,2,3), GridSize.MOBILE) }.isFailure)
    }
}
