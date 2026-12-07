package com.hboard.keyboard

import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.hypot

/** Minimal in-memory SharedPreferences (defaults only) for JVM tests. */
class FakePrefs : SharedPreferences {
    val m = HashMap<String, Any?>()
    override fun getAll(): MutableMap<String, *> = m
    override fun getString(k: String?, d: String?) = m[k] as? String ?: d
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(k: String?, d: MutableSet<String>?) = m[k] as? MutableSet<String> ?: d
    override fun getInt(k: String?, d: Int) = m[k] as? Int ?: d
    override fun getLong(k: String?, d: Long) = m[k] as? Long ?: d
    override fun getFloat(k: String?, d: Float) = m[k] as? Float ?: d
    override fun getBoolean(k: String?, d: Boolean) = m[k] as? Boolean ?: d
    override fun contains(k: String?) = m.containsKey(k)
    override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
}

/**
 * Simulates sloppy thumb typing (Gaussian touch noise around the intended keys) on a 1080px-wide
 * phone keyboard and measures how often the keyboard ends up with the intended word.
 */
class PrecisionTest {
    companion object {
        lateinit var sug: Suggester
        lateinit var user: UserData
        lateinit var swipe: SwipeDecoder
        lateinit var tm: TouchModel
        val assets = File("src/main/assets")

        @BeforeClass @JvmStatic
        fun setup() {
            val tmp = File(System.getProperty("java.io.tmpdir"), "hboard-test-" + System.nanoTime()).apply { mkdirs() }
            val ctx = object : ContextWrapper(null) { override fun getFilesDir() = tmp }
            user = UserData(ctx)
            sug = Suggester(ctx, user)
            val t0 = System.currentTimeMillis()
            sug.dicts = listOf("pt", "en").map { l ->
                LangDict(l).also {
                    it.loadFrom(File(assets, "dict_$l.txt").inputStream())
                    File(assets, "lm_$l.tsv").takeIf { f -> f.exists() }?.inputStream()?.use { s -> it.lm.loadFrom(s) }
                }
            }
            sug.ready = true
            println("Carregar dicionários: ${System.currentTimeMillis() - t0} ms")
            swipe = SwipeDecoder(sug, user)
            val prefs = Prefs(FakePrefs())
            val l = Layouts.build(prefs, "alpha", 0)
            // 1080 px wide, ~143 px rows (52dp at 2.75x density)
            val (uw, rh) = layoutKeys(l, 1080f, 8f, 143f * 4, 5f, false)
            tm = TouchModel(l, uw, rh)
        }
    }

    private class Typed(val text: String, val pts: List<Pt>)

    private fun type(word: String, rnd: Random, sx: Float, sy: Float, adaptive: Boolean): Typed {
        val g = tm.geometry()
        val sb = StringBuilder(); val pts = ArrayList<Pt>()
        for (ch in word) {
            val c = g.centers[Chars.base(ch)] ?: continue
            val x = (c.x + rnd.nextGaussian().toFloat() * sx * g.keyW).coerceIn(1f, 1079f)
            val y = (c.y + rnd.nextGaussian().toFloat() * sy * g.keyH).coerceIn(9f, 8f + 143f * 3)
            val weights = if (adaptive) sug.nextCharWeights(sb.toString()) else null
            val h = tm.hit(x, y, null, weights)!!
            sb.append(if (h.key.isLetter) h.key.label else "?")
            pts += Pt(h.x, h.y)
        }
        return Typed(sb.toString(), pts)
    }

    private fun corpus(lang: String, n: Int, rnd: Random): List<String> {
        val d = sug.dicts.first { it.lang == lang }
        val pool = d.words.take(5000).filter { it.length >= 3 && it.all { c -> c.isLetter() } }
        return List(n) { pool[rnd.nextInt(pool.size)] }
    }

    private fun pct(a: Int, b: Int) = if (b == 0) "-" else "%.1f%%".format(100.0 * a / b)

