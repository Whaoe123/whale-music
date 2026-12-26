package com.whale.music.player

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.whale.music.data.model.Song
import com.whale.music.data.repository.MusicRepository
import com.whale.music.data.sync.SongKey
import com.whale.music.util.CoverResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * UI 面向的 MediaController 门面。
 *
 * 播放器本身位于 [MusicPlayerService]，因此 Activity 销毁后播放不会中断。
 */
@Singleton
class MusicPlayerManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val repository: MusicRepository,
    private val playbackMemory: com.whale.music.data.local.PlaybackMemory
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingActions = mutableListOf<(MediaController) -> Unit>()
    private val pendingLock = Any()

    /**
     * 当前队列长度（跨线程可见）。hasQueue() 可能在任意线程被调用，
     * 不能直接摸 MediaController —— Media3 要求所有 Player 方法都必须在主线程。
     */
    @Volatile
    private var queueCount = 0
    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var progressJob: Job? = null
    private var prefetchJob: Job? = null

    /**
     * 服务侧真实播放器（仅主线程使用）。
     *
     * 歌词元数据和后台补齐的队列项必须直接改在这里，不能走
     * MediaController.replaceMediaItem：Media3 的 MediaController 会在本地同步替换队列，
     * 在单曲循环 / 随机播放时把本地“当前项”索引算错，导致歌词、封面在两首歌之间
     * 来回切换（界面看起来就是高频闪屏）。真实播放器的索引由 MediaSession 正常广播回来。
     */
    @Volatile
    private var servicePlayer: Player? = null

    fun attachServicePlayer(player: Player?) {
        servicePlayer = player
    }

    private var playlist: List<Song> = emptyList()
    private var songsById: Map<String, Song> = emptyMap()
    private val coverUrls = mutableMapOf<String, String>()

    /** 播放过但拿不到声音的曲目（链接失效等），同一次队列里不再回头试 */
    private val failedMediaIds = mutableSetOf<String>()

    /** 当前歌词（播放页加载后推入）；当前行写进媒体元数据 subtitle → 通知第二行/锁屏显示 */
    private var lyricLines: List<com.whale.music.data.remote.LyricLine> = emptyList()

    /** 上次推送的歌词行（防重复 replaceMediaItem） */
    private var lastPushedLyric: String? = null

    /**
     * 播放页推入歌词：进度循环据此把「当前行」刷进媒体元数据。
     * 推空列表 = 清掉上一首的歌词残留。
     */
    fun setLyricLines(lines: List<com.whale.music.data.remote.LyricLine>) {
        lyricLines = lines
        lastPushedLyric = null
        com.whale.music.util.PlayerDebugLog.log(
            "Lyric",
            "setLyricLines n=${lines.size}" +
                (lines.firstOrNull()?.let { " first=${it.timeMs}ms ${it.text.take(16)}" } ?: "")
        )
        // 立刻按当前位置推一次（没歌词时会把上一首的残留清掉）
        controller?.let { syncProgress(it) }
    }

    /** 占位曲目后台解析中：每秒重查一次，最多等 30 秒（解析是每批 6 首并发跑的） */
    private var skipWaitJob: Job? = null
    private var skipWaitAttempts = 0

    /**
     * 占位曲目（在线歌尚未解析出链接，uri 为空）或解析后又失效的曲目播不了：
     * 从当前下标往后找第一首能播的；整队都播不了就停住，别在错误里打转。
     *
     * 两个关键分支（都是「歌放完不自动下一首」的元凶）：
     * 1. **后面还有占位在解析** → 不立刻停，等 1 秒重查，解析完成自动续上；
     * 2. **链接失效出错后** → 播放器停在 IDLE，`seekTo` 只改目标不会开播，
     *    必须补 `prepare()` 才会真的继续播下一首。
     */
    private fun skipUnresolved(mediaController: MediaController, recheck: Boolean = false) {
        if (!mediaController.isConnected || mediaController.mediaItemCount == 0) return
        if (!recheck) {
            skipWaitAttempts = 0
            skipWaitJob?.cancel()
        }
        var index = mediaController.currentMediaItemIndex.coerceAtLeast(0)
        var guard = 0
        var hasPending = false
        while (index < mediaController.mediaItemCount && guard++ < mediaController.mediaItemCount) {
            val id = mediaController.getMediaItemAt(index).mediaId
            val song = songsById[id]
            val playable = song != null && song.uri.isNotBlank() && id !in failedMediaIds
            if (playable) break
            // 空 uri 且没被判死的 = 后台正在解析的占位曲
            if (song != null && song.uri.isBlank() && id !in failedMediaIds) hasPending = true
            index++
        }
        if (index >= mediaController.mediaItemCount) {
            if (hasPending && skipWaitAttempts < SKIP_WAIT_MAX_ATTEMPTS) {
                scheduleSkipRecheck(mediaController)
                return
            }
            mediaController.pause()
            return
        }
        if (index != mediaController.currentMediaItemIndex) {
            mediaController.seekTo(index, 0L)
        }
        // 出错后播放器在 IDLE：seekTo 只是改目标，补 prepare 才会从目标续播
        if (mediaController.playbackState == Player.STATE_IDLE) {
            mediaController.prepare()
        }
    }

    /** 1 秒后重查一次占位解析进度；用户手动暂停了就不越权续播 */
    private fun scheduleSkipRecheck(mediaController: MediaController) {
        skipWaitAttempts++
        skipWaitJob?.cancel()
        skipWaitJob = scope.launch {
            delay(1_000)
            if (controller !== mediaController || !mediaController.isConnected) return@launch
            if (!mediaController.playWhenReady) return@launch
            skipUnresolved(mediaController, recheck = true)
        }
    }

    /**
     * 渐进解析完成后，把队列里的占位曲目（空 uri）原地换成可播放版本。
     * 按下标定位：汽水→酷我匹配后 song.id 会变，按 id 对不上。
     */
    fun replaceQueueItem(
        index: Int,
        song: Song,
        covers: Map<String, String> = emptyMap(),
        retriesLeft: Int = 6
    ) {
        if (song.uri.isBlank() || index !in playlist.indices) return
        val current = playlist[index]
        when {
            current.uri.isBlank() -> {
                // 占位 → 原地换成可播放版本（本地状态先更新，控制器随后同步）
                playlist = playlist.toMutableList().also { it[index] = song }
                songsById = songsById - current.id.toString() + (song.id.toString() to song)
                coverUrls.putAll(covers)
                failedMediaIds.remove(song.id.toString())
            }
            current != song -> return // 已是别的可播放曲目，不覆盖
            // current == song：重试路径，本地已更新，只补控制器同步
        }
        withController { mediaController ->
            // 直接改服务侧播放器：MediaController.replaceMediaItem 在单曲循环/随机
            // 播放时会算错本地当前索引（备注见 servicePlayer 字段）
            val target = servicePlayer ?: mediaController
            if (index >= target.mediaItemCount) {
                // 大列表（>150 首）的 MediaItem 还在后台铺设：稍后重试同步控制器
                if (retriesLeft > 0) {
                    scope.launch {
                        delay(200)
                        replaceQueueItem(index, song, covers, retriesLeft - 1)
                    }
                }
                return@withController
            }
            target.replaceMediaItem(index, toMediaItem(song))
            schedulePrefetch(mediaController)
        }
    }

    /** 收藏网络歌时取封面用（mediaId = 平台原始 id） */
    fun coverUrlFor(mediaId: String): String? = coverUrls[mediaId]
    private var lastPersistedPosition = 0L
    /** 上次写入开机快照的曲目 key，避免进度循环里重复写盘 */
    private var lastStartupKey = ""

    private val prefs = context.getSharedPreferences("ohmusic_prefs", Context.MODE_PRIVATE)

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    /** 当前封面（本地取 MediaStore，在线取解析出的封面 URL）— 播放页/背景统一使用 */
    private val _artwork = MutableStateFlow<Any?>(null)
    val artwork: StateFlow<Any?> = _artwork.asStateFlow()

    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress.asStateFlow()

    private val _currentPosition = MutableStateFlow(0L)
    val currentPosition: StateFlow<Long> = _currentPosition.asStateFlow()

    private val _duration = MutableStateFlow(0L)
    val duration: StateFlow<Long> = _duration.asStateFlow()

    private val _playMode = MutableStateFlow(
        PlayMode.entries.getOrElse(prefs.getInt("play_mode", 0)) { PlayMode.SEQUENCE }
    )
    val playMode: StateFlow<PlayMode> = _playMode.asStateFlow()

    // ───────── 定时关闭（睡眠定时） ─────────

    private val _sleepTimer = MutableStateFlow<SleepTimerState>(SleepTimerState.Off)
    val sleepTimer: StateFlow<SleepTimerState> = _sleepTimer.asStateFlow()
    private var sleepTimerJob: Job? = null

    private val controllerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val mediaController = controller ?: return
            if (!mediaController.isConnected || mediaItem == null) return
            val position = if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                mediaController.currentPosition.coerceAtLeast(0L)
            } else {
                0L
            }
            persistCurrentMedia(mediaItem.mediaId, position)
            // 占位曲目（在线歌还没解析出链接）播不了：自动让路到下一首能播的
            skipUnresolved(mediaController)
            // 定时关闭「播完当前歌曲」：自动切歌 / 单曲循环的那一下暂停，别让下一首出声
            if (_sleepTimer.value == SleepTimerState.EndOfTrack &&
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
            ) {
                stopPlaybackForSleepTimer(SLEEP_END_OF_TRACK_MESSAGE)
            }
            schedulePrefetch(mediaController)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            // 单曲循环 / 自动连播时 Media3 也会走位置跳变，兜底处理一遍
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION &&
                _sleepTimer.value == SleepTimerState.EndOfTrack
            ) {
                stopPlaybackForSleepTimer(SLEEP_END_OF_TRACK_MESSAGE)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // 队列自然播完（STATE_ENDED）播放器已经停了，定时状态跟着收掉
            if (playbackState == Player.STATE_ENDED &&
                _sleepTimer.value == SleepTimerState.EndOfTrack
            ) {
                cancelSleepTimer()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // 链接失效 / 拿不到声音：记下来，本次队列里不再回头
            val mediaController = controller ?: return
            if (!mediaController.isConnected) return
            mediaController.currentMediaItem?.mediaId?.let { failedMediaIds += it }
            skipUnresolved(mediaController)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val mediaController = controller ?: return
            if (mediaController.isConnected && !isPlaying && mediaController.mediaItemCount > 0) {
                persistPosition(mediaController.currentPosition.coerceAtLeast(0L))
            } else if (mediaController.isConnected && isPlaying) {
                // 缓冲结束、真正开始出声后再启动预缓存，别和当前歌抢带宽
                schedulePrefetch(mediaController)
            }
        }

        override fun onEvents(player: Player, events: Player.Events) {
            syncState(player)
        }
    }

    /** 首帧后或首次播放操作时再连接 Service，避免播放器初始化阻塞冷启动关键路径。 */
    fun connect() {
        ensureController()
    }

    private fun ensureController() {
        if (controller?.isConnected == true || controllerFuture != null) return

        val future = MediaController.Builder(
            context,
            SessionToken(context, ComponentName(context, MusicPlayerService::class.java))
        ).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                try {
                    val connectedController = future.get()
                    controller = connectedController
                    connectedController.addListener(controllerListener)
                    applyPlayMode(connectedController)
                    syncState(connectedController)
                    synchronized(pendingLock) {
                        pendingActions.toList().also { pendingActions.clear() }
                    }.forEach { runCatching { it(connectedController) } }
                    scope.launch { restorePlaylistIfNeeded(connectedController) }
                } catch (error: Exception) {
                    controllerFuture = null
                    Log.e(TAG, "连接播放服务失败", error)
                }
            },
            ContextCompat.getMainExecutor(context)
        )
    }

    fun setPlaylist(
        songs: List<Song>,
        startIndex: Int = 0,
        extraCovers: Map<String, String> = emptyMap(),
        startPositionMs: Long = 0L
    ) {
        if (songs.isEmpty()) return
        playlist = songs
        queueCount = songs.size
        songsById = songs.associateBy { it.id.toString() }
        failedMediaIds.clear()
        skipWaitJob?.cancel()
        skipWaitAttempts = 0
        coverUrls.putAll(extraCovers)
        val safeIndex = startIndex.coerceIn(songs.indices)
        val snapshot = songs.toList()
        // 首曲也要进快照 key（onMediaItemTransition 在从头播时不一定触发）
        snapshot.getOrNull(safeIndex)?.let {
            lastStartupKey = SongKey.keyOf(it.title, it.artist)
        }

        if (songs.size <= LARGE_QUEUE_THRESHOLD) {
            persistQueue(snapshot, safeIndex, startPositionMs)
            withController { mediaController ->
                mediaController.setMediaItems(snapshot.map(::toMediaItem), safeIndex, startPositionMs)
                applyPlayMode(mediaController)
                mediaController.prepare()
                mediaController.play()
                schedulePrefetch(mediaController)
            }
        } else {
            // 大列表：MediaItem 构建与持久化移到后台，避免主线程卡顿导致点歌迟钝
            scope.launch {
                val items = withContext(Dispatchers.Default) {
                    snapshot.map(::toMediaItem)
                }
                withContext(Dispatchers.Default) { persistQueue(snapshot, safeIndex, startPositionMs) }
                withController { mediaController ->
                    mediaController.setMediaItems(items, safeIndex, startPositionMs)
                    applyPlayMode(mediaController)
                    mediaController.prepare()
                    mediaController.play()
                    schedulePrefetch(mediaController)
                }
            }
        }
    }

    /**
     * 追加歌曲到当前队列末尾（不打断播放）
     * 用于在线歌曲渐进解析：先播当前首，其余解析完成后追加
     */
    fun appendToQueue(songs: List<Song>, extraCovers: Map<String, String> = emptyMap()) {
        if (songs.isEmpty()) return
        val existing = songsById.keys
        val fresh = songs.filter { it.id.toString() !in existing }
        if (fresh.isEmpty()) return
        playlist = playlist + fresh
        queueCount += fresh.size
        songsById = songsById + fresh.associateBy { it.id.toString() }
        coverUrls.putAll(extraCovers)
        withController { mediaController ->
            mediaController.addMediaItems(fresh.map(::toMediaItem))
            applyPlayMode(mediaController)
            schedulePrefetch(mediaController)
        }
    }

    /** 删除本地文件后把这首歌从播放队列里摘掉，避免播到已被删除的文件 */
    fun removeFromQueue(songId: Long) {
        val key = songId.toString()
        playlist = playlist.filterNot { it.id == songId }
        if (queueCount > 0) queueCount--
        songsById = songsById - key
        coverUrls.remove(key)
        withController { player ->
            // 同理：移除当前项也走服务侧播放器，避免控制器本地索引错位
            val target = servicePlayer ?: player
            for (i in 0 until target.mediaItemCount) {
                if (target.getMediaItemAt(i).mediaId == key) {
                    target.removeMediaItem(i)
                    break
                }
            }
            schedulePrefetch(player)
        }
    }

    fun play(song: Song, songs: List<Song> = playlist, extraCovers: Map<String, String> = emptyMap()) {
        if (songs.isEmpty()) return
        // 手动播本地/酷我歌曲：清掉汽水上下文与开机快照，避免冷启动把用户点的歌覆盖回去
        playbackMemory.clearQishui()
        playbackMemory.clearStartupSnapshot()
        val index = songs.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
        setPlaylist(songs, index, extraCovers)
    }

    fun togglePlay() = withController { player ->
        // 链接失效停在 IDLE 时 play() 只改开关不发声，先 prepare 拉起来
        if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount > 0) player.prepare()
        if (player.isPlaying) player.pause() else player.play()
    }

    fun next() = withController { player ->
        if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
        } else if (player.mediaItemCount > 0 && _playMode.value == PlayMode.SEQUENCE) {
            player.seekToDefaultPosition(0)
        }
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    fun previous() = withController { player ->
        if (player.currentPosition > PREVIOUS_RESTART_THRESHOLD_MS) {
            player.seekTo(0)
        } else if (player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
        } else if (player.mediaItemCount > 0 && _playMode.value == PlayMode.SEQUENCE) {
            player.seekToDefaultPosition(player.mediaItemCount - 1)
        }
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    fun seekTo(fraction: Float) = withController { player ->
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return@withController
        player.seekTo((fraction.coerceIn(0f, 1f) * duration).toLong())
        syncProgress(player)
    }

    /** 按毫秒定位（恢复上次进度用） */
    fun seekToMs(ms: Long) = withController { player ->
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        val target = if (duration != null) ms.coerceIn(0L, duration) else ms.coerceAtLeast(0L)
        player.seekTo(target)
        syncProgress(player)
    }

    /**
     * 当前是否已有可播队列（自动播放前先判断，避免抢用户的手动操作）。
     * 读线程安全计数，不在调用线程上摸 MediaController（Media3 只允许主线程）。
     */
    fun hasQueue(): Boolean = queueCount > 0

    /** 播放队列快照（播放页「更多」用） */
    fun queueSnapshot(): List<Song> = playlist

    /** 跳到队列第 index 首 */
    fun playAt(index: Int) = withController { player ->
        if (index in playlist.indices) player.seekToDefaultPosition(index)
    }

    /** 在设置里开启「预缓存后续歌曲」后，立刻按当前队列补一次预缓存 */
    fun refreshPrefetch() = withController(::schedulePrefetch)

    /**
     * 刷新后续歌曲的预缓存。
     *
     * 稍作防抖：批量解析时队列占位会被一首首替换，立刻重启预缓存会反复打断下载。
     * 真正开始下载后，预缓存器自己会按顺序把后面几首写进播放缓存。
     */
    private fun schedulePrefetch(mediaController: MediaController) {
        prefetchJob?.cancel()
        if (!PlaybackPrefs.prefetchEnabled.value) {
            AudioPrefetcher.clear()
            return
        }
        prefetchJob = scope.launch {
            delay(PREFETCH_DEBOUNCE_MS)
            if (!PlaybackPrefs.prefetchEnabled.value) {
                AudioPrefetcher.clear()
                return@launch
            }
            if (!mediaController.isConnected || mediaController.mediaItemCount == 0) return@launch
            // 用户已暂停就不新开下载；下次真正开始播放时 onIsPlayingChanged 会再调度
            if (!mediaController.playWhenReady) return@launch
            val current = mediaController.currentMediaItemIndex
            if (current !in playlist.indices) return@launch
            val indices = LinkedHashSet<Int>()
            // 随机模式下正的下一首不是下标 +1，先用播放器给出的下一首
            val next = mediaController.nextMediaItemIndex
            if (next in playlist.indices && next != current) indices += next
            var i = current + 1
            while (i < playlist.size && indices.size < PlaybackPrefs.PREFETCH_COUNT) {
                indices += i
                i++
            }
            val urls = indices.mapNotNull { idx ->
                playlist.getOrNull(idx)?.uri?.takeIf { it.startsWith("http") }
            }.distinct()
            if (urls.isEmpty()) AudioPrefetcher.clear()
            else AudioPrefetcher.prefetch(context, urls)
        }
    }

    fun togglePlayMode() {
        _playMode.value = nextPlayMode(_playMode.value)
        prefs.edit { putInt("play_mode", _playMode.value.ordinal) }
        withController(::applyPlayMode)
    }

    /**
     * 定时关闭：从现在起 [durationMs] 后暂停播放。
     *
     * 倒计时按真实时间走（中途暂停也照常计时）；到点只 pause，
     * 不退出 App、不清空队列，醒来点播放可以接着听。
     */
    fun setSleepTimer(durationMs: Long) {
        if (durationMs <= 0L) return
        sleepTimerJob?.cancel()
        val deadline = SystemClock.elapsedRealtime() + durationMs
        _sleepTimer.value = SleepTimerState.Countdown(durationMs, durationMs)
        sleepTimerJob = scope.launch {
            while (true) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0L) {
                    sleepTimerJob = null
                    _sleepTimer.value = SleepTimerState.Off
                    withController { it.pause() }
                    showSleepTimerToast(SLEEP_TIMED_MESSAGE)
                    break
                }
                _sleepTimer.value = SleepTimerState.Countdown(remaining, durationMs)
                delay(minOf(SLEEP_TICK_MS, remaining))
            }
        }
    }

    /** 定时 [minutes] 分钟后暂停播放（1..720 分钟） */
    fun setSleepTimerMinutes(minutes: Int) {
        if (minutes in 1..MAX_SLEEP_MINUTES) setSleepTimer(minutes * 60_000L)
    }

    /** 播完当前歌曲（含单曲循环的一遍）后暂停播放 */
    fun setSleepTimerEndOfTrack() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimer.value = SleepTimerState.EndOfTrack
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimer.value = SleepTimerState.Off
    }

    private fun stopPlaybackForSleepTimer(message: String) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimer.value = SleepTimerState.Off
        withController { it.pause() }
        showSleepTimerToast(message)
    }

    private fun showSleepTimerToast(message: String) {
        runCatching { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
    }

    fun release() {
        progressJob?.cancel()
        prefetchJob?.cancel()
        AudioPrefetcher.clear()
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimer.value = SleepTimerState.Off
        controller?.removeListener(controllerListener)
        controller?.release()
        controller = null
        controllerFuture?.cancel(false)
        controllerFuture = null
    }

    private fun withController(action: (MediaController) -> Unit) {
        // Media3 的 MediaController 只允许在主线程调用，
        // 任何来自 IO 线程的播放操作（如冷启动自动播放）都必须先切回主线程
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { withController(action) }
            return
        }
        val current = controller
        if (current != null && current.isConnected) {
            runCatching { action(current) }
                .onFailure { Log.e(TAG, "播放器操作失败", it) }
        } else {
            synchronized(pendingLock) { pendingActions += action }
            ensureController()
        }
    }

    private fun applyPlayMode(player: Player) {
        player.repeatMode = repeatModeFor(_playMode.value)
        player.shuffleModeEnabled = shuffleEnabledFor(_playMode.value)
    }

    private fun syncState(player: Player) {
        if (player is MediaController && !player.isConnected) return
        _isPlaying.value = player.isPlaying
        val mediaId = player.currentMediaItem?.mediaId
        _currentSong.value = mediaId?.let(songsById::get) ?: _currentSong.value
        _artwork.value = mediaId?.let { id ->
            coverUrls[id]?.toUri() ?: songsById[id]?.let { CoverResolver.resolveSong(it.id, it.albumId) }
        } ?: _currentSong.value?.let { CoverResolver.resolveSong(it.id, it.albumId) }
        if (!mediaId.isNullOrEmpty()) {
            prefs.edit { putString(KEY_CURRENT_MEDIA_ID, mediaId) }
        }
        syncProgress(player)

        if (!player.isPlaying && player.mediaItemCount > 0) {
            persistPosition(player.currentPosition.coerceAtLeast(0L))
        }

        if (player.isPlaying) startProgressLoop() else stopProgressLoop()
    }

    private fun syncProgress(player: Player) {
        val safeDuration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val safePosition = player.currentPosition.coerceAtLeast(0L)
        _duration.value = safeDuration
        _currentPosition.value = safePosition
        _progress.value = if (safeDuration > 0) {
            (safePosition.toFloat() / safeDuration).coerceIn(0f, 1f)
        } else {
            0f
        }
        if (kotlin.math.abs(safePosition - lastPersistedPosition) >= POSITION_SAVE_INTERVAL_MS) {
            persistPosition(safePosition)
        }
        updateNowPlayingLyric()
    }

    /**
     * 把「当前歌词行」推进媒体元数据的 subtitle：
     * 通知第二行（StableMediaNotificationProvider 覆写）与锁屏副标题据此显示歌词。
     *
     * 只在换行时 replaceMediaItem（约 3~5 秒一次）；subtitle 变化会触发
     * 元数据事件 → 通知自动重建，不需要动播放状态。
     *
     * 必须直接改 [servicePlayer]，而不是通过 MediaController.replaceMediaItem：
     * Media3 的 MediaController 会同步改本地队列副本，在单曲循环 / 随机播放时把
     * 本地“当前项”索引算错，歌词、封面就在两首歌之间高频来回跳，界面表现为闪屏。
     */
    private fun updateNowPlayingLyric() {
        val target = servicePlayer ?: return
        if (Looper.myLooper() != Looper.getMainLooper()) return
        val item = target.currentMediaItem ?: return
        val positionMs = target.currentPosition.coerceAtLeast(0L)
        val text = if (lyricLines.isEmpty()) {
            ""
        } else {
            val idx = lyricLines.indexOfLast { it.timeMs <= positionMs + 200 }
            if (idx < 0) "" else lyricLines[idx].text
        }
        if (text == lastPushedLyric) return
        val base = item.mediaMetadata
        // 本来就没歌词也不用推（免得每次开播都白白 replace 一次）
        if (text.isEmpty() && base.subtitle == null) {
            lastPushedLyric = ""
            com.whale.music.util.PlayerDebugLog.log(
                "Notify", "skip no-lyric lines=${lyricLines.size} pos=$positionMs"
            )
            return
        }
        if (base.subtitle?.toString() == text) {
            lastPushedLyric = text
            return
        }
        val index = target.currentMediaItemIndex
        val song = playlist.getOrNull(index)
        if (song == null) {
            // playlist 没对上 = 歌词永远推不进去，这是重点嫌疑，必须留痕
            com.whale.music.util.PlayerDebugLog.log(
                "Notify",
                "ABORT playlist-miss idx=$index " +
                    "size=${playlist.size} lines=${lyricLines.size}"
            )
            return
        }
        com.whale.music.util.PlayerDebugLog.log(
            "Notify", "push #$index pos=$positionMs \"${text.take(24)}\""
        )
        target.replaceMediaItem(
            index,
            item.buildUpon()
                .setMediaMetadata(mediaMetadataFor(song, text.ifEmpty { null }))
                .build()
        )
        lastPushedLyric = text
    }

    private fun startProgressLoop() {
        if (progressJob?.isActive == true) return
        com.whale.music.util.PlayerDebugLog.log("Progress", "loop start")
        progressJob = scope.launch {
            while (true) {
                controller?.let(::syncProgress)
                delay(PROGRESS_INTERVAL_MS)
            }
        }
    }

    private fun stopProgressLoop() {
        if (progressJob?.isActive == true) {
            com.whale.music.util.PlayerDebugLog.log("Progress", "loop stop")
        }
        progressJob?.cancel()
        progressJob = null
    }

    /**
     * 曲目的媒体元数据 —— 队列入队与「歌词副标题」更新共用同一套字段，
     * 保证 replaceMediaItem 重建元数据时不丢封面/专辑等信息。
     * @param lyric 当前歌词行；写进 subtitle（通知第二行与锁屏副标题读它），null = 不带
     */
    private fun mediaMetadataFor(song: Song, lyric: String? = null): MediaMetadata =
        MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artist)
            .setAlbumTitle(song.album)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setArtworkUri(
                coverUrls[song.id.toString()]?.toUri()
                    ?: CoverResolver.resolveSong(song.id, song.albumId)
            )
            .apply { if (!lyric.isNullOrBlank()) setSubtitle(lyric) }
            .build()

    private fun toMediaItem(song: Song): MediaItem = MediaItem.Builder()
        .setMediaId(song.id.toString())
        .setUri(song.uri)
        .setMediaMetadata(mediaMetadataFor(song))
        .build()

    private suspend fun restorePlaylistIfNeeded(mediaController: MediaController) {
        if (!mediaController.isConnected || mediaController.mediaItemCount > 0) return
        // 有有效的开机快照时，把恢复权整个交给 StartupViewModel（在线歌不在本地表里，
        // 这里按 id 找不回来，若强行恢复半截本地队列反而会把 hasQueue 撑成 true）。
        // 用户手动点歌会清掉快照，本地歌曲的恢复照常走本方法。
        if (playbackMemory.hasStartupSnapshot &&
            playbackMemory.isStartupSnapshotFresh(4 * 60 * 60 * 1000L)
        ) return
        val ids = prefs.getString(KEY_QUEUE_IDS, null)
            ?.split(',')
            ?.mapNotNull(String::toLongOrNull)
            .orEmpty()
        if (ids.isEmpty()) return

        val songsByStoredId = repository.allSongs.first().associateBy(Song::id)
        val restoredSongs = ids.mapNotNull(songsByStoredId::get)
        if (restoredSongs.isEmpty() || mediaController.mediaItemCount > 0) return

        playlist = restoredSongs
        queueCount = restoredSongs.size
        songsById = restoredSongs.associateBy { it.id.toString() }
        failedMediaIds.clear()
        val currentId = prefs.getString(KEY_CURRENT_MEDIA_ID, null)
        val currentIndex = restoredSongs.indexOfFirst { it.id.toString() == currentId }
            .coerceAtLeast(0)
        val position = prefs.getLong(KEY_POSITION, 0L).coerceAtLeast(0L)
        mediaController.setMediaItems(restoredSongs.map(::toMediaItem), currentIndex, position)
        applyPlayMode(mediaController)
        mediaController.prepare()
        syncState(mediaController)
        schedulePrefetch(mediaController)
    }

    private fun persistQueue(songs: List<Song>, currentIndex: Int, position: Long) {
        prefs.edit {
            putString(KEY_QUEUE_IDS, songs.joinToString(",") { it.id.toString() })
            putString(KEY_CURRENT_MEDIA_ID, songs.getOrNull(currentIndex)?.id?.toString())
            putLong(KEY_POSITION, position)
        }
        lastPersistedPosition = position
    }

    private fun persistPosition(position: Long) {
        lastPersistedPosition = position
        prefs.edit { putLong(KEY_POSITION, position) }
        // 汽水链路额外记一份，冷启动靠它恢复现场
        if (playbackMemory.playlistId.isNotEmpty()) {
            playbackMemory.positionMs = position
        }
        // 开机歌单快照：持续写精准进度（内部有「快照不存在则不写」保护）
        if (lastStartupKey.isNotEmpty()) {
            playbackMemory.updateStartupProgress(lastStartupKey, position)
        }
    }

    private fun persistCurrentMedia(mediaId: String, position: Long) {
        lastPersistedPosition = position
        prefs.edit {
            putString(KEY_CURRENT_MEDIA_ID, mediaId)
            putLong(KEY_POSITION, position)
        }
        // 切歌时更新快照里「当前是哪一首」，进度归零
        songsById[mediaId]?.let { song ->
            lastStartupKey = SongKey.keyOf(song.title, song.artist)
            playbackMemory.updateStartupProgress(lastStartupKey, position)
        }
    }

    private companion object {
        const val TAG = "MusicPlayerManager"
        const val LARGE_QUEUE_THRESHOLD = 150
        const val PROGRESS_INTERVAL_MS = 500L
        const val PREFETCH_DEBOUNCE_MS = 350L
        const val SLEEP_TICK_MS = 500L
        const val MAX_SLEEP_MINUTES = 720
        const val SLEEP_TIMED_MESSAGE = "定时关闭：已暂停播放"
        const val SLEEP_END_OF_TRACK_MESSAGE = "定时关闭：当前歌曲已播完，已暂停播放"
        const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
        const val POSITION_SAVE_INTERVAL_MS = 5_000L
        /** 占位曲解析等待：每秒重查一次的上限（约 30 秒后仍没得播才停） */
        const val SKIP_WAIT_MAX_ATTEMPTS = 30
        const val KEY_QUEUE_IDS = "queue_ids"
        const val KEY_CURRENT_MEDIA_ID = "current_media_id"
        const val KEY_POSITION = "position_ms"
    }
}

enum class PlayMode {
    SEQUENCE,
    REPEAT_ONE,
    SHUFFLE
}
