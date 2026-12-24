package dev.listjonas.glut.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.staticCompositionLocalOf
import dev.listjonas.glut.Graph
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Screens above the live picture. The live screen itself is always at the bottom and never leaves composition. */
@Serializable
sealed interface Route {
    @Serializable data object Settings : Route
    @Serializable data class SettingsGroup(val group: Group) : Route
    @Serializable data object Environment : Route
    @Serializable data object Calibration : Route
    @Serializable data object FlatWizard : Route
    @Serializable data object TemperatureCorrection : Route
    @Serializable data object Alignment : Route
    @Serializable data object Diagnostics : Route
    @Serializable data object Help : Route
    @Serializable data object Licences : Route
    @Serializable data object Gallery : Route
    @Serializable data class Editor(val id: String) : Route
    @Serializable data class Compare(val a: String, val b: String) : Route
    @Serializable data class Video(val id: String) : Route
}

enum class Group { MEASUREMENT, IMAGE, ALARMS, CAPTURE, GENERAL }

@Stable
class Nav {
    val stack = mutableStateListOf<Route>()
    fun open(r: Route) { if (stack.lastOrNull() != r) stack += r }
    fun back() { stack.removeLastOrNull2(); clean() }
    fun home() { stack.clear(); clean() }

    /** State of screens that has to outlive the activity, dropped when the user leaves the screen. */
    private val kept = HashMap<Route, Any>()

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> kept(r: Route): T? = kept[r] as T?
    fun <T : Any> keep(r: Route, make: () -> T): T = kept(r) ?: make().also { if (r in stack) kept[r] = it }

    private fun clean() {
        val gone = kept.keys.filter { it !in stack }
        gone.forEach { (kept.remove(it) as? AutoCloseable)?.close() }
    }

    /** For a process that Android has ended in the background. */
    fun save(): String = Json.encodeToString(ListSerializer(Route.serializer()), stack.toList())
    fun restore(s: String) { if (stack.isEmpty()) runCatching { stack += Json.decodeFromString(ListSerializer(Route.serializer()), s) } }

    // removeLast() clashes with the JDK 21 method on older Android versions
    private fun MutableList<Route>.removeLastOrNull2() { if (isNotEmpty()) removeAt(size - 1) }
}

val LocalGraph = staticCompositionLocalOf<Graph> { error("no graph") }
val LocalNav = staticCompositionLocalOf<Nav> { error("no nav") }
