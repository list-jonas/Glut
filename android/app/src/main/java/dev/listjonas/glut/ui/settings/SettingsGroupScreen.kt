package dev.listjonas.glut.ui.settings

import android.Manifest
import android.os.Build
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.listjonas.glut.R
import dev.listjonas.glut.core.FRAME_RATES
import dev.listjonas.glut.core.GainController
import dev.listjonas.glut.core.RangeMode
import dev.listjonas.glut.core.ToneMode
import dev.listjonas.glut.data.AlarmSide
import dev.listjonas.glut.data.Alarms
import dev.listjonas.glut.data.CaptureSettings
import dev.listjonas.glut.data.PhotoKind
import dev.listjonas.glut.data.Settings
import dev.listjonas.glut.data.TempUnit
import dev.listjonas.glut.data.ThemeMode
import dev.listjonas.glut.data.Upscale
import dev.listjonas.glut.engine.Phase
import dev.listjonas.glut.ui.ChoiceRow
import dev.listjonas.glut.ui.ConfirmDialog
import dev.listjonas.glut.ui.Format
import dev.listjonas.glut.ui.Group
import dev.listjonas.glut.ui.Language
import dev.listjonas.glut.ui.LocalGraph
import dev.listjonas.glut.ui.LocalNav
import dev.listjonas.glut.ui.NavRow
import dev.listjonas.glut.ui.Notice
import dev.listjonas.glut.ui.NumberDialog
import dev.listjonas.glut.ui.Route
import dev.listjonas.glut.ui.RowDivider
import dev.listjonas.glut.ui.ScreenColumn
import dev.listjonas.glut.ui.ScreenFrame
import dev.listjonas.glut.ui.Section
import dev.listjonas.glut.ui.SegmentRow
import dev.listjonas.glut.ui.SwitchRow
import dev.listjonas.glut.ui.TemperatureRow
import dev.listjonas.glut.ui.TextDialog
import dev.listjonas.glut.ui.live.VisibleRotation
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun SettingsGroupScreen(group: Group) {
    val nav = LocalNav.current
    ScreenFrame(stringResource(group.title()), nav::back) { p -> ScreenColumn(p) { GroupContent(group) } }
}

/** The sections of one group; also the right pane on wide windows. */
@Composable
internal fun GroupContent(group: Group) {
    val graph = LocalGraph.current
    val s by graph.settings.state.collectAsStateWithLifecycle()
    val set: ((Settings) -> Settings) -> Unit = graph.settings::update
    when (group) {
        Group.MEASUREMENT -> Measurement(s, set)
        Group.IMAGE -> ImageGroup(s, set)
        Group.ALARMS -> AlarmGroup(s, set)
        Group.CAPTURE -> CaptureGroup(s) { f -> set { it.copy(capture = f(it.capture)) } }
        Group.GENERAL -> General(s, set)
    }
}

private typealias Change = ((Settings) -> Settings) -> Unit