    /** Returns the fraction of words that end up correct. */
    private fun run(lang: String, sx: Float, sy: Float, adaptive: Boolean, n: Int = 600, level: String = "normal"): Double {
        val rnd = Random(42)
        sug.primaryLang = lang
        val words = corpus(lang, n, rnd)
        var raw = 0; var final = 0; var top3 = 0; var broke = 0; var rawOk = 0
        var time = 0L
        val fails = ArrayList<String>()
        for (w in words) {
            val t = type(w, rnd, sx, sy, adaptive)
            // People often skip accents and rely on the keyboard: typing the base letters counts as "typed right".
            val typedOk = t.text == Chars.baseString(w)
            if (typedOk) raw++
            val sp = SpatialCost { i, c -> tm.spatialCost(t.pts.getOrNull(i), t.text.getOrElse(i) { ' ' }, c) }
            val st = System.nanoTime()
            val cands = sug.suggest(t.text, sp, null, level == "aggressive")
            time += System.nanoTime() - st
            val out = sug.autocorrectChoice(t.text, cands, level)?.word ?: t.text
            if (out == w) final++ else if (fails.size < 10) fails += "${t.text}→$out ($w)"
            if (out == w || cands.take(3).any { it.word == w }) top3++
            if (typedOk) { rawOk++; if (out != w && Chars.baseString(out) != Chars.baseString(w)) broke++ }
        }
        println("[$lang ruído=${sx} hitbox=${if (adaptive) "inteligente" else "fixa"}] toque certo: ${pct(raw, n)} | palavra final certa: ${pct(final, n)} | " +
            "nas sugestões: ${pct(top3, n)} | estragou: ${pct(broke, rawOk)} | ${"%.1f".format(time / 1e6 / n)} ms/busca")
        println("    erros: ${fails.joinToString("; ")}")
        return final.toDouble() / n
    }

    @Test
    fun tapTypingAccuracy() {
        for (lang in listOf("pt", "en")) {
            run(lang, 0.25f, 0.22f, false)
            val acc = run(lang, 0.25f, 0.22f, true)
            run(lang, 0.35f, 0.30f, true)
            assertTrue("accuracy too low for $lang: $acc", acc > 0.85)
        }
    }

    @Test
    fun gestureTypingAccuracy() {
        val g = tm.geometry()
        for (lang in listOf("pt", "en")) {
            val rnd = Random(7)
            sug.primaryLang = lang
            val words = corpus(lang, 400, rnd)
            var top1 = 0; var top3 = 0; var time = 0L
            val fails = ArrayList<String>()
            for (w in words) {
                val pts = ArrayList<Pt>()
                var last: Pt? = null
                val ox = rnd.nextGaussian().toFloat() * 0.15f * g.keyW
                val oy = rnd.nextGaussian().toFloat() * 0.15f * g.keyH
                for (ch in w) {
                    val c = g.centers[Chars.base(ch)] ?: continue
                    val target = Pt(c.x + ox + rnd.nextGaussian().toFloat() * 0.22f * g.keyW, c.y + oy + rnd.nextGaussian().toFloat() * 0.2f * g.keyH)
                    if (last != null) {
                        val steps = 10
                        for (s in 1..steps) {
                            val f = s.toFloat() / steps
                            pts += Pt(last.x + (target.x - last.x) * f + rnd.nextGaussian().toFloat() * 4f, last.y + (target.y - last.y) * f + rnd.nextGaussian().toFloat() * 4f)
                        }
                    } else pts += target
                    last = target
                }
                val st = System.nanoTime()
                val res = swipe.decode(pts, g, null)
                time += System.nanoTime() - st
                if (res.firstOrNull()?.word == w) top1++ else if (fails.size < 10) fails += "${res.firstOrNull()?.word} ($w)"
                if (res.take(3).any { it.word == w }) top3++
            }
            println("[deslize $lang] 1ª opção certa: ${pct(top1, words.size)} | entre as 3 opções: ${pct(top3, words.size)} | ${"%.1f".format(time / 1e6 / words.size)} ms/gesto")
            println("    erros: ${fails.joinToString("; ")}")
        }
    }

    @Test
    fun tuneSwipe() {
        if (System.getenv("TUNE") == null) return
        val grid = listOf(
            floatArrayOf(0.7f, 3.5f, 2.4f, 4f), floatArrayOf(0.6f, 3.5f, 2.4f, 4f), floatArrayOf(0.7f, 3.0f, 2.0f, 5f), floatArrayOf(0.75f, 3.2f, 2.2f, 3.5f),
        )
        for (gw in grid) {
            SwipeDecoder.W_FREQ = gw[0]; SwipeDecoder.W_LOC_SHAPE = gw[1]; SwipeDecoder.W_LOC = gw[2]; SwipeDecoder.W_NORM = gw[3]
            println("pesos ${gw.joinToString()}")
            gestureTypingAccuracy()
        }
    }

