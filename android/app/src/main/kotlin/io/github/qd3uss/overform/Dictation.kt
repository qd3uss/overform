package io.github.qd3uss.overform

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Dictation: sound piles up while the connection is coming up, so the first words are not lost. Sends nothing by itself. */
class Dictation(private val ctx: Context) {
    private val app = App.get(ctx)
    private val mic = Mic(ctx)
    val level get() = mic.level
    val on = MutableStateFlow(false)
    var id = ""; private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private var pending = ArrayList<ByteArray>()
    private var streaming = false
    private var opening: Job? = null

    val allowed get() = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun start(): Boolean {
        if (on.value || !allowed) return on.value
        id = UUID.randomUUID().toString().take(8)
        val mine = id
        scope.launch { pending = ArrayList(); streaming = false }
        val ok = mic.start { buf, n ->
            val chunk = buf.copyOf(n)
            scope.launch { if (mine != id) return@launch; if (pending.size < 1900) pending += chunk; if (streaming) app.link.audio(chunk, chunk.size) }
        }
        if (!ok) return false
        on.value = true
        app.link.open()
        opening = scope.launch {
            // The connection broke in the middle of a phrase: the server starts listening afresh, so send everything from the first word.
            app.link.online.collect { up ->
                if (mine != id) return@collect
                streaming = up
                if (up) { app.link.send(JSONObject().put("t", "voice").put("id", mine).put("op", "start")); pending.forEach { app.link.audio(it, it.size) } }
            }
        }
        return true
    }

    /** Finish and wait for the final text. null: the server did not make it in time, the draft stays. */
    suspend fun finish(): String? {
        if (!on.value) return null
        val mine = id
        mic.stop(); on.value = false
        val job = opening
        scope.launch {
            // Spoken faster than the connection came up: everything collected goes out as soon as it is there.
            withTimeoutOrNull(4000) { while (!streaming) kotlinx.coroutines.delay(30) }
            job?.cancel()
            if (streaming) app.link.send(JSONObject().put("t", "voice").put("id", mine).put("op", "end"))
        }
        return withTimeoutOrNull(if (streaming) 5000 else 9000) { app.engine.heard.first { it.id == mine && it.final } }?.text
    }

    /** The microphone is no longer needed: the final text has already come. */
    fun stop() { if (on.value) { mic.stop(); on.value = false; opening?.cancel() } }

    fun cancel() {
        if (!on.value) { id = ""; return }
        val mine = id
        mic.stop(); on.value = false; id = ""
        opening?.cancel()
        scope.launch { app.link.send(JSONObject().put("t", "voice").put("id", mine).put("op", "cancel")); pending = ArrayList() }
    }
}
