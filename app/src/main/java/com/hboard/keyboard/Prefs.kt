package com.hboard.keyboard

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager

/** Typed access to every user setting. Keys match res/xml/prefs.xml. */
class Prefs(val sp: SharedPreferences) {
    constructor(context: Context) : this(PreferenceManager.getDefaultSharedPreferences(context))

    private fun b(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun i(k: String, d: Int) = sp.getInt(k, d)
    private fun s(k: String, d: String) = sp.getString(k, d) ?: d

    // Languages
    val languages: Set<String> get() = sp.getStringSet("languages", null)?.takeIf { it.isNotEmpty() } ?: setOf("pt", "en")
    val primaryLanguage: String get() = s("primary_language", "pt")

    // Typing / precision
    val autoCorrect: String get() = s("autocorrect", "normal") // off, normal, aggressive
    val showSuggestions get() = b("suggestions", true)
    val nextWord get() = b("next_word", true)
    val learnWords get() = b("learn_words", true)
    val adaptiveHitbox get() = b("adaptive_hitbox", true)
    val touchLearning get() = b("touch_learning", true)
    val autoCaps get() = b("auto_caps", true)
    val doubleSpacePeriod get() = b("double_space_period", true)
    val autoSpacePunct get() = b("auto_space_punct", true)
    val swipeTyping get() = b("swipe_typing", true)
    val swipeTrail get() = b("swipe_trail", true)
    val spaceCursor get() = b("space_cursor", true)
    val deleteSwipe get() = b("delete_swipe", true)
    val undoAutocorrect get() = b("undo_autocorrect", true)
    val splitWords get() = b("split_words", true)
    val retroCorrect get() = b("retro_correct", true)
    val emojiSuggest get() = b("emoji_suggest", true)
    val blockOffensive get() = b("block_offensive", false)

    // Keys
    val numberRow get() = b("number_row", false)
    /** Which symbols are printed on the keys: none, numbers (top row only, like Gboard) or all. */
    val hintMode: String get() = s("hint_mode", "numbers")
    val keyPopup get() = b("key_popup", true)
    val longPressDelay get() = i("long_press_delay", 300)
    val emojiKey get() = b("emoji_key", true)
    val globeKey get() = b("globe_key2", false)
    val cedillaKey get() = b("cedilla_key", false)
    val splitMode: String get() = s("split_mode", "auto") // off, auto, on

    // Appearance
    val theme: String get() = s("theme", "system") // system, light, dark, amoled, dynamic, custom
    val accentColor: String get() = s("accent_color", "auto")
    val customBg: String get() = s("custom_bg", "#263238")
    val customKey: String get() = s("custom_key", "#37474F")
    val customText: String get() = s("custom_text", "#FFFFFF")
    val keyBorders get() = b("key_borders", true)
    val glassBlur get() = i("glass_blur", 45)
    val glassClarity get() = i("glass_clarity", 55)
    val keyAlpha get() = i("key_alpha", 100)
    val bgDim get() = i("bg_dim", 30)
    val fontScale get() = i("font_scale", 100)
    val boldKeys get() = b("bold_keys", false)
    val cornerRadius get() = i("key_radius", 9)
    /** 100 = Gboard's corner radius (13.5% of the key width). */
    val keyRoundness get() = i("key_roundness", 100)
    val pillKeys get() = b("pill_keys", true)
    val hintScale get() = i("hint_scale", 100)
    var sideLeft: Int
        get() = i("side_left", 0)
        set(v) = sp.edit().putInt("side_left", v).apply()
    var sideRight: Int
        get() = i("side_right", 0)
        set(v) = sp.edit().putInt("side_right", v).apply()
    fun setBottomPadding(v: Int) = sp.edit().putInt("bottom_padding", v.coerceIn(0, 80)).apply()
    fun setHeightExact(v: Int) = sp.edit().putInt("height_scale", v.coerceIn(60, 160)).apply()
    val heightScale get() = i("height_scale", 100)
    val bottomPadding get() = i("bottom_padding", 0)
    val keyGap get() = i("key_gap", 100)

    // Sound / vibration
    val sound get() = b("sound", false)
    val soundVolume get() = i("sound_volume", 40)
    val vibration get() = b("vibration", true)
    val vibrationMs get() = i("vibration_ms", 12)
    val hapticMode: String get() = s("haptic_mode", "custom") // custom, system
    val hapticStrength get() = i("haptic_strength", 60)
    val hapticRelease get() = b("haptic_release", false)
    val hapticTicks get() = b("haptic_ticks", true)
    val pressAnimation get() = b("press_animation", true)

    // Clipboard
    val clipEnabled get() = b("clip_enabled", true)
    val clipMax: Int get() = s("clip_max", "100").toIntOrNull() ?: 100
    val clipExpireHours: Int get() = s("clip_expire", "0").toIntOrNull() ?: 0
    val clipSkipSensitive get() = b("clip_skip_sensitive", true)
    val clipSuggest get() = b("clip_suggest", true)
    val clipImages get() = b("clip_images", true)

    // Gemini
    val geminiKey: String get() = s("gemini_key", "").trim()
    val geminiModel: String get() = s("gemini_model", "gemini-flash-latest").trim().ifEmpty { "gemini-flash-latest" }

    // Emoji
    val skinTone get() = i("skin_tone", -1)
    fun setSkinTone(v: Int) = sp.edit().putInt("skin_tone", v).apply()

    // Layout modes (changed from the keyboard itself)
    var handMode: String
        get() = s("hand_mode", "normal") // normal, left, right, float
        set(v) = sp.edit().putString("hand_mode", v).apply()
    var floatX: Float
        get() = sp.getFloat("float_x", 0.1f)
        set(v) = sp.edit().putFloat("float_x", v).apply()
    var floatY: Float
        get() = sp.getFloat("float_y", 0.3f)
        set(v) = sp.edit().putFloat("float_y", v).apply()
    fun setHeightScale(v: Int) = sp.edit().putInt("height_scale", v.coerceIn(60, 160)).apply()

    var toolbarOrder: List<String>
        get() = s("toolbar_order2", DEFAULT_TOOLBAR.joinToString(",")).split(",").filter { it in ALL_TOOLS }.ifEmpty { DEFAULT_TOOLBAR }
        set(v) = sp.edit().putString("toolbar_order2", v.joinToString(",")).apply()

    companion object {
        val ALL_TOOLS = listOf("clipboard", "emoji", "gemini", "voice", "textedit", "modes", "settings")
        // Gboard-like order: tools first, microphone last (in a circle).
        val DEFAULT_TOOLBAR = listOf("clipboard", "emoji", "gemini", "textedit", "settings", "modes", "voice")
        val TOOL_LABELS = mapOf(
            "clipboard" to "Área de transferência",
            "emoji" to "Emojis",
            "gemini" to "Gemini (IA)",
            "voice" to "Ditado por voz",
            "textedit" to "Edição de texto",
            "modes" to "Modos e tamanho",
            "settings" to "Configurações",
        )
        val TOOL_ICONS = mapOf(
            "clipboard" to R.drawable.ic_clipboard,
            "emoji" to R.drawable.ic_emoji,
            "gemini" to R.drawable.ic_sparkle,
            "voice" to R.drawable.ic_mic,
            "textedit" to R.drawable.ic_text_edit,
            "modes" to R.drawable.ic_modes,
            "settings" to R.drawable.ic_settings,
        )
    }
}
