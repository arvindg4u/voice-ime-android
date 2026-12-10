package com.voiceime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat

/**
 * The live take's text surface: a caption over the text it is producing.
 *
 * One take is one turn, so this view is not two lanes racing — the caption is
 * what the recogniser currently hypothesises ([NodalCaptionPolicy.captionFor])
 * and the text below it is what the take has finalized. The caption is replaced
 * by each update and never committed; the mode's buffer discipline lives in
 * [NodalCaptionPolicy], not here.
 *
 * Why a hand-drawn view rather than nested `TextView`s: the IME window runs under
 * `Theme.DeviceDefault.InputMethod`, where the layout cannot reference `?attr/` or
 * Material 3. Drawing both lines on one Canvas keeps the strip to a single view,
 * makes the caption's substitution a frame rather than a layout pass, and keeps
 * allocation out of `onDraw` — the same approach `NodalPlateView` and the waveform
 * before it use.
 *
 * The service owns state. This view holds two strings and draws them.
 */
class NodalCaptionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    /** The text the take has finalized. */
    private var text: String = ""

    /** The current hypothesis, or empty when there is nothing to show. */
    private var caption: String = ""

    /** Reused paints; onDraw must not allocate. */
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.ime_nodal_sand, DEFAULT_TEXT)
        textSize = sp(TEXT_SP)
    }

    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.ime_nodal_sand_dim, DEFAULT_CAPTION)
        textSize = sp(CAPTION_SP)
        // The caption is provisional, so it is set in italic against the text's
        // roman — a distinction that survives at small sizes, unlike a weight
        // change, and one the plate's own provisional/settled vocabulary already
        // established.
        typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
    }

    /** Cached layout metrics, recomputed only in onSizeChanged. */
    private var textBaseline = 0f
    private var captionBaseline = 0f

    init {
        // Decorative: the transport pill and status carry the state for assistive
        // tech, and a live-updating caption is the wrong thing to announce.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun color(resId: Int, fallback: Int): Int = try {
        ContextCompat.getColor(context, resId)
    } catch (e: Exception) {
        fallback
    }

    /**
     * sp → px. `TypedValue.applyDimension` rather than the `scaledDensity`
     * multiply: the field is deprecated, and this overload also respects the
     * user's font-scale setting and any per-display density override instead of
     * reading one raw metric.
     */
    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    /**
     * Replace the finalized text for this take. Called once per final, or once at
     * the end of a take with the whole transcript.
     */
    fun setText(value: String) {
        if (value == text) return
        text = value
        recomputeBaselines()
        invalidate()
    }

    /**
     * Replace the caption. Passing a value that merely repeats the committed text
     * clears it instead — see [NodalCaptionPolicy.shouldShowCaption], where the
     * decision is tested.
     */
    fun setCaption(value: String) {
        val next = if (NodalCaptionPolicy.shouldShowCaption(value, text)) {
            NodalCaptionPolicy.captionFor(value)
        } else {
            ""
        }
        if (next == caption) return
        caption = next
        recomputeBaselines()
        invalidate()
    }

    /** Clear both lines — the take is over, or the field changed. */
    fun reset() {
        if (text.isEmpty() && caption.isEmpty()) return
        text = ""
        caption = ""
        recomputeBaselines()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeBaselines()
    }

    /**
     * Anchor both lines to the bottom, so text grows upward from a fixed point
     * rather than the caption shoving the text around as it appears. A strip
     * whose content jumps while someone is speaking is distracting at exactly the
     * wrong moment.
     */
    private fun recomputeBaselines() {
        val bottom = height - paddingBottom
        textBaseline = bottom.toFloat()
        captionBaseline = textBaseline - (textPaint.textSize * CAPTION_LEADING)
    }

    /** One line, ellipsised from the start so the newest words stay visible. */
    private fun ellipsizeStart(source: String, paint: Paint, maxWidth: Float): String {
        if (maxWidth <= 0f || source.isEmpty()) return source
        if (paint.measureText(source) <= maxWidth) return source
        var start = 0
        while (start < source.length && paint.measureText(ELLIPSIS + source.substring(start)) > maxWidth) {
            start++
        }
        return ELLIPSIS + source.substring(start)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val avail = width - paddingLeft - paddingRight
        if (avail <= 0 || height <= 0) return

        // The text, so it holds its place when the caption is absent.
        if (text.isNotEmpty()) {
            canvas.drawText(ellipsizeStart(text, textPaint, avail.toFloat()), paddingLeft.toFloat(), textBaseline, textPaint)
        }
        if (caption.isNotEmpty()) {
            canvas.drawText(
                ellipsizeStart(caption, captionPaint, avail.toFloat()),
                paddingLeft.toFloat(),
                captionBaseline,
                captionPaint,
            )
        }
    }

    private companion object {
        const val TEXT_SP = 17f
        const val CAPTION_SP = 14f

        /** Gap between the caption's baseline and the text's, in text-heights. */
        const val CAPTION_LEADING = 1.35f

        const val ELLIPSIS = "…"

        // Mirror values/ime_colors.xml, for the unlikely case that a resource
        // lookup fails under the system input-method theme.
        const val DEFAULT_TEXT = 0xFFE8E0D0.toInt()
        const val DEFAULT_CAPTION = 0xFFA8A296.toInt()
    }
}