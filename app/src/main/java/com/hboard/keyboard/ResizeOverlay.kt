package com.hboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Gboard-style resize mode: drag the top edge to change the height, the bottom edge for the space
 * under the keys, the side edges to make it narrower, or the middle to slide it left/right.
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ResizeOverlay(
    ctx: Context,
    private val t: KbTheme,
    private val prefs: Prefs,
    private val haptics: Haptics,
    /** Height in px of the keys area for 1% of height scale. */
    private val pxPerPercent: () -> Float,
    private val onChange: () -> Unit,
    private val onDone: () -> Unit,
) : FrameLayout(ctx) {

    private val dp = resources.displayMetrics.density
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f * dp; color = t.accent
        pathEffect = DashPathEffect(floatArrayOf(10 * dp, 6 * dp), 0f)
    }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = t.accent }
    private val dim = Paint().apply { color = Color.argb(110, 0, 0, 0) }
    private val info: TextView

    private enum class Zone { TOP, BOTTOM, LEFT, RIGHT, MOVE }
    private var zone: Zone? = null
    private var sx = 0f; private var sy = 0f
    private var startHeight = 0; private var startBottom = 0; private var startL = 0; private var startR = 0
    private var lastStep = 0

    init {
        setWillNotDraw(false)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = roundRect(t.popup, 16 * dp)
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (12 * dp).toInt())
            elevation = 6 * dp
        }
        info = TextView(ctx).apply { setTextColor(t.popupText); textSize = 13f; gravity = Gravity.CENTER; maxLines = 4 }
        box.addView(info, LinearLayout.LayoutParams((290 * dp).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(chip(ctx, "Redefinir", t) {
            prefs.setHeightExact(100); prefs.setBottomPadding(0); prefs.sideLeft = 0; prefs.sideRight = 0
            haptics.perform(this, Haptics.Kind.FUNCTION); onChange(); refreshInfo()
        })
        row.addView(View(ctx), LinearLayout.LayoutParams((10 * dp).toInt(), 1))
        row.addView(chip(ctx, "Concluir", t) { haptics.perform(this, Haptics.Kind.ENTER); onDone() }.apply {
            background = roundRect(t.accent, 18 * dp); setTextColor(t.onAccent)
        })
        box.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
        addView(box, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        refreshInfo()
    }

    private fun refreshInfo() {
        info.text = "Arraste as bordas para ajustar\nAltura ${prefs.heightScale}%  ·  Laterais ${prefs.sideLeft}/${prefs.sideRight}  ·  Base ${prefs.bottomPadding}"
    }

    private fun frame(): RectF {
        val l = prefs.sideLeft * dp; val r = width - prefs.sideRight * dp
        return RectF(l + 2 * dp, 2 * dp, r - 2 * dp, height - prefs.bottomPadding * dp - 2 * dp)
    }

    override fun onDraw(c: Canvas) {
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
        val f = frame()
        c.drawRoundRect(f, 12 * dp, 12 * dp, border)
        val hw = 44 * dp; val ht = 6 * dp
        // top / bottom handles
        c.drawRoundRect(f.centerX() - hw / 2, f.top - ht / 2, f.centerX() + hw / 2, f.top + ht / 2, ht, ht, handle)
        c.drawRoundRect(f.centerX() - hw / 2, f.bottom - ht / 2, f.centerX() + hw / 2, f.bottom + ht / 2, ht, ht, handle)
        // side handles
        c.drawRoundRect(f.left - ht / 2, f.centerY() - hw / 2, f.left + ht / 2, f.centerY() + hw / 2, ht, ht, handle)
        c.drawRoundRect(f.right - ht / 2, f.centerY() - hw / 2, f.right + ht / 2, f.centerY() + hw / 2, ht, ht, handle)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val f = frame()
        val grab = 40 * dp
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                zone = when {
                    abs(e.y - f.top) < grab -> Zone.TOP
                    abs(e.y - f.bottom) < grab -> Zone.BOTTOM
                    abs(e.x - f.left) < grab -> Zone.LEFT
                    abs(e.x - f.right) < grab -> Zone.RIGHT
                    else -> Zone.MOVE
                }
                sx = e.rawX; sy = e.rawY
                startHeight = prefs.heightScale; startBottom = prefs.bottomPadding; startL = prefs.sideLeft; startR = prefs.sideRight
                lastStep = 0
                haptics.perform(this, Haptics.Kind.FUNCTION)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (e.rawX - sx) / dp; val dy = e.rawY - sy
                val maxSide = (resources.displayMetrics.widthPixels / dp * 0.3f).roundToInt()
                var step = 0
                when (zone) {
                    Zone.TOP -> { val v = (startHeight - dy / pxPerPercent()).roundToInt(); prefs.setHeightExact(v); step = prefs.heightScale / 2 }
                    Zone.BOTTOM -> { prefs.setBottomPadding((startBottom - dy / dp).roundToInt()); step = prefs.bottomPadding / 4 }
                    Zone.LEFT -> { prefs.sideLeft = (startL + dx).roundToInt().coerceIn(0, maxSide); step = prefs.sideLeft / 6 }
                    Zone.RIGHT -> { prefs.sideRight = (startR - dx).roundToInt().coerceIn(0, maxSide); step = prefs.sideRight / 6 }
                    Zone.MOVE -> {
                        if (startL + startR > 0) {
                            val total = startL + startR
                            val l = (startL + dx).roundToInt().coerceIn(0, total)
                            prefs.sideLeft = l; prefs.sideRight = total - l; step = l / 6
                        }
                    }
                    null -> {}
                }
                if (step != lastStep) { lastStep = step; haptics.perform(this, Haptics.Kind.TICK) }
                onChange(); refreshInfo(); invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { zone = null; haptics.perform(this, Haptics.Kind.RELEASE) }
        }
        return true
    }
}
