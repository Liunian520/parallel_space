import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:crypto/crypto.dart';
import 'package:flutter/widgets.dart';
import 'package:http/http.dart' as http;
import 'package:package_info_plus/package_info_plus.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../config/app_version.dart';
import '../config/update_config.dart';
import 'native_bridge.dart';
import 'update_manifest.dart';
import 'update_service.dart';

/// 匿名体验统计与运维心跳服务：
/// - 通过 `app.liunianai.cn/api/v1/app/analytics/events` 代理上报（无客户端密钥，无管理令牌）；
/// - 使用随机生成的本地匿名 `device_id`，不采集硬件标识、账号或分身隐私；
/// - 受设置页「匿名统计与体验改进」开关及云端 `link.analytics.enabled` 双重控制；
/// - 不创建任何后台周期定时器，避免泄漏资源。
class TelemetryService extends ChangeNotifier {
  TelemetryService(
    this._prefs, {
    this.httpClient,
    this.versionProvider,
    this.nowProvider,
  }) {
    _enabled = _prefs.getBool(_kSettingsEnabled) ?? true;
    _deviceId = _loadOrCreateDeviceId();
    _sessionId = _randomHex(12);
    _loadQueue();
  }

  final SharedPreferences _prefs;
  @visibleForTesting
  final http.Client? httpClient;
  @visibleForTesting
  final VersionInfoProvider? versionProvider;
  @visibleForTesting
  final DateTime Function()? nowProvider;

  static const String _kSettingsEnabled = 's.analytics';
  static const String _kDeviceId = 'tel.deviceId';
  static const String _kQueue = 'tel.queue';
  static const String _kHeartbeatDay = 'tel.hbDay';
  static const String _kAppOpenTracked = 'tel.openSession';

  static const int kMaxQueueSize = 100;
  static const int kMaxBatchSize = 50;
  static const Duration kSessionThrottle = Duration(minutes: 5);
  static const Duration kRequestTimeout = Duration(seconds: 12);

  static const Set<String> _blockedPropKeys = {
    'token',
    'secret',
    'password',
    'pass',
    'cookie',
    'authorization',
    'auth',
    'pkg',
    'package',
    'packages',
    'account',
    'username',
    'phone',
    'email',
    'totp',
    'pin',
  };

  late final String _deviceId;
  String _sessionId = '';
  bool _enabled = true;
  bool _remoteEnabled = true;
  String? _proxyEndpoint;
  DateTime? _lastSessionAt;
  bool _launchTracked = false;
  bool _flushing = false;
  bool _disposed = false;
  final List<Map<String, dynamic>> _queue = [];

  static TelemetryService? maybeOf(BuildContext context) {
    try {
      return context.read<TelemetryService>();
    } catch (_) {
      return null;
    }
  }

  String get deviceId => _deviceId;
  String get sessionId => _sessionId;
  bool get enabled => _enabled;
  bool get remoteEnabled => _remoteEnabled;
  String get effectiveEndpoint => _proxyEndpoint ?? kAppAnalyticsEventsUrl;
  int get queuedCount => _queue.length;
  @visibleForTesting
  List<Map<String, dynamic>> get queuedEvents => List<Map<String, dynamic>>.unmodifiable(_queue);

  DateTime _now() => (nowProvider ?? DateTime.now)();

  String _loadOrCreateDeviceId() {
    final saved = (_prefs.getString(_kDeviceId) ?? '').trim();
    if (saved.length >= 16) return saved;
    final rng = Random.secure();
    final bytes = List<int>.generate(32, (_) => rng.nextInt(256));
    final id = sha256.convert(bytes).toString().substring(0, 32);
    _prefs.setString(_kDeviceId, id);
    return id;
  }

  static String _randomHex(int byteLen) {
    final rng = Random.secure();
    final buf = StringBuffer();
    for (var i = 0; i < byteLen; i++) {
      buf.write(rng.nextInt(256).toRadixString(16).padLeft(2, '0'));
    }
    return buf.toString();
  }

