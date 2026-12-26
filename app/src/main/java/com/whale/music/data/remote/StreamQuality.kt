package com.whale.music.data.remote

import com.whale.music.ncm.NcmLevel

/**
 * 音质层级。多音源同时取流后，靠它决定哪条流最值得听。
 *
 * 无损 / 高解析始终高于有损；有损之间再按实际码率细分。
 */
internal enum class AudioTier(val rank: Int) {
    LOSSY(0),
    LOSSLESS(1),
    HIRES(2)
}

/**
 * 一条候选流的音质。
 *
 * 无损 / 高解析只比较层级：各家自报的码率口径不同（酷我把 16bit 无损标成
 * "2000k"，网易报的是 FLAC 实际码率），横向比码率反而会选错。
 * 有损档才用实际码率区分 128k / 192k / 320k。
 */
internal data class AudioQuality(
    val tier: AudioTier,
    val bitrateBps: Long,
    val label: String
) {
    val score: Long
        get() = tier.rank.toLong() * TIER_SCORE +
            if (tier == AudioTier.LOSSY) bitrateBps.coerceAtLeast(0L) else 0L

    private companion object {
        const val TIER_SCORE = 10_000_000L
    }
}

/** 某音源解析出的一条候选流 */
internal data class SourceCandidate(
    val url: String,
    /** 与 [SourcePrefs.ALL] 一致的音源 id：ncm / kw / lx / bili */
    val source: String,
    val quality: AudioQuality,
    /** true = 用歌曲自带的平台 id 直连命中；false = 按歌名 + 歌手跨源核对 */
    val exactMatch: Boolean
)

/** 实际在播的在线音源 / 音质，给播放页展示用（示例：酷我 · 无损） */
internal data class PlaybackQualityInfo(
    val source: String,
    val sourceLabel: String,
    val qualityLabel: String
) {
    val display: String get() = "$sourceLabel · $qualityLabel"
}

internal fun sourceDisplayName(source: String): String = when (source) {
    "ncm" -> "网易云"
    "kw" -> "酷我"
    "lx" -> "lx 音源"
    "bili" -> "B站"
    else -> source
}

internal fun qualityFromNcm(level: NcmLevel, br: Int, type: String): AudioQuality {
    val container = type.lowercase()
    val lossless = container.contains("flac") ||
        level == NcmLevel.LOSSLESS ||
        level == NcmLevel.HIRES
    val tier = when {
        level == NcmLevel.HIRES -> AudioTier.HIRES
        lossless -> AudioTier.LOSSLESS
        else -> AudioTier.LOSSY
    }
    val bitrate = when {
        br > 0 -> br.toLong()
        tier == AudioTier.HIRES -> 2_000_000L
        tier == AudioTier.LOSSLESS -> 1_000_000L
        else -> 128_000L
    }
    val label = when (tier) {
        AudioTier.HIRES -> "Hi-Res"
        AudioTier.LOSSLESS -> "无损"
        else -> "${(bitrate + 500L) / 1000L}k"
    }
    return AudioQuality(tier, bitrate, label)
}

/** 酷我接口返回 format=flac / mp3，bitrate 是 kbps（无损固定报 2000） */
internal fun qualityFromKuwo(format: String, bitrateKbps: Int): AudioQuality {
    val f = format.lowercase()
    val lossless = f.contains("flac") || f.contains("ape") || f.contains("wav")
    return if (lossless) {
        AudioQuality(AudioTier.LOSSLESS, 1_000_000L, "无损")
    } else {
        val bps = bitrateKbps.coerceAtLeast(0) * 1000L
        AudioQuality(
            AudioTier.LOSSY,
            bps,
            if (bps > 0L) "${bps / 1000L}k" else "未知"
        )
    }
}

/** B 站 dash.audio 是 AAC，bandwidth 单位 bps（常见 64k / 132k / 192k） */
internal fun qualityFromBili(bandwidthBps: Long): AudioQuality {
    val bps = bandwidthBps.coerceAtLeast(0L)
    return AudioQuality(
        AudioTier.LOSSY,
        bps,
        if (bps > 0L) "${(bps + 500L) / 1000L}k" else "未知"
    )
}

/** lx 脚本返回的档位字符串：128k / 192k / 320k / flac / flac24bit / hires */
internal fun qualityFromLx(quality: String): AudioQuality {
    val q = quality.lowercase()
    return when {
        q.contains("hires") || q.contains("24bit") ->
            AudioQuality(AudioTier.HIRES, 2_000_000L, "Hi-Res")
        q.contains("flac") || q.contains("ape") || q.contains("wav") ->
            AudioQuality(AudioTier.LOSSLESS, 1_000_000L, "无损")
        q.contains("320") -> AudioQuality(AudioTier.LOSSY, 320_000L, "320k")
        q.contains("192") -> AudioQuality(AudioTier.LOSSY, 192_000L, "192k")
        q.contains("128") -> AudioQuality(AudioTier.LOSSY, 128_000L, "128k")
        else -> AudioQuality(AudioTier.LOSSY, 128_000L, "未知")
    }
}

/**
 * 选出最优候选：音质 > 原曲目直连命中 > 设置里的音源顺序。
 *
 * 只要音质不同就绝对按音质来；同音质时才看可信度和用户顺序。
 */
internal fun pickBestCandidate(
    candidates: List<SourceCandidate>,
    priority: List<String>
): SourceCandidate? {
    if (candidates.isEmpty()) return null
    val index = priority.withIndex().associate { it.value to it.index }
    var best: SourceCandidate? = null
    for (candidate in candidates) {
        val current = best
        if (current == null || isBetter(candidate, current, index)) best = candidate
    }
    return best
}

private fun isBetter(
    candidate: SourceCandidate,
    current: SourceCandidate,
    priorityIndex: Map<String, Int>
): Boolean {
    if (candidate.quality.score != current.quality.score) {
        return candidate.quality.score > current.quality.score
    }
    if (candidate.exactMatch != current.exactMatch) return candidate.exactMatch
    val candidateIndex = priorityIndex[candidate.source] ?: Int.MAX_VALUE
    val currentIndex = priorityIndex[current.source] ?: Int.MAX_VALUE
    return candidateIndex < currentIndex
}
