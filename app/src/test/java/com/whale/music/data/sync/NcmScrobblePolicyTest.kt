package com.whale.music.data.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class NcmScrobblePolicyTest {

    @Test
    fun `长歌的打卡门槛是 30 秒`() {
        assertEquals(30_000L, NcmScrobblePolicy.thresholdMs(240_000L))
        assertEquals(30_000L, NcmScrobblePolicy.thresholdMs(0L))
    }

    @Test
    fun `短歌的打卡门槛是一半时长`() {
        assertEquals(10_000L, NcmScrobblePolicy.thresholdMs(20_000L))
        assertEquals(30_000L, NcmScrobblePolicy.thresholdMs(60_000L))
    }

    @Test
    fun `上报秒数按实际播放且不超过歌曲时长`() {
        assertEquals(95, NcmScrobblePolicy.reportSeconds(95_800L, 240_000L))
        assertEquals(180, NcmScrobblePolicy.reportSeconds(200_000L, 180_000L))
        assertEquals(1, NcmScrobblePolicy.reportSeconds(0L, 180_000L))
    }
}
