package com.drivedeck.launcher.music

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.drivedeck.launcher.R
import com.drivedeck.launcher.ui.Fonts

/** Plain text list (no artwork in the list, by design). */
class TrackAdapter(
    private val onClick: (Long) -> Unit,
) : RecyclerView.Adapter<TrackAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.track_title)
        val artist: TextView = view.findViewById(R.id.track_artist)
        var id = -1L
    }

    private var tracks: List<Track> = emptyList()
    private var currentId = Long.MIN_VALUE
    private var accent = 0
    private var primary = 0

    init {
        setHasStableIds(true)
    }

    @SuppressLint("NotifyDataSetChanged") // whole library replaced at once
    fun submit(list: List<Track>) {
        if (list === tracks) return
        tracks = list
        notifyDataSetChanged()
    }

    fun setCurrent(id: Long) {
        if (id == currentId) return
        val old = indexOf(currentId)
        currentId = id
        if (old >= 0) notifyItemChanged(old)
        val now = indexOf(id)
        if (now >= 0) notifyItemChanged(now)
    }

    fun setAccent(color: Int) {
        if (color == accent) return
        accent = color
        val i = indexOf(currentId)
        if (i >= 0) notifyItemChanged(i)
    }

    fun indexOf(id: Long): Int = tracks.indexOfFirst { it.id == id }

    override fun getItemCount() = tracks.size

    override fun getItemId(position: Int) = tracks[position].id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_track, parent, false)
        Fonts.applyTo(v)
        if (primary == 0) primary = ContextCompat.getColor(parent.context, R.color.text_primary)
        val holder = Holder(v)
        v.setOnClickListener { if (holder.id >= 0) onClick(holder.id) }
        return holder
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val t = tracks[position]
        holder.id = t.id
        holder.title.text = t.title
        holder.artist.text = t.artist
        holder.title.setTextColor(if (t.id == currentId && accent != 0) accent else primary)
    }
}
