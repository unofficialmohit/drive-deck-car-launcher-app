package com.drivedeck.devicecontrol.phone

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.nsd.NsdManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.drivedeck.devicecontrol.protocol.Discovery

/** Finds Device Control units on the Wi-Fi; tap one to control it or share your screen to it. */
class MainActivity : Activity() {
    private var discovery: Pair<NsdManager, NsdManager.DiscoveryListener>? = null
    private val found = LinkedHashMap<String, Discovery.Found>()
    private var listCol: LinearLayout? = null
    private var pendingTarget: Discovery.Found? = null

    private var statusText: TextView? = null
    private var shareBar: LinearLayout? = null
    private var shareBarLabel: TextView? = null

    private val shareStatusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val running = intent.getBooleanExtra(ShareService.EXTRA_RUNNING, false)
            renderShareBar(if (running) intent.getStringExtra(ShareService.EXTRA_NAME) else null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val bg = Color.parseColor("#14171C")
        val cardBg = Color.parseColor("#1E232B")
        val accent = Color.parseColor("#FF9F43")

        val root = ScrollView(this).apply { setBackgroundColor(bg) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(32), px(20), px(24)) }
        root.addView(col)

        col.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        col.addView(TextView(this).apply {
            text = getString(R.string.dc_searching)
            setTextColor(Color.LTGRAY)
            textSize = 14f
            setPadding(0, px(6), 0, px(20))
        }.also { statusText = it })

        // Live "sharing — stop" bar, hidden unless ShareService is actually running.
        shareBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(px(16), px(14), px(16), px(14))
            background = pill(accent)
        }.also { bar ->
            bar.addView(
                ImageView(this).apply { setImageResource(R.drawable.ic_share); setColorFilter(Color.BLACK) },
                LinearLayout.LayoutParams(px(20), px(20)).apply { rightMargin = px(10) },
            )
            shareBarLabel = TextView(this).apply {
                setTextColor(Color.BLACK)
                typeface = Typeface.DEFAULT_BOLD
                textSize = 14f
            }
            bar.addView(shareBarLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            bar.addView(
                iconButton(R.drawable.ic_stop, Color.BLACK, Color.parseColor("#20000000")) { stopSharing() },
                LinearLayout.LayoutParams(px(40), px(40)),
            )
        }
        col.addView(shareBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(16) })

        listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(listCol)
        setContentView(root)

        discovery = Discovery.discover(this) { unit ->
            runOnUiThread {
                found[unit.host + ":" + unit.port] = unit
                renderList()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(ShareService.ACTION_SHARE_STATUS)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(shareStatusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(shareStatusReceiver, filter)
        }
        renderShareBar(ShareService.activeTarget)
    }

    override fun onPause() {
        runCatching { unregisterReceiver(shareStatusReceiver) }
        super.onPause()
    }

    private fun renderShareBar(target: String?) {
        if (target == null) {
            shareBar?.visibility = View.GONE
        } else {
            shareBarLabel?.text = getString(R.string.dc_sharing_bar, target)
            shareBar?.visibility = View.VISIBLE
        }
    }

    private fun stopSharing() {
        startService(Intent(this, ShareService::class.java).setAction(ShareService.ACTION_STOP))
    }

    private fun renderList() {
        val col = listCol ?: return
        col.removeAllViews()
        statusText?.text = if (found.isEmpty()) getString(R.string.dc_none_found) else getString(R.string.dc_units_found, found.size)
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        for (unit in found.values) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedCard(Color.parseColor("#1E232B"))
                setPadding(px(18), px(16), px(18), px(16))
            }
            val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            header.addView(
                ImageView(this).apply {
                    setImageResource(R.drawable.ic_unit)
                    setColorFilter(Color.parseColor("#FF9F43"))
                },
                LinearLayout.LayoutParams(px(22), px(22)).apply { rightMargin = px(10) },
            )
            header.addView(TextView(this).apply {
                text = unit.name
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
            })
            card.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(14) })

            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(
                actionButton(R.drawable.ic_control, getString(R.string.dc_control)) { controlUnit(unit) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = px(8) },
            )
            row.addView(
                actionButton(R.drawable.ic_share, getString(R.string.dc_share)) { requestShareTo(unit) },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = px(8) },
            )
            card.addView(row)

            col.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(14) })
        }
    }

    /** A rounded, icon-over-label button used for Control/Share inside a unit card. */
    private fun actionButton(iconRes: Int, label: String, onClick: () -> Unit): LinearLayout {
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = px(84)
            background = roundedCard(Color.parseColor("#2A313C"))
            setPadding(px(10), px(14), px(10), px(14))
            isClickable = true
            isFocusable = true
            addView(
                ImageView(this@MainActivity).apply { setImageResource(iconRes); setColorFilter(Color.parseColor("#FF9F43")) },
                LinearLayout.LayoutParams(px(26), px(26)).apply { bottomMargin = px(8) },
            )
            addView(TextView(this@MainActivity).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 13f
                gravity = Gravity.CENTER
                maxLines = 2
            })
            setOnClickListener { onClick() }
        }
    }

    private fun iconButton(iconRes: Int, tint: Int, bg: Int, onClick: () -> Unit): ImageView =
        ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(tint)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
            setPadding(10, 10, 10, 10)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun roundedCard(color: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * resources.displayMetrics.density
            setColor(color)
        }

    private fun pill(color: Int): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 100f
            setColor(color)
        }

    private fun controlUnit(unit: Discovery.Found) {
        startActivity(
            Intent(this, RemoteViewActivity::class.java)
                .putExtra(RemoteViewActivity.EXTRA_HOST, unit.host)
                .putExtra(RemoteViewActivity.EXTRA_PORT, unit.port)
                .putExtra(RemoteViewActivity.EXTRA_NAME, unit.name),
        )
    }

    private fun requestShareTo(unit: Discovery.Found) {
        pendingTarget = unit
        // Ask for RECORD_AUDIO first (needed to also capture this phone's own app audio
        // via AudioPlaybackCaptureConfiguration) so both prompts are out of the way before
        // the screen-capture dialog; a denial here just means the share goes video-only.
        if (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_RECORD_AUDIO)
            return
        }
        launchScreenCapture()
    }

    private fun launchScreenCapture() {
        val mgr = getSystemService(MediaProjectionManager::class.java) ?: return
        @Suppress("DEPRECATION")
        startActivityForResult(mgr.createScreenCaptureIntent(), REQUEST_CAPTURE)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == REQUEST_RECORD_AUDIO) {
            // Proceed either way — audio is best-effort; ShareService/AudioCapture already
            // falls back to video-only if the permission ends up missing at capture time.
            launchScreenCapture()
            return
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_CAPTURE) return
        val target = pendingTarget
        pendingTarget = null
        if (resultCode != RESULT_OK || data == null || target == null) return
        val intent = Intent(this, ShareService::class.java)
            .putExtra(ShareService.EXTRA_RESULT_DATA, data)
            .putExtra(ShareService.EXTRA_HOST, target.host)
            .putExtra(ShareService.EXTRA_PORT, target.port)
            .putExtra(ShareService.EXTRA_NAME, target.name)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    override fun onDestroy() {
        discovery?.let { Discovery.stopDiscovery(it.first, it.second) }
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_CAPTURE = 7421
        private const val REQUEST_RECORD_AUDIO = 7422
    }
}
