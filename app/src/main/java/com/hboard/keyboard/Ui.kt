package com.hboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

fun Context.dp(v: Float) = v * resources.displayMetrics.density
fun Context.dpi(v: Int) = (v * resources.displayMetrics.density).toInt()

fun roundRect(color: Int, radius: Float, stroke: Int = 0, strokeW: Int = 0) = GradientDrawable().apply {
    setColor(color); cornerRadius = radius
    if (strokeW > 0) setStroke(strokeW, stroke)
}

fun iconButton(ctx: Context, res: Int, tint: Int, sizeDp: Int = 44, padDp: Int = 11, onClick: (View) -> Unit): ImageView =
    ImageView(ctx).apply {
        setImageDrawable(ContextCompat.getDrawable(ctx, res)!!.mutate().also { it.setTint(tint) })
        val p = ctx.dpi(padDp); setPadding(p, p, p, p)
        layoutParams = LinearLayout.LayoutParams(ctx.dpi(sizeDp), ctx.dpi(sizeDp))
        background = null
        isClickable = true; isFocusable = false
        setOnClickListener(onClick)
        setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> v.alpha = 0.5f
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.alpha = 1f
            }
            false
        }
    }

fun label(ctx: Context, text: String, color: Int, sizeSp: Float = 14f, bold: Boolean = false) = TextView(ctx).apply {
    this.text = text; setTextColor(color); textSize = sizeSp
    if (bold) typeface = Typeface.DEFAULT_BOLD
    gravity = Gravity.CENTER_VERTICAL
    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
}

fun chip(ctx: Context, text: String, t: KbTheme, onClick: (View) -> Unit) = TextView(ctx).apply {
    this.text = text; setTextColor(t.text); textSize = 14f
    gravity = Gravity.CENTER
    val ph = ctx.dpi(14); val pv = ctx.dpi(9)
    setPadding(ph, pv, ph, pv)
    background = roundRect(t.keySpecial.let { if (android.graphics.Color.alpha(it) < 60) t.key else it }, ctx.dp(18f))
    isClickable = true
    setOnClickListener(onClick)
    setOnTouchListener { v, e ->
        when (e.action) { MotionEvent.ACTION_DOWN -> v.alpha = 0.6f; MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.alpha = 1f }
        false
    }
}

/** Gboard-like suggestion strip: three slots, best suggestion in the middle. */
@SuppressLint("ViewConstructor")
class SuggestionStrip(ctx: Context) : View(ctx) {
    interface Listener {
        fun onSuggestionPicked(index: Int, word: String)
        fun onSuggestionLongPress(word: String)
    }

    var listener: Listener? = null
    var theme: KbTheme? = null
    private var words: List<String> = emptyList()
    private var boldIndex = -1
    private var message: String? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var pressed = -1
    private var downTime = 0L
    private val longPress = Runnable {
        val i = pressed
        if (i >= 0 && i < words.size) { listener?.onSuggestionLongPress(words[i]); pressed = -2; invalidate() }
    }

    /** slots: exactly what to show in left/center/right. */
    fun set(slots: List<String>, bold: Int) { words = slots; boldIndex = bold; message = null; invalidate() }
    fun showMessage(m: String) { message = m; invalidate() }
    fun clear() { words = emptyList(); message = null; invalidate() }
    val hasContent get() = words.any { it.isNotEmpty() } || message != null

    override fun onDraw(c: Canvas) {
        val t = theme ?: return
        val h = height.toFloat()
        message?.let {
            paint.color = t.stripText; paint.textSize = context.dp(14f); paint.typeface = Typeface.DEFAULT
            c.drawText(TextUtils.ellipsize(it, android.text.TextPaint(paint), width * 0.95f, TextUtils.TruncateAt.END).toString(), width / 2f, h / 2 - (paint.descent() + paint.ascent()) / 2, paint)
            return
        }
        if (words.isEmpty()) return
        val n = words.size
        val cw = width.toFloat() / n
        for (i in 0 until n) {
            val w = words[i]
            if (i == pressed) {
                bgPaint.color = t.keyPressed
                c.drawRoundRect(RectF(i * cw + 4, 6f, (i + 1) * cw - 4, h - 6f), context.dp(8f), context.dp(8f), bgPaint)
            }
            if (w.isEmpty()) continue
            paint.color = t.stripText
            paint.typeface = if (i == boldIndex) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            paint.textSize = context.dp(16.5f)
            val s = TextUtils.ellipsize(w, android.text.TextPaint(paint), cw - context.dp(12f), TextUtils.TruncateAt.END).toString()
            c.drawText(s, i * cw + cw / 2, h / 2 - (paint.descent() + paint.ascent()) / 2, paint)
            if (i > 0) {
                bgPaint.color = t.divider
                c.drawRect(i * cw - 0.5f, h * 0.3f, i * cw + 0.5f, h * 0.7f, bgPaint)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (words.isEmpty()) return message != null
        val i = (e.x / (width.toFloat() / words.size)).toInt().coerceIn(0, words.size - 1)
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { pressed = i; downTime = e.eventTime; postDelayed(longPress, 500); invalidate() }
            MotionEvent.ACTION_MOVE -> if (i != pressed && pressed >= 0) { removeCallbacks(longPress); pressed = -1; invalidate() }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                if (pressed == i && words[i].isNotEmpty()) listener?.onSuggestionPicked(i, words[i])
                pressed = -1; invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(longPress); pressed = -1; invalidate() }
        }
        return true
    }
}