    @Test
    fun rowsFillTheWidth() {
        for (field in 0..2) {
            val l = Layouts.build(Prefs(FakePrefs()), "alpha", field)
            for (row in l.rows) {
                val units = row.keys.sumOf { it.width.toDouble() }
                assertTrue("row ${row.keys.joinToString("") { it.label }} = $units units (field $field)", units <= 10.0001)
            }
            val bottom = l.rows.last().keys.sumOf { it.width.toDouble() }
            assertTrue("bottom row must span the full width: $bottom", kotlin.math.abs(bottom - 10.0) < 1e-4)
        }
    }

    @Test
    fun knownCases() {
        sug.primaryLang = "pt"
        val cases = listOf(
            "nao" to "não", "voce" to "você", "obrigafo" to "obrigado", "teh" to "the", "amanha" to "amanhã",
            "tambem" to "também", "entao" to "então", "qeu" to "que", "becuase" to "because", "pessoaa" to "pessoas",
            "esta" to "esta", "e" to "e", "eu" to "eu", "ok" to "ok", "vamo" to "vamo", "hj" to "hj", "mt" to "mt",
            "cpm" to "com", "oara" to "para", "fazrr" to "fazer", "tudo" to "tudo", "tdo" to "tudo", "agr" to "agr",
            "helo" to "hello", "thw" to "the", "receber" to "receber", "recever" to "receber", "familia" to "família",
        )
        val g = tm.geometry()
        var ok = 0
        for ((typed, want) in cases) {
            val pts = typed.map { ch -> g.centers[ch]!!.let { Pt(it.x, it.y) } }
            val sp = SpatialCost { i, c -> tm.spatialCost(pts.getOrNull(i), typed.getOrElse(i) { ' ' }, c) }
            val cands = sug.suggest(typed, sp, null, false)
            val out = sug.autocorrectChoice(typed, cands, "normal")?.word ?: typed
            if (out == want) ok++
            println("${if (out == want) "OK" else "XX"}  $typed → $out (esperado $want)   [${cands.take(4).joinToString { it.word + " " + "%.2f".format(it.score) }}]")
        }
        println("Casos conhecidos: $ok/${cases.size}")
    }

    @Test
    fun completions() {
        for (p in listOf("obrig", "amanh", "tamb", "concl", "beca", "pesso", "v", "qu")) {
            val pts = p.map { ch -> tm.geometry().centers[ch]!!.let { Pt(it.x, it.y) } }
            val sp = SpatialCost { i, c -> tm.spatialCost(pts.getOrNull(i), p.getOrElse(i) { ' ' }, c) }
            println("$p → ${sug.suggest(p, sp, null, false).take(5).joinToString { it.word + (if (it.isCompletion) "…" else "") }}")
        }
    }

