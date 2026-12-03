package dev.snapswitch.ha

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import dev.snapswitch.data.CredentialStore
import dev.snapswitch.data.Credentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * The app's link to Home Assistant: one WebSocket session while the app is on screen (closed
 * 15 s after it leaves), every entity's state mirrored from it, and reconnects with backoff.
 *
 * Routes: a watch on its phone's Bluetooth connection often can't reach a server on the home
 * network, and Bluetooth adds latency to every snap, so while the session is wanted it asks
 * Wear OS for Wi-Fi (which turns the radio on) and binds its sockets to it. But the watch's own
 * Wi-Fi doesn't go through the phone's VPN, so a server reachable only over Tailscale answers
 * on the phone's route instead. Each connect tries the route that last worked, then the other
 * one if the server can't be reached at all, and remembers the one that answered.
 */
class HaClient(context: Context, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val credentialStore = CredentialStore(app)
    private val cm = app.getSystemService(ConnectivityManager::class.java)

    private val baseHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    @Volatile private var wifi: Network? = null
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null

    private val prefs = app.getSharedPreferences("network", Context.MODE_PRIVATE)
    /** Whether the server last answered over the watch's own Wi-Fi (else the default route). */
    @Volatile private var preferWifi = prefs.getBoolean(KEY_PREFER_WIFI, true)

    private fun client(viaWifi: Boolean): OkHttpClient {
        val net = wifi?.takeIf { viaWifi } ?: return baseHttp
        return baseHttp.newBuilder()
            .socketFactory(net.socketFactory)
            .dns(object : Dns { override fun lookup(hostname: String): List<InetAddress> = net.getAllByName(hostname).toList() })
            .build()
    }

    /**
     * Runs [block] on the preferred route, and if the server couldn't be reached at all, once
     * more on the other route (when there is one). The route that answers becomes preferred.
     */
    private suspend fun <T> withRoute(block: suspend (OkHttpClient) -> T): T {
        val first = preferWifi && wifi != null
        return try {
            block(client(first))
        } catch (e: IOException) {
            val other = !first
            if (!isUnreachable(e) || (other && wifi == null)) throw e
            block(client(other)).also { setPreferWifi(other) }
        }
    }

    private fun setPreferWifi(v: Boolean) {
        if (preferWifi == v) return
        preferWifi = v
        prefs.edit().putBoolean(KEY_PREFER_WIFI, v).apply()
    }

    /** Runs sign-in steps on whichever route reaches the server. */
    suspend fun <T> withAuth(block: suspend (HaAuth) -> T): T = withRoute { block(HaAuth(it)) }

    private val _credentials = MutableStateFlow(credentialStore.load())
    val credentials: StateFlow<Credentials?> = _credentials.asStateFlow()

    private val _connection = MutableStateFlow<ConnectionState>(
        if (_credentials.value == null) ConnectionState.SignedOut else ConnectionState.Connecting,
    )
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _entities = MutableStateFlow<Map<String, EntityState>>(emptyMap())
    val entities: StateFlow<Map<String, EntityState>> = _entities.asStateFlow()

    private val _registry = MutableStateFlow(Registry())
    val registry: StateFlow<Registry> = _registry.asStateFlow()

    @Volatile private var socket: HaSocket? = null
    private var access: HaAuth.Tokens? = null
    private var sessionJob: Job? = null
    private var stopJob: Job? = null
    private val retry = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    // ---- lifecycle ----

    /** The app came on screen: connect (or keep the session that's still in its grace period). */
    fun start() {
        stopJob?.cancel()
        requestWifi()
        if (sessionJob?.isActive != true && _credentials.value != null) sessionJob = scope.launch { runSessions() }
    }

    /** The app left the screen: close the session after a grace period. */
    fun stop() {
        stopJob?.cancel()
        stopJob = scope.launch {
            delay(15_000)
            sessionJob?.cancel(); sessionJob = null
            socket?.close(); socket = null
            releaseWifi()
        }
    }

    /** Try again now instead of waiting out the backoff. */
    fun retryNow() { retry.trySend(Unit) }

    fun signedIn(baseUrl: String, tokens: HaAuth.Tokens) {
        val refresh = tokens.refresh ?: return
        val creds = Credentials(HaSocket.normalizeBaseUrl(baseUrl), refresh)
        credentialStore.save(creds)
        access = tokens
        _credentials.value = creds
        _connection.value = ConnectionState.Connecting
        sessionJob?.cancel()
        sessionJob = scope.launch { runSessions() }
    }

    fun signOut() {
        val creds = _credentials.value
        sessionJob?.cancel(); sessionJob = null
        socket?.close(); socket = null
        access = null
        credentialStore.clear()
        _credentials.value = null
        _entities.value = emptyMap()
        _registry.value = Registry()
        _connection.value = ConnectionState.SignedOut
        if (creds != null) scope.launch { runCatching { withAuth { it.revoke(creds.baseUrl, creds.token) } } }
    }

    private suspend fun runSessions() {
        var backoffMs = 1_000L
        while (true) {
            val creds = _credentials.value ?: return
            _connection.value = ConnectionState.Connecting
            try {
                awaitWifi()
                val s = withRoute { http -> HaSocket.connect(http, creds.baseUrl, accessToken(creds, http)) }
                socket = s
                scope.launch { s.pump() }
                load(s)
                _connection.value = ConnectionState.Connected
                backoffMs = 1_000L
                consume(s) // returns when the socket closes
            } catch (e: CancellationException) {
                throw e
            } catch (e: AuthFailedException) {
                access = null
                _connection.value = ConnectionState.Failed(e.message ?: "Sign in again", signInAgain = true)
                return
            } catch (e: Exception) {
                _connection.value = ConnectionState.Failed(e.message ?: "Can't reach Home Assistant", signInAgain = false)
            } finally {
                socket?.cancel(); socket = null
            }
            withTimeoutOrNull(backoffMs) { retry.receive() }
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        }
    }

    private suspend fun accessToken(creds: Credentials, http: OkHttpClient): String {
        access?.takeIf { it.expiresAtMs - System.currentTimeMillis() > 60_000 }?.let { return it.access }
        val fresh = try {
            HaAuth(http).refresh(creds.baseUrl, creds.token)
        } catch (e: AuthFailedException) {
            throw AuthFailedException("Signed out by Home Assistant. Sign in again.")
        }
        access = fresh
        return fresh.access
    }

    /** Subscribes to state changes, then loads every state and the area/label registries. */
    private suspend fun load(s: HaSocket) {
        s.command("subscribe_events") { put("event_type", "state_changed") }
        val states = s.command("get_states").arrOrEmpty
            .mapNotNull { (it as? JsonObject)?.let(EntityState::fromJson) }
            .associateBy { it.entityId }
        _entities.value = states
        _registry.value = runCatching { loadRegistry(s) }.getOrElse { e ->
            if (e is CancellationException) throw e
            Registry() // Non-admin users can't read the registries; everything is still usable.
        }
    }

    private suspend fun loadRegistry(s: HaSocket): Registry {
        val areas = s.command("config/area_registry/list").arrOrEmpty.mapNotNull { it as? JsonObject }
        val devices = s.command("config/device_registry/list").arrOrEmpty.mapNotNull { it as? JsonObject }
        val entities = s.command("config/entity_registry/list").arrOrEmpty.mapNotNull { it as? JsonObject }
        val labels = runCatching { s.command("config/label_registry/list").arrOrEmpty.mapNotNull { it as? JsonObject } }
            .getOrElse { if (it is CancellationException) throw it; emptyList() }

        // The opt-in label: any label named or id'd "snapswitch".
        val labelIds = labels.filter { (it.string("name") ?: "").equals(Label, true) || it.string("label_id") == Label }
            .mapNotNull { it.string("label_id") }.toSet()
        val labelledAreas = areas.filter { a -> a.stringList("labels").any { it in labelIds } }.mapNotNull { it.string("area_id") }.toSet()
        val deviceArea = devices.associate { (it.string("id") ?: "") to it.string("area_id") }
        val labelledDevices = devices.filter { d -> d.stringList("labels").any { it in labelIds } }.mapNotNull { it.string("id") }.toSet()

        val entityArea = HashMap<String, String>()
        val hidden = HashSet<String>()
        val labelled = HashSet<String>()
        for (e in entities) {
            val id = e.string("entity_id") ?: continue
            val device = e.string("device_id")
            val area = e.string("area_id") ?: device?.let { deviceArea[it] }
            if (area != null) entityArea[id] = area
            if (e.string("hidden_by") != null || e.string("entity_category") != null) hidden += id
            if (e.stringList("labels").any { it in labelIds } || device in labelledDevices || area in labelledAreas) labelled += id
        }
        return Registry(
            areaNames = areas.associate { (it.string("area_id") ?: "") to (it.string("name") ?: "") },
            entityArea = entityArea,
            hidden = hidden,
            labelled = labelled,
        )
    }

    private suspend fun consume(s: HaSocket) {
        try {
            for (event in s.events) {
                val data = (event["event"] as? JsonObject)?.get("data") as? JsonObject ?: continue
                val id = data.string("entity_id") ?: continue
                val newState = (data["new_state"] as? JsonObject)?.let(EntityState::fromJson)
                _entities.value = if (newState == null) _entities.value - id else _entities.value + (id to newState)
            }
        } catch (e: IOException) {
            // Closed: the caller reconnects.
        }
    }

    // ---- calls ----

    /**
     * Calls [call] on [entityId], showing [predictedState] at once and letting the live state
     * correct it (or restoring the old one if Home Assistant refuses).
     */
    suspend fun call(entityId: String, call: ServiceCall, predictedState: String? = null): Result<Unit> {
        val s = socket ?: return Result.failure(IOException("Not connected to Home Assistant"))
        val before = _entities.value[entityId]
        if (predictedState != null && before != null) {
            _entities.value = _entities.value + (entityId to before.copy(state = predictedState))
        }
        return runCatching {
            s.command("call_service") {
                put("domain", call.domain)
                put("service", call.service)
                put("target", buildJsonObject { put("entity_id", entityId) })
                if (call.data.isNotEmpty()) put("service_data", buildJsonObject {
                    call.data.forEach { (k, v) ->
                        when (v) {
                            is Number -> put(k, v)
                            is Boolean -> put(k, v)
                            else -> put(k, v.toString())
                        }
                    }
                })
            }
            Unit
        }.onFailure { e ->
            if (e is CancellationException) throw e
            if (before != null && predictedState != null) _entities.value = _entities.value + (entityId to before)
        }
    }

    // ---- network ----

    private val wifiReady = MutableStateFlow(false)

    private fun requestWifi() {
        if (wifiCallback != null || cm == null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifi = network
                wifiReady.value = true
                retry.trySend(Unit)
            }

            override fun onLost(network: Network) {
                if (wifi == network) { wifi = null; wifiReady.value = false; socket?.cancel() }
            }
        }
        wifiCallback = cb
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        runCatching { cm.requestNetwork(request, cb) }.onFailure { wifiCallback = null }
    }

    private fun releaseWifi() {
        wifiCallback?.let { runCatching { cm?.unregisterNetworkCallback(it) } }
        wifiCallback = null
        wifi = null
        wifiReady.value = false
    }

    /** Waits a few seconds for Wi-Fi to come up, then goes ahead on whatever network there is. */
    private suspend fun awaitWifi() {
        if (wifiCallback == null) return
        withTimeoutOrNull(4_000) { wifiReady.first { it } }
    }

    companion object {
        /** A label with this name limits the teach list to what carries it (directly or via device or area). */
        const val Label = "snapswitch"
        private const val KEY_PREFER_WIFI = "prefer_wifi"

        /** The server couldn't be reached at all (as opposed to answering with an error). */
        fun isUnreachable(e: Throwable): Boolean {
            if (e is AuthFailedException || e is CommandFailedException) return false
            var c: Throwable? = e
            while (c != null) {
                if (c is java.net.ConnectException || c is java.net.SocketTimeoutException ||
                    c is java.net.UnknownHostException || c is java.net.NoRouteToHostException ||
                    c.message?.startsWith("Timed out reaching") == true
                ) return true
                c = c.cause
            }
            return false
        }
    }
}
