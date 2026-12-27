package com.whale.music.ui.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whale.music.data.local.PlaybackMemory
import com.whale.music.data.lx.LxSourceManager
import com.whale.music.data.remote.KwSource
import com.whale.music.data.remote.LyricSource
import com.whale.music.data.remote.RemoteMusicController
import com.whale.music.data.sync.NcmLikedSync
import com.whale.music.data.sync.NcmScrobbleTracker
import com.whale.music.player.AudioPrefetcher
import com.whale.music.player.MusicPlayerManager
import com.whale.music.player.PlaybackPrefs
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 设置页状态：启动自动播放开关 + 一键清理缓存 + lx 音源脚本管理。
 * 音质选择走 PlayerViewModel（与播放页共用同一实例），更新走 UpdateViewModel。
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val memory: PlaybackMemory,
    private val controller: RemoteMusicController,
    private val lxManager: LxSourceManager,
    private val playerManager: MusicPlayerManager,
    private val ncmLikedSync: NcmLikedSync,
    private val ncmScrobbleTracker: NcmScrobbleTracker
) : ViewModel() {

    /** 已导入的 lx 音源脚本（实时流） */
    val lxScripts: StateFlow<List<LxSourceManager.LxScript>> = lxManager.scripts

    fun autoplayEnabled(): Boolean = memory.autoplayEnabled

    fun setAutoplayEnabled(enabled: Boolean) {
        memory.autoplayEnabled = enabled
    }

    // ───────── 播放体验：淡入淡出 + 预缓存后续歌曲 ─────────

    val fadeEnabled = PlaybackPrefs.fadeEnabled
    val prefetchEnabled = PlaybackPrefs.prefetchEnabled

    fun setFadeEnabled(enabled: Boolean) {
        PlaybackPrefs.setFadeEnabled(enabled)
    }

    fun setPrefetchEnabled(enabled: Boolean) {
        PlaybackPrefs.setPrefetchEnabled(enabled)
        if (enabled) playerManager.refreshPrefetch()
        else AudioPrefetcher.clear()
    }

    // ───────── 网易云同步 ─────────

    val ncmAutoSyncEnabled = ncmLikedSync.autoSyncEnabled
    val ncmScrobbleEnabled = ncmScrobbleTracker.enabled

    fun setNcmAutoSyncEnabled(enabled: Boolean) {
        ncmLikedSync.setAutoSyncEnabled(enabled)
        if (enabled) ncmLikedSync.requestAutoSync()
    }

    fun setNcmScrobbleEnabled(enabled: Boolean) {
        ncmScrobbleTracker.setEnabled(enabled)
    }

    /** 导入 lx 脚本（本地文件）；返回 null = 成功，否则是给用户看的原因 */
    suspend fun importLx(uri: Uri): String? = lxManager.importFrom(uri)

    /** 从直链在线导入 lx 脚本；返回 null = 成功 */
    suspend fun importLxFromUrl(url: String): String? = lxManager.importFromUrl(url)

    /** 音源市场：拉订阅目录（30 分钟缓存，force=true 强制刷新） */
    suspend fun loadMarket(force: Boolean = false): List<com.whale.music.data.lx.MarketItem> =
        com.whale.music.data.lx.PluginMarket.load(force = force)

    /** 音源市场安装/更新：按目录直链导入，同名插件覆盖更新 */
    suspend fun installMarket(url: String, name: String): String? =
        lxManager.importFromUrl(url, nameHint = name)

    fun setLxEnabled(id: String, enabled: Boolean) = lxManager.setEnabled(id, enabled)

    fun deleteLx(id: String) = lxManager.delete(id)

    // ───────── 播放音源顺序（多选，默认四个全开） ─────────

    /** 已勾选的音源集合（同时取流选优；顺序：网易云 → 酷我 → lx → B站，仅同音质时优先） */
    val sourceEnabled = com.whale.music.data.remote.SourcePrefs.enabled

    /**
     * 勾选 / 取消一个音源。
     * @return false = 拒绝（最后一个音源不能取消）
     */
    fun setSourceEnabled(id: String, enabled: Boolean): Boolean =
        com.whale.music.data.remote.SourcePrefs.setEnabled(id, enabled).also { ok ->
            // 音源集合变了：旧地址可能来自刚被关掉的源，全清重解
            if (ok) controller.clearResolvedUrls()
        }

    // ───────── 底部导航栏开关（DisplayPrefs：StateFlow，MainActivity 实时生效） ─────────

    val navBarEnabled = com.whale.music.util.DisplayPrefs.navBarEnabled

    fun setNavBarEnabled(enabled: Boolean) =
        com.whale.music.util.DisplayPrefs.setNavBarEnabled(enabled)

    // ───────── 播放页开关（DisplayPrefs：StateFlow，MainActivity 实时生效） ─────────

    val playerPageEnabled = com.whale.music.util.DisplayPrefs.playerPageEnabled

    fun setPlayerPageEnabled(enabled: Boolean) =
        com.whale.music.util.DisplayPrefs.setPlayerPageEnabled(enabled)

    // ───────── 新版背景渲染开关 ─────────

    val stageBackground = com.whale.music.util.DisplayPrefs.stageBackground

    fun setStageBackground(enabled: Boolean) =
        com.whale.music.util.DisplayPrefs.setStageBackground(enabled)

    // ───────── 进度条流光风格（off / mach_cone / starlight / plasma） ─────────

    val progressGlow = com.whale.music.util.DisplayPrefs.progressGlow

    fun setProgressGlow(id: String) = com.whale.music.util.DisplayPrefs.setProgressGlow(id)

    /**
     * 清理各类缓存：播放取址 / 歌词（含磁盘哨兵）/ 酷我搜索查询词 / lx 匹配。
     * 音质切换的地址缓存清理由 PlayerViewModel 负责，这里全量兜底。
     */
    fun clearCaches(onDone: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                controller.clearResolvedUrls()
                LyricSource.clearCache()
                KwSource.clearCaches()
                com.whale.music.data.remote.BiliSource.clearCaches()
                lxManager.clearCaches()
                com.whale.music.player.PlaybackCache.evictAll()
            }
            // Toast 要在主线程弹
            withContext(Dispatchers.Main) { onDone() }
        }
    }
}
