package com.whale.music.data.sync

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.whale.music.data.model.QsTrack
import com.whale.music.data.model.RemoteSong
import com.whale.music.data.model.Song
import com.whale.music.data.remote.RemoteMusicController
import com.whale.music.data.remote.SongMatcher
import com.whale.music.ncm.NcmApi
import com.whale.music.ncm.NcmSession
import com.whale.music.player.MusicPlayerManager
import com.whale.music.util.PlayerDebugLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * 把 Whale 的听歌记录写回网易云。
 *
 * 网易云官方客户端 / 当前网页端已经在用 clientlog EAPI 做听歌打卡，
 * 旧的 `weapi /feedback/weblog` 虽然返回 success，却不会计入任何统计
 * （参考 [com.whale.music.ncm.NcmEapi.scrobble] 的注释）。这里负责：
 *  1. 只统计真实播放时间，暂停、拖动进度、循环切歌都不虚增；
 *  2. 一首歌听够门槛（30 秒；短歌为一半）后，在切歌时上报实际听歌秒数；
 *  3. 非网易源的歌（酷我 / 本地 / B 站等）先按「歌名 + 歌手 + 时长」严格匹配
 *     网易云 id，匹配不到就放弃，绝不把同名异曲记到账号上。
 *
 * 上报完全在后台进行，失败也不影响播放。
 */
