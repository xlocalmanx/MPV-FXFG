package com.lsfg.mpvplayer.ui

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import com.lsfg.mpvplayer.data.SubtitleTrack
import com.lsfg.mpvplayer.player.PlayerRequest

/**
 * Saves the minimal playback request across process death. Headers are rebuilt
 * from the source key on restore; subtitle metadata is saved inline.
 */
val PlayerRequestSaver: Saver<PlayerRequest?, Any> = listSaver(
    save = { req ->
        if (req == null) {
            emptyList<Any>()
        } else {
            val out = mutableListOf<Any>(
                req.title,
                req.url,
                req.sourceKey,
                req.startPosition.toString(),
                req.subtitles.size.toString(),
            )
            req.subtitles.forEach { sub ->
                out += sub.id
                out += sub.title
                out += sub.lang
                out += sub.external.toString()
                out += sub.url
            }
            out
        }
    },
    restore = { list ->
        if (list.size < 4) {
            null
        } else {
            val count = list.getOrNull(4)?.toString()?.toIntOrNull() ?: 0
            val subs = mutableListOf<SubtitleTrack>()
            var index = 5
            repeat(count) {
                if (index + 4 < list.size) {
                    subs += SubtitleTrack(
                        id = list[index].toString(),
                        title = list[index + 1].toString(),
                        lang = list[index + 2].toString(),
                        external = list[index + 3].toString().toBooleanStrictOrNull() ?: true,
                        url = list[index + 4].toString(),
                    )
                }
                index += 5
            }
            PlayerRequest(
                title = list[0].toString(),
                url = list[1].toString(),
                headers = emptyMap(),
                subtitles = subs,
                sourceKey = list[2].toString(),
                startPosition = list[3].toString().toDoubleOrNull() ?: 0.0,
            )
        }
    },
)
