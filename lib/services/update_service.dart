import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';
import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;
import 'package:package_info_plus/package_info_plus.dart';
import 'package:path_provider/path_provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../config/app_version.dart';
import '../config/update_config.dart';
import 'native_bridge.dart';
import 'update_manifest.dart';

enum UpdateCheckResultKind { upToDate, available, skippedInsideWork, error }

enum UpdateDownloadPhase { idle, probing, downloading, verifying, ready, failed, cancelled }

class UpdateDownloadState {
  const UpdateDownloadState({
    this.phase = UpdateDownloadPhase.idle,
    this.versionCode = 0,
    this.versionName = '',
    this.downloadedBytes = 0,
    this.totalBytes = 0,
    this.progress = 0.0,
    this.speedBps = 0,
    this.activeThreads = 0,
    this.edgeIp = '',
    this.edgeColo = '',
    this.edgeRttMs = 0,
    this.resumedBytes = 0,
    this.filePath,
    this.error,
    this.stageText = '',
    this.silent = false,
  });

  const UpdateDownloadState.idle() : this();

  final UpdateDownloadPhase phase;
  final int versionCode;
  final String versionName;
  final int downloadedBytes;
  final int totalBytes;
  final double progress;
  final int speedBps;
  final int activeThreads;
  final String edgeIp;
  final String edgeColo;
  final int edgeRttMs;
  final int resumedBytes;
  final String? filePath;
  final String? error;
  final String stageText;
  final bool silent;

  bool get isBusy =>
      phase == UpdateDownloadPhase.probing ||
      phase == UpdateDownloadPhase.downloading ||
      phase == UpdateDownloadPhase.verifying;

  bool isActiveFor(int code) => isBusy && (versionCode == 0 || versionCode == code);

  bool isReadyFor(int code) =>
      phase == UpdateDownloadPhase.ready && versionCode == code && (filePath?.trim().isNotEmpty ?? false);

  String get speedLabel {
    if (speedBps <= 0) return '';
    if (speedBps >= 1024 * 1024) return '${(speedBps / (1024 * 1024)).toStringAsFixed(1)} MB/s';
    if (speedBps >= 1024) return '${(speedBps / 1024).toStringAsFixed(0)} KB/s';
    return '$speedBps B/s';
  }

  String get edgeLabel {
    if (edgeColo.isNotEmpty && edgeRttMs > 0) return 'CF-$edgeColo · ${edgeRttMs}ms';
    if (edgeColo.isNotEmpty) return 'CF-$edgeColo';
    if (edgeIp.isNotEmpty && edgeRttMs > 0) return '$edgeIp · ${edgeRttMs}ms';
    if (edgeIp.isNotEmpty) return edgeIp;
    return '';
  }

  UpdateDownloadState copyWith({
    UpdateDownloadPhase? phase,
    int? versionCode,
    String? versionName,
    int? downloadedBytes,
    int? totalBytes,
    double? progress,
    int? speedBps,
    int? activeThreads,
    String? edgeIp,
    String? edgeColo,
    int? edgeRttMs,
    int? resumedBytes,
    String? filePath,
    String? error,
    String? stageText,
    bool? silent,
  }) =>
      UpdateDownloadState(
        phase: phase ?? this.phase,
        versionCode: versionCode ?? this.versionCode,
        versionName: versionName ?? this.versionName,
        downloadedBytes: downloadedBytes ?? this.downloadedBytes,
        totalBytes: totalBytes ?? this.totalBytes,
        progress: progress ?? this.progress,
        speedBps: speedBps ?? this.speedBps,
        activeThreads: activeThreads ?? this.activeThreads,
        edgeIp: edgeIp ?? this.edgeIp,
        edgeColo: edgeColo ?? this.edgeColo,
        edgeRttMs: edgeRttMs ?? this.edgeRttMs,
        resumedBytes: resumedBytes ?? this.resumedBytes,
        filePath: filePath ?? this.filePath,
        error: error ?? this.error,
        stageText: stageText ?? this.stageText,
        silent: silent ?? this.silent,
      );

