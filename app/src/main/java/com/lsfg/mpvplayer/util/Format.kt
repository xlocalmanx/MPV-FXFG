package com.lsfg.mpvplayer.util

import com.lsfg.mpvplayer.data.MediaEntry
import com.lsfg.mpvplayer.data.SubtitleTrack
import java.text.Collator
import java.util.Locale

fun formatSize(bytes: Long): String {
    if (bytes <= 0) return ""
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var idx = 0
    while (value >= 1024 && idx < units.size - 1) {
        value /= 1024
        idx++
    }
    return if (idx == 0) "${bytes} ${units[0]}" else String.format(Locale.US, "%.1f %s", value, units[idx])
}

fun formatTime(seconds: Double): String {
    if (seconds.isNaN() || seconds < 0) return "00:00"
    val total = seconds.toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

/**
 * Folder-first, pinyin/alphabetic + natural numeric ordering.
 */
object NaturalNameComparator : Comparator<String> {
    private val collator: Collator = Collator.getInstance(Locale.CHINA)

    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ni = i
                while (ni < a.length && a[ni].isDigit()) ni++
                var nj = j
                while (nj < b.length && b[nj].isDigit()) nj++
                val na = a.substring(i, ni).trimStart('0')
                val nb = b.substring(j, nj).trimStart('0')
                val cmp = when {
                    na.length != nb.length -> na.length - nb.length
                    else -> collator.compare(na, nb)
                }
                if (cmp != 0) return cmp
                i = ni
                j = nj
            } else {
                var ni = i
                while (ni < a.length && !a[ni].isDigit()) ni++
                var nj = j
                while (nj < b.length && !b[nj].isDigit()) nj++
                val cmp = collator.compare(a.substring(i, ni), b.substring(j, nj))
                if (cmp != 0) return cmp
                i = ni
                j = nj
            }
        }
        return (a.length - i) - (b.length - j)
    }
}

private val VIDEO_EXTS = setOf(
    "mp4", "m4v", "mkv", "webm", "avi", "mov", "flv", "f4v", "wmv", "asf",
    "3gp", "3g2", "ts", "m2ts", "mts", "mpg", "mpeg", "mpe", "m2v", "vob",
    "rmvb", "rm", "ogv", "divx", "xvid", "mxf", "wtv", "dvr-ms", "dat",
    "vc1", "h264", "h265", "hevc", "av1", "ivf", "y4m", "mkv3d", "webm",
)
private val STREAM_EXTS = setOf("m3u8", "mpd", "m3u", "pls", "ism")
private val AUDIO_EXTS = setOf(
    "mp3", "mp2", "m4a", "m4b", "m4p", "m4r", "aac", "flac", "wav", "wave",
    "ogg", "oga", "opus", "spx", "wma", "ape", "alac", "mka", "aiff", "aif",
    "aifc", "ac3", "eac3", "dts", "truehd", "thd", "amr", "3ga", "au", "snd",
    "mid", "midi", "mod", "tak", "wv", "tta", "ra", "ram", "dsf", "dff",
    "caf", "w64", "mpc", "mpga", "m3u", "pls",
)
private val SUB_EXTS = setOf("srt", "ass", "ssa", "vtt", "sub")

fun fileExt(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.US)

fun isVideoFile(name: String): Boolean = fileExt(name) in VIDEO_EXTS

fun isAudioFile(name: String): Boolean = fileExt(name) in AUDIO_EXTS

fun isStreamFile(name: String): Boolean = fileExt(name) in STREAM_EXTS

fun isMediaFile(name: String): Boolean =
    fileExt(name) in VIDEO_EXTS || fileExt(name) in AUDIO_EXTS || fileExt(name) in STREAM_EXTS

fun isPlayableMedia(name: String): Boolean = isMediaFile(name)

fun baseName(name: String): String = name.substringBeforeLast('.')

/**
 * Find external subtitles next to the video. Handles language suffixes and
 * the "video.mkv.ass" style naming.
 */
fun findSubtitlesFor(video: MediaEntry, all: List<MediaEntry>): List<SubtitleTrack> {
    val videoBase = baseName(video.name)
    val videoFull = video.name
    return all.asSequence()
        .filter { !it.isDirectory && fileExt(it.name) in SUB_EXTS }
        .filter { sub ->
            val n = sub.name
            val sb = baseName(n)
            n == "$videoBase.${fileExt(n)}" ||
                n == "$videoFull.${fileExt(n)}" ||
                (n.startsWith("$videoBase.") && n.endsWith(".${fileExt(n)}"))
        }
        .mapIndexed { index, sub ->
            val lang = run {
                val sb = baseName(sub.name)
                val remainder = sb.removePrefix(videoBase).trim('.')
                if (remainder.isEmpty()) "" else remainder
            }
            SubtitleTrack(
                id = "ext-$index",
                title = if (lang.isNotEmpty()) "$lang · ${sub.name}" else sub.name,
                lang = lang,
                external = true,
                url = sub.url,
            )
        }
        .toList()
}

private val naturalEntryOrder =
    Comparator<MediaEntry> { a, b -> NaturalNameComparator.compare(a.name, b.name) }
private val naturalEntryOrderDesc = naturalEntryOrder.reversed()

fun sortedEntries(entries: List<MediaEntry>, asc: Boolean): List<MediaEntry> {
    val ordered = if (asc) naturalEntryOrder else naturalEntryOrderDesc
    return entries.sortedWith(
        compareByDescending<MediaEntry> { it.isDirectory }.then(ordered),
    )
}
