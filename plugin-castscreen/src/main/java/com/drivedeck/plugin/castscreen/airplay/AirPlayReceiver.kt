// Cast Screen's AirPlay receiver, on the UxPlay engine (GPL-3.0). See NOTICE.md.
package com.drivedeck.plugin.castscreen.airplay

import android.os.Build
import android.util.Log
import com.drivedeck.plugin.castscreen.Settings
import com.drivedeck.plugin.castscreen.core.CastEnv
import com.drivedeck.plugin.castscreen.core.Receiver
import com.drivedeck.plugin.castscreen.core.State
import com.drivedeck.plugin.castscreen.core.Status
import io.github.jqssun.airplay.bridge.NativeBridge

/**
 * AirPlay: iPhone / iPad / Mac screen mirroring, videos (URL / HLS, e.g. YouTube or
 * Safari) and music. Advertised over mDNS as `_airplay._tcp` / `_raop._tcp` on port 7000.
 */
class AirPlayReceiver(private val env: CastEnv) : Receiver {
    override val protocol = Settings.AIRPLAY
    @Volatile private var status = Status.OFF
    private var session: UxPlaySession? = null

    override fun start() {
        if (session != null) return
        val problem = NativeLibs.load()
        if (problem != null) return set(Status(State.ERROR, problem))
        set(Status.STARTING)
        lateinit var s: UxPlaySession
        s = UxPlaySession(env, env.deviceName()) { st -> if (session === s) set(st) }
        session = s
        s.start()
    }

    override fun stop() {
        session?.let { session = null; runCatching { it.stop() } }
        set(Status.OFF)
    }

    override fun status() = status

    private fun set(s: Status) {
        status = s
        env.statusChanged()
    }

    /** The engine's native libraries, loaded once per process (they can't be unloaded). */
    private object NativeLibs {
        private var tried = false
        private var problem: String? = null

        @Synchronized fun load(): String? {
            if (tried) return problem
            tried = true
            problem = if (Build.SUPPORTED_ABIS.none { it == "arm64-v8a" || it == "armeabi-v7a" }) {
                "Not supported on this unit's processor"
            } else try {
                NativeBridge.hashCode() // its init loads c++_shared, crypto, oboe, airplay_native
                null
            } catch (t: Throwable) {
                Log.e("CastAirPlay", "native libraries failed to load", t)
                "AirPlay engine failed to load"
            }
            return problem
        }
    }
}
