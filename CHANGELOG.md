# 更新记录

版本号只递增最后一位。当前是 1.3.85（versionCode 12385），下一次是 1.3.86（12386）。1.3.x 使用 `versionCode = 12300 + 修订号`。每次改版本，同步更新 `pubspec.yaml`、`lib/config/app_version.dart`、`README.md` 顶部徽章和本文件。

## [1.3.85] - 2026-12-19

### 修复与兼容增强（Android 15–17 / OriginOS 7 分身进入闪退防御性修复与诊断）
- **补齐 Bcore `HCallbackProxy` 对 `ClientTransaction.mTransactionItems` 与 `LaunchActivityItem.mActivityToken` 的支持**（`ClientTransactionCompat` / `PatchBlackBoxHCallback` / `CloneLaunchDiag` / `bcore-release.aar` / `proguard-rules.pro`）：
  - 新增纯 Java 兼容层 `ClientTransactionCompat` 与 ASM 补丁工具 `PatchBlackBoxHCallback`，将 `HCallbackProxy.getLaunchActivityItem` 升级为优先读取 `mTransactionItems` / `getTransactionItems()` 再回退旧版 `mActivityCallbacks` / `getCallbacks()`，解决 Android 15–17（含 OriginOS 7 / API 37）事务合并后旧字段为空导致的漏拦截直接进入即销毁 `ProxyActivity` 闪退；
  - 将 `HCallbackProxy.handleLaunchActivity` 获取 Activity Token 的逻辑升级为优先读取 `LaunchActivityItem`（父类 `ActivityTransactionItem`）的 `getActivityToken()` / `mActivityToken` 再回退 `ClientTransaction.mActivityToken`，并对 `IActivityManagerContext.getTaskForActivity` 返回空值时的拆箱增加 `unboxTaskId` 防 NPE 保护；
  - 为 `ProxyActivity.onCreate` 注入兜底诊断 `onProxyActivityFallback` 并接入 `CloneLaunchDiag` 日志通道，若发生漏拦可即时落盘现场 `mH.mCallback` 类名以便排查。
- **排除 vivo / OriginOS / iQOO 私有系统服务被通用 Binder 守卫误包装**（`CloneUniversalBinderPolicy`）：
  - 在 `isServiceEligible` 与 `isDescriptorEligible` 中新增排除 `vivo_*` / `vivo.*` / `bbk_*` / `bbk.*` / `iqoo_*` / `iqoo.*` / `vgc_*` 服务与 `vivo.` / `com.vivo.` / `com.bbk.` / `com.iqoo.` 接口描述符。
- **测试覆盖**：新增 `ClientTransactionCompatTest`（覆盖 `mTransactionItems` 字段/getter、子类匹配、旧版回退、空列表限频诊断、token 优先级、空 `taskId` 保护与 `ProxyActivity` 兜底日志）并扩充 `CloneUniversalBinderPolicyTest`。

## [1.3.84] - 2026-12-07

### 修复与优化（内置无线调试连接稳定性专项修复）
- **修复命令正常结束误报 `Stream closed.`（「连接已被关闭」）与连接被意外重置**（`WirelessAdbEngine` / `WirelessAdbPolicy`）：
  - 针对 `libadb-android` 的 `AdbStream.read()` 在远端 `A_CLSE` 到达时抛出 `IOException("Stream closed.")` 而非返回 `-1` 的问题，改为非超时场景按正常流结束处理并完整保留已读出的标准输出与退出码，不再误销毁活跃连接；并为闲置重用断链补充一次自动无感重连重试。
- **修复 TLS 1.3 密钥导出、局域网/VPN 断连及 mDNS 缓存旧端口导致每次连接关闭**（`build.gradle.kts` / `proguard-rules.pro` / `ParallelSpaceApp` / `WirelessAdbEngine` / `WirelessAdbPairingService`）：
  - 显式引入 `org.conscrypt:conscrypt-android:2.5.3`（更新 ProGuard 保留规则），并在宿主机 `ParallelSpaceApp.attachBaseContext` 提前执行 `Reflection.unseal(base)`，确保全版本 Android TLS 1.3 / `exportKeyingMaterial` 稳定可靠；
  - 用自研本机 mDNS 发现（校验本机地址并串行解析，规避 `libadb` 的 `isPortAvailable` 绑错网卡丢端口与旧端口缓存问题）替代盲目 `autoConnect`，配对与连接统一按 `127.0.0.1` 回环地址优先、局域网 IPv4 兜底，绕过 VPN 与 Wi-Fi 隔离导致的对端关断；并在失败重试间重置失效句柄。
- **引导与错误提示全面中文可诊断化**（`MainActivity` / `ShizukuCloneScreen` / `WirelessAdbEngine`）：
  - 点击通知栏配对时自动检测/申请 `POST_NOTIFICATIONS` 权限避免无权限直接跳走；新增「输入连接端口直连」弹窗供直接填入无线调试主界面连接端口；将底层 `Connection closed by peer` / `Connection closed with errors.` / `Connection failed` 等全部映射为清晰中文原因与排查建议，并补充 `WirelessAdbPolicyTest` 与 `test/wireless_adb_test.dart` 用例。

## [1.3.83] - 2026-12-03

### 新特性（内置无线调试 ADB 引擎：免装 Shizuku 原生激活与双后端共存）
- **内置无线调试协议栈 & 安全策略**（`WirelessAdbPolicy` / `WirelessAdbEngine`）：
  - 集成 `libadb-android`（TLS 1.3 + SPAKE2 配对），使用本机生成的 RSA-2048 私钥与自签名 X.509 证书（私有目录持久化），无需安装外部 Shizuku App、无需电脑，即可在本机完成 Android 11+ 无线调试配对并长期复用连接；
  - 通过严格 IPv4 主机/端口/6 位配对码校验、POSIX 单引号安全转义（拒绝 NUL 与换行符）及命令退出码哨兵机制，安全执行特权指令并带 512 KB 输出上限与超时看门狗。
- **通知栏快捷输入配对服务**（`WirelessAdbPairingService` / `AndroidManifest.xml`）：
  - 注册 `specialUse` 前台配对助手并申请 `MulticastLock` 与 mDNS (`_adb-tls-pairing._tcp`) 自动发现；在系统无线调试弹窗开启后，通知栏实时弹出带 `RemoteInput` 的输入动作，无需切回应用即可填入 6 位配对码并自动完成连接。
- **全场景双后端统一接入**（`ShizukuCloneEngine` / `A11yKeeper` / `MockLocationHelper` / `MainActivity`）：
  - 原生系统分身（`profile.CLONE` / `--managed`）、无障碍常驻一键 `WRITE_SECURE_SETTINGS` 授权与开发者模拟定位工具一键 `mock_location` 授权均优先支持「内置无线调试」且与外部 Shizuku 自动共存；
  - 升级「原生极稳引擎（无线调试）」页面，提供引导配对、一键重连、手动端口/配对码弹窗及实时生命周期状态刷新；同步优化设置页、工具箱与模拟定位入口提示。
- **测试覆盖**：新增 `WirelessAdbPolicyTest`（纯 Java 策略全量单测）及 `test/wireless_adb_test.dart`（免 Shizuku 配对、重连、原生分身创建安装与 320×568 窄屏 1.3x 浅/深色无溢出测试）。

## [1.3.82] - 2026-12-03

### 架构升级与优化（通用系统服务守卫、按需钩子、连续异常自救、云端应用兼容规则与原生引擎分流）
- **通用系统服务 Binder 守卫 & Bcore 同步排重**（`CloneUniversalBinderPolicy` / `CloneUniversalBinderFix` / `VirtualEngine` / `CloneLaunchDiag`）：
  - 在 `doCreate()` 完成 Bcore `HookManager` 初始化及 `beforeApplicationOnCreate` 阶段再接管 `ServiceManager.getService` / `checkService` / `getService2` / `checkService2`（兼容 Android 8–17 并加固 OEM `service` 字段反射），将 Bcore 已代理服务全部纳入排重清单避免双重代理；
  - 其余未适配的系统服务自动包装透明身份守卫：统一清洗 `callingPackage`、`AttributionSource`、UID 与 `userId`，并在触发 `SecurityException` 时按返回类型安全兜底且记录限频诊断日志。
- **钩子按需注入与单分身「极简兼容模式」**（`CloneCompatModePolicy` / `CloneCompatModeFile` / `CloneLocationFix` / `ClonePrivacyFix` / `CloneEnvFix` / `CloneWindowFix` / `CloneViewBridge` / `CloneAutoMacroRunner` / `CloneDataBackup`）：
  - 未开启虚拟定位的分身不再提前挂入 Wi-Fi / 基站侧信道钩子（并同步在侧信道回调补齐实时兼容模式判断）；未开启独立断网或代理的分身按需跳过 `ProxySelector` / `Authenticator` / 系统代理属性注入；
  - 支持按 `(pkg, userId)` 持久化「极简兼容模式」「通用系统服务守卫」与「关闭窗口边距干预」（随 `.aebak` 数据备份导出/恢复并在删除分身时自动清理）；开启极简兼容模式后跳过自动宏、视图桥、窗口边距干预、环境伪装及附加定位/隐私钩子。
- **连续启动异常自救 & 云端按应用兼容规则热更新**（`CloneCrashGuardPolicy` / `CloneCrashGuardFile` / `AppCompatRulePolicy` / `AppCompatRuleFile` / `BootstrapPayload` / `UpdateService`）：
  - `CloneLaunchDiag` 自动监测启动未捕获异常与 `9.5s` / 无后续页卡死：3 分钟内连续异常 2 次自动为该分身开启极简兼容模式并记录诊断提示；若兼容模式下仍连续异常则推荐切换 Shizuku 原生极稳引擎，连续正常拉起 15 秒后自动清除连续计数；
  - 接入 `bootstrap` `custom.app_compat_rules` 云端下发按包名生效的兼容规则与提示备注（优先级：用户显式覆写/自救 > 云端规则 > 默认配置）。
- **分身详情「稳定性与兼容」面板 & 添加分身 Shizuku 原生引擎分流**（`CompatModeSection` / `CloneDetailScreen` / `AddCloneScreen` / `MainActivity` / `NativeBridge`）：
  - 分身详情页「常用」与「全部」分区新增「稳定性与兼容」卡片，展示自救/云端提示横幅、开关极简兼容模式/通用守卫/窗口边距干预及一键跳转「Shizuku 原生极稳引擎」；
  - 「添加分身」页顶部提示与虚拟克隆失败弹窗同步提供「改用 Shizuku 原生引擎」快捷分流入口。

## [1.3.81] - 2026-12-02

### 修复（分身内红果短剧等应用短信登录后白屏转圈卡住 & 验证码快捷输入漏输第 2/4 位）
- **分身网络连通 / 回调与外部 WebView 隔离服务绑定兼容**（`CloneLoginCompatPolicy` / `CloneLoginCompatFix` / `ClonePrivacyFix` / `VirtualEngine`）：
  - 在分身进程直管系统 `connectivity` 与 `wifi` Binder（保留单分身独立断网策略），彻底替换 Bcore `IConnectivityManagerProxy` 的缺陷实现：统一将 `callingPackageName`、`AttributionSource` 与 Uid 方法里的虚拟 UID 改写为宿主身份，补齐 Android 12–16 `listenForNetwork` / `pendingListenForNetwork` / `getRedactedNetworkCapabilitiesForPackage` 等接口，消除向 `NetworkRequest` 方法返回 `Integer(0)` 与网络异常时伪造假 `Network(1)` 引发的登录页无限转圈问题，并对 `SecurityException` 按返回类型安全兜底且自动去除失效 `attributionTag` 重试；
  - 拦截 `IActivityManager` 的 `bindService` / `bindServiceInstance` / `bindIsolatedService` / `bindServiceInstanceWithSdkSandbox`：分身内部服务继续交由 Bcore，对 Google/AOSP WebView、Chrome、MIUI WebView 等外部与隔离渲染服务完整保留 `instanceName`（修复 `BindIsolatedService` 无条件清空导致 WebView 沙盒进程卡死）与原生回调，并将 `callingPackage` 与 `userId` 纠正为宿主；
  - 同步在 `IClipboard`（`ClonePrivacyFix.ClipboardStub`）补齐允许放行剪贴板读写时的 `callingPackage` 与虚拟 `userId` 身份修正。
- **输入法与自动填充包名兼容 & 分格验证码复查校验**（`CloneLoginCompatFix` / `CloneViewBridge` / `ToolboxAccessibilityService`）：
  - 容器进程接管 `input_method` 与 `autofill`（API 26+）系统服务并刷新已缓存的 `InputMethodManager.mService` 字段，将 `EditorInfo.packageName`、调用包名与 `ComponentName` 统一修正为宿主身份，解决在分格验证码框切换焦点触发重建 `InputConnection` 时因包名/UID 不匹配导致的第 2、4 位数字被吞问题；
  - 在 `CloneViewBridge.performOtpFill` 与 `ToolboxAccessibilityService.fillOtpRoot` 中增加分格验证码空值不发冗余清空指令（防止部分分格控件回跳上一格）与写后即时+短延迟复查补齐机制，消除监听清格导致的缺位。

## [1.3.80] - 2026-12-02

### 对齐增强（分身内免无障碍自动宏全面对齐真实环境机制）
- **分身内高速单趟 BFS 抓树 + 屏内与全屏遮挡过滤**（`CloneViewBridge`）：
  - 将 `collectViewPairs` 递归遍历改为迭代广度优先 `BFS`，节点上限由 `160` 扩充至 `420`，跳过透明/离屏 `ViewPager2` 预加载卡片与边缘露头残影（`isSubstantiallyOnScreen`），并在最上层窗口已全屏覆盖时剪除底层窗口；
  - 新增合成触控点击 `dispatchSyntheticTap` 并在开屏跳过/弹窗/广告关闭按钮上启用 `preferTap = true`，兼容只监听 `OnTouchListener` 的穿山甲控件。
- **分身内用户触控监听礼让 + 防双滑 + 倒计时精确定时**（`HostAutoMacroPolicy` / `CloneViewBridge` / `CloneAutoMacroRunner`）：
  - 通过轻量 `Window.Callback` 代理被动感知分身内用户手指按下与划动（不影响原触摸分发），在用户触摸/刚划完静默窗内自动暂停并取消旧倒计时，合成滑动途中一旦检测到用户触摸立即中止，彻底消除抢手与滑动过程误触发；
  - 将红果分身巡检提速至 `350ms`、启动轮询提速至 `420ms`，同步对齐倒计时精准秒数识别与归零 `+120ms` 定时唤醒（临界窗 `280ms`）、统一 `0.78 -> 0.22 / 180ms` 上滑轨迹、`1150ms` 翻页稳定锁与卡片指纹去重防双滑。

## [1.3.79] - 2026-12-02

### 修复与优化（红果免费短剧提速识别、彻底防双滑、手动滑动防再触发与不跟用户抢手）
- **大幅提升广告与倒计时识别响应速度**（`toolbox_accessibility.xml` / `ToolboxAccessibilityService` / `HostAutoMacroRunner`）：
  - 将无障碍事件合并超时由 `250ms` 降至 `80ms`、内容评估节流由 `280ms` 降至 `140ms`，窗口切换（`TYPE_WINDOW_STATE_CHANGED`）零节流直达；
  - 抓树改为单趟广度优先遍历 `collectBfs` 为主，仅在超大页面触发节点上限时才启用 6 词精简文本探针兜底；当顶层窗口已全屏覆盖时自动跳过被遮挡的底层窗口；运行诊断新增 `captureMs` 耗时统计。
- **彻底解决识别成功后连滑两次（双滑）**（`HostAutoMacroPolicy` / `ToolboxAccessibilityService` / `HostAutoMacroRunner`）：
  - 引入屏幕重叠比例过滤 `isSubstantiallyOnScreen` 并在 BFS 与探针中严格过滤 `!visible` 及离屏/边缘露头的 `ViewPager2` 预加载旧广告卡片节点（仅可点击开屏/关闭按钮保留 `!visible` 兜底）；
  - 将无障碍手势升级为四态结果 `GestureOutcome`（`COMPLETED / CANCELLED / TIMEOUT / UNAVAILABLE`），仅在手势能力不可用时回退 `scroll_forward`，消除被用户打断或超时后的二次补滑；
  - 新增动作完成后的 `1150ms` 翻页稳定期锁 `postSwipeLockUntilMs` 与去数字/顺序无关的卡片指纹 `buildHongguoAdFingerprint`，同卡 `2.4s` 内不重滑、重试一次后退避至 `6s`，连续不同广告稳定后顺滑跳过。
- **手动上滑防再触发 & 全面礼让用户不抢手**（`HostAutoMacroPolicy` / `HostAutoMacroRunner` / `CloneAutoMacroPolicy`）：
  - 订阅 `TYPE_VIEW_SCROLLED` 与 `TYPE_VIEW_CLICKED`，区分自身上滑惯性窗（`750ms`）与用户主动滑动/点击：手动滑动期间自动暂停并顺延至最后一次滚动结束后 `550ms` 页面静止再检测，避免划动过程瞥见广告词再次抢滑；手动点击暂停 `900ms`；手势执行中被触摸打断立即退避 `1500ms`；
  - 新增真实互动直播间（「说点什么/发弹幕/送礼物/连麦」）、评论/倍速/分享弹窗以及普通短剧正片（「选集+追剧」）防误滑护栏，并在运行诊断显示 `检测到手动操作，已暂停` / `检测到手动触控，已礼让` / `翻页稳定中` 等直观状态。

## [1.3.78] - 2026-12-02

### 修复（红果免费短剧广告倒计时精确识别与归零按时上滑）
- **修复「N秒后可跳过/可关闭」提前误判倒计时已结束**（`CloneAutoMacroPolicy`）：
  - 新增 `parseHongguoCountdownSeconds` 精确提取剩余秒数（`1..180`），将倒计时检测优先于同节点关键字检查，解决「5秒后可跳过」「10秒后可滑动跳过」「5秒后可关闭」因含「可跳过/可关闭」被提前判为倒计时结束的问题；
  - 扩展支持「5秒后可上滑」「5s后继续观看」「需看12秒」「剩余 00:08」及非关闭按钮独立 `Ns` 胶囊等格式，将「0s/0秒」识别为倒计时归零，并新增「可上滑 / 上滑继续」完成后提示词。
- **倒计时归零精确定时唤醒与防丢帧调度**（`HostAutoMacroRunner`）：
  - 无障碍事件节流不再直接丢弃间隔内到达的 `1s -> 0s` 最终内容变化事件，改为挂起尾部延迟评估；
  - 将红果兜底轮询提速至 `500ms`，进入归零前后 `±2.5s` 临界窗时自动缩短至 `350ms` 抓取间隔，并按识别出的剩余秒数预约归零后 `+120ms` 精准一次性唤醒，扩充「秒 / 倒计时 / 剩余 / 还剩 / 解锁 / 奖励 / 上滑继续 / 继续观看」文本探针；
  - 在运行诊断与「复制诊断」中新增 `countdownSec` 与实时剩余秒数展示（如 `倒计时等待中(5s)`）。

## [1.3.77] - 2026-12-02

