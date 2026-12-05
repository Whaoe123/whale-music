package com.whale.music.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

/**
 * 播放缓存（边播边存）—— 远程音频流读过一次就落盘，重听不再走流量。
 *
 * - 上限 512 MB，LRU 逐出（[LeastRecentlyUsedCacheEvictor]）；
 * - 索引用 SimpleCache 的文件式存储（2 参构造），不引 media3-database 依赖；
 * - 进程内单例：[SimpleCache] 同目录只允许一个实例，Service 重建也不能重复 new；
 * - 设置页「清理缓存」调用 [evictAll]。
 */
object PlaybackCache {

    private const val MAX_BYTES = 512L * 1024 * 1024
    private const val DIR_NAME = "playback_cache"

    @Volatile
    private var instance: SimpleCache? = null

    fun get(context: Context): SimpleCache = instance ?: synchronized(this) {
        instance ?: SimpleCache(
            File(context.applicationContext.cacheDir, DIR_NAME),
            LeastRecentlyUsedCacheEvictor(MAX_BYTES)
        ).also { instance = it }
    }

    /** 清空播放缓存（设置页「清理缓存」）；还没建过实例就无事可做 */
    fun evictAll() {
        val c = instance ?: return
        runCatching {
            // media3 1.10 的 Cache 没有 evictAll：逐 key removeResource 等价清空
            c.keys.forEach { key -> c.removeResource(key) }
        }
    }
}

/**
 * 数据源路由：**远程（http/https）过播放缓存，本地（content/file）直读**。
 *
 * 本地文件也进缓存的话，整库音乐会把缓存刷爆、还把有用的远程条目挤掉，
 * 所以按 scheme 分流：远端 → [CacheDataSource]（上游是原 http 工厂），
 * 本地 → 原 [DefaultDataSource]（含 B 站 UA/Referer 的注入逻辑）。
 */
internal class CacheRoutingFactory(
    private val context: Context,
    private val httpFactory: DataSource.Factory,
    cache: SimpleCache
) : DataSource.Factory {

    private val plainFactory = DefaultDataSource.Factory(context, httpFactory)
    private val cachedFactory = CacheDataSource.Factory()
        .setCache(cache)
        .setUpstreamDataSourceFactory(httpFactory)
        // 缓存条目读到一半被逐出/损坏时回落网络，不让播放中断
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    override fun createDataSource(): DataSource = object : DataSource {
        private var inner: DataSource? = null

        // addTransferListener 会在 open 之前被调用：先攒着，open 建好真实数据源再补挂
        private val listeners = ArrayList<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            if (transferListener !in listeners) listeners.add(transferListener)
            inner?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val scheme = dataSpec.uri.scheme
            val factory = if (scheme == "http" || scheme == "https") cachedFactory else plainFactory
            val d = factory.createDataSource()
            listeners.forEach { d.addTransferListener(it) }
            inner = d
            return d.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            inner?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = inner?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            inner?.responseHeaders ?: emptyMap()

        override fun close() {
            inner?.close()
            inner = null
        }
    }
}
