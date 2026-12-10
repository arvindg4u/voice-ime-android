package com.voiceime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.content.ContextCompat

/**
 * The take's text: the live hypothesis as a caption, over the transcript the take
 * has finalized.
 *
 * One take is one turn (ADR 0009), so this is not two lanes racing — the caption
 * is what the recogniser currently hypothesises and the text below it is what has
 * been finalized. The caption is replaced by each update and never committed; the
 * mode's buffer discipline lives in [NodalCaptionPolicy], not here.
 *
 * **Multi-line, by `StaticLayout`.** Wrapping, line breaking and ellipsis are
 * layout problems the framework already solves; hand-rolling them with
 * `drawText` gives one line that runs off the edge. Each layout is built in
 * [onSizeChanged] and cached, because building one allocates and `onDraw` must
 * not. Both blocks truncate from the **start**, so the newest words stay visible.
 *
 * **Height follows content** (`wrap_content`), so the strip grows to the lines it
 * actually needs instead of clipping them. Landscape is handled the way Android
 * handles it elsewhere in this app — a `values-land/` resource — rather than by
 * branching on `Configuration.ORIENTATION_LANDSCAPE` in code, which would put a
 * layout decision in the wrong layer.
 *
 * Why a hand-drawn view rather than nested `TextView`s: the IME window runs under
 * `Theme.DeviceDefault.InputMethod`, where the layout cannot reference `?attr/` or
 * Material 3 — and system widgets would still need a theme to size themselves.
 *
 * The service owns state. This view holds two strings and lays them out.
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
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.ime_nodal_sand, DEFAULT_TEXT)
        textSize = sp(TEXT_SP)
    }

    private val captionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.ime_nodal_sand_dim, DEFAULT_CAPTION)
        textSize = sp(CAPTION_SP)
        // The caption is provisional, so it is italic against the text's roman —
        // a distinction that survives at small sizes, unlike a weight change, and
        // one the plate's own provisional/settled vocabulary already established.
        typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
    }

    /** Cached layouts; rebuilt only when the text or the width changes. */
    private var textLayout: StaticLayout? = null
    private var captionLayout: StaticLayout? = null

    /** Width the cached layouts were built for, to detect a reflow. */
    private var laidOutWidth = 0

    /** Vertical gap between the caption block and the text block. */
    private val blockGap = dp(BLOCK_GAP_DP)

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
     * user's font-scale setting and any per-display density override.
     */
    private fun sp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    /** Replace the finalized text for this take. */
    fun setText(value: String) {
        if (value == text) return
        text = value
        rebuildLayouts()
        requestLayout()
        invalidate()
    }

    /**
     * Replace the caption. A value that merely repeats the committed text clears
     * it instead — see [NodalCaptionPolicy.shouldShowCaption], where that decision
     * is tested.
     */
    fun setCaption(value: String) {
        val next = if (NodalCaptionPolicy.shouldShowCaption(value, text)) {
            NodalCaptionPolicy.captionFor(value)
        } else {
            ""
        }
        if (next == caption) return
        caption = next
        rebuildLayouts()
        requestLayout()
        invalidate()
    }

    /** Clear both lines — the take is over, or the field changed. */
    fun reset() {
        if (text.isEmpty() && caption.isEmpty()) return
        text = ""
        caption = ""
        rebuildLayouts()
        requestLayout()
        invalidate()
    }

    /**
     * Content height: the caption block, the gap, then the text block. Reported
     * through `wrap_content` so the strip grows with the lines it needs rather
     * than clipping them at a fixed dimension.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val avail = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        if (avail != laidOutWidth) {
            laidOutWidth = avail
            rebuildLayouts()
        }
        val contentHeight = contentHeightPx() + paddingTop + paddingBottom
        setMeasuredDimension(width, resolveSize(contentHeight, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // A width change reflows the text; a same-width size change does not.
        val avail = (w - paddingLeft - paddingRight).coerceAtLeast(1)
        if (avail != laidOutWidth) {
            laidOutWidth = avail
            rebuildLayouts()
        }
    }

    /**
     * Build the two layouts. Called from measure and from a text change — never
     * from `onDraw`, which is the whole reason the layouts are cached.
     */
    private fun rebuildLayouts() {
        val avail = laidOutWidth.coerceAtLeast(1)
        textLayout = text.takeIf { it.isNotEmpty() }?.let { layout(it, textPaint, avail) }
        captionLayout = caption.takeIf { it.isNotEmpty() }?.let { layout(it, captionPaint, avail) }
    }

    /**
     * One wrapped block, truncated from the start when it exceeds [maxLines] so
     * the newest words are the ones that survive. `TextUtils.TruncateAt.START` is
     * the framework's own tail-follow behaviour, which is the same choice the
     * status text made with `ellipsize="start"`.
     */
    private fun layout(source: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder
            .obtain(source, 0, source.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setMaxLines(maxLinesFor(width))
            .setEllipsize(TextUtils.TruncateAt.START)
            .build()

    /**
     * Fewer lines when there is less room to give. Portrait has height to spare
     * and a narrow width, so it takes more lines; landscape is the reverse.
     * The threshold is the view's own width, not the device's orientation, so a
     * multi-window split behaves like the narrow surface it is.
     */
    private fun maxLinesFor(width: Int): Int =
        if (width < dp(WIDE_THRESHOLD_DP)) NARROW_MAX_LINES else WIDE_MAX_LINES

    private fun contentHeightPx(): Int {
        val textHeight = textLayout?.height ?: 0
        val captionHeight = captionLayout?.height ?: 0
        if (textHeight == 0 && captionHeight == 0) return 0
        if (captionHeight == 0) return textHeight
        if (textHeight == 0) return captionHeight
        return captionHeight + blockGap.toInt() + textHeight
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val top = paddingTop.toFloat()
        var baseline = top

        // The text block, so it holds its place when the caption is absent.
        textLayout?.let { l ->
            canvas.save()
            canvas.translate(paddingLeft.toFloat(), baseline)
            l.draw(canvas)
            canvas.restore()
            baseline += l.height
        }
        captionLayout?.let { l ->
            if (textLayout != null) baseline += blockGap
            canvas.save()
            canvas.translate(paddingLeft.toFloat(), baseline)
            l.draw(canvas)
            canvas.restore()
        }
    }

    private companion object {
        const val TEXT_SP = 17f
        const val CAPTION_SP = 14f
        const val BLOCK_GAP_DP = 4f

        /** Below this width the block wraps to more lines (portrait, split view). */
        const val WIDE_THRESHOLD_DP = 520f
        const val NARROW_MAX_LINES = 3
        const val WIDE_MAX_LINES = 2

        // Mirror values/ime_colors.xml, for the unlikely case that a resource
        // lookup fails under the system input-method theme.
        const val DEFAULT_TEXT = 0xFFE8E0D0.toInt()
        const val DEFAULT_CAPTION = 0xFFA8A296.toInt()
    }
}