### 修复（红果无“点击进入直播间”按钮的直播广告不划走 & 广度优先/快速文本探针）
- **无引导按钮直播间流广告识别与优先上滑**（`CloneAutoMacroPolicy`）：
  - 当页面不含底部主导航栏时，直接识别「XXX正在直播」及独立的「直播中」徽标，不再要求同时命中「讲解中/已售」文字，解决仅有「直播中 + 正在直播 + 上滑继续看短剧」的直播引流卡片漏判问题；
  - 直播广告命中后优先触发 `ad_live_swipe_up`，防止卡片上的 `dismiss`/`skip` 控件误劫持；当出现明确「上滑继续看短剧」提示且无搜索/登录输入框时不再被残留引导页 Activity 名拦截。
- **广度优先（BFS）树遍历 + 系统原生文本快速探针**（`HostAutoMacroRunner`）：
  - 将 `collectDfs` 替换为带去重的迭代广度优先遍历 `collectBfs`，并优先调用 `findAccessibilityNodeInfosByText` 快速抓取「上滑继续看 / 正在直播 / 直播中 / 点击进入直播间 / 讲解中 / 跳过 / 广告」节点，避免深度嵌套的抖音直播播放器树耗尽节点配额；
  - 扩充 `looksLikeAdOrControlNode` 至「讲解 / 已售 / 短剧 / 继续看 / 购物 / 直播间 / 热卖」，并在运行诊断与 `复制诊断` 中增加 `lastVisitedNodes` 与 `lastProbeHits`。
- **增强上滑手势划动速度**（`ToolboxAccessibilityService`）：将上滑起止轨迹优化为 `0.80 -> 0.18`（`190ms`），提升嵌套直播页 `ViewPager2` 翻页成功率。

## [1.3.76] - 2026-12-02

### 修复（彻底打通真实手机环境无障碍绑定、穿山甲真实触控点击与实时运行诊断）
- **修复无障碍服务在清单中被标为不可导出导致系统无法绑定**（`AndroidManifest.xml`）：将 `ToolboxAccessibilityService` 由 `android:exported="false"` 修正为 `android:exported="true"`（继续受 `android.permission.BIND_ACCESSIBILITY_SERVICE` 系统级权限保护），消除 Android 12–17 及 HyperOS 上开启系统开关后服务实际未真正绑定、完全收不到事件的问题。
- **开屏/广告关闭改为真实坐标触控优先 + 多窗口联动抓取**（`HostAutoMacroRunner`）：
  - 对穿山甲/优量汇等监听 `OnTouchListener`、忽略 `ACTION_CLICK` 的开屏跳过和广告关闭按钮，优先执行 `dispatchTap` 真实屏幕坐标点击并保留 `ACTION_CLICK` 回退，开屏宽限延长至 `15s`；
  - `captureUiTree` 支持抓取同应用前 3 个顶部窗口，并在 `isVisibleToUser == false` 时按屏幕有效坐标保留广告/跳过/关闭/直播节点。
- **强化开屏/关闭匹配、渠道包名与评论输入框防误拦**（`CloneAutoMacroPolicy`）：
  - `findSplashSkipTarget` 与 `findHongguoCloseTarget` 同时检索 `text` 与 `contentDesc`，补充 `广告 | 跳过`、`跳过 | 广告` 及 `tt_splash_skip` / `splash_skip` / `iv_skip` 等开屏 ID 兜底；
  - `isHongguoDramaPackage` 支持 `com.phoenix.read.*` / `com.kylin.read.*` 渠道包名；
  - `isEligibleForHongguoSwipeUp` 仅让搜索/登录输入框拦截上滑，避免直播间评论框或残留 Fragment 输入框误阻断「上滑继续看短剧」与直播引流上滑。
- **未选应用提醒与实时运行诊断**（`HostAutoMacroRunner` / `MainActivity` / `NativeBridge` / `SandboxAutomationScreen`）：新增 `getHostMacroDiagnostics` 接口，在「真实手机环境（无障碍）」弹窗内直接提示“未勾选任何应用不会生效”、实时显示监听事件数/最近应用包名/拦截原因，并支持一键「复制诊断」。

## [1.3.75] - 2026-12-02

### 修复（真实手机环境自动宏 · 红果免费短剧广告/直播引流无反应）
- **无障碍节点树剪枝与扩容**（`HostAutoMacroRunner`）：将节点收集上限提升至 `MAX_DEPTH=60` / `MAX_VISITED=1600` / `MAX_KEPT_NODES=480`，按屏幕可视边界剪除离屏与预加载页子节点、过滤纯布局空容器并安全回收未保留节点，彻底解决红果/穿山甲信息流节点数超限导致广告卡片、直播引导和关闭按钮被截断的问题。
- **红果直播引流与穿山甲广告全场景识别**（`CloneAutoMacroPolicy`）：
  - 新增 `isHongguoLivestreamAd`：精准识别「点击进入直播间」「直播中 + 讲解中 / 已售 / 厂家直营 / 上滑继续看短剧」等无“广告”二字的直播引流广告并触发上滑跳过（`ad_live_swipe_up`）；
  - 放宽 `isEligibleForHongguoSwipeUp` 的 Activity 脆弱白名单限制，支持「广告 · 品牌推广」「精选广告」等角标并新增底部主导航 Tab 护栏与「免广告/去广告」负向保护；
  - 扩充开屏「点击跳过」「跳过此广告」、穿山甲 `| 跳过` / `tt_reward_full_skip` / `img_close` 等关闭规则及 `260px` 高分屏尺寸容忍，同时屏蔽 `logo`/`dislike` 防误触。
- **活动窗口过滤与瞬态悬浮窗防护**（`HostAutoMacroPolicy` / `HostAutoMacroRunner`）：新增 `isLikelyActivityClass` 与 `isTransientOverlayEvent`，防止 `Dialog`/`ViewPager2`/Toast/系统栏污染 `activeActivity` 或误杀红果守护定时器；新增 `onServiceConnected` 前台即时接管与 `TYPE_WINDOW_CONTENT_CHANGED` 前台切换自愈。
- **无障碍手势兜底与重开引导**（`ToolboxAccessibilityService` / `HostAutoMacroRunner` / `A11yJump` / `SandboxAutomationScreen`）：`onServiceConnected` 自动补齐事件类型与标志位；当覆盖安装导致缺少手势能力时自动回退主滚动容器 `ACTION_SCROLL_FORWARD`，记录失败诊断日志并在「真实手机环境（无障碍）」界面及摘要显式提示「去重开」。

## [1.3.74] - 2026-12-01

### 新增（真实手机环境自动宏 · 无障碍联动 & 零臃肿单行弹窗交互）
- **真实手机环境（非分身）自动宏执行引擎**（`HostAutoMacroPolicy` / `HostAutoMacroRunner` / `ToolboxAccessibilityService` / `toolbox_accessibility.xml`）：开启系统无障碍后（新增 `canPerformGestures` 手势上滑与窗口变更监听），直接复用开屏跳过、红果免费短剧/漫剧广告关闭与手势上滑跳过（含倒计时护栏）、弹窗清理及自定义点击规则在手机普通 App 内运行，并内置拦截 Alter Ego 自身、系统桌面/设置/输入法及支付宝/银行类应用；可选开启真实环境自动登录（默认关闭），退出时自动回收节点并停表。
- **配置持久化 v4 与接口透传**（`CloneAutoMacroPolicy` / `CloneAutoMacroFile` / `MainActivity` / `NativeBridge`）：扩展 `hostMacroEnabled`、`hostMacroScope`（`selected`/`all`）、`hostMacroAutoLogin`、`hostMacroPackages` 与 `hostMacroExcludedPackages`，完全向后兼容 v1–v3 配置。
- **拒绝臃肿的单行交互排版**（`SandboxAutomationScreen`）：在「分身自动宏」卡片底部仅新增 1 行紧凑入口「真实手机环境（无障碍）」（保持原 `5/7 已开` 与主卡片零膨胀），点击弹窗集中提供无障碍授权状态与「去开启」引导、「仅选定应用 / 全部应用」切换、自动登录开关、「一键勾选红果短剧」快捷标签与可搜索应用清单。

## [1.3.73] - 2026-12-01

### 修复（沉浸式 / 全面屏分身应用顶部双倍状态栏黑边问题）
- **按分身布局标记智能跳过重复状态栏内边距**（`CloneInsetPolicy.GuestLayoutHints` / `CloneInsetPolicy.paddingForGuest` / `CloneWindowFix`）：在 Android 15–17 宿主强制 edge-to-edge 下，不再对已主动接入沉浸式（`SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN` / `FLAG_TRANSLUCENT_STATUS` / `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` / 子节点声明 `fitsSystemWindows` 或目标 API `targetSdk >= 35`）的分身页面叠加整条状态栏 `top` padding，彻底消除红果免费短剧播放页等界面顶栏上方多出一截黑条的问题，同时完整保留非全面屏老应用（如微信扫码页）的防遮挡保护。
- **`onResume` 状态自愈与按轴精确消费 Insets**（`CloneWindowFix`）：当分身页面在 `onCreate` 之后才动态切换沉浸式/全屏旗标时，切回或 `resume` 阶段重新触发 `requestApplyInsets()` 并按需清零此前误加的手动边距；仅对实际添加了内边距的方向通过 `WindowInsets.Builder` 消费对应轴，避免吞掉未修改方向的真实系统安全区。

## [1.3.72] - 2026-12-01

### 修复（同进程 ContentProvider 兜底 & Split APK 原生库同步 & 悬浮窗重复挂载）
- **同进程 `ContentProvider` 空返回修复**（`CloneProviderPolicy` / `CloneProviderFix`）：包装 `IActivityManagerProxy` 的 `getContentProvider` / `getContentProviderExternal` 钩子，在调用原始钩子前保留原始 `authority` 并在命中同进程（`cfg.bpid == BActivityThread.getAppPid()`）且属于合法分身业务 Provider（自动跳过系统/GMS 与反检测类 Provider）时返回带 `noReleaseNeeded = true` 的本地 `ContentProviderHolder`，解决字节系等多进程/同进程依赖 `ContentProvider` 初始化的应用在开屏阶段拿到 `null` 后卡死的问题。
- **Split APK `.so` 原生库自动同步与包结构体检**（`CloneSplitApkPolicy` / `CloneSplitApkFix` / `VirtualEngine`）：在克隆成功与每次启动分身前，扫描宿主 `splitSourceDirs` 中的分包 `.apk`，按设备 `SUPPORTED_ABIS` 优先顺序提取缺失或大小不一致的原生 `.so` 到 `BEnvironment.getAppLibDir(pkg)`（原子临时文件写入并补齐可执行权限），并向工具箱诊断日志写入 `launch_env` 包环境摘要。
- **分身进程启动黑匣子诊断通道**（`CloneLaunchDiagPolicy` / `CloneLaunchDiag` / `CloneBridgeProvider`）：新增仅在 `:pN` 生效的轻量启动追踪器，通过 `CloneBridgeProvider` `"log"` 接口安全汇入 `toolbox_crash.log`，自动记录真实 `Application` 类名及裸类降级告警、`Activity` 生命周期事件、未捕获异常与 `4.5s` / `9.5s` / `销毁后无后续页 3.5s` 主线程卡死堆栈快照。
- **悬浮工具箱首次重复 `addView` 与高频写盘修复**（`ToolboxOverlayService` / `ToolboxController`）：引入 `viewAddedToWm` 挂载状态并在 `ensureViewInner()` 直接配置初始可见性与布局参数、移除紧随其后的冗余 `applyVisibility()`，彻底消除同一帧 `addView` 后因尚未完成附着导致的 `IllegalStateException: View ... has already been added to the window manager`；同时为 `setOnlyInClone` 与 `setEnabled` 增加幂等短路，消除切回宿主主界面时的重复同步写盘与日志刷屏。

## [1.3.71] - 2026-12-01

### 修复（红果免费短剧开屏卡死 & 分身弹窗/状态切换白屏崩溃）
- **AppOps 返回类型兼容与代理接管**（`CloneAppOpsPolicy` / `ClonePermissionFix.AppOpsServiceStub`）：直接接管 `ServiceManager("appops")` 与 `AppOpsManager.mService`，在 Android 11–17 上按方法签名正确返回 `SyncNotedAppOp`（优先匹配 4 参 `(int, int, String, String)` 构造器）而非 Bcore 无条件返回的 `Integer(0)`，修复红果免费短剧（`com.phoenix.read`）等应用开屏阶段因 `ClassCastException` 卡死或无响应，同时保留相册隔离与宿主相机权限判定。
- **开屏自动宏防误触与延迟轮询**（`CloneAutoMacroPolicy` / `CloneAutoMacroRunner`）：将 `splash` / `welcome` / `launch` / `boot` / `guide` / `privacy` / `permission` 列入开屏保护，禁止无明确「跳过」按钮时的自动上滑或盲点关闭，并将红果守护首次轮询延迟至 `2500ms` 且对连续 UI dump 增加 `>= 950ms` 节流。
- **Android 13–17 `ActivityClient` 代理与方向异常防护**（`CloneActivityClientPolicy` / `CloneActivityClientFix`）：补齐 Android 13–17 下被 Bcore 跳过的 `ActivityClient.INTERFACE_SINGLETON`（同步写入 `mKnownInstance` 与 `mInstance`），同步 `BActivityManager` 状态与 `TaskDescriptionCompat`，安全拦截浮窗/半透明页请求方向（`setRequestedOrientation`）或半透明转换抛出的未捕获异常。
- **弹窗子窗令牌栈与原生 Insets 隔离**（`CloneWindowSessionPolicy` / `CloneInsetPolicy` / `CloneWindowFix`）：维护活跃 Activity 栈与 `ActivityThread.mActivities` 兜底以提供已挂载的 `decorView.windowToken`；保留显式 token 的 `TYPE_TOAST` 并拦截 `addToDisplay*` 负错误码与过期子窗令牌自动降级重试；仅在 `created` 阶段转换半透明并跳过全屏半透明/弹窗页手动 insets 注入；全面改用原生 `View.OnApplyWindowInsetsListener` 与 `WindowInsets` 消除宿主 `androidx.core` View tag 冲突导致的白屏闪退。

### 优化与新增（工具箱贴边自动吸附收纳 & 多入口显示范围设置）
- **悬浮工具箱侧边自动吸附与贴边收纳**（`ToolboxEdgeDockPolicy` / `ToolboxOverlayService`）：拖动气泡松手后自动吸附到最近屏幕侧边，并在贴边松手（`350ms`）、收起（`650ms`）或闲置（`2.2s`）后自动收缩为侧边 `22dp × 58dp` 贴边把手（按安全区夹紧纵坐标、旋屏自动重适配、通过 `reattach` 同步收缩输入区域不遮挡边缘点击）；轻点把手可直接展开工具箱，拖出把手可平滑切回悬浮气泡。
- **多入口「工具箱显示范围」设置与双向同步**（`SettingsScreen` / `ToolboxScreen` / `ToolboxOverlayService` / `ToolboxController` / `MainActivity` / `NativeBridge` / `RootShell`）：在设置页「核心功能」（保留 4 卡片布局）新增「工具箱显示范围」弹窗入口，在工具箱设置页新增「工具箱显示范围」独立卡片与分段选择器，并在悬浮工具箱面板内新增快捷切换行；原生与 Flutter 状态双向实时同步。

## [1.3.70] - 2026-11-30

### 新增（红果免费短剧自动跳广告宏）
- **专属策略引擎与 5 层防误触护栏**（`CloneAutoMacroPolicy`）：默认启用针对红果免费短剧 / 红果漫剧（`com.phoenix.read` / `com.kylin.read`）的「**红果短剧自动跳广告**」自动宏，免 Root 与系统无障碍权限，依次处理：
  - 开屏跳过（`splash_skip`）；
  - 广告挽留弹窗拒绝（`ad_retention_dismiss`，自动点击「坚持退出 / 残忍离开 / 放弃奖励 / 继续看剧」等，避开「继续看广告 / 立即 / 下载」陷阱）；
  - 未完成倒计时护栏（`hasActiveAdCountdown` 在读秒未结束时等待，识别到「领取成功 / 已解锁 / 可滑动跳过」后立即放行）；
  - 卡片/横幅/奖励结束关闭（`ad_card_close` / `ad_close_btn`，过滤下载/反馈等 CTA 控件）；
  - 剧集流插播广告自动上滑跳过（`ad_swipe_up` -> `SWIPE_UP`，在检测到广告标记且不在登录/设置/支付/输入态且无活跃倒计时时触发）；
- **容器内平滑上滑注入与仅前台轻量轮询**：`CloneViewBridge` 新增 `"swipe"` / `performSwipe` 分步插值上滑触摸事件注入；`CloneAutoMacroRunner` 仅在红果短剧分身处于前台且未被排除时按 `1100ms` 周期轻轮询（退后台即停，带 `12s` 启动宽限与 `2400ms` 上滑冷却）；
- **配置、统计与 UI**：`CloneAutoMacroFile` v3 持久化 `autoSkipHongguoAds`（兼容 v1/v2），`CloneAutoMacroStatsFile` v2 新增 `hongguoAdsSkipped`（`hongguo_ad`），并在「自动化与沙盒接口 → 分身自动宏」新增「**红果短剧自动跳广告**」开关与「**红果跳广告**」累计统计胶囊。

## [1.3.69] - 2026-11-30

### 修复（二次深度审查 6 项边界问题）
- **停止模拟立即同步清态**：`MockLocationService.markStopping` 在 `stopService` 异步完成前同步清零活跃标志并卸载系统测试 Provider，`stopMock` 与快捷磁贴 `MockTileService` 点击关闭时不再因异步延迟瞬间回弹“定位生效中”；
- **消除北京时间早 08:00 跨日微漂移断点**：`CloneLocationPolicy.computeSmoothDrift`、`computeSmoothAltitudeOffset` 及服务端精度波动改用相对固定纪元连续计时，彻底移除 UTC 零点按日取余导致每日早 8 点相位归零跳变的隐患；
- **「体检验证」路线感知与切分身防卡死**：路线回放中校验目标自动对齐实时轨迹坐标，同时用请求序号 + `try / finally` 保护，避免校验途中切换分身导致按钮卡死在「检测中」；
- **实时坐标更新保留高阶参数**：`MockLocationService.update` 省略海拔/精度/微漂移参数时回退当前实例与持久化配置，不再被默认值重置；
- **悬浮摇杆关闭分身防写盘复活**：为 `LocationJoystickService` 补齐 `stopForDisable` 与写盘前活跃态双重校验，关停分身定位时同步清空排队写盘任务；
- **Android 12+ 分身通道补全**：`CloneLocationFix` 拦截 `getAllProviders` / `getProviders` 时在 API 31+ 一并补充 `fused` 融合定位源。

## [1.3.68] - 2026-11-30

### 深度审查修复与定位引擎技术升级
- **7 项深层 Bug 修复**：
  - 修复随机跳变微漂移与海拔/精度突变易触发反作弊检测的问题；
  - 补全 `PendingIntent` 后台定位（`registerLocationPendingIntent`/`unregisterLocationPendingIntent`）与 `getSingleScanResults`/`requestCellInfoUpdateWithWorkSource` 侧信道接管，封堵真实位置泄漏；
  - 修复全局模拟单通道掉线时悄然回退真机坐标的问题，新增逐通道异常自愈重建；
  - 统一 `MockTileService` 与 `LocationRouteService` 使用 `MockLocationService.isActive()` 判断活跃态，快捷磁贴开启时完整恢复海拔、精度、微漂移参数并同步推送；
  - 修复悬浮摇杆在行进中关闭时末尾坐标残留非零移动速度的问题，`onDestroy` 退出前强制归零静止帧；
  - 修复快速拖动地图超过 50m 后“旧地名”在解析期间被误展示和保存的残留问题；
  - 优化深色模式下地图右下角绿色按钮文字对比度（改为深绿 `#052E16`），并在路线回放时实时同步采样点海拔显示。
