package club.netcraze.phototv

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Обновления напрямую из публичного GitHub.
 * APK проверяется по SHA-256, package ID, версии и подписи.
 * Проверка не отправляет на GitHub данные аккаунта или медиатеки.
 */
object Updater {

    private const val PREFS = "photo_tv_updates"
    private const val DEFAULT_FEED = UpdateFeed.ROOT
    private const val LEGACY_NAS_FEED = "http://192.168.1.3:8100"
    private const val LEGACY_FEED = "http://192.168.1.10:8099"

    data class Info(val versionCode: Int, val versionName: String, val url: String, val notes: String, val sha256:String)

    fun feedBase(context: Context): String {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = preferences.getString("feed", DEFAULT_FEED)?.trimEnd('/')
        return if (stored.isNullOrBlank() || stored == LEGACY_FEED || stored == LEGACY_NAS_FEED) DEFAULT_FEED else stored
    }

    private val client = OkHttpClient.Builder()
        .followSslRedirects(false)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun check(context: Context): Info? {
        val base = feedBase(context)
        val address = UpdateFeed.url(context.packageName, base)
        val request = Request.Builder().url(address)
            .header("Cache-Control", "no-cache")
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("Пустой ответ сервера обновлений")
            // Bound even chunked or compressed replies before decoding JSON.
            val source = body.source()
            if (source.request(64 * 1024L + 1)) throw IOException("Слишком большой ответ")
            UpdateFeed.parse(source.readUtf8(), context.packageName, BuildConfig.VERSION_CODE, base)
        }
    }

    /** Only Lumi's own update downloads live under this cache directory. */
    fun cleanInstalled(context: Context) {
        File(context.cacheDir, "apk").listFiles()?.forEach { file ->
            val code = Regex("""rc-foto-([0-9]+)\.apk(?:\.part)?""").matchEntire(file.name)
                ?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
            if (code <= BuildConfig.VERSION_CODE || file.name.endsWith(".part")) file.delete()
        }
    }

    /** Скачивает APK в кеш, вызывая onProgress с процентами 0..100. */
    @Throws(IOException::class)
    fun download(context: Context, info: Info, onProgress: (Int) -> Unit): File {
        return UpdateDownload.fetch(client, context.cacheDir, info.url, info.versionCode, info.sha256, onProgress) { file ->
            validateArchive(context, info, file)
        }
    }

    @Suppress("DEPRECATION")
    internal fun validateArchive(context: Context, info: Info, file: File) {
        val manager = context.packageManager
        // Read both forms: some TV firmware exposes only the legacy signatures array.
        val flags = android.content.pm.PackageManager.GET_SIGNATURES or
            (if (android.os.Build.VERSION.SDK_INT >= 28) android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES else 0)
        val installed = manager.getPackageInfo(context.packageName, flags)
        val archive = manager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw UpdateFailure("Не удалось прочитать APK обновления")
        if (archive.packageName != context.packageName)
            throw UpdateFailure("APK предназначен для другого приложения")
        val code = if (android.os.Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        if (code <= BuildConfig.VERSION_CODE || code != info.versionCode.toLong() || archive.versionName != info.versionName)
            throw UpdateFailure("Версия APK не совпадает с описанием обновления")
        fun signatures(value: android.content.pm.PackageInfo): Set<String> {
            val modern = if (android.os.Build.VERSION.SDK_INT >= 28) value.signingInfo?.apkContentsSigners.orEmpty() else emptyArray()
            val certs = modern.ifEmpty { value.signatures.orEmpty() }
            return certs.map { UpdateDownload.hash(it.toByteArray()) }.toSet()
        }
        val current = signatures(installed)
        val incoming = signatures(archive)
        if (current.isEmpty() || incoming.isEmpty())
            throw UpdateFailure("Не удалось проверить подпись обновления")
        if (current != incoming)
            throw UpdateFailure("Подпись обновления отличается от установленной версии")
    }
}
