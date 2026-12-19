package com.whale.music.player

import org.junit.Assert.assertEquals
import org.junit.Test

class SleepTimerStateTest {

    @Test
    fun formatsRemainingTime() {
        assertEquals("0:00", formatSleepRemaining(0L))
        assertEquals("0:01", formatSleepRemaining(1L))
        assertEquals("1:00", formatSleepRemaining(59_001L))
        assertEquals("15:00", formatSleepRemaining(15 * 60_000L))
        assertEquals("1:00:00", formatSleepRemaining(60 * 60_000L))
        assertEquals(
            "2:05:01",
            formatSleepRemaining((2 * 3600 + 5 * 60 + 1) * 1000L)
        )
    }

    @Test
    fun menuHintDescribesState() {
        assertEquals("", sleepTimerMenuHint(SleepTimerState.Off))
        assertEquals(
            "剩余 29:59",
            sleepTimerMenuHint(SleepTimerState.Countdown(30 * 60_000L - 1_000L, 30 * 60_000L))
        )
        assertEquals(
            "播完当前歌曲后停止",
            sleepTimerMenuHint(SleepTimerState.EndOfTrack)
        )
    }
}
