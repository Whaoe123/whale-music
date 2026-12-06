package com.whale.music.ui.player

import android.graphics.BlurMaskFilter
import android.graphics.LinearGradient as NativeLinearGradient
import android.graphics.Path
import android.graphics.Shader as NativeShader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sin

/**
 * 进度条流光风格（移植自 Sonance v2.6.1，MIT）：
 * - [MACH_CONE] 音爆马赫锥：静态光翼，零动画耗电
 * - [STARLIGHT] 极光星芒：丝绸微光带 + 四芒星辉呼吸
 * - [PLASMA] 液态能量（默认）：马赫锥光翼 + 8 颗漂移星尘
 */
enum class ProgressGlowStyle(val id: String, val label: String) {
    OFF("off", "关闭"),
    MACH_CONE("mach_cone", "音爆马赫锥"),
    STARLIGHT("starlight", "极光星芒"),
    PLASMA("plasma", "液态能量");

    companion object {
        fun fromId(id: String?): ProgressGlowStyle =
            entries.firstOrNull { it.id == id } ?: OFF
    }
}

/**
 * 流光相位（秒）：马赫锥是静态图不需要动画；星芒 / 液态只在**播放中**驱动，
 * 暂停立即停帧（0fps 省电）。
 */
@Composable
internal fun rememberProgressGlowPhase(
    enabled: Boolean,
    style: ProgressGlowStyle,
    isPlaying: Boolean
): androidx.compose.runtime.State<Float> {
    val phase = remember { mutableFloatStateOf(0f) }
    val needAnim = enabled && isPlaying && style != ProgressGlowStyle.MACH_CONE
    LaunchedEffect(needAnim) {
        if (!needAnim) return@LaunchedEffect
        var prev = withFrameNanos { it }
        var accMs = 0L
        while (true) {
            val now = withFrameNanos { it }
            accMs += (now - prev) / 1_000_000L
            prev = now
            // 30fps 限频：流光脉冲足够顺滑，进度条重绘成本减半
            if (accMs >= 33) {
                phase.floatValue = (phase.floatValue + accMs / 1000f) % 600f
                accMs = 0L
            }
        }
    }
    return phase
}

