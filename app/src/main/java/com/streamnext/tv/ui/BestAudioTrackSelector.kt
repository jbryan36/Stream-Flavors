package com.streamnext.tv.ui

import android.content.Context
import android.util.Pair
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min

@OptIn(UnstableApi::class)
class BestAudioTrackSelector(context: Context) : DefaultTrackSelector(context) {

    override fun selectAudioTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        rendererMixedMimeTypeAdaptationSupports: IntArray,
        params: Parameters
    ): Pair<ExoTrackSelection.Definition, Int>? {
        val selection = super.selectAudioTrack(
            mappedTrackInfo,
            rendererFormatSupports,
            rendererMixedMimeTypeAdaptationSupports,
            params
        )

        val formats = mutableListOf<Format>()
        val positions = mutableListOf<IntArray>()

        for (renderer in 0 until mappedTrackInfo.rendererCount) {
            if (mappedTrackInfo.getRendererType(renderer) != C.TRACK_TYPE_AUDIO) continue
            val groups: TrackGroupArray = mappedTrackInfo.getTrackGroups(renderer)
            for (group in 0 until groups.length) {
                for (track in 0 until groups[group].length) {
                    if (isSupported(rendererFormatSupports[renderer][group][track], false)) {
                        formats.add(groups[group].getFormat(track))
                        positions.add(intArrayOf(renderer, group, track))
                    }
                }
            }
        }

        val best = bestIndex(formats, params.preferredAudioLanguages)
        if (best == C.INDEX_UNSET) return selection

        val position = positions[best]
        val group: TrackGroup = mappedTrackInfo.getTrackGroups(position[0])[position[1]]
        if (selection != null && selection.first.group == group && selection.first.tracks.size == 1 && selection.first.tracks[0] == position[2]) {
            return selection
        }
        return Pair.create(ExoTrackSelection.Definition(group, position[2]), position[0])
    }

    companion object {
        private val EXCLUDED_LABEL = Pattern.compile("comment|descri|narrat|visually impaired", Pattern.CASE_INSENSITIVE)
        private val AUDIO_DESCRIPTION_LABEL = Pattern.compile("\\bAD\\b")
        private val detectedObjectAudio = ConcurrentHashMap.newKeySet<String>()

        private fun normalizeLang(lang: String?): String? {
            if (lang.isNullOrBlank() || lang.equals("und", ignoreCase = true)) return null
            return Util.normalizeLanguageCode(lang)
        }

        private fun trackKey(format: Format): String =
            "${format.id}|${format.sampleMimeType}|${format.language}|${format.channelCount}"

        fun markObjectAudio(format: Format) {
            detectedObjectAudio.add(trackKey(format))
        }

        fun clearDetectedObjectAudio() {
            detectedObjectAudio.clear()
        }

        fun isObjectAudio(format: Format): Boolean {
            val label = format.label?.lowercase(Locale.ROOT) ?: ""
            return MimeTypes.AUDIO_E_AC3_JOC == format.sampleMimeType ||
                    label.contains("atmos") ||
                    label.contains("dts:x") ||
                    label.contains("dts-x") ||
                    detectedObjectAudio.contains(trackKey(format))
        }

        fun excludedRole(format: Format): String? {
            val label = format.label ?: ""
            if ((format.roleFlags and C.ROLE_FLAG_COMMENTARY) != 0 || label.lowercase(Locale.ROOT).contains("comment")) {
                return "Comentarios"
            }
            if ((format.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO) != 0 ||
                EXCLUDED_LABEL.matcher(label).find() ||
                AUDIO_DESCRIPTION_LABEL.matcher(label).find()
            ) {
                return "Audiodescripción"
            }
            return null
        }

        fun isExcluded(format: Format): Boolean = excludedRole(format) != null

        private fun codecRank(format: Format): Int {
            val mime = format.sampleMimeType ?: ""
            val label = format.label?.lowercase(Locale.ROOT) ?: ""
            return when (mime) {
                MimeTypes.AUDIO_TRUEHD -> 5
                MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_RAW -> 4
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> 3
                MimeTypes.AUDIO_DTS -> if (label.contains("dts-hd") || label.contains("dts-ma")) 4 else 2
                MimeTypes.AUDIO_AC3 -> 2
                else -> 1
            }
        }

        fun qualityScore(format: Format): Int {
            val channels = min(max(format.channelCount, 0), 99)
            return (if (isObjectAudio(format)) 100_000 else 0) + codecRank(format) * 1_000 + channels * 10
        }

        private fun score(format: Format): Int {
            val isDefault = if ((format.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0) 1 else 0
            return qualityScore(format) + isDefault
        }

        fun sameLanguage(a: Format, b: Format): Boolean {
            val langA = normalizeLang(a.language)
            val langB = normalizeLang(b.language)
            if (langA == null || langB == null) return langA == null && langB == null
            return langA.substringBefore("-") == langB.substringBefore("-")
        }

        private fun isLanguageAllowed(format: Format, preferredLanguages: List<String>): Boolean {
            val fmtLang = normalizeLang(format.language)
            if (preferredLanguages.isEmpty() || fmtLang == null) return true
            return preferredLanguages.any { pref ->
                val normPref = normalizeLang(pref)
                normPref != null && fmtLang.substringBefore("-") == normPref.substringBefore("-")
            }
        }

        private fun bestIndex(formats: List<Format>, preferredLanguages: List<String>): Int {
            val defaultTrack = formats.firstOrNull { !isExcluded(it) && (it.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0 }
            for (pass in 0..2) {
                var best = C.INDEX_UNSET
                var bestScore = Int.MIN_VALUE
                for (i in formats.indices) {
                    val format = formats[i]
                    if (isExcluded(format) ||
                        (pass == 0 && !isLanguageAllowed(format, preferredLanguages)) ||
                        (pass == 1 && (defaultTrack == null || !sameLanguage(format, defaultTrack)))
                    ) {
                        continue
                    }
                    val s = score(format)
                    if (s > bestScore) {
                        best = i
                        bestScore = s
                    }
                }
                if (best != C.INDEX_UNSET) return best
            }
            return C.INDEX_UNSET
        }

        fun isBestOfSeveral(tracks: Tracks, format: Format): Boolean {
            if (isExcluded(format)) return false
            val playable = mutableListOf<Format>()
            for (group in tracks.groups) {
                if (group.type == C.TRACK_TYPE_AUDIO) {
                    for (i in 0 until group.length) {
                        if (group.isTrackSupported(i)) playable.add(group.getTrackFormat(i))
                    }
                }
            }
            val bestInLang = playable.filter { !isExcluded(it) && sameLanguage(it, format) }
                .maxByOrNull { qualityScore(it) } ?: return false
            if (bestInLang != format) return false
            return playable.any { it != format && sameLanguage(it, format) && qualityScore(it) < qualityScore(format) }
        }

        fun languageName(format: Format): String {
            val lang = normalizeLang(format.language) ?: return "Desconocido"
            val display = Locale.forLanguageTag(lang).getDisplayLanguage(Locale("es"))
            return display.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale("es")) else it.toString() }
        }

        fun describeCodec(format: Format): String {
            val mime = format.sampleMimeType ?: ""
            val label = format.label?.lowercase(Locale.ROOT) ?: ""
            var codec = when (mime) {
                MimeTypes.AUDIO_TRUEHD -> "TrueHD"
                MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
                MimeTypes.AUDIO_DTS -> if (codecRank(format) == 4) "DTS-HD MA" else "DTS"
                MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "DD+"
                MimeTypes.AUDIO_AC3 -> "DD"
                MimeTypes.AUDIO_AAC -> "AAC"
                MimeTypes.AUDIO_OPUS -> "Opus"
                MimeTypes.AUDIO_FLAC -> "FLAC"
                MimeTypes.AUDIO_RAW -> "PCM"
                else -> mime.removePrefix("audio/").uppercase(Locale.ROOT)
            }
            if (isObjectAudio(format)) {
                codec += if (label.contains("dts:x") || label.contains("dts-x")) " (DTS:X)" else " Atmos"
            }
            val ch = when (format.channelCount) {
                Format.NO_VALUE -> ""
                1 -> " 1.0"
                2 -> " 2.0"
                6 -> " 5.1"
                8 -> " 7.1"
                else -> " ${format.channelCount}ch"
            }
            return codec + ch
        }
    }
}
