package com.whale.music.data.lx

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** 音源市场：订阅目录里的一个插件条目 */
data class MarketItem(
    val name: String,
    val url: String,
    val version: String,
    val description: String = ""
)

/**
 * 音源市场 — 订阅目录在线装插件。
 *
 * 目录用 MusicFree 生态通用的订阅格式 `{desc, plugins:[{name,url,version}]}`，
 * 洛雪（lx-list）与 MusicFree 两种格式都走这个结构，导入时由沙箱探针自动识别。
 *
 * 默认订阅 hebijunge/musicfree-plugins 分发站（github.io，国内可达）：
 * 56 个 MusicFree 插件（QQ/酷我/网易…）+ 洛雪「五源合一」。
 * 已在 Node 里用 App 同款沙箱逐个探针验证过可加载。
 */
object PluginMarket {

    /** 默认订阅源（可多个，合并展示） */
    val DEFAULT_SUBSCRIPTIONS = listOf(
        "https://hebijunge.github.io/musicfree-plugins/plugins.json",
        "https://hebijunge.github.io/musicfree-plugins/lx-list.json"
    )

    private const val TTL_MS = 30 * 60_000L

    @Volatile
    private var cache: List<MarketItem>? = null

    @Volatile
    private var cacheAt = 0L

    /**
     * 拉取并合并所有订阅目录；30 分钟内存缓存。
     * @return 条目列表（去重按 url）
     * @throws Exception 网络/解析失败（全部源都失败时）
     */
    suspend fun load(
        urls: List<String> = DEFAULT_SUBSCRIPTIONS,
        force: Boolean = false
    ): List<MarketItem> = withContext(Dispatchers.IO) {
        if (!force) {
            cache?.let { if (System.currentTimeMillis() - cacheAt < TTL_MS) return@withContext it }
        }
        var lastError: Exception? = null
        val out = LinkedHashMap<String, MarketItem>()
        for (u in urls) {
            try {
                val body = httpGet(u)
                for (item in parse(body)) out.putIfAbsent(item.url, item)
            } catch (e: Exception) {
                lastError = e
            }
        }
        if (out.isEmpty() && lastError != null) throw lastError
        out.values.toList().also { cache = it; cacheAt = System.currentTimeMillis() }
    }

    /** 订阅 JSON → 条目；两种顶层结构：{desc, plugins} 与 {name, plugins} 都认 */
    internal fun parse(body: String): List<MarketItem> {
        val root = JSONObject(body)
        val arr = root.optJSONArray("plugins") ?: return emptyList()
        val out = ArrayList<MarketItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").trim()
            val url = o.optString("url").trim()
            if (name.isBlank() || !url.startsWith("http")) continue
            out += MarketItem(
                name = name,
                url = url,
                version = o.optString("version").trim(),
                description = o.optString("description").trim()
                    .ifBlank { o.optString("author").trim() }
            )
        }
        return out
    }

    private fun httpGet(url: String, timeoutMs: Int = 15_000): String {
        // 非 ASCII 路径（中文文件名的插件直链）必须逐段编码，Java URL 不会代劳
        val encoded = encodeUrl(url)
        val conn = (URL(encoded).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = true
            setRequestProperty(
                "User-Agent",
                "WhaleMusic/1.0 (github.com/Whaoe123/whale-music)"
            )
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }

    /** 把 URL 里未编码的非 ASCII 字符逐字符百分号编码（已是 %XX 的不动） */
    internal fun encodeUrl(raw: String): String = buildString {
        for (ch in raw) {
            if (ch.code > 127) {
                for (b in ch.toString().toByteArray(Charsets.UTF_8)) {
                    append('%').append(String.format("%02X", b))
                }
            } else {
                append(ch)
            }
        }
    }
}
