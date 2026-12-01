package com.hboard.keyboard

object Codes {
    const val SHIFT = -1
    const val SYMBOLS = -2
    const val ALPHA = -3
    const val ENTER = -4
    const val DELETE = -5
    const val EMOJI = -6
    const val GLOBE = -7
    const val SYMBOLS2 = -8
    const val NUMPAD = -9
    const val SPACE = 32
    const val TEXT = 0 // outputs key.text
}

enum class KeyKind { LETTER, CHAR, FUNCTION, SPACE, ENTER }

class Key(
    val label: String,
    val code: Int = Codes.TEXT,
    val width: Float = 1f,
    val kind: KeyKind = KeyKind.CHAR,
    val popup: List<String> = emptyList(),
    val hint: String? = null,
    val text: String = label,
) {
    // Geometry, assigned by KeyboardView
    var x = 0f; var y = 0f; var w = 0f; var h = 0f
    val cx get() = x + w / 2
    val cy get() = y + h / 2
    val isLetter get() = kind == KeyKind.LETTER
    fun contains(px: Float, py: Float) = px >= x && px < x + w && py >= y && py < y + h
}

class KbRow(val keys: List<Key>, val heightFactor: Float = 1f)

class KbLayout(val id: String, val rows: List<KbRow>) {
    val allKeys: List<Key> get() = rows.flatMap { it.keys }
}

object Layouts {
    private val accentPopups = mapOf(
        'a' to listOf("á", "ã", "à", "â", "ä", "å", "æ", "ª"),
        'e' to listOf("é", "ê", "è", "ë", "ē", "€"),
        'i' to listOf("í", "î", "ì", "ï"),
        'o' to listOf("ó", "õ", "ô", "ò", "ö", "ø", "œ", "º"),
        'u' to listOf("ú", "ü", "ù", "û"),
        'c' to listOf("ç", "ć", "č", "©"),
        'n' to listOf("ñ", "ń"),
        's' to listOf("ß", "š", "$"),
        'y' to listOf("ý", "ÿ"),
        'z' to listOf("ž", "ź"),
        'l' to listOf("ł"),
        'r' to listOf("®"),
        't' to listOf("™", "þ"),
        'd' to listOf("ð"),
        'g' to listOf("ğ"),
    )

    // Symbols revealed on long press, the way Gboard shows them in the corner of each key.
    private val longPressSymbols = mapOf(
        'q' to "1", 'w' to "2", 'e' to "3", 'r' to "4", 't' to "5", 'y' to "6", 'u' to "7", 'i' to "8", 'o' to "9", 'p' to "0",
        'a' to "@", 's' to "#", 'd' to "$", 'f' to "_", 'g' to "&", 'h' to "-", 'j' to "+", 'k' to "(", 'l' to ")",
        'z' to "*", 'x' to "\"", 'c' to "'", 'v' to ":", 'b' to ";", 'n' to "!", 'm' to "?",
    )

    private fun letter(c: Char, hintMode: String): Key {
        val sym = longPressSymbols[c]
        val hints = hintMode == "all" || hintMode == "numbers" && sym != null && sym[0].isDigit()
        val pop = buildList {
            if (sym != null) add(sym)
            addAll(accentPopups[c] ?: emptyList())
        }
        return Key(c.toString(), Codes.TEXT, 1f, KeyKind.LETTER, pop, if (hints) sym else null)
    }

    private fun bottomRow(p: Prefs, mode: String, isEmailOrUrl: Int): KbRow {
        val keys = mutableListOf<Key>()
        val leftLabel = if (mode == "alpha") "?123" else "ABC"
        keys += Key(leftLabel, if (mode == "alpha") Codes.SYMBOLS else Codes.ALPHA, 1.5f, KeyKind.FUNCTION)
        var spaceW = 10f - 1.5f - 1.5f - 1f  // ?123, enter and the period key
        when (isEmailOrUrl) {
            1 -> { keys += Key("@", width = 1f, popup = listOf("_", "-", "+")); spaceW -= 1f }
            2 -> { keys += Key("/", width = 1f, popup = listOf(":", "-", "_")); spaceW -= 1f }
            else -> { keys += Key(",", width = 1f, popup = listOf(";", ":", "!", "?")); spaceW -= 1f }
        }
        if (p.emojiKey) { keys += Key("emoji", Codes.EMOJI, 1f, KeyKind.FUNCTION); spaceW -= 1f }
        if (p.globeKey && p.languages.size > 1) { keys += Key("globe", Codes.GLOBE, 1f, KeyKind.FUNCTION); spaceW -= 1f }
        val space = Key(" ", Codes.SPACE, spaceW, KeyKind.SPACE)
        keys += space
        keys += when (isEmailOrUrl) {
            1, 2 -> Key(".", width = 1f, popup = listOf(".com", ".com.br", ".net", ".org", ".br"))
            else -> Key(".", width = 1f, popup = listOf("?", "!", ",", "…", ":", ";", "-", "'", "\"", "#", "%", "&", "(", ")", "/", "@"))
        }
        keys += Key("enter", Codes.ENTER, 1.5f, KeyKind.ENTER)
        return KbRow(keys)
    }

    private fun numberRow(): KbRow = KbRow(
        "1234567890".map { c ->
            val pop = when (c) {
                '1' -> listOf("¹", "½", "⅓", "¼"); '2' -> listOf("²", "⅔"); '3' -> listOf("³", "¾"); '0' -> listOf("ⁿ", "∅")
                else -> emptyList()
            }
            Key(c.toString(), popup = pop)
        }, 0.85f,
    )

