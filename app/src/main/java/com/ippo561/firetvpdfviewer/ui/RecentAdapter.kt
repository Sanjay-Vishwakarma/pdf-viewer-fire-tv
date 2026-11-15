package com.ippo561.firetvpdfviewer.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.ippo561.firetvpdfviewer.R
import com.ippo561.firetvpdfviewer.storage.RecentPdf
import com.ippo561.firetvpdfviewer.storage.StorageScanner
import kotlin.math.roundToInt

class RecentAdapter(private val onClick: (RecentPdf) -> Unit) : RecyclerView.Adapter<RecentAdapter.Holder>() {

    private var items: List<RecentPdf> = emptyList()

    fun submit(recents: List<RecentPdf>) {
        if (recents == items) return
        items = recents
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_recent, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        private val folder: TextView = view.findViewById(R.id.recentFolder)
        private val name: TextView = view.findViewById(R.id.recentName)
        private val progressText: TextView = view.findViewById(R.id.recentProgressText)
        private val progress: ProgressBar = view.findViewById(R.id.recentProgress)

        init {
            view.onFocusChangeListener = FocusScale
            view.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onClick(items[position])
            }
        }

        fun bind(recent: RecentPdf) {
            name.text = recent.name
            folder.text = recent.file.parentFile?.let { StorageScanner.displayPath(it) } ?: ""
            val fraction = recent.progress
            if (fraction != null) {
                val percent = (fraction * 100).roundToInt()
                progressText.text = "Page ${recent.page + 1} of ${recent.pageCount}  ·  $percent%"
                progress.progress = (fraction * progress.max).roundToInt()
                progress.visibility = View.VISIBLE
            } else {
                progressText.text = "Page ${recent.page + 1}"
                progress.visibility = View.INVISIBLE
            }
        }
    }
}
