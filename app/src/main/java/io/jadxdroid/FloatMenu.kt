package io.jadxdroid

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.shape.RelativeCornerSize
import kotlin.math.hypot

/** One entry of the float menu. An entry with [on] is a switch: tapping it updates its label and keeps the menu open. */
class FloatAction(val icon: Int, val label: () -> String, val on: (() -> Boolean)? = null, val run: () -> Unit)

/**
 * Round floating button with a list of quick actions. Covers the whole code area but only its children take touches.
 * The button can be dragged anywhere; its place is stored as a fraction, so it survives rotation.
 */
@SuppressLint("ClickableViewAccessibility", "ViewConstructor")
class FloatMenu(ctx: Context, private val actions: List<FloatAction>) : FrameLayout(ctx) {
    private val settings = Settings(ctx)
    private val size = ctx.dp(52)
    private val side = ctx.dp(28) // keeps clear of the scroll bar
    private val edge = ctx.dp(16)

    // closes the list when anything else is touched
    private val outside = View(ctx).apply { isVisible = false; setOnClickListener { close() } }
    private val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; isVisible = false }
    private val button = FloatingActionButton(ctx).apply {
        customSize = this@FloatMenu.size
        shapeAppearanceModel = shapeAppearanceModel.withCornerSize(RelativeCornerSize(.5f)) // Material 3 default is a rounded square
        setImageResource(R.drawable.ic_quick)
        contentDescription = "Float menu"
        backgroundTintList = ColorStateList.valueOf(ctx.getColor(R.color.accent))
        imageTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
        setOnClickListener { if (isOpen) close() else open() }
    }

    val isOpen get() = list.isVisible

    init {
        addView(outside, LayoutParams(-1, -1))
        addView(list, LayoutParams(-2, -2))
        addView(button, LayoutParams(size, size))
        var downX = 0f
        var downY = 0f
        var x0 = 0f
        var y0 = 0f
        var dragging = false
        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        button.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; x0 = v.x; y0 = v.y; dragging = false
                    v.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && hypot(e.rawX - downX, e.rawY - downY) > slop) { dragging = true; v.isPressed = false }
                    if (dragging) {
                        v.x = (x0 + e.rawX - downX).coerceIn(side.toFloat(), side + roomX())
                        v.y = (y0 + e.rawY - downY).coerceIn(edge.toFloat(), edge + roomY())
                        if (isOpen) place()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    if (dragging) {
                        settings.quickX = (v.x - side) / roomX()
                        settings.quickY = (v.y - edge) / roomY()
                    } else v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> v.isPressed = false
            }
            true
        }
    }

    private fun roomX() = (width - size - 2 * side).coerceAtLeast(1).toFloat()
    private fun roomY() = (height - size - 2 * edge).coerceAtLeast(1).toFloat()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        button.translationX = side + settings.quickX * roomX()
        button.translationY = edge + settings.quickY * roomY()
        if (isOpen) post { if (isOpen) place() }
    }

    fun close() {
        list.isVisible = false
        outside.isVisible = false
    }

    private fun open() {
        list.removeAllViews()
        actions.forEach { list.addView(row(it), LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, context.dp(4), 0, context.dp(4)) }) }
        outside.isVisible = true
        list.isVisible = true
        place()
    }

    /** Puts the list next to the button. */
    private fun place() {
        list.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST))
        val gap = context.dp(8)
        val above = button.y - gap - list.measuredHeight
        list.translationY = if (above >= 0) above else button.y + size + gap
        val left = if (button.x + size / 2 > width / 2) button.x + size - list.measuredWidth else button.x
        list.translationX = left.coerceIn(0f, (width - list.measuredWidth).coerceAtLeast(0).toFloat())
    }

    private fun row(a: FloatAction) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.dp(48)
        setPadding(context.dp(16), 0, context.dp(20), 0)
        elevation = context.dp(4).toFloat()
        val text = context.attrColor(com.google.android.material.R.attr.colorOnSurface)
        val tint = if (a.on?.invoke() == true) context.getColor(R.color.accent) else text
        background = GradientDrawable().apply {
            cornerRadius = context.dp(24).toFloat()
            setColor(context.attrColor(com.google.android.material.R.attr.colorSurfaceContainerHighest))
        }
        foreground = context.getDrawable(context.attrRes(android.R.attr.selectableItemBackground))
        clipToOutline = true
        addView(ImageView(context).apply { setImageResource(a.icon); imageTintList = ColorStateList.valueOf(tint) }, LinearLayout.LayoutParams(context.dp(24), context.dp(24)))
        addView(TextView(context).apply { this.text = a.label(); textSize = 14f; setTextColor(text); setPadding(context.dp(12), 0, 0, 0) })
        setOnClickListener {
            if (a.on == null) close()
            a.run()
            if (a.on != null) open() // rebuilds the rows with the new state
        }
    }
}
