package com.whale.music.player

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 播放体验类偏好（设置页「播放」卡片）。
 *
 * - 淡入淡出：默认开启，播放 / 切歌时音量淡入，暂停时淡出；
 * - 预缓存后续歌曲：默认开启，播放时提前把后面几首在线歌写进播放缓存。
 */
object PlaybackPrefs {

    private const val FILE = "whale_playback"
    private const val KEY_FADE_ENABLED = "fade_enabled"
    private const val KEY_PREFETCH_ENABLED = "prefetch_enabled"

    /** 单次淡入 / 淡出的时长与步进（约 60fps 的平滑度） */
    const val FADE_DURATION_MS = 400L
    const val FADE_STEP_MS = 20L

    /** 每次预缓存接下来几首在线歌 */
    const val PREFETCH_COUNT = 3

    /** 开始预缓存前等当前歌起播一小会儿，避免抢首屏缓冲带宽 */
    const val PREFETCH_START_DELAY_MS = 500L

    private var prefs: SharedPreferences? = null

    private val _fadeEnabled = MutableStateFlow(true)
    val fadeEnabled: StateFlow<Boolean> = _fadeEnabled.asStateFlow()

    private val _prefetchEnabled = MutableStateFlow(true)
    val prefetchEnabled: StateFlow<Boolean> = _prefetchEnabled.asStateFlow()

    fun init(context: Context) {
        val sp = context.applicationContext
            .getSharedPreferences(FILE, Context.MODE_PRIVATE)
        prefs = sp
        _fadeEnabled.value = sp.getBoolean(KEY_FADE_ENABLED, true)
        _prefetchEnabled.value = sp.getBoolean(KEY_PREFETCH_ENABLED, true)
    }

    fun setFadeEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_FADE_ENABLED, enabled)?.apply()
        _fadeEnabled.value = enabled
    }

    fun setPrefetchEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean(KEY_PREFETCH_ENABLED, enabled)?.apply()
        _prefetchEnabled.value = enabled
    }
}
