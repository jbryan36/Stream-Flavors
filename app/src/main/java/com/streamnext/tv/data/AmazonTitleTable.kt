package com.streamnext.tv.data

object AmazonTitleTable {
    private val ASIN_REGEX = Regex("/detail/([A-Z0-9]{10})")

    // ASIN de Amazon -> título para buscar en TMDB (en inglés o el original)
    private val TITLES = mapOf(
        "B0DSPK9WP8" to "Dragon Ball Super",
        "B0GWM5DTXR" to "Naruto",
        "B0DW8V3Z7R" to "My Hero Academia: World Heroes' Mission",
        "B09HZ1H129" to "Resident Evil: Welcome to Raccoon City"
        // "ASIN_5" to "Título 5"
    )

    fun asinOf(input: String): String? = ASIN_REGEX.find(input)?.groupValues?.get(1)

    fun titleFor(input: String): String? = asinOf(input)?.let { TITLES[it] }
}