  static UpdateDownloadState fromNativeMap(Map? m, {String fallbackVersionName = ''}) {
    if (m == null || m.isEmpty) return const UpdateDownloadState.idle();
    final stateStr = (m['state']?.toString() ?? 'idle').trim();
    final phase = switch (stateStr) {
      'probing' => UpdateDownloadPhase.probing,
      'downloading' => UpdateDownloadPhase.downloading,
      'verifying' => UpdateDownloadPhase.verifying,
      'ready' => UpdateDownloadPhase.ready,
      'failed' => UpdateDownloadPhase.failed,
      'cancelled' => UpdateDownloadPhase.cancelled,
      _ => UpdateDownloadPhase.idle,
    };
    final vNameRaw = (m['versionName']?.toString() ?? '').trim();
    final pRaw = (m['progress'] as num?)?.toDouble() ?? 0.0;
    return UpdateDownloadState(
      phase: phase,
      versionCode: (m['versionCode'] as num?)?.toInt() ?? 0,
      versionName: vNameRaw.isNotEmpty ? vNameRaw : fallbackVersionName,
      downloadedBytes: (m['downloadedBytes'] as num?)?.toInt() ?? 0,
      totalBytes: (m['totalBytes'] as num?)?.toInt() ?? 0,
      progress: pRaw.isFinite ? pRaw.clamp(0.0, 1.0) : 0.0,
      speedBps: (m['speedBps'] as num?)?.toInt() ?? 0,
      activeThreads: (m['activeThreads'] as num?)?.toInt() ?? 0,
      edgeIp: (m['edgeIp']?.toString() ?? '').trim(),
      edgeColo: (m['edgeColo']?.toString() ?? '').trim(),
      edgeRttMs: (m['edgeRttMs'] as num?)?.toInt() ?? 0,
      resumedBytes: (m['resumedBytes'] as num?)?.toInt() ?? 0,
      filePath: (m['filePath'] is String && (m['filePath'] as String).trim().isNotEmpty)
          ? (m['filePath'] as String).trim()
          : null,
      error: (m['error'] is String && (m['error'] as String).trim().isNotEmpty)
          ? (m['error'] as String).trim()
          : null,
      stageText: (m['stageText']?.toString() ?? '').trim(),
      silent: m['silent'] == true,
    );
  }
}

class UpdateCheckResult {
  const UpdateCheckResult(
    this.kind, {
    this.manifest,
    this.message,
    this.currentCode,
    this.currentName,
    this.sourceUrl,
    this.maintenance = const AppMaintenance(),
    this.announcements = const [],
    this.forceUpdate = false,
    this.fromBootstrap = false,
  });

  final UpdateCheckResultKind kind;
  final UpdateManifest? manifest;
  final String? message;
  final int? currentCode;
  final String? currentName;

  /// 本次成功拉到更新元数据的源 URL。
  final String? sourceUrl;
  final AppMaintenance maintenance;
  final List<AppAnnouncement> announcements;
  final bool forceUpdate;
  final bool fromBootstrap;
}

typedef VersionInfoProvider = Future<({String packageName, int code, String name})> Function();

/// 应用内更新与启动引导服务：
/// 1. 优先请求流年 App 更新服务 `GET /api/v1/app/bootstrap`（远程配置 + 维护提示 + 公告 + 版本更新）；
/// 2. 主服务不可达时自动降级到历史多源清单回退；
/// 3. 支持脱离页面生命周期的原生前台后台下载、Cloudflare 节点优选并发加速、断点续传与已校验缓存复用。
class UpdateService extends ChangeNotifier {
  UpdateService(
    this._prefs, {
    this.httpClient,
    this.versionProvider,
    this.preferNativeDownload,
  }) {
    final dismissed = _prefs.getStringList(_kDismissedAnn) ?? const <String>[];
    _dismissedIds.addAll(dismissed.where((e) => e.isNotEmpty));
    final read = _prefs.getStringList(_kReadAnn) ?? const <String>[];
    _readIds.addAll(read.where((e) => e.isNotEmpty));
    final cachedRaw = _prefs.getString(_kCachedManifest);
    if (cachedRaw != null && cachedRaw.trim().isNotEmpty) {
      try {
        _availableManifest = UpdateManifest.tryParse(jsonDecode(cachedRaw));
      } catch (_) {
        _prefs.remove(_kCachedManifest);
      }
    }
  }

  final SharedPreferences _prefs;
  @visibleForTesting
  final http.Client? httpClient;
  @visibleForTesting
  final VersionInfoProvider? versionProvider;
  @visibleForTesting
  final bool? preferNativeDownload;

  void Function(String eventName, Map<String, Object?> props)? onTelemetryEvent;
  void Function(BootstrapPayload payload)? onBootstrapPayload;

  bool get _useNativeDownloader => preferNativeDownload ?? (NativeBridge.isAndroid && httpClient == null);

  static const _kAuto = 'upd.auto';
  static const _kLastCheck = 'upd.lastCheckMs';
  static const _kLastSource = 'upd.lastSourceUrl';
  static const _kDismissedAnn = 'upd.dismissedAnn';
  static const _kReadAnn = 'upd.readAnn';
  static const _kSilentWifi = 'upd.silentWifi';
  static const _kCfAuto = 'upd.cfAuto';
  static const _kCfCustom = 'upd.cfCustom';
  static const _kCfThreads = 'upd.cfThreads';
  static const _kSnoozedCode = 'upd.snoozedCode';
  static const _kSnoozedUntilMs = 'upd.snoozedUntilMs';
  static const _kCachedManifest = 'upd.cachedManifest';

  AppMaintenance _maintenance = const AppMaintenance();
  List<AppAnnouncement> _announcements = const [];
  final Set<String> _dismissedIds = {};
  final Set<String> _readIds = {};
  final Set<String> _shownDialogIds = {};
  bool _bootstrapLoaded = false;
  BootstrapFeatures _features = const BootstrapFeatures();
  LinkGateBootstrap _linkGate = const LinkGateBootstrap();
  LinkAnalyticsBootstrap _linkAnalytics = const LinkAnalyticsBootstrap();
  String? _feedbackUrl;
  String? _feedbackLabel;
  bool _gateFeedbackRequired = false;

