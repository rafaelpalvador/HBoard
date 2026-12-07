package com.hboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import android.util.LruCache

private val thumbCache = object : LruCache<String, android.graphics.Bitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
}
private val thumbExecutor = java.util.concurrent.Executors.newFixedThreadPool(2)
private val thumbMain = android.os.Handler(android.os.Looper.getMainLooper())

private fun loadThumbSync(path: String, maxPx: Int): android.graphics.Bitmap? {
    thumbCache.get(path)?.let { return it }
    return try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= maxPx && o.outHeight / (s * 2) >= maxPx) s *= 2
        BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })?.also { thumbCache.put(path, it) }
    } catch (_: Throwable) { null }
}

private fun bindThumbAsync(img: ImageView, path: String, maxPx: Int) {
    img.tag = path
    val cached = thumbCache.get(path)
    if (cached != null) { img.setImageBitmap(cached); return }
    img.setImageDrawable(null)
    thumbExecutor.execute {
        val bmp = loadThumbSync(path, maxPx) ?: return@execute
        thumbMain.post { if (img.tag == path) img.setImageBitmap(bmp) }
    }
}

/** Builds one clipboard card (text preview or image thumbnail, pin badge, selection check). */
private fun buildCard(ctx: Context, t: KbTheme, compact: Boolean): FrameLayout {
    val card = FrameLayout(ctx)
    val cardColor = if (Color.alpha(t.key) < 80) t.keySpecial else t.key
    card.background = roundRect(cardColor, ctx.dp(12f))
    val inner = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; id = 1 }
    val text = TextView(ctx).apply {
        id = 2; setTextColor(t.text); textSize = 13.5f
        maxLines = if (compact) 2 else 6; ellipsize = TextUtils.TruncateAt.END
        setPadding(ctx.dpi(12), ctx.dpi(10), ctx.dpi(12), ctx.dpi(2))
    }
    val img = ImageView(ctx).apply {
        id = 3; scaleType = ImageView.ScaleType.CENTER_CROP
        clipToOutline = true
        background = roundRect(cardColor, ctx.dp(12f))
    }
    val meta = TextView(ctx).apply {
        id = 4; setTextColor(t.hint); textSize = 10.5f
        setPadding(ctx.dpi(12), ctx.dpi(2), ctx.dpi(12), ctx.dpi(8))
    }
    inner.addView(text); inner.addView(img, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ctx.dpi(if (compact) 44 else 100)))
    inner.addView(meta)
    card.addView(inner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
    val pin = ImageView(ctx).apply {
        id = 5
        setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_pin)!!.mutate().also { it.setTint(t.accent) })
        setPadding(ctx.dpi(6), ctx.dpi(6), ctx.dpi(6), ctx.dpi(6))
    }
    card.addView(pin, FrameLayout.LayoutParams(ctx.dpi(28), ctx.dpi(28), Gravity.TOP or Gravity.END))
    val check = ImageView(ctx).apply {
        id = 6
        setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_check)!!.mutate().also { it.setTint(t.onAccent) })
        background = roundRect(t.accent, ctx.dp(12f))
        setPadding(ctx.dpi(4), ctx.dpi(4), ctx.dpi(4), ctx.dpi(4))
    }
    card.addView(check, FrameLayout.LayoutParams(ctx.dpi(24), ctx.dpi(24), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, ctx.dpi(8), ctx.dpi(8)) })
    return card
}

private fun relativeTime(t: Long): String {
    val d = (System.currentTimeMillis() - t) / 1000
    return when {
        d < 60 -> "agora"
        d < 3600 -> "há ${d / 60} min"
        d < 86400 -> "há ${d / 3600} h"
        d < 7 * 86400 -> "há ${d / 86400} d"
        else -> java.text.SimpleDateFormat("dd/MM/yy", java.util.Locale.getDefault()).format(java.util.Date(t))
    }
}

