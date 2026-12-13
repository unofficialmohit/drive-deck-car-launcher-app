package com.drivedeck.plugin.youtube

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import com.drivedeck.plugin.api.PluginHost
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * Saved videos. They go to the shared Movies/YouTube folder (audio-only ones to
 * Music/YouTube), so the Video plugin, DriveDeck's music library and any other app can
 * play them without this plugin. DriveDeck's private folder is only a fallback.
 */
internal object Downloads {
    class Entry(val video: Video, val file: File, val audioOnly: Boolean, val height: Int)

    /** id → percent (-1 while preparing) for downloads in progress; main thread. */
    val progress = LinkedHashMap<String, Int>()
    /** Downloads paused until the internet is back. */
    val waiting = HashSet<String>()
    val active = LinkedHashMap<String, Video>()
    private val entries = LinkedHashMap<String, Entry>()
    private val cancelled = HashSet<String>()
    private val listeners = ArrayList<() -> Unit>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "youtube-downloads").apply { isDaemon = true } }
    private var ctx: Context? = null
    @Volatile var host: PluginHost? = null
    /** Shown once by the UI. */
    var lastMessage: String? = null

    const val VIDEO_FOLDER = "Movies/YouTube"
    const val AUDIO_FOLDER = "Music/YouTube"

    fun init(c: Context) {
        if (ctx != null) return
        ctx = c
        runCatching {
            val a = JSONArray(index(c).readText())
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val f = File(o.getString("file"))
                if (!f.exists()) continue
                val v = Video.fromJson(o.getJSONObject("video"))
                entries[v.id] = Entry(v, f, o.optBoolean("audio"), o.optInt("height"))
            }
        }
    }

    private fun privateDir(c: Context) = File(c.filesDir, "downloads").apply { mkdirs() }
    private fun tempDir(c: Context) = File(c.cacheDir, "yt-parts").apply { mkdirs() }
    private fun index(c: Context) = File(privateDir(c), "index.json")

    fun all(): List<Entry> = entries.values.filter { it.file.exists() }.reversed()
    fun get(id: String) = entries[id]?.takeIf { it.file.exists() }
    fun totalBytes() = all().sumOf { it.file.length() }

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun changed() = Bg.main.post { listeners.toList().forEach { runCatching { it() } } }

    /** Main thread. [height]: 0 = audio only; null = the download quality setting. */
    fun start(v: Video, height: Int? = null) {
        val c = ctx ?: return
        if (v.id in progress) return
        if (v.live) { lastMessage = "Live streams can't be downloaded"; changed(); return }
        val maxH = height ?: Settings.downloadQuality(c)
        progress[v.id] = -1
        active[v.id] = v
        cancelled -= v.id
        changed()
        worker.execute {
            val result = runCatching { download(c, v, maxH) }
            Bg.main.post {
                progress.remove(v.id)
                active.remove(v.id)
                waiting -= v.id
                result.onSuccess { e ->
                    if (e != null) { entries[v.id] = e; save(c); lastMessage = "Saved: ${e.file.name}" }
                }.onFailure { e -> lastMessage = "Download failed: ${v.title} (${Connectivity.describe(e).replaceFirstChar { it.lowercase() }})" }
                changed()
            }
        }
    }

    fun cancel(id: String) { cancelled += id }

    fun delete(id: String) {
        val c = ctx ?: return
        val e = entries.remove(id) ?: return
        e.file.delete()
        scan(e.file)
        save(c)
        changed()
    }

    // ------------------------------------------------------------------ the work

    /** Worker thread. Null when cancelled. */
    private fun download(c: Context, v: Video, maxH: Int): Entry? {
        val d = Sources.details(c, v.id)
        val pick = Pick.forDownload(d, maxH)
        val video = pick.video
        val audio = pick.audio
        if (video == null && audio == null) error("No downloadable streams")
        val audioOnly = video == null
        val parts = tempDir(c)
        val vPart = File(parts, "${v.id}.video")
        val aPart = File(parts, "${v.id}.audio")
        val joined = File(parts, "${v.id}.mp4")
        try {
            val vLen = video?.length?.takeIf { it > 0 } ?: 0L
            val aLen = audio?.length?.takeIf { it > 0 } ?: 0L
            val total = (vLen + aLen).coerceAtLeast(1)
            var doneBefore = 0L
            fun report(done: Long, partTotal: Long) {
                val pct = if (vLen + aLen > 0) ((doneBefore + done) * 100 / total).toInt()
                else if (partTotal > 0) (done * 100 / partTotal).toInt() else -1
                Bg.main.post { if (v.id in progress && progress[v.id] != pct) { progress[v.id] = pct.coerceIn(-1, 99); changed() } }
            }
            val stop = { v.id in cancelled }
            val wait = { w: Boolean -> Bg.main.post { if (w) waiting += v.id else waiting -= v.id; changed() }; Unit }
            val result: File
            if (video != null) {
                if (!Net.download(video.url, vPart, d.headers, video.length, stop, wait) { done, t -> report(done, t) }) return null
                doneBefore += vLen
                if (audio != null) {
                    if (!Net.download(audio.url, aPart, d.headers, audio.length, stop, wait) { done, t -> report(done, t) }) return null
                    mux(vPart, aPart, joined, stop) || return null
                    result = joined
                } else {
                    result = vPart
                }
            } else {
                if (!Net.download(audio!!.url, aPart, d.headers, audio.length, stop, wait) { done, t -> report(done, t) }) return null
                result = aPart
            }
            val ext = if (audioOnly) (if (audio!!.isM4a) "m4a" else "webm") else "mp4"
            val name = safeName(d.video.title.ifBlank { v.title }, v.id) + ".$ext"
            val dest = place(c, result, name, audioOnly)
            scan(dest)
            return Entry(d.video.takeIf { it.title.isNotBlank() } ?: v, dest, audioOnly, video?.height ?: 0)
        } finally {
            vPart.delete(); aPart.delete(); joined.delete()
        }
    }

    /** Joins a picture-only MP4 and a sound-only M4A into one MP4 (no re-encoding). */
    private fun mux(videoFile: File, audioFile: File, out: File, stop: () -> Boolean): Boolean {
        val ve = MediaExtractor()
        val ae = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            ve.setDataSource(videoFile.path)
            ae.setDataSource(audioFile.path)
            val vt = (0 until ve.trackCount).first { ve.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
            val at = (0 until ae.trackCount).first { ae.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
            ve.selectTrack(vt)
            ae.selectTrack(at)
            val m = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            val vOut = m.addTrack(ve.getTrackFormat(vt))
            val aOut = m.addTrack(ae.getTrackFormat(at))
            m.start()
            val size = listOf(ve.getTrackFormat(vt), ae.getTrackFormat(at)).maxOf {
                if (it.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) it.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            }.coerceAtLeast(4 * 1024 * 1024)
            val buf = ByteBuffer.allocateDirect(size)
            val info = MediaCodec.BufferInfo()
            var vDone = false
            var aDone = false
            var n = 0
            while (!vDone || !aDone) {
                if (++n % 200 == 0 && stop()) return false
                val useVideo = !vDone && (aDone || ve.sampleTime <= ae.sampleTime)
                val ex = if (useVideo) ve else ae
                buf.clear()
                val len = ex.readSampleData(buf, 0)
                if (len < 0) { if (useVideo) vDone = true else aDone = true; continue }
                val flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, len, ex.sampleTime, flags)
                m.writeSampleData(if (useVideo) vOut else aOut, buf, info)
                ex.advance()
            }
            m.stop()
            return true
        } finally {
            runCatching { muxer?.release() }
            ve.release()
            ae.release()
        }
    }

    // ------------------------------------------------------------------ storage

    private fun needsPermission(c: Context) = Build.VERSION.SDK_INT in 23..29 &&
        c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED

    private fun sharedDir(audio: Boolean): File? = runCatching {
        val root = Environment.getExternalStoragePublicDirectory(if (audio) Environment.DIRECTORY_MUSIC else Environment.DIRECTORY_MOVIES)
        File(root, "YouTube").takeIf { Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED }
            ?.apply { mkdirs() }?.takeIf { it.isDirectory && it.canWrite() }
    }.getOrNull()

    /** Moves the finished file to the shared folder (asking for storage access once). */
    private fun place(c: Context, file: File, name: String, audio: Boolean): File {
        if (needsPermission(c)) {
            Bg.main.post { runCatching { host?.requestPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) } }
            var waited = 0
            while (needsPermission(c) && waited < 30_000) { Thread.sleep(500); waited += 500 }
        }
        sharedDir(audio)?.let { dir ->
            val dest = unique(File(dir, name))
            if (copy(file, dest)) return dest
            dest.delete()
        }
        val dest = unique(File(privateDir(c), name))
        if (!file.renameTo(dest) && !copy(file, dest)) error("Couldn't save the file")
        return dest
    }

    private fun unique(f: File): File {
        if (!f.exists()) return f
        var i = 2
        while (true) {
            val g = File(f.parentFile, "${f.nameWithoutExtension} ($i).${f.extension}")
            if (!g.exists()) return g
            i++
        }
    }

    private fun copy(src: File, dst: File): Boolean = runCatching {
        src.inputStream().use { i -> dst.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
        dst.length() == src.length()
    }.getOrDefault(false)

    private fun scan(f: File) {
        Bg.main.post { runCatching { host?.scanMediaFile(f.path) } }
    }

    private fun safeName(title: String, id: String): String {
        val t = title.replace(Regex("[^\\p{L}\\p{N} ._()&,'!-]"), "").replace(Regex("\\s+"), " ").trim().take(90).ifBlank { "video" }
        return "$t [$id]"
    }

    private fun save(c: Context) {
        val a = JSONArray()
        for (e in entries.values) a.put(JSONObject().put("video", e.video.toJson()).put("file", e.file.path).put("audio", e.audioOnly).put("height", e.height))
        runCatching { index(c).writeText(a.toString()) }
    }
}
