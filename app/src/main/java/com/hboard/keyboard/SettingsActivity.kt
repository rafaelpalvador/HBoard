package com.hboard.keyboard

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.io.FileOutputStream

/**
 * Android 15+ draws apps edge to edge: keep content clear of the status bar, the navigation bar
 * and the keyboard, and show the screen title ourselves (the theme has no action bar).
 */
private fun Activity.applySystemBarPadding(v: View) {
    if (v is LinearLayout && v.orientation == LinearLayout.VERTICAL) {
        v.addView(TextView(this).apply {
            text = title; textSize = 22f
            setPadding(dpi(16), dpi(14), dpi(16), dpi(10))
        }, 0)
    }
    ViewCompat.setOnApplyWindowInsetsListener(v) { view, insets ->
        val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
        view.setPadding(b.left, b.top, b.right, b.bottom)
        insets
    }
}

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val test = EditText(this).apply {
            hint = "Toque aqui para testar o teclado"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 1; maxLines = 4
        }
        root.addView(test, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dpi(16), dpi(8), dpi(16), dpi(4))
        })
        val frame = FrameLayout(this).apply { id = View.generateViewId() }
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        applySystemBarPadding(root)
        if (savedInstanceState == null) supportFragmentManager.beginTransaction().replace(frame.id, SettingsFragment()).commit()
    }
}

class SettingsFragment : PreferenceFragmentCompat() {
    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) saveBackground(uri)
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.prefs, rootKey)
        val ctx = requireContext()

        click("setup_enable") { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        click("setup_select") { (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker() }
        click("setup_mic") { ActivityCompat.requestPermissions(requireActivity(), arrayOf(Manifest.permission.RECORD_AUDIO), 7) }
        click("toolbar_order") { startActivity(Intent(ctx, ToolbarOrderActivity::class.java)) }
        click("shortcuts") { startActivity(Intent(ctx, ShortcutsActivity::class.java)) }
        click("user_words") { startActivity(Intent(ctx, UserWordsActivity::class.java)) }
        click("bg_image") { pickImage.launch("image/*") }
        click("bg_image_remove") {
            KbTheme.backgroundFile(ctx).delete(); touch(); Toast.makeText(ctx, "Imagem removida", Toast.LENGTH_SHORT).show()
        }
        click("clip_clear") {
            AlertDialog.Builder(ctx).setTitle("Limpar área de transferência?")
                .setMessage("Todos os itens, inclusive os fixados, serão apagados.")
                .setPositiveButton("Limpar") { _, _ -> ClipboardRepo.get(ctx).clearAll() }
                .setNegativeButton("Cancelar", null).show()
        }
        click("reset_learning") {
            AlertDialog.Builder(ctx).setTitle("Apagar aprendizado?")
                .setMessage("Palavras aprendidas, previsões e o ajuste do seu toque serão apagados.")
                .setPositiveButton("Apagar") { _, _ ->
                    UserData(ctx).clearLearning()
                    Prefs(ctx).sp.edit().putLong("user_data_reset", System.currentTimeMillis()).apply()
                }
                .setNegativeButton("Cancelar", null).show()
        }
        click("haptic_test") {
            val h = Haptics(ctx, Prefs(ctx))
            val v = listView
            Toast.makeText(ctx, h.describe(), Toast.LENGTH_SHORT).show()
            val seq = listOf(Haptics.Kind.KEY, Haptics.Kind.KEY, Haptics.Kind.KEY, Haptics.Kind.SPACE, Haptics.Kind.TICK, Haptics.Kind.TICK, Haptics.Kind.TICK, Haptics.Kind.DELETE, Haptics.Kind.ENTER, Haptics.Kind.LONG_PRESS)
            seq.forEachIndexed { i, k -> v.postDelayed({ h.perform(v, k) }, 150L + i * 170L) }
        }
        click("gemini_get_key") { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))) }
        click("gemini_test") {
            val p = Prefs(ctx)
            if (p.geminiKey.isEmpty()) { Toast.makeText(ctx, "Cole sua chave de API primeiro", Toast.LENGTH_SHORT).show(); return@click }
            Toast.makeText(ctx, "Testando…", Toast.LENGTH_SHORT).show()
            GeminiClient.generate(p.geminiKey, p.geminiModel, GeminiClient.SYSTEM, "Responda apenas: OK") { r ->
                if (!isAdded) return@generate
                AlertDialog.Builder(ctx).setTitle(if (r.isSuccess) "Gemini conectado ✓" else "Falha na conexão")
                    .setMessage(r.getOrElse { it.message ?: "Erro" }).setPositiveButton("OK", null).show()
            }
        }

        findPreference<EditTextPreference>("gemini_key")?.apply {
            setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD; it.setSingleLine() }
            summaryProvider = Preference.SummaryProvider<EditTextPreference> { p ->
                val k = p.text.orEmpty()
                if (k.isEmpty()) "Não configurada — crie grátis em aistudio.google.com/apikey" else "Configurada (…${k.takeLast(4)})"
            }
        }
        for (k in listOf("custom_bg", "custom_key", "custom_text")) {
            findPreference<EditTextPreference>(k)?.setOnPreferenceChangeListener { _, v ->
                val ok = try { Color.parseColor(v.toString().trim()); true } catch (_: Exception) { false }
                if (!ok) Toast.makeText(ctx, "Use o formato #RRGGBB", Toast.LENGTH_SHORT).show()
                ok
            }
        }
        findPreference<androidx.preference.MultiSelectListPreference>("languages")?.apply {
            summaryProvider = Preference.SummaryProvider<androidx.preference.MultiSelectListPreference> { p ->
                val v = p.values
                if (v.isEmpty()) "Selecione pelo menos um idioma" else v.sorted().joinToString(", ") { if (it == "pt") "Português" else "English" }
            }
            setOnPreferenceChangeListener { _, v -> (v as? Set<*>)?.isNotEmpty() == true }
        }
    }

    override fun onResume() {
        super.onResume()
        val ctx = requireContext()
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = imm.enabledInputMethodList.any { it.packageName == ctx.packageName }
        val current = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.startsWith(ctx.packageName) == true
        findPreference<Preference>("setup_enable")?.summary = if (enabled) "✓ Ativado" else "Toque para ligar o HBoard na lista de teclados"
        findPreference<Preference>("setup_select")?.summary = if (current) "✓ O HBoard é o teclado atual" else "Toque para escolher o HBoard"
        val mic = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        findPreference<Preference>("setup_mic")?.summary = if (mic) "✓ Permitido" else "Necessário para o ditado por voz"
        findPreference<Preference>("about")?.title = "HBoard " + try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "" }
    }

    private fun click(key: String, fn: () -> Unit) {
        findPreference<Preference>(key)?.setOnPreferenceClickListener { fn(); true }
    }

    private fun touch() = Prefs(requireContext()).sp.edit().putLong("bg_version", System.currentTimeMillis()).apply()

    private fun saveBackground(uri: Uri) {
        val ctx = requireContext()
        Thread {
            val ok = try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
                var s = 1
                while (o.outWidth / (s * 2) >= 1080 && o.outHeight / (s * 2) >= 720) s *= 2
                val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
                if (bmp != null) {
                    FileOutputStream(KbTheme.backgroundFile(ctx)).use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
                    true
                } else false
            } catch (_: Throwable) { false }
            activity?.runOnUiThread {
                touch()
                Toast.makeText(ctx, if (ok) "Imagem de fundo aplicada" else "Não foi possível usar esta imagem", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }
}

/** Asks for the microphone permission when voice typing is used from the keyboard. */
class PermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { finish(); return }
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 1)
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) Toast.makeText(this, "Microfone permitido. Toque no 🎙 de novo.", Toast.LENGTH_LONG).show()
        finish()
    }
}

