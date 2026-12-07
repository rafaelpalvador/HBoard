package com.hboard.keyboard

import android.content.Context
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.math.max

/**
 * Compact pre-trained contextual language model (bigrams, trigrams, and Smart Compose phrases)
 * loaded from assets/lm_<lang>.tsv. Gives strong next-word prediction and homograph disambiguation
 * from the first minute of use, and blends smoothly with [UserData].
 */
class LanguageModel(val lang: String) {
    private val bigrams = HashMap<String, HashMap<String, Int>>()
    private val trigrams = HashMap<String, HashMap<String, Int>>()
    private val phrases = HashMap<String, ArrayList<Pair<String, Int>>>()
    private val bigramTop = HashMap<String, List<Pair<String, Int>>>()
    private val trigramTop = HashMap<String, List<Pair<String, Int>>>()

    fun load(ctx: Context) {
        try {
            ctx.assets.open("lm_$lang.tsv").use { loadFrom(it) }
        } catch (_: Exception) {}
    }

    fun loadFrom(input: InputStream) {
        BufferedReader(InputStreamReader(input, Charsets.UTF_8)).useLines { lines ->
            for (line in lines) {
                if (line.isEmpty()) continue
                val p = line.split('\t')
                when (p[0]) {
                    "B" -> if (p.size >= 4) {
                        val w = p[3].toIntOrNull() ?: continue
                        val m = bigrams.getOrPut(p[1]) { HashMap() }
                        m[p[2]] = max(m[p[2]] ?: 0, w)
                    }
                    "T" -> if (p.size >= 5) {
                        val w = p[4].toIntOrNull() ?: continue
                        val key = p[1] + " " + p[2]
                        val m = trigrams.getOrPut(key) { HashMap() }
                        m[p[3]] = max(m[p[3]] ?: 0, w)
                    }
                    "P" -> if (p.size >= 4) {
                        val w = p[3].toIntOrNull() ?: continue
                        phrases.getOrPut(p[1]) { ArrayList() }.add(p[2] to w)
                    }
                }
            }
        }
        for ((k, m) in bigrams) bigramTop[k] = m.entries.sortedByDescending { it.value }.take(12).map { it.key to it.value }
        for ((k, m) in trigrams) trigramTop[k] = m.entries.sortedByDescending { it.value }.take(6).map { it.key to it.value }
        for (list in phrases.values) list.sortByDescending { it.second }
    }

    fun bigramBoost(prev: String, word: String): Float {
        val w = bigrams[prev]?.get(word) ?: return 0f
        return (w / 100f) * 1.45f
    }

    fun trigramBoost(prev2: String, prev1: String, word: String): Float {
        val w = trigrams["$prev2 $prev1"]?.get(word) ?: return 0f
        return (w / 100f) * 1.85f
    }

    fun bigramFollowers(prev: String, k: Int): List<Pair<String, Float>> =
        bigramTop[prev]?.take(k)?.map { it.first to (it.second / 100f) * 1.45f } ?: emptyList()

    fun trigramFollowers(prev2: String, prev1: String, k: Int): List<Pair<String, Float>> =
        trigramTop["$prev2 $prev1"]?.take(k)?.map { it.first to (it.second / 100f) * 1.85f } ?: emptyList()

    fun phraseFollowers(prev: String, k: Int): List<Pair<String, Float>> =
        phrases[prev]?.take(k)?.map { it.first to (it.second / 100f) * 1.35f } ?: emptyList()

    companion object {
        /**
         * Ambiguous homographs/contractions eligible for retroactive sentence-level rescoring once
         * the next word clarifies context (e.g. "ele esta aqui" -> "ele está aqui").
         */
        val AMBIGUOUS: Map<String, List<String>> = mapOf(
            "esta" to listOf("está"),
            "está" to listOf("esta"),
            "e" to listOf("é"),
            "é" to listOf("e"),
            "a" to listOf("à"),
            "à" to listOf("a"),
            "as" to listOf("às"),
            "às" to listOf("as"),
            "nos" to listOf("nós"),
            "nós" to listOf("nos"),
            "da" to listOf("dá"),
            "dá" to listOf("da"),
            "de" to listOf("dê"),
            "dê" to listOf("de"),
            "por" to listOf("pôr"),
            "pôr" to listOf("por"),
            "tem" to listOf("têm"),
            "têm" to listOf("tem"),
            "vem" to listOf("vêm"),
            "vêm" to listOf("vem"),
            "pode" to listOf("pôde"),
            "pôde" to listOf("pode"),
            "pais" to listOf("país"),
            "país" to listOf("pais"),
            "mas" to listOf("mais"),
            "mais" to listOf("mas"),
            "duvida" to listOf("dúvida"),
            "critica" to listOf("crítica"),
            "pratica" to listOf("prática"),
            "publica" to listOf("pública"),
            "publico" to listOf("público"),
            "faca" to listOf("faça"),
            "ira" to listOf("irá"),
            "seria" to listOf("séria"),
            "bebe" to listOf("bebê"),
            "marco" to listOf("março"),
            "copia" to listOf("cópia"),
            "fabrica" to listOf("fábrica"),
            "inicio" to listOf("início"),
            "its" to listOf("it's"),
            "it's" to listOf("its"),
            "your" to listOf("you're"),
            "you're" to listOf("your"),
            "there" to listOf("their", "they're"),
            "their" to listOf("there", "they're"),
            "were" to listOf("we're"),
            "to" to listOf("too"),
            "then" to listOf("than"),
            "than" to listOf("then"),
        )
    }
}