  UpdateManifest? _availableManifest;
  UpdateDownloadState _downloadState = const UpdateDownloadState.idle();
  StreamSubscription<Map<String, dynamic>>? _nativeSub;
  bool _disposed = false;
  int _dartCancelToken = 0;

  AppMaintenance get maintenance => _maintenance;
  UpdateManifest? get availableManifest => _availableManifest;
  UpdateDownloadState get downloadState => _downloadState;
  bool get hasBootstrapData => _bootstrapLoaded;
  BootstrapFeatures get features => _features;
  LinkGateBootstrap get linkGate => _linkGate;
  LinkAnalyticsBootstrap get linkAnalytics => _linkAnalytics;
  String? get feedbackUrl => _feedbackUrl;
  String? get feedbackLabel => _feedbackLabel;
  bool get gateFeedbackRequired => _gateFeedbackRequired;

  List<AppAnnouncement> get allAnnouncements {
    final now = DateTime.now();
    return _announcements.where((a) => a.isActiveAt(now)).toList(growable: false);
  }

  int get unreadAnnouncementCount => allAnnouncements
      .where((a) => !_readIds.contains(a.id) && !_dismissedIds.contains(a.id))
      .length;

  List<AppAnnouncement> get activeAnnouncements =>
      allAnnouncements.where((a) => !_dismissedIds.contains(a.id)).toList(growable: false);

  List<AppAnnouncement> get bannerAnnouncements =>
      activeAnnouncements.where((a) => !a.isDialog).toList(growable: false);

  List<AppAnnouncement> pendingDialogAnnouncements() =>
      activeAnnouncements.where((a) => a.isDialog && !_shownDialogIds.contains(a.id)).toList(growable: false);

  void markDialogShown(String id) {
    _shownDialogIds.add(id);
  }

  void markAnnouncementRead(String id) {
    if (id.isEmpty) return;
    if (_readIds.add(id)) {
      final list = _readIds.toList(growable: false);
      final trimmed = list.length > 80 ? list.sublist(list.length - 80) : list;
      _prefs.setStringList(_kReadAnn, trimmed);
      if (!_disposed) notifyListeners();
    }
  }

  void markAllAnnouncementsRead() {
    var changed = false;
    for (final a in allAnnouncements) {
      if (_readIds.add(a.id)) changed = true;
    }
    if (changed) {
      final list = _readIds.toList(growable: false);
      final trimmed = list.length > 80 ? list.sublist(list.length - 80) : list;
      _prefs.setStringList(_kReadAnn, trimmed);
      if (!_disposed) notifyListeners();
    }
  }

  void dismissAnnouncement(String id) {
    if (id.isEmpty) return;
    final addedDismiss = _dismissedIds.add(id);
    final addedRead = _readIds.add(id);
    if (addedDismiss) {
      final list = _dismissedIds.toList(growable: false);
      final trimmed = list.length > 50 ? list.sublist(list.length - 50) : list;
      _prefs.setStringList(_kDismissedAnn, trimmed);
    }
    if (addedRead) {
      final list = _readIds.toList(growable: false);
      final trimmed = list.length > 80 ? list.sublist(list.length - 80) : list;
      _prefs.setStringList(_kReadAnn, trimmed);
    }
    if ((addedDismiss || addedRead) && !_disposed) {
      notifyListeners();
    }
  }

  bool get autoCheck => _prefs.getBool(_kAuto) ?? true;
  set autoCheck(bool v) {
    _prefs.setBool(_kAuto, v);
    if (!_disposed) notifyListeners();
  }

  bool get silentWifiDownload => _prefs.getBool(_kSilentWifi) ?? true;
  set silentWifiDownload(bool v) {
    _prefs.setBool(_kSilentWifi, v);
    if (!_disposed) notifyListeners();
  }

  bool get cfAutoOptimize => _prefs.getBool(_kCfAuto) ?? true;
  set cfAutoOptimize(bool v) {
    _prefs.setBool(_kCfAuto, v);
    if (!_disposed) notifyListeners();
  }

  String get cfCustomHost => (_prefs.getString(_kCfCustom) ?? '').trim();
  set cfCustomHost(String v) {
    _prefs.setString(_kCfCustom, v.trim());
    if (!_disposed) notifyListeners();
  }

  int get cfThreadCount => (_prefs.getInt(_kCfThreads) ?? kUpdateDefaultCfThreads).clamp(1, 6);
  set cfThreadCount(int v) {
    _prefs.setInt(_kCfThreads, v.clamp(1, 6));
    if (!_disposed) notifyListeners();
  }

  int get lastCheckMs => _prefs.getInt(_kLastCheck) ?? 0;

  /// 最近一次成功的更新元数据来源（调试用）。
  String? get lastSourceUrl => _prefs.getString(_kLastSource);