@Composable
private fun Measurement(s: Settings, set: Change) {
    val nav = LocalNav.current
    Section {
        SegmentRow(
            stringResource(R.string.settings_mode), listOf(false to stringResource(R.string.settings_mode_simple), true to stringResource(R.string.settings_mode_pro)), s.pro,
            { v -> set { it.copy(pro = v) } }, stringResource(if (s.pro) R.string.settings_mode_pro_text else R.string.settings_mode_simple_text),
        )
        RowDivider()
        SegmentRow(stringResource(R.string.settings_unit), TempUnit.entries.map { it to Format.symbol(it) }, s.unit, { v -> set { it.copy(unit = v) } })
        RowDivider()
        NavRow(
            stringResource(R.string.settings_environment), { nav.open(Route.Environment) },
            stringResource(R.string.settings_environment_value, profileName(s.profile), Format.number(s.profile.emissivity, 2), Format.number(s.profile.distance, 2)),
        )
    }
    fun span(a: Float, b: Float) = Format.temp(a, s.unit, digits = 0) + " … " + Format.temp(b, s.unit, digits = 0)
    val high = span(GainController.HIGH_MIN, GainController.HIGH_MAX)
    val wide = span(GainController.LOW_MIN, GainController.LOW_MAX)
    Section(stringResource(R.string.settings_range_mode), stringResource(R.string.settings_range_limits)) {
        ChoiceRow(
            stringResource(R.string.settings_range_mode_title), RangeMode.entries.map { it to rangeModeName(it) }, s.rangeMode, { v -> set { it.copy(rangeMode = v) } },
            when (s.rangeMode) {
                RangeMode.HIGH -> stringResource(R.string.settings_range_high_text, high)
                RangeMode.WIDE -> stringResource(R.string.settings_range_wide_text, wide)
                RangeMode.AUTO -> stringResource(R.string.settings_range_auto_text, Format.temp(115f, s.unit, digits = 0), Format.temp(100f, s.unit, digits = 0))
            },
        )
    }
    Section(stringResource(R.string.settings_colours), stringResource(R.string.settings_colours_text)) {
        SegmentRow(
            stringResource(R.string.settings_colour_range), listOf(true to stringResource(R.string.settings_automatic), false to stringResource(R.string.settings_manual)), s.range.auto,
            { v -> set { it.copy(range = it.range.copy(auto = v)) } },
        )
        RowDivider()
        if (s.range.auto) {
            val f = s.unit.deltaFactor
            NumberSlider(
                stringResource(R.string.settings_min_span), s.minSpan * f, 0.5f * f..10f * f, 0.5f * f, 1, s.unit.deltaSymbol, { v -> set { it.copy(minSpan = (v / f).coerceIn(0.5f, 10f)) } },
                stringResource(R.string.settings_min_span_text),
            )
        } else {
            // Both ends push each other so that the range never becomes empty.
            TemperatureRow(stringResource(R.string.settings_range_hi), s.range.hi, s.unit, { v -> set { it.copy(range = it.range.copy(hi = v, lo = min(it.range.lo, v - 1f))) } }, -39f..700f)
            RowDivider()
            TemperatureRow(stringResource(R.string.settings_range_lo), s.range.lo, s.unit, { v -> set { it.copy(range = it.range.copy(lo = v, hi = max(it.range.hi, v + 1f))) } }, -40f..699f)
        }
    }
    Section(stringResource(R.string.settings_markers)) {
        SwitchRow(stringResource(R.string.settings_marker_centre), s.showCentre, { v -> set { it.copy(showCentre = v) } })
        RowDivider()
        SwitchRow(stringResource(R.string.settings_marker_hot), s.showHot, { v -> set { it.copy(showHot = v) } })
        RowDivider()
        SwitchRow(stringResource(R.string.settings_marker_cold), s.showCold, { v -> set { it.copy(showCold = v) } })
    }
}

