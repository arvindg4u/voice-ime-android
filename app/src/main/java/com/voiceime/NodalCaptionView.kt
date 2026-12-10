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
 * been finalized. The caption is replaced by each update and never committed.
 * Which updates are *writes* is [NodalCaptionPolicy]'s decision; the service
 * hands this view strings and nothing else.
 *
 * **Multi-line, by `StaticLayout`.** Wrapping, line breaking and ellipsis are
 * layout problems the framework already solves; hand-rolling them with
 * `drawText` gives one line that runs off the edge. Each layout is built when the
 * width or the text changes and cached, because building one allocates and
 * `onDraw` must not.
 *
 * **Truncation is from the start, on purpose.** `TruncateAt.START` keeps the
 * newest words visible and drops the oldest, which is the same choice the status
 * line makes with `ellipsize="start"`. The alternative — wrapping the whole thing
 * and letting the tail fall off — is the wrong end to lose.
 *
 * **The line budget is a resource, not a constant.** `ime_caption_max_lines` and
 * `ime_caption_max_caption_lines` come from `values/integers.xml`, and
 * `values-land/integers.xml` lowers both to 1. It is a resource override rather
 * than a branch on `Configuration.ORIENTATION_LANDSCAPE` because the platform
 * already selects qualifiers, and `InputMethodService` re-inflates the input view
 * on a configuration change — so the landscape view is constructed afresh with
 * the landscape values. A `dp` threshold in this file was the earlier design, and
 * it was wrong: it silently ignored `values-land` and turned a portrait phone
 * into a two-line surface.
 *
 * **Height is capped, because this is an IME.** Google's IME guidance ("Create an
 * input method", UI design considerations) requires that in non-fullscreen mode
 * the IME "leave sufficient space for the application to show the text field and
 * any associated context, so that no more than half the screen is occupied by the
 * IME". A transcript block that grows without bound is where that rule breaks, so
 * [onMeasure] derives the block's ceiling from the screen it is on and both the
 * measured height and the drawn height respect it. The `max_lines` budgets are
 * the most a block may take when the ceiling does not bind.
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
    private val blockGap = dp(BLOCK_GAP_DP).toInt()

    /**
     * Most lines either block may take. From `values/integers.xml`; landscape
     * overrides both to 1. `paint` line heights are per-paint and constant after
     * init, so both are resolved once.
     */
    private val declaredTextLines = intOr(R.integer.ime_caption_max_lines, FALLBACK_TEXT_LINES)
    private val declaredCaptionLines =
        intOr(R.integer.ime_caption_max_caption_lines, FALLBACK_CAPTION_LINES)

    private val textLineHeight = lineHeightOf(textPaint)
    private val captionLineHeight = lineHeightOf(captionPaint)

    /** Uniform line height, so a mixed block measures predictably. */
    private val lineHeight = maxOf(textLineHeight, captionLineHeight)

    /**
     * Lines either block currently draws. Set in [onMeasure] from the height
     * ceiling and read by [onDraw], so what is drawn is what was measured — a
     * block that drew more lines than it measured would be clipped mid-glyph.
     */
    private var textLines = declaredTextLines
    private var captionLines = declaredCaptionLines

    /** Cached block heights in px, so onDraw does no arithmetic on layouts. */
    private var textBlockHeight = 0
    private var captionBlockHeight = 0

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

    private fun intOr(resId: Int, fallback: Int): Int = try {
        resources.getInteger(resId).coerceAtLeast(1)
    } catch (e: Exception) {
        fallback
    }

    private fun dimenPx(resId: Int, fallbackDp: Float): Int = try {
        resources.getDimensionPixelSize(resId)
    } catch (e: Exception) {
        dp(fallbackDp).toInt()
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

    /** Distance from one baseline to the next for this paint. */
    private fun lineHeightOf(paint: Paint): Int {
        val fm = paint.fontMetrics
        return Math.ceil((fm.descent - fm.ascent).toDouble()).toInt().coerceAtLeast(1)
    }

    /** Replace the finalized text for this take. */
    fun setText(value: String) {
        if (value == text) return
        text = value
        rebuildLayouts()
        requestLayout()
        invalidate()
    }

    /**
     * Replace the caption. A value whose words the text already holds is dropped
     * — see [NodalCaptionPolicy.shouldShowCaption], where that decision is tested.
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
     * Content height, capped so the IME keeps the app above it usable.
     *
     * The ceiling is half the screen less the chrome this view sits under — its
     * own top margin, the status row, the plate and the transport bar. It is a
     * guard rail rather than an exact layout measurement: the block is the only
     * part of the keyboard whose height is unbounded, so it is the part that has
     * to yield.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val avail = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        if (avail != laidOutWidth) {
            laidOutWidth = avail
            rebuildLayouts()
        }
        applyLineBudget(budgetLinesFor(textBlockCeilingPx()))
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
     * How many lines of [lineHeight] fit in the ceiling, never fewer than one —
     * a zero-line block would make the keyboard look broken rather than compact.
     */
    private fun budgetLinesFor(ceilingPx: Int): Int =
        (ceilingPx / lineHeight).coerceAtLeast(1)

    /**
     * Half the screen, less everything this view does not own. The constants are
     * the fallbacks for dimens this view cannot resolve; the dimen lookups keep
     * it correct on tablets and in landscape, where those rows are smaller.
     *
     * The block gap is part of the overhead because it is drawn between the two
     * blocks: leaving it out would let the strip cross the half-screen line by
     * exactly one gap.
     */
    private fun textBlockCeilingPx(): Int {
        val half = resources.displayMetrics.heightPixels / 2
        val overhead = dimenPx(R.dimen.voice_row_spacing, FALLBACK_ROW_SPACING_DP) +
            ROOT_VERTICAL_PADDING_DP +
            STATUS_ROW_DP +
            dimenPx(R.dimen.voice_wave_height, FALLBACK_WAVE_HEIGHT_DP) +
            dimenPx(R.dimen.voice_transport_height, FALLBACK_TRANSPORT_HEIGHT_DP) +
            blockGap
        return (half - overhead).coerceAtLeast(dp(MIN_CEILING_DP).toInt())
    }

    /**
     * Fit the declared budgets inside the ceiling. The text gets the larger share
     * because it is the take's content; the caption is provisional and is the
     * first to give way.
     */
    private fun applyLineBudget(ceilingLines: Int) {
        val wanted = declaredTextLines + declaredCaptionLines
        if (wanted <= ceilingLines) {
            textLines = declaredTextLines
            captionLines = declaredCaptionLines
        } else {
            textLines = minOf(declaredTextLines, ceilingLines).coerceAtLeast(1)
            captionLines = minOf(declaredCaptionLines, (ceilingLines - textLines).coerceAtLeast(0))
        }
        textBlockHeight = if (textLayout == null) 0 else textLines * lineHeight
        captionBlockHeight = if (captionLayout == null) 0 else captionLines * lineHeight
    }

    /**
     * Build the two layouts. Called from measure and from a text change — never
     * from `onDraw`, which is the whole reason the layouts are cached.
     */
    private fun rebuildLayouts() {
        val avail = laidOutWidth.coerceAtLeast(1)
        textLayout = text.takeIf { it.isNotEmpty() }
            ?.let { layout(it, textPaint, avail, declaredTextLines) }
        captionLayout = caption.takeIf { it.isNotEmpty() }
            ?.let { layout(it, captionPaint, avail, declaredCaptionLines) }
        applyLineBudget(budgetLinesFor(textBlockCeilingPx()))
    }

    /**
     * One wrapped block, truncated from the start when it exceeds [maxLines] so
     * the newest words are the ones that survive.
     *
     * Built at the declared budget, not the live one: a re-measure must be able
     * to *raise* the budget again when the ceiling widens, and rebuilding on every
     * measure would allocate on the layout path. `onDraw` clamps to the live
     * budget instead.
     */
    private fun layout(
        source: String,
        paint: TextPaint,
        width: Int,
        maxLines: Int,
    ): StaticLayout =
        StaticLayout.Builder
            .obtain(source, 0, source.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.START)
            .build()

    private fun contentHeightPx(): Int {
        if (textBlockHeight == 0 && captionBlockHeight == 0) return 0
        if (captionBlockHeight == 0) return textBlockHeight
        if (textBlockHeight == 0) return captionBlockHeight
        return captionBlockHeight + blockGap + textBlockHeight
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        val left = paddingLeft.toFloat()
        val clipRight = (width - paddingRight).toFloat()
        var baseline = paddingTop.toFloat()

        // The text block, so it holds its place when the caption is absent.
        if (textBlockHeight > 0) {
            textLayout?.drawClipped(canvas, left, baseline, clipRight, textBlockHeight)
            baseline += textBlockHeight
        }
        if (captionBlockHeight > 0) {
            if (textBlockHeight > 0) baseline += blockGap
            captionLayout?.drawClipped(canvas, left, baseline, clipRight, captionBlockHeight)
        }
    }

    /**
     * Draw one block inside its measured box. The clip is the point: a layout
     * built for the declared budget can be taller than the live one, and clipping
     * is cheaper and safer than rebuilding it on every measure.
     */
    private fun StaticLayout.drawClipped(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        blockHeight: Int,
    ) {
        val save = canvas.save()
        canvas.clipRect(left, top, right, top + blockHeight)
        canvas.translate(left, top)
        draw(canvas)
        canvas.restoreToCount(save)
    }

    private companion object {
        const val TEXT_SP = 17f
        const val CAPTION_SP = 14f
        const val BLOCK_GAP_DP = 4f

        /** Mirrors values/integers.xml when the resource lookup fails. */
        const val FALLBACK_TEXT_LINES = 3
        const val FALLBACK_CAPTION_LINES = 2

        /** Chrome the ceiling subtracts; mirrors the dimens the layout uses. */
        const val ROOT_VERTICAL_PADDING_DP = 8
        const val STATUS_ROW_DP = 48
        const val FALLBACK_ROW_SPACING_DP = 4f
        const val FALLBACK_WAVE_HEIGHT_DP = 40f
        const val FALLBACK_TRANSPORT_HEIGHT_DP = 56f

        /** Even against a stunted screen, a block worth reading — ~3 lines at 17sp. */
        const val MIN_CEILING_DP = 96f

        // Mirror values/ime_colors.xml, for the unlikely case that a resource
        // lookup fails under the system input-method theme.
        const val DEFAULT_TEXT = 0xFFE8E0D0.toInt()
        const val DEFAULT_CAPTION = 0xFFA8A296.toInt()
    }
}