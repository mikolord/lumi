package club.netcraze.phototv

import org.json.JSONObject

/** The two signing identities must never receive each other's APK. */
internal object UpdateFeed {
    const val UNIVERSAL_PACKAGE = "club.netcraze.lumi.beta"
    const val CLASSIC_PACKAGE = "club.netcraze.lumi"
    const val ROOT = "https://raw.githubusercontent.com/mikolord/lumi/tv-updates"
    const val ANDROID_PATH = "android/version.json"
    private const val RELEASES = "https://github.com/mikolord/lumi/releases/download"
    private val versionPattern = Regex("""[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?""")
    private val checksumPattern = Regex("[0-9a-fA-F]{64}")

    fun url(packageName: String, classicBase: String = ROOT): String = when (packageName) {
        UNIVERSAL_PACKAGE -> "$ROOT/$ANDROID_PATH"
        CLASSIC_PACKAGE -> "$classicBase/tv/version.json"
        else -> throw UpdateFailure("Для этой сборки нет канала обновлений")
    }

    fun parse(body: String, packageName: String, installed: Int, classicBase: String = ROOT): Updater.Info? {
        val json = JSONObject(body.removePrefix("\uFEFF"))
        val code = json.opt("versionCode") as? Int ?: throw UpdateFailure("Некорректный номер сборки")
        val version = json.optString("versionName", "")
        val hash = json.optString("sha256", "")
        val target = json.optString("applicationId", "")
        val asset = json.optString("url", "")
        if (code <= 0 || version.length > 64 || !versionPattern.matches(version) || !checksumPattern.matches(hash))
            throw UpdateFailure("Не удалось проверить описание обновления")
        val url = when (packageName) {
            UNIVERSAL_PACKAGE -> {
                if (target != packageName || asset != "$RELEASES/android-v$version/lumi-android-$version.apk")
                    throw UpdateFailure("Обновление предназначено для другой сборки Lumi")
                asset
            }
            CLASSIC_PACKAGE -> {
                if (target.isNotEmpty() && target != packageName)
                    throw UpdateFailure("Обновление предназначено для другой сборки Lumi")
                when {
                    asset.startsWith("https://") -> asset
                    asset.startsWith("/") && !asset.startsWith("//") -> classicBase + asset
                    else -> throw UpdateFailure("Неверная ссылка на обновление")
                }
            }
            else -> throw UpdateFailure("Для этой сборки нет канала обновлений")
        }
        if (code <= installed) return null
        return Updater.Info(code, version, url, json.optString("notes", "").trim().take(500), hash)
    }
}

/** Times of day only matter for a persisted snooze. Network throttling uses elapsed time. */
internal object UpdateTiming {
    const val SUCCESS_MS = 6 * 60 * 60 * 1000L
    const val RETRY_MS = 15 * 60 * 1000L
    const val LATER_MS = 24 * 60 * 60 * 1000L

    fun canPrompt(code: Int, deferredCode: Int, deferredAt: Long, now: Long) =
        code != deferredCode || now < deferredAt || now - deferredAt >= LATER_MS
}