@Composable
private fun ImageGroup(s: Settings, set: Change) {
    val source by LocalGraph.current.sources.state.collectAsStateWithLifecycle()
    if (source.phase == Phase.STREAMING) LivePreview(maxHeight = 220.dp)
    Section(stringResource(R.string.settings_processing), stringResource(R.string.settings_processing_text)) {
        SwitchRow(stringResource(R.string.settings_optimise), s.optimise, { v -> set { it.copy(optimise = v) } }, stringResource(R.string.settings_optimise_text))
        RowDivider()
        SegmentRow(
            stringResource(R.string.settings_tone),
            listOf(ToneMode.LINEAR to stringResource(R.string.settings_tone_linear), ToneMode.HISTOGRAM to stringResource(R.string.settings_tone_histogram), ToneMode.DETAIL to stringResource(R.string.settings_tone_detail)),
            s.tone, { v -> set { it.copy(tone = v) } },
            stringResource(when (s.tone) { ToneMode.LINEAR -> R.string.settings_tone_linear_text; ToneMode.HISTOGRAM -> R.string.settings_tone_histogram_text; ToneMode.DETAIL -> R.string.settings_tone_detail_text }),
            s.optimise,
        )
        RowDivider()
        NumberSlider(stringResource(R.string.settings_sharpness), s.sharpness * 100, 0f..100f, 1f, 0, "%", { v -> set { it.copy(sharpness = v / 100) } }, enabled = s.optimise)
        RowDivider()
        SegmentRow(
            stringResource(R.string.settings_denoise),
            listOf(0 to stringResource(R.string.off), 1 to stringResource(R.string.settings_low), 2 to stringResource(R.string.settings_medium), 3 to stringResource(R.string.settings_high)),
            s.denoise, { v -> set { it.copy(denoise = v) } }, stringResource(R.string.settings_denoise_text), s.optimise,
        )
        RowDivider()
        SegmentRow(
            stringResource(R.string.settings_upscale),
            listOf(Upscale.NEAREST to stringResource(R.string.settings_upscale_nearest), Upscale.BILINEAR to stringResource(R.string.settings_upscale_bilinear), Upscale.BICUBIC to stringResource(R.string.settings_upscale_bicubic)),
            s.upscale, { v -> set { it.copy(upscale = v) } }, stringResource(R.string.settings_upscale_text), s.optimise,
        )
    }
    val slower by LocalGraph.current.sources.slower.collectAsStateWithLifecycle()
    Section(stringResource(R.string.settings_rate_section)) {
        SegmentRow(
            stringResource(R.string.settings_rate), FRAME_RATES.map { it to if (it == FRAME_RATES[0]) stringResource(R.string.settings_rate_max) else it.toString() }, s.frameRate, { v -> set { it.copy(frameRate = v) } },
            stringResource(when (slower) { true -> R.string.settings_rate_camera; false -> R.string.settings_rate_phone; null -> R.string.settings_rate_unknown }),
        )
        RowDivider()
        SegmentRow(
            stringResource(R.string.settings_standby), listOf(0, 1, 2, 5).map { it to if (it == 0) stringResource(R.string.off) else stringResource(R.string.settings_minutes, it) }, s.standbyMin,
            { v -> set { it.copy(standbyMin = v) } }, stringResource(R.string.settings_standby_text),
        )
    }
    Section(stringResource(R.string.settings_colour_adjust)) {
        NumberSlider(stringResource(R.string.settings_brightness), s.brightness.toFloat(), 0f..255f, 1f, 0, "", { v -> set { it.copy(brightness = v.roundToInt()) } })
        RowDivider()
        NumberSlider(stringResource(R.string.settings_contrast), s.contrast.toFloat(), 0f..255f, 1f, 0, "", { v -> set { it.copy(contrast = v.roundToInt()) } }, stringResource(R.string.settings_neutral_128))
        RowDivider()
        SwitchRow(stringResource(R.string.settings_invert), s.inverted, { v -> set { it.copy(inverted = v) } }, stringResource(R.string.settings_invert_text))
    }
    Section(stringResource(R.string.settings_orientation)) {
        SwitchRow(stringResource(R.string.settings_autorotate), s.autoRotate, { v -> set { it.copy(autoRotate = v) } }, stringResource(R.string.settings_autorotate_text))
        RowDivider()
        SegmentRow(stringResource(R.string.settings_rotate), (0..3).map { it to "${it * 90}°" }, s.quarter, { v -> set { it.copy(quarter = v) } }, stringResource(if (s.autoRotate) R.string.settings_rotate_extra else R.string.settings_rotate_fixed))
        RowDivider()
        SwitchRow(stringResource(R.string.settings_mirror_h), s.mirrorH, { v -> set { it.copy(mirrorH = v) } })
        RowDivider()
        SwitchRow(stringResource(R.string.settings_mirror_v), s.mirrorV, { v -> set { it.copy(mirrorV = v) } })
        RowDivider()
        VisibleRotation(s, set)
    }
    var ask by remember { mutableStateOf(false) }
    Section { NavRow(stringResource(R.string.settings_image_reset), { ask = true }, chevron = false) }
    if (ask) ConfirmDialog(stringResource(R.string.settings_image_reset), stringResource(R.string.settings_image_reset_text), stringResource(R.string.reset), { ask = false }) {
        val d = Settings()
        set {
            it.copy(
                optimise = d.optimise, brightness = d.brightness, contrast = d.contrast, sharpness = d.sharpness, tone = d.tone, denoise = d.denoise, upscale = d.upscale,
                quarter = d.quarter, mirrorH = d.mirrorH, mirrorV = d.mirrorV, autoRotate = d.autoRotate, visibleTurn = d.visibleTurn, inverted = d.inverted,
            )
        }
    }
}

