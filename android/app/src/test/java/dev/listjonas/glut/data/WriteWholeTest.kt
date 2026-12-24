package dev.listjonas.glut.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class WriteWholeTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun replacesOnlyWhenComplete() {
        val f = File(folder.root, "a/x.glut")
        writeWhole(f) { it.write(byteArrayOf(1, 2)); it.close() }
        assertThrows(IOException::class.java) { writeWhole(f) { it.write(9); throw IOException("full") } }
        assertArrayEquals(byteArrayOf(1, 2), f.readBytes())
        assertEquals(listOf("x.glut"), f.parentFile!!.list()!!.toList())
    }

    @Test fun failedRenameIsReported() {
        val f = File(folder.root, "taken").apply { mkdirs(); File(this, "inside").createNewFile() }
        assertThrows(IOException::class.java) { writeWhole(f) { it.write(1) } }
        assertEquals(listOf("taken"), folder.root.list()!!.toList())
    }
}
