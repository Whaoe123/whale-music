package com.whale.music.data.remote

import android.util.Log
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.SystemClock
import android.provider.MediaStore
import com.whale.music.data.local.PlaybackMemory
import com.whale.music.data.model.QsTrack
import com.whale.music.data.model.RemoteSong
import com.whale.music.data.model.Song
import com.whale.music.ncm.NcmApi
import com.whale.music.ncm.NcmEapi
import com.whale.music.ncm.NcmSession
import com.whale.music.ncm.NcmStream
import com.whale.music.player.MusicPlayerManager
import com.whale.music.util.CoverResolver
import com.whale.music.util.CoverUrl
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 在线歌曲统一控制：多音源并行取流、按音质选优，以及下载入库
 */
@Singleton
class RemoteMusicController @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val playerManager: MusicPlayerManager,
    private val session: NcmSession,
    private val memory: PlaybackMemory,
    private val lxManager: com.whale.music.data.lx.LxSourceManager
) {

    /** 单次播放列表最多解析的曲目数，避免一次点播全列表请求爆炸 */
    private val maxResolve = 300

    /** 选源结果缓存：同一首歌重复点击秒开（含来源 / 音质信息） */
    private val resolvedCache = ConcurrentHashMap<String, SourceCandidate>()

    /**
     * songId（如 wy_123）→ 实际选中的音源 / 音质，播放页据此显示当前音质。
     * 只在内存里，进程重启后随下一次解析重建。
     */
    private val _qualityInfo = MutableStateFlow<Map<String, PlaybackQualityInfo>>(emptyMap())
    internal val qualityInfo: StateFlow<Map<String, PlaybackQualityInfo>> = _qualityInfo.asStateFlow()

    /**
     * 并行取源时的并发闸门：一首歌会同时打多个音源，批量解析又并发多首，
     * 不限流容易把平台接口打到风控。
     */
    private val sourceLimiter = Semaphore(MAX_CONCURRENT_SOURCE_FETCHES)


    /** 汽水 → 酷我 的匹配缓存，key 是汽水 trackId */
    private val kwMatchCache = ConcurrentHashMap<String, RemoteSong>()
    private val kwMissCache = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 曲目 → B 站候选的匹配/未命中缓存（同 kw，避免批量播放反复打 B 站搜索） */
    private val biliMatchCache = ConcurrentHashMap<String, RemoteSong>()
    private val biliMissCache = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 曲目 → 网易候选的匹配/未命中缓存（音源顺序第一级，规则同 kw/bili） */
    private val ncmMatchCache = ConcurrentHashMap<String, RemoteSong>()
    private val ncmMissCache = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 网易取流失败的短 TTL 负缓存：同一首 10 分钟内不再打网易接口，
     * 直接走酷我兜底。批量播放时 VIP/无版权曲会反复撞同一个 rid，
     * 不记下来就是每批都白打一轮网易。
     * 切换音质（clearResolvedUrls）时作废；登录后靠 TTL 自愈。
     */
    private val wyUrlMiss = com.whale.music.util.TtlCache<Boolean>(maxSize = 256)

    /**
     * 后台批量解析协程。挂上异常处理器：批解析失败只记日志，
     * 绝不能让未捕获异常把进程带走（后台网络失败是常态）。
     */
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            CoroutineExceptionHandler { _, e ->
                Log.w("RemoteMusicController", "后台解析失败", e)
            }
    )

    /**
     * 解析单曲直链：已启用的音源同时去取，按音质选最优。
     */
    suspend fun resolveUrl(song: RemoteSong): String? = resolveCandidate(song)?.url

    private suspend fun resolveCandidate(song: RemoteSong): SourceCandidate? = withContext(Dispatchers.IO) {
        resolvedCache[song.songId]?.let {
            publishQuality(song.songId, it)
            return@withContext it
        }
        val resolved = resolveBestCandidate(song)
        if (resolved != null) {
            resolvedCache[song.songId] = resolved
            publishQuality(song.songId, resolved)
        }
        resolved
    }

    private fun publishQuality(songId: String, candidate: SourceCandidate) {
        _qualityInfo.update { current ->
            current + (
                songId to PlaybackQualityInfo(
                    source = candidate.source,
                    sourceLabel = sourceDisplayName(candidate.source),
                    qualityLabel = candidate.quality.label
                )
            )
        }
    }

    /**
     * 切换音质后立刻清掉已解析地址与 EAPI 缓存。
     *
     * 不清的话：下一次点播会命中缓存里的旧音源 / 旧音质。
     */
    fun clearResolvedUrls() {
        resolvedCache.clear()
        wyUrlMiss.clear()
        NcmEapi.clearCache()
        Log.i("RemoteMusicController", "已清空选源结果与音质缓存")
    }

    /** RemoteSong.source → SourcePrefs 的音源 id（网易的 "wy" 对应设置里的 "ncm"） */
    private fun sourceIdOf(song: RemoteSong): String =
        if (song.source == "wy") "ncm" else song.source

    /** 并行选源的内部结果；null 的 candidate 表示该源这次没取到 */
    private data class SourceOutcome(val candidate: SourceCandidate?)

    /**
     * 所有已启用音源同时取流，在很短的时间窗内收集结果，然后按音质选最优。
     *
     * - 自己的音源用已知 rid 直连；其它源先按「歌名 + 歌手 + 时长」核对再取流；
     * - 候选按音质排序：Hi-Res > 无损 > 320k > 192k > 128k；
     * - 同音质时优先自己的直连命中，再按设置里的音源顺序；
     * - 拿到理论最高档就提前结束，否则最多等 [COMPETE_WINDOW_MS] 就把当前最好的先播上，
     *   不会因为某个音源卡住而一直不出声。
     */
    private suspend fun resolveBestCandidate(song: RemoteSong): SourceCandidate? {
        val order = SourcePrefs.order()
        if (order.isEmpty()) return null
        val track = toMatchTrack(song)
        val ownId = sourceIdOf(song)
        val topPossible = maxPossibleTier(order)

        val results = Channel<SourceOutcome>(Channel.UNLIMITED)
        val jobs = order.map { src ->
            scope.launch {
                val candidate = try {
                    withTimeoutOrNull(SOURCE_TIMEOUT_MS) {
                        sourceLimiter.withPermit {
                            resolveFromSource(src, song, track, ownId)
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("RemoteMusicController", "取流失败 source=$src", e)
                    null
                }
                try {
                    results.send(SourceOutcome(candidate))
                } catch (_: Exception) {
                    // 调用方已经拿到结果并关闭了 channel，或协程被取消
                }
            }
        }

        val candidates = ArrayList<SourceCandidate>()
        val windowEnd = SystemClock.elapsedRealtime() + COMPETE_WINDOW_MS
        val hardEnd = windowEnd + SOURCE_TIMEOUT_MS + 2_000L
        var remaining = jobs.size
        try {
            while (remaining > 0) {
                val now = SystemClock.elapsedRealtime()
                if (now >= hardEnd) break
                if (now >= windowEnd && candidates.isNotEmpty()) break
                val waitMs = if (now < windowEnd) {
                    windowEnd - now
                } else {
                    minOf(hardEnd - now, SOURCE_TIMEOUT_MS + 1_000L)
                }
                val outcome = withTimeoutOrNull(waitMs) { results.receive() } ?: continue
                remaining--
                val candidate = outcome.candidate ?: continue
                candidates += candidate
                // 达到理论最高档（无损 / Hi-Res）就提前收工；有损仍等满窗口比码率
                if (candidate.quality.tier != AudioTier.LOSSY &&
                    candidate.quality.tier.rank >= topPossible.rank
                ) break
            }
        } finally {
            jobs.forEach { it.cancel() }
            results.close()
        }

        if (candidates.isEmpty()) return null
        val best = pickBestCandidate(candidates, order)
        if (best != null) {
            val summary = candidates.joinToString {
                "${it.source}:${it.quality.label}${if (it.exactMatch) "*" else ""}"
            } + " -> ${best.source}:${best.quality.label}"
            Log.i(
                "RemoteMusicController",
                "并行选源 ${song.title.take(24)}: $summary"
            )
            com.whale.music.util.PlayerDebugLog.log("Source", "${song.title.take(24)}: $summary")
        }
        return best
    }

    /**
     * 已启用音源理论上能达到的最高档：只用于「拿到这一档就提前结束」。
     * 宁可保守一点（多等一会儿），也不能提前选一个其实还能再提高的。
     */
    private fun maxPossibleTier(order: List<String>): AudioTier {
        if ("ncm" in order && session.isVip()) return AudioTier.HIRES
        if ("lx" in order && lxManager.scripts.value.any { it.enabled }) return AudioTier.HIRES
        if ("kw" in order) return AudioTier.LOSSLESS
        return AudioTier.LOSSY
    }

    /** 从单个音源取一条候选流；自己的源直连，其它源按名字核对 */
    private suspend fun resolveFromSource(
        src: String,
        song: RemoteSong,
        track: QsTrack,
        ownId: String
    ): SourceCandidate? {
        if (src == ownId) {
            return when (src) {
                "lx" -> lxManager.playUrlDetailed(song, lxQualityOrNull())?.let {
                    SourceCandidate(it.url, "lx", qualityFromLx(it.quality), exactMatch = true)
                } ?: lxManager.playViaScriptsDetailed(track, lxQualityOrNull())?.let {
                    SourceCandidate(it.url, "lx", qualityFromLx(it.quality), exactMatch = false)
                }
                "bili" -> BiliSource.playStream(song.rid)?.let {
                    SourceCandidate(it.url, "bili", qualityFromBili(it.bandwidthBps), exactMatch = true)
                }
                "kw" -> KwSource.playStream(song.rid)?.let {
                    SourceCandidate(it.url, "kw", qualityFromKuwo(it.format, it.bitrateKbps), exactMatch = true)
                } ?: matchKw(track)?.let { hit ->
                    KwSource.playStream(hit.rid)?.let {
                        SourceCandidate(
                            it.url,
                            "kw",
                            qualityFromKuwo(it.format, it.bitrateKbps),
                            exactMatch = false
                        )
                    }
                }
                else -> ncmStreamOf(song)?.let {
                    SourceCandidate(it.url, "ncm", qualityFromNcm(it.level, it.br, it.type), exactMatch = true)
                }
            }
        }
        return when (src) {
            "ncm" -> matchNcm(track)?.let { ncmStreamOf(it) }?.let {
                SourceCandidate(it.url, "ncm", qualityFromNcm(it.level, it.br, it.type), exactMatch = false)
            }
            "bili" -> matchBili(track)?.let { BiliSource.playStream(it.rid) }?.let {
                SourceCandidate(it.url, "bili", qualityFromBili(it.bandwidthBps), exactMatch = false)
            }
            "kw" -> matchKw(track)?.let { KwSource.playStream(it.rid) }?.let {
                SourceCandidate(it.url, "kw", qualityFromKuwo(it.format, it.bitrateKbps), exactMatch = false)
            }
            "lx" -> lxManager.playViaScriptsDetailed(track, lxQualityOrNull())?.let {
                SourceCandidate(it.url, "lx", qualityFromLx(it.quality), exactMatch = false)
            }
            else -> null
        }
    }

    /**
     * 歌词兜底（网易搜不到 / 没词时由歌词页回调进来）：先酷我，再 lx 脚本。
     *
     * 顺序理由：酷我一次请求就返回逐行带时间轴的 LRC，命中率高、成本低；
     * lx 脚本要先搜一遍再调 `lyric`，而且只在该脚本实现了 lyric 时才有结果，
     * 属于「脚本档次决定」的最后一级。两边都空就返回 null，歌词页照常显示无词。
     */
    suspend fun fallbackLyric(track: QsTrack): String? = withContext(Dispatchers.IO) {
        matchKw(track)?.rid?.let { KwSource.lyric(it) }?.takeIf { it.isNotBlank() }
            ?: lxManager.matchLx(track)?.let { lxManager.lyric(it) }?.takeIf { it.isNotBlank() }
    }

    /**
     * 网易取流（带 10 分钟负缓存）：
     * 拿过一次「网易不给链接」的 rid 在 TTL 内直接返回 null，
     * 批量播放时 VIP / 无版权曲不会每批都白打一轮网易接口。
     */
    private suspend fun ncmStreamOf(song: RemoteSong): NcmStream? {
        if (wyUrlMiss["wy_${song.rid}"] != null) return null
        var cacheableMiss = false
        val stream = try {
            // 带上已知时长：EAPI 会用它识别「接口没标、实际只有 30 秒」的截断试听流
            val got = NcmApi.playStreams(session, listOf(song.rid), mapOf(song.rid to song.duration))[song.rid]
                ?.takeIf { !it.trial && it.url.isNotBlank() }
            // 拿到了语义上的「没链接」才可缓存；异常（超时/风控）不进负缓存
            cacheableMiss = got == null
            got
        } catch (e: Exception) {
            null
        }
        if (stream != null) return stream
        if (cacheableMiss) wyUrlMiss.put("wy_${song.rid}", true, WY_MISS_TTL_MS)
        return null
    }

    /** lx 脚本的音质档位（手动选档用；对齐网易音质选择） */
    private fun lxQuality(): String = when (session.qualityLevel()) {
        com.whale.music.ncm.NcmLevel.STANDARD -> "128k"
        com.whale.music.ncm.NcmLevel.HIGHER -> "192k"
        com.whale.music.ncm.NcmLevel.EXHIGH -> "320k"
        com.whale.music.ncm.NcmLevel.LOSSLESS -> "flac"
        com.whale.music.ncm.NcmLevel.HIRES -> "hires"
        null -> "320k"
    }

    /**
     * 取流用的质量：手动选档 = 单值；自动 = null，
     * 由 [com.whale.music.data.lx.LxSourceManager.playViaScripts] **由上及下**
     * （hires → flac → 320k → 192k → 128k）逐级试，拿不到才降档。
     */
    private fun lxQualityOrNull(): String? =
        if (session.qualityLevel() == null) null else lxQuality()

    /** 把在线歌单里的一首歌转成检索用的曲目形态（匹配缓存 key 用 songId） */
    private fun toMatchTrack(song: RemoteSong) = QsTrack(
        id = song.songId,
        title = song.title,
        artist = song.artist,
        album = song.album,
        cover = song.coverUrl,
        duration = song.duration
    )

    /**
     * 批量解析并投递到播放器。
     * @return 错误信息；null = 成功
     */
    suspend fun play(start: RemoteSong, list: List<RemoteSong>): String? {
        // 用户手动点歌：开机快照作废，下次冷启动重新拉推荐
        memory.clearStartupSnapshot()
        // ① 先只解析被点的那一首 → 立刻出声，不等整个列表
        val startUrl = resolveUrl(start) ?: return "这首拿不到播放链接，换一首试试"
        // ② 整单立刻入队：没解析的先占位（空 uri），队列数量/顺序与歌单完全一致，
        //    播到占位曲时播放器自动跳过（见 MusicPlayerManager.skipUnresolved）
        val rest = list.filter { it.songId != start.songId }
        val bounded = rest.take(maxResolve - 1)
        val beyond = rest.drop(maxResolve - 1)
        playerManager.setPlaylist(
            listOf(toLocalSong(start, startUrl)) +
                bounded.map { toLocalSong(it, "") } +
                beyond.map { toLocalSong(it, "") },
            0,
            coversOf(start)
        )

        // ③ 其余歌曲后台并发解析（每批 6 首），完成后原地把占位换成可播放版本，不打断当前播放
        if (bounded.isNotEmpty()) {
            scope.launch {
                // 占位按顺序铺在 [start] 之后：首曲占 0 号位，其余从 1 开始顺排
                var queueOffset = 1
                bounded.chunked(6).forEach { chunk ->
                    val covers = mutableMapOf<String, String>()
                    val results = chunk.map { song -> async { song to resolveUrl(song) } }.awaitAll()
                    val replacements = mutableListOf<Pair<Int, Song>>()
                    results.forEachIndexed { i, (song, url) ->
                        if (url == null) return@forEachIndexed
                        replacements += (queueOffset + i) to toLocalSong(song, url)
                        if (song.coverUrl.isNotBlank()) {
                            covers[song.rid.toString()] = CoverUrl.hd(song.coverUrl)
                        }
                    }
                    if (replacements.isNotEmpty()) {
                        // MediaController 操作回到主线程
                        withContext(Dispatchers.Main) {
                            replacements.forEach { (index, song) ->
                                playerManager.replaceQueueItem(index, song, covers)
                            }
                        }
                    }
                    queueOffset += chunk.size
                }
            }
        }
        return null
    }

    private fun toLocalSong(s: RemoteSong, url: String) = Song(
        id = s.rid,
        title = s.title,
        artist = s.artist,
        album = s.album,
        duration = s.duration,
        // 网络歌标记：酷我 -1 / 网易 -2 / lx -3 / B站 -4，播放器按此区分收藏写哪张表
        albumId = when (s.source) {
            "wy" -> ALBUM_ID_WY
            "lx" -> ALBUM_ID_LX
            "bili" -> ALBUM_ID_BILI
            else -> ALBUM_ID_KW
        },
        uri = url
    )

    // ───────── 汽水音乐：汽水出内容，酷我出声音 ─────────

    /**
     * 播放一组汽水曲目。
     *
     * 汽水的音频对会员曲是服务端卡口的（只下发 40~60 秒试听），所以这里不做音频解析，
     * 改为按「歌名 + 歌手」在酷我里找同一首歌来播 —— 曲库完整度反而更高。
     *
     * 仍然是渐进式：被点的那首匹配完立刻出声，其余在后台每批 6 首并发匹配后追加队列。
     *
     * @return 错误信息；null = 成功
     */
    suspend fun playQishui(
        tracks: List<QsTrack>,
        startIndex: Int,
        startPositionMs: Long = 0L,
        fromStartup: Boolean = false
    ): String? {
        if (tracks.isEmpty()) return "列表里没有歌曲"
        // 手动点歌（第二页 / 曲库歌单）会让开机快照作废；
        // 只有冷启动自动播放与续播走 fromStartup=true，快照由 StartupViewModel 自己管。
        if (!fromStartup) memory.clearStartupSnapshot()
        var idx = startIndex.coerceIn(0, tracks.lastIndex)

        // 被点的那首选不到 / 拿不到链接就往后顺延：导入歌单经常第一首就是版权受限/冷门曲，
        // 不能让整张歌单卡在开头。
        var matched: RemoteSong? = null
        var startUrl: String? = null
        var sawUrlFail = false
        while (idx < tracks.size) {
            val cand = withContext(Dispatchers.IO) { resolveTrack(tracks[idx]) }
            val u = cand?.let { resolveUrl(it) }
            if (cand != null && u != null) {
                matched = cand
                startUrl = u
                break
            }
            if (cand != null) sawUrlFail = true
            idx++
        }
        val first = matched
        if (first == null || startUrl == null) {
            return if (sawUrlFail) "这首歌暂时拿不到播放链接" else "这个歌单里的歌暂时都没匹配到"
        }

        // 整单立刻入队：没匹配的先占位（空 uri），队列数量/顺序与歌单完全一致，
        // 播到占位曲时播放器自动跳过（见 MusicPlayerManager.skipUnresolved）
        val others = tracks.filterIndexed { i, _ -> i != idx }
        val bounded = others.take(maxResolve - 1)
        val beyond = others.drop(maxResolve - 1)
        playerManager.setPlaylist(
            listOf(toLocalSong(first, startUrl)) +
                bounded.map { placeholderOf(it) } +
                beyond.map { placeholderOf(it) },
            0,
            coversOf(first, tracks[idx]),
            startPositionMs
        )

        if (bounded.isNotEmpty()) {
            scope.launch {
                // 边匹配边原地替换占位：每批 6 首完成立刻变成可播放，队列顺序始终与歌单一致
                var queueOffset = 1 // 首曲占 0 号位，其余占位从 1 开始顺排
                bounded.chunked(6).forEach { chunk ->
                    val covers = mutableMapOf<String, String>()
                    val results = chunk.map { t -> async { t to resolveTrack(t) } }.awaitAll()
                    val replacements = mutableListOf<Pair<Int, Song>>()
                    results.forEachIndexed { i, (t, kw) ->
                        if (kw == null) return@forEachIndexed
                        val url = resolveUrl(kw) ?: return@forEachIndexed
                        replacements += (queueOffset + i) to toLocalSong(kw, url)
                        covers.putAll(coversOf(kw, t))
                    }
                    if (replacements.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            replacements.forEach { (index, song) ->
                                playerManager.replaceQueueItem(index, song, covers)
                            }
                        }
                    }
                    queueOffset += chunk.size
                }
            }
        }
        return null
    }

    /**
     * 未匹配曲目的占位（空 uri）：先占住队列位置，播到时自动跳过。
     * id 用字符串哈希取负 —— 汽水 trackId 是 19 位字符串放不进 Long，
     * 负数保证不与任何真实歌曲 id 撞车；匹配成功后按队列下标原地替换。
     */
    private fun placeholderOf(t: QsTrack) = Song(
        id = -(kotlin.math.abs(t.id.hashCode().toLong()) + 1L),
        title = t.title,
        artist = t.artist,
        album = t.album,
        duration = t.duration,
        albumId = ALBUM_ID_KW,
        uri = ""
    )

    /** 封面优先用汽水那张（跟列表一致），汽水没图才回落酷我专辑图 */
    private fun coversOf(kw: RemoteSong, qs: QsTrack): Map<String, String> {
        val cover = qs.cover.ifBlank { kw.coverUrl }
        return if (cover.isBlank()) emptyMap()
        else mapOf(kw.rid.toString() to CoverUrl.hd(cover))
    }

    /**
     * 曲目 → 可播放的源曲目。
     *
     * 带网易真实 id 的（同步红心 / 链接导入 / 启动推荐）直接按 id 走网易源 ——
     * id 对上了就是同一首歌，不存在「按名字找错歌」；
     * 其余（汽水 / QQ / 纯元数据行）才按「歌名 + 歌手」核对匹配酷我。
     */
    private suspend fun resolveTrack(track: QsTrack): RemoteSong? {
        ncmIdOf(track.id)?.let { rid ->
            return RemoteSong(
                songId = "wy_$rid",
                source = "wy",
                rid = rid,
                title = track.title,
                artist = track.artist,
                album = track.album,
                coverUrl = track.cover,
                duration = track.duration
            )
        }
        // lx 收藏 / 自建歌单行：key 形如 lx_<rid>，直接按 lx 源回放
        track.id.removePrefix("remote_").takeIf { it.startsWith("lx_") }?.let { k ->
            val rid = k.removePrefix("lx_").toLongOrNull()
            if (rid != null && rid > 0) {
                return RemoteSong(
                    songId = k,
                    source = "lx",
                    rid = rid,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    coverUrl = track.cover,
                    duration = track.duration
                )
            }
        }
        // B 站收藏行：key 形如 bili_<aid>，直接按 B 站源回放（aid 反查 cid 走 playUrl）
        track.id.removePrefix("remote_").takeIf { it.startsWith("bili_") }?.let { k ->
            val rid = k.removePrefix("bili_").toLongOrNull()
            if (rid != null && rid > 0) {
                return RemoteSong(
                    songId = k,
                    source = "bili",
                    rid = rid,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    coverUrl = track.cover,
                    duration = track.duration
                )
            }
        }
        // 按设置的音源顺序核对（带平台 id 的上面已直接回放）
        for (src in SourcePrefs.order()) {
            val hit = when (src) {
                "ncm" -> matchNcm(track)
                "kw" -> matchKw(track)
                "lx" -> lxManager.matchLx(track)
                "bili" -> matchBili(track)
                else -> null
            }
            if (hit != null) return hit
        }
        return null
    }

    /**
     * 从曲目 key 解析网易云真实歌曲 id；不是网易来源返回 null。
     * 支持形态：ncm_<id>、wy_<id>、ext_ncm_<id>、remote_wy_<id>、ext_网易云_ncm_<id>（链接导入）。
     */
    private fun ncmIdOf(key: String): Long? {
        val k = key.removePrefix("remote_")
        if (k.startsWith("ext_ncm_")) return k.removePrefix("ext_ncm_").toLongOrNull()
        if (k.startsWith("ncm_")) return k.removePrefix("ncm_").toLongOrNull()
        if (k.startsWith("wy_")) return k.removePrefix("wy_").toLongOrNull()
        val at = k.lastIndexOf("_ncm_")
        if (at >= 0) return k.substring(at + 5).toLongOrNull()?.takeIf { it > 0 }
        return null
    }

    /** 汽水曲目 → 已匹配的酷我 songId（爱心点亮判断用；没匹配到返回 null） */
    fun kwSongIdOf(trackId: String): String? = kwMatchCache[trackId]?.songId

    /** 收藏用：把汽水曲目解析成酷我 RemoteSong（带缓存，没匹配到返回 null） */
    suspend fun resolveKw(track: QsTrack): RemoteSong? = withContext(Dispatchers.IO) {
        matchKw(track)
    }

    /**
     * 曲目 → 酷我曲目（歌单播放 / 网易兜底都走这里）。
     *
     * 打分顺序：歌名完全一致且有共同歌手 > 歌名完全一致 > 歌名互相包含。
     * 歌名只是「像」、或两边歌手都明确却对不上的候选一律淘汰 ——
     * 宁可这首跳过，也不把同名的另一首歌端给用户。
     */
    private fun matchKw(track: QsTrack): RemoteSong? {
        if (kwMatchCache.size > 600) {
            kwMatchCache.clear()
            kwMissCache.clear()
        }
        kwMatchCache[track.id]?.let { return it }
        if (track.id in kwMissCache) return null

        // 歌单里已经存了酷我 rid（收藏 / 搜索结果加进来的）→ 就用这条，
        // 不再搜索：已知确定的曲目永远比按名字重新找的可靠
        if (track.kwRid > 0) {
            val exact = RemoteSong(
                songId = "kw_${track.kwRid}",
                source = "kw",
                rid = track.kwRid,
                title = track.title,
                artist = track.artist,
                album = track.album,
                coverUrl = track.cover,
                duration = track.duration
            )
            kwMatchCache[track.id] = exact
            return exact
        }

        // 三级检索：歌名+歌手 → 只搜歌名 → 去掉括号后缀再搜
        // 导入歌单里带 "feat." / "(Live)" / 中文书名号的很多，一轮搜不到很常见。
        // 打分与淘汰规则全在 SongMatcher（纯函数，可单测）
        var best: RemoteSong? = null
        var bestScore = Int.MIN_VALUE
        for (q in SongMatcher.queries(track)) {
            val hits = try {
                KwSource.search(q, pageSize = 8)
            } catch (e: Exception) {
                emptyList()
            }
            for (h in hits) {
                val s = SongMatcher.score(h, track)
                if (s > bestScore) {
                    bestScore = s
                    best = h
                }
            }
            // 已经找到「歌名完全一致」的候选，没必要再降级检索
            if (bestScore >= SongMatcher.EXACT_TITLE_SCORE) break
        }

        // 低于阈值 = 歌名只是「有点像」，宁可不播也不播成别的歌
        val result = best?.takeIf { bestScore >= SongMatcher.ACCEPT_MIN_SCORE }
        if (result != null) kwMatchCache[track.id] = result else kwMissCache += track.id
        return result
    }

    /**
     * 曲目 → 网易云曲目（音源顺序里的第一级，按名字核对）。
     *
     * 与 [matchKw] 同一套 [SongMatcher] 打分淘汰规则，只是检索打在网易搜索上；
     * 结果转成 source="wy" 的 RemoteSong，取流交给 [ncmStreamOf]。
     */
    private suspend fun matchNcm(track: QsTrack): RemoteSong? {
        if (ncmMatchCache.size > 600) {
            ncmMatchCache.clear()
            ncmMissCache.clear()
        }
        ncmMatchCache[track.id]?.let { return it }
        if (track.id in ncmMissCache) return null
        if (SongMatcher.queries(track).isEmpty()) return null

        var best: RemoteSong? = null
        var bestScore = Int.MIN_VALUE
        for (q in SongMatcher.queries(track)) {
            val hits = try {
                NcmApi.search(session, q, limit = 8).map { it.toRemoteSong() }
            } catch (e: Exception) {
                emptyList()
            }
            for (h in hits) {
                val s = SongMatcher.score(h, track)
                if (s > bestScore) {
                    bestScore = s
                    best = h
                }
            }
            if (bestScore >= SongMatcher.EXACT_TITLE_SCORE) break
        }

        val result = best?.takeIf { bestScore >= SongMatcher.ACCEPT_MIN_SCORE }
        if (result != null) ncmMatchCache[track.id] = result else ncmMissCache += track.id
        return result
    }

    /** 网易搜索结果 → 在线曲目（songId/rid 都是网易 id，取流走 [ncmStreamOf]） */
    private fun com.whale.music.ncm.NcmSongDto.toRemoteSong() = RemoteSong(
        songId = "wy_$id",
        source = "wy",
        rid = id,
        title = title,
        artist = artist,
        album = album,
        coverUrl = CoverUrl.hd(coverUrl.orEmpty()),
        duration = durationMs
    )

    /**
     * 曲目 → B 站视频（最后一级兜底）。
     *
     * B 站没有曲库，只有视频，标题是长句，所以用 [BiliMatcher] 的放宽规则：
     * 标题必须含歌名，再按歌手 / 版本词 / 时长打分。宁缺毋滥，
     * 低于阈值照样跳过 —— 兜底不能兜成别的歌。
     */
    private fun matchBili(track: QsTrack): RemoteSong? {
        if (biliMatchCache.size > 600) {
            biliMatchCache.clear()
            biliMissCache.clear()
        }
        biliMatchCache[track.id]?.let { return it }
        if (track.id in biliMissCache) return null
        if (SongMatcher.queries(track).isEmpty()) return null

        var best: RemoteSong? = null
        var bestScore = Int.MIN_VALUE
        for (q in SongMatcher.queries(track)) {
            val hits = try {
                BiliSource.search(q)
            } catch (e: Exception) {
                emptyList()
            }
            for (h in hits) {
                val s = BiliMatcher.score(h, track)
                if (s > bestScore) {
                    bestScore = s
                    best = h
                }
            }
            // 已经能插队了就不用再降级检索
            if (bestScore >= BiliMatcher.TRUST_MIN_SCORE) break
        }

        // 只接受"可信"的命中：B 站已是最后兜底，但宁可不播也别播错
        val result = best?.takeIf { bestScore >= BiliMatcher.TRUST_MIN_SCORE }
        if (result != null) biliMatchCache[track.id] = result else biliMissCache += track.id
        return result
    }

    companion object {
        /** 播放中歌曲的 albumId 标记：酷我来源 */
        const val ALBUM_ID_KW = -1L

        /** 播放中歌曲的 albumId 标记：网易来源（rid 是网易 id，收藏/加歌单要按 wy 建键） */
        const val ALBUM_ID_WY = -2L

        /** 播放中歌曲的 albumId 标记：lx 自定义音源（rid 是脚本条目的稳定哈希） */
        const val ALBUM_ID_LX = -3L

        /** 播放中歌曲的 albumId 标记：B 站兜底（rid 是视频 aid） */
        const val ALBUM_ID_BILI = -4L

        /** 同时等所有启用音源的时间窗；过了这个时间先用当前最好的出声 */
        private const val COMPETE_WINDOW_MS = 1_800L

        /** 单个音源的最长等待时间；超时就当它这次没结果 */
        private const val SOURCE_TIMEOUT_MS = 6_000L

        /** 并行取源的并发上限，避免批量解析把平台接口打到风控 */
        private const val MAX_CONCURRENT_SOURCE_FETCHES = 12

        /** 网易取流负缓存 TTL：同一首 10 分钟内不再打网易 */
        private const val WY_MISS_TTL_MS = 10 * 60_000L

        /** B 站 CDN 只认桌面 Chrome UA；用手机 UA 会直接 403（下载也用这份） */
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }

    private fun coversOf(s: RemoteSong): Map<String, String> =
        if (s.coverUrl.isBlank()) emptyMap() else mapOf(s.rid.toString() to CoverUrl.hd(s.coverUrl))

    /**
     * 下载到系统音乐目录 Music/QLHMusic，完成后自动出现在音乐库「歌单」页。
     * @return 错误信息；null = 成功
     */
    suspend fun download(song: RemoteSong): String? = withContext(Dispatchers.IO) {
        // 网易源优先走官方下载接口：按档位点单（会员落无损 flac），比播放流稳；
        // 拿不到完整地址就回落原有的「播放链接」通道，保证照样能下。
        // lx 源不走网易接口（rid 体系不同），直接走播放链接通道。
        val direct = if (song.source == "wy") {
            runCatching {
                // 下载档位跟用户选的一致：选了无损就下 flac，选 128k 就下 128k
                NcmEapi.downloadUrl(
                    session, song.rid,
                    session.qualityLevel() ?: NcmEapi.autoLevel(session.isVip()),
                    song.duration
                )
            }.getOrNull()?.takeIf { !it.trial }
        } else null
        val url = direct?.url?.replaceFirst("http://", "https://")
            ?: (resolveUrl(song) ?: return@withContext "拿不到下载链接")
        // 兜底：任何非 http(s) 的地址都不拿来下载（曾经出现过字符串 "null"）
        if (!url.startsWith("http")) return@withContext "拿不到下载链接"
        val ext = when {
            (direct?.type ?: "").contains("flac", ignoreCase = true) ||
                url.contains("flac", ignoreCase = true) -> "flac"
            // B 站音频流是 m4a（AAC），按 mp3 存会误导播放器
            song.source == "bili" || url.contains("bilivideo") -> "m4a"
            else -> "mp3"
        }
        val mime = when (ext) {
            "flac" -> "audio/flac"
            "m4a" -> "audio/mp4"
            else -> "audio/mpeg"
        }
        val safeTitle = song.title.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val safeArtist = song.artist.replace(Regex("[\\\\/:*?\"<>|]"), "_")

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "$safeArtist - $safeTitle.$ext")
            put(MediaStore.Audio.Media.MIME_TYPE, mime)
            put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/QLHMusic")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val target = resolver.insert(
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values
        ) ?: return@withContext "创建下载文件失败"

        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                // B 站 CDN（bilivideo）校验请求头：桌面 UA + Referer，否则一律 403
                // （403 时 HttpURLConnection 抛的 FileNotFoundException 消息就是 URL）
                val host = runCatching { URL(url).host }.getOrNull().orEmpty()
                if (host.contains("bilibili") || host.contains("bilivideo")) {
                    setRequestProperty("User-Agent", DESKTOP_UA)
                    setRequestProperty("Referer", "https://www.bilibili.com/")
                } else {
                    setRequestProperty("User-Agent", "okhttp/4.9")
                }
            }
            conn.inputStream.use { input ->
                resolver.openOutputStream(target)?.use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                } ?: return@withContext "写入文件失败"
            }
            // 结束 pending，入库可见
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            resolver.update(target, values, null, null)
            // 保留下载前的原封面，避免下载后变成灰色占位图
            saveCover(song, target)
            // 立即触发媒体扫描，音乐库刷新即可见
            MediaScannerConnection.scanFile(context, arrayOf(target.toString()), arrayOf(mime), null)
            null
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            // 链接可能已经过期：清掉缓存，下次重试重新解析一条新鲜的
            resolvedCache.remove(song.songId)
            val reason = when (e) {
                is java.io.FileNotFoundException -> "音源拒绝下载（403/404），再点一次重试"
                else -> e.message ?: "网络异常"
            }
            "下载失败：$reason"
        }
    }

    /** 把在线封面存成本地 jpg，按 MediaStore 媒体 id 命名，冷启动可自动重建映射 */
    private fun saveCover(song: RemoteSong, mediaUri: android.net.Uri) {
        val coverUrl = CoverUrl.hd(song.coverUrl)
        if (coverUrl.isEmpty()) return
        val mediaId = try {
            android.content.ContentUris.parseId(mediaUri)
        } catch (e: Exception) {
            -1L
        }
        if (mediaId <= 0) return
        val dir = CoverResolver.downloadCoverDir() ?: return
        val file = File(dir, "$mediaId.jpg")
        try {
            val conn = (URL(coverUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            conn.inputStream.use { input ->
                file.outputStream().use { out -> input.copyTo(out) }
            }
            CoverResolver.registerDownloadCover(mediaId, file)
        } catch (e: Exception) {
            file.delete()
        }
    }
}
