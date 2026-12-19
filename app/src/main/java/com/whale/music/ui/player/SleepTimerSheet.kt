package com.whale.music.ui.player

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import com.whale.music.player.SleepTimerState
import com.whale.music.player.formatSleepRemaining

private val Accent = Color(0xFF6EA8FF)
private val SLEEP_PRESETS = listOf(15, 30, 45, 60, 90)
private const val MAX_CUSTOM_MINUTES = 720

/**
 * 定时关闭面板（与音效 / 歌词设置同款玻璃弹层）。
 *
 * 选项对标主流播放器：15/30/45/60/90 分钟、播完当前歌曲后停止，
 * 另加 1–720 分钟自定义时长；开启后显示倒计时，可随时取消。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SleepTimerSheet(
    viewModel: PlayerViewModel,
    bgBackdrop: Backdrop,
    onDismiss: () -> Unit
) {
    val state by viewModel.sleepTimer.collectAsState()
    var customText by rememberSaveable { mutableStateOf("") }
    val customMinutes = customText.toIntOrNull()
    val customValid = customMinutes != null && customMinutes in 1..MAX_CUSTOM_MINUTES
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current

    fun applyMinutes(minutes: Int) {
        focusManager.clearFocus()
        viewModel.setSleepTimerMinutes(minutes)
        Toast.makeText(context, "将在 $minutes 分钟后暂停播放", Toast.LENGTH_SHORT).show()
        onDismiss()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .imePadding()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
    ) {
        Column(
            Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(12.dp)
                .clip(RoundedCornerShape(22.dp))
                .drawBackdrop(
                    backdrop = bgBackdrop,
                    shape = { RoundedCornerShape(22.dp) },
                    effects = {
                        vibrancy()
                        blur(18f.dp.toPx())
                    },
                    highlight = { Highlight.Default.copy(alpha = 0.45f) },
                    shadow = { Shadow(alpha = 0.35f) },
                    onDrawSurface = { drawRect(Color.White.copy(alpha = 0.11f)) }
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { /* 拦截穿透 */ }
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 13.dp)
        ) {
            // 标题 + 关闭
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("定时关闭", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Close, null,
                        tint = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))

            // ── 当前状态 ──
            when (val current = state) {
                SleepTimerState.Off -> Text(
                    "到点自动暂停播放，不退出 App、不清空队列，醒来点播放即可继续。",
                    color = Color.White.copy(alpha = 0.42f),
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp
                )

                is SleepTimerState.Countdown -> SleepActiveCard(
                    title = "将在 ${formatSleepRemaining(current.remainingMs)} 后停止播放",
                    desc = "到点只暂停播放，醒来点播放即可继续",
                    onCancel = {
                        viewModel.cancelSleepTimer()
                        onDismiss()
                    }
                )

                SleepTimerState.EndOfTrack -> SleepActiveCard(
                    title = "当前歌曲播完后停止播放",
                    desc = "中途手动切歌，以切歌后的当前歌曲为准",
                    onCancel = {
                        viewModel.cancelSleepTimer()
                        onDismiss()
                    }
                )
            }
            Spacer(Modifier.height(14.dp))

            // ── 常用时长 ──
            Text(
                "定时停止",
                color = Color.White,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(7.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                SLEEP_PRESETS.forEach { minutes ->
                    SleepChip(
                        label = "$minutes 分钟",
                        selected = state is SleepTimerState.Countdown &&
                            (state as SleepTimerState.Countdown).totalMs == minutes * 60_000L,
                        onClick = { applyMinutes(minutes) }
                    )
                }
            }
            Spacer(Modifier.height(9.dp))

            // ── 播完当前歌曲 ──
            SleepOptionCard(
                title = "播完当前歌曲后停止",
                desc = "适合只想听完这一首",
                selected = state == SleepTimerState.EndOfTrack,
                onClick = {
                    focusManager.clearFocus()
                    viewModel.setSleepTimerEndOfTrack()
                    Toast.makeText(context, "播完当前歌曲后暂停播放", Toast.LENGTH_SHORT).show()
                    onDismiss()
                }
            )
            Spacer(Modifier.height(14.dp))

            // ── 自定义时长 ──
            Text(
                "自定义时长",
                color = Color.White,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(7.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .weight(1f)
                        .height(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(
                            0.6.dp,
                            Color.White.copy(alpha = 0.14f),
                            RoundedCornerShape(12.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    BasicTextField(
                        value = customText,
                        onValueChange = { input ->
                            customText = input.filter(Char::isDigit).take(3)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        textStyle = TextStyle(
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        ),
                        singleLine = true,
                        cursorBrush = SolidColor(Accent),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        decorationBox = { inner ->
                            Box(contentAlignment = Alignment.Center) {
                                if (customText.isEmpty()) {
                                    Text(
                                        "输入分钟数",
                                        color = Color.White.copy(alpha = 0.32f),
                                        fontSize = 12.sp
                                    )
                                }
                                inner()
                            }
                        }
                    )
                }
                Spacer(Modifier.width(7.dp))
                Text(
                    "分钟",
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 12.sp
                )
                Spacer(Modifier.width(9.dp))
                SleepStartButton(
                    enabled = customValid,
                    onClick = { customMinutes?.let(::applyMinutes) }
                )
            }
            Text(
                "支持 1–720 分钟；倒计时期间可在本面板随时取消",
                color = Color.White.copy(alpha = 0.38f),
                fontSize = 10.sp,
                lineHeight = 14.sp,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

@Composable
private fun SleepActiveCard(
    title: String,
    desc: String,
    onCancel: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Accent.copy(alpha = 0.14f))
            .border(0.6.dp, Accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(start = 13.dp, end = 10.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                desc,
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 10.5.sp,
                lineHeight = 14.sp
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.12f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onCancel
                )
                .padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            Text(
                "取消",
                color = Color.White.copy(alpha = 0.9f),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun SleepChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(
                if (selected) Accent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.08f)
            )
            .border(
                0.6.dp,
                if (selected) Accent.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.12f),
                RoundedCornerShape(50)
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(
            label,
            color = if (selected) Accent else Color.White.copy(alpha = 0.82f),
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
        )
    }
}

@Composable
private fun SleepOptionCard(
    title: String,
    desc: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) Accent.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.06f)
            )
            .border(
                0.6.dp,
                if (selected) Accent.copy(alpha = 0.4f) else Color.White.copy(alpha = 0.10f),
                RoundedCornerShape(14.dp)
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = Color.White,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(2.dp))
            Text(
                desc,
                color = Color.White.copy(alpha = 0.42f),
                fontSize = 10.5.sp
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(if (selected) Accent else Color.Transparent)
                .border(
                    1.4.dp,
                    if (selected) Accent else Color.White.copy(alpha = 0.35f),
                    CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
            }
        }
    }
}

@Composable
private fun SleepStartButton(
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (enabled) Accent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.08f))
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            "开始计时",
            color = if (enabled) Color(0xFF0B1220) else Color.White.copy(alpha = 0.3f),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
