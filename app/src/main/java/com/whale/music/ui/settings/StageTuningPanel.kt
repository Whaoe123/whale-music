package com.whale.music.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.whale.music.ui.player.StageTuning

/** 预设底色：跟着封面以外，想指定一种主色时用这些 */
private val BASE_PRESETS = listOf(
    Color(0xFF3B82F6), // 蓝
    Color(0xFF06B6D4), // 青
    Color(0xFF10B981), // 绿
    Color(0xFF84CC16), // 黄绿
    Color(0xFFF59E0B), // 橙
    Color(0xFFEF4444), // 红
    Color(0xFFEC4899), // 粉
    Color(0xFF8B5CF6), // 紫
    Color(0xFF64748B), // 石板灰蓝
    Color(0xFF334155)  // 深蓝灰
)

/**
 * 背景自定义调参面板（设置 → 界面）。
 *
 * 4 项参数都实时写进 [StageTuning]（SharedPreferences），播放页立刻生效。
 * 这里刻意做得很“素”：不需要调的人不用进来，进来的人一眼能看懂。
 */
@Composable
fun StageTuningPanel(onDismiss: () -> Unit) {
    val baseColor by StageTuning.baseColor.collectAsState()
    val glow by StageTuning.glowIntensity.collectAsState()
    val diffusion by StageTuning.diffusion.collectAsState()
    val vignette by StageTuning.vignette.collectAsState()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xF21C1C1E))
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            Text(
                "背景调参",
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "高级选项：不建议随意调整。画面发灰、过曝或死黑时，先点下面的「复位」。",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 11.5.sp,
                lineHeight = 17.sp
            )
            Spacer(Modifier.height(14.dp))

            // 1. BaseColor
            Text("底色", color = Color.White.copy(alpha = 0.9f), fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                AutoSwatch(selected = baseColor == null) { StageTuning.setBaseColor(null) }
                BASE_PRESETS.take(5).forEach { c -> ColorSwatch(c, baseColor == c) { StageTuning.setBaseColor(c) } }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                BASE_PRESETS.drop(5).forEach { c -> ColorSwatch(c, baseColor == c) { StageTuning.setBaseColor(c) } }
            }

            Spacer(Modifier.height(16.dp))
            // 2. GlowIntensity
            TuningSlider(
                title = "光晕强度",
                value = glow,
                range = 0f..1f,
                hint = "叠加在底色上的高光亮度（滤色混合）",
                onChange = StageTuning::setGlowIntensity
            )
            Spacer(Modifier.height(10.dp))
            // 3. Diffusion
            TuningSlider(
                title = "色彩弥散",
                value = diffusion,
                range = 0f..1f,
                hint = "越大晕染越柔和（走高斯模糊，低版本系统用大半径近似）",
                onChange = StageTuning::setDiffusion
            )
            Spacer(Modifier.height(10.dp))
            // 4. Vignette
            TuningSlider(
                title = "暗角深度",
                value = vignette,
                range = 0f..StageTuning.MAX_VIGNETTE,
                hint = "四周压暗程度，上限 0.5，防止压成死黑",
                onChange = StageTuning::setVignette
            )

            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.10f))
                        .clickable { StageTuning.reset() }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("复位", color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF3B82F6))
                        .clickable { onDismiss() }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("完成", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun TuningSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    hint: String,
    onChange: (Float) -> Unit
) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Color.White.copy(alpha = 0.9f), fontSize = 13.5.sp)
            Spacer(Modifier.weight(1f))
            Text(
                "%.2f".format(value),
                color = Color(0xFF7DD3FC),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = Color(0xFF7DD3FC),
                activeTrackColor = Color(0xFF7DD3FC),
                inactiveTrackColor = Color.White.copy(alpha = 0.15f)
            )
        )
        Text(hint, color = Color.White.copy(alpha = 0.4f), fontSize = 10.5.sp)
    }
}

@Composable
private fun ColorSwatch(color: Color, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(50))
            .background(color)
            .then(
                if (selected) {
                    Modifier.border(2.dp, Color.White, RoundedCornerShape(50))
                } else Modifier
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
    )
}

/** 「跟随封面」：不指定底色 */
@Composable
private fun AutoSwatch(selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.14f))
            .then(
                if (selected) Modifier.border(2.dp, Color.White, RoundedCornerShape(50)) else Modifier
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text("自动", color = Color.White.copy(alpha = 0.8f), fontSize = 8.sp)
    }
}