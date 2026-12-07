package com.hboard.keyboard

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Gesture (glide) typing decoder: matches the finger trail against ideal key-to-key paths using
 * banded Dynamic Time Warping (DTW), turning-angle corner anchors, scale-normalized shape matching,
 * and contextual language-model scoring.
 */
class SwipeDecoder(private val suggester: Suggester, private val user: UserData) {

    class Geometry(val centers: Map<Char, Pt>, val keyW: Float, val keyH: Float)

    private val n = 36
    private val band = 2

    companion object {
        var W_FREQ = 0.7f
        var W_LOC_SHAPE = 3.5f
        var W_LOC = 2.4f
        var W_NORM = 4.0f
        var W_CORNER = 0.22f
        var W_END = 0.85f
    }

    private fun dist(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)

    private fun resample(pts: List<Pt>, count: Int, out: Array<Pt>): Array<Pt> {
        if (pts.size == 1) { for (i in 0 until count) out[i].set(pts[0]); return out }
        var total = 0f
        for (i in 1 until pts.size) total += dist(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
        if (total < 1e-3f) { for (i in 0 until count) out[i].set(pts[0]); return out }
        val step = total / (count - 1)
        out[0].set(pts[0])
        var idx = 1; var acc = 0f; var j = 1
        var px = pts[0].x; var py = pts[0].y
        while (j < pts.size && idx < count) {
            val qx = pts[j].x; val qy = pts[j].y
            val d = dist(qx - px, qy - py)
            if (acc + d >= step && d > 0) {
                val t = (step - acc) / d
                val nx = px + t * (qx - px); val ny = py + t * (qy - py)
                out[idx++].set(nx, ny)
                px = nx; py = ny; acc = 0f
            } else { acc += d; px = qx; py = qy; j++ }
        }
        while (idx < count) out[idx++].set(pts.last())
        return out
    }

    private fun normalize(a: Array<Pt>, out: Array<Pt>): Array<Pt> {
        var cx = 0f; var cy = 0f
        for (p in a) { cx += p.x; cy += p.y }
        cx /= a.size; cy /= a.size
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in a) { minX = minOf(minX, p.x); maxX = maxOf(maxX, p.x); minY = minOf(minY, p.y); maxY = maxOf(maxY, p.y) }
        val sc = maxOf(maxX - minX, maxY - minY, 0.5f)
        for (i in a.indices) out[i].set((a[i].x - cx) / sc, (a[i].y - cy) / sc)
        return out
    }

    /** Banded Dynamic Time Warping distance (Sakoe-Chiba band) averaged over path length. */
    private fun bandedDtw(a: Array<Pt>, b: Array<Pt>, prev: FloatArray, cur: FloatArray): Float {
        val m = a.size
        prev.fill(Float.MAX_VALUE)
        cur.fill(Float.MAX_VALUE)
        prev[0] = dist(a[0].x - b[0].x, a[0].y - b[0].y)
        for (j in 1..min(band, m - 1)) prev[j] = prev[j - 1] + dist(a[0].x - b[j].x, a[0].y - b[j].y)
        var p = prev; var c = cur
        for (i in 1 until m) {
            val lo = max(0, i - band)
            val hi = min(m - 1, i + band)
            if (lo > 0) c[lo - 1] = Float.MAX_VALUE
            val ai = a[i]
            for (j in lo..hi) {
                val bj = b[j]
                val d = dist(ai.x - bj.x, ai.y - bj.y)
                var best = p[j]
                if (j > lo && c[j - 1] < best) best = c[j - 1]
                if (j > 0 && p[j - 1] < best) best = p[j - 1]
                c[j] = d + best
            }
            if (hi + 1 < m) c[hi + 1] = Float.MAX_VALUE
            val tmp = p; p = c; c = tmp
        }
        return p[m - 1] / m
    }

    /** Detects sharp turning points (corners > ~45 deg) along the resampled user trail. */
    private fun detectCorners(up: Array<Pt>): List<Pt> {
        val out = ArrayList<Pt>(6)
        val stride = 2
        var i = stride
        while (i < up.size - stride) {
            val v1x = up[i].x - up[i - stride].x; val v1y = up[i].y - up[i - stride].y
            val v2x = up[i + stride].x - up[i].x; val v2y = up[i + stride].y - up[i].y
            val n1 = dist(v1x, v1y); val n2 = dist(v2x, v2y)
            if (n1 > 0.25f && n2 > 0.25f) {
                val cosA = (v1x * v2x + v1y * v2y) / (n1 * n2)
                if (cosA < 0.70f) {
                    out += up[i]
                    i += stride // avoid double-counting the same corner
                    continue
                }
            }
            i++
        }
        return out
    }

    private fun pathLen(p: List<Pt>): Float { var t = 0f; for (i in 1 until p.size) t += dist(p[i].x - p[i - 1].x, p[i].y - p[i - 1].y); return t }