- **5 项技术能力升级**：
  - **连续多谐波物理微漂移**：`computeSmoothDrift` 与 `computeSmoothAltitudeOffset` 实现平滑连续轨迹微漂移与 `gps`/`network`/`fused` 一致性拟真，并在 Android 10+ 补充 `elapsedRealtimeUncertaintyNanos`；
  - **单通道自愈与全链路 `PendingIntent` 隔离**：全局多通道掉线自重建，分身 `PendingIntent` 生命周期跟踪推送；
  - **第 3 步一键「体检验证」**：新增原生 `verifyMockLocation` 实时核验各系统定位通道同步率、距离偏差及权限开关，分身模式同时展示已接管定位与拦截 Wi-Fi / 基站次数；
  - **无 GMS 三级中文地名检索 + 高德优先贴路**：`ChinaGeoService` 打通系统原生 → 高德 v3（GCJ-02/WGS-84 自动互转）→ OSM Nominatim 自动兜底，中国区域贴路优先高德 v5 并无缝降级 OSRM；
  - **第 4 步一键场景预设**：提供「室内签到」「户外自然」「精准锁定」三个热更新参数预设标签，支持 320×568 @ 1.3x 浅深色零溢出。

## [1.3.67] - 2026-11-30

### 优化与修复（虚拟定位地图按钮交互与误回弹防护）
- **明确标注地图「回真机」与直达「定位到这里 / 更新到此点」**：
  - 移除 `MockLocationScreen` 地图右上角 `+ / -` 下方无文字的纯图标小圆圈，避免与「模拟定位到这里」混淆；
  - 在地图左下角改为明确文字胶囊 **「回真机」**（并同步统一 `MapPickerSheet` 与 `RouteEditorSheet` 的对应按钮），点按后只移动地图视角回真机当前位置，**绝不会**覆盖或冲掉正在运行的模拟定位坐标与地名；
  - 在地图右下角新增 **「定位到这里」 / 「更新到此点」** 按钮，拖动红心选点后可直接在地图上启动或立即同步模拟定位；启动前自动标记人工交互，防止在途的自动定位回调抢回当前位置。
- **状态判断一致性增强**：
  - `MockLocationHelper` 改用 `MockLocationService.isActive()` 判断全局模拟运行态，覆盖启动过渡期状态。

## [1.3.66] - 2026-11-30

### 修复（虚拟定位标点拖动与模拟生效全链路）
- **地图标点拖动与实时更新修复**：
  - 修复地图画布纵向/斜向拖动被外层列表抢占手势的问题，拖动标点或选点松手后自动按节流 + 尾帧刷新实时同步到正在运行的模拟定位（单分身与全局模式），并同步更新反地理编码地名与悬浮摇杆坐标/原点；
  - 修复未开启模拟时的“假成功”与竞态问题：全局模拟启动时先同步完成首帧位置推送并接管 `isActive()` 状态与真实错误回报，推送失败自动恢复系统测试 Provider，并修复高频通知更新触发系统限流问题。
- **分身容器定位隔离与已开分身切点生效**：
  - 补齐 `FileIoCompat.fileStamp` 在 API 27+ 上的纳秒级 `st_mtim` 识别，彻底消除 1 秒内多次移动标点被文件缓存跳过导致分身坐标不更新的问题，并在主进程通过单线程顺序写盘避免并发乱序覆盖；
  - 增强 `CloneLocationFix` / `CloneLocationPolicy`：开启模拟时自动接管并解绑已打开分身之前注册的系统 `LocationListener`，补齐 `isLocationEnabledForUser`、`flush`、NMEA 回调与 `ITelephonyManager` / `IWifiScanner` 代理拦截，校验并重绑 `ServiceManager` 定位代理，避免真实位置回弹。

## [1.3.65] - 2026-11-29

### 新增（工具箱「仅在分身应用内显示」设置）
- **工具箱悬浮小窗作用域开关**：
  - 在 **设置 → 工具箱 → 悬浮小窗** 新增 **「仅在分身应用内显示」** 开关（默认开启）：仅当分身应用处于前台时显示悬浮小窗，切回桌面、其他应用或返回 Alter Ego 主界面时自动收起并隐藏（保留约 900ms 分身内页面跳转防抖、密码本验证弹窗不误隐藏，并支持自由小窗/分屏同屏），再次切回分身时立即重新显示；
  - 关闭该开关后完整保留原有跨应用保活显示行为；设置同步写入本地配置、原生设置与配置备份。

## [1.3.64] - 2026-11-29

### 优化（分身自动宏精简分组与 UI 细节打磨）
- **分身自动宏面板精简收紧与可扩展分组**：
  - 重构「分身自动宏」为紧凑单行条目与 1 行动态状态摘要，顶部集成开启数角标（如 `4/6 已开`）与「排除名单」胶囊入口，大幅减少首屏高度并为后续扩展更多自动宏预留空间；
  - 「累计省事统计」「自动填入并登录子项」「烦人弹窗清理」默认收起并支持平滑展开/收起动效与箭头旋转，单开关行与弹窗清理子项支持整行点击切换；
  - 「自动点击指定文字」的 4 组一键预设、关键词编辑与「每日仅触发一次」收纳至独立底部弹窗（独立草稿控制器防未保存草稿泄漏、防重入锁、未开启时引导「保存并开启」、填入预设后光标定位至末尾）。
- **交互与视觉细节打磨**：
  - 补齐「分身排除名单」弹窗并发防重入与原生保存失败回滚保护，关闭「自动填入并登录」时自动复位收起态；
  - 统一缩进分割线、玻璃描边层次、等宽统计数字、顶部弹窗拖拽条、圆角填充输入框与 MCP 状态指示点，全量通过 `320×568 @ 1.3x` 浅深色窄屏零溢出回归。

## [1.3.63] - 2026-11-29

### 新增与优化（分身自动宏预设升级）
- **新增烦人弹窗清理**：
  - 默认开启「**自动跳过更新提醒**」（优先点击「暂不更新 / 忽略此版本 / 暂不升级」，或结合更新上下文点击「以后再说 / 下次再说」，严格屏蔽立即更新）与「**自动关闭青少年模式**」（结合青少年模式弹窗点击「我知道了 / 暂不开启」）；
  - 可选开启「**自动拒绝好评与通知**」（求好评或通知权限提醒弹窗自动拒绝）。
- **自动登录全链路升级**：
  - 支持「**自动切密码登录**」（停在一键登录/验证码页时自动切至密码登录页）、「**自动勾选协议**」（视图桥补充 `checkable` / `checked` 识别与节点下标点击，仅勾选未选中的协议框，并在提交后自动确认二次同意弹窗）与「**自动填 2FA 码**」（读取密码本 TOTP 密钥，遇到验证器动态码页时排除短信验证码干扰后隔离填入并点击提交）。
- **快捷预设、每日一次、排除名单与省事统计**：
  - 自定义点击新增「每日签到」「领取福利」「关闭提醒」「跳过引导」4 组一键预设标签，支持「**每个分身每日仅触发一次**」去重；
  - 新增「**分身排除名单**」，可勾选银行、支付类等敏感分身，启动时不触发任何自动宏；
  - 新增「**累计省事统计**」卡片（记录跳过开屏、关闭弹窗、自动登录、2FA 填入与自定义点击次数并支持清零），并补齐 `CloneAutoMacroStatsFile` ProGuard 保留规则。

## [1.3.62] - 2026-11-29

### 修复与体验升级（冷启动防闪屏 / 高校教室定位 / 定位面板重构）
- **修复应用冷启动闪过异常过渡帧与颜色/状态栏跳变**：
  - `main()` 在首帧前并行轻量预热 `NativeBridge.virtualStatus()` 与莫奈动态取色主色（带 220~250ms 超时兜底），同时在 `SettingsStore` 缓存上次系统壁纸主色（`s.dynSeed`），并在未确认失败前保持已缓存分身网格稳态展示，消除刚打开闪出「正在检测虚拟引擎… / 定位胶囊」或颜色跳变的一帧；
  - `MainActivity` 提前在 `onCreate` 启用 `WindowCompat.setDecorFitsSystemWindows(window, false)`，并为浅/深色启动主题与 Android 12+ Splash Screen 对齐透明状态栏、导航栏与 `launch_surface` 柔和底色。
- **新增高校教室分布式精准定位与三级收藏库**：
  - 支持在「高校教室」面板检索高校/校区、具体教学楼（内置高德 Web 服务 API 30 天本地缓存、自定义 Key 录入与 OpenStreetMap 免费兜底），并在选点后精确选择楼层、楼内翼/方向（按默认层高换算真实海拔，不叠加偏移）与教室房间；
  - 支持 `学校/校区 → 楼栋 → 教室` 三级管理收藏，以及 `AECLASS1:` 分享码、本地文件导入导出与云端共建接口预留。
- **虚拟定位面板 5 步向导式排版优化**：
  - 按「状态自检 → 1 选择定位对象 → 2 中国地图选点 → 3 启动与控制 → 4 拟真与防检测参数 → 5 快捷选点与常用地点」重新编排；顶部状态卡在「已就绪」与「分身免配置」模式下默认自动折叠引导按钮，参数卡常驻 1 行摘要且支持一键收起，长教室名与长收藏标签窄屏不溢出。

## [1.3.61] - 2026-11-29

### 新增与优化（虚拟定位 P4 体验收官与生命周期加固）
- **定位中心交互增强**：
  - 路线回放期间新增地图视角「**跟随**」模式（可在控制条随时开关，手动拖动地图自动暂停跟随，重新开始路线时自动恢复居中）；
  - 自定义路线支持在路线模拟卡片一键点击删除（带二次确认弹窗，不影响正在运行的独立回放）；
  - 当有分身正在模拟定位时，自动展示「**正在模拟的分身（N）**」多端总览卡片，支持点选分身标签快速切换定位焦点，或一键「**全部停止**」清理所有分身定位、路线与摇杆。
- **原生生命周期与快捷设置瓷贴加固**：
  - `MockTileService` 快捷设置磁贴新增 Android 10+ 实时副标题状态同步（「路线回放中 / 路线已暂停 / 摇杆控制中 / 运行中 / 已关闭」），关闭磁贴时一并清理全局路线与摇杆服务；`LocationRouteService` 在启动、暂停、恢复、完成及销毁时主动刷新磁贴状态；
  - 删除分身（`deleteVirtual`）时自动联动停止对应分身的原生路线与摇杆服务并重置拦截统计，杜绝孤儿后台服务与残留统计；
  - 补全 `proguard-rules.pro` 中分身定位策略、统计文件、物理引擎与原生路线服务的 Release R8 `-keep` 规则，确保发布包反射与 Hook 链路稳定可用。

## [1.3.60] - 2026-11-28

- **问题反馈与诊断日志内置 Link 盾人机验证**
  - 反馈弹窗新增交互式「Link 盾安全验证」卡片与「去验证」按钮，支持先验后提与直接提交时自动拉起原生人机验证；提交失败或核验异常时自动清空一次性凭据防重用。
- **默认全量过盾与冷启动兜底**
  - 取消 10 分钟前 2 次免验证旁路，并在启动配置尚未拉取完成时默认要求过盾（仅在服务端明确关闭 Link 盾时跳过）。
- **原生 Link 盾浮层适配**
  - `LinkGateActivity` 补齐 Android 15–17 全面屏/挖孔屏 insets 边距与浅色顶栏状态栏深色图标适配，避免关闭按钮被系统栏遮挡。

## [1.3.59] - 2026-11-28

- **首页分身卡片支持三种排列方式一键切换（一行两个 / 一行三个 / 列表式）**
  - 首页搜索条右侧新增视图切换按钮，支持随时在 **一行两个（双列）**、**一行三个（三列）** 与 **列表式** 之间自由切换。
  - 排列偏好持久化保存在 `SettingsStore`（`s.homeLayout`），并纳入 `.aebak` 配置备份导入/导出（`BackupCodec` 白名单同步支持 `homeLayout`）。
  - 三列网格采用居中紧凑布局、小屏和大字体（`320dp @ 1.3x`）下无溢出；列表式清晰展示图标、状态/分组、锁定标志、模拟定位胶囊与快捷直启/详情按钮；三种视图均保留懒加载与长按拖拽排序。

## [1.3.58] - 2026-11-28

- **首页顺手度全面升级（搜索、动态筛选、分组与单击直启）**
  - 首页新增实时搜索框（支持按分身名称、原应用名、包名、分组标签与系统分类检索）及空搜索一键重置。
  - 新增动态筛选胶囊栏（全部、运行中、已冻结、自定义分组标签及多分类自动聚合），并在有后台运行分身时提供一键「清理后台」入口。
  - 分身支持设置自定义分组标签（`工作`、`生活`、`游戏`、`小号`、`隐私` 预设 + 最多 12 字自定义），并持久化及随配置备份同步。
  - 新增「单击卡片直接打开」模式（首页搜索条右侧一键切换与设置页「外观与显示」开关，并同步纳入配置备份）：默认保持单击进详情、点卡片右下角播放键直接打开分身；开启直启后点卡片直接启动分身、点右下角设置角标或菜单进入详情。
- **首页卡片与原生轻量运行状态感知**
  - 原生 `CloneProcessMonitor` 新增不扫描磁盘的轻量化 `runningSummary` 接口，在首页刷新时高效识别正在运行的分身；首页卡片同步展示运行中绿点与状态文案，卡片 `⋮` 菜单新增「强制停止」与「设置分组标签」。
- **分身详情页瘦身与分区导航**
  - 顶部概览卡新增运行状态/内存胶囊、可点击快速修改的分组标签胶囊与锁/无痕徽章，运行中时直接提供「强杀」按钮；概览卡下方新增分区标签导航（`全部` / `常用` / `隐私与环境` / `定位` / `备份与省电`），常用设置与高阶功能一目了然。
- **中国高精度虚拟定位与开发者定位工具中心**
  - **打开地图默认回到当前位置附近**：点开地图选点器（`showChinaMapPickerSheet` / `PointPickerSheet`）与路线编辑器会自动定位到设备真实位置（显示蓝点并缩放到街道级视图），提供一键「回到当前位置」与附近中文地名检索、逆地理编码解析。
  - **高德中国底图与三坐标系精准转换**：`GeoCanvas` 新增高德标准中文矢量地图与高德影像图双图层底图（无网络时自动回退网格底图）；新增 `ChinaCoord` 实现 WGS-84 / GCJ-02（高德・腾讯）/ BD-09（百度）高精度互转，并内置 29 个中国城市与热门地标预设，同时支持多格式坐标直接粘贴解析。
  - **高阶拟真微调与精细选点**：支持十字准星拖动选点、10m / 50m / 200m 东南西北微调方向键、最近使用足迹记录，以及自定义海拔高度、定位精度圆与自然随机微漂移（`MockLocationService` 原生支持 Android 12+ `FUSED_PROVIDER` 与参数平滑波动）。
  - **系统开发者定位工具独立中心**：新增独立 `MockLocationScreen`（首页筛选栏「定位工具」胶囊、全局激活横幅及空首页快捷入口直达，无需先创建分身即可单独当模拟定位工具使用），实时检测开发者选项、模拟位置应用授权、定位权限与位置服务开关，并支持直跳开发者选项、Shizuku / Root 一键授权及 ADB 命令一键复制。
- **分身应用内通知/小弹窗白屏兼容性修复**
  - 修复 `ProxyActivity` 主题 `BTheme` 实色白底导致的浮窗/半透明弹窗遮罩白屏问题，恢复 `windowBackground` 为透明，并在 `CloneWindowFix` 中对浮窗/对话框风格 Activity 显式保持窗口半透明且跳过多余 insets 边距重算（含幂等 insets 监听与无变化防重排）。
  - 在分身进程内代理 `IWindowManager.openSession` 与 `WindowManagerGlobal.sWindowSession`（补充纯 Java 决策模块 `CloneWindowSessionPolicy`），覆盖 Android 11–17 `addToDisplayWithoutInputChannel` / `relayoutAsync` 的 `packageName` 重写，并在应用内悬浮通知条/Toast 缺少悬浮窗权限或触发 `BadTokenException` 时自动绑定前台 Activity token 降级为 `TYPE_APPLICATION_PANEL` 重试，避免弹窗卡死白屏。

## [1.3.57] - 2026-11-28

- **Android 7.0（API 24）兼容性与原生存储加固**
  - 新增纯 Java 兼容层 `FileIoCompat` 并完善 `proguard-rules.pro` 保留规则，迁移全仓纯 Java 存储（隐私、定位、环境、通知、快照、自宏、WebDAV 配置）脱离 API 26 才提供的 `java.nio.file` 与 `java.util.Base64`，消除 Android 7.x 闪退风险；补齐原子落盘、文件锁、`isSafePackageName` 校验、防统计计数复活及防损坏覆盖保护。
- **应用内更新、Cloudflare 测速与下载服务稳定性修复**
  - 修复 `UpdateManifest.shouldOfferUpdate` 在同版本或跨 ABI 场景下 `isForced` / `pinned` 死循环弹窗的问题；修复 `update_sheet.dart` 弹窗防重入锁随销毁状态不一致的隐患。
  - 修复 `UpdateDownloadPolicy` 的 IPv6 字面量边界校验、`CloudflareEdgeOptimizer` 的非 HTTPS 重定向拦截 / SNI / 缓存键缺失路径与连接释放、`ManifestWebFetcher` 的独立 WebView 与超清理，以及 `UpdateDownloadService` 前台服务与断点分片校验。
- **密码本、WebDAV、局域网快传与分身备份安全升级**
  - 加固 `VaultAuth` / `VaultStore` / `ToolboxOverlayService` / `ToolboxAccessibilityService`（独立时钟、防解密失败覆盖、敏感剪贴板标记、`PROPFIND`/`MKCOL` 与严禁 WebDAV 明文密码回退、`CloneLanTransfer` PIN 试错锁定与读包限额、`CloneDataBackup` 压缩包安全校验与失败回滚）。
- **分身引擎、隔离 Hook 与 Flutter UI / 运维脚本修复**
  - 修复 `CloneAutoMacroPolicy` 跨分身账号误串联与 `CloneSandboxMcpPolicy` 超深 JSON 栈溢出防御，补齐 `ShizukuCloneEngine` API 24 超时兼容与高版本权限 / 通知 Hook 边界。
  - 修复无痕沙盒 `clones.v1.armedBurn` 冷启动防漏焚毁、`SnapshotSection` 与 `CloneDetailScreen` 快照回滚页内状态同步、`LocationStore.startRoute` 直接返回 `MockResult` 防重复启动、`EnvNotificationSection` / `PrivacySandboxSection` / `VaultScreen` 等交互问题，以及 `scripts/app-ops.ps1` / `scripts/publish-release.ps1` 参数与空数组校验。
  - 扩充 Java 单元测试与 `test/bugfix_regression_test.dart`、`test/update_test.dart`、`test/cloud_ops_feedback_test.dart` 回归用例。

