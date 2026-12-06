package com.whale.music.ui.lyrics

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.whale.music.data.remote.LyricLine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.roundToInt

/*
 * 舞台歌词渲染 — 骨架移植自 Sonance（gxslcl/Sonance，MIT License，
 * Copyright (c) 2026 chenlucc），适配 Whale：行级 LRC（无逐字/翻译）、
 * 繁转简显示、封面主色、按歌偏移。
 */

/** 手动滚动后多久恢复自动跟随（毫秒）。 */
internal const val SCROLL_HOLD_MS = 5_000L

/** 松手惯性：速度换算成"再多走多少秒的距离" */
private const val FLING_SECONDS = 0.10f

/** 低于这个速度不做惯性 */
private const val FLING_MIN_VELOCITY = 120f

/** 播放位置平滑插值（500ms 采样 → 60fps 顺滑），暂停时贴住采样值。 */
@Composable
fun rememberSmoothPosition(positionMs: Long, isPlaying: Boolean): State<Long> {
    val pos = remember { mutableLongStateOf(positionMs) }
    val sample = remember { longArrayOf(positionMs, 0L) }
    LaunchedEffect(positionMs) {
        // 必须先取到帧时间戳，再**同一帧内**一起写 sample[0]/sample[1]：
        // 若先写新位置、下一帧才写时间戳，窗口期播放环会用「新位置 + 旧时间戳」
        // 算出超前约半秒的假进度 —— 歌词进度线会周期性往前弹一下再缩回（一闪一闪）。
        val frameTime = withFrameNanos { it }
        sample[0] = positionMs
        sample[1] = frameTime
        if (!isPlaying) pos.longValue = positionMs
    }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        while (true) {
            withFrameNanos { now ->
                val dt = ((now - sample[1]).coerceAtLeast(0L)) / 1_000_000L
                pos.longValue = sample[0] + dt
            }
        }
    }
    return pos
}

/**
 * 舞台歌词（经典 / 流体声波景深 / 黑胶环形声轨 / 3D 深空星廊）。
 *
 * @param lines 已按显示层处理（繁转简）的歌词
 * @param positionMs 播放器原始进度；偏移在这里面合成
 * @param onSeek 回传播放器应跳到的原始进度（已把偏移减回）
 */
