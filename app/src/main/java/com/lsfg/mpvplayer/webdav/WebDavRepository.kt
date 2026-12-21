package com.lsfg.mpvplayer.webdav

import com.lsfg.mpvplayer.data.MediaEntry
import com.lsfg.mpvplayer.data.WebDavConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object WebDavRepository {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun list(conn: WebDavConnection, password: String, url: String): List<MediaEntry> =
        withContext(Dispatchers.IO) {
            WebDavClient(conn, password, http).list(url)
        }

    suspend fun test(conn: WebDavConnection, password: String): String =
        withContext(Dispatchers.IO) {
            val entries = WebDavClient(conn, password, http).list(conn.baseUrl)
            "OK · ${entries.size} 项"
        }
}
