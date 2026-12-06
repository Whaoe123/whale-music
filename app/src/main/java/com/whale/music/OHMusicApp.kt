package com.whale.music

import android.app.Application
import com.whale.music.data.remote.LyricSource
import com.whale.music.data.remote.SourcePrefs
import com.whale.music.util.CoverResolver
import com.whale.music.util.CrashGuard
import com.whale.music.player.audio.FxPrefs
import com.whale.music.ui.lyrics.LyricPrefs
import com.whale.music.util.DisplayPrefs
import com.whale.music.util.GlassPrefs
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class OHMusicApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashGuard.init(this)
        CoverResolver.init(this)
        // 歌词磁盘哨兵缓存（防重复打网易接口）+ 找同目录 .lrc 用的 resolver
        LyricSource.attachCacheDir(cacheDir)
        LyricSource.attachContext(this)
        // 展示偏好（底部导航 / 播放页 / 背景渲染）
        DisplayPrefs.init(this)
        com.whale.music.ui.player.StageTuning.init(this)
        // 液态玻璃全局配方（折射 / 厚度 / 色散 / 模糊 / 高光）
        GlassPrefs.init(this)
        LyricPrefs.init(this)
        // 音效（EQ 预设/增益）与频谱可视化开关：恢复后推到 EqBus 供音频线程读取
        FxPrefs.init(this)
        // 播放音源选择与兜底顺序（网易云 → B站 → 酷我 → lx）
        SourcePrefs.init(this)
    }
}