@Composable
fun StageLyrics(
    lines: List<LyricLine>,
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    style: LyricStyle,
    fontSizeSp: Int,
    adaptMode: LyricAdaptMode,
    bgProfile: BgProfile?,
    accent: Color,
    offsetMs: Long,
    scrollHaptic: Boolean,
    /** 沉浸歌词页开关：false = 经典布局（原字号/边距/时间戳/无景深） */
    immersive: Boolean = true,
    /** 控件隐藏（闲置）时点击只负责唤醒控件，不跳歌词 —— 防止误触把歌切走 */
    tapToSeek: Boolean = true,
    onSeek: (Long) -> Unit
) {
    if (lines.isEmpty()) return
    // 换歌/换样式重置舞台与帧钟，不动已存设置
    key(lines, style) {
        val smoothPos = rememberSmoothPosition(positionMs, isPlaying)
        val nextTimes = remember(lines) { lyricNextTimes(lines.map { it.timeMs }) }
        val current = remember(smoothPos.value, offsetMs) {
            val pos = smoothPos.value + offsetMs
            lines.indexOfLast { it.timeMs <= pos + 200 }.coerceAtLeast(0)
        }

        // 当前句换行留痕（歌词页渲染链路证据：换行 + 样式，逐字走该句的 mainText 分支）
        LaunchedEffect(current, style) {
            val t = lines.getOrNull(current)?.text ?: return@LaunchedEffect
            com.whale.music.util.PlayerDebugLog.log(
                "LyricUI", "current#$current style=$style \"${t.take(24)}\""
            )
        }

        // 舞台中心（小数行号）：自动跟随走播放进度，拖动走手指，同一个值不打架
        val stage = remember { mutableFloatStateOf(current.coerceAtLeast(0).toFloat()) }
        val maxStage = remember(lines) { lines.lastIndex.toFloat() }
        val lastTouch = remember { longArrayOf(0L) }
        var dragging by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val haptics = LocalHapticFeedback.current
        val latestHaptic by rememberUpdatedState(scrollHaptic)
        val settleJob = remember { arrayOfNulls<Job>(1) }
        val returnJob = remember { arrayOfNulls<Job>(1) }

        suspend fun animateStage(target: Float, spec: AnimationSpec<Float>) {
            val anim = Animatable(stage.floatValue)
            anim.animateTo(target.coerceIn(0f, maxStage), spec) { stage.floatValue = value }
        }

        /** 松手/换句 5 秒后回到当前播放句 */
        fun scheduleReturn() {
            returnJob[0]?.cancel()
            returnJob[0] = scope.launch {
                delay(SCROLL_HOLD_MS)
                if (dragging) return@launch
                val target = current.coerceAtLeast(0).toFloat()
                if (abs(target - stage.floatValue) < 0.001f) return@launch
                settleJob[0]?.cancel()
                animateStage(target, tween(320, easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)))
            }
        }

        /** 点击某句 / 惯性收尾：平滑停到目标行 */
        fun settleTo(target: Float) {
            lastTouch[0] = android.os.SystemClock.uptimeMillis()
            returnJob[0]?.cancel()
            settleJob[0]?.cancel()
            settleJob[0] = scope.launch {
                animateStage(target, tween(320, easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)))
            }
        }

        LaunchedEffect(current, dragging) {
            if (dragging) return@LaunchedEffect
            if (android.os.SystemClock.uptimeMillis() - lastTouch[0] < SCROLL_HOLD_MS) return@LaunchedEffect
            val target = current.coerceAtLeast(0).toFloat()
            if (abs(target - stage.floatValue) < 0.001f) return@LaunchedEffect
            if (abs(target - stage.floatValue) > 3f) {
                stage.floatValue = target // 拖进度条不飞扫几百行
            } else if (style == LyricStyle.SPATIAL) {
                animateStage(target, tween(900, easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)))
            } else {
                animateStage(target, spring(dampingRatio = 0.85f, stiffness = 140f))
            }
        }

        val measurer = rememberTextMeasurer()
        BoxWithConstraints(
            Modifier.fillMaxSize().clipToBounds()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.Transparent, 0.1f to Color.Black,
                            0.9f to Color.Black, 1f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
        ) {
            val localDensity = androidx.compose.ui.platform.LocalDensity.current
            val w = with(localDensity) { maxWidth.toPx() }
            val h = with(localDensity) { maxHeight.toPx() }.coerceAtLeast(1f)
            val unit = w / 336f
            // 沉浸：歌词左右贴边（各留约 7dp 防裁切）；经典布局维持原边距
            val left = when (style) {
                LyricStyle.VINYL -> w * 0.35f
                LyricStyle.FLUID, LyricStyle.POSTER_WAVE -> with(localDensity) { 24.dp.toPx() }
                LyricStyle.SPATIAL, LyricStyle.MIRROR_LAKE, LyricStyle.CRYSTAL_VINYL -> w * 0.04f
                else -> if (immersive) 6f * unit else w * 0.04f
            }
            val rightPad = when (style) {
                LyricStyle.SPATIAL, LyricStyle.MIRROR_LAKE, LyricStyle.CRYSTAL_VINYL -> w * 0.04f
                LyricStyle.CLASSIC, LyricStyle.VINYL -> if (immersive) 6f * unit else 16f * unit
                else -> 16f * unit
            }
            val textWidth = (w - left - rightPad).coerceAtLeast(1f)
            val textWidthDp = with(localDensity) { textWidth.toDp() }
            val font = fontSizeSp * when (style) {
                LyricStyle.FLUID, LyricStyle.POSTER_WAVE -> 1.3f
                LyricStyle.SPATIAL, LyricStyle.MIRROR_LAKE, LyricStyle.CRYSTAL_VINYL -> 1.15f
                // 沉浸 / 黑胶：整体放大一档，长句折行后顶到两侧（经典布局维持原字号）
                LyricStyle.CLASSIC -> if (immersive) 1.35f else 1f
                LyricStyle.VINYL -> if (immersive) 1.18f else 1f
                else -> 1f
            }
            val mainStyle = TextStyle(
                fontSize = font.sp,
                lineHeight = (font * 1.38f).sp,
                fontWeight = FontWeight.ExtraBold
            )
            // 时间戳样式必须与测量一致，黑胶的缩进靠它（沉浸版弱化：小一号）
            val timeStyle = TextStyle(fontSize = (if (immersive) 9 else 10).sp, fontWeight = FontWeight.SemiBold)
            val reflectionStyle = TextStyle(
                fontSize = (font * 0.92f).sp,
                lineHeight = (font * 1.27f).sp,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center
            )
            val reflectionHeights = remember(lines, textWidth, fontSizeSp, localDensity, style, immersive) {
                if (style == LyricStyle.SPATIAL) lines.map {
                    measurer.measure(
                        AnnotatedString(it.text), reflectionStyle,
                        constraints = Constraints(maxWidth = textWidth.toInt().coerceAtLeast(1))
                    ).size.height.toFloat()
                } else emptyList()
            }
            // 黑胶时间戳内联左侧：实测最宽时间戳定宽，所有句子左边缘对齐
            val vinylGutterPx = remember(style, lines, localDensity, immersive) {
                if (style != LyricStyle.VINYL) {
                    0f
                } else {
                    val gap = with(localDensity) { 8.dp.toPx() }
                    val widest = lines.asSequence()
                        .map { stageTime(it.timeMs) }
                        .distinct()
                        .maxOfOrNull {
                            measurer.measure(AnnotatedString(it), timeStyle).size.width
                        } ?: 0
                    widest + gap
                }
            }
            val lyricTextWidth = (textWidth - vinylGutterPx).coerceAtLeast(1f)
            val vinylTimeWidthDp = with(localDensity) {
                (vinylGutterPx - 8.dp.toPx()).coerceAtLeast(0f).toDp()
            }
            val heights = remember(lines, textWidth, lyricTextWidth, fontSizeSp, localDensity, style, immersive) {
                lines.mapIndexed { index, line ->
                    val main = measurer.measure(
                        AnnotatedString(line.text), mainStyle,
                        constraints = Constraints(maxWidth = lyricTextWidth.toInt().coerceAtLeast(1))
                    ).size.height
                    with(localDensity) {
                        main + when (style) {
                            LyricStyle.FLUID, LyricStyle.POSTER_WAVE -> 34.dp.toPx()
                            LyricStyle.SPATIAL -> 32.dp.toPx() +
                                (reflectionHeights.getOrNull(index) ?: 0f) * 0.55f
                            LyricStyle.MIRROR_LAKE, LyricStyle.CRYSTAL_VINYL -> 32.dp.toPx()
                            // 沉浸布局：行距拉开，歌词铺满整屏
                            LyricStyle.CLASSIC -> if (immersive) 28.dp.toPx() else 18.dp.toPx()
                            else -> 18.dp.toPx()
                        }
                    }
                }
            }
            val centers = remember(heights, unit, style, immersive) {
                val minSlot = when (style) {
                    LyricStyle.FLUID, LyricStyle.POSTER_WAVE -> 76f * unit
                    // 沉浸歌词：行槽更高，可见行铺满屏幕
                    LyricStyle.CLASSIC -> if (immersive) 84f * unit else 56f * unit
                    else -> 56f * unit
                }
                val gap = (if (style == LyricStyle.CLASSIC && immersive) 24f else 18f) * unit
                lyricStageCenters(heights, minSlot, gap)
            }
            val a = stage.floatValue
            val anchorCenter = lyricStageAnchor(centers, a)
            val from = maxOf(0, floor(a).toInt() - 4)
            val to = minOf(lines.lastIndex, ceil(a).toInt() + 4)

            // 舞台装饰已上提到播放页全屏层（LyricStageDecor：0dp 贴屏幕边），
            // 这里不再绘制，文字层保持原内边距。
            // 手势检测器锚在 Unit 上、几何值走 rememberUpdatedState：
            // 控件显隐会重新测量舞台，旧写法 (centers, style) 作 key 会重启检测器，
            // 正在进行的第一次点击/拖动被吞掉（症状：第一下只唤醒了控件）。
            val centersRef = rememberUpdatedState(centers)
            val styleRef = rememberUpdatedState(style)
            val onSeekRef = rememberUpdatedState(onSeek)
            val offsetRef = rememberUpdatedState(offsetMs)
            val linesRef = rememberUpdatedState(lines)
            val stageHeightRef = rememberUpdatedState(h)
            val stageUnitRef = rememberUpdatedState(unit)
            val heightsRef = rememberUpdatedState(heights)
            val tapEnabledRef = rememberUpdatedState(tapToSeek)
            val tapPadPx = with(localDensity) { 12.dp.toPx() }
            // 单击命中：按各样式真实的 pose.y 逐行算屏幕位置，取离手指最近的那句。
            // 不依赖每行自己的 clickable，几乎透明的远行也能点中；SPATIAL 那种
            // 未来句在上方的反向排布也能命中。
            // 几何全部取「按下那一刻」的值：控件显隐会让歌词区在抬手前就开始变高变矮。
            val tapSeek = rememberUpdatedState<(Float, Float, Float, Float) -> Unit>(
                { y, stageHeightPx, anchorStage, aDown ->
                    val cs = centersRef.value
                    if (cs.size >= 2) {
                        val st = styleRef.value
                        val baseFraction =
                            if (st == LyricStyle.FLUID || st == LyricStyle.POSTER_WAVE) 0.44f else 0.5f
                        val unitPx = stageUnitRef.value
                        val lo = maxOf(0, floor(aDown).toInt() - 4)
                        val hi = minOf(cs.lastIndex, ceil(aDown).toInt() + 4)
                        var best = round(aDown).toInt().coerceIn(0, cs.lastIndex)
                        var bestDist = Float.MAX_VALUE
                        for (i in lo..hi) {
                            val pose = lyricStagePose(
                                st, i - aDown, cs[i] - anchorStage, unitPx, i, immersive
                            )
                            val d = abs(stageHeightPx * baseFraction + pose.y - y)
                            if (d < bestDist) {
                                bestDist = d
                                best = i
                            }
                        }
                        // 只认真正落在某句歌词上的点击：空白处的误触不算
                        val hitSlop = (heightsRef.value.getOrNull(best) ?: 0f) * 0.5f + tapPadPx
                        if (bestDist <= hitSlop) {
                            onSeekRef.value(
                                (linesRef.value[best].timeMs - offsetRef.value).coerceAtLeast(0L)
                            )
                            settleTo(best.toFloat())
                        }
                    }
                }
            )
            Box(
                Modifier.fillMaxSize()
                    // ① 单击：立刻跳到点中的那句（和「唤醒控件」是同一次触摸，不用点两下）
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // 沉浸闲置（控件不在）时，这一下只用来唤醒控件：不跳歌词。
                            // 想看控件后再点歌词 / 直接上下滑，才真正换句。
                            val seekAllowed = tapEnabledRef.value
                            // 按下瞬间定格几何，抬手前控件显隐改变布局也不会算歪
                            val aDown = stage.floatValue
                            val downAnchor = lyricStageAnchor(centersRef.value, aDown)
                            val downHeight = stageHeightRef.value
                            // 拖动一旦越过触摸阈值会被 ② 消费掉 → 这里拿到 null，不会误当成点击
                            val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                            up.consume()
                            if (seekAllowed) {
                                tapSeek.value(down.position.y, downHeight, downAnchor, aDown)
                            }
                        }
                    }
                    // ② 上下拖动翻看歌词
                    .pointerInput(Unit) {
                    val tracker = VelocityTracker()
                    detectVerticalDragGestures(
                        onDragStart = {
                            settleJob[0]?.cancel()
                            returnJob[0]?.cancel()
                            tracker.resetTracking()
                            dragging = true
                            lastTouch[0] = android.os.SystemClock.uptimeMillis()
                        },
                        onDragCancel = {
                            dragging = false
                            scheduleReturn()
                        },
                        onDragEnd = {
                            dragging = false
                            lastTouch[0] = android.os.SystemClock.uptimeMillis()
                            val velocity = tracker.calculateVelocity().y
                            if (abs(velocity) > FLING_MIN_VELOCITY) {
                                val cs = centersRef.value
                                val st = styleRef.value
                                // SPATIAL 的未来句在上方，方向相反
                                val travel = if (st == LyricStyle.SPATIAL) {
                                    velocity * FLING_SECONDS
                                } else {
                                    -velocity * FLING_SECONDS
                                }
                                val base = lyricStageAnchor(cs, stage.floatValue)
                                settleTo(lyricIndexAtCenter(cs, base + travel))
                            }
                            scheduleReturn()
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        val cs = centersRef.value
                        if (cs.size < 2) return@detectVerticalDragGestures
                        val base = lyricStageAnchor(cs, stage.floatValue)
                        val delta = if (styleRef.value == LyricStyle.SPATIAL) dragAmount else -dragAmount
                        val next = (base + delta).coerceIn(cs.first(), cs.last())
                        val snapped = lyricIndexAtCenter(cs, next)
                        val lineBefore = round(stage.floatValue).toInt()
                        stage.floatValue = snapped
                        // 每跨一行轻震：拖动像走过一格格齿槽（自动跟随不震）
                        if (latestHaptic && round(snapped).toInt() != lineBefore) {
                            haptics.performHapticFeedback(
                                androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove
                            )
                        }
                        tracker.addPosition(change.uptimeMillis, change.position)
                        lastTouch[0] = android.os.SystemClock.uptimeMillis()
                    }
                }
            ) {
                for (index in from..to) {
                    key(index) {
                        val line = lines[index]
                        val pose = lyricStagePose(style, index - a, centers[index] - anchorCenter, unit, index, immersive)
                        val isCurrent = index == current
                        val emphasis = if (current >= 0) pose.emphasis else 0f
                        val base = lerpColor(Color.White.copy(alpha = 0.55f), accent, emphasis)
                        val y = h * (when {
                            // 镜湖：当前句贴在地平线上方，像刚从水里冒出来
                            style == LyricStyle.MIRROR_LAKE -> 0.48f
                            style == LyricStyle.FLUID || style == LyricStyle.POSTER_WAVE -> 0.44f
                            else -> 0.5f
                        }) + pose.y
                        // 镜湖：地平线（58%h）以下一律不显示歌词；未来句在水面附近
                        // 0.50h~0.58h 区间自下而上渐显 —— 词从水里冒出来的效果
                        val lakeFade = if (style == LyricStyle.MIRROR_LAKE) {
                            ((h * 0.58f - y) / (h * 0.08f)).coerceIn(0f, 1f)
                        } else 1f
                        val color = if (bgProfile != null && shouldAdapt(isCurrent, adaptMode)) {
                            lyricColor(base, y / h, isCurrent, bgProfile)
                        } else base
                        val blurDp = with(localDensity) { pose.blur.toDp() }
                        // 沉浸居中对齐；经典布局左对齐（深空 / 镜湖 / 彩胶恒居中）
                        val centered = style == LyricStyle.SPATIAL ||
                            style == LyricStyle.MIRROR_LAKE ||
                            style == LyricStyle.CRYSTAL_VINYL ||
                            (style == LyricStyle.CLASSIC && immersive)
                        Column(
                            horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .width(textWidthDp)
                                .graphicsLayer {
                                    transformOrigin =
                                        androidx.compose.ui.graphics.TransformOrigin(if (centered) 0.5f else 0f, 0.5f)
                                    translationX = left + pose.x
                                    translationY = y - h / 2f
                                    scaleX = pose.scale
                                    scaleY = pose.scale
                                    rotationZ = pose.rotationZ
                                    rotationX = pose.rotationX
                                    cameraDistance = 700f * unit
                                    alpha = pose.opacity * lakeFade
                                }
                                .then(if (pose.blur > 0.5f) Modifier.blur(blurDp) else Modifier)
                                .zIndex(emphasis + 2f)
                                // 点击跳转统一由舞台级 tapSeek 处理（这里不再挂 clickable，
                                // 否则第一次点击会被这里的按压手势和控件显隐一起吞掉）
                                .padding(vertical = 4.dp)
                        ) {
                            // 沉浸歌词不显示行首时间戳（经典布局保留；黑胶用内联时间轴）
                            if (style != LyricStyle.VINYL && !(style == LyricStyle.CLASSIC && immersive)) {
                                Text(
                                    "${stageTime(line.timeMs)} · ${style.stageLabel}",
                                    fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                                    color = accent.copy(alpha = emphasis),
                                    modifier = Modifier.padding(bottom = 4.dp)
                                )
                            }
                            // 当前句逐字点亮（按字数估算节奏，与 Ceru 同款）；
                            // 没有逐字时间轴也照样逐字，唱完整行立即全亮。
                            // 逐字进度量化到 80ms 一档 + remember 缓存：档内复用同一
                            // 富文本实例，不再每帧重建 AnnotatedString（逐字卡顿主因）
                            val mainText: AnnotatedString = if (isCurrent && line.text.isNotEmpty()) {
                                val pos = smoothPos.value + offsetMs
                                val qKey = (pos - line.timeMs).coerceAtLeast(0L) / 80L
                                remember(line.text, qKey) {
                                    litAnnotatedText(
                                        text = line.text,
                                        lineStartMs = line.timeMs,
                                        lineEndMs = nextTimes[index] ?: durationMs,
                                        positionMs = pos,
                                        bright = color,
                                        dim = color.copy(alpha = color.alpha * 0.35f)
                                    )
                                }
                            } else {
                                remember(line.text) { AnnotatedString(line.text) }
                            }
                            if (style == LyricStyle.VINYL) {
                                Row(
                                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        stageTime(line.timeMs), style = timeStyle,
                                        // 沉浸版：当前句时间戳稍亮，其余压到很淡；经典布局原样亮色
                                        color = if (immersive) {
                                            accent.copy(alpha = 0.28f + 0.42f * emphasis)
                                        } else {
                                            accent
                                        },
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.padding(top = 5.dp).then(
                                            if (vinylTimeWidthDp > 0.dp) Modifier.width(vinylTimeWidthDp) else Modifier
                                        )
                                    )
                                    Text(
                                        mainText, color = color,
                                        style = TextStyle(
                                            fontSize = font.sp,
                                            lineHeight = (font * 1.38f).sp,
                                            fontWeight = if (emphasis > 0.5f) FontWeight.ExtraBold else FontWeight.Medium,
                                            shadow = Shadow(color.copy(alpha = emphasis * 0.5f), Offset.Zero, 18f * emphasis)
                                        ),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            } else {
                                Text(
                                    mainText, color = color,
                                    style = TextStyle(
                                        fontSize = font.sp,
                                        lineHeight = (font * 1.38f).sp,
                                        fontWeight = if (emphasis > 0.5f) FontWeight.ExtraBold else FontWeight.Medium,
                                        shadow = Shadow(color.copy(alpha = emphasis * 0.5f), Offset.Zero, 18f * emphasis),
                                        textAlign = if (centered) TextAlign.Center else TextAlign.Start
                                    )
                                )
                            }
                            when (style) {
                                LyricStyle.FLUID, LyricStyle.POSTER_WAVE, LyricStyle.CRYSTAL_VINYL -> {
                                    // 行进度只画在当前句且恒定透明度：旧行进/出不再闪
                                    if (isCurrent) {
                                        Spacer(Modifier.height(8.dp))
                                        LineProgressBeam(
                                            line, nextTimes[index], durationMs,
                                            smoothPos.value + offsetMs, 1f, accent
                                        )
                                    }
                                }
                                LyricStyle.SPATIAL -> {
                                    Spacer(Modifier.height(8.dp))
                                    val reflectionHeight = with(localDensity) {
                                        (reflectionHeights.getOrNull(index) ?: 0f).toDp()
                                    }
                                    Box(
                                        Modifier.fillMaxWidth().height(reflectionHeight * 0.55f)
                                    ) {
                                        Text(
                                            line.text, style = reflectionStyle, color = accent,
                                            modifier = Modifier.fillMaxWidth()
                                                .wrapContentHeight(Alignment.Top, unbounded = true)
                                                .requiredHeight(reflectionHeight)
                                                .graphicsLayer {
                                                    transformOrigin =
                                                        androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
                                                    scaleY = -0.55f
                                                    translationY = size.height * 0.55f
                                                    alpha = emphasis * 0.3f
                                                    compositingStrategy = CompositingStrategy.Offscreen
                                                }
                                                .drawWithContent {
                                                    drawContent()
                                                    drawRect(
                                                        Brush.verticalGradient(
                                                            listOf(Color.Transparent, Color.Black)
                                                        ),
                                                        blendMode = BlendMode.DstIn
                                                    )
                                                }
                                        )
                                    }
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 逐字点亮富文本：每个字按估算进度在「暗 → 行色」之间取色（当前句专用） */
private fun litAnnotatedText(
    text: String,
    lineStartMs: Long,
    lineEndMs: Long,
    positionMs: Long,
    bright: Color,
    dim: Color
): AnnotatedString {
    val prog = wordLightProgress(text, lineStartMs, lineEndMs, positionMs)
    return buildAnnotatedString {
        for (i in text.indices) {
            withStyle(SpanStyle(color = lerpColor(dim, bright, prog[i]))) {
                append(text[i])
            }
        }
    }
}

@Composable
private fun LineProgressBeam(
    line: LyricLine,
    nextMs: Long?,
    durationMs: Long,
    positionMs: Long,
    emphasis: Float,
    accent: Color
) {
    Canvas(Modifier.fillMaxWidth(0.72f).height(3.dp)) {
        if (emphasis <= 0f) return@Canvas
        val progress = lyricLineProgress(line.timeMs, nextMs, durationMs, positionMs)
        val end = size.width * progress
        val brush = Brush.horizontalGradient(
            listOf(accent, lerpColor(accent, Color.White, 0.45f))
        )
        drawRoundRect(
            brush, size = Size(end, size.height), alpha = emphasis,
            cornerRadius = CornerRadius(size.height)
        )
    }
}

/**
 * 装饰动效相位：播放推进、暂停定格。
 * **30fps 限频写入 + FloatState**：装饰 Canvas 只在自己的相位失效时重绘，
 * 不再靠文字层每帧全量重组捎带重绘（动画卡顿主因之一）。
 */
@Composable
private fun rememberStageMotion(isPlaying: Boolean): androidx.compose.runtime.FloatState {
    val time = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var previous = withFrameNanos { it }
        var accMs = 0L
        while (true) {
            val now = withFrameNanos { it }
            accMs += (now - previous) / 1_000_000L
            previous = now
            if (accMs >= 33) {
                time.floatValue = (time.floatValue + accMs / 1000f) % 420f
                accMs = 0L
            }
        }
    }
    return time
}

/** 3D 网格地面向纵深延伸 + 中央光晕（3D 深空星廊） */
@Composable
private fun SpatialStageDecoration(
    accent: Color,
    motion: androidx.compose.runtime.FloatState,
    unit: Float,
    textColor: Color
) {
    val canvasMod = remember { Modifier.fillMaxSize() }
    Canvas(canvasMod) {
        val horizon = Offset(size.width / 2f, size.height * 0.63f)
        val gridColor = textColor.copy(alpha = 0.055f)
        for (i in -7..7) {
            drawLine(
                gridColor, horizon + Offset(i * 8f * unit, 0f),
                Offset(size.width / 2f + i * 65f * unit, size.height), unit
            )
        }
        val phase = (motion.floatValue / 6f) % 1f
        for (i in 0..9) {
            val depth = (i + phase) / 10f
            val y = horizon.y + depth * depth * (size.height - horizon.y)
            drawLine(gridColor.copy(alpha = depth * 0.055f), Offset(0f, y), Offset(size.width, y), unit)
        }
        val radius = 130f * unit
        drawOval(
            Brush.radialGradient(
                listOf(accent.copy(alpha = 0.18f), Color.Transparent),
                Offset(size.width / 2f, size.height / 2f + 30f * unit), radius
            ),
            topLeft = Offset(size.width / 2f - radius, size.height / 2f + 5f * unit),
            size = Size(radius * 2f, 50f * unit)
        )
    }
}

/** 流体声波：底部几道缓慢起伏的波纹（流体景深） */
@Composable
private fun FluidWaveDecoration(
    accent: Color,
    motion: androidx.compose.runtime.FloatState,
    unit: Float
) {
    val canvasMod = remember { Modifier.fillMaxSize() }
    Canvas(canvasMod) {
        val baseY = size.height * 0.88f
        for (wave in 0..2) {
            val amp = (16f + wave * 8f) * unit
            val speed = 0.6f + wave * 0.25f
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo(0f, baseY + wave * 12f * unit)
                var x = 0f
                while (x <= size.width) {
                    val y = baseY + wave * 12f * unit +
                        amp * kotlin.math.sin((x / size.width * 3.14f * 2f) + motion.floatValue * speed)
                    lineTo(x, y)
                    x += 12f
                }
            }
            drawPath(
                path,
                accent.copy(alpha = 0.06f + wave * 0.02f),
                style = androidx.compose.ui.graphics.drawscope.Stroke(2.5f * unit)
            )
        }
    }
}

/**
 * 歌词舞台装饰**全屏层**（黑胶 / 流体 / 深空 / 声纹 / 彩胶 / 水波）：
 * 由播放页在歌词页 20/32dp 内边距**之外**调用，装饰直接 0dp 贴到屏幕边；
 * 文字与控件保持原内边距不变。
 *
 * 内部自管相位（30fps 限频）与重组隔离：参数不变即整体 skip，
 * 不跟文字层的平滑滚动每帧重绘。
 */
@Composable
fun LyricStageDecor(
    style: LyricStyle,
    accent: Color,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    modifier: Modifier = Modifier,
    /** 歌曲封面（透明彩胶中心的旋转中标用；null = 主色占位） */
    artwork: Any? = null
) {
    when (style) {
        LyricStyle.VINYL, LyricStyle.FLUID, LyricStyle.SPATIAL,
        LyricStyle.POSTER_WAVE, LyricStyle.CRYSTAL_VINYL, LyricStyle.MIRROR_LAKE -> Unit
        else -> return
    }
    // 流体景深沿用旧行为：相位定格（波纹不随播放摆动）
    val motion = rememberStageMotion(isPlaying && style != LyricStyle.FLUID)
    BoxWithConstraints(modifier) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val w = with(density) { maxWidth.toPx() }
        val unit = w / 336f
        when (style) {
            LyricStyle.VINYL -> VinylStageDecoration(accent, motion, unit)
            LyricStyle.FLUID -> FluidWaveDecoration(accent, motion, unit)
            LyricStyle.SPATIAL -> SpatialStageDecoration(accent, motion, unit, Color.White)
            LyricStyle.POSTER_WAVE -> PosterSoundwaveDecoration(accent, motion, unit)
            LyricStyle.MIRROR_LAKE -> MirrorLakeStageDecoration(accent, motion, unit)
            LyricStyle.CRYSTAL_VINYL -> CrystalVinylStageDecoration(
                accent, motion, unit,
                // 进度量化到 1% 档：档内参数相等 → 装饰 skip
                if (durationMs > 0) {
                    ((positionMs * 100 / durationMs).toInt() / 100f).coerceIn(0f, 1f)
                } else 0f,
                artwork
            )
            else -> Unit
        }
    }
}

/** 黑胶盘面（盘随播放转动、唱针贴在中央行高度） */
@Composable
private fun VinylStageDecoration(
    accent: Color,
    motion: androidx.compose.runtime.FloatState,
    unit: Float
) {
    // modifier 稳定实例：文字层每帧重组时参数未变 → 装饰整体 skip，不重绘
    val canvasMod = remember { Modifier.fillMaxSize() }
    Canvas(canvasMod) {
        val center = Offset(-45f * unit, size.height / 2f)
        val radius = 140f * unit
        drawCircle(Color.White.copy(alpha = 0.02f), radius + 72f * unit, center)
        drawCircle(Color.White.copy(alpha = 0.03f), radius + 32f * unit, center)
        drawCircle(Color(0xFF121318), radius, center)
        for (r in 64..138 step 6) {
            drawCircle(Color(0xFF30323C), r * unit, center,
                style = androidx.compose.ui.graphics.drawscope.Stroke(unit))
        }
        drawCircle(Color.White.copy(alpha = 0.14f), radius, center,
            style = androidx.compose.ui.graphics.drawscope.Stroke(unit))
        rotate(motion.floatValue * (360f / 14f), center) {
            drawCircle(
                Brush.radialGradient(listOf(Color(0xFFF4EFE1), Color(0xFFDCD0B8)), center, 59f * unit),
                59f * unit, center
            )
            drawLine(
                accent.copy(alpha = 0.5f), center + Offset(20f * unit, -20f * unit),
                center + Offset(42f * unit, -42f * unit), 12f * unit
            )
            drawCircle(Color(0xFF141418), 9f * unit, center)
        }
        val needle = Offset(82f * unit, center.y)
        drawLine(accent.copy(alpha = 0.18f), needle, needle + Offset(24f * unit, 0f), 10f * unit)
        drawLine(accent, needle, needle + Offset(24f * unit, 0f), 2f * unit)
        drawCircle(accent.copy(alpha = 0.18f), 10f * unit, needle + Offset(24f * unit, 0f))
        drawCircle(lerpColor(accent, Color.White, 0.7f), 4f * unit, needle + Offset(24f * unit, 0f))
    }
}

/**
 * 动态海报声纹（移植自 Sonance v2.6，MIT）：右侧雕塑声纹带随韵律起伏。
 * 38 根横条，包络居中鼓起、两端收细，随 motion 相位摆动。
 */
@Composable
private fun PosterSoundwaveDecoration(
    accent: Color,
    motion: androidx.compose.runtime.FloatState,
    unit: Float
) {
    val canvasMod = remember { Modifier.fillMaxSize() }
    Canvas(canvasMod) {
        val t = motion.floatValue
        val bars = 38
        val topY = size.height * 0.18f
        val spanH = size.height * 0.64f
        val step = spanH / bars
        val rightEdge = size.width - 14.dp.toPx()
        val barH = 3.dp.toPx()
        val corner = CornerRadius(barH * 0.5f, barH * 0.5f)
        val minLen = 5.dp.toPx()
        val maxExtra = 26.dp.toPx()
        for (i in 0 until bars) {
            val frac = i.toFloat() / (bars - 1).coerceAtLeast(1)
            val env = kotlin.math.sin(frac * kotlin.math.PI).toFloat().coerceAtLeast(0f)
            val wave = 0.5f + 0.5f * kotlin.math.sin(t * 3.1f - i * 0.34f) *
                kotlin.math.cos(t * 1.65f + i * 0.19f)
            val len = minLen + wave * maxExtra * env
            val alpha = (0.16f + wave * 0.48f * env).coerceIn(0.08f, 0.72f)
            drawRoundRect(
                color = accent.copy(alpha = alpha),
                topLeft = Offset(rightEdge - len, topY + i * step),
                size = Size(len, barH),
                cornerRadius = corner
            )
        }
    }
}

/**
 * 镜湖水波空间（移植自 Sonance v2.6，MIT）：58% 处镜湖地平线细光带 +
 * 湖面中心柔光倒影 + 22 层透视水波涟漪随韵摆动。
 */
@Composable
private fun MirrorLakeStageDecoration(
    accent: Color,
    motion: androidx.compose.runtime.FloatState,
    unit: Float
) {
    val canvasMod = remember { Modifier.fillMaxSize() }
    Canvas(canvasMod) {
        val t = motion.floatValue
        val hz = size.height * 0.58f
        val cx = size.width * 0.5f
        drawLine(
            brush = Brush.horizontalGradient(
                listOf(Color.Transparent, accent.copy(alpha = 0.38f), Color.Transparent)
            ),
            start = Offset(0f, hz),
            end = Offset(size.width, hz),
            strokeWidth = 1.dp.toPx()
        )
        val glowR = size.width * 0.56f
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(accent.copy(alpha = 0.20f), accent.copy(alpha = 0.06f), Color.Transparent),
                center = Offset(cx, hz + 22.dp.toPx()),
                radius = glowR
            ),
            topLeft = Offset(0f, hz),
            size = Size(size.width, size.height - hz)
        )
        val ripples = 22
        val maxDrop = (size.height - hz - 24.dp.toPx()).coerceAtLeast(80f)
        for (r in 0 until ripples) {
            val depth = r.toFloat() / ripples
            val y = hz + 10.dp.toPx() + depth * depth * maxDrop
            val span = size.width * (0.15f + depth * 0.36f) +
                kotlin.math.sin(t * 2.0f + r * 0.72f) * 14.dp.toPx()
            val sway = kotlin.math.sin(t * 1.35f + r * 0.9f) * (6.dp.toPx() + depth * 12.dp.toPx())
            val alpha = ((1f - depth) * 0.26f * (0.65f + 0.35f * kotlin.math.sin(t * 2.5f - r)))
                .coerceIn(0f, 0.32f)
            drawLine(
                color = accent.copy(alpha = alpha),
                start = Offset(cx - span + sway, y),
                end = Offset(cx + span + sway, y),
                strokeWidth = (1.1f + (1f - depth) * 1.2f).dp.toPx(),
                cap = StrokeCap.Round
            )
        }
    }
}

/**
 * 透明彩胶唱机（移植自 Sonance v2.6，MIT）：右上半透明磨砂水晶彩胶 +
 * 细沟槽 + 旋转高光 + 环形播放进度光弧 + 极简线性唱臂。
 * 中央封面中标暂用主色磨砂占位（后续可接真实封面）。
 */
@Composable
private fun CrystalVinylStageDecoration(
    accent: Color,
    motion: androidx.compose.runtime.FloatState,
    unit: Float,
    progress: Float,
    artwork: Any? = null
) {
    // modifier 稳定实例：参数（accent/motion/progress量化后）未变时整体 skip
    val canvasMod = remember { Modifier.fillMaxSize() }
    BoxWithConstraints(canvasMod) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val w = with(density) { maxWidth.toPx() }
        val discDiam = 256.dp
        val discPx = with(density) { discDiam.toPx() }
        val center = Offset(w - discPx * 0.24f, with(density) { 132.dp.toPx() })
        val radius = discPx * 0.5f
        Canvas(Modifier.fillMaxSize()) {
            // 柔和磨砂底盘（深色画布）
            drawCircle(
                Brush.radialGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.20f),
                        Color.White.copy(alpha = 0.08f),
                        Color.White.copy(alpha = 0.03f),
                        Color.White.copy(alpha = 0.18f)
                    ),
                    center = center,
                    radius = radius
                ),
                radius = radius,
                center = center
            )
            // 细密唱片沟槽
            var r = radius * 0.44f
            while (r < radius * 0.96f) {
                drawCircle(accent.copy(alpha = 0.09f), r, center, style = Stroke(1.dp.toPx()))
                r += 6.dp.toPx()
            }
            // 旋转高光
            rotate(motion.floatValue * (360f / 22f), center) {
                drawCircle(
                    Brush.sweepGradient(
                        0.0f to Color.Transparent,
                        0.15f to Color.White.copy(alpha = 0.18f),
                        0.32f to Color.Transparent,
                        0.68f to Color.White.copy(alpha = 0.12f),
                        0.85f to Color.Transparent,
                        1.0f to Color.Transparent,
                        center = center
                    ),
                    radius = radius,
                    center = center
                )
            }
            // 外环描边 + 播放进度光弧
            drawCircle(accent.copy(alpha = 0.22f), radius, center, style = Stroke(1.2.dp.toPx()))
            val ringR = radius + 8.dp.toPx()
            drawCircle(accent.copy(alpha = 0.12f), ringR, center, style = Stroke(1.5.dp.toPx()))
            drawArc(
                color = accent.copy(alpha = 0.85f),
                startAngle = -90f,
                sweepAngle = 360f * progress.coerceIn(0.02f, 1f),
                useCenter = false,
                topLeft = Offset(center.x - ringR, center.y - ringR),
                size = Size(ringR * 2f, ringR * 2f),
                style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
            )
            // 极简线性追踪唱臂
            val armX = size.width - 15.dp.toPx()
            val armTop = center.y - radius * 0.56f
            val armH = radius * 1.05f
            drawLine(
                brush = Brush.verticalGradient(
                    listOf(accent.copy(alpha = 0.52f), accent.copy(alpha = 0.10f)),
                    startY = armTop,
                    endY = armTop + armH
                ),
                start = Offset(armX, armTop),
                end = Offset(armX, armTop + armH),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round
            )
            val headY = armTop + armH * (0.20f + 0.58f * progress)
            drawRoundRect(
                color = accent.copy(alpha = 0.94f),
                topLeft = Offset(armX - 5.dp.toPx(), headY - 10.dp.toPx()),
                size = Size(10.dp.toPx(), 20.dp.toPx()),
                cornerRadius = CornerRadius(3.5.dp.toPx(), 3.5.dp.toPx())
            )
        }
        // 彩胶中央旋转封面中标（磨砂占位 + 轴孔）
        val coreSize = discDiam * 0.37f
        val corePx = with(density) { coreSize.toPx() }
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (center.x - corePx * 0.5f).roundToInt(),
                        (center.y - corePx * 0.5f).roundToInt()
                    )
                }
                .size(coreSize)
                .graphicsLayer { rotationZ = motion.floatValue * (360f / 22f) }
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.22f))
                .border(2.5.dp, Color.White.copy(alpha = 0.34f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            // 中心中标：真实歌曲封面（随盘旋转，22 秒一圈）；没封面时退回主色占位
            if (artwork != null) {
                coil3.compose.AsyncImage(
                    model = artwork,
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF0E0F14))
                    .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape)
            )
        }
    }
}
