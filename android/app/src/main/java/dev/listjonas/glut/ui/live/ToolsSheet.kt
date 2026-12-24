@file:OptIn(ExperimentalLayoutApi::class)

package dev.listjonas.glut.ui.live

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.HorizontalRule
import androidx.compose.material.icons.rounded.Pentagon
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.listjonas.glut.R
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.ToolType
import dev.listjonas.glut.data.Delta
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.ui.ChoiceRow
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.NumberDialog
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.Sheet
import dev.listjonas.glut.ui.SwitchRow
import dev.listjonas.glut.ui.TextDialog

@Composable
internal fun ToolsSheet(s: Settings, ui: LiveUi) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    var clear by remember { mutableStateOf(false) }
    // Opened with a selected tool the sheet shows that one.
    var open by remember { mutableStateOf(ui.selected) }
    fun set(f: (Settings) -> Settings) = graph.settings.update(f)
    Sheet(stringResource(R.string.live_tools_title), { ui.sheet = null }, expanded = true) {
        Pick(
            stringResource(R.string.live_tools_mode), listOf(false to stringResource(R.string.live_tools_simple), true to stringResource(R.string.live_tools_pro)), s.pro,
            { v -> set { it.copy(pro = v) } }, support = stringResource(if (s.pro) R.string.live_tools_pro_text else R.string.live_tools_simple_text),
        )
        SwitchRow(stringResource(R.string.live_centre_marker), s.showCentre, { v -> set { it.copy(showCentre = v) } })
        SwitchRow(stringResource(R.string.live_hottest), s.showHot, { v -> set { it.copy(showHot = v) } })
        SwitchRow(stringResource(R.string.live_coldest), s.showCold, { v -> set { it.copy(showCold = v) } })
        if (s.pro) {
            Title(R.string.live_tools_add)
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
                for ((type, name, icon) in KINDS) FilledTonalButton({
                    if (type == ToolType.POLYGON) {
                        if (s.tools.count { it.type != ToolType.SPOT } >= MAX_SHAPES) toast(context, R.string.live_tools_full)
                        else { ui.selected = null; ui.draft = emptyList(); ui.sheet = null }
                    } else {
                        val id = graph.addTool(type)
                        if (id == null) toast(context, R.string.live_tools_full) else { ui.selected = id; ui.sheet = null }
                    }
                }) {
                    Icon(icon, null, Modifier.size(18.dp))
                    Text(stringResource(name), Modifier.padding(start = 6.dp))
                }
            }
            if (s.tools.isNotEmpty()) {
                Title(R.string.live_tools_list)
                s.tools.forEach { t -> ToolItem(t, s, ui, open == t.id) { open = if (open == t.id) null else t.id } }
                TextButton({ clear = true }, Modifier.padding(horizontal = 4.dp)) { Text(stringResource(R.string.live_tools_delete_all), color = MaterialTheme.colorScheme.error) }
            }
            RowDivider()
            Difference(s, ::set)
            ChoiceRow(stringResource(R.string.live_panel), Settings.Panel.entries.map { it to panelName(it) }, s.panel, { v -> set { it.copy(panel = v) } }, support = stringResource(R.string.live_panel_text))
        }
    }
    if (clear) ConfirmDialog(stringResource(R.string.live_tools_delete_all), stringResource(R.string.live_tools_delete_all_text), stringResource(R.string.delete), { clear = false }, destructive = true) {
        graph.removeTools(s.tools.map { it.id }.toSet(), context)
    }
}

private val KINDS: List<Triple<ToolType, Int, ImageVector>> = listOf(
    Triple(ToolType.SPOT, R.string.live_tool_spot, Icons.Rounded.Add),
    Triple(ToolType.LINE, R.string.live_tool_line, Icons.Rounded.HorizontalRule),
    Triple(ToolType.RECT, R.string.live_tool_rect, Icons.Rounded.CropSquare),
    Triple(ToolType.ELLIPSE, R.string.live_tool_ellipse, Icons.Rounded.RadioButtonUnchecked),
    Triple(ToolType.POLYGON, R.string.live_tool_polygon, Icons.Rounded.Pentagon),
)

@Composable
private fun Title(text: Int) = Text(
    stringResource(text), Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
)

@Composable
private fun ToolItem(t: Tool, s: Settings, ui: LiveUi, open: Boolean, onToggle: () -> Unit) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    var rename by remember { mutableStateOf(false) }
    var emissivity by remember { mutableStateOf(false) }
    val label = Format.label(t, s.tools)
    val icon = KINDS.first { it.first == t.type }.third
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onToggle).heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.padding(end = 16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            ToolValues(s, t)
        }
        Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, stringResource(if (open) R.string.live_collapse else R.string.live_expand))
    }
    if (open) Column(Modifier.padding(start = 40.dp)) {
        NavRow(stringResource(R.string.live_tool_rename), { rename = true }, value = t.name.ifBlank { null }, chevron = false)
        NavRow(
            stringResource(R.string.live_tool_emissivity), { emissivity = true }, chevron = false,
            value = t.emissivity?.let { Format.number(it, 2) } ?: stringResource(R.string.live_tool_emissivity_profile, Format.number(s.profile.emissivity, 2)),
        )
        if (t.emissivity != null) NavRow(stringResource(R.string.live_tool_emissivity_reset), { graph.changeTool(t.id) { it.copy(emissivity = null) } }, chevron = false)
        NavRow(stringResource(R.string.live_tool_show), { ui.selected = t.id; ui.sheet = null }, chevron = false)
        NavRow(stringResource(R.string.live_tool_delete), { graph.removeTools(setOf(t.id), context) }, chevron = false)
    }
    if (rename) TextDialog(stringResource(R.string.live_tool_rename), t.name, { rename = false }, allowEmpty = true) { n -> graph.changeTool(t.id) { it.copy(name = n) }; rename = false }
    if (emissivity) NumberDialog(
        stringResource(R.string.live_tool_emissivity), t.emissivity ?: s.profile.emissivity, 0.01f..1f, "", 2, stringResource(R.string.live_tool_emissivity_text), { emissivity = false },
    ) { v -> graph.changeTool(t.id) { it.copy(emissivity = v) }; emissivity = false }
}

/** Difference between any two readings. */
@Composable
private fun Difference(s: Settings, set: ((Settings) -> Settings) -> Unit) {
    val d = s.delta
    SwitchRow(
        stringResource(R.string.live_delta), d != null, { v -> set { it.copy(delta = if (v) Delta("hot", "cold") else null) } }, support = stringResource(R.string.live_delta_text),
    )
    if (d == null) return
    val refs = listOf("hot", "centre", "cold") + s.tools.flatMap { t -> if (t.type == ToolType.SPOT) listOf(t.id) else listOf("${t.id}:avg", "${t.id}:max", "${t.id}:min") }
    val options = refs.map { it to refName(it, s) }
    ChoiceRow(stringResource(R.string.live_delta_a), options, d.a, { v -> set { it.copy(delta = it.delta?.copy(a = v)) } })
    ChoiceRow(stringResource(R.string.live_delta_b), options, d.b, { v -> set { it.copy(delta = it.delta?.copy(b = v)) } })
}
