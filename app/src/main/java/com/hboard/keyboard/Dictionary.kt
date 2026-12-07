package com.hboard.keyboard

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

object Chars {
    private val baseCache = ConcurrentHashMap<Char, Char>()
    private val latinBase = CharArray(256) { code ->
        val c = code.toChar()
        when {
            c in 'a'..'z' -> c
            c in 'A'..'Z' -> (code + 32).toChar()
            code < 128 -> c
            else -> {
                val n = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
                val b = n.firstOrNull { ch -> Character.getType(ch) != Character.NON_SPACING_MARK.toInt() } ?: c
                b.lowercaseChar()
            }
        }
    }

    /** "ã" -> "a", "ç" -> "c". Used to make correction accent-insensitive. */
    fun base(c: Char): Char {
        val code = c.code
        if (code < 256) return latinBase[code]
        return baseCache.computeIfAbsent(c) {
            val n = Normalizer.normalize(it.toString(), Normalizer.Form.NFD)
            val b = n.firstOrNull { ch -> Character.getType(ch) != Character.NON_SPACING_MARK.toInt() } ?: it
            b.lowercaseChar()
        }
    }

    fun baseString(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(base(c))
        return sb.toString()
    }

    fun isWordChar(c: Char) = Character.isLetter(c) || c == '\'' || c == '’'
}

/** Compact array-backed trie. Node 0 is the root. */
class Trie(capacity: Int = 1 shl 18) {
    var size = 1
    var ch = CharArray(capacity)
    var firstChild = IntArray(capacity) { -1 }
    var next = IntArray(capacity) { -1 }
    var freq = IntArray(capacity)      // word frequency at this node (0 = not a word end)
    var maxFreq = IntArray(capacity)   // best word frequency in this subtree

    private fun grow() {
        val n = ch.size * 2
        ch = ch.copyOf(n)
        firstChild = firstChild.copyOf(n).also { it.fill(-1, size, n) }
        next = next.copyOf(n).also { it.fill(-1, size, n) }
        freq = freq.copyOf(n)
        maxFreq = maxFreq.copyOf(n)
    }

    fun child(node: Int, c: Char): Int {
        var k = firstChild[node]
        while (k >= 0) { if (ch[k] == c) return k; k = next[k] }
        return -1
    }

    fun insert(word: String, f: Int) {
        var node = 0
        if (f > maxFreq[0]) maxFreq[0] = f
        for (c in word) {
            var k = child(node, c)
            if (k < 0) {
                if (size >= ch.size) grow()
                k = size++
                ch[k] = c
                next[k] = firstChild[node]
                firstChild[node] = k
            }
            if (f > maxFreq[k]) maxFreq[k] = f
            node = k
        }
        if (f > freq[node]) freq[node] = f
    }

    fun find(word: CharSequence): Int {
        var node = 0
        for (c in word) { node = child(node, c); if (node < 0) return -1 }
        return node
    }

    /** Finds all nodes reachable from [prefix] matching by base letter (so "fami" reaches "famí"). */
    fun findAccentInsensitive(prefix: CharSequence): IntArray {
        var cur = intArrayOf(0)
        var curLen = 1
        var nextBuf = IntArray(8)
        for (idx in 0 until prefix.length) {
            val target = Chars.base(prefix[idx])
            var nextLen = 0
            for (i in 0 until curLen) {
                var k = firstChild[cur[i]]
                while (k >= 0) {
                    if (Chars.base(ch[k]) == target) {
                        if (nextLen >= nextBuf.size) nextBuf = nextBuf.copyOf(nextBuf.size * 2)
                        nextBuf[nextLen++] = k
                    }
                    k = next[k]
                }
            }
            if (nextLen == 0) return IntArray(0)
            val tmp = cur; cur = nextBuf; nextBuf = tmp; curLen = nextLen
        }
        return cur.copyOf(curLen)
    }

    fun freqOf(word: String): Int { val n = find(word); return if (n < 0) 0 else freq[n] }

    /** Finds the highest-frequency word in the trie whose base letters match [word] exactly. */
    fun bestAccentMatch(word: CharSequence): Pair<String, Int>? {
        val len = word.length
        if (len == 0) return null
        val sb = StringBuilder(len)
        var bestWord: String? = null
        var bestFreq = 0
        fun dfs(node: Int, idx: Int) {
            if (idx == len) {
                val f = freq[node]
                if (f > bestFreq) { bestFreq = f; bestWord = sb.toString() }
                return
            }
            val target = Chars.base(word[idx])
            var k = firstChild[node]
            while (k >= 0) {
                if (maxFreq[k] > bestFreq && Chars.base(ch[k]) == target) {
                    sb.append(ch[k])
                    dfs(k, idx + 1)
                    sb.setLength(sb.length - 1)
                }
                k = next[k]
            }
        }
        dfs(0, 0)
        return bestWord?.let { it to bestFreq }
    }

