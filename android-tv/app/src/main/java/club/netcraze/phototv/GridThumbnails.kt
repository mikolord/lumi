package club.netcraze.phototv

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** A single high quality rendition serves every density of a given grid. */
internal data class GridSize(val shortEdge: Int, val longEdge: Int) {
    fun dimensions(width: Int, height: Int): Pair<Int, Int> {
        require(width > 0 && height > 0)
        val factor = min(1.0, min(longEdge.toDouble() / max(width, height),
            shortEdge.toDouble() / min(width, height)))
        return ceil(width * factor).toInt() to ceil(height * factor).toInt()
    }

    companion object {
        val MOBILE = GridSize(480, 1152)
        fun tv(displayWidth: Int): GridSize {
            // The widest mode is three columns. Oversample for portrait crops,
            // high-contrast detail and the small zoom on remote focus.
            val side = ceil(displayWidth / 3.0 * 1.5).toInt().coerceIn(768, 1440)
            return GridSize(side, (side * 2).coerceIn(1280, 2560))
        }
    }
}

internal data class GridEntry(val id: Int, val revision: String, val identity: String) {
    fun permit(base: ThumbnailPermit, size: GridSize) = ThumbnailPermit(base.owner,
        "grid3|${size.shortEdge}x${size.longEdge}|$revision|$identity", base.key)
}

internal data class GridCatalog(val owner: String, val entries: Map<Int, GridEntry>) {
    companion object {
        /** Input must come from an authenticated GET /api/library, never from JS or persisted state. */
        fun parse(json: JSONObject): GridCatalog {
            val owner = json.optString("accountId").takeIf { it.isNotBlank() && it != "null" }
                ?: throw IOException("Не удалось определить владельца медиатеки")
            val list = json.optJSONArray("items") ?: throw IOException("Нет списка фотографий")
            val entries = LinkedHashMap<Int, GridEntry>()
            for (position in list.length() - 1 downTo 0) {
                val item = list.optJSONObject(position) ?: continue
                if (item.optString("state") != "public" || !item.isNull("deletedAt")) continue
                val id = item.optInt("id", -1)
                if (id < 0) continue
                val revision = if (item.isNull("revision")) "" else item.optString("revision")
                val identity = item.optString("kind") + "|" + item.optString("key", id.toString())
                entries[id] = GridEntry(id, revision, identity)
            }
            return GridCatalog(owner, entries)
        }
    }
}

/**
 * The signed-in library authorizes a batch of public IDs and versions. The server
 * returns its per-owner encryption key once for that session. Neither the key nor
 * the authorization list survives sign-out, a background lock or process death.
 */