  void _loadQueue() {
    final raw = _prefs.getString(_kQueue);
    if (raw == null || raw.trim().isEmpty) return;
    try {
      final list = jsonDecode(raw);
      if (list is! List) return;
      for (final item in list) {
        if (item is Map && item['name'] is String && item['device_id'] is String) {
          _queue.add(Map<String, dynamic>.from(item));
        }
      }
      if (_queue.length > kMaxQueueSize) {
        _queue.removeRange(0, _queue.length - kMaxQueueSize);
      }
    } catch (_) {
      _prefs.remove(_kQueue);
    }
  }

  Future<void> _saveQueue() async {
    if (_queue.isEmpty) {
      await _prefs.remove(_kQueue);
    } else {
      await _prefs.setString(_kQueue, jsonEncode(_queue));
    }
  }

  void syncEnabledSilent(bool v) {
    if (_enabled == v) return;
    _enabled = v;
    if (!v) {
      _queue.clear();
      _prefs.remove(_kQueue);
    }
  }

  void setEnabled(bool v) {
    if (_enabled == v) return;
    _enabled = v;
    if (!v) {
      _queue.clear();
      _prefs.remove(_kQueue);
    }
    if (!_disposed) notifyListeners();
  }

  void applyBootstrap(BootstrapPayload payload) {
    _remoteEnabled = payload.linkAnalytics.enabled;
    _proxyEndpoint = payload.linkAnalytics.proxyEndpoint;
  }