  bool shouldAutoCheck({bool coldStart = false, DateTime? now}) {
    if (!autoCheck) return false;
    if (lastCheckMs <= 0) return true;
    final nowMs = (now ?? DateTime.now()).millisecondsSinceEpoch;
    final elapsed = nowMs - lastCheckMs;
    if (elapsed < 0) return true;
    final threshold = coldStart ? kUpdateColdStartMinInterval.inMilliseconds : kUpdateAutoCheckInterval.inMilliseconds;
    return elapsed >= threshold;
  }

  bool get dueForAutoCheck => shouldAutoCheck(coldStart: false);

  /// 记录用户针对当前版本点击「稍后」，仅在 6 小时内避免重复自动弹窗（发现更新版本立即重置）。
  void snoozeAutoPrompt(int versionCode, {DateTime? now}) {
    if (versionCode <= 0) return;
    final until = (now ?? DateTime.now()).add(kUpdateSnoozeDuration).millisecondsSinceEpoch;
    _prefs.setInt(_kSnoozedCode, versionCode);
    _prefs.setInt(_kSnoozedUntilMs, until);
  }

  bool shouldAutoShowSheet(UpdateManifest m, {DateTime? now}) {
    if (m.isForced) return true;
    if (_downloadState.isReadyFor(m.versionCode)) return true;
    final snoozedCode = _prefs.getInt(_kSnoozedCode) ?? 0;
    if (snoozedCode != m.versionCode) return true;
    final untilMs = _prefs.getInt(_kSnoozedUntilMs) ?? 0;
    return (now ?? DateTime.now()).millisecondsSinceEpoch >= untilMs;
  }

  void attachNativeDownloadStream() {
    if (_nativeSub != null || _disposed || !_useNativeDownloader) return;
    _nativeSub = NativeBridge.updateDownloadProgress().listen(
      (ev) {
        if (_disposed || ev.isEmpty) return;
        _applyNativeSnapshot(ev);
      },
      onError: (_) {},
      cancelOnError: false,
    );
  }

  Future<void> syncNativeDownloadState({UpdateManifest? manifest}) async {
    final m = manifest ?? _availableManifest;
    if (m != null) {
      final cur = await currentVersion();
      if (!m.shouldOfferUpdate(currentCode: cur.code, currentName: cur.name)) {
        await _clearAvailableManifest();
      }
    }
    if (!_useNativeDownloader) return;
    final effective = manifest ?? _availableManifest;
    final map = await NativeBridge.getUpdateDownloadStatusOrNull(
      versionCode: effective?.versionCode,
      size: effective?.size,
      sha256: effective?.sha256,
    );
    if (map == null || _disposed) return;
    attachNativeDownloadStream();
    _applyNativeSnapshot(map, fallbackVersionName: effective?.versionName ?? '');
  }

  void _applyNativeSnapshot(Map<String, dynamic> map, {String fallbackVersionName = ''}) {
    if (map.isEmpty) return;
    final next = UpdateDownloadState.fromNativeMap(
      map,
      fallbackVersionName: fallbackVersionName.isNotEmpty
          ? fallbackVersionName
          : (_availableManifest?.versionName ?? ''),
    );
    _downloadState = next;
    if (!_disposed) notifyListeners();
  }

  Future<void> _saveAvailableManifest(UpdateManifest m) async {
    _availableManifest = m;
    await _prefs.setString(_kCachedManifest, jsonEncode(m.toJson()));
  }

  Future<void> _clearAvailableManifest() async {
    _availableManifest = null;
    await _prefs.remove(_kCachedManifest);
    if (!_disposed) notifyListeners();
  }

  Future<({String packageName, int code, String name})> currentVersion() async {
    if (versionProvider != null) {
      return versionProvider!();
    }
    try {
      final info = await PackageInfo.fromPlatform();
      final pkg = info.packageName.trim().isNotEmpty ? info.packageName.trim() : kAppPackageName;
      final code = int.tryParse(info.buildNumber) ?? kAppVersionCode;
      final name = info.version.trim().isNotEmpty ? info.version.trim() : kAppVersionName;
      return (packageName: pkg, code: code, name: name);
    } catch (_) {
      return (packageName: kAppPackageName, code: kAppVersionCode, name: kAppVersionName);
    }
  }

