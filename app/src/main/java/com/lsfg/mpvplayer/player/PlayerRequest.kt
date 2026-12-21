package com.lsfg.mpvplayer.player

import com.lsfg.mpvplayer.data.SubtitleTrack

data class PlayerRequest(
    val title: String,
    val url: String,
    val headers: Map<String, String>,
    val subtitles: List<SubtitleTrack>,
    val sourceKey: String = "",
    val startPosition: Double = 0.0,
)
