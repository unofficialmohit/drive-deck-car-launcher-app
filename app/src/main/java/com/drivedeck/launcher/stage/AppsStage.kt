package com.drivedeck.launcher.stage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.drivedeck.launcher.R
import com.drivedeck.launcher.apps.AppEntry
import com.drivedeck.launcher.apps.AppLauncher
import com.drivedeck.launcher.apps.AppList
import com.drivedeck.launcher.apps.AppsAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Apps drawer: grid of launchable apps. Tap opens, long-press opens the
 * system "App info" page. Reloads when apps are installed or removed.
 */
class AppsStage(
    parentScope: CoroutineScope,
    private var accent: Int,
) : Stage(StageId.APPS) {

    /** Child scope: cancelled with the screen, so no icon job outlives it. */
    private val stageJob = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + stageJob)

    private var grid: RecyclerView? = null
    private var loader: View? = null
    private var spinner: ProgressBar? = null
    private var hint: TextView? = null
    private var adapter: AppsAdapter? = null
    private var loadJob: Job? = null
    private var receiverRegistered = false

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = reload()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun createView(inflater: LayoutInflater, parent: ViewGroup): View {
        val v = inflater.inflate(R.layout.stage_apps, parent, false)
        hint = v.findViewById(R.id.apps_hint)
        loader = v.findViewById(R.id.apps_loader)
        spinner = v.findViewById<ProgressBar>(R.id.apps_spinner).apply {
            indeterminateTintList = ColorStateList.valueOf(accent)
        }
        // One icon decode at a time: large adaptive icons are decoded at full size
        // before being shrunk to 48dp, so parallel decodes caused memory spikes.
        val io = Dispatchers.IO.limitedParallelism(1)
        val a = AppsAdapter(scope, io, ::open, ::showInfo)
        adapter = a
        val cellWidth = v.resources.getDimensionPixelSize(R.dimen.app_cell_width)
        grid = v.findViewById<RecyclerView>(R.id.apps_grid).apply {
            layoutManager = GridLayoutManager(v.context, 4)
            adapter = a
            itemAnimator = null
            setHasFixedSize(true)
            // Column count follows the available width (1024×600 … 1920×720).
            addOnLayoutChangeListener { view, l, _, r, _, ol, _, or, _ ->
                if (r - l != or - ol) {
                    val rv = view as RecyclerView
                    val span = ((r - l - rv.paddingLeft - rv.paddingRight) / cellWidth).coerceAtLeast(3)
                    (rv.layoutManager as GridLayoutManager).spanCount = span
                }
            }
        }
        return v
    }

    override fun onVisible() {
        if (!receiverRegistered) {
            val ctx = grid?.context ?: return
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
            ContextCompat.registerReceiver(ctx, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED) // system broadcasts still arrive
            receiverRegistered = true
        }
        reload()
    }

    override fun onHidden() {
        if (receiverRegistered) {
            try {
                grid?.context?.unregisterReceiver(packageReceiver)
            } catch (e: IllegalArgumentException) {
                // already gone
            }
            receiverRegistered = false
        }
    }

    override fun onDestroyView() {
        stageJob.cancel()
        loadJob?.cancel()
        grid?.adapter = null
        grid = null
        loader = null
        spinner = null
        hint = null
        adapter = null
    }

    fun onAccent(color: Int) {
        accent = color
        spinner?.indeterminateTintList = ColorStateList.valueOf(color)
    }

    private fun reload() {
        val ctx = grid?.context?.applicationContext ?: return
        loadJob?.cancel()
        if ((adapter?.itemCount ?: 0) == 0) loader?.visibility = View.VISIBLE
        loadJob = scope.launch {
            val apps = withContext(Dispatchers.IO) { AppList.load(ctx) }
            adapter?.submit(apps)
            loader?.visibility = View.GONE
            hint?.text = ctx.resources.getQuantityString(R.plurals.apps_count, apps.size, apps.size)
        }
    }

    private fun open(app: AppEntry) {
        val ctx = grid?.context ?: return
        if (!AppLauncher.open(ctx, app)) reload() // removed or disabled meanwhile
    }

    private fun showInfo(app: AppEntry) {
        grid?.context?.let { AppLauncher.showInfo(it, app) }
    }
}