  /// [force] 为 true 时忽略节流（设置页「检查更新」）；[coldStart] 为 true 时仅应用 60 秒冷启动防抖。
  Future<UpdateCheckResult> check({
    bool force = false,
    bool coldStart = false,
    String channel = kUpdateChannel,
  }) async {
    if (await NativeBridge.isInsideWorkProfile()) {
      return const UpdateCheckResult(UpdateCheckResultKind.skippedInsideWork, message: '请在主空间检查更新');
    }
    if (!force && !shouldAutoCheck(coldStart: coldStart)) {
      return const UpdateCheckResult(UpdateCheckResultKind.upToDate, message: '跳过（未到自动检查间隔）');
    }

    final cur = await currentVersion();
    final primary = await _fetchBootstrap(cur, channel: channel);
    if (primary.payload != null) {
      final payload = primary.payload!;
      _bootstrapLoaded = true;
      _maintenance = payload.maintenance;
      _announcements = payload.announcements;
      _features = payload.features;
      _linkGate = payload.linkGate;
      _linkAnalytics = payload.linkAnalytics;
      _feedbackUrl = payload.feedbackUrl;
      _feedbackLabel = payload.feedbackLabel;
      _gateFeedbackRequired = payload.gateFeedbackRequired;
      onBootstrapPayload?.call(payload);

      await _prefs.setInt(_kLastCheck, DateTime.now().millisecondsSinceEpoch);
      await _prefs.setString(_kLastSource, primary.url);

      final m = payload.manifest;
      final offer = m != null &&
          m.shouldOfferUpdate(
            currentCode: cur.code,
            currentName: cur.name,
            serverHasUpdate: payload.hasUpdate,
          );
      onTelemetryEvent?.call('app_update_check', {
        'manual': force,
        'has_update': offer,
        'source': 'bootstrap',
        if (m != null) 'target_version': m.versionName,
      });
      if (!offer) {
        await _clearAvailableManifest();
        if (!_disposed) notifyListeners();
        final label = cur.name.trim().isNotEmpty ? cur.name.trim() : '${cur.code}';
        return UpdateCheckResult(
          UpdateCheckResultKind.upToDate,
          manifest: m,
          currentCode: cur.code,
          currentName: cur.name,
          sourceUrl: primary.url,
          maintenance: _maintenance,
          announcements: activeAnnouncements,
          forceUpdate: false,
          fromBootstrap: true,
          message: payload.updateMessage ?? '已是最新版本（当前 $label）',
        );
      }
      await _saveAvailableManifest(m);
      await syncNativeDownloadState(manifest: m);
      if (!_disposed) notifyListeners();
      return UpdateCheckResult(
        UpdateCheckResultKind.available,
        manifest: m,
        currentCode: cur.code,
        currentName: cur.name,
        sourceUrl: primary.url,
        maintenance: _maintenance,
        announcements: activeAnnouncements,
        forceUpdate: payload.forceUpdate,
        fromBootstrap: true,
      );
    }

    // 主服务不可用时回退历史多源清单（不带任何特权信息）。
    try {
      final fetched = await _fetchManifestBody();
      final decoded = jsonDecode(fetched.body);
      final m = UpdateManifest.tryParse(decoded);
      if (m == null) {
        return UpdateCheckResult(
          UpdateCheckResultKind.error,
          message: '清单无效或缺少必填字段',
          currentCode: cur.code,
          currentName: cur.name,
          sourceUrl: fetched.url,
        );
      }
      await _prefs.setInt(_kLastCheck, DateTime.now().millisecondsSinceEpoch);
      await _prefs.setString(_kLastSource, fetched.url);
      if (!m.isNewerThanApp(currentCode: cur.code, currentName: cur.name)) {
        await _clearAvailableManifest();
        final label = cur.name.trim().isNotEmpty ? cur.name.trim() : '${cur.code}';
        return UpdateCheckResult(
          UpdateCheckResultKind.upToDate,
          manifest: m,
          currentCode: cur.code,
          currentName: cur.name,
          sourceUrl: fetched.url,
          message: '已是最新版本（当前 $label）',
        );
      }
      await _saveAvailableManifest(m);
      await syncNativeDownloadState(manifest: m);
      if (!_disposed) notifyListeners();
      return UpdateCheckResult(
        UpdateCheckResultKind.available,
        manifest: m,
        currentCode: cur.code,
        currentName: cur.name,
        sourceUrl: fetched.url,
      );
    } on TimeoutException {
      return UpdateCheckResult(
        UpdateCheckResultKind.error,
        message: primary.error ?? '更新服务请求超时',
        currentCode: cur.code,
        currentName: cur.name,
      );
    } on SocketException catch (e) {
      return UpdateCheckResult(
        UpdateCheckResultKind.error,
        message: primary.error ?? '网络错误：${e.message}',
        currentCode: cur.code,
        currentName: cur.name,
      );
    } on FormatException {
      return UpdateCheckResult(
        UpdateCheckResultKind.error,
        message: primary.error ?? '更新响应不是合法 JSON',
        currentCode: cur.code,
        currentName: cur.name,
      );
    } catch (e) {
      return UpdateCheckResult(
        UpdateCheckResultKind.error,
        message: primary.error ?? '$e',
        currentCode: cur.code,
        currentName: cur.name,
      );
    }
  }

