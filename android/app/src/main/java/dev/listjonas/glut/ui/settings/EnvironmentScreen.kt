package dev.listjonas.glut.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.KELVIN
import dev.listjonas.glut.core.MATERIALS
import dev.listjonas.glut.core.RadiometricParams
import dev.listjonas.glut.data.DEFAULT_PROFILE
import dev.listjonas.glut.data.EnvProfile
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.ui.BaseRow
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.Notice
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.ScreenColumn
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Section
import dev.listjonas.glut.ui.SegmentRow
import dev.listjonas.glut.ui.Sheet
import dev.listjonas.glut.ui.TemperatureRow
import dev.listjonas.glut.ui.TextDialog
import java.util.UUID
import kotlin.math.abs
import kotlin.math.pow

private val MATERIAL_NAMES = mapOf(
    "skin" to R.string.settings_mat_skin, "water" to R.string.settings_mat_water, "paint" to R.string.settings_mat_paint, "paper" to R.string.settings_mat_paper,
    "wood" to R.string.settings_mat_wood, "concrete" to R.string.settings_mat_concrete, "brick" to R.string.settings_mat_brick, "glass" to R.string.settings_mat_glass,
    "rubber" to R.string.settings_mat_rubber, "tape" to R.string.settings_mat_tape, "pcb" to R.string.settings_mat_pcb, "rust" to R.string.settings_mat_rust,
    "copper_ox" to R.string.settings_mat_copper_ox, "alu_anod" to R.string.settings_mat_alu_anod, "steel" to R.string.settings_mat_steel, "alu" to R.string.settings_mat_alu, "copper" to R.string.settings_mat_copper,
)

@Composable
fun EnvironmentScreen() {
    val nav = LocalNav.current
    var adding by remember { mutableStateOf(false) }
    ScreenFrame(stringResource(R.string.settings_environment), nav::back, actions = {
        IconButton({ adding = true }) { Icon(Icons.Rounded.Add, stringResource(R.string.settings_env_add)) }
    }) { p ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // The reading stays visible while the values below change it, unless the window is very low.
            if (maxHeight < 560.dp) ScreenColumn(p) { Reading(); Editor() } else Column(Modifier.fillMaxSize()) {
                val d = LocalLayoutDirection.current
                val start = p.calculateStartPadding(d)
                val end = p.calculateEndPadding(d)
                Box(Modifier.fillMaxWidth().padding(start = start + 16.dp, end = end + 16.dp, top = p.calculateTopPadding() + 8.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.widthIn(max = 648.dp)) { Reading() }
                }
                ScreenColumn(PaddingValues(start = start, end = end, bottom = p.calculateBottomPadding())) { Editor() }
            }
        }
    }
    if (adding) {
        val graph = LocalGraph.current
        TextDialog(stringResource(R.string.settings_env_add), "", { adding = false }) { name ->
            // A new profile starts as a copy of the current one.
            graph.settings.update { s -> val p = s.profile.copy(id = UUID.randomUUID().toString(), name = name); s.copy(profiles = s.profiles + p, activeProfile = p.id) }
            adding = false
        }
    }
}

/** What a black body (ε = 1, next to the camera) would have to be to look like this. */
private fun apparent(p: RadiometricParams, c: Float): Float {
    if (c.isNaN()) return c
    fun p4(t: Double) = (t + KELVIN).pow(4)
    val e = p.emissivity.toDouble()
    val v = p4(p.undoCorrection(c.toDouble())) * e * p.tau + (1 - e) * p.tau * p4(p.reflectedC.toDouble()) + (1 - p.tau) * p4(p.ambientC.toDouble())
    return (v.pow(0.25) - KELVIN).toFloat()
}

@Composable
private fun Reading() {
    val graph = LocalGraph.current
    val live by graph.engine.slow.collectAsStateWithLifecycle()
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val l = live
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.settings_env_centre), style = MaterialTheme.typography.labelLarge)
            Text(if (l == null) "—" else Format.temp(l.centre, s.unit, l.prefix.centre), style = MaterialTheme.typography.headlineMedium.tabular)
            Text(
                when {
                    l == null -> stringResource(R.string.settings_env_no_picture)
                    l.centre.isNaN() -> stringResource(R.string.settings_env_impossible)
                    else -> stringResource(R.string.settings_env_apparent, Format.temp(apparent(s.radiometric(), l.centre), s.unit))
                },
                style = MaterialTheme.typography.bodyMedium.tabular,
            )
        }
    }
}

