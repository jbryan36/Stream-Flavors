package com.streamnext.tv.next

data class NextItem(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val badge: String = "",
    val thumbnailUrl: String? = null,
    val progressPercent: Int? = null,
    val isCurrent: Boolean = false,
    val payload: Any? = null
)

data class NextSection(
    val title: String,
    val isPosterStyle: Boolean = false,
    val items: List<NextItem>
)

sealed interface OverlayRow {
    data class SeasonChips(
        val title: String,
        val seasons: List<Int>,
        val selectedSeason: Int
    ) : OverlayRow

    data class Cards(
        val title: String,
        val tag: String = "",
        val isPosterStyle: Boolean = false,
        val items: List<NextItem>
    ) : OverlayRow
}
