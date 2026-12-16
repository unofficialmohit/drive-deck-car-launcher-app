// Cast Screen (DriveDeck) addition to the android-airplay-server bridge. GPL-3.0: see LICENSE / NOTICE.md.
package io.github.jqssun.airplay.bridge

/**
 * The object handed to [NativeBridge.nativeInit]. The native code looks its methods up by
 * name and signature on this object's class (including `onLog`), so it lives in this
 * package, which R8 leaves untouched; it forwards everything to [target].
 */
class RaopCallbackRelay(private val target: RaopCallbackHandler, private val log: (String) -> Unit) : RaopCallbackHandler {
    override fun onVideoData(data: ByteArray, ntpTimeNs: Long, isH265: Boolean) = target.onVideoData(data, ntpTimeNs, isH265)
    override fun onAudioFormat(ct: Int, spf: Int, usingScreen: Boolean) = target.onAudioFormat(ct, spf, usingScreen)
    override fun onVideoSize(srcW: Float, srcH: Float, w: Float, h: Float) = target.onVideoSize(srcW, srcH, w, h)
    override fun onClientVolume(db: Float) = target.onClientVolume(db)
    override fun onClientVolumeQuery(): Float = target.onClientVolumeQuery()
    override fun onAudioTeardown() = target.onAudioTeardown()
    override fun onConnectionInit() = target.onConnectionInit()
    override fun onConnectionDestroy() = target.onConnectionDestroy()
    override fun onConnectionReset(reason: Int) = target.onConnectionReset(reason)
    override fun onDisplayPin(pin: String) = target.onDisplayPin(pin)
    override fun onMetadata(data: ByteArray) = target.onMetadata(data)
    override fun onCoverArt(data: ByteArray) = target.onCoverArt(data)
    override fun onProgress(start: Long, curr: Long, end: Long) = target.onProgress(start, curr, end)
    override fun onDacpId(dacpId: String, activeRemote: String) = target.onDacpId(dacpId, activeRemote)
    override fun onMirrorRunning(running: Boolean) = target.onMirrorRunning(running)
    override fun onVideoPlay(location: String, startPositionSeconds: Float) = target.onVideoPlay(location, startPositionSeconds)
    override fun onVideoSubtitle(language: String?, name: String?, enabled: Boolean) = target.onVideoSubtitle(language, name, enabled)
    override fun onVideoScrub(positionSeconds: Float) = target.onVideoScrub(positionSeconds)
    override fun onVideoRate(rate: Float) = target.onVideoRate(rate)
    override fun onVideoStop() = target.onVideoStop()
    override fun onVideoSessionPoll() = target.onVideoSessionPoll()
    /** Called by the native audio engine. */
    fun onLog(message: String) = log(message)
}