    /** Orders every node's child list by descending maxFreq so branch-and-bound DFS finds top words first. */
    fun sortChildrenByMaxFreq() {
        val buf = IntArray(64)
        for (node in 0 until size) {
            var k = firstChild[node]
            if (k < 0 || next[k] < 0) continue
            var len = 0
            var arr = buf
            while (k >= 0) {
                if (len >= arr.size) arr = arr.copyOf(arr.size * 2)
                arr[len++] = k
                k = next[k]
            }
            // Insertion sort descending by maxFreq (small branching factor: typically 2..28).
            for (i in 1 until len) {
                val cur = arr[i]; val f = maxFreq[cur]
                var j = i - 1
                while (j >= 0 && maxFreq[arr[j]] < f) { arr[j + 1] = arr[j]; j-- }
                arr[j + 1] = cur
            }
            firstChild[node] = arr[0]
            for (i in 0 until len - 1) next[arr[i]] = arr[i + 1]
            next[arr[len - 1]] = -1
        }
    }
}

class LangDict(val lang: String) {
    val trie = Trie()
    val lm = LanguageModel(lang)
    lateinit var words: Array<String>
    lateinit var freqs: IntArray
    /** For gesture typing: words indexed by (first base char, last base char). */
    val swipeIndex = HashMap<Int, IntArray>()
    /** Top frequent words, used as a fallback for predictions. */
    val top = ArrayList<String>()

    fun load(ctx: Context) {
        loadFrom(ctx.assets.open("dict_$lang.txt"))
        lm.load(ctx)
    }

    fun loadFrom(input: java.io.InputStream) {
        val ws = ArrayList<String>(90000); val fs = ArrayList<Int>(90000)
        BufferedReader(InputStreamReader(input, Charsets.UTF_8), 1 shl 16).use { r ->
            while (true) {
                val line = r.readLine() ?: break
                val t = line.indexOf('\t'); if (t <= 0) continue
                val w = line.substring(0, t); val f = line.substring(t + 1).trim().toIntOrNull() ?: continue
                ws += w; fs += f
                trie.insert(w, f)
            }
        }
        trie.sortChildrenByMaxFreq()
        words = ws.toTypedArray(); freqs = fs.toIntArray()
        val tmp = HashMap<Int, ArrayList<Int>>()
        for (i in words.indices) {
            val w = words[i]
            if (w.length < 2 || w.contains('-')) continue
            // Allow contractions like "don't" / "it's" in swipe by indexing their first/last letters.
            var firstC = '\u0000'; var lastC = '\u0000'
            for (c in w) if (c != '\'') { if (firstC == '\u0000') firstC = c; lastC = c }
            if (firstC == '\u0000' || lastC == '\u0000') continue
            val key = (Chars.base(firstC).code shl 16) or Chars.base(lastC).code
            tmp.getOrPut(key) { ArrayList() }.add(i)
        }
        for ((k, v) in tmp) swipeIndex[k] = v.toIntArray()
        for (i in 0 until min(40, words.size)) top += words[i]
    }
}

/** Provides the geometric cost of the user meaning char [c] when they touched for input index [i]. */
fun interface SpatialCost { fun cost(i: Int, c: Char): Float }

data class Suggestion(
    val word: String,
    val score: Float,
    val cost: Float,
    val isCompletion: Boolean = false,
    val fromUser: Boolean = false,
)

class Suggester(private val ctx: Context, private val user: UserData) {
    @Volatile var dicts: List<LangDict> = emptyList()
    @Volatile var ready = false

    fun loadAsync(langs: Set<String>, done: () -> Unit) {
        val wanted = langs.toList().sortedBy { if (it == "pt") 0 else 1 }
        if (ready && dicts.map { it.lang } == wanted) { done(); return }
        Thread {
            try {
                val list = wanted.map { l -> dicts.firstOrNull { it.lang == l } ?: LangDict(l).also { it.load(ctx) } }
                dicts = list; ready = true
            } catch (t: Throwable) { t.printStackTrace() }
            done()
        }.apply { priority = Thread.NORM_PRIORITY - 1 }.start()
    }

    // Recent language usage, so a Portuguese sentence prefers Portuguese words (and vice versa).
    private val langUse = HashMap<String, Float>()
    @Volatile var primaryLang = "pt"

    fun noteWord(word: String) {
        val lw = word.lowercase()
        if (dicts.size < 2) return
        var bestLang: String? = null
        var bestFreq = 0
        var secondFreq = 0
        for (d in dicts) {
            val f = d.trie.freqOf(lw)
            if (f > bestFreq) { secondFreq = bestFreq; bestFreq = f; bestLang = d.lang }
            else if (f > secondFreq) { secondFreq = f }
        }
        if (bestLang == null || bestFreq <= 0) return
        if (secondFreq > 0 && bestFreq - secondFreq < 100) return
        for (k in langUse.keys.toList()) langUse[k] = langUse[k]!! * 0.85f
        langUse[bestLang] = (langUse[bestLang] ?: 0f) + 1f
    }