## [1.3.56] - 2026-11-26

- **云端公告中心对齐（`placement: dialog / capsule_top`）**
  - 修复 `AppAnnouncement` 未识别服务端 `placement` 字段导致弹窗公告被误降级为顶部横幅的问题；同步支持 `auto_dismiss_ms`、`icon`、`show_progress`、`body` 与外部跳转链接。
  - 在设置页「更新与关于」卡片新增 **公告通知** 入口（带未读角标）与统一毛玻璃 **公告中心** 面板，支持查看历史/当前全部有效公告并实时刷新，首页多公告卡片附带计数标签可一键展开全部。
- **匿名体验统计（Proxy 模式）+ 运维心跳 + 隐私开关**
  - 新增 `TelemetryService`：仅使用随机生成的本地匿名 `device_id`，通过 `app.liunianai.cn/api/v1/app/analytics/events` 代理上报与 `telemetry/heartbeat` 日活心跳（无客户端密钥，不含账号与分身包名隐私），支持网络异常本地队列缓存补发。
  - 设置页新增「**匿名统计与体验改进**」开关（默认开启，可随时一键关闭并清空待发队列；状态同步纳入配置备份导出导入），「关于与使用说明」同步更新为真实透明的隐私政策说明。
- **用户问题反馈 + 双重脱敏诊断日志 + 按需原生 Link 盾**
  - 新增 Android `DiagnosticCollector` 与 `LinkGateActivity`，Flutter 端新增 `FeedbackService` 与毛玻璃反馈面板：支持按「闪退/打不开」「分身兼容问题」「功能建议」「其他」分类提交，可选附带经原生 + Dart 双重脱敏的设备/引擎日志，提交后返回并支持一键复制专属 UUID `report_id`。
  - 正常反馈零打扰；仅当 10 分钟内提交达到频控阈值或远端配置开启强制校验且 Link 盾启用时，按需拉起原生 WebView `LinkGateActivity` 完成 `gate/session -> challenge -> gate/verify` 人机校验。
- **本地 Agent Token 安全运维脚本**
  - 完善 `.gitignore` 忽略规则，新增 `scripts/app-ops.ps1` 与 `scripts/agent.local.ps1.example`，支持通过 Agent Token 直接查看 Link 防护与统计指标、增删公告、调整远端配置及拉取诊断反馈。

## [1.3.55] - 2026-11-26

- **项目名与产品名统一更正为 Alter Ego**
  - 同步清理文档、包描述、iOS 展示名（`CFBundleDisplayName` / `CFBundleName`）、配置导出文件名前缀（`alter_ego_`）及本地打包/发版脚本命名，并在启动及导入旧配置备份时自动把「平行空间」/ `Parallel Space` / `AlterEgo` 等旧默认标题规范化为 `Alter Ego`（保留用户自定义标题）。
- **全面修复底部弹窗透明重影与同类界面显示 Bug**
  - 将「选择独立语言与时区」「查看通知历史」「备份与迁移」「选择要安装到原生分身的应用」「添加/编辑密码本账号」全部统一为高可读 `GlassSheet` 并补齐全仓 13 处底部弹窗显式透明背景，彻底消除浅/深色下的背景文字重叠；强化 `GlassSheet` 与悬浮导航栏底板不透明度及投影边界。
  - 将 `Shizuku 原生系统引擎`、`局域网极速快传`、`运行与存储管理`、`自动化与沙盒接口`、`WebDAV 加密云备份`、`相机自检` 的顶栏融入 `BlobBackground`，消除顶栏与渐变背景割裂，清除界面文案中的原始反引号，并为输入框弹窗补齐小屏/键盘滚动防溢出保护。
- **更新与高频进阶功能交互精简（智能预设 + 少步骤 + 全功能保留）**
  - 精简更新弹窗与首页更新横幅：移除技术参数干扰条，合并「后台下载」与「立即更新」为一步「立即更新」，默认后台安全加速下载并自动校验安装；进阶 Cloudflare 加速与节点测速能力保留于标题栏右上角设置图标；设置页合并为单一默认开启的「自动更新」开关。
  - 将「备份分身数据」4 连弹窗合并为单步底部面板（单分身免选范围）；「创建状态快照」自动预填时间戳默认名；「本机沙盒 MCP 接口」未开启时默认折叠开发者区；「WebDAV 加密云备份」增加「坚果云（推荐）」「Alist / 本地 NAS」一键预设并默认折叠远端路径。

## [1.3.54] - 2026-11-26

- **分身自动宏升级为默认自动开启的极简 3 开关**
  - 移除繁琐的手动录制步骤编辑器与列表，改为「容器启动分身时自动后台识别执行」，并提供 3 个直观开关：**自动跳过开屏**（默认开启）、**自动填入并登录**（默认开启，按当前分身精准匹配密码本并点击登录）、**自动点击指定文字**（默认关闭，支持填写多个逗号/顿号分隔的目标词）。
  - 容器原生动作桥（`CloneViewBridge`）严格校验并锁定当前请求的 `(pkg, userId)` 作用域，防止多开并发时跨分身误操作；自动宏执行日志脱敏，不输出任何账号或密码明文。
- **本机 MCP 配置一键复制**
  - 在「容器自动化与本机 MCP」页的 MCP 卡片内新增「**复制 MCP 配置 JSON**」，开启服务并拿到本机 Token 后可一键复制标准客户端 JSON 配置。
- **独立虚拟相册隔离（隐私围栏扩展）**
  - `隐私围栏` 新增「**独立虚拟相册**」开关与拦截次数统计（`blockedMediaCount`）：开启后拦截分身读取真机公共媒体权限（`READ_MEDIA_IMAGES` / `READ_MEDIA_VIDEO` / `READ_EXTERNAL_STORAGE` 及 `OPSTR_READ_MEDIA_*`），为该分身准备独立虚拟相册沙盒目录，状态同步进 `.aebak` 备份与时间机器快照。
- **可选密码本硬件加密锁**
  - 保持默认关闭明文兼容的同时，在密码本右上角新增「**硬件加密锁**」开关：开启后使用 Android Keystore（AES-256-GCM，`vault_enc.v2`）加密落盘，并结合系统生物识别 / 锁屏密码鉴权（5 分钟解锁会话窗口，支持立即锁定与随时解密切回明文）。
- **WebDAV 端到端加密云备份**
  - 设置页「备份与迁移」新增 **WebDAV 加密云备份**：支持坚果云、Alist、Nextcloud、NAS 等常见 WebDAV 服务；在客户端先用口令执行 PBKDF2-HMAC-SHA256（100,000 次迭代）+ AES-256-GCM 本地加密后上传，支持连接测试、一键加密上传与云端下载解密恢复；HTTP 请求禁用重定向跟随并限制响应大小上限，保障凭证安全。
- **Shizuku 原生系统引擎（进阶补充）**
  - 设置页入口新增「**Shizuku 原生系统引擎（进阶）**」：在已启动并授权 Shizuku 的设备上，可创建/激活系统原生分身用户（`profile.CLONE` / `--managed`），安装现有应用、启动或卸载，全程使用定长 argv 参数数组调用系统命令（无 shell 拼接），与内置虚拟引擎互补。
- **云端机型适配规则热更新**
  - 支持从更新服务下发 `config.custom.oem_rules`，本地持久化校验后在各品牌授权链路中最先尝试云端补充规则，无需发版即可修复新系统设置跳转失效。

## [1.3.53] - 2026-11-26

- **单分身独立环境沙盒（防截屏 / 独立语言与时区）**：
  - 新增 `CloneEnvPolicy`、`CloneEnvFile`（`files/clone_env.json`）与分身进程 Hook `CloneEnvFix`：按 `(pkg, userId)` 独立配置防截屏与多任务空白隐私（逐窗口记录，不会误清应用自身 `FLAG_SECURE`）、独立 BCP-47 语言标签与 IANA 时区，并在 `:pN` 进程生效，完全隔离真机与其它分身
  - 分身详情页新增「环境与通知隐私」卡片，内置跟随系统 + 8 组常用国家/地区一键预设（中国上海、日本东京、新加坡、美国美东/美西、英国伦敦、德国柏林、韩国首尔）及自定义弹窗，且同步随 `.aebak` / 时间机器快照备份与恢复
- **单分身通知隐私护盾 & 本地防撤回通知档案**：
  - 新增 `CloneNotificationRulePolicy` 与 `CloneNotificationRuleFile`（`files/clone_notif_rules.json` + `files/clone_notif_history.json`），挂接 `CloneNotificationCompat`：`mute` 静默免打扰并统计累计拦截条数、`redact` 状态栏与锁屏防偷窥脱敏（替换为「<分身名> · 收到一条新消息 / 内容已隐私保护，请打开分身查看」并保留点击直达）、以及 `recordHistory`（本地加密沙盒环状保留最近 200 条、3 秒同内容防抖去重）
  - 捕获时机严格前置在脱敏重写之前，确保撤回或静默拦截后仍可在分身详情「查看通知历史」弹窗回看原文与一键清空
- **无痕临时沙盒（「阅后即焚」）**：
  - 添加分身底栏与多开确认弹窗新增「无痕临时启动（阅后即焚）」，一键分配独立虚拟用户实例并自动开启独立设备标识、剪贴板防偷窥与防截屏保护
  - 卡片列表显示「阅后即焚」角标，分身详情提供「退出分身返回后自动焚毁」开关与「立即焚毁」入口；采用 `pendingBurn -> paused(armedForBurn) -> resumed` 双段状态机，在离开临时分身返回 Alter Ego 时自动停进程、删数据与清痕迹
- **本机沙盒 MCP 服务升级（12 → 15 个工具）**：
  - 新增 `get_clone_env`、`set_clone_env` 与 `list_clone_notifications` 三个工具并完善对应单元测试

## [1.3.52] - 2026-11-26

- **应用内更新自动弹窗体验升级**：
  - **解除 12 小时过度静默并接入切回前台复检**：冷启动自动检查改为 60 秒短防抖、后台切回前台为 15 分钟节流；只要服务端返回 `has_update: true`，即使未配置独立 `announcements` 也会自动弹出新版更新说明弹窗
  - **按版本号 6 小时智能延后与首页常驻更新卡片**：点击「稍后」仅延后当前版本号 6 小时自动弹窗，若发布更高版本或强更立即弹出；主页同步新增 `_UpdateBanner` 状态横幅，下载中/待安装/中断状态一目了然
- **后台静默下载与断点续传（离开页面不失败）**：
  - **独立原生前台下载服务（`UpdateDownloadService`）**：脱离底部弹窗 UI 生命周期运行，关闭弹窗（「后台下载 / 收起到后台」）、切出 App 或息屏均可通过 `FOREGROUND_SERVICE_DATA_SYNC` + 唤醒锁与通知栏实时进度稳定续下，再也不因离开弹窗丢进度或因 `MOUNTED` 检查跳过安装；设置「更新与关于」新增「Wi-Fi 后台静默下载」开关（默认开启，不增加设置卡片数）
  - **`.part` + `.meta` 分片断点续传与已校验缓存**：1 MiB 分片进度本地持久化，即使 15 分钟签名直链过期也会自动重新换取新签名继续拼接，无需从头重下；已下载且通过 SHA-256 校验的安装包点击「立即安装」可零流量秒唤起安装器，权限检查延后到安装前执行
- **Cloudflare CDN 专项加速与边缘节点优选（`UpdateDownloadPolicy` + `CloudflareEdgeOptimizer`）**：
  - **并发探测与 DoH 优选**：通过阿里 DNS / DNSPod DoH 与 Cloudflare Anycast 节点池并发 `Range: bytes=0-65535` 测速，按真实带宽与 RTT 综合评分择优，并在直连优选 IP 时严格保留原始域名 `SNIHostName`、`Host` 头与系统 X.509 证书链校验（绝不降级 HTTPS 安全验证）
  - **单跳 302 防限流解析 + 4 线程分片竞速**：网关仅解析 1 次重定向（规避 10 次/分钟限流），随后将全量分片直发 CDN；支持 2/4/6 线程并发、10 秒慢速节点（< 8 KB/s）自动驱逐切换及弹窗内「加速设置 / 立即测速优选」面板

## [1.3.51] - 2026-11-26

- **分身直连填表稳定性与边界加固（二次深度审查修复）**：
  - **消除冷启动注册竞态并补齐重试机制**：`CloneViewBridge` 不再在 `BlackBoxCore.doCreate()` 完成前提前发起 Binder 注册；`registerWithHostNow` 新增 3 次 Provider 客户端获取重试并在确认注册成功后再写入节流状态，失败时自动节流调度重连（5 秒冷却窗口防风暴）
  - **精准邻近标签识别与写入容错**：`buildFieldMeta` 改为逆向查找当前输入框紧邻的前置短 `TextView`（遇到前一个 `EditText` 即停止），防止前面字段/标题泄漏进未命名表单；`writeEditText` 单独保护 `setSelection` 调用，避免输入框自定义文本监听器偶发越界导致误判写入失败
  - **扩大 Compose/Flutter 与深层 WebView 兼容**：进程内 `AccessibilityNodeProvider` 支持通过屏幕可见边界兜底识别未开启系统无障碍的虚拟输入节点；WebView `collectDocs` 增加 8 层嵌套深度保护
  - **多开身份合并与通道精简**：修复 `CloneViewEndpointPolicy.mergeSamePid` 在早周期包名为空时丢弃非 0 `userId` 的问题并补充回归单测；彻底移除宿主侧已废弃的 `/proc` 与抽象域 `LocalSocket` 扫描，消除多余 I/O 与 SELinux 噪声

## [1.3.50] - 2026-11-26

- **修复分身容器内直连一键填入无法连通输入框（「未连通分身输入框」）的问题**：
  - **原生 Binder + 本机环回 TCP 双通道视图桥（`CloneBridgeProvider` + `CloneViewEndpointPolicy` + `CloneViewBridge`）**：不再依赖易受 Android 12–17 / HyperOS SELinux 与 `/proc` 隐藏限制的抽象域套接字；通过带 `proxy_content_provider_` 权威名直通 AMS 的宿主 `CloneBridgeProvider` 注册匿名 Binder 通信句柄与存活监听，同时在分身进程 `:pN` 内开启仅监听 `127.0.0.1`、强 32 位随机 Token 校验的环回 TCP 服务作为宿主重建/热切换兜底，按前后台活跃度与当前实例优先级排序路由
  - **四层 Activity 与窗口解析**：修复 `onActivityPaused` 在弹出浮窗/多窗口/输入框焦点切换时清空当前 Activity 引用导致的 `no_activity` 误判；新增 `Application.registerActivityLifecycleCallbacks`、`ActivityThread.mActivities` 反射与 `WindowManagerGlobal.mViews` 视图根兜底，兼容加壳应用与弹窗登录页
  - **多框架输入框与选择器精准识别（`CloneViewFillPolicy` + `CloneViewBridge`）**：将视图遍历上限提升至 2500 节点，排除只读学校/机构/验证码选择器误占账号框，补全 `TextInputLayout` 父级 hint 与邻近标签提取；支持原生与腾讯 X5 / 自定义 WebView（含 Shadow DOM、同源 `iframe` 与 React 受控输入）以及 Compose / Flutter 的进程内 `AccessibilityNodeProvider` 填表
  - **可观测诊断 telemetry**：在 `ToolboxCrashLog` 记录端点注册与直连命中/未命中摘要（严格脱敏、不记录账号/密码/密钥/Token），便于设置页「工具箱日志」快速定位特殊页面

## [1.3.49] - 2026-11-25

- **单分身独立代理出口（HTTP / SOCKS5 + 连通测速）**：
  - 扩展 `ClonePrivacyPolicy`、`ClonePrivacyFile` 与容器 Hook `ClonePrivacyFix`，通过 `ProxySelector`、`Authenticator` 与属性同步为指定分身单独配置 HTTP 或 SOCKS5 代理，支持账号密码、局域网直连绕过与 `.aebak` 备份/快照跟随保存，断网隔离开启时自动优先生效
  - 隐私围栏新增「独立代理出口」配置弹窗，内置真实 Socket TCP 耗时测速
- **分身「自由小窗」启动**：
  - 新增 `CloneWindowLaunchPolicy` 与 `CloneFreeformLauncher`，仅在服务端进程挂载一次性 `FreeformContextWrapper` 并声明 `resizeableActivity="true"`，在主页卡片菜单与分身详情页新增「以小窗打开 / 小窗打开」
- **分身「局域网极速快传」与纯 Dart 离线二维码**：
  - 新增 `CloneLanTransferPolicy`、`CloneLanTransfer` 与零依赖纯 Dart QR 编码器（`QrMatrix` V1–V6 / `QrCodeBox`），同 Wi-Fi 下直接通过 6 位配对 PIN 与 `aebak://` 链接传输整包或指定快照，接收端自动核验 SHA-256 并就地恢复
- **容器内自动化宏 & 本机沙盒 MCP 服务**：
  - 扩展 `CloneViewBridge` 支持 `dump_ui`、`click`、`type`、`back` 容器直连动作；新增 `CloneViewActionPolicy`、`CloneMacroStore` 与 `SandboxAutomationScreen`，无需系统无障碍即可执行自动登录/跳过开屏等宏
  - 新增 `CloneSandboxMcpPolicy` 与 `CloneSandboxServer`：默认关闭、严格监听 `127.0.0.1` 回环并强制 Bearer 鉴权与调用审计，向本机脚本/AI 客户端暴露 12 个沙盒 MCP 工具

## [1.3.48] - 2026-11-25

- **分身「时间机器」快照与 3 秒回滚（`.aebak`）**：
  - 新增单分身轻量快照引擎（`CloneSnapshotPolicy` / `CloneSnapshotIndex` / `CloneSnapshotStore`），跳过 APK 本体以大幅缩减体积与耗时，单分身最多保留 10 份并按时间自动裁剪
  - 快照同步封存独立设备标识、单分身虚拟定位（`location`）及隐私围栏开关（`privacy`），支持在分身详情页一键创建、重命名、删除及二次确认覆盖回滚
- **分身「隐私围栏」：剪贴板盾牌 + 单分身离线隔离**：
  - 新增进程内系统服务 Hook（`ClonePrivacyFix` / `ClonePrivacyFile` / `ClonePrivacyPolicy`），通过 `BinderInvocationStub` 与 `ServiceManager` 代理拦截 `IClipboard`、`IConnectivityManager` 与 `IWifiManager` 并配合 `ProxySelector` 隔离
  - 开启「剪贴板防偷窥」后自动拦截分身静默读取剪贴板并实时累计拦截次数；在密码本 / 悬浮工具箱复制密码或 2FA 验证码时自动授予 15 秒全局放行窗口，也可在分身详情手动开启 15 秒临时放行
  - 开启「单分身完全离线」后仅阻断该分身网络连接，宿主与其他同应用分身保持正常联网
- **分身「运行与存储管理」面板**：
  - 新增 `CloneProcessMonitor` 与 `CloneProcessPolicy`，实时统计各分身运行中进程 PID、内存占用（PSS / `VmRSS`）与数据+快照磁盘占用
  - 支持在设置「运行与存储管理」页面或分身详情页查看内存与存储明细、一键强制停止单个分身，或一键清理全部后台运行中的分身