@Composable
private fun Editor() {
    val graph = LocalGraph.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val active = s.profile
    fun edit(f: (EnvProfile) -> EnvProfile) = graph.settings.update { o -> val id = o.profile.id; o.copy(profiles = o.profiles.map { if (it.id == id) f(it) else it }) }

    Section(stringResource(R.string.settings_env_profiles)) {
        s.profiles.forEachIndexed { i, p ->
            if (i > 0) RowDivider(56.dp)
            ProfileRow(p, p.id == active.id)
        }
    }
    if (active.emissivity < 0.5f) Notice(stringResource(R.string.settings_env_low_text), warning = true, title = stringResource(R.string.settings_env_low_title))
    Section(stringResource(R.string.settings_env_values, profileName(active)), stringResource(R.string.settings_env_footer)) {
        NumberSlider(stringResource(R.string.settings_emissivity), active.emissivity, 0.01f..1f, 0.01f, 2, "", { v -> edit { it.copy(emissivity = v) } }, stringResource(R.string.settings_emissivity_text))
        var materials by remember { mutableStateOf(false) }
        val match = MATERIALS.filter { abs(it.second - active.emissivity) < 0.004f }.mapNotNull { MATERIAL_NAMES[it.first] }.map { stringResource(it) }
        NavRow(stringResource(R.string.settings_material), { materials = true }, if (match.isEmpty()) stringResource(R.string.settings_material_choose) else match.joinToString(", "))
        if (materials) Materials(active.emissivity, { materials = false }) { v -> edit { it.copy(emissivity = v) }; materials = false }
        RowDivider()
        NumberSlider(stringResource(R.string.settings_distance), active.distance, 0.25f..5f, 0.05f, 2, "m", { v -> edit { it.copy(distance = v) } }, stringResource(R.string.settings_distance_text))
        RowDivider()
        TemperatureRow(stringResource(R.string.settings_reflected), active.reflectedC, s.unit, { v -> edit { it.copy(reflectedC = v) } }, -50f..500f, stringResource(R.string.settings_reflected_text))
        RowDivider()
        TemperatureRow(stringResource(R.string.settings_ambient), active.ambientC, s.unit, { v -> edit { it.copy(ambientC = v) } }, -50f..100f, stringResource(R.string.settings_ambient_text))
        RowDivider()
        val automatic = RadiometricParams(distance = active.distance).tau.toFloat()
        SegmentRow(
            stringResource(R.string.settings_tau), listOf(true to stringResource(R.string.settings_automatic), false to stringResource(R.string.settings_manual)), active.tau == null,
            { auto -> edit { it.copy(tau = if (auto) null else it.tau ?: automatic) } },
            if (active.tau == null) stringResource(R.string.settings_tau_auto, Format.number(automatic * 100, 1)) else stringResource(R.string.settings_tau_manual),
        )
        active.tau?.let { t -> NumberSlider(stringResource(R.string.settings_tau), t * 100, 10f..100f, 1f, 1, "%", { v -> edit { it.copy(tau = v / 100) } }) }
    }
}

@Composable
private fun ProfileRow(p: EnvProfile, active: Boolean) {
    val graph = LocalGraph.current
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    val name = profileName(p)
    BaseRow(
        name, Modifier.selectable(active, role = Role.RadioButton) { graph.settings.update { it.copy(activeProfile = p.id) } },
        stringResource(R.string.settings_env_profile_values, Format.number(p.emissivity, 2), Format.number(p.distance, 2)),
    ) {
        RadioButton(active, null)
        Box {
            IconButton({ menu = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.settings_more_for, name)) }
            DropdownMenu(menu, { menu = false }) {
                if (p.id == DEFAULT_PROFILE) DropdownMenuItem({ Text(stringResource(R.string.reset)) }, { menu = false; reset = true }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) })
                else {
                    DropdownMenuItem({ Text(stringResource(R.string.settings_rename)) }, { menu = false; rename = true }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
                    DropdownMenuItem({ Text(stringResource(R.string.delete)) }, { menu = false; delete = true }, leadingIcon = { Icon(Icons.Rounded.Delete, null) })
                }
            }
        }
    }
    fun change(f: (Settings) -> Settings) = graph.settings.update(f)
    if (rename) TextDialog(stringResource(R.string.settings_rename), p.name, { rename = false }) { n -> change { s -> s.copy(profiles = s.profiles.map { if (it.id == p.id) it.copy(name = n) else it }) }; rename = false }
    if (delete) ConfirmDialog(stringResource(R.string.settings_env_delete), stringResource(R.string.settings_env_delete_text, name), stringResource(R.string.delete), { delete = false }, destructive = true) {
        change { s -> s.copy(profiles = s.profiles.filter { it.id != p.id }, activeProfile = if (s.activeProfile == p.id) DEFAULT_PROFILE else s.activeProfile) }
    }
    if (reset) ConfirmDialog(stringResource(R.string.settings_env_reset), stringResource(R.string.settings_env_reset_text), stringResource(R.string.reset), { reset = false }) {
        change { s -> s.copy(profiles = s.profiles.map { if (it.id == DEFAULT_PROFILE) EnvProfile(DEFAULT_PROFILE) else it }) }
    }
}

@Composable
private fun Materials(current: Float, onDismiss: () -> Unit, onPick: (Float) -> Unit) = Sheet(stringResource(R.string.settings_material), onDismiss, expanded = true) {
    Text(stringResource(R.string.settings_material_text), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    MATERIALS.sortedByDescending { it.second }.forEach { (key, e) ->
        val name = MATERIAL_NAMES[key] ?: return@forEach
        BaseRow(
            stringResource(name), Modifier.clickable(role = Role.Button) { onPick(e) }.padding(horizontal = 8.dp),
            if (e < 0.5f) stringResource(R.string.settings_material_unreliable) else null,
        ) {
            Text("ε " + Format.number(e, 2), style = MaterialTheme.typography.bodyLarge.tabular, color = if (abs(e - current) < 0.004f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
