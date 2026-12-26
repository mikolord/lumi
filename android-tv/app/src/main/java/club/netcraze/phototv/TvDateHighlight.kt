package club.netcraze.phototv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.recyclerview.widget.RecyclerView

/** Draw on currently visible cells only. A recycled tile never inherits a highlight. */
internal class TvDateHighlight(private val grid: RecyclerView) : RecyclerView.ItemDecoration() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private var animation: ValueAnimator? = null
    private var dates: TvTimelineIndex? = null
    private var group = -1
    private var adapter: RecyclerView.Adapter<*>? = null

    init { grid.addItemDecoration(this) }

    fun show(index: TvTimelineIndex, selected: Int) {
        clear()
        if (!ValueAnimator.areAnimatorsEnabled()) return
        dates = index
        group = selected
        adapter = grid.adapter
        animation = ValueAnimator.ofInt(0, 76, 63, 0).apply {
            duration = 1100
            addUpdateListener {
                paint.alpha = it.animatedValue as Int
                grid.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animator: Animator) {
                    dates = null
                    adapter = null
                    grid.invalidate()
                }
            })
            start()
        }
    }

    override fun onDrawOver(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val timeline = dates ?: return
        if (parent.adapter !== adapter) return
        val radius = 14 * grid.resources.displayMetrics.density
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(child)
            if (timeline.positionToStop.getOrNull(position) != group) continue
            canvas.drawRoundRect(child.x, child.y, child.x + child.width, child.y + child.height, radius, radius, paint)
        }
    }

    fun clear() { animation?.cancel(); animation = null }
}
