package com.hboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File

class EmojiEntry(val group: Int, val emoji: String, val skins: List<String>, val keywords: String, val normKeywords: String = Chars.baseString(keywords))

object EmojiData {
    @Volatile var entries: List<EmojiEntry> = emptyList()
    val groupNames = listOf("Rostos e emoções", "Pessoas", "", "Animais e natureza", "Comidas e bebidas", "Viagens e lugares", "Atividades", "Objetos", "Símbolos", "Bandeiras")
    val groupIcons = listOf("😀", "👋", "", "🐻", "🍔", "🚗", "⚽", "💡", "❤️", "🏳️")

    private val curatedMap = mapOf(
        // PT-BR everyday triggers
        "coracao" to "❤️", "amor" to "❤️", "amo" to "❤️", "paixao" to "❤️", "saudade" to "🥺", "saudades" to "🥺",
        "kkk" to "😂", "kkkk" to "😂", "haha" to "😂", "hahaha" to "😂", "risada" to "😂", "rindo" to "😂", "engracado" to "😂",
        "feliz" to "😊", "alegria" to "😊", "sorriso" to "😊", "sorrindo" to "😊", "otimo" to "😄", "maravilha" to "🤩",
        "triste" to "😢", "chorando" to "😭", "choro" to "😭", "raiva" to "😠", "bravo" to "😠", "medo" to "😱", "susto" to "😱",
        "beijo" to "😘", "beijos" to "😘", "abraco" to "🤗", "abracos" to "🤗", "carinho" to "🥰", "fofo" to "🥰", "lindo" to "😍", "linda" to "😍",
        "obrigado" to "🙏", "obrigada" to "🙏", "valeu" to "🙏", "amem" to "🙏", "deus" to "🙏",
        "parabens" to "🎉", "festa" to "🥳", "aniversario" to "🎂", "bolo" to "🎂", "presente" to "🎁", "natal" to "🎄",
        "ok" to "👍", "beleza" to "👍", "combinado" to "👍", "certo" to "👍", "show" to "👏", "palmas" to "👏", "top" to "🔝",
        "fogo" to "🔥", "quente" to "🔥", "estrela" to "⭐", "brilho" to "✨", "sol" to "☀️", "lua" to "🌙", "chuva" to "🌧️", "frio" to "🥶",
        "cafe" to "☕", "pizza" to "🍕", "hamburguer" to "🍔", "cerveja" to "🍺", "vinho" to "🍷", "almoco" to "🍽️", "jantar" to "🍽️", "comida" to "🍽️", "agua" to "💧",
        "casa" to "🏠", "carro" to "🚗", "aviao" to "✈️", "viagem" to "✈️", "praia" to "🏖️", "trabalho" to "💼", "dinheiro" to "💰", "pix" to "💸",
        "musica" to "🎵", "filme" to "🎬", "jogo" to "🎮", "futebol" to "⚽", "bola" to "⚽", "livro" to "📚", "celular" to "📱", "computador" to "💻",
        "cachorro" to "🐶", "gato" to "🐱", "flor" to "🌸", "flores" to "💐", "brasil" to "🇧🇷", "tempo" to "⏰", "hora" to "⏰", "dormir" to "😴", "sono" to "😴",
        "doente" to "🤒", "saude" to "💪", "forca" to "💪", "treino" to "💪", "ideia" to "💡", "atencao" to "⚠️", "alerta" to "🚨", "olho" to "👀", "olhos" to "👀",
        // EN everyday triggers
        "love" to "❤️", "heart" to "❤️", "lol" to "😂", "lmao" to "😂", "laugh" to "😂", "funny" to "😂",
        "happy" to "😊", "smile" to "😊", "sad" to "😢", "cry" to "😭", "angry" to "😠", "kiss" to "😘", "hug" to "🤗",
        "thanks" to "🙏", "thank" to "🙏", "please" to "🙏", "congrats" to "🎉", "party" to "🥳", "birthday" to "🎂", "cake" to "🎂", "gift" to "🎁",
        "fire" to "🔥", "lit" to "🔥", "star" to "⭐", "sun" to "☀️", "moon" to "🌙", "rain" to "🌧️", "cold" to "🥶",
        "coffee" to "☕", "beer" to "🍺", "wine" to "🍷", "burger" to "🍔", "food" to "🍽️", "water" to "💧",
        "home" to "🏠", "car" to "🚗", "plane" to "✈️", "travel" to "✈️", "beach" to "🏖️", "work" to "💼", "money" to "💰",
        "music" to "🎵", "movie" to "🎬", "game" to "🎮", "book" to "📚", "phone" to "📱", "dog" to "🐶", "cat" to "🐱", "flower" to "🌸",
        "sleep" to "😴", "tired" to "😴", "idea" to "💡", "eyes" to "👀", "clap" to "👏", "cool" to "😎", "yes" to "👍", "nice" to "👍",
    )

