package com.voiceime.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.voiceime.R
import kotlin.math.min

/**
 * The app surface's switch: a 40 × 22dp track with a 16dp thumb, inset 3dp.
 *
 * Why not `MaterialSwitch`. Material's switch is 52 × 32dp with a 24dp thumb and a
 * state layer that paints a 40dp halo around the thumb; on a 72dp row it becomes
 * the tallest thing on the screen and the eye goes to the control instead of the
 * label. It also derives its colours from the theme's component tokens, which is
 * exactly the coupling [Theme.VoiceIme] no longer wants for this surface.
 *
 * So this is ~90 lines: two rounded rectangles and a circle, animated on the one
 * axis that matters. It draws no state layer of its own, because the *row* owns
 * the ripple — the whole row is the target (M3: "tapping anywhere on the row
 * toggles it"), and a control with its own halo beside a row with its own ripple
 * gives a tap two visible answers.
 *
 * Not `android.widget.Switch`: minSdk is 26 and the platform switch's track is a
 * nine-patch with its own metrics at every density.
 *
 * Accessibility is on the parent row, not here — see `SettingsActivity.bindSwitch`
 * — because the row is the target. This view reports `clickable=false` so a
 * screen reader announces one node, not two.
 */
class SwitchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    companion object {
        private const val DURATION_MS = 180L
        private const val TRACK_W_DP = 40f
        private const val TRACK_H_DP = 22f
        private const val THUMB_DP = 16f
        private const val THUMB_INSET_DP = 3f
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private val trackRect = RectF()
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val trackOn = ContextCompat.getColor(context, R.color.app_switch_track_on)
    private val trackOff = ContextCompat.getColor(context, R.color.app_switch_track_off)
    private val thumbOn = ContextCompat.getColor(context, R.color.app_switch_thumb_on)
    private val thumbOff = ContextCompat.getColor(context, R.color.app_switch_thumb_off)

    /** 0 = off, 1 = on. Animated, and the only state the drawing reads. */
    private var fraction = 0f
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private var animator: ValueAnimator? = null

    /**
     * The logical state. Set this to move the switch; the listener is NOT invoked,
     * so a caller can reflect stored state without re-entering its own handler.
     */
    var isOn: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            animateTo(if (value) 1f else 0f)
        }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = dp(TRACK_W_DP).toInt() + paddingLeft + paddingRight
        val h = dp(TRACK_H_DP).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(
            resolveSize(w, widthMeasureSpec),
            resolveSize(h, heightMeasureSpec),
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val trackW = dp(TRACK_W_DP)
        val trackH = dp(TRACK_H_DP)
        val left = paddingLeft + (w - paddingLeft - paddingRight - trackW) / 2f
        val top = paddingTop + (h - paddingTop - paddingBottom - trackH) / 2f
        trackRect.set(left, top, left + trackW, top + trackH)
    }

    override fun onDraw(canvas: Canvas) {
        val radius = trackRect.height() / 2f
        trackPaint.color = blend(trackOff, trackOn, fraction)
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)

        val thumbR = dp(THUMB_DP) / 2f
        val inset = dp(THUMB_INSET_DP)
        val travel = trackRect.width() - 2 * inset - 2 * thumbR
        val cx = trackRect.left + inset + thumbR + travel * fraction
        val cy = trackRect.centerY()
        thumbPaint.color = blend(thumbOff, thumbOn, fraction)
        canvas.drawCircle(cx, cy, thumbR, thumbPaint)
    }

    /** Linear per-channel interpolation; the two endpoints are opaque hex values. */
    private fun blend(from: Int, to: Int, t: Float): Int {
        val u = min(1f, maxOf(0f, t))
        val a = (from ushr 24 and 0xFF) + ((to ushr 24 and 0xFF) - (from ushr 24 and 0xFF)) * u
        val r = (from ushr 16 and 0xFF) + ((to ushr 16 and 0xFF) - (from ushr 16 and 0xFF)) * u
        val g = (from ushr 8 and 0xFF) + ((to ushr 8 and 0xFF) - (from ushr 8 and 0xFF)) * u
        val b = (from and 0xFF) + ((to and 0xFF) - (from and 0xFF)) * u
        return (a.toInt() shl 24) or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
    }

    private fun animateTo(target: Float) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(fraction, target).apply {
            duration = DURATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { fraction = it.animatedValue as Float }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
