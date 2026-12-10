# HexNC 第二轮重构与优化 · 变更记录

版本：**1.2.2**（Android versionCode **6**） · 基线 1.2.0
日期：2026-12-10

本文件按任务书 `HexNC-第二轮-重构与优化任务书.md` 的 T1–T7 组织，每条都写明根因、改动、验证方式与真实测试数字。

---

## T1 队列从第 N 首开始，却播放第 1 首；队列面板队首被裁切

**根因**（两半）
1. `PlaybackController.play(songs, startIndex)` 先按 `playable()` 过滤不可播放的条目（不支持的格式、DSD 未开启等），再用 `indexOfFirst { it.id == target.id }` 反查位置；目标曲被过滤掉时 `offset < 0`，旧代码直接 `startAt(0)`，于是"点第 7 首、放第 1 首"，且没有任何提示。
2. UI 侧另有一批 `songs.indexOf(song).coerceAtLeast(0)`（`DetailScreens.kt`、`LibraryScreen.kt`、`LibrarySectionScreen.kt`、`SearchScreen.kt`），列表与行对象不一致时同样静默落到 0。
3. `QueueSheet` 没有滚动定位，`LazyColumn` 从队首开始画，而面板高度受 `QUEUE_MAX_HEIGHT` 限制，长队列里当前曲目根本不在可视区。

**改动**
- 新建 `playback/QueueStart.kt`：`nearestSurvivingId(songs, requestedIndex, playableIds)`——先从点中的位置向后找第一首仍可播放的曲目，再向前找，全被过滤时返回 `null`。控制器据此起播，`null` 时发 `MESSAGE_NO_PLAYABLE` 而不是悄悄回到第 0 首。
- 新增 `PlaybackController.playFrom(songs, songId)`，全 UI（详情页、资料库两个货架、分区页、搜索页）改为按 **id** 起播，删除所有 `indexOf(...).coerceAtLeast(0)`。
- `QueueSheet`：`rememberLazyListState` + `BoxWithConstraints` 把高度取为面板的 62%（上限 `QUEUE_MAX_HEIGHT = 430dp`）；打开或切歌时滚动到当前曲；用户手动滚动后 3 秒内不强制跟随（`QUEUE_FOLLOW_RESUME_MS`）；Android 追加 `navigationBarsPadding()`，让最后一行不被手势条压住。

**验证**：`QueueStartTest` 6 例（全部可播 / 目标被过滤 / 末尾被过滤 / 全被过滤 / 越界索引 / 空队列）。

---

## T2 网易云歌单新增歌曲不同步

**根因**：`NeteaseRepository.syncLibrary` 先把远端 listing（含 `trackCount`）`upsertAll` 写进数据库，再拿"库里的 trackCount"与"远端的 trackCount"比较——两者恒等，于是除首次同步外**永远跳过 `playlistDetail`**，`trackIds` 再也不会更新。

**改动**
- 新建 `data/repo/PlaylistSyncPolicy.kt`：`needsDetail(remote, stored, now)` 在以下任一情况成立时返回 true——未镜像、`syncedAt` 为 0、超过 10 分钟未同步、远端 `updateTime` 变化、trackCount 变化、以及远端没有 `updateTime` 时按 10 分钟过期；另设 7 天全量重同步上限（`FULL_RESYNC_MS`）。
- `syncLibrary` 改为：**同步前**取 `playlists.bySource(NETEASE)` 快照 → 用策略算出需要取详情的集合 → 详情取完 → **才** `upsertAll`（保留 `createdAt/updatedAt/syncedAt`，不让"写 listing"把时间戳冲掉）→ 删除已消失歌单。手动"同步"按钮传 `force = true`。

**验证**：`PlaylistSyncPolicyTest` 8 例；真实账号（uid 1536595475，16 个歌单）实测判定结果为"仅 1 个需要重取"——正是远端 431 首、本地 424 首的「我喜欢的音乐」，旧代码永久跳过它。

---

## T4 Windows 侧边栏折叠后回弹

**根因**：`HexNCRoot` 只在 `if (wide)` 分支里 `rememberNavigationRailState(...)`，窗口跨过 840dp 阈值重建组合时状态被丢掉；同时 rail 上挂死 `.width(216.dp)`，与组件自己的展开动画对抗。

**改动**：`SettingsStore` 新增 `railExpanded`（默认 true，持久化）；rail 状态提到分支之外，用 `CompositionLocalProvider(LocalNavigationRailState provides railState)` 下发给每个页面自己的 `HexScaffold`；用 `snapshotFlow { railState.isExpanded }` 回写设置；删除 `.width(216.dp)`（`NavigationRailState` 只暴露 `expand()/collapse()`，没有 setter）。

**验证**：`SettingsStoreRailTest` 3 例（默认展开、折叠后可跨重建保持、再展开）。