    fun langWeightPenalty(lang: String): Float {
        if (dicts.size < 2) return 0f
        val total = dicts.sumOf { (langUse[it.lang] ?: 0f).toDouble() }.toFloat() + 1.5f
        val share = ((langUse[lang] ?: 0f) + if (lang == primaryLang) 0.95f else 0.18f) / total
        return ((0.5f - share).coerceAtLeast(0f) * 2.5f).coerceAtMost(1.25f)
    }

    fun langPenalty(word: String): Float {
        if (dicts.size < 2) return 0f
        var best = Float.MAX_VALUE
        for (d in dicts) {
            if (d.trie.freqOf(word) <= 0) continue
            val p = langWeightPenalty(d.lang)
            if (p < best) best = p
        }
        return if (best == Float.MAX_VALUE) 0f else best
    }

    fun dictFreq(word: String): Int {
        var best = 0
        val lw = word.lowercase()
        for (d in dicts) best = max(best, d.trie.freqOf(lw))
        return best
    }

    private fun bestDictScore(word: String): Float {
        var best = -Float.MAX_VALUE
        for (d in dicts) {
            val f = d.trie.freqOf(word)
            if (f > 0) best = max(best, f / 100f - langWeightPenalty(d.lang))
        }
        return if (best == -Float.MAX_VALUE) 0f else best
    }

    fun isKnown(word: String): Boolean {
        val lw = word.lowercase()
        return dictFreq(lw) > 0 || user.isUserWord(lw)
    }

    fun lmBigramBoost(prev: String, word: String): Float {
        var best = 0f
        for (d in dicts) best = max(best, d.lm.bigramBoost(prev, word) * (1f - langWeightPenalty(d.lang) * 0.5f))
        return best
    }

    fun lmTrigramBoost(prev2: String, prev1: String, word: String): Float {
        var best = 0f
        for (d in dicts) best = max(best, d.lm.trigramBoost(prev2, prev1, word) * (1f - langWeightPenalty(d.lang) * 0.5f))
        return best
    }

    fun contextBoost(prev2: String?, prev1: String?, word: String): Float {
        if (prev1 == null) return 0f
        var b = user.bigramBoost(prev1, word) + lmBigramBoost(prev1, word)
        if (prev2 != null) b += lmTrigramBoost(prev2, prev1, word)
        return b.coerceAtMost(2.6f)
    }

    /** Relative likelihood of each next char after [prefix], used to resize touch targets dynamically. */
    fun nextCharWeights(prefix: String, prevWord: String? = null, prev2: String? = null): Map<Char, Float> {
        val out = HashMap<Char, Float>()
        val lp = prefix.lowercase()
        for (d in dicts) {
            val penalty = langWeightPenalty(d.lang)
            val nodes = d.trie.findAccentInsensitive(lp)
            for (node in nodes) {
                var k = d.trie.firstChild[node]
                while (k >= 0) {
                    val ch = d.trie.ch[k]
                    val b = Chars.base(ch)
                    val v = d.trie.maxFreq[k] / 100f - penalty
                    if ((out[b] ?: -Float.MAX_VALUE) < v) out[b] = v
                    if (ch == 'ç' && (out['ç'] ?: -Float.MAX_VALUE) < v) out['ç'] = v
                    k = d.trie.next[k]
                }
            }
        }
        // Context-aware adaptive hitbox: boost letters of likely next words given prevWord/prev2.
        if (prevWord != null && lp.length <= 2) {
            val baseLp = Chars.baseString(lp)
            for (pred in predictNext(prevWord, prev2, 6)) {
                val firstTok = pred.substringBefore(' ')
                if (firstTok.length > lp.length && Chars.baseString(firstTok).startsWith(baseLp)) {
                    val ch = firstTok[lp.length]
                    val b = Chars.base(ch)
                    out[b] = max(out[b] ?: 0f, 6.2f)
                    if (ch == 'ç') out['ç'] = max(out['ç'] ?: 0f, 6.2f)
                }
            }
        }
        for ((w, _) in user.userWordsWithPrefix(lp)) {
            if (w.length > lp.length) {
                val ch = w[lp.length]
                val b = Chars.base(ch)
                out[b] = max(out[b] ?: 0f, 5f)
                if (ch == 'ç') out['ç'] = max(out['ç'] ?: 0f, 5f)
            }
        }
        return out
    }

    private class Collector(val limit: Int) {
        val best = HashMap<String, Suggestion>()
        private val topScores = FloatArray(limit) { -Float.MAX_VALUE }
        private var nonCompCount = 0
        var cutoff = -Float.MAX_VALUE
            private set