private fun bindCard(card: View, item: ClipItem, t: KbTheme, selected: Boolean, selecting: Boolean) {
    val ctx = card.context
    val text = card.findViewById<TextView>(2)
    val img = card.findViewById<ImageView>(3)
    val meta = card.findViewById<TextView>(4)
    if (item.isImage) {
        text.visibility = View.GONE; img.visibility = View.VISIBLE
        bindThumbAsync(img, item.imagePath!!, ctx.dpi(200))
    } else {
        text.visibility = View.VISIBLE; img.visibility = View.GONE
        text.text = item.text?.trim()?.take(400)
    }
    val ago = relativeTime(item.time)
    meta.text = if (item.isImage) "Imagem · $ago" else ago
    card.findViewById<View>(5).visibility = if (item.pinned) View.VISIBLE else View.GONE
    card.findViewById<View>(6).visibility = if (selecting && selected) View.VISIBLE else View.GONE
    val cardColor = if (Color.alpha(t.key) < 80) t.keySpecial else t.key
    card.background = if (selected) roundRect(cardColor, ctx.dp(12f), t.accent, ctx.dpi(2)) else roundRect(cardColor, ctx.dp(12f))
}

@SuppressLint("ViewConstructor", "NotifyDataSetChanged")
class ClipboardPanel(
    ctx: Context,
    private val t: KbTheme,
    panelHeight: Int,
    private val repo: ClipboardRepo,
    private val onPaste: (List<ClipItem>) -> Unit,
    private val onClose: () -> Unit,
    private val onSearch: () -> Unit,
    private val onOpenSettings: () -> Unit,
) : LinearLayout(ctx) {

    private val header = LinearLayout(ctx)
    private val list = RecyclerView(ctx)
    private val empty = TextView(ctx)
    private var data: List<ClipItem> = emptyList()
    private val selected = LinkedHashSet<Long>()
    private var selecting = false
    private var confirmClear = false
    private val repoListener = { refresh() }

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeight)
        header.orientation = HORIZONTAL; header.gravity = Gravity.CENTER_VERTICAL
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(44)))

        val frame = FrameLayout(ctx)
        list.layoutManager = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
        list.adapter = Adapter()
        list.setPadding(ctx.dpi(4), 0, ctx.dpi(4), ctx.dpi(6))
        list.clipToPadding = false
        list.overScrollMode = OVER_SCROLL_NEVER
        frame.addView(list, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        empty.apply {
            setTextColor(t.hint); textSize = 14f; gravity = Gravity.CENTER
            text = "Nada aqui ainda.\nTudo o que você copiar aparece nesta área.\nToque e segure um item para fixar ou selecionar vários."
            setPadding(ctx.dpi(24), 0, ctx.dpi(24), 0)
        }
        frame.addView(empty, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        addView(frame, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false
            override fun getSwipeDirs(rv: RecyclerView, vh: RecyclerView.ViewHolder) = if (selecting) 0 else super.getSwipeDirs(rv, vh)
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val pos = vh.bindingAdapterPosition
                data.getOrNull(pos)?.let { repo.delete(listOf(it.id)) }
            }
        }).attachToRecyclerView(list)

        buildHeader()
        refresh()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); repo.addListener(repoListener); refresh() }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); repo.removeListener(repoListener) }

    private fun refresh() {
        repo.enforce()
        data = repo.sorted()
        selected.retainAll(data.map { it.id }.toSet())
        if (selecting && selected.isEmpty()) selecting = false
        empty.visibility = if (data.isEmpty()) View.VISIBLE else View.GONE
        list.adapter?.notifyDataSetChanged()
        buildHeader()
    }

    private fun buildHeader() {
        header.removeAllViews()
        val ctx = context
        if (selecting) {
            header.addView(iconButton(ctx, R.drawable.ic_close, t.text) { selecting = false; selected.clear(); refresh() })
            header.addView(label(ctx, "${selected.size} selecionado(s)", t.text, 15f, true), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            header.addView(iconButton(ctx, R.drawable.ic_select_all, t.text) {
                if (selected.size == data.size) selected.clear() else selected.addAll(data.map { it.id })
                if (selected.isEmpty()) selecting = false
                refresh()
            })
            header.addView(iconButton(ctx, R.drawable.ic_pin, t.text) { repo.togglePin(selected.toList()); selecting = false; selected.clear(); refresh() })
            header.addView(iconButton(ctx, R.drawable.ic_send, t.text) {
                val items = data.filter { it.id in selected }.sortedBy { it.time }
                selecting = false; selected.clear(); refresh()
                onPaste(items)
            })
            header.addView(iconButton(ctx, R.drawable.ic_trash, t.text) { repo.delete(selected.toList()); selecting = false; selected.clear(); refresh() })
        } else {
            header.addView(iconButton(ctx, R.drawable.ic_back, t.text) { onClose() })
            val title = label(ctx, if (confirmClear) "Toque na lixeira de novo para limpar" else "Área de transferência", if (confirmClear) t.accent else t.text, 15f, true)
            header.addView(title, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            header.addView(iconButton(ctx, R.drawable.ic_search, t.text) { onSearch() })
            header.addView(iconButton(ctx, R.drawable.ic_select, t.text) { if (data.isNotEmpty()) { selecting = true; refresh() } })
            header.addView(iconButton(ctx, R.drawable.ic_trash, t.text) {
                if (confirmClear) { confirmClear = false; repo.clearUnpinned() }
                else { confirmClear = true; buildHeader(); postDelayed({ if (confirmClear) { confirmClear = false; buildHeader() } }, 3000) }
            })
            header.addView(iconButton(ctx, R.drawable.ic_settings, t.text) { onOpenSettings() })
        }
    }

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = data.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val card = buildCard(context, t, false)
            card.layoutParams = StaggeredGridLayoutManager.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(context.dpi(4), context.dpi(4), context.dpi(4), context.dpi(4))
            }
            return object : RecyclerView.ViewHolder(card) {}
        }
        override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
            val item = data[pos]
            bindCard(h.itemView, item, t, item.id in selected, selecting)
            h.itemView.setOnClickListener {
                if (selecting) {
                    if (!selected.add(item.id)) selected.remove(item.id)
                    if (selected.isEmpty()) selecting = false
                    refresh()
                } else onPaste(listOf(item))
            }
            h.itemView.setOnLongClickListener {
                selecting = true; selected.add(item.id); refresh(); true
            }
        }
    }

    companion object {
        /** Horizontal list of matching clips shown above the keyboard while searching. */
        fun searchResultsView(ctx: Context, t: KbTheme, repo: ClipboardRepo, onPick: (ClipItem) -> Unit): Pair<View, (String) -> Unit> {
            val rv = RecyclerView(ctx)
            rv.layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
            var data: List<ClipItem> = repo.sorted()
            val empty = TextView(ctx).apply { setTextColor(t.hint); textSize = 13f; gravity = Gravity.CENTER }
            val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val c = buildCard(ctx, t, true)
                    c.layoutParams = RecyclerView.LayoutParams(ctx.dpi(170), ViewGroup.LayoutParams.MATCH_PARENT).apply { setMargins(ctx.dpi(4), ctx.dpi(4), ctx.dpi(4), ctx.dpi(4)) }
                    return object : RecyclerView.ViewHolder(c) {}
                }
                override fun getItemCount() = data.size
                override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                    bindCard(h.itemView, data[pos], t, false, false)
                    h.itemView.setOnClickListener { onPick(data[pos]) }
                }
            }
            rv.adapter = adapter
            val frame = FrameLayout(ctx)
            frame.addView(rv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            frame.addView(empty, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            frame.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dpi(96))
            val update: (String) -> Unit = { q ->
                val nq = Chars.baseString(q.lowercase())
                data = if (q.isBlank()) repo.sorted() else repo.sorted().filter { it.text != null && Chars.baseString(it.text.lowercase()).contains(nq) }
                empty.text = if (data.isEmpty()) "Nenhum item encontrado" else ""
                adapter.notifyDataSetChanged()
            }
            update("")
            return frame to update
        }
    }
}