@Composable
private fun AlarmGroup(s: Settings, set: Change) {
    val a = s.alarms
    fun change(f: (Alarms) -> Alarms) = set { it.copy(alarms = f(it.alarms)) }
    if (s.alarmPaused) Notice(stringResource(R.string.settings_alarm_paused), warning = true) {
        TextButton({ set { it.copy(pro = true) } }) { Text(stringResource(R.string.settings_switch_pro)) }
    }
    Section(stringResource(R.string.settings_alarm_temperature), stringResource(R.string.settings_alarm_hysteresis, Format.delta(1f, s.unit, if (s.unit == TempUnit.F) 1 else 0))) {
        AlarmRows(R.string.settings_alarm_high, a.high, s.unit) { f -> change { it.copy(high = f(it.high)) } }
        RowDivider()
        AlarmRows(R.string.settings_alarm_low, a.low, s.unit) { f -> change { it.copy(low = f(it.low)) } }
        RowDivider()
        val targets = listOf<Pair<String?, String>>(null to stringResource(R.string.settings_alarm_whole)) + s.tools.map { it.id to Format.label(it, s.tools) }
        ChoiceRow(
            stringResource(R.string.settings_alarm_target), targets, a.target, { v -> change { it.copy(target = v) } },
            stringResource(if (s.tools.isEmpty()) R.string.settings_alarm_target_none else R.string.settings_alarm_target_text),
        )
    }
    val any = a.high.on || a.low.on || s.burn.on
    Section(stringResource(R.string.settings_alarm_how)) {
        SwitchRow(stringResource(R.string.settings_alarm_sound), a.sound, { v -> change { it.copy(sound = v) } }, stringResource(R.string.settings_alarm_sound_text), enabled = any)
        RowDivider()
        SwitchRow(stringResource(R.string.settings_alarm_vibrate), a.vibrate, { v -> change { it.copy(vibrate = v) } }, enabled = any)
        RowDivider()
        SwitchRow(stringResource(R.string.settings_alarm_flash), a.flash, { v -> change { it.copy(flash = v) } }, stringResource(R.string.settings_alarm_flash_text), enabled = any)
    }
    Section(stringResource(R.string.settings_burn), stringResource(R.string.settings_burn_footer)) {
        SwitchRow(stringResource(R.string.settings_burn_on), s.burn.on, { v -> set { it.copy(burn = it.burn.copy(on = v)) } }, stringResource(R.string.settings_burn_text))
        RowDivider()
        TemperatureRow(stringResource(R.string.settings_threshold), s.burn.threshold, s.unit, { v -> set { it.copy(burn = it.burn.copy(threshold = v)) } }, 60f..600f, enabled = s.burn.on)
        RowDivider()
        NumberSlider(stringResource(R.string.settings_burn_seconds), s.burn.seconds, 1f..15f, 1f, 0, "s", { v -> set { it.copy(burn = it.burn.copy(seconds = v)) } }, enabled = s.burn.on)
    }
}

@Composable
private fun AlarmRows(title: Int, side: AlarmSide, unit: TempUnit, change: ((AlarmSide) -> AlarmSide) -> Unit) {
    SwitchRow(stringResource(title), side.on, { v -> change { it.copy(on = v) } })
    TemperatureRow(stringResource(R.string.settings_threshold), side.threshold, unit, { v -> change { it.copy(threshold = v) } }, enabled = side.on)
}

