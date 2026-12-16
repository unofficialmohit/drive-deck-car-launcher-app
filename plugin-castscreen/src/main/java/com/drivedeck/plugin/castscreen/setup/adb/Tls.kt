package com.drivedeck.plugin.castscreen.setup.adb

import android.annotation.SuppressLint
import android.os.Build
import java.io.IOException
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * TLS 1.3 to adbd with our [AdbKey] as client certificate (adbd checks the key, not a chain;
 * we likewise trust whatever adbd presents — it's this unit's own daemon on loopback).
 *
 * Pairing also needs the TLS exporter (RFC 5705): public from Android 12; on Android 11
 * the bundled Conscrypt provides it.
 */
internal object Tls {
    private const val PROTOCOL = "TLSv1.3"

    fun client(plain: Socket, host: String, key: AdbKey, needExporter: Boolean): SSLSocket {
        val ctx = if (needExporter && Build.VERSION.SDK_INT < 31) {
            SSLContext.getInstance(PROTOCOL, org.conscrypt.Conscrypt.newProvider())
        } else {
            SSLContext.getInstance(PROTOCOL)
        }
        ctx.init(arrayOf(KeyManager(key)), arrayOf(TrustAll), null)
        val s = ctx.socketFactory.createSocket(plain, host, plain.port, true) as SSLSocket
        s.useClientMode = true
        s.enabledProtocols = arrayOf(PROTOCOL)
        return s
    }

    /** RFC 5705 keying material (no context). */
    fun exportKeyingMaterial(s: SSLSocket, label: String, length: Int): ByteArray {
        // The bundled Conscrypt is only touched (and its native library loaded) on Android 11.
        if (Build.VERSION.SDK_INT >= 31 && android.net.ssl.SSLSockets.isSupportedSocket(s)) {
            return android.net.ssl.SSLSockets.exportKeyingMaterial(s, label, null, length)
                ?: throw IOException("TLS exporter unavailable")
        }
        if (org.conscrypt.Conscrypt.isConscrypt(s)) {
            return org.conscrypt.Conscrypt.exportKeyingMaterial(s, label, null, length)
                ?: throw IOException("TLS exporter unavailable")
        }
        throw IOException("TLS exporter unavailable")
    }

    private class KeyManager(private val key: AdbKey) : X509ExtendedKeyManager() {
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(key.certificate)
        override fun getPrivateKey(alias: String?): PrivateKey = key.privateKey
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object TrustAll : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private const val ALIAS = "adb"
}