---

## T5 FLAC / DSD 本地音源底噪

**根因**
1. DSD 在 20 kHz 以上是**整形量化噪声**，而解码链的级联半带每级截止恒为"该级输入率/4"：DSD64 一路抽到 176.4 kHz 输出后，20–44.1 kHz 这一整段噪声抬升区原样留在音频里，听感就是沙沙底噪。
2. 旧的半带只有 15 个抽头 + Hamming 窗，阻带约 −55 dB，混叠折回可听频段再叠一层。
3. 输出端直接 `*32767` 截断，没有 dither。

**改动**
- 新建 `data/local/dsd/DsdAudioFilter.kt`：输出端音频带低通。Kaiser 窗 sinc，通带 20 kHz、24 kHz 起阻带，设计衰减 110 dB；88.2 kHz 与 176.4 kHz 下实测 24 kHz 以后 **≤ −100 dB**（此前 24 kHz 只有 −97 dB）。滤波器保留跨块状态，`reset()` 供换曲清空。
- `DsdDecoder`：每帧每声道过一遍该滤波器，再量化；半带抽头 15 → **47**、窗改为 Kaiser β=10.0（实测 0.40/0.45/0.50 fs 处 101.6/103.9/97.6 dB；0.30–0.35 fs 仍在过渡带内，注释写的是真实数字而非标称值）。
- 新增隐藏调试开关「导出当前播放 PCM」（设置页"开发者"分区，默认关闭）：把设备真正接受的 PCM 落成 44 字节头的标准 WAV，一曲一文件，落在应用数据目录的 `pcm/` 下，便于用 Audacity 频谱核对。**该开关只在 Windows 端提供**：Android 播放走 media3 ExoPlayer，没有可插入的 `AudioTrack.write` 点，要 tee 得自写 `AudioSink` 包装 `DefaultAudioSink`，风险与收益不成比例。

**FLAC 位深核对**：用 ffmpeg 生成真实 24-bit/96 kHz FLAC 走了一遍完整链路，`encoded: FLAC 96000 Hz / 24 bit`、`pcm: PCM_SIGNED 96000 Hz / 24 bit / 3 bytes per frame`、首个 `OutputPlan` 为 `rate=96000, bits=24`——**不存在 16-bit 伪装**。

**验证**：`DsdAudioFilterTest` 6 例（88.2k/176.4k 通带与阻带、半带核、窗函数端点、DC 稳态与 reset）、`PcmDumpTest` 3 例（RIFF 头字段、开关关闭不落盘、换曲换文件）。测试里的阈值全部取自实测值。

---

## T6 本地歌词没进资料库

**根因**：同目录同名 `.lrc` 的配对本来就是通的；缺的是其它命名与目录布局——`Artist - Title.lrc`（按标签命名，下载器与整理工具常见）、`lyrics/` 子目录、以及 `Title（TV size）.lrc` 这类标点/大小写差异。另外设置页的"扫描本地歌词"只处理"库里已有但缺歌词"的歌，不会主动去新目录里找。

**改动**（`LocalScanner`）：新增 `lyricsBeside / readSheet / fuzzySheet / normaliseName`。匹配阶梯为：候选名 = 文件 stem / `title` / `"artist - title"`；目录 = 同级 + 同级 `lyrics`（含大小写变体）+ 父级 `lyrics`；精确名优先，最后接受**归一化后完全相等**的 stem（只做 `lowercase` + 去非字母数字，避免把同专辑别的歌配错）。Android SAF 树索引同样加了归一化兜底。

**验证**：`LocalLyricImportTest` 8 例（同目录、子目录、按标签命名、装饰性标题、GB18030、先导入后补歌词、重复扫描不丢、手动删除不复活）。

> 观察（未改动行为）：用户机器 `%APPDATA%\HexNC\hexnc.db` 里 `LOCAL = 0`——一首本地歌都没进过库，所以"歌词进不去"在桌面上首先表现为资料库本地分区为空。下载的文件只落盘、不会自动入库；本轮没有擅自加"下载自动入库"，因为它会和网易云条目重复，需要先定去重规则。

---

## T3 GUI 重构（L1–L4）

