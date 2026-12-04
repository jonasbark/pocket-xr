package com.hayeco.flipspaces.mac

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import com.hayeco.flipspaces.Log
import java.net.Inet4Address

/**
 * Unreleased (Mac windows): finds Macs running the WindowCast agent on the Wi-Fi by its `_windowcast._tcp` Bonjour
 * service, so a Mac is a tap instead of an address to type. Results come on the main thread.
 */
class MacFinder(context: Context, private val found: (List<Mac>) -> Unit) {
    data class Mac(val name: String, val address: String, val port: Int)

    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val macs = LinkedHashMap<String, Mac>()
    private val toResolve = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var running = false

    private val discovery = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) { Log.i(MacLink.TAG, "finder: looking for Macs") }
        override fun onDiscoveryStopped(serviceType: String) = Unit
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { Log.w(MacLink.TAG, "finder: could not look ($errorCode)") }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        override fun onServiceFound(info: NsdServiceInfo) { main.post { toResolve.addLast(info); resolveNext() } }
        override fun onServiceLost(info: NsdServiceInfo) {
            main.post { if (macs.remove(info.serviceName) != null) found(macs.values.toList()) }
        }
    }

    fun start() {
        if (running || nsd == null) return
        running = runCatching { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, discovery) }.isSuccess
    }

    fun stop() {
        if (!running) return
        running = false
        runCatching { nsd?.stopServiceDiscovery(discovery) }
        toResolve.clear()
    }

    /** One resolve at a time: older Androids refuse a second while one runs. */
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving || !running) return
        val info = toResolve.removeFirstOrNull() ?: return
        resolving = true
        nsd?.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                main.post { resolving = false; resolveNext() }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                main.post {
                    resolving = false
                    val addr = serviceInfo.host
                    if (running && addr is Inet4Address) {
                        val mac = Mac(serviceInfo.serviceName, addr.hostAddress ?: "", serviceInfo.port)
                        if (mac.address.isNotEmpty() && macs[mac.name] != mac) {
                            macs[mac.name] = mac
                            Log.i(MacLink.TAG, "finder: found ${mac.name} at ${mac.address}:${mac.port}")
                            found(macs.values.toList())
                        }
                    }
                    resolveNext()
                }
            }
        }) ?: run { resolving = false }
    }

    private companion object {
        const val SERVICE = "_windowcast._tcp"
    }
}