## [1.3.47] - 2026-11-25

- **密码本原生 TOTP 二步验证（2FA）**：
  - 新增纯离线 RFC 6238 动态令牌引擎（Java `TotpEngine` 与 Dart `TotpEngine`），支持 Base32 密钥及 `otpauth://totp/...` URI（SHA1/SHA256/SHA512、6–8 位验证码、自定义周期）
  - 密码本详情与编辑器支持实时预览、30 秒倒计时刷新及一键复制验证码；悬浮工具箱同步显示实时 2FA 验证码与 1 秒原地倒计时，支持一键填入或复制
- **分身容器内直连填表（无需开启无障碍）**：
  - 新增 `CloneViewBridge`（同 UID `LocalServerSocket` + 节点校验）与 `CloneViewFillPolicy`，在分身进程内直接向原生 `EditText` 与 `WebView`（含独立单字符 OTP 输入格）注入用户名、密码和 2FA 验证码
  - 宿主 `ToolboxController` 优先走容器内直连填表，不可用时自动回退无障碍服务（新增 OTP 填空）或剪贴板
- **真·单分身独立虚拟定位（无需系统模拟位置，不污染真机与其他分身）**：
  - 通过 Hook BlackBox `ILocationManagerProxy` 实现进程级单分身位置隔离（`CloneLocationFix` / `CloneLocationFile` / `CloneLocationPolicy`），支持按 `(包名, userId)` 独立驻点、轨迹模拟与 Android 8–17 `ILocationListener` 签名适配
  - 位置控制面板在虚拟引擎可用时默认选中「仅此分身（推荐）」范围，同时保留「系统全局」与工作资料回退路径，支持多开分身各自独立生效不同虚拟位置
- **接入流年 App 更新服务（`/api/v1/app/bootstrap`）**：
  - 应用内更新检查切换为优先请求 `https://app.liunianai.cn/api/v1/app/bootstrap`，携带标准 `X-App-*` 客户端标识头，一次拉取版本元数据、强制更新状态、远程维护提示与顶部/弹窗公告，并在主服务不可达时自动回退历史多源清单
  - 保留严格文件大小与 64 位 SHA-256 摘要校验，支持强更弹窗拦截关闭及公告「不再提醒」本地持久化

## [1.3.46] - 2026-11-25

### 跨机型与 Android 8–17 适配修复，设置页卡片瘦身

- **Android 11–17 厂商组件与 Shizuku 包可见性补全**：在 `AndroidManifest.xml` 的 `<queries>` 中补充 `com.samsung.android.sm_cn`（三星国行智能管理器）、`com.coloros.oppoguardelf`、`com.oneplus.security`、`com.vivo.abe`、`com.oplus.accessibility`、`com.coloros.accessibility`、`com.samsung.accessibility`、`moe.shizuku.privileged.api`，防止部分品牌机型查询/跳转无障碍或省电管理页时被系统包可见性规则拦截。
- **桌面快捷方式 / 小组件冷启动防卡死与防闪退**：将 `ShortcutTrampolineActivity` 从 `Theme.NoDisplay` 改为 `Theme.Translucent.NoTitleBar`，并将虚拟分身直启路径移至后台线程执行后再回到主线程收尾，避免冷启动绑定 `:black` 引擎或触发 Android 17 自动补登记时在主线程阻塞或因 `NoDisplay` 未同步 `finish()` 抛出系统异常。
- **跨机型虚拟定位隔离与 API 31+ ProviderProperties**：`MockLocationService` 对 `GPS_PROVIDER` 和 `NETWORK_PROVIDER` 逐个隔离注册与推送，Wi-Fi 平板或缺少 `NETWORK_PROVIDER` 的 ROM 不会导致全局虚拟定位整体失败；Android 12（API 31）及以上改用 `ProviderProperties.Builder`。
- **引擎空安全与小米机型兜底**：`VirtualEngine.installFromFile` 对 Bcore 返回的 `InstallResult?` 增加判空保护；`OemAdapter` 增加小米 / Redmi / POCO 品牌属性兜底并补充 Android 17 系统兼容说明，同时修正电池路径文案中的重复字样。
- **设置页面瘦身（11 张卡片 → 4 张卡片）**：合并重复的「虚拟分身引擎」与「虚拟引擎」条目；将与「工具箱」「机型适配检查」重复的自启动 / 快捷方式 / 日志 / 相机自检入口归位到对应子页；将 5 项「备份与迁移」操作收拢至清晰的底部弹窗；将静态的桌面小组件与快捷开关使用说明整合进「关于与使用说明」弹窗。

## [1.3.45] - 2026-11-25

### 修复与诊断增强：引擎空名单下扩大原地补登记、点开缺失时自愈，以及全链路诊断日志

- **扩大安全补登记范围**：针对澎湃 OS 4.0 上升级后 `1.3.44` 仍可能因冷启动丢表、目录结构差异或扫描条件过严而未触发补登记的问题，`CloneRecovery` 新增读取 `flutter.clones.v1` 已保存身份（`scanSavedClones`）与目录状态只读巡检（`inspectStorage`）；当引擎当前登记数为 `0` 时，允许按磁盘目录、已保存名单、自定义名称与桌面快捷方式证据原地补登记；当引擎已有其他在列分身时仍严格要求必须存在非空磁盘数据目录，不复活已删除残留。
- **点开分身缺失时自动原地自愈**：在 `VirtualEngine.launch` 中，如果点开活跃分身时发现引擎 `isInstalled` 为 `false` 但宿主应用存在，会自动执行一次原地 `clone(pkg, userId)`（`CreateUserExecutor` 仅重建 `lib`、保留用户数据）后再启动；若补登记失败，直接返回真实原因而不只提示「分身不存在」。同时将 `MainActivity` 里的 `VirtualEngine.launch` 移到后台线程池执行，避免阻塞主线程。
- **全链路只读诊断日志**：调整 `ParallelSpaceApp.onCreate` 在 `VirtualEngine.create` 之前安装 `ToolboxCrashLog` 异常捕获，并记录引擎初始化状态、`:blackbox` 服务连接与列表状态、磁盘目录摘要、跳过原因、补登记结果与启动失败细节（不含任何密码或文件内容），方便排查 Android 17 真机问题。

### 其他

- 版本 `1.3.45+12345`。已通过本机 Flutter 3.47.8 / Dart 3.13.7 与 Android SDK（API 36）完成构建与校验：`CloneRetentionTest` 与 `ServiceConnectionCompatTest` Java 单元测试通过，`flutter analyze` 无问题，185 项 `flutter test` 全部通过；已使用 `--split-per-abi` 编译出 arm64 release APK（`build/app/outputs/flutter-apk/app-arm64-v8a-release.apk` / `parallel_space_v1.3.45_arm64.apk`，`versionCode 14345`，21,722,240 字节，SHA-256 `20E954EB4BCCE7B68687EEE023443ABE160AF751B45CFEC7B717087C63518681`），`apksigner` 校验签名为历史证书 `5F:63:37:90:55:BE:5E:D7:93:E3:3B:7D:B2:4A:8B:2F:74:DB:BA:2B:1D:18:FB:6A:9B:4D:21:17:64:4C:E5:94`，`dexdump` 确认 R8 产物 `classes.dex` 已保留 `ServiceConnectionCompat.connected`、4 参 `ServiceConnectionDelegate.connected` 与诊断日志/自愈调用。APK 已托管至 `https://app.liunianai.cn/releases/parallel_space_v1.3.45_arm64.apk`（全量下载与 SHA-256 校验通过），`update_manifest.txt` 已更新并推送到 GitHub `main`（提交 `bdfd9ac7b5e2f240b9b3d789b500a7fbf58ca0dc`）。尚待澎湃 OS 4.0 真机实测验证，完整源码改动仍保存在本机目录、尚未推送 GitHub 仓库。

## [1.3.44] - 2026-11-25

### 修复：澎湃 OS 4.0（Android 17 / API 37）分身闪退，以及升级后残留分身目录恢复

- **闪退根因（来自真机工具箱诊断日志）**：Android 17（API 37 / 澎湃 OS 4.0）在 `android.app.IServiceConnection.connected` 新增第 3 个参数 `android.app.IBinderSession`，签名变为 `connected(ComponentName, IBinder, IBinderSession, boolean)`。Bcore 的 `ServiceConnectionDelegate` 只实现了旧版 2 参和 3 参，分身绑定系统或应用服务时 Binder 回调抛出 `AbstractMethodError`，导致进程崩溃并触发宿主不断重启悬浮窗。
- **修复**：新增纯 Java 转发层 `ServiceConnectionCompat`（不依赖 `android.*` 编译期类型）并通过 `PatchBlackBoxServiceConnection` 给 `bcore-release.aar` 的 `ServiceConnectionDelegate` 补上 4 参实现，同时将 3 参、4 参调用按接收端实际签名安全转发至 4 参/3 参/2 参实现；`proguard-rules.pro` 加入 `-dontwarn android.app.IBinderSession` 并保留 `ServiceConnectionCompat.connected`。
- **升级后其余分身未找回**：系统大版本升级导致旧 `package.conf` Parcel 反序列化失败时，Bcore 会删掉 `blackbox/data/app/<包名>` 登记目录，但 `blackbox/data/user/<userId>/<包名>` 数据目录仍在。用户如果先重加了一个分身（使列表不再为空），1.3.43 仅在名单为空时恢复且不会把孤立数据目录重新登记进引擎，其余分身仍打不开、点快捷方式提示失效。
- **现在**：引擎就绪后每次冷启只执行一次 `VirtualEngine.reconcileDiskOrphans`，扫描仍有非空用户数据目录且宿主已安装对应应用、但未在引擎登记的实例并原地补登记（`CreateUserExecutor` 仅重建 `lib`、保留用户数据）；列表非空时若引擎新列出带恢复证据（磁盘目录/名称文件/桌面快捷方式）的分身，也会按实际应用名、版本和自定义名补回界面，不拉回未列出的已删除残留；点桌面快捷方式/小组件时若内存名单尚未命中，会先等待或刷新一次名单再提示失效。

### 其他

- 版本 `1.3.44+12344`。已通过本机 Flutter 3.47.8 / Dart 3.13.7 与 Android SDK（API 36）完成构建与校验：`flutter analyze` 无问题，185 项 `flutter test` 全部通过，10 组 Java `main` 套件、ASM 字节码校验与 `javap` 检查均通过；已使用 `--split-per-abi` 编译出 arm64 release APK（`build/app/outputs/flutter-apk/app-arm64-v8a-release.apk` / `parallel_space_v1.3.44_arm64.apk`，`versionCode 14344`，21,705,856 字节，SHA-256 `646D1D531FE675376ABDAB9A4F47A820791D4D885C150EE1A2FD5D6C17603AD6`），`apksigner` 校验签名为历史证书 `5F:63:37:90:55:BE:5E:D7:93:E3:3B:7D:B2:4A:8B:2F:74:DB:BA:2B:1D:18:FB:6A:9B:4D:21:17:64:4C:E5:94`，`dexdump` 确认 R8 产物 `classes.dex` 已保留 `ServiceConnectionCompat.connected` 与 4 参 `ServiceConnectionDelegate.connected`。APK 已托管至 `https://app.liunianai.cn/releases/parallel_space_v1.3.44_arm64.apk`（全量下载与 SHA-256 校验通过；同时登记了 `app.liunianai.cn` `release_id=252`，未影响 `cn.liunianai.timetableimporter`），`update_manifest.txt` 已更新并推送到 GitHub `main`（提交 `81fe877092b4f6926ae819732964b7295efc911b`）。尚未在澎湃 OS 4.0 真机上实测验证，完整 `1.3.44` 源码改动仍保存在本机目录、尚未推送 GitHub 仓库。

## [1.3.43] - 2026-11-20

### 修复：系统升级后空的引擎名单不再把分身从列表里删掉

- 澎湃 OS 升级后，虚拟引擎可能已经就绪，但读取已安装分身时 Binder 失败。BlackBox 把这个失败收成空列表，不抛错。1.3.41 把这种「完整的空列表」当成用户已经卸掉全部分身，写回空的 `clones.v1`，自定义名、默认分身和快捷方式身份一起没了。主页因此显示「0 个分身 / 还没有分身」，点桌面快捷方式只能提示「找不到这个分身，快捷方式已失效」。
- 现在空列表、失败列表和引擎未就绪都不会删除已保存的分身、自定义名和默认。引擎列出至少一台、并且这次列举是完整的，缺席的那一台仍会删除。
- 如果上一版已经把名单写空，而 `blackbox/data/user`（或 `user_de`）里还有目录、名称文件里还有记录，或桌面快捷方式还带着原来的包名和 userId，启动时会把这些身份加回列表。只加列表，不搬移、不覆盖虚拟数据。快捷方式仍按原来的 `w:包名` 或 `w:包名#userId` 对上。
- 工作资料被系统卸掉，不会靠这次刷新删除虚拟分身。这一点 1.3.38 已经如此，这次没有改工作资料路径。
- 系统如果真的清掉了应用数据或虚拟数据目录，账号数据无法恢复，也不会凭空造出分身。默认分身的选择只存在名单里；名单若已被上一版写空，默认选择找不回来，需要重新指定。显式删除成功后再用同一个 userId 新建，仍不继承原来的默认。

### 其他

- 版本 `1.3.43+12343`。按现有 Flutter 分包规则，arm64 的 versionCode 会是 14343。未发布的分身通知页不在这一版里。这一版还没有在打包机上编译，也没有上传，也没有改 `update_manifest`。HyperOS 4.0 没有在这台云端机器上复现。云端没有 Android SDK，不能把 Kotlin 说成已经编译通过。

## [1.3.41] - 2026-11-19

### 修复：分身详情新建账号的归属，以及悬浮密码本的重复刷新

- 从第二份及以后的分身详情点「管理此分身账号」，新建会记下这一份的实例 id。以前传入的是包名，编辑器把它收成该应用的第一份。已保存的账号不改写。第一份详情、主密码本和悬浮窗「去密码本添加」仍按原来的入口记。
- 密码本内容没有变化时，悬浮列表不再因为同一次保存的两次通知整页重建。内容有变化时才重建，并尽量停在原来的滚动位置。
- 详情里的复制和一键填入在点击时按 id 读当前缓存。记录已删除就提示不存在，不再使用打开详情时记下的旧账号或旧密码。1 秒内重建过多被限流时，约 1 秒后补一次界面刷新；在这之前点击仍然读当前缓存。
- 悬浮列表仍按应用分段并显示全部账号。搜索仍不匹配密码，也不记录搜索词。

### 其他

- 版本 `1.3.41+12341`。按现有 Flutter 分包规则，arm64 的 versionCode 会是 14341。这一版还没有在打包机上编译，也没有上传，也没有改 `update_manifest`。HyperOS 没有真机验收。云端没有 Android SDK，不能把 Kotlin 说成已经编译通过。

## [1.3.40] - 2026-11-19

### 悬浮密码本按应用分段，主应用可按应用名搜索

- 悬浮列表仍列出全部可见账号，每条只出现一次。按包名分段，标题不可点击，也不筛选。当前前台应用的那一段可以排在最前，其他应用的账号还在。段内先是当前分身，再按备注名和 id。
- 应用名还没解析到时，标题先显示包名。解析到名称后只改这行标题的文字，不重排，也不为此再重建面板。`NameNotFoundException` 和其他读失败都显示「包名 · 应用信息不可用」，不显示「未安装」。包可见性不足和真的未安装在这里无法分开。
- 空的分身 id、已经删除的分身、以及读不到名称的包，只要密码本原来读得到，就继续留在对应包名下。
- 主应用密码本仍按分身分组。搜索在备注名、账号、包名、备注、分身 id 之外，增加应用显示名和这条账号所属分身的自定义名。不搜索密码。搜索词不写入设置、备份或日志。晚到的应用名按当时的搜索词重新过滤，旧的一次结果不会盖住新的。
- 添加、编辑、复制和一键填入仍在原来的位置。悬浮窗继续不放输入框。密码本文件仍是 `vault_plain.json` 版本 2，这个功能不重写它。配置备份和 `.aebak` 不变。
- 设计见 `docs/superpowers/specs/2026-11-19-vault-app-groups-design.md`。

### 其他

- 版本 `1.3.40+12340`。按现有 Flutter 分包规则，arm64 的 versionCode 会是 14340。这一版还没有在打包机上编译，也没有上传，也没有改 `update_manifest`。HyperOS 上的悬浮窗和输入法没有真机验收。云端没有 Android SDK，不能把 Kotlin 说成已经编译通过。第一次提交里的应用名读取在 `try/catch` 中对 `val` 重复赋值，打包机 `compileReleaseKotlin` 失败；已改成每个分支返回完整结果。云端仍不能编译 Kotlin。

## [1.3.39] - 2026-11-19

### 机型适配检查改为能力状态

- 设置和工具箱仍进入原来的「机型适配检查」。页头是品牌和 Android 版本。下面三组：可检测权限、需手动确认、分身相机诊断。
- 状态分成已允许、未允许、未知、需手动确认、不适用、冲突。后四种不用绿色。打开设置成功不算已授权。
- 悬浮窗要系统设置和 AppOps 两边一致才算已允许，不一致标冲突。无障碍的启用列表和实时连接分成两行。通知有四行：Android 13 及以上的运行时权限、通知总开关、工具箱渠道、虚拟定位渠道。读失败标未知，不标成未允许。Android 8 没有后台限制接口，这一行是不适用。
- 自启动、后台弹出、厂商省电读不到，国产机标需手动确认。Pixel 和原生没有这些单独开关时标不适用，不标已允许。桌面快捷方式只有小米能读。三星标需手动确认。原生标不适用。
- 本机相机、麦克风只表示 Alter Ego 自己的权限。分身能不能扫码或录音固定为未知。诊断页不会自动打开相机；点「开始自检」时，原来的相机授权窗还在。
- 这一页的电池按钮只打开设置，不弹出「忽略电池优化」授权窗。设置里原来的「忽略电池优化」仍会弹。无障碍常驻、Shizuku / Root / adb、从系统设置返回时的自愈都保留。状态页自己的刷新不会重拉分身名单，也不会拉起悬浮窗。
- 悬浮窗跳转去掉三星电池页等无关页面。打不开时说明落到了应用详情或系统设置。
- 这一页不再把进程名、64 位、前台服务类型画成绿色状态。设计见 `docs/superpowers/specs/2026-11-19-permission-status-design.md`。

### 其他

- 版本 `1.3.39+12339`。按现有 Flutter 分包规则，arm64 的 versionCode 会是 14339。这一版还没有在打包机上编译，也没有上传，也没有改 `update_manifest`。Android 8–16 各品牌没有逐台真机记录。云端这次没有 Android SDK，不能把 Kotlin 说成已经编译通过。

## [1.3.38] - 2026-11-19

### 修复：工作资料名单不再清掉虚拟分身和默认

