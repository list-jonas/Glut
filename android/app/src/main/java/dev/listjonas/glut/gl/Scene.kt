package dev.listjonas.glut.gl

import dev.listjonas.glut.core.Affine
import dev.listjonas.glut.core.Palette
import dev.listjonas.glut.core.ViewTransform
import dev.listjonas.glut.core.VisibleTurn
import dev.listjonas.glut.data.Hotspot
import dev.listjonas.glut.data.Isotherm
import dev.listjonas.glut.data.Pip
import dev.listjonas.glut.data.Upscale
import dev.listjonas.glut.data.ViewMode

/** Everything the shader needs besides the thermal picture itself. Immutable. */
data class Scene(
    val mode: ViewMode = ViewMode.THERMAL,
    /** Alignment screen: half transparent with strong edges. */
    val alignView: Boolean = false,
    val transform: ViewTransform = ViewTransform(),
    /** Upright thermal (0–1) → upright visible (0–1). */
    val visible: Affine = Affine.ID,
    /** The pictures lie across each other. */
    val across: Boolean = false,
    /** Quarter turns from the upright display orientation back to the camera's natural one. */
    val visibleQuarter: Int = 0,
    /** Front lenses are delivered mirrored. */
    val visibleMirrored: Boolean = false,
    val visibleDrawn: Boolean = false,
    val palette: Palette,
    val inverted: Boolean = false,
    val upscale: Upscale = Upscale.BICUBIC,
    val brightness: Int = 128,
    val contrast: Int = 128,
    val isotherm: Isotherm = Isotherm(),
    val hotspot: Hotspot = Hotspot(),
    val alpha: Float = 0.5f,
    val edges: Float = 0.6f,
    val pip: Pip = Pip(),
    val split: Float = 0.5f,
    /** null: lighter and darker than the picture below. */
    val edgeColor: Int? = null,
    val tint: String = "natural",
    /** The pictures have changed places: the phone camera is the base and the thermal picture is laid on it. */
    val swapped: Boolean = false,
    /** Side by side: stacked instead of next to each other. */
    val stacked: Boolean = false,
    /** Ignore alignment and show the whole visible picture (for saving visible.jpg). */
    val rawVisible: Boolean = false,
) {
    /**
     * Where the pictures lie on top of each other they keep their true size. Where they are only shown next to each
     * other, one lying across would leave empty stripes; it is enlarged until it covers.
     */
    val visibleShown: Affine get() = if (across && !alignView && (mode == ViewMode.VISIBLE || mode == ViewMode.SIDE || mode == ViewMode.PIP)) Affine.covering(visible) else visible

    /** How the upright picture of the phone camera lies on the screen. */
    val visibleTurned: VisibleTurn get() = VisibleTurn.of((visible * transform.view.inverse()).inverse())

    /** Width / height of the displayed picture including both halves of side by side. */
    val aspect: Float
        get() = if (mode == ViewMode.SIDE) (if (stacked) transform.aspect / 2 else transform.aspect * 2) else transform.aspect
}
