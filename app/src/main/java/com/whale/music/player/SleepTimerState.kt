package com.whale.music.player

/**
 * 「定时关闭」（睡眠定时）的状态。
 *
 * - [Off]：未开启
 * - [Countdown]：固定时长倒计时，到点自动暂停播放
 * - [EndOfTrack]：当前这首播完后自动暂停播放
 */
sealed interface SleepTimerState {
    data object Off : SleepTimerState

    data class Countdown(
        val remainingMs: Long,
        val totalMs: Long
    ) : SleepTimerState

    data object EndOfTrack : SleepTimerState
}

/** 剩余时间：不到 1 小时显示 mm:ss，超过显示 h:mm:ss（向上取整到秒） */
fun formatSleepRemaining(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) + 999L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/** 菜单里的一行说明；未开启时为空串 */
fun sleepTimerMenuHint(state: SleepTimerState): String = when (state) {
    SleepTimerState.Off -> ""
    is SleepTimerState.Countdown -> "剩余 ${formatSleepRemaining(state.remainingMs)}"
    SleepTimerState.EndOfTrack -> "播完当前歌曲后停止"
}
