package com.drivedeck.launcher.stage

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.drivedeck.launcher.R
import com.drivedeck.launcher.apps.AppEntry
import com.drivedeck.launcher.apps.AppList
import com.drivedeck.launcher.apps.IconCache
import com.drivedeck.launcher.settings.Settings
import com.drivedeck.launcher.settings.SettingsRepository
import com.drivedeck.launcher.ui.Fonts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Favourite apps: pick up to 6 apps for the Home screen.
 * Tap toggles; the numbered badge is the order on Home. Saved immediately.
 */
class FavouritesStage(
    parentScope: CoroutineScope,
    private val repo: SettingsRepository,
    private var accent: Int,
) : Stage(StageId.FAVOURITES) {

    private val stageJob = SupervisorJob(parentScope.coroutineContext[Job])
    private val scope = CoroutineScope(parentScope.coroutineContext + stageJob)

    private var grid: RecyclerView? = null
    private var count: TextView? = null
    private var hint: TextView? = null
    private var adapter: PickAdapter? = null
    private var colorHint = 0
    private var colorWarn = 0

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun createView(inflater: LayoutInflater, parent: ViewGroup): View {
        val v = inflater.inflate(R.layout.stage_favourites, parent, false)
        count = v.findViewById(R.id.fav_count)
        hint = v.findViewById(R.id.fav_hint)
        colorHint = ContextCompat.getColor(v.context, R.color.text_muted)
        colorWarn = ContextCompat.getColor(v.context, R.color.speed_signal)
        val a = PickAdapter(scope, Dispatchers.IO.limitedParallelism(1), ::toggle)
        adapter = a
        val cellWidth = v.resources.getDimensionPixelSize(R.dimen.app_cell_width)
        grid = v.findViewById<RecyclerView>(R.id.fav_grid).apply {
            layoutManager = GridLayoutManager(v.context, 4)
            adapter = a
            itemAnimator = null
            setHasFixedSize(true)
            addOnLayoutChangeListener { view, l, _, r, _, ol, _, or, _ ->
                if (r - l != or - ol) {
                    val rv = view as RecyclerView
                    val span = ((r - l - rv.paddingLeft - rv.paddingRight) / cellWidth).coerceAtLeast(3)
                    (rv.layoutManager as GridLayoutManager).spanCount = span
                }
            }
        }
        a.accent = accent
        a.selected = repo.current.favouriteApps
        renderCount()
        val app = v.context.applicationContext
        scope.launch {
            val apps = withContext(Dispatchers.IO) { AppList.load(app) }
            adapter?.submit(apps)
        }
        return v
    }

    override fun onDestroyView() {
        stageJob.cancel()
        grid?.adapter = null
        grid = null
        count = null
        hint = null
        adapter = null
    }

    fun onAccent(color: Int) {
        accent = color
        adapter?.accent = color
    }

    private fun toggle(app: AppEntry) {
        val current = repo.current.favouriteApps
        val next = when {
            app.key in current -> current - app.key
            current.size >= Settings.MAX_FAVOURITES -> {
                hint?.setText(R.string.fav_full)
                hint?.setTextColor(colorWarn)
                return
            }
            else -> current + app.key
        }
        repo.update { it.copy(favouriteApps = next) }
        hint?.setText(R.string.fav_hint)
        hint?.setTextColor(colorHint)
        adapter?.selected = repo.current.favouriteApps
        renderCount()
    }

    private fun renderCount() {
        val n = repo.current.favouriteApps.size
        count?.text = count?.context?.getString(R.string.fav_count, n, Settings.MAX_FAVOURITES)
    }

    // ------------------------------------------------------------------ adapter

    private class PickAdapter(
        private val scope: CoroutineScope,
        private val io: kotlinx.coroutines.CoroutineDispatcher,
        private val onTap: (AppEntry) -> Unit,
    ) : RecyclerView.Adapter<PickAdapter.Holder>() {

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.app_icon)
            val label: TextView = view.findViewById(R.id.app_label)
            val badge: TextView = view.findViewById(R.id.pick_badge)
            var app: AppEntry? = null
            var job: Job? = null
        }

        private var apps: List<AppEntry> = emptyList()

        var selected: List<String> = emptyList()
            @SuppressLint("NotifyDataSetChanged")
            set(value) {
                field = value
                notifyDataSetChanged()
            }

        var accent: Int = 0
            @SuppressLint("NotifyDataSetChanged")
            set(value) {
                if (field == value) return
                field = value
                notifyDataSetChanged()
            }

        @SuppressLint("NotifyDataSetChanged")
        fun submit(list: List<AppEntry>) {
            apps = list
            notifyDataSetChanged()
        }

        override fun getItemCount() = apps.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app_pick, parent, false)
            Fonts.applyTo(v)
            val h = Holder(v)
            v.setOnClickListener { h.app?.let(onTap) }
            return h
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val app = apps[position]
            holder.app = app
            holder.label.text = app.label
            val order = selected.indexOf(app.key)
            if (order >= 0) {
                holder.badge.visibility = View.VISIBLE
                holder.badge.text = (order + 1).toString()
                holder.badge.backgroundTintList = ColorStateList.valueOf(accent)
                holder.itemView.contentDescription = "${app.label}, favourite ${order + 1}"
            } else {
                holder.badge.visibility = View.GONE
                holder.itemView.contentDescription = app.label
            }
            holder.itemView.alpha = if (order >= 0 || selected.size < Settings.MAX_FAVOURITES) 1f else 0.45f
            holder.job?.cancel()
            val cached = IconCache.get(app.key)
            if (cached != null) {
                holder.icon.setImageBitmap(cached)
                return
            }
            holder.icon.setImageDrawable(null)
            val ctx = holder.itemView.context.applicationContext
            holder.job = scope.launch {
                val bmp = withContext(io) { IconCache.load(ctx, app) }
                if (holder.app === app && bmp != null) holder.icon.setImageBitmap(bmp)
            }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.job?.cancel()
            holder.job = null
            holder.icon.setImageDrawable(null)
        }
    }
}