/** Choose which tools appear in the toolbar and in which order (drag to reorder). */
class ToolbarOrderActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val active = prefs.toolbarOrder.toMutableList()
        val items = (active + Prefs.ALL_TOOLS.filter { it !in active }).toMutableList()
        val enabled = active.toMutableSet()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(TextView(this).apply {
            text = "Arraste ≡ para reordenar. Desmarque para esconder um botão."
            setPadding(dpi(16), dpi(12), dpi(16), dpi(8))
        })
        val rv = RecyclerView(this)
        rv.layoutManager = LinearLayoutManager(this)
        lateinit var touchHelper: ItemTouchHelper
        fun save() { prefs.toolbarOrder = items.filter { it in enabled } }
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = items.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dpi(12), dpi(6), dpi(12), dpi(6))
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(56))
                }
                row.addView(android.widget.CheckBox(parent.context).apply { id = 11 })
                row.addView(android.widget.ImageView(parent.context).apply { id = 12; setPadding(dpi(8), 0, dpi(8), 0) }, LinearLayout.LayoutParams(dpi(40), dpi(24)))
                row.addView(TextView(parent.context).apply { id = 13; textSize = 16f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(TextView(parent.context).apply { id = 14; text = "≡"; textSize = 24f; setPadding(dpi(16), 0, dpi(8), 0) })
                return object : RecyclerView.ViewHolder(row) {}
            }
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
                val tool = items[pos]
                val cb = h.itemView.findViewById<android.widget.CheckBox>(11)
                cb.setOnCheckedChangeListener(null)
                cb.isChecked = tool in enabled
                cb.setOnCheckedChangeListener { _, c -> if (c) enabled += tool else enabled -= tool; save() }
                val tv = h.itemView.findViewById<TextView>(13)
                tv.text = Prefs.TOOL_LABELS[tool]
                h.itemView.findViewById<android.widget.ImageView>(12).apply { setImageResource(Prefs.TOOL_ICONS[tool] ?: 0); setColorFilter(tv.currentTextColor) }
                h.itemView.findViewById<View>(14).setOnTouchListener { _, e ->
                    if (e.action == android.view.MotionEvent.ACTION_DOWN) touchHelper.startDrag(h); false
                }
            }
        }
        rv.adapter = adapter
        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun onMove(r: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                val from = vh.bindingAdapterPosition; val to = target.bindingAdapterPosition
                items.add(to, items.removeAt(from)); adapter.notifyItemMoved(from, to); save(); return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
            override fun isLongPressDragEnabled() = true
        })
        touchHelper.attachToRecyclerView(rv)
        root.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        applySystemBarPadding(root)
    }
}

