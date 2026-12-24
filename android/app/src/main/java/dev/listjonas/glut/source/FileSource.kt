package dev.listjonas.glut.source

import android.os.SystemClock
import kotlin.concurrent.thread

/** A saved capture as a (still) live picture. Its shading correction is already part of the data. */
class FileSource(override val name: String, override val serial: String, val thermal: ShortArray, val lowGain: Boolean) : FrameSource {
    override val kind = SourceKind.FILE
    override val control: CameraControl? = null
    @Volatile private var running = false
    private var worker: Thread? = null

    override fun start(sink: FrameSink) {
        running = true
        worker = thread(name = "glut-file") {
            while (running) {
                sink.onFrame(thermal, SystemClock.elapsedRealtime(), if (lowGain) FrameSink.LOW_GAIN else 0)
                try { Thread.sleep(100) } catch (_: InterruptedException) { return@thread }
            }
        }
    }

    override fun stop() {
        running = false
        worker?.interrupt()
        if (Thread.currentThread() !== worker) worker?.join(500)
    }
}
