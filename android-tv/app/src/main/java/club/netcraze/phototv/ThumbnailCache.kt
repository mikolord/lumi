package club.netcraze.phototv

import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.Protocol
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class ThumbnailPermit(val owner: String, val tag: String, val key: ByteArray)

/** Encrypted, access-ordered disk cache. Build the index once, not once per photo. */
class ThumbnailCache(
    private val directory: File,
    private val maxBytes: Long = 768L * 1024 * 1024,
    private val maxEntries: Int = 20000,
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, Long>(128, .75f, true)
    private var indexed = false
    private var total = 0L
    @Volatile var epoch: Long = 0
        private set

    private fun index() {
        if (indexed) return
        val files = directory.listFiles().orEmpty().filter {
            if (it.name.endsWith(".tmp")) it.delete()
            it.name.endsWith(".enc") && it.isFile
        }.map { it to it.lastModified() }.sortedBy { it.second }
        for ((file, _) in files) {
            entries[file.name] = file.length().also { total += it }
        }
        indexed = true
        trim()
    }

    private fun trim() {
        val it = entries.entries.iterator()
        while ((total > maxBytes || entries.size > maxEntries) && it.hasNext()) {
            val entry = it.next()
            val file = File(directory, entry.key)
            if (file.delete() || !file.exists()) {
                total -= entry.value
                it.remove()
            }
        }
    }

    private fun name(origin: String, id: Int, permit: ThumbnailPermit): String {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("$origin|${permit.owner}|$id|${permit.tag}".toByteArray())
        val hex = "0123456789abcdef"
        return buildString(68) {
            hash.forEach { append(hex[(it.toInt() ushr 4) and 15]); append(hex[it.toInt() and 15]) }
            append(".enc")
        }
    }

    private fun forget(name: String) { total -= entries.remove(name) ?: 0L }

    internal fun contains(origin: String, id: Int, permit: ThumbnailPermit): Boolean = synchronized(lock) {
        index()
        val key = name(origin, id, permit)
        if (!entries.containsKey(key)) return@synchronized false
        if (File(directory, key).isFile) return@synchronized true
        forget(key)
        false
    }

    internal fun hasRoomForWarmup(replacing: Boolean): Boolean = synchronized(lock) {
        index()
        (replacing || entries.size < maxEntries && total < maxBytes) &&
            (!directory.exists() || directory.usableSpace > 256L * 1024 * 1024)
    }

    internal fun read(origin: String, id: Int, permit: ThumbnailPermit): ByteArray? = synchronized(lock) {
        index()
        val key = name(origin, id, permit)
        val length = entries[key] ?: return@synchronized null
        val file = File(directory, key)
        try {
            require(length in 29L..(MAX_JPEG + 28L) && file.length() == length)
            val bytes = file.readBytes()
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(permit.key, "AES"), GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD("${permit.owner}|$id|${permit.tag}".toByteArray())
            cipher.doFinal(bytes, 12, bytes.size - 12).also {
                val now = System.currentTimeMillis()
                if (now - file.lastModified() > 60_000L) file.setLastModified(now)
            }
        } catch (_: Exception) {
            forget(key)
            file.delete()
            null
        }
    }

    internal fun write(origin: String, id: Int, permit: ThumbnailPermit, data: ByteArray, expectedEpoch: Long,
                       warmOnly: Boolean = false): Boolean = synchronized(lock) {
        if (epoch != expectedEpoch || data.isEmpty() || data.size > MAX_JPEG ||
            data.size + 28 > maxBytes || maxEntries < 1) return@synchronized false
        try {
            index()
            directory.mkdirs()
            val key = name(origin, id, permit)
            if (warmOnly && (total + data.size + 28 > maxBytes || entries.size >= maxEntries)) return@synchronized false
            if (directory.usableSpace < 64L * 1024 * 1024) return@synchronized false
            val iv = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(permit.key, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD("${permit.owner}|$id|${permit.tag}".toByteArray())
            val temporary = File.createTempFile("thumb-", ".tmp", directory)
            try {
                temporary.outputStream().use { it.write(iv); it.write(cipher.doFinal(data)) }
                if (!temporary.renameTo(File(directory, key))) return@synchronized false
            } finally { temporary.delete() }
            forget(key)
            val size = data.size + 28L
            entries[key] = size
            total += size
            trim()
            entries.containsKey(key)
        } catch (_: Exception) { false }
    }

    fun clear() = synchronized(lock) {
        epoch++
        entries.clear()
        total = 0
        indexed = true
        directory.listFiles()?.forEach { it.delete() }
        Unit
    }

    fun sizeBytes(): Long = synchronized(lock) { index(); total }

    companion object {
        const val MAX_JPEG = 2 * 1024 * 1024
        private val random = SecureRandom()
    }
}

internal class ThumbnailInterceptor(
    private val cache: ThumbnailCache,
    private val origin: () -> String,
    private val sessionEpoch: () -> Long,
    private val grid: GridThumbnails? = null,
    private val verify: (Int) -> ThumbnailPermit,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request=chain.request();val server=origin()
        val match=Regex("^/media/(\\d+)/thumbnail$").matchEntire(request.url.encodedPath)
        if (request.method!="GET" || match==null || request.url.resolve("/")?.toString()?.trimEnd('/') != server) return chain.proceed(request)
        val id=match.groupValues[1].toInt();val generation=sessionEpoch();val cacheEpoch=cache.epoch
        grid?.image(id, request.url.queryParameter("v"))?.let { jpeg ->
            if (sessionEpoch() != generation || origin() != server) throw IOException("Сессия изменилась")
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").header("Cache-Control", "no-store")
                .header("Content-Type", "image/jpeg").body(jpeg.toResponseBody("image/jpeg".toMediaType())).build()
        }
        // Compatibility with earlier servers that do not send a complete account manifest.
        val permit=verify(id)
        fun current() = sessionEpoch()==generation && origin()==server
        if(!current()) throw IOException("Сессия изменилась")
        val hit=cache.read(server,id,permit)
        if(hit!=null){if(!current())throw IOException("Сессия изменилась");return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").header("Cache-Control","no-store").body(hit.toResponseBody("image/jpeg".toMediaType())).build()}
        val response=chain.proceed(request)
        if(!response.isSuccessful)return response
        val bytes=response.use { val body=it.body?:throw IOException("Пустая миниатюра");body.source().request(400L*1024+1);if(body.source().buffer.size>400L*1024)throw IOException("Слишком большая миниатюра");body.bytes() }
        // A concurrent edit, hide, removal or logout may invalidate the first verification.
        val fresh=verify(id)
        if(!current() || fresh.owner!=permit.owner || fresh.tag!=permit.tag)throw IOException("Фотография изменилась, обнови медиатеку")
        cache.write(server,id,permit,bytes,cacheEpoch)
        if(!current())throw IOException("Сессия изменилась")
        return response.newBuilder().header("Cache-Control","no-store").removeHeader("Content-Length").removeHeader("Content-Encoding").body(bytes.toResponseBody("image/jpeg".toMediaType())).build()
    }
}