@Singleton
class NcmScrobbleTracker @Inject constructor(
    @ApplicationContext context: Context,
    private val player: MusicPlayerManager,
    private val ncmSession: NcmSession,
    private val likedCatalog: LikedCatalog
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val netMutex = Mutex()
    private val resolvedIds = ConcurrentHashMap<String, Long>()

    private var started = false

    // 以下状态只在主线程读写（combine 在主线程收集）
    private var currentSong: Song? = null
    private var currentKey: String = ""
    private var currentDurationMs: Long = 0L
    private var playedMs: Long = 0L
    private var lastPositionMs: Long = 0L
    private var lastTickAtMs: Long = 0L
    private var wasPlaying: Boolean = false

    private data class Sample(
        val song: Song?,
        val isPlaying: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val nowMs: Long = SystemClock.elapsedRealtime()
    )

    fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        _enabled.value = enabled
        if (!enabled) {
            // 关掉时清空当前这一遍的累计，避免重新打开后把关闭期间听的时长补报上去
            mainScope.launch { finishCurrent(SystemClock.elapsedRealtime(), addTail = false) }
        }
    }

    /** 由播放服务启动；重复调用无副作用。 */
    fun start() {
        if (started) return
        started = true
        mainScope.launch {
            combine(
                player.currentSong,
                player.isPlaying,
                player.currentPosition,
                player.duration
            ) { song, playing, position, duration ->
                Sample(song, playing, position, duration)
            }.collect(::onSample)
        }
    }

    private fun onSample(sample: Sample) {
        val song = sample.song
        if (song == null) {
            finishCurrent(sample.nowMs)
            return
        }

        val key = "${song.id}|${song.albumId}"
        if (currentSong == null || key != currentKey) {
            finishCurrent(sample.nowMs)
            startSession(song, key, sample)
            return
        }

        val durationMs = sample.durationMs.takeIf { it > 0L } ?: currentDurationMs
        if (durationMs > currentDurationMs) currentDurationMs = durationMs
        val elapsed = (sample.nowMs - lastTickAtMs).coerceAtLeast(0L)

        if (sample.isPlaying) {
            if (!wasPlaying) {
                // 暂停后继续：中间停顿不算听歌时间
                lastPositionMs = sample.positionMs
                lastTickAtMs = sample.nowMs
                wasPlaying = true
                return
            }

            val delta = sample.positionMs - lastPositionMs
            val maxNormalDelta = elapsed + SEEK_TOLERANCE_MS
            if (delta in 0..maxNormalDelta) {
                // 正常播放：按音频实际推进计，缓冲 / 卡住时不会虚增
                playedMs += delta
            } else {
                // 拖动进度或循环回到开头：只计两次采样间实际经过的时间
                playedMs += elapsed.coerceAtMost(SEEK_TOLERANCE_MS * 2)
                if (delta < 0L && currentDurationMs > 0L &&
                    playedMs >= currentDurationMs - 1_500L
                ) {
                    // 单曲循环：上一遍已经放完，按一次播放上报后重新累积
                    finishCurrent(sample.nowMs, addTail = false)
                    startSession(song, key, sample)
                    return
                }
            }
            lastPositionMs = sample.positionMs
            lastTickAtMs = sample.nowMs
        } else {
            if (wasPlaying) {
                // 刚暂停 / 播完：补上最后一次采样后的进度
                val delta = (sample.positionMs - lastPositionMs).coerceAtLeast(0L)
                if (delta <= elapsed + SEEK_TOLERANCE_MS) playedMs += delta
                wasPlaying = false
                if (currentDurationMs > 0L &&
                    sample.positionMs >= currentDurationMs - 1_500L
                ) {
                    // 队列播完，或暂停在结尾
                    finishCurrent(sample.nowMs, addTail = false)
                    return
                }
            }
            lastPositionMs = sample.positionMs
            lastTickAtMs = sample.nowMs
        }
    }

    private fun startSession(song: Song, key: String, sample: Sample) {
        currentSong = song
        currentKey = key
        currentDurationMs = sample.durationMs.takeIf { it > 0L }
            ?: song.duration.coerceAtLeast(0L)
        playedMs = 0L
        lastPositionMs = sample.positionMs
        lastTickAtMs = sample.nowMs
        wasPlaying = sample.isPlaying
    }

    private fun finishCurrent(nowMs: Long, addTail: Boolean = true) {
        val song = currentSong ?: return
        if (addTail && wasPlaying) {
            playedMs += (nowMs - lastTickAtMs).coerceIn(0L, SEEK_TOLERANCE_MS)
        }
        val durationMs = currentDurationMs.takeIf { it > 0L } ?: song.duration
        if (playedMs >= NcmScrobblePolicy.thresholdMs(durationMs)) {
            report(song, playedMs, durationMs)
        }

        currentSong = null
        currentKey = ""
        currentDurationMs = 0L
        playedMs = 0L
        lastPositionMs = 0L
        lastTickAtMs = 0L
        wasPlaying = false
    }

    private fun report(song: Song, played: Long, durationMs: Long) {
        if (!_enabled.value || !ncmSession.hasCookies()) return
        val seconds = NcmScrobblePolicy.reportSeconds(played, durationMs)
        ioScope.launch {
            netMutex.withLock {
                if (!_enabled.value || !ncmSession.hasCookies()) return@withLock
                val id = resolveNcmId(song) ?: run {
                    PlayerDebugLog.log(
                        "NcmScrobble",
                        "未匹配到网易歌曲，跳过：${song.title} - ${song.artist}"
                    )
                    return@withLock
                }
                val ok = runCatching {
                    NcmApi.scrobble(ncmSession, id, seconds)
                }.getOrDefault(false)
                PlayerDebugLog.log(
                    "NcmScrobble",
                    "${if (ok) "已同步" else "上报失败"}：${song.title} · ${seconds}s · ncm#$id"
                )
                if (!ok) Log.w(TAG, "scrobble failed id=$id seconds=$seconds")
            }
        }
    }

    /**
     * 网易源直接取 id（[RemoteMusicController.ALBUM_ID_WY]）；
     * 其他来源先查已同步的红心表，再按歌名 + 歌手严格搜索。
     * 搜索结果必须通过 [SongMatcher]，宁可漏记也不记错。
     */
    private suspend fun resolveNcmId(song: Song): Long? {
        if (song.albumId == RemoteMusicController.ALBUM_ID_WY && song.id > 0L) {
            return song.id
        }
        if (song.title.isBlank()) return null

        val cacheKey = "${song.title}\u0000${song.artist}\u0000${song.album}\u0000${song.duration}"
        resolvedIds[cacheKey]?.let { return it.takeIf { id -> id > 0L } }

        val variants = SongKey.variants(song.title, song.artist)
        val likedId = likedCatalog.rows.value.firstOrNull { row ->
            row.songKey.startsWith("ext_ncm_") &&
                SongKey.variants(row.title, row.artist).any { it in variants } &&
                (row.duration <= 0L || song.duration <= 0L ||
                    abs(row.duration - song.duration) <= SongMatcher.DURATION_MAX_DIFF_MS)
        }?.songKey?.removePrefix("ext_ncm_")?.toLongOrNull()
        if (likedId != null) {
            resolvedIds[cacheKey] = likedId
            return likedId
        }

        val keyword = listOf(song.title, song.artist)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        val hits = runCatching { NcmApi.search(ncmSession, keyword, limit = 10) }
            .getOrNull()
            .orEmpty()
        val track = QsTrack(
            id = "scrobble",
            title = song.title,
            artist = song.artist,
            album = song.album,
            cover = "",
            duration = song.duration
        )
        val candidates = hits.map { d ->
            RemoteSong(
                songId = "wy_${d.id}",
                source = "wy",
                rid = d.id,
                title = d.title,
                artist = d.artist,
                album = d.album,
                coverUrl = d.coverUrl.orEmpty(),
                duration = d.durationMs
            )
        }
        val id = SongMatcher.pickBest(candidates, track)?.first?.rid
        resolvedIds[cacheKey] = id ?: -1L
        return id
    }

    private companion object {
        const val TAG = "NcmScrobble"
        const val PREFS = "whale_ncm_sync"
        const val KEY_ENABLED = "scrobble_enabled"

        /** 采样间隔约 500ms；留一点调度抖动，避免把正常播放误判成拖动。 */
        const val SEEK_TOLERANCE_MS = 1_500L
    }
}

/**
 * 听歌打卡门槛与上报秒数的纯计算，便于单测。
 */
internal object NcmScrobblePolicy {
    /** 至少听 30 秒；短于 60 秒的歌至少听一半。 */
    private const val MIN_PLAY_MS = 30_000L

    fun thresholdMs(durationMs: Long): Long {
        if (durationMs <= 0L) return MIN_PLAY_MS
        return minOf(MIN_PLAY_MS, durationMs / 2).coerceAtLeast(1_000L)
    }

    fun reportSeconds(playedMs: Long, durationMs: Long): Int {
        var ms = playedMs.coerceAtLeast(0L)
        if (durationMs > 0L) ms = minOf(ms, durationMs)
        return (ms / 1000L).toInt().coerceAtLeast(1)
    }
}
