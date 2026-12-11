package com.voiceime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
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
 * **The block keeps the newest words, and says so with a leading ellipsis.** The
 * old design asked `TruncateAt.START` to do this and it silently did nothing on
 * multiple lines, so the block just grew. The tail is now trimmed in the source
 * before the layout is built — see [layoutTail].
 *
 * **The line budget is a resource, not a constant.** `ime_caption_max_lines` and
 * `ime_caption_max_caption_lines` come from `values/integers.xml`, and
 * `values-land/integers.xml` lowers both to 1. It is a resource override rather
 * than a branch on `Configuration.ORIENTATION_LANDSCAPE` because the platform
 * already selects qualifiers. The service caches the input view across a rotation
 * rather than re-inflating it, so the view is **not** reconstructed with the
 * landscape values — it calls [refreshResources] from the service's
 * `onConfigurationChanged` instead. Assuming a fresh construction was wrong and
 * is why landscape still wrapped to a second row. A `dp` threshold in this file
 * was the design before that, and it was wrong too: it silently ignored
 * `values-land` entirely.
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

    /**
     * The remembered cut for one block.
     *
     * Text only grows during a take, so the cut that fitted a moment ago usually
     * still fits. Reusing it means the common update builds one layout and returns:
     * the block does not move at all until it has to, and then moves by as few
     * characters as the overflow needs — which is the continuous slide the
     * single-line version had for free and this one has to be told to do.
     *
     * **One of these per block, not one shared.** The blocks are laid out with
     * different line budgets, so a cut that fitted the caption's budget says
     * nothing about where the text has to be cut — and a single shared pair also
     * compared the text's length against the caption's, which reset the hint on
     * every update. See [layoutTail].
     */
    private class TailHint(var start: Int = 0, var length: Int = 0)

    private val textHint = TailHint()
    private val captionHint = TailHint()

    /** Vertical gap between the caption block and the text block. */
    private val blockGap = dp(BLOCK_GAP_DP).toInt()

    /**
     * Most lines either block may take. From `values/integers.xml`; landscape
     * overrides both to 1. Re-read on a configuration change by
     * [refreshResources], because this view is cached across a rotation and would
     * otherwise keep the portrait values. Paint line heights are constant after
     * init, so those are resolved once.
     */
    private var declaredTextLines = intOr(R.integer.ime_caption_max_lines, FALLBACK_TEXT_LINES)
    private var declaredCaptionLines =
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
        // Resolve the width **first**, then derive the text width from it. Doing it
        // the other way round — reading the spec size, laying out for that, and only
        // then resolving — would rebuild twice and, when the resolved width differed,
        // lay the second time out against a width that still had the padding in it.
        // The parent may give less than the spec allows (a max-width cap, a
        // split-screen divider), and a real `wrap_content` view reports the lesser of
        // the two rather than claiming the spec's size back.
        val resolvedWidth = resolveSize(MeasureSpec.getSize(widthMeasureSpec), widthMeasureSpec)
        val avail = (resolvedWidth - paddingLeft - paddingRight).coerceAtLeast(1)
        if (avail != laidOutWidth) {
            laidOutWidth = avail
            rebuildLayouts()
        }
        applyLineBudget(budgetLinesFor(textBlockCeilingPx()))
        val contentHeight = contentHeightPx() + paddingTop + paddingBottom
        setMeasuredDimension(resolvedWidth, resolveSize(contentHeight, heightMeasureSpec))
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
            ?.let { layoutTail(it, textPaint, avail, declaredTextLines, textHint) }
        captionLayout = caption.takeIf { it.isNotEmpty() }
            ?.let { layoutTail(it, captionPaint, avail, declaredCaptionLines, captionHint) }
        applyLineBudget(budgetLinesFor(textBlockCeilingPx()))
    }

    /**
     * Re-read everything the configuration can change.
     *
     * The service caches the input view across a configuration change (it returns
     * the same instance from `onCreateInputView` rather than re-inflating, so the
     * system never holds a detached view), and that cache is what made landscape
     * wrong: the view kept the integer values it read from the **portrait**
     * resources, so `values-land/integers.xml` was never consulted and the strip
     * wrapped to extra rows. Google's guidance for an IME that handles
     * configuration changes itself is explicit — "all of these configuration
     * changes can impact the resource values seen by the application, so you will
     * generally need to re-retrieve all resources".
     *
     * The heights are deliberately not re-read: they come from the paints, whose
     * `textSize` in px is fixed at construction. Only the budgets are
     * configuration-dependent.
     */
    fun refreshResources() {
        val textBudget = intOr(R.integer.ime_caption_max_lines, FALLBACK_TEXT_LINES)
        val captionBudget = intOr(R.integer.ime_caption_max_caption_lines, FALLBACK_CAPTION_LINES)
        if (textBudget == declaredTextLines && captionBudget == declaredCaptionLines) return
        declaredTextLines = textBudget
        declaredCaptionLines = captionBudget
        rebuildLayouts()
        requestLayout()
        invalidate()
    }

    /**
     * One wrapped block for the **newest** words that fit, with a leading ellipsis
     * when earlier words were dropped.
     *
     * `TextUtils.TruncateAt.START` cannot do this, and the failure is silent. AOSP's
     * `StaticLayout` only start-ellipsizes when the layout is a single line:
     *
     * ```
     * // We only support start ellipsis on a single line
     * if (where == TextUtils.TruncateAt.START) {
     *     if (mMaximumVisibleLineCount == 1) { ... }
     *     else { Log.w(TAG, "Start Ellipsis only supported with one line"); }
     * }
     * ```
     *
     * `TextView` documents the same limit: "If setMaxLines has been used to set two
     * or more lines, only END and MARQUEE are supported (other ellipsizing types will
     * not do anything)". The single-line status text this replaced got that behaviour
     * for free; the multi-line block has to provide it.
     *
     * **Drop as few characters as will do, and remember where that was.** The wanted
     * motion is the old one — new words arriving at the end, old ones leaving the
     * start — and it has to be continuous. Two earlier attempts got the motion wrong:
     *
     * 1. Estimating the cut from `width / measureText("n")` and trimming in a few
     *    proportional steps. The estimate is poor for prose, the loop ran out of
     *    passes, and the layout's own end-ellipsis caught the overflow — an ellipsis
     *    at **both** ends, with the newest words inside the second one.
     * 2. Cutting at `getLineStart(lineCount - maxLines)`. Correct and cheap, but it
     *    always drops a **whole line** when the overflow was usually a few
     *    characters, so the block jumped a row at a time instead of sliding — the
     *    reported "completely hiding complete row".
     *
     * So: bisect for the *smallest* cut that fits, snap that cut forward to the next
     * word start so the block never opens on half a word, and keep the result as a
     * hint. Text only grows during a take, so the hint is usually still valid and the
     * common path builds **one** layout and returns — the text does not move until it
     * has to, and then moves by as little as possible. The word snap is the same rule
     * the floating overlay's live preview already used
     * (`FloatingMicPolicy.livePreviewTail`), so the two surfaces read alike.
     *
     * **The search range is the whole suffix, and it has to be.** A tempting upper
     * bound is `getLineStart(lineCount - maxLines)`, which fits the *bare* suffix;
     * but what is laid out is `ELLIPSIS + suffix`, and the ellipsis takes columns of
     * its own. On a one-line budget those columns are enough to wrap the suffix onto
     * a second line, so the "guaranteed to fit" bound could be the one value in a
     * range where **nothing** fits and the block spilled past its budget. Over the
     * full range the predicate is monotone — dropping more characters can never
     * need more lines — so a plain lower-bound bisect is correct and cannot miss.
     * The falling line count is what makes this cheap: the answer is usually just
     * past the hint.
     */
    private fun layoutTail(
        source: String,
        paint: TextPaint,
        width: Int,
        maxLines: Int,
        hint: TailHint,
    ): StaticLayout {
        if (source.isEmpty() || maxLines <= 0) return buildLayout(source, paint, width, maxLines)

        // The text got shorter — a new take, or a SMART replacement — so any
        // remembered cut is meaningless. Start again with nothing dropped.
        if (source.length < hint.length) hint.start = 0
        hint.length = source.length

        val whole = buildLayout(source, paint, width, maxLines)
        if (whole.lineCount <= maxLines) {
            hint.start = 0
            return whole
        }

        // Reuse the last accepted cut when it still fits: the usual case while
        // someone is speaking, and it costs one layout.
        val start = hint.start.coerceIn(0, source.length - 1)
        if (lineCountAt(source, paint, width, maxLines, start) <= maxLines) {
            hint.start = start
            return buildLayout(tailAt(source, start), paint, width, maxLines)
        }

        // It has to move. Find the smallest cut that fits. `hi` is the last
        // character, which always fits — a one-character tail cannot wrap.
        var lo = start
        var hi = source.length - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (lineCountAt(source, paint, width, maxLines, mid) <= maxLines) {
                hi = mid
            } else {
                lo = mid + 1
            }
        }
        // Never open on half a word. Dropping *more* characters can never need more
        // lines — the predicate is monotone — so snapping forward is safe without a
        // second measurement, and it is what the floating overlay already does
        // (`FloatingMicPolicy.livePreviewTail` drops the partial word and keeps from
        // the next one). A cut that landed inside a word is the one thing that makes
        // the block look broken rather than scrolled.
        val snapped = nextWordStart(source, lo)
        val cut = if (snapped < source.length) snapped else lo
        hint.start = cut
        return buildLayout(tailAt(source, cut), paint, width, maxLines)
    }

    /** The next word start at or after [index], skipping the partial word and its gap. */
    private fun nextWordStart(source: String, index: Int): Int {
        var i = index.coerceIn(0, source.length)
        while (i < source.length && !source[i].isWhitespace()) i++
        while (i < source.length && source[i].isWhitespace()) i++
        return i
    }

    /** The text that would be laid out if the first [dropped] characters went. */
    private fun tailAt(source: String, dropped: Int): String =
        prefixFor(dropped) + source.substring(dropped)

    /** Line count of the tail cut at [dropped], built only to be measured. */
    private fun lineCountAt(
        source: String,
        paint: TextPaint,
        width: Int,
        maxLines: Int,
        dropped: Int,
    ): Int = buildLayout(tailAt(source, dropped), paint, width, maxLines).lineCount

    /** Mark dropped text, so a cut is visible rather than looking like the start. */
    private fun prefixFor(droppedChars: Int): String = if (droppedChars > 0) ELLIPSIS else ""

    /**
     * One wrapped block. **No ellipsize mode**, deliberately.
     *
     * [layoutTail] trims the source until it fits and measures the result, so a
     * layout returned from there is known to fit; an ellipsize mode would only be a
     * second, invisible truncation on top of a measurement that already happened —
     * and it was the one that cut the newest words. See the note there.
     */
    private fun buildLayout(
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

        /**
         * Marks text the tail trim dropped. A leading ellipsis is what
         * `TruncateAt.START` would have drawn, had it worked on multiple lines.
         */
        const val ELLIPSIS = "… "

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