    fun decode(raw: List<Pt>, g: Geometry, prevWord: String?, prev2: String? = null): List<Suggestion> {
        if (raw.size < 2 || !suggester.ready || g.keyW <= 0f || g.keyH <= 0f) return emptyList()
        // Work in key units so distances are resolution independent.
        val pts = raw.map { Pt(it.x / g.keyW, it.y / g.keyH) }
        val centers = g.centers.mapValues { Pt(it.value.x / g.keyW, it.value.y / g.keyH) }
        val up = resample(pts, n, Array(n) { Pt() })
        val upNorm = normalize(up, Array(n) { Pt() })
        val corners = detectCorners(up)
        val userLen = pathLen(pts)
        if (userLen < 1.1f) return emptyList()
        val start = pts.first(); val end = pts.last()

        fun near(p: Pt, maxD: Float) = centers.entries.map { it.key to dist(it.value.x - p.x, it.value.y - p.y) }
            .filter { it.second < maxD }.sortedBy { it.second }.take(3).map { it.first }

        val starts = near(start, 1.1f); val ends = near(end, 1.1f)
        if (starts.isEmpty() || ends.isEmpty()) return emptyList()

        // Pre-allocated scratch buffers for zero-GC inner loop.
        val idealBuf = Array(n) { Pt() }
        val idealNormBuf = Array(n) { Pt() }
        val dtwPrev = FloatArray(n)
        val dtwCur = FloatArray(n)
        val seq = ArrayList<Pt>(24)

        val results = HashMap<String, Suggestion>()
        fun consider(word: String, freq: Int, langPen: Float) {
            seq.clear()
            var last: Char? = null
            for (ch in word) {
                if (ch == '\'') continue
                val b = Chars.base(ch)
                val c = centers[b] ?: return
                if (b != last) seq += c
                last = b
            }
            if (seq.size < 2) return
            val idealLen = pathLen(seq)
            if (seq.size > 1 && (userLen < idealLen * 0.45f || userLen > idealLen * 2.6f + 1.5f)) return
            // Every letter must be passed close to.
            var locSum = 0f
            for (c in seq) {
                var best = Float.MAX_VALUE
                for (p in up) { val dx = p.x - c.x; val dy = p.y - c.y; val d = dx * dx + dy * dy; if (d < best) best = d }
                val d = sqrt(best)
                if (d > 1.15f) return
                locSum += d
            }
            val ideal = if (seq.size == 1) { for (i in 0 until n) idealBuf[i].set(seq[0]); idealBuf } else resample(seq, n, idealBuf)
            var linear = 0f
            for (i in 0 until n) linear += dist(ideal[i].x - up[i].x, ideal[i].y - up[i].y)
            linear /= n
            if (linear > 2.2f) return
            val dtw = bandedDtw(ideal, up, dtwPrev, dtwCur)
            val shape = linear * 0.70f + dtw * 0.30f
            // Scale/position-invariant shape: tolerant of swipes drawn slightly off or smaller/bigger.
            val idealNorm = normalize(ideal, idealNormBuf)
            var norm = 0f
            for (i in 0 until n) norm += dist(idealNorm[i].x - upNorm[i].x, idealNorm[i].y - upNorm[i].y)
            norm /= n
            // Corner anchor penalty: sharp turns in user gesture should align near a letter in the candidate.
            var cornerPen = 0f
            if (corners.isNotEmpty()) {
                for (cp in corners) {
                    var best = Float.MAX_VALUE
                    for (c in seq) { val dx = cp.x - c.x; val dy = cp.y - c.y; val d = dx * dx + dy * dy; if (d < best) best = d }
                    cornerPen += sqrt(best)
                }
                cornerPen /= corners.size
            }
            val endErr = (dist(start.x - seq.first().x, start.y - seq.first().y) +
                dist(end.x - seq.last().x, end.y - seq.last().y)) * 0.5f
            val loc = locSum / seq.size
            var s = freq / 100f * W_FREQ - shape * W_LOC_SHAPE - loc * W_LOC - norm * W_NORM - cornerPen * W_CORNER - endErr * W_END
            s += user.unigramBoost(word) - langPen
            if (prevWord != null) s += suggester.contextBoost(prev2, prevWord, word)
            val prev = results[word]
            if (prev == null || prev.score < s) results[word] = Suggestion(word, s, shape + loc)
        }

        for (d in suggester.dicts) {
            val lp = suggester.langWeightPenalty(d.lang)
            for (a in starts) for (b in ends) {
                val idx = d.swipeIndex[(a.code shl 16) or b.code] ?: continue
                val lim = min(idx.size, 2500)
                for (k in 0 until lim) consider(d.words[idx[k]], d.freqs[idx[k]], lp)
            }
        }
        for ((w, c) in user.allUserWords()) {
            var fc = '\u0000'; var lc = '\u0000'
            for (ch in w) if (ch != '\'') { if (fc == '\u0000') fc = ch; lc = ch }
            if (fc != '\u0000' && Chars.base(fc) in starts && Chars.base(lc) in ends) {
                consider(w, 450 + min(c, 20) * 10, 0f)
            }
        }
        return results.values.filter { !user.isBlocked(it.word) }.sortedByDescending { it.score }.take(6)
    }
}
