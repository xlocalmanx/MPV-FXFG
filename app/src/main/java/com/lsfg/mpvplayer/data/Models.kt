package com.lsfg.mpvplayer.data

import java.util.UUID

data class WebDavConnection(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val baseUrl: String = "",
    val username: String = "",
    val encryptedPassword: String = "",
    val anonymous: Boolean = false,
) {
    val hasCredentials: Boolean get() = !anonymous && username.isNotBlank()
}

data class CustomMacro(
    val id: Int = 0,
    val label: String = "",
    val command: String = "",
    val isToggle: Boolean = false,
    val toggleProperty: String? = null,
    val sortOrder: Int = 0,
)

data class LocalRoot(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val treeUri: String = "",
)

data class MediaEntry(
    val name: String,
    val url: String,
    val isDirectory: Boolean,
    val size: Long = 0L,
    val lastModified: String = "",
)

data class SubtitleTrack(
    val id: String,
    val title: String,
    val lang: String = "",
    val external: Boolean = true,
    val url: String = "",
)

data class AudioTrack(
    val id: String,
    val title: String,
    val lang: String = "",
)

data class TrackMemory(
    val sid: String? = null,
    val aid: String? = null,
)

data class FrameGenConfig(
    val enabled: Boolean = false,
    val multiplier: Int = 2,
    val fillDisplay: Boolean = true,
    val halfFlow: Boolean = true,
    val performanceMode: Boolean = false,
    val wideMotion: Boolean = false,
    val gpuTiming: Boolean = false,
    val bypass: Boolean = false,
)

data class HistoryEntry(
    val title: String,
    val url: String,
    val sourceKey: String = "",
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val updatedAt: Long = 0L,
)