/** Text shortcuts editor: typing the shortcut shows the expansion as a suggestion. */
class ShortcutsActivity : AppCompatActivity() {
    private lateinit var user: UserData
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        user = UserData(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(TextView(this).apply {
            text = "Ao digitar o atalho, a frase aparece no meio da barra de sugestões. Toque nela para inserir."
            setPadding(dpi(16), dpi(12), dpi(16), dpi(8))
        })
        root.addView(Button(this).apply { text = "+ Adicionar atalho"; setOnClickListener { edit(null) } },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dpi(16), 0, dpi(16), dpi(8)) })
        val sv = android.widget.ScrollView(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sv.addView(list)
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        applySystemBarPadding(root)
        refresh()
    }

    private fun refresh() {
        list.removeAllViews()
        for ((k, v) in user.shortcuts) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dpi(16), dpi(10), dpi(8), dpi(10))
                setOnClickListener { edit(k) }
            }
            row.addView(TextView(this).apply { text = "$k  →  ${v.replace('\n', ' ')}"; textSize = 15f; maxLines = 2 }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(ImageButton(this).apply {
                setImageResource(R.drawable.ic_trash); background = null; setColorFilter(TextView(context).currentTextColor)
                setOnClickListener { user.shortcuts.remove(k); user.saveShortcuts(); notifyIme(); refresh() }
            })
            list.addView(row)
        }
        if (user.shortcuts.isEmpty()) list.addView(TextView(this).apply { text = "Nenhum atalho ainda."; setPadding(dpi(16), dpi(16), dpi(16), dpi(16)) })
    }

    private fun edit(key: String?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(20), dpi(8), dpi(20), 0) }
        val k = EditText(this).apply { hint = "Atalho (ex.: end)"; setText(key ?: ""); setSingleLine() }
        val v = EditText(this).apply { hint = "Frase (ex.: Rua das Flores, 123)"; setText(key?.let { user.shortcuts[it] } ?: ""); minLines = 2 }
        box.addView(k); box.addView(v)
        AlertDialog.Builder(this).setTitle(if (key == null) "Novo atalho" else "Editar atalho").setView(box)
            .setPositiveButton("Salvar") { _, _ ->
                val nk = k.text.toString().trim().lowercase(); val nv = v.text.toString()
                if (nk.isNotEmpty() && nv.isNotEmpty() && !nk.contains(' ')) {
                    if (key != null) user.shortcuts.remove(key)
                    user.shortcuts[nk] = nv; user.saveShortcuts(); notifyIme(); refresh()
                } else Toast.makeText(this, "O atalho deve ser uma palavra só", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun notifyIme() = Prefs(this).sp.edit().putLong("user_data_reset", System.currentTimeMillis()).apply()
}

/** Shows words the keyboard learned; tap the trash to forget one. */
class UserWordsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val user = UserData(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val add = EditText(this).apply { hint = "Adicionar palavra e tocar em Enter"; setSingleLine(); imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE }
        root.addView(add, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dpi(16), dpi(8), dpi(16), dpi(8)) })
        val sv = android.widget.ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sv.addView(list)
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        fun notifyIme() = Prefs(this).sp.edit().putLong("user_data_reset", System.currentTimeMillis()).apply()
        fun refresh() {
            list.removeAllViews()
            val words = user.allUserWords()
            for ((w, c) in words) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(16), dpi(6), dpi(8), dpi(6)) }
                row.addView(TextView(this).apply { text = "$w  ·  usada ${c}x"; textSize = 15f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(ImageButton(this).apply {
                    setImageResource(R.drawable.ic_trash); background = null; setColorFilter(TextView(context).currentTextColor)
                    setOnClickListener { user.removeWord(w); user.saveNow(); notifyIme(); refresh() }
                })
                list.addView(row)
            }
            if (words.isEmpty()) list.addView(TextView(this).apply { text = "O teclado ainda não aprendeu palavras."; setPadding(dpi(16), dpi(16), dpi(16), dpi(16)) })
        }
        add.setOnEditorActionListener { _, _, _ ->
            val w = add.text.toString().trim()
            if (w.isNotEmpty()) { user.addWord(w, 10); user.saveNow(); notifyIme(); add.setText(""); refresh() }
            true
        }
        setContentView(root)
        applySystemBarPadding(root)
        refresh()
    }
}
