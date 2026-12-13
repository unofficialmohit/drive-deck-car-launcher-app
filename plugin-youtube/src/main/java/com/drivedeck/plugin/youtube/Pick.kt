package com.drivedeck.plugin.youtube

import java.util.Locale

/** Which streams to play or download, given the quality settings. */
internal object Pick {
    class Choice(val video: VStream?, val audio: AStream?, val hls: String?) {
        val height get() = video?.height ?: 0
    }

    /** Heights the user can switch between while playing. */
    fun heights(d: Details): List<Int> = d.videos.map { it.height }.filter { it > 0 }.distinct().sortedDescending()

    fun forPlay(d: Details, maxHeight: Int, preferAvc: Boolean): Choice {
        if (d.video.live && d.hls != null) return Choice(null, null, d.hls)
        val video = bestVideo(d.videos, maxHeight, preferAvc) ?: return Choice(null, bestAudio(d.audios, false), d.hls)
        // A stream with picture and sound together is simplest when it's as good.
        val muxed = d.videos.filter { !it.videoOnly && it.height >= video.height && (!preferAvc || it.isAvc || it.codec.isBlank()) }
            .minByOrNull { it.height }
        if (muxed != null && muxed.height <= maxHeight) return Choice(muxed, null, null)
        if (!video.videoOnly) return Choice(video, null, null)
        return Choice(video, bestAudio(d.audios, video.isMp4), null)
    }

    /** Downloads: H.264 in MP4 + AAC (plays everywhere, joins with Android's own muxer). */
    fun forDownload(d: Details, maxHeight: Int): Choice {
        if (maxHeight == 0) return Choice(null, bestAudio(d.audios.filter { it.isM4a }, true) ?: bestAudio(d.audios, true), null)
        val mp4 = d.videos.filter { it.isMp4 && (it.isAvc || it.codec.isBlank()) }
        val video = bestVideo(mp4, maxHeight, true) ?: return Choice(null, null, null)
        val muxed = mp4.filter { !it.videoOnly && it.height >= video.height }.minByOrNull { it.height }
        if (muxed != null && muxed.height <= maxHeight) return Choice(muxed, null, null)
        if (!video.videoOnly) return Choice(video, null, null)
        return Choice(video, bestAudio(d.audios.filter { it.isM4a }, true), null)
    }

    private fun bestVideo(list: List<VStream>, maxHeight: Int, preferAvc: Boolean): VStream? {
        if (list.isEmpty()) return null
        val pool = if (preferAvc) list.filter { it.isAvc }.ifEmpty { list } else list
        val fit = pool.filter { it.height in 1..maxHeight }
        // Highest that fits; prefer 30 fps over 60 at the same height (lighter to decode), then videos with sound.
        return fit.sortedWith(compareByDescending<VStream> { it.height }.thenBy { if (it.fps > 30) 1 else 0 }.thenBy { if (it.videoOnly) 1 else 0 })
            .firstOrNull() ?: pool.filter { it.height > 0 }.minByOrNull { it.height } ?: pool.first()
    }

    private fun bestAudio(list: List<AStream>, m4a: Boolean): AStream? {
        val pool = list.filter { it.isDefault }.ifEmpty { list }
        val typed = if (m4a) pool.filter { it.isM4a }.ifEmpty { pool } else pool
        return typed.maxByOrNull { it.bitrate }
    }

    /** Captions in the unit's language, else English, else any; made by people before automatic ones. */
    fun caption(d: Details): Caption? {
        if (d.captions.isEmpty()) return null
        val lang = Locale.getDefault().language
        fun match(c: Caption, l: String) = c.lang.substringBefore('-').equals(l, true)
        return d.captions.firstOrNull { !it.auto && match(it, lang) }
            ?: d.captions.firstOrNull { !it.auto && match(it, "en") }
            ?: d.captions.firstOrNull { !it.auto }
            ?: d.captions.firstOrNull { match(it, lang) }
            ?: d.captions.firstOrNull()
    }
}
