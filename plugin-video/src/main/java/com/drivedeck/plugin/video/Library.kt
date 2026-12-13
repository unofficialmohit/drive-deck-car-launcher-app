package com.drivedeck.plugin.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors

internal enum class Source(val label: String) { INTERNAL("Internal"), USB("USB"), SD("SD card") }

internal class Video(
    val path: String,
    val name: String,
    val folder: String,
    val source: Source,
    val sizeBytes: Long,
    val modifiedMs: Long,
    var durationMs: Long,
    /** Set when another plugin (YouTube) plays a stream through this player. */
    val ext: com.drivedeck.plugin.api.VideoItem? = null,
)

internal object Bg {
    val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "video-plugin").apply { isDaemon = true } }
    val main = Handler(Looper.getMainLooper())
}

/** Finds videos: Android's media index (internal storage) plus a walk of USB sticks and SD cards. */
internal object Library {
    val EXT = setOf(
        "mp4", "m4v", "mkv", "avi", "mov", "webm", "3gp", "3g2", "flv", "ts", "m2ts", "mts",
        "wmv", "asf", "mpg", "mpeg", "vob", "ogv", "divx", "xvid", "rm", "rmvb", "f4v",
    )
    val SUB_EXT = setOf("srt", "ass", "ssa", "vtt", "sub", "smi", "txt", "idx")
    private const val MAX_DEPTH = 8
    private const val MAX_FILES = 5_000

    @Volatile var videos: List<Video>? = null
        private set
    private var scanning = false
    private val waiting = ArrayList<() -> Unit>()

    /** Scans in the background (once unless [force]); [done] on the main thread. */
    fun scan(context: Context, force: Boolean, done: () -> Unit) {
        if (!force && videos != null) { done(); return }
        waiting += done
        if (scanning) return
        scanning = true
        val c = context
        Bg.pool.execute {
            val found = runCatching { scanNow(c) }.getOrDefault(emptyList())
            Bg.main.post {
                videos = found
                scanning = false
                val w = waiting.toList()
                waiting.clear()
                w.forEach { runCatching { it() } }
            }
        }
    }

