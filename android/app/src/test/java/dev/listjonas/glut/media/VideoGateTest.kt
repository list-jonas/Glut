package dev.listjonas.glut.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class VideoGateTest {
    private val seen = ArrayList<VideoPhase>()
    private val gate = VideoGate { seen += it }

    @Test fun onlyOneRecordingStarts() {
        val n = AtomicInteger()
        List(16) { thread { if (gate.start()) n.incrementAndGet() } }.forEach { it.join() }
        assertEquals(1, n.get())
        assertTrue(gate.started())
        assertFalse(gate.start())
    }

    @Test fun onlyOneStopFinishes() {
        gate.start(); gate.started()
        val n = AtomicInteger()
        List(16) { thread { if (gate.stop()) n.incrementAndGet() } }.forEach { it.join() }
        assertEquals(1, n.get())
        assertFalse(gate.start()) // the old file is still being completed
        gate.finished()
        assertTrue(gate.start())
        assertEquals(listOf(VideoPhase.STARTING, VideoPhase.RECORDING, VideoPhase.STOPPING, VideoPhase.IDLE, VideoPhase.STARTING), seen)
    }

    @Test fun unpluggedWhileStarting() {
        gate.start()
        assertFalse(gate.stop())
        assertFalse(gate.started())
        gate.finished()
        assertTrue(gate.start())
        assertTrue(gate.started())
    }

    @Test fun stopWithoutRecording() { assertFalse(gate.stop()); assertTrue(seen.isEmpty()) }
}
