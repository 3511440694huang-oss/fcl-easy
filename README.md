<div align="center">
  <img width="96" src="FCL/src/main/res/drawable/img_app.png" alt="FCL-Easy 图标">
</div>

# FCL-Easy

**基于 Fold Craft Launcher 的非官方 Android 启动器分支，为 Minecraft Java Edition 1.21.11 提供“打开、准备、开始游戏”的极简触屏体验。**

![License](https://img.shields.io/badge/license-GPL--3.0-blue.svg)
![Platform](https://img.shields.io/badge/Android-8.0%2B-green.svg)
![Minecraft](https://img.shields.io/badge/Minecraft-1.21.11-orange.svg)
![Fabric Loader](https://img.shields.io/badge/Fabric_Loader-0.20.1-blueviolet.svg)
![Version](https://img.shields.io/badge/version-v1.15-informational.svg)

## 项目性质

FCL-Easy 是社区维护的**非官方 Fork**，与 FCL-Team 没有隶属、合作或背书关系。上游项目为 [FCL-Team/FoldCraftLauncher](https://github.com/FCL-Team/FoldCraftLauncher)，本项目基于其 **1.3.5.2** 版本修改，并继续以 **GPL-3.0** 许可发布。上游版权声明、`LICENSE` 与 FCL-Team 署名均已保留；请勿将本项目的修改反馈到上游仓库。

## 元信息

| 项目 | 内容 |
| --- | --- |
| 上游基线 | Fold Craft Launcher 1.3.5.2 |
| 游戏版本 | Minecraft Java Edition 1.21.11 |
| 模组加载器 | Fabric Loader 0.20.1（游戏运行时 Java 21） |
| Android | minSdk 26（Android 8.0），targetSdk 34，compileSdk 35；仅 arm64-v8a |
| 应用包名 | `com.tungsten.fcl.easy`（namespace 保持 `com.tungsten.fcl`） |
| 当前版本 | v1.15（预置包 `PRESET_VERSION=11`） |
| 许可 | GPL-3.0，见 [LICENSE](LICENSE) |

> 版本号说明：对外发行版本为 v1.15；Android 构建的 `versionName` / `versionCode` 在 `FCL/build.gradle.kts` 的 `defaultConfig` 中维护，当前为 1.3.5.5 / 1355（基于上游 1.3.5.2）。

## 功能

### 极简首页与首次准备

- 首次打开自动完成两件事：把随包携带的 Java 21、LWJGL、Caciocavallo、JNA 运行环境解压到应用内部存储；把预置包里的版本、依赖库、mod 与配置铺到游戏目录。
- v1.11 修复了全新安装首次启动会停在 FCL「运行库」页的问题：`SplashActivity` 直接进入 `EasyHomeActivity`，由 `EasyBootstrap` 全自动安装运行库；安装完成后重扫 `JavaManager`，解压预置包后重新刷新版本列表，点「开始游戏」即可识别实例。
- v1.12 性能与稳定性优化：自研 EasyTouch 1.2.0 的「整理」改为先合并同物品同组件的未满堆叠、再排序；移除无手柄环境下每次启动都会报 HID/libudev 错误的 Controlify，并把 Zoomify 依赖的 YACL 提为独立模组；关闭 Xaero/ModMenu 启动更新检查与 Veinminer 统计上报，开启 REI 缓存渲染；客户端模拟距离 12→6（与 2 区块渲染距离匹配），服务端 8→6，并移除服务端无效的纯客户端 mod。
- v1.13 代码级性能与稳定性改造：启动器删除多余的资源/库缓存拷贝（约 500MB 双份空间；首次补齐 445MB 资源也不再写入缓存），异常退出完整性校验由 435MB 全量 SHA-1（实测约 3.1s）改为按索引长度（约 13ms）；首次运行环境改为并行解压并引入 `RUNTIME_VERSION` 标记，预置/运行库标记原子写；`GameOption` 读到游戏写文件的半行/空文件时保留旧值并延迟重试，内容未变不落盘；Splash 去掉无效的运行库探测（同时消除损坏 `version` 文件导致的 `NumberFormatException`），就绪判断移到 IO 线程；启动链路加入 `EasyPerf` 分段计时。随包 mod：15 个 jar 剥离 466 个非中英语言文件（原始约 5.53MB），Tom's Storage 与 BetterF3 去掉被顶层 21.11.169 覆盖的内嵌 cloth-config（各省 1.1MB / 625 类），Iris 关闭启动期无超时更新请求；EasyTouch 1.3.0 缓存按钮槽位判定/文字宽度、排序比较不再分配临时字符串、加入异常保护；新增 EasyBoost 1.0.0（背包/REI/暂停等界面遮挡时跳过 Xaero 小地图的每帧预处理，尊重 `hide_minimap_under_screen`，聊天界面与 Xaero 自有界面不跳过）。BetterF3 与 Iris 保留（FCL 屏幕控制器有 F3 按钮；用户有光影包）；预置包 287 文件 / 30 客户端 mod / 7 服务端 mod / `PRESET_VERSION=9`。
- v1.14 内容更新：随包新增 **Farmer's Delight Refabricated 3.6.16（农夫乐事）**，为 1.21.11 Fabric 提供卷心菜、洋葱、番茄、稻米与野生变种，厨锅、砧板、煎锅、炉灶、橱柜，沃土（有机肥料放置后自然转化）与大量料理；全部右键/界面交互，不依赖键盘，触屏与鼠标均可使用，模组自带 REI 配方展示，仅依赖 Fabric API。客户端预置包与服务端同步加入；预置包 288 文件 / 31 客户端 mod / 8 服务端 mod / `PRESET_VERSION=10`。
- v1.15 联机与配置打包：新增 `#服务器` 指令与自动直连——`#服务器 地址` 把服务器写进 `versions/<实例>/.easy_server.json` 并更新多人游戏列表 `servers.dat`，之后每次点「开始游戏」由 FCL 通过 `VersionSetting.serverIp`（1.21.11 下为 `--quickPlayMultiplayer`）直接进服；`#服务器 关` 关闭自动直连，`#服务器 开` 恢复，`#服务器` 查询当前设置。预置包按当前客户端状态冻结：31 个客户端 mod、全部 mod 配置（Farmer's Delight、Xaero、REI、Iris 等；仍不含存档、日志、航点/地图数据与账户文件）、gzip 压缩的 `servers.dat` 与 `.easy_server.json`，共 305 文件 / `PRESET_VERSION=11`；v1.14 及更早预置包里的旧版未压缩 `servers.dat` 在升级解压时会被 gzip 版修复，合法的自建服务器列表不会被覆盖。
- 预置包采用“只补缺失文件”的方式解压，已有存档、已有配置不会被覆盖；写文件先落 `.part` 再原子改名，系统中断不会留下被当成“已存在”的半截 jar，`libraries/versions` 下的截断 jar/json 会按 zip 长度自动重解。运行库是否就绪按 `version` 文件 + 入口文件判断，不以“目录非空”冒充安装完成。完成后若应用内没有可用账户（或已有用户名不合法）会要求输入名字（允许字母、数字、下划线，3–16 位）。
- 准备过程有中文进度与失败原因，失败可原地重试。返回键直接退出应用，不进入任何技术界面。
- 首页只保留三个入口：**开始游戏**、**安装新内容**、**浏览模组**；工具栏右侧提供“自动 / 横屏 / 竖屏”切换。
- “开始游戏”前会检查实例、账户、用户名和版本仓库状态，再复用 FCL 的 `Versions.launch` 启动；版本切换、账户管理、下载页、设置页、JVM 参数与日志入口不暴露。

### 指令安装新内容

- 在“安装新内容”页粘贴文字，一行一条指令，支持批量执行；全角符号、多余空白、复制时附带的引用装饰会被归一化处理。
- 指令动作是闭集：`#装`、`#卸`、`#查`、`#源`、`#服务器`、`#修`、`#重置配置`、`#帮助`、`#版本`；条目写法为 `[类型:]名字[@版本]`，类型支持模组、资源包、光影，名字支持中文别名。
- `#服务器 地址` 设置并开启自动直连（如 `#服务器 frp-sea.com:51609`），同时更新 `servers.dat`；`#服务器 关` / `#服务器 开` 关闭或恢复自动直连，不带参数时查询当前设置。地址只接受 `host[:port]`，不能带 URL 或路径（仍受下面的红线约束）。
- 指令中禁止出现 URL、`/`、`\` 与盘符路径，命中即整行拒绝并提示；下载地址由应用向 Modrinth 查询得到，不采用指令里的链接。
- `#装` 会按当前实例选择兼容的 MC 1.21.11 + Fabric 版本，递归补齐 required 前置依赖（上限 5 层），下载后校验 SHA-1，写入 `.easy_installed.json`；同一文件重复安装会跳过。
- `#修` 依据安装清单重新下载缺失或校验失败的内容；`#重置配置` 从预置包恢复 `options.txt` 与 `config/`（恢复前备份 `options.txt`）；`#源` 切换自动 / 官方 / 镜像。

### 浏览模组

- “模组库”提供 19 个中文分类、热门排序、分页加载与搜索；数据来自 Modrinth，安装动作复用同一套指令执行器，不另写下载逻辑。
- 内置 `FCL/src/main/assets/addon/mod.csv` 中文名索引（约 3.1 万条中文名，其中约 1.48 万条带 Modrinth ID，可直接安装）：中文名、缺失字、英文拼写错误都能匹配，例如“钠”“旅行包”“sodum”。
- 中文名匹配走本地索引，命中后再回 Modrinth 获取详情、下载量与版本；搜索与列表均为只读，不在页面内直接写文件。

### Chrome 深色界面

- 首页、指令页、模组库采用 Chrome for Android 设置页式的深色视觉：页面底色、卡片、唯一强调色、主次文字、分割线与按压涟漪均由 `FCL/src/main/res/values/colors_easy.xml` 统一定义。
- 首页与列表以 56dp 工具栏、1dp 分割线、16dp 页边距、16dp 组卡圆角、72dp 行高、4dp 行圆角与 2dp 行缝组织；点击反馈使用系统水波纹。
- 首次准备页也使用同一套颜色 token（深色底、唯一强调色进度条与重试按钮），不再使用旧版亮绿。

### EasyTouch 触屏助手

- 自研 Fabric 客户端模组，源码在 [mods/easytouch](mods/easytouch)，不依赖 Fabric API，也不依赖键盘修饰键。
- **长按合成结果物品**：按住不足 300ms 为普通点击；按住达到 300ms 后连续向结果槽发送快速移动，间隔从 400ms 在 2 秒内线性降到 100ms，松开、换界面或结果槽持续为空即停止。适用于背包、工作台、切石机等有标准合成结果槽的界面。
- **整理按钮**：40×16 GUI 像素，在所有带玩家主背包槽的物品界面显示；整理玩家主背包，箱子、木桶、潜影盒、发射器/投掷器、漏斗界面额外整理容器槽位，不触碰熔炉、切石机、工作台等界面的输入/输出槽。点击时先把同一区域内物品和组件都相同的未满堆叠合并成满堆叠，再按物品注册 ID 稳定排序；玩家主背包与容器分别处理，不跨区域搬运，重复点击幂等。
- 触屏需要 FCL 的鼠标模式为默认的 CLICK，或按住屏幕上的 × 按钮；外接鼠标可直接按住左键。SLIDE 模式的手指长按不会产生按住事件。

### 连锁挖矿与范围采集

- **VeinMiner**（预置并默认自动触发）：用斧头砍原木、用镐挖矿石时，连通的同类方块一起掉落；需要正确工具，默认最多 100 个，工具快坏时停止。
- **Actually Harvest**（v1.10 新增）：空手右键成熟作物可收获并自动补种；手持锄头右键以点击位置为中心范围收获 3×3 的成熟作物与甜浆果丛，效率附魔每级扩大范围。联机时服务端也需安装对应 mod。
- v1.10 移除了只认键盘热键的 VeinMiner 客户端附庸（`veinminer-client-*`），并将 `config/Veinminer/settings.json` 的 `client.allow` 关闭，修复无键盘时连锁挖矿整体失效的问题；旧版升级会自动迁移并清理旧 jar。
- v1.9 起默认关闭 Iris 光影与 ImmediatelyFast `enhanced_batching`，以规避背包/箱子物品图标偶发不显示的问题；MakeUp 光影包仍保留，可在游戏内重新开启。相关默认值从旧预置版本升级时会一次性迁移。

## 设计规范

横屏与竖屏各有一份布局资源（`FCL/src/main/res/layout/` 与 `layout-port/`），工具栏高度、行高与字阶保持一致；竖屏按可用宽度调整分栏与间距。

### 颜色 token

三个 Easy 页面的颜色全部引用 `FCL/src/main/res/values/colors_easy.xml`，布局与 drawable 不写死十六进制值。

| token | 值 | 用途 |
| --- | --- | --- |
| `easy_bg` | `#1F1F1F` | 页面底色 |
| `easy_surface` | `#28282A` | 卡片、行卡、搜索框、分类 chip 填充 |
| `easy_accent` | `#A8C7FA` | 唯一强调色：链接、选中、实心按钮、进度条 |
| `easy_on_accent` | `#0B1D38` | 强调色上的文字与图形 |
| `easy_text` | `#E3E3E3` | 主文字 |
| `easy_text_secondary` | `#9AA0A6` | 副标题、说明、状态行、图标 |
| `easy_divider` | `#3C4043` | 分割线与进度条轨道 |
| `easy_ripple` | `#1FFFFFFF` | 深色卡片上的按压叠层 |
| `easy_ripple_dark` | `#1F0B1D38` | 强调色按钮上的按压叠层 |
| `easy_error` | `#F2B8B5` | 错误提示 |

### 几何

- 工具栏高度 56dp，内容区左右边距 16dp，工具栏下沿为 1dp 分割线。
- 组卡外圆角 16dp（`clipToOutline`），组内行卡圆角 4dp，行与行之间留 2dp 缝隙露出页面底色。
- 首页与模组列表行高 72dp，行内边距 16dp；首页播放行图标 40dp，尾部箭头 24dp。
- 返回、旋转、重试等点击区域不小于 48dp；搜索框高 48dp、使用全圆角；分类 chip 高 32dp、间距 8dp。
- 首页底部状态行距底 12dp；准备页进度条宽 300dp、高 8dp，重试按钮 200dp × 56dp。
- 可点击元素使用 `selectableItemBackground` 或自定义 ripple，均提供按压反馈。

### 字阶

- 工具栏标题：22sp，`sans-serif-medium`。
- 行标题、搜索输入、指令输入：16sp。
- 行副标题、提示说明、次级按钮：14sp。
- 状态行、已装内容数、旋转开关、下载量：12sp。
- 准备页：标题 22sp、百分比 18sp、重试按钮 17sp、说明 14sp、失败原因 13sp。

## 技术架构

### 模块与入口

- 根项目保留上游的 `FCL`、`LWJGL`、`Terracotta`、`ZipFileSystem` 四个 Gradle 模块；原生库 `FCL/src/main/jniLibs/arm64-v8a/` 的 36 个 `.so` 与上游 1.3.5.2 保持一致，不重新编译。
- 启动入口为 `SplashActivity`，初始化完成后跳转 `EasyHomeActivity`（v1.11 起无论运行库是否已安装都走这条路径，不再进入 FCL 的运行库安装页）；`MainActivity` 不再声明 LAUNCHER，也未导出，技术页面只作为内部代码保留。
- Easy 功能位于 `com.tungsten.fcl.easy`：

| 文件 | 职责 |
| --- | --- |
| `EasyContract.kt` | 预置版本 id、MC 版本、预置资产路径、预置包版本、EasyTouch jar 名、账户与偏好键 |
| `EasyPaths.kt` | 游戏目录、实例目录、mod/资源包/光影目录、准备标记与安装清单路径 |
| `EasyBootstrap.kt` | 首次运行准备：安装运行环境、解压预置包、版本与内存设置、旧版迁移清理 |
| `EasyLauncher.kt` | 启动前自检；复用 FCL 的 `Versions.launch` |
| `EasyHomeActivity.kt` | 准备页与首页、账户命名、横竖屏切换 |
| `EasyCommandActivity.kt` | 指令页输入输出 |
| `EasyCommandParser.kt` / `EasyCommandExecutor.kt` | 纯文本指令解析、Modrinth 查询、下载、校验、清单与修复 |
| `EasyModBrowserActivity.kt` | 模组库页面 |
| `EasyModCatalog.kt` / `EasyModIndex.kt` | Modrinth 检索、分类、本地中文名索引与模糊匹配 |

- 依赖关系：没有引入依赖注入框架；数据层为纯 Kotlin `object`，直接复用 FCL 的 `ConfigHolder`、`Profiles`、`Accounts` 等单例，UI 与执行器通过 `Instruction` 数据类解耦。解析器、中文索引与模糊匹配有 JVM 单元测试（`FCL/src/test/java/com/tungsten/fcl/easy/`）。

### 首次准备（EasyBootstrap）

- 阶段划分：运行环境（0–55%）→ 解压预置包（55–92%）→ 选择版本与收尾（92–100%）。运行环境包括 Java 21、LWJGL 3.3.3/3.4.1、Caciocavallo 8/17、JNA。
- 准备状态写入游戏目录的 `.easy_boot.json`，其中记录 `presetVersion`；标记版本低于 `EasyContract.PRESET_VERSION` 时重新解压。每次只写入目标不存在文件，因此不覆盖用户存档与已有配置。解压前从 `preset-manifest.json` 读取条目总数，不再为了进度条先整包解压一遍；`EasyBootstrap.run` 在进程内串行，Activity 旋转重建不会并发解压同一预置包。
- 预置包解压前逐条检查规范化路径，阻止目录穿越；预置包来自 APK `assets/easy/preset.zip`。
- 升级迁移：v6 默认修正会在旧标记 1–5 升级时关闭 Iris 光影与 ImmediatelyFast `enhanced_batching`；v7 修正会关闭 VeinMiner 的 `client.allow`、清理 VeinMiner 更新暂存目录，并删除旧版 ISB、One Click Crafting、重复的旧 cloth-config、VeinMiner 客户端附庸与旧版 EasyTouch jar；v8 会关闭 Xaero 联网/更新提醒与 ModMenu 更新检查、开启 REI 缓存渲染、关闭 VeinMiner 统计上报、把模拟距离从 12 调到 6，并删除 Controlify 及其配置，同时由预置包补入独立 YACL。
- 离线账户在首页引导创建（`UUID.nameUUIDFromBytes("OfflinePlayer:<name>")`），并选中预置版本 `fabric-loader-0.20.1-1.21.11`；内存分配设为自动（FCL 按设备 RAM 计算）。

### 指令与 Modrinth 安装

- `EasyCommandParser` 是纯文本解析器：动作词按长度最长匹配，条目解析区分模式与版本约束，命令行 URL/路径红线在解析阶段拦截；Android 侧只负责把错误码渲染成中文文案。
- `EasyCommandExecutor` 通过 JDK 自带 `HttpURLConnection` 访问 Modrinth API，使用 Gson 解析，不引入新网络依赖。模组版本查询带 `game_versions=["1.21.11"]` 与 `loaders=["fabric"]`，资源包/光影不做 loader 过滤。
- 安装流程：解析项目前缀 → 选兼容且最新版本 → 读取 required 依赖并递归安装 → 下载 `.part` 临时文件 → 校验 SHA-1 → 原子改名落盘 → 写入游戏目录 `.easy_installed.json`（同名同大小文件会跳过重复下载）。下载前检查剩余空间；失败只写日志，不向用户展示堆栈。
- Modrinth 镜像（`mod.mcimirror.top`）只作为元数据 API 候选，文件仍按 API 返回的下载地址获取；`#源 镜像` 会切换到镜像并同时写入 FCL 的 `fileDownloadSource` 供游戏资源下载使用，失败时回落到官方 API。
- `#重置配置` 从预置包中只恢复实例的 `options.txt` 与 `config/`，不改存档目录；`#修` 只处理安装清单中记录的内容。

### 模组库

- `EasyModCatalog` 只负责“查”：Modrinth `/v2/search` 分类/热门/关键词分页（每页 20 条），以及本地 `mod.csv` 中文名和英文名的模糊匹配。
- 匹配评分从高到低为：完全相等、前缀、包含、子序列（中文缺字）、双字母组 Dice 系数或 ASCII 字符集合 Jaccard 相似度（英文拼错）；拉丁字母查询少于 2 个字符不执行模糊搜索。
- 安装按钮把项目 slug 转为等价的 `#装 <slug>` 指令交给 `EasyCommandExecutor`；模组库不直接下载或写盘。

### 输入层

- FCL 的触屏输入在 GUI 下默认使用 CLICK 模式：按下与松开分别产生左键 down/up；EasyTouch 只监听鼠标左键路径，物理鼠标与触屏模拟走同一入口。
- v1.9 加固了 `TouchPad`：长按捕获回调检查当前光标模式；CLICK 模式合成左键用 `clickLeftSent` 跟踪，跨光标模式时补发 up，避免切换界面后卡住长按。
- SLIDE 模式下的手指长按不会产生按住事件，这是 FCL 的输入行为；可使用 CLICK 模式或屏幕上的 × 按钮完成长按合成。

### EasyTouch

- 位于 [mods/easytouch](mods/easytouch)，Fabric Loom 1.14.10、Yarn `1.21.11+build.6`、JDK 21、Gradle 9.8.x 构建，产物为 `easytouch-1.2.0.jar`（默认预置文件名）。
- Mixin 注入 `HandledScreen.renderMain` 的 TAIL 绘制整理按钮，并接管结果槽上的鼠标按下/松开；`CraftTask` 是长按状态机，`SortHelper` 负责合并未满堆叠与稳定排序，`SpeedCurve` 是纯函数速度曲线。
- 源码在仓库中；编译产物不入库。生成预置包前，需要先把构建出的 `easytouch-1.2.0.jar` 放进本机实例的 `mods/` 目录。

## 构建

### 环境要求

| 组件 | 版本/要求 |
| --- | --- |
| JDK | 17（项目 Java/Kotlin 编译目标为 17） |
| Gradle | 8.14.4（随仓库 `gradlew` 固定） |
| Android Gradle Plugin | 8.13.2 |
| Kotlin | 2.4.10 |
| Android SDK | platform 35、build-tools 35.0.0（含 `aapt2`） |
| NDK | 不需要；原生库使用预编译 `.so` |

`compileSdk=35`、`targetSdk=34`、`minSdk=26`。构建默认只打 arm64-v8a（`-Darch=arm64`）。

### 准备预置包

预置包不入库，缺少时 APK 仍可编译，但首次启动会失败。请在本地根据已有的 Minecraft 1.21.11 + Fabric 0.20.1 游戏目录生成：

```bash
# 仓库根目录；FCL_MINECRAFT_DIR 未设置时使用 Android 上 FCL 的共享目录
FCL_MINECRAFT_DIR=/path/to/.minecraft python3 scripts/make-preset.py
# 产物：FCL/src/main/assets/easy/preset.zip
#       FCL/src/main/assets/easy/preset-manifest.json（本地生成，不要提交）
```

预置包内容由 `scripts/make-preset.py` 白名单收集，自动排除存档、日志、小地图/航点数据与账户文件；`config/` 下的 mod 配置（含 `config/xaero`）会完整带入。`PRESET_VERSION` 在 `FCL/src/main/java/com/tungsten/fcl/easy/EasyContract.kt` 中维护，修改预置内容后必须递增。若实例尚未安装 EasyTouch，请先按 [mods/easytouch/README.md](mods/easytouch/README.md) 构建并放入实例的 `mods/` 目录，再生成预置包。

### 通用环境构建

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
# 可选：export ANDROID_SDK_ROOT="$ANDROID_HOME"
# 可选：export AAPT2="$ANDROID_HOME/build-tools/35.0.0/aapt2"

bash build.sh                          # 默认 :FCL:assembleFordebug
bash build.sh :FCL:assembleRelease     # release 变体
bash build.sh :FCL:testFordebugUnitTest # 只跑单元测试
```

- 输出位于 `FCL/build/outputs/apk/<variant>/FCL-<variant>-<versionName>-arm64-v8a.apk`（文件名中的版本号来自 `versionName`）。
- 构建脚本会在每次构建前删除旧 APK，避免 AGP 增量打包残留已移除条目的数据块。
- 构建日志默认写到 `build/fcl-easy-build.log`，可用 `FCL_BUILD_LOG` 覆盖。

### Termux / Bionic

- 可以通过 `FCL_BUILD_ENV=/path/to/env.sh bash build.sh` 在启动前加载本机 JDK/SDK 环境脚本；脚本不写死任何环境路径。未设置时直接使用当前 shell 的 `JAVA_HOME` / `ANDROID_HOME`。
- Termux 需要自备 JDK 17 与 Android SDK（platform 35、build-tools 35.0.0）。AGP 从 Maven 拉取的 `aapt2` 是 x86-64 ELF，arm64 设备无法运行，因此 `build.sh` 会校验并使用 `$ANDROID_HOME/build-tools/35.0.0/aapt2`（找不到会给出明确报错，可用 `AAPT2` 覆盖）。
- 其余用法与通用环境一致；构建机需允许 Gradle 使用若干 GB 堆内存与临时空间。

### 签名与版本

- `release` 与默认 `fordebug` 变体当前使用 `FCLDebugKey`，即仓库根目录的 `debug-key.jks`（别名与口令见 `FCL/build.gradle.kts`）。这是公开调试证书，**只适合测试与内部分发，正式公开发布前必须替换为自己的生产 keystore**。
- 公开仓库不包含任何 `.jks` / `.pepk`。克隆后如需按当前配置构建，请自行准备 `debug-key.jks`；否则需要修改 `FCL/build.gradle.kts` 的 `signingConfigs` 指向你的 keystore。`debug` 变体使用 `FCLKey`（`key-store.jks`），口令来自 `FCL_KEYSTORE_PASSWORD` 或 `local.properties` 的 `pwd`，同样不入库。
- 更新覆盖安装依赖“包名 + 签名一致”；请妥善保管长期使用的签名密钥。当前 `versionName` / `versionCode` 为 1.3.5.5 / 1355，正式发版前请确认递增并与交付文档一致。
- 仓库不包含 GitHub Actions 等 CI 配置：预置包与签名密钥均不在仓库中，发布产物应在本地构建和签名。

## 目录结构

```text
FCL-Easy/
├── FCL/
│   ├── src/main/java/com/tungsten/fcl/easy/   # Easy 功能实现
│   ├── src/main/res/                          # 布局、colors_easy.xml、字符串与图形
│   ├── src/main/assets/easy/                  # 预置包目录（仅 README 入库）
│   ├── src/main/assets/addon/mod.csv          # 中文名索引
│   ├── src/main/jreAssets/                    # 内置 Java 21 运行时
│   ├── src/main/jniLibs/arm64-v8a/            # 36 个上游预编译原生库
│   ├── libs/                                  # 预编译 AAR 依赖
│   ├── src/test/java/com/tungsten/fcl/easy/   # 解析器/索引/匹配器单元测试
│   └── build.gradle.kts
├── mods/easytouch/                            # 自研 EasyTouch Fabric 模组源码
├── LWJGL/、Terracotta/、ZipFileSystem/        # 上游子模块
├── scripts/make-preset.py                     # 本地生成预置包
├── scripts/fetch-jna.sh                       # 更新 JNA 原生库
├── docs/ore-map/                              # 挖矿层数速查资料
├── gradle/、gradlew、gradlew.bat              # Gradle Wrapper
├── build.sh                                   # 构建入口
├── README.md、LICENSE、CHANGELOG.md
```

## 仓库不包含的内容

- 第三方 Minecraft mod / 资源包 / 光影文件：它们只以本地生成的 `preset.zip` 形式参与构建，不在仓库中；`mods/` 下仅保留自研 EasyTouch 源码。
- `FCL/src/main/assets/easy/preset.zip` 与 `preset-manifest.json`（含游戏文件与第三方内容，本地生成）。
- `mods/easytouch/build/`、`mods/easytouch/.gradle/` 与编译出的 `easytouch-*.jar`。
- APK/AAB、`build/`、`.gradle/`、`.kotlin/`、`scripts/__pycache__/` 等构建缓存与产物。
- 游戏存档、游戏账户、日志、崩溃报告、小地图数据与本机绝对路径产物。
- 签名密钥与凭据：`*.jks`、`*.pepk`、`*.keystore`、`*.pem`、`*.key`、`.env`、`local.properties` 等；上游 CI 的密钥引用已随工作流移除。
- 内部开发约定、计划、源码研读笔记与审计/过程报告；源码中少数历史注释仍会提到 `CONTRACT.md` 或这些报告，相关文件不随仓库发布，以源码与本文档为准。

## 隐私与安全

- **本地存储**：游戏数据沿用 FCL 的共享游戏目录（外部存储中的 `FCL/.minecraft`），内含预置实例、mods、配置与后续下载内容；预置准备标记、安装清单与 Easy 偏好保存在本地。应用内私有存储保存账户与 FCL 配置。卸载应用不会删除共享游戏目录中的存档，但共享目录也可能被官方 FCL 读写。
- **权限**：继承上游 FCL 的文件访问与网络权限；首次使用需要同意用户协议并按系统提示授予存储权限，启动器不额外申请 Easy 自有权限。
- **网络请求**：Easy 指令与模组库访问 `api.modrinth.com`（HTTPS）；下载源设为镜像时，元数据请求会尝试 `mod.mcimirror.top` 并回落官方；mod 文件按其 API 返回的地址下载。游戏运行环境与资源由 FCL 原有下载流程获取。本分支没有自建服务器、账户系统或内容分发后端。
- **上游组件**：上游 FCL 的更新检查（GitHub/Gitee 的 `version_map.json`）、公告、Microsoft 登录、外置登录（authlib-injector）、Modrinth/CurseForge 下载与主界面推广（夸克网盘）等逻辑仍保留在源码中；Easy 首页、指令页、模组库与 `Versions.launch` 启动路径不进入 `MainActivity`，因此不会主动触发主界面的更新检查与推广。上游 Android 清单允许明文流量（继承自上游，用于兼容部分镜像/本地服务）；Easy 模块自身接口使用 HTTPS，但请以官方下载源与 Modrinth 返回的下载地址为准，避免在不信任的网络中安装来源不明的内容。
- **指令红线**：任何包含 `http://`、`https://`、`www.`、`/`、`\` 或盘符路径的指令整行拒绝；`#装` 只接受 Modrinth 解析出的下载地址。此项用于降低“粘贴群消息被诱导安装任意链接”的风险，但不能替代对群主/指令来源的信任。
- **完整性校验**：下载的 mod/资源包/光影会按 Modrinth 返回的 SHA-1 校验；这是内容完整性校验，不是发布者签名。
- **无自有遥测**：本分支未加入统计、遥测、崩溃上报或广告 SDK，也未新增相关依赖；Easy 代码没有向自有服务器发送数据的路径。上游 FCL 保留的登录/更新/公告等网络行为仅在其页面被使用时才会发生。
- **密钥卫生**：签名密钥、口令、`.env` 与 `local.properties` 不进入仓库；请勿把任何 token、keystore 或构建机路径写进 README、Issue 或提交历史。

## 兼容性与已知限制

- 仅支持 **Minecraft 1.21.11 + Fabric Loader 0.20.1**；预置实例 id 固定为 `fabric-loader-0.20.1-1.21.11`，界面不提供版本切换，其他版本可能缺少对应 Java 运行时。
- 仅支持 **Android 8.0 及以上（minSdk 26）的 arm64-v8a 设备**；其他 ABI 不在构建与分发范围内。
- 仅内置 **Java 21** 运行时；构建需要 JDK 17。
- 首次准备会解压内置运行环境并铺设预置内容；第一次进入游戏仍需联网下载约 **430 MB** 的原版音效/材质资源，建议预留约 3 GB 空间（应用内提示）。首次准备的耗时随设备与存储性能变化。
- 面向**无键盘**场景设计：EasyTouch 不依赖 Shift/Ctrl/Alt；少数上游 mod（如默认绑定 C 键的 Zoomify）仍可能需要外接键盘或改键。
- 触屏长按合成依赖 FCL 的 CLICK 鼠标模式或屏幕上的 × 按钮；SLIDE 模式不产生按住事件。外接鼠标可直接按住左键。
- 默认关闭 Iris 光影与 ImmediatelyFast `enhanced_batching`；若自行开启后再次出现物品图标缺失，请关闭光影并重载资源包。MakeUp 光影包仍在预置中。
- 联机时，VeinMiner、Actually Harvest、Farmer's Delight 等服务端相关 mod 需要服务端也安装；本仓库与预置包不包含联机服务端。
- 中文名索引来自静态 `mod.csv`，与 Modrinth 最新项目可能存在时间差；解析失败会给出中文提示，不会猜测安装。镜像只加速元数据，不保证文件下载速度。
- `release` 当前使用调试证书签名；正式对外分发前应替换生产签名并与所有已安装用户使用同一把钥匙，否则无法覆盖升级。`preset.zip` 不在仓库中，没有该文件时首次启动会失败。
- 自动直连依赖群主服务器与穿透在线；想单机时发 `#服务器 关`，回服发 `#服务器 开`。
- 版本记录中的 v1.8–v1.14 为历史构建，当前源码对应 v1.15。

## 许可与致谢

本项目以 **GNU General Public License v3.0** 发布，完整条款见 [LICENSE](LICENSE)。你可以再分发、修改，但需保留相同许可、版权声明与源代码可达性，不提供任何担保。

主要上游与组件：

| 组件 | 来源 | 许可 |
| --- | --- | --- |
| Fold Craft Launcher | [FCL-Team/FoldCraftLauncher](https://github.com/FCL-Team/FoldCraftLauncher) | GPL-3.0 |
| HMCL（核心功能来源） | [HMCL-dev/HMCL](https://github.com/HMCL-dev/HMCL) | GPL-3.0 |
| Amethyst-Android / PojavLauncher 后端 | [AngelAuraMC/Amethyst-Android](https://github.com/AngelAuraMC/Amethyst-Android) | GPL-3.0 |
| LWJGL 3 | [LWJGL/lwjgl3](https://github.com/LWJGL/lwjgl3) | BSD-3-Clause |
| Terracotta（JNI 封装） | [burningtnt/Terracotta](https://github.com/burningtnt/Terracotta) | AGPL-3.0 |
| EasyTier（联机底层） | [EasyTier/EasyTier](https://github.com/EasyTier/EasyTier) | LGPL-3.0 |
| TouchController（触摸控制器依赖） | [TouchController/TouchController](https://github.com/TouchController/TouchController) | LGPL-3.0 |
| OpenJDK 运行时构建 | [FCL-Team/Android-OpenJDK-Build](https://github.com/FCL-Team/Android-OpenJDK-Build) | GPL-2.0 with Classpath Exception |
| Fabric Loader / Yarn / Loom | [FabricMC](https://fabricmc.net/) | Apache-2.0 / MIT 等 |
| Minecraft | Mojang Synergies / Microsoft | 按 Minecraft EULA 使用 |

完整的第三方依赖与许可证清单可参阅上游 FCL 仓库的 README 与各依赖的许可文件；预置包中的 mod、资源包与光影分别受其自身许可证约束，分发预置内容时需自行遵守。FCL-Easy 自研的 Easy 界面/指令/模组库代码与 EasyTouch 模组同样以 GPL-3.0 发布。

感谢 FCL-Team、HMCL、PojavLauncher、Amethyst-Android、Fabric、LWJGL、Terracotta、EasyTier 以及所有上游依赖的维护者。

## 版本记录

- **v1.8**：加入首页横竖屏切换、模组浏览页与自研 EasyTouch 1.0.0（整理按钮、合成按钮与箭头一键合成）；移除与 REI 冲突的 ISB 与 One Click Crafting；`PRESET_VERSION=5`。
- **v1.9**：EasyTouch 1.1.0 改为长按结果槽渐加速合成（300ms 起，间隔 400ms→100ms），整理按钮缩小为 40×16 并在带主背包槽的物品界面显示，移除合成按钮与箭头；默认关闭 Iris 光影与 ImmediatelyFast `enhanced_batching` 并支持旧版升级迁移；清理重复的 cloth-config；加固 FCL `TouchPad` 的按住/跨模式释放；`PRESET_VERSION=6`。
- **v1.10**：移除 VeinMiner 客户端附庸并关闭 `client.allow`，修复无键盘时连锁挖矿失效；新增 Actually Harvest 1.1.7.0（右键收获作物、锄头范围收获与甜浆果丛）；预置包 285 个文件 / 29 个客户端 mod；`PRESET_VERSION=7`。
- **v1.11**：修复全新安装首次启动停在 FCL 运行库页的问题（Splash 不再进入 RuntimeFragment；EasyBootstrap 自动装运行库、重扫 Java、解压后刷新版本列表）；启动准备页横屏改用统一色板并补上错误色；Android 12+ 自适应图标底色固定为品牌绿；分类 chip 恢复 40dp 触控 / 32dp 可视；越南语应用名修正；构建脚本与 README 去除本机路径，仓库剔除第三方 mod / 预置包 / 密钥 / 上游 CI；挖矿速查表修正下界矿石范围为 10～117。
- **v1.12**：性能与稳定性优化——EasyTouch 1.2.0「整理」先合并同物品同组件堆叠再排序（不跨区域、不合并不同组件），并复位长按状态、缓存按钮文字；移除 Controlify（消除 HID/libudev/SDL 启动报错），YACL 提为独立模组保留 Zoomify；关闭 Xaero 联网/更新检查、ModMenu 更新检查、Veinminer 统计上报，开启 REI 缓存渲染、Xaero 世界地图常驻区域 300→128；客户端模拟距离 12→6、服务端 8→6；移除服务端无效的 BadOptimizations；启动时跳过离线无用的 authlib-injector 更新检查；预置解压改 `.part` 原子落盘并把运行库完整性从“目录非空”改成 `version` + 入口文件校验，自举进程级串行防旋转重建重复解压；自动内存分配不再超过当前可用内存；模组安装全局串行，更新换文件名时自动停用旧 jar；不再每 3 天清空 FCL 的资产/库缓存；开始游戏按钮锁延长到 5 秒并显示同步启动失败提示；预置包 286 个文件 / 29 个客户端 mod / 7 个服务端 mod；`PRESET_VERSION=8`。
- **v1.13**：代码级性能与稳定性改造——启动器删除 445MB 资源 + 78MB 库的冗余缓存拷贝（含首次下载资源时的缓存写入），异常完整性校验 SHA-1→长度，运行环境并行解压与版本标记，`GameOption` 半写保护/内容未变不写，Splash 去死探测，就绪状态经 Intent 传递，启动分段计时；随包 mod 语言/重复依赖精简（466 文件 / 5.53MB 原始，2 个内嵌 cloth-config），Iris 关闭启动联网检查，EasyTouch 1.3.0，新增 EasyBoost 1.0.0；保留 BetterF3/Iris；预置包 287 个文件 / 30 个客户端 mod / 7 个服务端 mod；`PRESET_VERSION=9`。
- **v1.14**：新增 Farmer's Delight Refabricated 1.21.11-3.6.16（农夫乐事，1.21.11 Fabric）——提供卷心菜、洋葱、番茄、稻米与野生变种，厨锅、砧板、煎锅、炉灶、橱柜，沃土（Rich Soil）与大量料理；纯右键/界面交互，不依赖键盘，模组自带 REI 配方展示，仅依赖 Fabric API。客户端预置包与服务端同步加入；客户端 31 个 mod、服务端 8 个 mod，预置包 288 个文件（FD 再精简 42 个非中英语言文件）；`PRESET_VERSION=10`。
- **v1.15**：新增 `#服务器` 指令（设置/查看/开关自动直连，同步 `servers.dat`），`EasyLauncher` 启动时把地址注入 FCL `VersionSetting.serverIp` 走 `--quickPlayMultiplayer`；修复 v1.14 及更早预置的未压缩 `servers.dat` 升级，保留已 gzip 的自建列表；预置包按当前游戏目录重收（31 客户端 mod、全部 mod 配置含 `config/xaero`、gzip `servers.dat` 与 `.easy_server.json`），305 文件；`PRESET_VERSION=11`。
