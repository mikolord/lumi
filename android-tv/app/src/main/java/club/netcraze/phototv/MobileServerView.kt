package club.netcraze.phototv

import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** No remote assets or permissions needed to choose a server. */
internal class MobileServerView(
    private val ui: MobileSurface,
    previous: String,
    private val onConnect: (String) -> Unit,
    private val onCancel: (() -> Unit)?
) : FrameLayout(ui.activity) {
    private val message = ui.label("", 14, ui.red)
    private val input = EditText(context)
    private val results = ui.column()
    private val discover = ui.button("Найти в локальной сети", glyph = R.drawable.ic_lumi_wifi) { scan() }
    private var cancelScan: (() -> Unit)? = null
    private var generation = 0

    init {
        with(ui) {
            setBackgroundColor(canvas)
            val scroll = ScrollView(context).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
            val center = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(28), dp(24), dp(28))
            }
            val content = object : LinearLayout(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val width = minOf(dp(450), MeasureSpec.getSize(widthMeasureSpec))
                    super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
                }
            }.apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            content.addView(ImageView(context).apply {
                setImageResource(R.drawable.lumi_logo_art)
                background = rounded(Color.WHITE, 23)
                clipToOutline = true
                elevation = dp(6).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(96), dp(96)))
            content.addView(label("Lumi", 42, ink, true).apply {
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                letterSpacing = -0.045f
            }, params(top = 16))
            content.addView(label("Подключись к своей медиатеке", 17, secondary).apply {
                gravity = Gravity.CENTER
            }, params(top = 7))
            val address = group(content, 36)
            address.setPadding(dp(16), dp(15), dp(12), dp(9))
            address.addView(label("Адрес сервера", 13, secondary, true))
            input.apply {
                hint = "https://photos.example.com"
                contentDescription = "Адрес сервера Lumi"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                isSingleLine = true
                imeOptions = EditorInfo.IME_ACTION_GO
                setText(previous)
                setSelection(text.length)
                textSize = 17f
                setTextColor(ink)
                setHintTextColor(secondary)
                setPadding(0, 0, 0, 0)
                background = null
                setOnEditorActionListener { _, action, _ ->
                    if (action == EditorInfo.IME_ACTION_GO) { submit(); true } else false
                }
            }
            address.addView(input, params(44))
            message.visibility = GONE
            message.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            content.addView(message, params(top = 12))
            content.addView(button("Подключиться", true) { submit() }, params(top = 18))
            content.addView(discover, params(top = 12))
            content.addView(results, params())
            if (onCancel != null) {
                content.addView(button("Вернуться в медиатеку") { onCancel.invoke() }.apply {
                    background = null
                    setTextColor(accent)
                }, params(top = 8))
            }
            center.addView(content, params())
            scroll.addView(center, ViewGroup.LayoutParams(-1, -2))
            addView(scroll, LayoutParams(-1, -1))
        }
    }

    fun returnToLibrary(): Boolean {
        val action = onCancel ?: return false
        action()
        return true
    }

    private fun submit() {
        val server = try { MobilePolicy.origin(input.text.toString()) }
        catch (error: IllegalArgumentException) { showError(error.message ?: "Проверь адрес сервера"); return }
        context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
        onConnect(server)
    }

    fun showError(text: String) {
        message.setTextColor(ui.red)
        message.text = text
        message.visibility = VISIBLE
    }

    fun stopDiscovery() {
        generation++
        cancelScan?.invoke()
        cancelScan = null
        discover.text = "Найти в локальной сети"
        discover.isEnabled = true
    }

    private fun scan() {
        if (cancelScan != null) return
        val request = ++generation
        results.removeAllViews()
        message.visibility = GONE
        discover.text = "Ищем сервер…"
        discover.isEnabled = false
        cancelScan = Discovery.scan(context, onResult = { url ->
            post {
                if (request != generation || !isAttachedToWindow) return@post
                results.addView(ui.button(url, glyph = R.drawable.ic_lumi_globe) {
                    input.setText(url)
                    input.setSelection(url.length)
                    message.visibility = GONE
                    input.requestFocus()
                }, ui.params(top = 10))
            }
        }, onDone = {
            post {
                if (request != generation || !isAttachedToWindow) return@post
                stopDiscovery()
                if (results.childCount == 0) showError("Сервер не найден. Проверь Wi-Fi или введи адрес вручную.")
            }
        })
    }

    override fun onDetachedFromWindow() {
        stopDiscovery()
        super.onDetachedFromWindow()
    }
}