- **根因**：虚拟引擎不可用、工作资料状态是 ready 时，刷新把工作资料应用名单拿去删除同步。那份名单没有虚拟 userId，解析后都是 0。于是 userId 不是 0 的虚拟分身，以及工作资料里没有的 userId 0 分身，会连同 `launchKey` 和默认一起被删掉。点名打开不会因此改去另一份，但默认会悄悄消失。
- **现在**：这条路径只更新能对上的名称、版本和冻结状态，不删除缺席分身，也不改默认。引擎恢复后，完整的虚拟名单仍然可以删除确认已经不在的分身。不完整的虚拟名单仍不删除，和 1.3.37 一样。删掉后再用同一个编号新建，不继承原来的 `launchKey`。
- 取舍：只装在工作资料、没有虚拟引擎的应用，从工作资料卸载后，刷新不会再自动拿掉卡片，需要在应用里删除。
- 说明见 `docs/default-clone.md`。

### 其他

- 版本 `1.3.38+12338`。按现有 Flutter 分包规则，arm64 的 versionCode 会是 14338。这一版还没有在打包机上编译，也没有上传。真机尚未验证。

## [1.3.37] - 2026-11-17

### 修复：不完整的分身列表不再清掉默认

- **根因**：刷新时把引擎返回的名单当成完整结果。通道失败、引擎未就绪、或某个 user 列举抛错，都会变成空列表或缺了一截的列表。同步会把没出现的分身从界面删掉，`launchKey` 和默认一起没了。随后的覆盖恢复是新建对象，不会把原来的标记带回来。点名打开不会因此改去另一份，但有效的默认会被悄悄忘掉。
- **现在**：名单带 `complete`。只有引擎就绪、用户列表读全、且每个 user 都列举成功时，缺席的分身才删除。失败、未就绪、部分 user 失败，或没有这个标记的旧格式，都不删除已有分身和默认。权威的空列表仍然表示「确认一台都没装」，会删除。用户自己删除成功后，名单和默认一定会写掉；停模拟定位时界面已经卸下也不影响。删除失败则保持原样。删掉后再用同一个编号新建，不继承原来的 `launchKey` 和默认。
- 配置备份里的 `defaults` 如果不是数组，只跳过这一项并计入忽略，分身、收藏和设置仍可导入。没有这项、或为 null，和以前一样。坏条目不会按数字编号套到别的分身上。
- 说明见 `docs/default-clone.md`。

### 其他

- 版本 `1.3.37+12337`。按现有 Flutter 分包规则，arm64 的 versionCode 是 14337。打包机对上一提交 `83ab3fc` 的 release Kotlin 编译失败：`listReport` 里 `mapOf` 的 `if` 缺少 else。这一笔改成先建 map，有错误时再放入 `error`。契约不变：`complete`、`apps`，以及可选的 `error`；只有 `complete=true` 且没有 `error` 才删除缺席分身。打包机已对 `8323338` 打出 arm64 release，versionName 1.3.37，versionCode 14337，签名证书与 1.3.36 相同。APK SHA-256 `1d7e9b3959358c598087f68a3af8687589196c72a7ad36e3d98b0c3c510c16f2`（21705768 字节）。安装包里没有网盘 API key / token。这一版已经发布。`flutter analyze` 干净，153 个 Flutter 测试通过；公开通知 SDK 检查在 Android 36 上通过；五个 Java `main` 套件通过（含 CloneEnumPolicyTest）。这些套件入口是 `main()` 不是 JUnit，不能当成 JUnit 已通过。真机上的这次修复尚未验证。

## [1.3.36] - 2026-11-16

### 新增：每个应用可以记住默认分身

- **要自己指定。** 升级后不会把某一份自动当成默认，最近打开的也不会。在分身详情「默认启动」里打开「设为默认分身」。同一个应用有多份时，主屏卡片菜单有「按默认打开」。名字用现在的自定义名，改名后跟着变。
- **点名打开的不变。** 点某一张卡片、详情里的「打开」、桌面快捷方式、小组件和通知，仍然打开你点的那一份。旧的 userId 0 快捷方式也算点名了第一份，不会被默认分身抢走。
- **默认没了就再问。** 记下的那一份被删除、不可用，或者这个数字 id 已经是后来新建的另一份时，删掉这条偏好，剩下的分身不会被自动打开。选择器里不勾「记住为默认」，这次的选择就不会留下。
- 配置备份仍是版本 3，多了可选的 `defaults`（只有包名和标记，没有 userId）。旧备份没有这项。恢复时必须本机那份分身还带着同一个标记；只按编号对上的不会套过去。分身数据恢复：覆盖原来的那一份时默认还在；新建出来的编号不会把默认搬过去。定位路线和这个无关。
- 设计说明见 `docs/default-clone.md`。

### 其他

- 版本 `1.3.36+12336`。打包机已对 `807707f` 打出 arm64 release，versionName 1.3.36，versionCode 14336，签名证书与 1.3.35 相同。APK SHA-256 `b6c6afe3f3c426bc4a6275f0c1b9f00c1004e543ab971236707c3358001a11e8`（21705768 字节）。安装包里没有网盘 API key / token。此时尚未上传。`flutter analyze` 干净，147 个 Flutter 测试通过；公开通知 SDK 检查在 Android 36 上通过；四个 Java `main` 套件通过。这些套件入口是 `main()` 不是 JUnit，不能当成 JUnit 已通过。真机上的默认分身启动行为尚未验证。

## [1.3.35] - 2026-11-16

### 新增：分身登录隔离与通知隔离

- **设备标识按分身分开，默认关闭。** 升级后已有分身仍读本机 Android ID，不会被悄悄换成新号。在分身详情「登录隔离」里打开后，这个分身使用单独保存的 16 位标识，重启后还在。关掉再打开，还是同一个标识；只有点「更换标识」才换新的。打开、关闭或更换后需要重新打开该分身，里面的应用可能会要求重新登录。这不能绕过应用服务器自己的账号、设备和风控限制。
- 实际改的是分身里 settings 内容提供者的 `call` / `query`（`SystemProviderStub` 和 `ContentProviderStub`）。`AndroidIdProxy` 虽然注册了，但 `getWho()` 为空，运行时没有挂上，所以没有只改那个类。
- **通知不再互相取消。** 每个分身使用自己的 tag、id 和渠道 id。更新同一条通知仍然覆盖自己的那条；取消和全部取消只动这个分身投过的，不影响其他分身，也不影响 Alter Ego 自己的通知。状态栏会带上分身自定义名（没有自定义名时用「应用名 分身N」）。点击通知仍走原来的 PendingIntent。没有做统一通知收件箱。通知仍由宿主 UID 发出。
- `.aebak` 仍是版本 1，清单里多了可选的 `identity`。旧版应用可以恢复旧字段里的应用数据。没有这项的旧备份：覆盖后该分身改回本机真实标识，已经生成过的标识留着不删；新建则不写入。备份里开了隔离时，覆盖沿用原来的标识；本机还留着原分身、再恢复出一份时，新分身另给一个标识，避免两份相同。标识在数据恢复成功后才写；写入失败会保留原文件，并提示数据已经恢复。
- 设计说明见 `docs/login-notification-isolation.md`。字节码补丁见 `android/app/libs/BCORE_PATCH.txt` 与 `android/tools/PatchBlackBoxIsolation.java`。
- 改通知渠道和分组只用公开的 `Notification.Builder` 和 `NotificationChannel` 构造函数。`Notification` 上没有公开的 `setChannelId` / `setGroup`。

### 其他

- 版本 `1.3.35+12335`。打包机已打出 arm64 release，versionCode 14335，签名证书与 1.3.34 相同。APK SHA-256 `2fe1268042827a0d0648740648075340ec06010a8e906465c5445beccebdb284`（21640208 字节）。`flutter analyze` 干净，131 个 Flutter 测试通过；公开通知 SDK 检查在 Android 36 上通过；四个 Java `main` 套件通过。Gradle 能编译这些 Java 与单元测试源码，但套件入口是 `main()` 不是 JUnit，过滤后的测试任务报告 No tests found，不能当成 JUnit 已通过。真机上的登录隔离和通知隔离行为尚未验证。

## [1.3.34] - 2026-11-16

### 修复：分身数据备份覆盖残留与缓存泄漏

- **覆盖/恢复会留下旧文件**：1.3.33 恢复时，只有 CE 数据目录会先清空（保留 `lib`）。`data_de`、外置 `Android/data` 和 `obb` 仅在备份里带了对应目录时才清空。若备份没有这些树，已有分身或全新安装留下的文件会和恢复出的登录数据混在一起。现在这四棵目标树都会先创建并清空（CE 仍只保留顶层 `lib`）；备份没有该树时，目标会变成空目录。
- **备份缓存占空间**：打包写在 `cacheDir/backup/*.aebak`，保存或分享后不会删除；选文件恢复时还会再复制一份 `import_*.aebak`，同样不清理。反复备份几百 MB 的分身会占满存储。现在：保存到文件成功后删除打包缓存；恢复成功（含部分成功）后删除这次的 import 文件；开始新的打包或导入时，清掉缓存里其它 `.tmp`、`import_*.aebak` 以及超过 30 分钟的打包文件。刚分享出去的文件先不删，避免对方还在读 FileProvider URI。不会删除缓存目录以外的用户文件。
- 单测覆盖「即使备份没有该树也要清空目标」的决策、实际目录清空（保留 `lib`）、以及缓存清理/宽限期（`CloneDataPolicyTest`）。

### 其他

- 版本 `1.3.34+12334`（arm64 versionCode 14334）。

## [1.3.33] - 2026-11-15

### 新增：分身数据备份与恢复

- 设置 → 备份与迁移新增「备份分身数据」「恢复分身数据」。原来的 JSON 备份改名为「配置备份」，仍然只导出分身名单、备注、收藏位置和设置，不含登录状态、PIN 和密码本。
- 导出时可选择某个分身或全部分身，保存到文件或分享。备份是 `.aebak`（zip），内含清单、应用数据和（如能找到）安装包，换机后不必预先安装原应用。
- 备份文件包含登录状态，导出前会明确提醒妥善保存；不含密码本和 PIN，也不对备份文件强制加密。
- 打包前会停止正在运行的分身，保证文件一致。进度会显示在对话框里。数据可能有几百 MB，走独立的二进制文件通道，不再使用原来 2 MB 上限的 JSON 接口。
- 恢复时如果本机没有这个分身，会用备份里的 APK（或本机已安装的应用）创建，并套上原来的备注名。如果已经有了：单个分身询问「覆盖 / 新建一个分身」；全部分身备份询问「全部覆盖 / 全部新建 / 取消」。新建使用下一个空闲 userId；备注名冲突时才加「复制」后缀。
- 覆盖或恢复前会先停止该分身。恢复后刷新主屏列表。更高版本格式的备份会提示先升级应用。工作资料分身不在支持范围内，引擎未就绪时会明确提示「仅支持虚拟引擎分身」。
- 数据路径来自 BlackBox 的 `BEnvironment`：CE 为 `{应用数据目录}/blackbox/data/user/{userId}/{包名}`，另含 DE、外置 Android/data 与 obb，以及 `{…}/blackbox/data/app/{包名}/base.apk`。跳过可重建的 `code_cache` 和数据目录里的 `lib`（so 由安装包按本机 ABI 重建），会话相关的 `files`、`databases`、`shared_prefs`、`cache`、`app_webview` 都保留。
- 单测覆盖清单编解码、路径安全、跳过规则，以及覆盖/新建的 userId 与备注名决策（`CloneDataPolicyTest`、`clone_data_codec_test.dart`）。

### 其他

- 版本 `1.3.33+12333`（arm64 versionCode 14333）。

## [1.3.32] - 2026-11-10

### 修复：分身扫码黑屏 / 提示没有相机权限（有日志和 AOSP 源码证据）

- **现象**：REDMI K80（HyperOS 3.0，Android 16）上，分身扫码页一片黑，分身提示需要相机权限，但 Alter Ego 已有相机权限，宿主相机自检正常。
- **日志证据**（1.3.31 相机自检里的分身日志）：`getCameraCharacteristics` / `addListener` 都成功，只有 `connectDevice` 每 0.7 秒失败一次：`errorNotTrusted:459: Untrusted caller (calling PID 7421, UID 10316) trying to forward camera access to camera 0 for client com.parallelspace.parallel_space (PID -1, UID 10316)`。
- **AOSP 依据**（android16-release）：
  - `CameraManager.getClientAttribution()` 在 flag `dataDeliveryPermissionChecks` 关闭时发 `uid = USE_CALLING_UID(-1)`、`pid = USE_CALLING_PID(-1)`。
  - `CameraService::connectDeviceImpl` 在该 flag 关闭时先把 `pid` 置成 `USE_CALLING_PID`（所以报错里是 PID -1），再调 `resolveAttributionSource`。
  - `AttributionAndPermissionUtils::resolveClientUid`：`clientUid == USE_CALLING_UID` 才用调用方 uid；否则只有 `isTrustedCallingUid`（系统 / cameraserver）可以，flag 打开时才额外接受 `clientUid == callingUid`。不通过就 `errorNotTrusted(..., isPid=false)`。
- **根因**：1.3.28–1.3.31 的 `media.camera` 代理（`ClonePermissionFix.fixAttributionState`）把 `AttributionSourceState.uid` 从 `-1` 改成宿主 uid 10316，并把 `pid` 从 `-1` 补成 `myPid`。普通应用传显式 uid 被当作「转发相机给别人」。不是没权限，是我们自己把身份填成了不被信任的格式。
- **修改**：
  - 新增 `CameraAttributionPolicy`：发给 cameraserver 的顶层 uid/pid 一律交回 `USE_CALLING_UID/PID`（-1），由相机服务按 Binder 调用方（就是宿主进程）解析；包名仍改成宿主。这是框架自己发的值，API 31–36 都接受。
  - `AttributionSourceState` 先用 Parcel 复制一份再改，避免 flag 打开时原地改坏 Context 自己的 AttributionSource。
  - next 链里的条目不改成 -1，只把分身包名 / 虚拟 uid 换成宿主。
  - 旧版（API ≤ 35）`connect*` 的 int `clientUid` 如果等于分身虚拟 uid，也交回 `-1`。
  - Camera1 / NDK 在 native 里（`android_hardware_Camera.cpp`）本来就把 uid/pid 设为 `USE_CALLING_*`，不经 Java 代理，不受这个 bug 影响。
- **诊断**：分身相机日志的 `connect*` 调用新增一行 `attr ... before=[...] sent=[...]`，记录改写前后真正发出的包名、attributionTag、uid、pid、deviceId、token 和 next 链。
- 单测 `CameraAttributionPolicyTest`（不需要 Android SDK）覆盖上述规则；`CloneInsetPolicyTest` 仍通过。

### 其他

- 版本 `1.3.32+12332`（arm64 versionCode 14332）。

## [1.3.31] - 2026-11-06

### 修复（有代码和系统文档证据）

- **分身顶栏仍和状态栏图标同一行、点不到**。用户机是 REDMI K80，系统版本 `3.0.309.0.WOKCNXM`（截图）。该版本号对应官方固件包 `zorn-ota_full-OS3.0.309.0.WOKCNXM-user-16.0`，即 Android 16 / API 36。1.3.28、1.3.29、1.3.30 在这台机器上顶栏都没挪开。1.3.30 的做法对不上实际执行路径：
  1. `BTheme` 的 `windowOptOutEdgeToEdgeEnforcement` 只写在 ProxyActivity 的主题上。当前 `bcore-release.aar` 里 `AppInstrumentation.checkActivity` 会在客户 `onCreate` 之前调用 `ActivityCompat.fix`，并把客户 `ActivityInfo.theme` 套到窗口上。客户界面不读我们的 BTheme。Android 16 文档还写明：targetSdk 36 跑在 Android 16 上时，这个 opt-out 属性被禁用。
  2. AOSP `PhoneWindow.setDecorFitsSystemWindows` 在 `mEdgeToEdgeEnforced == true` 时直接 `return`。1.3.30 的 `WindowCompat.setDecorFitsSystemWindows(window, true)` 在已被强制 edge-to-edge 的窗口上不改布局。
  3. `beforeMainActivityOnCreate` / `afterMainActivityOnCreate` 在这份 AAR 里只有定义、没有调用点，1.3.30 挂在这两个回调上的逻辑不会跑。会跑的是 `BaseInstrumentationDelegate.callActivityOnCreate` / `callActivityOnResume`，而且是在客户 `onCreate` / `onResume` **之后**。
  4. 客户主题若带 `windowFullscreen`，`ActivityCompat.fix` 会先加上 `FLAG_FULLSCREEN`（值为 1024）。1.3.30 看到这个旗标就当沉浸式跳过。edge-to-edge 下状态栏图标仍然画着，所以扫码页的返回、标题、相册、「切换扫码工具」会和状态栏图标同一高度，点下去点到的是状态栏。
- **1.3.31 的做法**：读窗口上的 `mEdgeToEdgeEnforced`。为真（或 API ≥ 35 但读不到该字段）时，不再依赖 `decorFitsSystemWindows`。状态栏仍可见时，给 `android.R.id.content` 加上 `max(statusBars.top, displayCutout.top)` 的上边距；导航栏可见时加下边距；左右取系统栏和刘海的较大值。只有边距不是 0 才吃掉 systemBars / displayCutout，避免客户再加一遍；系统把 insets 报成 0 时不吞。状态栏和导航栏都不可见（游戏、视频真全屏）不加边距。`FLAG_FULLSCREEN` 不再单独当成全屏。未强制 edge-to-edge 的旧系统仍走原来的 `decorFitsSystemWindows=true`，避免双边距。
- 决策在 `CloneInsetPolicy` / `CameraOpDecision`，由 `CloneInsetPolicyTest` 覆盖（不需要 Android SDK）。

### 相机（这次不把黑屏当成已经修好）

- 1.3.28–1.3.30 的扫码预览黑屏在这台 K80 上仍然存在。仓库里没有该机的 `camera_diag.log`，不能证明是 native 绕过、AppOps、还是预览 Surface。因此 **没有再改** `media.camera` 的参数改写。
- 已核对打包进去的 `bcore-release.aar`：`HookManager.init` 没有 `ICameraService` 代理；`jni/arm64-v8a/libblackbox.so` 里没有 camera 字符串。`android.hardware.Camera` 和 NDK 相机在 native 里连 `media.camera`，不经过 Java `ServiceManager` 缓存。这是虚拟引擎的架构限制，不是本版本能用单测证明修好的。
- 1.3.30 的 `CameraOpHook` 对名字含 CAMERA 的 `noteOp*` **无条件返回 MODE_ALLOWED**。宿主被系统拒绝时这是假授权。Bcore 自己的 `noteOperation` / `noteProxyOperation` 也对所有 op 直接返回 0。1.3.31 只有 `BlackBoxCore.getContext().checkSelfPermission(CAMERA)` 确认为已允许才短路；拒绝或读不到结果时改写身份后走系统，不再落回那个无条件允许。
- 1.3.30 在分身第一次 `onResume` 里 `openCamera` 最多等 3 秒，可能和扫码抢相机。1.3.28/29 没有这段也黑屏，所以这不是黑屏根因。1.3.31 只把相机 id、`opPackageName`、`sdk`、`targetSdk` 写入 `files/camera_diag.log`，不再打开相机。

### 还需要的日志（没有这些就不能判断黑屏）

在 1.3.31 上：设置 → 相机自检 → 清空日志 → 打开出问题的分身，进首页再进扫码页 → 回来刷新并复制。需要能看到 `win@created` / `win@resume`（里面有 `e2e=`、`manual=`、`target=`）、`win@insets`（`statusVisible=`、`pad=`）以及 `-> connect`。没有 `win@` 说明窗口回调没跑到；没有 `connect` 说明这次扫码没走 Java `media.camera` 代理。

