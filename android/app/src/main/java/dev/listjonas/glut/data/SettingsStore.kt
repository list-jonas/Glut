package dev.listjonas.glut.data

import dev.listjonas.glut.core.GlutFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException

/** Settings live in memory; one JSON file is read once and written behind, both off the main thread. */
class SettingsStore(private val file: File, scope: CoroutineScope) {
    private val _state = MutableStateFlow(Settings())
    val state: StateFlow<Settings> = _state
    val value: Settings get() = _state.value
    val loaded = CompletableDeferred<Unit>()

    /** Changes made before the file was read; they are repeated on top of it. */
    private var early: ArrayList<(Settings) -> Settings>? = ArrayList()
    private val lock = Any()
    private val writing = Mutex()
    private var written: Settings? = null

    init {
        scope.launch(Dispatchers.IO) {
            val stored = if (!file.exists()) null else runCatching { decode(file.readText()) }
                .onFailure { runCatching { file.renameTo(File(file.path + ".bad")) } }.getOrNull()
            synchronized(lock) {
                val changes = early.orEmpty()
                early = null
                val base = stored ?: Settings()
                if (changes.isEmpty()) written = base
                _state.value = changes.fold(base) { s, f -> f(s) }
            }
            loaded.complete(Unit)
            _state.collectLatest { s ->
                delay(300)
                // Storage full or similar: the settings stay in memory, try again later.
                while (runCatching { save(s) }.isFailure) delay(RETRY_MS)
            }
        }
    }

    fun update(f: (Settings) -> Settings) = synchronized(lock) { early?.add(f); _state.update(f) }

    private suspend fun save(s: Settings) = writing.withLock {
        if (s == written) return@withLock
        val tmp = File(file.path + ".tmp")
        try {
            tmp.outputStream().use { it.write(GlutFile.json.encodeToString(Settings.serializer(), s).toByteArray()); it.fd.sync() }
            if (!tmp.renameTo(file)) throw IOException("cannot replace ${file.name}")
            written = s
        } finally {
            tmp.delete()
        }
    }

    /** Writes at once. Waits for the file to be read first, so defaults never replace it. */
    suspend fun flush() { withContext(Dispatchers.IO) { loaded.await(); runCatching { save(value) } } }

    companion object {
        const val RETRY_MS = 5000L

        fun decode(text: String): Settings {
            val json = GlutFile.json
            val o = json.parseToJsonElement(text) as? JsonObject ?: throw IOException("not a settings file")
            val tools = GlutFile.decodeTools(o["tools"])
            // NaN and infinity (nothing can be measured with them) fall back to the default of their field.
            fun read(e: JsonElement) = json.decodeFromJsonElement(Settings.serializer(), e).copy(tools = tools).let { if (o["imageVersion"] == null && it.sharpness == 0.25f) it.copy(sharpness = Settings().sharpness) else it }
            val rest = JsonObject(o - "tools")
            return runCatching { read(rest.cleaned(null)) }.getOrElse { read(rest.cleaned(JsonPrimitive(0))) }
        }

        /** Non-finite numbers become `replacement`; null drops the key, which needs a default in its class. */
        private fun JsonElement.cleaned(replacement: JsonPrimitive?): JsonElement = when (this) {
            is JsonObject -> JsonObject(entries.mapNotNull { (k, v) -> if (v.broken()) replacement?.let { k to it } else k to v.cleaned(replacement) }.toMap())
            is JsonArray -> JsonArray(map { if (it.broken()) JsonPrimitive(0) else it.cleaned(replacement) })
            else -> this
        }

        private fun JsonElement.broken() = this is JsonPrimitive && !isString && content.toFloatOrNull()?.isFinite() == false
    }
}
