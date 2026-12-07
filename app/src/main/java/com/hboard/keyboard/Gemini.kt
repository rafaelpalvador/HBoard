package com.hboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Minimal client for the Gemini API (generateContent). The user supplies their own API key. */
object GeminiClient {
    private val main = Handler(Looper.getMainLooper())

    fun generate(key: String, model: String, system: String, prompt: String, cb: (Result<String>) -> Unit) {
        Thread {
            val res = runCatching {
                val m = URLEncoder.encode(model, "UTF-8")
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent")
                val conn = url.openConnection() as HttpURLConnection
                try {
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 15000; conn.readTimeout = 60000
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.setRequestProperty("x-goog-api-key", key)
                    val body = JSONObject().apply {
                        put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                        put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                        put("generationConfig", JSONObject().put("temperature", 0.4))
                    }
                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val txt = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                    if (code !in 200..299) {
                        val msg = try { JSONObject(txt).getJSONObject("error").getString("message") } catch (_: Exception) { txt.take(300) }
                        throw RuntimeException(when (code) {
                            400 -> "Pedido inválido ou chave incorreta: $msg"
                            401, 403 -> "Chave de API sem permissão: $msg"
                            404 -> "Modelo \"$model\" não encontrado. Ajuste o modelo nas configurações."
                            429 -> "Limite de uso atingido. Tente novamente em instantes."
                            else -> "Erro $code: $msg"
                        })
                    }
                    val json = JSONObject(txt)
                    val cands = json.optJSONArray("candidates")
                    val parts = if (cands != null && cands.length() > 0) cands.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") else null
                    if (parts == null || parts.length() == 0) throw RuntimeException("Resposta vazia (conteúdo bloqueado?)")
                    buildString { for (i in 0 until parts.length()) append(parts.optJSONObject(i)?.optString("text").orEmpty()) }.trim()
                } finally {
                    conn.disconnect()
                }
            }
            main.post { cb(res) }
        }.start()
    }

    const val SYSTEM = "Você é um assistente de escrita embutido num teclado de celular. " +
        "Responda SOMENTE com o texto final pronto para ser inserido, sem aspas, sem explicações, sem markdown e sem prefácio. " +
        "Preserve o idioma do texto original, a menos que a instrução peça tradução."

    val ACTIONS = listOf(
        "Corrigir" to "Corrija ortografia, acentuação, pontuação e gramática do texto, mantendo o estilo e o sentido.",
        "Melhorar" to "Reescreva o texto deixando-o mais claro, fluido e natural, mantendo o sentido.",
        "Formal" to "Reescreva o texto num tom formal e profissional.",
        "Casual" to "Reescreva o texto num tom casual e amigável.",
        "Resumir" to "Resuma o texto de forma curta e objetiva.",
        "Expandir" to "Desenvolva o texto com mais detalhes, mantendo o tom.",
        "Emojis" to "Reescreva o texto adicionando emojis adequados.",
        "→ Inglês" to "Traduza o texto para o inglês.",
        "→ Português" to "Traduza o texto para o português do Brasil.",
        "→ Espanhol" to "Traduza o texto para o espanhol.",
        "Responder" to "O texto é uma mensagem que recebi. Escreva uma resposta curta e educada para ela.",
    )
}

