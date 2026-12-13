package com.drivedeck.plugin.youtube

import android.content.Context
import android.net.ConnectivityManager
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Thrown before any request when Android reports no network at all. */
internal class OfflineException : IOException("No internet connection")

/** Whether the internet is there, and plain words for network failures. */
internal object Connectivity {
    @Volatile private var ctx: Context? = null

    fun init(c: Context) { if (ctx == null) ctx = c }

    /** False only when Android reports no connected network (true when unknown). */
    fun connected(): Boolean {
        val c = ctx ?: return true
        return runCatching {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            @Suppress("DEPRECATION")
            cm.activeNetworkInfo?.isConnected == true
        }.getOrDefault(true)
    }

    fun requireOnline() { if (!connected()) throw OfflineException() }

    /** The request failed because of the connection, not the server's answer. */
    fun isNetworkError(e: Throwable?): Boolean = generateSequence(e) { it.cause }.take(8).any {
        it is OfflineException || it is UnknownHostException || it is ConnectException ||
            it is NoRouteToHostException || it is SocketException || it is SSLException ||
            it is InterruptedIOException
    }

    /** One line for the user. */
    fun describe(e: Throwable): String = when {
        !connected() || e is OfflineException -> "No internet connection"
        isNetworkError(e) -> "Can't reach the server. The internet is slow or not working"
        else -> e.message?.take(120)?.ifBlank { null } ?: e.javaClass.simpleName
    }

    /**
     * Worker threads: sleeps until Android reports a network again, up to [maxMs].
     * False on timeout or when [cancelled].
     */
    fun awaitOnline(maxMs: Long, cancelled: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + maxMs
        while (!connected()) {
            if (cancelled() || System.currentTimeMillis() > until) return false
            Thread.sleep(2_000)
        }
        return true
    }
}
