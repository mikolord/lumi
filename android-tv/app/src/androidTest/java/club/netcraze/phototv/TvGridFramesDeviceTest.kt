package club.netcraze.phototv

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class TvGridFramesDeviceTest {
    @Test fun smallFrameIsLocalAndPurgedOnAccessChange() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "grid-test-" + java.util.UUID.randomUUID())
        val frames = TvGridFrames()
        val grid = GridThumbnails(ThumbnailCache(directory), GridSize.tv(3840),
            { false }, { bytes, _ -> bytes }, clearRendered = frames::clear)
        val server = MockWebServer()
        try {
            server.start()
            val photo = Bitmap.createBitmap(1280, 960, Bitmap.Config.ARGB_8888)
            photo.eraseColor(Color.rgb(179, 60, 180))
            val jpeg = ByteArrayOutputStream().also {
                photo.compress(Bitmap.CompressFormat.JPEG, 93, it)
            }.toByteArray()
            photo.recycle()
            val key = Base64.getEncoder().encodeToString(ByteArray(32) { 17 })
            server.enqueue(MockResponse().setBody("""{"owner":"user","key":"$key"}"""))
            server.enqueue(MockResponse().setBody(Buffer().write(jpeg)))
            val account = MobileAccount(server.url("/").toString().trimEnd('/'), "photo_account=test", "user", "")
            val item = MediaItem(1, "photo", "public", false, null, null,
                "/media/1/preview", "/media/1/original", "/media/1/thumbnail?v=2")
            val catalog = GridCatalog("user", mapOf(1 to GridEntry(1, "2", "photo")))
            grid.setWarming(true)
            grid.authorize(account, catalog) { true }
            val scope = grid.renderKey(item.thumbnailPath)!!
            assertArrayEquals(jpeg, grid.image(1, "2"))
            frames.prepare(grid, listOf(item, item.copy(id = 2, state = "hidden")), 0)
            for (attempt in 1..100) {
                if (frames.drawable(context.resources, scope) != null) break
                Thread.sleep(25)
            }
            val frame = frames.drawable(context.resources, scope)!!.bitmap
            assertTrue(frame.width in 1..320 && frame.height in 1..240)
            assertTrue(Color.red(frame.getPixel(0,0)) > 160)
            assertArrayEquals(jpeg, grid.image(1, "2"))
            grid.authorize(account, GridCatalog("user", emptyMap())) { true }
            assertNull(frames.drawable(context.resources, scope))
            assertNull(grid.renderKey(item.thumbnailPath))
            assertEquals(2, server.requestCount)
        } finally {
            grid.invalidate()
            server.shutdown()
            directory.deleteRecursively()
        }
    }
}
