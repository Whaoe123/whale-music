package com.whale.music.util

import java.net.InetAddress
import java.net.URL

/**
 * SSRF 防护 —— lx 脚本网络出口的地址校验。
 *
 * 脚本可以请求任意 URL，必须挡住「公网地址 → 内网」的探针：
 * 回环 / 私有 / 链路本地 / CGNAT / 保留段 / IPv6 ULA / 组播 / 广播，
 * 以及 `::ffff:192.168.x.x` 这种 IPv4-mapped 变形。
 *
 * 域名先解析成地址再判断（任一解析结果命中即拒绝）；
 * 解析失败也拒绝（fail-closed，反正连不上）。
 *
 * 已知边界：HttpURLConnection 连接时会再次解析域名（TOCTOU 窗口），
 * 攻击者需 DNS 精准重绑定才能利用 —— 对本应用威胁面可接受，故不做地址钉扎。
 */
object NetworkSafety {

    /**
     * @param rawUrl 待校验地址
     * @param resolve 域名解析（测试注入用；默认走系统 DNS）
     * @return null = 放行；否则是给脚本/日志看的拒绝原因
     */
    fun checkUrl(
        rawUrl: String,
        resolve: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) }
    ): String? {
        val url = try {
            URL(rawUrl)
        } catch (e: Exception) {
            return "地址无法解析"
        }
        if (url.protocol != "http" && url.protocol != "https") return "只支持 http(s) 地址"
        // URL.getHost 对 IPv6 字面量带方括号，解析前去掉
        val host = url.host.orEmpty().removePrefix("[").removeSuffix("]")
        if (host.isEmpty()) return "地址缺少主机名"
        val addrs = try {
            resolve(host)
        } catch (e: Exception) {
            return "域名解析失败：$host"
        }
        if (addrs.isEmpty()) return "域名解析失败：$host"
        if (addrs.any { isBlockedAddress(it) }) return "禁止访问内网/保留地址：$host"
        return null
    }

    /** 单个地址是否属于禁止访问的范围 */
    fun isBlockedAddress(addr: InetAddress): Boolean {
        // Java 语义：loopback / any-local / link-local / site-local(私有) / multicast
        if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) return true

        val b = addr.address
        when (b.size) {
            4 -> {
                val b0 = b[0].toInt() and 0xff
                val b1 = b[1].toInt() and 0xff
                if (b0 == 0) return true                              // 0.0.0.0/8 本机指定
                if (b0 == 100 && b1 in 64..127) return true           // 100.64.0.0/10 CGNAT 运营商级 NAT
                if (b0 == 192 && b1 == 0) return true                 // 192.0.0.0/24 IETF 协议保留
                if (b0 == 198 && (b1 == 18 || b1 == 19)) return true  // 198.18.0.0/15 基准测试保留
                if (b0 >= 240) return true                            // 240.0.0.0/4 保留 + 255.255.255.255 广播
            }
            16 -> {
                // ::ffff:a.b.c.d —— IPv4-mapped，按内嵌的 v4 再判一次
                val v4Mapped = (0..9).all { b[it] == 0.toByte() } &&
                    (b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff
                if (v4Mapped) {
                    return isBlockedAddress(InetAddress.getByAddress(byteArrayOf(b[12], b[13], b[14], b[15])))
                }
                val b0 = b[0].toInt() and 0xff
                if (b0 == 0xff) return true                           // ff00::/8 组播
                if ((b0 and 0xfe) == 0xfc) return true                // fc00::/7 唯一本地地址 ULA
            }
        }
        return false
    }
}
