package com.drivedeck.plugin.devicecontrol

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.drivedeck.plugin.api.DriveDeckPlugin
import com.drivedeck.plugin.api.PluginHost

/**
 * The plugin's status/control panel, shown inside DriveDeck. The actual work
 * (listening, capture, display) happens in [DeviceControlService], which runs
 * continuously regardless of whether this view is on screen — this is just a
 * window onto it.
 */
class DeviceControlPlugin : DriveDeckPlugin {
    private var ctx: Context? = null
    private var host: PluginHost? = null
    private var statusText: TextView? = null
    private var accessibilityCard: LinearLayout? = null
    private var stopBtn: Button? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == DeviceControlService.ACTION_STATUS) render()
        }
    }

    override fun createView(context: Context, host: PluginHost): View {
        ctx = context
        this.host = host
        val dp = context.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        startServiceIfNeeded(context)
        registerStatusReceiver(context)

        val root = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(20), px(20), px(20))
        }
        root.addView(col)

        col.addView(TextView(context).apply {
            text = context.getString(R.string.plugin_name)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(host.textPrimaryColor())
        })

        statusText = TextView(context).apply {
            textSize = 15f
            setTextColor(host.textSecondaryColor())
            setPadding(0, px(10), 0, px(16))
        }
        col.addView(statusText)

        stopBtn = Button(context).apply {
            text = context.getString(R.string.dc_stop)
            setOnClickListener { context.startService(Intent(context, DeviceControlService::class.java).setAction(DeviceControlService.ACTION_STOP_SESSION)) }
        }
        col.addView(stopBtn, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = px(16) })

        accessibilityCard = card(context, host, ::px).also { card ->
            val message = TextView(context).apply {
                text = context.getString(R.string.dc_accessibility_needed)
                setTextColor(host.textPrimaryColor())
                textSize = 14f
            }
            card.addView(message)
            card.addView(Button(context).apply {
                text = context.getString(R.string.dc_open_accessibility)
                setOnClickListener {
                    try {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) {
                        // Some head units disable this screen; a computer with adb is the only way left.
                        message.text = context.getString(R.string.dc_accessibility_missing, ControlAccessibilityService.componentName(context))
                        message.setTextIsSelectable(true)
                        visibility = View.GONE
                    }
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(10) })
        }
        col.addView(accessibilityCard, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(16) })

        col.addView(TextView(context).apply {
            text = context.getString(R.string.dc_device_name)
            setTextColor(host.textSecondaryColor())
            textSize = 13f
        })
        val nameRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val nameEdit = EditText(context).apply {
            setText(deviceName(context))
            setTextColor(host.textPrimaryColor())
        }
        nameRow.addView(nameEdit, LinearLayout.LayoutParams(0, -2, 1f))
        nameRow.addView(Button(context).apply {
            text = "Save"
            setOnClickListener {
                val name = nameEdit.text.toString().trim()
                if (name.isNotEmpty()) {
                    // Persisting happens inside DeviceControlService itself (its own UID,
                    // its own storage) — writing it here via a cross-UID package context
                    // is what crashed, since this app's private storage isn't reachable
                    // from DriveDeck's real UID even through a spoofed package Context.
                    context.startService(Intent(context, DeviceControlService::class.java).setAction(DeviceControlService.ACTION_RENAME).putExtra(DeviceControlService.EXTRA_NAME, name))
                }
            }
        })
        col.addView(nameRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })

        render()
        return root
    }

    private fun card(context: Context, host: PluginHost, px: (Int) -> Int) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(16), px(14), px(16), px(14))
        background = GradientDrawable().apply { cornerRadius = 14 * context.resources.displayMetrics.density; setColor(host.surfaceColor()) }
    }

    private fun startServiceIfNeeded(context: Context) {
        val intent = Intent(context, DeviceControlService::class.java)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
    }

    // Two real call sites, not one call with a computed flag: the 3-arg overload with
    // RECEIVER_EXPORTED/NOT_EXPORTED doesn't exist before API 33, so picking it at
    // runtime from a single call site would crash with NoSuchMethodError on this
    // unit's Android 8.1. targetSdk 34 requires one of the two on 33+, so both matter.
    private fun registerStatusReceiver(context: Context) {
        val filter = IntentFilter(DeviceControlService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
    }

    private fun deviceName(context: Context): String =
        DeviceControlService.instance?.deviceName() ?: Build.MODEL ?: "DriveDeck Unit"

    private fun render() {
        val c = ctx ?: return
        val enabled = ControlAccessibilityService.isEnabled(c)
        accessibilityCard?.visibility = if (enabled) View.GONE else View.VISIBLE

        val service = DeviceControlService.instance
        val state = service?.state ?: DeviceControlService.State.LISTENING
        val peer = service?.peerName.orEmpty()
        statusText?.text = c.getString(
            when (state) {
                DeviceControlService.State.LISTENING -> R.string.dc_status_idle
                DeviceControlService.State.AWAITING_APPROVAL -> R.string.dc_status_listening
                DeviceControlService.State.CONTROLLED -> R.string.dc_status_controlled
                DeviceControlService.State.SHOWING -> R.string.dc_status_showing
                DeviceControlService.State.ERROR -> R.string.dc_status_idle
            },
        ).let { if (peer.isNotBlank() && (state == DeviceControlService.State.CONTROLLED || state == DeviceControlService.State.SHOWING)) "$it ($peer)" else it }
        stopBtn?.visibility = if (state == DeviceControlService.State.CONTROLLED || state == DeviceControlService.State.SHOWING || state == DeviceControlService.State.AWAITING_APPROVAL) View.VISIBLE else View.GONE
    }

    override fun onResume() = render()
    override fun onPause() = Unit

    override fun onDestroy() {
        runCatching { ctx?.unregisterReceiver(receiver) }
        ctx = null
        host = null
    }

}
