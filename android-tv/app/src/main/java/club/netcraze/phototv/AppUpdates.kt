package club.netcraze.phototv

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.Executors

/** Main-thread coordinator shared by the phone, TV library and TV welcome screen. */
internal class AppUpdates(private val app: Application) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val prefs = app.getSharedPreferences("lumi_update_reminder", Context.MODE_PRIVATE)
    private var foreground: Activity? = null
    private var prompt: UpdatePrompt? = null
    private var available: Updater.Info? = null
    private var permissionReturn: Updater.Info? = null
    private var checking = false
    private var downloading = false
    private var manual = false
    private var nextCheck = 0L
    private var cleaned = false
    private val tick = Runnable { checkOrPresent() }
    private var checkingToast: Toast? = null
    private val showChecking = Runnable {
        if (manual && checking && foreground != null) {
            checkingToast = Toast.makeText(app, R.string.update_checking, Toast.LENGTH_SHORT).also { it.show() }
        }
    }

    private fun stopCheckingMessage() {
        main.removeCallbacks(showChecking)
        checkingToast?.cancel()
        checkingToast = null
    }

    // Disabled only for isolated developer packages, never for the signed public beta.
    val enabled = app.packageName == UpdateFeed.UNIVERSAL_PACKAGE || app.packageName == UpdateFeed.CLASSIC_PACKAGE

    fun resume(activity: Activity) {
        if (!enabled || (activity !is MainActivity && activity !is MobileActivity && activity !is ConnectActivity)) return
        foreground = activity
        schedule(if (permissionReturn != null) 350 else 1700)
    }

    fun pause(activity: Activity) {
        if (foreground !== activity) return
        main.removeCallbacks(tick)
        foreground = null
        stopCheckingMessage()
        manual = false
        prompt?.close()
        prompt = null
    }

    fun checkNow() {
        if (!enabled || foreground == null || downloading || prompt != null) return
        manual = true
        stopCheckingMessage()
        main.postDelayed(showChecking, 750)
        main.removeCallbacks(tick)
        if (!checking) check()
    }

    private fun schedule(delay: Long) {
        main.removeCallbacks(tick)
        if (foreground != null) main.postDelayed(tick, delay.coerceAtLeast(1L))
    }

    private fun checkOrPresent() {
        val activity = foreground ?: return
        if (activity.isDestroyed || activity.isFinishing || prompt != null || downloading || checking) return
        val afterPermission = permissionReturn
        if (afterPermission != null) {
            permissionReturn = null
            if (canInstall()) download(afterPermission, null)
            else {
                later(afterPermission)
                toast("Установка не разрешена. Обновление можно повторить из профиля.")
            }
            return
        }
        val remaining = nextCheck - SystemClock.elapsedRealtime()
        if (remaining <= 0) { check(); return }
        val info = available
        if (info == null) { schedule(remaining); return }
        if (!manual && !UpdateTiming.canPrompt(info.versionCode, prefs.getInt("code", -1),
                prefs.getLong("when", 0), System.currentTimeMillis())) {
            schedule(remaining)
            return
        }
        if (!activity.hasWindowFocus()) { schedule(2500); return }
        fun present(safe: Boolean) {
            if (activity !== foreground || activity.isFinishing || activity.isDestroyed ||
                available !== info || checking || downloading || prompt != null) return
            if (!safe || !activity.hasWindowFocus()) { schedule(5000); return }
            manual = false
            prompt = UpdatePrompt(activity, info, {
                if (!downloading && foreground === activity) download(info, prompt)
            }, {
                if (prompt?.activity === activity) {
                    prompt = null
                    later(info)
                }
            })
        }
        when {
            manual -> present(true)
            activity is MobileActivity -> activity.canOfferUpdate(::present)
            activity is ConnectActivity -> present(activity.canOfferUpdate())
            activity is MainActivity -> present(activity.canOfferUpdate())
        }
    }

    private fun check() {
        checking = true
        io.execute {
            if (!cleaned) {
                runCatching { Updater.cleanInstalled(app) }
                cleaned = true
            }
            val result = runCatching { Updater.check(app) }
            main.post {
                checking = false
                stopCheckingMessage()
                val success = result.isSuccess
                nextCheck = SystemClock.elapsedRealtime() +
                    if (success) UpdateTiming.SUCCESS_MS else UpdateTiming.RETRY_MS
                available = result.getOrNull()
                if (available == null) {
                    if (manual && foreground != null) {
                        toast(if (success) app.getString(R.string.update_none)
                              else "Не удалось проверить обновления. Попробуй позже.")
                    }
                    manual = false
                }
                checkOrPresent()
            }
        }
    }

    private fun later(info: Updater.Info) {
        prefs.edit().putInt("code", info.versionCode).putLong("when", System.currentTimeMillis()).apply()
        schedule(nextCheck - SystemClock.elapsedRealtime())
    }

    private fun download(info: Updater.Info, accepted: UpdatePrompt?) {
        val activity = foreground ?: return
        if (downloading) return
        downloading = true
        accepted?.downloading(0)
        io.execute {
            val result = runCatching {
                // A cached APK is hashed and checked again after returning from Settings.
                Updater.download(app, info) { percent ->
                    main.post { if (prompt === accepted) accepted?.downloading(percent) }
                }
            }
            main.post {
                downloading = false
                if (foreground !== activity || activity.isFinishing || activity.isDestroyed ||
                    prompt !== accepted) {
                    schedule(1500)
                    return@post
                }
                accepted?.close()
                prompt = null
                val file = result.getOrNull()
                if (file == null) {
                    toast((result.exceptionOrNull() as? UpdateFailure)?.message ?: "Не удалось загрузить обновление")
                    later(info)
                } else openInstaller(activity, info, file)
            }
        }
    }

    private fun canInstall() = runCatching { app.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    private fun openInstaller(activity: Activity, info: Updater.Info, apk: File) {
        try {
            if (!canInstall()) {
                permissionReturn = info
                toast("Разреши установку приложений из Lumi и вернись назад.")
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")))
                return
            }
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("Lumi", uri)
            }
            activity.startActivity(intent)
            later(info)
        } catch (_: Exception) {
            permissionReturn = null
            later(info)
            toast("Не удалось открыть установку. Проверь разрешения Android для Lumi.")
        }
    }

    private fun toast(text: String) = Toast.makeText(app, text, Toast.LENGTH_LONG).show()
}
