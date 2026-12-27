package com.whale.music.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.whale.music.R
import com.whale.music.data.lx.MarketItem
import com.whale.music.ui.player.PlayerViewModel
import com.whale.music.update.UpdateViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置页（第四页）—— 现在散落在播放页弹窗 / 汽水页里的设置都收拢到这：
 * 启动自动播放、检测更新、清理缓存、调试日志导出。
 * lx 音源管理在这一节加入（见 LxSourceSection）。
 */
@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val playerVm: PlayerViewModel = hiltViewModel()
    val updateVm: UpdateViewModel = hiltViewModel()
    val updateState by updateVm.state.collectAsState()

    var autoplay by remember { mutableStateOf(viewModel.autoplayEnabled()) }
    // 底部导航栏 / 播放页开关（默认开启）
    val navBarEnabled by viewModel.navBarEnabled.collectAsState()
    val playerPageEnabled by viewModel.playerPageEnabled.collectAsState()
    // 播放体验（淡入淡出 / 预缓存后续歌曲）
    val fadeEnabled by viewModel.fadeEnabled.collectAsState()
    val prefetchEnabled by viewModel.prefetchEnabled.collectAsState()
    // 网易云同步（收藏自动刷新 / 听歌记录）
    val ncmAutoSyncEnabled by viewModel.ncmAutoSyncEnabled.collectAsState()
    val ncmScrobbleEnabled by viewModel.ncmScrobbleEnabled.collectAsState()
    // 新版背景渲染（多光源 + 光晕 + 噪点）开关
    val stageBackgroundEnabled by viewModel.stageBackground.collectAsState()
    // 进度条流光风格 id（off / mach_cone / starlight / plasma）
    val progressGlowId by viewModel.progressGlow.collectAsState()
    // 背景自定义调参面板
    var showTuning by remember { mutableStateOf(false) }
    // 分区折叠：默认全部收起，点标题展开（页面更整洁）
    var secPlay by rememberSaveable { mutableStateOf(false) }
    var secNcm by rememberSaveable { mutableStateOf(false) }
    var secUi by rememberSaveable { mutableStateOf(false) }
    var secGlass by rememberSaveable { mutableStateOf(false) }
    var secUpdate by rememberSaveable { mutableStateOf(false) }
    var secCache by rememberSaveable { mutableStateOf(false) }
    var secAbout by rememberSaveable { mutableStateOf(false) }
    // 播放音源多选（默认四个全开；同时取流选最优，顺序只做同音质时的优先）
    var secSource by rememberSaveable { mutableStateOf(false) }
    var secLyric by rememberSaveable { mutableStateOf(false) }
    var secDebug by rememberSaveable { mutableStateOf(false) }
    val sourceEnabled by viewModel.sourceEnabled.collectAsState()
    // 调试日志（播放/歌词/通知链路；导出发回用于定位问题）
    var logCount by remember { mutableStateOf(com.whale.music.util.PlayerDebugLog.count()) }
    // 液态玻璃（GlassPrefs：折射 / 厚度 / 色散 / 模糊 / 高光，全局玻璃控件实时生效）
    val glassRefraction by com.whale.music.util.GlassPrefs.refraction.collectAsState()
    val glassThickness by com.whale.music.util.GlassPrefs.thickness.collectAsState()
    val glassDispersion by com.whale.music.util.GlassPrefs.dispersion.collectAsState()
    val glassBlur by com.whale.music.util.GlassPrefs.blur.collectAsState()
    val glassHighlight by com.whale.music.util.GlassPrefs.highlight.collectAsState()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // ── 材质背景：与发现页 / 曲库同一套「封面模糊 + 暗色遮罩」 ──
        val artwork by playerVm.artwork.collectAsState()
        Crossfade(
            targetState = artwork,
            animationSpec = tween(1200),
            label = "settings_bg"
        ) { uri ->
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(uri)
                    .size(512, 512)
                    .build(),
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .blur(64.dp),
                contentScale = ContentScale.Crop,
                colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(2.0f) }),
                alpha = 0.9f,
                placeholder = painterResource(R.drawable.default_album_art),
                error = painterResource(R.drawable.default_album_art),
                fallback = painterResource(R.drawable.default_album_art)
            )
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 20.dp)
                // 底部给迷你条 + 底部导航让位（导航关掉时只给迷你条留）
                .padding(bottom = if (navBarEnabled) 170.dp else 100.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
        Spacer(Modifier.height(6.dp))
        Text(
            "设置",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )

        // ───────── 播放 ─────────
        SettingsCard(
            title = "播放",
            expanded = secPlay,
            onToggle = { secPlay = !secPlay }
        ) {
            // 启动自动播放（搬自汽水页开关）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.weight(1f)) {
                    Text("启动自动播放", color = Color.White, fontSize = 15.sp)
                    Text(
                        "打开 App 自动接着上次的歌单播",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = autoplay,
                    onCheckedChange = {
                        autoplay = it
                        viewModel.setAutoplayEnabled(it)
                    },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Color(0xFF60A5FA),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                    )
                )
            }
            Spacer(Modifier.height(10.dp))
            SettingsDivider()
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.weight(1f)) {
                    Text("淡入淡出", color = Color.White, fontSize = 15.sp)
                    Text(
                        "播放、继续和切歌时淡入音量，暂停时淡出；关闭则立即切换",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = fadeEnabled,
                    onCheckedChange = { viewModel.setFadeEnabled(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Color(0xFF60A5FA),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                    )
                )
            }
            Spacer(Modifier.height(10.dp))
            SettingsDivider()
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.weight(1f)) {
                    Text("预缓存后续歌曲", color = Color.White, fontSize = 15.sp)
                    Text(
                        "播放时提前缓存后面 3 首在线歌，切歌不用临时等待；会额外消耗流量",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = prefetchEnabled,
                    onCheckedChange = { viewModel.setPrefetchEnabled(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Color(0xFF60A5FA),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                    )
                )
            }
        }

        // ───────── 网易云同步 ─────────
        SettingsCard(
            title = "网易云同步",
            expanded = secNcm,
            onToggle = { secNcm = !secNcm }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.weight(1f)) {
                    Text("自动同步网易云收藏", color = Color.White, fontSize = 15.sp)
                    Text(
                        "打开 App 时自动刷新「我喜欢的音乐」；之后回到前台，5 分钟内不重复请求。需先登录网易云",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
                Switch(
                    checked = ncmAutoSyncEnabled,
                    onCheckedChange = { viewModel.setNcmAutoSyncEnabled(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Color(0xFF60A5FA),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                    )
                )
            }
            Spacer(Modifier.height(10.dp))
            SettingsDivider()
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.weight(1f)) {
                    Text("同步听歌记录", color = Color.White, fontSize = 15.sp)
                    Text(
                        "播放满 30 秒（短歌为一半）后，切歌时把歌曲和实际听歌时长写入网易云" +
                            "「最近播放 / 听歌排行」；未登录或关闭时不发送",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
                Switch(
                    checked = ncmScrobbleEnabled,
                    onCheckedChange = { viewModel.setNcmScrobbleEnabled(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Color(0xFF60A5FA),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                    )
                )
            }
        }

        // ───────── 播放音源（多选；同时取流，按音质选最优） ─────────
        SettingsCard(
            title = "播放音源",
            expanded = secSource,
            onToggle = { secSource = !secSource }
        ) {
            Text(
                "开启的音源会同时取流，按音质选最优（无损 / Hi-Res > 320k > 更低码率）。" +
                    "下方顺序只在音质相同时作为优先；只勾一个 = 只用它出声；至少要保留一个。",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Spacer(Modifier.height(8.dp))
            val sourceRows = listOf(
                Triple("ncm", "网易云", "EAPI 直连，会员可拿无损"),
                Triple("kw", "酷我", "曲库大，优先无损 FLAC，再降 320k"),
                Triple("lx", "lx 脚本", "导入的洛雪自定义音源"),
                Triple("bili", "哔哩哔哩", "搜视频取音频流，最后兜底")
            )
            sourceRows.forEachIndexed { i, (id, name, hint) ->
                if (i > 0) {
                    Spacer(Modifier.height(6.dp))
                    SettingsDivider()
                    Spacer(Modifier.height(6.dp))
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // 序号：同一音质时的优先顺序
                    Text(
                        "${i + 1}",
                        color = Color(0xFF60A5FA),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(18.dp)
                    )
                    Column(Modifier.weight(1f)) {
                        Text(name, color = Color.White, fontSize = 15.sp)
                        Text(
                            hint,
                            color = Color.White.copy(alpha = 0.45f),
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = id in sourceEnabled,
                        onCheckedChange = { on ->
                            if (!viewModel.setSourceEnabled(id, on)) {
                                android.widget.Toast
                                    .makeText(context, "至少保留一个音源", android.widget.Toast.LENGTH_SHORT)
                                    .show()
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = Color(0xFF60A5FA),
                            uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                            uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                        )
                    )
                }
            }
        }

        // ───────── 本地歌词（歌曲同目录的同名 .lrc） ─────────
        SettingsCard(
            title = "本地歌词",
            expanded = secLyric,
            onToggle = { secLyric = !secLyric }
        ) {
            val allFiles = rememberAllFilesAccess()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !allFiles) { openAllFilesSettings(context) }
            ) {
                Column(Modifier.weight(1f)) {
                    Text("读取同名 .lrc", color = Color.White, fontSize = 15.sp)
                    Text(
                        if (allFiles) "已开启：同目录的 .lrc 优先于联网歌词"
                        else "需要「所有文件访问」权限，点这里去开",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (allFiles) "已开启" else "去授权",
                    color = if (allFiles) Color(0xFF4ADE80) else Color(0xFF60A5FA),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                ".lrc 要和歌曲文件同名、放在同一个文件夹（UTF-8 / GBK 都能读）。" +
                    "读不到就自动回落网易 → 酷我 → lx 脚本，不影响播放。",
                color = Color.White.copy(alpha = 0.4f),
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
        }

        // ───────── 界面（播放页 / 底部导航栏开关） ─────────
        SettingsCard(
            title = "界面",
            expanded = secUi,
            onToggle = { secUi = !secUi }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("播放页", color = Color.White, fontSize = 15.sp)
                    Text(
                        "关掉后隐藏播放页，用迷你播放条控制播放",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = playerPageEnabled,
                    onCheckedChange = { viewModel.setPlayerPageEnabled(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Color(0xFF60A5FA),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                    )
                )
            }
            Spacer(Modifier.height(10.dp))
            SettingsDivider()
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("底部导航栏", color = Color.White, fontSize = 15.sp)
                    Text(
                        "关掉后隐藏底部导航，左右滑动切换页面",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = navBarEnabled,
                    onCheckedChange = { viewModel.setNavBarEnabled(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Color(0xFF60A5FA),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                    )
                )
            }
            Spacer(Modifier.height(10.dp))
            SettingsDivider()
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("新版背景渲染", color = Color.White, fontSize = 15.sp)
                    Text(
                        "多光源渐变 + 封面光晕 + 噪点抖动；关掉回到旧的纯黑渐变",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = stageBackgroundEnabled,
                    onCheckedChange = { viewModel.setStageBackground(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Color(0xFF60A5FA),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                    )
                )
            }
            Spacer(Modifier.height(10.dp))
            SettingsDivider()
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("背景调参", color = Color.White, fontSize = 15.sp)
                    Text(
                        "底色 / 光晕 / 弥散 / 暗角。高级选项，不建议随意调整",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.10f))
                        .clickable { showTuning = true }
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text("调整", color = Color(0xFF7DD3FC), fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            SettingsDivider()
            Spacer(Modifier.height(6.dp))
            // 进度条流光（Sonance 同款三套风格）
            Column {
                Text("进度条流光", color = Color.White, fontSize = 15.sp)
                Text(
                    "播放页进度条末端的流光尾迹：播放时脉冲，暂停自动停帧",
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 11.sp
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.whale.music.ui.player.ProgressGlowStyle.entries.forEach { st ->
                        val sel = progressGlowId == st.id
                        Text(
                            st.label,
                            fontSize = 12.sp,
                            color = if (sel) Color.White else Color.White.copy(alpha = 0.55f),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(
                                    if (sel) Color(0xFF60A5FA).copy(alpha = 0.28f)
                                    else Color.White.copy(alpha = 0.08f)
                                )
                                .clickable { viewModel.setProgressGlow(st.id) }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }

        if (showTuning) {
            StageTuningPanel(onDismiss = { showTuning = false })
        }

        // ───────── 液态玻璃（全局玻璃材质：折射 / 厚度 / 色散 / 模糊 / 高光） ─────────
        SettingsCard(
            title = "液态玻璃",
            expanded = secGlass,
            onToggle = { secGlass = !secGlass }
        ) {
            Text(
                "卡片、底部导航、按钮共用的玻璃配方。调完整个界面的玻璃质感同步变化。",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Spacer(Modifier.height(6.dp))
            GlassSliderRow(
                label = "折射",
                hint = "光线穿过玻璃的弯折程度",
                value = glassRefraction,
                range = 0f..200f,
                valueLabel = "${glassRefraction.toInt()}%",
                onValueChange = { com.whale.music.util.GlassPrefs.setRefraction(it) }
            )
            GlassSliderRow(
                label = "深度 / 厚度",
                hint = "玻璃的厚度感，越厚边缘越厚实",
                value = glassThickness,
                range = 0f..200f,
                valueLabel = "${glassThickness.toInt()}%",
                onValueChange = { com.whale.music.util.GlassPrefs.setThickness(it) }
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("色散", color = Color.White, fontSize = 15.sp)
                    Text(
                        "边缘出彩虹色差（chromatic aberration）",
                        color = Color.White.copy(alpha = 0.45f),
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = glassDispersion,
                    onCheckedChange = { com.whale.music.util.GlassPrefs.setDispersion(it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Color(0xFF60A5FA),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                    )
                )
            }
            GlassSliderRow(
                label = "背景模糊",
                hint = "玻璃背后内容的模糊程度",
                value = glassBlur,
                range = 0f..300f,
                valueLabel = "${glassBlur.toInt()}%",
                onValueChange = { com.whale.music.util.GlassPrefs.setBlur(it) }
            )
            GlassSliderRow(
                label = "高光 / 反射",
                hint = "玻璃边缘的亮边强度",
                value = glassHighlight,
                range = 0f..200f,
                valueLabel = "${glassHighlight.toInt()}%",
                onValueChange = { com.whale.music.util.GlassPrefs.setHighlight(it) }
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { com.whale.music.util.GlassPrefs.reset() }) {
                    Text("恢复默认", color = Color(0xFF60A5FA), fontWeight = FontWeight.Bold)
                }
            }
        }

        // ───────── 更新 ─────────
        SettingsCard(
            title = "更新",
            expanded = secUpdate,
            onToggle = { secUpdate = !secUpdate }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("当前版本", color = Color.White.copy(alpha = 0.45f), fontSize = 11.sp)
                    Text(
                        updateVm.localVersionLabel(),
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("更新状态", color = Color.White.copy(alpha = 0.45f), fontSize = 11.sp)
            Text(
                updateStatusText(updateState),
                color = Color(0xFF60A5FA),
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { updateVm.checkNow() }) {
                    Text("检测更新", color = Color(0xFF60A5FA), fontWeight = FontWeight.Bold)
                }
            }
            Text(
                "手动检测会直接进下载 / 安装流程，有新版本会弹全局更新框。",
                color = Color.White.copy(alpha = 0.4f),
                fontSize = 11.sp
            )
        }

        // ───────── 缓存 ─────────
        SettingsCard(
            title = "缓存",
            expanded = secCache,
            onToggle = { secCache = !secCache }
        ) {
            Text(
                "清理播放取址、歌词与搜索缓存。清完下一首会重新联网解析，歌单、收藏不受影响。",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = {
                    viewModel.clearCaches {
                        android.widget.Toast.makeText(context, "缓存已清理", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Text("清理缓存", color = Color(0xFF60A5FA), fontWeight = FontWeight.Bold)
                }
            }
        }

        // ───────── 音源市场 ─────────
        PluginMarketSection(viewModel = viewModel)

        // ───────── lx 音源 ─────────
        LxSourceSection(viewModel = viewModel)

        // ───────── 调试日志（播放 / 歌词 / 通知链路） ─────────
        SettingsCard(
            title = "调试日志",
            expanded = secDebug,
            onToggle = { secDebug = !secDebug }
        ) {
            Text(
                "播放、歌词、通知的运行日志。功能异常时点「导出」，" +
                    "把下载目录里生成的文件发给我即可定位问题。",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Spacer(Modifier.height(10.dp))
            SettingsDivider()
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "已记录 $logCount 条",
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                val logScope = rememberCoroutineScope()
                Text(
                    "导出",
                    color = Color(0xFF60A5FA),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable {
                            logScope.launch {
                                val name = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    com.whale.music.util.PlayerDebugLog.exportToDownloads(context)
                                }
                                android.widget.Toast.makeText(
                                    context,
                                    if (name != null) "已导出：Download/$name"
                                    else "导出失败，稍后再试",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                                logCount = com.whale.music.util.PlayerDebugLog.count()
                            }
                        }
                )
                Spacer(Modifier.width(24.dp))
                Text(
                    "清空",
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 14.sp,
                    modifier = Modifier.clickable {
                        com.whale.music.util.PlayerDebugLog.clear()
                        logCount = 0
                        android.widget.Toast
                            .makeText(context, "日志已清空", android.widget.Toast.LENGTH_SHORT)
                            .show()
                    }
                )
            }
        }

        // ───────── 关于 ─────────
        SettingsCard(
            title = "关于",
            expanded = secAbout,
            onToggle = { secAbout = !secAbout }
        ) {
            Text(
                "Whale · 在线音乐播放器",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "曲源：网易云 · 酷我（在线内容，播放按「歌名 + 歌手 + 时长」三重核对，" +
                    "对不上就跳过，绝不播成别的歌）。",
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 12.sp,
                lineHeight = 17.sp
            )
            Spacer(Modifier.height(10.dp))
            AuthorGitHubLink()
        }

        Spacer(Modifier.height(8.dp))
        }
    }
}

private const val AUTHOR_GITHUB_URL = "https://github.com/Whaoe123"

/** 关于里的作者 GitHub 入口：整行可点，跳系统浏览器打开主页 */
@Composable
private fun AuthorGitHubLink() {
    val uriHandler = LocalUriHandler.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable {
                runCatching { uriHandler.openUri(AUTHOR_GITHUB_URL) }
            }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "作者",
                color = Color.White.copy(alpha = 0.45f),
                fontSize = 11.sp
            )
            Text(
                "Whaoe123",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Text(
            "GitHub 主页",
            color = Color(0xFF60A5FA),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.width(3.dp))
        Icon(
            Icons.Default.OpenInNew,
            contentDescription = "打开作者 GitHub 主页",
            tint = Color(0xFF60A5FA),
            modifier = Modifier.size(14.dp)
        )
    }
}

// ───────── 音源市场（订阅目录在线装插件） ─────────

@Composable
private fun PluginMarketSection(viewModel: SettingsViewModel) {
    val scope = rememberCoroutineScope()
    val scripts by viewModel.lxScripts.collectAsState()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var items by remember { mutableStateOf<List<MarketItem>?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    var installing by remember { mutableStateOf<String?>(null) }

    fun load(force: Boolean) {
        if (loading) return
        loading = true
        scope.launch {
            items = try {
                withContext(Dispatchers.IO) { viewModel.loadMarket(force) }
            } catch (e: Exception) {
                msg = "目录加载失败：${e.message ?: "网络异常"}"
                null
            }
            loading = false
        }
    }

    SettingsCard(
        title = "音源市场",
        expanded = expanded,
        onToggle = {
            expanded = !expanded
            if (expanded && items == null) load(force = false)
        }
    ) {
        Text(
            "在线安装 MusicFree / 洛雪插件（订阅目录）。装完自动识别格式，搜索与兜底播放立即可用；" +
                "同名插件再装一次即为更新。",
            color = Color.White.copy(alpha = 0.5f),
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        Spacer(Modifier.height(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                "刷新目录",
                color = Color(0xFF60A5FA),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable { load(force = true) }
                    .padding(vertical = 4.dp)
            )
            Spacer(Modifier.weight(1f))
            if (loading) {
                Text(
                    "加载中…",
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 12.sp
                )
            }
        }
        val list = items
        when {
            list == null && msg != null && !loading ->
                Text(msg ?: "", color = Color(0xFFF87171), fontSize = 12.sp, lineHeight = 17.sp)
            list != null && list.isEmpty() ->
                Text("目录是空的", color = Color.White.copy(alpha = 0.35f), fontSize = 13.sp)
            list != null -> list.forEach { item ->
                val installed = scripts.find { it.name == item.name }
                val sameVer = installed != null && installed.version.isNotBlank() &&
                    installed.version.trim().trimStart('v') == item.version.trim().trimStart('v')
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, color = Color.White, fontSize = 14.sp)
                        val sub = buildList {
                            if (item.version.isNotBlank()) add("v${item.version}")
                            if (item.description.isNotBlank()) add(item.description)
                        }.joinToString(" · ")
                        if (sub.isNotBlank()) {
                            Text(
                                sub,
                                color = Color.White.copy(alpha = 0.4f),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    val action = when {
                        installing == item.name -> "安装中…"
                        installed == null -> "安装"
                        !sameVer -> "更新"
                        else -> null // 已安装且版本一致
                    }
                    if (action != null) {
                        Text(
                            action,
                            color = Color(0xFF60A5FA),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clickable(enabled = installing == null) {
                                    installing = item.name
                                    scope.launch {
                                        val err = withContext(Dispatchers.IO) {
                                            viewModel.installMarket(item.url, item.name)
                                        }
                                        installing = null
                                        msg = err
                                            ?: "${item.name} 已${if (installed == null) "安装" else "更新"}"
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    } else {
                        Text(
                            "已安装",
                            color = Color.White.copy(alpha = 0.35f),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }
            }
        }
        msg?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = Color(0xFF60A5FA), fontSize = 12.sp, lineHeight = 17.sp)
        }
    }
}

// ───────── lx 自定义音源管理 ─────────

@Composable
private fun LxSourceSection(viewModel: SettingsViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scripts by viewModel.lxScripts.collectAsState()
    var importing by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    // 从直链在线导入
    var scriptUrl by remember { mutableStateOf("") }
    var urlImporting by remember { mutableStateOf(false) }
    // 分区折叠（默认收起，点标题展开）
    var secLx by rememberSaveable { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            importing = true
            scope.launch {
                val err = withContext(Dispatchers.IO) { viewModel.importLx(uri) }
                importing = false
                secLx = true // 结果提示在卡片里，自动展开才看得见
                msg = err ?: "音源已导入，搜索与兜底播放立即可用"
            }
        }
    }

    SettingsCard(
        title = "lx 音源（洛雪自定义脚本）",
        expanded = secLx,
        onToggle = { secLx = !secLx }
    ) {
        Text(
            "导入洛雪 v2 音源脚本后：搜索页可切换该音源，酷我找不到的歌也会用它兜底出声。" +
                "脚本运行在离线沙箱里，不能直连网络，一切请求都走受控通道。",
            color = Color.White.copy(alpha = 0.5f),
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        Spacer(Modifier.height(8.dp))
        if (scripts.isEmpty()) {
            Text(
                "还没有导入音源脚本",
                color = Color.White.copy(alpha = 0.35f),
                fontSize = 13.sp
            )
        }
        scripts.forEach { s ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.weight(1f)) {
                    Text(s.name, color = Color.White, fontSize = 14.sp)
                    Text(
                        if (s.enabled) "已启用" else "已停用",
                        color = Color.White.copy(alpha = 0.4f),
                        fontSize = 11.sp
                    )
                }
                Text(
                    "删除",
                    color = Color(0xFFF87171),
                    fontSize = 13.sp,
                    modifier = Modifier
                        .clickable { viewModel.deleteLx(s.id) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
                Switch(
                    checked = s.enabled,
                    onCheckedChange = { viewModel.setLxEnabled(s.id, it) },
                    colors = SwitchDefaults.colors(
                        checkedTrackColor = Color(0xFF60A5FA),
                        uncheckedTrackColor = Color.White.copy(alpha = 0.18f),
                        uncheckedThumbColor = Color.White.copy(alpha = 0.7f)
                    )
                )
            }
        }
        msg?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, color = Color(0xFF60A5FA), fontSize = 12.sp, lineHeight = 17.sp)
        }
        Spacer(Modifier.height(4.dp))
        Row(
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.fillMaxWidth()
        ) {
            TextButton(
                enabled = !importing,
                onClick = { picker.launch(arrayOf("*/*")) }
            ) {
                Text(
                    if (importing) "导入中…" else "从文件导入",
                    color = Color(0xFF60A5FA),
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // 从直链在线导入（洛雪脚本常见 .js 直链）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = scriptUrl,
                onValueChange = { scriptUrl = it },
                placeholder = {
                    Text(
                        "音源脚本直链 https://…",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.35f)
                    )
                },
                singleLine = true,
                modifier = Modifier.weight(1f),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White.copy(alpha = 0.85f),
                    focusedBorderColor = Color(0xFF60A5FA),
                    unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                    cursorColor = Color.White,
                    focusedContainerColor = Color.White.copy(alpha = 0.06f),
                    unfocusedContainerColor = Color.White.copy(alpha = 0.06f)
                )
            )
            Spacer(Modifier.width(8.dp))
            TextButton(
                enabled = !urlImporting && scriptUrl.isNotBlank(),
                onClick = {
                    urlImporting = true
                    scope.launch {
                        val err = withContext(Dispatchers.IO) {
                            viewModel.importLxFromUrl(scriptUrl)
                        }
                        urlImporting = false
                        secLx = true // 结果提示在卡片里，自动展开才看得见
                        msg = err ?: "音源已导入，搜索与兜底播放立即可用"
                        if (err == null) scriptUrl = ""
                    }
                }
            ) {
                Text(
                    if (urlImporting) "导入中…" else "链接导入",
                    color = Color(0xFF60A5FA),
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

// ───────── 更新状态文案（与原设置弹窗同一套） ─────────

private fun updateStatusText(state: UpdateViewModel.State): String = when (state) {
    is UpdateViewModel.State.Idle -> "尚未检查"
    is UpdateViewModel.State.Checking -> "正在检查更新…"
    is UpdateViewModel.State.UpToDate -> "已是最新版本"
    is UpdateViewModel.State.Available -> "发现新版本 ${state.info.versionName}（${state.info.versionCode}）"
    is UpdateViewModel.State.Downloading -> "下载中 ${(state.progress * 100).toInt()}%"
    is UpdateViewModel.State.Ready -> "已下载完成，可点弹窗里的「立即更新」安装"
    is UpdateViewModel.State.Failed -> "失败：${state.message}"
}

// ───────── 通用卡片（可折叠：点标题行收起 / 展开） ─────────

@Composable
private fun SettingsCard(
    title: String,
    /** null = 不可折叠；传状态让标题行可点 */
    expanded: Boolean? = null,
    onToggle: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onToggle != null) Modifier.clickable(onClick = onToggle) else Modifier)
        ) {
            Text(
                title,
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            if (onToggle != null) {
                val rotation by animateFloatAsState(
                    targetValue = if (expanded == true) 180f else 0f,
                    animationSpec = tween(220),
                    label = "settingsChevron"
                )
                Icon(
                    imageVector = Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded == true) "收起" else "展开",
                    tint = Color.White.copy(alpha = 0.45f),
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer { rotationZ = rotation }
                )
            }
        }
        if (onToggle != null) {
            AnimatedVisibility(visible = expanded == true) {
                Column {
                    Spacer(Modifier.height(8.dp))
                    content()
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun SettingsDivider() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Color.White.copy(alpha = 0.1f))
    ) {}
}

// ───────── 液态玻璃滑杆行（折射 / 厚度 / 模糊 / 高光） ─────────

@Composable
private fun GlassSliderRow(
    label: String,
    hint: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    onValueChange: (Float) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Color.White, fontSize = 15.sp)
            Text(hint, color = Color.White.copy(alpha = 0.45f), fontSize = 11.sp)
        }
        Text(valueLabel, color = Color(0xFF60A5FA), fontSize = 13.sp)
    }
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = range,
        colors = SliderDefaults.colors(
            thumbColor = Color(0xFF60A5FA),
            activeTrackColor = Color(0xFF60A5FA),
            inactiveTrackColor = Color.White.copy(alpha = 0.15f)
        )
    )
}

// ───────── 「所有文件访问」权限（读同目录 .lrc 用） ─────────

private fun hasAllFilesAccess(): Boolean =
    android.os.Build.VERSION.SDK_INT < 30 ||
        android.os.Environment.isExternalStorageManager()

/**
 * 权限状态：没授予时每秒静悄悄看一次，
 * 用户在系统设置里开完返回，这里立刻变「已开启」，不用重进页面。
 */
@Composable
private fun rememberAllFilesAccess(): Boolean {
    var granted by remember { mutableStateOf(hasAllFilesAccess()) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (!granted) {
            kotlinx.coroutines.delay(1_000)
            if (hasAllFilesAccess()) granted = true
        }
    }
    return granted
}

private fun openAllFilesSettings(context: android.content.Context) {
    if (android.os.Build.VERSION.SDK_INT < 30) return
    val page = android.content.Intent(
        android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
        android.net.Uri.parse("package:${context.packageName}")
    )
    val ok = runCatching { context.startActivity(page) }.isSuccess
    if (ok) return
    // 少数设备（部分定制 ROM）没有应用级页面，退回列表页
    runCatching {
        context.startActivity(
            android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        )
    }.onFailure {
        android.widget.Toast
            .makeText(context, "系统里没有这个设置页，请手动在设置中搜「所有文件」", android.widget.Toast.LENGTH_LONG)
            .show()
    }
}
