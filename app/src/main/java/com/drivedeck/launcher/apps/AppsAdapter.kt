package com.drivedeck.launcher.apps

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.drivedeck.launcher.R
import com.drivedeck.launcher.ui.Fonts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Icon grid. Icons come from [IconCache]; misses are loaded on [io] and set if the cell still shows that app. */
class AppsAdapter(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val onOpen: (AppEntry) -> Unit,
    private val onInfo: (AppEntry) -> Unit,
) : RecyclerView.Adapter<AppsAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = view.findViewById(R.id.app_icon)
        val label: TextView = view.findViewById(R.id.app_label)
        var app: AppEntry? = null
        var job: Job? = null
    }

    private var apps: List<AppEntry> = emptyList()

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<AppEntry>) {
        apps = list
        notifyDataSetChanged()
    }

    override fun getItemCount() = apps.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        Fonts.applyTo(v)
        val h = Holder(v)
        v.setOnClickListener { h.app?.let(onOpen) }
        v.setOnLongClickListener { h.app?.let(onInfo); h.app != null }
        return h
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val app = apps[position]
        holder.app = app
        holder.label.text = app.label
        holder.itemView.contentDescription = app.label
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