@SuppressLint("ViewConstructor", "SetTextI18n")
class GeminiPanel(
    ctx: Context,
    private val t: KbTheme,
    panelHeight: Int,
    private val prefs: Prefs,
    private val source: () -> Pair<String, Boolean>,   // text, isSelection
    private val onReplace: (String, Boolean) -> Unit,
    private val onInsert: (String) -> Unit,
    private val onCopy: (String) -> Unit,
    private val onClose: () -> Unit,
    private val onCustomPrompt: () -> Unit,
    private val onOpenSettings: () -> Unit,
) : LinearLayout(ctx) {

    private val body = LinearLayout(ctx).apply { orientation = VERTICAL }
    private var lastInstruction: String? = null
    private var result: String? = null

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, panelHeight)
        val header = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(iconButton(ctx, R.drawable.ic_back, t.text) { onClose() })
        header.addView(iconButton(ctx, R.drawable.ic_sparkle, t.accent, 40, 10) {})
        header.addView(label(ctx, "Gemini", t.text, 16f, true), LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        header.addView(iconButton(ctx, R.drawable.ic_settings, t.text) { onOpenSettings() })
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, ctx.dpi(44)))
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        showHome()
    }

    private fun showHome() {
        body.removeAllViews()
        val ctx = context
        if (prefs.geminiKey.isEmpty()) {
            body.addView(TextView(ctx).apply {
                setTextColor(t.text); textSize = 14f
                text = "Para usar o Gemini, crie uma chave de API gratuita em aistudio.google.com/apikey " +
                    "e cole em Configurações → Gemini (IA).\n\nCom ela você pode corrigir, reescrever, resumir e traduzir textos direto do teclado."
                setPadding(ctx.dpi(16), ctx.dpi(8), ctx.dpi(16), ctx.dpi(8))
            })
            body.addView(chip(ctx, "Abrir configurações", t) { onOpenSettings() }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { setMargins(ctx.dpi(16), ctx.dpi(8), 0, 0) })
            return
        }
        val (src, isSel) = source()
        body.addView(TextView(ctx).apply {
            setTextColor(t.hint); textSize = 12.5f; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            text = if (src.isBlank()) "Escreva algo no campo (ou selecione um trecho) e escolha uma ação. Ou peça qualquer coisa em \"Pedir…\"."
            else (if (isSel) "Texto selecionado: " else "Texto do campo: ") + src.replace('\n', ' ')
            setPadding(ctx.dpi(16), 0, ctx.dpi(16), ctx.dpi(6))
        })
        val scroll = ScrollView(ctx)
        val wrap = FlowLayout(ctx).apply { setPadding(ctx.dpi(10), 0, ctx.dpi(10), ctx.dpi(6)) }
        wrap.addView(chip(ctx, "✨ Pedir…", t) { onCustomPrompt() })
        for ((name, instr) in GeminiClient.ACTIONS) {
            wrap.addView(chip(ctx, name, t) { run(instr) })
        }
        scroll.addView(wrap)
        body.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** Run a free-form request typed by the user. */
    fun runCustom(request: String) {
        if (request.isBlank()) return
        val (src, _) = source()
        val instr = if (src.isBlank()) request else "$request\n\n(Aplique ao texto abaixo, se fizer sentido.)"
        run(instr, allowEmpty = true)
    }

    private fun run(instruction: String, allowEmpty: Boolean = false) {
        val (src, isSel) = source()
        if (src.isBlank() && !allowEmpty) {
            body.removeAllViews(); showHome()
            (body.getChildAt(0) as? TextView)?.text = "Não há texto no campo. Escreva algo primeiro ou use \"Pedir…\"."
            return
        }
        lastInstruction = instruction
        body.removeAllViews()
        val ctx = context
        val row = LinearLayout(ctx).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
        row.addView(ProgressBar(ctx), LayoutParams(ctx.dpi(36), ctx.dpi(36)))
        row.addView(label(ctx, "  Gemini está escrevendo…", t.text, 14f))
        body.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        val prompt = if (src.isBlank()) instruction else "$instruction\n\nTexto:\n$src"
        GeminiClient.generate(prefs.geminiKey, prefs.geminiModel, GeminiClient.SYSTEM, prompt) { r ->
            if (!isAttachedToWindow) return@generate
            r.onSuccess { showResult(it, isSel, src.isBlank()) }.onFailure { showError(it.message ?: "Erro desconhecido") }
        }
    }

    private fun showResult(text: String, isSel: Boolean, noSource: Boolean) {
        result = text
        body.removeAllViews()
        val ctx = context
        val sv = ScrollView(ctx)
        sv.addView(TextView(ctx).apply {
            this.text = text; setTextColor(t.text); textSize = 15f
            setPadding(ctx.dpi(16), ctx.dpi(4), ctx.dpi(16), ctx.dpi(8))
            setTextIsSelectable(false)
        })
        body.addView(sv, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        val hs = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val actions = LinearLayout(ctx).apply { orientation = HORIZONTAL; setPadding(ctx.dpi(8), ctx.dpi(4), ctx.dpi(8), ctx.dpi(6)) }
        fun add(v: View) = actions.addView(v, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { setMargins(ctx.dpi(4), 0, ctx.dpi(4), 0) })
        if (!noSource) add(chip(ctx, if (isSel) "Substituir seleção" else "Substituir texto", t) { onReplace(text, isSel) })
        add(chip(ctx, "Inserir", t) { onInsert(text) })
        add(chip(ctx, "Copiar", t) { onCopy(text) })
        add(chip(ctx, "Tentar de novo", t) { lastInstruction?.let { run(it, true) } })
        add(chip(ctx, "Voltar", t) { showHome() })
        hs.addView(actions)
        body.addView(hs, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun showError(msg: String) {
        body.removeAllViews()
        val ctx = context
        body.addView(TextView(ctx).apply {
            text = "Não foi possível falar com o Gemini.\n$msg"; setTextColor(t.text); textSize = 14f
            setPadding(ctx.dpi(16), ctx.dpi(8), ctx.dpi(16), ctx.dpi(8))
        })
        val row = LinearLayout(ctx).apply { orientation = HORIZONTAL; setPadding(ctx.dpi(12), 0, 0, 0) }
        row.addView(chip(ctx, "Tentar de novo", t) { lastInstruction?.let { run(it, true) } })
        row.addView(View(ctx), LayoutParams(ctx.dpi(8), 1))
        row.addView(chip(ctx, "Voltar", t) { showHome() })
        body.addView(row)
    }
}

/** Simple wrapping layout for chips. */
class FlowLayout(ctx: Context) : ViewGroup(ctx) {
    private val gap = ctx.dpi(8)
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            c.measure(MeasureSpec.makeMeasureSpec(maxW, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            x += c.measuredWidth + gap; rowH = maxOf(rowH, c.measuredHeight)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + rowH + paddingTop + paddingBottom)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
            c.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + c.measuredWidth, paddingTop + y + c.measuredHeight)
            x += c.measuredWidth + gap; rowH = maxOf(rowH, c.measuredHeight)
        }
    }
}