@Composable
private fun CaptureGroup(s: Settings, set: ((CaptureSettings) -> CaptureSettings) -> Unit) {
    val graph = LocalGraph.current
    val c = s.capture
    Section(stringResource(R.string.settings_photo), stringResource(R.string.settings_photo_text)) {
        ChoiceRow(
            stringResource(R.string.settings_kind), PhotoKind.entries.map { it to photoKindName(it) }, c.kind, { v -> set { it.copy(kind = v) } },
            stringResource(when (c.kind) { PhotoKind.SCREEN -> R.string.settings_kind_screen_text; PhotoKind.THERMAL -> R.string.settings_kind_thermal_text; PhotoKind.VISIBLE -> R.string.settings_kind_visible_text; PhotoKind.COMPOSITE -> R.string.settings_kind_composite_text }),
        )
        RowDivider()
        SwitchRow(stringResource(R.string.settings_overlay), c.overlay, { v -> set { it.copy(overlay = v) } }, stringResource(R.string.settings_overlay_text))
        RowDivider()
        SegmentRow(
            stringResource(R.string.settings_timer), listOf(0, 3, 5, 10).map { it to if (it == 0) stringResource(R.string.off) else stringResource(R.string.calib_seconds, it) },
            c.timerS, { v -> set { it.copy(timerS = v) } },
        )
        RowDivider()
        NumberSlider(stringResource(R.string.settings_burst), c.burstMs.toFloat(), 200f..2000f, 100f, 0, "ms", { v -> set { it.copy(burstMs = v.roundToInt()) } }, stringResource(R.string.settings_burst_text))
    }
    Section(stringResource(R.string.settings_interval), stringResource(R.string.settings_interval_text)) {
        SwitchRow(stringResource(R.string.settings_interval_on), c.intervalS > 0, { v -> set { it.copy(intervalS = if (v) 10 else 0) } })
        if (c.intervalS > 0) {
            var every by remember { mutableStateOf(false) }
            var count by remember { mutableStateOf(false) }
            RowDivider()
            NavRow(stringResource(R.string.settings_interval_every), { every = true }, value = duration(c.intervalS), chevron = false)
            RowDivider()
            NavRow(
                stringResource(R.string.settings_interval_count), { count = true }, chevron = false,
                value = if (c.intervalCount == 0) stringResource(R.string.settings_unlimited) else pluralStringResource(R.plurals.settings_pictures, c.intervalCount, c.intervalCount),
            )
            if (every) NumberDialog(stringResource(R.string.settings_interval_every), c.intervalS.toFloat(), 1f..3600f, "s", 0, onDismiss = { every = false }) { v -> set { it.copy(intervalS = v.roundToInt()) }; every = false }
            if (count) NumberDialog(stringResource(R.string.settings_interval_count), c.intervalCount.toFloat(), 0f..9999f, "", 0, stringResource(R.string.settings_zero_unlimited), { count = false }) { v -> set { it.copy(intervalCount = v.roundToInt()) }; count = false }
        }
    }
    Section(stringResource(R.string.settings_watermark), stringResource(R.string.settings_watermark_text)) {
        SwitchRow(stringResource(R.string.settings_watermark_time), c.watermarkTime, { v -> set { it.copy(watermarkTime = v) } })
        RowDivider()
        SwitchRow(stringResource(R.string.settings_watermark_palette), c.watermarkPalette, { v -> set { it.copy(watermarkPalette = v) } })
        RowDivider()
        SwitchRow(stringResource(R.string.settings_watermark_emissivity), c.watermarkEmissivity, { v -> set { it.copy(watermarkEmissivity = v) } })
        RowDivider()
        var place by remember { mutableStateOf(false) }
        NavRow(stringResource(R.string.settings_place), { place = true }, stringResource(R.string.settings_place_text), value = c.place.ifBlank { stringResource(R.string.off) }, chevron = false)
        if (place) TextDialog(stringResource(R.string.settings_place), c.place, { place = false }, allowEmpty = true, label = stringResource(R.string.settings_place)) { v -> set { it.copy(place = v) }; place = false }
    }
    val mic = rememberPermission(Manifest.permission.RECORD_AUDIO) { set { it.copy(audio = true) } }
    Section(stringResource(R.string.settings_video)) {
        SegmentRow(stringResource(R.string.settings_codec), listOf(false to "H.264", true to "HEVC (H.265)"), c.hevc, { v -> set { it.copy(hevc = v) } }, stringResource(if (c.hevc) R.string.settings_codec_hevc else R.string.settings_codec_avc))
        RowDivider()
        SwitchRow(
            stringResource(R.string.settings_audio), c.audio && mic.granted, { v -> if (!v) set { it.copy(audio = false) } else if (mic.granted) set { it.copy(audio = true) } else mic.ask() },
            stringResource(if (mic.blocked) R.string.settings_audio_blocked else if (c.speed > 1) R.string.settings_audio_speed else R.string.settings_audio_text),
        )
        RowDivider()
        ChoiceRow(
            stringResource(R.string.settings_speed), listOf(1, 5, 10, 30, 60).map { it to if (it == 1) stringResource(R.string.settings_speed_normal) else "$it×" }, c.speed, { v -> set { it.copy(speed = v) } },
            if (c.speed > 1) pluralStringResource(R.plurals.settings_speed_example, 60 / c.speed, 60 / c.speed) else stringResource(R.string.settings_speed_text),
        )
        RowDivider()
        SwitchRow(stringResource(R.string.settings_pause_shutter), s.shutterPauseInVideo, { v -> graph.settings.update { it.copy(shutterPauseInVideo = v) } }, stringResource(R.string.settings_pause_shutter_text))
    }
    Section(stringResource(R.string.settings_storage), stringResource(R.string.settings_library_footer)) {
        if (Build.VERSION.SDK_INT >= 29) SwitchRow(stringResource(R.string.settings_library), c.toLibrary, { v -> set { it.copy(toLibrary = v) } }, stringResource(R.string.settings_library_text))
        else {
            val storage = rememberPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) { set { it.copy(toLibrary = true) } }
            SwitchRow(
                stringResource(R.string.settings_library), c.toLibrary && storage.granted,
                { v -> if (!v) set { it.copy(toLibrary = false) } else if (storage.granted) set { it.copy(toLibrary = true) } else storage.ask() },
                stringResource(if (storage.blocked) R.string.settings_library_blocked else R.string.settings_library_text),
            )
        }
    }
}

