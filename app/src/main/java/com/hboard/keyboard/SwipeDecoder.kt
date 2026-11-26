package com.hboard.keyboard

import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/** Gesture (glide) typing decoder: matches the finger trail against ideal key-to-key paths. */
class SwipeDecoder(private val suggester: Suggester, private val user: UserData) {

    class Geometry(val centers: Map<Char, Pt>, val keyW: Float, val keyH: Float)

    private val n = 40

    companion object {
        // Tuned with PrecisionTest.tuneSwipe (simulated noisy gestures on a 1080px keyboard).
        var W_FREQ = 0.7f
        var W_LOC_SHAPE = 3.5f
        var W_LOC = 2.4f
        var W_NORM = 4f
    }

    private fun resample(pts: List<Pt>, count: Int): Array<Pt> {
        val out = Array(count) { Pt() }
        if (pts.size == 1) { for (i in 0 until count) out[i].set(pts[0]); return out }
        var total = 0f
        for (i in 1 until pts.size) total += hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
        if (total < 1e-3f) { for (i in 0 until count) out[i].set(pts[0]); return out }
        val step = total / (count - 1)
        out[0].set(pts[0])
        var idx = 1; var acc = 0f; var j = 1
        var px = pts[0].x; var py = pts[0].y
        while (j < pts.size && idx < count) {
            val qx = pts[j].x; val qy = pts[j].y
            val d = hypot(qx - px, qy - py)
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

    private fun normalize(a: Array<Pt>): Array<Pt> {
        var cx = 0f; var cy = 0f
        for (p in a) { cx += p.x; cy += p.y }
        cx /= a.size; cy /= a.size
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in a) { minX = minOf(minX, p.x); maxX = maxOf(maxX, p.x); minY = minOf(minY, p.y); maxY = maxOf(maxY, p.y) }
        val sc = maxOf(maxX - minX, maxY - minY, 0.5f)
        return Array(a.size) { Pt((a[it].x - cx) / sc, (a[it].y - cy) / sc) }
    }

    private fun normShape(ideal: Array<Pt>, userNorm: Array<Pt>): Float {
        val a = normalize(ideal)
        var d = 0f
        for (i in a.indices) d += hypot(a[i].x - userNorm[i].x, a[i].y - userNorm[i].y)
        return d / a.size
    }

    private fun pathLen(p: List<Pt>): Float { var t = 0f; for (i in 1 until p.size) t += hypot(p[i].x - p[i - 1].x, p[i].y - p[i - 1].y); return t }

    fun decode(raw: List<Pt>, g: Geometry, prevWord: String?): List<Suggestion> {
        if (raw.size < 2 || !suggester.ready) return emptyList()
        // Work in key units so distances are resolution independent.
        val pts = raw.map { Pt(it.x / g.keyW, it.y / g.keyH) }
        val centers = g.centers.mapValues { Pt(it.value.x / g.keyW, it.value.y / g.keyH) }
        val up = resample(pts, n)
        val upNorm = normalize(up)
        val userLen = pathLen(pts)
        val start = pts.first(); val end = pts.last()

        fun near(p: Pt, maxD: Float) = centers.entries.map { it.key to hypot(it.value.x - p.x, it.value.y - p.y) }
            .filter { it.second < maxD }.sortedBy { it.second }.take(3).map { it.first }

        val starts = near(start, 1.1f); val ends = near(end, 1.1f)
        if (starts.isEmpty() || ends.isEmpty()) return emptyList()

        val results = HashMap<String, Suggestion>()
        fun consider(word: String, freq: Int) {
            val seq = ArrayList<Pt>(word.length)
            var last: Char? = null
            for (ch in word) {
                val b = Chars.base(ch)
                val c = centers[b] ?: return
                if (b != last) seq += c
                last = b
            }
            if (seq.isEmpty()) return
            val idealLen = pathLen(seq)
            if (seq.size > 1 && (userLen < idealLen * 0.45f || userLen > idealLen * 2.6f + 1.5f)) return
            // Every letter must be passed close to.
            var locSum = 0f
            for (c in seq) {
                var best = Float.MAX_VALUE
                for (p in up) { val d = (p.x - c.x) * (p.x - c.x) + (p.y - c.y) * (p.y - c.y); if (d < best) best = d }
                val d = sqrt(best)
                if (d > 1.15f) return
                locSum += d
            }
            val ideal = if (seq.size == 1) Array(n) { Pt(seq[0].x, seq[0].y) } else resample(seq, n)
            var shape = 0f
            for (i in 0 until n) shape += hypot(ideal[i].x - up[i].x, ideal[i].y - up[i].y)
            shape /= n
            // Scale/position-invariant shape: tolerant of swipes drawn slightly off or smaller/bigger.
            val norm = normShape(ideal, upNorm)
            val loc = locSum / seq.size
            var s = freq / 100f * W_FREQ - shape * W_LOC_SHAPE - loc * W_LOC - norm * W_NORM
            s += user.unigramBoost(word) - suggester.langPenalty(word)
            if (prevWord != null) s += user.bigramBoost(prevWord, word)
            val prev = results[word]
            if (prev == null || prev.score < s) results[word] = Suggestion(word, s, shape + loc)
        }

        for (d in suggester.dicts) {
            for (a in starts) for (b in ends) {
                val idx = d.swipeIndex[(a.code shl 16) or b.code] ?: continue
                val lim = min(idx.size, 2500)
                for (k in 0 until lim) consider(d.words[idx[k]], d.freqs[idx[k]])
            }
        }
        for ((w, c) in user.allUserWords()) {
            if (Chars.base(w.first()) in starts && Chars.base(w.last()) in ends) consider(w, 450 + min(c, 20) * 10)
        }
        return results.values.filter { !user.isBlocked(it.word) }.sortedByDescending { it.score }.take(5)
    }
}
