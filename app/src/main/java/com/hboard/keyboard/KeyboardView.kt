package com.hboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private val prefs: Prefs) : View(context) {

    interface Listener {
        fun onKeyText(text: String, key: Key?, touch: Pt?, rawTouch: Pt? = touch)
        fun onFunction(code: Int)
        fun onLongPressFunction(code: Int): Boolean
        fun onShiftReleased(usedAsChord: Boolean) {}
        fun onCursorMove(steps: Int)
        fun onDeleteSwipe(words: Int, commit: Boolean)
        fun onGestureStart()
        fun onGesture(points: List<Pt>)
        fun onKeyDownFeedback(key: Key)
        fun currentCharWeights(): Map<Char, Float>?
        fun onTouchSample(c: Char, dx: Float, dy: Float)
        fun touchBias(c: Char): FloatArray?
    }

    var listener: Listener? = null
    var haptics: Haptics? = null

    private fun hapticFor(k: Key) = when {
        k.kind == KeyKind.SPACE -> Haptics.Kind.SPACE
        k.kind == KeyKind.ENTER -> Haptics.Kind.ENTER
        k.code == Codes.DELETE -> Haptics.Kind.DELETE
        k.kind == KeyKind.FUNCTION -> Haptics.Kind.FUNCTION
        else -> Haptics.Kind.KEY
    }

    private fun haptic(kind: Haptics.Kind) = haptics?.perform(this, kind)
    var theme: KbTheme = KbTheme.from(context, prefs)
        set(v) { field = v; invalidate() }
    var layout: KbLayout? = null
        set(v) { field = v; requestLayout(); computeGeometry(); invalidate() }
    var shiftState = 0          // 0 off, 1 one-shot, 2 caps lock
        set(v) { if (field != v) { field = v; invalidate() } }
    var symbolsShifted = false
    var enterLabel: String? = null
    var enterIcon: Int = R.drawable.ic_enter
        set(v) { field = v; invalidate() }
    var spaceLabel: String = ""
        set(v) { field = v; invalidate() }
    var gestureEnabled = true
    var splitActive = false
        set(v) { field = v; computeGeometry(); invalidate() }

    private val dp = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val handler = Handler(Looper.getMainLooper())

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val iconCache = HashMap<Int, Drawable>()

    private var keyUnitW = 1f
    private var rowH = 1f

    // ---------------- geometry ----------------
    /*
     * Geometry copied from Gboard (measured on a 1280px-wide screenshot, expressed as a fraction of
     * the screen's short side W):
     *   row pitch 0.2078·W · key height = 87% of the pitch · horizontal pitch W/10 · key width 86.6%
     *   side margin 0.011·W · top padding 0.013·W · corner radius 13.5% of key width
     *   letters: cap height 24% of key · digits: 15% of key, top-right · icons 24.5% of key
     */
    private val screenW: Float get() = resources.displayMetrics.let { min(it.widthPixels, it.heightPixels).toFloat() }
    private val landscape: Boolean get() = resources.displayMetrics.let { it.widthPixels > it.heightPixels }
    private fun rowPitchPx(): Float = screenW * 0.2078f * (if (landscape) 0.52f else 1f) * prefs.heightScale / 100f
    private fun topPadPx() = screenW * 0.013f

    fun keyboardHeightPx(): Int {
        val l = layout ?: return (220 * dp).toInt()
        val base = rowPitchPx()
        val isNum = l.id == "numpad" || l.id == "phone"
        return (l.rows.sumOf { (it.heightFactor * base * (if (isNum) 1.05f else 1f)).toDouble() } + topPadPx() + prefs.bottomPadding * dp).toInt()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, keyboardHeightPx())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { computeGeometry() }

    var touch: TouchModel? = null
        private set

    private fun computeGeometry() {
        val l = layout ?: return
        val w = width.toFloat(); if (w <= 0) return
        val usableH = keyboardHeightPx() - topPadPx() - prefs.bottomPadding * dp
        // padX + half gap = Gboard's 1.1% side margin
        val padX = (screenW * 0.011f - w / 10f * 0.134f / 2f).coerceAtLeast(0f)
        val (uw, rh) = layoutKeys(l, w, topPadPx(), usableH, padX, splitActive)
        keyUnitW = uw; rowH = rh
        touch = TouchModel(l, uw, rh)
    }

    fun letterGeometry(): SwipeDecoder.Geometry = touch?.geometry() ?: SwipeDecoder.Geometry(emptyMap(), 1f, 1f)

    /** Spatial cost model used by the corrector: how plausible is it that touch [p] meant char [c]. */
    fun spatialCost(p: Pt?, typed: Char, c: Char): Float = touch?.spatialCost(p, typed, c) ?: 1f

    fun touchCenter(c: Char): Pt? = touch?.centerOf(c)
    fun keyUnitSize(): Pair<Float, Float> = keyUnitW to rowH

    // ---------------- drawing ----------------
    private fun icon(res: Int): Drawable = iconCache.getOrPut(res) { ContextCompat.getDrawable(context, res)!!.mutate() }

    // ---- press / release animation state ----
    private val releasedAt = HashMap<Key, Long>()
    private var fadingPreview: Key? = null
    private var fadingPreviewAt = 0L
    private val RELEASE_FADE = 150L
    private val PREVIEW_FADE = 90L

    private fun isPill(k: Key) = prefs.pillKeys && (k.kind == KeyKind.ENTER || k.code == Codes.SYMBOLS || k.code == Codes.ALPHA) &&
        layout?.id != "numpad" && layout?.id != "phone"

    override fun onDraw(canvas: Canvas) {
        val t = theme
        val l = layout ?: return
        // The background (color or image) is painted by the parent container so the strip matches.
        val now = SystemClock.uptimeMillis()
        var animating = false

        // Gaps proportional to the key slot, like the reference: ~14% of the width, ~16% of the row.
        val gx = keyUnitW * 0.134f * prefs.keyGap / 100f
        val gy = rowH * 0.132f * prefs.keyGap / 100f
        val radius = keyUnitW * 0.866f * 0.135f * prefs.keyRoundness / 100f
        val fontScale = prefs.fontScale / 100f
        textPaint.typeface = if (prefs.boldKeys) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val upper = shiftState != 0
        val animate = prefs.pressAnimation

        for (k in l.allKeys) {
            val held = pointers.values.any { it.key === k && it.mode != Mode.GESTURE && it.mode != Mode.CONSUMED }
            // 1 while held, fading to 0 after release.
            var press = if (held) 1f else 0f
            if (!held && animate) {
                val r = releasedAt[k]
                if (r != null) {
                    val f = 1f - (now - r).toFloat() / RELEASE_FADE
                    if (f > 0f) { press = f; animating = true } else releasedAt.remove(k)
                }
            }
            rect.set(k.x + gx / 2, k.y + gy / 2, k.x + k.w - gx / 2, k.y + k.h - gy / 2)
            // Pressed keys sink slightly (very subtle, like a physical key).
            if (press > 0f && animate) {
                // Solid keys sink; liquid-glass keys swell a little, like a drop under the finger.
                val inset = if (t.glass) -1.2f * dp * press else 1.2f * dp * press
                rect.inset(inset, inset)
            }
            val special = k.kind == KeyKind.FUNCTION
            val isEnter = k.kind == KeyKind.ENTER
            val base = when {
                isEnter -> t.accent
                special && k.code != Codes.EMOJI -> t.keySpecial
                else -> t.key
            }
            val pressedColor = if (isEnter) KbTheme.shade(t.accent, if (t.isDark) 0.25f else -0.18f) else t.keyPressed
            val r = if (isPill(k)) rect.height() / 2f else radius
            if (t.glass) {
                drawGlassKey(canvas, k, r, if (isEnter) KbTheme.shade(t.accent, 0f).let { android.graphics.Color.argb(205, android.graphics.Color.red(it), android.graphics.Color.green(it), android.graphics.Color.blue(it)) } else base, press, isEnter)
            }
            val drawBg = !t.glass && (t.borders || isEnter || press > 0f)
            if (drawBg) {
                if (t.borders && !t.isDark && !isEnter) {
                    shadowPaint.color = android.graphics.Color.argb(38, 0, 0, 0)
                    canvas.drawRoundRect(rect.left, rect.top + 1.2f * dp, rect.right, rect.bottom + 1.2f * dp, r, r, shadowPaint)
                }
                if (t.borders || isEnter) { keyPaint.color = base; canvas.drawRoundRect(rect, r, r, keyPaint) }
                if (press > 0f) {
                    keyPaint.color = pressedColor
                    keyPaint.alpha = (255 * press).toInt()
                    canvas.drawRoundRect(rect, r, r, keyPaint)
                    keyPaint.alpha = 255
                }
            }
            val fg = if (isEnter) t.onAccent else t.text
            val kh = rect.height()
            val ic = kh * 0.245f
            when (k.code) {
                Codes.SHIFT -> drawIconPx(canvas, when (shiftState) { 2 -> R.drawable.ic_shift_lock; 1 -> R.drawable.ic_shift_on; else -> R.drawable.ic_shift }, rect, if (shiftState == 2) t.accent else fg, ic)
                Codes.DELETE -> drawIconPx(canvas, R.drawable.ic_backspace, rect, fg, ic)
                Codes.ENTER -> if (enterLabel != null) drawLabel(canvas, enterLabel!!, rect, fg, kh * 0.17f / sp) else drawIconPx(canvas, enterIcon, rect, fg, ic)
                Codes.EMOJI -> drawIconPx(canvas, R.drawable.ic_emoji, rect, fg, ic)
                Codes.GLOBE -> drawIconPx(canvas, R.drawable.ic_globe, rect, fg, ic)
                Codes.SPACE -> if (spaceLabel.isNotEmpty()) {
                    textPaint.color = t.hint; textPaint.textSize = kh * 0.165f * fontScale
                    canvas.drawText(spaceLabel, rect.centerX(), rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
                }
                else -> {
                    val lbl = if (k.isLetter && upper) k.label.uppercase() else k.label
                    val isNum = layout?.id == "numpad" || layout?.id == "phone"
                    // Sizes as a fraction of the key height (Gboard: capital letters are 24% of the key).
                    val frac = when {
                        k.kind == KeyKind.FUNCTION -> 0.17f
                        k.isLetter -> 0.343f
                        lbl.length > 2 -> 0.17f
                        isNum -> 0.30f
                        else -> 0.30f
                    }
                    val finalSize = kh * frac * fontScale / sp
                    if (k.hint != null && layout?.id == "phone") {
                        drawLabel(canvas, lbl, RectF(rect.left, rect.top, rect.right, rect.bottom - rect.height() * 0.18f), fg, finalSize)
                        hintPaint.color = t.hint; hintPaint.textSize = 9.5f * sp * fontScale
                        canvas.drawText(k.hint, rect.centerX(), rect.bottom - rect.height() * 0.14f, hintPaint)
                    } else {
                        drawLabel(canvas, lbl, rect, fg, finalSize)
                        if (k.hint != null && k.isLetter) {
                            // Gboard: small digit in the top-right corner (cap height ~10% of the key).
                            hintPaint.color = t.hint
                            hintPaint.textSize = kh * 0.15f * prefs.hintScale / 100f
                            hintPaint.textAlign = Paint.Align.RIGHT
                            canvas.drawText(k.hint, rect.right - rect.width() * 0.055f, rect.top + kh * 0.05f - hintPaint.ascent() * 0.92f, hintPaint)
                            hintPaint.textAlign = Paint.Align.CENTER
                        }
                    }
                }
            }
        }

        drawTrail(canvas)

        // Key preview bubbles and long-press popups are drawn last so they float above everything.
        for (p in pointers.values) {
            if (p.mode == Mode.POPUP) drawPopup(canvas, p)
            else if ((p.mode == Mode.NORMAL || p.mode == Mode.SHIFT_SLIDE) && p.showPreview) { drawPreview(canvas, p.key!!, now - p.downTime, 1f); animating = animating || now - p.downTime < 80 }
        }
        val fp = fadingPreview
        if (fp != null) {
            val f = 1f - (now - fadingPreviewAt).toFloat() / PREVIEW_FADE
            if (f > 0f && pointers.values.none { it.key === fp && it.showPreview }) { drawPreview(canvas, fp, 1000, f); animating = true } else fadingPreview = null
        }
        if (animating) postInvalidateOnAnimation()
    }

    private fun drawLabel(c: Canvas, s: String, r: RectF, color: Int, sizeSp: Float) {
        textPaint.color = color
        textPaint.textSize = sizeSp * sp
        var tw = textPaint.measureText(s)
        while (tw > r.width() * 0.9f && textPaint.textSize > 8 * sp) { textPaint.textSize -= sp; tw = textPaint.measureText(s) }
        c.drawText(s, r.centerX(), r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
    }

    private fun drawIconPx(c: Canvas, res: Int, r: RectF, color: Int, sizePx: Float) {
        val d = icon(res)
        // The vector icons have ~2px padding in a 24px box; compensate so the glyph matches Gboard's size.
        val s = (sizePx * 1.2f).toInt().coerceAtLeast((16 * dp).toInt())
        val l = (r.centerX() - s / 2).toInt(); val tp = (r.centerY() - s / 2).toInt()
        d.setBounds(l, tp, l + s, tp + s)
        d.setTint(color)
        d.draw(c)
    }

    private fun drawIcon(c: Canvas, res: Int, r: RectF, color: Int, frac: Float) {
        val d = icon(res)
        val s = (min(r.height(), r.width()) * frac).toInt().coerceAtLeast((18 * dp).toInt()).coerceAtMost((28 * dp).toInt())
        val l = (r.centerX() - s / 2).toInt(); val tp = (r.centerY() - s / 2).toInt()
        d.setBounds(l, tp, l + s, tp + s)
        d.setTint(color)
        d.draw(c)
    }

    // ---------------- Liquid Glass ----------------
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val lastTouch = HashMap<Key, Pt>()
    private val shaderMatrix = android.graphics.Matrix()
    private var glassCacheDark: Boolean? = null
    private var specShader: android.graphics.LinearGradient? = null
    private var specEnterShader: android.graphics.LinearGradient? = null
    private var rimShader: android.graphics.LinearGradient? = null

    private fun ensureGlassShaders(dark: Boolean) {
        if (glassCacheDark == dark && specShader != null) return
        glassCacheDark = dark
        specShader = android.graphics.LinearGradient(
            0f, 0f, 0f, 1f,
            android.graphics.Color.argb(if (dark) 46 else 120, 255, 255, 255),
            android.graphics.Color.TRANSPARENT,
            android.graphics.Shader.TileMode.CLAMP,
        )
        specEnterShader = android.graphics.LinearGradient(
            0f, 0f, 0f, 1f,
            android.graphics.Color.argb(80, 255, 255, 255),
            android.graphics.Color.TRANSPARENT,
            android.graphics.Shader.TileMode.CLAMP,
        )
        rimShader = android.graphics.LinearGradient(
            0f, 0f, 1f, 1f,
            android.graphics.Color.argb(if (dark) 120 else 230, 255, 255, 255),
            android.graphics.Color.argb(if (dark) 18 else 60, 255, 255, 255),
            android.graphics.Shader.TileMode.CLAMP,
        )
    }

    /**
     * A glass key: translucent body, a bright specular band on top, a light-catching rim that is
     * brighter on the top-left, a soft contact shadow, and — while pressed — a liquid glow that
     * follows the exact point under the finger.
     */
    private fun drawGlassKey(c: Canvas, k: Key, r: Float, body: Int, press: Float, isEnter: Boolean) {
        val t = theme
        val dark = t.isDark
        ensureGlassShaders(dark)
        // contact shadow
        shadowPaint.color = android.graphics.Color.argb(if (dark) 70 else 34, 0, 0, 0)
        c.drawRoundRect(rect.left, rect.top + 1.6f * dp, rect.right, rect.bottom + 1.6f * dp, r, r, shadowPaint)
        // body
        glassPaint.shader = null
        glassPaint.color = body
        c.drawRoundRect(rect, r, r, glassPaint)
        // specular band (top ~half) using cached unit shader + local matrix
        val spec = if (isEnter) specEnterShader!! else specShader!!
        shaderMatrix.setScale(1f, (rect.height() * 0.55f).coerceAtLeast(1f))
        shaderMatrix.postTranslate(0f, rect.top)
        spec.setLocalMatrix(shaderMatrix)
        glassPaint.shader = spec
        c.drawRoundRect(rect.left + 1f, rect.top + 1f, rect.right - 1f, rect.bottom - 1f, r, r, glassPaint)
        // liquid glow at the finger
        if (press > 0f) {
            val p = lastTouch[k] ?: Pt(rect.centerX(), rect.centerY())
            val rad = maxOf(rect.width(), rect.height()) * 1.1f
            glassPaint.shader = android.graphics.RadialGradient(p.x.coerceIn(rect.left, rect.right), p.y.coerceIn(rect.top, rect.bottom), rad,
                android.graphics.Color.argb(((if (dark) 120 else 170) * press).toInt().coerceIn(0, 255), 255, 255, 255),
                android.graphics.Color.TRANSPARENT, android.graphics.Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, r, r, glassPaint)
        }
        glassPaint.shader = null
        // rim: light hits the top-left edge using cached unit shader + local matrix
        rimPaint.strokeWidth = 1.1f * dp
        val rim = rimShader!!
        shaderMatrix.setScale(rect.width().coerceAtLeast(1f), rect.height().coerceAtLeast(1f))
        shaderMatrix.postTranslate(rect.left, rect.top)
        rim.setLocalMatrix(shaderMatrix)
        rimPaint.shader = rim
        val h = rimPaint.strokeWidth / 2
        c.drawRoundRect(rect.left + h, rect.top + h, rect.right - h, rect.bottom - h, r, r, rimPaint)
        rimPaint.shader = null
    }

    private val previewRect = RectF()
    private val tempRect = RectF()

    /** Gboard-style magnified key bubble. [age] drives a quick pop-in, [alpha] the fade-out. */
    private fun drawPreview(c: Canvas, k: Key, age: Long, alpha: Float) {
        if (!prefs.keyPopup || k.kind != KeyKind.LETTER && k.kind != KeyKind.CHAR) return
        val t = theme
        val grow = if (prefs.pressAnimation) (0.82f + 0.18f * (age / 70f).coerceIn(0f, 1f)) else 1f
        val w = max(k.w * 1.12f, 46 * dp) * grow
        val h = k.h * 1.32f * grow
        val left = (k.cx - w / 2).coerceIn(0f, max(0f, width - w))
        val bottom = k.y + 4 * dp
        previewRect.set(left, bottom - h, left + w, bottom)
        val a = (255 * alpha).toInt()
        shadowPaint.color = android.graphics.Color.argb((70 * alpha).toInt(), 0, 0, 0)
        c.drawRoundRect(previewRect.left, previewRect.top + 3 * dp, previewRect.right, previewRect.bottom + 3 * dp, 14 * dp, 14 * dp, shadowPaint)
        keyPaint.color = t.popup; keyPaint.alpha = a
        c.drawRoundRect(previewRect, 14 * dp, 14 * dp, keyPaint)
        keyPaint.alpha = 255
        val lbl = if (k.isLetter && shiftState != 0) k.label.uppercase() else k.label
        tempRect.set(previewRect.left, previewRect.top, previewRect.right, previewRect.top + previewRect.height() * 0.8f)
        textPaint.alpha = a
        drawLabel(c, lbl, tempRect, t.popupText, 32f * prefs.fontScale / 100f * grow)
        textPaint.alpha = 255
    }

    private fun popupGeometry(p: Ptr): Pair<RectF, Float> {
        val k = p.key!!
        val n = p.popupItems.size
        val cellW = max(k.w * 0.9f, 34 * dp)
        val cols = min(n, 8)
        val rows = (n + cols - 1) / cols
        val w = cellW * cols
        val h = k.h * 1.0f * rows
        val left = (k.cx - cellW / 2).coerceAtMost(width - w).coerceAtLeast(0f).let {
            // Prefer extending towards the keyboard's center.
            if (k.cx > width / 2) (k.cx + cellW / 2 - w).coerceAtLeast(0f) else it
        }
        return RectF(left, k.y - h + 4 * dp, left + w, k.y + 4 * dp) to cellW
    }

    private fun drawPopup(c: Canvas, p: Ptr) {
        val t = theme
        val (r, cellW) = popupGeometry(p)
        val cols = min(p.popupItems.size, 8)
        val cellH = r.height() / ((p.popupItems.size + cols - 1) / cols)
        shadowPaint.color = android.graphics.Color.argb(70, 0, 0, 0)
        c.drawRoundRect(r.left, r.top + 2 * dp, r.right, r.bottom + 2 * dp, 10 * dp, 10 * dp, shadowPaint)
        keyPaint.color = t.popup
        c.drawRoundRect(r, 10 * dp, 10 * dp, keyPaint)
        val upper = shiftState != 0 && p.key!!.isLetter
        p.popupItems.forEachIndexed { i, s ->
            val col = i % cols; val row = i / cols
            tempRect.set(r.left + col * cellW, r.top + row * cellH, r.left + (col + 1) * cellW, r.top + (row + 1) * cellH)
            if (i == p.popupSel) {
                keyPaint.color = t.accent
                c.drawRoundRect(tempRect.left + 2 * dp, tempRect.top + 3 * dp, tempRect.right - 2 * dp, tempRect.bottom - 3 * dp, 8 * dp, 8 * dp, keyPaint)
            }
            drawLabel(c, if (upper) s.uppercase() else s, tempRect, if (i == p.popupSel) t.onAccent else t.popupText, if (s.length > 2) 14f else 20f)
        }
    }

    // ---------------- gesture trail ----------------
    private val trail = ArrayList<Pair<Pt, Long>>()

    private fun drawTrail(c: Canvas) {
        if (trail.size < 2 || !prefs.swipeTrail) return
        val now = SystemClock.uptimeMillis()
        val life = 260L
        trailPaint.color = theme.accent
        for (i in 1 until trail.size) {
            val age = now - trail[i].second
            if (age > life) continue
            val f = 1f - age.toFloat() / life
            trailPaint.alpha = (255 * f).toInt().coerceIn(0, 255)
            trailPaint.strokeWidth = (2f + 5f * f) * dp
            c.drawLine(trail[i - 1].first.x, trail[i - 1].first.y, trail[i].first.x, trail[i].first.y, trailPaint)
        }
        if (pointers.values.any { it.mode == Mode.GESTURE } || trail.any { now - it.second < life }) postInvalidateOnAnimation()
        else trail.clear()
    }

    // ---------------- touch ----------------
    private enum class Mode { NORMAL, POPUP, SPACE_CURSOR, DELETE_SWIPE, GESTURE, SHIFT_SLIDE, CONSUMED }

    private inner class Ptr(val id: Int) {
        var key: Key? = null
        var downX = 0f; var downY = 0f; var x = 0f; var y = 0f
        var corrX = 0f; var corrY = 0f
        var mode = Mode.NORMAL
        var showPreview = false
        var shiftUsed = false
        var popupItems: List<String> = emptyList()
        var popupSel = 0
        var cursorAccum = 0f
        var cursorMoved = false
        var deleteWords = 0
        var gesture = ArrayList<Pt>()
        var longPress: Runnable? = null
        var repeat: Runnable? = null
        var repeatCount = 0
        var downTime = 0L
    }

    private val pointers = LinkedHashMap<Int, Ptr>()
    private var lastShiftTap = 0L
    private var lastTapCommitTime = 0L

    val shiftHeld: Boolean get() = pointers.values.any { it.key?.code == Codes.SHIFT && it.mode == Mode.NORMAL }

    private fun gestureMetrics(pts: List<Pt>): Pair<Float, Float> {
        if (pts.size < 2) return 0f to 0f
        var len = 0f
        var minX = pts[0].x; var maxX = pts[0].x
        var minY = pts[0].y; var maxY = pts[0].y
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            len += hypot(b.x - a.x, b.y - a.y)
            if (b.x < minX) minX = b.x; if (b.x > maxX) maxX = b.x
            if (b.y < minY) minY = b.y; if (b.y > maxY) maxY = b.y
        }
        return len to maxOf(maxX - minX, maxY - minY)
    }

    private fun nearestKey(x: Float, y: Float): Key? = touch?.nearestKey(x, y)

    /** Precise hit testing: touch-offset correction + language-aware dynamic key targets. */
    private fun hitTest(x0: Float, y0: Float, p: Ptr): Key? {
        val tm = touch ?: return null
        val bias: ((Char) -> FloatArray?)? = if (prefs.touchLearning) { c -> listener?.touchBias(c) } else null
        val weights = if (prefs.adaptiveHitbox && layout?.id == "alpha") listener?.currentCharWeights() else null
        val h = tm.hit(x0, y0, bias, weights) ?: return null
        p.corrX = h.x; p.corrY = h.y
        return h.key
    }

    /** Exposed for tests: the key the keyboard would pick for a touch at (x, y). */
    internal fun hitForTest(x: Float, y: Float): Key? = hitTest(x, y, Ptr(-1))

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val idx = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // Rolling input: a new finger commits any key still held by another finger.
                // Also cancels a short accidental swipe or unmoved space-cursor from the previous thumb.
                for (o in pointers.values.toList()) {
                    if (o.mode == Mode.NORMAL) {
                        if (o.key?.code == Codes.SHIFT) { o.shiftUsed = true; cancelTimers(o) }
                        else { commit(o); o.mode = Mode.CONSUMED; o.showPreview = false; cancelTimers(o) }
                    } else if (o.mode == Mode.GESTURE && gestureMetrics(o.gesture).first < keyUnitW * 1.55f) {
                        trail.clear()
                        commit(o); o.mode = Mode.CONSUMED; o.showPreview = false; cancelTimers(o)
                    } else if (o.mode == Mode.SPACE_CURSOR && !o.cursorMoved) {
                        commit(o); o.mode = Mode.CONSUMED; o.showPreview = false; cancelTimers(o)
                    }
                }
                val p = Ptr(e.getPointerId(idx))
                p.downX = e.getX(idx); p.downY = e.getY(idx); p.x = p.downX; p.y = p.downY
                p.key = hitTest(p.downX, p.downY, p)
                val k = p.key ?: return true
                p.downTime = SystemClock.uptimeMillis()
                lastTouch[k] = Pt(p.downX, p.downY)
                // Haptic first: it is the most latency-sensitive feedback.
                haptic(hapticFor(k))
                pointers[p.id] = p
                releasedAt.remove(k)
                listener?.onKeyDownFeedback(k)
                p.showPreview = k.kind == KeyKind.LETTER || k.kind == KeyKind.CHAR
                if (k.code == Codes.SHIFT) handleShiftDown()
                scheduleLongPress(p)
                if (k.code == Codes.DELETE) p.repeatCount = 0
                if (k.isLetter && gestureEnabled && prefs.swipeTyping && layout?.id == "alpha" && pointers.size == 1) { p.gesture.clear(); p.gesture += Pt(p.downX, p.downY) }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    val p = pointers[e.getPointerId(i)] ?: continue
                    p.x = e.getX(i); p.y = e.getY(i)
                    if (theme.glass) p.key?.let { lastTouch[it]?.set(p.x, p.y); invalidate() }
                    onMove(p)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val p = pointers.remove(e.getPointerId(idx)) ?: return true
                p.x = e.getX(idx); p.y = e.getY(idx)
                p.key?.let { k ->
                    releasedAt[k] = SystemClock.uptimeMillis()
                    if (p.showPreview && (p.mode == Mode.NORMAL || p.mode == Mode.SHIFT_SLIDE)) { fadingPreview = k; fadingPreviewAt = SystemClock.uptimeMillis() }
                    if (p.mode == Mode.NORMAL || p.mode == Mode.CONSUMED || p.mode == Mode.SHIFT_SLIDE) haptic(Haptics.Kind.RELEASE)
                }
                onUp(p)
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                pointers.values.forEach { cancelTimers(it) }
                pointers.clear(); trail.clear(); invalidate()
            }
        }
        return true
    }

    private fun handleShiftDown() {
        val now = SystemClock.uptimeMillis()
        if (now - lastShiftTap < 320) { listener?.onLongPressFunction(Codes.SHIFT); lastShiftTap = 0 }
        else { listener?.onFunction(Codes.SHIFT); lastShiftTap = now }
    }

    private fun onMove(p: Ptr) {
        val k = p.key ?: return
        val dx = p.x - p.downX; val dy = p.y - p.downY
        when (p.mode) {
            Mode.NORMAL -> {
                val dist = hypot(dx, dy)
                if (k.code == Codes.SHIFT && !p.shiftUsed && !k.contains(p.x, p.y) && dist > keyUnitW * 0.45f) {
                    val nk = nearestKey(p.x, p.y)
                    if (nk != null && nk.isLetter) {
                        p.mode = Mode.SHIFT_SLIDE; cancelTimers(p)
                        p.key = nk; p.corrX = p.x; p.corrY = p.y; p.showPreview = true
                        haptic(Haptics.Kind.TICK); invalidate(); return
                    }
                }
                val inTapBurst = SystemClock.uptimeMillis() - lastTapCommitTime < 400L
                val swipeThresh = if (inTapBurst) keyUnitW * 1.35f else keyUnitW * 0.90f
                if (k.isLetter && gestureEnabled && prefs.swipeTyping && pointers.size == 1 && layout?.id == "alpha" &&
                    !k.contains(p.x, p.y) && dist > swipeThresh
                ) {
                    p.mode = Mode.GESTURE; p.showPreview = false; cancelTimers(p)
                    haptic(Haptics.Kind.GESTURE)
                    listener?.onGestureStart()
                    trail.clear()
                    val t0 = SystemClock.uptimeMillis()
                    for (g in p.gesture) trail += Pt(g.x, g.y) to t0
                    addGesturePoint(p)
                    invalidate(); return
                }
                val spaceCursorThresh = if (inTapBurst) keyUnitW * 1.15f else keyUnitW * 0.85f
                if (k.kind == KeyKind.SPACE && prefs.spaceCursor && pointers.size == 1 &&
                    abs(dx) > spaceCursorThresh && abs(dx) > abs(dy) * 1.5f
                ) {
                    p.mode = Mode.SPACE_CURSOR; cancelTimers(p); p.cursorAccum = p.x; p.cursorMoved = false; p.showPreview = false
                    invalidate(); return
                }
                if (k.code == Codes.DELETE && prefs.deleteSwipe && dx < -keyUnitW * 0.6f) {
                    p.mode = Mode.DELETE_SWIPE; cancelTimers(p); p.deleteWords = 0; onMove(p); return
                }
                if (k.isLetter && gestureEnabled && prefs.swipeTyping && layout?.id == "alpha") p.gesture += Pt(p.x, p.y)
                // Slide to another key (non-letters or gesture disabled): follow the finger.
                if (!k.isLetter || !prefs.swipeTyping || layout?.id != "alpha") {
                    if (!k.contains(p.x, p.y) && k.kind != KeyKind.SPACE && k.code != Codes.DELETE && k.code != Codes.SHIFT) {
                        val nk = nearestKey(p.x, p.y)
                        if (nk != null && nk !== k && (nk.kind == KeyKind.CHAR || nk.kind == KeyKind.LETTER)) {
                            cancelTimers(p); p.key = nk; p.corrX = p.x; p.corrY = p.y; p.showPreview = true; scheduleLongPress(p); invalidate()
                        }
                    }
                }
            }
            Mode.SHIFT_SLIDE -> {
                val nk = nearestKey(p.x, p.y)
                if (nk != null && nk !== k && (nk.isLetter || nk.kind == KeyKind.CHAR)) {
                    p.key = nk; p.corrX = p.x; p.corrY = p.y; p.showPreview = true
                    haptic(Haptics.Kind.TICK); invalidate()
                }
            }
            Mode.POPUP -> {
                val (r, cellW) = popupGeometry(p)
                val cols = min(p.popupItems.size, 8)
                val cellH = r.height() / ((p.popupItems.size + cols - 1) / cols)
                val col = ((p.x - r.left) / cellW).toInt().coerceIn(0, cols - 1)
                val row = ((p.y - r.top) / cellH).toInt().coerceIn(0, (p.popupItems.size - 1) / cols)
                val sel = (row * cols + col).coerceIn(0, p.popupItems.size - 1)
                if (sel != p.popupSel) { p.popupSel = sel; haptic(Haptics.Kind.TICK); invalidate() }
            }
            Mode.SPACE_CURSOR -> {
                val step = keyUnitW * 0.42f
                val steps = ((p.x - p.cursorAccum) / step).toInt()
                if (steps != 0) {
                    p.cursorMoved = true
                    listener?.onCursorMove(steps)
                    p.cursorAccum += steps * step
                    haptic(Haptics.Kind.TICK)
                }
            }
            Mode.DELETE_SWIPE -> {
                val words = ((-dx - keyUnitW * 0.3f) / (keyUnitW * 0.9f)).toInt().coerceAtLeast(0)
                if (words != p.deleteWords) { p.deleteWords = words; haptic(Haptics.Kind.TICK); listener?.onDeleteSwipe(words, false) }
            }
            Mode.GESTURE -> { addGesturePoint(p); invalidate() }
            Mode.CONSUMED -> {}
        }
    }

    private fun addGesturePoint(p: Ptr) {
        val last = p.gesture.lastOrNull()
        if (last == null || hypot(last.x - p.x, last.y - p.y) > 2 * dp) {
            p.gesture += Pt(p.x, p.y)
            trail += Pt(p.x, p.y) to SystemClock.uptimeMillis()
        }
    }

    private fun onUp(p: Ptr) {
        cancelTimers(p)
        when (p.mode) {
            Mode.NORMAL -> {
                if (p.key?.code == Codes.SHIFT) listener?.onShiftReleased(p.shiftUsed)
                else commit(p)
            }
            Mode.SHIFT_SLIDE -> {
                commit(p)
                listener?.onShiftReleased(true)
            }
            Mode.POPUP -> {
                val s = p.popupItems.getOrNull(p.popupSel)
                if (s != null) listener?.onKeyText(s, null, null, null)
            }
            Mode.SPACE_CURSOR -> {
                if (!p.cursorMoved) commit(p)
            }
            Mode.DELETE_SWIPE -> listener?.onDeleteSwipe(p.deleteWords, true)
            Mode.GESTURE -> {
                addGesturePoint(p)
                val (pathLen, maxSpan) = gestureMetrics(p.gesture)
                if (pathLen < keyUnitW * 1.25f || maxSpan < keyUnitW * 1.05f) {
                    // Too short to be a real word swipe — treat as a normal tap on the initial key.
                    trail.clear()
                    commit(p)
                } else {
                    listener?.onGesture(p.gesture.toList())
                }
            }
            else -> {}
        }
        p.mode = Mode.CONSUMED
    }

    private fun commit(p: Ptr) {
        val k = p.key ?: return
        if (k.code == Codes.DELETE && p.repeatCount > 0) return
        when (k.kind) {
            KeyKind.LETTER, KeyKind.CHAR -> {
                lastTapCommitTime = SystemClock.uptimeMillis()
                listener?.onKeyText(k.text, k, Pt(p.corrX, p.corrY), Pt(p.downX, p.downY))
            }
            KeyKind.SPACE -> {
                lastTapCommitTime = SystemClock.uptimeMillis()
                listener?.onFunction(Codes.SPACE)
            }
            else -> listener?.onFunction(k.code)
        }
    }

    private fun scheduleLongPress(p: Ptr) {
        val k = p.key ?: return
        val delay = if (k.code == Codes.DELETE) 380L else prefs.longPressDelay.toLong()
        val r = Runnable {
            if (p.mode != Mode.NORMAL || !pointers.containsKey(p.id)) return@Runnable
            when {
                k.code == Codes.DELETE -> startRepeat(p)
                k.popup.isNotEmpty() -> {
                    p.mode = Mode.POPUP; p.showPreview = false
                    p.popupItems = k.popup; p.popupSel = 0
                    haptic(Haptics.Kind.LONG_PRESS)
                    invalidate()
                }
                k.kind == KeyKind.FUNCTION || k.kind == KeyKind.SPACE || k.kind == KeyKind.ENTER -> {
                    val code = if (k.kind == KeyKind.SPACE) Codes.SPACE else k.code
                    if (k.code == Codes.SHIFT && p.shiftUsed) return@Runnable
                    if (listener?.onLongPressFunction(code) == true) { haptic(Haptics.Kind.LONG_PRESS); p.mode = Mode.CONSUMED; invalidate() }
                }
            }
        }
        p.longPress = r
        handler.postDelayed(r, delay)
    }

    private fun startRepeat(p: Ptr) {
        val r = object : Runnable {
            override fun run() {
                if (!pointers.containsKey(p.id) || p.mode != Mode.NORMAL) return
                p.repeatCount++
                haptic(Haptics.Kind.TICK)
                listener?.onFunction(if (p.repeatCount > 22) Codes.DELETE * 100 else Codes.DELETE)
                handler.postDelayed(this, if (p.repeatCount > 22) 110L else if (p.repeatCount > 8) 35L else 55L)
            }
        }
        p.repeat = r
        handler.post(r)
    }

    private fun cancelTimers(p: Ptr) {
        p.longPress?.let { handler.removeCallbacks(it) }; p.longPress = null
        p.repeat?.let { handler.removeCallbacks(it) }; p.repeat = null
    }

    fun cancelAll() {
        pointers.values.forEach { cancelTimers(it) }
        pointers.clear(); trail.clear(); invalidate()
    }
}