    @Volatile private var keywordIndex: Map<String, String> = emptyMap()

    @Synchronized fun load(ctx: Context) {
        if (entries.isNotEmpty()) return
        val list = ArrayList<EmojiEntry>(2000)
        val idx = HashMap<String, String>(4000)
        ctx.assets.open("emoji.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (l in lines) {
                val p = l.split('\t'); if (p.size < 4) continue
                val norm = Chars.baseString(p[3])
                val entry = EmojiEntry(p[0].toIntOrNull() ?: 0, p[1], if (p[2].isEmpty()) emptyList() else p[2].split(','), p[3], norm)
                list += entry
                // Index single-word primary keywords (first 2 tokens) if not already claimed.
                val toks = norm.split(' ')
                for (i in 0 until minOf(2, toks.size)) {
                    val tok = toks[i]
                    if (tok.length >= 4 && !idx.containsKey(tok)) idx[tok] = entry.emoji
                }
            }
        }
        entries = list
        keywordIndex = idx
    }

    /** Returns an inline emoji suggestion for [word], or null if none is a strong match. */
    fun suggestForWord(word: String): String? {
        if (word.length < 2 || word.length > 20) return null
        val key = Chars.baseString(word.lowercase())
        return curatedMap[key] ?: keywordIndex[key]
    }

    fun search(q: String, limit: Int = 60): List<EmojiEntry> {
        val query = Chars.baseString(q.trim().lowercase())
        if (query.isEmpty()) return emptyList()
        val scored = ArrayList<Pair<EmojiEntry, Int>>()
        for (e in entries) {
            val kw = e.normKeywords
            val idx = kw.indexOf(query)
            if (idx < 0) continue
            val wordStart = idx == 0 || kw[idx - 1] == ' '
            scored += e to (if (idx == 0) 0 else if (wordStart) 1 else 2)
        }
        return scored.sortedBy { it.second }.take(limit).map { it.first }
    }
}

/** Remembers recent emojis and the skin tone chosen per emoji. */
class EmojiPrefs(ctx: Context) {
    private val recentFile = File(ctx.filesDir, "emoji_recent.txt")
    private val skinFile = File(ctx.filesDir, "emoji_skins.tsv")
    val recent = ArrayList<String>()
    val skins = HashMap<String, String>()

    init {
        try { if (recentFile.exists()) recent += recentFile.readLines().filter { it.isNotEmpty() } } catch (_: Exception) {}
        try { if (skinFile.exists()) skinFile.readLines().forEach { l -> val p = l.split('\t'); if (p.size == 2) skins[p[0]] = p[1] } } catch (_: Exception) {}
    }

    fun use(e: String) {
        recent.remove(e); recent.add(0, e)
        while (recent.size > 36) recent.removeAt(recent.size - 1)
        try { recentFile.writeText(recent.joinToString("\n")) } catch (_: Exception) {}
    }

    fun setSkin(base: String, variant: String) {
        skins[base] = variant
        try { skinFile.writeText(skins.entries.joinToString("\n") { "${it.key}\t${it.value}" }) } catch (_: Exception) {}
    }
}

