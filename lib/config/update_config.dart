/// 应用内更新配置。
///
/// 主通道：流年 App 更新服务 `GET https://app.liunianai.cn/api/v1/app/bootstrap`
/// 一次拉取远程配置、公告通知、维护状态与版本更新元数据（SHA-256 校验后再安装）。
///
/// 历史清单多源拉取（主接口不可达时的只读回退）：
/// 1. GitHub raw（带 `?t=` 防缓存）
/// 2. jsDelivr CDN 镜像
/// 3. ghproxy 代理
/// 4. 网盘永久直链 `/f/...`
/// 5. 分享短链 WebView 过盾（最后兜底）
library;

/// 应用主包名（仅作测试或兜底回退，运行时优先读 PackageInfo）。
const String kAppPackageName = 'com.parallelspace.parallel_space';

/// 流年 App 更新服务公开基础地址。
const String kUpdateServiceBaseUrl = 'https://app.liunianai.cn';

/// 客户端启动引导与版本检查端点（公开客户端接口，禁止携带管理令牌）。
const String kUpdateBootstrapUrl = '$kUpdateServiceBaseUrl/api/v1/app/bootstrap';

/// 公告列表接口（公开客户端接口）。
const String kAppAnnouncementsUrl = '$kUpdateServiceBaseUrl/api/v1/app/announcements';

/// 运维活跃心跳接口（公开客户端接口）。
const String kAppTelemetryHeartbeatUrl = '$kUpdateServiceBaseUrl/api/v1/app/telemetry/heartbeat';

/// Link 统计云端代理上报接口（公开客户端接口，服务端自动代填 Site / Key）。
const String kAppAnalyticsEventsUrl = '$kUpdateServiceBaseUrl/api/v1/app/analytics/events';

/// 问题反馈与脱敏诊断日志提交接口（公开客户端接口）。
const String kAppDiagnosticUrl = '$kUpdateServiceBaseUrl/api/v1/app/diagnostic';

/// Link 盾配置、会话与票据核验端点（公开客户端接口）。
const String kAppGateConfigUrl = '$kUpdateServiceBaseUrl/api/v1/app/gate/config';
const String kAppGateSessionUrl = '$kUpdateServiceBaseUrl/api/v1/app/gate/session';
const String kAppGateVerifyUrl = '$kUpdateServiceBaseUrl/api/v1/app/gate/verify';

/// 官方服务端事件白名单（与 app.liunianai.cn 代理校验保持一致）。
const Set<String> kAllowedAnalyticsEvents = {
  'session_start',
  'login_success',
  'logout',
  'cloud_sync',
  'jwxt_capture_complete',
  'app_update_check',
  'app_open',
  'app_update_download',
  'app_update_install',
  'feature_use',
  'error_reported',
};

/// 默认发布通道。
const String kUpdateChannel = 'stable';

/// 应用官方下载页（浏览器下载兜底）。
const String kUpdateDownloadPageUrl = '$kUpdateServiceBaseUrl/apps/parallel-space';

/// 引导接口超时。
const Duration kUpdateBootstrapTimeout = Duration(seconds: 15);

/// 构造带通道参数的 bootstrap 请求 URI。
Uri buildBootstrapUri({String channel = kUpdateChannel}) =>
    Uri.parse(kUpdateBootstrapUrl).replace(queryParameters: {'channel': channel});

/// 更新清单（GitHub raw，跟随 main；上传脚本每次发版覆盖同名文件）。
const String kUpdateManifestUrl =
    'https://raw.githubusercontent.com/Liunian520/parallel_space/main/update_manifest.txt';

/// jsDelivr 对 GitHub 的镜像（国内通常比 raw 更稳）。
const String kUpdateManifestJsDelivrUrl =
    'https://cdn.jsdelivr.net/gh/Liunian520/parallel_space@main/update_manifest.txt';

/// ghproxy 反代 raw（国内备用）。
const String kUpdateManifestGhProxyUrl =
    'https://ghproxy.net/https://raw.githubusercontent.com/Liunian520/parallel_space/main/update_manifest.txt';

/// 网盘清单永久直链（每次发版由 upload_apk.py 回写为最新 manifestPublicUrl）。
/// 注意：上一版硬编码的地址在旧清单被删后会 404，属预期；其它源仍可用。
const String kUpdateManifestDiskUrl =
    'https://link.liunianai.cn/f/disk/hfv8r6cnydnxbxepzsvuwtdfzd/parallel_space_manifest.txt';

/// 清单 / 发版页的分享短链（可能过盾；检查失败或用户选择时用浏览器打开）。
const String kUpdateShareFallbackUrl = 'https://link.liunianai.cn/n8afhu';

/// HTTP 直连候选（不含 WebView）。顺序即优先级。
List<String> get kUpdateManifestHttpCandidates => [
      kUpdateManifestUrl,
      kUpdateManifestJsDelivrUrl,
      kUpdateManifestGhProxyUrl,
      kUpdateManifestDiskUrl,
    ];

/// 给清单 URL 加上毫秒时间戳，绕过中间缓存。
String cacheBustUrl(String url, {int? epochMs}) {
  final t = epochMs ?? DateTime.now().millisecondsSinceEpoch;
  return url.contains('?') ? '$url&t=$t' : '$url?t=$t';
}

/// 自动检查后台触发最小间隔（切回前台等场景防高频请求）。
const Duration kUpdateAutoCheckInterval = Duration(minutes: 15);

/// 冷启动自动检查最小防抖间隔（避免短时间内反复重启连续弹窗/刷接口）。
const Duration kUpdateColdStartMinInterval = Duration(seconds: 60);

/// 用户手动点击「稍后」后，针对同一版本号的自动弹窗静默时长（出现更新版本会立即打破）。
const Duration kUpdateSnoozeDuration = Duration(hours: 6);

/// Cloudflare 多通道并发下载默认线程数（1–6）。
const int kUpdateDefaultCfThreads = 4;

/// 下载超时（整包）。
const Duration kUpdateDownloadTimeout = Duration(minutes: 15);

/// Manifest 直连超时（单源）。
const Duration kUpdateManifestTimeout = Duration(seconds: 20);

/// WebView 过盾最长等待。
const Duration kUpdateManifestWebTimeout = Duration(seconds: 45);

/// 编码 versionCode。
///
/// 1.3.x 使用 `12300 + patch`（1.3.1→12301…1.3.7→12307），避开曾误用的 10303–10305 降号。
/// 其他主次版本仍用 major×10000 + minor×100 + patch。
int encodeVersionCode(int major, int minor, int patch) {
  if (major == 1 && minor == 3) return 12300 + patch;
  return major * 10000 + minor * 100 + patch;
}

/// 解析 versionName（如 1.3.0 / 2.0.0）为可比整数；失败返回 null。
int? versionCodeFromName(String name) {
  final m = RegExp(r'^(\d+)\.(\d+)\.(\d+)').firstMatch(name.trim());
  if (m == null) return null;
  return encodeVersionCode(int.parse(m[1]!), int.parse(m[2]!), int.parse(m[3]!));
}
