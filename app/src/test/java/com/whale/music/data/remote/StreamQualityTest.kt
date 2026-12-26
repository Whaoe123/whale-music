package com.whale.music.data.remote

import com.whale.music.ncm.NcmLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamQualityTest {

    @Test
    fun ncmQualityReflectsLosslessAndBitrate() {
        val hires = qualityFromNcm(NcmLevel.HIRES, 1_500_000, "flac")
        val lossless = qualityFromNcm(NcmLevel.LOSSLESS, 900_000, "flac")
        val exHigh = qualityFromNcm(NcmLevel.EXHIGH, 320_000, "mp3")
        val standard = qualityFromNcm(NcmLevel.STANDARD, 128_000, "mp3")

        assertEquals(AudioTier.HIRES, hires.tier)
        assertEquals(AudioTier.LOSSLESS, lossless.tier)
        assertEquals("320k", exHigh.label)
        assertEquals(AudioTier.LOSSY, standard.tier)
        assertTrue(hires.score > lossless.score)
        assertTrue(lossless.score > exHigh.score)
        assertTrue(exHigh.score > standard.score)
    }

    @Test
    fun kuwoQualityUsesReturnedFormatAndBitrate() {
        val flac = qualityFromKuwo("flac", 2000)
        val mp3 = qualityFromKuwo("mp3", 320)
        val low = qualityFromKuwo("mp3", 128)

        assertEquals(AudioTier.LOSSLESS, flac.tier)
        assertEquals(AudioTier.LOSSY, mp3.tier)
        assertEquals(320_000L, mp3.bitrateBps)
        assertTrue(flac.score > mp3.score)
        assertTrue(mp3.score > low.score)
    }

    @Test
    fun biliAndLxQualityAreComparable() {
        val bili = qualityFromBili(192_000)
        val lxLossless = qualityFromLx("flac")
        val lxHires = qualityFromLx("hires")

        assertEquals(AudioTier.LOSSY, bili.tier)
        assertEquals(AudioTier.LOSSLESS, lxLossless.tier)
        assertEquals(AudioTier.HIRES, lxHires.tier)
        assertTrue(lxLossless.score > bili.score)
        assertTrue(lxHires.score > lxLossless.score)
    }

    @Test
    fun qualityDisplayUsesActualSourceAndTier() {
        val info = PlaybackQualityInfo(
            source = "kw",
            sourceLabel = sourceDisplayName("kw"),
            qualityLabel = "无损"
        )
        assertEquals("酷我 · 无损", info.display)
        assertEquals("网易云", sourceDisplayName("ncm"))
        assertEquals("B站", sourceDisplayName("bili"))
    }

    @Test
    fun pickBestPrefersHigherQualityOverSourceOrder() {
        val ncm320 = SourceCandidate(
            url = "https://ncm.example/a",
            source = "ncm",
            quality = qualityFromNcm(NcmLevel.EXHIGH, 320_000, "mp3"),
            exactMatch = true
        )
        val kuwoFlac = SourceCandidate(
            url = "https://kw.example/a",
            source = "kw",
            quality = qualityFromKuwo("flac", 2000),
            exactMatch = false
        )

        val best = pickBestCandidate(listOf(ncm320, kuwoFlac), listOf("ncm", "kw", "lx", "bili"))

        assertSame(kuwoFlac, best)
    }

    @Test
    fun pickBestUsesExactMatchThenSourceOrderForTies() {
        val ncm = SourceCandidate(
            url = "https://ncm.example/a",
            source = "ncm",
            quality = qualityFromNcm(NcmLevel.EXHIGH, 320_000, "mp3"),
            exactMatch = false
        )
        val kuwo = SourceCandidate(
            url = "https://kw.example/a",
            source = "kw",
            quality = qualityFromKuwo("mp3", 320),
            exactMatch = true
        )
        val priority = listOf("ncm", "kw", "lx", "bili")

        // 同音质：原曲目直连命中的酷我优先于跨源匹配的网易
        assertSame(kuwo, pickBestCandidate(listOf(ncm, kuwo), priority))

        // 都不可信时按设置里的音源顺序
        val ncmMatched = ncm.copy(url = "https://ncm.example/b")
        val kuwoMatched = kuwo.copy(exactMatch = false)
        assertSame(ncmMatched, pickBestCandidate(listOf(ncmMatched, kuwoMatched), priority))
    }
}
