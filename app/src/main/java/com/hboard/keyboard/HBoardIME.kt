package com.hboard.keyboard

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import java.io.File
import java.text.BreakIterator

class HBoardIME : InputMethodService(), KeyboardView.Listener, SuggestionStrip.Listener, TextEditActions {

    private enum class Panel { KEYBOARD, EMOJI, CLIPBOARD, GEMINI, TEXTEDIT, MODES }

    private lateinit var prefs: Prefs
    private lateinit var user: UserData
    private lateinit var suggester: Suggester
    private lateinit var swipe: SwipeDecoder
    private lateinit var clips: ClipboardRepo
    private lateinit var haptics: Haptics
    private var resizeOverlay: ResizeOverlay? = null
    private var theme: KbTheme? = null

    // Views
    private var root: FrameLayout? = null
    private var kbContainer: LinearLayout? = null
    private lateinit var kv: KeyboardView
    private lateinit var strip: SuggestionStrip
    private var topBar: FrameLayout? = null
    private var toolbarRow: View? = null
    private var stripRow: View? = null
    private var inputRow: LinearLayout? = null
    private var inputText: TextView? = null
    private var resultsHolder: FrameLayout? = null
    private var content: FrameLayout? = null
    private var panel = Panel.KEYBOARD
    private var geminiPanel: GeminiPanel? = null
    private var viewsDirty = true
    private var navInset = 0

    // Editor state
    private var layoutMode = "alpha"
    private var fieldKind = 0
    private var noSuggestions = false
    private var noLearning = false
    private var isPassword = false
    private var multiLine = false
    private var enterAction = EditorInfo.IME_ACTION_NONE
    private var shiftState = 0
    private var symbolTyped = false

    // Composing word
    private val composing = StringBuilder()
    private val touches = ArrayList<Pt?>()
    private val rawTouches = ArrayList<Pt?>()
    private var composingFromSwipe = false
    private var swipeAlternatives: List<String> = emptyList()
    private var currentSuggestions: List<Suggestion> = emptyList()
    private var slots: List<String> = emptyList()
    private var slotKinds: List<Int> = emptyList()   // 0 normal, 1 literal typed, 2 clip chip, 3 shortcut, 4 inline emoji
    private var weightsPrefix: String? = null
    private var weightsCache: Map<Char, Float>? = null

    // Background suggestion worker + cache (keeps 120 FPS on UI thread)
    private val suggestExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val suggestGen = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var cachedCandKey: String? = null
    @Volatile private var cachedCands: List<Suggestion> = emptyList()

    private class AutoCorrection(val typed: String, val corrected: String, val sep: String)
    private class CommittedWord(val prev2: String?, val word: String, val sep: String)
    private var lastAutoCorrection: AutoCorrection? = null
    private var lastCommitted: CommittedWord? = null
    private var rejectedWord: String? = null
    private var lastSpaceTime = 0L
    private var autoSpaceInserted = false
    private var lastOwnEdit = 0L
    private var selStart = 0
    private var selEnd = 0
    private var deleteAnchor = -1
    private var editSelecting = false

    // Internal input (search fields inside the keyboard)
    private class InternalInput(val hint: String, val onChange: (String) -> Unit, val onSubmit: (String) -> Unit, val results: View?, val returnTo: Panel) {
        val text = StringBuilder()
    }
    private var internal: InternalInput? = null