/** 提纯光晕色度：低饱和灰/暗色进度条注入主题色并提亮饱和度，通透不发灰 */
private fun resolveLuminousGlowColor(baseColor: Color): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(baseColor.toArgb(), hsv)
    if (hsv[1] < 0.22f) hsv[1] = 0.30f
    hsv[1] = (hsv[1] * 1.35f).coerceIn(0.28f, 0.78f)
    hsv[2] = hsv[2].coerceAtLeast(0.88f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

/**
 * 进度条末端流光尾迹（无 clipRect 硬切）：
 * 星芒走丝绸光带 + 凹弧四芒星；马赫锥 / 液态共用紧致流线光翼，
 * 液态额外叠 8 颗漂移星尘。
 */
internal fun DrawScope.drawProgressCometGlow(
    tipX: Float,
    centerY: Float,
    style: ProgressGlowStyle,
    phaseSec: Float,
    isPlaying: Boolean,
    baseColor: Color
) {
    if (tipX <= 6f || size.width <= 0f || size.height <= 0f) return
    val glowHue = resolveLuminousGlowColor(baseColor)
    val hotWhite = Color.White
    val midBright = lerp(glowHue, Color.White, 0.36f)

    if (style == ProgressGlowStyle.STARLIGHT) {
        // 极光呼吸星芒：丝绸微光带 + 精致凹弧四芒星辉
        val breath = if (isPlaying) 0.84f + 0.16f * sin(phaseSec * 2.6f) else 0.92f
        val bandLen = tipX.coerceAtMost(92.dp.toPx())
        drawIntoCanvas { canvas ->
            val nc = canvas.nativeCanvas
            val bandPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.style = android.graphics.Paint.Style.FILL
                maskFilter = BlurMaskFilter(5.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
                shader = NativeLinearGradient(
                    tipX - bandLen, centerY, tipX, centerY,
                    intArrayOf(
                        glowHue.copy(alpha = 0f).toArgb(),
                        glowHue.copy(alpha = 0.40f * breath).toArgb(),
                        hotWhite.copy(alpha = 0.72f * breath).toArgb()
                    ),
                    floatArrayOf(0f, 0.62f, 1f),
                    NativeShader.TileMode.CLAMP
                )
            }
            val bandH = 4.6.dp.toPx()
            nc.drawRoundRect(
                tipX - bandLen, centerY - bandH * 0.5f, tipX, centerY + bandH * 0.5f,
                bandH * 0.5f, bandH * 0.5f, bandPaint
            )
            // 四芒菱形星辉（水平长芒 ±16dp、垂直短芒 ±8.5dp，内凹弧边）
            val sx = (tipX - 1.dp.toPx()).coerceAtLeast(0f)
            val rx = 16.dp.toPx() * breath
            val ry = 8.5.dp.toPx() * breath
            val waist = 1.6.dp.toPx() * breath
            val starPath = Path().apply {
                moveTo(sx, centerY - ry)
                quadTo(sx + waist * 0.45f, centerY - waist * 0.45f, sx + rx * 0.65f, centerY)
                quadTo(sx + waist * 0.45f, centerY + waist * 0.45f, sx, centerY + ry)
                quadTo(sx - waist * 0.55f, centerY + waist * 0.45f, sx - rx, centerY)
                quadTo(sx - waist * 0.55f, centerY - waist * 0.45f, sx, centerY - ry)
                close()
            }
            val starHaloPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.style = android.graphics.Paint.Style.FILL
                maskFilter = BlurMaskFilter(3.2.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
                color = glowHue.copy(alpha = 0.75f * breath).toArgb()
            }
            nc.drawPath(starPath, starHaloPaint)
            val starCorePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.style = android.graphics.Paint.Style.FILL
                color = hotWhite.copy(alpha = 0.94f).toArgb()
            }
            nc.drawPath(starPath, starCorePaint)
        }
        val coreR = 3.8.dp.toPx() * breath
        val coreCenter = Offset((tipX - 1.dp.toPx()).coerceAtLeast(0f), centerY)
        drawCircle(
            brush = Brush.radialGradient(
                0.0f to hotWhite.copy(alpha = 0.96f),
                0.55f to midBright.copy(alpha = 0.45f),
                1.0f to glowHue.copy(alpha = 0f),
                center = coreCenter,
                radius = coreR * 2f
            ),
            radius = coreR * 2f,
            center = coreCenter
        )
        return
    }

    // 马赫锥 / 液态共用：紧致流线光翼（外层彩色 + 内层白热光刃）
    val wingLen = (tipX * 0.68f).coerceIn(42.dp.toPx(), 124.dp.toPx()).coerceAtMost(tipX)
    val tipInset = (tipX - 3.dp.toPx()).coerceAtLeast(0f)
    val tailX = (tipInset - wingLen).coerceAtLeast(0f)
    val bellyX = (tipInset - wingLen * 0.36f).coerceAtLeast(0f)

    drawIntoCanvas { canvas ->
        val nc = canvas.nativeCanvas
        // 1. 外层彩色流线光翼
        val outerY = 7.4.dp.toPx()
        val outerPath = Path().apply {
            moveTo(tipInset, centerY)
            cubicTo(
                tipInset - wingLen * 0.14f, centerY - outerY * 0.92f,
                bellyX, centerY - outerY, tailX, centerY
            )
            cubicTo(
                bellyX, centerY + outerY,
                tipInset - wingLen * 0.14f, centerY + outerY * 0.92f, tipInset, centerY
            )
            close()
        }
        val outerPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.style = android.graphics.Paint.Style.FILL
            maskFilter = BlurMaskFilter(6.5.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
            shader = NativeLinearGradient(
                tailX, centerY, tipInset.coerceAtLeast(tailX + 1f), centerY,
                intArrayOf(
                    glowHue.copy(alpha = 0f).toArgb(),
                    glowHue.copy(alpha = 0.50f).toArgb(),
                    midBright.copy(alpha = 0.74f).toArgb(),
                    hotWhite.copy(alpha = 0.48f).toArgb()
                ),
                floatArrayOf(0f, 0.42f, 0.80f, 1f),
                NativeShader.TileMode.CLAMP
            )
        }
        nc.drawPath(outerPath, outerPaint)

        // 2. 内层高亮白热光刃
        val innerLen = (wingLen * 0.58f).coerceAtLeast(18.dp.toPx())
            .coerceAtMost(tipInset.coerceAtLeast(1f))
        val innerTailX = (tipInset - innerLen).coerceAtLeast(0f)
        val innerY = 3.4.dp.toPx()
        val innerPath = Path().apply {
            moveTo(tipInset, centerY)
            cubicTo(
                tipInset - innerLen * 0.18f, centerY - innerY,
                tipInset - innerLen * 0.5f, centerY - innerY * 0.85f, innerTailX, centerY
            )
            cubicTo(
                tipInset - innerLen * 0.5f, centerY + innerY * 0.85f,
                tipInset - innerLen * 0.18f, centerY + innerY, tipInset, centerY
            )
            close()
        }
        val innerPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.style = android.graphics.Paint.Style.FILL
            maskFilter = BlurMaskFilter(3.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
            shader = NativeLinearGradient(
                innerTailX, centerY, tipInset.coerceAtLeast(innerTailX + 1f), centerY,
                intArrayOf(
                    midBright.copy(alpha = 0f).toArgb(),
                    midBright.copy(alpha = 0.66f).toArgb(),
                    hotWhite.copy(alpha = 0.94f).toArgb()
                ),
                floatArrayOf(0f, 0.52f, 1f),
                NativeShader.TileMode.CLAMP
            )
        }
        nc.drawPath(innerPath, innerPaint)
    }

    // 液态能量专属：8 颗大小错落、带柔光晕的漂移星尘
    if (style == ProgressGlowStyle.PLASMA && tipX > 20.dp.toPx()) {
        val driftT = if (isPlaying) phaseSec else 0.35f
        for (i in 0 until 8) {
            val seed = i * 1.37f + 0.18f
            val speed = 0.52f + (i % 4) * 0.19f
            val life = (driftT * speed + seed) % 1f
            val px = tipX - 4.dp.toPx() - life * (52.dp.toPx() + (i % 3) * 18.dp.toPx())
            if (px < 4f) continue
            val dir = if (i % 2 == 0) 1f else -1f
            val spread = (2.8f + (i % 3) * 2.6f).dp.toPx()
            val py = centerY + dir * spread * (0.35f + life * 0.95f) +
                sin(driftT * 3.4f + seed * 2f) * 1.6.dp.toPx()
            val env = sin(life * Math.PI).toFloat().coerceAtLeast(0f)
            val twinkle = 0.65f + 0.35f * sin(driftT * 6.5f + seed * 3.1f)
            val a = (env * twinkle * 0.88f).coerceIn(0f, 1f)
            val coreR = (if (i % 3 == 0) 1.8.dp.toPx() else 1.15.dp.toPx()) * (1f - life * 0.35f)
            drawCircle(
                brush = Brush.radialGradient(
                    0.0f to hotWhite.copy(alpha = a * 0.85f),
                    0.45f to glowHue.copy(alpha = a * 0.42f),
                    1.0f to glowHue.copy(alpha = 0f),
                    center = Offset(px, py),
                    radius = coreR * 3.2f
                ),
                radius = coreR * 3.2f,
                center = Offset(px, py)
            )
            drawCircle(color = hotWhite.copy(alpha = a), radius = coreR, center = Offset(px, py))
        }
    }
}

