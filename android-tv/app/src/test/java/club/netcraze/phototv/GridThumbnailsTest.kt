package club.netcraze.phototv

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class GridThumbnailsTest {
    private val dir = Files.createTempDirectory("lumi-grid").toFile()
    private val server = MockWebServer()
    private val paths = CopyOnWriteArrayList<String>()
    private val cookies = CopyOnWriteArrayList<String>()
    private lateinit var account: MobileAccount
    @Volatile private var current = true
    @Volatile private var owner = "album-a"
    @Volatile private var metered = false
    @Volatile private var previewStatus = 200
    @Volatile private var barrier: CountDownLatch? = null
    private val caches = mutableListOf<GridThumbnails>()

    @Before fun setup() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!
                paths.add(path)
                cookies.add(request.getHeader("Cookie").orEmpty())
                if (path.startsWith("/api/thumbnails/verify?index=")) {
                    val key = Base64.getEncoder().encodeToString(ByteArray(32) { 2 })
                    return MockResponse().setBody("""{"owner":"$owner","key":"$key","tag":"server"}""")
                }
                barrier?.await(4, TimeUnit.SECONDS)
                return MockResponse().setResponseCode(previewStatus).setBody("jpeg:$path")
            }
        }
        server.start()
        account = MobileAccount(server.url("/").toString().trimEnd('/'),
            "photo_account=test; photo_vault=never-send", owner, "Test")
    }

    @After fun done() {
        current = false
        caches.forEach { it.invalidate() }
        barrier?.countDown()
        server.shutdown()
        dir.deleteRecursively()
    }

    private fun create(store: ThumbnailCache = ThumbnailCache(dir), size: GridSize = GridSize.MOBILE) =
        GridThumbnails(store, size, { !metered }, { bytes, _ -> bytes }).also { caches += it }

    private fun catalog(vararg ids: Int, revision: String = "r1") =
        GridCatalog(account.owner, ids.associateWith { GridEntry(it, revision, "asset$it") })

    private fun authorize(cache: GridThumbnails, snapshot: GridCatalog) =
        cache.authorize(account, snapshot) { current }

    private fun previews() = paths.filter { it.startsWith("/media/") }
    private fun waitFor(condition: () -> Boolean) {
        repeat(300) { if (condition()) return; Thread.sleep(10) }
        fail("Timed out. Requests: $paths")
    }

    @Test fun onlyOwnVisibleAssetsAreAuthorized() {
        val catalog = GridCatalog.parse(JSONObject("""{"accountId":"A","items":[
          {"id":0,"state":"public","key":"a","kind":"photo"},
          {"id":1,"state":"hidden"},{"id":2,"state":"locked"},{"id":3,"state":"shared"},
          {"id":4,"state":"public","deletedAt":1},{"id":5,"state":"trash"},
          {"id":6,"state":"public","kind":"video","revision":25},{"id":7,"state":"purged"}]}"""))
        assertEquals(listOf(6, 0), catalog.entries.keys.toList())
        assertEquals("25", catalog.entries[6]!!.revision)
        assertThrows(java.io.IOException::class.java) { GridCatalog.parse(JSONObject("""{"items":[]}""")) }
    }

    @Test fun phoneAndTvSizeForCropWithoutUpscaling() {
        for (width in listOf(1280, 1920, 3840)) {
            val size = GridSize.tv(width)
            for (columns in listOf(9, 7, 5, 3)) {
                val (w, h) = size.dimensions(3000, 4000)
                assertTrue(w >= width / columns)
                assertTrue(h >= width / columns)
            }
        }
        assertEquals(320 to 180, GridSize.tv(3840).dimensions(320,180))
        assertEquals(480 to 640, GridSize.MOBILE.dimensions(1200,1600))
        assertEquals(1152 to 144, GridSize.MOBILE.dimensions(8000,1000))
    }

    @Test fun restartNeedsOneAuthorizationAndNoImagesThenOnlyNewOrEditedOnes() {
        val first = create()
        val snapshot = catalog(0, 1, 2)
        authorize(first, snapshot)
        snapshot.entries.keys.forEach { assertNotNull(first.image(it)) }
        assertEquals(3, previews().size)
        assertTrue(cookies.all { it == "photo_account=test" })
        assertTrue(dir.listFiles()!!.all { it.extension == "enc" && !String(it.readBytes()).contains("jpeg:") })
        first.invalidate()
        assertNull(first.image(1))
        paths.clear()
        val restarted = create()
        authorize(restarted, snapshot)
        repeat(4) { snapshot.entries.keys.forEach { assertNotNull(restarted.image(it)) } }
        assertEquals(1, paths.size)
        assertTrue(previews().isEmpty())
        val changed = catalog(0, 1, 2, 8).entries.toMutableMap()
        changed[1] = changed[1]!!.copy(revision = "r2")
        changed.remove(2)
        authorize(restarted, GridCatalog(account.owner, changed))
        assertNull(restarted.image(2))
        assertNull(restarted.image(1, "r1"))
        changed.keys.forEach { assertNotNull(restarted.image(it)) }
        assertEquals(listOf("/media/1/preview", "/media/8/preview"), previews())
    }

    @Test fun preloadsWithoutOpeningAndRespectsMeteredNetworkAndManualPurge() {
        metered = true
        val cache = create()
        cache.setWarming(true)
        val snapshot = catalog(5, 7, 11)
        authorize(cache, snapshot)
        assertNotNull(cache.image(5))
        Thread.sleep(100)
        assertEquals(listOf("/media/5/preview"), previews())
        metered = false
        authorize(cache, snapshot)
        waitFor { dir.listFiles()?.count { it.extension == "enc" } == 3 }
        assertEquals(3, previews().size)
        cache.clearImages()
        assertEquals(0L, cache.cache.sizeBytes())
        assertNotNull(cache.image(5))
        assertEquals(4, previews().size)
    }

    @Test fun coalescesConcurrentReadsAndRejectsLateDeliveryAfterLogout() {
        val cache = create()
        authorize(cache, catalog(9))
        val gate = CountDownLatch(1)
        barrier = gate
        val pool = Executors.newFixedThreadPool(8)
        try {
            val results = (0..7).map { pool.submit<ByteArray?> { cache.image(9) } }
            waitFor { previews().isNotEmpty() }
            Thread.sleep(80)
            assertEquals(1, previews().size)
            current = false
            cache.clear()
            gate.countDown()
            results.forEach { assertNull(it.get(2, TimeUnit.SECONDS)) }
            assertEquals(0L, cache.cache.sizeBytes())
        } finally { gate.countDown(); pool.shutdownNow() }
    }

    @Test fun nearbyFramesAreLocalOnlyAndCannotOutliveTheirPublicSession() {
        metered = true
        val cache = create()
        val snapshot = catalog(3, 5, revision = "7")
        val path = "/media/3/thumbnail?v=7"
        cache.setWarming(true)
        authorize(cache, snapshot)
        val first = cache.renderKey(path)
        assertNotNull(first)
        assertNull(cache.renderKey("/media/3/thumbnail?v=6"))
        assertNull(cache.renderKey("/media/2/thumbnail"))
        assertNull(cache.renderKey("/media/3/preview"))
        assertNull(cache.renderKey("/shared/3/thumbnail"))
        assertNull(cache.cachedFrame(3))
        assertTrue(paths.isEmpty())
        val original = cache.image(3, "7")!!
        paths.clear()
        assertNull(cache.cachedFrame(5))
        val frame = cache.cachedFrame(3)!!
        assertEquals(first, frame.first)
        assertArrayEquals(original, frame.second)
        cache.setWarming(false)
        assertNull(cache.cachedFrame(3))
        assertTrue(paths.isEmpty())
        cache.setWarming(true)
        authorize(cache, snapshot)
        assertEquals(first, cache.renderKey(path))
        cache.clearImages()
        assertNotEquals(first, cache.renderKey(path))
        assertNull(cache.cachedFrame(3))
        cache.invalidate()
        assertNull(cache.renderKey(path))
        assertNull(cache.cachedFrame(3))
        account = account.copy(owner = "second", cookie = "photo_account=other")
        authorize(cache, catalog(3, revision = "7"))
        assertNotEquals(first, cache.renderKey(path))
        assertNull(cache.cachedFrame(3))
        assertTrue(paths.isEmpty())
    }

    @Test fun noCrossAccountOrResolutionReuseAndAuthFailureInvalidatesMemory() {
        val cache = create()
        authorize(cache, catalog(7))
        assertNotNull(cache.image(7))
        val tv = create(size = GridSize.tv(1920))
        authorize(tv, catalog(7))
        assertNotNull(tv.image(7))
        assertEquals(2, previews().size)
        owner = "different"
        val mismatched = create()
        authorize(mismatched, catalog(7))
        assertNull(mismatched.image(7))
        account = account.copy(owner = owner, cookie = "photo_account=other")
        val other = create()
        authorize(other, catalog(7,8))
        assertNotNull(other.image(7))
        assertEquals(3, previews().size)
        previewStatus = 403
        assertNull(other.image(8))
        assertNull(other.image(7))
    }

    @Test fun aNewUploadCanReplaceAColdEntryWhenTheCacheIsFull() {
        val store = ThumbnailCache(dir, maxEntries = 1)
        val cache = create(store)
        authorize(cache, catalog(3))
        assertNotNull(cache.image(3))
        cache.setWarming(true)
        authorize(cache, catalog(3, 5))
        waitFor { previews().size >= 2 }
        assertNotNull(cache.image(5))
        cache.invalidate()
        val reopened = create(ThumbnailCache(dir, maxEntries = 1))
        authorize(reopened, catalog(3, 5))
        assertNotNull(reopened.image(5))
        assertEquals(listOf("/media/3/preview", "/media/5/preview"), previews())
        assertEquals(1, dir.listFiles()!!.size)
    }

    @Test fun budgetDoesNotEvictInteractiveEntriesOrDownloadTheRestIntoNowhere() {
        val store = ThumbnailCache(dir, maxBytes = 77)
        val cache = create(store)
        authorize(cache, catalog(3, 5, 6, 9))
        assertNotNull(cache.image(3))
        cache.setWarming(true)
        waitFor { previews().size >= 2 }
        Thread.sleep(80)
        assertEquals(listOf("/media/3/preview", "/media/5/preview"), previews())
        assertEquals(1, dir.listFiles()!!.size)
    }
}
