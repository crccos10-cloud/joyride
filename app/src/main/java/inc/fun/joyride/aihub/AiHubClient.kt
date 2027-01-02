package inc.`fun`.joyride.aihub

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import inc.`fun`.joyride.skydive.SkydiveWindows
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Connects the phone to the user's own AI Team Hub over an encrypted WebSocket (wss://).
 *
 * The hub sends small JSON commands, the app runs them with the AccessibilityService and
 * returns a JSON result. The accessibility UI tree is pushed on connect, after every command
 * and whenever an accessibility event suggests the screen changed.
 *
 * The endpoint and pairing token come only from [AiHubConfig] (entered in the app UI); this
 * class contains no addresses, tokens or secrets.
 */
object AiHub {
    data class Status(val state: State, val detail: String = "", val since: Long = System.currentTimeMillis()) {
        enum class State { IDLE, CONNECTING, CONNECTED, RETRYING, ERROR }
    }

    private const val TAG = "JoyrideAiHub"
    private const val STATE_DEBOUNCE_MS = 350L
    private const val MAX_INBOUND_CHARS = 1_000_000

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var appContext: Context? = null
    @Volatile private var access: SkydiveWindows? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var connected = false
    private var attempt = 0
    private var reconnect: Runnable? = null
    private var statePending = false
    private var stoppedByUser = false

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val _status = MutableStateFlow(Status(Status.State.IDLE))
    val status: StateFlow<Status> = _status.asStateFlow()

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    /** Called from SkydiveWindows.onServiceConnected. */
    fun onServiceConnected(ax: SkydiveWindows) {
        init(ax)
        access = ax
        if (socket != null) return
        val cfg = AiHubConfig(ax)
        if (!cfg.enabled || cfg.mode != AiHubConfig.MODE_HUB || !cfg.configured || cfg.token.isBlank()) return
        stoppedByUser = false
        attempt = 0
        val url = AiHubConfig.normalizeUrl(cfg.url)
        if (url == null) {
            setStatus(Status.State.ERROR, "허브 주소 형식이 올바르지 않아요 (wss:// 로 시작)")
            return
        }
        openSocket(url, cfg.token)
    }

    /** Called from SkydiveWindows.onUnbind. */
    fun onServiceUnbound() {
        runCatching { AiHubCursor.detach() }
        access = null
        cancelReconnect()
        connected = false
        val ws = socket
        socket = null
        if (ws != null) runCatching { ws.close(1000, "service_unbound") }
        if (!stoppedByUser) setStatus(Status.State.IDLE, "접근성 서비스가 꺼져 있어요")
    }

    /** User pressed "저장하고 연결": always retries with the stored configuration. */
    fun reconnect(ax: SkydiveWindows) {
        init(ax)
        access = ax
        stoppedByUser = false
        attempt = 0
        val cfg = AiHubConfig(ax)
        val url = AiHubConfig.normalizeUrl(cfg.url)
        if (url == null) {
            setStatus(Status.State.ERROR, "주소는 wss:// 로 시작해야 해요")
            return
        }
        if (cfg.token.isBlank()) {
            setStatus(Status.State.ERROR, "페어링 토큰을 입력해 주세요")
            return
        }
        cancelReconnect()
        openSocket(url, cfg.token)
    }

    /** Called when the hub screen resumes: reconnect silently unless the user disconnected. */
    fun ensureConnected(ax: SkydiveWindows) {
        init(ax)
        access = ax
        if (stoppedByUser || socket != null) return
        val cfg = AiHubConfig(ax)
        if (!cfg.enabled || cfg.mode != AiHubConfig.MODE_HUB || !cfg.configured || cfg.token.isBlank()) return
        val url = AiHubConfig.normalizeUrl(cfg.url) ?: return
        attempt = 0
        openSocket(url, cfg.token)
    }

    fun disconnect() {
        stoppedByUser = true
        cancelReconnect()
        connected = false
        val ws = socket
        socket = null
        if (ws != null) runCatching { ws.close(1000, "user") }
        setStatus(Status.State.IDLE, "연결을 끊었어요")
    }

    /** The accessibility service calls this for every accessibility event. */
    fun onAccessibilityEvent() {
        if (!connected) return
        scheduleStatePush()
    }

    private fun runMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun cancelReconnect() {
        reconnect?.let { main.removeCallbacks(it) }
        reconnect = null
    }