/**
 * 发光进度条（Capsule Bloom）—— 材质与动画对照 AuraPlayer 效果独立重写：
 *
 * - 胶囊轨道 + 填充段外扩模糊光晕（BlurMaskFilter 渐变）
 * - 头部椭圆光环（横 1.45 / 纵 0.616 压扁），拖动时更亮更大
 * - 填充芯：主色 → 白 渐变胶囊
 * - 动画：拖动时轨道弹性加粗（spring）、进度平滑追值（线性插值），
 *   拖动松手吸附后无缝续走
 */
@Composable
internal fun GlowProgressBar(
    value: Float,
    accent: Color,
    modifier: Modifier = Modifier,
    /** 轨道粗细 */
    thickness: Dp = 6.5.dp,
    /** 拖动时轨道粗细 */
    dragThickness: Dp = 8.5.dp,
    /** 头部光环（迷你条等小场景关掉） */
    halo: Boolean = true,
    /** 头部光环尺寸（细线模式调小，免得光环比线还粗） */
    haloSize: Dp = 18.5.dp,
    /** 外扩光晕 */
    bloom: Boolean = true,
    /** 流光尾迹风格（OFF = 关；见 [ProgressGlowStyle]） */
    glowStyle: ProgressGlowStyle = ProgressGlowStyle.OFF,
    /** 当前是否在播放（星芒呼吸 / 星尘漂移用；暂停停帧） */
    isPlaying: Boolean = false,
    /** 连续拖动回调（null = 不可拖） */
    onSeek: ((Float) -> Unit)? = null,
    /** 松手提交最终位置 */
    onSeekFinished: (Float) -> Unit = {}
) {
    val haptics = LocalHapticFeedback.current
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    // 平滑追值：播放进度约 500ms 才更新一次，线性插值成连续动画；
    // 大跳变（切歌）直接跳，拖动时实时跟手
    val target = if (dragging) dragFraction else value.coerceIn(0f, 1f)
    val animated = remember { Animatable(value.coerceIn(0f, 1f)) }
    LaunchedEffect(target, dragging) {
        when {
            dragging -> animated.snapTo(target)
            abs(animated.value - target) > 0.25f -> animated.snapTo(target)
            else -> animated.animateTo(target, tween(520, easing = LinearEasing))
        }
    }

    // 拖动加粗（回弹手感）
    val thicknessAnim by animateDpAsState(
        targetValue = if (dragging) dragThickness else thickness,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "glowProgressThickness"
    )

    // 流光相位：星芒 / 液态只在播放中跑帧，暂停立即 0fps
    val glowOn = glowStyle != ProgressGlowStyle.OFF
    val glowPhase = rememberProgressGlowPhase(glowOn, glowStyle, isPlaying)

    Canvas(
        modifier = modifier
            .then(
                if (onSeek != null) {
                    Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            dragging = true
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            dragFraction = (down.position.x / size.width.coerceAtLeast(1))
                                .coerceIn(0f, 1f)
                            onSeek(dragFraction)
                            var pressed = true
                            while (pressed) {
                                val event = awaitPointerEvent()
                                val pointer =
                                    event.changes.firstOrNull { it.id == down.id } ?: break
                                pointer.consume()
                                dragFraction =
                                    (pointer.position.x / size.width.coerceAtLeast(1))
                                        .coerceIn(0f, 1f)
                                onSeek(dragFraction)
                                pressed = pointer.pressed
                            }
                            dragging = false
                            onSeekFinished(dragFraction)
                        }
                    }
                } else Modifier
            )
    ) {
        drawCapsuleBloomProgress(
            fraction = animated.value,
            dragging = dragging,
            thicknessPx = thicknessAnim.toPx().coerceAtMost(size.height),
            accentColor = accent,
            halo = halo,
            haloSize = haloSize,
            bloom = bloom,
            glowStyle = glowStyle,
            glowPhase = glowPhase.value,
            isPlaying = isPlaying
        )
    }
}

