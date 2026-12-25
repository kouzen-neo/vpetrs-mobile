package org.vpet.mobile

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import java.util.Locale

/** Building blocks shared by the settings screen and the overlay, in light and dark mode. */
class Ui(val context: Context) {
    val background = color(R.color.background)
    val surface = color(R.color.surface)
    val soft = color(R.color.surface_soft)
    val outline = color(R.color.outline)
    val primary = color(R.color.primary)
    val onPrimary = color(R.color.on_primary)
    val textMain = color(R.color.text_main)
    val textSub = color(R.color.text_sub)
    val danger = color(R.color.danger)
    val success = color(R.color.success)

    private fun color(@ColorRes id: Int) = ContextCompat.getColor(context, id)

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    fun shape(fill: Int, radiusDp: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radiusDp).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun row() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun card() = column().apply {
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = shape(surface, 16, outline)
    }

    fun text(value: String, sizeSp: Float = 14f, color: Int = textMain, bold: Boolean = false) =
        TextView(context).apply {
            text = value
            textSize = sizeSp
            setTextColor(color)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    /** Filled for the main action, soft for everything else. */
    fun button(label: String, filled: Boolean = false, color: Int = primary, onClick: () -> Unit) =
        Button(context).apply {
            text = label
            textSize = 13f
            isAllCaps = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            stateListAnimator = null
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(44)
            minimumHeight = dp(44)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            styleButton(this, filled, color)
            setOnClickListener { onClick() }
        }

    fun styleButton(button: Button, filled: Boolean, color: Int = primary) {
        val textColor = if (filled) onPrimary else color
        val disabled = intArrayOf(-android.R.attr.state_enabled)
        button.setTextColor(
            ColorStateList(arrayOf(disabled, intArrayOf()), intArrayOf(textSub, textColor))
        )
        val fill = shape(if (filled) color else soft, 12)
        fill.color = ColorStateList(
            arrayOf(disabled, intArrayOf()),
            intArrayOf(soft, if (filled) color else soft)
        )
        val ripple = Color.argb(40, Color.red(textColor), Color.green(textColor), Color.blue(textColor))
        button.background = RippleDrawable(ColorStateList.valueOf(ripple), fill, null)
    }

    fun input(hint: String, value: String = "") = EditText(context).apply {
        this.hint = hint
        setText(value)
        textSize = 14f
        setTextColor(textMain)
        setHintTextColor(textSub)
        background = shape(soft, 12, outline)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    /** Add [view] with a top margin, filling the width. */
    fun ViewGroup.add(view: View, top: Int = 0) {
        addView(
            view,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(top) }
        )
    }

    /** Add [views] side by side with equal widths. */
    fun LinearLayout.addEvenly(views: List<View>, gapDp: Int = 8) {
        views.forEachIndexed { index, view ->
            addView(
                view,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (index > 0) marginStart = dp(gapDp)
                }
            )
        }
    }

    fun weighted() = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

    companion object {
        fun money(value: Double): String = String.format(Locale.US, "$%,.2f", value)

        fun price(value: Double): String = if (value == 0.0) "Free" else money(value)
    }
}

/** Label, value and progress bar of one pet stat. */
class StatBar(ui: Ui, label: String, color: Int) {
    private val value = ui.text("", 12f, ui.textSub)
    private val bar = MeterView(ui.context, color, ui.outline)
    val view: View = ui.column().apply {
        with(ui) {
            val top = row()
            top.addView(text(label, 12f, textMain), weighted())
            top.addView(value)
            add(top)
            addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(5)).apply {
                topMargin = dp(2)
            })
        }
    }

    fun set(current: Double, max: Double, text: String = "${current.toInt()} / ${max.toInt()}") {
        value.text = text
        bar.ratio = if (max > 0) (current / max).toFloat().coerceIn(0f, 1f) else 0f
    }
}

@SuppressLint("ViewConstructor")
private class MeterView(context: Context, private val color: Int, private val track: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var ratio = 0f
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val radius = height / 2f
        paint.color = track
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
        if (ratio <= 0f) return
        paint.color = color
        val filled = (width * ratio).coerceAtLeast(height.toFloat())
        canvas.drawRoundRect(0f, 0f, filled, height.toFloat(), radius, radius, paint)
    }
}

/** Grows with its content up to [maxHeight] pixels and scrolls beyond that. */
class LimitedScrollView(context: Context, private val maxHeight: Int) : ScrollView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST)
        )
    }
}
