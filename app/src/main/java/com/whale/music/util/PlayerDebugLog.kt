package com.whale.music.util

import android.content.Context
import android.os.Build
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 播放链路调试日志：歌词加载 → 推送媒体元数据 → 通知重建 → 歌词页渲染。
 *
 * 只留最近 1000 条在内存（进程存活期内）；设置页「调试日志」可一键导出
 * 到系统下载目录，用户直接把文件发回来即可定位「功能没生效」断在哪一环。
 */
object PlayerDebugLog {
    private const val MAX_ENTRIES = 1000

    private val lock = Any()
    private val entries = ArrayDeque<String>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(tag: String, msg: String) {
        val line = "${timeFmt.format(Date())} [$tag] $msg"
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) entries.removeFirst()
            entries.addLast(line)
        }
        // 同步进 logcat，插上 adb 也能直接看
        android.util.Log.d("WhaleDebug", "[$tag] $msg")
    }

    fun count(): Int = synchronized(lock) { entries.size }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    /** 完整 dump：环境头 + 全部条目 */
    fun dump(context: Context): String = buildString {
        append("Whale 调试日志\n")
        append("导出时间: ")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
        append("版本: ").append(runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?").append('\n')
        append("设备: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(" (Android ").append(Build.VERSION.RELEASE).append(")\n")
        append("条目: ").append(count()).append("\n\n")
        synchronized(lock) { entries.forEach { append(it).append('\n') } }
    }

    /** 导出到系统下载目录（MediaStore，同 CrashGuard 写法）；成功返回文件名 */
    fun exportToDownloads(context: Context): String? = runCatching {
        val name = "whale_debug_log_" +
            SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".txt"
        val text = dump(context)
        val resolver = context.contentResolver
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
        ) ?: return null
        resolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
        values.clear()
        values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        name
    }.getOrNull()
}
