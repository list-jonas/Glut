package dev.listjonas.glut.data

import dev.listjonas.glut.Sensor
import dev.listjonas.glut.core.FlatField
import dev.listjonas.glut.core.AlignPoint
import dev.listjonas.glut.core.Alignment
import dev.listjonas.glut.core.FlatFields
import dev.listjonas.glut.core.GlutFile
import dev.listjonas.glut.core.RangeMode
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.core.UserPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private fun waitFor(what: String, ms: Long = 5000, f: () -> Boolean) {
    val end = System.currentTimeMillis() + ms
    while (!f()) { assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(10) }
}

class StoresTest {
    @get:Rule val tmp = TemporaryFolder()
    // An uncaught exception would end the app.
    private val crashes = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> crashes += e })

    @After fun end() { scope.cancel(); assertTrue("$crashes", crashes.isEmpty()) }

    private val spot = Tool("t", ToolType.SPOT, listOf(listOf(0.1f, 0.2f)), 0.8f, "a")
    private val custom = Settings(
        pro = true, unit = TempUnit.F, rangeMode = RangeMode.AUTO, profiles = listOf(EnvProfile("x", "Kupfer", 0.04f, tau = 0.9f)), activeProfile = "x",
        userPalettes = listOf(UserPalette("mine", listOf(UserPalette.Stop(0f, 1), UserPalette.Stop(1f, -1)))), tools = listOf(spot), delta = Delta("t", "hot"),
        flat = FlatSettings().withActive("S", true, "id"), alignment = mapOf("0-portrait" to Alignment(2f, 3f, listOf(AlignPoint(1f, 0.1f, 0.2f)))),
        alarms = Alarms(AlarmSide(true, 77f), target = "t"), panel = Settings.Panel.TREND,
    )
    private fun json(s: Settings) = GlutFile.json.encodeToString(Settings.serializer(), s)

    @Test fun settingsRoundTrip() {
        assertEquals(Settings(), SettingsStore.decode(json(Settings())))
        assertEquals(custom, SettingsStore.decode(json(custom)))
    }

    @Test fun settingsOfOtherVersions() {
        assertEquals(Settings(), SettingsStore.decode("{}"))
        // Whoever never touched the old sharpness gets the new one.
        assertEquals(0.5f, SettingsStore.decode("""{"sharpness":0.25}""").sharpness, 0f)
        assertEquals(0.4f, SettingsStore.decode("""{"sharpness":0.4}""").sharpness, 0f)
        assertEquals(0.25f, SettingsStore.decode(json(Settings(sharpness = 0.25f))).sharpness, 0f)
        val s = SettingsStore.decode("""{"unit":"RANKINE","future":{"a":[1,2]},"palette":"Lava","viewMode":"HOLOGRAM","denoise":null,
            "tools":[{"id":"n","type":"spiral","points":[]},{"id":"t","type":"spot","points":[[0.1,0.2]]}]}""")
        assertEquals(Settings(palette = "Lava", tools = listOf(spot.copy(emissivity = null, name = ""))), s)
    }

    @Test fun nonFiniteNumbersDoNotBreakSettings() {
        val s = custom.copy(minSpan = Float.NaN, correction = TempCorrection(Float.POSITIVE_INFINITY, 1f))
        assertEquals(custom.copy(correction = TempCorrection(1f, 1f)), SettingsStore.decode(json(s)))
        val t = SettingsStore.decode(json(custom.copy(alarms = Alarms(AlarmSide(true, Float.NaN)))))
        assertTrue(t.alarms.high.threshold.isFinite() && t.pro)
    }

    @Test fun savesAndLoads() = runBlocking {
        val f = File(tmp.root, "s.json")
        val a = SettingsStore(f, scope)
        a.loaded.await()
        a.update { custom }
        waitFor("saved") { f.exists() }
        val b = SettingsStore(f, scope)
        b.loaded.await()
        assertEquals(custom, b.value)
        b.update { it.copy(minSpan = Float.NaN, palette = "Sepia") }
        b.flush()
        assertEquals("Sepia", SettingsStore.decode(f.readText()).palette)
        assertFalse(File(f.path + ".tmp").exists())
    }

    @Test fun flushBeforeLoadingKeepsTheFile() = runBlocking {
        repeat(30) {
            val f = File(tmp.root, "s$it.json").apply { writeText(json(custom)) }
            val s = SettingsStore(f, scope)
            s.update { v -> v.copy(palette = "Magma") } // possibly before the file was read
            s.flush()
            assertEquals(custom.copy(palette = "Magma"), s.value)
            assertEquals(custom.copy(palette = "Magma"), SettingsStore.decode(f.readText()))
        }
    }

    @Test fun brokenFileIsKeptAside() = runBlocking {
        val f = File(tmp.root, "s.json").apply { writeText("{\"pro\":tru") }
        val s = SettingsStore(f, scope)
        s.loaded.await()
        assertEquals(Settings(), s.value)
        assertEquals("{\"pro\":tru", File(f.path + ".bad").readText())
    }

    @Test fun failedSavingIsRepeated() = runBlocking {
        val dir = File(tmp.root, "later")
        val f = File(dir, "s.json")
        val s = SettingsStore(f, scope)
        s.loaded.await()
        s.update { custom }
        s.flush() // the folder does not exist: no crash
        Thread.sleep(400)
        assertFalse(f.exists())
        dir.mkdirs()
        waitFor("saved later", SettingsStore.RETRY_MS + 3000) { f.exists() }
    }

    private val field by lazy { Sensor().let { s -> FlatFields.build("a", "A", 1, true, 0, "S", s.mean { _, _ -> 24.0 }, s.mean { _, _ -> 24.0 }) } }

    @Test fun profilesAreKept() = runBlocking {
        val dir = File(tmp.root, "flat")
        val a = FlatStore(dir, scope)
        a.save(field)
        a.save(field.renamed("B"))
        // two writes: wait for the second one
        waitFor("written") { dir.list()?.toList() == listOf("a.flat") && runCatching { File(dir, "a.flat").inputStream().use(FlatField::read).name }.getOrNull() == "B" }
        File(dir, "broken.flat").writeText("no")
        val b = FlatStore(dir, scope)
        withTimeout(5000) { b.profiles.first { it.isNotEmpty() } }
        waitFor("name") { b.get("a")?.name == "B" }
        assertNull(b.get("broken"))
        assertTrue(File(dir, "broken.flat.bad").exists())
        b.delete("a")
        waitFor("deleted") { !File(dir, "a.flat").exists() }
        FlatStore(dir, scope).clear()
        assertNull(b.get(null))
    }

    @Test fun fullStorageDoesNotCrash() {
        val blocked = File(tmp.root, "file").apply { writeText("not a folder") }
        val s = FlatStore(blocked, scope)
        s.save(field)
        waitFor("reported") { s.unsaved.value == "a" }
        assertEquals("still usable", field, s.get("a"))
        s.delete("a")
        s.clear()
    }

    @Test fun profilesBelongToOneCameraAndGain() {
        val f = FlatSettings().withActive("S", true, "h").withActive("S", false, "l")
        assertEquals("h", f.activeId("S", true)); assertEquals("l", f.activeId("S", false))
        assertNull(f.activeId("T", true)); assertNull(f.activeId("", true))
        assertNull(f.without("h").activeId("S", true))
    }
}
