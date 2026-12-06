package com.whale.music.util

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 展示类偏好（设置页可调，播放页通过 StateFlow 实时生效）。
 *
 * - 底部导航栏：开关（默认开启；关掉后靠左右滑动切页）
 * - 播放页：开关（默认开启）
 * - 新版背景渲染：开关
 */
object DisplayPrefs {

    private const val FILE = "whale_display"
    private const val KEY_NAV_BAR = "nav_bar_enabled"
    private const val KEY_PLAYER_PAGE = "player_page_enabled"
    private const val KEY_STAGE_BG = "stage_background_v2"

    /** 底部导航栏是否显示（默认开启） */
    private val _navBarEnabled = MutableStateFlow(true)
    val navBarEnabled: StateFlow<Boolean> = _navBarEnabled.asStateFlow()

    /** 新版背景渲染（多光源 + 光晕 + 噪点抖动）；关掉回到旧的纯黑渐变 */
    private val _stageBackground = MutableStateFlow(true)
    val stageBackground: StateFlow<Boolean> = _stageBackground.asStateFlow()

    /** 播放页是否显示（默认开启；关掉后用迷你条控制播放） */
    private val _playerPageEnabled = MutableStateFlow(true)
    val playerPageEnabled: StateFlow<Boolean> = _playerPageEnabled.asStateFlow()

    @Volatile
    private var sp: android.content.SharedPreferences? = null

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        sp = prefs
        _navBarEnabled.value = prefs.getBoolean(KEY_NAV_BAR, true)
        _playerPageEnabled.value = prefs.getBoolean(KEY_PLAYER_PAGE, true)
        _stageBackground.value = prefs.getBoolean(KEY_STAGE_BG, true)
    }

    fun setNavBarEnabled(enabled: Boolean) {
        sp?.edit()?.putBoolean(KEY_NAV_BAR, enabled)?.apply()
        _navBarEnabled.value = enabled
    }

    fun setStageBackground(enabled: Boolean) {
        sp?.edit()?.putBoolean(KEY_STAGE_BG, enabled)?.apply()
        _stageBackground.value = enabled
    }

    fun setPlayerPageEnabled(enabled: Boolean) {
        sp?.edit()?.putBoolean(KEY_PLAYER_PAGE, enabled)?.apply()
        _playerPageEnabled.value = enabled
    }
}
