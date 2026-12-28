/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.search

/**
 * Text folded for searching: lowercase and without accents, one character for one, so that a position in the folded
 * text is the same in the original (a match found in the folded text is highlighted in the original). In common code
 * (no `java.text.Normalizer`): a table of the letters of Latin-1, Latin Extended-A and B, Greek and Cyrillic and Latin
 * Extended Additional (Vietnamese) to their base letter (`é` → `e`, `Ł` → `l`, `ά` → `α`, `ё` → `е`), the ligatures
 * and letters written with two to their first (`æ` → `a`, `œ` → `o`, `ß` → `s`, `ﬁ` → `f`: one character must stay
 * one), the others lowercased only. A letter stays a letter and anything else stays as it is, so the words of the
 * folded text are those of the original. Generated from the Unicode names and decompositions of the characters.
 *
 * @author Luc Girardin
 */
object TextFolding {
    /** [text] lowercase and without accents, of the same length. */
    fun fold(text: CharSequence): String {
        val chars = CharArray(text.length)
        var changed = false
        for (i in chars.indices) {
            val c = text[i]
            val f = fold(c)
            if (f != c) changed = true
            chars[i] = f
        }
        return if (!changed && text is String) text else chars.concatToString()
    }

    /** [c] lowercase and without accent. */
    fun fold(c: Char): Char {
        val code = c.code
        return when {
            code < 0x80 -> if (c in 'A'..'Z') (code + 32).toChar() else c
            code < 0xC0 -> c
            code < 0x250 -> LATIN[code - 0xC0]
            code in 0x370 until 0x500 -> GREEK_CYRILLIC[code - 0x370]
            code in 0x1E00 until 0x1F00 -> LATIN_ADDITIONAL[code - 0x1E00]
            code in 0xFB00..0xFB06 -> if (code >= 0xFB05) 's' else 'f'
            else -> lowercaseLetter(c)
        }
    }

    /**
     * [c] lowercase if it is a letter: on JavaScript, lowercaseChar is the browser's (a newer Unicode) and isLetter
     * Kotlin's tables (an older one), so a letter that Kotlin does not know (U+1C89, Cyrillic Tje of Unicode 16) would
     * be changed while not a letter.
     */
    private fun lowercaseLetter(c: Char): Char {
        val l = c.lowercaseChar()
        return if (l != c && c.isLetter()) l else c
    }

    // U+00C0 to U+024F
    private const val LATIN: String = "aaaaaaaceeeeiiiidnooooo\u00d7ouuuuytsaaaaaaaceeeeiiiidnooooo\u00f7ouuuuytyaaaaaaccccccccddddeeeeeeee" +
        "eegggggggghhhhiiiiiiiiiiiijjkkkllllllllllnnnnnnnnnoooooooorrrrrrssssssssttttttuuuuuuuuuuuuwwyyyzzzzz" +
        "zsbbbb\u0185\u0185\u0254ccdddd\u018d\u01dd\u0259\u025bffg\u0263h\u0269ikkl\u019b\u026fnnooooopp\u0280" +
        "\u01a8\u01a8\u0283\u01aattttuu\u028avyyzz\u0292\u01b9\u01b9\u01ba\u01bb\u01bd\u01bd\u01be\u01bf\u01c0" +
        "\u01c1\u01c2\u01c3dddlllnnnaaiioouuuuuuuuuu\u01ddaaaaaaggggkkoooo\u0292\u0292jdddggh\u01bfnnaaaaooaa" +
        "aaeeeeiiiioooorrrruuuusstt\u021d\u021dhhndoozzaaeeooooooooyylntj\u0238\u0239accltsz\u0242\u0242b\u0289" +
        "\u028ceejjqqrryy"

