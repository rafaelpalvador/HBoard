package com.hboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat

/** A big flat button used by the text-editing and modes panels. */
@SuppressLint("ClickableViewAccessibility")
private fun panelButton(ctx: Context, t: KbTheme, text: String?, icon: Int?, active: Boolean = false, repeat: Boolean = false, onClick: () -> Unit): View {
    val bgColor = if (active) t.accent else if (Color.alpha(t.key) < 80) t.keySpecial else t.key
    val fg = if (active) t.onAccent else t.text
    val v: View = if (icon != null && text == null) ImageView(ctx).apply {
        setImageDrawable(ContextCompat.getDrawable(ctx, icon)!!.mutate().also { it.setTint(fg) })
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val p = ctx.dpi(12); setPadding(p, p, p, p)
    } else LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        if (icon != null) addView(ImageView(ctx).apply {
            setImageDrawable(ContextCompat.getDrawable(ctx, icon)!!.mutate().also { it.setTint(fg) })
        }, LinearLayout.LayoutParams(ctx.dpi(18), ctx.dpi(18)).apply { marginEnd = ctx.dpi(6) })
        addView(TextView(ctx).apply { this.text = text; setTextColor(fg); textSize = if (text != null && text.length > 9 && icon == null) 12f else 13.5f; maxLines = 1 })
    }
    v.background = roundRect(bgColor, ctx.dp(10f))
    val rep = object : Runnable { override fun run() { onClick(); v.postDelayed(this, 70) } }
    v.setOnTouchListener { _, e ->
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { v.alpha = 0.6f; if (repeat) { onClick(); v.postDelayed(rep, 400) } }
            MotionEvent.ACTION_UP -> { v.alpha = 1f; v.removeCallbacks(rep); if (!repeat) onClick() }
            MotionEvent.ACTION_CANCEL -> { v.alpha = 1f; v.removeCallbacks(rep) }
        }
        true
    }
    return v
}

private fun LinearLayout.cell(v: View, weight: Float = 1f) {
    addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight).apply {
        val m = context.dpi(3); setMargins(m, m, m, m)
    })
}

private fun row(ctx: Context) = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }

interface TextEditActions {
    fun arrow(keyCode: Int)
    fun toggleSelect(): Boolean
    val selecting: Boolean
    fun selectAll(); fun copy(); fun cut(); fun paste()
    fun home(); fun end(); fun backspace(); fun undo(); fun redo()
}