  /// 启动原生前台服务后台下载（测试 / 非 Android 环境回退到独立 Dart 后台任务），脱离弹窗生命周期运行。
  Future<bool> startBackgroundDownload(UpdateManifest m, {bool silent = false}) async {
    await _saveAvailableManifest(m);
    if (_downloadState.isReadyFor(m.versionCode)) {
      if (!_disposed) notifyListeners();
      return true;
    }
    if (_downloadState.isActiveFor(m.versionCode)) {
      if (_downloadState.silent != silent && _useNativeDownloader) {
        await NativeBridge.startUpdateDownload(
          url: m.apkUrl,
          versionCode: m.versionCode,
          versionName: m.versionName,
          size: m.size,
          sha256: m.sha256,
          silent: silent,
          cfAuto: cfAutoOptimize,
          cfCustomHost: cfCustomHost,
          cfThreads: cfThreadCount,
        );
      }
      return true;
    }

    if (_useNativeDownloader) {
      _downloadState = UpdateDownloadState(
        phase: UpdateDownloadPhase.probing,
        versionCode: m.versionCode,
        versionName: m.versionName,
        totalBytes: m.size,
        stageText: cfAutoOptimize || cfCustomHost.isNotEmpty
            ? '正在优选 Cloudflare 边缘节点…'
            : '正在启动后台下载…',
        silent: silent,
      );
      if (!_disposed) notifyListeners();

      final res = await NativeBridge.startUpdateDownload(
        url: m.apkUrl,
        versionCode: m.versionCode,
        versionName: m.versionName,
        size: m.size,
        sha256: m.sha256,
        silent: silent,
        cfAuto: cfAutoOptimize,
        cfCustomHost: cfCustomHost,
        cfThreads: cfThreadCount,
      );
      if (res['r'] == 'ok') {
        onTelemetryEvent?.call('app_update_download', {
          'version_code': m.versionCode,
          'version_name': m.versionName,
          'silent': silent,
          'cf_auto': cfAutoOptimize,
        });
        attachNativeDownloadStream();
        final snap = res['snapshot'];
        if (snap is Map && (snap['versionCode'] == m.versionCode || snap['state'] != 'idle')) {
          _applyNativeSnapshot(Map<String, dynamic>.from(snap), fallbackVersionName: m.versionName);
        }
        return true;
      }
    }

    onTelemetryEvent?.call('app_update_download', {
      'version_code': m.versionCode,
      'version_name': m.versionName,
      'silent': silent,
      'cf_auto': cfAutoOptimize,
    });
    // 测试 / 桌面兜底路径：以独立于 UI 的 Future 更新 Service 状态
    unawaited(_runDartBackgroundDownload(m, silent: silent));
    return true;
  }

  Future<void> _runDartBackgroundDownload(UpdateManifest m, {required bool silent}) async {
    final token = ++_dartCancelToken;
    _downloadState = UpdateDownloadState(
      phase: UpdateDownloadPhase.downloading,
      versionCode: m.versionCode,
      versionName: m.versionName,
      totalBytes: m.size,
      progress: 0,
      stageText: '正在后台下载安装包…',
      silent: silent,
    );
    if (!_disposed) notifyListeners();
    try {
      final f = await download(
        m,
        onProgress: (p) {
          if (_disposed || token != _dartCancelToken) return;
          _downloadState = _downloadState.copyWith(
            phase: UpdateDownloadPhase.downloading,
            downloadedBytes: (p * m.size).round(),
            progress: p,
          );
          if (!_disposed) notifyListeners();
        },
      );
      if (_disposed || token != _dartCancelToken) return;
      _downloadState = UpdateDownloadState(
        phase: UpdateDownloadPhase.ready,
        versionCode: m.versionCode,
        versionName: m.versionName,
        downloadedBytes: m.size,
        totalBytes: m.size,
        progress: 1.0,
        filePath: f.path,
        stageText: '下载完成并通过 SHA-256 校验',
        silent: silent,
      );
      if (!_disposed) notifyListeners();
    } catch (e) {
      if (_disposed || token != _dartCancelToken) return;
      _downloadState = _downloadState.copyWith(
        phase: UpdateDownloadPhase.failed,
        speedBps: 0,
        activeThreads: 0,
        error: '$e',
        stageText: '下载失败：$e',
      );
      if (!_disposed) notifyListeners();
    }
  }

  Future<void> cancelBackgroundDownload({bool deletePart = false}) async {
    _dartCancelToken++;
    if (_useNativeDownloader) {
      await NativeBridge.cancelUpdateDownload(deletePart: deletePart);
    }
    _downloadState = _downloadState.copyWith(
      phase: UpdateDownloadPhase.cancelled,
      speedBps: 0,
      activeThreads: 0,
      stageText: deletePart ? '已取消下载并清理缓存' : '已暂停，断点进度已保留',
    );
    if (!_disposed) notifyListeners();
  }

  Future<String> installReadyUpdate({String? explicitPath}) async {
    final path = explicitPath?.trim().isNotEmpty == true ? explicitPath!.trim() : (_downloadState.filePath ?? '');
    if (path.isEmpty) return 'missing';
    if (!await NativeBridge.canInstallPackages()) {
      return 'need_permission';
    }
    final res = await NativeBridge.installApk(path);
    if (res == 'ok') {
      onTelemetryEvent?.call('app_update_install', {
        if (_availableManifest != null) 'version_name': _availableManifest!.versionName,
        if (_availableManifest != null) 'version_code': _availableManifest!.versionCode,
      });
    }
    return res;
  }

