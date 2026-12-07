package com.hboard.keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import java.io.File

/** Resolved color palette for the keyboard, built from the user's appearance settings. */
data class KbTheme(
    val background: Int,
    val key: Int,
    val keySpecial: Int,
    val keyPressed: Int,
    val text: Int,
    val hint: Int,
    val accent: Int,
    val onAccent: Int,
    val popup: Int,
    val popupText: Int,
    val stripText: Int,
    val divider: Int,
    val isDark: Boolean,
    val borders: Boolean,
    val backgroundImage: Bitmap?,
    val bgDim: Int,
    /** Liquid Glass: translucent keys with highlights; [glassBlur] = the system blurs the app behind. */
    val glass: Boolean = false,
    val glassBlur: Boolean = false,
    /** Pre-blurred copy of the background image, used by the glass theme. */
    val blurredImage: Bitmap? = null,
) {
    companion object {
        private fun parse(c: String, d: Int) = try { Color.parseColor(c.trim()) } catch (_: Exception) { d }

        private fun withAlpha(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))

        fun lum(c: Int): Double = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0

        fun shade(c: Int, f: Float): Int {
            // f > 0 lightens, f < 0 darkens
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            return if (f >= 0) Color.rgb((r + (255 - r) * f).toInt(), (g + (255 - g) * f).toInt(), (b + (255 - b) * f).toInt())
            else Color.rgb((r * (1 + f)).toInt(), (g * (1 + f)).toInt(), (b * (1 + f)).toInt())
        }

        private var cachedBgPath: String? = null
        private var cachedBgMod = 0L
        private var cachedBg: Bitmap? = null

        fun backgroundFile(ctx: Context) = File(ctx.filesDir, "keyboard_bg.jpg")

        private fun loadBg(ctx: Context): Bitmap? {
            val f = backgroundFile(ctx)
            if (!f.exists()) { cachedBg = null; return null }
            if (cachedBgPath == f.path && cachedBgMod == f.lastModified() && cachedBg != null) return cachedBg
            cachedBg = try { BitmapFactory.decodeFile(f.path) } catch (_: Throwable) { null }
            cachedBgPath = f.path; cachedBgMod = f.lastModified()
            return cachedBg
        }

        fun from(ctx: Context, p: Prefs): KbTheme {
            val nightSystem = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            var mode = p.theme
            if (mode == "system") mode = if (nightSystem) "dark" else "light"
            if (mode == "glass" || mode == "glass_light" || mode == "glass_dark") return glass(ctx, p, when (mode) {
                "glass_light" -> false; "glass_dark" -> true; else -> nightSystem
            })
            val darkish = mode == "dark" || mode == "amoled" || (mode == "dynamic" && nightSystem) ||
                (mode == "custom" && lum(parse(p.customBg, 0xFF263238.toInt())) < 0.5)
            val accent = if (p.accentColor == "auto") autoAccent(ctx, darkish) else parse(p.accentColor, 0xFF1A73E8.toInt())

            var bg: Int; var key: Int; var special: Int; var text: Int
            when (mode) {
                "dark" -> { bg = Color.BLACK; key = 0xFF2E2E2E.toInt(); special = 0xFF141414.toInt(); text = 0xFFF1F1F1.toInt() }  // Gboard dark
                "amoled" -> { bg = Color.BLACK; key = 0xFF1A1A1A.toInt(); special = 0xFF121212.toInt(); text = 0xFFF1F3F4.toInt() }
                "dynamic" -> {
                    if (Build.VERSION.SDK_INT >= 31) {
                        val r = ctx.resources
                        if (nightSystem) {
                            bg = r.getColor(android.R.color.system_neutral1_900, null)
                            key = r.getColor(android.R.color.system_neutral2_700, null)
                            special = r.getColor(android.R.color.system_neutral2_800, null)
                            text = r.getColor(android.R.color.system_neutral1_50, null)
                        } else {
                            bg = r.getColor(android.R.color.system_neutral2_100, null)
                            key = r.getColor(android.R.color.system_neutral1_10, null)
                            special = r.getColor(android.R.color.system_accent2_100, null)
                            text = r.getColor(android.R.color.system_neutral1_900, null)
                        }
                        val acc = r.getColor(if (nightSystem) android.R.color.system_accent1_300 else android.R.color.system_accent1_600, null)
                        return build(ctx, p, bg, key, special, text, acc)
                    } else {
                        bg = 0xFFE8EAED.toInt(); key = Color.WHITE; special = 0xFFCDD1D7.toInt(); text = 0xFF202124.toInt()
                    }
                }
                "custom" -> {
                    bg = parse(p.customBg, 0xFF263238.toInt()); key = parse(p.customKey, 0xFF37474F.toInt())
                    text = parse(p.customText, Color.WHITE)
                    special = shade(key, if (lum(key) > 0.5) -0.12f else -0.18f)
                }
                else -> { bg = 0xFFECEEF1.toInt(); key = Color.WHITE; special = 0xFFD5D9DF.toInt(); text = 0xFF1F1F1F.toInt() }
            }
            return build(ctx, p, bg, key, special, text, accent)
        }

        /** Material You accent when available (like Gboard), otherwise a teal/blue that suits the theme. */
        private fun autoAccent(ctx: Context, dark: Boolean): Int {
            if (Build.VERSION.SDK_INT >= 31) {
                return ctx.resources.getColor(if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600, null)
            }
            return if (dark) 0xFF8AD4CE.toInt() else 0xFF1A73E8.toInt()
        }

        /** True when this phone can blur what is behind a window (Android 12+, enabled by the system). */
        fun blurSupported(ctx: Context): Boolean {
            if (Build.VERSION.SDK_INT < 31) return false
            return try { (ctx.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).isCrossWindowBlurEnabled } catch (_: Throwable) { false }
        }

        private var cachedBlurSrc: Bitmap? = null
        private var cachedBlur: Bitmap? = null

        /** Cheap, good-looking blur: shrink a lot, then let bilinear filtering scale it back up. */
        private fun blurred(src: Bitmap?): Bitmap? {
            if (src == null) return null
            if (cachedBlurSrc === src && cachedBlur != null) return cachedBlur
            val small = Bitmap.createScaledBitmap(src, (src.width / 16).coerceAtLeast(2), (src.height / 16).coerceAtLeast(2), true)
            val mid = Bitmap.createScaledBitmap(small, (src.width / 6).coerceAtLeast(2), (src.height / 6).coerceAtLeast(2), true)
            if (small !== mid && small !== src) small.recycle()
            cachedBlurSrc = src; cachedBlur = mid
            return mid
        }

        private fun glass(ctx: Context, p: Prefs, dark: Boolean): KbTheme {
            val blur = p.glassBlur > 0 && blurSupported(ctx) && p.handMode != "float"
            val img = loadBg(ctx)
            // How much of the app shows through: more when the system blurs it for us.
            val see = p.glassClarity / 100f
            val bgAlpha = when {
                img != null -> 0
                blur -> (210 - 170 * see).toInt()
                else -> (245 - 70 * see).toInt()
            }.coerceIn(0, 255)
            val bg = if (dark) Color.argb(bgAlpha, 16, 18, 24) else Color.argb(bgAlpha, 236, 239, 244)
            val key = if (dark) Color.argb(46, 255, 255, 255) else Color.argb(150, 255, 255, 255)
            val special = if (dark) Color.argb(28, 255, 255, 255) else Color.argb(90, 255, 255, 255)
            val text = if (dark) Color.WHITE else 0xFF101114.toInt()
            val accent = if (p.accentColor == "auto") autoAccent(ctx, dark) else parse(p.accentColor, 0xFF1A73E8.toInt())
            return KbTheme(
                background = bg, key = key, keySpecial = special,
                keyPressed = if (dark) Color.argb(90, 255, 255, 255) else Color.argb(220, 255, 255, 255),
                text = text, hint = withAlpha(text, 150), accent = accent,
                onAccent = if (lum(accent) > 0.6) Color.BLACK else Color.WHITE,
                popup = if (dark) Color.argb(235, 44, 46, 52) else Color.argb(245, 255, 255, 255), popupText = text,
                stripText = text, divider = withAlpha(text, 40), isDark = dark, borders = true,
                backgroundImage = img, bgDim = p.bgDim, glass = true, glassBlur = blur, blurredImage = blurred(img),
            )
        }

        private fun build(ctx: Context, p: Prefs, bg: Int, key0: Int, special0: Int, text: Int, accent: Int): KbTheme {
            val dark = lum(bg) < 0.5
            val alpha = (p.keyAlpha * 255 / 100)
            val key = withAlpha(key0, alpha)
            val special = withAlpha(special0, alpha)
            val pressed = withAlpha(shade(key0, if (dark) 0.18f else -0.14f), 255)
            val hint = withAlpha(text, 150)
            val onAccent = if (lum(accent) > 0.6) Color.BLACK else Color.WHITE
            val popup = if (dark) shade(key0, 0.1f) else Color.WHITE
            return KbTheme(
                background = bg, key = key, keySpecial = special, keyPressed = pressed, text = text, hint = hint,
                accent = accent, onAccent = onAccent, popup = withAlpha(popup, 255), popupText = text,
                stripText = text, divider = withAlpha(text, 40), isDark = dark, borders = p.keyBorders,
                backgroundImage = loadBg(ctx), bgDim = p.bgDim,
            )
        }
    }
}
