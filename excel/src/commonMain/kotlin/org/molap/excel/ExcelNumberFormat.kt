/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import kotlin.math.abs
import kotlin.math.floor

/**
 * The number format of a cell, by its index and its code ("0.00", "m/d/yy"...): whether its numbers are dates, and how
 * Excel shows them, as the DataFormatter of Apache POI does for the CSV output of a workbook (its emulateCSV), for the
 * column names and the columns of text. The usual formats are followed (General, decimals, grouping, percentages,
 * scientific notation, literal text, dates and times), not all of them: a fraction is shown as General.
 *
 * @author Luc Girardin
 */
internal class ExcelNumberFormat(val index: Int, val code: String) {
    /** Whether the numbers of this format are dates, as POI's DateUtil.isADateFormat decides. */
    val isDate: Boolean = isDateFormat(index, code)

    /** The number [value] as Excel shows it with this format. */
    fun format(value: Double, date1904: Boolean): String {
        if (!value.isFinite()) return general(value)
        if (code.isBlank()) return javaString(value)
        if (code.equals("General", ignoreCase = true) || code == "@") return general(value)
        val valid = isValidDate(value)
        // A negative elapsed time ([h]:mm) is shown with a minus sign
        if (value < 0 && isDate && code.indexOf(';') < 0 && ELAPSED.containsMatchIn(code) && isValidDate(-value)) return "-" + formatDate(-value, date1904)
        if (isDate && valid) return formatDate(value, date1904)
        // A date Excel cannot show (negative, or past 9999): a number
        if (!valid && isDateFormat(-1, code)) return general(value)
        return formatNumber(value) ?: general(value)
    }

    private fun formatNumber(value: Double): String? {
        var sections = sections(code)
        // As POI for CSV, a zero shows nothing for the # of a format of one or two sections ("#,###" shows ",")
        if (sections.size < 3 && value == 0.0 && code.contains('#') && !code.contains('0')) {
            val stripped = code.replace("#", "")
            if (stripped.isBlank()) return general(value)
            sections = sections(stripped)
        }
        val (section, signed) = when {
            value < 0 && sections.size >= 2 -> sections[1] to abs(value)
            value == 0.0 && sections.size >= 3 -> sections[2] to value
            else -> sections[0] to value
        }
        // The formats of three or four sections are shown by POI's CellFormat, which writes a fill (*x) three times
        val stripped = stripBrackets(section)
        if (stripped.contains('/')) return formatFraction(signed, stripped)
        return NumberPattern.of(stripped, fill = sections.size >= 3)?.format(signed)
    }

    private fun formatDate(value: Double, date1904: Boolean): String {
        val tokens = dateTokens(stripBrackets(sections(code)[0], keepElapsed = true))
        // Rounded to the second, or to the fractions of seconds shown
        val digits = tokens.firstOrNull { it.kind == FRACTION }?.text?.length?.minus(1) ?: 0
        val unit = when (digits) {
            0 -> 1000L
            1 -> 100L
            2 -> 10L
            else -> 1L
        }
        val millis = (excelDateMillis(value, date1904) + unit / 2).floorDiv(unit) * unit
        val twelveHours = tokens.any { it.kind == AM_PM }
        val day = millis.floorDiv(DAY_MILLIS)
        val inDay = millis - day * DAY_MILLIS
        val (year, month, dayOfMonth) = civil(day)
        val out = StringBuilder()
        for ((i, token) in tokens.withIndex()) {
            val count = token.text.length
            when (token.kind) {
                LITERAL -> out.append(token.text)
                YEAR -> out.append(if (count == 2) pad(year % 100, 2) else year.toString())
                MONTH -> if (isMinute(tokens, i)) {
                    out.append(pad((inDay / 60_000 % 60).toInt(), minOf(count, 2)))
                } else {
                    out.append(
                        when (count) {
                            1, 2 -> pad(month, count)
                            3 -> MONTHS[month - 1].take(3)
                            4 -> MONTHS[month - 1]
                            else -> MONTHS[month - 1].take(1)
                        },
                    )
                }
                DAY -> out.append(
                    when (count) {
                        1, 2 -> pad(dayOfMonth, count)
                        3 -> DAYS[(day + 4).mod(7)].take(3)
                        else -> DAYS[(day + 4).mod(7)]
                    },
                )
                HOUR -> {
                    val hour = (inDay / 3_600_000).toInt()
                    out.append(pad(if (twelveHours) (hour + 11) % 12 + 1 else hour, minOf(count, 2)))
                }
                SECOND -> out.append(pad((inDay / 1000 % 60).toInt(), minOf(count, 2)))
                FRACTION -> out.append('.').append(pad((inDay % 1000).toInt(), 3).take(count - 1))
                ELAPSED_HOURS -> out.append(pad(floor(value * 24).toLong(), count))
                ELAPSED_MINUTES -> out.append(pad(floor(value * 1440).toLong(), count))
                ELAPSED_SECONDS -> out.append(pad(floor(value * 86400).toLong(), count))
                AM_PM -> {
                    val pm = inDay >= 12 * 3_600_000L
                    out.append(
                        if (token.text.length == 3) {
                            // A/P, in the case it is written in
                            val letter = if (pm) 'P' else 'A'
                            if (token.text[0].isLowerCase()) letter.lowercaseChar() else letter
                        } else {
                            if (pm) "PM" else "AM"
                        },
                    )
                }
            }
        }
        return out.toString()
    }

