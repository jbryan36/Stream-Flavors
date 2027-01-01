package com.streamnext.tv.next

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