    @Test
    fun bugFixRegressions() {
        sug.primaryLang = "pt"
        // 1. nextCharWeights must work across omitted accents ("fami" -> 'l' for "família", "na" -> 'o' for "não").
        val famiWeights = sug.nextCharWeights("fami")
        assertTrue("expected 'l' weight after 'fami', got $famiWeights", (famiWeights['l'] ?: 0f) > 4f)
        val naWeights = sug.nextCharWeights("na")
        assertTrue("expected 'o' weight after 'na', got $naWeights", (naWeights['o'] ?: 0f) > 5f)

        // 2. autocorrectChoice must not compare best against itself when cands[0] is a completion.
        val synthetic = listOf(
            Suggestion("trabalho", 6.5f, 0.2f, isCompletion = true),
            Suggestion("tudo", 5.2f, 0.5f, isCompletion = false),
            Suggestion("todo", 4.1f, 0.7f, isCompletion = false),
        )
        val picked = sug.autocorrectChoice("tdu", synthetic, "normal")
        assertTrue("expected 'tudo' when completion is first, got $picked", picked?.word == "tudo")

        // 3. Dedicated 'ç' key must receive weight from nextCharWeights and not be pushed away.
        val cedPrefs = FakePrefs().apply { m["cedilla_key"] = true }
        val cedLayout = Layouts.build(Prefs(cedPrefs), "alpha", 0)
        val (cuw, crh) = layoutKeys(cedLayout, 1080f, 8f, 143f * 4, 5f, false)
        val cedTm = TouchModel(cedLayout, cuw, crh)
        val cedKey = cedLayout.allKeys.first { it.label == "ç" }
        val coraWeights = sug.nextCharWeights("cora")
        assertTrue("expected 'ç' weight after 'cora', got $coraWeights", (coraWeights['ç'] ?: 0f) > 3f)
        val hit = cedTm.hit(cedKey.cx, cedKey.cy, null, coraWeights)
        assertTrue("expected hit on 'ç', got ${hit?.key?.label}", hit?.key?.label == "ç")

        // 4. Long user words (>3 chars longer than prefix) must still be suggested as completions.
        val tmp = File(System.getProperty("java.io.tmpdir"), "hboard-reg-" + System.nanoTime()).apply { mkdirs() }
        val ctx = object : ContextWrapper(null) { override fun getFilesDir() = tmp }
        val localUser = UserData(ctx)
        localUser.addWord("antigravity", 3)
        val localSug = Suggester(ctx, localUser).apply { dicts = sug.dicts; ready = true; primaryLang = "pt" }
        val sp = SpatialCost { _, _ -> 1f }
        val userCands = localSug.suggest("anti", sp, null, false)
        assertTrue("expected 'antigravity' completion, got ${userCands.map { it.word }}", userCands.any { it.word == "antigravity" })

        // 5. removeWord must purge bigrams and trigrams.
        localUser.learnSequence("bom", "dia", "antigravity")
        localUser.learnSequence("dia", "antigravity", "amigo")
        localUser.removeWord("antigravity")
        assertTrue("expected 'antigravity' purged from bigrams", "antigravity" !in localUser.bigramFollowers("dia", 10))
        assertTrue("expected 'antigravity' purged from trigrams", "antigravity" !in localUser.trigramFollowers("bom", "dia", 10))
        assertTrue("expected followers of removed word purged", localUser.bigramFollowers("antigravity", 10).isEmpty())

        // 6. Accent-insensitive transposition ("noa" -> "não").
        val g = tm.geometry()
        val typed = "noa"
        val pts = typed.map { ch -> g.centers[ch]!!.let { Pt(it.x, it.y) } }
        val noaCands = sug.suggest(typed, SpatialCost { i, c -> tm.spatialCost(pts.getOrNull(i), typed[i], c) }, null, false)
        assertTrue("expected 'não' in top suggestions for 'noa', got ${noaCands.take(3).map { it.word }}", noaCands.take(3).any { it.word == "não" })

        // 7. Bilingual noteWord must detect dominant English words even when also present at lower freq in dict_pt.
        localSug.primaryLang = "pt"
        val penBefore = localSug.langWeightPenalty("en")
        repeat(4) { localSug.noteWord("the") }
        val penAfter = localSug.langWeightPenalty("en")
        assertTrue("expected EN language penalty to drop after typing 'the', before=$penBefore after=$penAfter", penAfter < penBefore)
    }