    /**
     * A fraction ("# ?/?", "?/8"), as POI's FractionFormat shows it: the whole part and the closest fraction of at most
     * as many digits as the denominator has placeholders, or of the denominator written; without a whole part, an
     * improper fraction.
     */
    private fun formatFraction(value: Double, section: String): String? {
        val chunk = FRACTION_STRIPPER.replace(section.replace('?', '#'), " ").replace(Regex(" +"), " ")
        val match = FRACTION_PATTERN.find(chunk) ?: return null
        val wholePart = match.groupValues[1].isNotEmpty()
        val denominatorFormat = match.groupValues[3]
        val exact = denominatorFormat.toIntOrNull()?.takeIf { it > 0 }
        val maxDenominator = if (exact == null && denominatorFormat.startsWith("#")) pow10(minOf(denominatorFormat.length, 4)) else -1
        val negative = value < 0
        val absolute = abs(value)
        val whole = floor(absolute)
        val fraction = absolute - whole
        if (absolute == 0.0) return "0"
        val wholeText = Decimal.of(whole).integerDigits().ifEmpty { "0" }
        val sign = if (negative) "-" else ""
        if (fraction == 0.0) return sign + wholeText
        val (numerator, denominator) = when {
            exact != null -> kotlin.math.round(fraction * exact).toLong() to exact.toLong()
            maxDenominator > 0 -> closestFraction(fraction, maxDenominator)
            else -> kotlin.math.round(fraction * 100).toLong() to 100L
        }
        if (!wholePart) return sign + (whole.toLong() * denominator + numerator) + "/" + denominator
        return when {
            numerator == 0L -> sign + wholeText
            numerator == denominator -> sign + Decimal.of(whole + 1).integerDigits()
            whole > 0 -> "$sign$wholeText $numerator/$denominator"
            else -> "$sign$numerator/$denominator"
        }
    }

    override fun toString(): String = "$index: $code"

