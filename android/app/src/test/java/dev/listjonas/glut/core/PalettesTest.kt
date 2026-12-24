package dev.listjonas.glut.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class PalettesTest {
    @Test fun allPalettes() {
        assertEquals(listOf("White Hot", "Black Hot", "Iron", "Rainbow", "Rainbow HC", "Red Hot", "Hot Red", "Arctic", "Lava", "Night Vision",
            "Medical", "Aurora", "Jungle", "Glowbow", "Sepia", "Magma", "Viridis"), Palettes.builtIn.map { it.name })
        for (p in Palettes.builtIn) {
            assertEquals(256, p.table.size)
            assertTrue(p.table.all { it ushr 24 == 255 })
            assertEquals(0f, p.positions.first(), 0f); assertEquals(1f, p.positions.last(), 0f)
            for (k in p.positions.indices) {
                val c = p.table[(p.positions[k] * 255).roundToInt()]
                for (s in listOf(16, 8, 0)) assertTrue("${p.name} ${p.positions[k]}", abs((c shr s and 255) - (p.colors[k] shr s and 255)) <= 6)
            }
            assertEquals(p.colors.first(), p.table[0]); assertEquals(p.colors.last(), p.table[255])
        }
    }

    @Test fun values() {
        val iron = Palettes.find("Iron")
        assertEquals(0xFF000014.toInt(), iron.table[0])
        assertEquals(0xFFFFFFF0.toInt(), iron.table[255])
        assertEquals(0xFF808080.toInt(), Palettes.find("White Hot").table[128])
    }

    @Test fun findIsTolerant() {
        for (n in listOf("Rainbow HC", "rainbowhc", "RAINBOW_HC", "rainbowHc", "rainbow-hc")) assertEquals("Rainbow HC", Palettes.find(n).name)
        assertEquals("Iron", Palettes.find("whatever").name)
        val own = UserPalette("Mine", listOf(UserPalette.Stop(1f, -1), UserPalette.Stop(0f, 0xFF000000.toInt())))
        val p = Palettes.find("Mine", listOf(own))
        assertEquals(0xFF000000.toInt(), p.table[0]); assertEquals(-1, p.table[255])
    }
}
