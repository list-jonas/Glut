package dev.listjonas.glut.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.listjonas.glut.R
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.Notice
import dev.listjonas.glut.ui.Route
import dev.listjonas.glut.ui.ScreenColumn
import dev.listjonas.glut.ui.ScreenFrame

/** `link`: the screen that belongs to the topic. */
private class Topic(val title: Int, val text: Int, val icon: ImageVector, val link: Route? = null, val linkText: Int = 0)

private val TOPICS = listOf(
    Topic(R.string.help_start, R.string.help_start_text, Icons.Rounded.RocketLaunch),
    Topic(R.string.help_emissivity, R.string.help_emissivity_text, Icons.Rounded.AutoAwesome, Route.Environment, R.string.settings_environment),
    Topic(R.string.help_distance, R.string.help_distance_text, Icons.Rounded.Straighten),
    Topic(R.string.help_glass, R.string.help_glass_text, Icons.Rounded.WaterDrop),
    Topic(R.string.help_shutter, R.string.help_shutter_text, Icons.Rounded.Camera, Route.Calibration, R.string.settings_calibration),
    Topic(R.string.help_flat, R.string.help_flat_text, Icons.Rounded.Gradient, Route.FlatWizard, R.string.calib_wizard),
    Topic(R.string.help_fusion, R.string.help_fusion_text, Icons.Rounded.Layers, Route.Alignment, R.string.calib_alignment),
    Topic(R.string.help_limits, R.string.help_limits_text, Icons.Rounded.HealthAndSafety),
    Topic(R.string.help_connection, R.string.help_connection_text, Icons.Rounded.Usb, Route.Diagnostics, R.string.settings_diagnostics),
)

@Composable
fun HelpScreen() {
    val nav = LocalNav.current
    ScreenFrame(stringResource(R.string.settings_help), nav::back) { p ->
        ScreenColumn(p, spacing = 12.dp) {
            Notice(stringResource(R.string.help_safety), warning = true)
            TOPICS.forEachIndexed { i, t -> TopicCard(t, i == 0) }
            Text(stringResource(R.string.help_independent), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TopicCard(t: Topic, first: Boolean) {
    val nav = LocalNav.current
    var open by rememberSaveable(t.title) { mutableStateOf(first) }
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "arrow")
    val state = stringResource(if (open) R.string.help_expanded else R.string.help_collapsed)
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.semantics { heading(); stateDescription = state }.heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(t.icon, null, tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(t.title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(24.dp).rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AnimatedVisibility(open) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    stringResource(t.text).split("\n\n").forEach { Text(it, style = MaterialTheme.typography.bodyLarge) }
                    if (t.link != null) TextButton({ nav.open(t.link) }) { Text(stringResource(R.string.help_open, stringResource(t.linkText))) }
                }
            }
        }
    }
}
