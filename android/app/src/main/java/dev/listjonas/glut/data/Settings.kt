package dev.listjonas.glut.data

import dev.listjonas.glut.core.Alignment
import dev.listjonas.glut.core.AutoShutterConfig
import dev.listjonas.glut.core.GlutMeta
import dev.listjonas.glut.core.RadiometricParams
import dev.listjonas.glut.core.RangeMode
import dev.listjonas.glut.core.ToneMode
import dev.listjonas.glut.core.Tool
import dev.listjonas.glut.core.Turning
import dev.listjonas.glut.core.UserPalette
import dev.listjonas.glut.core.VisibleTurn
import dev.listjonas.glut.core.turn
import kotlinx.serialization.Serializable

@Serializable enum class TempUnit { C, F, K }
@Serializable enum class ViewMode(val key: String) {
    THERMAL("thermal"), VISIBLE("visible"), FUSION("fusion"), EDGES("edges"), HOTSPOT("hotspot"),
    PIP("pip"), SIDE("sideBySide"), SPLIT("split");

    val needsVisible get() = this != THERMAL
    companion object { fun of(k: String) = entries.firstOrNull { it.key.equals(k, true) } ?: THERMAL }
}
@Serializable enum class BandMode(val key: String) {
    OFF("off"), ABOVE("above"), BELOW("below"), BETWEEN("between"), OUTSIDE("outside");

    companion object { fun of(k: String) = entries.firstOrNull { it.key.equals(k, true) } ?: OFF }
}
@Serializable enum class Upscale { NEAREST, BILINEAR, BICUBIC }
@Serializable enum class ThemeMode { SYSTEM, LIGHT, DARK }
@Serializable enum class PhotoKind { SCREEN, THERMAL, VISIBLE, COMPOSITE }

/** `solid`: matching pixels in one colour; otherwise matching pixels keep the palette and the rest turns grey. */
@Serializable data class Isotherm(val mode: BandMode = BandMode.OFF, val low: Float = 30f, val high: Float = 40f, val solid: Boolean = true, val color: Int = 0xFF00E676.toInt())
@Serializable data class Hotspot(val mode: BandMode = BandMode.ABOVE, val low: Float = 30f, val high: Float = 40f)
/** Inset rectangle as fractions of the picture. */
@Serializable data class Pip(val x: Float = 0.60f, val y: Float = 0.05f, val size: Float = 0.35f, val thermalInset: Boolean = false)
@Serializable data class RangeSetting(val auto: Boolean = true, val lo: Float = 20f, val hi: Float = 40f)

@Serializable data class EnvProfile(
    val id: String, val name: String = "", val emissivity: Float = 0.95f, val distance: Float = 0.5f,
    val ambientC: Float = 23f, val reflectedC: Float = 23f, val tau: Float? = null,
)

@Serializable data class AlarmSide(val on: Boolean = false, val threshold: Float)
@Serializable data class Alarms(
    val high: AlarmSide = AlarmSide(false, 80f), val low: AlarmSide = AlarmSide(false, 0f),
    /** null = whole picture, else tool id */
    val target: String? = null,
    val sound: Boolean = true, val vibrate: Boolean = true, val flash: Boolean = true,
)
@Serializable data class BurnProtection(val on: Boolean = true, val threshold: Float = 500f, val seconds: Float = 3f)

@Serializable data class FlatSettings(
    val on: Boolean = true, val strength: Float = 1f,
    /** Camera serial and gain → profile id. A profile only ever applies to the camera it was made with. */
    val active: Map<String, String> = emptyMap(),
    val stripes: Boolean = false, val deadPixels: Boolean = true,
) {
    fun activeId(serial: String, highGain: Boolean): String? = if (serial.isEmpty()) null else active[key(serial, highGain)]
    fun withActive(serial: String, highGain: Boolean, id: String?) = copy(active = if (id == null) active - key(serial, highGain) else active + (key(serial, highGain) to id))
    fun without(id: String) = copy(active = active.filterValues { it != id })
    private fun key(serial: String, highGain: Boolean) = serial + if (highGain) "|high" else "|low"
}
@Serializable data class TempCorrection(val gain: Float = 1f, val offset: Float = 0f) {
    val active get() = gain != 1f || offset != 0f
}

@Serializable data class CaptureSettings(
    val video: Boolean = false, val kind: PhotoKind = PhotoKind.SCREEN, val overlay: Boolean = true,
    val watermarkTime: Boolean = false, val watermarkPalette: Boolean = false, val watermarkEmissivity: Boolean = false, val place: String = "",
    val timerS: Int = 0, val burstMs: Int = 400, val intervalS: Int = 0, val intervalCount: Int = 0,
    val hevc: Boolean = false, val audio: Boolean = false, val speed: Int = 1, val toLibrary: Boolean = true,
)

/** What a delta reads: "centre", "hot", "cold" or a tool id, optionally with ":min", ":max", ":avg". */
@Serializable data class Delta(val a: String, val b: String)

const val DEFAULT_PROFILE = "default"