    companion object {
        /** The formats built into Excel, by index, as POI's BuiltinFormats lists them. */
        private val BUILTIN = arrayOf(
            "General", "0", "0.00", "#,##0", "#,##0.00",
            "\"$\"#,##0_);(\"$\"#,##0)", "\"$\"#,##0_);[Red](\"$\"#,##0)",
            "\"$\"#,##0.00_);(\"$\"#,##0.00)", "\"$\"#,##0.00_);[Red](\"$\"#,##0.00)",
            "0%", "0.00%", "0.00E+00", "# ?/?", "# ??/??",
            "m/d/yy", "d-mmm-yy", "d-mmm", "mmm-yy", "h:mm AM/PM", "h:mm:ss AM/PM", "h:mm", "h:mm:ss", "m/d/yy h:mm",
            // 23 to 36 are the dates of East Asian versions of Excel, which POI does not know (nor this reader)
            "General", "General", "General", "General", "General", "General", "General",
            "General", "General", "General", "General", "General", "General", "General",
            "#,##0_);(#,##0)", "#,##0_);[Red](#,##0)", "#,##0.00_);(#,##0.00)", "#,##0.00_);[Red](#,##0.00)",
            "_(* #,##0_);_(* (#,##0);_(* \"-\"_);_(@_)", "_(\"$\"* #,##0_);_(\"$\"* (#,##0);_(\"$\"* \"-\"_);_(@_)",
            "_(* #,##0.00_);_(* (#,##0.00);_(* \"-\"??_);_(@_)", "_(\"$\"* #,##0.00_);_(\"$\"* (#,##0.00);_(\"$\"* \"-\"??_);_(@_)",
            "mm:ss", "[h]:mm:ss", "mm:ss.0", "##0.0E+0", "@",
        )

        /** The format of [index], [code] if the workbook defines it, else the built-in one ("" if none). */
        fun of(index: Int, code: String?): ExcelNumberFormat = ExcelNumberFormat(index, code ?: BUILTIN.getOrNull(index) ?: "")

        const val DAY_MILLIS = 86_400_000L

        /** The last day Excel can show, 9999-12-31. */
        private const val MAX_DATE = 2958465

        fun isValidDate(value: Double): Boolean = value > -Double.MIN_VALUE && value < MAX_DATE + 1

        /**
         * The date of an Excel serial number as milliseconds since 1970 at UTC, its time of day rounded to the
         * millisecond, as POI's DateUtil.getJavaDate: the 1900 date system counts the 29 February 1900 that never was.
         */
        fun excelDateMillis(value: Double, date1904: Boolean): Long {
            val wholeDays = floor(value).toInt()
            val millisInDay = ((value - wholeDays) * DAY_MILLIS + 0.5).toLong()
            val epochDay = when {
                date1904 -> wholeDays - 24107L
                wholeDays < 61 -> wholeDays - 25568L
                else -> wholeDays - 25569L
            }
            return epochDay * DAY_MILLIS + millisInDay
        }

        private val FRACTION_STRIPPER = Regex("(\"[^\"]*\")|([^ ?#\\d/]+)")
        private val FRACTION_PATTERN = Regex("(?:(?<![#\\d])([#\\d]+)\\s+)?(?<!#)(#+)\\s*/\\s*([#\\d]+)")

        private fun pow10(n: Int): Int {
            var result = 1
            repeat(n) { result *= 10 }
            return result
        }

        /**
         * The convergent of the continued fraction of [value] (between 0 and 1) of the largest denominator below
         * [maxDenominator], as POI's SimpleFraction.buildFractionMaxDenominator.
         */
        private fun closestFraction(value: Double, maxDenominator: Int): Pair<Long, Long> {
            var r0 = value
            var a0 = floor(r0).toLong()
            var p0 = 1L
            var q0 = 0L
            var p1 = a0
            var q1 = 1L
            var p2: Long
            var q2: Long
            var n = 0
            while (true) {
                n++
                val r1 = 1.0 / (r0 - a0)
                if (!r1.isFinite() || r1 > 1E15) return p1 to q1
                val a1 = floor(r1).toLong()
                p2 = a1 * p1 + p0
                q2 = a1 * q1 + q0
                if (q2 > maxDenominator && q1 < maxDenominator) return p1 to q1
                val convergent = p2.toDouble() / q2
                if (n < 100 && convergent != value && q2 < maxDenominator) {
                    p0 = p1
                    p1 = p2
                    q0 = q1
                    q1 = q2
                    a0 = a1
                    r0 = r1
                } else {
                    break
                }
            }
            return if (q2 < maxDenominator) p2 to q2 else p1 to q1
        }

        private val ELAPSED_ONLY = Regex("^\\[([hH]+|[mM]+|[sS]+)\\]$")
        private val DB_NUM = Regex("^\\[DBNum([123])\\]")
        private val LOCALE_PREFIX = Regex("^\\[\\$-.*?\\]")
        private val ELAPSED = Regex("\\[([hH]+|[mM]+|[sS]+)\\]")
        private val COLOR_PREFIX = Regex("^\\[[a-zA-Z]+\\]")
        private val DATE_LETTER = Regex("[yYmMdDhHsS]")
        private val DATE_ONLY = Regex("^[\\[\\]yYmMdDhHsS\\-T/年月日时時分秒,. :\"\\\\]+0* ?[ampAMP/]*$")

        /** Whether [code] is a date format, as POI's DateUtil.isADateFormat decides (14 to 22 and 45 to 47 are built in). */
        fun isDateFormat(index: Int, code: String): Boolean {
            if (index in 14..22 || index in 45..47) return true
            if (code.isEmpty()) return false
            val sb = StringBuilder(code.length)
            var i = 0
            while (i < code.length) {
                val c = code[i]
                if (i < code.length - 1) {
                    val next = code[i + 1]
                    if (c == '\\') {
                        if (next == '-' || next == ',' || next == '.' || next == ' ' || next == '\\') {
                            i++
                            continue
                        }
                        if (next.isLetter()) {
                            // an escaped letter is literal text, not a date letter
                            i += 2
                            continue
                        }
                    } else if (c == '"') {
                        val end = code.indexOf('"', i + 1)
                        if (end > 0) {
                            // the date letters of quoted text are kept ("mm"/"dd"/"yy" is a date)
                            sb.append('"')
                            for (k in i + 1 until end) {
                                if (code[k] in "yYmMdDhHsS") sb.append(code[k])
                            }
                            sb.append('"')
                            i = end + 1
                            continue
                        }
                    } else if (c == ';' && next == '@') {
                        i += 2
                        continue
                    }
                }
                sb.append(c)
                i++
            }
            var fs = sb.toString()
            if (ELAPSED_ONLY.matches(fs)) return true
            fs = DB_NUM.replace(fs, "")
            fs = LOCALE_PREFIX.replace(fs, "")
            fs = DB_NUM.replace(fs, "")
            fs = fs.replace("上午/下午", "")
            fs = ELAPSED.replace(fs, "$1")
            fs = COLOR_PREFIX.replace(fs, "")
            val separator = fs.indexOf(';')
            if (0 < separator && separator < fs.length - 1) fs = fs.substring(0, separator)
            if (!DATE_LETTER.containsMatchIn(fs)) return false
            return DATE_ONLY.matches(fs)
        }

        /**
         * A number as Excel's General format shows it, as POI's ExcelGeneralNumberFormat: whole numbers in full, others
         * with up to 10 significant digits, scientific notation from 10^11 and below 10^-9.
         */
        fun general(value: Double): String {
            if (value.isNaN()) return "NaN"
            if (value.isInfinite()) return if (value > 0) "∞" else "-∞"
            val sign = if (value < 0) "-" else ""
            val absolute = abs(value)
            val decimal = Decimal.of(absolute)
            return when {
                absolute >= 1E11 || (absolute < 1E-9 && absolute > 0) -> sign + scientific(decimal)
                floor(value) == value || absolute >= 1E10 -> sign + decimal.round(0).integerDigits().ifEmpty { "0" }
                else -> {
                    // up to 10 significant digits, then up to 10 decimals ("#.##########", which Java shows as "0.##########")
                    val rounded = decimal.roundSignificant(10).round(10)
                    val fraction = rounded.fractionDigits(10).trimEnd('0')
                    sign + rounded.integerDigits().ifEmpty { "0" } + (if (fraction.isEmpty()) "" else ".$fraction")
                }
            }
        }

        /** "0.#####E0", with the sign of the exponent: 1.23457E+11, 1E-10. */
        private fun scientific(decimal: Decimal): String {
            if (decimal.isZero) return "0E+0"
            val rounded = decimal.roundSignificant(6)
            val exponent = rounded.point - 1
            val digits = rounded.digits
            val fraction = digits.drop(1).trimEnd('0')
            return digits.take(1) + (if (fraction.isEmpty()) "" else ".$fraction") + "E" + (if (exponent < 0) "-" else "+") + abs(exponent)
        }

        /** As Java's Double.toString, which POI shows for a number without a format. */
        private fun javaString(value: Double): String {
            val sign = if (value < 0) "-" else ""
            val decimal = Decimal.of(abs(value))
            if (decimal.isZero) return sign + "0.0"
            val absolute = abs(value)
            return if (absolute >= 1E-3 && absolute < 1E7) {
                sign + decimal.integerDigits().ifEmpty { "0" } + "." + decimal.fractionDigits(Int.MAX_VALUE).ifEmpty { "0" }
            } else {
                val fraction = decimal.digits.drop(1)
                sign + decimal.digits.take(1) + "." + fraction.ifEmpty { "0" } + "E" + (decimal.point - 1)
            }
        }

        /** The sections of a format, separated by semicolons outside quoted text. */
        fun sections(code: String): List<String> {
            val sections = ArrayList<String>(4)
            var start = 0
            var i = 0
            while (i < code.length) {
                when (code[i]) {
                    '"' -> {
                        val end = code.indexOf('"', i + 1)
                        i = if (end < 0) code.length else end
                    }
                    '\\' -> i++
                    ';' -> {
                        sections.add(code.substring(start, i))
                        start = i + 1
                    }
                }
                i++
            }
            sections.add(code.substring(minOf(start, code.length)))
            return sections
        }

        /**
         * The section without its colors ([Red]), conditions ([>100]) and locales ([$-409]), the currency of a locale
         * ([$€-407]) kept as literal text; elapsed times ([h]) are kept if asked.
         */
        private fun stripBrackets(section: String, keepElapsed: Boolean = false): String {
            if (section.indexOf('[') < 0) return section
            val out = StringBuilder(section.length)
            var i = 0
            while (i < section.length) {
                val c = section[i]
                if (c == '"') {
                    val end = section.indexOf('"', i + 1)
                    val to = if (end < 0) section.length else end + 1
                    out.append(section, i, to)
                    i = to
                    continue
                }
                if (c == '\\' && i + 1 < section.length) {
                    out.append(section, i, i + 2)
                    i += 2
                    continue
                }
                if (c == '[') {
                    val end = section.indexOf(']', i + 1)
                    if (end > 0) {
                        val inside = section.substring(i + 1, end)
                        if (inside.startsWith("$")) {
                            val symbol = inside.substring(1).substringBefore('-')
                            if (symbol.isNotEmpty()) out.append('"').append(symbol).append('"')
                        } else if (keepElapsed && ELAPSED.matches("[$inside]")) {
                            out.append(section, i, end + 1)
                        }
                        i = end + 1
                        continue
                    }
                }
                out.append(c)
                i++
            }
            return out.toString()
        }

        private const val LITERAL = 0
        private const val YEAR = 1
        private const val MONTH = 2
        private const val DAY = 3
        private const val HOUR = 4
        private const val SECOND = 5
        private const val FRACTION = 6
        private const val ELAPSED_HOURS = 7
        private const val ELAPSED_MINUTES = 8
        private const val ELAPSED_SECONDS = 9
        private const val AM_PM = 10

        private class DateToken(val kind: Int, val text: String)

        private fun dateTokens(section: String): List<DateToken> {
            val tokens = ArrayList<DateToken>()
            var i = 0
            while (i < section.length) {
                val c = section[i]
                val lower = c.lowercaseChar()
                when {
                    c == '"' -> {
                        val end = section.indexOf('"', i + 1).let { if (it < 0) section.length else it }
                        tokens.add(DateToken(LITERAL, section.substring(i + 1, end)))
                        i = end + 1
                    }
                    c == '\\' && i + 1 < section.length -> {
                        tokens.add(DateToken(LITERAL, section[i + 1].toString()))
                        i += 2
                    }
                    c == '_' && i + 1 < section.length -> {
                        tokens.add(DateToken(LITERAL, " "))
                        i += 2
                    }
                    c == '*' && i + 1 < section.length -> i += 2
                    c == '[' -> {
                        val end = section.indexOf(']', i + 1).let { if (it < 0) section.length else it }
                        val inside = section.substring(i + 1, end)
                        val kind = when (inside.firstOrNull()?.lowercaseChar()) {
                            'h' -> ELAPSED_HOURS
                            'm' -> ELAPSED_MINUTES
                            's' -> ELAPSED_SECONDS
                            else -> LITERAL
                        }
                        tokens.add(DateToken(kind, if (kind == LITERAL) "" else inside))
                        i = end + 1
                    }
                    section.startsWith("AM/PM", i, ignoreCase = true) -> {
                        tokens.add(DateToken(AM_PM, section.substring(i, i + 5)))
                        i += 5
                    }
                    section.startsWith("A/P", i, ignoreCase = true) -> {
                        tokens.add(DateToken(AM_PM, section.substring(i, i + 3)))
                        i += 3
                    }
                    lower == 'y' || lower == 'e' || lower == 'm' || lower == 'd' || lower == 'h' || lower == 's' -> {
                        var end = i + 1
                        while (end < section.length && section[end].lowercaseChar() == lower) end++
                        val kind = when (lower) {
                            'y', 'e' -> YEAR
                            'm' -> MONTH
                            'd' -> DAY
                            'h' -> HOUR
                            else -> SECOND
                        }
                        tokens.add(DateToken(kind, section.substring(i, end)))
                        i = end
                    }
                    c == '.' && i + 1 < section.length && section[i + 1] == '0' && tokens.lastOrNull()?.kind.let { it == SECOND || it == ELAPSED_SECONDS } -> {
                        var end = i + 1
                        while (end < section.length && section[end] == '0') end++
                        tokens.add(DateToken(FRACTION, section.substring(i, minOf(end, i + 4))))
                        i = end
                    }
                    else -> {
                        tokens.add(DateToken(LITERAL, c.toString()))
                        i++
                    }
                }
            }
            return tokens
        }

        /** Whether the m of [index] are minutes: right after hours, or right before seconds (as Excel decides). */
        private fun isMinute(tokens: List<DateToken>, index: Int): Boolean {
            val previous = (index - 1 downTo 0).map { tokens[it] }.firstOrNull { it.kind != LITERAL }
            val next = (index + 1 until tokens.size).map { tokens[it] }.firstOrNull { it.kind != LITERAL }
            return previous?.kind == HOUR || previous?.kind == ELAPSED_HOURS || next?.kind == SECOND || next?.kind == ELAPSED_SECONDS
        }

        private val MONTHS = arrayOf(
            "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
        )

        private val DAYS = arrayOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")

        /** The year, month and day of a day since 1970 (Howard Hinnant's algorithm). */
        private fun civil(epochDay: Long): Triple<Int, Int, Int> {
            val z = epochDay + 719468
            val era = (if (z >= 0) z else z - 146096) / 146097
            val doe = z - era * 146097
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val day = (doy - (153 * mp + 2) / 5 + 1).toInt()
            val month = (if (mp < 10) mp + 3 else mp - 9).toInt()
            val year = (yoe + era * 400 + (if (month <= 2) 1 else 0)).toInt()
            return Triple(year, month, day)
        }

        private fun pad(value: Int, width: Int): String = value.toString().padStart(width, '0')

        private fun pad(value: Long, width: Int): String = value.toString().padStart(width, '0')

        // Last, as it uses the patterns above
        val GENERAL = ExcelNumberFormat(0, "General")
    }
}