### 其他

- 版本 `1.3.31+12331`（arm64 versionCode 14331）。安装包由现有打包机编译上传，本次变更不包含发布包。

## [1.3.30] - 2026-11-06

### 修复

- **分身顶栏与状态栏重叠、顶部按钮点不到**：Alter Ego `targetSdk` 已是 36，Android 15+ 对 targetSdk≥35 的进程默认强制 edge-to-edge。分身跑在同一进程身份下，内容被画到状态栏下面，顶栏按钮（含部分 App 的「切换扫码工具」）落在系统栏区域无法点击。现在对非全屏 / 非沉浸式分身 Activity 强制 `decorFitsSystemWindows=true`，清掉半透明状态栏与 `LAYOUT_FULLSCREEN`；并覆盖 Bcore 的 `BTheme`（含 API 35+ 的 `windowOptOutEdgeToEdgeEnforcement`）。游戏 / 视频等已自己全屏或 IMMERSIVE 的不改。
- **分身扫码仍黑屏**：Bcore 的 AppOps `noteOp*` 原先只对麦克风类 op 直接放行，`CAMERA` 仍带着分身身份走系统，部分机型（尤其 HyperOS）会在 connect 之后把预览掐黑。现在 `noteOp` / `noteOpNoThrow` / `noteOperation` / `noteProxyOperation` 对 CAMERA 一律 `MODE_ALLOWED`，并把参数里的包名 / uid / AttributionSource 改回宿主；`media.camera` 代理对「像包名」的字符串与 AttributionSource（含嵌套 next）改写更彻底；resume 时若代理被冲掉会重装。

### 新增

- 分身进程第一次回到前台时，自动做一次轻量 Camera2 开/关探测，结果写入 `files/camera_diag.log`（设置 → 相机自检可读）。

### 其他

- 版本 `1.3.30+12330`（arm64 versionCode 14330）。

## [1.3.29] - 2026-11-04

### 修复

- **分身扫码仍黑屏（权限提示已消失）**：相机代理不再改写 `AttributionSourceState.pid`（交给 cameraserver 按调用方解析）；`connect*` 被拒时自动用原始参数重试一次。
- Camera1（`android.hardware.Camera.open`，很多扫码 SDK 在用）在 native 里直连 cameraserver、不经 Java 代理，包名取自 `ActivityThread.currentOpPackageName()`：现在分身 Application 创建前后和每个界面恢复时都会检查，若不是宿主包名就重新修正 Context / AttributionSource。

### 新增

- **设置 → 相机自检**：在 Alter Ego 里用 Camera2 打开相机并等第一帧，判断本机相机与宿主权限是否正常；同时显示分身进程的相机诊断日志（代理是否装上、每次 connect 的参数和结果、opPackageName），可一键复制发给开发者。logcat 标签 `ACam`。

### 其他

- 版本 `1.3.29+12329`（arm64 versionCode 14329）。

## [1.3.28] - 2026-11-03

### 修复

- **分身扫码提示「需要相机权限」、预览全黑**：分身进程里 Bcore 把权限查询的 uid 换成虚拟 uid、包名换成分身包名；Android 14/15 的 `checkPermissionForDevice` / `IPermissionManager.checkPermission` 没被代理，系统拿虚拟身份去查 → 一律拒绝；而系统授权弹窗认的是宿主（已授权），所以也不弹。另外 Bcore 完全没代理 `media.camera`，`ICameraService.connectDevice` 带着分身包名 / 虚拟 uid 被 cameraserver 拒绝 → 黑屏。
- 现在相机、麦克风、定位、存储 / 照片视频音频、通讯录、日历、电话状态、蓝牙 / 附近设备、身体传感器、运动识别、通知等危险权限，在分身里都按 **宿主 Alter Ego 的授权状态** 返回；相机服务的所有调用把包名、uid、`AttributionSourceState` 改回宿主，预览正常出画面。
- 启动分身前，若分身需要而 Alter Ego 还没授权的权限，会先弹 **系统原生授权弹窗**（只需允许一次），然后再打开分身。

### 其他

- 版本 `1.3.28+12328`。

## [1.3.27] - 2026-10-30

### 功能

- **无障碍常驻模式**：授权一次 `WRITE_SECURE_SETTINGS` 后，被系统关掉会在 App 启动 / 开机 / 启动工具箱时自动重新打开。授权优先级：**Shizuku（免电脑）> Root > 电脑 adb**。Shizuku **不内嵌**（独立特权进程）；未安装时一键打开官方下载页，装好并用无线调试启动后再一键授权。
- 工具箱页新增「无障碍常驻」区块，可复制 adb 命令、查看常驻状态。

### 修复

- 无障碍服务配置：标记 `isAccessibilityTool`、收窄事件类型、加长 notificationTimeout，降低被系统判定为异常服务而关闭的概率；服务回调防异常、任务移除时尝试自救。
- 开机 / 覆盖安装后尝试自动恢复无障碍（需已有常驻授权）。

### 其他

- 版本 `1.3.27+12327`。

## [1.3.26] - 2026-10-29

### 修复

- **启动图标多保留圆角紫圈**：系统自适应遮罩会裁掉外圈约 18%。现以选项 A 原图为唯一源图，**等比缩小到约 72%** 居中铺在白底 1024 画布上再生成 mipmap / 自适应前景（`#2C2B8C` 实色背景），让桌面遮罩后仍能多露出原图圆角紫框；**不做 flood-fill / 去白边 / 重绘**。
- 首页标题「平行空间」→ Alter Ego 的 prefs 迁移保留。

### 其他

- 版本 `1.3.26+12326`。

## [1.3.25] - 2026-10-29

### 修复

- **启动图标恢复选项 A 圆角紫圈**：1.3.24 对画布白角 flood-fill 破坏了圆角「圈」。现以用户附件为唯一源图，**仅等比缩放**写入 `flutter_launcher_icons`（保留白底画布与圆角紫框）；自适应背景取紫板内取样色，**不做 flood-fill / 去白边 / 重绘**。
- 首页标题「平行空间」→ Alter Ego 的 prefs 迁移保留。

### 其他

- 版本 `1.3.25+12325`。

## [1.3.24] - 2026-10-29

### 修复

- **首页大标题仍显示「平行空间」**：标题来自 `SettingsStore.spaceTitle` / SharedPreferences `s.title`。旧安装把默认名「平行空间」持久化了，仅改代码默认值不会覆盖。现启动时若标题为旧产品名「平行空间」（或 Parallel Space）则迁移为 **Alter Ego** 并写回 prefs；用户自定义标题（如「我的空间」）保留。备份恢复同样迁移。
- 审计：`lib/` 与 Kotlin 用户可见文案中已无「平行空间」产品名残留（README 中文别名除外）。
- **启动图标**：以用户指定附件为唯一源图，仅做等比缩放写入 mipmap / 自适应前景（满版、无 inset、不去白边、不重绘）；自适应背景取源图像素角点色。

### 其他

- 版本 `1.3.24+12324`。

## [1.3.23] - 2026-10-29

### 修复

- **启动图标与预览不一致**：1.3.22 用 PIL 去白边并重画紫色背景，上线图标变形。现改为**直接使用选项 A 原图像素**（仅缩放），自适应背景为原图白底 `#FFFFFF`，不再重绘/换色。
- 产品名仍为 **Alter Ego**。

### 其他

- 版本 `1.3.23+12323`。

## [1.3.22] - 2026-10-29

### 品牌

- **启动图标改为选项 A**：深蓝圆角底板 + 白/青双层方块与紫青叠影 glyph，更清晰表达「应用分身 / 双开」；按自适应图标流程更新各密度 mipmap 与 foreground/background。
- 产品名仍为 **Alter Ego**（`applicationId` 不变）。

### 其他

- 版本 `1.3.22+12322`。

## [1.3.21] - 2026-10-29

### 品牌

- **产品名改为 Alter Ego**：桌面图标名、MaterialApp title、关于页、欢迎/引导文案、工具箱与无障碍提示、机型权限路径、小组件说明等所有用户可见产品名均改为 Alter Ego；中文说明句式保留，仅产品名英文化（如「欢迎使用 Alter Ego」）。`applicationId` 仍为 `com.parallelspace.parallel_space`，类名与仓库名不变，覆盖安装与更新链路不变。README 保留中文别名「平行空间」。
- **新启动图标**：双层圆角方块（蓝实色应用窗 + 半透明毛玻璃镜像），表达「应用分身 / 双开」；自适应图标（前景透明 PNG + 浅冰蓝→淡紫渐变背景）+ 各密度 mipmap。

### 其他

- 版本 `1.3.21+12321`。

## [1.3.20] - 2026-10-29

### 机型适配（全品牌加深）

- **目标**：在已有小米 HyperOS、华为/荣耀（可装 Android 的鸿蒙）基础上，补齐 **OPPO / 一加 / realme、vivo / iQOO、三星 One UI、魅族 Flyme、Pixel / 原生** 的权限跳转与手动路径，让各品牌尽量「能装就能用」。
- **悬浮窗**：ColorOS / OxygenOS 增加 PermissionTop / PermissionManager / 一加关联启动入口；vivo 增加 iQOO 权限详情；三星优先系统悬浮窗页并兼容国行智能管理器；魅族增加后台相关页。
- **自启动 / 后台**：OPPO 补 oplus 启动列表、耗电异常、一加 ChainLaunch；vivo 补耗电行为引擎；三星补多版 BatteryActivity（含 sm_cn）；魅族补 SmartBG。
- **电池白名单**：`batteryOemIntents` 覆盖全品牌（小米 HiddenApps、ColorOS 耗电、vivo 白名单、三星电池、魅族耗电），失败再回退系统「忽略优化」。
- **后台弹出界面**：OPPO/vivo 跳转更准；各品牌手动路径写全。
- **无障碍**：OPPO/ColorOS、vivo、三星、魅族增加「已安装的服务」等高亮候选。
- **机型适配检查页**：顶部显示当前品牌的 `brandTip`；每项改为「去设置」按钮；跳转失败时展示手动路径；状态点说明更清晰。
- **不支持**：纯血鸿蒙 NEXT、iOS（与 1.3.19 说明一致）。

### 其他

- 版本 `1.3.20+12320`。

## [1.3.19] - 2026-10-28

### 机型适配（华为 / 荣耀 · 鸿蒙）

- **支持范围写清楚**：
  - ✅ 仍能安装 Android 应用的 **华为 HarmonyOS 2–4 / EMUI**、**荣耀 MagicOS**：可装本 APK，虚拟引擎与工具箱可用；请按机型适配页逐项授权。
  - ❌ **纯血鸿蒙 NEXT**（无 Android 兼容层）：不能安装或运行本 APK，也无法移植 NewBlackbox 虚拟引擎。本版本不会也无法提供 NEXT 安装包。
- **补强权限跳转**（相对小米 HyperOS 的缺口）：
  - 悬浮窗：增加单应用权限页（`SingleAppActivity`）等 HarmonyOS / MagicOS 候选。
  - 应用启动管理 / 自启动 / 后台活动：补齐华为与荣耀的启动管理、受保护应用、耗电页。
  - **后台弹出界面**：新增独立检查项与跳转（工具箱开分身、桌面快捷方式在华为上常被这项拦住）。
  - 电池：先试厂商耗电页，再回退系统「忽略电池优化」。
  - 无障碍：增加「已安装的服务」等高亮候选；灰开关仍引导「允许受限制的设置」。
- 机型适配页：识别到鸿蒙时显示说明横幅；疑似 NEXT 时用红色提示。

### 说明（BlackBox / 虚拟引擎）

- 引擎在进程内创建虚拟用户，一般不依赖 GMS；华为无谷歌服务不影响主路径。
- 部分华为机型对多用户 / 后台启动更严，「应用启动管理 → 手动管理」和「后台弹出界面」建议全部打开。

### 其他

- 版本 `1.3.19+12319`。

## [1.3.18] - 2026-10-28

### 体验

- **工具箱密码本改为「全部账号」两级界面**：
  - 一级：可滚动的备注名列表，展示**所有分身 / 应用**下保存的账号（不再只显示当前分身）。
  - 无备注时依次用账号、分身名、包名作标题；副标题显示所属分身（有自定义名则用自定义名），当前分身的条目排在最前并单独分组。
  - 二级：点备注进入详情，仍是账号/密码右侧复制 + 「一键填入」；返回回到完整列表。
  - 添加/编辑仍只在 App 内「密码本」；工具箱只读。
- **一键填入**：选中任意账号后，写入的是**当前前台登录页**的输入框，不要求该账号所属包名与当前分身一致，方便跨分身复用同一组账号密码。

### 其他

- 版本 `1.3.18+12318`。

## [1.3.17] - 2026-10-28

### 修复

- **一键填入叠字（HyperOS / 小雅等）**：账号、密码被写成两份（如手机号 `136…0252` 连写两遍）。根因有三：
  1. `ACTION_SET_TEXT` 在部分 ROM / 输入框上会**追加**而不是替换；
  2. 写入后 `node.text` 未刷新，旧的 `textLanded` 又用 `endsWith` 宽松判断，把「已叠成两份」误判为成功，或误判失败后再 `PASTE` 又追加一次；
  3. 快速连点 / 面板重建可能触发两次填入，没有防抖。
- **对策**：每个字段先 `SET_TEXT ""` 清空（必要时全选再清），再 `SET_TEXT` 完整值一次；只有失败才「全选 + 粘贴一次」；校验改为**精确相等**（密码框除外）；同一节点一次填入只写一次；工具箱与无障碍层均 1 秒防抖。诊断日志记录字段 hint、写入前后长度、所用方法。

### 体验

- **添加分身页支持多开**：已有分身的应用不再灰掉。虚拟引擎下显示「已有 N 个分身」，点按后确认「再开一个分身？」，效果与主页「再分身一个」相同（新虚拟用户，默认名「原名 分身N」）。工作资料模式仍限制每应用一份。

### 其他

- 版本 `1.3.17+12317`。

## [1.3.16] - 2026-10-28

### 新功能

- **同一应用多开**：分身卡片菜单和详情页新增「再分身一个」。每个分身都在独立的虚拟用户里运行，账号、聊天记录、缓存互不影响，数量不再限制为一个。
- **分身改名**：卡片菜单「改名」或详情页「改名」，可给每个分身起名（如「工作微信」「小号」）。名称会同步到：
  - 桌面快捷方式（已固定的图标会自动更新名称）；
  - 系统最近任务（后台任务）卡片——原来的「[B0]微信」改为显示分身名；
  - 工具箱「当前分身」与密码本关联。
  - 未改名时，第一个分身显示应用名，其余显示「应用名 分身2」「分身3」…
- **无障碍智能跳转**：一键填入需要开启无障碍。未开启时，工具箱、密码本页都会显示状态（绿点已开 / 橙点未开），点「去开启」：
  - Android 11+ 直接打开「平行空间」的无障碍开关页；
  - 打不开时按品牌尝试小米/HyperOS、华为、荣耀、OPPO/一加/realme、vivo/iQOO、三星、魅族、Pixel 的对应页面，最后回到无障碍列表并高亮本应用；
  - Android 13+（含 HyperOS）非商店安装的应用，开关会是灰色。检测到后先说明步骤，再带你到应用详情页点「⋮ → 允许受限制的设置」。
  - 悬浮工具箱里点「填入」只能复制时，会提示并在密码本页给出「开启无障碍（一键填入）」按钮。

### 兼容

- 旧分身原样保留（视为每个应用的第一个分身），数据不迁移、不丢失。
- 删除某个分身只清除该分身自己的数据，同应用的其他分身不受影响。
- 密码本条目按分身区分；旧条目归属该应用的第一个分身。

### 其他

- 版本 `1.3.16+12316`。

## [1.3.15] - 2026-10-28

### 修复

- **工具箱整块面板点不动（含「返回」）的真正根因：重建死循环**。诊断日志里 `layoutExpanded reason=rebuild_vault_async` 每约 8ms 刷一次。`buildVault()` 里会调用 `refreshVaultAsync()`，而后者在密码本页展开时又会触发 `rebuild()`，于是无限循环；按钮在手指按下到抬起之间就被换掉，点击永远落不到。
- **对策**：建面板时不再触发刷新；只有数据真的变了才重建，且防抖 ≥300ms；手指按住期间推迟重建到抬起；每秒重建超过 5 次直接跳过并记 `rebuild storm`。FileObserver 只监听 `vault_plain.json` 的 `CLOSE_WRITE` / `MOVED_TO`。
- **窗口**：展开改为全屏窗口 + 透明遮罩（点面板外收起），不再用 `NOT_TOUCH_MODAL` / `WATCH_OUTSIDE`；展开/收起会重挂窗口。

### 体验

- 诊断日志页新增「复制最近 50 行」（保留「复制全部」）；日志上限从 256KB 降到 96KB，超出自动裁剪。
- 根布局记录每次按下/抬起的坐标与命中控件，每次挂窗记录 flags。

### 其他

- 版本 `1.3.15+12315`。

## [1.3.14] - 2026-10-28

### 修复

- **工具箱按钮点了没反应（根因）**：诊断日志在 1.3.13 安装后只有 `collapse reason=outside_tap`，**没有**任何 `tap copy_*` / `tap fill`。气泡常停在右边缘（如 x=1320），展开后仍用 `WRAP_CONTENT` 且不改坐标，320dp 面板向右长出屏幕；用户点到的按钮其实在窗口外，系统抛 `ACTION_OUTSIDE`，面板立刻收起，`onClick` 从未触发。
- **对策**：展开时按面板实测宽高写入 `LayoutParams`，并把 x/y 夹到屏内（`clampOverlayPosition`）；收起还原气泡坐标。`outside_tap` 先核对屏幕坐标，坐标在面板内或未知则忽略；展开后 350ms 内忽略。拖动只绑在标题栏左侧窄把手。
- **BlackBox 广播 NPE**：宿主进程里 `IActivityManagerProxy$BroadcastIntent` 会让 `sendBroadcast` 空指针。密码本变更改为进程内 `CopyOnWriteArrayList` 监听 + 原有 `FileObserver`，去掉组件间 `sendBroadcast`。
- **复制**：主线程写入剪贴板；失败时用 `createPackageContext` 再试，并写诊断日志。
- **一键填入**：继续走无障碍进程内实例；跳过本包 `TYPE_SYSTEM` 悬浮窗，优先应用窗口。

### 体验

- 复制 / 一键填入：`ACTION_DOWN` 与 `onClick` 都写诊断日志，成功有 Toast 与震动。

### 其他

- 版本 `1.3.14+12314`。

## [1.3.13] - 2026-10-28

### 修复

- **检查更新显示「已是最新」但网上已有新版（双根因）**：
  1. Flutter `--split-per-abi` 给 arm64 的 versionCode 加了 2000（本机 1.3.11 → **14311**），清单仍写 12312，数值比较永远判成不更新。改为**优先按 versionName（1.3.x→12300+patch）比较**，并剥掉 ABI 偏移；上传脚本把 APK 真实 versionCode 写入清单。
  2. 国内访问 GitHub raw 常被 CDN 缓存成旧清单。改为多源拉取并带 `?t=` 防缓存：GitHub raw → jsDelivr → ghproxy → 网盘永久直链 `/f/...`，请求头加 `Cache-Control: no-cache`；全失败再走分享页 WebView。上传脚本每次发版回写 `kUpdateManifestDiskUrl`。
