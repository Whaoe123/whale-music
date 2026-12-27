package com.whale.music.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.whale.music.MainActivity
import com.whale.music.R
import com.whale.music.data.repository.MusicRepository
import com.whale.music.data.sync.NcmScrobbleTracker
import com.whale.music.player.audio.EqProcessor
import com.whale.music.player.audio.PcmTapProcessor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 系统级播放服务。
 *
 * ExoPlayer 的生命周期由 Service 持有；界面只通过 MediaController 控制它。
 * Media3 会基于 MediaSession 自动维护前台通知、锁屏、耳机和蓝牙控制。
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class MusicPlayerService : MediaLibraryService() {

    @Inject
    lateinit var repository: MusicRepository

    @Inject
    lateinit var playerManager: MusicPlayerManager

    @Inject
    lateinit var scrobbleTracker: NcmScrobbleTracker

    private var mediaSession: MediaLibrarySession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var exoPlayer: ExoPlayer? = null
    private var fadePlayer: FadePlayer? = null

    /**
     * 自动连播 / 手动切歌时让新歌淡入。
     * 播放 / 暂停由 [FadePlayer] 拦截 MediaSession 命令处理；切歌没有对应的命令拦截点，
     * 只能在媒体项真正切换后补一次淡入。
     */
    private val transitionListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
            ) {
                fadePlayer?.onTrackChanged()
            }
        }
    }

    private val libraryRootItem: MediaItem by lazy {
        MediaItem.Builder()
            .setMediaId(ROOT_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(getString(R.string.app_name))
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build()
            )
            .build()
    }

    private val libraryCallback = object : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
            LibraryResult.ofItem(libraryRootItem, params)
        )

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (parentId != ROOT_ID || page < 0 || pageSize < 1) {
                return Futures.immediateFuture(
                    LibraryResult.ofError(SessionError.ERROR_BAD_VALUE, params)
                )
            }

            val player = session.player
            val allItems = List(player.mediaItemCount) { player.getMediaItemAt(it) }
            val fromIndex = (page.toLong() * pageSize).coerceAtMost(allItems.size.toLong()).toInt()
            val toIndex = (fromIndex + pageSize).coerceAtMost(allItems.size)
            return Futures.immediateFuture(
                LibraryResult.ofItemList(allItems.subList(fromIndex, toIndex), params)
            )
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val player = session.player
            val item = (0 until player.mediaItemCount)
                .map(player::getMediaItemAt)
                .firstOrNull { it.mediaId == mediaId }
                ?: return Futures.immediateFuture(
                    LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                )
            return Futures.immediateFuture(LibraryResult.ofItem(item, null))
        }
    }

    override fun onCreate() {
        super.onCreate()

        // 播放开始后由它把听歌记录写回网易云（未登录 / 设置里关闭时自动跳过）。
        scrobbleTracker.start()

        setMediaNotificationProvider(
            StableMediaNotificationProvider(this) { songId ->
                serviceScope.launch { repository.toggleFavorite(songId) }
            }
        )

        // 音频链路：EQ → PCM 取样器。
        // 取样器放最后，可视化读到的是**用户实际听到的声音**（开了低音增强，
        // 柱子也真的往低频那边动）；反过来就会出现「调了音效但柱子没反应」。
        //
        // ⚠️ 必须显式关掉 Audio Offload：硬件 offload 会把编码流直接送给 DSP，
        // 不做 PCM 解码，整条 AudioProcessor 链会被完全绕过 —— 表现就是
        // 「某些机型 / 某些格式下所有音效静默失效」。
        //
        // ⚠️ 必须保持 DefaultAudioSink 默认浮点关闭（setEnableFloatOutput(false)）：
        //    media3 在 enableFloatOutput=true 且播放 24/32bit Hi-Res 音轨时可能
        //    跳过整个 audioProcessorChain（均衡器、频谱全失效）。各 Processor 已
        //    通过 PcmCodec 原生解码 16/24/32/Float 并在内部全程 32/64 位处理。
        val audioSink = DefaultAudioSink.Builder(this)
            .setAudioOffloadSupportProvider { _, _ -> AudioOffloadSupport.DEFAULT_UNSUPPORTED }
            .setEnableFloatOutput(false)
            .setAudioProcessors(arrayOf<AudioProcessor>(EqProcessor(), PcmTapProcessor()))
            .build()

        val player = ExoPlayer.Builder(this)
            .setRenderersFactory(SinkRenderersFactory(this, audioSink))
            .setMediaSourceFactory(
                // 远程流过播放缓存（512MB LRU，边播边存）；本地文件直读不进缓存。
                // 上游 DefaultDataSource + BiliAwareHttpFactory：
                // B 站 CDN（bilivideo.com）实测拒绝移动 UA / 缺 Referer 的请求：一律 403，
                // 本地文件与其它音源不受影响 —— 只对 bilibili 域注入桌面 UA + Referer。
                DefaultMediaSourceFactory(
                    CacheRoutingFactory(this, BiliAwareHttpFactory(), PlaybackCache.get(this))
                )
            )
            .build().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                true
            )
            setHandleAudioBecomingNoisy(true)
        }
        exoPlayer = player
        // 让管理器可以直接改“真实播放器”的队列项 / 歌词元数据，避开
        // MediaController.replaceMediaItem 在循环/随机模式下的本地索引 bug。
        playerManager.attachServicePlayer(player)
        player.addListener(transitionListener)
        val fadingPlayer = FadePlayer(player, mainScope)
        fadePlayer = fadingPlayer

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        mediaSession = MediaLibrarySession.Builder(this, fadingPlayer, libraryCallback)
            .setBitmapLoader(FallbackBitmapLoader(this))
            .setSessionActivity(sessionActivity)
            .build()
    }

    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo
    ): MediaLibrarySession? = mediaSession

    override fun onDestroy() {
        mediaSession?.release()
        mediaSession = null
        playerManager.attachServicePlayer(null)
        // 先停掉淡入淡出协程，避免它在播放器 release 之后还去改音量
        mainScope.cancel()
        exoPlayer?.removeListener(transitionListener)
        exoPlayer?.release()
        exoPlayer = null
        fadePlayer = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val ROOT_ID = "ohmusic_root"
    }
}

