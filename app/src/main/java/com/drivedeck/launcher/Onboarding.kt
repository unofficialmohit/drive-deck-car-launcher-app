package com.drivedeck.launcher

import com.drivedeck.launcher.ui.Palette
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.view.ViewStub
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.drivedeck.launcher.ui.Fonts
import com.drivedeck.launcher.ui.Motion

/**
 * One calm permission screen. Asks for everything in a single system
 * request; whatever the user declines, the app keeps working with less.
 * Owned by MainActivity and dropped with it.
 */
class Onboarding(
    private val activity: Activity,
    private val stub: ViewStub,
    private val onFinished: () -> Unit,
) {
    private var view: View? = null

    val isShowing: Boolean get() = view?.visibility == View.VISIBLE

    fun show() {
        val root = view ?: stub.inflate().also {
            Fonts.applyTo(it)
            view = it
        }
        bindRows(root)
        root.findViewById<View>(R.id.onb_allow).setOnClickListener { request() }
        root.findViewById<View>(R.id.onb_skip).setOnClickListener { finish() }
        root.visibility = View.VISIBLE
        root.alpha = 0f
        root.animate().alpha(1f).setDuration(Motion.MEDIUM).setInterpolator(Motion.easeOut).start()
    }

    private fun request() {
        val missing = missingPermissions(activity)
        if (missing.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            finish()
            return
        }
        activity.requestPermissions(missing.toTypedArray(), REQUEST_CODE)
    }

    /** Call from Activity.onRequestPermissionsResult. */
    fun onPermissionResult() = finish()

    fun finish() {
        prefs(activity).edit().putBoolean(KEY_DONE, true).apply()
        val root = view ?: return onFinished()
        root.animate().alpha(0f).setDuration(Motion.SHORT).setInterpolator(Motion.easeOut)
            .withEndAction {
                root.visibility = View.GONE
                (root.parent as? android.view.ViewGroup)?.removeView(root)
                view = null
            }
            .start()
        onFinished()
    }

    private fun bindRows(root: View) {
        bindRow(
            root.findViewById(R.id.onb_row_location), R.drawable.ic_location,
            R.string.onb_location, R.string.onb_location_body, hasLocation(activity),
        )
        bindRow(
            root.findViewById(R.id.onb_row_music), R.drawable.ic_music,
            R.string.onb_music, R.string.onb_music_body, granted(activity, musicPermission()),
        )
        val notifyRow = root.findViewById<View>(R.id.onb_row_notify)
        if (Build.VERSION.SDK_INT >= 33) {
            bindRow(
                notifyRow, R.drawable.ic_bell, R.string.onb_notify, R.string.onb_notify_body,
                granted(activity, Manifest.permission.POST_NOTIFICATIONS),
            )
        } else {
            notifyRow.visibility = View.GONE
        }
    }

    private fun bindRow(row: View, icon: Int, title: Int, body: Int, isGranted: Boolean) {
        row.findViewById<ImageView>(R.id.row_icon).setImageResource(icon)
        row.findViewById<TextView>(R.id.row_title).setText(title)
        row.findViewById<TextView>(R.id.row_body).setText(body)
        val state = row.findViewById<TextView>(R.id.row_state)
        state.text = if (isGranted) activity.getString(R.string.onb_granted) else ""
        state.setTextColor(Palette.color(R.color.speed_jade))
    }

    companion object {
        const val REQUEST_CODE = 41
        private const val PREFS = "drivedeck"
        private const val KEY_DONE = "onboarding_done"

        private fun prefs(context: Context) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        private fun musicPermission(): String =
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE

        private fun granted(context: Context, permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

        fun hasLocation(context: Context) =
            granted(context, Manifest.permission.ACCESS_FINE_LOCATION)

        fun missingPermissions(context: Context): List<String> {
            val wanted = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                musicPermission(),
            )
            if (Build.VERSION.SDK_INT >= 31) wanted += Manifest.permission.BLUETOOTH_CONNECT
            if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
            return wanted.filterNot { granted(context, it) }
        }

        /** First launch, or never finished, and something is still missing. */
        fun shouldShow(context: Context): Boolean =
            !prefs(context).getBoolean(KEY_DONE, false) && missingPermissions(context).isNotEmpty()
    }
}