        fun add(s: Suggestion) {
            val prev = best[s.word]
            if (prev != null && prev.score >= s.score) return
            best[s.word] = s
            if (!s.isCompletion && s.score > cutoff) {
                if (prev == null || prev.isCompletion) {
                    if (nonCompCount < limit) {
                        topScores[nonCompCount++] = s.score
                        if (nonCompCount == limit) recomputeCutoff()
                    } else {
                        replaceMin(s.score)
                    }
                } else {
                    // Updated existing entry; refresh conservatively if full.
                    if (nonCompCount == limit) replaceMin(s.score)
                }
            }
        }

        private fun replaceMin(v: Float) {
            var minIdx = 0; var minV = topScores[0]
            for (i in 1 until limit) if (topScores[i] < minV) { minV = topScores[i]; minIdx = i }
            if (v > minV) { topScores[minIdx] = v; recomputeCutoff() }
        }

        private fun recomputeCutoff() {
            var m = topScores[0]
            for (i in 1 until limit) if (topScores[i] < m) m = topScores[i]
            cutoff = m
        }
    }

    /**
     * Core correction + completion + word-split search. [input] is the lowercase typed word.
     * Returns candidates sorted by score, best first.
     */
    fun suggest(
        input: String,
        spatial: SpatialCost,
        prevWord: String?,
        aggressive: Boolean,
        prev2: String? = null,
        allowSplit: Boolean = true,
    ): List<Suggestion> {
        if (input.isEmpty()) return emptyList()
        val n = input.length
        val inp = input.toCharArray()
        val baseInp = CharArray(n) { Chars.base(inp[it]) }
        val isDoubleInp = BooleanArray(n) { it > 0 && inp[it] == inp[it - 1] }
        val subCache = FloatArray(n * 256) { -1f }
        val maxCost = when {
            n <= 1 -> 0.6f
            n <= 3 -> 1.25f
            n <= 5 -> 1.9f
            n <= 7 -> 2.35f
            n <= 10 -> 2.65f
            else -> 2.95f
        } + if (aggressive) 0.4f else 0f
        val col = Collector(8)
        val prefixNodes = ArrayList<Triple<LangDict, Int, Pair<String, Float>>>()
        val maxDepth = min(n + 3, 28)
        val dpRows = Array(maxDepth + 2) { FloatArray(n + 1) }
        val maxCtx = if (prevWord == null) 1.2f else 2.8f

        for (d in dicts) {
            val t = d.trie
            val lp = langWeightPenalty(d.lang)
            val row0 = dpRows[0]
            row0[0] = 0f
            for (j in 1..n) row0[j] = FIRST_CHAR_DEL + j * EXTRA
            val sb = StringBuilder(maxDepth + 2)
            fun dfs(node: Int, depth: Int, prevChar: Char, basePrev: Char, prevMin: Float, prevPrevMin: Float) {
                if (depth >= maxDepth) return
                val prev = dpRows[depth]
                val prevPrev = if (depth > 0) dpRows[depth - 1] else null
                val row = dpRows[depth + 1]
                val lbCost = if (depth > 0 && prevPrevMin + TRANSPOSE < prevMin) prevPrevMin + TRANSPOSE else prevMin
                val canBreakByFreq = lbCost > COMPLETION_MAX
                val freqBaseOffset = -lbCost * COST_WEIGHT - lp + maxCtx
                var k = t.firstChild[node]
                while (k >= 0) {
                    if (canBreakByFreq && t.maxFreq[k] / 100f + freqBaseOffset < col.cutoff) {
                        // Children are ordered by descending maxFreq; no remaining sibling can beat cutoff.
                        break
                    }
                    val c = t.ch[k]
                    val cCode = c.code
                    val baseC = Chars.base(c)
                    val omitCost = when {
                        c == '\'' -> OMIT_APOS
                        depth > 0 && c == prevChar -> OMIT_DOUBLE
                        depth > 0 && isVowel(baseC) -> OMIT_VOWEL
                        else -> OMIT
                    }
                    row[0] = prev[0] + omitCost
                    var rowMin = row[0]
                    for (j in 1..n) {
                        val jm1 = j - 1
                        val extraCost = if (isDoubleInp[jm1]) EXTRA_DOUBLE else EXTRA
                        var v = min(prev[j] + omitCost, row[jm1] + extraCost)
                        val sub = if (inp[jm1] == c) 0f else if (cCode < 256) {
                            val idx = (jm1 shl 8) or cCode
                            var sc = subCache[idx]
                            if (sc < 0f) {
                                sc = spatial.cost(jm1, c)
                                subCache[idx] = sc
                            }
                            sc
                        } else spatial.cost(jm1, c)
                        val sv = prev[jm1] + sub
                        if (sv < v) v = sv
                        if (prevPrev != null && j >= 2 && baseC == baseInp[j - 2] && basePrev == baseInp[jm1]) {
                            val accentPen = (if (c != inp[j - 2]) 0.06f else 0f) + (if (prevChar != inp[jm1]) 0.06f else 0f)
                            val tv = prevPrev[j - 2] + TRANSPOSE + accentPen
                            if (tv < v) v = tv
                        }
                        row[j] = v
                        if (v < rowMin) rowMin = v
                    }
                    if (rowMin <= maxCost) {
                        val canComplete = depth + 1 >= n && row[n] <= COMPLETION_MAX && t.maxFreq[k] > 0 && depth + 1 < 24
                        val mayReachCompletion = depth < n && rowMin <= COMPLETION_MAX
                        val upper = t.maxFreq[k] / 100f - rowMin * COST_WEIGHT - lp + maxCtx
                        if (canComplete || mayReachCompletion || upper >= col.cutoff) {
                            sb.append(c)
                            val f = t.freq[k]
                            if (f > 0 && row[n] <= maxCost) {
                                var endCost = row[n]
                                if (n <= 5 && sb.length <= n - 2) endCost += SHORT_DEL_PENALTY
                                if (endCost <= maxCost) {
                                    col.add(score(sb.toString(), f, endCost, prevWord, prev2, false, lp))
                                }
                            }
                            if (canComplete) {
                                prefixNodes += Triple(d, k, sb.toString() to row[n])
                            }
                            dfs(k, depth + 1, c, baseC, rowMin, prevMin)
                            sb.setLength(sb.length - 1)
                        }
                    }
                    k = t.next[k]
                }
            }
            dfs(0, 0, ' ', ' ', 0f, 0f)
        }

        // Completions: best words below each well-matched prefix node.
        prefixNodes.sortByDescending { it.first.trie.maxFreq[it.second] / 100f - langWeightPenalty(it.first.lang) - it.third.second * 2f }
        for ((d, node, pc) in prefixNodes.take(8)) {
            val lp = langWeightPenalty(d.lang)
            for ((w, f) in topInSubtree(d.trie, node, pc.first, 3)) {
                if (w.length <= n) continue
                val extra = (w.length - n).coerceAtMost(8)
                val s = score(w, f, pc.second, prevWord, prev2, true, lp)
                col.add(s.copy(score = s.score - COMPLETION_PENALTY - extra * 0.04f))
            }
        }

        // User-learned words (small set, linear scan).
        val baseInput = Chars.baseString(input)
        for ((w, cnt) in user.userWordsNear(input)) {
            if (dictFreq(w) > 0) continue  // dictionary words are already found (and boosted) via the trie
            val c = weightedDistance(inp, w, spatial)
            val f = (450 + min(cnt, 20) * 10)
            if (c <= maxCost) col.add(score(w, f, c, prevWord, prev2, false, 0f).copy(fromUser = true))
            else if (w.length > n && Chars.baseString(w).startsWith(baseInput)) {
                val extra = (w.length - n).coerceAtMost(8)
                val s = score(w, f, 0f, prevWord, prev2, true, 0f)
                col.add(s.copy(score = s.score - COMPLETION_PENALTY - extra * 0.04f, fromUser = true))
            }
        }

        // Missed-space / bottom-row space-typo word splitting ("muitosanos" -> "muitos anos", "tudovbem" -> "tudo bem").
        if (allowSplit && n >= 4 && !input.contains(' ') && !input.contains('-') && !input.contains('\'')) {
            val bestExact = col.best.values.filter { !it.isCompletion }.maxByOrNull { it.score }
            if (dictFreq(input) < RARE && (bestExact == null || bestExact.cost > 0.70f)) {
                for (split in findWordSplits(input, prevWord)) col.add(split)
            }
        }

        return col.best.values.filter { !user.isBlocked(it.word) }
            .sortedByDescending { it.score }.take(12)
    }

