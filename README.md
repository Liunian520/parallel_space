# Alter Ego

> 应用分身 / 多开沙盒空间

[![version](https://img.shields.io/badge/version-1.3.85-2F7CF6)](https://github.com/Liunian520/parallel_space/blob/main/CHANGELOG.md)
[![Flutter](https://img.shields.io/badge/Flutter-3.27%2B-02569B?logo=flutter&logoColor=white)](https://flutter.dev)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![license](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)

在本机再开一份应用（应用分身）。项目与产品名统一为 **Alter Ego**。界面是毛玻璃和 Material You，文字是简体中文。

Alter Ego 用进程内虚拟引擎（NewBlackbox / Bcore）创建和启动分身。HyperOS 上工作资料经常不可用，所以虚拟引擎是唯一主路径，工作资料只作为遗留回退。

## 功能特性

| | 功能 | 说明 |
| --- | --- | --- |
| 📦 | 应用分身 | 把已安装的应用装进虚拟空间，支持首页搜索、自定义分组标签、运行状态/冻结筛选、排序、**一行两个 / 一行三个 / 列表式三种视图切换**、单击直启与分身详情分区导航 |
| ⭐ | 默认分身 | 每个应用可以指定一份默认分身。没点明是哪一份时打开它；点某一个、桌面快捷方式和通知仍打开你选的那一份 |
| ⚙️ | 虚拟引擎 & Shizuku 原生双核 | 默认使用进程内 NewBlackbox / Bcore（不要求 Root）；设置里另提供「Shizuku 原生系统引擎（进阶）」，借助 `profile.CLONE` / `--managed` 原生多用户做互补 |
| 🎨 | 真实图标 | 分身卡片使用个人空间里的原图标 |
| 📌 | 桌面快捷方式 | 固定到桌面后直接启动虚拟分身 |
| 📍 | 虚拟定位 | 采用 **5 步向导式布局**（顶部环境「已就绪/分身免配置」自动折叠、参数摘要一键收起、选完点即达启动控制），支持单分身独立虚拟定位（容器进程级 Hook，免开系统模拟位置且多开互不污染，支持连续多谐波自然微漂移、GNSS 卫星数/多源精度拟真、Wi-Fi/`PendingIntent`/基站防回弹全量隔离及实时拦截推送统计）与系统全局开发者模拟定位（单通道失效自动自愈）两种作用域；内置一键 **「体检验证」** 实时诊断多通道同步状态、**「室内签到 / 户外自然 / 精准锁定」** 一键防检测预设与 **无 GMS 三级中文地名检索**（系统 → 高德 Web v3 → OSM Nominatim）；内置**悬浮定位摇杆**（关闭自动归零速度，支持步行/跑步/骑行/驾车四档调速、方向巡航锁、回原点与可收起气泡），路线模拟支持 **Android 原生前台保活引擎**（退后台/息屏不断线，通知栏与快捷设置磁贴可实时同步状态与控制；回放中支持 `0.5×~3×` 热调速、进度条实时跳转、在线切换循环与地图视角「**跟随**」开关）、**中国高德优先贴路 + OSRM 降级真实道路一键贴路**（可一键恢复手绘直线）、**弯道减速与自然速度波动拟真物理引擎**、**防瞬移风险评估与一键转平滑过渡路线**、**标准 GPX / KML 轨迹导入导出**（支持 WGS-84/GCJ-02/BD-09 自动纠偏与海拔插值）、**高校教室分布定位**（支持自填高德 Web服务 Key / 30 天本地缓存 / OpenStreetMap 免费兜底、楼层海拔与楼内方位微调、学校→楼栋→教室三级收藏及 `AECLASS1:` 分享码/文件导入导出与云端共建预留），以及自定义路线删除确认、「**正在模拟的分身**」多端总览与一键「**全部停止**」、首页运行横幅、冷启动状态自动恢复 |
| 🧰 | 工具箱 | 分身在前台时出现可拖动、可收起的悬浮小窗，支持设置「仅在分身应用内显示」（默认开启：离开分身自动隐藏、回到分身立即显示）；内置分身免无障碍容器直连填表，并支持无障碍与剪贴板回退（含账号密码与 2FA 验证码一键填入/复制） |
| 🔑 | 密码本 | 在 App 内添加、搜索和管理账号与 TOTP 二步验证密钥（Base32 / `otpauth://`）；悬浮工具箱只读展示实时 2FA 验证码与 30 秒倒计时。默认明文存储，可在右上角按需开启 **Android Keystore AES-256-GCM + 生物识别/锁屏硬件加密锁** |
| 💾 | 分身时间机器 & WebDAV 云备份 | 支持全量 `.aebak` 备份导入导出、单分身轻量「时间机器」快照（3 秒回滚），以及 **WebDAV 端到端加密云备份**（本地 PBKDF2 + AES-256-GCM 加密后同步至坚果云 / Alist / NAS） |
| 🛡️ | 隐私围栏 & 独立代理 | 进程级 Hook `IClipboard`、`IConnectivityManager`、`IWifiManager` 与相册媒体权限：支持剪贴板护盾、独立彻底断网、HTTP/SOCKS5 代理，以及「**独立虚拟相册**」（隔离真机相册并统计拦截次数） |
| 🪟 | 自由小窗同屏 | 在虚拟引擎下支持「以小窗打开」，为分身注入 Freeform 窗口模式与居中悬浮边界，方便与主应用或其它分身同屏操作 |
| 📡 | 局域网极速快传 | 同 Wi-Fi 下通过原生 Socket 传输 `.aebak` 迁移包或轻量快照，离线生成高精度二维码与 6 位配对码，接收后自动校验 SHA-256 并就地恢复 |
| 🌐 | 环境沙盒（语言/时区/防截屏） | 每个分身独立开关 `FLAG_SECURE`（防截屏与多任务空白隐藏，不误伤原应用策略）、独立 BCP-47 语言与 IANA 时区，内置 8 组地区预设并同步进 `.aebak` 备份与快照 |
| 🤫 | 通知隐私 & 防撤回档案 | 支持单分身「静默免打扰」（统计拦截数）、「锁屏/状态栏防偷窥脱敏」与「本地防撤回通知记录」（沙盒内环状保存最近 200 条原文，支持随时回看与清空） |
| 🔥 | 无痕临时沙盒（阅后即焚） | 从添加页一键以「无痕临时启动」，自动分配新实例并启用独立设备标识 + 剪贴板护盾 + 防截屏，切回 Alter Ego 后自动停进程、删数据并清除全部痕迹 |
| 🤖 | 分身自动宏 & 真实环境无障碍 & 本机 MCP | 打开分身自动触发免无障碍宏（采用精简分组可折叠面板与底部弹窗配置）：默认开启「**自动跳过开屏**」「**自动填入并登录**」（支持自动切密码登录、自动勾选协议、二次确认及 2FA 动态码自动填入）「**更新提醒 / 青少年模式弹窗清理**」与「**红果短剧自动跳广告**」（支持 `com.phoenix.read` / `com.kylin.read`，涵盖开屏跳过、挽留弹窗拒绝、倒计时护栏、卡片关闭及剧集流插播广告上滑跳过）；并可在底部单行开启「**真实手机环境（无障碍）**」，将同一套跳过/清理/红果跳广告规则扩展到手机普通 App（弹窗内集中配置无障碍引导、仅选定应用/全部应用切换、一键勾选红果及内置系统/支付保护）；内置默认关闭的 `127.0.0.1` Bearer 鉴权本机 MCP 沙盒服务 |
| 📊 | 运行与存储管理 | 实时查看各分身进程 PID、内存占用（PSS/`VmRSS`）与数据+快照磁盘占用，支持单分身强制停止（`强杀`）与一键清理全部后台分身 |
| 🔐 | 登录隔离 | 每个分身可选单独的 Android ID，默认关闭。打开或更换后可能要重新登录，不能绕过应用服务器的账号限制 |
| 🔔 | 通知隔离 | 分身通知的 tag、id、渠道互相分开，取消不会误伤其他分身或 Alter Ego 自己的通知；状态栏显示分身名称。不是统一通知列表 |
| 🔄 | 应用内更新 & 公告中心 | 接入流年 App 更新服务 `GET /api/v1/app/bootstrap` 与 `/api/v1/app/announcements`，冷启动/切回前台自动弹出弹窗与顶部公告并支持「公告通知」中心回看与未读角标；内置原生前台下载服务（离开弹窗/切后台/息屏不断线，支持 Wi-Fi 静默预下载与断点续传）、Cloudflare CDN 边缘节点测速优选与多线程 Range 并发加速（严格保留原始 SNI 与证书校验），下载后强制校验 SHA-256 并缓存复用，失败可切浏览器打开 `app.liunianai.cn/apps/parallel-space` |
| 📈 | 匿名统计与问题反馈 | 接入 `/api/v1/app/analytics/events`（服务端代理，零客户端密钥）与 `/api/v1/app/telemetry/heartbeat`，可在设置页随时关闭「匿名统计与体验改进」；支持提交「问题反馈与诊断日志」（原生 + Dart 双重脱敏，生成 UUID 反馈编号，内置 Link 盾人机验证卡片，服务端开启时每次提交前均须完成原生 Link 盾验证） |
| 📱 | 机型适配 | 设置里的机型适配检查按「能读到 / 要自己确认 / 分身相机」分组，并支持接收更新服务下发的**云端机型适配规则热更新**。绿色只表示这一项读到允许；各品牌仍用适配链路与系统页兜底，打得开不等于已授权 |

另外还有：私密空间（PIN / 生物识别）、配置备份与迁移（不含登录数据、PIN 和密码本）、分身数据备份与恢复（含登录状态和可选的独立设备标识，不含密码本和 PIN）、桌面小组件、主题（跟随系统 / 动态取色）。

不做指纹伪装、计算器伪装，也不会把应用从最近任务里隐藏。

## 支持的机型与系统

| 机型 | 系统 | 适配重点 |
| --- | --- | --- |
| 小米 / Redmi / POCO | MIUI 12–14、HyperOS 1–4 | 自启动、电池无限制、悬浮窗、桌面快捷方式（AppOps 10017）、进程名补丁、Android 17 补丁 |
| 华为 | EMUI、HarmonyOS 2–4（可装 Android 应用） | 悬浮窗、无障碍、应用启动管理、**后台弹出界面**、电池。**纯血鸿蒙 NEXT 不支持** |
| 荣耀 | MagicOS（可装 Android 应用） | 悬浮窗、启动管理、后台弹出、电池（hihonor 组件）；无 Android 兼容的纯血系统不适用 |
| OPPO / 一加 / realme | ColorOS、OxygenOS、realme UI | 自启动、悬浮窗、桌面快捷方式权限页 |
| vivo / iQOO | OriginOS、Funtouch | 后台弹出、自启动、悬浮窗、快捷方式 |
| 三星 | One UI | 电池不受限、安全文件夹与工作资料冲突时的说明 |
| 魅族 | Flyme | 悬浮窗、后台与权限页回退 |
| Google Pixel 及原生 Android | Android 8.0–17 | 标准悬浮窗、通知、电池优化页面 |

应用 `minSdk` 为 24（Android 8.0）。发布包只包含 **arm64-v8a**，32 位系统无法安装。

Android 14 及以上需要声明前台服务类型：虚拟定位、工具箱悬浮窗和虚拟引擎守护进程使用 `specialUse` 并附用途说明，后台应用更新下载服务 `UpdateDownloadService` 使用 `dataSync`。

## 安装

1. 用下面的命令打出 release APK，或使用你信任的已签名安装包。
2. 在系统里允许安装未知来源应用。
3. 安装后打开「Alter Ego」。HyperOS 上如果提示引擎未就绪，到 **设置 → 机型适配检查** 看电池白名单和要自己确认的省电项。这一页不再用进程名或「64 位」表示权限已经就绪。
4. 要用分身里的悬浮小窗：到 **设置 → 工具箱** 打开开关，并允许悬浮窗。虚拟引擎分身优先走免无障碍的「容器内 Binder + 环回双通道直连填表」（兼容原生 `EditText` / `TextInputLayout`、原生与 X5 WebView、Compose/Flutter 视图桥，无需开启无障碍）；仅工作资料分身或特殊防注入页面才需要开启无障碍或使用剪贴板粘贴兜底。

## 构建

需要 Flutter 3.27 或更高版本（仓库在 Flutter 3.47 / Dart 3.13 上验证过）。

```bash
flutter pub get
flutter analyze
flutter test
flutter build apk --release --target-platform android-arm64
```

产物在 `build/app/outputs/flutter-apk/app-arm64-v8a-release.apk`（`--split-per-abi`，另存副本 `alter_ego_v1.3.85_arm64.apk`，`versionCode 12385`）或 `app-release.apk`。版本来自 `pubspec.yaml`，当前是 **1.3.85+12385**（应用内更新主通道已切换至流年 App 更新服务 `https://app.liunianai.cn/api/v1/app/bootstrap`，APK 经云存储 Cloudflare CDN 分发、多线程 Range 加速并做 SHA-256 校验，仅使用公开客户端接口、不含任何管理令牌）。

**快速云端直传发版（不经源站、不占服务器资源）**：[scripts/publish-release.ps1](scripts/publish-release.ps1) 严格使用 `prepare-upload -> 预签名云存储直传 PUT -> commit-upload` 两段式发版，**APK 文件零流量经过你的源站服务器**；发版前自动探测系统代理与真实物理网卡（绕过 TUN 虚拟网卡 Fake-IP），并发测速对比 **直连 + Cloudflare 优选节点** 与 **代理** 的真实上传速率，并发上传 `r2`/`b2` 镜像且在降速卡顿时自动切换备用链路：

```powershell
# 仅测速对比「直连 + CF 优选 vs 代理」，不访问源站、不发版：
.\scripts\publish-release.ps1 -BenchmarkOnly

# 实际发版（令牌仅保存在当前终端环境变量，不写入任何文件）：
$env:LIUNIAN_AGENT_TOKEN = '<YOUR_TOKEN>'
.\scripts\publish-release.ps1 -ChangelogFile CHANGELOG.md
```

**签名**：release 使用项目内 `android/debug.keystore`（Gradle `publishedDebug` 配置，与历史安装包同一证书，SHA-256 以 `5F:63:37:…` 开头；覆盖了默认 `~/.android/debug.keystore`）。覆盖安装必须保持同一证书；换证书会导致「必须先卸载」。`android/app/build.gradle.kts` 里 `signingConfig = signingConfigs.getByName("publishedDebug")`。

`android/app/libs/bcore-release.aar` 带有进程名、最近任务标题、设备标识、通知隔离、Android 17 `IServiceConnection` 与 `ClientTransaction` / `ProxyActivity` 兼容的字节码补丁，说明见 `android/app/libs/BCORE_PATCH.txt`。`proguard-rules.pro` 必须保留 `blackbox`、`blackreflection`、`black.**`、`me.weishu`，以及补丁调用的 `ProcessNameCompat`、`TaskLabelCompat`、`CloneIdentityCompat`、`CloneNotificationCompat`、`ServiceConnectionCompat`、`ClientTransactionCompat`，否则发布包里虚拟引擎无法初始化，分身隔离不生效，或 Android 17（OriginOS 7 / 澎湃 OS 4.0）启动分身与绑定服务时闪退。

## 版本号

只把修订号加 1：当前 `1.3.85`（versionCode `12385`），下一次是 `1.3.86`（`12386`）。

1.3.x 的 `versionCode = 12300 + 修订号`（例如 1.3.1→12301、1.3.15→12315）。这样始终高于早期误用的 `10303–10305`，也高于已装的 `12301/12302`，覆盖安装不会因 versionCode 下降而失败。应用内更新按 **versionCode 数值大小** 比较。

每次改版本，同时更新：

- `pubspec.yaml` 的 `version`
- `lib/config/app_version.dart`
- 本文件顶部的 version 徽章
- `CHANGELOG.md`


**检查更新总说已是最新，但网上已有新版**

1.3.47 起主通道直接请求 `https://app.liunianai.cn/api/v1/app/bootstrap` 按版本与通道判定更新并下发 SHA-256；当主服务不可达时自动降级到 GitHub raw、jsDelivr、ghproxy 与网盘直链。若仍失败，可用浏览器打开下载页，或到设置里查看当前版本号。

## 项目结构

```
update_manifest.txt   应用内更新清单（发版时由上传脚本覆盖；App 读 GitHub raw）
lib/
  config/           版本号、更新清单地址
  models/           分身、应用信息
  screens/          首页、分身详情、设置、工具箱、密码本、机型适配
  services/         原生通道、备份、更新
  state/            分身、设置、私密空间
  theme/            Material You
  widgets/          毛玻璃、分身卡片
android/app/src/main/kotlin/com/parallelspace/parallel_space/
  VirtualEngine.kt              虚拟引擎
  OemAdapter.kt                 各厂商跳转和适配检查
  ToolboxOverlayService.kt      悬浮小窗
  ToolboxAccessibilityService   一键填入
  VaultStore.kt / VaultCrypto   密码本（默认明文 + 可选 Android Keystore AES-256-GCM 硬件加密锁）
  ProcessNameCompat.java        HyperOS 进程名补丁入口
android/app/libs/               Bcore AAR 与 black-reflection
android/app/proguard-rules.pro  发布包保留虚拟引擎反射类
```

## 常见问题

**HyperOS 上一直显示引擎未就绪**

1.3.1 起，`BlackBoxCore.getProcessName` 改为调用 `ProcessNameCompat.get`：先用 `Application.getProcessName()`，再读 `/proc/self/cmdline`，最后才查 ActivityManager。发布包里如果缺少 `blackreflection` 或 `black.**`，初始化会变成 `NoClassDefFoundError`。不要删 ProGuard keep。

**多个分身时想固定打开某一个**

在分身详情里打开「设为默认分身」。同一个应用有多份时，卡片菜单里的「按默认打开」会打开这一份，名字跟着备注走。直接点某个分身、桌面快捷方式、小组件和通知仍然打开你点的那一个。删掉默认的那一份之后，不会自动改开剩下的；会再让你选。配置备份里的默认分身只在本机还能对上同一份时恢复，不会按编号套到后来新建的分身上。

**添加桌面快捷方式失败**

小米的桌面快捷方式是 AppOps **10017**，只有这项能读成已允许或未允许。到 **设置 → 机型适配检查 → 桌面快捷方式** 打开对应权限页。华为、荣耀、OPPO、一加、realme、vivo、iQOO、魅族和三星读不到开关，页面标成需手动确认，不会因为能打开设置就显示已允许。原生和 Pixel 没有这项常驻开关，标成不适用。打不开厂商页时会退回应用详情，再退回系统设置。

**悬浮窗不出现 / 分身还在小球却没了 / 贴边收纳与显示范围**

先在工具箱里打开开关。各厂商的悬浮窗页面不同，都会先试厂商页，失败再试系统的「显示在其他应用上层」。1.3.9 起会用 `/proc` 兜底识别 `:p0`、`:p1` …，并在打开分身后较长时间内保持气泡。**1.3.12** 起：账号的添加/编辑只在 App「密码本」页完成；悬浮窗只读。**1.3.13** 起：复制按钮在账号/密码行右侧，一键填入在卡片底部全宽。**1.3.14** 起：展开面板会夹到屏内，修复「点了像没点其实是 outside_tap」；密码本变更不再走系统广播。**1.3.15** 起：修复面板重建死循环导致整块点不动；诊断日志可「复制最近 50 行」。保留 tick 防抖与 AppOps 交叉验证。**1.3.18** 起：悬浮工具箱密码本列出全部账号（按备注名），点进详情再复制/一键填入。**1.3.17** 起：一键填入先清空再写入，避免叠字；添加分身页对已有分身的应用可「再开一个」。**1.3.16** 起：同一应用可「再分身一个」，每个分身数据独立、可单独改名；最近任务不再显示「[B0]」而是分身名；无障碍未开时可一键直达本应用的无障碍开关页（Android 13+ 侧载会先引导「允许受限制的设置」）。悬浮气泡拖动松手后会自动吸附屏幕最近侧边并在闲置/收起后贴边收纳为侧边把手（点把手可直接展开或拖出），「工具箱显示范围」支持在 **设置页 → 工具箱显示范围**、**设置 → 工具箱** 以及悬浮工具箱面板内一键切换「仅在分身应用内显示」或「桌面及其他应用也保留」。若小球仍消失，到 **设置 → 工具箱 → 工具箱诊断日志** 复制内容反馈（日志里有 `reason=` / `tick deny`）。

**红果免费短剧开屏卡死 / 分身应用内弹窗或状态切换白屏崩溃**

虚拟沙箱内置多层兼容性与黑匣子诊断保护：
1. **AppOps、同进程 Provider 与 ActivityClient 代理接管**：在分身进程直接接管 `appops` 与 `ActivityClient.INTERFACE_SINGLETON`（兼容 Android 11–17 `SyncNotedAppOp` 返回类型与 `mKnownInstance`），避免返回 `Integer` 引发 `ClassCastException` 及半透明弹窗请求屏幕方向导致的未捕获崩溃；同时包装 `getContentProvider` 钩子，为同进程合法分身 Provider 补齐本地 `ContentProviderHolder` 返回。
2. **Split APK `.so` 同步与分身启动黑匣子诊断**：克隆及每次启动分身前自动同步宿主 `splitSourceDirs` 分包缺失的原生 `.so` 并输出 `launch_env`；分身 `:pN` 进程自动将 `Application` 类降级检测、Activity 生命周期、未捕获异常及 `4.5s`/`9.5s` 主线程卡死堆栈快照写入 `toolbox_crash.log`。
3. **弹窗令牌降级与按需沉浸式 Insets 隔离**：按活跃 Activity 栈解析已挂载窗口 token，自动拦截并重试 `addToDisplay*` 的负错误码及过期子窗令牌；对半透明/弹窗 Activity 跳过宿主 `androidx.core` View 标签写入与系统栏 padding 注入，对已声明沉浸式（`LAYOUT_FULLSCREEN` / `FLAG_TRANSLUCENT_STATUS` / `shortEdges` / `fitsSystemWindows` / `targetSdk >= 35`）的页面不再重复叠加状态栏 `top` padding（消除播放页双倍黑边）并在 `onResume` 按需自愈复位，防止状态变化时白屏闪退或排版错位。
4. **开屏自动宏防误触**：对开屏/欢迎/隐私等页面禁止无确定「跳过」按钮时的自动滑动或兜底关闭点击，并延迟冷启动后台轮询。
5. **登录后网络回调与 WebView 隔离服务 / 输入法验证码快捷输入兼容（1.3.81）**：容器进程接管 `connectivity`、`wifi`、`input_method`、`autofill` 与 `IActivityManager` 外部服务绑定——补齐 Android 12–16 `listenForNetwork` / `callingPackage` / `uid` 身份修正并移除 `NetworkRequest` 返回类型错误与假 `Network(1)` 构造，保护 WebView `bindIsolatedService` 的 `instanceName` 不被清空，并修正 `EditorInfo.packageName` 与分格验证码复查校验。
6. **通用系统服务守卫、按需钩子注入、连续崩溃自救与云端应用兼容规则（1.3.82）**：分身进程在 Bcore 挂载完成后接管 `ServiceManager` 为未专门代理的系统服务自动套用身份守卫（清洗 `callingPackage` / `AttributionSource` / UID 并在 `SecurityException` 时按返回类型安全兜底，且完整排除 Bcore 已接管服务避免双重代理）；未开启虚拟定位或独立断网/代理的分身按需跳过多余侧信道与网络代理钩子；新增「连续启动异常/卡死自救」（连续 2 次启动异常自动开启极简兼容模式，若兼容模式下仍异常则提示改用 Shizuku 原生引擎）与通过更新引导接口热下发的**云端按应用兼容策略**；分身详情页新增「稳定性与兼容」面板，添加分身页同步提供 Shizuku 原生极稳分流入口。
7. **内置无线调试 ADB 引擎——免装 Shizuku（1.3.83）**：应用内直接集成 Android 11+ 本地无线调试协议栈（TLS 1.3 + SPAKE2 + mDNS 自动发现，本机一次性生成 RSA-2048 私钥与 X.509 证书存放在私有目录 `adb_key.pk8` / `adb_cert.der`）；开启通知栏配对助手后，在系统「无线调试 → 使用配对码配对设备」弹窗期间即可通过高优先级通知 `RemoteInput`（或手动端口弹窗）直接输入 6 位配对码完成配对与激活；之后无需安装外部 Shizuku App，即可一并驱动**原生系统分身（`profile.CLONE` / `--managed`）**、**无障碍常驻 `WRITE_SECURE_SETTINGS` 一键授权**与 **模拟定位工具一键设为 Alter Ego**，同时与外部已安装的 Shizuku 双后端无缝共存。

**分身顶栏和状态栏图标叠在一起（1.3.31）**

1.3.30 用 `decorFitsSystemWindows=true` 和 BTheme 的 opt-out 去挪顶栏。在 Android 16（REDMI K80 HyperOS `3.0.309.0.WOKCNXM` 的固件是 Android 16）上，系统会忽略 targetSdk 36 的 opt-out，并且 `setDecorFitsSystemWindows(true)` 在已经强制 edge-to-edge 的窗口上直接返回。BTheme 也只作用于 ProxyActivity，客户 Activity 用的是自己的主题。1.3.31 在状态栏仍然可见时，按状态栏、刘海和导航栏的真实 insets 给内容区加 padding；状态栏被真正隐藏的全屏（游戏、视频）不加。扫码预览会跟内容一起下移，不再画进状态栏；这是为了让返回、标题、相册和「切换扫码工具」能点到。

**分身里扫码黑屏**

分身用的是 Alter Ego 本身的系统权限。1.3.28 起危险权限按宿主的授权结果返回：Alter Ego 已允许 → 查询结果是允许；还没允许 → 打开分身前先弹系统授权窗。系统拒绝后不会被记成允许。1.3.30 曾对 AppOps 的 CAMERA **无条件返回允许**，1.3.31 改回：只有宿主确实已授权才短路，拒绝或读不到结果时交给系统。

**1.3.32 已找到并修复根因（有日志和 AOSP 源码证据）**：K80 的相机日志里每次 `connectDevice` 都被拒绝，报 `errorNotTrusted: Untrusted caller (calling PID 7421, UID 10316) trying to forward camera access ... (PID -1, UID 10316)`。Android 16 的 `CameraManager.getClientAttribution()` 本来发的是 `uid = USE_CALLING_UID(-1)`、`pid = USE_CALLING_PID(-1)`，让相机服务按 Binder 调用方自己认人；1.3.28–1.3.31 的 `media.camera` 代理把它改成了宿主 uid 10316 和真实 pid。Android 16 相机服务（`AttributionAndPermissionUtils::resolveClientUid`）对非系统应用只认 `-1`，传显式 uid（哪怕就是自己）也当作「替别人转发相机」直接拒绝，所以预览全黑、扫码应用以为没权限。1.3.32 起顶层 uid/pid 交回 `-1`，包名仍是宿主；改写前先复制一份，不污染 Context 自己的身份。Camera1（`android.hardware.Camera`）在 native 里本来就发 `-1`，不受影响。相机自检里的分身日志新增 `attr` 行，记录改写前后真正发出的身份（含 next 链）。

**无障碍服务过一段时间自己关了（1.3.27 常驻模式）**

系统回收 / OEM 杀后台 / 服务崩溃都会让无障碍被关掉。1.3.27 起可在 **设置 → 工具箱 →「无障碍常驻」** 一次授权 `WRITE_SECURE_SETTINGS`，之后 App 启动、开机、开工具箱时会自动写回系统开关：

1. **Shizuku（推荐，免电脑）**：Shizuku 是独立 App，**不能打进本 APK**。未安装时点按钮会打开官方下载页；装好后用「无线调试」启动（Android 11+，通知里输配对码），再回 Alter Ego 一键授权。
2. **Root**：检测到 su 时可一键 `pm grant`。
3. **电脑 adb**：`adb shell pm grant com.parallelspace.parallel_space android.permission.WRITE_SECURE_SETTINGS`

同时请在机型适配检查里把电池设为「无限制」、允许自启动，并锁定最近任务，减少被杀。Android 13+ 侧载若打不开无障碍开关，先到应用详情「允许受限制的设置」。关掉之后，填入仍会自动改成复制到剪贴板。

**工作资料创建失败**

HyperOS 的「应用双开」不是工作资料，本应用也不依赖它。引擎可用时，设置里不会要求创建工作资料。

**32 位手机**

发布包只有 arm64。1.3.39 起机型适配检查不再把「64 位」画成一项绿色状态。

## 开源协议

[MIT License](LICENSE)。版权人：流年似水。

虚拟引擎 NewBlackbox / Bcore 为 Apache-2.0，随 AAR 一起使用。

## 作者

流年似水

开源地址：<https://github.com/Liunian520/parallel_space>

**覆盖安装提示「必须卸载」**

多半是旧包 versionCode（如 10305）高于你手里的包，或签名证书不一致。1.3.6/1.3.7 起 versionCode 固定为 `12300+修订号`，并始终用同一把 debug 证书签名。装 1.3.6 或更新版本之后即可正常覆盖更新。

**工具箱把整屏糊住、分身点不了 / 输入密码时闪一下消失**

1.3.5 及更早在悬浮窗上开了系统 `FLAG_BLUR_BEHIND`。1.3.6 已去掉。1.3.7–1.3.11 陆续修了误拆、看门狗、IME、tick 防抖。**1.3.12** 起彻底取消悬浮窗内的添加/编辑：密码本统一由主应用管理，悬浮窗只读；`vault_plain.json` 为唯一真相源，并自动合并旧版 SharedPreferences / 独立进程残留。
