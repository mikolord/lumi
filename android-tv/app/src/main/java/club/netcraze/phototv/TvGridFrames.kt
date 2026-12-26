package club.netcraze.phototv

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Instant, session-scoped TV placeholders for the current page and nearby rows.
 * Coil always follows with the detailed image sized to the actual cell.
 */
internal class TvGridFrames {
    private val worker = ScheduledThreadPoolExecutor(1) { job ->
        Thread(job, "lumi-tv-frames").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }.apply { removeOnCancelPolicy = true }
    private var pending: ScheduledFuture<*>? = null
    @Volatile private var generation = 0L
    private val limit = (Runtime.getRuntime().maxMemory() / 20).coerceAtMost(12L * 1024 * 1024).toInt()
    private val frames = object : LruCache<String, Bitmap>(limit) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun drawable(resources: Resources, key: String) = frames.get(key)?.let { BitmapDrawable(resources, it) }

    @Synchronized fun clear() {
        generation++
        pending?.cancel(false)
        pending = null
        frames.evictAll()
    }

    @Synchronized fun prepare(grid: GridThumbnails, items: List<MediaItem>, first: Int) {
        val token = ++generation
        pending?.cancel(false)
        if (first !in items.indices) return
        val window = items.subList((first - BEHIND).coerceAtLeast(0), (first + AHEAD).coerceAtMost(items.size))
            .filter { it.state == "public" }
        if (window.isNotEmpty()) enqueue(grid, window, token, 0, true)
    }

    @Synchronized private fun enqueue(grid: GridThumbnails, window: List<MediaItem>,
                                      token: Long, delay: Long, retry: Boolean) {
        if (generation != token) return
        pending = worker.schedule(task@{
            var missing = false
            for (item in window) {
                if (token != generation) return@task
                if (grid.busyDrawing()) {
                    enqueue(grid, window, token, 75, retry)
                    return@task
                }
                val key = grid.renderKey(item.thumbnailPath) ?: continue
                if (frames.get(key) != null) continue
                val frame = grid.cachedFrame(item.id)
                if (frame == null) { missing = true; continue }
                if (frame.first != key) return@task
                val bitmap = decode(frame.second) ?: continue
                synchronized(this) {
                    if (token != generation) return@task
                    frames.put(key, bitmap)
                }
            }
            // The first pass may overlap the initial encrypted cache fill.
            if (missing && retry) enqueue(grid, window, token, 2000, false)
        }, delay, TimeUnit.MILLISECONDS)
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth < 1 || bounds.outHeight < 1) return null
        val options = BitmapFactory.Options().apply { inSampleSize = 1 }
        val budget = limit / (BEHIND + AHEAD)
        var pixels = bounds.outWidth.toLong() * bounds.outHeight
        while (pixels * 4 > budget) {
            options.inSampleSize *= 2
            pixels /= 4
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private companion object {
        const val BEHIND = 12
        const val AHEAD = 60
    }
}