/** 胶囊光晕进度条绘制：轨道 → 模糊光晕 → 流光尾迹 → 头部光环 → 渐变芯 */
private fun DrawScope.drawCapsuleBloomProgress(
    fraction: Float,
    dragging: Boolean,
    thicknessPx: Float,
    accentColor: Color,
    halo: Boolean,
    haloSize: Dp,
    bloom: Boolean,
    glowStyle: ProgressGlowStyle,
    glowPhase: Float,
    isPlaying: Boolean
) {
    val cy = size.height / 2f
    val top = cy - thicknessPx / 2f
    val corner = CornerRadius(thicknessPx / 2f, thicknessPx / 2f)

    // 轨道
    drawRoundRect(
        color = Color.White.copy(alpha = 0.14f),
        topLeft = Offset(0f, top),
        size = Size(size.width, thicknessPx),
        cornerRadius = corner
    )

    val rawFill = (size.width * fraction).coerceIn(0f, size.width)
    if (rawFill <= 0.5f) return

    val fillWidth = rawFill.coerceAtLeast(thicknessPx).coerceAtMost(size.width)
    val headX = (rawFill - thicknessPx * 0.25f).coerceIn(thicknessPx * 0.5f, size.width)

    // ── 外扩模糊光晕（芯的溢出光）──
    if (bloom) {
        val expandY = (if (dragging) 1.55.dp else 1.1.dp).toPx()
        val maxBlurExtent = (cy - thicknessPx / 2f - expandY - 0.5.dp.toPx()).coerceAtLeast(1f)
        val blurPx = (if (dragging) 7.4.dp else 5.9.dp).toPx().coerceAtMost(maxBlurExtent * 0.72f)

        val auraStart = lerp(Color.White, accentColor, 0.35f).copy(alpha = 0.22f)
        val auraEnd = accentColor.copy(alpha = 0.62f)

        drawIntoCanvas { canvas ->
            val glowPaint = android.graphics.Paint().apply {
                isAntiAlias = true
                maskFilter = BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
                shader = NativeLinearGradient(
                    0f, cy, fillWidth.coerceAtLeast(1f), cy,
                    intArrayOf(auraStart.toArgb(), auraEnd.toArgb()),
                    floatArrayOf(0f, 1f),
                    NativeShader.TileMode.CLAMP
                )
            }
            canvas.nativeCanvas.drawRoundRect(
                0f,
                top - expandY,
                fillWidth,
                top + thicknessPx + expandY,
                (thicknessPx + expandY * 2f) / 2f,
                (thicknessPx + expandY * 2f) / 2f,
                glowPaint
            )
        }
    }

    // ── 流光尾迹（在光环之下、光晕之上）：白热光尖充当播放头 ──
    val glowOn = glowStyle != ProgressGlowStyle.OFF
    if (glowOn && fillWidth > 0.5f) {
        drawProgressCometGlow(
            tipX = fillWidth,
            centerY = cy,
            style = glowStyle,
            phaseSec = glowPhase,
            isPlaying = isPlaying,
            baseColor = accentColor
        )
    }

    // ── 头部椭圆光环（流光开启时隐藏，让光尖当播放头；拖动时仍显示便于定位）──
    if (halo && (!glowOn || dragging)) {
        val haloRadius = (if (dragging) haloSize * 1.19f else haloSize).toPx()
        val maxVerticalScale =
            ((cy - 0.5.dp.toPx()).coerceAtLeast(1f) / haloRadius).coerceIn(0.2f, 1f)
        val haloScaleY = minOf(0.616f, maxVerticalScale)
        withTransform({
            translate(headX, cy)
            scale(1.45f, haloScaleY, pivot = Offset.Zero)
        }) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = if (dragging) 0.72f else 0.58f),
                        lerp(Color.White, accentColor, 0.45f).copy(alpha = 0.20f),
                        Color.Transparent
                    ),
                    center = Offset.Zero,
                    radius = haloRadius
                ),
                radius = haloRadius,
                center = Offset.Zero
            )
        }
    }

    // ── 渐变芯：主色 → 白；流光开启时末端 ramp 提亮到白热尖 ──
    val coreStart = lerp(accentColor, Color.White, 0.18f)
    val coreEnd = lerp(accentColor, Color.White, 0.92f)
    val coreBrush: Brush = if (glowOn) {
        val rampStart = ((fillWidth - 64.dp.toPx()) / fillWidth).coerceIn(0f, 0.88f)
        val mid = (rampStart + (1f - rampStart) * 0.62f).coerceIn(rampStart, 0.96f)
        val tipMid = lerp(accentColor, Color.White, 0.48f)
        Brush.horizontalGradient(
            0.0f to accentColor,
            rampStart to accentColor,
            mid to tipMid,
            1.0f to Color.White,
            startX = 0f,
            endX = fillWidth.coerceAtLeast(1f)
        )
    } else {
        Brush.horizontalGradient(
            colors = listOf(coreStart, coreEnd),
            startX = 0f,
            endX = fillWidth.coerceAtLeast(1f)
        )
    }
    drawRoundRect(
        brush = coreBrush,
        topLeft = Offset(0f, top),
        size = Size(fillWidth, thicknessPx),
        cornerRadius = corner
    )
}
