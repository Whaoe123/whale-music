package com.whale.music.ui.player

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 背景渲染的手工调参（设置 → 界面 → 自定义调参面板）。
 *
 * 默认值就是「不用调」的那套；这里只给想细调的人留了口子。
 * 全部持久化在 SharedPreferences，播放页通过 StateFlow 实时生效。
 *
 * - [baseColor]：覆盖默认从封面提取的主色（null = 跟随封面）
 * - [glowIntensity]：光晕强度 0..1（叠加在底色上的高光亮度）
 * - [diffusion]：色彩弥散度 0..1（越大色彩晕染越柔和）
 * - [vignette]：暗角深度 0..0.5（有上限，防止四周死黑）
 */
object StageTuning {

    private const val FILE = "whale_stage_tuning"
    private const val KEY_BASE = "base_color"        // ARGB；-1 = 跟随封面
    private const val KEY_GLOW = "glow_intensity"
    private const val KEY_DIFFUSION = "diffusion"
    private const val KEY_VIGNETTE = "vignette"

    const val DEFAULT_GLOW = 0.55f
    const val DEFAULT_DIFFUSION = 0.45f
    const val DEFAULT_VIGNETTE = 0.26f
    /** 暗角硬上限：再深就会压成死黑 */
    const val MAX_VIGNETTE = 0.5f

    private val _baseColor = MutableStateFlow<Color?>(null)
    val baseColor: StateFlow<Color?> = _baseColor.asStateFlow()

    private val _glow = MutableStateFlow(DEFAULT_GLOW)
    val glowIntensity: StateFlow<Float> = _glow.asStateFlow()

    private val _diffusion = MutableStateFlow(DEFAULT_DIFFUSION)
    val diffusion: StateFlow<Float> = _diffusion.asStateFlow()

    private val _vignette = MutableStateFlow(DEFAULT_VIGNETTE)
    val vignette: StateFlow<Float> = _vignette.asStateFlow()

    @Volatile
    private var sp: android.content.SharedPreferences? = null

    fun init(context: Context) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        sp = prefs
        val argb = prefs.getInt(KEY_BASE, -1)
        _baseColor.value = if (argb == -1) null else Color(argb)
        _glow.value = prefs.getFloat(KEY_GLOW, DEFAULT_GLOW).coerceIn(0f, 1f)
        _diffusion.value = prefs.getFloat(KEY_DIFFUSION, DEFAULT_DIFFUSION).coerceIn(0f, 1f)
        _vignette.value = prefs.getFloat(KEY_VIGNETTE, DEFAULT_VIGNETTE)
            .coerceIn(0f, MAX_VIGNETTE)
    }

    fun setBaseColor(color: Color?) {
        sp?.edit()?.putInt(KEY_BASE, color?.toArgb() ?: -1)?.apply()
        _baseColor.value = color
    }

    fun setGlowIntensity(v: Float) {
        val c = v.coerceIn(0f, 1f)
        sp?.edit()?.putFloat(KEY_GLOW, c)?.apply()
        _glow.value = c
    }

    fun setDiffusion(v: Float) {
        val c = v.coerceIn(0f, 1f)
        sp?.edit()?.putFloat(KEY_DIFFUSION, c)?.apply()
        _diffusion.value = c
    }

    fun setVignette(v: Float) {
        val c = v.coerceIn(0f, MAX_VIGNETTE)
        sp?.edit()?.putFloat(KEY_VIGNETTE, c)?.apply()
        _vignette.value = c
    }

    fun reset() {
        setBaseColor(null)
        setGlowIntensity(DEFAULT_GLOW)
        setDiffusion(DEFAULT_DIFFUSION)
        setVignette(DEFAULT_VIGNETTE)
    }
}