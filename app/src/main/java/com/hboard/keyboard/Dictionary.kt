package com.hboard.keyboard

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

object Chars {
    private val baseCache = HashMap<Char, Char>()

    /** "ã" -> "a", "ç" -> "c". Used to make correction accent-insensitive. */
    fun base(c: Char): Char {
        if (c in 'a'..'z') return c
        return baseCache.getOrPut(c) {
            val n = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
            val b = n.firstOrNull { Character.getType(it) != Character.NON_SPACING_MARK.toInt() } ?: c
            b.lowercaseChar()
        }
    }

    fun baseString(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) sb.append(base(c.lowercaseChar()))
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

    fun freqOf(word: String): Int { val n = find(word); return if (n < 0) 0 else freq[n] }
}

class LangDict(val lang: String) {
    val trie = Trie()
    lateinit var words: Array<String>
    lateinit var freqs: IntArray
    /** For gesture typing: words indexed by (first base char, last base char). */
    val swipeIndex = HashMap<Int, IntArray>()
    /** Top frequent words, used as a fallback for predictions. */
    val top = ArrayList<String>()

    fun load(ctx: Context) = loadFrom(ctx.assets.open("dict_$lang.txt"))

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
        words = ws.toTypedArray(); freqs = fs.toIntArray()
        val tmp = HashMap<Int, ArrayList<Int>>()
        for (i in words.indices) {
            val w = words[i]
            if (w.length < 2 || w.contains('-') || w.contains('\'')) continue
            val key = (Chars.base(w.first()).code shl 16) or Chars.base(w.last()).code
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
        val inLangs = dicts.filter { it.trie.freqOf(lw) > 0 }.map { it.lang }
        if (inLangs.size != 1) return
        for (k in langUse.keys.toList()) langUse[k] = langUse[k]!! * 0.85f
        langUse[inLangs[0]] = (langUse[inLangs[0]] ?: 0f) + 1f
    }

    fun langPenalty(word: String): Float {
        if (dicts.size < 2) return 0f
        val total = dicts.sumOf { (langUse[it.lang] ?: 0f).toDouble() }.toFloat() + 1.5f
        var best = -1f
        for (d in dicts) {
            if (d.trie.freqOf(word) <= 0) continue
            val share = ((langUse[d.lang] ?: 0f) + if (d.lang == primaryLang) 0.75f else 0.375f) / total
            if (share > best) best = share
        }
        if (best < 0) return 0f
        return ((0.5f - best).coerceAtLeast(0f) * 2.2f).coerceAtMost(1.0f)
    }

    fun dictFreq(word: String): Int {
        var best = 0
        val lw = word.lowercase()
        for (d in dicts) best = max(best, d.trie.freqOf(lw))
        return best
    }

    fun isKnown(word: String): Boolean {
        val lw = word.lowercase()
        return dictFreq(lw) > 0 || user.isUserWord(lw)
    }

    /** Relative likelihood of each next char after [prefix], used to resize touch targets dynamically. */
    fun nextCharWeights(prefix: String): Map<Char, Float> {
        val out = HashMap<Char, Float>()
        val lp = prefix.lowercase()
        for (d in dicts) {
            val node = d.trie.find(lp); if (node < 0) continue
            var k = d.trie.firstChild[node]
            while (k >= 0) {
                val b = Chars.base(d.trie.ch[k])
                val v = d.trie.maxFreq[k] / 100f
                if ((out[b] ?: -1f) < v) out[b] = v
                k = d.trie.next[k]
            }
        }
        for ((w, _) in user.userWordsWithPrefix(lp)) {
            if (w.length > lp.length) { val b = Chars.base(w[lp.length]); out[b] = max(out[b] ?: 0f, 5f) }
        }
        return out
    }

    private class Collector(val limit: Int) {
        val best = HashMap<String, Suggestion>()
        fun add(s: Suggestion) {
            val prev = best[s.word]
            if (prev == null || prev.score < s.score) best[s.word] = s
        }
    }