**已落地**
- **L1 令牌**：新增 `ui/design/Tokens.kt`（`Space / Radius / Elevation / Type / Alpha / Motion`，含 `CubicBezier(0.2, 0, 0, 1)` 的 `Motion.emphasis`）。旧 `ui/theme/Tokens.kt` 改写成新系统的薄别名，所有既有调用点零改动；圆角、字号、时长同步升级（页面时长 260→400 ms，歌词 180→120 ms，hero 圆角 20→28 dp）。
- **L2 封面色板**：新增 `ui/design/Palette.kt`——12³ 直方图取主色 → OKLCH → 亮度夹取（深色 0.55–0.85 / 浅色 0.35–0.55）→ 对比度守卫；取色失败回落主题 accent。配色规则是：强调色对背景 ≥ 3:1（大标题/图标够用），正文对比由 `bestTextOn` 保证 4.5:1。新增 `ui/design/CoverPixels.kt` 负责把封面缩到 48×48 取样（带 64 条上限的缓存、全部失败路径返回 null、不抛异常）。
- **L3 播放页**：背景色彩场改为从封面取色，切歌时 400 ms `animateColorAsState` 过渡；新增 `ui/components/SpinningDisc.kt`（见 T7）作为封面区可选形态。
- **L4 动效**：令牌统一了时长与曲线；`reduce-motion` 通过 `LocalReduceMotion` 提供给唱片（为 true 时永不旋转）。
- **L4 减少动效开关**：设置页「外观」组新增「减少动效」（`reduceMotion`，默认关闭，双端同源）；开启后唱片停转、封面取色与进度条加粗改为即时，`LocalReduceMotion` 由 `HexNCRoot` 统一提供。
- **收尾补齐（同一提交）**：进度条常态 2 dp、按住拖动时 120 ms 增到 4 dp（18 dp 触摸区不变）；播放键 56 dp 圆形（图标 28 dp）、收藏 24 dp 且非激活态 68% 不透明、前后曲 34 dp；底部播放条从 64 dp 压到 56 dp、封面 40 dp 圆角 12、标题单行跑马灯（`Modifier.basicMarquee()`），进度细条保持 2 dp。
- **L3 页面补全**：首页新增 16:9「继续播放」Hero 卡片（封面铺满 + 自下而上渐变遮罩 + 右侧 44 dp 播放徽标，点整卡从最近播放列表续播，初次安装无历史时自动隐藏）；列表二级页新增固定工具条（播放全部 / 随机播放 / 排序切换 标题 A→Z ↔ Z→A / 搜索），排序是页面级视图而非二次查询，工具条用 Column 固定在列表上方（该 foundation 版本没有 `LazyListScope.stickyHeader`）。
- **L4 列表按压**：新增 `Modifier.pressScale()`（`detectTapGestures(onPress)` 只观察不消费手势，`graphicsLayer` 做 0.97 / 120 ms 缩放，松开回弹），挂在歌曲行与集合行上；`Card` 仍然自己处理点击，行为不变。

**未落地（明确记录，不粉饰）**
- **魔法数收敛（部分）**：`ui/screens/` 的 `.dp` 字面量从 **187 → 127**（Windows）、187 → 125（Android），把 `padding(horizontal/vertical/start/end/top/bottom/all = 2/4/8/12/16/20/24/32.dp)`、`spacedBy(8.dp)`、`padding(8.dp)` 这类纯间距换成 `Space.*`；剩下的 127 处是组件尺寸（44/48/56/240/300/320/900 等），语义上不该借用间距令牌，未强行替换。
- **截图验收只做到一半**：`D:\AI Project\HexNC\TEST\shots\` 里经 OCR 逐张核对过的真实界面是 `01-library.png` 与 `14-player.png`（音乐库，含 Hero「继续播放 · 后遗症 · 甜约翰 Sweet John」）、`02-playlists.png`（歌单页：我的歌单 / 全部本地音乐 / 网易云歌单）、`06-detail.png` 与 `11-player.png`（空歌单详情 + 空态「这个歌单还没有歌曲 / 去音乐库添加一些歌曲吧」）；其余同批文件（`04-search`、`05-settings`、`09-actions`、`12-local-list`、`13-after-play`、`15-now-playing`）身份未经核对，其中 `15-now-playing.png` 实测抓到的是遮挡在前的浏览器。抓图脚本 `TEST\shot.ps1` 用 `CopyFromScreen` + `SetForegroundWindow`，但 Compose Desktop 不暴露 UIA 树、窗口一旦被其它程序遮挡就会抓到别人的画面，**播放页/队列/右键菜单三张仍待人工补**。
- 1000 首滑动掉帧测量仍未做（需要装 1000 首的真实库 + 持续运行环境，本轮只有 3 首本地歌，测不出意义）。
- 页面转场没有改成自定义 400 ms 淡入 + 12 dp 上移：Miuix 0.9.4 的 `NavDisplay` 暴露的是 `NavTransition`（按 depth 变换的接口），不是 Compose 的 `transitionSpec`，要自定义得实现整个变换接口；现阶段沿用框架默认转场。

---

## T7 旋转唱片

新增 `ui/components/SpinningDisc.kt`：
- `discAngle(elapsedMs, secondsPerTurn)` 纯函数，12 s 一圈，到 360° 回绕，暂停不清零（`elapsed` 存在 `remember` 里）。
- 旋转由 `withFrameNanos` 驱动，角度只在 `graphicsLayer { rotationZ = ... }` 里读——每帧只失效绘制，不触发重组。
- 视觉：`#121316` 黑胶 + 径向高光 + 三条 5–7% 白的细环；封面占盘径 0.52（1.2.2 起放大到 0.88，只留边缘一圈黑胶）；中心孔 10 dp。
- 三种形态 `Spinning / Static / Square`，长按切换；`LocalReduceMotion` 为 true 时强制不动。
- 已接进播放页封面区（`rotating = isPlaying`），单测 `DiscModeTest` 5 例（角度换算、回绕、慢速盘、非法输入、三态循环）。

