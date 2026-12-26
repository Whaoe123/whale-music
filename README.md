# Whale

简体中文 | [English](README_EN.md)

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-10%2B-brightgreen.svg)](#系统要求)

Whale 是一款使用 Kotlin 和 Jetpack Compose 开发的 Android 音乐播放器，基于
[OHMusic](https://github.com/linkyplus-sys/OHMusic) 改造，包名 `com.whale.music`。
它在本地音乐之外接入了网易云音乐、酷我音乐、哔哩哔哩和洛雪（lx）自定义音源，
支持在线搜索、推荐歌单、歌单导入、歌词特效、均衡器、定时关闭和应用内更新。

## 界面

底部导航 / 左右滑动在四个页面之间切换：

| 页面 | 内容 |
| --- | --- |
| 正在播放 | 黑胶封面、歌词、播放队列；播放控制、音效、定时关闭都在这里 |
| 发现 | 网易云每日推荐、我喜欢的音乐、私人 FM、榜单、精选歌单、在线搜索 |
| 音乐库 | 我喜欢的音乐、自建歌单、导入的歌单、本地音乐 |
| 设置 | 播放、播放音源、本地歌词、界面、更新、音源市场、lx 音源等 |

`设置 → 界面` 里可以隐藏「正在播放」页（改用迷你播放条控制）或隐藏底部导航
（改用左右滑动切页）。

## 功能

### 播放

- 基于 Media3 `MediaLibraryService` 的后台播放，切到后台或锁屏不中断。
- 支持通知栏、锁屏、耳机线控和蓝牙设备的系统媒体控制；通知栏第二行 / 锁屏副标题
  会显示当前歌词行，没有歌词时显示歌手。
- 顺序播放、单曲循环、随机播放；上一首、下一首、拖动进度、队列内跳转。
- **定时关闭**：播放页 `更多 → 定时关闭`，可选 `15 / 30 / 45 / 60 / 90 分钟`、
  `播完当前歌曲后停止`，或自定义 `1–720 分钟`。开启后菜单会显示剩余倒计时，
  面板内可随时取消；到点只暂停播放，不退出 App、不清空队列。
- 记住上次播放的队列与进度；网络歌曲会保存一份启动快照，**4 小时内**打开 App
  可以从上次那首、那个位置继续播。
- 启动自动播放（默认开启，可在设置关闭）：优先续播上次快照；没有快照时，
  已登录网易云播每日推荐，未登录播网易云热歌榜，失败回退酷我热歌榜；
  播放器已有队列时不会打断用户操作。
- 正在解析链接的占位曲目和已失效曲目会自动跳过，同一队列里不会反复重试坏链接。
- 通知栏播放器的最终样式由系统 / 厂商决定。Whale 使用 Android 官方 Media3 接口，
  不模拟或破解厂商的灵动胶囊、原子通知等私有能力。

### 在线音乐与账号

- **网易云登录**：扫码登录、网页登录、粘贴 Cookie 三种方式；登录态只保存在本机。
- 登录后可用：每日推荐、我喜欢的音乐（红心）、私人 FM、我的云歌单；
  在 Whale 里点爱心会同步写回网易云红心。
- 已登录时首次启动会自动同步一次「我喜欢的音乐」，之后也可以在
  `音乐库 → ＋ → 同步网易云收藏` 手动刷新。
- 发现页包含每日推荐卡、我的云歌单、飙升榜 / 新歌榜 / 原创榜 / 热歌榜、
  精选歌单和匿名推荐；未登录也能浏览和播放公开内容。
- **搜索**：`单曲` 支持网易云 / 酷我 / 已导入的 lx 音源切换，`歌单` 搜索网易云歌单；
  搜索结果和歌单详情里的歌曲可直接下载。

### 多音源与自定义音源

- 已启用的音源会**同时取流，按音质选最优**：Hi-Res > 无损 > 320k > 192k > 128k；
  同音质时优先原曲目直连，再按设置里的顺序
  **网易云 → 酷我 → lx 脚本 → 哔哩哔哩**。设置里可以逐项开关（至少保留一个）：
  - 网易云：EAPI 直连，按账号可用档位取流，会员自动使用更高音质；
  - 酷我：优先尝试无损 FLAC，拿不到再降 320k MP3；
  - lx 脚本：导入的洛雪自定义音源；
  - 哔哩哔哩：搜索视频提取音频流，作为最后兜底（通常是 AAC）。
- **lx 音源**：从文件或直链导入洛雪 v2 脚本，可启用 / 停用 / 删除；
  `设置 → 音源市场` 可在订阅目录里在线安装或更新 MusicFree / 洛雪插件。
  脚本运行在离线沙箱中，不能直接联网，请求统一走受控通道。
- **歌单导入**：把网易云或 QQ 音乐的分享链接 / 整段分享文案粘进来，
  会整张导入曲库（支持短链跳转，也支持分页补齐长歌单）。

### 歌词

- 在线歌词按 **网易云 → 酷我 → lx 脚本** 的顺序获取并缓存。
- 本地歌词：歌曲同目录下的同名 `.lrc` 优先（UTF-8 / GBK 均可读取），
  需要在设置里授予「所有文件访问」权限；读不到时自动回落在线上歌词。
- 8 种歌词舞台：经典、竖屏诗卷、流体声波景深、黑胶环形声轨、
  3D 双向深空星廊、动态海报声纹、透明彩胶唱机、镜湖水波空间。
- 歌词设置：玻璃底板（关闭 / 淡 / 标准 / 强 / 液态玻璃）、模糊与透出程度、
  字号、简体转换、按歌偏移、亮度自适应、沉浸歌词页、隐藏状态栏、
  闲置自动隐藏控件、滚动震动。支持点歌词跳转进度。

### 音乐库

- 扫描 Android MediaStore 中的本地音频，自动过滤时长不超过 2 分钟的短音频
  （避免把提示音、铃声和短录音混进音乐库）；支持手动重新扫描。
- 「我喜欢的音乐」合并三处收藏并去重：网易云红心 → 在线收藏 → 本地收藏。
- 自建歌单：新建、重命名、删除，添加本地 / 在线歌曲，「全部放进歌单」；
  歌单详情支持播放与下载。
- 远程歌曲下载为本地文件，保存在系统音乐目录 `Music/QLHMusic`，
  支持 MP3 / FLAC / M4A（网易云源优先走官方下载接口，会员可下无损），
  下载完成后自动出现在音乐库，可离线播放。
- 本地歌曲长按 / 菜单删除，会同时删除对应文件。
- `设置 → 缓存` 可清理播放取址、歌词与搜索缓存（不影响歌单和收藏）；
  `设置 → 调试日志` 可导出播放 / 歌词 / 通知链路日志用于反馈问题。

### 界面与音效

- **液态玻璃**：卡片、按钮、底部导航和弹层共用玻璃材质，
  可在设置里调折射、厚度、色散、背景模糊、高光。
- **动态背景**：按封面主色生成多光源渐变、封面光晕和轻微噪点，可开关，
  也可细调底色、光晕、弥散、暗角。
- **播放页**：竖屏为旋转黑胶封面（上下滑切歌、点封面进入歌词、底部实时频谱柱）；
  横屏是 3D Coverflow 封面墙 + 左侧歌曲信息 / 右侧歌词 + 底部停靠栏。
- **迷你播放条**：液态玻璃胶囊，可收起成旋转 CD；左右滑切歌，上滑 / 点击展开为全屏播放页。
- **进度条流光**：关闭 / 音爆马赫锥 / 极光星芒 / 液态能量四套样式，暂停自动停帧。
- **音效均衡**：10 段软件均衡器（31Hz–16kHz，±12dB），内置关闭、流行、人声、摇滚、
  爵士、古典、舞曲、低音增强、高音增强、柔和等预设；支持实时频谱柱可视化，
  可调律动幅度。
- 优先读取歌曲内嵌封面，没有封面时使用内置默认封面；适配 Android 12+ 动态主题图标。

### 应用内更新

App 启动后会静默检查仓库根目录的 `update.json`：远端 `versionCode` 比本机大就提示更新，
点「立即更新」后台下载 APK，按 `sha256` 校验后交给系统安装器，全程不需要自建服务器。
发版流程见 [docs/RELEASE.md](docs/RELEASE.md)。

## 系统要求

- Android 10（API 29）或更高版本。
- 需要授予「音乐和音频」访问权限；Android 13+ 还需要通知权限才能显示播放通知。
- 可选权限：
  - 「所有文件访问」：读取歌曲同目录的 `.lrc` 本地歌词；
  - 「安装未知应用」：应用内更新时安装新 APK。

## 安装与使用

正式版本可在本仓库的 [Releases](../../releases) 页面下载 APK，也可以按照下方开发说明自行构建。

安装后：

1. 授予「音乐和音频」权限，首次启动会扫描本地歌曲。
2. 在发现页右上角登录网易云（可选），或直接搜索 / 播放公开内容。
3. 在音乐库的 `＋` 里新建歌单、导入歌单链接或同步网易云收藏。
4. 在播放页 `更多` 里打开音效均衡、加入歌单、播放队列和定时关闭。
5. 在设置里切换播放音源、导入 lx 脚本、调整界面和歌词样式。

## 隐私说明

Whale 只在获得 Android 授权后读取本地音频文件及其元数据。歌曲信息、收藏、歌单、
播放队列、播放进度、网易云登录 Cookie 和各项设置均保存在设备本地。
联网仅用于在线音源与账号相关功能：搜索、推荐、歌词、歌单导入、下载、应用内更新，
以及 lx 脚本通过受控通道发起的请求；网易云登录在 WebView 或系统浏览器流程中完成。
应用不包含广告或第三方统计分析 SDK。详细说明见 [PRIVACY.md](PRIVACY.md)。

## 开发环境

- Android Studio
- JDK 17 或更高版本
- Android SDK 37

如果 Android SDK 未被自动识别，请在项目根目录创建不会被 Git 跟踪的 `local.properties`：

```properties
sdk.dir=/path/to/Android/Sdk
```

### 构建与测试

Linux / macOS：

```bash
./gradlew testDebugUnitTest assembleDebug --no-parallel
./gradlew lintDebug --no-parallel
```

Windows：

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug --no-parallel
.\gradlew.bat lintDebug --no-parallel
```

Debug APK 输出位置：

```text
app/build/outputs/apk/debug/app-debug.apk
```

Debug 版本与正式版本共用应用 ID `com.whale.music`。

### 正式构建

未配置签名时，可以生成未签名 Release 产物：

```bash
./gradlew assembleRelease bundleRelease --no-parallel
```

正式签名通过以下环境变量配置，**禁止将密钥或密码提交到仓库**：

- `OHMUSIC_KEYSTORE_FILE`
- `OHMUSIC_KEYSTORE_PASSWORD`
- `OHMUSIC_KEY_ALIAS`
- `OHMUSIC_KEY_PASSWORD`

完整发布约定见 [CONTRIBUTING.md](CONTRIBUTING.md#release-signing) 和
[docs/RELEASE.md](docs/RELEASE.md)。

## 项目结构

```text
Compose UI → ViewModel → MusicPlayerManager → MediaController
                                       ↘ MediaLibraryService → ExoPlayer
Compose UI → ViewModel → MusicRepository → Room / MediaStore
```

主要目录（`app/src/main/java/com/whale/music/`）：

```text
MainActivity.kt      四个主页面、迷你播放条、更新弹窗
ui/player/           播放页、歌词页、队列、音效、定时关闭面板
ui/discover/         发现页（推荐 / 搜索 / 网易云登录）
ui/playlist/         音乐库、自建歌单、歌单导入
ui/settings/         设置页、音源市场、lx 音源管理
player/              Media3 播放服务、播放器门面、定时关闭、音频 DSP
ncm/                 网易云 API 与登录态
data/                Room、远程音源、歌单导入、lx 运行时
update/              应用内更新
```

更多信息：

- [架构说明](docs/ARCHITECTURE.md)
- [设计说明](docs/DESIGN.md)
- [设备兼容性](docs/DEVICE_COMPATIBILITY.md)
- [发版与应用内更新](docs/RELEASE.md)
- [交接文档](HANDOFF.md)
- [隐私政策](PRIVACY.md)
- [更新记录](CHANGELOG.md)

## 参与贡献

欢迎提交 Issue 和 Pull Request。参与前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)，
安全问题请按照 [SECURITY.md](SECURITY.md) 中的方式报告。

## 开源许可

Whale 基于 [OHMusic](https://github.com/linkyplus-sys/OHMusic) 修改，
使用 [Apache License 2.0](LICENSE) 开源。第三方组件及其许可信息见
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
