package club.netcraze.phototv

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/** One decision and progress model, presented as a phone sheet or a remote-friendly TV card. */
internal class UpdatePrompt(
    val activity: Activity,
    info: Updater.Info,
    onAccept: () -> Unit,
    onLater: () -> Unit
) {
    private val tv = activity !is MobileActivity
    private val ui = MobileSurface(activity, (activity as? MobileActivity)?.updateLightTheme == true)
    private val dialog: Dialog
    private val message: TextView
    private val progress: ProgressBar
    private val actions: LinearLayout

    init {
        with(ui) {
            val title = "Доступно обновление"
            val versions = "Lumi  ${BuildConfig.VERSION_NAME}  →  ${info.versionName}"
            val body: LinearLayout
            val show: () -> Unit
            if (tv) {
                dialog = Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar)
                dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
                val content = column().apply {
                    setPadding(dp(26), dp(24), dp(26), dp(24))
                    setBackgroundResource(R.drawable.tv_panel)
                }
                content.addView(label(title, 25, ink, true))
                content.addView(label(versions, 15, secondary), params(top = 8))
                body = column()
                val scroll = ScrollView(activity).apply { addView(body) }
                content.addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f))
                dialog.setContentView(content)
                dialog.window?.apply {
                    setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                    setDimAmount(.58f)
                    addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                }
                show = {
                    dialog.show()
                    dialog.window?.setLayout(minOf(dp(470), activity.resources.displayMetrics.widthPixels - dp(50)), -2)
                }
            } else {
                val sheet = Sheet(title, versions)
                dialog = sheet.dialog
                body = sheet.body
                show = sheet::show
            }
            message = label(info.notes.ifBlank { "Новая версия готова к установке." }, 16)
            body.addView(message, params(top = 14))
            progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                isIndeterminate = true
                visibility = View.GONE
            }
            body.addView(progress, params(height = 6, top = 14))
            actions = LinearLayout(activity).apply {
                gravity = Gravity.CENTER
                orientation = if (tv) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            }
            body.addView(actions, params(top = 22))
            val accept = button("Обновить", true) { onAccept() }
            val later = button("Позже") { dialog.cancel() }
            if (tv) {
                accept.setBackgroundResource(R.drawable.tv_primary)
                later.setBackgroundResource(R.drawable.tv_control)
                actions.addView(later, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(7) })
                actions.addView(accept, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(7) })
            } else {
                actions.addView(accept, params())
                actions.addView(later, params(top = 10))
            }
            // The grabber on the phone dismisses directly, while Back cancels the dialog.
            dialog.setOnDismissListener { onLater() }
            show()
            if (tv) accept.requestFocus()
        }
    }

    fun downloading(percent: Int) {
        progress.visibility = View.VISIBLE
        progress.isIndeterminate = percent <= 0
        progress.progress = percent.coerceIn(0, 100)
        message.text = when {
            percent >= 99 -> "Проверяем обновление…"
            percent > 0 -> "Загружаем обновление · $percent%"
            else -> "Загружаем обновление…"
        }
        // Back or a swipe can hide the download, but cannot approve an install.
        actions.visibility = View.GONE
    }

    fun close() {
        dialog.setOnDismissListener(null)
        dialog.dismiss()
    }
}
