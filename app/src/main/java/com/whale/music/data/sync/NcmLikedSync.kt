package com.whale.music.data.sync

import android.content.Context
import com.whale.music.data.dao.CustomPlaylistDao
import com.whale.music.data.model.CustomPlaylist
import com.whale.music.data.model.CustomPlaylistSong
import com.whale.music.ncm.NcmApi
import com.whale.music.ncm.NcmSession
import com.whale.music.ncm.NcmSongDto
import com.whale.music.util.PlayerDebugLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Syncs the logged-in NetEase Cloud "liked songs" playlist into a fixed
 * library playlist. Every sync replaces all rows (no duplicates, no leftovers).
 */
@Singleton
class NcmLikedSync @Inject constructor(
    private val session: NcmSession,
    private val dao: CustomPlaylistDao,
    @param:ApplicationContext private val context: Context
) {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var autoSyncJob: Job? = null
    private var autoSyncTriedThisProcess = false
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private var lastAttemptMs: Long = prefs.getLong(KEY_LAST_ATTEMPT, 0L)
    private var lastSuccessMs: Long = prefs.getLong(KEY_LAST_SUCCESS, 0L)
    private var lastFailed: Boolean = prefs.getBoolean(KEY_LAST_FAILED, false)

    /** 设置页「自动同步网易云收藏」开关，默认开启。 */
    private val _autoSyncEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_SYNC, true))
    val autoSyncEnabled: StateFlow<Boolean> = _autoSyncEnabled.asStateFlow()

    data class Result(
        val count: Int,
        val error: String? = null,
        val missing: Int = 0,
        val detail: String = ""
    ) {
        val ok: Boolean get() = error == null && count > 0
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SYNC, enabled).apply()
        _autoSyncEnabled.value = enabled
    }

    /**
     * 打开 App / 回到前台时的后台自动同步。失败不弹窗、不打断播放，
     * 只记一行调试日志；下一次回到前台（或手动同步）会重试。
     *
     * 每个进程第一次进入前台时强制检查一次（保留原来「冷启动补同步」的行为）；
     * 同一进程内之后回到前台，按持久化时间节流（成功 5 分钟 / 失败 1 分钟），
     * 进程被杀后时间仍在，避免频繁重启把网易接口打爆。
     */
    fun requestAutoSync() {
        if (!_autoSyncEnabled.value || !session.hasCookies()) return
        if (autoSyncJob?.isActive == true) return
        val firstAttemptThisProcess = !autoSyncTriedThisProcess
        autoSyncTriedThisProcess = true
        autoSyncJob = scope.launch {
            val result = runCatching { sync(force = firstAttemptThisProcess) }
                .getOrElse { Result(0, "network_failed") }
            when {
                result.error == null -> PlayerDebugLog.log("NcmSync", "自动同步完成：${result.count} 首")
                result.error != "throttled" && result.error != "not_logged_in" ->
                    PlayerDebugLog.log("NcmSync", "自动同步失败：${result.error}")
            }
        }
    }

    /**
     * Pull the whole liked playlist and write it into the library.
     * Returns the number of songs written, or an error message.
     */
    suspend fun sync(force: Boolean = false): Result = withContext(Dispatchers.IO) {
        mutex.withLock {
            val now = System.currentTimeMillis()
            // 成功后的自动刷新间隔，以及失败后 1 分钟的重试间隔；
            // 时间都落盘，进程重启后仍能节流 / 重试。
            if (!force) {
                val interval = if (lastFailed) AUTO_SYNC_RETRY_MS else AUTO_SYNC_INTERVAL_MS
                if (lastAttemptMs > 0L && now - lastAttemptMs < interval) {
                    return@withLock Result(0, "throttled")
                }
            }
            if (!session.hasCookies()) {
                return@withLock Result(0, "not_logged_in")
            }
            val uid = session.profile.value?.userId
                ?: session.refreshProfile()?.userId
            if (uid == null) {
                recordAttempt(success = false)
                return@withLock Result(0, "profile_failed")
            }
            val fetch = runCatching { NcmApi.likedSongsDetailed(session, uid) }.getOrElse {
                recordAttempt(success = false)
                return@withLock Result(0, "network_failed")
            }
            val songs = fetch.songs
            if (songs.isEmpty()) {
                recordAttempt(success = false)
                return@withLock Result(0, "empty")
            }
            writeLocked(songs)
            recordAttempt(success = true)
            Result(songs.size, missing = fetch.missing, detail = fetch.diagnostics())
        }
    }

    /** Write an already-fetched list (used by loadLiked to avoid a second request). */
    suspend fun save(songs: List<NcmSongDto>): Result = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (songs.isEmpty()) return@withLock Result(0, "empty")
            writeLocked(songs)
            recordAttempt(success = true)
            Result(songs.size)
        }
    }

    private fun recordAttempt(success: Boolean) {
        val now = System.currentTimeMillis()
        lastAttemptMs = now
        lastFailed = !success
        if (success) lastSuccessMs = now
        prefs.edit()
            .putLong(KEY_LAST_ATTEMPT, now)
            .putLong(KEY_LAST_SUCCESS, lastSuccessMs)
            .putBoolean(KEY_LAST_FAILED, lastFailed)
            .apply()
    }

    /**
     * 把一首歌的「喜欢」写回网易云，并**就地**补/删同步歌单里的那一行 ——
     * 这样爱心立刻跟手变化，不用等下次全量同步。
     *
     * 只动一行是刻意的：全量 sync() 会把整张红心歌单重拉一遍，
     * 用户每点一次爱心就拉几千首太浪费。
     */
    suspend fun setLiked(
        songId: Long,
        liked: Boolean,
        title: String,
        artist: String,
        album: String,
        coverUrl: String,
        durationMs: Long
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!session.hasCookies()) return@withLock false
            val ok = runCatching { NcmApi.like(session, songId, liked) }.getOrDefault(false)
            if (!ok) return@withLock false

            val existing = dao.playlistByKind(CustomPlaylist.KIND_NCM_SYNC)
            val pid = existing?.id ?: if (liked) {
                dao.insertPlaylist(
                    CustomPlaylist(
                        name = CustomPlaylist.NCM_SYNC_NAME,
                        coverUrl = coverUrl,
                        kind = CustomPlaylist.KIND_NCM_SYNC,
                        source = "netease"
                    )
                )
            } else {
                return@withLock true // 歌单都还不存在，取消就没什么可删的
            }
            val key = CustomPlaylistSong.extKey("ncm", songId.toString())
            if (liked) {
                dao.insertSong(
                    CustomPlaylistSong(
                        playlistId = pid,
                        songKey = key,
                        title = title,
                        artist = artist,
                        album = album,
                        coverUrl = coverUrl,
                        duration = durationMs,
                        position = 0
                    )
                )
            } else {
                dao.removeSong(pid, key)
            }
            true
        }
    }

    private suspend fun writeLocked(songs: List<NcmSongDto>) {
        val existing = dao.playlistByKind(CustomPlaylist.KIND_NCM_SYNC)
        val pid = existing?.id ?: dao.insertPlaylist(
            CustomPlaylist(
                name = CustomPlaylist.NCM_SYNC_NAME,
                coverUrl = songs.firstOrNull()?.coverUrl.orEmpty(),
                kind = CustomPlaylist.KIND_NCM_SYNC,
                source = "netease"
            )
        )
        val rows = songs.mapIndexed { index, s ->
            CustomPlaylistSong(
                playlistId = pid,
                songKey = CustomPlaylistSong.extKey("ncm", s.id.toString()),
                title = s.title,
                artist = s.artist,
                album = s.album,
                coverUrl = s.coverUrl.orEmpty(),
                duration = s.durationMs,
                position = index
            )
        }
        dao.replaceSongs(pid, rows)
        dao.setCover(pid, songs.firstOrNull()?.coverUrl.orEmpty())
    }

    private companion object {
        const val PREFS = "whale_ncm_sync"
        const val KEY_AUTO_SYNC = "liked_auto_sync"
        const val KEY_LAST_ATTEMPT = "liked_last_attempt"
        const val KEY_LAST_SUCCESS = "liked_last_success"
        const val KEY_LAST_FAILED = "liked_last_failed"

        /** 自动同步成功后的最小间隔 */
        const val AUTO_SYNC_INTERVAL_MS = 5 * 60_000L

        /** 自动同步失败后的重试间隔 */
        const val AUTO_SYNC_RETRY_MS = 60_000L
    }
}
