package dev.snapswitch.ha

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Finds Home Assistant servers on the local network: each advertises `_home-assistant._tcp`
 * over mDNS, with its address in the TXT record. Emits the list found so far.
 */
fun discoverServers(context: Context): Flow<List<String>> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    if (nsd == null) { close(); return@callbackFlow }
    val found = LinkedHashSet<String>()

    fun add(url: String) {
        if (found.add(url)) trySend(found.toList())
    }

    fun resolved(info: NsdServiceInfo) {
        val txt = info.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8).orEmpty() }
        // The server's own idea of its local address first; else the advertised host and port.
        val url = txt["internal_url"]?.takeIf { it.isNotBlank() }
            ?: txt["base_url"]?.takeIf { it.isNotBlank() }
            ?: info.host?.hostAddress?.let { host ->
                val h = if (':' in host) "[$host]" else host
                "http://$h:${info.port}"
            }
        url?.let { add(HaSocket.normalizeBaseUrl(it)) }
    }

    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) {
            @Suppress("DEPRECATION") // resolveService is fine for a handful of results on API 30+.
            runCatching {
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onServiceResolved(info: NsdServiceInfo) = resolved(info)
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                })
            }
        }
        override fun onServiceLost(info: NsdServiceInfo) {}
        override fun onDiscoveryStarted(serviceType: String) {}
        override fun onDiscoveryStopped(serviceType: String) {}
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { close() }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
    }
    runCatching { nsd.discoverServices("_home-assistant._tcp.", NsdManager.PROTOCOL_DNS_SD, listener) }
        .onFailure { close() }
    awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
}