/**
 * A non-negative decimal number, 0.[digits] × 10^[point], from the shortest representation of a double (as Java's
 * BigDecimal.valueOf, which POI formats): [digits] has no leading or trailing zeros, and is empty for zero.
 *
 * @author Luc Girardin
 */
internal class Decimal(val digits: String, val point: Int) {
    val isZero: Boolean get() = digits.isEmpty()

    /** Rounded half up to [decimals] digits after the decimal point. */
    fun round(decimals: Int): Decimal = keep(point + decimals)

    fun roundSignificant(count: Int): Decimal = keep(count)

    private fun keep(count: Int): Decimal {
        if (count >= digits.length) return this
        if (count < 0) return ZERO
        if (digits[count] < '5') return of(digits.substring(0, count), point)
        val chars = digits.substring(0, count).toCharArray()
        var i = chars.size - 1
        while (i >= 0 && chars[i] == '9') {
            chars[i] = '0'
            i--
        }
        if (i < 0) return Decimal("1", point + 1)
        chars[i] = chars[i] + 1
        return of(chars.concatToString(), point)
    }

    /** The digits before the decimal point, empty if there are none. */
    fun integerDigits(): String = if (point <= 0) "" else if (point <= digits.length) digits.substring(0, point) else digits.padEnd(point, '0')

