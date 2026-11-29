package com.whale.music.ui.player

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * 播放页背景（舞台追光）。
 *
 * ## 为什么不用「单色渐变 + 纯黑边」
 * Compose 大面积平缓渐变只有 8bit，暗部色阶之间很容易出现一条条色带；
 * 端点直接落到 `Color.Black` 又会让四周「死黑」，和封面主色断开。
 *
 * 这里按三件事重做：
 * 1. **多光源**：主追光（左上，最亮）+ 副光（右下，中间调）+ 竖向色阶
 *    （中段微亮、底部带主色压深），三色都从封面主色派生，不是单色直铺；
 * 2. **不死黑**：最深只到「主色 ↔ 0xFF121212」混合，四周再加一层带色半透明暗角；
 * 3. **噪点抖动**：最上层铺 2%~3% 的白色噪点（Dithering），把色带打散。
 */
@Composable
fun StageGradient(
    accent: Color,
    modifier: Modifier = Modifier,
    /** 光晕圆心（相对坐标 0..1），一般就是封面的位置 */
    glowCenter: Offset = Offset(0.5f, 0.36f),
    /** 光晕强度 0..1（叠加在底色上的高光亮度） */
    glowIntensity: Float = 0.55f,
    /** 色彩弥散度 0..1（越大晕染越柔和） */
    diffusion: Float = 0.45f,
    /** 暗角深度 0..0.5（有上限，防止死黑） */
    vignetteDepth: Float = 0.26f
) {
    // 主色先做「饱和度 + 明度」提升：渐变中心不能是封面原色那种灰调
    val vivid = boostColor(accent)
    val highlight = lerp(vivid, Color.White, 0.42f)
    // 边缘 = 主色的深色版（降低明度、保留饱和度）—— 暗部依然是彩色，不发脏
    val deep = deepColor(vivid)
    val deepest = deepColor(vivid, value = 0.16f)

    val glow = glowIntensity.coerceIn(0f, 1f)
    val diff = diffusion.coerceIn(0f, 1f)
    val vig = vignetteDepth.coerceIn(0f, 0.5f)
    // 弥散：API 31+ 走真正的高斯模糊，低版本靠更大的渐变半径近似
    val canBlur = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    val blurDp = (diff * 26f).dp
    val spread = 0.78f + diff * 0.35f

    Box(modifier.fillMaxSize()) {
        // ── 色彩层（会被弥散模糊）──
        Canvas(
            Modifier
                .fillMaxSize()
                .then(
                    if (canBlur && diff > 0.02f) {
                        Modifier.blur(blurDp, BlurredEdgeTreatment.Rectangle)
                    } else Modifier
                )
        ) {
            val w = size.width
            val h = size.height
            val long = max(w, h)
            val cx = w * glowCenter.x
            val cy = h * glowCenter.y

            // 底：主色深色版铺满（不是灰色蒙版）
            drawRect(
                Brush.verticalGradient(
                    0f to deep.copy(alpha = 0.92f),
                    0.55f to deep.copy(alpha = 0.80f),
                    1f to deepest.copy(alpha = 0.96f),
                    startY = 0f,
                    endY = h
                )
            )

            // 中心发散：高饱和主色向外柔和发散（强度随光晕设置）
            drawRect(
                Brush.radialGradient(
                    colors = listOf(
                        vivid.copy(alpha = 0.34f + 0.30f * glow),
                        vivid.copy(alpha = 0.18f + 0.14f * glow),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = long * spread * 0.78f
                )
            )

            // 主追光：偏左上的一团更亮（高光色，带白）
            drawRect(
                Brush.radialGradient(
                    colors = listOf(
                        highlight.copy(alpha = 0.16f + 0.26f * glow),
                        vivid.copy(alpha = 0.10f + 0.10f * glow),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.30f, h * 0.20f),
                    radius = long * spread * 0.70f
                )
            )
        }

        // ── 暗角层（保持清晰，不参与模糊）──
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val long = max(w, h)
            drawRect(
                Brush.radialGradient(
                    0f to Color.Transparent,
                    0.55f to Color.Transparent,
                    1f to deepest.copy(alpha = vig * 1.6f),
                    center = Offset(w / 2f, h / 2f),
                    radius = long * 0.76f
                )
            )
        }

        // ── 光晕层：BlendMode.Screen 滤色叠加，边缘完全透明 ──
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val short = minOf(w, h)
            val r = short * (0.55f + 0.15f * diff)
            val c = Offset(w * glowCenter.x, h * glowCenter.y)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        vivid.copy(alpha = 0.18f + 0.42f * glow),
                        vivid.copy(alpha = 0.08f + 0.20f * glow),
                        vivid.copy(alpha = 0.02f + 0.05f * glow),
                        Color.Transparent
                    ),
                    center = c,
                    radius = r
                ),
                radius = r,
                center = c,
                blendMode = BlendMode.Screen
            )
        }
    }
}

/**
 * 主色提亮提饱和（HSV：S×1.5、V×1.22，V 给个下限免得深色封面直接变灰）。
 * 渐变中心用它，画面才有封面原本的艳丽感。
 */
fun boostColor(accent: Color, satBoost: Float = 1.52f, valueBoost: Float = 1.24f): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(accent.toArgb(), hsv)
    hsv[1] = (hsv[1] * satBoost).coerceIn(0f, 1f)
    hsv[2] = (hsv[2] * valueBoost).coerceIn(0.30f, 1f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/**
 * 主色的深色版：保留饱和度，只压明度 —— 边缘/暗角用它，避免出现灰色蒙版和死黑。
 */
fun deepColor(accent: Color, value: Float = 0.28f, satBoost: Float = 1.12f): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(accent.toArgb(), hsv)
    hsv[1] = (hsv[1] * satBoost).coerceIn(0f, 1f)
    hsv[2] = value
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/** 2%~3% 白色噪点层：叠在渐变最上面，专门用来打散色带（Dithering） */
@Composable
fun NoiseOverlay(modifier: Modifier = Modifier) {
    val brush = rememberNoiseBrush()
    Box(
        modifier
            .fillMaxSize()
            .drawWithContent { drawRect(brush) }
    )
}

/**
 * 白色噪点的平铺画刷：64×64 的随机 alpha 图，Repeat 平铺。
 * 只看 alpha 不看颜色 —— 纯白噪点不会把画面染灰，只会把色阶“揉开”。
 */
@Composable
private fun rememberNoiseBrush(): ShaderBrush = remember {
    val size = 64
    val random = Random(20261125)
    val pixels = IntArray(size * size) {
        // alpha 0..10（平均约 2%），少量像素更亮一点，颗粒才不会太均匀
        val a = if (random.nextFloat() < 0.15f) 9 + random.nextInt(4) else random.nextInt(8)
        (a shl 24) or 0x00FFFFFF
    }
    val bitmap = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    val shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    ShaderBrush(shader)
}

/**
 * 卡片边缘高光（Rim light）：1px 白渐变描边，上亮下暗，模拟顶部受光。
 * 暗色背景里靠它把卡片从背景中“浮”出来。
 */
fun Modifier.rimLight(corner: Dp = 18.dp, strength: Float = 1f): Modifier =
    drawWithContent {
        drawContent()
        val r = corner.toPx()
        drawRoundRect(
            brush = Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.18f * strength),
                    Color.White.copy(alpha = 0.04f * strength)
                )
            ),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(r, r),
            style = Stroke(width = 1.dp.toPx())
        )
    }