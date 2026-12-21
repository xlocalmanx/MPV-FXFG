package com.lsfg.mpvplayer.webdav

import android.util.Xml
import com.lsfg.mpvplayer.data.MediaEntry
import com.lsfg.mpvplayer.data.WebDavConnection
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import java.io.IOException

class WebDavException(val code: Int, message: String) : IOException(message)

/** Minimal, UTF-8-safe WebDAV PROPFIND client built on OkHttp. */
class WebDavClient(
    private val conn: WebDavConnection,
    password: String,
    private val http: OkHttpClient,
) {
    private val authHeader: String? =
        if (!conn.anonymous && conn.username.isNotBlank()) {
            Credentials.basic(conn.username, password, Charsets.UTF_8)
        } else null

    fun list(url: String): List<MediaEntry> {
        val reqUrl = normalize(url)
        val body = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:">
              <d:prop>
                <d:displayname/>
                <d:resourcetype/>
                <d:getcontentlength/>
                <d:getlastmodified/>
                <d:getcontenttype/>
              </d:prop>
            </d:propfind>
        """.trimIndent()

        val request = Request.Builder()
            .url(reqUrl)
            .method("PROPFIND", body.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .header("Depth", "1")
            .header("Accept", "application/xml, text/xml, */*")
            .apply { authHeader?.let { header("Authorization", it) } }
            .build()

        http.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw WebDavException(resp.code, "WebDAV ${resp.code} ${resp.message}")
            }
            val stream = resp.body?.byteStream() ?: throw IOException("empty response")
            val entries = parse(stream, reqUrl)
            val reqPath = reqUrl.toHttpUrlOrNull()?.encodedPath?.trimEnd('/')
            return entries.filter { e ->
                val p = e.url.toHttpUrlOrNull()?.encodedPath?.trimEnd('/')
                !(e.isDirectory && p == reqPath)
            }
        }
    }

    private fun normalize(url: String): String {
        var u = url.trim()
        if (u.isEmpty()) return conn.baseUrl
        if (!u.contains("://")) {
            u = (if (conn.baseUrl.startsWith("https://")) "https://" else "http://") + u
        }
        if (!u.endsWith("/")) {
            val last = u.substringAfterLast('/')
            if (!last.contains('.')) u = "$u/"
        }
        return u
    }

    private fun parse(stream: java.io.InputStream, reqUrl: String): List<MediaEntry> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(stream, null)

        val out = ArrayList<MediaEntry>()
        var href: String? = null
        var displayName: String? = null
        var size = 0L
        var isDir = false
        var lastModified = ""
        var inResponse = false

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val name = parser.name ?: ""
            val local = name.substringAfter(':')
            when (event) {
                XmlPullParser.START_TAG -> when (local) {
                    "response" -> {
                        inResponse = true
                        href = null; displayName = null; size = 0L; isDir = false; lastModified = ""
                    }
                    "collection" -> isDir = true
                    "href" -> if (inResponse) href = parser.nextText()
                    "displayname" -> if (inResponse) displayName = parser.nextText()
                    "getcontentlength" -> if (inResponse) {
                        size = parser.nextText().trim().toLongOrNull() ?: 0L
                    }
                    "getlastmodified" -> if (inResponse) lastModified = parser.nextText()
                }
                XmlPullParser.END_TAG -> if (local == "response" && inResponse) {
                    inResponse = false
                    val h = href?.trim()
                    if (!h.isNullOrEmpty()) {
                        val base = reqUrl.toHttpUrlOrNull()
                        val resolved = base?.resolve(h)?.toString() ?: h
                        val segmentName = resolved.toHttpUrlOrNull()?.pathSegments?.lastOrNull()
                        val title = displayName?.takeIf { it.isNotBlank() } ?: segmentName ?: h
                        out.add(
                            MediaEntry(
                                name = title,
                                url = resolved,
                                isDirectory = isDir,
                                size = size,
                                lastModified = lastModified,
                            ),
                        )
                    }
                }
            }
            event = parser.next()
        }
        return out
    }
}
