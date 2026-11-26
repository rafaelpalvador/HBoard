package com.hboard.keyboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import kotlin.math.ln
import kotlin.math.min

/**
 * Everything the keyboard learns about the user: their own words, word sequences (for next-word
 * prediction), removed words, text shortcuts and per-key touch offsets.
 */
class UserData(private val ctx: Context) {
    private val words = HashMap<String, Int>()          // word -> times typed
    private val blocked = HashSet<String>()
    private val bigrams = HashMap<String, HashMap<String, Int>>()
    private val trigrams = HashMap<String, HashMap<String, Int>>()
    val shortcuts = LinkedHashMap<String, String>()
    val touchBias = HashMap<Char, FloatArray>()         // char -> (dx, dy) in key units

    private val handler = Handler(Looper.getMainLooper())
    private val saveRunnable = Runnable { saveNow() }
    private var dirty = false

    private fun f(name: String) = File(ctx.filesDir, name)

    init { load() }

    fun reload() {
        words.clear(); blocked.clear(); bigrams.clear(); trigrams.clear(); shortcuts.clear(); touchBias.clear()
        load()
    }

    private fun readLines(name: String, cb: (List<String>) -> Unit) {
        val file = f(name); if (!file.exists()) return
        try { file.forEachLine(Charsets.UTF_8) { l -> if (l.isNotEmpty()) cb(l.split('\t')) } } catch (_: Exception) {}
    }

    private fun load() {
        readLines("user_words.tsv") { p -> if (p.size >= 2) words[p[0]] = p[1].toIntOrNull() ?: 1 }
        readLines("blocked.tsv") { p -> blocked += p[0] }
        readLines("bigrams.tsv") { p -> if (p.size >= 3) bigrams.getOrPut(p[0]) { HashMap() }[p[1]] = p[2].toIntOrNull() ?: 1 }
        readLines("trigrams.tsv") { p -> if (p.size >= 3) trigrams.getOrPut(p[0]) { HashMap() }[p[1]] = p[2].toIntOrNull() ?: 1 }
        readLines("shortcuts.tsv") { p -> if (p.size >= 2) shortcuts[p[0]] = p[1].replace("\\n", "\n").replace("\\t", "\t") }
        readLines("touch_bias.tsv") { p -> if (p.size >= 3 && p[0].isNotEmpty()) touchBias[p[0][0]] = floatArrayOf(p[1].toFloatOrNull() ?: 0f, p[2].toFloatOrNull() ?: 0f) }
        if (shortcuts.isEmpty() && !f("shortcuts.tsv").exists()) {
            shortcuts["vc"] = "você"; shortcuts["tb"] = "também"; shortcuts["pq"] = "porque"; shortcuts["obg"] = "obrigado"
        }
    }

    fun scheduleSave() { dirty = true; handler.removeCallbacks(saveRunnable); handler.postDelayed(saveRunnable, 4000) }

    @Synchronized fun saveNow() {
        if (!dirty) return
        dirty = false
        try {
            f("user_words.tsv").writeText(words.entries.joinToString("\n") { "${it.key}\t${it.value}" })
            f("blocked.tsv").writeText(blocked.joinToString("\n"))
            f("bigrams.tsv").writeText(buildString {
                for ((a, m) in bigrams) for ((b, c) in m) append(a).append('\t').append(b).append('\t').append(c).append('\n')
            })
            f("trigrams.tsv").writeText(buildString {
                for ((a, m) in trigrams) for ((b, c) in m) append(a).append('\t').append(b).append('\t').append(c).append('\n')
            })
            saveShortcuts()
            f("touch_bias.tsv").writeText(touchBias.entries.joinToString("\n") { "${it.key}\t${it.value[0]}\t${it.value[1]}" })
        } catch (_: Exception) {}
    }

    fun saveShortcuts() {
        try {
            f("shortcuts.tsv").writeText(shortcuts.entries.joinToString("\n") {
                "${it.key}\t${it.value.replace("\t", "\\t").replace("\n", "\\n")}"
            })
        } catch (_: Exception) {}
    }

