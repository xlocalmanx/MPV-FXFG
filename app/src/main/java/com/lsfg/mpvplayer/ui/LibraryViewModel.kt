package com.lsfg.mpvplayer.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lsfg.mpvplayer.LsfgApp
import com.lsfg.mpvplayer.data.LocalRoot
import com.lsfg.mpvplayer.data.MediaEntry
import com.lsfg.mpvplayer.data.WebDavConnection
import com.lsfg.mpvplayer.util.isMediaFile
import com.lsfg.mpvplayer.util.sortedEntries
import com.lsfg.mpvplayer.webdav.LocalRepository
import com.lsfg.mpvplayer.webdav.WebDavException
import com.lsfg.mpvplayer.webdav.WebDavRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

const val SOURCE_WEBDAV = 0
const val SOURCE_LOCAL = 1

data class SourceOption(
    val key: String,
    val name: String,
    val kind: Int,
    val detail: String,
)

data class LibraryUiState(
    val sources: List<SourceOption> = emptyList(),
    val selectedKey: String? = null,
    val isLocal: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val rawEntries: List<MediaEntry> = emptyList(),
    val entries: List<MediaEntry> = emptyList(),
    val query: String = "",
    val sortAsc: Boolean = true,
    val sortMode: String = "name",
    val scrollIndex: Int = 0,
    val currentUrl: String = "",
    val currentTitle: String = "",
    val crumbTitles: List<String> = emptyList(),
)

private data class DirCache(
    val url: String,
    val title: String,
    val entries: List<MediaEntry>,
    var query: String,
    var sortAsc: Boolean,
    var sortMode: String,
    var scrollIndex: Int,
)

class LibraryViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = (app as LsfgApp).settings
    private val _state = MutableStateFlow(LibraryUiState())
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private val dirCache = HashMap<String, DirCache>()
    private val crumbs = ArrayList<Pair<String, String>>()
    private var loadJob: Job? = null
    private var loadSeq = 0

    init {
        loadSources()
    }

    fun loadSources() {
        val conns = settings.connections()
        val roots = settings.localRoots()
        val sources = buildList {
            conns.forEach {
                add(
                    SourceOption(
                        key = "w:${it.id}",
                        name = it.name.ifBlank { it.baseUrl },
                        kind = SOURCE_WEBDAV,
                        detail = it.baseUrl,
                    ),
                )
            }
            roots.forEach {
                add(
                    SourceOption(
                        key = "l:${it.id}",
                        name = it.name.ifBlank { "本地文件夹" },
                        kind = SOURCE_LOCAL,
                        detail = it.treeUri,
                    ),
                )
            }
        }
        val last = settings.lastSourceKey()?.takeIf { k -> sources.any { it.key == k } }
            ?: sources.firstOrNull()?.key
        _state.update { it.copy(sources = sources, selectedKey = last) }
        if (last != null) selectSource(last)
    }

    fun selectSource(key: String) {
        val src = _state.value.sources.firstOrNull { it.key == key } ?: return
        val base = when (src.kind) {
            SOURCE_LOCAL -> localRoot(key)?.treeUri ?: return
            else -> webdavConn(key)?.baseUrl ?: return
        }
        settings.setLastSourceKey(key)
        dirCache.clear()
        crumbs.clear()
        crumbs.add(base to src.name)
        _state.update {
            it.copy(
                selectedKey = key,
                isLocal = src.kind == SOURCE_LOCAL,
                query = "",
                sortAsc = true,
                sortMode = "name",
                scrollIndex = 0,
                error = null,
            )
        }
        loadDir(base, src.name, force = true)
    }

    private fun kindOf(key: String): Int = if (key.startsWith("l:")) SOURCE_LOCAL else SOURCE_WEBDAV

    private fun webdavConn(key: String): WebDavConnection? =
        settings.connections().firstOrNull { "w:${it.id}" == key }

    private fun localRoot(key: String): LocalRoot? =
        settings.localRoots().firstOrNull { "l:${it.id}" == key }

    fun headersForCurrent(): Map<String, String> {
        val key = _state.value.selectedKey ?: return emptyMap()
        if (kindOf(key) == SOURCE_LOCAL) return emptyMap()
        val conn = webdavConn(key) ?: return emptyMap()
        return headersFor(conn)
    }

    private fun headersFor(conn: WebDavConnection): Map<String, String> {
        if (conn.anonymous || conn.username.isBlank()) return emptyMap()
        val basic = Credentials.basic(conn.username, settings.passwordOf(conn), Charsets.UTF_8)
        return mapOf("Authorization" to basic)
    }

    fun refresh() {
        val crumb = crumbs.lastOrNull()
        val url = crumb?.first?.takeIf { it.isNotBlank() }
            ?: _state.value.currentUrl.takeIf { it.isNotBlank() }
            ?: return
        val title = crumb?.second ?: _state.value.currentTitle
        dirCache.remove(url)
        loadDir(url, title, force = true)
    }

    private fun cancelLoad() {
        loadJob?.cancel()
        loadJob = null
        loadSeq++
    }

    private fun loadDir(url: String, title: String, force: Boolean) {
        val key = _state.value.selectedKey ?: return
        if (!force) {
            dirCache[url]?.let {
                cancelLoad()
                applyDir(it)
                return
            }
        }
        cancelLoad()
        val seq = loadSeq
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val list = withContext(Dispatchers.IO) {
                    when (kindOf(key)) {
                        SOURCE_LOCAL -> {
                            val root = localRoot(key)
                                ?: throw IllegalStateException("本地文件夹已被移除")
                            LocalRepository.list(getApplication(), root.treeUri, url)
                        }
                        else -> {
                            val conn = webdavConn(key)
                                ?: throw IllegalStateException("连接不存在")
                            WebDavRepository.list(conn, settings.passwordOf(conn), url)
                        }
                    }
                }
                if (seq != loadSeq || _state.value.selectedKey != key) return@launch
                val dc = dirCache[url] ?: DirCache(
                    url = url,
                    title = title,
                    entries = list,
                    query = "",
                    sortAsc = _state.value.sortAsc,
                    sortMode = _state.value.sortMode,
                    scrollIndex = 0,
                )
                dirCache[url] = dc
                applyDir(dc)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (seq != loadSeq || _state.value.selectedKey != key) return@launch
                _state.update {
                    it.copy(
                        loading = false,
                        error = friendlyError(e, kindOf(key) == SOURCE_LOCAL),
                    )
                }
            }
        }
    }

    private fun friendlyError(e: Throwable, local: Boolean): String {
        if (local) return e.message ?: "无法读取本地文件夹"
        if (e is WebDavException) {
            return when (e.code) {
                401, 403 -> "登录失败（${e.code}），请检查用户名或密码"
                404 -> "路径不存在（404）"
                405 -> "服务器不支持 WebDAV（405）"
                in 500..599 -> "服务器错误（${e.code}）"
                else -> "WebDAV 请求失败（${e.code}）"
            }
        }
        val msg = e.message.orEmpty()
        return when {
            e is SocketTimeoutException || msg.contains("timeout", ignoreCase = true) ->
                "连接超时，请检查网络"
            e is UnknownHostException -> "无法解析服务器地址，请检查网络"
            e is SSLException || msg.contains("certificate", true) || msg.contains("SSL", true) ->
                "HTTPS 证书校验失败"
            msg.contains("cleartext", true) -> "不允许明文 HTTP，请使用 HTTPS"
            else -> msg.ifBlank { "无法连接 WebDAV" }
        }
    }

    private fun applyDir(dc: DirCache) {
        _state.update {
            it.copy(
                loading = false,
                error = null,
                rawEntries = dc.entries,
                entries = applyView(
                    dc.entries,
                    dc.query,
                    dc.sortAsc,
                    dc.sortMode,
                    it.isLocal,
                ),
                query = dc.query,
                sortAsc = dc.sortAsc,
                sortMode = dc.sortMode,
                scrollIndex = dc.scrollIndex,
                currentUrl = dc.url,
                currentTitle = dc.title,
                crumbTitles = crumbs.map { c -> c.second },
            )
        }
    }

    private fun applyView(
        list: List<MediaEntry>,
        query: String,
        asc: Boolean,
        sortMode: String,
        mediaOnly: Boolean,
    ): List<MediaEntry> {
        val filtered = list.filter { entry ->
            val matchQuery = query.isBlank() || entry.name.contains(query, ignoreCase = true)
            val matchType = !mediaOnly || entry.isDirectory || isMediaFile(entry.name)
            matchQuery && matchType
        }
        if (sortMode == "name") return sortedEntries(filtered, asc)
        val cmp: Comparator<MediaEntry> = when (sortMode) {
            "size" -> Comparator<MediaEntry> { a, b -> a.size.compareTo(b.size) }
            else -> Comparator<MediaEntry> { a, b -> a.lastModified.compareTo(b.lastModified) }
        }.let { if (asc) it else it.reversed() }
        return filtered.sortedWith(
            compareByDescending<MediaEntry> { it.isDirectory }.then(cmp),
        )
    }

    private fun saveCurrent() {
        val s = _state.value
        dirCache[s.currentUrl]?.let {
            it.query = s.query
            it.sortAsc = s.sortAsc
            it.sortMode = s.sortMode
            it.scrollIndex = s.scrollIndex
        }
    }

    fun openDirectory(entry: MediaEntry) {
        saveCurrent()
        crumbs.add(entry.url to entry.name)
        val cached = dirCache[entry.url]
        if (cached != null) {
            cancelLoad()
            applyDir(cached)
        } else {
            loadDir(entry.url, entry.name, force = true)
        }
    }

    fun goBack(): Boolean {
        if (crumbs.size <= 1) return false
        saveCurrent()
        crumbs.removeAt(crumbs.size - 1)
        val prev = crumbs.last()
        val cached = dirCache[prev.first]
        if (cached != null) {
            cancelLoad()
            applyDir(cached)
        } else {
            loadDir(prev.first, prev.second, force = true)
        }
        return true
    }

    fun setQuery(q: String) {
        val s = _state.value
        dirCache[s.currentUrl]?.query = q
        _state.update {
            it.copy(
                query = q,
                entries = applyView(it.rawEntries, q, it.sortAsc, it.sortMode, it.isLocal),
            )
        }
    }

    fun toggleSort() {
        val s = _state.value
        val asc = !s.sortAsc
        dirCache[s.currentUrl]?.sortAsc = asc
        _state.update {
            it.copy(
                sortAsc = asc,
                entries = applyView(it.rawEntries, it.query, asc, it.sortMode, it.isLocal),
            )
        }
    }

    fun setSortMode(mode: String) {
        val s = _state.value
        dirCache[s.currentUrl]?.sortMode = mode
        _state.update {
            it.copy(
                sortMode = mode,
                entries = applyView(it.rawEntries, it.query, it.sortAsc, mode, it.isLocal),
            )
        }
    }

    fun onScroll(index: Int) {
        val s = _state.value
        if (s.scrollIndex == index) return
        dirCache[s.currentUrl]?.scrollIndex = index
        _state.update { it.copy(scrollIndex = index) }
    }
}
