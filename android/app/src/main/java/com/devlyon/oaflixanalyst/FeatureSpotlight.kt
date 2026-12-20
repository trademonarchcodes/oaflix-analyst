package com.devlyon.oaflixanalyst

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * A decor-level overlay. The original target remains in the view hierarchy and
 * receives its normal touch events; the overlay never simulates a click.
 * The target provider supplies window coordinates and may return null while a
 * picker, scrolling container, or screen transition makes the target unavailable.
 */
internal class FeatureSpotlight(
    private val host: ViewGroup,
    private val target: () -> RectF?,
    private val title: String,
    private val instruction: String,
    private val accent: Int,
    private val mandatory: Boolean = false,
    private val onSkip: (() -> Unit)? = null,
    private val onClose: () -> Unit
) : FrameLayout(host.context), ViewTreeObserver.OnPreDrawListener {
    private val origin = IntArray(2)
    private val hole = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (n * density).roundToInt()
    private var completed = false
    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.rgb(22, 22, 27))
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), accent)
        }
        elevation = dp(12).toFloat()
    }
    private val message = TextView(context).apply {
        textSize = 14f; setTextColor(Color.WHITE); text = instruction
    }
    private val action = Button(context).apply {
        text = "Stop practice"
        if (mandatory || onSkip != null) visibility = GONE
        setOnClickListener { onClose() }
    }

    init {
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        panel.addView(TextView(context).apply {
            text = title; textSize = 17f; setTextColor(accent)
        })
        panel.addView(message)
        panel.addView(action)
        onSkip?.let { skip -> panel.addView(Button(context).apply { text = "Skip walkthrough"; setOnClickListener { skip() } }) }
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(16); rightMargin = dp(16)
        })
    }

    fun install() {
        host.addView(this, ViewGroup.LayoutParams(-1, -1))
        host.viewTreeObserver.addOnPreDrawListener(this)
    }

    fun finishAction() {
        completed = true
        message.text = "Action completed. Continue when you're ready."
        action.text = "Continue"
        action.visibility = VISIBLE
        invalidate()
    }

    fun remove() {
        if (host.viewTreeObserver.isAlive) host.viewTreeObserver.removeOnPreDrawListener(this)
        host.removeView(this)
    }

    override fun onPreDraw(): Boolean {
        getLocationInWindow(origin)
        val next = target()?.let { RectF(it).apply { offset(-origin[0].toFloat(), -origin[1].toFloat()) } }
        val previous = RectF(hole)
        hole.setEmpty()
        if (next != null && next.intersect(0f, 0f, width.toFloat(), height.toFloat())) hole.set(next)
        val layout=panel.layoutParams as LayoutParams
        val preferredWidth=(width-dp(32)).coerceAtLeast(dp(120)).coerceAtMost(dp(420))
        if (layout.width != preferredWidth) {layout.width=preferredWidth;panel.layoutParams=layout}
        val panelHeight = panel.height
        if (panelHeight > 0) {
            val lower = hole.bottom + dp(12)
            val upper = hole.top - panelHeight - dp(12)
            val sideRight=hole.right+dp(12)+preferredWidth<=width-dp(12)
            val sideLeft=hole.left-dp(12)-preferredWidth>=dp(12)
            val y = when {
                hole.isEmpty -> (height - panelHeight) / 2f
                lower + panelHeight <= height - dp(12) -> lower
                upper >= dp(12) -> upper
                sideRight || sideLeft -> (height-panelHeight)/2f
                else -> (height - panelHeight - dp(12)).toFloat()
            }.coerceAtLeast(0f)
            val x=when {
                hole.isEmpty || lower+panelHeight<=height-dp(12) || upper>=dp(12) -> (width-preferredWidth)/2f
                sideRight -> hole.right+dp(12)
                sideLeft -> hole.left-dp(12)-preferredWidth
                else -> (width-preferredWidth)/2f
            }
            if(panel.x!=x) panel.x=x
            if (panel.translationY != y) panel.translationY = y
        }
        if (previous != hole) invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        paint.color = 0xd9000000.toInt()
        paint.style = Paint.Style.FILL
        if (hole.isEmpty) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        } else {
            canvas.drawRect(0f, 0f, width.toFloat(), hole.top, paint)
            canvas.drawRect(0f, hole.bottom, width.toFloat(), height.toFloat(), paint)
            canvas.drawRect(0f, hole.top, hole.left, hole.bottom, paint)
            canvas.drawRect(hole.right, hole.top, width.toFloat(), hole.bottom, paint)
            paint.color = accent
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2).toFloat()
            canvas.drawRoundRect(hole, dp(8).toFloat(), dp(8).toFloat(), paint)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val inPanel = event.x >= panel.x && event.x <= panel.x + panel.width &&
                event.y >= panel.y && event.y <= panel.y + panel.height
            if (!inPanel && !completed && (hole.isEmpty || hole.contains(event.x, event.y))) return false
        }
        // The original hierarchy is only reachable through the spotlight.
        super.dispatchTouchEvent(event)
        return true
    }
}