@SuppressLint("ViewConstructor")
class TextEditPanel(ctx: Context, private val t: KbTheme, panelHeight: Int, private val a: TextEditActions, private val onClose: () -> Unit) : LinearLayout(ctx) {
    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeight)
        setPadding(ctx.dpi(4), ctx.dpi(2), ctx.dpi(4), ctx.dpi(4))
        build()
    }

    private fun build() {
        removeAllViews()
        val ctx = context
        val header = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(iconButton(ctx, R.drawable.ic_back, t.text) { onClose() })
        header.addView(label(ctx, "Edição de texto", t.text, 15f, true), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(40)))

        val body = LinearLayout(ctx).apply { orientation = HORIZONTAL }
        val left = LinearLayout(ctx).apply { orientation = VERTICAL }
        val right = LinearLayout(ctx).apply { orientation = VERTICAL }
        val r1 = row(ctx); r1.cell(View(ctx)); r1.cell(panelButton(ctx, t, null, R.drawable.ic_up, repeat = true) { a.arrow(android.view.KeyEvent.KEYCODE_DPAD_UP) }); r1.cell(View(ctx))
        val r2 = row(ctx)
        r2.cell(panelButton(ctx, t, null, R.drawable.ic_left, repeat = true) { a.arrow(android.view.KeyEvent.KEYCODE_DPAD_LEFT) })
        r2.cell(panelButton(ctx, t, "Selecionar", null, active = a.selecting) { a.toggleSelect(); build() })
        r2.cell(panelButton(ctx, t, null, R.drawable.ic_right, repeat = true) { a.arrow(android.view.KeyEvent.KEYCODE_DPAD_RIGHT) })
        val r3 = row(ctx); r3.cell(View(ctx)); r3.cell(panelButton(ctx, t, null, R.drawable.ic_down, repeat = true) { a.arrow(android.view.KeyEvent.KEYCODE_DPAD_DOWN) }); r3.cell(View(ctx))
        val r4 = row(ctx)
        r4.cell(panelButton(ctx, t, "|◀ Início", null) { a.home() })
        r4.cell(panelButton(ctx, t, "Fim ▶|", null) { a.end() })
        for (r in listOf(r1, r2, r3, r4)) left.addView(r, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val actions = listOf(
            Triple("Selecionar tudo", R.drawable.ic_select_all) { a.selectAll() },
            Triple("Copiar", R.drawable.ic_copy) { a.copy() },
            Triple("Recortar", R.drawable.ic_cut) { a.cut() },
            Triple("Colar", R.drawable.ic_clipboard) { a.paste() },
        )
        for ((name, ic, fn) in actions) {
            val rr = row(ctx); rr.cell(panelButton(ctx, t, name, ic) { fn() }); right.addView(rr, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val last = row(ctx)
        last.cell(panelButton(ctx, t, null, R.drawable.ic_undo) { a.undo() })
        last.cell(panelButton(ctx, t, null, R.drawable.ic_redo) { a.redo() })
        last.cell(panelButton(ctx, t, null, R.drawable.ic_backspace, repeat = true) { a.backspace() })
        right.addView(last, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        body.addView(left, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.1f))
        body.addView(right, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }
}

/** Keyboard modes (normal / one-handed / floating / split), size and quick theme switch. */
@SuppressLint("ViewConstructor")
class ModesPanel(
    ctx: Context, private val t: KbTheme, panelHeight: Int, private val prefs: Prefs,
    private val onChanged: () -> Unit, private val onClose: () -> Unit, private val onResize: () -> Unit,
) : LinearLayout(ctx) {
    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeight)
        setPadding(ctx.dpi(4), ctx.dpi(2), ctx.dpi(4), ctx.dpi(4))
        build()
    }

    private fun build() {
        removeAllViews()
        val ctx = context
        val header = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(iconButton(ctx, R.drawable.ic_back, t.text) { onClose() })
        header.addView(label(ctx, "Modos e tamanho", t.text, 15f, true), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(40)))

        fun set(mode: String) { prefs.handMode = mode; onChanged() }
        val m = prefs.handMode
        val r1 = row(ctx)
        r1.cell(panelButton(ctx, t, "Normal", R.drawable.ic_keyboard, m == "normal") { set("normal") })
        r1.cell(panelButton(ctx, t, "Uma mão ◀", R.drawable.ic_one_hand, m == "left") { set("left") })
        r1.cell(panelButton(ctx, t, "Uma mão ▶", R.drawable.ic_one_hand, m == "right") { set("right") })
        addView(r1, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val r2 = row(ctx)
        r2.cell(panelButton(ctx, t, "Flutuante", R.drawable.ic_float, m == "float") { set("float") })
        val split = prefs.splitMode
        r2.cell(panelButton(ctx, t, when (split) { "on" -> "Dividido: sim"; "off" -> "Dividido: não"; else -> "Dividido: auto" }, R.drawable.ic_split, split == "on") {
            prefs.sp.edit().putString("split_mode", when (split) { "auto" -> "on"; "on" -> "off"; else -> "auto" }).apply(); onChanged()
        })
        addView(r2, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val r3 = row(ctx)
        r3.cell(panelButton(ctx, t, "Altura −", null, repeat = true) { prefs.setHeightScale(prefs.heightScale - 5); onChanged() })
        r3.cell(TextView(ctx).apply { text = "${prefs.heightScale}%"; setTextColor(t.text); gravity = Gravity.CENTER; textSize = 15f }, 0.6f)
        r3.cell(panelButton(ctx, t, "Altura +", null, repeat = true) { prefs.setHeightScale(prefs.heightScale + 5); onChanged() })
        r3.cell(panelButton(ctx, t, "Redimensionar", R.drawable.ic_modes, true) { onResize() }, 1.4f)
        addView(r3, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val r4 = row(ctx)
        val th = prefs.theme
        for ((id, name) in listOf("system" to "Sistema", "light" to "Claro", "dark" to "Escuro", "amoled" to "AMOLED", "glass" to "Vidro")) {
            r4.cell(panelButton(ctx, t, name, null, th == id) { prefs.sp.edit().putString("theme", id).apply(); onChanged() })
        }
        addView(r4, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }
}
