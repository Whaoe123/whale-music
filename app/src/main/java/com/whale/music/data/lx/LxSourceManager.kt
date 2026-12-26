package com.whale.music.data.lx

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.whale.music.data.model.QsTrack
import com.whale.music.data.model.RemoteSong
import com.whale.music.data.remote.KwSource
import com.whale.music.data.remote.SongMatcher
import com.whale.music.ncm.NcmApi
import com.whale.music.ncm.NcmSession
import com.whale.music.ncm.NcmSongDto
import com.whale.music.util.CoverUrl
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 洛雪（lx）自定义音源管理：脚本导入 / 启停 / 删除 + 搜索 / 取流 / 歌词 / 封面。
 *
 * - 脚本存 `filesDir/lx_sources/<id>.js`，元信息与启用状态存同名 `.meta`；
 * - 每个脚本一个 [LxRuntime] 沙箱（懒加载，删除时销毁）；
 * - 搜索结果的 musicInfo 落盘缓存（播放取流要用脚本给的原始条目）；
 * - 曲目匹配复用 [SongMatcher] 的三重核对（歌手 + 时长 + 歌名），与酷我同一套标准。
 */
@Singleton
class LxSourceManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val session: NcmSession
) {

    data class LxScript(
        val id: String,
        val name: String,
        val enabled: Boolean,
        /** 脚本版本（meta 里记录，市场用来判断有没有更新） */
        val version: String = ""
    )

    private val dir = File(context.filesDir, "lx_sources").apply { mkdirs() }
    private val runtimes = ConcurrentHashMap<String, LxRuntime>()
    private val probes = ConcurrentHashMap<String, LxRuntime.Probe>()

    private val _scripts = MutableStateFlow(loadList())
    val scripts: StateFlow<List<LxScript>> = _scripts.asStateFlow()

    /** 搜索结果 musicInfo 缓存：songIdKey → {__script, info}（落盘，重启可继续播） */
    private val musicInfo = ConcurrentHashMap<String, JSONObject>()
    private val infoFile = File(dir, "music_info.json")

    /** 会话内匹配缓存：`trackId|scriptId` → 命中曲目 / 未命中集合（按脚本隔离，取流失败不连坐） */
    private val scriptHits = ConcurrentHashMap<String, RemoteSong>()
    private val scriptMisses = ConcurrentHashMap.newKeySet<String>()

    init {
        runCatching {
            if (infoFile.exists()) {
                val obj = JSONObject(infoFile.readText())
                obj.keys().forEach { k -> musicInfo[k] = obj.getJSONObject(k) }
            }
        }
    }

    // ───────── 脚本管理 ─────────

    /** 从 SAF Uri 导入 .js 脚本；返回 null = 成功，否则是给用户看的错误原因 */
    suspend fun importFrom(uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            val name = queryDisplayName(uri) ?: "未命名音源"
            val text = context.contentResolver.openInputStream(uri)?.use {
                it.readBytes().toString(Charsets.UTF_8)
            } ?: return@withContext "读不到文件"
            saveScript(name, text)
        } catch (e: Exception) {
            "导入失败：${e.message ?: "未知错误"}"
        }
    }

    /** 从直链在线导入（洛雪脚本常见分发方式是 .js 直链）；返回 null = 成功 */
    /** 从直链在线导入（洛雪脚本常见 .js 直链）；返回 null = 成功。
     *  @param nameHint 市场安装时用目录里的插件名（保证与市场条目对得上，更新检测才准） */
    suspend fun importFromUrl(url: String, nameHint: String? = null): String? = withContext(Dispatchers.IO) {
        val u = url.trim()
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            return@withContext "只支持 http(s) 链接"
        }
        try {
            // 中文文件名的直链必须编码（Java URL 不会代劳）
            val conn = (URL(PluginMarket.encodeUrl(u)).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                )
            }
            val text = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            conn.disconnect()
            if (text.isBlank()) return@withContext "下载到的脚本是空的"
            // 名字：市场提示名 → 脚本头 @name → 链接文件名
            val name = nameHint?.takeIf { it.isNotBlank() }
                ?: Regex("@name\\s+(.+)")
                    .find(text)?.groupValues?.get(1)?.trim()
                ?: u.substringAfterLast('/').substringBefore('?')
                    .removeSuffix(".js").ifBlank { "在线音源" }
            saveScript(name, text)
        } catch (e: Exception) {
            "下载失败：${e.message ?: "网络异常"}"
        }
    }

    /**
     * 校验 + 落盘 + 刷新列表；返回 null = 成功。
     *
     * 校验方式是**真跑一遍脚本**（沙箱探测），不用 `text.contains("musicUrl")` 这种子串检查：
     * 混淆过的洛雪脚本（如 lx-玉宁熙-Pro）会把 "musicUrl" 编码进字符串表，
     * 源码里根本没有这个字面量 —— 子串检查会把能用的脚本误判成「不是洛雪脚本」。
     * 真探测还能顺带抓出「执行就报错」「没导出任何音源」的坏脚本，错误信息也更准。
     */
    private fun saveScript(name: String, text: String): String? {
        if (text.isBlank()) return "脚本内容是空的"
        val cleanName = name.removeSuffix(".js")
        // 同名已存在 = 覆盖更新：沿用 id 与启用状态，不产生重复条目
        val existing = _scripts.value.firstOrNull { it.name == cleanName }
        val id = existing?.id ?: "s${System.currentTimeMillis().toString(36)}"
        val rt = LxRuntime(context)
        // 与 runtimeFor 同款：后台线程 runBlocking 等主线程里的 WebView 编译回调；导入是一次性操作，给 15s 兜底
        val probe = runCatching {
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                    kotlinx.coroutines.suspendCancellableCoroutine<LxRuntime.Probe> { cont ->
                        rt.loadScript(text, headerInfoJson(cleanName, text)) { p ->
                            // 超时取消后 WebView 回调可能迟到：吞掉重复恢复，不许炸主线程
                            runCatching { cont.resumeWith(Result.success(p)) }
                        }
                    }
                }
            }
        }.getOrNull()
        when {
            probe == null -> {
                rt.destroy()
                return "脚本校验超时或运行时异常"
            }
            !probe.ok -> {
                rt.destroy()
                return "脚本无法运行：${probe.error ?: "未知错误"}"
            }
            !probe.hasMusicUrl -> {
                rt.destroy()
                return "脚本没有取流能力（缺少 musicUrl）"
            }
        }
        // 版本：探针给的（MusicFree 模块字段）→ 脚本头 @version（lx 惯例）
        val version = probe.version.ifBlank {
            Regex("@version\\s+(.+)").find(text)?.groupValues?.get(1)?.trim().orEmpty()
        }
        // 校验通过：落盘；探测用的沙箱直接转正，导入完即可搜可播
        // 更新场景：旧沙箱先作废（代码换了），再挂新沙箱
        runtimes.remove(id)?.destroy()
        probes.remove(id)
        File(dir, "$id.js").writeText(text)
        File(dir, "$id.meta").writeText(
            JSONObject().put("name", cleanName)
                .put("enabled", existing?.enabled ?: true)
                .put("version", version)
                .toString()
        )
        runtimes[id] = rt
        probes[id] = probe
        refreshList()
        return null
    }

    fun setEnabled(id: String, enabled: Boolean) {
        runCatching {
            val meta = readMeta(id)
            meta.put("enabled", enabled)
            File(dir, "$id.meta").writeText(meta.toString())
        }
        refreshList()
        if (!enabled) destroyRuntime(id)
    }

    fun delete(id: String) {
        destroyRuntime(id)
        File(dir, "$id.js").delete()
        File(dir, "$id.meta").delete()
        refreshList()
    }

    private fun refreshList() {
        _scripts.value = loadList()
    }

    private fun loadList(): List<LxScript> {
        val files = dir.listFiles { f -> f.name.endsWith(".js") } ?: return emptyList()
        return files.mapNotNull { f ->
            val id = f.name.removeSuffix(".js")
            val meta = readMeta(id)
            LxScript(id, meta.optString("name", id), meta.optBoolean("enabled", true),
                meta.optString("version"))
        }.sortedBy { it.name }
    }

    private fun readMeta(id: String): JSONObject = runCatching {
        JSONObject(File(dir, "$id.meta").readText())
    }.getOrDefault(JSONObject().put("name", id).put("enabled", true))

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
    }.getOrNull()

    // ───────── 运行时 ─────────

    /** 懒加载脚本沙箱；失败返回 null。只允许在后台线程调用（内部会阻塞等主线程） */
    private fun runtimeFor(script: LxScript): LxRuntime? {
        runtimes[script.id]?.let { return it }
        val file = File(dir, "${script.id}.js")
        if (!file.exists()) return null
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val rt = LxRuntime(context)
        val probe = kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.suspendCancellableCoroutine<LxRuntime.Probe> { cont ->
                rt.loadScript(text, headerInfoJson(script.name, text)) { p ->
                    cont.resumeWith(Result.success(p))
                }
            }
        }
        if (!probe.ok) {
            Log.w("LxSource", "脚本[${script.name}]编译失败：${probe.error}")
            rt.destroy()
            return null
        }
        probes[script.id] = probe
        runtimes[script.id] = rt
        return rt
    }

    /** 脚本头注释里的 @name / @version / @author 等，喂给 lx.currentScriptInfo */
    private fun headerInfoJson(fallbackName: String, text: String): String {
        fun read(key: String): String =
            Regex("@$key\\s+(.+)").find(text)?.groupValues?.get(1)?.trim() ?: ""
        return JSONObject().apply {
            put("name", read("name").ifBlank { fallbackName })
            put("description", read("description"))
            put("version", read("version"))
            put("author", read("author"))
            put("homepage", read("homepage"))
        }.toString()
    }

    private fun destroyRuntime(id: String) {
        runtimes.remove(id)?.destroy()
        probes.remove(id)
    }

    private fun scriptOf(id: String): LxScript? = _scripts.value.firstOrNull { it.id == id }

    // ───────── 搜索 ─────────

    /**
     * 按脚本搜索，映射成 RemoteSong（source="lx"），并把取流要的 musicInfo 落缓存。
     *
     * 两条路径（借鉴 Sonance 的「搜索与取流分离」）：
     * - 脚本自带 `musicSearch` → 逐个 source 调脚本搜，原样落 musicInfo；
     * - 脚本只有 `musicUrl`（Hello World / 星海这类聚合源）→ **搜索走内置曲库**
     *   （kw→酷我、wy→网易），拿到平台原生 id 后由 App 按平台拼好 musicInfo，
     *   取流仍然只交给脚本。这样「导入即用」，不依赖脚本会不会搜。
     */
    suspend fun search(query: String, scriptId: String, pageSize: Int = 30): List<RemoteSong> =
        withContext(Dispatchers.IO) {
            val script = scriptOf(scriptId)?.takeIf { it.enabled } ?: return@withContext emptyList()
            val rt = runtimeFor(script) ?: return@withContext emptyList()
            val probe = probes[script.id] ?: return@withContext emptyList()

            if (!probe.hasSearch) {
                return@withContext builtinSearch(query, script, probe, pageSize)
            }

            val out = LinkedHashMap<String, RemoteSong>()
            for (src in probe.sources) {
                val args = JSONArray().put(query).put(1).put(pageSize).toString()
                val res = rt.invoke(src, "musicSearch", args)
                if (!res.ok) {
                    Log.w("LxSource", "musicSearch($src) 失败：${res.payload}")
                    continue
                }
                for (song in parseHits(res.payload, script.id, src)) {
                    val key = SongMatcher.normalizeTitle(song.title) + "|" +
                        SongMatcher.normalizeTitle(song.artist)
                    if (key !in out) out[key] = song
                }
            }
            saveInfo()
            out.values.toList()
        }

    /**
     * 脚本无 `musicSearch` 时的搜索（Sonance `LxCatalogProvider` 的思路）：
     * 只搜**我们有内置曲库、且脚本声明支持**的平台（kw / wy），
     * 平台原生 id 拼进 musicInfo 后照常交给脚本 `musicUrl` 取流。
     */
    private suspend fun builtinSearch(
        query: String,
        script: LxScript,
        probe: LxRuntime.Probe,
        pageSize: Int
    ): List<RemoteSong> {
        val out = LinkedHashMap<String, RemoteSong>()
        for (platform in BUILTIN_CATALOG.keys) {
            if (platform !in probe.sources) continue
            val hits = when (platform) {
                "kw" -> runCatching { KwSource.search(query, pageSize = pageSize) }
                    .getOrDefault(emptyList())
                "wy" -> runCatching {
                    NcmApi.search(session, query, limit = pageSize).map { it.toRemoteHit() }
                }.getOrDefault(emptyList())
                else -> emptyList()
            }
            for (hit in hits) {
                val key = SongMatcher.normalizeTitle(hit.title) + "|" +
                    SongMatcher.normalizeTitle(hit.artist)
                if (key in out) continue
                val nativeId = hit.rid.toString()
                // 同一首在 kw/wy 各有一条时只留先到的（kw 优先：搜索带缓存、时长更准）
                val rid = ridOf(script.id, "${platform}_$nativeId")
                val songId = "lx_$rid"
                musicInfo[songId] = JSONObject()
                    .put("__script", script.id)
                    .put("__source", platform)
                    .put("info", buildMusicInfo(platform, nativeId, hit))
                out[key] = RemoteSong(
                    songId = songId,
                    source = "lx",
                    rid = rid,
                    title = hit.title,
                    artist = hit.artist,
                    album = hit.album,
                    coverUrl = hit.coverUrl,
                    duration = hit.duration
                )
                if (out.size >= pageSize) break
            }
            if (out.size >= pageSize) break
        }
        saveInfo()
        if (out.isEmpty()) {
            Log.w("LxSource", "脚本[${script.name}]无 musicSearch，内置曲库也没搜到「$query」")
        }
        return out.values.toList()
    }

    /**
     * 按 Sonance `LxRemoteId.buildMusicInfoJson` 的格式拼 musicInfo：
     * 通用字段（source / name / singer / albumName / interval）
     * + 各平台 id 字段（kw: songmid·id·rid；wy: songmid·id）。
     * 两个脚本的 `idField` 都从这些字段取值，缺一个就可能取不到 id。
     */
    private fun buildMusicInfo(platform: String, nativeId: String, hit: RemoteSong): JSONObject =
        JSONObject().apply {
            put("source", platform)
            put("name", hit.title)
            put("singer", hit.artist)
            put("albumName", hit.album)
            put("interval", (hit.duration / 1000L).coerceAtLeast(0L).toInt())
            when (platform) {
                "kw" -> {
                    put("songmid", nativeId)
                    put("id", nativeId)
                    put("rid", nativeId)
                }
                "wy" -> {
                    put("songmid", nativeId)
                    put("id", nativeId)
                }
            }
        }

    /** 网易搜索结果 → 只带元数据的占位条目（rid = 网易原生 id，供 [buildMusicInfo] 用） */
    private fun NcmSongDto.toRemoteHit() = RemoteSong(
        songId = "wy_$id",
        source = "wy",
        rid = id,
        title = title,
        artist = artist,
        album = album,
        coverUrl = CoverUrl.hd(coverUrl.orEmpty()),
        duration = durationMs
    )

    /** 我们有内置曲库、可用来替脚本搜的平台（顺序即优先级：kw 先、wy 后） */
    private val BUILTIN_CATALOG = linkedMapOf("kw" to Unit, "wy" to Unit)

    /** 解析 musicSearch 返回的 {list:[...]}；sourceKey 记进 musicInfo 供取流用 */
    private fun parseHits(payload: String, scriptId: String, sourceKey: String): List<RemoteSong> {
        val obj = runCatching { JSONObject(payload) }.getOrNull()
        val arr: JSONArray = obj?.optJSONArray("list")
            ?: runCatching { JSONArray(payload) }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<RemoteSong>(arr.length())
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val lxId = firstText(m, "songId", "songMid", "id", "musicId") ?: continue
            val title = firstText(m, "songName", "name", "title") ?: continue
            val artist = artistText(m)
            val album = firstText(m, "albumName", "album") ?: ""
            val duration = durationMs(m)
            val rid = ridOf(scriptId, lxId)
            val songId = "lx_$rid"
            // 落 musicInfo 缓存：取流时原样交回脚本（循环外统一落盘）
            musicInfo[songId] = JSONObject()
                .put("__script", scriptId)
                .put("__source", sourceKey)
                .put("info", m)
            out += RemoteSong(
                songId = songId,
                source = "lx",
                rid = rid,
                title = title,
                artist = artist,
                album = album,
                coverUrl = firstText(m, "pic", "cover", "picUrl", "image", "artwork") ?: "",
                duration = duration
            )
        }
        return out
    }

    // ───────── 取流 ─────────

    /** 一条 lx 音频流：直链 + 实际返回成功的档位（128k / 320k / flac / hires） */
    data class LxStream(
        val url: String,
        val quality: String
    )

    /** lx 歌曲 → 播放直链；quality 形如 128k / 320k / flac / hires */
    suspend fun playUrl(song: RemoteSong, quality: String): String? =
        playUrlDetailed(song, quality)?.url

    /**
     * 同 [playUrl]，但把实际取到的档位带回来。
     *
     * @param quality null = 自动（从高到低逐档试）；非 null = 首选该档再按脚本降级
     */
    suspend fun playUrlDetailed(song: RemoteSong, quality: String?): LxStream? = withContext(Dispatchers.IO) {
        val info = musicInfo[song.songId] ?: return@withContext null
        val scriptId = info.optString("__script")
        val script = scriptOf(scriptId)?.takeIf { it.enabled } ?: return@withContext null
        val rt = runtimeFor(script) ?: return@withContext null
        val probe = probes[scriptId] ?: return@withContext null
        val sourceKey = info.optString("__source")
            .takeIf { it in probe.sources } ?: probe.sources.firstOrNull() ?: return@withContext null
        val musicInfoJson = info.optJSONObject("info")?.toString() ?: return@withContext null

        // 质量链：按脚本声明的 qualitys 过滤，取第一个双方都认的档位
        val declared = probe.qualitys[sourceKey].orEmpty()
        val wanted = if (quality == null) AUTO_QUALITY_CHAIN else qualityChain(quality)
        val chain = wanted
            .filter { declared.isEmpty() || it in declared }
            .ifEmpty { listOf(declared.firstOrNull() ?: "128k") }
        for (q in chain) {
            val args = JSONArray().put(JSONObject(musicInfoJson)).put(q).toString()
            val res = rt.invoke(sourceKey, "musicUrl", args)
            if (!res.ok) {
                Log.w("LxSource", "musicUrl($q) 失败：${res.payload}")
                continue
            }
            val url = parseUrl(res.payload)
            if (!url.isNullOrBlank()) return@withContext LxStream(url, q)
        }
        null
    }

    /** 首选档位 → 降级链（与 LX 客户端习惯一致） */
    private fun qualityChain(preferred: String): List<String> = when (preferred) {
        "128k" -> listOf("128k")
        "192k" -> listOf("192k", "320k", "128k")
        "flac" -> listOf("flac", "flac24bit", "hires", "320k", "128k")
        "hires" -> listOf("hires", "flac", "flac24bit", "320k")
        else -> listOf("320k", "128k")
    }

    /** 自动档的尝试顺序（由高到低） */
    private val AUTO_QUALITY_CHAIN = listOf("hires", "flac", "flac24bit", "320k", "192k", "128k")

    private fun parseUrl(payload: String): String? {
        runCatching { JSONObject(payload).optString("url") }.getOrNull()
            ?.takeIf { it.startsWith("http") }?.let { return it }
        runCatching { JSONObject(payload).optString("data") }.getOrNull()
            ?.takeIf { it.startsWith("http") }?.let { return it }
        // 脚本直接返回字符串 url
        return payload.trim().trim('"').takeIf { it.startsWith("http") }
    }

    // ───────── 歌词 / 封面 ─────────

    suspend fun lyric(song: RemoteSong, lrcType: Int = 2): String? = withContext(Dispatchers.IO) {
        val info = musicInfo[song.songId] ?: return@withContext null
        val scriptId = info.optString("__script")
        val script = scriptOf(scriptId)?.takeIf { it.enabled } ?: return@withContext null
        val rt = runtimeFor(script) ?: return@withContext null
        val probe = probes[scriptId] ?: return@withContext null
        if (!probe.hasLyric) return@withContext null
        val src = info.optString("__source").takeIf { it in probe.sources }
            ?: probe.sources.firstOrNull() ?: return@withContext null
        val args = JSONArray().put(info.optJSONObject("info")).put(lrcType).toString()
        val res = rt.invoke(src, "lyric", args)
        if (!res.ok) return@withContext null
        runCatching { JSONObject(res.payload).optString("lyric") }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: res.payload.trim().trim('"').takeIf { it.contains("[") }
    }

    suspend fun pic(song: RemoteSong): String? = withContext(Dispatchers.IO) {
        if (song.coverUrl.startsWith("http")) return@withContext song.coverUrl
        val info = musicInfo[song.songId] ?: return@withContext null
        val scriptId = info.optString("__script")
        val script = scriptOf(scriptId)?.takeIf { it.enabled } ?: return@withContext null
        val rt = runtimeFor(script) ?: return@withContext null
        val probe = probes[scriptId] ?: return@withContext null
        if (!probe.hasPic) return@withContext null
        val src = info.optString("__source").takeIf { it in probe.sources }
            ?: probe.sources.firstOrNull() ?: return@withContext null
        val args = JSONArray().put(info.optJSONObject("info")).toString()
        val res = rt.invoke(src, "pic", args)
        if (!res.ok) return@withContext null
        val p = runCatching { JSONObject(res.payload).optString("pic") }.getOrNull()
            ?: res.payload.trim().trim('"')
        p.takeIf { it.startsWith("http") }
    }

    // ───────── 兜底匹配（酷我找不到时） ─────────

    /**
     * 按「歌名 + 歌手」在启用的 lx 脚本里找同一首歌。
     * 与酷我同一套 [SongMatcher] 三重核对，宁可不播也不播错。
     */
    suspend fun matchLx(track: QsTrack): RemoteSong? = withContext(Dispatchers.IO) {
        for (script in _scripts.value.filter { it.enabled }) {
            pickForScript(script, track)?.let { return@withContext it }
        }
        null
    }

    /**
     * lx 取流：**按脚本顺序逐个「核对 + 取流」，第一个真正出声的算数**。
     *
     * 为什么不能只用 matchLx：第一个脚本可能「搜得到但取不到流」
     * （比如 QQ 聚合源对这首歌没版权），只试它一个就报"拿不到链接"，
     * 后面明明能播的脚本（酷我/汽水插件）永远轮不到 —— 歌单点播就卡死在第一个。
     *
     * @param quality 手动选档 = 单值；null = 自动，**由上及下**
     *   （hires → flac → 320k → 192k → 128k）逐级试，该脚本拿不到才降一档
     */
    suspend fun playViaScripts(track: QsTrack, quality: String?): String? =
        playViaScriptsDetailed(track, quality)?.url

    /** 同 [playViaScripts]，但返回实际成功的档位，供并行选优比较音质 */
    suspend fun playViaScriptsDetailed(track: QsTrack, quality: String?): LxStream? =
        withContext(Dispatchers.IO) {
            for (script in _scripts.value.filter { it.enabled }) {
                val hit = pickForScript(script, track) ?: continue
                val stream = runCatching { playUrlDetailed(hit, quality) }.getOrNull()
                if (stream != null) return@withContext stream
            }
            null
        }

    /**
     * 单脚本内「搜索 + 核对」。结果按 `trackId|scriptId` 记缓存：
     * 某个脚本搜不到（或取流失败后重试）不会连坐其它脚本。
     */
    private suspend fun pickForScript(script: LxScript, track: QsTrack): RemoteSong? {
        val key = "${track.id}|${script.id}"
        scriptHits[key]?.let { return it }
        if (key in scriptMisses) return null
        val wantArtist = track.artist.takeIf { SongMatcher.meaningfulArtist(it) }.orEmpty()
        val queries = buildList {
            if (wantArtist.isNotBlank()) add("${track.title} $wantArtist".trim())
            if (track.title.isNotBlank()) add(track.title)
        }.distinct()
        for (q in queries) {
            val hits = runCatching { search(q, script.id, 20) }.getOrDefault(emptyList())
            val best = SongMatcher.pickBest(hits, track) ?: continue
            scriptHits[key] = best.first
            return best.first
        }
        scriptMisses += key
        return null
    }

    /** 全量清缓存（设置页「清理缓存」用） */
    fun clearCaches() {
        scriptHits.clear()
        scriptMisses.clear()
    }

    // ───────── 工具 ─────────

    private fun saveInfo() {
        runCatching {
            // 上限 400 条，超了丢最老的（ConcurrentHashMap 迭代序近似插入序）
            while (musicInfo.size > 400) {
                val eldest = musicInfo.keys.firstOrNull() ?: break
                musicInfo.remove(eldest)
            }
            val obj = JSONObject()
            musicInfo.forEach { (k, v) -> obj.put(k, v) }
            infoFile.writeText(obj.toString())
        }
    }

    private fun firstText(o: JSONObject, vararg keys: String): String? {
        for (k in keys) {
            val v = o.opt(k) ?: continue
            val s = v.toString()
            if (s.isNotBlank() && s != "null") return s
        }
        return null
    }

    private fun artistText(o: JSONObject): String {
        // singerName / artist 可能是字符串或数组
        for (k in listOf("singerName", "artist", "artists", "singer", "author")) {
            val v = o.opt(k) ?: continue
            when (v) {
                is JSONArray -> {
                    val parts = (0 until v.length()).mapNotNull { i ->
                        when (val x = v.opt(i)) {
                            is JSONObject -> x.optString("name").takeIf { it.isNotBlank() }
                            else -> x?.toString()?.takeIf { it.isNotBlank() }
                        }
                    }
                    if (parts.isNotEmpty()) return parts.joinToString("/")
                }
                else -> {
                    val s = v.toString()
                    if (s.isNotBlank() && s != "null") return s
                }
            }
        }
        return ""
    }

    /** interval 大概率是秒（洛雪惯例），小于 10000 的按秒换算成毫秒 */
    private fun durationMs(o: JSONObject): Long {
        val v = firstText(o, "interval", "duration", "time")?.toLongOrNull() ?: return 0L
        return if (v in 1..9_999) v * 1000 else v
    }

    /** lx 歌曲 id → 稳定 63 位正 Long（RemoteSong.rid / 本地 Song.id 都要用） */
    fun ridOf(scriptId: String, lxId: String): Long = ridOfImpl(scriptId, lxId)

    companion object {
        /** 纯函数：同一 (scriptId, lxId) 永远映射到同一个正 Long，重启不变 */
        fun ridOfImpl(scriptId: String, lxId: String): Long {
            val d = MessageDigest.getInstance("SHA-1")
                .digest("$scriptId|$lxId".toByteArray(Charsets.UTF_8))
            var h = 0L
            for (i in 0 until 8) h = (h shl 8) or (d[i].toLong() and 0xFF)
            return h and Long.MAX_VALUE
        }
    }
}