  Future<({String packageName, int code, String name})> _currentVersion() async {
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

  Future<Map<String, String>> _buildHeaders() async {
    final cur = await _currentVersion();
    final headers = <String, String>{
      'X-App-Package': cur.packageName,
      'X-App-Version-Code': '${cur.code}',
      'X-App-Version-Name': cur.name,
      'X-App-Channel': kUpdateChannel,
      'Content-Type': 'application/json; charset=utf-8',
      'Accept': 'application/json',
    };
    final meta = await NativeBridge.deviceMeta();
    final model = meta['model']?.toString().trim() ?? '';
    final sdk = meta['sdk']?.toString().trim() ?? '';
    if (model.isNotEmpty) headers['X-App-Device-Model'] = model;
    if (sdk.isNotEmpty) headers['X-App-Sdk'] = sdk;
    return headers;
  }

  static String _dayKey(DateTime dt) {
    final l = dt.toLocal();
    return '${l.year}-${l.month.toString().padLeft(2, '0')}-${l.day.toString().padLeft(2, '0')}';
  }

  Future<void> onAppLaunch() async {
    if (!_enabled || !_remoteEnabled) return;
    if (await NativeBridge.isInsideWorkProfile()) return;
    await _sendHeartbeatIfDue(event: 'app_open');
    if (!_launchTracked) {
      _launchTracked = true;
      _lastSessionAt ??= _now();
      await _prefs.setString(_kAppOpenTracked, _sessionId);
      await _enqueueEvent('app_open', const {});
      await _enqueueEvent('session_start', const {});
    } else {
      await _maybeTrackSessionStart();
    }
    await flush();
  }

  Future<void> onAppResume() async {
    if (!_enabled || !_remoteEnabled) return;
    if (await NativeBridge.isInsideWorkProfile()) return;
    await _sendHeartbeatIfDue(event: 'session_start');
    await _maybeTrackSessionStart();
    await flush();
  }

  Future<void> _maybeTrackSessionStart() async {
    final now = _now();
    if (_lastSessionAt != null && now.difference(_lastSessionAt!) < kSessionThrottle) {
      return;
    }
    _lastSessionAt = now;
    _sessionId = _randomHex(12);
    await _enqueueEvent('session_start', const {});
  }

  Future<void> _sendHeartbeatIfDue({required String event}) async {
    final today = _dayKey(_now());
    final lastDay = _prefs.getString(_kHeartbeatDay);
    if (lastDay == today && event != 'app_open') return;
    if (lastDay == today && _launchTracked) return;

    final ownsClient = httpClient == null;
    final c = httpClient ?? http.Client();
    try {
      final res = await c
          .post(
            Uri.parse(kAppTelemetryHeartbeatUrl),
            headers: await _buildHeaders(),
            body: jsonEncode({
              'device_id': _deviceId,
              'event': event,
              'extra': {'ts': _now().millisecondsSinceEpoch},
            }),
          )
          .timeout(kRequestTimeout);
      if (res.statusCode >= 200 && res.statusCode < 300) {
        await _prefs.setString(_kHeartbeatDay, today);
      }
    } catch (_) {
      // 心跳失败不阻塞启动，也不报错
    } finally {
      if (ownsClient) c.close();
    }
  }

  Future<void> trackFeature(String feature, {Map<String, Object?> extra = const {}}) async {
    final trimmed = feature.trim();
    if (trimmed.isEmpty) return;
    await track('feature_use', props: {'feature': trimmed, ...extra});
  }

  Future<void> track(String name, {Map<String, Object?> props = const {}}) async {
    if (!_enabled || !_remoteEnabled) return;
    if (!kAllowedAnalyticsEvents.contains(name)) return;
    if (await NativeBridge.isInsideWorkProfile()) return;
    await _enqueueEvent(name, props);
    await flush();
  }

  Future<void> _enqueueEvent(String name, Map<String, Object?> rawProps) async {
    if (!kAllowedAnalyticsEvents.contains(name)) return;
    final cleanProps = _sanitizeProps(rawProps);
    final item = <String, dynamic>{
      'name': name,
      'device_id': _deviceId,
      'session_id': _sessionId,
      'ts': _now().millisecondsSinceEpoch,
      if (cleanProps.isNotEmpty) 'props': cleanProps,
    };
    _queue.add(item);
    if (_queue.length > kMaxQueueSize) {
      _queue.removeRange(0, _queue.length - kMaxQueueSize);
    }
    await _saveQueue();
  }

  static Map<String, Object> _sanitizeProps(Map<String, Object?> raw) {
    final out = <String, Object>{};
    raw.forEach((key, value) {
      final k = key.trim();
      if (k.isEmpty || value == null) return;
      final lower = k.toLowerCase();
      if (_blockedPropKeys.any((b) => lower == b || lower.contains(b))) return;
      if (value is bool) {
        out[k] = value;
      } else if (value is int) {
        out[k] = value;
      } else if (value is double && value.isFinite) {
        out[k] = value;
      } else if (value is num) {
        out[k] = value;
      } else {
        var text = value.toString().trim();
        if (text.isEmpty) return;
        text = text.replaceAll(RegExp(r'Bearer\s+[A-Za-z0-9._-]+', caseSensitive: false), 'Bearer [REDACTED]');
        text = text.replaceAll(RegExp('${'lnau'}_[A-Za-z0-9_]+'), '[REDACTED]');
        if (text.length > 128) text = text.substring(0, 128);
        out[k] = text;
      }
    });
    return out;
  }

  Future<void> flush() async {
    if (_flushing || _disposed || !_enabled || !_remoteEnabled || _queue.isEmpty) return;
    _flushing = true;
    final ownsClient = httpClient == null;
    final c = httpClient ?? http.Client();
    try {
      while (_queue.isNotEmpty && _enabled && _remoteEnabled && !_disposed) {
        final count = min(kMaxBatchSize, _queue.length);
        final batch = _queue.sublist(0, count);
        final headers = await _buildHeaders();
        if (_disposed || !_enabled || !_remoteEnabled) break;
        final res = await c
            .post(
              Uri.parse(effectiveEndpoint),
              headers: headers,
              body: jsonEncode({'events': batch}),
            )
            .timeout(kRequestTimeout);
        if (_disposed || !_enabled || !_remoteEnabled) break;
        if (res.statusCode >= 200 && res.statusCode < 300) {
          for (final sent in batch) {
            _queue.remove(sent);
          }
          await _saveQueue();
        } else if (res.statusCode >= 400 && res.statusCode < 500 && res.statusCode != 429 && res.statusCode != 408) {
          // 参数校验证明本批结构不可被接受：丢弃坏批次避免永久阻塞队列
          for (final sent in batch) {
            _queue.remove(sent);
          }
          await _saveQueue();
        } else {
          break;
        }
      }
    } catch (_) {
      // 网络失败保留队列等待下次唤醒重试
    } finally {
      if (ownsClient) c.close();
      _flushing = false;
    }
  }

  @override
  void dispose() {
    _disposed = true;
    super.dispose();
  }
}