@Composable
private fun General(s: Settings, set: Change) {
    val context = LocalContext.current
    var tag by remember { mutableStateOf(Language.get(context)) }
    Section {
        ChoiceRow(stringResource(R.string.settings_language), listOf("", "de", "en").map { it to languageName(it) }, tag, { v ->
            if (v != tag) { tag = v; context.activity()?.let { Language.set(it, v) } }
        })
        RowDivider()
        SegmentRow(stringResource(R.string.settings_theme), ThemeMode.entries.map { it to themeName(it) }, s.theme, { v -> set { it.copy(theme = v) } }, stringResource(R.string.settings_theme_text))
        if (Build.VERSION.SDK_INT >= 31) {
            RowDivider()
            SwitchRow(stringResource(R.string.settings_dynamic), s.dynamicColor, { v -> set { it.copy(dynamicColor = v) } }, stringResource(R.string.settings_dynamic_text))
        }
    }
    Section {
        SwitchRow(stringResource(R.string.settings_keep_on), s.keepScreenOn, { v -> set { it.copy(keepScreenOn = v) } }, stringResource(R.string.settings_keep_on_text))
        RowDivider()
        SwitchRow(stringResource(R.string.settings_haptics), s.haptics, { v -> set { it.copy(haptics = v) } })
        RowDivider()
        SwitchRow(stringResource(R.string.settings_fps), s.showFps, { v -> set { it.copy(showFps = v) } }, stringResource(R.string.settings_fps_text))
    }
    var ask by remember { mutableStateOf(false) }
    Section(footer = stringResource(R.string.settings_reset_footer)) { NavRow(stringResource(R.string.settings_reset_all), { ask = true }, chevron = false) }
    if (ask) ConfirmDialog(stringResource(R.string.settings_reset_all), stringResource(R.string.settings_reset_text), stringResource(R.string.reset), { ask = false }, destructive = true) { set { Settings() } }
}