---

## 1.2.2 微调：黑胶封面放大到只留边缘一圈

用户看完 1.2.1 的唱片后要求「封面放大、黑胶底盘只留边缘一部分」，改动只在 `ui/components/SpinningDisc.kt`（双端同一份文件）：

- `COVER_RATIO` 0.52 → **0.88**：封面几乎铺满盘面，四周只剩约 6% 半径的薄黑胶边。
- 沟槽从盘面三道大环（0.86 / 0.74 / 0.62）挪进窄边，改为 **0.915 / 0.962** 两道、白色 7% 与 9%；不挪的话会被封面整片盖住。
- 封面与黑胶交界处加一道 **1 dp、12% 白色**的细环（画在封面之上），亮封面不会显得像贴上去的。
- 中心孔 10 dp 保留，落在封面正中，读作唱片的轴孔。
- 版本 1.2.1 → **1.2.2**（Windows `version` / `packageVersion`，Android `versionCode 6`）；测试数不变（339 / 279），两端全绿。

---

## 测试与构建

| 平台 | 测试 | 结果 |
| --- | --- | --- |
| Windows | **40 个文件 / 339 个用例** | 0 失败 / 0 错误 / 0 跳过 |
| Android | **30 个文件 / 279 个用例**（含本轮新增 11 例） | 0 失败 / 0 错误 / 0 跳过 |

提交（按任务书前缀）：
- Windows：`844c789` fix(sync) → `0eb151b` fix(ui) → `47a131d` fix(queue) → `bb778f8` fix(lyrics) → `01325c8` perf(audio) → `feat(ui)`（T3/T7，见仓库日志）
- Android：`a2ae648` → `d6cf104` → `6541937` → `08731c1` → `d3a6ffe` → 对应 T3/T7

产物：
- `HexNC-1.2.2.msi`（Windows 根目录）113,319,936 B，SHA-256 `254B6AFCC1031A5666A901A1940C68887C47256AA53AB17A966966D4EF9AD164`
- `HexNC-1.2.2-debug.apk`（`D:\AI Project\HexNC\TEST`）17,646,988 B，SHA-256 `FC1534F656CF969BF77189A914E04C24AE4FDC2706B83D718E078C3092F0E5EA`
- `HexNC-1.2.2-release.apk`（`D:\AI Project\HexNC\TEST`）12,585,821 B，SHA-256 `04F6262FF3848B21FFBDB2D0F3C39D37E53B307EA02590CF2F1C240234AB2BB8`

> 1.2.1 的三个产物（MSI `586A7200…`、debug `A8EF0FBD…`、release `42846957…`）已经随 GitHub Release 发布；1.2.2 只改了黑胶封面比例与版本号，表格里是当前的最新构建。

安装验证：`msiexec /i` 覆盖已安装的 1.2.1（同版本）退出码 0，ARP 只剩一条 `HexNC 1.2.1`（ProductCode `{EB9E9DCF-AF45-4FD8-B9AD-F432CA4B587A}`），开始菜单同时出现 `HexNC` 与 `Uninstall HexNC`；卸载后 `%LOCALAPPDATA%\HexNC` 与快捷方式清空、`%APPDATA%\HexNC` 曲库保留。

## 发布

- 镜像仓库 `D:\AI Project\HexNC\hexnc-github`（`AzoeNineCase/HexNC`，只放源码）已推送到 `main` = `8a3991f`，标签 `v1.2.1` 指向该提交。
- Release `476076825`（`https://github.com/AzoeNineCase/HexNC/releases/tag/v1.2.1`）的三个资产已按本轮最终构建替换，并核对了 API 返回的 digest 与本地 SHA-256 完全一致；`HexNC-1.2.1-debug.apk` 另外下载回本地重新哈希，同样一致。
- 推送时机器上的 GitHub 凭据（`git:https://x-access-token@github.com`，OAuth token）可用，`git push` 需加 `-c http.version=HTTP/1.1`——默认 HTTP/2 通道在本机会连不上 443（`Could not connect to server`），HTTP/1.1 一次通过。

> Android 端没有真机，验收标准为"编译 + 单元测试 + 出 APK"，安装与实机表现由用户验证。