    // Voice
    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "languages") { suggester.loadAsync(prefs.languages) {}; return@OnSharedPreferenceChangeListener }
        if (key == "user_data_reset") { user.reload(); return@OnSharedPreferenceChangeListener }
        if (key == "float_x" || key == "float_y" || key == "primary_language") return@OnSharedPreferenceChangeListener
        viewsDirty = true
    }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).let { clips.onSystemClip(it, isPassword) }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        user = UserData(this)
        suggester = Suggester(this, user)
        swipe = SwipeDecoder(suggester, user)
        clips = ClipboardRepo.get(this)
        haptics = Haptics(this, prefs)
        suggester.loadAsync(prefs.languages) { root?.post { updateSuggestions() } }
        Thread { EmojiData.load(this) }.start()
        prefs.sp.registerOnSharedPreferenceChangeListener(prefListener)
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).addPrimaryClipChangedListener(clipListener)
    }

    override fun onDestroy() {
        prefs.sp.unregisterOnSharedPreferenceChangeListener(prefListener)
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).removePrimaryClipChangedListener(clipListener)
        suggestExecutor.shutdownNow()
        user.saveNow()
        recognizer?.destroy()
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode() = false

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        viewsDirty = true
    }

    // =====================================================================
    // Views
    // =====================================================================
    override fun onCreateInputView(): View {
        viewsDirty = false
        return buildViews()
    }

    private fun isFloating() = prefs.handMode == "float"

    @SuppressLint("ClickableViewAccessibility")
    /** Liquid Glass: ask the system to blur the app behind the keyboard window (Android 12+). */
    private fun applyWindowGlass(t: KbTheme) {
        val w = window?.window ?: return
        try {
            if (t.glass) w.setFormat(PixelFormat.TRANSLUCENT)
            if (Build.VERSION.SDK_INT >= 31) w.setBackgroundBlurRadius(if (t.glass && t.glassBlur) dpi(prefs.glassBlur) else 0)
        } catch (_: Throwable) {}
    }

    private fun buildViews(): View {
        val t = KbTheme.from(this, prefs); theme = t
        applyWindowGlass(t)
        kv = KeyboardView(this, prefs).also { it.listener = this; it.theme = t; it.haptics = haptics }
        strip = SuggestionStrip(this).also { it.listener = this; it.theme = t }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false; clipToPadding = false
            background = BgDrawable(t)
        }
        kbContainer = container
        resultsHolder = FrameLayout(this).apply { visibility = View.GONE }
        container.addView(resultsHolder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Top bar: toolbar / suggestions / internal input
        val top = FrameLayout(this).apply { clipChildren = false }
        topBar = top
        toolbarRow = buildToolbar(t)
        val sRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sRow.addView(iconButton(this, R.drawable.ic_apps, t.text, 44, 12) { showToolbarNow() })
        sRow.addView(strip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        stripRow = sRow
        val iRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        iRow.addView(iconButton(this, R.drawable.ic_back, t.text, 44, 11) { endInternalInput() })
        val itext = TextView(this).apply {
            textSize = 15f; setTextColor(t.text); maxLines = 1; gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(12), 0, dpi(12), 0)
            background = roundRect(if (android.graphics.Color.alpha(t.key) < 60) t.keySpecial else t.key, dp(18f))
        }
        inputText = itext
        iRow.addView(itext, LinearLayout.LayoutParams(0, dpi(36), 1f))
        iRow.addView(iconButton(this, R.drawable.ic_close, t.text, 44, 12) { internal?.let { it.text.setLength(0); refreshInternal() } })
        inputRow = iRow
        top.addView(toolbarRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        top.addView(sRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        top.addView(iRow, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        container.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, toolbarH()))

        val c = FrameLayout(this).apply { clipChildren = false }
        content = c
        container.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        applyLayoutMode()
        kv.spaceLabel = spaceLabel()
        c.addView(kv)

        val r = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        root = r
        val mode = prefs.handMode
        val screenW = resources.displayMetrics.widthPixels
        when (mode) {
            "left", "right" -> {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; background = BgDrawable(t) }
                val side = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                }
                side.addView(iconButton(this, if (mode == "left") R.drawable.ic_right else R.drawable.ic_left, t.text, 48, 12) {
                    prefs.handMode = if (mode == "left") "right" else "left"; rebuild()
                })
                side.addView(iconButton(this, R.drawable.ic_modes, t.text, 48, 13) { prefs.handMode = "normal"; rebuild() })
                container.background = null
                val kbW = (screenW * 0.82f).toInt()
                if (mode == "left") {
                    row.addView(container, LinearLayout.LayoutParams(kbW, ViewGroup.LayoutParams.WRAP_CONTENT))
                    row.addView(side, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
                } else {
                    row.addView(side, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
                    row.addView(container, LinearLayout.LayoutParams(kbW, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                r.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
                applyNavInsets(row)
            }
            "float" -> {
                val kbW = (screenW * 0.8f).toInt()
                val wrap = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; clipChildren = false
                    background = roundRect(t.background, dp(16f)).also { }
                    elevation = dp(8f)
                    clipToOutline = true
                }
                container.background = BgDrawable(t)
                wrap.addView(container, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                val handle = FrameLayout(this).apply { background = BgDrawable(t) }
                val handleIcon = iconButton(this, R.drawable.ic_drag, t.hint, 36, 8) {}
                handle.addView(handleIcon, FrameLayout.LayoutParams(dpi(48), dpi(22), Gravity.CENTER))
                val closeFloat = iconButton(this, R.drawable.ic_modes, t.hint, 28, 6) { prefs.handMode = "normal"; rebuild() }
                handle.addView(closeFloat, FrameLayout.LayoutParams(dpi(28), dpi(22), Gravity.END or Gravity.CENTER_VERTICAL))
                wrap.addView(handle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpi(22)))
                val screenH = resources.displayMetrics.heightPixels
                val areaH = (screenH * 0.72f).toInt()
                r.addView(wrap, FrameLayout.LayoutParams(kbW, ViewGroup.LayoutParams.WRAP_CONTENT))
                r.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, areaH)
                r.minimumHeight = areaH
                r.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionFloating(wrap) }
                var lastX = 0f; var lastY = 0f
                val drag = View.OnTouchListener { _, e ->
                    when (e.action) {
                        MotionEvent.ACTION_DOWN -> { lastX = e.rawX; lastY = e.rawY }
                        MotionEvent.ACTION_MOVE -> {
                            val maxX = (r.width - wrap.width).coerceAtLeast(1); val maxY = (r.height - wrap.height).coerceAtLeast(1)
                            val nx = (wrap.x + e.rawX - lastX).coerceIn(0f, maxX.toFloat())
                            val ny = (wrap.y + e.rawY - lastY).coerceIn(0f, maxY.toFloat())
                            wrap.x = nx; wrap.y = ny; lastX = e.rawX; lastY = e.rawY
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            val maxX = (r.width - wrap.width).coerceAtLeast(1); val maxY = (r.height - wrap.height).coerceAtLeast(1)
                            prefs.floatX = wrap.x / maxX; prefs.floatY = wrap.y / maxY
                            root?.requestLayout()
                        }
                    }
                    true
                }
                handle.setOnTouchListener(drag); handleIcon.setOnTouchListener(drag)
                floatingView = wrap
            }
            else -> {
                r.addView(container, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
                container.setPadding(dpi(prefs.sideLeft), 0, dpi(prefs.sideRight), 0)
                applyNavInsets(container)
            }
        }
        if (mode != "float") floatingView = null
        resizeOverlay = null
        panel = Panel.KEYBOARD
        internal = null
        refreshTopBar()
        return r
    }

    private var floatingView: View? = null

    private fun positionFloating(wrap: View) {
        val r = root ?: return
        val maxX = (r.width - wrap.width).coerceAtLeast(0); val maxY = (r.height - wrap.height).coerceAtLeast(0)
        wrap.x = prefs.floatX.coerceIn(0f, 1f) * maxX
        wrap.y = prefs.floatY.coerceIn(0f, 1f) * maxY
    }

    private var navTarget: View? = null

    /**
     * Keep the keys clear of the system's bottom bar (gesture pill, or the ⌄ / 🌐 buttons Android
     * draws under keyboards). On Android 15+ the keyboard window reaches the screen edge, and some
     * phones (e.g. Samsung) don't report that bar in the insets, so we also check the geometry.
     */
    private fun applyNavInsets(v: View) {
        navTarget = v
        ViewCompat.setOnApplyWindowInsetsListener(v) { _, insets -> updateBottomInset(insets); insets }
        v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> v.post { updateBottomInset(null) } }
    }

    private fun systemBarHeightPx(): Int {
        val r = resources
        for (name in listOf("navigation_bar_frame_height", "navigation_bar_height")) {
            val id = r.getIdentifier(name, "dimen", "android")
            if (id != 0) { val h = r.getDimensionPixelSize(id); if (h > 0) return h }
        }
        return dpi(48)
    }

    private fun updateBottomInset(given: WindowInsetsCompat?) {
        val v = navTarget ?: return
        val ins = given ?: window?.window?.decorView?.rootWindowInsets?.let { WindowInsetsCompat.toWindowInsetsCompat(it) }
        var nb = ins?.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.tappableElement())?.bottom ?: 0
        if (nb == 0 && Build.VERSION.SDK_INT >= 30 && v.height > 0) {
            val loc = IntArray(2); v.getLocationOnScreen(loc)
            val screenH = (getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).currentWindowMetrics.bounds.height()
            // Our window reaches the bottom edge but nobody told us about the bar there.
            if (loc[1] + v.height >= screenH - 2) nb = systemBarHeightPx()
        }
        navInset = nb
        if (v.paddingBottom != nb) v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, nb)
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val fv = floatingView ?: return
        val r = root ?: return
        if (!r.isShown) return
        val loc = IntArray(2); r.getLocationInWindow(loc)
        val bottom = loc[1] + r.height
        outInsets.contentTopInsets = bottom
        outInsets.visibleTopInsets = bottom
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
        val x = loc[0] + fv.x.toInt(); val y = loc[1] + fv.y.toInt()
        outInsets.touchableRegion.set(x, y, x + fv.width, y + fv.height)
    }

    private fun rebuild() {
        finishComposingPlain()
        setInputView(buildViews())
        viewsDirty = false
        currentInputEditorInfo?.let { configureForEditor(it) }
        updateShiftFromEditor()
        updateSuggestions()
    }

    /** Gboard proportions (fraction of the screen's short side): bar 12.2%, icons 4.2%, mic circle 7.7%. */
    private val screenW: Int get() = resources.displayMetrics.let { minOf(it.widthPixels, it.heightPixels) }
    private fun toolbarH() = (screenW * 0.122f).toInt()

    private fun buildToolbar(t: KbTheme): View {
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val barH = toolbarH()
        val iconBox = (screenW * 0.05f).toInt()
        val pad = ((barH - iconBox) / 2).coerceAtLeast(0)
        for (tool in prefs.toolbarOrder) {
            val ic = Prefs.TOOL_ICONS[tool] ?: continue
            val b = iconButton(this, ic, if (tool == "gemini") t.accent else t.text, 46, 11) { v -> haptics.perform(v, Haptics.Kind.FUNCTION); onTool(tool) }
            if (tool == "voice") {
                // Microphone in a filled circle, like Gboard.
                voiceButton = b
                val d = (screenW * 0.077f).toInt()
                b.background = roundRect(t.key.let { if (android.graphics.Color.alpha(it) < 80) t.keySpecial else it }, d / 2f)
                val p2 = (d - iconBox) / 2
                b.setPadding(p2, p2, p2, p2)
                val holder = FrameLayout(this)
                holder.addView(b, FrameLayout.LayoutParams(d, d, Gravity.CENTER))
                row.addView(holder, LinearLayout.LayoutParams(0, barH, 1f))
                continue
            }
            b.setPadding(pad, pad, pad, pad)
            row.addView(b, LinearLayout.LayoutParams(0, barH, 1f))
        }
        hs.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Give each tool a fair share of the width but never narrower than the bar height.
        row.post { val minW = barH * row.childCount; if (row.width < minW) row.layoutParams = FrameLayout.LayoutParams(minW, ViewGroup.LayoutParams.MATCH_PARENT) }
        return hs
    }
    private var voiceButton: View? = null

    private fun onTool(tool: String) {
        when (tool) {
            "clipboard" -> showPanel(Panel.CLIPBOARD)
            "emoji" -> showPanel(Panel.EMOJI)
            "gemini" -> showPanel(Panel.GEMINI)
            "voice" -> toggleVoice()
            "textedit" -> showPanel(Panel.TEXTEDIT)
            "modes" -> showPanel(Panel.MODES)
            "settings" -> openSettings()
        }
    }

    private fun openSettings() {
        val i = Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    private fun panelHeight() = kv.keyboardHeightPx().let { if (layoutMode != "alpha") kvHeightFor("alpha") else it }
    private fun kvHeightFor(mode: String): Int {
        val probe = KeyboardView(this, prefs); probe.layout = Layouts.build(prefs, mode, fieldKind)
        return probe.keyboardHeightPx()
    }

    private fun showPanel(p: Panel) {
        val c = content ?: return
        val t = theme ?: return
        finishComposingPlain()
        stopVoice()
        internal = null
        resultsHolder?.removeAllViews(); resultsHolder?.visibility = View.GONE
        panel = p
        c.removeAllViews()
        geminiPanel = null
        val h = panelHeight() + if (p == Panel.KEYBOARD) 0 else toolbarH()
        when (p) {
            Panel.KEYBOARD -> { setLayout(if (layoutMode == "numpad" || layoutMode == "phone") layoutMode else "alpha"); c.addView(kv) }
            Panel.EMOJI -> c.addView(EmojiPanel(this, t, h, onEmoji = { commitEmoji(it) }, onDelete = { onFunction(Codes.DELETE) },
                onAbc = { showPanel(Panel.KEYBOARD) }, onSearch = { startEmojiSearch() }))
            Panel.CLIPBOARD -> c.addView(ClipboardPanel(this, t, h, clips, onPaste = { pasteClips(it) }, onClose = { showPanel(Panel.KEYBOARD) },
                onSearch = { startClipSearch() }, onOpenSettings = { openSettings() }))
            Panel.GEMINI -> c.addView(GeminiPanel(this, t, h, prefs, source = { geminiSource() },
                onReplace = { s, sel -> replaceText(s, sel); showPanel(Panel.KEYBOARD) },
                onInsert = { s -> finishComposingPlain(); currentInputConnection?.commitText(s, 1); showPanel(Panel.KEYBOARD) },
                onCopy = { s ->
                    clips.addText(s)
                    clips.ignoreNext = s
                    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("HBoard", s))
                },
                onClose = { showPanel(Panel.KEYBOARD) }, onCustomPrompt = { startGeminiPrompt() }, onOpenSettings = { openSettings() }).also { geminiPanel = it })
            Panel.TEXTEDIT -> { editSelecting = false; c.addView(TextEditPanel(this, t, h, this) { showPanel(Panel.KEYBOARD) }) }
            Panel.MODES -> c.addView(ModesPanel(this, t, h, prefs, onChanged = { rebuild(); showPanel(Panel.MODES) }, onClose = { showPanel(Panel.KEYBOARD) },
                onResize = { startResize() }))
        }
        refreshTopBar()
    }

    /** Interactive resize: an overlay with draggable edges on top of the live keyboard. */
    private fun startResize() {
        if (prefs.handMode != "normal") { prefs.handMode = "normal"; rebuild() }
        showPanel(Panel.KEYBOARD)
        val r = root ?: return
        val c = kbContainer ?: return
        val t = theme ?: return
        val ov = ResizeOverlay(this, t, prefs, haptics,
            pxPerPercent = { ((kv.keyboardHeightPx() - dp(6f) - prefs.bottomPadding * dp(1f)) / prefs.heightScale).coerceAtLeast(0.5f) },
            onChange = {
                c.setPadding(dpi(prefs.sideLeft), 0, dpi(prefs.sideRight), c.paddingBottom)
                kv.requestLayout()
            },
            onDone = { endResize() })
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, c.height.coerceAtLeast(1), Gravity.BOTTOM)
        r.addView(ov, lp)
        resizeOverlay = ov
        c.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, tp: Int, rt: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                val o = resizeOverlay ?: run { v.removeOnLayoutChangeListener(this); return }
                val want = v.height - v.paddingBottom
                if (o.layoutParams.height != want) { o.layoutParams = (o.layoutParams as FrameLayout.LayoutParams).also { it.height = want; it.bottomMargin = v.paddingBottom }; o.requestLayout() }
                o.invalidate()
            }
        })
        c.requestLayout()
    }

    private fun endResize() {
        resizeOverlay?.let { root?.removeView(it) }
        resizeOverlay = null
        viewsDirty = false
    }

    private fun refreshTopBar() {
        val inInternal = internal != null
        inputRow?.visibility = if (inInternal) View.VISIBLE else View.GONE
        if (inInternal) { toolbarRow?.visibility = View.GONE; stripRow?.visibility = View.GONE; return }
        val showStrip = panel == Panel.KEYBOARD && strip.hasContent
        stripRow?.visibility = if (showStrip) View.VISIBLE else View.GONE
        toolbarRow?.visibility = if (showStrip) View.GONE else View.VISIBLE
        topBar?.visibility = if (panel == Panel.KEYBOARD) View.VISIBLE else View.GONE
    }

    private fun showToolbarNow() {
        stripRow?.visibility = View.GONE; toolbarRow?.visibility = View.VISIBLE
    }

    // =====================================================================
    // Editor lifecycle
    // =====================================================================
    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (viewsDirty || root == null) { setInputView(buildViews()); viewsDirty = false }
        theme?.let { if (it.isDark != KbTheme.from(this, prefs).isDark && prefs.theme == "system") { setInputView(buildViews()) } }
        if (!restarting) { composing.setLength(0); touches.clear(); rawTouches.clear(); composingFromSwipe = false; lastAutoCorrection = null; lastCommitted = null; rejectedWord = null; cachedCandKey = null }
        selStart = info.initialSelStart; selEnd = info.initialSelEnd
        configureForEditor(info)
        suggester.primaryLang = prefs.primaryLanguage
        if (panel != Panel.KEYBOARD) showPanel(Panel.KEYBOARD)
        updateShiftFromEditor()
        kv.spaceLabel = spaceLabel()
        updateSuggestions()
        maybeShowClipChip()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        stopVoice()
        finishComposingPlain()
        kv.cancelAll()
        internal = null
        user.saveAsync()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        composing.setLength(0); touches.clear(); rawTouches.clear(); lastCommitted = null; cachedCandKey = null
    }

    private fun configureForEditor(info: EditorInfo) {
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        val flags = info.inputType and InputType.TYPE_MASK_FLAGS
        isPassword = cls == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) ||
            cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        fieldKind = when {
            cls == InputType.TYPE_CLASS_TEXT && (variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS || variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS) -> 1
            cls == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_URI -> 2
            else -> 0
        }
        noSuggestions = isPassword || cls != InputType.TYPE_CLASS_TEXT || fieldKind != 0 ||
            (flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0 && flags and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT == 0 && variation == InputType.TYPE_TEXT_VARIATION_FILTER) ||
            variation == InputType.TYPE_TEXT_VARIATION_FILTER
        noLearning = isPassword || (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        multiLine = flags and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
        enterAction = info.imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        val mode = when (cls) {
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_DATETIME -> "numpad"
            InputType.TYPE_CLASS_PHONE -> "phone"
            else -> "alpha"
        }
        val hasExplicitAction = !noEnterAction && (
            (enterAction != EditorInfo.IME_ACTION_NONE && enterAction != EditorInfo.IME_ACTION_UNSPECIFIED) ||
            (info.actionLabel != null && info.actionId != 0)
        )
        kv.gestureEnabled = !isPassword && fieldKind == 0
        kv.enterLabel = null
        kv.enterIcon = if (!hasExplicitAction) R.drawable.ic_enter else when (enterAction) {
            EditorInfo.IME_ACTION_SEARCH -> R.drawable.ic_search
            EditorInfo.IME_ACTION_SEND -> R.drawable.ic_send
            EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT -> R.drawable.ic_right
            EditorInfo.IME_ACTION_PREVIOUS -> R.drawable.ic_left
            EditorInfo.IME_ACTION_DONE -> R.drawable.ic_check
            else -> {
                val lbl = info.actionLabel?.toString()?.trim()
                if (!lbl.isNullOrEmpty() && lbl.length <= 8) kv.enterLabel = lbl
                R.drawable.ic_enter
            }
        }
        setLayout(mode)
    }

    private fun setLayout(mode: String) {
        layoutMode = mode
        val split = when (prefs.splitMode) {
            "on" -> true
            "off" -> false
            else -> resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE || resources.configuration.smallestScreenWidthDp >= 600
        }
        kv.splitActive = split && prefs.handMode == "normal"
        kv.layout = Layouts.build(prefs, mode, fieldKind)
        kv.shiftState = if (mode == "alpha") shiftState else 0
        weightsPrefix = null
    }

    private fun applyLayoutMode() { setLayout(layoutMode) }

    private fun spaceLabel(): String {
        val langs = prefs.languages
        val names = mapOf("pt" to "Português", "en" to "English")
        return if (langs.size == 1) names[langs.first()] ?: "" else {
            val p = prefs.primaryLanguage
            (listOf(p) + langs.filter { it != p }).joinToString(" · ") { it.uppercase() }
        }
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selStart = newSelStart; selEnd = newSelEnd
        val ownEdit = SystemClock.uptimeMillis() - lastOwnEdit < 250
        if (composing.isNotEmpty() && (candidatesStart == -1 || newSelStart != candidatesEnd || newSelEnd != candidatesEnd) && !ownEdit) {
            // The user moved the cursor away from the word being composed.
            composing.setLength(0); touches.clear(); rawTouches.clear(); composingFromSwipe = false; cachedCandKey = null
            currentInputConnection?.finishComposingText()
            lastAutoCorrection = null; lastCommitted = null
        }
        if (!ownEdit) {
            lastAutoCorrection = null; lastCommitted = null; autoSpaceInserted = false
            if (composing.isEmpty() && newSelStart == newSelEnd && panel == Panel.KEYBOARD && internal == null) tryRecompose()
            updateShiftFromEditor()
            updateSuggestions()
        }
    }

    private fun markOwnEdit() { lastOwnEdit = SystemClock.uptimeMillis() }

    /** Resume editing the word just before the cursor (like Gboard when you tap at the end of a word). */
    private fun tryRecompose() {
        if (!prefs.showSuggestions || noSuggestions || layoutMode != "alpha") return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(48, 0)?.toString() ?: return
        val after = ic.getTextAfterCursor(1, 0)?.toString() ?: ""
        if (after.isNotEmpty() && Chars.isWordChar(after[0])) return
        var i = before.length
        while (i > 0 && Chars.isWordChar(before[i - 1])) i--
        val word = before.substring(i)
        if (word.isEmpty() || word.length > 30) return
        markOwnEdit()
        if (ic.setComposingRegion(selStart - word.length, selStart)) {
            composing.append(word); repeat(word.length) { touches.add(null); rawTouches.add(null) }
        }
    }

    /** Like [tryRecompose] but position-independent: re-inserts the word before the cursor as composing text. */
    private fun recomposeBeforeCursor() {
        if (!prefs.showSuggestions || noSuggestions || layoutMode != "alpha") return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(48, 0)?.toString() ?: return
        val after = ic.getTextAfterCursor(1, 0)?.toString() ?: ""
        if (after.isNotEmpty() && Chars.isWordChar(after[0])) return
        var i = before.length
        while (i > 0 && Chars.isWordChar(before[i - 1])) i--
        val word = before.substring(i)
        if (word.isEmpty() || word.length > 30 || i == 0 && before.length == 48) return
        markOwnEdit()
        ic.beginBatchEdit()
        ic.deleteSurroundingText(word.length, 0)
        ic.setComposingText(word, 1)
        ic.endBatchEdit()
        composing.append(word); repeat(word.length) { touches.add(null); rawTouches.add(null) }
    }

    private fun updateShiftFromEditor() {
        if (shiftState == 2) { kv.shiftState = 2; return }
        val info = currentInputEditorInfo
        val ic = currentInputConnection
        shiftState = if (prefs.autoCaps && info != null && ic != null && layoutMode == "alpha" && composing.isEmpty() && info.inputType != InputType.TYPE_NULL &&
            ic.getCursorCapsMode(info.inputType) != 0) 1 else 0
        kv.shiftState = if (layoutMode == "alpha") shiftState else 0
    }

    // =====================================================================
    // KeyboardView.Listener
    // =====================================================================
    override fun onKeyDownFeedback(key: Key) {
        if (prefs.sound) {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val fx = when (key.code) {
                Codes.DELETE -> AudioManager.FX_KEYPRESS_DELETE
                Codes.ENTER -> AudioManager.FX_KEYPRESS_RETURN
                Codes.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
                else -> AudioManager.FX_KEYPRESS_STANDARD
            }
            am.playSoundEffect(fx, prefs.soundVolume / 100f)
        }
    }

    override fun currentCharWeights(): Map<Char, Float>? {
        if (!suggester.ready || layoutMode != "alpha" || noSuggestions || internal != null || composingFromSwipe) return null
        val prefix = composing.toString().lowercase()
        val (p1, p2) = if (prefix.length <= 2) previousWords() else (null to null)
        val cacheKey = "$prefix|${p1.orEmpty()}|${p2.orEmpty()}"
        if (cacheKey == weightsPrefix) return weightsCache
        weightsPrefix = cacheKey
        weightsCache = suggester.nextCharWeights(prefix, p1, p2)
        return weightsCache
    }

    override fun onTouchSample(c: Char, dx: Float, dy: Float) { if (prefs.touchLearning && !noLearning) user.recordTouch(c, dx, dy) }
    override fun touchBias(c: Char): FloatArray? = user.touchBias[c]

    override fun onShiftReleased(usedAsChord: Boolean) {
        if (usedAsChord && shiftState == 1) {
            shiftState = 0
            kv.shiftState = 0
        }
    }

    override fun onKeyText(text: String, key: Key?, touch: Pt?, rawTouch: Pt?) {
        internal?.let { inp ->
            inp.text.append(if (shiftState > 0) text.uppercase() else text)
            if (shiftState == 1 && !kv.shiftHeld) { shiftState = 0; kv.shiftState = 0 }
            refreshInternal(); return
        }
        val ic = currentInputConnection ?: return
        clipChip = null
        val ch = text.singleOrNull()
        val isLetter = text.isNotEmpty() && text.all { Character.isLetter(it) }
        val wordJoiner = ch == '\'' || ch == '’' || (ch == '-' && composing.isNotEmpty())
        if (isLetter || (wordJoiner && composing.isNotEmpty())) {
            if (composingFromSwipe) { commitComposing(false, " ") }
            val out = when { shiftState > 0 && isLetter -> text.uppercase(); else -> text }
            if (composing.isEmpty()) { lastAutoCorrection = null; autoSpaceInserted = false }
            if (composing.isEmpty() && noSuggestions) {
                markOwnEdit(); ic.commitText(out, 1)
            } else {
                composing.append(out)
                for (i in out.indices) {
                    touches.add(if (key != null && out.length == 1) touch else null)
                    rawTouches.add(if (key != null && out.length == 1) rawTouch else null)
                }
                markOwnEdit(); ic.setComposingText(composing, 1)
            }
            if (shiftState == 1 && !kv.shiftHeld) { shiftState = 0; kv.shiftState = 0 }
            updateSuggestions()
            return
        }
        // Digits, punctuation, symbols, emoji
        val isDigit = text.all { it.isDigit() }
        val punct = ch != null && ch in ".,!?;:)]}…"
        var punctAuto: AutoCorrection? = null
        if (composing.isNotEmpty()) {
            commitComposing(autocorrect = punct, sep = "")
            if (punct) punctAuto = lastAutoCorrection
        }
        if (punct && autoSpaceInserted && prefs.autoSpacePunct) {
            val before = ic.getTextBeforeCursor(1, 0)
            if (before == " ") { markOwnEdit(); ic.deleteSurroundingText(1, 0) }
        }
        autoSpaceInserted = false
        markOwnEdit(); ic.commitText(text, 1)
        if (!isDigit && layoutMode.startsWith("symbols")) symbolTyped = true
        lastAutoCorrection = punctAuto?.let { AutoCorrection(it.typed, it.corrected, text) }
        if (ch != null && ch in ".!?\n") lastCommitted = null
        if (shiftState == 1 && !kv.shiftHeld) shiftState = 0
        updateShiftFromEditor()
        updateSuggestions()
    }

    override fun onFunction(code: Int) {
        if (internal != null) { onInternalFunction(code); return }
        when (code) {
            Codes.SHIFT -> {
                if (layoutMode != "alpha") return
                shiftState = if (shiftState == 0) 1 else 0
                kv.shiftState = shiftState
            }
            Codes.DELETE -> handleDelete(false)
            Codes.DELETE * 100 -> handleDelete(true)
            Codes.SPACE -> handleSpace()
            Codes.ENTER -> handleEnter()
            Codes.SYMBOLS -> { setLayout("symbols"); symbolTyped = false }
            Codes.SYMBOLS2 -> setLayout("symbols2")
            Codes.ALPHA -> { setLayout("alpha"); updateShiftFromEditor() }
            Codes.EMOJI -> showPanel(Panel.EMOJI)
            Codes.GLOBE -> {
                val langs = prefs.languages.toList().sorted()
                if (langs.size > 1) {
                    val next = langs[(langs.indexOf(prefs.primaryLanguage) + 1) % langs.size]
                    prefs.sp.edit().putString("primary_language", next).apply()
                    suggester.primaryLang = next
                    viewsDirty = false
                    kv.spaceLabel = spaceLabel()
                    strip.showMessage(if (next == "pt") "Português (Brasil)" else "English"); refreshTopBar()
                    root?.postDelayed({ updateSuggestions() }, 900)
                } else switchToNextInputMethod(false)
            }
        }
    }

    override fun onLongPressFunction(code: Int): Boolean {
        when (code) {
            Codes.SHIFT -> { if (layoutMode == "alpha") { shiftState = 2; kv.shiftState = 2 }; return true }
            Codes.SPACE, Codes.GLOBE -> {
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
                return true
            }
            Codes.EMOJI -> { showPanel(Panel.CLIPBOARD); return true }
            Codes.SYMBOLS -> { showPanel(Panel.TEXTEDIT); return true }
            Codes.ENTER -> { if (composing.isNotEmpty()) commitComposing(false, ""); markOwnEdit(); currentInputConnection?.commitText("\n", 1); return true }
        }
        return false
    }

    override fun onCursorMove(steps: Int) {
        val ic = currentInputConnection ?: return
        if (composing.isNotEmpty()) finishComposingPlain()
        if (selStart != selEnd) { ic.setSelection(if (steps < 0) selStart else selEnd, if (steps < 0) selStart else selEnd); return }
        var target = selStart + steps
        if (steps > 0) {
            val after = ic.getTextAfterCursor(steps, 0)?.length ?: 0
            target = selStart + after
        }
        target = target.coerceAtLeast(0)
        markOwnEdit()
        ic.setSelection(target, target)
        selStart = target; selEnd = target
        lastCommitted = null
        updateSuggestions()
    }

    private var deleteText = ""

    override fun onDeleteSwipe(words: Int, commit: Boolean) {
        val ic = currentInputConnection ?: return
        if (deleteAnchor < 0) {
            finishComposingPlain()
            deleteAnchor = selEnd
            deleteText = ic.getTextBeforeCursor(500, 0)?.toString() ?: ""
        }
        val anchor = deleteAnchor
        markOwnEdit()
        if (commit) {
            deleteAnchor = -1
            if (words > 0 && selStart != selEnd) ic.commitText("", 1) else ic.setSelection(anchor, anchor)
            lastAutoCorrection = null; lastCommitted = null
            updateShiftFromEditor(); updateSuggestions(); return
        }
        if (words == 0) { ic.setSelection(anchor, anchor); return }
        val text = deleteText
        var i = text.length; var n = 0
        while (n < words && i > 0) {
            while (i > 0 && text[i - 1].isWhitespace()) i--
            if (i > 0 && Chars.isWordChar(text[i - 1])) { while (i > 0 && Chars.isWordChar(text[i - 1])) i-- } else if (i > 0) i--
            n++
        }
        ic.setSelection((anchor - (text.length - i)).coerceAtLeast(0), anchor)
    }

    override fun onGestureStart() {
        // Do not commit composing text prematurely; wait until onGesture confirms a valid swipe.
    }

    override fun onGesture(points: List<Pt>) {
        val ic = currentInputConnection ?: return
        clipChip = null
        val prev = previousWords()
        val res = swipe.decode(points, kv.letterGeometry(), prev.first, prev.second)
        if (res.isEmpty()) return
        if (composing.isNotEmpty()) commitComposing(!composingFromSwipe, "")
        val before = ic.getTextBeforeCursor(1, 0)?.toString() ?: ""
        markOwnEdit()
        if (before.isNotEmpty() && !before[0].isWhitespace() && before[0] !in "([{\"'¿¡/@#") ic.commitText(" ", 1)
        val words = res.map { applyCase(it.word, if (shiftState == 2) "AA" else if (shiftState == 1) "Aa" else "a") }
        composing.setLength(0); touches.clear(); rawTouches.clear()
        composing.append(words[0]); repeat(words[0].length) { touches.add(null); rawTouches.add(null) }
        composingFromSwipe = true
        swipeAlternatives = words
        ic.setComposingText(composing, 1)
        if (shiftState == 1 && !kv.shiftHeld) { shiftState = 0; kv.shiftState = 0 }
        updateSuggestions()
    }

    // =====================================================================
    // Editing logic
    // =====================================================================
    private fun previousWords(): Pair<String?, String?> {
        val ic = currentInputConnection ?: return null to null
        val before = ic.getTextBeforeCursor(80, 0)?.toString() ?: return null to null
        val text = if (composing.isNotEmpty() && before.endsWith(composing)) before.dropLast(composing.length) else before
        // Stop at sentence boundaries for context.
        val seg = text.split(Regex("[.!?\\n]")).last()
        val words = seg.split(Regex("[^\\p{L}'’-]+")).filter { it.isNotEmpty() }
        return words.lastOrNull()?.lowercase() to words.getOrNull(words.size - 2)?.lowercase()
    }

    private fun applyCase(word: String, typed: String): String {
        if (typed.isEmpty()) return word
        val allUpper = typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() }
        return when {
            allUpper -> word.uppercase()
            typed[0].isUpperCase() -> word.replaceFirstChar { it.uppercaseChar() }
            else -> word
        }
    }

    private fun buildSpatial(lower: String, pts: List<Pt?>): SpatialCost =
        SpatialCost { i, c -> kv.spatialCost(pts.getOrNull(i), lower.getOrElse(i) { ' ' }, c) }

    private fun candKey(typed: String, p1: String?, p2: String?) = "$typed|${p1.orEmpty()}|${p2.orEmpty()}|${prefs.autoCorrect}|${prefs.splitWords}"

    private fun computeCandidatesSync(typed: String, pts: List<Pt?>, p1: String?, p2: String?): List<Suggestion> {
        if (typed.isEmpty() || !suggester.ready) return emptyList()
        val lower = typed.lowercase()
        val key = candKey(lower, p1, p2)
        if (key == cachedCandKey) return cachedCands
        val cands = suggester.suggest(lower, buildSpatial(lower, pts), p1, prefs.autoCorrect == "aggressive", p2, prefs.splitWords)
        cachedCandKey = key; cachedCands = cands
        return cands
    }

    /** Supervised post-correction touch learning: align raw touches against the final confirmed word. */
    private fun recordSupervisedTouches(finalWord: String, raws: List<Pt?>) {
        if (!prefs.touchLearning || noLearning || layoutMode != "alpha") return
        if (finalWord.length != raws.size || finalWord.any { it.isWhitespace() }) return
        val (kw, rh) = kv.keyUnitSize()
        if (kw <= 1f || rh <= 1f) return
        val lw = finalWord.lowercase()
        for (i in lw.indices) {
            val p = raws[i] ?: continue
            val ch = lw[i]
            if (!ch.isLetter()) continue
            val center = kv.touchCenter(ch) ?: continue
            val dx = (p.x - center.x) / kw
            val dy = (p.y - center.y) / rh
            if (dx * dx + dy * dy < 0.45f) {
                val keyChar = if (ch == 'ç' && prefs.cedillaKey) 'ç' else Chars.base(ch)
                user.recordTouch(keyChar, dx, dy)
            }
        }
    }

    /** Sentence-level retroactive disambiguation of the previous word once [currWord] clarifies context. */
    private fun maybeRetroCorrect(ic: InputConnection, currWord: String, currSep: String): AutoCorrection? {
        if (!prefs.retroCorrect || noSuggestions || prefs.autoCorrect == "off") return null
        val prev = lastCommitted ?: return null
        if (prev.sep != " " || currWord.any { it.isWhitespace() }) return null
        val alt = suggester.retroCorrection(prev.prev2, prev.word, currWord) ?: return null
        val casedAlt = applyCase(alt, prev.word)
        if (casedAlt == prev.word) return null
        val oldSeq = prev.word + prev.sep + currWord + currSep
        val newSeq = casedAlt + prev.sep + currWord + currSep
        val before = ic.getTextBeforeCursor(oldSeq.length, 0)?.toString()
        if (before != oldSeq) return null
        markOwnEdit()
        ic.beginBatchEdit()
        ic.deleteSurroundingText(oldSeq.length, 0)
        ic.commitText(newSeq, 1)
        ic.endBatchEdit()
        return AutoCorrection(prev.word + prev.sep + currWord, casedAlt + prev.sep + currWord, currSep)
    }

    /** Commit the composing word, optionally autocorrecting it, followed by [sep]. */
    private fun commitComposing(autocorrect: Boolean, sep: String) {
        val ic = currentInputConnection ?: return
        val typed = composing.toString()
        if (typed.isEmpty()) { if (sep.isNotEmpty()) { markOwnEdit(); ic.commitText(sep, 1) }; return }
        val context = previousWords()
        val ptsSnap = ArrayList(touches)
        val rawSnap = ArrayList(rawTouches)
        var final = typed
        if (autocorrect && !composingFromSwipe && !noSuggestions && prefs.autoCorrect != "off" && typed.lowercase() != rejectedWord) {
            val cands = computeCandidatesSync(typed, ptsSnap, context.first, context.second)
            val choice = suggester.autocorrectChoice(typed, cands, prefs.autoCorrect, context.first, context.second)
            if (choice != null) final = applyCase(choice.word, typed)
        }
        markOwnEdit()
        ic.commitText(final + sep, 1)
        var autoRec: AutoCorrection? = if (final != typed) AutoCorrection(typed, final, sep) else null
        if (autoRec == null && !composingFromSwipe && sep.isNotEmpty()) {
            autoRec = maybeRetroCorrect(ic, final, sep)
        }
        lastAutoCorrection = autoRec
        // Typing a word again right after undoing its correction means "I meant this word".
        if (final == typed && rejectedWord == typed.lowercase() && !noLearning && prefs.learnWords) user.addWord(typed, 2)
        recordSupervisedTouches(final, rawSnap)
        if (final.contains(' ')) {
            val parts = final.split(' ').filter { it.isNotEmpty() }
            var p2 = context.second; var p1 = context.first
            for (part in parts) {
                learn(part, false, p1 to p2)
                p2 = p1; p1 = part.lowercase()
            }
            lastCommitted = parts.lastOrNull()?.let { CommittedWord(p2, it, sep) }
        } else {
            learn(final, typed == final, context)
            lastCommitted = CommittedWord(context.first, final, sep)
        }
        composing.setLength(0); touches.clear(); rawTouches.clear(); composingFromSwipe = false; rejectedWord = null
        weightsPrefix = null; cachedCandKey = null
    }

    private fun learn(word: String, literal: Boolean, context: Pair<String?, String?>) {
        val lw = word.lowercase().trim()
        if (lw.isEmpty() || lw.any { it.isWhitespace() }) return
        suggester.noteWord(lw)
        if (noLearning || !prefs.learnWords) return
        val (p1, p2) = context
        if (lw.length >= 2 && lw.any { it.isLetter() }) {
            if (literal || suggester.isKnown(lw)) user.addWord(lw, 1)
            user.learnSequence(p2, p1, lw)
        }
    }

    private fun finishComposingPlain() {
        if (composing.isEmpty()) return
        val ic = currentInputConnection
        markOwnEdit()
        ic?.finishComposingText()
        composing.setLength(0); touches.clear(); rawTouches.clear(); composingFromSwipe = false; cachedCandKey = null
    }

    private fun handleSpace() {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        if (composing.isNotEmpty()) {
            val wasSwipe = composingFromSwipe
            commitComposing(!wasSwipe, " ")
            lastSpaceTime = now
        } else {
            val before = ic.getTextBeforeCursor(2, 0)?.toString() ?: ""
            if (prefs.doubleSpacePeriod && now - lastSpaceTime < 700 && before.length == 2 && before[1] == ' ' &&
                (before[0].isLetterOrDigit() || before[0] in ")\"'’”")) {
                markOwnEdit(); ic.deleteSurroundingText(1, 0); ic.commitText(". ", 1)
                lastSpaceTime = 0; lastAutoCorrection = null; lastCommitted = null
            } else {
                markOwnEdit(); ic.commitText(" ", 1); lastSpaceTime = now
                lastAutoCorrection = null
            }
        }
        autoSpaceInserted = false
        if (layoutMode.startsWith("symbols") && symbolTyped) { setLayout("alpha") }
        updateShiftFromEditor()
        updateSuggestions()
    }

    private fun handleEnter() {
        val ic = currentInputConnection ?: return
        if (composing.isNotEmpty()) commitComposing(!composingFromSwipe, "")
        val info = currentInputEditorInfo
        val noEnterAction = info != null && info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
        val customActionId = if (info != null && info.actionLabel != null && info.actionId != 0) info.actionId else 0
        val hasExplicitAction = !noEnterAction && (
            customActionId != 0 ||
            (enterAction != EditorInfo.IME_ACTION_NONE && enterAction != EditorInfo.IME_ACTION_UNSPECIFIED)
        )
        markOwnEdit()
        if (hasExplicitAction) {
            val actionToRun = if (customActionId != 0) customActionId else enterAction
            if (!ic.performEditorAction(actionToRun)) {
                if (multiLine) ic.commitText("\n", 1) else sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
        } else if (multiLine) {
            ic.commitText("\n", 1)
        } else {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        lastAutoCorrection = null; lastCommitted = null; autoSpaceInserted = false
        updateShiftFromEditor(); updateSuggestions()
    }

    private fun handleDelete(word: Boolean) {
        val ic = currentInputConnection ?: return
        // Undo the last autocorrection or retroactive sentence correction (Gboard behavior).
        val ac = lastAutoCorrection
        if (ac != null && prefs.undoAutocorrect && composing.isEmpty() && !word) {
            val expect = ac.corrected + ac.sep
            val before = ic.getTextBeforeCursor(expect.length, 0)?.toString()
            lastAutoCorrection = null
            if (before == expect) {
                markOwnEdit()
                ic.deleteSurroundingText(expect.length, 0)
                if (ac.typed.contains(' ')) {
                    // Retroactive correction undo: restore the original two-word sequence + sep.
                    ic.commitText(ac.typed + ac.sep, 1)
                    lastCommitted = null
                } else {
                    composing.append(ac.typed); repeat(ac.typed.length) { touches.add(null); rawTouches.add(null) }
                    ic.setComposingText(composing, 1)
                    rejectedWord = ac.typed.lowercase()
                }
                updateSuggestions(); return
            }
        }
        lastAutoCorrection = null
        autoSpaceInserted = false
        if (composing.isNotEmpty()) {
            markOwnEdit()
            if (word || composingFromSwipe) { composing.setLength(0); touches.clear(); rawTouches.clear() }
            else {
                // Remove one grapheme from the end of the composing word.
                val s = composing.toString()
                val bi = BreakIterator.getCharacterInstance(); bi.setText(s)
                val cut = bi.preceding(s.length).coerceAtLeast(0)
                composing.setLength(cut)
                while (touches.size > composing.length) touches.removeAt(touches.size - 1)
                while (rawTouches.size > composing.length) rawTouches.removeAt(rawTouches.size - 1)
            }
            cachedCandKey = null
            if (composing.isEmpty()) { ic.commitText("", 1); composingFromSwipe = false } else ic.setComposingText(composing, 1)
            updateShiftFromEditor(); updateSuggestions(); return
        }
        if (selStart != selEnd) { markOwnEdit(); ic.commitText("", 1); lastCommitted = null; updateShiftFromEditor(); updateSuggestions(); return }
        val before = ic.getTextBeforeCursor(64, 0)?.toString()
        markOwnEdit()
        if (before.isNullOrEmpty()) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            lastCommitted = null
            updateShiftFromEditor(); updateSuggestions()
            return
        }
        if (word) {
            var i = before.length
            while (i > 0 && before[i - 1].isWhitespace()) i--
            if (i > 0 && Chars.isWordChar(before[i - 1])) { while (i > 0 && Chars.isWordChar(before[i - 1])) i-- } else if (i > 0) i--
            ic.deleteSurroundingText(before.length - i, 0)
        } else {
            val bi = BreakIterator.getCharacterInstance(); bi.setText(before)
            val cut = bi.preceding(before.length).coerceAtLeast(0)
            ic.deleteSurroundingText(before.length - cut, 0)
        }
        lastCommitted = null
        updateShiftFromEditor()
        if (!word) recomposeBeforeCursor()
        updateSuggestions()
    }

    private fun commitEmoji(e: String) {
        val ic = currentInputConnection ?: return
        if (composing.isNotEmpty()) commitComposing(false, "")
        markOwnEdit(); ic.commitText(e, 1)
        lastAutoCorrection = null; lastCommitted = null
    }

    // =====================================================================
    // Suggestions (asynchronous worker + inline emoji + expandable overflow)
    // =====================================================================
    private fun updateSuggestions() {
        if (!::strip.isInitialized) return
        if (internal != null) return
        if (!prefs.showSuggestions || noSuggestions || layoutMode == "numpad" || layoutMode == "phone") {
            suggestGen.incrementAndGet()
            strip.clear(); refreshTopBar(); return
        }
        if (composing.isNotEmpty()) {
            if (composingFromSwipe) {
                val alts = swipeAlternatives
                val s = listOf(alts.getOrElse(1) { "" }, alts.getOrElse(0) { "" }, alts.getOrElse(2) { "" })
                val extras = if (alts.size > 3) alts.drop(3).take(5) else emptyList()
                setSlots(s, listOf(0, 0, 0), 1, extras)
                return
            }
            if (!suggester.ready) { setSlots(listOf("", composing.toString(), ""), listOf(0, 1, 0), -1); return }
            val typed = composing.toString()
            val (p1, p2) = previousWords()
            val ptsSnap = ArrayList(touches)
            val lower = typed.lowercase()
            val key = candKey(lower, p1, p2)
            val gen = suggestGen.incrementAndGet()
            if (key == cachedCandKey) {
                applyComposingSuggestions(gen, typed, p1, p2, cachedCands)
                return
            }
            val aggressive = prefs.autoCorrect == "aggressive"
            val allowSplit = prefs.splitWords
            val sp = buildSpatial(lower, ptsSnap)
            suggestExecutor.execute {
                if (gen != suggestGen.get()) return@execute
                val cands = suggester.suggest(lower, sp, p1, aggressive, p2, allowSplit)
                cachedCandKey = key; cachedCands = cands
                root?.post { applyComposingSuggestions(gen, typed, p1, p2, cands) }
            }
            return
        }
        suggestGen.incrementAndGet()
        // Not composing: clipboard chip or next-word + Smart Compose phrase predictions.
        if (clipChip != null) { setSlots(listOf("📋  " + clipChip!!.text!!.replace('\n', ' ').take(60)), listOf(2), -1); return }
        if (prefs.nextWord && suggester.ready) {
            val (p1, p2) = previousWords()
            val ic = currentInputConnection
            val before = ic?.getTextBeforeCursor(1, 0)?.toString() ?: ""
            if (p1 != null && before == " ") {
                val preds = suggester.predictNext(p1, p2, 7)
                if (preds.isNotEmpty()) {
                    val capsNext = shiftState == 1
                    val pw = preds.map { if (capsNext) it.replaceFirstChar { c -> c.uppercaseChar() } else it }
                    val extras = if (pw.size > 3) pw.drop(3).take(4) else emptyList()
                    setSlots(listOf(pw.getOrElse(1) { "" }, pw[0], pw.getOrElse(2) { "" }), listOf(0, 0, 0), -1, extras)
                    return
                }
            }
        }
        strip.clear(); slots = emptyList(); refreshTopBar()
    }

    private fun applyComposingSuggestions(gen: Int, typed: String, p1: String?, p2: String?, cands: List<Suggestion>) {
        if (gen != suggestGen.get() || composing.toString() != typed || internal != null) return
        currentSuggestions = cands
        val auto = if (prefs.autoCorrect != "off" && typed.lowercase() != rejectedWord) suggester.autocorrectChoice(typed, cands, prefs.autoCorrect, p1, p2) else null
        val shortcut = user.shortcuts[typed.lowercase()]
        val words = cands.map { applyCase(it.word, typed) }.distinct().filter { it != typed }
        val known = suggester.isKnown(typed)
        val inlineEmoji = if (prefs.emojiSuggest) EmojiData.suggestForWord(auto?.word ?: typed) else null
        val s: List<String>; val k: List<Int>; val bold: Int; val shown: Set<String>
        when {
            shortcut != null -> {
                val r = words.getOrElse(0) { "" }
                s = listOf(typed, shortcut, r); k = listOf(1, 3, 0); bold = 1; shown = setOf(typed, shortcut, r)
            }
            auto != null -> {
                val a = applyCase(auto.word, typed)
                val others = words.filter { it != a }
                val right = inlineEmoji ?: others.getOrElse(0) { "" }
                val rightKind = if (inlineEmoji != null) 4 else 0
                s = listOf(if (known) typed else "\"$typed\"", a, right); k = listOf(1, 0, rightKind); bold = 1
                shown = setOf(typed, a, right)
            }
            known -> {
                val left = words.getOrElse(0) { "" }
                val right = inlineEmoji ?: words.getOrElse(1) { "" }
                val rightKind = if (inlineEmoji != null) 4 else 0
                s = listOf(left, typed, right); k = listOf(0, 1, rightKind); bold = -1
                shown = setOf(left, typed, right)
            }
            else -> {
                val mid = words.getOrElse(0) { "" }
                val right = inlineEmoji ?: words.getOrElse(1) { "" }
                val rightKind = if (inlineEmoji != null) 4 else 0
                s = listOf("\"$typed\"", mid, right); k = listOf(1, 0, rightKind); bold = -1
                shown = setOf(typed, mid, right)
            }
        }
        val extras = words.filter { it !in shown }.take(5)
        setSlots(s, k, bold, extras)
    }

    private fun setSlots(s: List<String>, kinds: List<Int>, bold: Int, extras: List<String> = emptyList()) {
        slots = s; slotKinds = kinds
        strip.set(s, bold, extras)
        refreshTopBar()
    }

    private var clipChip: ClipItem? = null
    private fun maybeShowClipChip() {
        clipChip = null
        if (!prefs.clipSuggest || !prefs.clipEnabled || isPassword) return
        val latest = clips.items.maxByOrNull { it.time } ?: return
        if (latest.text == null || latest.id == clips.lastSuggestedId) return
        if (System.currentTimeMillis() - latest.time > 90_000) return
        clipChip = latest
        clips.lastSuggestedId = latest.id
        updateSuggestions()
        root?.postDelayed({ if (clipChip === latest) { clipChip = null; updateSuggestions() } }, 30_000)
    }

    override fun onSuggestionPicked(index: Int, word: String) {
        val ic = currentInputConnection ?: return
        haptics.perform(strip, Haptics.Kind.KEY)
        val kind = if (index >= 0) slotKinds.getOrElse(index) { 0 } else 0
        if (kind == 2) {
            val c = clipChip; clipChip = null
            if (c?.text != null) { finishComposingPlain(); markOwnEdit(); ic.commitText(c.text, 1) }
            updateSuggestions(); return
        }
        if (kind == 4) {
            // Inline emoji suggestion: commit the composing word (autocorrected if active) + emoji!
            val typed = composing.toString()
            if (typed.isNotEmpty()) {
                val baseWord = slots.getOrNull(1)?.trim('"')?.takeIf { it.isNotEmpty() && slotKinds.getOrElse(1) { 0 } != 4 } ?: typed
                markOwnEdit()
                ic.commitText("$baseWord $word ", 1)
                val context = previousWords()
                learn(baseWord, baseWord == typed, context)
                composing.setLength(0); touches.clear(); rawTouches.clear(); composingFromSwipe = false; cachedCandKey = null
            } else {
                markOwnEdit(); ic.commitText("$word ", 1)
            }
            autoSpaceInserted = true; lastAutoCorrection = null; lastCommitted = null
            updateShiftFromEditor(); updateSuggestions(); return
        }
        var w = word
        if (w.length >= 2 && w.startsWith("\"") && w.endsWith("\"")) w = w.substring(1, w.length - 1)
        markOwnEdit()
        val context = previousWords()
        if (composing.isNotEmpty()) {
            val typed = composing.toString()
            val rawSnap = ArrayList(rawTouches)
            ic.commitText("$w ", 1)
            if (kind == 1 && !noLearning && prefs.learnWords) user.addWord(w.lowercase(), 2)
            recordSupervisedTouches(w, rawSnap)
            if (w.contains(' ')) {
                val parts = w.split(' ').filter { it.isNotEmpty() }
                var p2 = context.second; var p1 = context.first
                for (part in parts) { learn(part, false, p1 to p2); p2 = p1; p1 = part.lowercase() }
                lastCommitted = parts.lastOrNull()?.let { CommittedWord(p2, it, " ") }
            } else {
                learn(w, kind == 1 || w == typed, context)
                lastCommitted = CommittedWord(context.first, w, " ")
            }
            composing.setLength(0); touches.clear(); rawTouches.clear(); composingFromSwipe = false; cachedCandKey = null
        } else {
            ic.commitText("$w ", 1)
            if (w.contains(' ')) {
                val parts = w.split(' ').filter { it.isNotEmpty() }
                var p2 = context.second; var p1 = context.first
                for (part in parts) { learn(part, true, p1 to p2); p2 = p1; p1 = part.lowercase() }
                lastCommitted = parts.lastOrNull()?.let { CommittedWord(p2, it, " ") }
            } else {
                learn(w, true, context)
                lastCommitted = CommittedWord(context.first, w, " ")
            }
        }
        autoSpaceInserted = true
        lastAutoCorrection = null
        updateShiftFromEditor()
        updateSuggestions()
    }

    override fun onSuggestionLongPress(word: String) {
        var w = word.trim('"')
        val kind = slotKinds.getOrNull(slots.indexOf(word))
        if (kind == 2 || kind == 3 || kind == 4) return
        w = w.lowercase()
        user.removeWord(w)
        strip.showMessage("\"$w\" não será mais sugerida")
        root?.postDelayed({ updateSuggestions() }, 1500)
    }

    // =====================================================================
    // Clipboard
    // =====================================================================
    private fun pasteClips(items: List<ClipItem>) {
        val ic = currentInputConnection ?: return
        finishComposingPlain()
        val texts = items.filter { it.text != null }.map { it.text!! }
        if (texts.isNotEmpty()) { markOwnEdit(); ic.commitText(texts.joinToString("\n"), 1) }
        for (img in items.filter { it.isImage }) pasteImage(img)
    }

    private fun pasteImage(item: ClipItem) {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo ?: return
        val f = File(item.imagePath ?: return)
        if (!f.exists()) return
        val uri = FileProvider.getUriForFile(this, "$packageName.files", f)
        val mimes = EditorInfoCompat.getContentMimeTypes(info)
        val ok = mimes.any { ClipDescription.compareMimeTypes("image/png", it) }
        if (ok) {
            val content = InputContentInfoCompat(uri, ClipDescription("HBoard", arrayOf("image/png")), null)
            if (InputConnectionCompat.commitContent(ic, info, content, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)) return
        }
        // Fallback: put it on the system clipboard so the app's own paste works.
        info.packageName?.let { grantUriPermission(it, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        clips.copyToSystem(getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager, item, uri)
        android.widget.Toast.makeText(this, "Este app não aceita imagens do teclado. A imagem foi copiada: use “Colar” no app.", android.widget.Toast.LENGTH_LONG).show()
    }

    // =====================================================================
    // Internal input (search fields)
    // =====================================================================
    private fun startInternalInput(inp: InternalInput) {
        val c = content ?: return
        finishComposingPlain()
        internal = inp
        panel = Panel.KEYBOARD
        c.removeAllViews()
        setLayout("alpha")
        shiftState = 0; kv.shiftState = 0
        c.addView(kv)
        resultsHolder?.removeAllViews()
        inp.results?.let { resultsHolder?.addView(it); resultsHolder?.visibility = View.VISIBLE }
        topBar?.visibility = View.VISIBLE
        refreshTopBar()
        refreshInternal()
    }

    private fun refreshInternal() {
        val inp = internal ?: return
        val t = theme ?: return
        val tv = inputText ?: return
        if (inp.text.isEmpty()) { tv.text = inp.hint; tv.setTextColor(t.hint) } else { tv.text = inp.text.toString() + "▏"; tv.setTextColor(t.text) }
        inp.onChange(inp.text.toString())
    }

    private fun endInternalInput() {
        val inp = internal ?: return
        internal = null
        resultsHolder?.removeAllViews(); resultsHolder?.visibility = View.GONE
        showPanel(inp.returnTo)
    }

    private fun onInternalFunction(code: Int) {
        val inp = internal ?: return
        when (code) {
            Codes.DELETE -> if (inp.text.isNotEmpty()) {
                val bi = BreakIterator.getCharacterInstance(); bi.setText(inp.text.toString())
                inp.text.setLength(bi.preceding(inp.text.length).coerceAtLeast(0))
            }
            Codes.DELETE * 100 -> inp.text.setLength(0)
            Codes.SPACE -> inp.text.append(' ')
            Codes.ENTER -> { val s = inp.text.toString(); inp.onSubmit(s); return }
            Codes.SHIFT -> { shiftState = if (shiftState == 0) 1 else 0; kv.shiftState = shiftState }
            Codes.SYMBOLS -> setLayout("symbols")
            Codes.SYMBOLS2 -> setLayout("symbols2")
            Codes.ALPHA -> setLayout("alpha")
            Codes.EMOJI -> { endInternalInput(); return }
        }
        refreshInternal()
    }

    private fun startEmojiSearch() {
        val t = theme ?: return
        lateinit var inp: InternalInput
        val (view, update) = EmojiPanel.searchResultsView(this, t) { e ->
            val ic = currentInputConnection; markOwnEdit(); ic?.commitText(e, 1)
        }
        inp = InternalInput("Pesquisar emojis", update, { _ -> endInternalInput() }, view, Panel.EMOJI)
        startInternalInput(inp)
    }

    private fun startClipSearch() {
        val t = theme ?: return
        val (view, update) = ClipboardPanel.searchResultsView(this, t, clips) { item ->
            internal = null; resultsHolder?.removeAllViews(); resultsHolder?.visibility = View.GONE
            showPanel(Panel.KEYBOARD); pasteClips(listOf(item))
        }
        startInternalInput(InternalInput("Pesquisar na área de transferência", update, { _ -> endInternalInput() }, view, Panel.CLIPBOARD))
    }

    private fun startGeminiPrompt() {
        startInternalInput(InternalInput("Peça algo ao Gemini…", {}, { s ->
            internal = null; resultsHolder?.removeAllViews(); resultsHolder?.visibility = View.GONE
            showPanel(Panel.GEMINI)
            geminiPanel?.runCustom(s)
        }, null, Panel.GEMINI))
    }

    // =====================================================================
    // Gemini helpers
    // =====================================================================
    private fun geminiSource(): Pair<String, Boolean> {
        val ic = currentInputConnection ?: return "" to false
        val sel = ic.getSelectedText(0)?.toString()
        if (!sel.isNullOrEmpty()) return sel to true
        val et = ic.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 20000 }, 0)
        val all = et?.text?.toString() ?: ((ic.getTextBeforeCursor(8000, 0)?.toString() ?: "") + (ic.getTextAfterCursor(8000, 0)?.toString() ?: ""))
        return all to false
    }

    private fun replaceText(s: String, selection: Boolean) {
        val ic = currentInputConnection ?: return
        finishComposingPlain()
        markOwnEdit()
        if (selection) { ic.commitText(s, 1); return }
        val before = ic.getTextBeforeCursor(20000, 0)?.length ?: 0
        val after = ic.getTextAfterCursor(20000, 0)?.length ?: 0
        ic.beginBatchEdit()
        ic.deleteSurroundingText(before, after)
        ic.commitText(s, 1)
        ic.endBatchEdit()
    }

    // =====================================================================
    // Voice typing
    // =====================================================================
    private fun toggleVoice() { if (listening) stopVoice() else startVoice() }

    private fun startVoice() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(Intent(this, PermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            strip.showMessage("Reconhecimento de voz indisponível neste aparelho"); showStripTemporarily(); return
        }
        finishComposingPlain()
        val rec = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also { recognizer = it }
        val lang = if (prefs.primaryLanguage == "en") "en-US" else "pt-BR"
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { strip.showMessage("🎙  Ouvindo… (toque no microfone para parar)"); showStripTemporarily(0) }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { voiceButton?.alpha = (0.5f + (rmsdB.coerceIn(0f, 10f) / 20f)) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onError(error: Int) {
                listening = false; voiceButton?.alpha = 1f
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Não entendi. Tente de novo."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Sem conexão para o ditado."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Permita o microfone nas configurações."
                    else -> "Ditado interrompido."
                }
                strip.showMessage(msg); showStripTemporarily()
            }
            override fun onResults(results: Bundle?) {
                listening = false; voiceButton?.alpha = 1f
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
                commitVoice(text)
                strip.clear(); updateSuggestions()
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!p.isNullOrBlank()) { strip.showMessage("🎙  $p"); refreshTopBar() }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        listening = true
        rec.startListening(intent)
    }

    private fun commitVoice(text: String) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(2, 0)?.toString() ?: ""
        var t = text.trim()
        val capsMode = currentInputEditorInfo?.let { ic.getCursorCapsMode(it.inputType) } ?: 0
        if (capsMode != 0 || before.isEmpty()) t = t.replaceFirstChar { it.uppercaseChar() }
        val prefix = if (before.isNotEmpty() && !before.last().isWhitespace()) " " else ""
        val (p1Init, p2Init) = previousWords()
        markOwnEdit(); ic.commitText("$prefix$t ", 1)
        if (!noLearning && prefs.learnWords) {
            var p2 = p2Init; var p1 = p1Init
            for (raw in t.split(Regex("\\s+"))) {
                val w = raw.lowercase().trim(',', '.', '!', '?', ';', ':', '"', '\'', '(', ')')
                if (w.length > 1 && w.any { it.isLetter() }) {
                    user.addWord(w, 1)
                    user.learnSequence(p2, p1, w)
                    p2 = p1; p1 = w
                }
            }
        }
    }

    private fun stopVoice() {
        if (!listening) return
        listening = false
        voiceButton?.alpha = 1f
        try { recognizer?.stopListening() } catch (_: Exception) {}
    }

    private fun showStripTemporarily(ms: Long = 2500) {
        stripRow?.visibility = View.VISIBLE; toolbarRow?.visibility = View.GONE
        if (ms > 0) root?.postDelayed({ if (!listening) { strip.clear(); updateSuggestions() } }, ms)
    }

    // =====================================================================
    // TextEditActions
    // =====================================================================
    override val selecting get() = editSelecting
    override fun toggleSelect(): Boolean { editSelecting = !editSelecting; return editSelecting }

    private fun sendKey(code: Int, meta: Int = 0) {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        markOwnEdit()
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta))
    }

    override fun arrow(keyCode: Int) {
        finishComposingPlain()
        sendKey(keyCode, if (editSelecting) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0)
    }
    override fun selectAll() { finishComposingPlain(); markOwnEdit(); currentInputConnection?.performContextMenuAction(android.R.id.selectAll) }
    override fun copy() { markOwnEdit(); currentInputConnection?.performContextMenuAction(android.R.id.copy) }
    override fun cut() { finishComposingPlain(); markOwnEdit(); currentInputConnection?.performContextMenuAction(android.R.id.cut) }
    override fun paste() { finishComposingPlain(); markOwnEdit(); currentInputConnection?.performContextMenuAction(android.R.id.paste) }
    override fun home() { finishComposingPlain(); sendKey(KeyEvent.KEYCODE_MOVE_HOME, if (editSelecting) KeyEvent.META_SHIFT_ON else 0) }
    override fun end() { finishComposingPlain(); sendKey(KeyEvent.KEYCODE_MOVE_END, if (editSelecting) KeyEvent.META_SHIFT_ON else 0) }
    override fun backspace() { handleDelete(false) }
    override fun undo() { finishComposingPlain(); sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON) }
    override fun redo() { finishComposingPlain(); sendKey(KeyEvent.KEYCODE_Z, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_SHIFT_ON) }
}

