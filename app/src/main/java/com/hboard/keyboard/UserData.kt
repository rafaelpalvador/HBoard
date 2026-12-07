package com.hboard.keyboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors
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
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val saveRunnable = Runnable { saveAsync() }
    @Volatile private var dirty = false

    private fun f(name: String) = File(ctx.filesDir, name)

    init { load() }

    @Synchronized fun reload() {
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
        readLines("touch_bias.tsv") { p ->
            if (p.size >= 3 && p[0].isNotEmpty()) {
                val dx = (p[1].toFloatOrNull() ?: 0f).coerceIn(-0.35f, 0.35f)
                val dy = (p[2].toFloatOrNull() ?: 0f).coerceIn(-0.35f, 0.35f)
                touchBias[p[0][0]] = floatArrayOf(dx, dy)
            }
        }
        if (shortcuts.isEmpty() && !f("shortcuts.tsv").exists()) {
            shortcuts["vc"] = "você"; shortcuts["tb"] = "também"; shortcuts["pq"] = "porque"; shortcuts["obg"] = "obrigado"
        }
    }

    private fun writeAtomic(name: String, content: String) {
        val target = f(name)
        val tmp = File(ctx.filesDir, "$name.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    private class Snapshot(
        val wordsText: String,
        val blockedText: String,
        val bigramsText: String,
        val trigramsText: String,
        val shortcutsText: String,
        val biasText: String,
    )

    @Synchronized private fun takeSnapshot(): Snapshot? {
        if (!dirty) return null
        dirty = false
        return Snapshot(
            wordsText = words.entries.joinToString("\n") { "${it.key}\t${it.value}" },
            blockedText = blocked.joinToString("\n"),
            bigramsText = buildString {
                for ((a, m) in bigrams) for ((b, c) in m) append(a).append('\t').append(b).append('\t').append(c).append('\n')
            },
            trigramsText = buildString {
                for ((a, m) in trigrams) for ((b, c) in m) append(a).append('\t').append(b).append('\t').append(c).append('\n')
            },
            shortcutsText = shortcuts.entries.joinToString("\n") {
                "${it.key}\t${it.value.replace("\t", "\\t").replace("\n", "\\n")}"
            },
            biasText = touchBias.entries.joinToString("\n") { "${it.key}\t${it.value[0]}\t${it.value[1]}" },
        )
    }

    private fun writeSnapshot(s: Snapshot) {
        try {
            writeAtomic("user_words.tsv", s.wordsText)
            writeAtomic("blocked.tsv", s.blockedText)
            writeAtomic("bigrams.tsv", s.bigramsText)
            writeAtomic("trigrams.tsv", s.trigramsText)
            writeAtomic("shortcuts.tsv", s.shortcutsText)
            writeAtomic("touch_bias.tsv", s.biasText)
        } catch (_: Exception) {}
    }

    fun scheduleSave() { dirty = true; handler.removeCallbacks(saveRunnable); handler.postDelayed(saveRunnable, 4000) }

    fun saveAsync() {
        val snap = takeSnapshot() ?: return
        ioExecutor.execute { writeSnapshot(snap) }
    }

    fun saveNow() {
        val snap = takeSnapshot() ?: return
        writeSnapshot(snap)
    }

    @Synchronized fun saveShortcuts() {
        try {
            val content = shortcuts.entries.joinToString("\n") {
                "${it.key}\t${it.value.replace("\t", "\\t").replace("\n", "\\n")}"
            }
            writeAtomic("shortcuts.tsv", content)
        } catch (_: Exception) {}
    }

    // ---------- words ----------
    @Synchronized fun isUserWord(w: String) = (words[w] ?: 0) >= 2 && w !in blocked
    @Synchronized fun userWordCount(w: String) = words[w] ?: 0
    @Synchronized fun allUserWords(): List<Pair<String, Int>> = words.entries.filter { it.value >= 2 && it.key !in blocked }.map { it.key to it.value }.sortedBy { it.first }

    @Synchronized fun userWordsNear(input: String): List<Pair<String, Int>> {
        if (words.isEmpty() || input.isEmpty()) return emptyList()
        val baseInput = Chars.baseString(input)
        val b0 = baseInput[0]
        return words.entries.filter { (w, c) ->
            if (c < 2 || w in blocked) return@filter false
            val bw = Chars.baseString(w)
            (kotlin.math.abs(w.length - input.length) <= 3 && (bw[0] == b0 || input.length >= 4)) ||
                (w.length > input.length && bw.startsWith(baseInput))
        }.map { it.key to it.value }
    }

    @Synchronized fun userWordsWithPrefix(p: String): List<Pair<String, Int>> {
        if (words.isEmpty()) return emptyList()
        val bp = Chars.baseString(p)
        return words.entries.filter { it.value >= 2 && it.key !in blocked && Chars.baseString(it.key).startsWith(bp) }.map { it.key to it.value }
    }

    @Synchronized fun addWord(w: String, inc: Int = 1) {
        val lw = w.lowercase()
        if (lw.length < 2 || lw.length > 40 || lw.any { it.isWhitespace() }) return
        words[lw] = min((words[lw] ?: 0) + inc, 1000)
        blocked.remove(lw)
        scheduleSave()
    }

    @Synchronized fun removeWord(w: String) {
        val lw = w.lowercase()
        words.remove(lw); blocked += lw
        bigrams.remove(lw)
        for (m in bigrams.values) m.remove(lw)
        trigrams.keys.removeAll { it.startsWith("$lw ") || it.endsWith(" $lw") }
        for (m in trigrams.values) m.remove(lw)
        scheduleSave()
    }

    @Synchronized fun unblock(w: String) { blocked.remove(w.lowercase()); scheduleSave() }
    @Synchronized fun isBlocked(w: String) = w.lowercase() in blocked

    @Synchronized fun unigramBoost(w: String): Float {
        val c = words[w.lowercase()] ?: return 0f
        return min(1.2f, 0.3f * ln((c + 1).toFloat()))
    }

    // ---------- sequences ----------
    @Synchronized fun learnSequence(prev2: String?, prev: String?, word: String) {
        val w = word.lowercase()
        if (w.isEmpty() || w.any { it.isWhitespace() }) return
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

    @Synchronized fun bigramBoost(prev: String, w: String): Float {
        val c = bigrams[prev.lowercase()]?.get(w.lowercase()) ?: return 0f
        return min(1.6f, 0.55f * ln((c + 1).toFloat()))
    }

    @Synchronized fun bigramFollowers(prev: String, k: Int): List<String> =
        bigrams[prev.lowercase()]?.entries?.sortedByDescending { it.value }?.take(k)?.map { it.key } ?: emptyList()

    @Synchronized fun trigramFollowers(p2: String, p1: String, k: Int): List<String> =
        trigrams[p2.lowercase() + " " + p1.lowercase()]?.entries?.filter { it.value >= 2 }?.sortedByDescending { it.value }?.take(k)?.map { it.key } ?: emptyList()

    // ---------- touch model ----------
    @Synchronized fun recordTouch(c: Char, dx: Float, dy: Float) {
        val b = touchBias.getOrPut(c) { floatArrayOf(0f, 0f) }
        b[0] = (b[0] * 0.97f + dx * 0.03f).coerceIn(-0.35f, 0.35f)
        b[1] = (b[1] * 0.97f + dy * 0.03f).coerceIn(-0.35f, 0.35f)
        scheduleSave()
    }

    @Synchronized fun clearLearning() {
        words.clear(); blocked.clear(); bigrams.clear(); trigrams.clear(); touchBias.clear()
        dirty = true; saveNow()
    }
}
