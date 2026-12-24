package dev.listjonas.glut.ui

import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.data.TempUnit
import java.util.Locale

/** Number formatting for temperatures; all values inside the app are °C. */
object Format {
    fun convert(c: Float, u: TempUnit): Float = when (u) { TempUnit.C -> c; TempUnit.F -> c * 1.8f + 32f; TempUnit.K -> c + 273.15f }
    fun back(v: Float, u: TempUnit): Float = when (u) { TempUnit.C -> v; TempUnit.F -> (v - 32f) / 1.8f; TempUnit.K -> v - 273.15f }
    fun symbol(u: TempUnit) = when (u) { TempUnit.C -> "°C"; TempUnit.F -> "°F"; TempUnit.K -> "K" }

    /** "36,4" – with "<" or ">" as `prefix` when the sensor is outside its range, see Live.prefix. */
    fun value(c: Float, u: TempUnit, prefix: String = "", digits: Int = 1): String {
        if (c.isNaN()) return "—"
        return prefix + String.format(Locale.getDefault(), "%.${digits}f", convert(c, u))
    }

    fun temp(c: Float, u: TempUnit, prefix: String = "", digits: Int = 1) =
        if (c.isNaN()) "—" else value(c, u, prefix, digits) + "\u202F" + symbol(u)

    /** A temperature difference has no offset between units. */
    fun delta(d: Float, u: TempUnit, digits: Int = 1): String =
        String.format(Locale.getDefault(), "%.${digits}f", if (u == TempUnit.F) d * 1.8f else d) + "\u202F" + if (u == TempUnit.F) "°F" else "K"

    fun number(v: Float, digits: Int) = String.format(Locale.getDefault(), "%.${digits}f", v)

    fun parse(s: String): Float? = s.trim().replace(',', '.').replace('−', '-').toFloatOrNull()?.takeIf { it.isFinite() }

    /** Short label: the user's name or a letter with a running number per type. */
    fun label(t: Tool, all: List<Tool>): String = t.name.ifBlank {
        val letter = when (t.type) { ToolType.SPOT -> "S"; ToolType.LINE -> "L"; ToolType.RECT -> "R"; ToolType.ELLIPSE -> "E"; ToolType.POLYGON -> "P" }
        letter + (all.filter { it.type == t.type }.indexOfFirst { it.id == t.id } + 1)
    }
}
