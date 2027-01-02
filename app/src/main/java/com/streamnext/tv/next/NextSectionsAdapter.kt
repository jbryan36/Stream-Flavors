package com.streamnext.tv.next

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.streamnext.tv.R

class NextSectionsAdapter(
    private val onLoadImage: (ImageView, String?) -> Unit,
    private val onSeasonSelected: (Int) -> Unit,
    private val onItemClick: (NextItem) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_SEASONS = 0
        private const val TYPE_CARDS = 1
    }

    private var rows: List<OverlayRow> = emptyList()
    private val railPool = RecyclerView.RecycledViewPool()

    fun submitRows(newRows: List<OverlayRow>) {
        rows = newRows
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is OverlayRow.SeasonChips -> TYPE_SEASONS
        is OverlayRow.Cards -> TYPE_CARDS
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_SEASONS) {
            val view = inflater.inflate(R.layout.item_next_seasons_row, parent, false)
            SeasonsVH(view)
        } else {
            val view = inflater.inflate(R.layout.item_next_section, parent, false)
            CardsVH(view, railPool)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is OverlayRow.SeasonChips -> (holder as SeasonsVH).bind(row, onSeasonSelected)
            is OverlayRow.Cards -> (holder as CardsVH).bind(row, onLoadImage, onItemClick)
        }
    }

    override fun getItemCount(): Int = rows.size

    private class SeasonsVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val title: TextView = itemView.findViewById(R.id.seasonsTitle)
        private val countTag: TextView = itemView.findViewById(R.id.seasonsCountTag)
        private val strip: RecyclerView = itemView.findViewById(R.id.seasonsStrip)

        init {
            strip.layoutManager = LinearLayoutManager(itemView.context, RecyclerView.HORIZONTAL, false)
            strip.itemAnimator = null
        }

        fun bind(row: OverlayRow.SeasonChips, onSeasonSelected: (Int) -> Unit) {
            title.text = row.title
            countTag.text = "${row.seasons.size} Temporadas"
            strip.adapter = ChipsAdapter(row.seasons, row.selectedSeason, onSeasonSelected)
        }
    }

    private class ChipsAdapter(
        private val seasons: List<Int>,
        private val selectedSeason: Int,
        private val onSeasonSelected: (Int) -> Unit
    ) : RecyclerView.Adapter<ChipsAdapter.ChipVH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChipVH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_next_season_chip, parent, false)
            val textView = view as TextView // o view.findViewById<TextView>(R.id.chipText)
            return ChipVH(textView)
        }

        override fun onBindViewHolder(holder: ChipVH, position: Int) {
            val season = seasons[position]
            holder.chip.text = "Temporada $season"
            holder.chip.isSelected = season == selectedSeason
            holder.chip.setOnFocusChangeListener { v, hasFocus ->
                val scale = if (hasFocus) 1.06f else 1.0f
                v.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
            }
            holder.chip.setOnClickListener { onSeasonSelected(season) }
        }

        override fun getItemCount(): Int = seasons.size

        class ChipVH(val chip: TextView) : RecyclerView.ViewHolder(chip)
    }

    private class CardsVH(
        itemView: View,
        pool: RecyclerView.RecycledViewPool
    ) : RecyclerView.ViewHolder(itemView) {
        private val title: TextView = itemView.findViewById(R.id.sectionTitle)
        private val tag: TextView = itemView.findViewById(R.id.sectionTag)
        private val rail: RecyclerView = itemView.findViewById(R.id.cardsRail)

// Dentro de CardsVH en NextSectionsAdapter.kt
init {
    rail.layoutManager = LinearLayoutManager(itemView.context, RecyclerView.HORIZONTAL, false)
    rail.setRecycledViewPool(pool)
    rail.itemAnimator = null
    rail.isFocusable = false
    rail.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
}

        fun bind(
            row: OverlayRow.Cards,
            onLoadImage: (ImageView, String?) -> Unit,
            onItemClick: (NextItem) -> Unit
        ) {
            title.text = row.title
            tag.text = row.tag
            tag.visibility = if (row.tag.isBlank()) View.GONE else View.VISIBLE
            rail.adapter = CardsAdapter(row.items, row.isPosterStyle, onLoadImage, onItemClick)
        }
    }

    private class CardsAdapter(
        private val items: List<NextItem>,
        private val isPosterStyle: Boolean,
        private val onLoadImage: (ImageView, String?) -> Unit,
        private val onItemClick: (NextItem) -> Unit
    ) : RecyclerView.Adapter<CardsAdapter.CardVH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardVH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_next_card, parent, false)
            val dp = parent.context.resources.displayMetrics.density
            val targetW = ((if (isPosterStyle) 140 else 245) * dp).toInt()
            val targetH = ((if (isPosterStyle) 205 else 128) * dp).toInt()
            view.layoutParams = RecyclerView.LayoutParams(targetW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (16 * dp).toInt()
            }
            view.findViewById<View>(R.id.thumbFrame).layoutParams.height = targetH
            return CardVH(view)
        }

        override fun onBindViewHolder(holder: CardVH, position: Int) {
            val item = items[position]
            holder.badge.text = if (item.isCurrent) "▶ ${item.badge}" else item.badge
            holder.title.text = item.title
            holder.sub.text = item.subtitle.orEmpty()
            holder.sub.visibility = if (item.subtitle.isNullOrBlank()) View.GONE else View.VISIBLE

            val pct = item.progressPercent ?: 0
            holder.progress.visibility = if (pct in 1..99) View.VISIBLE else View.GONE
            holder.progress.progress = pct

            onLoadImage(holder.image, item.thumbnailUrl)

            // Dentro de CardsAdapter.onBindViewHolder en NextSectionsAdapter.kt:
holder.itemView.setOnFocusChangeListener { v, hasFocus ->
    val scale = if (hasFocus) 1.05f else 1.0f
    v.animate().scaleX(scale).scaleY(scale).setDuration(130).start()

    if (hasFocus) {
        // Desplaza suavemente la fila activa hacia la parte superior del contenedor
        val rowView = v.parent?.parent as? View ?: return@setOnFocusChangeListener
        val viewport = rowView.parent as? RecyclerView ?: return@setOnFocusChangeListener
        val targetOffset = rowView.top - (16 * v.resources.displayMetrics.density).toInt()
        viewport.smoothScrollBy(0, targetOffset)
    }
}

            holder.itemView.setOnClickListener { onItemClick(item) }
        }

        override fun getItemCount(): Int = items.size

        class CardVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val image: ImageView = itemView.findViewById(R.id.cardImage)
            val badge: TextView = itemView.findViewById(R.id.thumbBadge)
            val progress: ProgressBar = itemView.findViewById(R.id.thumbProgress)
            val title: TextView = itemView.findViewById(R.id.cardTitle)
            val sub: TextView = itemView.findViewById(R.id.cardSub)
        }
    }
}
