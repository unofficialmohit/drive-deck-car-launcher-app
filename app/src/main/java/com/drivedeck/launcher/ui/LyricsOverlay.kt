package com.drivedeck.launcher.ui

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.drivedeck.launcher.R
import com.drivedeck.launcher.music.Lyrics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Full-screen lyrics over the whole launcher, with a close button on top.
 * Synced lyrics follow the song: the current line (or word, for word-timed
 * LRC) is highlighted and kept centred. Scrolling by hand pauses that; after
 * [RESUME_MS] without touching, it glides back to the current line.
 * Built in code (no layout file) to keep the APK small.
 */
@SuppressLint("ClickableViewAccessibility")
class LyricsOverlay(
    private val host: ViewGroup,
    private val scope: CoroutineScope,
    private val position: () -> Long,
    private val seekTo: (Long) -> Unit,
    private val onClose: () -> Unit,
) {
    private val ctx = host.context
    private val d = ctx.resources.displayMetrics.density
    private val root = FrameLayout(ctx)
    private val titleView = TextView(ctx)
    private val artistView = TextView(ctx)
    private val closeBtn = ImageButton(ctx)
    private val scroll = object : ScrollView(ctx) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    touching = true
                    lastTouchMs = SystemClock.uptimeMillis()
                    following = false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touching = false
                    lastTouchMs = SystemClock.uptimeMillis()
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }
    private val column = LinearLayout(ctx)
    private var lines: List<TextView> = emptyList()
    private var lyrics: Lyrics? = null
    private var job: Job? = null
    private var shownIndex = -2
    private var shownWords = -1
    private var lastTouchMs = 0L
    private var touching = false
    private var following = true
    var accent: Int = Palette.color(R.color.accent_copper)
        private set

    /** Song id these lyrics belong to. */
    var trackId: Long = Long.MIN_VALUE
        private set

    init {
        root.isClickable = true // nothing behind receives touches

        // Header: song + close button
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(28), px(16), px(16), px(8))
        }
        val names = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        titleView.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        artistView.apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        names.addView(titleView)
        names.addView(artistView)
        header.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        closeBtn.apply {
            setImageResource(R.drawable.ic_plus)
            rotation = 45f // plus → ×
            setPadding(px(13), px(13), px(13), px(13))
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = ctx.getString(R.string.lyrics_close)
            setOnClickListener { close() }
        }
        header.addView(closeBtn, LinearLayout.LayoutParams(px(52), px(52)))

        column.orientation = LinearLayout.VERTICAL
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = View.OVER_SCROLL_NEVER
        scroll.isVerticalFadingEdgeEnabled = true
        scroll.setFadingEdgeLength(px(48))
        scroll.addView(column)

        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        body.addView(header)
        body.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(body, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        applyPalette()
    }

    private fun applyPalette() {
        val p = Palette.current
        root.setBackgroundColor(p.background)
        titleView.setTextColor(p.textPrimary)
        artistView.setTextColor(p.textSecondary)
        closeBtn.imageTintList = ColorStateList.valueOf(p.textPrimary)
        ThemeInflater.setBackground(closeBtn, R.drawable.bg_map_button)
    }

    fun updateAccent(color: Int) {
        accent = color
        val l = lyrics ?: return
        if (l.synced && isOpen) applyLineHighlight(l, shownIndex, shownWords)
    }

    fun show(title: String, artist: String, id: Long, found: Lyrics?) {
        applyPalette()
        trackId = id
        lyrics = found
        titleView.text = title
        artistView.text = artist
        column.removeAllViews()
        shownIndex = -2
        shownWords = -1
        touching = false
        following = true
        val p = Palette.current
        if (found == null || found.lines.isEmpty()) {
            column.addView(TextView(ctx).apply {
                setText(R.string.lyrics_none)
                setTextColor(p.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                gravity = Gravity.CENTER
                setPadding(px(28), px(80), px(28), px(80))
            }, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            lines = emptyList()
        } else {
            val synced = found.synced
            lines = found.lines.map { line ->
                TextView(ctx).apply {
                    text = line.text.ifEmpty { "♪" }
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (synced) 26f else 22f)
                    setTextColor(if (synced) p.textMuted else p.textPrimary)
                    setLineSpacing(0f, 1.1f)
                    setPadding(px(28), px(10), px(28), px(10))
                    val t = line.timeMs
                    if (synced && t != null) setOnClickListener { seekTo(t); following = true }
                }.also { column.addView(it) }
            }
            // Room above/below so the first and last lines can sit in the middle,
            // then jump straight to the active line once ScrollView knows its height.
            scroll.post {
                val pad = scroll.height / 2
                column.setPadding(0, if (synced) pad else px(16), 0, pad)
                if (synced && following) {
                    scroll.post {
                        if (synced && following && isOpen) centre(found.indexAt(position()), smooth = false)
                    }
                }
            }
        }
        Fonts.applyTo(root)
        if (root.parent == null) {
            host.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        scroll.scrollTo(0, 0)
        startSync()
    }

    private fun startSync() {
        job?.cancel()
        val l = lyrics ?: return
        if (!l.synced) return
        tick(l)
        job = scope.launch {
            while (isActive) {
                delay(TICK_MS)
                tick(l)
            }
        }
    }

    private fun tick(l: Lyrics) {
        val pos = position()
        val i = l.indexAt(pos)
        val line = l.lines.getOrNull(i)
        val wordCount = line?.words?.count { it.first <= pos } ?: -1
        if (i != shownIndex || wordCount != shownWords) {
            val prev = shownIndex
            val p = Palette.current
            lines.getOrNull(prev)?.let {
                it.text = l.lines[prev].text.ifEmpty { "♪" }
                it.setTextColor(p.textMuted)
            }
            applyLineHighlight(l, i, wordCount)
            val moved = i != prev
            shownIndex = i
            shownWords = wordCount
            if (moved && following && scroll.height > 0) centre(i, smooth = true)
        }
        // Hands off for 4.5 s: glide back to the current line.
        if (!following && !touching && SystemClock.uptimeMillis() - lastTouchMs >= RESUME_MS) {
            following = true
            centre(i, smooth = true)
        }
    }

    private fun applyLineHighlight(l: Lyrics, i: Int, wordCount: Int) {
        val line = l.lines.getOrNull(i) ?: return
        val tv = lines.getOrNull(i) ?: return
        val words = line.words
        if (words == null) {
            tv.setTextColor(accent)
        } else {
            // Word-timed: sung words in the accent, the rest of the line bright.
            tv.setTextColor(Palette.current.textPrimary)
            val text = words.joinToString("") { it.second }
            val sung = words.take(wordCount.coerceAtLeast(0)).sumOf { it.second.length }
            tv.text = SpannableString(text).apply {
                if (sung > 0) setSpan(ForegroundColorSpan(accent), 0, sung, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private fun centre(i: Int, smooth: Boolean) {
        val y = if (i < 0) 0 else {
            val tv = lines.getOrNull(i) ?: return
            (tv.top + tv.height / 2 - scroll.height / 2).coerceAtLeast(0)
        }
        if (smooth) scroll.smoothScrollTo(0, y) else scroll.scrollTo(0, y)
    }

    val isOpen: Boolean get() = root.parent != null

    fun close() {
        job?.cancel()
        job = null
        (root.parent as? ViewGroup)?.removeView(root)
        trackId = Long.MIN_VALUE
        lyrics = null
        onClose()
    }

    private fun px(dp: Int) = (dp * d).toInt()

    private companion object {
        const val TICK_MS = 200L
        const val RESUME_MS = 4500L
    }
}
