package dev.listjonas.glut.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Camera
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.BuildInfo
import dev.listjonas.glut.R
import dev.listjonas.glut.core.RangeMode
import dev.listjonas.glut.data.PhotoKind
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.ThemeMode
import dev.listjonas.glut.ui.BaseRow
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.Group
import dev.listjonas.glut.ui.Language
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.Route
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.ScreenColumn
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Section

internal fun Group.title() = when (this) {
    Group.MEASUREMENT -> R.string.settings_measurement
    Group.IMAGE -> R.string.settings_image
    Group.ALARMS -> R.string.settings_alarms
    Group.CAPTURE -> R.string.settings_capture
    Group.GENERAL -> R.string.settings_general
}

@Composable
fun SettingsScreen() {
    val nav = LocalNav.current
    // On wide windows a group opens next to the list and is not a screen of its own, so "back" always leaves the settings.
    var selected by rememberSaveable { mutableStateOf(Group.MEASUREMENT) }
    ScreenFrame(stringResource(R.string.settings_title), nav::back) { p ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth < 840.dp) ScreenColumn(p) { Entries(null) { nav.open(Route.SettingsGroup(it)) } }
            else {
                val d = LocalLayoutDirection.current
                val v = PaddingValues(top = p.calculateTopPadding(), bottom = p.calculateBottomPadding())
                Row(Modifier.fillMaxSize().padding(start = p.calculateStartPadding(d), end = p.calculateEndPadding(d))) {
                    Box(Modifier.width(380.dp)) { ScreenColumn(v) { Entries(selected) { selected = it } } }
                    Box(Modifier.weight(1f)) { key(selected) { ScreenColumn(v) { GroupContent(selected) } } }
                }
            }
        }
    }
}

/** `selected` is null when groups open as their own screen. */
@Composable
private fun Entries(selected: Group?, onGroup: (Group) -> Unit) {
    val graph = LocalGraph.current
    val nav = LocalNav.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    @Composable fun group(g: Group, icon: ImageVector, support: String) = Entry(stringResource(g.title()), support, icon, selected?.let { it == g }) { onGroup(g) }

    Section {
        group(Group.MEASUREMENT, Icons.Rounded.Thermostat, measurementSummary(s))
        RowDivider(56.dp)
        group(Group.IMAGE, Icons.Rounded.Image, stringResource(if (s.optimise) R.string.settings_image_optimised else R.string.settings_image_plain))
        RowDivider(56.dp)
        NavRow(stringResource(R.string.settings_calibration), { nav.open(Route.Calibration) }, calibrationSummary(s), Icons.Rounded.Camera)
        RowDivider(56.dp)
        group(Group.ALARMS, Icons.Rounded.NotificationsActive, alarmSummary(s))
        RowDivider(56.dp)
        group(Group.CAPTURE, Icons.Rounded.PhotoCamera, captureSummary(s))
        RowDivider(56.dp)
        group(Group.GENERAL, Icons.Rounded.Tune, generalSummary(s))
    }
    Section {
        NavRow(stringResource(R.string.settings_help), { nav.open(Route.Help) }, stringResource(R.string.settings_help_support), Icons.AutoMirrored.Rounded.HelpOutline)
        RowDivider(56.dp)
        NavRow(stringResource(R.string.settings_diagnostics), { nav.open(Route.Diagnostics) }, stringResource(R.string.settings_diagnostics_support), Icons.Rounded.MonitorHeart)
        RowDivider(56.dp)
        NavRow(stringResource(R.string.settings_licences), { nav.open(Route.Licences) }, null, Icons.Rounded.Description)
        RowDivider(56.dp)
        BaseRow(stringResource(R.string.settings_version, BuildInfo.VERSION), support = stringResource(R.string.settings_independent), icon = Icons.Rounded.Info)
    }
}

@Composable
private fun Entry(title: String, support: String, icon: ImageVector, selected: Boolean?, onClick: () -> Unit) = BaseRow(
    title,
    when (selected) {
        null -> Modifier.clickable(role = Role.Button, onClick = onClick)
        else -> Modifier.selectable(selected, role = Role.Tab, onClick = onClick).then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
    },
    support, icon,
) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable
private fun measurementSummary(s: Settings) = listOf(
    stringResource(if (s.pro) R.string.settings_mode_pro else R.string.settings_mode_simple), Format.symbol(s.unit), rangeModeName(s.rangeMode), profileName(s.profile),
).joinToString(" · ")

@Composable
internal fun rangeModeName(m: RangeMode) = stringResource(when (m) { RangeMode.HIGH -> R.string.settings_range_high; RangeMode.WIDE -> R.string.settings_range_wide; RangeMode.AUTO -> R.string.settings_range_auto })

@Composable
private fun calibrationSummary(s: Settings) = listOf(
    stringResource(if (s.autoShutter.on) R.string.settings_shutter_auto else R.string.settings_shutter_manual),
    stringResource(if (s.flat.on && s.flat.active.isNotEmpty()) R.string.settings_flat_on else R.string.settings_flat_off),
).joinToString(" · ")

@Composable
private fun alarmSummary(s: Settings) = listOfNotNull(
    if (s.alarms.high.on) stringResource(R.string.settings_alarm_above, Format.temp(s.alarms.high.threshold, s.unit)) else null,
    if (s.alarms.low.on) stringResource(R.string.settings_alarm_below, Format.temp(s.alarms.low.threshold, s.unit)) else null,
).ifEmpty { listOf(stringResource(R.string.settings_alarm_none)) }.joinToString(" · ")

@Composable
internal fun photoKindName(k: PhotoKind) = stringResource(
    when (k) { PhotoKind.SCREEN -> R.string.settings_kind_screen; PhotoKind.THERMAL -> R.string.settings_kind_thermal; PhotoKind.VISIBLE -> R.string.settings_kind_visible; PhotoKind.COMPOSITE -> R.string.settings_kind_composite },
)

@Composable
private fun captureSummary(s: Settings) = listOfNotNull(
    photoKindName(s.capture.kind),
    if (s.capture.timerS > 0) stringResource(R.string.settings_timer_value, s.capture.timerS) else null,
    if (s.capture.hevc) "HEVC" else "H.264",
).joinToString(" · ")

@Composable
internal fun languageName(tag: String) = stringResource(when (tag) { "de" -> R.string.settings_language_de; "en" -> R.string.settings_language_en; else -> R.string.settings_language_system })

@Composable
internal fun themeName(t: ThemeMode) = stringResource(when (t) { ThemeMode.SYSTEM -> R.string.settings_theme_system; ThemeMode.LIGHT -> R.string.settings_theme_light; ThemeMode.DARK -> R.string.settings_theme_dark })

@Composable
private fun generalSummary(s: Settings) = listOf(
    stringResource(R.string.settings_language_value, languageName(Language.get(LocalContext.current))),
    stringResource(R.string.settings_theme_value, themeName(s.theme)),
).joinToString(" · ")
