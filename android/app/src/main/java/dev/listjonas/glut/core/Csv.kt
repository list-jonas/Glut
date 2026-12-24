package dev.listjonas.glut.core

import java.text.DecimalFormatSymbols
import kotlin.math.abs
import kotlin.math.roundToLong

/** Tables the way a spreadsheet in the user's language reads them: "23,50;24,10" or "23.50,24.10". */
class Csv(private val comma: Boolean = DecimalFormatSymbols.getInstance().decimalSeparator == ',') {
    val separator = if (comma) ';' else ','

    /** Two decimals; nothing for values that do not exist. */
    fun decimal(o: StringBuilder, v: Float) {
        if (!v.isFinite()) return
        val n = (v * 100.0).roundToLong()
        val a = abs(n)
        if (n < 0) o.append('-')
        o.append(a / 100).append(if (comma) ',' else '.')
        if (a % 100 < 10) o.append('0')
        o.append(a % 100)
    }

    fun decimal(v: Float) = StringBuilder().also { decimal(it, v) }.toString()

    /** Quoted cell; a leading operator would be taken for a formula. */
    fun text(t: String): String {
        val safe = if (t.isNotEmpty() && t[0] in "=+-@") "'$t" else t
        return "\"" + safe.replace("\"", "\"\"").replace('\n', ' ') + "\""
    }

    companion object { /** Spreadsheets need it to recognise UTF-8. */ const val BOM = "\uFEFF" }
}