    private fun openSocket(url: String, token: String) {
        runMain {
            cancelReconnect()
            val previous = socket
            socket = null
            connected = false
            if (previous != null) runCatching { previous.close(1000, "reconnecting") }
            setStatus(Status.State.CONNECTING, "")
            val request = try {
                Request.Builder().url(url)
                    .header("Authorization", "Bearer $token")
                    .header("User-Agent", "joyride-aihub/1.0")
                    .build()
            } catch (_: Exception) {
                setStatus(Status.State.ERROR, "허브 주소를 읽을 수 없어요")
                return@runMain
            }
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    runMain {
                        if (socket !== webSocket) {
                            runCatching { webSocket.close(1000, "stale") }
                            return@runMain
                        }
                        connected = true
                        attempt = 0
                        setStatus(Status.State.CONNECTED, "허브와 연결됐어요.")
                        sendHello(webSocket)
                        sendStateNow(webSocket)
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    runMain { if (socket === webSocket) handleMessage(webSocket, text) }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    runCatching { webSocket.close(1000, null) }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    runMain {
                        if (socket !== webSocket) return@runMain
                        socket = null
                        connected = false
                        scheduleReconnect("연결이 끊겼어요")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    runMain {
                        if (socket !== webSocket) return@runMain
                        socket = null
                        connected = false
                        val code = response?.code ?: 0
                        val reason = when {
                            code == 401 || code == 403 -> "페어링 토큰이 맞지 않아요 ($code)"
                            code == 404 -> "허브 주소를 찾을 수 없어요 (404)"
                            code > 0 -> "허브가 연결을 거부했어요 ($code)"
                            else -> "허브에 연결할 수 없어요: " + (t.message ?: t.javaClass.simpleName)
                        }
                        scheduleReconnect(reason)
                    }
                }
            }
            val created = try {
                client.newWebSocket(request, listener)
            } catch (_: Exception) {
                null
            }
            if (created == null) {
                scheduleReconnect("허브에 연결할 수 없어요")
            } else {
                socket = created
            }
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (stoppedByUser) {
            setStatus(Status.State.IDLE, reason)
            return
        }
        val ctx = appContext ?: return
        val cfg = AiHubConfig(ctx)
        if (!cfg.enabled || cfg.mode != AiHubConfig.MODE_HUB || !cfg.configured || cfg.token.isBlank()) {
            setStatus(Status.State.IDLE, reason)
            return
        }
        if (reconnect != null) return
        attempt = (attempt + 1).coerceAtMost(6)
        val delayMs = minOf(30_000L, 1000L shl (attempt - 1).coerceAtLeast(0))
        val seconds = (delayMs / 1000).coerceAtLeast(1)
        setStatus(Status.State.RETRYING, "$reason · ${seconds}초 후 재시도")
        val task = Runnable {
            reconnect = null
            val ax = access ?: return@Runnable
            val fresh = AiHubConfig(ax)
            val url = AiHubConfig.normalizeUrl(fresh.url) ?: return@Runnable
            if (!stoppedByUser && fresh.enabled && fresh.mode == AiHubConfig.MODE_HUB && fresh.token.isNotBlank())
                openSocket(url, fresh.token)
        }
        reconnect = task
        main.postDelayed(task, delayMs)
    }

    private fun handleMessage(webSocket: WebSocket, text: String) {
        if (text.length > MAX_INBOUND_CHARS) return
        val json = try { JSONObject(text) } catch (_: Exception) { return }
        when (json.optString("type").lowercase()) {
            "command", "action", "call" -> {
                val id = json.opt("id")?.toString() ?: ""
                val action = json.optString("action").ifBlank { json.optString("cmd") }.trim().lowercase()
                val ax = access
                if (ax == null) {
                    sendResult(webSocket, id, action, JSONObject().put("ok", false).put("error", "accessibility_service_not_connected"))
                    return
                }
                val command = JSONObject(json.toString())
                if (command.optString("action").isBlank()) command.put("action", action)
                AiHubActions.execute(ax, command) { result ->
                    sendResult(webSocket, id, action, result)
                    // The screen probably changed; refresh the UI tree for the next command.
                    scheduleStatePush()
                }
            }
            "request_state", "get_state" -> sendStateNow(webSocket)
            "ping" -> sendText(webSocket, JSONObject().put("type", "pong").put("ts", System.currentTimeMillis()).toString())
            "hello" -> sendHello(webSocket)
        }
    }

    private fun sendHello(webSocket: WebSocket) {
        val hello = JSONObject()
            .put("type", "hello")
            .put("role", "android-device")
            .put("app", "joyride-aihub")
            .put("version", "1.0")
            .put("device", Build.MANUFACTURER.trim() + " " + Build.MODEL.trim())
            .put("android", Build.VERSION.SDK_INT)
            .put("ts", System.currentTimeMillis())
        sendText(webSocket, hello.toString())
    }

    private fun sendStateNow(webSocket: WebSocket) {
        val ax = access ?: return
        if (!connected || socket !== webSocket) return
        val state = try {
            AiHubState.build(ax)
        } catch (_: Exception) {
            return
        }
        state.put("type", "state")
        state.put("ts", System.currentTimeMillis())
        sendText(webSocket, state.toString())
    }

    private fun scheduleStatePush() {
        if (statePending) return
        statePending = true
        main.postDelayed({
            statePending = false
            val ws = socket ?: return@postDelayed
            if (connected) sendStateNow(ws)
        }, STATE_DEBOUNCE_MS)
    }

    private fun sendResult(webSocket: WebSocket, id: String, action: String, result: JSONObject) {
        val out = JSONObject()
        out.put("type", "result")
        out.put("id", id)
        out.put("action", action)
        result.keys().forEach { key -> out.put(key, result.get(key)) }
        sendText(webSocket, out.toString())
    }

    private fun sendText(webSocket: WebSocket, text: String) {
        try {
            if (!webSocket.send(text)) Log.w(TAG, "WebSocket send returned false")
        } catch (_: Exception) {
            Log.w(TAG, "WebSocket send threw")
        }
    }

    private fun setStatus(state: Status.State, detail: String) {
        _status.value = Status(state, detail, System.currentTimeMillis())
    }
}
