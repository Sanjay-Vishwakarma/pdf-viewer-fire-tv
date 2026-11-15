package com.ippo561.firetvpdfviewer.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.ippo561.firetvpdfviewer.R
import com.ippo561.firetvpdfviewer.storage.Entry
import com.ippo561.firetvpdfviewer.storage.EntryKind

class FileAdapter(
    private val onClick: (Entry) -> Unit,
    private val onFocused: (Int) -> Unit
) : RecyclerView.Adapter<FileAdapter.Holder>() {

    private var items: List<Entry> = emptyList()

    fun submit(entries: List<Entry>) {
        items = entries
        notifyDataSetChanged()
    }

    fun indexOf(predicate: (Entry) -> Boolean): Int = items.indexOfFirst(predicate)

    fun firstContentIndex(): Int {
        val index = items.indexOfFirst { it.kind != EntryKind.PARENT }
        return if (index >= 0) index else if (items.isNotEmpty()) 0 else -1
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_file, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(items[position])

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        private val icon: ImageView = view.findViewById(R.id.fileIcon)
        private val name: TextView = view.findViewById(R.id.fileName)
        private val meta: TextView = view.findViewById(R.id.fileMeta)
        private val colorFolder = view.context.getColor(R.color.folder_yellow)
        private val colorPdf = view.context.getColor(R.color.pdf_red)
        private val colorMuted = view.context.getColor(R.color.text_secondary)

        init {
            view.onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                FocusScale.onFocusChange(v, hasFocus)
                if (hasFocus) {
                    val position = bindingAdapterPosition
                    if (position != RecyclerView.NO_POSITION) onFocused(position)
                }
            }
            view.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) onClick(items[position])
            }
        }

        fun bind(entry: Entry) {
            name.text = entry.title
            meta.text = entry.meta
            when (entry.kind) {
                EntryKind.PARENT -> {
                    icon.setImageResource(R.drawable.ic_up)
                    icon.imageTintList = android.content.res.ColorStateList.valueOf(colorMuted)
                }
                EntryKind.FOLDER -> {
                    icon.setImageResource(R.drawable.ic_folder)
                    icon.imageTintList = android.content.res.ColorStateList.valueOf(colorFolder)
                }
                EntryKind.PDF -> {
                    icon.setImageResource(R.drawable.ic_pdf)
                    icon.imageTintList = android.content.res.ColorStateList.valueOf(colorPdf)
                }
            }
        }
    }
}
