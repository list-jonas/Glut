package dev.listjonas.glut.media

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.view.Surface
import java.io.File
import kotlin.concurrent.thread

/** MP4 writer fed by the GL thread. After a write error it keeps the encoder running, but [failed] tells that it is time to stop.
 * `speed` > 1 makes a time-lapse without sound. */
class Recorder(private val file: File, val width: Int, val height: Int, hevc: Boolean, private val audio: Boolean, private val speed: Int, private val log: (String) -> Unit) {
    private val video: MediaCodec
    val surface: Surface
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxing = false
    private val withAudio = audio && speed == 1
    private var startNs = 0L
    private var lastNs = 0L
    @Volatile private var stopping = false
    @Volatile private var written = 0
    /** Something could not be written any more; what was written before may still be good. */
    @Volatile var failed = false
        private set
    private val videoThread: Thread
    private var audioThread: Thread? = null

    init {
        fun format(mime: String) = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) 5_000_000 else 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 25)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        fun open(mime: String): MediaCodec? = runCatching {
            val f = format(mime)
            val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(f)
            val c = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createEncoderByType(mime)
            runCatching { c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }.onFailure { c.release() }.getOrThrow()
            c
        }.onFailure { log("video encoder $mime: $it") }.getOrNull()
        video = (if (hevc) open(MediaFormat.MIMETYPE_VIDEO_HEVC) else null) ?: open(MediaFormat.MIMETYPE_VIDEO_AVC) ?: run { muxer.release(); file.delete(); throw IllegalStateException("no video encoder") }
        surface = video.createInputSurface()
        video.start()
        videoThread = thread(name = "glut-video") { drain(video, true) }
        if (withAudio) audioThread = thread(name = "glut-audio") { runCatching { recordAudio() }.onFailure { log("audio: $it") }; noAudio() }
    }

    /** Time stamp for a frame drawn now, or -1 when a time-lapse skips it. */
    fun stamp(): Long {
        if (stopping) return -1
        val now = System.nanoTime()
        if (startNs == 0L) startNs = now
        if (speed > 1 && lastNs != 0L && now - lastNs < 39_000_000L * speed) return -1
        lastNs = now
        return (now - startNs) / speed + 1
    }

    /** Finishes the file. Blocks briefly. @return false when nothing was recorded. */
    fun stop(): Boolean {
        stopping = true
        audioThread?.join(3000)
        runCatching { video.signalEndOfInputStream() }
        videoThread.join(5000)
        runCatching { video.stop() }
        video.release()
        surface.release()
        val ok = written > 0 && runCatching { muxer.stop() }.onFailure { log("muxer: $it") }.isSuccess
        runCatching { muxer.release() }
        if (!ok) file.delete()
        return ok
    }

    private var expectAudio = withAudio

    @Synchronized private fun noAudio() { expectAudio = false; startIfReady() }

    @Synchronized private fun startIfReady() {
        if (!muxing && videoTrack >= 0 && (!expectAudio || audioTrack >= 0)) { muxer.start(); muxing = true }
    }

    @Synchronized private fun addTrack(f: MediaFormat, isVideo: Boolean) {
        if (muxing) return
        if (isVideo) videoTrack = muxer.addTrack(f) else audioTrack = muxer.addTrack(f)
        startIfReady()
    }

    @Synchronized private fun write(isVideo: Boolean, b: java.nio.ByteBuffer, i: MediaCodec.BufferInfo) {
        val t = if (isVideo) videoTrack else audioTrack
        if (!muxing || t < 0) return
        if (failed) return
        try {
            muxer.writeSampleData(t, b, i)
            if (isVideo) written++
        } catch (e: RuntimeException) { // storage full, most likely
            log("muxer: $e")
            failed = true
        }
    }

    private fun drain(c: MediaCodec, isVideo: Boolean) {
        val info = MediaCodec.BufferInfo()
        var format: MediaFormat? = null
        var waited = false
        try {
            while (true) {
                val i = c.dequeueOutputBuffer(info, 20_000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { if (isVideo) addTrack(c.outputFormat, true) else format = c.outputFormat }
                else if (i >= 0) {
                    val b = c.getOutputBuffer(i)
                    if (b != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        // A track without a single sample would spoil the file, so sound is only announced with its first one.
                        format?.let { addTrack(it, false); format = null }
                        // Each waits once for the other track to be announced; the encoders have buffers to spare.
                        if (!waited) {
                            waited = true
                            var n = 0
                            while (!ready() && n++ < 150) Thread.sleep(10)
                            if (isVideo && !ready()) noAudio()
                        }
                        write(isVideo, b, info)
                    }
                    c.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        } catch (e: IllegalStateException) {
            log("encoder: $e")
            if (isVideo) failed = true
        }
    }

    @Synchronized private fun ready() = muxing

    @SuppressLint("MissingPermission") // checked before `audio` is set
    private fun recordAudio() {
        val rate = 44100
        val size = maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 8192)
        while (startNs == 0L && !stopping) Thread.sleep(5)
        if (stopping) return
        val rec = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size * 2)
        var enc: MediaCodec? = null
        try {
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "microphone unavailable" }
            val e = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { enc = it }
            e.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            e.start()
            val out = thread(name = "glut-aac") { drain(e, false) }
            rec.startRecording()
            var begun = System.nanoTime()
            val pcm = ByteArray(4096)
            var samples = 0L
            while (!stopping) {
                val n = rec.read(pcm, 0, pcm.size)
                if (n <= 0) break
                if (samples == 0L) begun = firstSample(rec, rate, begun)
                val i = e.dequeueInputBuffer(100_000)
                if (i >= 0) {
                    e.getInputBuffer(i)!!.apply { clear(); put(pcm, 0, n) }
                    e.queueInputBuffer(i, 0, n, micros(begun, samples, rate), 0)
                }
                samples += n / 2
            }
            val i = e.dequeueInputBuffer(500_000)
            if (i >= 0) e.queueInputBuffer(i, 0, 0, micros(begun, samples, rate), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            out.join(2000)
        } finally {
            runCatching { rec.stop() }
            rec.release()
            runCatching { enc?.stop() }
            enc?.release()
        }
    }

    private fun micros(begun: Long, samples: Long, rate: Int) = (begun - startNs).coerceAtLeast(0) / 1000 + samples * 1_000_000 / rate

    /** When the microphone really heard the first sample; `begun` if the device cannot tell. */
    private fun firstSample(rec: AudioRecord, rate: Int, begun: Long): Long {
        val t = AudioTimestamp()
        if (rec.getTimestamp(t, AudioTimestamp.TIMEBASE_MONOTONIC) != AudioRecord.SUCCESS) return begun
        val first = t.nanoTime - t.framePosition * 1_000_000_000L / rate
        return if (kotlin.math.abs(first - begun) < 1_000_000_000L) first else begun
    }
}