    /**
     * Core correction + completion search. [input] is the lowercase typed word.
     * Returns candidates sorted by score, best first.
     */
    fun suggest(input: String, spatial: SpatialCost, prevWord: String?, aggressive: Boolean): List<Suggestion> {
        if (input.isEmpty()) return emptyList()
        val n = input.length
        val inp = input.toCharArray()
        val maxCost = when {
            n <= 1 -> 0.6f
            n <= 3 -> 1.25f
            n <= 5 -> 1.9f
            else -> 2.5f
        } + if (aggressive) 0.4f else 0f
        val col = Collector(24)
        val prefixNodes = ArrayList<Triple<LangDict, Int, Pair<String, Float>>>()

        for (d in dicts) {
            val t = d.trie
            val row0 = FloatArray(n + 1) { it * EXTRA }
            val sb = StringBuilder()
            fun dfs(node: Int, depth: Int, prev: FloatArray, prevPrev: FloatArray?, prevChar: Char) {
                var k = t.firstChild[node]
                while (k >= 0) {
                    val c = t.ch[k]
                    val row = FloatArray(n + 1)
                    row[0] = prev[0] + OMIT
                    var rowMin = row[0]
                    for (j in 1..n) {
                        val extraCost = if (j >= 2 && inp[j - 1] == inp[j - 2]) EXTRA_DOUBLE else EXTRA
                        var v = min(prev[j] + OMIT, row[j - 1] + extraCost)
                        val sub = if (inp[j - 1] == c) 0f else spatial.cost(j - 1, c)
                        v = min(v, prev[j - 1] + sub)
                        if (prevPrev != null && j >= 2 && c == inp[j - 2] && prevChar == inp[j - 1]) v = min(v, prevPrev[j - 2] + TRANSPOSE)
                        row[j] = v
                        if (v < rowMin) rowMin = v
                    }
                    if (rowMin <= maxCost) {
                        sb.append(c)
                        val f = t.freq[k]
                        if (f > 0 && row[n] <= maxCost) {
                            col.add(score(sb.toString(), f, row[n], prevWord, false))
                        }
                        if (depth + 1 >= n && row[n] <= COMPLETION_MAX && t.maxFreq[k] > 0 && sb.length < 24) {
                            prefixNodes += Triple(d, k, sb.toString() to row[n])
                        }
                        dfs(k, depth + 1, row, prev, c)
                        sb.setLength(sb.length - 1)
                    }
                    k = t.next[k]
                }
            }
            dfs(0, 0, row0, null, ' ')
        }

        // Completions: best words below each well-matched prefix node.
        prefixNodes.sortByDescending { it.first.trie.maxFreq[it.second] / 100f - it.third.second * 2f }
        for ((d, node, pc) in prefixNodes.take(8)) {
            for ((w, f) in topInSubtree(d.trie, node, pc.first, 3)) {
                if (w.length <= n) continue
                val extra = (w.length - n).coerceAtMost(8)
                val s = score(w, f, pc.second, prevWord, true)
                col.add(s.copy(score = s.score - COMPLETION_PENALTY - extra * 0.04f))
            }
        }

        // User-learned words (small set, linear scan).
        for ((w, cnt) in user.userWordsNear(input)) {
            if (dictFreq(w) > 0) continue  // dictionary words are already found (and boosted) via the trie
            val c = weightedDistance(inp, w, spatial)
            val f = (450 + min(cnt, 20) * 10)
            if (c <= maxCost) col.add(score(w, f, c, prevWord, false).copy(fromUser = true))
            else if (w.startsWith(input) && w.length > n) {
                col.add(score(w, f, 0f, prevWord, true).copy(score = score(w, f, 0f, prevWord, true).score - COMPLETION_PENALTY, fromUser = true))
            }
        }

        return col.best.values.filter { !user.isBlocked(it.word) }
            .map { if (it.fromUser) it else it.copy(score = it.score - langPenalty(it.word)) }
            .sortedByDescending { it.score }.take(12)
    }

