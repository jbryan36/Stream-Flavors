package com.streamnext.tv.data

import java.util.Locale

enum class BadgeKind { QUALITY, HDR, AUDIO, LANG, DEBRID }

data class StreamBadge(val label: String, val kind: BadgeKind)

object StreamTextParser {

    private val sizeRegex = Regex("""(\d+(?:[.,]\d+)?)\s*(GiB|GB|MiB|MB)""", RegexOption.IGNORE_CASE)
    private val audioCodecs = listOf("DDP", "EAC3", "AC3", "DTS", "AAC", "ATMOS", "TRUEHD", "FLAC", "OPUS")

    private val flagToLang = mapOf(
        "MX" to "LAT", "ES" to "ESP", "US" to "ENG", "GB" to "ENG",
        "BR" to "POR", "PT" to "POR", "JP" to "JPN", "KR" to "KOR",
        "FR" to "FRA", "DE" to "DEU", "IT" to "ITA", "RU" to "RUS"
    )

    private val audioCodecRegexes = audioCodecs.associateWith { Regex("""\b$it\b""") }

    private val badgeRules = listOf(
        Regex("""\b2160p\b|\b4K\b""", RegexOption.IGNORE_CASE) to StreamBadge("4K", BadgeKind.QUALITY),
        Regex("""\b1080p\b""", RegexOption.IGNORE_CASE) to StreamBadge("1080p", BadgeKind.QUALITY),
        Regex("""\b(HDR10\+?|DV|DOLBY VISION)\b""", RegexOption.IGNORE_CASE) to StreamBadge("HDR", BadgeKind.HDR),
        Regex("""\b(DDP|EAC3)\b""", RegexOption.IGNORE_CASE) to StreamBadge("DD+", BadgeKind.AUDIO),
        Regex("""\bAC3\b""", RegexOption.IGNORE_CASE) to StreamBadge("AC3", BadgeKind.AUDIO),
        Regex("""\bDTS\b""", RegexOption.IGNORE_CASE) to StreamBadge("DTS", BadgeKind.AUDIO),
        Regex("""\b(RD\+|AD\+|TB\+|CACHED)\b""", RegexOption.IGNORE_CASE) to StreamBadge("Debrid", BadgeKind.DEBRID)
    )

    fun size(text: String): String {
        val m = sizeRegex.find(text) ?: return ""
        val number = m.groupValues[1].replace(',', '.')
        val unit = m.groupValues[2].uppercase(Locale.ROOT).replace("I", "")
        return "$number $unit"
    }

    fun audioCodec(text: String): String {
        val upper = text.uppercase(Locale.ROOT)
        return audioCodecs.firstOrNull { Regex("""\b$it\b""").containsMatchIn(upper) }.orEmpty()
    }

    fun audio(text: String): String {
        val codec = audioCodec(text)
        val langs = languages(text)
        return listOf(codec, langs).filter { it.isNotBlank() }.joinToString(" · ")
    }

    fun languages(text: String): String {
        val codes = mutableListOf<String>()
        var i = 0
        while (i < text.length - 1) {
            val a = text.codePointAt(i)
            val next = i + Character.charCount(a)
            if (next >= text.length) break
            val b = text.codePointAt(next)
            if (a in 0x1F1E6..0x1F1FF && b in 0x1F1E6..0x1F1FF) {
                val country = "" + ('A' + (a - 0x1F1E6)) + ('A' + (b - 0x1F1E6))
                codes += flagToLang[country] ?: country
                i = next + Character.charCount(b)
            } else {
                i = next
            }
        }
        return codes.distinct().joinToString(" ")
    }

    fun badges(text: String, max: Int = 4): List<StreamBadge> =
        badgeRules.filter { it.first.containsMatchIn(text) }
            .map { it.second }
            .distinctBy { it.kind }
            .take(max)
}
