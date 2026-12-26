package club.netcraze.phototv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/** Decode close to the target size before allocating pixels. Never persist full originals or EXIF. */
internal object GridJpeg {
    fun unmetered(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork)
        capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }.getOrDefault(false)

    fun make(source: ByteArray, size: GridSize): ByteArray {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(source))) { decoder, info, _ ->
                val (width, height) = size.dimensions(info.size.width, info.size.height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(width, height)
            }
        } else legacy(source, size)
        return try {
            val stream = ByteArrayOutputStream()
            var quality = if (size == GridSize.MOBILE) 91 else 94
            // Very detailed 4K photographs can exceed the cache's per-file limit.
            // Lower JPEG quality only for those outliers, preserving pixel dimensions.
            do {
                stream.reset()
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)) throw IOException("Ошибка кодирования")
                quality -= 8
            } while (stream.size() > ThumbnailCache.MAX_JPEG && quality >= 54)
            stream.toByteArray()
        } finally { bitmap.recycle() }
    }

    internal fun legacy(source: ByteArray, size: GridSize): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(source, 0, source.size, bounds)
        val (w, h) = size.dimensions(bounds.outWidth, bounds.outHeight)
        val options = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (bounds.outWidth / (options.inSampleSize * 2) >= w &&
            bounds.outHeight / (options.inSampleSize * 2) >= h) options.inSampleSize *= 2
        val decoded = BitmapFactory.decodeByteArray(source, 0, source.size, options)
            ?: throw IOException("Неверное изображение")
        val orientation = runCatching {
            source.inputStream().use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }
        }.getOrDefault(1)
        val matrix = Matrix().apply {
            setScale(w.toFloat() / decoded.width, h.toFloat() / decoded.height)
            when (orientation) {
                2 -> postScale(-1f, 1f)
                3 -> postRotate(180f)
                4 -> postScale(1f, -1f)
                5 -> { postRotate(90f); postScale(-1f, 1f) }
                6 -> postRotate(90f)
                7 -> { postRotate(270f); postScale(-1f, 1f) }
                8 -> postRotate(270f)
            }
        }
        val bitmap = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (bitmap !== decoded) decoded.recycle()
        return bitmap
    }
}