    private fun score(word: String, f: Int, cost: Float, prevWord: String?, completion: Boolean): Suggestion {
        var s = f / 100f - cost * COST_WEIGHT
        s += user.unigramBoost(word)
        if (prevWord != null) s += user.bigramBoost(prevWord, word)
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
        var pp = FloatArray(n + 1); var p = FloatArray(n + 1) { it * EXTRA }; var r = FloatArray(n + 1)
        for (i in 1..m) {
            val c = word[i - 1]
            r[0] = p[0] + OMIT
            for (j in 1..n) {
                val extraCost = if (j >= 2 && inp[j - 1] == inp[j - 2]) EXTRA_DOUBLE else EXTRA
                var v = min(p[j] + OMIT, r[j - 1] + extraCost)
                v = min(v, p[j - 1] + if (inp[j - 1] == c) 0f else spatial.cost(j - 1, c))
                if (i >= 2 && j >= 2 && c == inp[j - 2] && word[i - 2] == inp[j - 1]) v = min(v, pp[j - 2] + TRANSPOSE)
                r[j] = v
            }
            val t = pp; pp = p; p = r; r = t
        }
        return p[n]
    }

    fun predictNext(prevWord: String, prev2: String?): List<String> {
        val out = LinkedHashSet<String>()
        if (prev2 != null) out += user.trigramFollowers(prev2, prevWord, 3)
        out += user.bigramFollowers(prevWord, 6)
        return out.filter { !user.isBlocked(it) }.take(3)
    }

    /** Accept the word even though it is not in a dictionary? */
    fun isValidTyped(word: String) = isKnown(word)

    /** Pick a word to autocorrect to, or null. */
    fun autocorrectChoice(typed: String, cands: List<Suggestion>, level: String): Suggestion? {
        if (level == "off" || cands.isEmpty() || typed.length < 2 && level != "aggressive") return null
        val lt = typed.lowercase()
        val best = cands.firstOrNull { !it.isCompletion } ?: return null
        if (best.word == lt) return null
        val typedFreq = dictFreq(lt)
        val typedValid = typedFreq > 0 || user.isUserWord(lt)
        if (typedValid) {
            if (user.isUserWord(lt) && user.userWordCount(lt) >= 3) return null
            val typedScore = typedFreq / 100f + user.unigramBoost(lt)
            // Fix missing accents when the accented form is clearly more common ("nao" -> "não").
            val accentOnly = Chars.baseString(best.word) == Chars.baseString(lt) && best.word.length == lt.length
            if (accentOnly && best.score > typedScore + 0.5f) return best
            // A rare dictionary entry that is far more likely a typo of a common word ("teh" -> "the").
            if (typedFreq < RARE && best.cost <= 1.0f && best.score - typedScore > 1.6f) return best
            return null
        }
        val second = cands.getOrNull(1)
        val margin = if (second != null) best.score - second.score else 9f
        val maxCost = when (level) { "aggressive" -> 2.6f; else -> if (lt.length <= 3) 1.1f else 2.0f }
        if (best.cost > maxCost) return null
        // Ambiguous short words need a clear winner.
        if (lt.length <= 3 && margin < 0.25f && best.cost > 0.3f) return null
        if (best.score < 1.5f) return null
        return best
    }

    companion object {
        const val RARE = 330              // zipf 3.3: below this a "valid" typed word may still be a typo
        const val OMIT = 0.85f            // user skipped a letter
        const val EXTRA = 0.9f            // user typed an extra letter
        const val EXTRA_DOUBLE = 0.35f    // extra repeated letter ("boom" -> "bom")
        const val TRANSPOSE = 0.55f
        const val COST_WEIGHT = 2.5f
        const val COMPLETION_MAX = 0.9f
        const val COMPLETION_PENALTY = 0.55f
    }
}
