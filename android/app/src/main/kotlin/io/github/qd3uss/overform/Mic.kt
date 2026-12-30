package io.github.qd3uss.overform

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.concurrent.thread
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow

/** The phone's microphone, even with headphones on: music is not interrupted and the first words are not lost. */
class Mic(private val ctx: Context) {
    /** Loudness 0..1 for the live wave. */
    val level = MutableStateFlow(0f)
    /** The recording going on now. Each has its own mark, so that one stopped a moment ago does not come back to life with the next. */
    @Volatile private var live: Any? = null

    @SuppressLint("MissingPermission")
    fun start(sink: (ByteArray, Int) -> Unit): Boolean {
        if (live != null) return true
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        tape?.let { t -> return play(t, sink) }
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE / 2))
        }.getOrNull() ?: return false
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false }
        ctx.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }?.let { rec.preferredDevice = it }
        runCatching { rec.startRecording() }.onFailure { rec.release(); return false }
        live = rec
        thread(name = "mic") {
            val buf = ByteArray(RATE / 10 * 2)
            while (live === rec) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) break
                sink(buf, n)
                var s = 0.0
                for (i in 0 until n - 1 step 2) { val v = (buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xff); s += v.toDouble() * v }
                level.value = (sqrt(s / (n / 2)) / 3500).coerceIn(0.0, 1.0).toFloat()
            }
            runCatching { rec.stop() }; rec.release()
            if (live === rec) live = null
            if (live == null) level.value = 0f
        }
        return true
    }

    fun stop() { live = null }

    /** Testing without a voice: a recording is played in place of the microphone, at the same speed. Only the debug build sets it. */
    private fun play(pcm: ByteArray, sink: (ByteArray, Int) -> Unit): Boolean {
        val mine = Any(); live = mine
        thread(name = "tape") {
            var at = 0; val step = RATE / 10 * 2
            while (live === mine) { val b = if (at + step <= pcm.size) pcm.copyOfRange(at, at + step) else ByteArray(step); at += step; sink(b, step); level.value = if (at < pcm.size) 0.4f else 0f; Thread.sleep(100) }
            level.value = 0f
        }
        return true
    }

    companion object { private const val RATE = 16_000; @Volatile var tape: ByteArray? = null }
}
