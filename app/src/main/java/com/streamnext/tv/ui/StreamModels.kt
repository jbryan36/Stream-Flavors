package com.streamnext.tv.ui

import com.streamnext.tv.data.StreamBadge

enum class StatusBadgeType {
    LOADING,
    READY,
    ERROR
}

data class StreamSourceItem(
    val id: String,
    val sourceName: String,
    val releaseTitle: String,
    val quality: String,
    val sizeLabel: String,
    val audioLabel: String,
    val languages: String = "",
    val badges: List<StreamBadge> = emptyList(),
    val streamUrl: String
)

data class StreamUiState(
    val badgeType: StatusBadgeType = StatusBadgeType.LOADING,
    val badgeText: String = "Cargando",
    val statusDetail: String = "Preparando fuentes...",
    val sources: List<StreamSourceItem> = emptyList(),
    val selectedSourceId: String? = null,
    val isPlayEnabled: Boolean = false
)