    /** Resolves an unaccented token to its best exact or accented dictionary form. */
    private fun resolveWordForSplit(tok: String): Pair<String, Float>? {
        var bestWord: String? = null
        var bestScore = -Float.MAX_VALUE
        for (d in dicts) {
            val lp = langWeightPenalty(d.lang)
            val exactF = d.trie.freqOf(tok)
            if (exactF > 0) {
                val s = exactF / 100f - lp
                if (s > bestScore) { bestScore = s; bestWord = tok }
            }
            if (tok.length >= 2) {
                val accMatch = d.trie.bestAccentMatch(tok)
                if (accMatch != null && accMatch.first != tok) {
                    val s = accMatch.second / 100f - lp - 0.10f
                    if (s > bestScore) { bestScore = s; bestWord = accMatch.first }
                }
            }
        }
        val acc = SPLIT_ACCENTS[tok]
        if (acc != null) {
            val s = bestDictScore(acc)
            if (s > bestScore) { bestScore = s; bestWord = acc }
        }
        return if (bestWord != null && bestScore > 0f) bestWord to bestScore else null
    }

    private fun findWordSplits(input: String, prevWord: String?): List<Suggestion> {
        val n = input.length
        val out = ArrayList<Suggestion>(4)
        // 1. Direct missed space: "muitosanos" -> "muitos anos", "tudobem" -> "tudo bem"
        for (k in 1 until n) {
            val leftRaw = input.substring(0, k)
            val rightRaw = input.substring(k)
            val oneChar = leftRaw.length == 1 || rightRaw.length == 1
            if ((leftRaw.length == 1 && leftRaw !in SINGLE_SPLIT_WORDS) || (rightRaw.length == 1 && rightRaw !in SINGLE_SPLIT_WORDS)) continue
            val l = resolveWordForSplit(leftRaw) ?: continue
            val r = resolveWordForSplit(rightRaw) ?: continue
            val (w1, s1) = l; val (w2, s2) = r
            val bg = contextBoost(null, w1, w2)
            val minS = min(s1, s2)
            val bothLong = leftRaw.length >= 3 && rightRaw.length >= 3
            if (oneChar && (minS < 5.0f || bg <= 0.2f)) continue
            if (!oneChar) {
                val reqMin = if (bothLong) 3.85f else 4.45f
                if (minS < reqMin && (bg <= 0.2f || minS < 3.45f)) continue
            }
            val sc = minS * 0.55f + max(s1, s2) * 0.45f + bg * 0.85f + (if (prevWord != null) contextBoost(null, prevWord, w1) * 0.35f else 0f) - SPLIT_PENALTY
            out += Suggestion("$w1 $w2", sc, 0.72f, isCompletion = false)
        }
        // 2. Bottom-row letter hit instead of spacebar ("tudovbem" -> "tudo bem", "muitosbanos" -> "muitos anos")
        if (n >= 5) {
            for (k in 2 until n - 1) {
                if (input[k] !in "cvbnm") continue
                val leftRaw = input.substring(0, k)
                val rightRaw = input.substring(k + 1)
                val l = resolveWordForSplit(leftRaw) ?: continue
                val r = resolveWordForSplit(rightRaw) ?: continue
                val (w1, s1) = l; val (w2, s2) = r
                val bg = contextBoost(null, w1, w2)
                val minS = min(s1, s2)
                val bothLong = leftRaw.length >= 3 && rightRaw.length >= 3
                val reqMin = if (bothLong) 4.0f else 4.6f
                if (minS < reqMin && (bg <= 0.3f || minS < 3.7f)) continue
                val sc = minS * 0.55f + max(s1, s2) * 0.45f + bg * 0.9f + (if (prevWord != null) contextBoost(null, prevWord, w1) * 0.35f else 0f) - SPLIT_TYPO_PENALTY
                out += Suggestion("$w1 $w2", sc, 0.92f, isCompletion = false)
            }
        }
        return out
    }

