package com.q09009.studytablet.ambient

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Streams the selected ambient sounds, mixed, to an [AudioTrack]. Sounds fade in and out when toggled. */
object AmbientPlayer {
    private const val RATE = 44_100
    private const val FRAMES = 2048

    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing

    private val _sounds = MutableStateFlow<Set<Ambient>>(emptySet())
    val sounds: StateFlow<Set<Ambient>> = _sounds

    @Volatile private var volume = 0.5f
    @Volatile private var stopping = false
    @Volatile private var track: AudioTrack? = null
    private var thread: Thread? = null

    /** Called on the audio thread after playback has fully stopped. */
    @Volatile var onFinished: (() -> Unit)? = null

    fun setSounds(s: Set<Ambient>) { _sounds.value = s }

    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        track?.setVolume(curve(volume))
    }

    private fun curve(v: Float) = v * v

    @Synchronized
    fun start() {
        stopping = false
        if (thread != null) return
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build(),
            )
            .setBufferSizeInBytes(FRAMES * 2 * 4 * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.setVolume(curve(volume))
        t.play()
        track = t
        _playing.value = true
        thread = Thread({ loop(t) }, "ambient").apply { start() }
    }

    /** Fades out, then stops. */
    fun stop() { stopping = true }

    private class Voice(val kind: Ambient) {
        val gen = kind.create(RATE)
        var gain = 0f
    }

    private fun loop(t: AudioTrack) {
        val l = FloatArray(FRAMES)
        val r = FloatArray(FRAMES)
        val out = FloatArray(FRAMES * 2)
        val voices = LinkedHashMap<Ambient, Voice>()
        val fadeIn = 1f / (1.5f * RATE)
        val fadeOut = 1f / (0.5f * RATE)
        try {
            while (true) {
                val want = if (stopping) emptySet() else _sounds.value
                want.forEach { if (it !in voices) voices[it] = Voice(it) }
                if (stopping && voices.isEmpty()) {
                    val done = synchronized(this) {
                        if (stopping) { thread = null; _playing.value = false; true } else false
                    }
                    if (done) break else continue
                }
                out.fill(0f)
                val it = voices.values.iterator()
                while (it.hasNext()) {
                    val v = it.next()
                    val on = v.kind in want
                    v.gen.render(l, r, FRAMES)
                    val g0 = v.kind.gain
                    var g = v.gain
                    for (i in 0 until FRAMES) {
                        g = if (on) minOf(1f, g + fadeIn) else maxOf(0f, g - fadeOut)
                        out[2 * i] += l[i] * g * g0
                        out[2 * i + 1] += r[i] * g * g0
                    }
                    v.gain = g
                    if (!on && g <= 0f) it.remove()
                }
                for (i in out.indices) out[i] = softClip(out[i])
                if (t.write(out, 0, out.size, AudioTrack.WRITE_BLOCKING) < 0) break
            }
        } finally {
            synchronized(this) {
                if (thread === Thread.currentThread()) { thread = null; _playing.value = false }
                if (track === t) track = null
            }
            runCatching { t.stop() }
            t.release()
            onFinished?.invoke()
        }
    }

    private fun softClip(x: Float): Float {
        val c = x.coerceIn(-3f, 3f)
        return c * (27f + c * c) / (27f + 9f * c * c)
    }
}
