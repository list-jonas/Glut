package dev.listjonas.glut.core

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** A palette as control points; `table()` is the 256-entry ARGB table shared by GPU and CPU rendering. */
class Palette(val name: String, val positions: FloatArray, val colors: IntArray) {
    val table: IntArray by lazy(LazyThreadSafetyMode.PUBLICATION) {
        IntArray(256) { i ->
            val p = i / 255f
            var k = 1
            while (k < positions.size - 1 && p > positions[k]) k++
            val a = positions[k - 1]
            val b = positions[k]
            val f = if (b > a) ((p - a) / (b - a)).coerceIn(0f, 1f) else 1f
            mix(colors[k - 1], colors[k], f)
        }
    }

    private fun mix(a: Int, b: Int, f: Float): Int {
        fun ch(s: Int): Int { val x = (a shr s) and 255; val y = (b shr s) and 255; return (x + (y - x) * f).roundToInt() shl s }
        return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
    }
}

/** User-made palette: 2–8 colours at free positions. */
@Serializable
data class UserPalette(val name: String, val stops: List<Stop>) {
    @Serializable
    data class Stop(val pos: Float, val color: Int)

    fun toPalette(): Palette {
        val s = stops.sortedBy { it.pos }
        return Palette(name, FloatArray(s.size) { s[it].pos }, IntArray(s.size) { s[it].color })
    }
}

object Palettes {
    private const val DEFS =
        "White Hot 0:000000 1:FFFFFF\n" +
        "Black Hot 0:FFFFFF 1:000000\n" +
        "Iron 0:000014 .13:1E0064 .3:7A0A96 .45:B9197D .6:E64632 .75:FA8C0A .9:FFD746 1:FFFFF0\n" +
        "Rainbow 0:00004B .17:0028FF .34:00C8FF .5:00DC50 .67:F0F000 .84:FF6400 1:DC0000\n" +
        "Rainbow HC 0:000000 .1:50008C .22:0000FF .36:00B4FF .48:00FF96 .6:78FF00 .72:FFFF00 .84:FF7800 .94:FF0000 1:FFFFFF\n" +
        "Red Hot 0:000000 .6:8C8C8C .75:C8A08C .85:FF5A28 1:FF0000\n" +
        "Hot Red 0:000000 .4:780000 .7:FF1E00 .88:FFB400 1:FFFFFF\n" +
        "Arctic 0:000A32 .25:0050C8 .5:50D2F0 .65:DCDCDC .8:FFB43C 1:FF5000\n" +
        "Lava 0:050A1E .25:0F3C5A .45:7D1E3C .65:DC3214 .82:FF9614 1:FFFAC8\n" +
        "Night Vision 0:000A00 .5:0A8C1E .8:50E650 1:E6FFDC\n" +
        "Medical 0:140028 .2:3C1EB4 .4:0096C8 .55:1EC878 .7:F0E63C .85:F05A28 1:FFE6F0\n" +
        "Aurora 0:050519 .25:0F3278 .45:0AA08C .6:50E678 .78:C85ADC 1:FFF0FA\n" +
        "Jungle 0:0A140A .3:1E5028 .55:8CA028 .75:E6B432 .9:F05014 1:FFEBC8\n" +
        "Glowbow 0:000000 .25:5A0000 .5:C83200 .75:FFAA00 1:FFFFC8\n" +
        "Sepia 0:0F0A05 .5:8C6440 1:FFF0D7\n" +
        "Magma 0:000004 .25:51127C .5:B73779 .75:FC8961 1:FCFDBF\n" +
        "Viridis 0:440154 .25:3B528B .5:21918C .75:5EC962 1:FDE725"

    val builtIn: List<Palette> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        DEFS.split('\n').map { line ->
            val first = line.indexOf(" 0:")
            val pts = line.substring(first + 1).split(' ')
            Palette(
                line.substring(0, first),
                FloatArray(pts.size) { pts[it].substringBefore(':').toFloat() },
                IntArray(pts.size) { (0xFF shl 24) or pts[it].substringAfter(':').toInt(16) },
            )
        }
    }

    private fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** Case and spacing do not matter, so files from the sibling app are understood. */
    fun find(name: String, user: List<UserPalette> = emptyList()): Palette =
        user.firstOrNull { it.name == name }?.toPalette()
            ?: builtIn.firstOrNull { key(it.name) == key(name) }
            ?: builtIn[2]
}