    private fun score(word: String, f: Int, cost: Float, prevWord: String?, prev2: String?, completion: Boolean, langPen: Float = 0f): Suggestion {
        var s = f / 100f - cost * COST_WEIGHT - langPen
        s += user.unigramBoost(word)
        if (prevWord != null) s += contextBoost(prev2, prevWord, word)
        return Suggestion(word, s, cost, completion)
    }

    private fun topInSubtree(t: Trie, node: Int, prefix: String, k: Int): List<Pair<String, Int>> {
        // Best-first search on maxFreq.
        data class E(val node: Int, val word: String, val pri: Int, val isWord: Boolean)
        val pq = java.util.PriorityQueue<E>(compareByDescending<E> { it.pri }.thenBy { if (it.isWord) 0 else 1 })
        pq += E(node, prefix, t.maxFreq[node], false)
        val out = ArrayList<Pair<String, Int>>()
        var guard = 0
        while (pq.isNotEmpty() && out.size < k && guard++ < 4000) {
            val e = pq.poll()!!
            if (e.isWord) { out += e.word to e.pri; continue }
            if (t.freq[e.node] > 0 && e.word.length > prefix.length) pq += E(e.node, e.word, t.freq[e.node], true)
            var c = t.firstChild[e.node]
            while (c >= 0) { if (t.maxFreq[c] > 0) pq += E(c, e.word + t.ch[c], t.maxFreq[c], false); c = t.next[c] }
        }
        return out
    }

    /** Full weighted Damerau-Levenshtein between typed input and a word (for small word sets). */
    fun weightedDistance(inp: CharArray, word: String, spatial: SpatialCost): Float {
        val n = inp.size; val m = word.length
        var pp = FloatArray(n + 1)
        var p = FloatArray(n + 1) { if (it == 0) 0f else FIRST_CHAR_DEL + it * EXTRA }
        var r = FloatArray(n + 1)
        for (i in 1..m) {
            val c = word[i - 1]
            val omitCost = when {
                c == '\'' -> OMIT_APOS
                i >= 2 && c == word[i - 2] -> OMIT_DOUBLE
                i >= 2 && isVowel(Chars.base(c)) -> OMIT_VOWEL
                else -> OMIT
            }
            r[0] = p[0] + omitCost
            for (j in 1..n) {
                val extraCost = if (j >= 2 && inp[j - 1] == inp[j - 2]) EXTRA_DOUBLE else EXTRA
                var v = min(p[j] + omitCost, r[j - 1] + extraCost)
                v = min(v, p[j - 1] + if (inp[j - 1] == c) 0f else spatial.cost(j - 1, c))
                if (i >= 2 && j >= 2 && Chars.base(c) == Chars.base(inp[j - 2]) && Chars.base(word[i - 2]) == Chars.base(inp[j - 1])) {
                    val accentPen = (if (c != inp[j - 2]) 0.06f else 0f) + (if (word[i - 2] != inp[j - 1]) 0.06f else 0f)
                    v = min(v, pp[j - 2] + TRANSPOSE + accentPen)
                }
                r[j] = v
            }
            val t = pp; pp = p; p = r; r = t
        }
        return p[n]
    }

