package club.netcraze.phototv

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

/** Native screens use the same neutral surfaces and blue selection as the Lumi dock. */
internal class MobileSurface(val activity: Activity, val light: Boolean) {
    val canvas = if (light) 0xfff2f2f7.toInt() else 0xff080809.toInt()
    val panel = if (light) 0xfff4f4f8.toInt() else 0xff171719.toInt()
    val card = if (light) Color.WHITE else 0xff28282b.toInt()
    val ink = if (light) 0xff151518.toInt() else 0xfff6f6f9.toInt()
    val secondary = if (light) 0xff5d5d66.toInt() else 0xffb0b0b9.toInt()
    val accent = if (light) 0xff006dcb.toInt() else 0xff439eff.toInt()
    val yellow = if (light) 0xff996500.toInt() else 0xffffcc39.toInt()
    val red = if (light) 0xffc32927.toInt() else 0xffff8279.toInt()
    val edge = if (light) 0x17000000 else 0x24ffffff
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun dp(value: Int): Int = (value * activity.resources.displayMetrics.density).roundToInt()
    fun params(height: Int = -2, top: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, if (height < 0) height else dp(height)
    ).apply { topMargin = dp(top) }

    fun rounded(fill: Int, radius: Int = 20, outline: Boolean = false) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (outline) setStroke(maxOf(1, dp(1) / 2), edge)
    }

    fun label(value: String, size: Int = 15, color: Int = ink, bold: Boolean = false) =
        TextView(activity).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) typeface = medium
            includeFontPadding = false
            setLineSpacing(dp(2).toFloat(), 1f)
        }

    fun icon(resource: Int, tint: Int = accent) = ImageView(activity).apply {
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(tint)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    fun group(parent: LinearLayout, top: Int = 12) = column().also {
        it.background = rounded(card, 21)
        it.clipToOutline = true
        parent.addView(it, params(top = top))
    }

    fun button(value: String, primary: Boolean = false, glyph: Int = 0, onClick: () -> Unit) =
        Button(activity).apply {
            text = value
            isAllCaps = false
            textSize = 16f
            typeface = medium
            stateListAnimator = null
            setTextColor(if (primary) Color.WHITE else ink)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            minHeight = dp(52)
            gravity = Gravity.CENTER
            if (glyph != 0) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(glyph, 0, 0, 0)
                compoundDrawableTintList = ColorStateList.valueOf(if (primary) Color.WHITE else secondary)
                compoundDrawablePadding = dp(9)
            }
            background = RippleDrawable(
                ColorStateList.valueOf(0x24aaaaaa),
                rounded(if (primary) 0xff0778e8.toInt() else card, 28, !primary), null
            )
            setOnClickListener { onClick() }
        }

    fun row(
        parent: LinearLayout, iconId: Int, title: String, hint: String? = null,
        color: Int = ink, toggle: Boolean? = null, action: () -> Unit
    ): LinearLayout {
        if (parent.childCount > 0) {
            parent.addView(View(activity).apply { setBackgroundColor(edge) },
                LinearLayout.LayoutParams(-1, maxOf(1, dp(1) / 2)).apply { marginStart = dp(52) })
        }
        val line = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(12), dp(14), dp(12))
            background = RippleDrawable(ColorStateList.valueOf(0x24aaaaaa), null, ColorDrawable(Color.WHITE))
        }
        line.addView(icon(iconId, if (color == red) red else accent), LinearLayout.LayoutParams(dp(23), dp(23)))
        val labels = column()
        labels.addView(label(title, 16, color, true))
        if (!hint.isNullOrEmpty()) labels.addView(label(hint, 13, secondary), params(top = 4))
        line.addView(labels, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginStart = dp(13)
            marginEnd = dp(10)
        })
        if (toggle == null) {
            line.addView(icon(R.drawable.ic_lumi_next, secondary), LinearLayout.LayoutParams(dp(17), dp(17)))
            line.setOnClickListener { action() }
        } else {
            val control = Switch(activity).apply {
                isChecked = toggle
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                splitTrack = false
                switchMinWidth = dp(48)
                thumbTintList = null
                trackTintList = null
                thumbDrawable = android.graphics.drawable.InsetDrawable(
                    rounded(Color.WHITE, 13).apply { setSize(dp(24), dp(24)) }, dp(2)
                )
                trackDrawable = android.graphics.drawable.StateListDrawable().apply {
                    fun track(color: Int) = rounded(color, 15).apply { setSize(dp(48), dp(28)) }
                    addState(intArrayOf(android.R.attr.state_checked), track(0xff168cff.toInt()))
                    addState(intArrayOf(), track(if (light) 0xffb5b5bc.toInt() else 0xff66666b.toInt()))
                }
            }
            line.addView(control)
            line.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Switch::class.java.name
                    info.isCheckable = true
                    info.isChecked = control.isChecked
                }
            }
            line.setOnClickListener {
                control.toggle()
                action()
            }
        }
        parent.addView(line, params())
        return line
    }

    inner class Sheet(title: String, description: String? = null) {
        val dialog = Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar)
        val body = column()
        private val surface = column()
        init {
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setCanceledOnTouchOutside(true)
            val radii = FloatArray(8) { if (it < 4) dp(30).toFloat() else 0f }
            surface.background = rounded(panel).apply { cornerRadii = radii }
            surface.setPadding(dp(20), 0, dp(20), dp(16))
            val handle = LinearLayout(activity).apply { gravity = Gravity.CENTER }
            handle.addView(View(activity).apply { background = rounded(if (light) 0x38000000 else 0x4dffffff, 3) },
                LinearLayout.LayoutParams(dp(45), dp(5)))
            surface.addView(handle, params(32))
            val head = column()
            head.addView(label(title, 25, ink, true).apply { letterSpacing = -0.02f })
            if (!description.isNullOrEmpty()) head.addView(label(description, 14, secondary), params(top = 5))
            surface.addView(head, params())
            val scroll = ScrollView(activity).apply {
                isVerticalScrollBarEnabled = false
                addView(body)
            }
            surface.addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = dp(6) })
            dialog.setContentView(surface)
            dialog.window?.apply {
                setGravity(Gravity.BOTTOM)
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setDimAmount(0.52f)
                addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                if (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                    addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                setWindowAnimations(android.R.style.Animation_Dialog)
            }
            handle.contentDescription = "Закрыть"
            handle.setOnClickListener { dialog.dismiss() }
            var startY = 0f
            val drag = View.OnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { surface.animate().cancel(); startY = event.rawY }
                    MotionEvent.ACTION_MOVE -> surface.translationY = maxOf(0f, event.rawY - startY)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (event.actionMasked == MotionEvent.ACTION_UP && surface.translationY > dp(64)) {
                            surface.animate().translationY(surface.height.toFloat()).setDuration(170)
                                .withEndAction { dialog.dismiss() }.start()
                        } else {
                            surface.animate().translationY(0f).setDuration(160).start()
                            if (view == handle && event.actionMasked == MotionEvent.ACTION_UP &&
                                kotlin.math.abs(event.rawY - startY) < dp(6)) handle.performClick()
                        }
                    }
                }
                true
            }
            handle.setOnTouchListener(drag)
            head.setOnTouchListener(drag)
        }

        fun show() {
            if (activity.isFinishing || activity.isDestroyed) return
            dialog.show()
            val width = minOf(dp(540), activity.resources.displayMetrics.widthPixels)
            dialog.window?.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }
}
