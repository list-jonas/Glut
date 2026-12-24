package dev.listjonas.glut.data

import dev.listjonas.glut.core.DriftMemory
import dev.listjonas.glut.core.DriftModel
import dev.listjonas.glut.core.GlutFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File

/** The learned sensor drift per camera serial and gain. A few kilobytes, kept in memory; `file` is null in tests. */
class DriftStore(private val file: File?, private val scope: CoroutineScope) {
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val _models = MutableStateFlow<Map<String, DriftModel>>(emptyMap())
    val models: StateFlow<Map<String, DriftModel>> = _models
    @Volatile private var cleared = false

    init {
        if (file != null) scope.launch(io) {
            val l = if (!file.exists()) emptyMap() else runCatching { GlutFile.json.decodeFromString(FORMAT, file.readText()) }
                .onFailure { file.renameTo(File(file.path + ".bad")) }.getOrDefault(emptyMap())
            val m = l.mapValues { (_, v) -> DriftModel(v.copy(notes = v.notes.filter { it.sane() })) }
            // What was measured in the meantime is newer.
            if (!cleared) _models.update { now -> m + now }
        }
    }

    fun get(serial: String, highGain: Boolean): DriftModel? = _models.value[key(serial, highGain)]

    fun update(serial: String, highGain: Boolean, f: (DriftModel) -> DriftModel): DriftModel {
        val k = key(serial, highGain)
        val m = f(_models.value[k] ?: DriftModel())
        _models.update { it + (k to m) }
        save()
        return m
    }

    /** Forgets one camera, or all of them without a serial. */
    fun reset(serial: String? = null) {
        if (serial == null) cleared = true
        _models.update { m -> if (serial == null) emptyMap() else m - key(serial, true) - key(serial, false) }
        save()
    }

    private fun save() {
        val f = file ?: return
        scope.launch(io) {
            runCatching { writeWhole(f) { o -> o.write(GlutFile.json.encodeToString(FORMAT, _models.value.mapValues { it.value.memory }).toByteArray()) } }
        }
    }

    private fun key(serial: String, highGain: Boolean) = serial + if (highGain) "|high" else "|low"

    private companion object { val FORMAT = MapSerializer(String.serializer(), DriftMemory.serializer()) }
}
