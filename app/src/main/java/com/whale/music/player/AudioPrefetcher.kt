package com.whale.music.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 预缓存后续歌曲：把接下来几首在线歌真正下载进 [PlaybackCache]，
 * 而不是只提前解析出 URL（ExoPlayer 的边播边存必须等播放到那段才会写缓存）。
 *
 * 同一时间只跑一个预缓存任务；切歌 / 队列变化会取消旧任务，
 * 已经写进缓存的字节留着，下次从断点继续。
 */
@OptIn(UnstableApi::class)
object AudioPrefetcher {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var currentUrls: List<String> = emptyList()

    /**
     * @param urls 按“马上要播到”的顺序传入，最多取 [PlaybackPrefs.PREFETCH_COUNT] 首
     */
    @Synchronized
    fun prefetch(context: Context, urls: List<String>) {
        if (!PlaybackPrefs.prefetchEnabled.value) {
            clearLocked()
            return
        }
        val clean = urls.asSequence()
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()
            .take(PlaybackPrefs.PREFETCH_COUNT)
            .toList()
        if (clean.isEmpty()) {
            clearLocked()
            return
        }
        if (clean == currentUrls && job?.isActive == true) return

        job?.cancel()
        currentUrls = clean
        val appContext = context.applicationContext
        job = scope.launch {
            // 先让当前歌起播一会儿，别和首屏缓冲抢带宽
            delay(PlaybackPrefs.PREFETCH_START_DELAY_MS)
            val cache = PlaybackCache.get(appContext)
            val factory = CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(BiliAwareHttpFactory())
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            for (url in clean) {
                if (!isActive) return@launch
                if (!PlaybackPrefs.prefetchEnabled.value) break
                try {
                    // 整首已缓存就直接跳过，别白读一遍
                    val length = cache.getContentMetadata(url).get(
                        ContentMetadata.KEY_CONTENT_LENGTH,
                        C.LENGTH_UNSET.toLong()
                    )
                    if (length > 0L && cache.isCached(url, 0L, length)) continue
                    val source = factory.createDataSource()
                    try {
                        source.open(DataSpec.Builder().setUri(url).build())
                        val buffer = ByteArray(64 * 1024)
                        while (isActive) {
                            val read = source.read(buffer, 0, buffer.size)
                            if (read == C.RESULT_END_OF_INPUT) break
                        }
                    } finally {
                        runCatching { source.close() }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w(
                        "AudioPrefetcher",
                        "预缓存失败: ${e.javaClass.simpleName} ${e.message.orEmpty().take(80)}"
                    )
                }
            }
        }
    }

    @Synchronized
    fun clear() {
        clearLocked()
    }

    private fun clearLocked() {
        job?.cancel()
        job = null
        currentUrls = emptyList()
    }
}