    // ---------- words ----------
    fun isUserWord(w: String) = (words[w] ?: 0) >= 2 && w !in blocked
    fun userWordCount(w: String) = words[w] ?: 0
    fun allUserWords(): List<Pair<String, Int>> = words.entries.filter { it.value >= 2 }.map { it.key to it.value }.sortedBy { it.first }

    fun userWordsNear(input: String): List<Pair<String, Int>> {
        if (words.isEmpty()) return emptyList()
        val b0 = Chars.base(input[0])
        return words.entries.filter { (w, c) ->
            c >= 2 && w !in blocked && kotlin.math.abs(w.length - input.length) <= 3 &&
                (Chars.base(w[0]) == b0 || input.length >= 4)
        }.map { it.key to it.value }
    }

    fun userWordsWithPrefix(p: String): List<Pair<String, Int>> =
        if (words.isEmpty()) emptyList() else words.entries.filter { it.value >= 2 && it.key.startsWith(p) && it.key !in blocked }.map { it.key to it.value }

    fun addWord(w: String, inc: Int = 1) {
        val lw = w.lowercase()
        if (lw.length < 2 || lw.length > 40) return
        words[lw] = min((words[lw] ?: 0) + inc, 1000)
        blocked.remove(lw)
        scheduleSave()
    }

    fun removeWord(w: String) {
        val lw = w.lowercase()
        words.remove(lw); blocked += lw
        for (m in bigrams.values) m.remove(lw)
        scheduleSave()
    }

    fun unblock(w: String) { blocked.remove(w.lowercase()); scheduleSave() }
    fun isBlocked(w: String) = w.lowercase() in blocked

    fun unigramBoost(w: String): Float {
        val c = words[w.lowercase()] ?: return 0f
        return min(1.2f, 0.3f * ln((c + 1).toFloat()))
    }

    // ---------- sequences ----------
    fun learnSequence(prev2: String?, prev: String?, word: String) {
        val w = word.lowercase()
        if (prev != null) {
            val p = prev.lowercase()
            val m = bigrams.getOrPut(p) { HashMap() }
            m[w] = min((m[w] ?: 0) + 1, 1000)
            if (prev2 != null) {
                val k = prev2.lowercase() + " " + p
                val t = trigrams.getOrPut(k) { HashMap() }
                t[w] = min((t[w] ?: 0) + 1, 1000)
            }
        }
        // Keep memory bounded.
        if (bigrams.size > 20000) bigrams.keys.take(2000).forEach { bigrams.remove(it) }
        if (trigrams.size > 20000) trigrams.keys.take(2000).forEach { trigrams.remove(it) }
        scheduleSave()
    }

    fun bigramBoost(prev: String, w: String): Float {
        val c = bigrams[prev.lowercase()]?.get(w.lowercase()) ?: return 0f
        return min(1.6f, 0.55f * ln((c + 1).toFloat()))
    }

    fun bigramFollowers(prev: String, k: Int): List<String> =
        bigrams[prev.lowercase()]?.entries?.sortedByDescending { it.value }?.take(k)?.map { it.key } ?: emptyList()

    fun trigramFollowers(p2: String, p1: String, k: Int): List<String> =
        trigrams[p2.lowercase() + " " + p1.lowercase()]?.entries?.filter { it.value >= 2 }?.sortedByDescending { it.value }?.take(k)?.map { it.key } ?: emptyList()

    // ---------- touch model ----------
    fun recordTouch(c: Char, dx: Float, dy: Float) {
        val b = touchBias.getOrPut(c) { floatArrayOf(0f, 0f) }
        b[0] = b[0] * 0.97f + dx * 0.03f
        b[1] = b[1] * 0.97f + dy * 0.03f
        dirty = true
    }

    fun clearLearning() {
        words.clear(); blocked.clear(); bigrams.clear(); trigrams.clear(); touchBias.clear()
        dirty = true; saveNow()
    }
}
