package com.streamnext.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.streamnext.tv.R
import com.streamnext.tv.data.BadgeKind

class SourceAdapter(
    private val onSourceSelected: (StreamSourceItem) -> Unit
) : RecyclerView.Adapter<SourceAdapter.SourceViewHolder>() {

    private var items: List<StreamSourceItem> = emptyList()
    private var selectedId: String? = null

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

    fun submitList(newItems: List<StreamSourceItem>, activeId: String?) {
        items = newItems
        selectedId = activeId
        notifyDataSetChanged()
    }

    fun getCurrentItems(): List<StreamSourceItem> = items

    inner class SourceViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val container: View = itemView.findViewById(R.id.card_source_container)
        private val sourceName: TextView = itemView.findViewById(R.id.tv_source_name)
        private val releaseTitle: TextView = itemView.findViewById(R.id.tv_release_title)
        private val qualityTag: TextView = itemView.findViewById(R.id.tv_tag_quality)
        private val sizeTag: TextView = itemView.findViewById(R.id.tv_tag_size)
        private val audioTag: TextView = itemView.findViewById(R.id.tv_tag_audio)
        private val badgeRow: LinearLayout = itemView.findViewById(R.id.ll_badges)

        fun bind(item: StreamSourceItem) {
            sourceName.text = item.sourceName
            releaseTitle.text = item.releaseTitle
            qualityTag.text = item.quality
            sizeTag.text = item.sizeLabel
            audioTag.text = listOf(item.audioLabel, item.languages)
                .filter { it.isNotBlank() }
                .joinToString(" · ")

            badgeRow.removeAllViews()
            badgeRow.visibility = if (item.badges.isEmpty()) View.GONE else View.VISIBLE
            item.badges.forEach { badge ->
                val chip = TextView(itemView.context).apply {
                    text = badge.label
                    textSize = 11f
                    setTextColor(0xFFE5E7EB.toInt())
                    setPadding(12, 3, 12, 3)
                    setBackgroundColor(badgeColor(badge.kind))
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = 6 }
                badgeRow.addView(chip, lp)
            }

            container.isSelected = item.id == selectedId
            container.setOnClickListener {
                val previousIndex = items.indexOfFirst { it.id == selectedId }
                val currentIndex = bindingAdapterPosition
                selectedId = item.id

                if (previousIndex != -1 && previousIndex != currentIndex) {
                    notifyItemChanged(previousIndex)
                }
                if (currentIndex != RecyclerView.NO_POSITION) {
                    notifyItemChanged(currentIndex)
                }
                onSourceSelected(item)
            }
        }

        private fun badgeColor(kind: BadgeKind): Int = when (kind) {
            BadgeKind.QUALITY -> 0xFF1F3A5F.toInt()
            BadgeKind.HDR -> 0xFF5B2A86.toInt()
            BadgeKind.AUDIO -> 0xFF1E4D3A.toInt()
            BadgeKind.LANG -> 0xFF4A3B1F.toInt()
            BadgeKind.DEBRID -> 0xFF2A2A2A.toInt()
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
