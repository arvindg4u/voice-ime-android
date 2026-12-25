package com.voiceime.ui

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup
import com.voiceime.R
import com.voiceime.WindowSizeClassPolicy

/**
 * A single-child host that centres its child horizontally and bounds the child's
 * width from the CURRENT WINDOW's size class.
 *
 * This is what a width cap has to be in a Views app: not `android:maxWidth`
 * (ignored on view groups) and not a fixed-width child (wider than a compact
 * window, so it clipped phones). The measured width is `min(available, cap)` —
 * full width on a phone, the class cap centred on a tablet/desktop — and is
 * recomputed on every measure pass, so a window resize, split-screen divider
 * drag, fold/unfold or rotation reflows without waiting for activity recreation.
 *
 * [Mode.CONTENT] caps at [WindowSizeClassPolicy.contentMaxWidthDp]; [Mode.SHEET]
 * lays out the sheet panel (full width on compact, floating and capped from
 * medium up). Padding on this host (insets, sheet margins) is taken out of the
 * available width before the cap is applied.
 */
class AdaptiveColumnLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : ViewGroup(context, attrs, defStyleAttr) {

    enum class Mode { CONTENT, SHEET }

    var mode: Mode = Mode.CONTENT
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    init {
        val attrsArray = context.obtainStyledAttributes(attrs, R.styleable.AdaptiveColumnLayout)
        try {
            if (attrsArray.getInt(R.styleable.AdaptiveColumnLayout_adaptiveMode, 0) == 1) {
                mode = Mode.SHEET
            }
        } finally {
            attrsArray.recycle()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val horizontalPadding = paddingLeft + paddingRight
        val available = if (widthMode == MeasureSpec.UNSPECIFIED) {
            widthSize
        } else {
            (widthSize - horizontalPadding).coerceAtLeast(0)
        }

        val config = resources.configuration
        val density = resources.displayMetrics.density
        val size = WindowSizeClassPolicy.of(
            config.screenWidthDp.toFloat(),
            config.screenHeightDp.toFloat(),
        )
        val childWidth = when (mode) {
            Mode.CONTENT -> WindowSizeClassPolicy.contentWidthPx(
                availablePx = available,
                maxWidthDp = WindowSizeClassPolicy.contentMaxWidthDp(size.width),
                density = density,
            )
            Mode.SHEET -> WindowSizeClassPolicy.sheetWidthPx(
                availablePx = available,
                width = size.width,
                height = size.height,
                density = density,
            )
        }

        val child = if (childCount > 0) getChildAt(0) else null
        if (child == null) {
            setMeasuredDimension(
                widthSize,
                resolveSize(paddingTop + paddingBottom, heightMeasureSpec),
            )
            return
        }

        val childWidthSpec = MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY)
        val childHeightSpec = getChildMeasureSpec(
            heightMeasureSpec,
            paddingTop + paddingBottom,
            child.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        child.measure(childWidthSpec, childHeightSpec)

        val measuredWidth = when (widthMode) {
            MeasureSpec.EXACTLY -> widthSize
            MeasureSpec.AT_MOST -> minOf(widthSize, child.measuredWidth + horizontalPadding)
            else -> child.measuredWidth + horizontalPadding
        }
        val desiredHeight = child.measuredHeight + paddingTop + paddingBottom
        setMeasuredDimension(measuredWidth, resolveSize(desiredHeight, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val child = if (childCount > 0) getChildAt(0) else return
        val available = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val left = paddingLeft + ((available - child.measuredWidth) / 2).coerceAtLeast(0)
        child.layout(left, paddingTop, left + child.measuredWidth, paddingTop + child.measuredHeight)
    }

    override fun generateDefaultLayoutParams(): ViewGroup.LayoutParams =
        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
