package dev.listjonas.glut.media

enum class VideoPhase { IDLE, STARTING, RECORDING, STOPPING }

/** Decides what a tap, a lost source or a write error may do to a recording. Every method is safe on any thread. */
class VideoGate(private val changed: (VideoPhase) -> Unit = {}) {
    @Volatile var phase = VideoPhase.IDLE
        private set
    private var cancelled = false

    private fun go(p: VideoPhase) { phase = p; changed(p) }

    /** @return true when the caller has to start a recording now. */
    @Synchronized fun start(): Boolean {
        if (phase != VideoPhase.IDLE) return false
        cancelled = false
        go(VideoPhase.STARTING)
        return true
    }

    /** The encoder is ready. @return false when the recording was stopped meanwhile and has to be thrown away. */
    @Synchronized fun started(): Boolean {
        check(phase == VideoPhase.STARTING)
        if (cancelled) return false
        go(VideoPhase.RECORDING)
        return true
    }

    /** @return true when the caller has to finish the recording now; one that is still starting ends on its own. */
    @Synchronized fun stop(): Boolean = when (phase) {
        VideoPhase.STARTING -> { cancelled = true; false }
        VideoPhase.RECORDING -> { go(VideoPhase.STOPPING); true }
        else -> false
    }

    @Synchronized fun finished() = go(VideoPhase.IDLE)
}