- **工具箱复制账号 / 复制密码 / 一键填入没反应**：只读面板里三颗横排按钮在 320dp 宽的悬浮窗里容易被裁切，点了像没点；剪贴板偶发在非主线程调用也无反馈。改为每行右侧独立复制图标（≥44dp），底部全宽「一键填入」；复制强制主线程 `setPrimaryClip`；每次点击写诊断日志并 Toast + 震动。
- **一键填入**：先收起面板，再优先遍历 `TYPE_APPLICATION` 窗口（避开悬浮窗 / 输入法），`SET_TEXT` 失败再粘贴。

### 体验

- 「已是最新」提示带上当前版本号，例如 `已是最新版本（当前 1.3.13）`。
- 工具箱账号卡片：`账号 xxx [复制]`、`密码 •••• [显示][复制]`，玻璃风格保留。

### 其他

- 版本 `1.3.13+12313`。

## [1.3.12] - 2026-10-28

### 修复

- **保存后看不到账号（根因）**：1.3.11 的 `ToolboxEditActivity` 跑在独立进程 `:toolbox_edit`。SharedPreferences 跨进程不可靠；即便写了 `vault_plain.json`，主进程悬浮窗缓存 / 广播时机也容易对不上，表现为「Toast 已保存，列表仍空」。
- **1.3.12 对策**：密码本唯一真相源定为 `filesDir/vault_plain.json`（原子写入）。加载时合并 SharedPreferences 备份、文件与旧版 `vault.enc`，同 id 以文件为准，并写回文件。变更后广播 `VAULT_CHANGED`，悬浮窗用广播 + `FileObserver` 刷新。

### 体验

- **密码本改回 App 内管理**：主页、设置、分身详情均可进入「密码本」；支持按分身分组、搜索、添加/编辑/删除、备注名/账号/密码/备注、密码可见切换、复制。不设生物识别门禁。
- **悬浮工具箱只读**：去掉添加/编辑/删除与 `ToolboxEditActivity`（及 `:toolbox_edit` 进程）。保留一键填入、复制账号/密码、显示/隐藏密码；空状态与按钮「去密码本添加」会打开 App 密码本并预填当前分身。
- 保留 1.3.11 的 tick 防抖、AppOps 交叉验证、崩溃日志、START_STICKY、看门狗、悬浮窗永久 `NOT_FOCUSABLE`。

### 其他

- 版本 `1.3.12+12312`。

## [1.3.11] - 2026-10-28

### 修复

- **输入密码时工具箱闪烁后消失（根因）**：诊断日志显示序列为 `ignore outside_tap reason=ime_or_edit` → `tick stop: enabled/overlay lost` → `overlay onDestroy`。**不是崩溃**，而是 `tick` 在 HyperOS（sdk 36）上读到 `enabled` 或 `Settings.canDrawOverlays` 瞬假后立刻 `stopSelf`。1.3.11：
  - 单次否定绝不停服；需连续 ≥3 次且跨度 ≥10 秒，且未打开编辑页/面板。
  - 悬浮窗权限用 Settings + `AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW` 交叉验证，两者都否才算真正丢失。
  - 每次否定写入诊断日志（`enabled=` / `settingsOverlay=` / `appOpsOverlay=`）。
  - 用户关闭开关：`SharedPreferences.commit()` + 显式 `ACTION_USER_STOP`，不再只靠 tick 轮询。

### 架构

- **悬浮窗永久 `FLAG_NOT_FOCUSABLE`**，不再承载任何 `EditText`（避免 IME/焦点切 flags）。
- **添加/编辑账号**改走独立 `ToolboxEditActivity`（`:toolbox_edit` 进程、毛玻璃底部卡片、密码可见切换）；保存后广播刷新悬浮窗列表；编辑页崩溃不会拖垮主进程悬浮窗服务。
- 密码本改为 `filesDir/vault_plain.json` 跨进程持久化（仍备份 SharedPreferences）。

### 其他

- 版本 `1.3.11+12311`。
- 保留 1.3.9/1.3.10 的崩溃日志、`reason=` 隐藏日志、START_STICKY、看门狗。

## [1.3.10] - 2026-10-27

### 修复

- **工具箱输入密码时闪烁后消失**：用户反馈在工具箱「添加/编辑账号」里敲密码时，悬浮窗会快速闪一下然后整颗小球没了（红米 K80 / HyperOS）。相对 1.3.9 的新线索是：崩溃发生在**工具箱自己的密码框**，不是分身应用的输入框。
- **根因（代码审计，防御性全修）**：
  1. `resolveAppInfoAsync` 等异步回调在 `expanded` 时无条件 `rebuild()`，编辑页 `removeAllViews()` 拆掉正在输入的 `EditText`，表现为闪烁；
  2. 打开系统键盘时，IME 区域会给悬浮窗发 `ACTION_OUTSIDE`；与焦点切换叠在一起时，偶发收起；
  3. `focusable(true)` / `applyVisibility` 里 `updateViewLayout` 一旦失败就 `removeView()`，HyperOS 在 IME 过渡期更容易踩中，直接把气泡摘掉。
- **1.3.10 对策**：
  - 进入编辑即「会话钉住」；输入框有焦点、IME 可见或 IME 守卫宽限期内，`tick` 绝不 `hideOverlay`，窗外触摸一律忽略；
  - 编辑页已挂着输入框时，跳过图标/列表等异步 `rebuild`（仅 `enter_edit` / `force_edit` 允许重建）；
  - 相同 window flags 不再重复 `updateViewLayout`；编辑中 `updateViewLayout` 失败只记日志、不拆窗；
  - `removeView` 前捕获草稿，看门狗重建编辑页时恢复已输入内容；
  - 每次主动隐藏写明 `reason=`（`tick_hide` / `outside_tap` / `ime_focus` / `apply_visibility_update_failed` 等），诊断日志可直接对照。

### 变更

- 版本 `1.3.10+12310`。

### 说明

- 保留 1.3.9 的崩溃日志、`START_STICKY`、看门狗与 `/proc` 分身识别。
- 若仍复现，请到「设置 → 工具箱诊断日志」复制全文反馈。

## [1.3.9] - 2026-10-27

### 修复

- **工具箱小球在分身里又消失**：HyperOS（红米 K80 等）上 `getRunningAppProcesses` 经常看不到虚拟引擎的 `:pN` 进程，旧逻辑会在约 20 秒后误判「分身已退出」并 `removeView`。1.3.9 增加 `/proc/<pid>/cmdline` 兜底识别同包 `:p*`，并在打开分身后 `STICKY_MS`（15 分钟）内即使进程列表为空也保持气泡；隐藏/停止阈值大幅放宽。
- **悬浮窗操作全面防御**：`addView` / `updateViewLayout` / `removeView` / `rebuild` / 展开收起动画全部 try/catch；动画带视图代数，避免旧 `withEndAction` 打到已拆除的窗口；半隐贴边只藏 1/3，不再看起来像消失。
- **无障碍填入更稳**：树遍历限深 48、限节点 250；节点 recycle 更保守；`SET_TEXT`/粘贴时的短 sleep 永不在主线程；主线程调用会转到后台执行，降低 ANR / 服务被杀概率。

### 新增

- **工具箱诊断日志**：崩溃与看门狗事件写入应用私有目录 `toolbox_crash.log`；设置 / 工具箱页可查看、复制、分享、清空，方便无 logcat 时定位。
- **未捕获异常自动拉回**：工具箱进程装了专用 UncaughtExceptionHandler，FATAL 落盘后用 AlarmManager 约 800ms 再启悬浮窗服务；配合 `START_STICKY` 双保险。

### 变更

- 版本 `1.3.9+12309`。

### 说明

- 仍需悬浮窗权限；一键填入仍建议开启无障碍，否则退回复制粘贴。
- 虚拟引擎、`blackreflection` / `black.**` keep、进程名补丁、直链更新均保留。

## [1.3.8] - 2026-10-27

### 修复

- **悬浮窗权限不跳转**：根因主要是从 Activity 启动时一律加了 `FLAG_ACTIVITY_NEW_TASK`，在 HyperOS 上常把设置页丢到后台，看起来像「没跳转」；再叠加对话框关掉后立刻 `startActivity`、以及厂商页 `resolveActivity` 在 Android 11+ 包可见性下的误判。1.3.8 改为 Activity 优先不加 NEW_TASK、失败再带旗标重试；不预检 resolveActivity；对话框关闭后延迟一帧再跳；失败时给出该品牌的手动路径。
- 同一套稳健跳转也用于无障碍、电池、自启动、快捷方式、通知。

### 新增

- **多品牌权限链**：小米 / Redmi / POCO（MIUI、HyperOS）、华为（EMUI、HarmonyOS）、荣耀 MagicOS、OPPO / 一加 / realme、vivo / iQOO、三星 One UI、魅族 Flyme、Pixel / 原生，覆盖 Android 8–16。`OemAdapter` 集中维护有序 Intent 表，末端必有标准页与应用详情。
- **机型适配检查**展示品牌、ROM 与版本；从权限页返回后自动刷新，悬浮窗授权后自动拉起工具箱。
- **一键填入增强**：收起悬浮窗后再填；识别密码框与账号框（含 学号 / 邮箱等）；`SET_TEXT` 失败则焦点 + 粘贴；搜索 WebView 节点并校验是否写入。
- **复制账号 / 复制密码**：悬浮窗与密码本均提供独立按钮，长按也可复制；填入失败或未开无障碍时自动复制并提示「长按输入框粘贴」，不自动清空剪贴板。
- **无障碍一次性引导**：说明用途与限制（游戏、银行、加固登录页可能填不进）。

### 变更

- **工具箱悬浮窗 UI**：48dp 圆角半透明气泡，空闲半隐贴边并变淡，拖动松手有回弹吸附；面板 20dp 圆角半透明描边卡片（不做 blur-behind），带平行空间图标、标题和当前分身；账号行含掩码密码、显示切换、一键填入与复制按钮；空状态与添加/编辑表单更接近 Material You。支持动态取色与深色模式。
- 版本 `1.3.8+12308`。

### 说明

- 一键填入对使用私有控件、WebView 加固、或禁止无障碍的应用可能无效，请用复制粘贴。
- 虚拟引擎、`blackreflection` / `black.**` keep、进程名补丁、直链更新均保留。

## [1.3.7] - 2026-10-27

### 修复

- **工具箱卡顿后消失**：根因有三处——① 编辑账号时悬浮窗抢焦点，分身进程重要性短暂降到 VISIBLE 以下，旧版 `tick` 每秒走 `else { removeView() }` 直接拆掉气泡；② 打开键盘时系统会给悬浮窗发 `ACTION_OUTSIDE`，旧版一律收起面板；③ 服务用 `START_NOT_STICKY`，被 HyperOS 杀掉后不会自启。
- **1.3.7 对策**：有分身进程就一直保留气泡；编辑中 / 输入框有焦点时忽略窗外触摸；`START_STICKY` + `onTaskRemoved` 再拉起；看门狗发现气泡被系统摘掉会重新 `addView`；`addView` / `updateViewLayout` 失败只记日志，下一拍恢复；JSON / 图标解析挪到后台线程，主线程更顺。

### 变更

- **添加账号界面**：包名不再手填。改为只读芯片——当前分身的图标 + 应用名，自动绑定，界面更干净。
- 键盘用 `SOFT_INPUT_ADJUST_PAN`，面板打开时可正常打字，点「收起」或取消才关闭。
- 版本 `1.3.7+12307`。

### 说明

- 密码本仍是方便优先（无生物识别门禁）。
- 虚拟引擎、`blackreflection` / `black.**` keep、进程名补丁、直链更新均保留。

## [1.3.6] - 2026-10-27

### 修复

- **工具箱不再糊屏**：去掉悬浮窗的 `FLAG_BLUR_BEHIND` / `blurBehindRadius` / dim。气泡与展开面板都是 `WRAP_CONTENT` 小窗；展开时 `FLAG_NOT_TOUCH_MODAL` + `FLAG_WATCH_OUTSIDE_TOUCH`，点窗外收起，触摸穿透到下层分身应用。面板只保留半透明背景的玻璃感。
- **覆盖安装失败**：早期 1.3.1/1.3.2 的 versionCode 是 12301/12302，1.3.3–1.3.5 误用了更小的 10303–10305，系统会当成降级而要求卸载。1.3.6 起改为 `12300 + 修订号`（本版 **12306**），高于所有已发版，可覆盖安装。签名仍用同一把 `~/.android/debug.keystore`。
- 应用内更新按 versionCode 数值比较：12306 会正确提示已装 10305 / 12302 的用户升级。

### 变更

- **密码本改为方便优先**：去掉生物识别 / 锁屏门禁、「无锁屏不能保存」、收起自动锁定、剪贴板 30 秒清空。条目保存在本机 SharedPreferences 明文 JSON；若还能解开旧的 `vault.enc` 会自动迁移。一点即可填入；无障碍未开时复制到剪贴板（不自动清除）。
- 版本 `1.3.6+12306`。

### 说明

- 私密空间的 PIN / 生物识别未改。
- 虚拟引擎、`blackreflection` / `black.**` keep、进程名补丁、直链更新均保留。

## [1.3.5] - 2026-10-27

### 新增

- 应用内更新改为「直链优先」：清单从 GitHub raw 的固定地址读取（`update_manifest.txt`），APK 使用网盘永久直链入口 `https://link.liunianai.cn/f/{objectKey}`（服务端 302 现签 CDN，绕过 Link 盾）。
- 检查更新或下载失败时，可一键用浏览器打开分享页作为回退。

### 变更

- 版本 `1.3.5+10305`。
- 上传脚本在发版时把 APK 的 `publicUrl` 写入清单，并同步覆盖仓库内的 `update_manifest.txt`；App 与仓库均不包含网盘 API 密钥。
- 设置页「检查更新」在清单直连失败时弹出对话框，可选择浏览器打开。

### 说明

- 分享短链（如 `n8afhu`）仍可能被地区 / Link 盾拦截，因此不再作为 App 内主路径。
- 1.3.4 的工具箱、密码本、机型适配与开源署名均保留。

## [1.3.4] - 2026-10-27

### 新增

- 分身运行时的工具箱悬浮小窗：可拖动、可收起，毛玻璃和 Material You，文案为简体中文。工具列表来自 `ToolboxCatalog`，之后可以继续注册工具。
- 账号密码本：用 Android Keystore 的 AES-GCM 加密后只保存在本机，按分身 uid 或包名分组，可增删改查。打开前通过生物识别或设备锁验证。点「填入」时，无障碍服务把用户名和密码写入当前焦点或识别到的密码框；没开无障碍，或找不到输入框时，复制到剪贴板并在 30 秒后清除。
- 设置中的「工具箱」入口，可开关小窗，并引导悬浮窗权限和无障碍服务。各厂商的悬浮窗页面在 `OemAdapter` 里逐个 try，失败则回到应用详情和系统设置。
- 「机型适配检查」页：列出悬浮窗、无障碍、通知（Android 13+）、电池优化白名单、自启动与后台、桌面快捷方式（小米可读 AppOps 10017，vivo / OPPO 等提供权限页）、前台服务类型（Android 14+ 的 specialUse）、虚拟引擎进程名、64 位、Android 15/16 行为。能跳转的项都有一键入口。
- 无障碍服务若曾开启后又被系统关掉，会在通知里提醒一次（需要通知权限）。
- 设置页底部署名：本项目开源，作者流年似水，可点开 `https://github.com/Liunian520/parallel_space`。
- 仓库根目录增加 MIT `LICENSE`，版权人流年似水。

### 变更

- 版本 `1.3.4+10304`。
- 悬浮窗由前台服务承载，`foregroundServiceType="specialUse"`，并声明用途说明，避免 Android 14 及以上启动失败。
- 小米 HyperOS / MIUI、华为 HarmonyOS / EMUI、荣耀 MagicOS、OPPO ColorOS、vivo OriginOS、三星 One UI、Pixel 的跳转都集中在 `OemAdapter`。`tryStart` 不再因为 `resolveActivity` 为空就放弃，包可见性拦截时仍会直接 `startActivity`，异常再试下一个页面。

### 未改动

- 进程名补丁、`blackreflection` / `black.**` / `me.weishu` 的 ProGuard keep、DaemonService 的 specialUse 都还在。
- 没有加入指纹伪装、计算器伪装或隐藏最近任务，也没有加入网盘 API 密钥。

## [1.3.3]

### 修复

- 引擎已就绪时，设置不再把「工作资料 / 尚未创建」放在分身空间第一项。系统里如果还留着早期工作资料，提供「删除残留工作资料」。
- 虚拟引擎可用时可以固定桌面快捷方式，不再要求工作资料。点击快捷方式走 `VirtualEngine.launch`。HyperOS 的权限页增加一条不带 action 的权限编辑器。
- 分身图标默认走个人空间的原图标。没有工作资料时不再停在彩色首字占位。

### 说明

1.3.1 的进程名补丁、1.3.2 的 `blackreflection` / `black.**` keep、错误页和 DaemonService specialUse 都保留。发布包 `classes.dex` 仍包含全部 21 个 `blackreflection` 类和 964 个 `black.**`。

## [1.3.2]

### 修复

1.3.1 在 Redmi K80 上首页变成「虚拟分身引擎未就绪」，错误是 `NoClassDefFoundError: top.niunaijun.blackbox.BlackBoxCore`。

- `black-reflection.jar` 的 21 个类没有 consumer ProGuard，R8 把它们收掉了。
- AAR 里约 964 个 `black.**` 镜像接口也被收成空接口并改名，`@BClassName` 丢失，`BlackReflection.create` 失败。

`proguard-rules.pro` 增加 keep：`top.niunaijun.blackreflection.**`、`black.**`、`me.weishu.reflection.**`，以及 AAR 里的 `a.a` / `b.a` / `b.b` / `c.a` / `d.a`，并保留运行时注解。没有关掉 R8。`VirtualEngine` 的错误文本带上 cause 链。

## [1.3.1]

### 修复

Redmi K80（HyperOS / Android 15）安装 1.3.0 后，首页停在「正在准备虚拟分身」。

`BlackBoxCore.getProcessName` 只查 `ActivityManager.getRunningAppProcesses()`。在 `Application.attachBaseContext` 阶段，HyperOS 经常返回 null，于是抛出 `RuntimeException("processName = null")`，引擎一直 `ready = false`。

- 只改 Bcore 的 `getProcessName`，改为调用 `ProcessNameCompat.get`。优先 `Application.getProcessName()`（API 28+），其次 `/proc/self/cmdline`，最后才是 ActivityManager。补丁脚本：`android/tools/PatchBlackBoxProcessName.java`。说明：`android/app/libs/BCORE_PATCH.txt`。
- `VirtualEngine.retry`：首页「重新初始化」会再试一次。引擎没起来时，首页显示具体错误。
- 给 DaemonService 补上 specialUse 子类型，避免 Android 14+ 杀掉 `:black`。

工作资料仍然只是回退。没有加入指纹伪装、计算器伪装或隐藏最近任务。
