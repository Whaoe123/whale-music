# Changelog

All notable changes to OHMusic will be documented here. The project follows
semantic versioning after its first public release.

## Unreleased

- 修复网易云收藏自动同步只在冷启动进程内触发一次的问题：现在每次打开 App 都会
  强制检查一次，进程存活期间从后台回到前台也会检查，最近同步时间落盘
  （同一进程内成功 5 分钟内不重复，失败 1 分钟内重试）；
  `设置 → 网易云同步` 可关闭自动同步。手动「同步网易云收藏」保持不变。
- 新增**听歌记录同步到网易云**：播放满 30 秒（短歌为一半）后，切歌时把歌曲和
  实际听歌时长写入网易云「最近播放 / 听歌排行」。旧的 `weapi /feedback/weblog`
  已会被网易云静默丢弃，这里改走当前桌面端使用的 clientlog EAPI（`startplay` + `play`）；
  非网易源歌曲会先严格匹配网易 id，匹配不到就不上报。可在设置关闭。
- 修复单曲循环 / 随机播放下歌词元数据更新导致当前曲目在相邻两首歌之间高频来回跳、
  播放页封面和歌词闪屏、通知反复重建的问题：歌词与队列项更新改为直接作用于服务侧播放器。
- 「关于」页新增作者 GitHub 入口，点击整行即可跳到 `github.com/Whaoe123`。
- 新增**淡入淡出**：播放 / 继续和切歌时音量淡入，暂停（含睡眠定时）时先淡出再暂停；
  通过 MediaSession 播放器包装实现，通知栏、锁屏、耳机操作一致生效，可在设置关闭。
- 新增**预缓存后续歌曲**：播放时提前把后面 3 首在线歌写进 Media3 播放缓存，
  切歌直接读缓存；可在设置关闭（会额外消耗流量）。
- 播放页显示实际命中的音源与音质（如「酷我 · 无损」），不再显示未生效的「自动」档位。
- 多音源取流改为**并行竞争、按音质选最优**：同时请求所有已启用的音源，
  按 Hi-Res / 无损 / 320k / 192k / 128k 排序；同音质时优先原曲目直连，再按
  「网易云 → 酷我 → lx → 哔哩哔哩」的顺序。酷我会优先尝试无损 FLAC，B 站降到兜底末位。
- 新增「定时关闭」：播放页「更多」→ 定时关闭，可选 15 / 30 / 45 / 60 / 90 分钟、
  「播完当前歌曲后停止」或 1–720 分钟自定义时长；开启后菜单显示剩余倒计时，面板内可随时取消。
  到点只暂停播放，不退出 App、不清空队列。

## 1.16 - 2026-11-18

- 修复「导入歌单只导入前 6 首」：网易云 `/api/v6/playlist/detail` 匿名时 `tracks` 只返回前 6~10 首，
  现在带基础 Cookie 取全量 `tracks`，并用 `trackIds` + 分批 `song/detail` 补齐兜底，
  按歌单原顺序输出。实测 300 首歌单可完整导入 300 首。
- 修复「网易云登录后没同步收藏的歌」：新增 `NcmLikedSync`，登录成功后把
  「我喜欢的音乐」全量写进曲库的一张专用歌单（每次覆盖，不重复堆积）；
  冷启动自动补同步、曲库「+」菜单新增「同步网易云收藏」手动入口。
- 修复登录拉红心被风控：旧参数 `n=100000&s=8` 实测返回 -462，改为 `n=1000` 并带重试；
  `song/detail` 批量从 200 降到 100，规避限流。

## 1.15 - 2026-11-16

- 底部导航收窄为 232dp 居中胶囊（原为 90% 屏宽），图标降至 25/21dp，整体更紧凑。
- 网易云页全面对齐汽水页：顶栏 22sp 标题 + 11sp 副标题 + 44dp 图标按钮、账号胶囊、
  搜索框（胶囊 / 13.5sp / 取消字）、歌单卡 108dp、歌曲行 2dp 行距、列表底部留白 170dp、
  消息条样式，以及歌单详情的返回按钮与标题层级。

## 1.14 - 2026-11-16

- 首页改为全屏播放器，四页结构：播放器 / Whale-汽水 / Whale-网易云 / 曲库。
- 冷启动按登录态分流：已登录播网易云每日推荐，未登录播匿名热歌榜。
- 新增自建歌单：可新建、重命名、删除，任意列表长按即可加入歌单。
- 歌单导入改为全量写入曲库（修复只导入前几首、且没有真正入库的问题）。
- 网易云页列表与汽水页统一：序号、爱心、时长；下载按钮只在搜索结果出现。

## 1.0.1 - 2026-07-13

- Prevented page-switch flashes by prewarming retained screens and showing
  default artwork from the first loading frame.

## 1.0.0 - 2026-07-13

- Prepared the project for public open-source development.
- Standardized the product name as OHMusic.
- Limited local scans to songs longer than two minutes.
- Improved startup behavior, default artwork and adaptive launcher icons.
- Migrated playback to Media3 `MediaLibraryService` with five notification
  actions and multi-vendor system media controls.
- Removed third-party online cover fetching to keep playback offline and private.