    /** mode: alpha, symbols, symbols2, numpad, phone. fieldKind: 0 normal, 1 email, 2 url */
    fun build(p: Prefs, mode: String, fieldKind: Int): KbLayout {
        val hints = p.hintMode
        return when (mode) {
            "symbols" -> KbLayout(
                "symbols", listOf(
                    KbRow("1234567890".map { c ->
                        Key(c.toString(), popup = when (c) { '1' -> listOf("¹", "½", "⅓", "¼"); '2' -> listOf("²", "⅔"); '3' -> listOf("³", "¾"); '0' -> listOf("ⁿ", "∅"); else -> emptyList() })
                    }),
                    KbRow(listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/").map { s ->
                        Key(s, popup = when (s) {
                            "$" -> listOf("€", "£", "¥", "¢", "₩", "₹", "₽", "₿"); "-" -> listOf("–", "—", "·"); "+" -> listOf("±")
                            "(" -> listOf("<", "{", "["); ")" -> listOf(">", "}", "]"); "&" -> listOf("§"); "_" -> listOf("|")
                            else -> emptyList()
                        })
                    }),
                    KbRow(listOf(Key("=\\<", Codes.SYMBOLS2, 1.5f, KeyKind.FUNCTION)) +
                        listOf("*", "\"", "'", ":", ";", "!", "?").map { s ->
                            Key(s, popup = when (s) {
                                "*" -> listOf("†", "‡", "★"); "\"" -> listOf("“", "”", "„", "«", "»"); "'" -> listOf("‘", "’", "‚", "‹", "›")
                                "!" -> listOf("¡"); "?" -> listOf("¿", "‽"); else -> emptyList()
                            })
                        } + Key("del", Codes.DELETE, 1.5f, KeyKind.FUNCTION)),
                    bottomRow(p, "symbols", fieldKind),
                ),
            )
            "symbols2" -> KbLayout(
                "symbols2", listOf(
                    KbRow(listOf("~", "`", "|", "•", "√", "π", "÷", "×", "¶", "∆").map { Key(it) }),
                    KbRow(listOf("£", "¢", "€", "¥", "^", "°", "=", "{", "}", "\\").map { Key(it, popup = if (it == "°") listOf("′", "″") else emptyList()) }),
                    KbRow(listOf(Key("?123", Codes.SYMBOLS, 1.5f, KeyKind.FUNCTION)) +
                        listOf("%", "©", "®", "™", "✓", "[", "]").map { Key(it, popup = if (it == "%") listOf("‰", "℅") else emptyList()) } +
                        Key("del", Codes.DELETE, 1.5f, KeyKind.FUNCTION)),
                    bottomRow(p, "symbols", fieldKind),
                ),
            )
            "numpad", "phone" -> {
                val phone = mode == "phone"
                fun n(s: String, extra: String = "") = Key(s, width = 1f, hint = extra.ifEmpty { null }, popup = if (extra.isNotEmpty()) extra.map { it.toString() } else emptyList())
                KbLayout(
                    mode, listOf(
                        KbRow(listOf(n("1"), n("2", if (phone) "ABC" else ""), n("3", if (phone) "DEF" else ""), Key(if (phone) "-" else "-", width = 0.8f, popup = listOf("+", "*", "/")))),
                        KbRow(listOf(n("4", if (phone) "GHI" else ""), n("5", if (phone) "JKL" else ""), n("6", if (phone) "MNO" else ""), Key(if (phone) "+" else ",", width = 0.8f, popup = if (phone) listOf("(", ")") else listOf(".")))),
                        KbRow(listOf(n("7", if (phone) "PQRS" else ""), n("8", if (phone) "TUV" else ""), n("9", if (phone) "WXYZ" else ""), Key("del", Codes.DELETE, 0.8f, KeyKind.FUNCTION))),
                        KbRow(listOf(
                            if (phone) Key("*", popup = listOf("#", "(", ")", "/", "N", ";", "pausa")) else Key("?123", Codes.SYMBOLS, 1f, KeyKind.FUNCTION),
                            Key("0", popup = if (phone) listOf("+") else emptyList()),
                            if (phone) Key("#") else Key(".", popup = listOf(",")),
                            Key("enter", Codes.ENTER, 0.8f, KeyKind.ENTER),
                        )),
                    ),
                )
            }
            else -> {
                val rows = mutableListOf<KbRow>()
                if (p.numberRow) rows += numberRow()
                rows += KbRow("qwertyuiop".map { letter(it, hints) })
                val r2 = "asdfghjkl".map { letter(it, hints) }.toMutableList()
                if (p.cedillaKey) {
                    r2 += Key("ç", Codes.TEXT, 1f, KeyKind.LETTER)
                    rows += KbRow(r2)
                } else {
                    // Half-key padding on both sides like Gboard; taps in the padding hit the edge letters.
                    rows += KbRow(r2)
                }
                rows += KbRow(listOf(Key("shift", Codes.SHIFT, 1.5f, KeyKind.FUNCTION)) + "zxcvbnm".map { letter(it, hints) } + Key("del", Codes.DELETE, 1.5f, KeyKind.FUNCTION))
                rows += bottomRow(p, "alpha", fieldKind)
                KbLayout("alpha", rows)
            }
        }
    }
}
