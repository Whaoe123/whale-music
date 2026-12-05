package com.whale.music.ui.lyrics

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** 逐字点亮估算（wordLightProgress）纯逻辑单测 */
class WordLightProgressTest {

    @Test
    fun `空文本返回空数组`() {
        assertEquals(0, wordLightProgress("", 0, 1000, 0).size)
    }

    @Test
    fun `起点之前全暗`() {
        val p = wordLightProgress("素颜", 1000, 3000, 500)
        assertArrayEquals(floatArrayOf(0f, 0f), p, 0.001f)
    }

    @Test
    fun `唱完整行全亮`() {
        val p = wordLightProgress("素颜", 1000, 3000, 3000)
        assertArrayEquals(floatArrayOf(1f, 1f), p, 0.001f)
        // 超过行尾也全亮
        val p2 = wordLightProgress("素颜", 1000, 3000, 99999)
        assertArrayEquals(floatArrayOf(1f, 1f), p2, 0.001f)
    }

    @Test
    fun `行中按字均分`() {
        // 4 个字，行时长 4000ms：1000ms 时第 1 个字亮完、其余暗
        val p = wordLightProgress("abcd", 0, 4000, 1000)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 0f), p, 0.001f)
        // 2500ms：前两个字亮、第三个字过半
        val p2 = wordLightProgress("abcd", 0, 4000, 2500)
        assertArrayEquals(floatArrayOf(1f, 1f, 0.5f, 0f), p2, 0.001f)
    }

    @Test
    fun `当前字线性渐变`() {
        // 2 个字、行 2000ms：500ms 时第 1 个字亮到 0.5
        val p = wordLightProgress("ab", 0, 2000, 500)
        assertArrayEquals(floatArrayOf(0.5f, 0f), p, 0.001f)
    }

    @Test
    fun `无时长信息过起点即整行亮`() {
        val before = wordLightProgress("xy", 1000, 1000, 999)
        assertArrayEquals(floatArrayOf(0f, 0f), before, 0.001f)
        val after = wordLightProgress("xy", 1000, 1000, 1000)
        assertArrayEquals(floatArrayOf(1f, 1f), after, 0.001f)
    }

    @Test
    fun `数组长度与文本一致`() {
        val text = "我们之间的故事还不多"
        val p = wordLightProgress(text, 0, 10000, 3333)
        assertEquals(text.length, p.size)
        // 单调不增：前面的字不会比后面的暗
        for (i in 1 until p.size) {
            org.junit.Assert.assertTrue(p[i] <= p[i - 1])
        }
    }
}