    @Test
    fun phase1To4Capabilities() {
        val g = tm.geometry()
        fun evalAuto(typed: String, lang: String = "pt", prev: String? = null, prev2: String? = null): Pair<String, List<Suggestion>> {
            sug.primaryLang = lang
            val pts = typed.map { ch -> g.centers[Chars.base(ch)]?.let { Pt(it.x, it.y) } }
            val sp = SpatialCost { i, c -> tm.spatialCost(pts.getOrNull(i), typed.getOrElse(i) { ' ' }, c) }
            val cands = sug.suggest(typed, sp, prev, false, prev2, allowSplit = true)
            val out = sug.autocorrectChoice(typed, cands, "normal", prev, prev2)?.word ?: typed
            return out to cands
        }

        // 1. Curated dictionaries: PT hyphenated words added, EN stopwords purged from dict_pt
        val ptDict = sug.dicts.first { it.lang == "pt" }
        assertTrue("expected 'bem-vindo' in dict_pt", ptDict.trie.freqOf("bem-vindo") > 0)
        assertTrue("expected 'segunda-feira' in dict_pt", ptDict.trie.freqOf("segunda-feira") > 0)
        assertTrue("expected 'the' removed from dict_pt", ptDict.trie.freqOf("the") == 0)

        // 2. Contractions autocorrect cleanly in English
        for ((typed, want) in listOf("dont" to "don't", "cant" to "can't", "youre" to "you're", "thats" to "that's")) {
            val (out, cands) = evalAuto(typed, "en")
            assertTrue("expected $typed -> $want, got $out [${cands.take(3).map { it.word }}]", out == want)
        }

        // 3. Double-letter omission ("helo" -> "hello", "corer" -> "correr")
        val (heloOut, heloCands) = evalAuto("helo", "en")
        assertTrue("expected helo -> hello, got $heloOut [${heloCands.take(3).map { it.word }}]", heloOut == "hello")
        val (corerOut, corerCands) = evalAuto("corer", "pt")
        assertTrue("expected corer -> correr, got $corerOut [${corerCands.take(3).map { it.word }}]", corerOut == "correr")

        // 4. Missed space & bottom-row space typo splitting
        for ((typed, want) in listOf("tudobem" to "tudo bem", "naosei" to "não sei", "bomdia" to "bom dia", "tudovbem" to "tudo bem")) {
            val (out, cands) = evalAuto(typed, "pt")
            assertTrue("expected $typed -> $want, got $out [${cands.take(4).map { it.word }}]", out == want)
        }

        // 5. Day-1 pre-trained next-word & Smart Compose predictions (no prior user history)
        sug.primaryLang = "pt"
        val afterBom = sug.predictNext("bom", null, 5)
        assertTrue("expected 'dia' after 'bom', got $afterBom", "dia" in afterBom)
        val afterTudo = sug.predictNext("tudo", null, 5)
        assertTrue("expected 'bem' after 'tudo', got $afterTudo", "bem" in afterTudo)
        sug.primaryLang = "en"
        val afterHowAre = sug.predictNext("are", "how", 5)
        assertTrue("expected 'you' after 'how are', got $afterHowAre", "you" in afterHowAre)

        // 6. Retroactive sentence-level disambiguation
        sug.primaryLang = "pt"
        assertTrue("ele esta aqui -> está", sug.retroCorrection("ele", "esta", "aqui") == "está")
        assertTrue("isso e muito -> é", sug.retroCorrection("isso", "e", "muito") == "é")
        assertTrue("vou a praia -> à", sug.retroCorrection("vou", "a", "praia") == "à")
        assertTrue("nos vamos -> nós", sug.retroCorrection(null, "nos", "vamos") == "nós")
        assertTrue("esta semana must stay esta", sug.retroCorrection(null, "esta", "semana") == null)
        sug.primaryLang = "en"
        assertTrue("your welcome -> you're", sug.retroCorrection(null, "your", "welcome") == "you're")
        assertTrue("its fine -> it's", sug.retroCorrection(null, "its", "fine") == "it's")

        // 7. Context-aware adaptive hitboxes
        sug.primaryLang = "pt"
        val ctxW = sug.nextCharWeights("", "bom", null)
        assertTrue("expected 'd' boosted after 'bom', got ${ctxW['d']}", (ctxW['d'] ?: 0f) >= 6.0f)

        // 8. Swipe decoding with apostrophe contraction ("don't")
        sug.primaryLang = "en"
        val dontPts = ArrayList<Pt>()
        val letters = "dont"
        for (i in letters.indices) {
            val c = g.centers[letters[i]]!!
            if (i > 0) {
                val prev = g.centers[letters[i - 1]]!!
                for (s in 1..6) {
                    val f = s / 6f
                    dontPts += Pt(prev.x + (c.x - prev.x) * f, prev.y + (c.y - prev.y) * f)
                }
            } else dontPts += Pt(c.x, c.y)
        }
        val swipeRes = swipe.decode(dontPts, g, "i")
        assertTrue("expected don't in swipe results for 'dont' after 'i', got ${swipeRes.map { it.word }}", swipeRes.take(3).any { it.word == "don't" })

        // 9. Inline emoji suggestions
        assertTrue("coração -> ❤️", EmojiData.suggestForWord("coração") == "❤️")
        assertTrue("kkk -> 😂", EmojiData.suggestForWord("kkk") == "😂")
        assertTrue("love -> ❤️", EmojiData.suggestForWord("love") == "❤️")
    }