  Future<Map<String, String>> _buildClientHeaders(
    ({String packageName, int code, String name}) cur, {
    String channel = kUpdateChannel,
  }) async {
    final headers = <String, String>{
      'X-App-Package': cur.packageName,
      'X-App-Version-Code': '${cur.code}',
      'X-App-Version-Name': cur.name,
      'X-App-Channel': channel,
      'Cache-Control': 'no-cache',
      'Accept': 'application/json',
    };
    final meta = await NativeBridge.deviceMeta();
    final model = meta['model']?.toString().trim() ?? '';
    final sdk = meta['sdk']?.toString().trim() ?? '';
    if (model.isNotEmpty) headers['X-App-Device-Model'] = model;
    if (sdk.isNotEmpty) headers['X-App-Sdk'] = sdk;
    return headers;
  }

  /// 主动拉取云端最新公告列表（用于公告中心刷新），失败时保留现有缓存不抛异常。
  Future<List<AppAnnouncement>> refreshAnnouncements({String channel = kUpdateChannel}) async {
    final cur = await currentVersion();
    final ownsClient = httpClient == null;
    final c = httpClient ?? http.Client();
    try {
      final res = await c
          .get(
            Uri.parse(kAppAnnouncementsUrl),
            headers: await _buildClientHeaders(cur, channel: channel),
          )
          .timeout(kUpdateBootstrapTimeout);
      if (res.statusCode < 200 || res.statusCode >= 300) return allAnnouncements;
      final decoded = jsonDecode(utf8.decode(res.bodyBytes));
      if (decoded is! Map || decoded['ok'] != true) return allAnnouncements;
      final data = decoded['data'];
      final rawList = data is Map ? data['announcements'] : null;
      if (rawList is! List) return allAnnouncements;
      final now = DateTime.now();
      final parsed = <AppAnnouncement>[];
      for (final item in rawList) {
        final ann = AppAnnouncement.tryParse(item);
        if (ann != null && ann.isActiveAt(now)) {
          parsed.add(ann);
        }
      }
      parsed.sort((a, b) => b.priority.compareTo(a.priority));
      _announcements = List<AppAnnouncement>.unmodifiable(parsed);
      if (!_disposed) notifyListeners();
    } catch (_) {
      // 网络失败静默保持已有公告
    } finally {
      if (ownsClient) c.close();
    }
    return allAnnouncements;
  }

  Future<({BootstrapPayload? payload, String url, String? error})> _fetchBootstrap(
    ({String packageName, int code, String name}) cur, {
    required String channel,
  }) async {
    final uri = buildBootstrapUri(channel: channel);
    final ownsClient = httpClient == null;
    final c = httpClient ?? http.Client();
    try {
      final res = await c
          .get(
            uri,
            headers: await _buildClientHeaders(cur, channel: channel),
          )
          .timeout(kUpdateBootstrapTimeout);
      if (res.statusCode < 200 || res.statusCode >= 300) {
        return (payload: null, url: uri.toString(), error: '更新服务返回 HTTP ${res.statusCode}');
      }
      final decoded = jsonDecode(utf8.decode(res.bodyBytes));
      final payload = BootstrapPayload.tryParse(decoded);
      if (payload == null) {
        return (payload: null, url: uri.toString(), error: '更新服务响应结构无效');
      }
      final oemRules = payload.oemRulesJson;
      if (oemRules != null && oemRules.isNotEmpty) {
        unawaited(NativeBridge.syncOemCompatRules(oemRules));
      }
      final appCompatRules = payload.appCompatRulesJson;
      if (appCompatRules != null && appCompatRules.isNotEmpty) {
        unawaited(NativeBridge.syncAppCompatRules(appCompatRules));
      }
      return (payload: payload, url: uri.toString(), error: null);
    } on TimeoutException {
      return (payload: null, url: uri.toString(), error: '更新服务请求超时');
    } on SocketException catch (e) {
      return (payload: null, url: uri.toString(), error: '网络错误：${e.message}');
    } catch (e) {
      return (payload: null, url: uri.toString(), error: '$e');
    } finally {
      if (ownsClient) c.close();
    }
  }

  /// 按候选顺序直连（带 `?t=` + no-cache）；全失败再 WebView 分享短链。
  Future<({String body, String url})> _fetchManifestBody() async {
    final epoch = DateTime.now().millisecondsSinceEpoch;
    for (final base in kUpdateManifestHttpCandidates) {
      final url = cacheBustUrl(base, epochMs: epoch);
      final body = await _httpGetBody(url);
      if (body != null) return (body: body, url: url);
    }

    // 回退：分享短链（可能过盾）
    final viaWeb = await NativeBridge.fetchUpdateManifestViaWeb(kUpdateShareFallbackUrl);
    if (viaWeb != null && viaWeb.trim().isNotEmpty) {
      final t = viaWeb.trimLeft();
      if (t.startsWith('{') || t.startsWith('[')) {
        return (body: viaWeb, url: 'webview:$kUpdateShareFallbackUrl');
      }
      final extracted = _extractJsonObject(viaWeb);
      if (extracted != null) return (body: extracted, url: 'webview:$kUpdateShareFallbackUrl');
    }
    throw StateError('无法获取更新信息，请稍后重试或用浏览器打开下载页');
  }