/**
 * 唯一目的：把带 [EqProcessor] / [PcmTapProcessor] 的 [AudioSink] 交给 ExoPlayer。
 *
 * `ExoPlayer.Builder` 没有 `setAudioSink`，注入音频链路的官方入口就是
 * [DefaultRenderersFactory.buildAudioSink]。
 */
@OptIn(UnstableApi::class)
private class SinkRenderersFactory(
    context: Context,
    private val audioSink: AudioSink
) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink = audioSink
}

/**
 * B 站音频流的请求头补丁。
 *
 * 实测（2026-11）：`*.bilivideo.com` 的 CDN 对**移动 UA** 与**缺 Referer** 一律回 403
 * （openresty 层直接拒，换 okhttp / 桌面 Chrome UA 才放行）。而 ExoPlayer 默认
 * 带的是设备 UA、不带 Referer —— 表现就是「B 站兜底搜得到、匹配得上，一点播放就失败」。
 *
 * 只对 bilibili 域注入桌面 UA + Referer；本地文件与其它音源的请求头保持原样。
 */
@OptIn(UnstableApi::class)
internal class BiliAwareHttpFactory : DataSource.Factory {

    private val delegate = DefaultHttpDataSource.Factory()

    override fun createDataSource(): DataSource = object : DataSource {
        private val http = delegate.createDataSource() as DefaultHttpDataSource

        override fun open(dataSpec: DataSpec): Long {
            val host = dataSpec.uri.host.orEmpty()
            if (host.contains("bilibili") || host.contains("bilivideo")) {
                http.setRequestProperty("User-Agent", DESKTOP_UA)
                http.setRequestProperty("Referer", "https://www.bilibili.com/")
            } else {
                // 同一个实例会被复用：离开 B 站域要把头摘掉，别污染下一首
                http.clearRequestProperty("User-Agent")
                http.clearRequestProperty("Referer")
            }
            return http.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = http.read(buffer, offset, length)
        override fun getUri(): android.net.Uri? = http.uri
        override fun getResponseHeaders(): Map<String, List<String>> = http.responseHeaders
        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) =
            http.addTransferListener(transferListener)

        override fun close() = http.close()
    }

    private companion object {
        /** 桌面 Chrome —— B 站 CDN 只放行这个档位的 UA（移动 UA 必 403） */
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