    // U+0370 to U+04FF
    private const val GREEK_CYRILLIC: String = "\u0371\u0371\u0373\u0373\u02b9\u0375\u0377\u0377\u0378\u0379\u037a\u037b\u037c\u037d\u037e\u03f3\u0380" +
        "\u0381\u0382\u0383\u0384\u0385\u03b1\u0387\u03b5\u03b7\u03b9\u038b\u03bf\u038d\u03c5\u03c9\u03b9\u03b1" +
        "\u03b2\u03b3\u03b4\u03b5\u03b6\u03b7\u03b8\u03b9\u03ba\u03bb\u03bc\u03bd\u03be\u03bf\u03c0\u03c1\u03a2" +
        "\u03c3\u03c4\u03c5\u03c6\u03c7\u03c8\u03c9\u03b9\u03c5\u03b1\u03b5\u03b7\u03b9\u03c5\u03b1\u03b2\u03b3" +
        "\u03b4\u03b5\u03b6\u03b7\u03b8\u03b9\u03ba\u03bb\u03bc\u03bd\u03be\u03bf\u03c0\u03c1\u03c3\u03c3\u03c4" +
        "\u03c5\u03c6\u03c7\u03c8\u03c9\u03b9\u03c5\u03bf\u03c5\u03c9\u03d7\u03d0\u03d1\u03d2\u03d2\u03d2\u03d5" +
        "\u03d6\u03d7\u03d9\u03d9\u03db\u03db\u03dd\u03dd\u03df\u03df\u03e1\u03e1\u03e3\u03e3\u03e5\u03e5\u03e7" +
        "\u03e7\u03e9\u03e9\u03eb\u03eb\u03ed\u03ed\u03ef\u03ef\u03f0\u03f1\u03f2\u03f3\u03b8\u03f5\u03f6\u03f8" +
        "\u03f8\u03f2\u03fb\u03fb\u03fc\u037b\u037c\u037d\u0435\u0435\u0452\u0433\u0454\u0455\u0456\u0456\u0458" +
        "\u0459\u045a\u045b\u043a\u0438\u0443\u045f\u0430\u0431\u0432\u0433\u0434\u0435\u0436\u0437\u0438\u0438" +
        "\u043a\u043b\u043c\u043d\u043e\u043f\u0440\u0441\u0442\u0443\u0444\u0445\u0446\u0447\u0448\u0449\u044a" +
        "\u044b\u044c\u044d\u044e\u044f\u0430\u0431\u0432\u0433\u0434\u0435\u0436\u0437\u0438\u0438\u043a\u043b" +
        "\u043c\u043d\u043e\u043f\u0440\u0441\u0442\u0443\u0444\u0445\u0446\u0447\u0448\u0449\u044a\u044b\u044c" +
        "\u044d\u044e\u044f\u0435\u0435\u0452\u0433\u0454\u0455\u0456\u0456\u0458\u0459\u045a\u045b\u043a\u0438" +
        "\u0443\u045f\u0461\u0461\u0463\u0463\u0465\u0465\u0467\u0467\u0469\u0469\u046b\u046b\u046d\u046d\u046f" +
        "\u046f\u0471\u0471\u0473\u0473\u0475\u0475\u0475\u0475\u0479\u0479\u047b\u047b\u047d\u047d\u047f\u047f" +
        "\u0481\u0481\u0482\u0483\u0484\u0485\u0486\u0487\u0488\u0489\u048b\u048b\u048d\u048d\u048f\u048f\u0491" +
        "\u0491\u0493\u0493\u0495\u0495\u0497\u0497\u0499\u0499\u049b\u049b\u049d\u049d\u049f\u049f\u04a1\u04a1" +
        "\u04a3\u04a3\u04a5\u04a5\u04a7\u04a7\u04a9\u04a9\u04ab\u04ab\u04ad\u04ad\u04af\u04af\u04b1\u04b1\u04b3" +
        "\u04b3\u04b5\u04b5\u04b7\u04b7\u04b9\u04b9\u04bb\u04bb\u04bd\u04bd\u04bf\u04bf\u04cf\u0436\u0436\u04c4" +
        "\u04c4\u04c6\u04c6\u04c8\u04c8\u04ca\u04ca\u04cc\u04cc\u04ce\u04ce\u04cf\u0430\u0430\u0430\u0430\u04d5" +
        "\u04d5\u0435\u0435\u04d9\u04d9\u04d9\u04d9\u0436\u0436\u0437\u0437\u04e1\u04e1\u0438\u0438\u0438\u0438" +
        "\u043e\u043e\u04e9\u04e9\u04e9\u04e9\u044d\u044d\u0443\u0443\u0443\u0443\u0443\u0443\u0447\u0447\u04f7" +
        "\u04f7\u044b\u044b\u04fb\u04fb\u04fd\u04fd\u04ff\u04ff"

    // U+1E00 to U+1EFF
    private const val LATIN_ADDITIONAL: String = "aabbbbbbccddddddddddeeeeeeeeeeffgghhhhhhhhhhiiiikkkkkkllllllllmmmmmmnnnnnnnnoooooooopppprrrrrrrrssss" +
        "ssssssttttttttuuuuuuuuuuvvvvwwwwwwwwwwxxxxyyzzzzzzhtwyassss\u1e9faaaaaaaaaaaaaaaaaaaaaaaaeeeeeeeeeee" +
        "eeeeeiiiioooooooooooooooooooooooouuuuuuuuuuuuuuyyyyyyyy\u1efb\u1efb\u1efd\u1efdyy"
}
