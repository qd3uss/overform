package io.github.qd3uss.overform

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject

/** One persistent connection to the server. The certificate is pinned: it will not accept anyone else's server. */
class Link(private val ctx: Context) {
    val online = MutableStateFlow(false)
    /** There is one listener: the task engine. Called on the network thread. */
    var onMessage: (JSONObject) -> Unit = {}
    var onReady: () -> Unit = {}

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    var url = BuildConfig.SERVER_URL
    @Volatile private var ws: WebSocket? = null
    private var wanted = false
    private var tries = 0
    private var retry: Job? = null
    private var idle: Job? = null

    private val http by lazy {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, t: String?) = throw CertificateException()
            override fun checkServerTrusted(c: Array<out X509Certificate>, t: String?) {
                val pin = MessageDigest.getInstance("SHA-256").digest(c[0].publicKey.encoded).joinToString("") { "%02x".format(it) }
                if (pin != BuildConfig.SERVER_PIN) throw CertificateException("wrong server")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        OkHttpClient.Builder().sslSocketFactory(ssl.socketFactory, trust).hostnameVerifier { _, _ -> true }
            .connectTimeout(6, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).pingInterval(8, TimeUnit.SECONDS).build()
    }

    init {
        ctx.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var last: Network? = null
            override fun onAvailable(n: Network) {
                // The network or VPN has changed: the old channel is already dead, though it does not know it yet.
                val moved = last != null && last != n; last = n
                scope.launch { if (wanted && (moved || !online.value)) reopen() }
            }
        })
    }

    /** Keep the connection. When idle it lives for a minute and closes, so as not to drain the battery. */
    fun open() = scope.launch { idle?.cancel(); wanted = true; if (ws == null) connect() }
    fun release() = scope.launch {
        idle?.cancel()
        idle = launch { delay(60_000); wanted = false; retry?.cancel(); ws?.close(1000, null); ws = null; online.value = false }
    }

    fun send(m: JSONObject): Boolean = online.value && ws?.send(m.toString()) == true
    fun audio(pcm: ByteArray, n: Int) { if (online.value) ws?.send(pcm.toByteString(0, n)) }

    private fun reopen() { retry?.cancel(); ws?.cancel(); ws = null; online.value = false; tries = 0; connect() }

    private fun connect() {
        if (url.isBlank()) { android.util.Log.e("overform", "built without a server address: run tools/setup, then build again"); return }
        val sock = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(w: WebSocket, r: Response) {
                val app = App.get(ctx)
                val apps = JSONArray()
                for (a in app.apps.all()) apps.put(JSONObject().put("name", a.name).put("pkg", a.pkg).apply { if (a.closed) put("closed", true); a.aka?.let { put("aka", it) } })
                w.send(JSONObject().put("t", "hello").put("token", BuildConfig.DEVICE_TOKEN).put("device", android.os.Build.MODEL)
                    .put("apps", apps).put("tz", TimeZone.getDefault().id).put("now", clock()).put("lang", java.util.Locale.getDefault().language).apply { app.engine.taskId?.let { put("task", it) } }.toString())
            }
            override fun onMessage(w: WebSocket, text: String) {
                // The last words of a connection already replaced: its "ready" is not about the new one.
                if (w !== ws) return
                val m = JSONObject(text)
                if (m.optString("t") == "ready") {
                    // Without the list of irreversible buttons the agent must not work: stay offline.
                    App.get(ctx).rules = runCatching { Rules(m.getJSONObject("rules")) }.onFailure { android.util.Log.e("overform", "rules", it) }.getOrNull() ?: return
                    tries = 0; online.value = true; onReady(); return
                }
                this@Link.onMessage(m)
            }
            override fun onFailure(w: WebSocket, t: Throwable, r: Response?) { lost(w) }
            override fun onClosed(w: WebSocket, code: Int, reason: String) { lost(w) }
        })
        ws = sock
    }

    private fun lost(w: WebSocket) = scope.launch {
        if (w !== ws) return@launch
        ws = null; online.value = false
        if (!wanted) return@launch
        retry?.cancel()
        retry = launch { delay(longArrayOf(150, 400, 900, 2000, 4000)[minOf(tries++, 4)]); if (wanted && ws == null) connect() }
    }
}

/** "Saturday 26 December 2026, 05:42", in the phone's language: the date in words, so that the model does not mix up the day and the month. */
fun clock(t: java.time.LocalDateTime = java.time.LocalDateTime.now()) =
    t.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", java.util.Locale.getDefault()))
