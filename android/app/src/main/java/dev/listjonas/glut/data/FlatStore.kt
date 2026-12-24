package dev.listjonas.glut.data

import dev.listjonas.glut.core.FlatField
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** Saved surface profiles (flat fields), all kept in memory: about 400 kB each. Files are touched by one queue only. */
class FlatStore(private val dir: File, private val scope: CoroutineScope) {
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val _profiles = MutableStateFlow<List<FlatField>>(emptyList())
    val profiles: StateFlow<List<FlatField>> = _profiles
    /** The last profile that could not be written (e.g. storage full); it works until the app ends. */
    private val _unsaved = MutableStateFlow<String?>(null)
    val unsaved: StateFlow<String?> = _unsaved
    @Volatile private var cleared = false

    init {
        work {
            val l = dir.listFiles { f -> f.name.endsWith(EXT) }.orEmpty().mapNotNull { f ->
                runCatching { f.inputStream().use(FlatField::read) }.onFailure { f.renameTo(File(f.path + ".bad")) }.getOrNull()
            }
            if (!cleared) _profiles.update { now -> (now + l).distinctBy { it.id }.sortedByDescending { it.createdMs } }
        }
    }

    fun get(id: String?) = if (id == null) null else _profiles.value.firstOrNull { it.id == id }

    fun save(f: FlatField) {
        _profiles.update { l -> (listOf(f) + l.filter { it.id != f.id }).sortedByDescending { it.createdMs } }
        work(onFail = { _unsaved.value = f.id }) {
            writeWhole(File(dir, f.id + EXT)) { f.write(it) }
            if (_unsaved.value == f.id) _unsaved.value = null
        }
    }

    fun delete(id: String) {
        _profiles.update { l -> l.filter { it.id != id } }
        work { File(dir, id + EXT).delete(); if (_unsaved.value == id) _unsaved.value = null }
    }

    fun clear() {
        cleared = true
        _unsaved.value = null
        _profiles.value = emptyList()
        // Later saves are later in the queue.
        work { dir.listFiles { f -> f.name.endsWith(EXT) }.orEmpty().forEach { it.delete() } }
    }

    private fun work(onFail: () -> Unit = {}, f: () -> Unit) { scope.launch(io) { runCatching(f).onFailure { onFail() } } }

    private companion object { const val EXT = ".flat" }
}
