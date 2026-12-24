package dev.listjonas.glut.source

import dev.listjonas.glut.core.AutoShutterConfig

enum class SourceKind { USB, DEMO, FILE }

/** Receives frames on the source's own thread. The array is reused; copy what you keep. */
interface FrameSink {
    fun onFrame(raw: ShortArray, timestampMs: Long, flags: Int)
    fun onEnded(source: FrameSource, reason: EndReason, detail: String)

    companion object {
        const val CALIBRATING = 1
        const val LOW_GAIN = 2
    }
}

enum class EndReason { UNPLUGGED, STALLED, FAILED }

/** Commands run one after another on the source's own queue; results arrive on that queue. */
interface CameraControl {
    fun nuc(done: (Boolean) -> Unit = {})
    fun setGain(high: Boolean, done: (Boolean) -> Unit = {})
    /** `done(true)` only when the camera has confirmed every value by reading it back. */
    fun setAutoShutter(c: AutoShutterConfig, done: (Boolean) -> Unit = {})
    fun setShutterClosed(closed: Boolean, done: (Boolean) -> Unit = {})
    /** Internal sensor temperature in counts, null when unavailable. */
    fun readVtemp(done: (Int?) -> Unit)
}

interface FrameSource {
    val kind: SourceKind
    val name: String
    val serial: String
    val control: CameraControl?
    fun start(sink: FrameSink)
    /** Returns after the source has stopped delivering frames and released everything. */
    fun stop()
}
