package com.streamnext.tv.data

data class AddonStream(
    val id: String,
    val title: String,
    val quality: String = "HD",
    val url: String,
    val sizeLabel: String = "",
    val audioLabel: String = "",
    val languages: String = "",
    val badges: String = "",
    val headers: Map<String, String> = emptyMap()
)