    private fun scanNow(c: Context): List<Video> {
        val out = ArrayList<Video>()
        val seen = HashSet<String>()
        // Android's index: internal storage (and removable storage on units that index it).
        runCatching {
            c.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Video.Media.DATA, MediaStore.Video.Media.SIZE, MediaStore.Video.Media.DATE_MODIFIED, MediaStore.Video.Media.DURATION),
                null, null, null,
            )?.use { cur ->
                while (cur.moveToNext()) {
                    val path = cur.getString(0) ?: continue
                    val f = File(path)
                    if (!f.exists() || !seen.add(canon(f))) continue
                    out += Video(path, f.nameWithoutExtension, f.parentFile?.name.orEmpty(), sourceOf(path), cur.getLong(1), cur.getLong(2) * 1000, cur.getLong(3))
                }
            }
        }
        // Head units often mount USB/SD where Android's scanner never looks.
        for (root in removableRoots()) walk(root, sourceOf(root.path).takeIf { it != Source.INTERNAL } ?: Source.USB, root, seen, out, 0)
        // Videos the YouTube plugin downloaded (Movies/YouTube), in case the media scan hasn't caught up.
        val ytDir = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES), "YouTube")
        if (ytDir.isDirectory) walk(ytDir, Source.INTERNAL, ytDir, seen, out, 0)
        // Durations remembered from earlier thumbnail passes.
        val known = durations(c)
        for (v in out) if (v.durationMs <= 0) v.durationMs = known["${v.path}|${v.modifiedMs}"] ?: 0L
        return out
    }

    private fun walk(root: File, src: Source, dir: File, seen: MutableSet<String>, out: MutableList<Video>, depth: Int) {
        if (depth > MAX_DEPTH || out.size >= MAX_FILES) return
        val children = dir.listFiles() ?: return
        for (f in children) {
            if (out.size >= MAX_FILES) return
            if (f.name.startsWith(".") || f.name == "Android" || f.name == "LOST.DIR") continue
            if (f.isDirectory) { walk(root, src, f, seen, out, depth + 1); continue }
            if (f.extension.lowercase() !in EXT || f.length() < 100 * 1024) continue
            if (!seen.add(canon(f))) continue
            out += Video(f.path, f.nameWithoutExtension, f.parentFile?.name.orEmpty(), src, f.length(), f.lastModified(), 0L)
        }
    }

    private fun canon(f: File) = runCatching { f.canonicalPath }.getOrDefault(f.path)

    fun sourceOf(path: String): Source {
        val p = path.lowercase()
        return when {
            p.startsWith("/storage/emulated") || p.startsWith("/sdcard") || p.startsWith("/data") -> Source.INTERNAL
            "usb" in p || "udisk" in p || "otg" in p -> Source.USB
            else -> Source.SD
        }
    }

    /** Mounted USB/SD roots (same places DriveDeck's music library looks). */
    fun removableRoots(): List<File> {
        val candidates = LinkedHashSet<File>()
        for (p in FIXED_ROOTS) candidates += File(p)
        File("/storage").listFiles()?.forEach { if (it.name != "emulated" && it.name != "self") candidates += it }
        val seen = HashSet<String>()
        return candidates.filter { f -> f.isDirectory && f.canRead() && f.list()?.isNotEmpty() == true && seen.add(canon(f)) }
    }

    private val FIXED_ROOTS = listOf(
        "/storage/usbdisk", "/storage/usbdisk0", "/storage/usbdisk1", "/storage/usbdisk2", "/storage/extsd0", "/storage/extsd1",
        "/mnt/usbdisk", "/extsd", "/storage/udisk", "/mnt/udisk", "/storage/sdcard1", "/mnt/extsd",
    )

    /** Subtitle files in the video's folder, the ones named like the video first. */
    fun subtitlesFor(v: Video): List<File> {
        if (v.ext != null) return emptyList()
        val dir = File(v.path).parentFile ?: return emptyList()
        val subs = dir.listFiles()?.filter { it.isFile && it.extension.lowercase() in SUB_EXT && it.extension.lowercase() != "txt" }.orEmpty()
        return subs.sortedWith(compareByDescending<File> { it.nameWithoutExtension.startsWith(v.name, ignoreCase = true) }.thenBy { it.name.lowercase() })
    }

    // ------------------------------------------------------------------ durations + thumbnails

    private fun durationFile(c: Context) = File(c.filesDir, "durations.txt")
    private var durationCache: HashMap<String, Long>? = null

    private fun durations(c: Context): HashMap<String, Long> = synchronized(this) {
        durationCache ?: HashMap<String, Long>().also { map ->
            runCatching {
                durationFile(c).forEachLine { line ->
                    val i = line.lastIndexOf('\t')
                    if (i > 0) line.substring(i + 1).toLongOrNull()?.let { map[line.substring(0, i)] = it }
                }
            }
            durationCache = map
        }
    }

    private fun rememberDuration(c: Context, v: Video, ms: Long) {
        synchronized(this) {
            val key = "${v.path}|${v.modifiedMs}"
            val map = durations(c)
            if (map[key] == ms) return
            map[key] = ms
            runCatching { durationFile(c).appendText("$key\t$ms\n") }
        }
    }

    private val memory = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val thumbPool = Executors.newSingleThreadExecutor { r -> Thread(r, "video-thumbs").apply { isDaemon = true } }
    private val pending = HashSet<String>()

    /** Cover frame for [v] in [view]; also learns the length. [onLength] when it was unknown. */
    fun thumb(c: Context, view: ImageView, v: Video, placeholder: () -> Unit, onLength: () -> Unit) {
        val key = "${v.path}|${v.modifiedMs}"
        view.tag = key
        memory.get(key)?.let { show(view, it); return }
        placeholder()
        if (!pending.add(key)) return
        val dir = File(c.cacheDir, "vthumbs").apply { mkdirs() }
        thumbPool.execute {
            val file = File(dir, Integer.toHexString(key.hashCode()) + ".jpg")
            val noThumb = File(dir, file.name + ".none")
            var bmp: Bitmap? = if (file.length() > 0) BitmapFactory.decodeFile(file.path) else null
            var length = 0L
            if (bmp == null && !noThumb.exists()) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(v.path)
                    length = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    val frame = r.getFrameAtTime(if (length > 20_000) 5_000_000L else 1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: @Suppress("DEPRECATION") ThumbnailUtils.createVideoThumbnail(v.path, MediaStore.Video.Thumbnails.MINI_KIND)
                    if (frame != null) {
                        val w = 320
                        val h = (frame.height * w / frame.width.coerceAtLeast(1)).coerceAtLeast(1)
                        bmp = Bitmap.createScaledBitmap(frame, w, h, true).also { if (it !== frame) frame.recycle() }
                        runCatching { file.outputStream().use { bmp!!.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
                    } else {
                        noThumb.createNewFile() // Android can't decode it (VLC still plays it)
                    }
                } catch (_: Throwable) {
                    runCatching { noThumb.createNewFile() }
                } finally {
                    runCatching { r.release() }
                }
            }
            if (length > 0 && v.durationMs <= 0) rememberDuration(c, v, length)
            val l = length
            val b = bmp
            Bg.main.post {
                pending -= key
                if (l > 0 && v.durationMs <= 0) { v.durationMs = l; onLength() }
                if (b != null) {
                    memory.put(key, b)
                    if (view.tag == key) show(view, b)
                }
            }
        }
    }

    private fun show(view: ImageView, b: Bitmap) {
        view.imageTintList = null
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        view.setImageBitmap(b)
    }
}

