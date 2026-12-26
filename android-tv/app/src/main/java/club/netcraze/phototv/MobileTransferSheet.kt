package club.netcraze.phototv

import android.graphics.drawable.ClipDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

internal class MobileTransferSheet(
    private val ui: MobileSurface,
    account: MobileAccount,
    wifiOnly: Boolean, cameraOnly: Boolean, automatic: Boolean,
    onPick: () -> Unit,
    onToggle: () -> Unit,
    onAutomatic: (Boolean) -> Unit,
    onCamera: (Boolean) -> Unit,
    onWifi: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onClearErrors: () -> Unit,
    onClearHistory: () -> Unit
) {
    val owner = account.queueKey
    private val sheet = ui.Sheet("Синхронизация", account.name.ifBlank { account.origin })
    val dialog = sheet.dialog
    private val title = ui.label("Проверяем очередь…", 17, ui.ink, true)
    private val percent = ui.label("", 16, ui.accent, true)
    private val stats = ui.label("", 14, ui.secondary)
    private val detail = ui.label("", 13, ui.secondary)
    private val progress = ProgressBar(ui.activity, null, android.R.attr.progressBarStyleHorizontal)
    private val toggle = ui.button("Приостановить", onClick = onToggle)
    private val errors = ui.label("", 14, ui.red)
    private val errorActions: LinearLayout
    private val history: LinearLayout
    private var wasPaused: Boolean? = null

    init {
        with(ui) {
            val body = sheet.body
            val state = group(body)
            state.setPadding(dp(16), dp(16), dp(16), dp(16))
            val line = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(percent)
            state.addView(line, params())
            progress.background = rounded(edge, 4)
            progress.clipToOutline = true
            progress.max = 100
            state.addView(progress, params(6, 12))
            state.addView(stats, params(top = 9))
            detail.maxLines = 2
            detail.ellipsize = android.text.TextUtils.TruncateAt.END
            state.addView(detail, params(top = 6))
            toggle.visibility = View.GONE
            body.addView(toggle, params(top = 12))
            body.addView(button("Добавить фото и видео", true, R.drawable.ic_lumi_upload, onPick), params(top = 12))
            val options = group(body, 19)
            var auto = automatic
            var camera = cameraOnly
            var wifi = wifiOnly
            row(options, R.drawable.ic_lumi_sync, "Автозагрузка", toggle = automatic) {
                auto = !auto
                onAutomatic(auto)
            }
            row(options, R.drawable.ic_lumi_camera, "Только камера", "Для автозагрузки", toggle = cameraOnly) {
                camera = !camera
                onCamera(camera)
            }
            row(options, R.drawable.ic_lumi_wifi, "Только Wi-Fi", toggle = wifiOnly) {
                wifi = !wifi
                onWifi(wifi)
            }
            body.addView(label("Время фоновой проверки выбирает Android. При ограниченном доступе загружаются только разрешённые фото и видео.", 13, secondary).apply {
                setPadding(dp(6), 0, dp(6), 0)
            }, params(top = 10))
            errors.visibility = View.GONE
            body.addView(errors, params(top = 16))
            errorActions = group(body).apply { visibility = View.GONE }
            row(errorActions, R.drawable.ic_lumi_sync, "Повторить загрузку", action = onRetry)
            row(errorActions, R.drawable.ic_lumi_close, "Убрать ошибки", action = onClearErrors)
            history = group(body).apply { visibility = View.GONE }
            row(history, R.drawable.ic_lumi_check, "Убрать завершённые", action = onClearHistory)
        }
    }

    fun show() = sheet.show()

    fun render(
        state: MobileQueueProgress, value: Int, paused: Boolean, active: Boolean, file: String,
        phase: String, errorText: String
    ) {
        val hasWork = state.pending > 0
        val tint = if (paused) ui.yellow else ui.accent
        title.text = when {
            paused -> "На паузе"
            active -> "Идёт загрузка"
            hasWork -> "Ожидает загрузки"
            state.errors > 0 -> "Есть ошибки"
            state.finished > 0 -> "Загрузка завершена"
            else -> "Очередь пуста"
        }
        percent.setTextColor(tint)
        percent.text = if (hasWork) "$value%" else ""
        progress.visibility = if (hasWork) View.VISIBLE else View.GONE
        if (wasPaused != paused) {
            progress.progressDrawable = ClipDrawable(ui.rounded(tint, 4), Gravity.START, ClipDrawable.HORIZONTAL)
            toggle.text = if (paused) "Продолжить загрузку" else "Приостановить"
            toggle.setTextColor(tint)
            wasPaused = paused
        }
        progress.setProgress(value, true)
        toggle.visibility = if (hasWork || paused) View.VISIBLE else View.GONE
        stats.text = when {
            hasWork -> "Готово ${state.batchFinished} из ${state.total}  ·  Осталось ${state.pending}"
            state.finished > 0 -> "Обработано ${state.finished}  ·  Повторов ${state.duplicates}"
            state.errors > 0 -> "Не удалось загрузить ${state.errors}"
            else -> "Можно выбрать файлы или включить автозагрузку."
        }
        detail.visibility = if (active && file.isNotEmpty()) View.VISIBLE else View.GONE
        detail.text = "$phase · $file"
        errors.text = errorText
        errors.visibility = if (errorText.isBlank()) View.GONE else View.VISIBLE
        errorActions.visibility = if (state.errors > 0) View.VISIBLE else View.GONE
        history.visibility = if (!hasWork && state.finished > 0) View.VISIBLE else View.GONE
    }
}