internal class GridThumbnails(
    val cache: ThumbnailCache,
    private val size: GridSize,
    private val canWarm: () -> Boolean,
    private val encode: (ByteArray, GridSize) -> ByteArray,
    private val client: OkHttpClient = MobileApi.client,
    private val clearRendered: () -> Unit = {},
) {
    private val background = Executors.newSingleThreadExecutor { job ->
        Thread(job, "lumi-grid-warm").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val decoders = Semaphore(2, true)
    private val visible = AtomicInteger()
    @Volatile private var active: Access? = null
    @Volatile private var warming = false
    @Volatile private var deferred = false
    @Volatile private var serial = 0L

    private inner class Access(
        val account: MobileAccount, val catalog: GridCatalog, val stillSignedIn: () -> Boolean,
        val arrivals: Set<Int> = emptySet(),
    ) {
        val epoch = cache.epoch
        val renderScope = java.util.UUID.randomUUID().toString()
        val inFlight = ConcurrentHashMap<Int, FutureTask<ByteArray?>>()
        val key = FutureTask { obtainKey(this) }
        val memory = LinkedHashMap<Int, ByteArray>(64, 0.75f, true)
        private var memorySize = 0

        fun current() = active === this && cache.epoch == epoch && stillSignedIn()
        @Synchronized fun remembered(id: Int) = memory[id]
        @Synchronized fun remember(id: Int, data: ByteArray) {
            memorySize -= memory.put(id, data)?.size ?: 0
            memorySize += data.size
            val iterator = memory.entries.iterator()
            while (memorySize > 8 * 1024 * 1024 && iterator.hasNext()) {
                memorySize -= iterator.next().value.size
                iterator.remove()
            }
        }
    }

    @Synchronized fun authorize(account: MobileAccount, catalog: GridCatalog, current: () -> Boolean) {
        if (!current()) return
        if (account.owner != catalog.owner || account.fingerprint.isEmpty()) {
            invalidate()
            return
        }
        val old = active
        if (old != null && old.account.fingerprint == account.fingerprint && old.catalog == catalog &&
            old.current() && !old.key.isCancelled && (!old.key.isDone || runCatching { old.key.get() }.getOrNull() != null)) {
            if (deferred && canWarm()) schedule()
            return
        }
        // A bounded batch of newly uploaded or edited photos may replace the oldest
        // files. Never churn the whole cache trying to prefetch a library larger than it.
        val arrivals = if (old != null && old.account.owner == account.owner &&
            old.account.fingerprint == account.fingerprint && old.current()) {
            catalog.entries.values.asSequence().filter { old.catalog.entries[it.id] != it }
                .take(16).map { it.id }.toSet()
        } else emptySet()
        if (old != null) clearRendered()
        active = Access(account, catalog, current, arrivals)
        serial++
        schedule()
    }

    @Synchronized fun invalidate() {
        serial++
        active = null
        clearRendered()
    }

    private val tilePath = Regex("/media/([0-9]+)/thumbnail(?:[?]v=([0-9]+))?")

    /** Only authenticated TV grid cells can reuse a rendered bitmap. */
    fun renderKey(path: String): String? {
        val scope = active ?: return null
        val match = tilePath.matchEntire(path) ?: return null
        val id = match.groupValues[1].toIntOrNull() ?: return null
        val entry = scope.catalog.entries[id] ?: return null
        val v = match.groupValues[2]
        if ((v.isNotEmpty() && v != entry.revision) || !scope.current()) return null
        return "grid:${scope.renderScope}:$id"
    }

    /** Local-only read for the nearby TV grid. Never trigger a request or open the vault. */
    fun cachedFrame(id: Int): Pair<String, ByteArray>? {
        val scope = active ?: return null
        val entry = scope.catalog.entries[id] ?: return null
        if (!warming || !scope.key.isDone || !scope.current()) return null
        val key = runCatching { scope.key.get() }.getOrNull() ?: return null
        val bytes = scope.remembered(id) ?: cache.read(scope.account.origin, id, entry.permit(key, size))
        return if (bytes != null && scope.current()) "grid:${scope.renderScope}:$id" to bytes else null
    }

    fun busyDrawing() = visible.get() > 0

    @Synchronized fun clear() { invalidate(); cache.clear() }

    /** An explicit purge must not immediately refill the whole library. */
    @Synchronized fun clearImages() {
        val old = active
        clear()
        if (old != null && old.stillSignedIn()) active = Access(old.account, old.catalog, old.stillSignedIn)
    }

    @Synchronized fun setWarming(enabled: Boolean) {
        if (enabled == warming) return
        warming = enabled
        serial++
        if (enabled) schedule()
    }

    fun authorizedFor(fingerprint: String) = active?.let {
        it.account.fingerprint == fingerprint && it.current()
    } == true

    private fun schedule() {
        val access = active ?: return
        if (!warming || access.catalog.entries.isEmpty()) return
        val ticket = serial
        deferred = false
        background.execute {
            fun live() = warming && ticket == serial && active === access
            if (!live()) return@execute
            if (!canWarm()) { deferred = true; return@execute }
            val key = keyFor(access) ?: return@execute
            var failures = 0
            var checked = 0
            val priority = access.arrivals.asSequence().mapNotNull { access.catalog.entries[it] }
            val rest = access.catalog.entries.values.asSequence().filterNot { it.id in access.arrivals }
            for (entry in priority + rest) {
                if (!live()) break
                if (checked++ % 24 == 0 && !canWarm()) { deferred = true; break }
                if (cache.contains(access.account.origin, entry.id, entry.permit(key, size))) continue
                // Never evict the recently viewed set to warm older, unseen photos.
                if (!cache.hasRoomForWarmup(replacing = entry.id in access.arrivals)) break
                while (visible.get() > 0 && live()) Thread.sleep(35)
                if (!live()) break
                if (!canWarm()) { deferred = true; break }
                val bytes = load(access, entry, warm = true)
                if (bytes == null) {
                    if (++failures >= 3) { deferred = true; break }
                } else {
                    failures = 0
                    // A full cache must not trigger a discarded download for every older photo.
                    if (!cache.contains(access.account.origin, entry.id, entry.permit(key, size))) break
                }
            }
        }
    }

    /** Called on a Coil / WebView I/O thread. Never waits for the warm-up queue. */
    fun image(id: Int, revision: String? = null): ByteArray? {
        val access = active ?: return null
        val entry = access.catalog.entries[id] ?: return null
        if (!revision.isNullOrEmpty() && revision != entry.revision) return null
        if (!access.current()) return null
        visible.incrementAndGet()
        return try {
            val bytes = access.remembered(id) ?: load(access, entry, warm = false)
            if (bytes != null && access.current()) {
                access.remember(id, bytes)
                bytes
            } else null
        } finally { visible.decrementAndGet() }
    }

    private fun load(access: Access, entry: GridEntry, warm: Boolean): ByteArray? {
        val job = FutureTask<ByteArray?> {
            val key = keyFor(access) ?: return@FutureTask null
            val permit = entry.permit(key, size)
            val origin = access.account.origin
            if (!access.current()) return@FutureTask null
            cache.read(origin, entry.id, permit)?.let { return@FutureTask it }
            decoders.acquire()
            try {
                if (!access.current() || (warm && !warming)) return@FutureTask null
                val path = "/media/${entry.id}/preview"
                val source = request(access, path, 18 * 1024 * 1024) ?: return@FutureTask null
                if (!access.current()) return@FutureTask null
                val jpeg = encode(source, size)
                if (!access.current()) return@FutureTask null
                cache.write(origin, entry.id, permit, jpeg, access.epoch,
                    warmOnly = warm && entry.id !in access.arrivals)
                jpeg
            } finally { decoders.release() }
        }
        val existing = access.inFlight.putIfAbsent(entry.id, job)
        val shared = existing ?: job
        return try {
            if (existing == null) job.run()
            shared.get()
        } catch (_: Exception) { null } finally {
            if (existing == null) access.inFlight.remove(entry.id, job)
        }
    }

    private fun keyFor(access: Access): ThumbnailPermit? {
        if (!access.current()) return null
        access.key.run()
        return try { access.key.get() } catch (_: Exception) { null }
    }

    private fun obtainKey(access: Access): ThumbnailPermit? {
        // The key is per account. A newly added item may have just been removed.
        for (id in access.catalog.entries.keys.take(2)) {
            val bytes = request(access, "/api/thumbnails/verify?index=$id", 8192) ?: continue
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            val owner = json.getString("owner")
            if (owner != access.account.owner || !access.current()) return null
            val key = Base64.getDecoder().decode(json.getString("key"))
            if (key.size != 32) return null
            return ThumbnailPermit(owner, "", key)
        }
        return null
    }

    private fun request(access: Access, path: String, limit: Int): ByteArray? {
        if (!access.current()) return null
        val account = access.account
        val request = Request.Builder().url(account.origin + path)
            // Exclude the vault cookie even if the user has unlocked a protected album.
            .header("Cookie", MobilePolicy.cookieHeader(account.cookie))
            .header("X-Photo-App-Origin", account.origin).build()
        client.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                synchronized(this) { if (active === access) invalidate() }
                return null
            }
            if (response.code != 200 || response.request.url != request.url) return null
            val body = response.body ?: return null
            if (body.contentLength() > limit || body.source().request(limit + 1L)) return null
            return body.bytes()
        }
    }
}