/** The plugin's settings, including VLC's options. Kept by DriveDeck for this plugin. */
internal object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("video", Context.MODE_PRIVATE)

    class Choice(val key: String, val title: String, val note: String, val labels: List<String>, val default: Int)

    // VLC engine
    val HW = Choice("hw", "Hardware decoding", "Automatic lets VLC use the unit's video chip and fall back to software when it can't.",
        listOf("Automatic", "Decoding only", "Off (software)"), 0)
    val AOUT = Choice("aout", "Audio output", "Try OpenSL ES if sound stutters or is out of sync.", listOf("AudioTrack", "OpenSL ES"), 0)
    val VOUT = Choice("vout", "Video view", "TextureView can help when the picture is black or flickers.", listOf("SurfaceView", "TextureView"), 0)
    val DEBLOCK = Choice("deblock", "Deblocking filter", "For software decoding. Fast skips it: smoother on slow units, a little blockier.",
        listOf("Best quality", "Balanced", "Fast"), 1)
    val CACHE = Choice("cache", "Read-ahead buffer", "More helps slow USB sticks; less starts faster.", listOf("300 ms", "1 s", "2 s", "5 s"), 1)

    // Subtitles
    val SUB_SIZE = Choice("sub_size", "Subtitle size", "", listOf("Small", "Normal", "Large", "Huge"), 1)
    val SUB_COLOR = Choice("sub_color", "Subtitle colour", "", listOf("White", "Yellow", "Cyan"), 0)
    val SUB_ENC = Choice("sub_enc", "Subtitle encoding", "If subtitles show wrong characters, pick the right one.",
        listOf("Automatic", "UTF-8", "Western (Windows-1252)", "Arabic (Windows-1256)", "Cyrillic (Windows-1251)"), 0)

    // Playback
    val SCALE = Choice("scale", "Picture size", "Starting size; change it while playing with the size button.",
        listOf("Best fit", "Fit screen", "Fill", "16:9", "4:3", "Original"), 0)
    val DRIVE_SPEED = Choice("drive_speed", "Hide the picture above", "While driving, only the sound plays (the picture is covered).",
        listOf("Never", "5 km/h", "10 km/h", "20 km/h"), 2)

    fun get(c: Context, ch: Choice) = p(c).getInt(ch.key, ch.default).coerceIn(0, ch.labels.size - 1)
    fun set(c: Context, ch: Choice, v: Int) = p(c).edit().putInt(ch.key, v).apply()

    fun flag(c: Context, key: String, def: Boolean) = p(c).getBoolean(key, def)
    fun setFlag(c: Context, key: String, on: Boolean) = p(c).edit().putBoolean(key, on).apply()

    const val SKIP_FRAMES = "skip_frames"     // drop late frames (default on)
    const val TIME_STRETCH = "time_stretch"   // keep voice pitch at other speeds (default on)
    const val SUB_AUTO = "sub_auto"           // load "video.srt" automatically (default on)
    const val SUB_BG = "sub_bg"               // dark box behind subtitles (default off)
    const val SUB_BOLD = "sub_bold"           // bold subtitles (default on)
    const val RESUME = "resume"               // continue where you stopped (default on)
    const val AUTO_NEXT = "auto_next"         // play the next video in the list (default on)
    const val BOOST = "boost"                 // volume up to 200 % (default off)
    const val HIDE_SHORT = "hide_short"       // hide clips under a minute (default off)
    const val SHOW_INTERNAL = "src_internal"
    const val SHOW_USB = "src_usb"
    const val SHOW_SD = "src_sd"

    fun volume(c: Context) = p(c).getInt("volume", 100)
    fun setVolume(c: Context, v: Int) = p(c).edit().putInt("volume", v).apply()
    fun sort(c: Context) = p(c).getInt("sort", 0)
    fun setSort(c: Context, v: Int) = p(c).edit().putInt("sort", v).apply()

    /** Where each video was stopped (resume). */
    fun position(c: Context, v: Video) = p(c).getLong("pos_" + v.path.hashCode(), 0L)
    fun setPosition(c: Context, v: Video, ms: Long) = p(c).edit().putLong("pos_" + v.path.hashCode(), ms).apply()

    /** VLC's start-up options from the settings. Changing these restarts VLC on the next video. */
    fun vlcOptions(c: Context): ArrayList<String> {
        val o = ArrayList<String>()
        o += if (get(c, AOUT) == 1) "--aout=opensles" else "--aout=android_audiotrack"
        o += "--avcodec-skiploopfilter=" + intArrayOf(0, 1, 4)[get(c, DEBLOCK)]
        if (flag(c, SKIP_FRAMES, true)) { o += "--drop-late-frames"; o += "--skip-frames" } else { o += "--no-drop-late-frames"; o += "--no-skip-frames" }
        o += if (flag(c, TIME_STRETCH, true)) "--audio-time-stretch" else "--no-audio-time-stretch"
        val cache = intArrayOf(300, 1000, 2000, 5000)[get(c, CACHE)]
        o += "--file-caching=$cache"
        o += "--network-caching=$cache"
        o += "--freetype-rel-fontsize=" + intArrayOf(20, 16, 12, 9)[get(c, SUB_SIZE)]
        o += "--freetype-color=" + intArrayOf(0xFFFFFF, 0xFFFF00, 0x00FFFF)[get(c, SUB_COLOR)]
        if (flag(c, SUB_BOLD, true)) o += "--freetype-bold"
        if (flag(c, SUB_BG, false)) { o += "--freetype-background-opacity=160"; o += "--freetype-background-color=0" }
        o += "--freetype-outline-thickness=4"
        val enc = listOf("", "UTF-8", "Windows-1252", "Windows-1256", "Windows-1251")[get(c, SUB_ENC)]
        if (enc.isNotEmpty()) o += "--subsdec-encoding=$enc"
        o += if (flag(c, SUB_AUTO, true)) "--sub-autodetect-file" else "--no-sub-autodetect-file"
        return o
    }
}