  /// GET 并跟随重定向；成功返回 JSON 正文，盾页 / 非 2xx 返回 null。
  Future<String?> _httpGetBody(String url) async {
    final ownsClient = httpClient == null;
    final c = httpClient ?? http.Client();
    try {
      final res = await c
          .get(
            Uri.parse(url),
            headers: const {
              'Cache-Control': 'no-cache',
              'Pragma': 'no-cache',
              'Accept': 'application/json, text/plain, */*',
            },
          )
          .timeout(kUpdateManifestTimeout);
      if (res.statusCode < 200 || res.statusCode >= 300) return null;
      final body = utf8.decode(res.bodyBytes);
      final trimmed = body.trimLeft();
      if (trimmed.startsWith('{') || trimmed.startsWith('[')) return body;
      if (trimmed.toLowerCase().contains('<html') || trimmed.toLowerCase().contains('<!doctype')) {
        return null; // Link 盾等
      }
      return _extractJsonObject(body);
    } on TimeoutException {
      return null;
    } on SocketException {
      return null;
    } on HttpException {
      return null;
    } catch (_) {
      return null;
    } finally {
      if (ownsClient) c.close();
    }
  }

  static String? _extractJsonObject(String body) {
    final start = body.indexOf('{');
    final end = body.lastIndexOf('}');
    if (start >= 0 && end > start) return body.substring(start, end + 1);
    return null;
  }

  /// 打开官方下载页或兼容分享页。
  Future<String> openShareFallback({UpdateManifest? manifest}) {
    final candidates = [
      manifest?.apkShareUrl?.trim(),
      manifest?.storeUrl?.trim(),
      kUpdateDownloadPageUrl,
    ];
    for (final item in candidates) {
      if (item != null && (item.startsWith('https://') || item.startsWith('http://'))) {
        return NativeBridge.openUrl(item);
      }
    }
    return NativeBridge.openUrl(kUpdateDownloadPageUrl);
  }

  /// 下载并校验（Dart 回退/单测通道）；[onProgress] 收到 0..1。返回本地 APK 路径。
  Future<File> download(UpdateManifest m, {void Function(double p)? onProgress, http.Client? client}) async {
    final dir = Directory('${(await getTemporaryDirectory()).path}/updates');
    if (!await dir.exists()) await dir.create(recursive: true);
    final out = File('${dir.path}/update_${m.versionCode}.apk');
    if (await out.exists()) {
      final len = await out.length();
      if (len == m.size) {
        final hex = (await sha256.bind(out.openRead()).first).toString();
        if (hex == m.sha256) {
          onProgress?.call(1);
          return out;
        }
      }
      await out.delete();
    }

    final effectiveClient = client ?? httpClient;
    final ownsClient = effectiveClient == null;
    final c = effectiveClient ?? http.Client();
    try {
      final req = http.Request('GET', Uri.parse(m.apkUrl));
      final streamed = await c.send(req).timeout(kUpdateDownloadTimeout);
      if (streamed.statusCode < 200 || streamed.statusCode >= 400) {
        throw HttpException('下载失败 HTTP ${streamed.statusCode}', uri: Uri.parse(m.apkUrl));
      }
      // 若误下到 HTML 网页，content-type 常为 text/html
      final ctype = streamed.headers['content-type'] ?? '';
      if (ctype.toLowerCase().contains('text/html')) {
        throw StateError('直链返回了网页而非 APK，请用浏览器打开下载页');
      }
      final sink = out.openWrite();
      var wroteOk = false;
      try {
        var got = 0;
        final total = streamed.contentLength ?? m.size;
        await for (final chunk in streamed.stream.timeout(kUpdateDownloadTimeout)) {
          got += chunk.length;
          sink.add(chunk);
          if (total > 0) onProgress?.call((got / total).clamp(0.0, 1.0));
        }
        await sink.flush();
        wroteOk = true;
      } finally {
        await sink.close();
        if (!wroteOk && await out.exists()) {
          try {
            await out.delete();
          } catch (_) {}
        }
      }
      final len = await out.length();
      if (len != m.size) {
        await out.delete();
        throw StateError('大小不符：期望 ${m.size}，实际 $len');
      }
      final hex = (await sha256.bind(out.openRead()).first).toString();
      if (hex != m.sha256) {
        await out.delete();
        throw StateError('SHA-256 不符');
      }
      onProgress?.call(1);
      return out;
    } finally {
      if (ownsClient) c.close();
    }
  }

  Future<String> install(File apk) => NativeBridge.installApk(apk.path);

  @override
  void dispose() {
    _disposed = true;
    _nativeSub?.cancel();
    _nativeSub = null;
    super.dispose();
  }
}