    /** The digits after the decimal point, at most [count] of them, without trailing zeros. */
    fun fractionDigits(count: Int): String {
        if (count <= 0) return ""
        val fraction = if (point >= 0) digits.drop(point) else "0".repeat(-point) + digits
        return fraction.take(count).trimEnd('0')
    }

    override fun toString(): String = "0.${digits}E$point"

    companion object {
        val ZERO = Decimal("", 0)

        private fun of(digits: String, point: Int): Decimal {
            val trimmed = digits.trimEnd('0')
            return if (trimmed.isEmpty()) ZERO else Decimal(trimmed, point)
        }

        /** The decimal of the absolute value of a finite [value]. */
        fun of(value: Double): Decimal {
            val text = abs(value).toString()
            val e = text.indexOfFirst { it == 'E' || it == 'e' }
            val mantissa = if (e < 0) text else text.substring(0, e)
            val exponent = if (e < 0) 0 else text.substring(e + 1).removePrefix("+").toInt()
            val dot = mantissa.indexOf('.')
            val integer = if (dot < 0) mantissa else mantissa.substring(0, dot)
            val digits = integer + (if (dot < 0) "" else mantissa.substring(dot + 1))
            val leading = digits.indexOfFirst { it != '0' }
            if (leading < 0) return ZERO
            return of(digits.substring(leading), integer.length + exponent - leading)
        }
    }
}

