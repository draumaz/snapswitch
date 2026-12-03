package dev.snapswitch.ha

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class AuthFailedException(message: String) : IOException(message)
class CommandFailedException(val code: String, message: String) : IOException(message)

/**
 * One authenticated session on Home Assistant's WebSocket API (adapted from Hearth), authorised
 * with an access token from [HaAuth]. Commands get an id and suspend until their `result` arrives; subscription
 * events go to [events] in order. A session is single-use: once it closes (network loss, auth
 * failure, [close]) the repository opens a new one.
 *
 * Coalescing is switched on, so a burst of state changes arrives as one JSON array instead of a
 * frame each: fewer wake-ups, and one snapshot emitted for the whole burst.
 */
class HaSocket private constructor(
    private val socket: WebSocket,
    private val inbox: Channel<String>,
) {
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonElement>>()

    /** Subscription events (`type: event`), in arrival order. Closed when the session ends. */
    val events = Channel<JsonObject>(Channel.UNLIMITED)

    var haVersion: String = ""
        private set

    @Volatile var isClosed: Boolean = false
        private set

    @Volatile private var lastHeard = SystemClock.elapsedRealtime()

    /** How long since anything arrived from Home Assistant. */
    val quietMs: Long get() = SystemClock.elapsedRealtime() - lastHeard

    /**
     * Sends [type] with [fields] and waits for its result. Throws [CommandFailedException] if
     * Home Assistant refuses it, or [IOException] if the session dies or times out first.
     */
    suspend fun command(type: String, timeoutMs: Long = 20_000, fields: JsonObjectBuilderScope.() -> Unit = {}): JsonElement {
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred
        val payload = buildJsonObject {
            put("id", id)
            put("type", type)
            JsonObjectBuilderScope(this).fields()
        }
        if (!socket.send(payload.toString())) {
            pending.remove(id)
            throw IOException("Connection closed")
        }
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            // Subclass of CancellationException; translate so callers don't treat a command timeout
            // as their own coroutine being cancelled (and skip rollback).
            throw IOException("Timed out waiting for Home Assistant", e)
        } finally {
            pending.remove(id)
        }
    }

    fun close() {
        isClosed = true
        socket.close(1000, null)
    }

    /** Aborts the underlying socket immediately, without waiting for a close handshake. */
    fun cancel() {
        isClosed = true
        socket.cancel()
    }

    /** Reads frames until the socket closes. Runs for the life of the session. */
    internal suspend fun pump() {
        try {
            for (text in inbox) {
                lastHeard = SystemClock.elapsedRealtime()
                val element = runCatching { HaJson.parseToJsonElement(text) }.getOrNull() ?: continue
                // Coalesced frames are arrays of ordinary messages.
                if (element is JsonArray) element.forEach { (it as? JsonObject)?.let(::dispatch) }
                else (element as? JsonObject)?.let(::dispatch)
            }
            failAll(IOException("Connection closed"))
        } catch (e: CancellationException) {
            failAll(IOException("Connection closed"))
            throw e
        } catch (e: Throwable) {
            failAll(e)
        }
    }

    private fun dispatch(msg: JsonObject) {
        when (msg.string("type")) {
            "result" -> {
                val id = msg.int("id") ?: return
                val deferred = pending.remove(id) ?: return
                if (msg.bool("success") == true) {
                    deferred.complete(msg["result"] ?: JsonNull)
                } else {
                    val error = msg["error"] as? JsonObject
                    deferred.completeExceptionally(
                        CommandFailedException(
                            error?.string("code") ?: "unknown_error",
                            error?.string("message") ?: "Home Assistant refused the request",
                        )
                    )
                }
            }
            "event" -> events.trySend(msg)
            "pong" -> msg.int("id")?.let { pending.remove(it)?.complete(JsonNull) }
        }
    }

    private fun failAll(cause: Throwable) {
        isClosed = true
        val error = cause as? IOException ?: IOException(cause.message, cause)
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
        events.close(error)
    }

    companion object {
        val HaJson = Json { ignoreUnknownKeys = true; isLenient = true }

        /** ws(s)://host/api/websocket for an http(s) base URL. */
        fun websocketUrl(baseUrl: String): String {
            val trimmed = normalizeBaseUrl(baseUrl)
            return when {
                trimmed.startsWith("https://") -> "wss://" + trimmed.removePrefix("https://")
                else -> "ws://" + trimmed.removePrefix("http://")
            } + "/api/websocket"
        }

        /**
         * Opens a socket, authenticates with [token] and turns on coalescing. The returned
         * session is live; the caller must run [pump] (it's started by [connect]'s caller in a
         * scope that outlives the session).
         */
        suspend fun connect(client: OkHttpClient, baseUrl: String, token: String): HaSocket {
            val inbox = Channel<String>(Channel.UNLIMITED)
            val opened = CompletableDeferred<Unit>()
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened.complete(Unit)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    inbox.trySend(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    inbox.close()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    inbox.close()
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val error = when (response?.code) {
                        401, 403 -> AuthFailedException("Home Assistant rejected the token")
                        404 -> IOException("No Home Assistant WebSocket API at that address")
                        else -> t as? IOException ?: IOException(t.message, t)
                    }
                    opened.completeExceptionally(error)
                    inbox.close(error)
                }
            }
            val request = Request.Builder().url(websocketUrl(baseUrl)).build()
            val ws = client.newWebSocket(request, listener)
            try {
                withTimeout(12_000) { opened.await() }

                // auth_required -> auth -> auth_ok | auth_invalid
                val required = HaJson.parseToJsonElement(inbox.receive()) as JsonObject
                if (required.string("type") != "auth_required") throw IOException("Unexpected handshake from server")
                val version = required.string("ha_version") ?: ""
                ws.send(buildJsonObject { put("type", "auth"); put("access_token", token) }.toString())
                val reply = withTimeout(12_000) { HaJson.parseToJsonElement(inbox.receive()) as JsonObject }
                when (reply.string("type")) {
                    "auth_ok" -> Unit
                    "auth_invalid" -> throw AuthFailedException(reply.string("message") ?: "Invalid access token")
                    else -> throw IOException("Unexpected auth reply from server")
                }
                // Must be the first message after auth. Its result (id 1) arrives once pump()
                // runs and is dropped there, as nothing waits on it.
                ws.send("""{"id":1,"type":"supported_features","features":{"coalesce_messages":1}}""")
                return HaSocket(ws, inbox).also {
                    it.nextId.set(2)
                    it.haVersion = version
                }
            } catch (e: Throwable) {
                ws.cancel()
                inbox.close()
                throw when (e) {
                    // A subclass of CancellationException, so it has to be caught first.
                    is kotlinx.coroutines.TimeoutCancellationException -> IOException("Timed out reaching Home Assistant")
                    is CancellationException -> e
                    is IOException -> e
                    else -> IOException(e.message ?: "Couldn't connect", e)
                }
            }
        }

        fun normalizeBaseUrl(raw: String): String {
            var url = raw.trim().trimEnd('/')
            if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://$url"
            return url
        }
    }
}

/** A thin builder so commands read `socket.command("x") { put("a", 1); put("b", obj) }`. */
class JsonObjectBuilderScope internal constructor(private val b: kotlinx.serialization.json.JsonObjectBuilder) {
    fun put(key: String, value: String?) { b.put(key, value) }
    fun put(key: String, value: Number?) { b.put(key, value) }
    fun put(key: String, value: Boolean?) { b.put(key, value) }
    fun put(key: String, value: JsonElement) { b.put(key, value) }
}

internal fun emptyJson() = JsonObject(emptyMap())

/** True when a call failed because the connection broke or timed out, not because HA refused it. */
internal fun Result<*>.isTransportFailure(): Boolean {
    val e = exceptionOrNull() ?: return false
    return e is IOException && e !is CommandFailedException && e !is AuthFailedException
}
