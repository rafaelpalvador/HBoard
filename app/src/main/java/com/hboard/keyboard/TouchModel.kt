package com.hboard.keyboard

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max

/** Plain 2D point (kept free of Android classes so the typing engine can be unit-tested on the JVM). */
class Pt(var x: Float = 0f, var y: Float = 0f) {
    fun set(nx: Float, ny: Float) { x = nx; y = ny }
    fun set(o: Pt) { x = o.x; y = o.y }
}

/** Places the keys of a layout inside a rectangle. Returns (key unit width, unit row height). */
fun layoutKeys(l: KbLayout, w: Float, top: Float, usableH: Float, padX: Float, split: Boolean): Pair<Float, Float> {
    val totalFactor = l.rows.sumOf { it.heightFactor.toDouble() }.toFloat()
    val unitRow = usableH / totalFactor
    val maxUnits = max(10f, l.rows.maxOf { r -> r.keys.sumOf { it.width.toDouble() }.toFloat() })
    val isNum = l.id == "numpad" || l.id == "phone"
    val gapFrac = if (split && !isNum) 0.2f else 0f
    val avail = w - 2 * padX - w * gapFrac
    var unitW = avail / maxUnits
    var y = top
    for (row in l.rows) {
        val units = row.keys.sumOf { it.width.toDouble() }.toFloat()
        val uw = if (isNum) avail / units else avail / maxUnits
        if (isNum) unitW = avail / 10f
        var x = padX + (avail - units * uw) / 2f
        val mid = padX + avail / 2f
        val rh = unitRow * row.heightFactor
        val gap = w * gapFrac
        var shifted = false
        for (k in row.keys) {
            var kw = k.width * uw
            if (gap > 0f && !shifted) {
                if (k.kind == KeyKind.SPACE && x < mid && x + kw > mid) { kw += gap; shifted = true }
                else if (x + kw / 2f > mid) { x += gap; shifted = true }
            }
            k.x = x; k.y = y; k.w = kw; k.h = rh
            x += kw
        }
        y += rh
    }
    return unitW to unitRow
}

/**
 * The precision core: maps raw touches to keys using (1) the user's learned touch offset per key and
 * (2) a language model that enlarges the keys of likely next letters, and scores how plausible it
 * is that a touch meant a given letter (used by the corrector).
 */
class TouchModel(val layout: KbLayout, val keyW: Float, val rowH: Float) {
    private val letterKeys: Map<Char, Key> = layout.allKeys.filter { it.isLetter && it.label.length == 1 }.associateBy { it.label[0] }

    fun nearestKey(x: Float, y: Float): Key? {
        var best: Key? = null; var bd = Float.MAX_VALUE
        for (k in layout.allKeys) {
            val dx = if (x < k.x) k.x - x else if (x > k.x + k.w) x - (k.x + k.w) else 0f
            val dy = if (y < k.y) k.y - y else if (y > k.y + k.h) y - (k.y + k.h) else 0f
            val d = dx * dx + dy * dy
            if (d < bd) { bd = d; best = k }
        }
        return best
    }

    class Hit(val key: Key, val x: Float, val y: Float)

    fun hit(x0: Float, y0: Float, bias: ((Char) -> FloatArray?)?, weights: Map<Char, Float>?): Hit? {
        val raw = nearestKey(x0, y0) ?: return null
        if (layout.id != "alpha" || !raw.isLetter) return Hit(raw, x0, y0)
        var x = x0; var y = y0
        if (bias != null) {
            val b = bias(raw.label[0])
            if (b != null) {
                x -= b[0].coerceIn(-0.35f, 0.35f) * keyW * 0.8f
                y -= b[1].coerceIn(-0.35f, 0.35f) * rowH * 0.8f
            }
        }
        val corrected = nearestKey(x, y) ?: raw
        if (weights.isNullOrEmpty() || !corrected.isLetter) return Hit(corrected, x, y)
        val wmax = weights.values.maxOrNull() ?: return Hit(corrected, x, y)
        var best = corrected; var bestScore = -Float.MAX_VALUE
        for (k in letterKeys.values) {
            val dx = (x - k.cx) / keyW; val dy = (y - k.cy) / rowH
            if (abs(dx) > 1.1f || abs(dy) > 0.9f) continue
            val g = -(dx * dx / (2 * SIGMA_X * SIGMA_X) + dy * dy / (2 * SIGMA_Y * SIGMA_Y))
            val kc = k.label[0]
            val wk = weights[kc] ?: weights[Chars.base(kc)] ?: (wmax - 5f)
            val lang = (LAMBDA * (wk - wmax) * ln(10f)).coerceIn(-MAX_LANG, 0f)
            val s = g + lang
            if (s > bestScore) { bestScore = s; best = k }
        }
        return Hit(best, x, y)
    }

    /** Key center in view coordinates for [c], used by supervised post-correction touch learning. */
    fun centerOf(c: Char): Pt? {
        val k = letterKeys[c] ?: letterKeys[Chars.base(c)] ?: return null
        return Pt(k.cx, k.cy)
    }

    /** Cost (0..1) of interpreting touch [p] (that produced [typed]) as letter [c]. */
    fun spatialCost(p: Pt?, typed: Char, c: Char): Float {
        val bc = Chars.base(c)
        val tb = Chars.base(typed)
        val dedicatedTarget = letterKeys[c]
        if (bc == tb) {
            // If user explicitly tapped a dedicated key (e.g. 'ç') on the right edge, don't treat it as 'c' for free.
            if (typed != c && letterKeys.containsKey(typed) && typed != tb) {
                // fall through to geometric distance
            } else return 0.06f
        }
        val target = dedicatedTarget ?: letterKeys[bc] ?: return 1f
        val ox: Float; val oy: Float
        if (p != null) { ox = p.x; oy = p.y } else {
            val k = letterKeys[typed] ?: letterKeys[tb] ?: return 1f
            ox = k.cx; oy = k.cy
        }
        val dx = (ox - target.cx) / keyW
        val dy = (oy - target.cy) / rowH
        val d2 = dx * dx + dy * dy
        val geo = (0.22f + 0.62f * d2).coerceIn(0.3f, 1.6f)
        return if (PHONETIC.contains(pairKey(tb, bc))) minOf(geo, 0.75f) else geo
    }

    private fun pairKey(a: Char, b: Char) = if (a < b) "$a$b" else "$b$a"

    fun geometry(): SwipeDecoder.Geometry =
        SwipeDecoder.Geometry(letterKeys.mapValues { Pt(it.value.cx, it.value.cy) }, keyW, rowH)

    companion object {
        const val SIGMA_X = 0.37f
        const val SIGMA_Y = 0.34f
        const val LAMBDA = 0.25f
        const val MAX_LANG = 1.3f
        /** Letters people confuse by sound, not by position (Portuguese and English spelling). */
        val PHONETIC = setOf("cs", "cz", "sz", "sx", "xz", "gj", "iy", "ck", "ei", "ou", "mn", "ul")
    }
}