    /**
     * Predicts the next words (and Smart Compose multi-word phrases) blending personal history
     * ([UserData]) with the pre-trained [LanguageModel]s.
     */
    fun predictNext(prevWord: String, prev2: String?, limit: Int = 3): List<String> {
        val scores = HashMap<String, Float>()
        fun add(cand: String, s: Float) {
            if (user.isBlocked(cand)) return
            scores[cand] = max(scores[cand] ?: -Float.MAX_VALUE, s)
        }
        val p1 = prevWord.lowercase()
        val p2 = prev2?.lowercase()
        // 1. User learned sequences (highest weight so personal habits always win)
        if (p2 != null) {
            user.trigramFollowers(p2, p1, 4).forEachIndexed { idx, w -> add(w, 3.2f - idx * 0.25f) }
        }
        user.bigramFollowers(p1, 8).forEachIndexed { idx, w -> add(w, 2.3f - idx * 0.18f) }

        // 2. Pre-trained LanguageModel (trigrams, bigrams, and Smart Compose phrases)
        for (d in dicts) {
            val langMul = 1f - langWeightPenalty(d.lang) * 0.55f
            if (p2 != null) {
                for ((w, s) in d.lm.trigramFollowers(p2, p1, 4)) add(w, (s + 0.55f) * langMul)
            }
            for ((w, s) in d.lm.bigramFollowers(p1, 8)) add(w, s * langMul)
            for ((ph, s) in d.lm.phraseFollowers(p1, 2)) add(ph, (s - 0.15f) * langMul)
        }

        return scores.entries.sortedByDescending { it.value }.map { it.key }.take(limit)
    }

    /**
     * Sentence-level retroactive disambiguation: after committing [nextWord], checks whether the
     * previous ambiguous word [orig] (preceded by [prev2]) has a sibling that fits the full
     * context (e.g. "ele esta aqui" -> "está", "isso e muito" -> "é", "your welcome" -> "you're").
     */
    fun retroCorrection(prev2: String?, orig: String, nextWord: String): String? {
        val lo = orig.lowercase()
        val ln = nextWord.lowercase()
        val alts = LanguageModel.AMBIGUOUS[lo] ?: return null
        val p2 = prev2?.lowercase()
        fun eval(cand: String): Float {
            var s = contextBoost(null, cand, ln)
            if (p2 != null) {
                s += contextBoost(null, p2, cand) * 0.9f
                s += lmTrigramBoost(p2, cand, ln) * 1.1f
            }
            return s
        }
        val origScore = eval(lo)
        var bestAlt: String? = null
        var bestScore = origScore
        for (alt in alts) {
            if (user.isBlocked(alt)) continue
            val s = eval(alt)
            if (s > bestScore) { bestScore = s; bestAlt = alt }
        }
        if (bestAlt != null && bestScore >= 1.25f && bestScore - origScore >= 1.10f) return bestAlt
        return null
    }

    /** Accept the word even though it is not in a dictionary? */
    fun isValidTyped(word: String) = isKnown(word)