/**
 * A section of a number format, as Excel shows a number with it: digits (0, # and ?), grouping and scaling commas, a
 * decimal point, percentages, scientific notation and literal text, which can come between the digits (000-00-0000).
 * The spacing (_x) of the CSV output of POI is a space, the padding (*x) nothing.
 */
private class NumberPattern(
    private val prefix: String,
    /** The placeholders of the integer part, from the left, a literal text before any of them. */
    private val integer: List<Pair<String, Char>>,
    private val grouping: Boolean,
    private val point: Boolean,
    private val fraction: List<Char>,
    /** The sign of the exponent ('+' or '-'), 0 for none. */
    private val exponentSign: Char,
    private val exponentDigits: Int,
    private val suffix: String,
    private val scale: Int,
) {
    /** Whether the section has no digits, only literal text, shown as it is. */
    private val constant: Boolean get() = integer.isEmpty() && !point

    fun format(value: Double): String {
        if (constant) return prefix
        val negative = value < 0
        var decimal = Decimal.of(value)
        if (!decimal.isZero && scale != 0) decimal = Decimal(decimal.digits, decimal.point + scale)
        val out = StringBuilder()
        if (negative) out.append('-')
        out.append(prefix)
        if (exponentSign != 0.toChar()) {
            appendScientific(out, decimal)
        } else {
            val rounded = decimal.round(fraction.size)
            appendInteger(out, rounded.integerDigits())
            appendFraction(out, rounded.fractionDigits(fraction.size))
        }
        out.append(suffix)
        return out.toString()
    }

    private fun appendScientific(out: StringBuilder, decimal: Decimal) {
        // As many integer digits as placeholders, the exponent a multiple of their number if some are optional (##0.0E+0)
        val placeholders = maxOf(1, integer.size)
        val engineering = placeholders > 1 && integer.any { it.second == '#' }
        val significant = (if (engineering) 1 else placeholders) + fraction.size
        var rounded = decimal.roundSignificant(significant)
        var exponent = if (rounded.isZero) 0 else rounded.point - (if (engineering) 1 else placeholders)
        if (engineering && !rounded.isZero) {
            val shift = ((exponent % placeholders) + placeholders) % placeholders
            exponent -= shift
        }
        rounded = if (rounded.isZero) rounded else Decimal(rounded.digits, rounded.point - exponent)
        appendInteger(out, rounded.integerDigits())
        appendFraction(out, rounded.fractionDigits(fraction.size))
        out.append('E')
        if (exponent < 0) out.append('-') else if (exponentSign == '+') out.append('+')
        out.append(abs(exponent).toString().padStart(exponentDigits, '0'))
    }

    private fun appendInteger(out: StringBuilder, digits: String) {
        if (integer.all { it.first.isEmpty() }) {
            // The digits, at least as many as the 0 placeholders (spaces for the ?), grouped by thousands; as Java's
            // DecimalFormat, which POI uses, a decimal point after only # shows a 0 before it ("#.##" shows 0.5 as "0.5")
            val zeros = integer.count { it.second == '0' }
            val required = if (zeros == 0 && point && integer.any { it.second == '#' }) 1 else zeros
            val spaces = integer.count { it.second == '?' }
            // As Java's DecimalFormat, a 0 if no digit at all would be shown ("#" shows 0.2 as "0")
            val atLeast = if (required == 0 && !point && spacesOnly().not()) 1 else required
            var text = if (digits.length >= atLeast) digits else digits.padStart(atLeast, '0')
            if (grouping) text = group(text)
            val missing = (required + spaces) - maxOf(digits.length, required)
            if (spaces > 0 && missing > 0) out.append(" ".repeat(minOf(spaces, missing)))
            out.append(text)
        } else {
            // Literal text between the placeholders: the digits fill them from the right, those left over go first
            var remaining = digits.length
            val parts = ArrayList<String>(integer.size)
            for ((literal, placeholder) in integer.asReversed()) {
                val digit = if (remaining > 0) digits[--remaining].toString() else when (placeholder) {
                    '0' -> "0"
                    '?' -> " "
                    else -> ""
                }
                parts.add(digit)
                parts.add(literal)
            }
            if (remaining > 0) parts.add(digits.substring(0, remaining))
            for (part in parts.asReversed()) out.append(part)
        }
    }

    private fun appendFraction(out: StringBuilder, digits: String) {
        if (!point) return
        // Excel shows the decimal point even without digits after it ("#.#" shows 1 as "1.")
        out.append('.')
        for ((i, placeholder) in fraction.withIndex()) {
            when {
                i < digits.length -> out.append(digits[i])
                placeholder == '0' -> out.append('0')
                placeholder == '?' -> out.append(' ')
            }
        }
    }

    private fun spacesOnly(): Boolean = integer.isNotEmpty() && integer.all { it.second == '?' }

    private fun group(digits: String): String {
        if (digits.length <= 3) return digits
        val out = StringBuilder(digits.length + digits.length / 3)
        for ((i, c) in digits.withIndex()) {
            if (i > 0 && (digits.length - i) % 3 == 0) out.append(',')
            out.append(c)
        }
        return out.toString()
    }

    companion object {
        /**
         * The pattern of a section (without its brackets), null if it is not one of a number (a fraction, text); its
         * fills (*x) are left out, or written three times if asked.
         */
        fun of(section: String, fill: Boolean): NumberPattern? {
            val prefix = StringBuilder()
            val suffix = StringBuilder()
            val integer = ArrayList<Pair<String, Char>>()
            val fraction = ArrayList<Char>()
            var literal = StringBuilder()
            var grouping = false
            var point = false
            var exponentSign = 0.toChar()
            var exponentDigits = 0
            var scale = 0
            var commas = 0
            var seenDigit = false

            fun literal(text: String) {
                when {
                    !seenDigit -> prefix.append(text)
                    else -> literal.append(text)
                }
            }

            var i = 0
            while (i < section.length) {
                val c = section[i]
                when {
                    c == '"' -> {
                        val end = section.indexOf('"', i + 1).let { if (it < 0) section.length else it }
                        literal(section.substring(i + 1, end))
                        i = end + 1
                        continue
                    }
                    c == '\\' && i + 1 < section.length -> {
                        literal(section[i + 1].toString())
                        i += 2
                        continue
                    }
                    c == '_' && i + 1 < section.length -> {
                        literal(" ")
                        i += 2
                        continue
                    }
                    c == '*' && i + 1 < section.length -> {
                        if (fill) literal(section[i + 1].toString().repeat(3))
                        i += 2
                        continue
                    }
                    section.startsWith("General", i, ignoreCase = true) -> return null
                    c == '/' || c == '@' -> return null
                    c == '0' || c == '#' || c == '?' -> {
                        if (exponentSign != 0.toChar()) {
                            exponentDigits++
                        } else if (point) {
                            if (literal.isNotEmpty()) return null
                            commas = 0
                            fraction.add(c)
                        } else {
                            if (commas > 0 && seenDigit) grouping = true
                            commas = 0
                            integer.add((if (seenDigit) literal.toString() else "") to c)
                            literal = StringBuilder()
                        }
                        seenDigit = true
                    }
                    c == '.' && !point && exponentSign == 0.toChar() -> {
                        if (commas > 0) scale -= 3 * commas
                        commas = 0
                        point = true
                        seenDigit = true
                        literal = StringBuilder()
                    }
                    c == ',' && seenDigit && exponentSign == 0.toChar() -> commas++
                    (c == 'E' || c == 'e') && seenDigit && i + 1 < section.length && (section[i + 1] == '+' || section[i + 1] == '-') -> {
                        if (commas > 0) scale -= 3 * commas
                        commas = 0
                        exponentSign = section[i + 1]
                        i += 2
                        continue
                    }
                    c == '%' -> {
                        scale += 2
                        literal(c.toString())
                    }
                    else -> literal(c.toString())
                }
                i++
            }
            if (!seenDigit) return NumberPattern(prefix.toString(), emptyList(), false, false, emptyList(), 0.toChar(), 1, "", 0)
            // Commas after the last digit divide by a thousand each
            if (commas > 0) scale -= 3 * commas
            suffix.append(literal)
            return NumberPattern(prefix.toString(), integer, grouping, point, fraction, exponentSign, maxOf(1, exponentDigits), suffix.toString(), scale)
        }
    }
}