    @Test
    fun ptBrPrecisionImprovements() {
        val g = tm.geometry()
        sug.primaryLang = "pt"
        fun evalAuto(typed: String): Pair<String, List<Suggestion>> {
            val pts = typed.map { ch -> g.centers[Chars.base(ch)]?.let { Pt(it.x, it.y) } }
            val sp = SpatialCost { i, c -> tm.spatialCost(pts.getOrNull(i), typed.getOrElse(i) { ' ' }, c) }
            val cands = sug.suggest(typed, sp, null, false)
            val out = sug.autocorrectChoice(typed, cands, "normal")?.word ?: typed
            return out to cands
        }

        // 1. Long PT-BR words with neighbor typos, transpositions & missing accents
        for ((typed, want) in listOf(
            "elefronicos" to "eletrônicos",
            "arquiteutra" to "arquitetura",
            "informacao" to "informação",
            "coracao" to "coração",
            "solidarirdade" to "solidariedade",
        )) {
            val (out, cands) = evalAuto(typed)
            assertTrue("expected $typed -> $want, got $out [${cands.take(3).map { it.word }}]", out == want)
        }

        // 2. Interior vowel omissions & auto-accents in PT-BR
        for ((typed, want) in listOf(
            "tdo" to "tudo",
            "sera" to "será",
            "ate" to "até",
            "cade" to "cadê",
            "obvio" to "óbvio",
            "video" to "vídeo",
            "musica" to "música",
            "numero" to "número",
            "noticias" to "notícias",
            "conheco" to "conheço",
        )) {
            val (out, cands) = evalAuto(typed)
            assertTrue("expected $typed -> $want, got $out [${cands.take(3).map { it.word }}]", out == want)
        }

        // 3. Post-2009 Acordo Ortográfico: must NEVER revert modern spellings to obsolete accented forms
        for (modern in listOf("ideia", "joias", "voo", "veem", "deem", "apoio")) {
            val (out, cands) = evalAuto(modern)
            assertTrue("modern PT-BR word '$modern' must stay unchanged, got '$out' [${cands.take(3).map { it.word }}]", out == modern)
        }

        // 4. Accented & everyday PT-BR word splitting (including missed space & bottom-row typo)
        for ((typed, want) in listOf(
            "seraque" to "será que",
            "ateamanha" to "até amanhã",
            "cadevoce" to "cadê você",
            "muitosanos" to "muitos anos",
            "muitosbanos" to "muitos anos",
            "ficamjuntas" to "ficam juntas",
            "variasvezes" to "várias vezes",
            "proximasemana" to "próxima semana",
            "todomundo" to "todo mundo",
        )) {
            val (out, cands) = evalAuto(typed)
            assertTrue("expected $typed -> $want, got $out [${cands.take(4).map { it.word }}]", out == want)
        }

        // 5. Expanded PT-BR homograph retroactive disambiguation
        assertTrue("eles tem que -> têm", sug.retroCorrection("eles", "tem", "que") == "têm")
        assertTrue("sem duvida nenhuma -> dúvida", sug.retroCorrection("sem", "duvida", "nenhuma") == "dúvida")
        assertTrue("nao faca isso -> faça", sug.retroCorrection("não", "faca", "isso") == "faça")
        assertTrue("na pratica isso -> prática", sug.retroCorrection("na", "pratica", "isso") == "prática")
        assertTrue("o pais inteiro -> país", sug.retroCorrection("o", "pais", "inteiro") == "país")

        // 6. Micro-swipes (thumb slips on 'o'/'r') must never decode as 'oo'/'rr'
        val oCenter = g.centers['o']!!
        val slip = listOf(Pt(oCenter.x, oCenter.y), Pt(oCenter.x + g.keyW * 0.6f, oCenter.y))
        assertTrue("short slip must not decode as swipe", swipe.decode(slip, g, null).isEmpty())
    }
}