@SuppressLint("ViewConstructor")
class EmojiPanel(
    ctx: Context,
    private val t: KbTheme,
    private val panelHeight: Int,
    private val onEmoji: (String) -> Unit,
    private val onDelete: () -> Unit,
    private val onAbc: () -> Unit,
    private val onSearch: () -> Unit,
) : LinearLayout(ctx) {

    private val eprefs = EmojiPrefs(ctx)
    private sealed class Row { class Header(val title: String) : Row(); class Item(val e: EmojiEntry?, val text: String) : Row() }
    private val rows = ArrayList<Row>()
    private val sectionStart = HashMap<Int, Int>()
    private val grid = RecyclerView(ctx)
    private val cols: Int

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeight)
        val screenW = ctx.resources.displayMetrics.widthPixels
        cols = (screenW / ctx.dp(44f)).toInt().coerceIn(7, 14)

        // Search bar
        val search = TextView(ctx).apply {
            text = "🔍  Pesquisar emojis"
            setTextColor(t.hint); textSize = 14f; gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dpi(14), 0, ctx.dpi(14), 0)
            background = roundRect(t.key.let { if (Color.alpha(it) < 60) t.keySpecial else it }, ctx.dp(20f))
            setOnClickListener { onSearch() }
        }
        addView(search, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(38)).apply { setMargins(ctx.dpi(8), ctx.dpi(4), ctx.dpi(8), ctx.dpi(2)) })

        if (EmojiData.entries.isEmpty()) EmojiData.load(ctx)
        buildRows()
        val glm = GridLayoutManager(ctx, cols)
        glm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (rows[position] is Row.Header) cols else 1
        }
        grid.layoutManager = glm
        grid.adapter = Adapter()
        grid.overScrollMode = OVER_SCROLL_NEVER
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // Bottom bar: ABC, categories, delete
        val bar = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val abc = TextView(ctx).apply {
            text = "ABC"; setTextColor(t.text); textSize = 14f; gravity = Gravity.CENTER
            background = roundRect(t.keySpecial, ctx.dp(16f))
            setOnClickListener { onAbc() }
        }
        bar.addView(abc, LayoutParams(ctx.dpi(52), ctx.dpi(32)).apply { setMargins(ctx.dpi(6), 0, ctx.dpi(4), 0) })
        val cats = RecyclerView(ctx)
        val catList = buildList {
            add(-1 to "🕘")
            EmojiData.groupIcons.forEachIndexed { i, s -> if (s.isNotEmpty() && sectionStart.containsKey(i)) add(i to s) }
        }
        cats.layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
        cats.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(TextView(ctx).apply {
                textSize = 19f; gravity = Gravity.CENTER
                layoutParams = RecyclerView.LayoutParams(ctx.dpi(40), ctx.dpi(40))
            }) {}
            override fun getItemCount() = catList.size
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                (h.itemView as TextView).text = catList[pos].second
                h.itemView.setOnClickListener {
                    val start = sectionStart[catList[pos].first] ?: 0
                    (grid.layoutManager as GridLayoutManager).scrollToPositionWithOffset(start, 0)
                }
            }
        }
        bar.addView(cats, LayoutParams(0, ctx.dpi(42), 1f))
        val del = iconButton(ctx, R.drawable.ic_backspace, t.text, 48, 12) { onDelete() }
        attachRepeat(del) { onDelete() }
        bar.addView(del)
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(44)))
    }

    private fun attachRepeat(v: View, action: () -> Unit) {
        val r = object : Runnable { override fun run() { action(); v.postDelayed(this, 60) } }
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { v.alpha = 0.5f; v.postDelayed(r, 400) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.alpha = 1f; v.removeCallbacks(r) }
            }
            false
        }
    }

    private fun display(e: EmojiEntry): String = eprefs.skins[e.emoji] ?: e.emoji

    private fun buildRows() {
        rows.clear(); sectionStart.clear()
        if (eprefs.recent.isNotEmpty()) {
            sectionStart[-1] = 0
            rows += Row.Header("Recentes")
            val byEmoji = EmojiData.entries.associateBy { it.emoji }
            for (r in eprefs.recent) rows += Row.Item(byEmoji[r], r)
        }
        var g = -99
        for (e in EmojiData.entries) {
            if (e.group != g) {
                g = e.group
                sectionStart[g] = rows.size
                rows += Row.Header(EmojiData.groupNames.getOrElse(g) { "" })
            }
            rows += Row.Item(e, display(e))
        }
    }

    private fun pick(text: String) { eprefs.use(text); onEmoji(text) }

    private fun showSkins(anchor: View, e: EmojiEntry) {
        val options = listOf(e.emoji) + e.skins
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            background = roundRect(t.popup, context.dp(12f))
            elevation = context.dp(6f)
            setPadding(context.dpi(4), context.dpi(4), context.dpi(4), context.dpi(4))
        }
        val pw = PopupWindow(row, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        for (o in options) {
            row.addView(TextView(context).apply {
                text = o; textSize = 26f; gravity = Gravity.CENTER
                setOnClickListener { eprefs.setSkin(e.emoji, o); pick(o); pw.dismiss(); buildRows(); grid.adapter?.notifyDataSetChanged() }
            }, LayoutParams(context.dpi(46), context.dpi(48)))
        }
        pw.isOutsideTouchable = true
        val loc = IntArray(2); anchor.getLocationInWindow(loc)
        val w = context.dpi(46) * options.size + context.dpi(8)
        val x = (loc[0] + anchor.width / 2 - w / 2).coerceIn(0, (resources.displayMetrics.widthPixels - w).coerceAtLeast(0))
        try { pw.showAtLocation(anchor, Gravity.NO_GRAVITY, x, loc[1] - context.dpi(58)) } catch (_: Exception) {}
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1
        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = if (viewType == 0) TextView(context).apply {
                setTextColor(t.hint); textSize = 12f
                setPadding(context.dpi(12), context.dpi(8), 0, context.dpi(4))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            } else TextView(context).apply {
                textSize = 25f; gravity = Gravity.CENTER; setTextColor(Color.BLACK)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dpi(46))
            }
            return object : RecyclerView.ViewHolder(v) {}
        }
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
            val tv = h.itemView as TextView
            when (val r = rows[pos]) {
                is Row.Header -> tv.text = r.title
                is Row.Item -> {
                    tv.text = r.text
                    tv.setOnClickListener { pick(r.text) }
                    val e = r.e
                    if (e != null && e.skins.isNotEmpty()) {
                        tv.setOnLongClickListener { showSkins(tv, e); true }
                    } else tv.setOnLongClickListener(null)
                }
            }
        }
    }

    companion object {
        /** Horizontal results row used while searching emojis with the keyboard open. */
        fun searchResultsView(ctx: Context, t: KbTheme, onPick: (String) -> Unit): Pair<View, (String) -> Unit> {
            val eprefs = EmojiPrefs(ctx)
            val rv = RecyclerView(ctx)
            rv.layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
            var data: List<String> = eprefs.recent.take(20)
            val empty = TextView(ctx).apply { setTextColor(t.hint); textSize = 13f; gravity = Gravity.CENTER }
            val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(TextView(ctx).apply {
                    textSize = 26f; gravity = Gravity.CENTER
                    layoutParams = RecyclerView.LayoutParams(ctx.dpi(48), ViewGroup.LayoutParams.MATCH_PARENT)
                }) {}
                override fun getItemCount() = data.size
                override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                    (h.itemView as TextView).text = data[pos]
                    h.itemView.setOnClickListener { eprefs.use(data[pos]); onPick(data[pos]) }
                }
            }
            rv.adapter = adapter
            val frame = FrameLayout(ctx)
            frame.addView(rv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            frame.addView(empty, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            frame.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dpi(52))
            val update: (String) -> Unit = { q ->
                data = if (q.isBlank()) eprefs.recent.take(20) else EmojiData.search(q).map { eprefs.skins[it.emoji] ?: it.emoji }
                empty.text = if (data.isEmpty()) (if (q.isBlank()) "Digite para pesquisar (ex.: coração, risada, festa)" else "Nenhum emoji encontrado") else ""
                adapter.notifyDataSetChanged()
            }
            update("")
            return frame to update
        }
    }
}