    /** Pick a word to autocorrect to, or null. */
    fun autocorrectChoice(typed: String, cands: List<Suggestion>, level: String, prevWord: String? = null, prev2: String? = null): Suggestion? {
        if (level == "off" || cands.isEmpty() || typed.length < 2 && level != "aggressive") return null
        val lt = typed.lowercase()
        val best = cands.firstOrNull { !it.isCompletion } ?: return null
        if (best.word == lt) return null
        // Protect exact accent-only matches (e.g. "aco" -> "aço" must not be stolen by deletion "ao").
        val baseLt = Chars.baseString(lt)
        val accentTwin = cands.firstOrNull { !it.isCompletion && it.word.length == lt.length && Chars.baseString(it.word) == baseLt && it.cost <= 0.25f }
        if (accentTwin != null && best.word != accentTwin.word && best.cost >= 0.5f && dictFreq(accentTwin.word) >= RARE) {
            return accentTwin
        }
        val typedFreq = dictFreq(lt)
        val typedValid = typedFreq > 0 || user.isUserWord(lt)
        if (typedValid) {
            if (user.isUserWord(lt) && user.userWordCount(lt) >= 3) return null
            var typedScore = bestDictScore(lt) + user.unigramBoost(lt)
            if (prevWord != null) typedScore += contextBoost(prev2, prevWord, lt)
            // Fix missing accents when the accented form is clearly more common ("nao" -> "não").
            val accentOnly = Chars.baseString(best.word) == baseLt && best.word.length == lt.length
            if (accentOnly && best.score > typedScore + 0.5f) return best
            // A rare dictionary entry that is far more likely a typo of a common word ("teh" -> "the").
            if (typedFreq < RARE && best.cost <= 1.0f && best.score - typedScore > 1.6f) return best
            return null
        }
        val second = cands.firstOrNull { !it.isCompletion && it.word != best.word }
        val margin = if (second != null) best.score - second.score else 9f
        val maxCost = when (level) {
            "aggressive" -> when { lt.length <= 3 -> 1.4f; lt.length <= 6 -> 2.6f; else -> 3.3f }
            else -> when { lt.length <= 3 -> 1.1f; lt.length <= 6 -> 2.0f; lt.length <= 9 -> 2.45f; else -> 2.95f }
        }
        if (best.cost > maxCost) return null
        // Ambiguous short words need a clear winner.
        if (lt.length <= 3 && margin < 0.25f && best.cost > 0.3f) return null
        // Long Portuguese/English words have lower unigram zipf frequencies, so scale minScore with length
        // while requiring a decisive margin whenever score < 1.5f.
        val minScore = when {
            lt.length <= 4 -> 1.5f
            lt.length <= 6 -> 0.5f
            lt.length <= 9 -> -0.6f
            else -> -2.0f
        }
        if (best.score < minScore) return null
        if (best.score < 1.5f && margin < 0.65f) return null
        return best
    }

    private fun isVowel(b: Char) = b == 'a' || b == 'e' || b == 'i' || b == 'o' || b == 'u'

    companion object {
        const val RARE = 330              // zipf 3.3: below this a "valid" typed word may still be a typo
        const val OMIT = 0.85f            // user skipped a consonant
        const val OMIT_VOWEL = 0.68f      // user skipped an interior vowel ("tdo" -> "tudo", "qdo" -> "quando")
        const val OMIT_DOUBLE = 0.35f     // user skipped one letter of a double ("helo" -> "hello", "corer" -> "correr")
        const val OMIT_APOS = 0.12f       // user skipped apostrophe in contraction ("dont" -> "don't")
        const val EXTRA = 0.9f            // user typed an extra letter
        const val EXTRA_DOUBLE = 0.35f    // extra repeated letter ("boom" -> "bom")
        const val FIRST_CHAR_DEL = 0.30f  // deleting the very first char ("tdo" -> "do") is much rarer than interior edits
        const val SHORT_DEL_PENALTY = 0.48f // discourage deleting 2+ letters from short words ("tppo" -> "to")
        const val TRANSPOSE = 0.55f
        const val COST_WEIGHT = 2.5f
        const val COMPLETION_MAX = 0.9f
        const val COMPLETION_PENALTY = 0.55f
        const val SPLIT_PENALTY = 1.45f
        const val SPLIT_TYPO_PENALTY = 1.90f

        private val SINGLE_SPLIT_WORDS = setOf("a", "e", "o", "i", "é", "à")
        private val SPLIT_ACCENTS = mapOf(
            "nao" to "não", "voce" to "você", "voces" to "vocês", "tambem" to "também",
            "entao" to "então", "amanha" to "amanhã", "ja" to "já", "so" to "só",
            "ate" to "até", "sao" to "são", "estao" to "estão", "ha" to "há", "tao" to "tão",
            "alguem" to "alguém", "ninguem" to "ninguém", "porem" to "porém", "alem" to "além",
            "esta" to "está", "ta" to "tá", "to" to "tô", "la" to "lá", "ca" to "cá",
            "pe" to "pé", "fe" to "fé", "ne" to "né", "va" to "vá", "ve" to "vê",
            "sera" to "será", "cade" to "cadê", "ai" to "aí", "dai" to "daí",
            "atras" to "atrás", "atraves" to "através", "facil" to "fácil", "dificil" to "difícil",
            "rapido" to "rápido", "proximo" to "próximo", "ultimo" to "último", "unico" to "único",
            "otimo" to "ótimo", "serio" to "sério", "obvio" to "óbvio", "sabado" to "sábado",
            "cafe" to "café", "agua" to "água", "familia" to "família", "musica" to "música",
            "video" to "vídeo", "numero" to "número", "irmao" to "irmão", "mae" to "mãe",
            "coracao" to "coração", "atencao" to "atenção", "informacao" to "informação",
            "situacao" to "situação", "solucao" to "solução", "decisao" to "decisão",
            "opiniao" to "opinião", "questao" to "questão", "razao" to "razão",
            "reuniao" to "reunião", "educacao" to "educação", "negocio" to "negócio",
        )
    }
}
