package club.netcraze.phototv

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceResponse
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** One process-wide cache for all WebView instances, independent of the TV session. */
internal class MobileThumbnails(private val context: Context) {
    private val grid = GridThumbnails(ThumbnailCache(File(context.cacheDir, "lumi-mobile-thumbnails")),
        GridSize.MOBILE, { GridJpeg.unmetered(context) }, GridJpeg::make)
    private val io = Executors.newSingleThreadExecutor()
    private val requests = AtomicLong()
    private val thumb = Regex("/media/([0-9]+)/(thumbnail|preview)")
    @Volatile private var opened = false
    @Volatile private var signedIn: MobileAccount? = null

    fun start() {
        opened = true
        grid.setWarming(true)
    }

    fun stop() {
        opened = false
        invalidate()
        grid.setWarming(false)
    }

    fun invalidate() {
        requests.incrementAndGet()
        signedIn = null
        grid.invalidate()
    }

    fun signOut() {
        invalidate()
        grid.clear()
    }

    fun purge() = grid.clearImages()

    private fun cookie(origin: String) = CookieManager.getInstance().getCookie(origin).orEmpty()

    private fun current(account: MobileAccount): Boolean =
        opened && MobilePolicy.cookies(cookie(account.origin))["photo_account"] ==
            MobilePolicy.cookies(account.cookie)["photo_account"]

    private fun authorize(account: MobileAccount, data: GridCatalog, ticket: Long) {
        if (requests.get() != ticket || !current(account)) return
        val existing = signedIn
        val scope = if (existing != null && existing.fingerprint == account.fingerprint &&
            existing.owner == account.owner) existing else account
        signedIn = scope
        grid.authorize(scope, data) { signedIn === scope && current(scope) }
    }

    /** Resume can skip a page load. Obtain a fresh signed-in index before reusing local data. */
    fun refreshIfNeeded(account: MobileAccount) {
        if (!opened || grid.authorizedFor(account.fingerprint)) return
        val ticket = requests.incrementAndGet()
        io.execute {
            if (ticket != requests.get() || !current(account)) return@execute
            try {
                val json = MobileApi.get(account, "/api/library")
                authorize(account, GridCatalog.parse(json), ticket)
            } catch (error: ApiException) {
                if (ticket == requests.get() && error.statusCode in setOf(401, 403)) invalidate()
            } catch (_: Exception) { /* A regular page refresh will retry. */ }
        }
    }

    /**
     * Reuse the app's normal library GET. Never trust a list supplied by page JavaScript.
     * Requests with a vault cookie and all protected media stay on WebView's normal path.
     */
    private fun library(origin: String): WebResourceResponse? {
        val raw = cookie(origin)
        if (raw.split(';').any { it.trim().startsWith("photo_vault=") && it.substringAfter('=').isNotBlank() })
            return null
        val header = MobilePolicy.cookieHeader(raw)
        if (MobilePolicy.fingerprint(origin, header).isEmpty()) return null
        val ticket = requests.incrementAndGet()
        val request = Request.Builder().url("$origin/api/library")
            .header("Cookie", header).header("X-Photo-App-Origin", origin).build()
        return MobileApi.client.newCall(request).execute().use { reply ->
            if (reply.code == 401 || reply.code == 403) {
                if (ticket == requests.get()) invalidate()
                return null
            }
            if (reply.code != 200 || reply.header("Set-Cookie") != null ||
                reply.header("Content-Type")?.substringBefore(';')?.trim() != "application/json") return null
            val body = reply.body ?: return null
            val limit = 24 * 1024 * 1024L
            if (body.contentLength() > limit || body.source().request(limit + 1)) return null
            val bytes = body.bytes()
            val catalog = GridCatalog.parse(JSONObject(String(bytes, Charsets.UTF_8)))
            val account = MobileAccount(origin, header, catalog.owner, "")
            if (!current(account) || ticket != requests.get()) return null
            authorize(account, catalog, ticket)
            if (!current(account)) return null
            response("application/json", bytes)
        }
    }

    fun response(origin: String, uri: Uri): WebResourceResponse? {
        if (!opened || !MobilePolicy.sameOrigin(origin, uri.toString())) return null
        val path = uri.encodedPath ?: return null
        return try {
            if (path == "/api/library" && uri.query == null) return library(origin)
            val match = thumb.matchEntire(path) ?: return null
            if (match.groupValues[2] == "preview" && uri.getQueryParameter("lumi-android-grid") != "1")
                return null
            val account = signedIn ?: return null
            if (account.origin != origin || !current(account)) return null
            val id = match.groupValues[1].toIntOrNull() ?: return null
            val bytes = grid.image(id, uri.getQueryParameter("v")) ?: return null
            if (signedIn !== account || !current(account)) return null
            response("image/jpeg", bytes)
        } catch (_: Exception) { null }
    }

    private fun response(mime: String, data: ByteArray) =
        WebResourceResponse(mime, if (mime == "application/json") "UTF-8" else null, 200, "OK",
            mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
            ByteArrayInputStream(data))
}
