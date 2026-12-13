package com.drivedeck.devicecontrol.protocol

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager

/** The head unit advertises itself with this; the phone app discovers it. */
object Discovery {
    // mDNS is multicast UDP, and Android's Wi-Fi radio drops incoming multicast
    // packets by default to save power. Without this lock held, both sides can be
    // on the exact same network and still never see each other.
    private var multicastLock: WifiManager.MulticastLock? = null

    private fun acquireMulticastLock(context: Context) {
        if (multicastLock != null) return
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        multicastLock = wifi.createMulticastLock("device-control-mdns").apply {
            setReferenceCounted(true)
            acquire()
        }
    }

    /** Head unit side: advertise [port] under [deviceName]. Call [unregister] with the same manager+listener to stop. */
    fun register(context: Context, deviceName: String, port: Int): Pair<NsdManager, NsdManager.RegistrationListener> {
        acquireMulticastLock(context)
        val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val info = NsdServiceInfo().apply {
            serviceName = Protocol.SERVICE_NAME_PREFIX + deviceName
            serviceType = Protocol.SERVICE_TYPE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        return nsd to listener
    }

    fun unregister(nsd: NsdManager, listener: NsdManager.RegistrationListener) {
        runCatching { nsd.unregisterService(listener) }
    }

    data class Found(val name: String, val host: String, val port: Int)

    /** Phone side: look for head units on the LAN. [onFound] may be called more than once per device as it resolves. */
    fun discover(context: Context, onFound: (Found) -> Unit): Pair<NsdManager, NsdManager.DiscoveryListener> {
        acquireMulticastLock(context)
        val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceName.startsWith(Protocol.SERVICE_NAME_PREFIX)) return
                nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val host = serviceInfo.host?.hostAddress ?: return
                        onFound(Found(serviceInfo.serviceName.removePrefix(Protocol.SERVICE_NAME_PREFIX), host, serviceInfo.port))
                    }
                })
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
        }
        nsd.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        return nsd to listener
    }

    fun stopDiscovery(nsd: NsdManager, listener: NsdManager.DiscoveryListener) {
        runCatching { nsd.stopServiceDiscovery(listener) }
    }
}
