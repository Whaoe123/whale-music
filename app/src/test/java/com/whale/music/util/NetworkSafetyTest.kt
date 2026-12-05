package com.whale.music.util

import java.net.InetAddress
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * SSRF 防护单测：lx 脚本网络出口的地址校验。
 * 域名解析全部注入假解析器，不依赖真 DNS。
 */
class NetworkSafetyTest {

    /** 假解析器：不管问什么都返回给定地址（只用字面量构造，不触发真 DNS） */
    private fun resolving(vararg ips: String): (String) -> Array<InetAddress> =
        { _ -> ips.map { InetAddress.getByName(it) }.toTypedArray() }

    private fun failing(): (String) -> Array<InetAddress> =
        { throw java.net.UnknownHostException("no dns") }

    // ── 放行 ──

    @Test
    fun `公网地址放行`() {
        assertNull(NetworkSafety.checkUrl("https://music.163.com/api/song", resolving("93.184.216.34")))
        assertNull(NetworkSafety.checkUrl("http://1.2.3.4:8080/x", resolving("1.2.3.4")))
        assertNull(NetworkSafety.checkUrl("https://[2606:4700::1]/", resolving("2606:4700::1")))
    }

    // ── 协议 / 形态 ──

    @Test
    fun `非 http 协议拒绝`() {
        assertNotNull(NetworkSafety.checkUrl("ftp://example.com/a", resolving("1.2.3.4")))
        assertNotNull(NetworkSafety.checkUrl("file:///etc/passwd", resolving("1.2.3.4")))
        assertNotNull(NetworkSafety.checkUrl("http:/path", resolving("1.2.3.4")))
    }

    @Test
    fun `空主机拒绝`() {
        assertNotNull(NetworkSafety.checkUrl("http:///path", resolving("1.2.3.4")))
        assertNotNull(NetworkSafety.checkUrl("not a url", resolving("1.2.3.4")))
    }

    // ── IPv4 危险段 ──

    @Test
    fun `回环与私有段拒绝`() {
        for (ip in listOf(
            "127.0.0.1", "127.1.2.3",
            "10.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.1.1",
            "169.254.1.1",       // 链路本地（云元数据常见目标）
            "0.0.0.0",
            "100.64.0.1",        // CGNAT
            "192.0.0.1",         // IETF 保留
            "198.18.0.1",        // 基准测试保留
            "240.0.0.1", "255.255.255.255",
            "224.0.0.1"          // 组播
        )) {
            assertNotNull(
                "应拒绝 $ip",
                NetworkSafety.checkUrl("http://$ip/x", resolving(ip))
            )
        }
    }

    // ── IPv6 危险段 ──

    @Test
    fun `IPv6 危险段拒绝`() {
        for (ip in listOf(
            "::1",               // 回环
            "::",                // any-local
            "fe80::1",           // 链路本地
            "fc00::1", "fd12:3456::1", // ULA 唯一本地
            "ff02::1",           // 组播
            "::ffff:192.168.1.1" // IPv4-mapped 私网（若解析器折叠成 v4 也照样拦）
        )) {
            assertNotNull(
                "应拒绝 $ip",
                NetworkSafety.checkUrl("http://[$ip]/x", resolving(ip))
            )
        }
    }

    // ── 域名解析到内网 ──

    @Test
    fun `域名解析到私网拒绝`() {
        assertNotNull(NetworkSafety.checkUrl("http://evil.example.com/", resolving("192.168.0.5")))
        assertNotNull(NetworkSafety.checkUrl("http://evil.example.com/", resolving("::1")))
        assertNotNull(NetworkSafety.checkUrl("http://evil.example.com/", resolving("10.1.2.3")))
    }

    @Test
    fun `混合解析任一命中即拒绝`() {
        // 公网 + 私网混着返回：只要有一个是内网就整体拒绝
        assertNotNull(
            NetworkSafety.checkUrl(
                "http://dual.example.com/",
                resolving("93.184.216.34", "10.0.0.1")
            )
        )
    }

    @Test
    fun `解析失败拒绝`() {
        assertNotNull(NetworkSafety.checkUrl("http://nxdomain.example/", failing()))
        assertNotNull(NetworkSafety.checkUrl("http://empty.example/", { arrayOf() }))
    }
}
