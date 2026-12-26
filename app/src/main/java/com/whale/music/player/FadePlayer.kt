package com.whale.music.player

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 给真正播放器套一层音量淡入淡出。
 *
 * 不能只在 UI 层包：通知栏、锁屏、耳机和蓝牙的播放 / 暂停也走 MediaSession，
 * 而 MediaSession 操作的是传进去的这个 Player。把淡入淡出放在这一层，
 * 所有入口（App、通知栏、耳机、睡眠定时）都会一致生效。
 *
 * - 开始 / 继续播放：音量从 0 淡入到 1；
 * - 暂停 / 睡眠定时暂停：先淡出到 0 再真正 pause；
 * - 自动 / 手动切歌：新歌从 0 淡入（当前曲目没有做尾部淡出，避免强制造出静音缺口）。
 */
@OptIn(UnstableApi::class)
internal class FadePlayer(
    player: Player,
    private val scope: CoroutineScope
) : ForwardingPlayer(player) {

    private var fadeJob: Job? = null

    /** 正在执行「淡出后暂停」；此时切歌事件不能反过来把音量淡回来 */
    private var pausePending = false

    override fun play() {
        if (!PlaybackPrefs.fadeEnabled.value) {
            cancelFade()
            pausePending = false
            restoreVolume()
            super.play()
            return
        }
        // 已经处于播放状态（可能正处在暂停淡出中途）：把音量淡回来即可
        if (playWhenReady && isPlaying) {
            cancelFade()
            pausePending = false
            if (getVolume() < 1f) fadeTo(1f)
            super.play()
            return
        }
        cancelFade()
        pausePending = false
        setUnderlyingVolume(0f)
        super.play()
        fadeTo(1f)
    }

    override fun pause() {
        if (!PlaybackPrefs.fadeEnabled.value || !isPlaying) {
            cancelFade()
            pausePending = false
            if (!PlaybackPrefs.fadeEnabled.value) restoreVolume()
            super.pause()
            return
        }
        cancelFade()
        pausePending = true
        val start = getVolume()
        fadeJob = scope.launch {
            ramp(start, 0f)
            pausePending = false
            pauseUnderlying()
        }
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (getPlayWhenReady() == playWhenReady) {
            super.setPlayWhenReady(playWhenReady)
            return
        }
        if (playWhenReady) play() else pause()
    }

    override fun setMediaItems(mediaItems: List<MediaItem>) =
        beginNewQueue { super.setMediaItems(mediaItems) }

    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) =
        beginNewQueue { super.setMediaItems(mediaItems, resetPosition) }

    override fun setMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ) = beginNewQueue { super.setMediaItems(mediaItems, startIndex, startPositionMs) }

    /**
     * 点歌 = 换一整条队列；如果替换时本来就在播，新歌也应该淡入。
     * 这里先压到 0，再让 super 换队列，避免新歌第一帧以满音量炸出来。
     */
    private fun beginNewQueue(block: () -> Unit) {
        if (!PlaybackPrefs.fadeEnabled.value) {
            cancelFade()
            pausePending = false
            restoreVolume()
            block()
            return
        }
        cancelFade()
        pausePending = false
        setUnderlyingVolume(0f)
        block()
        if (playWhenReady) fadeTo(1f)
    }

    /** 自动连播 / 手动切歌后调用：新歌若正在播放，从 0 淡入 */
    fun onTrackChanged() {
        if (pausePending) return
        if (!PlaybackPrefs.fadeEnabled.value) {
            cancelFade()
            restoreVolume()
            return
        }
        cancelFade()
        setUnderlyingVolume(0f)
        if (playWhenReady) fadeTo(1f)
    }

    private fun restoreVolume() {
        if (getVolume() < 1f) setUnderlyingVolume(1f)
    }

    private fun fadeTo(target: Float) {
        val start = getVolume()
        fadeJob = scope.launch { ramp(start, target) }
    }

    private suspend fun ramp(from: Float, to: Float) {
        val duration = PlaybackPrefs.FADE_DURATION_MS
        val steps = (duration / PlaybackPrefs.FADE_STEP_MS).toInt().coerceAtLeast(1)
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            setUnderlyingVolume(from + (to - from) * t)
            delay(PlaybackPrefs.FADE_STEP_MS)
        }
        setUnderlyingVolume(to)
    }

    private fun cancelFade() {
        fadeJob?.cancel()
        fadeJob = null
    }

    private fun setUnderlyingVolume(value: Float) {
        super.setVolume(value.coerceIn(0f, 1f))
    }

    private fun pauseUnderlying() {
        super.pause()
    }
}