@Serializable
data class Settings(
    val pro: Boolean = false,
    val unit: TempUnit = TempUnit.C,
    val rangeMode: RangeMode = RangeMode.HIGH,
    val profiles: List<EnvProfile> = listOf(EnvProfile(DEFAULT_PROFILE)),
    val activeProfile: String = DEFAULT_PROFILE,
    val palette: String = "Iron",
    val inverted: Boolean = false,
    val favourites: List<String> = listOf("Iron", "White Hot", "Rainbow HC"),
    val userPalettes: List<UserPalette> = emptyList(),
    val viewMode: ViewMode = ViewMode.THERMAL,
    val fusionAlpha: Float = 0.5f,
    val edgeStrength: Float = 0.6f,
    val hotspot: Hotspot = Hotspot(),
    val pip: Pip = Pip(),
    val split: Float = 0.5f,
    /** See GlutMeta.View. */
    val edgeColor: String = "auto", val tint: String = "natural", val swapped: List<String> = emptyList(),
    val frontCamera: Boolean = false,
    /** "rear", "front" or "demo" → rotation of that camera's picture relative to the thermal one. */
    val visibleTurn: Map<String, VisibleTurn> = emptyMap(),
    val isotherm: Isotherm = Isotherm(),
    val showCentre: Boolean = true, val showHot: Boolean = true, val showCold: Boolean = true,
    val tools: List<Tool> = emptyList(),
    val delta: Delta? = null,
    val optimise: Boolean = true,
    val brightness: Int = 128, val contrast: Int = 128, val sharpness: Float = 0.5f,
    val tone: ToneMode = ToneMode.LINEAR, val denoise: Int = 1, val upscale: Upscale = Upscale.BICUBIC,
    val quarter: Int = 0, val mirrorH: Boolean = false, val mirrorV: Boolean = false, val autoRotate: Boolean = true,
    val range: RangeSetting = RangeSetting(), val minSpan: Float = 2f,
    val autoShutter: AutoShutterConfig = AutoShutterConfig(), val shutterPauseInVideo: Boolean = true,
    /** Subtracts what earlier calibrations have taught about the drift in between. */
    val driftCompensation: Boolean = true,
    val flat: FlatSettings = FlatSettings(),
    val correction: TempCorrection = TempCorrection(),
    val alignment: Map<String, Alignment> = emptyMap(), val fusionDistance: Float = 1f,
    val alarms: Alarms = Alarms(), val burn: BurnProtection = BurnProtection(),
    val capture: CaptureSettings = CaptureSettings(),
    val theme: ThemeMode = ThemeMode.SYSTEM, val dynamicColor: Boolean = false,
    /** Pictures per second, see FRAME_RATES. */
    val frameRate: Int = 25,
    /** Minutes without a touch until the camera rests, 0 = never. */
    val standbyMin: Int = 0,
    val keepScreenOn: Boolean = true, val showFps: Boolean = false, val haptics: Boolean = true,
    /** Extra panel below the picture in Pro mode. */
    val panel: Panel = Panel.NONE,
    val cameraExplained: Boolean = false,
    /** Missing in files before version 1.0.3, whose default sharpness was 0.25. */
    val imageVersion: Int = 2,
) {
    @Serializable enum class Panel { NONE, HISTOGRAM, TREND, PROFILE }

    val profile: EnvProfile get() = profiles.firstOrNull { it.id == activeProfile } ?: profiles.firstOrNull() ?: EnvProfile(DEFAULT_PROFILE)

    /** The settings of the combined view modes in the form they are stored with a picture. */
    fun view() = GlutMeta.View(fusionAlpha, edgeStrength, hotspot.mode.key, hotspot.low, hotspot.high, pip.x, pip.y, pip.size, pip.thermalInset, split, edgeColor, tint, swapped)

    fun withView(v: GlutMeta.View) = copy(
        fusionAlpha = v.blend, edgeStrength = v.edges, hotspot = Hotspot(BandMode.of(v.hotspotMode), v.hotspotLow, v.hotspotHigh),
        pip = Pip(v.pipX, v.pipY, v.pipSize, v.pipThermal), split = v.split, edgeColor = v.edgeColor, tint = v.tint, swapped = v.swapped,
    )

    fun withTurn(lens: String, t: VisibleTurn) = copy(visibleTurn = if (t.none) visibleTurn - lens else visibleTurn + (lens to t))

    /** One tap on "rotate". */
    fun turned(what: Turning, lens: String): Settings {
        val (q, t) = turn(what, quarter, visibleTurn[lens] ?: VisibleTurn(), mirrorH != mirrorV)
        return copy(quarter = q).withTurn(lens, t)
    }

    /** Both pictures as the cameras deliver them. */
    fun unturned(lens: String) = copy(quarter = 0, mirrorH = false, mirrorV = false).withTurn(lens, VisibleTurn())

    fun radiometric() = profile.let {
        RadiometricParams(it.emissivity, it.distance, it.ambientC, it.reflectedC, it.tau, correction.gain, correction.offset)
    }

    /** Tools that are measured and drawn: none in simple mode. */
    val activeTools: List<Tool> get() = if (pro) tools else emptyList()

    /** The alarm watches a tool that is not measured at the moment (simple mode); it then rests. */
    val alarmPaused get() = (alarms.high.on || alarms.low.on) && alarms.target != null && activeTools.none { it.id == alarms.target }

    /** Removes tools. An alarm on one of them is switched off instead of silently watching the whole picture. */
    fun withoutTools(ids: Set<String>): Settings {
        val hit = alarms.target in ids
        return copy(
            tools = tools.filter { it.id !in ids },
            delta = delta?.takeIf { d -> d.a.substringBefore(':') !in ids && d.b.substringBefore(':') !in ids },
            alarms = if (hit) alarms.copy(target = null, high = alarms.high.copy(on = false), low = alarms.low.copy(on = false)) else alarms,
        )
    }

    fun resetCalibration() = copy(flat = FlatSettings(), correction = TempCorrection(), alignment = emptyMap(), autoShutter = AutoShutterConfig(), shutterPauseInVideo = true, driftCompensation = true)
}
