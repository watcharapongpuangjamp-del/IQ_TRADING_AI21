package com.example.data.broker

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import java.net.URI
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Minimal secure WebSocket transport for the IQ Option protocol investigation.
 *
 * This class deliberately does not authenticate, select an account, parse broker
 * responses, or submit orders. It only establishes a TLS-validated socket and
 * transports protocol frames. OkHttp's default certificate and hostname validation
 * remain enabled; no trust-all TLS configuration is installed.
 *
 * Do not mark the broker as connected based on [open] alone. The caller must still
 * complete the SSID acknowledgement, time-sync, profile read-back and PRACTICE gate.
 */
class IqOptionWebSocketTransport(
    private val endpoint: String = DEFAULT_ENDPOINT,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build(),
    private val inboundCapacity: Int = DEFAULT_INBOUND_CAPACITY
) : Closeable {

    enum class State {
        DISCONNECTED,
        CONNECTING,
        OPEN,
        CLOSING,
        FAILED
    }

    @Volatile
    var state: State = State.DISCONNECTED
        private set

    private val inbound = Channel<String>(capacity = inboundCapacity)

    init {
        require(inboundCapacity > 0) { "Inbound capacity must be positive." }
    }
    @Volatile
    private var socket: WebSocket? = null
    @Volatile
    private var hasBeenOpened: Boolean = false

    /**
     * Opens the WebSocket transport only. This does not mean IQ Option authentication
     * or PRACTICE account verification has completed.
     */
    suspend fun open(timeoutMillis: Long = DEFAULT_OPEN_TIMEOUT_MILLIS) {
        require(isAllowedEndpoint(endpoint)) {
            "Only the fixed IQ Option secure WebSocket endpoint is allowed."
        }
        check(!hasBeenOpened && state == State.DISCONNECTED) {
            "Transport instances are single-use; create a new instance after close or failure."
        }
        hasBeenOpened = true

        state = State.CONNECTING
        val opened = CompletableDeferred<Unit>()
        val request = Request.Builder().url(endpoint).build()

        socket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    state = State.OPEN
                    opened.complete(Unit)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val result = inbound.trySend(text)
                    if (result.isFailure) {
                        // Backpressure is treated as a transport failure; silently
                        // dropping market/account events could corrupt state.
                        state = State.FAILED
                        webSocket.close(1013, "Inbound queue full")
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    state = State.CLOSING
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    state = State.DISCONNECTED
                    inbound.close()
                    if (!opened.isCompleted) {
                        opened.completeExceptionally(
                            IllegalStateException("WebSocket closed before opening.")
                        )
                    }
                }

                override fun onFailure(
                    webSocket: WebSocket,
                    throwable: Throwable,
                    response: Response?
                ) {
                    state = State.FAILED
                    inbound.close(throwable)
                    if (!opened.isCompleted) {
                        opened.completeExceptionally(
                            IllegalStateException("Secure WebSocket connection failed.")
                        )
                    }
                }
            }
        )

        try {
            withTimeout(timeoutMillis) { opened.await() }
        } catch (error: Exception) {
            state = State.FAILED
            socket?.cancel()
            socket = null
            inbound.close()
            throw error
        }
    }

    /**
     * Sends a protocol frame and returns its unique request ID.
     * The caller is responsible for correlating the broker response and enforcing
     * a finite response timeout. No credentials or payloads are logged here.
     */
    fun send(name: String, message: Any?): String {
        check(state == State.OPEN) { "WebSocket transport is not open." }
        require(name.isNotBlank()) { "Protocol channel name is required." }

        val requestId = UUID.randomUUID().toString()
        val frame = JSONObject()
            .put("name", name)
            .put("msg", message)
            .put("request_id", requestId)
            .toString()

        val sent = socket?.send(frame) == true
        if (!sent) {
            state = State.FAILED
            throw IllegalStateException("WebSocket frame could not be queued.")
        }
        return requestId
    }

    /** Receives the next raw frame. The caller must validate its JSON schema. */
    suspend fun receive(): String = inbound.receive()

    override fun close() {
        state = State.CLOSING
        socket?.close(1000, "Client disconnect")
        socket = null
        inbound.close()
        state = State.DISCONNECTED
    }

    companion object {
        const val DEFAULT_ENDPOINT = "wss://iqoption.com/echo/websocket"

        internal fun isAllowedEndpoint(value: String): Boolean = runCatching {
            val uri = URI(value)
            uri.scheme.equals("wss", ignoreCase = true) &&
                uri.host.equals("iqoption.com", ignoreCase = true) &&
                (uri.port == -1 || uri.port == 443) &&
                uri.rawPath == "/echo/websocket" &&
                uri.rawUserInfo == null &&
                uri.rawQuery == null &&
                uri.rawFragment == null
        }.getOrDefault(false)
        const val DEFAULT_OPEN_TIMEOUT_MILLIS = 15_000L
        const val DEFAULT_INBOUND_CAPACITY = 256
    }
}
