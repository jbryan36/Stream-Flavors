package com.streamnext.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.streamnext.tv.R

class SourceAdapter(
    private val onSourceSelected: (StreamSourceItem) -> Unit
) : RecyclerView.Adapter<SourceAdapter.SourceViewHolder>() {

    private var items: List<StreamSourceItem> = emptyList()
    private var selectedId: String? = null

    fun submitList(newItems: List<StreamSourceItem>, activeId: String?) {
        items = newItems
        selectedId = activeId
        notifyDataSetChanged()
    }

    inner class SourceViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val container: View = itemView.findViewById(R.id.card_source_container)
        private val sourceName: TextView = itemView.findViewById(R.id.tv_source_name)
        private val releaseTitle: TextView = itemView.findViewById(R.id.tv_release_title)
        private val qualityTag: TextView = itemView.findViewById(R.id.tv_tag_quality)
        private val sizeTag: TextView = itemView.findViewById(R.id.tv_tag_size)
        private val audioTag: TextView = itemView.findViewById(R.id.tv_tag_audio)

        fun bind(item: StreamSourceItem) {
            sourceName.text = item.sourceName
            releaseTitle.text = item.releaseTitle
            qualityTag.text = item.quality
            sizeTag.text = item.sizeLabel
            audioTag.text = item.audioLabel

            val isSelected = item.id == selectedId
            container.isSelected = isSelected

            container.setOnClickListener {
                selectedId = item.id
                notifyDataSetChanged()
                onSourceSelected(item)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SourceViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_stream_source, parent, false)
        return SourceViewHolder(view)
    }

    override fun onBindViewHolder(holder: SourceViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size
}