/** Keyboard background: theme color plus optional center-cropped image with a dim layer. */
class BgDrawable(private val t: KbTheme) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val r = RectF()
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas: Canvas) {
        val b = bounds
        if (t.glass) { drawGlass(canvas); return }
        canvas.drawColor(t.background)
        val bmp = t.backgroundImage ?: return
        val scale = maxOf(b.width().toFloat() / bmp.width, b.height().toFloat() / bmp.height)
        val bw = bmp.width * scale; val bh = bmp.height * scale
        r.set(b.left + (b.width() - bw) / 2, b.top + (b.height() - bh) / 2, b.left + (b.width() + bw) / 2, b.top + (b.height() + bh) / 2)
        canvas.save(); canvas.clipRect(b)
        canvas.drawBitmap(bmp, null, r, paint)
        canvas.restore()
        canvas.drawColor(android.graphics.Color.argb(t.bgDim * 255 / 100, 0, 0, 0))
    }
    /** Frosted glass panel: blurred image (or the system-blurred app behind), tint and a soft top sheen. */
    private fun drawGlass(canvas: Canvas) {
        val b = bounds
        val img = t.blurredImage
        if (img != null) {
            val scale = maxOf(b.width().toFloat() / img.width, b.height().toFloat() / img.height)
            val bw = img.width * scale; val bh = img.height * scale
            r.set(b.left + (b.width() - bw) / 2, b.top + (b.height() - bh) / 2, b.left + (b.width() + bw) / 2, b.top + (b.height() + bh) / 2)
            canvas.save(); canvas.clipRect(b)
            canvas.drawBitmap(img, null, r, paint)
            canvas.restore()
            canvas.drawColor(if (t.isDark) android.graphics.Color.argb(90 + t.bgDim, 10, 12, 18) else android.graphics.Color.argb(70, 255, 255, 255))
        } else canvas.drawColor(t.background)
        sheen.shader = android.graphics.LinearGradient(0f, b.top.toFloat(), 0f, b.top + b.height() * 0.35f,
            android.graphics.Color.argb(if (t.isDark) 28 else 60, 255, 255, 255), android.graphics.Color.TRANSPARENT, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRect(b, sheen)
        // Hairline highlight along the top edge, like the rim of a glass sheet.
        sheen.shader = null; sheen.color = android.graphics.Color.argb(if (t.isDark) 60 else 140, 255, 255, 255)
        canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.top + 1.5f, sheen)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = if (t.glass) PixelFormat.TRANSLUCENT else PixelFormat.OPAQUE
}
