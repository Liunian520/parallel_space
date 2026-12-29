import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;
import 'package:package_info_plus/package_info_plus.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../config/app_version.dart';
import '../config/update_config.dart';
import 'native_bridge.dart';
import 'telemetry_service.dart';
import 'update_service.dart';

class FeedbackCancelledException implements Exception {
  FeedbackCancelledException(this.message);
  final String message;

  @override
  String toString() => message;
}

class FeedbackSubmitResult {
  const FeedbackSubmitResult({
    required this.reportId,
    required this.verifiedByGate,
    this.storedPath,
  });

  final String reportId;
  final bool verifiedByGate;
  final String? storedPath;
}

class GateChallengeResult {
  const GateChallengeResult({
    required this.enabled,
    this.gateToken,
    this.expiresAt,
  });

  const GateChallengeResult.disabled()
      : enabled = false,
        gateToken = null,
        expiresAt = null;

  final bool enabled;
  final String? gateToken;
  final DateTime? expiresAt;
}

typedef GateRunner = Future<Map<String, dynamic>> Function({
  required String embedUrl,
  required String sessionToken,
  String title,
});

typedef DiagnosticCollectorFn = Future<Map<String, dynamic>> Function();

/// 用户反馈与脱敏诊断日志上报服务，接入原生 Link 盾防刷人机验证。
class FeedbackService {
  FeedbackService(
    this._prefs, {
    this.httpClient,
    this.versionProvider,
    this.gateRunner,
    this.diagnosticCollector,
    this.nowProvider,
  });

  final SharedPreferences _prefs;
  @visibleForTesting
  final http.Client? httpClient;
  @visibleForTesting
  final VersionInfoProvider? versionProvider;
  @visibleForTesting
  final GateRunner? gateRunner;
  @visibleForTesting
  final DiagnosticCollectorFn? diagnosticCollector;
  @visibleForTesting
  final DateTime Function()? nowProvider;

  static const String kLastCrashFingerprintKey = 'fb.lastCrashFp';
  static const int kMaxNoteChars = 2000;
  static const int kMaxPayloadBytes = 400 * 1024;
  static const Duration kRequestTimeout = Duration(seconds: 20);

  DateTime _now() => (nowProvider ?? DateTime.now)();

  /// 对诊断日志文本做二次脱敏兜底，确保绝不上传令牌、密码或联系方式。
  static String sanitizeDiagnosticText(String input) {
    if (input.trim().isEmpty) return '';
    var text = input;
    text = text.replaceAll(RegExp(r'Bearer\s+[A-Za-z0-9._-]+', caseSensitive: false), 'Bearer [REDACTED]');
    text = text.replaceAll(RegExp('${'lnau'}_[A-Za-z0-9_]+'), '[REDACTED]');
    text = text.replaceAllMapped(
      RegExp(r'(Authorization|Cookie|Set-Cookie|X-Analytics-Ingest-Key)\s*[:=]\s*[^\r\n,;]+', caseSensitive: false),
      (m) => '${m.group(1)}: [REDACTED]',
    );
    text = text.replaceAllMapped(
      RegExp('["\']?(password|passwd|pwd|token|gate_token|session_token|secret|totp|pin)["\']?\\s*[:=]\\s*["\']?[^\\s&,;"\'\\}\\]]+["\']?',
          caseSensitive: false),
      (m) => '${m.group(1)}=[REDACTED]',
    );
    text = text.replaceAll(RegExp(r'[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}'), '[EMAIL_REDACTED]');
    text = text.replaceAll(RegExp(r'(?<!\d)1[3-9]\d{9}(?!\d)'), '[PHONE_REDACTED]');
    return text;
  }

  /// 当 Link 盾未关闭时（含启动配置尚未拉取或服务端要求强制过盾），提交反馈前必须完成人机验证。
  bool needsGateVerification({
    required bool gateEnabled,
    bool bootstrapLoaded = true,
    bool remoteGateRequired = false,
  }) {
    if (remoteGateRequired) return true;
    if (!bootstrapLoaded) return true;
    return gateEnabled;
  }

  DateTime _parseExpiresAt(Object? raw) {
    if (raw is num) {
      final v = raw.toInt();
      if (v > 0) {
        return DateTime.fromMillisecondsSinceEpoch(v < 100000000000 ? v * 1000 : v);
      }
    } else if (raw is String) {
      final s = raw.trim();
      final n = int.tryParse(s);
      if (n != null && n > 0) {
        return DateTime.fromMillisecondsSinceEpoch(n < 100000000000 ? n * 1000 : n);
      }
      final dt = DateTime.tryParse(s);
      if (dt != null) return dt;
    }
    return _now().add(const Duration(minutes: 4));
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

  Future<Map<String, String>> _buildHeaders(({String packageName, int code, String name}) cur) async {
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

  /// 初始化 Link 盾会话并拉起原生浮层完成人机挑战，返回一次性 `gate_token`。
  Future<GateChallengeResult> requestGateChallenge({String scope = 'feedback:submit'}) async {
    final cur = await _currentVersion();
    final headers = await _buildHeaders(cur);
    final ownsClient = httpClient == null;
    final c = httpClient ?? http.Client();
    try {
      final sessionUri = Uri.parse(kAppGateSessionUrl).replace(
        queryParameters: {'scope': scope, '_': '${_now().millisecondsSinceEpoch}'},
      );
      final sessRes = await c.get(sessionUri, headers: headers).timeout(kRequestTimeout);
      if (sessRes.statusCode < 200 || sessRes.statusCode >= 300) {
        throw StateError('无法初始化安全验证（HTTP ${sessRes.statusCode}），请稍后重试');
      }
      final sessJson = jsonDecode(utf8.decode(sessRes.bodyBytes));
      if (sessJson is! Map || sessJson['ok'] != true) {
        throw StateError('安全验证服务响应无效');
      }
      final dataRaw = sessJson['data'];
      final data = dataRaw is Map ? dataRaw : sessJson;
      if (data['enabled'] == false) {
        return const GateChallengeResult.disabled();
      }
      final sessionToken = (data['session_token'] ?? data['sessionToken'] ?? '').toString().trim();
      final embedUrlRaw = (data['embed_url'] ?? data['embedUrl'] ?? '').toString().trim();
      final embedUrl = embedUrlRaw.isNotEmpty ? embedUrlRaw : 'https://link.liunianai.cn/gate/embed/float';
      if (sessionToken.isEmpty) {
        throw StateError('安全验证会话缺失，请稍后重试');
      }
      final expiresAt = _parseExpiresAt(data['expires_at'] ?? data['expiresAt']);

      final runner = gateRunner ?? NativeBridge.runLinkGate;
      final gateRes = await runner(
        embedUrl: embedUrl,
        sessionToken: sessionToken,
        title: 'Link 盾安全验证',
      );
      if (gateRes['r'] != 'ok') {
        throw FeedbackCancelledException((gateRes['error']?.toString() ?? '').trim().ifEmpty('已取消安全验证'));
      }
      final gateToken = (gateRes['gateToken'] ?? '').toString().trim();
      if (gateToken.isEmpty) {
        throw StateError('未拿到有效验证凭据');
      }
      return GateChallengeResult(
        enabled: true,
        gateToken: gateToken,
        expiresAt: expiresAt,
      );
    } on TimeoutException {
      throw StateError('安全验证请求超时，请检查网络后重试');
    } on SocketException {
      throw StateError('网络连接失败，无法完成安全验证');
    } on FormatException {
      throw StateError('安全验证服务返回数据格式异常，请稍后重试');
    } finally {
      if (ownsClient) c.close();
    }
  }

  /// 调用服务端 `gate/verify` 核验并消费一次性 `gate_token`。
  Future<bool> verifyGateToken(String gateToken, {String scope = 'feedback:submit'}) async {
    final token = gateToken.trim();
    if (token.isEmpty) {
      throw StateError('未拿到有效验证凭据');
    }
    final cur = await _currentVersion();
    final headers = await _buildHeaders(cur);
    final ownsClient = httpClient == null;
    final c = httpClient ?? http.Client();
    try {
      final verifyRes = await c
          .post(
            Uri.parse(kAppGateVerifyUrl),
            headers: headers,
            body: jsonEncode({
              'gate_token': token,
              'scope': scope,
              'consume': true,
            }),
          )
          .timeout(kRequestTimeout);
      if (verifyRes.statusCode < 200 || verifyRes.statusCode >= 300) {
        throw StateError('安全验证核验失败（HTTP ${verifyRes.statusCode}），请重试');
      }
      final verifyJson = jsonDecode(utf8.decode(verifyRes.bodyBytes));
      if (verifyJson is! Map || verifyJson['ok'] != true) {
        throw StateError('安全验证未通过，请重试');
      }
      final vData = verifyJson['data'];
      final verified = (vData is Map ? vData['verified'] : null) ?? verifyJson['verified'];
      if (verified == false) {
        throw StateError('安全验证票据无效或已过期，请重试');
      }
      return true;
    } on TimeoutException {
      throw StateError('安全验证请求超时，请检查网络后重试');
    } on SocketException {
      throw StateError('网络连接失败，无法完成安全验证');
    } on FormatException {
      throw StateError('安全验证服务返回数据格式异常，请稍后重试');
    } finally {
      if (ownsClient) c.close();
    }
  }

  /// 运行 Link 盾完整校验链路：`gate/session` → 原生浮层完成挑战 → `gate/verify`。
  Future<bool> acquireAndVerifyGateToken({String scope = 'feedback:submit'}) async {
    final challenge = await requestGateChallenge(scope: scope);
    if (!challenge.enabled) {
      return false;
    }
    return verifyGateToken(challenge.gateToken ?? '', scope: scope);
  }

  Future<FeedbackSubmitResult> submitFeedback({
    required String category,
    required String note,
    required bool includeDiagnostics,
    required UpdateService updateService,
    TelemetryService? telemetry,
    String trigger = 'user_feedback',
    String? preVerifiedGateToken,
  }) async {
    final trimmedNote = sanitizeDiagnosticText(note.trim());
    if (trimmedNote.isEmpty && !includeDiagnostics) {
      throw ArgumentError('请填写问题描述，或勾选附带脱敏诊断日志');
    }

    final shouldGate = needsGateVerification(
      gateEnabled: updateService.linkGate.enabled,
      bootstrapLoaded: updateService.hasBootstrapData,
      remoteGateRequired: updateService.gateFeedbackRequired,
    );
    var verifiedByGate = false;
    if (shouldGate) {
      final preToken = preVerifiedGateToken?.trim() ?? '';
      if (preToken.isNotEmpty) {
        verifiedByGate = await verifyGateToken(preToken);
      } else {
        verifiedByGate = await acquireAndVerifyGateToken();
      }
    }

    final cur = await _currentVersion();
    final headers = await _buildHeaders(cur);

    Map<String, dynamic> rawDiag = const {};
    if (includeDiagnostics) {
      final collector = diagnosticCollector ?? NativeBridge.collectDiagnosticPayload;
      rawDiag = await collector();
    } else {
      rawDiag = {'device': await NativeBridge.deviceMeta()};
    }

    final deviceRaw = rawDiag['device'];
    final deviceMap = deviceRaw is Map ? Map<String, dynamic>.from(deviceRaw) : <String, dynamic>{};
    if (deviceMap['engineError'] is String) {
      deviceMap['engineError'] = sanitizeDiagnosticText(deviceMap['engineError'] as String);
    }

    var lastCrash = includeDiagnostics ? sanitizeDiagnosticText('${rawDiag['last_crash'] ?? ''}') : '';
    var logs = includeDiagnostics ? sanitizeDiagnosticText('${rawDiag['logs'] ?? ''}') : '';

    final composedNote = trimmedNote.isEmpty ? '[$category] 用户附带了脱敏运行日志' : '[$category] $trimmedNote';
    final clippedNote = composedNote.length > kMaxNoteChars ? composedNote.substring(0, kMaxNoteChars) : composedNote;

    Map<String, dynamic> buildBody(String crashText, String logText) => {
          'package_name': cur.packageName,
          'version_name': cur.name,
          'version_code': cur.code,
          'trigger': trigger,
          'user_note': clippedNote,
          'device': deviceMap,
          'breadcrumbs': [
            {
              'step': 'feedback_sheet',
              'category': category,
              'include_diagnostics': includeDiagnostics,
              'gate_verified': verifiedByGate,
            },
          ],
          if (crashText.isNotEmpty) 'last_crash': crashText,
          if (logText.isNotEmpty) 'logs': logText,
        };

    var jsonStr = jsonEncode(buildBody(lastCrash, logs));
    if (utf8.encode(jsonStr).length > kMaxPayloadBytes && logs.length > 32768) {
      logs = logs.substring(logs.length - 32768);
      jsonStr = jsonEncode(buildBody(lastCrash, logs));
    }
    if (utf8.encode(jsonStr).length > kMaxPayloadBytes) {
      logs = logs.length > 8192 ? logs.substring(logs.length - 8192) : logs;
      lastCrash = lastCrash.length > 4096 ? lastCrash.substring(0, 4096) : lastCrash;
      jsonStr = jsonEncode(buildBody(lastCrash, logs));
    }

    final ownsClient = httpClient == null;
    final c = httpClient ?? http.Client();
    try {
      final res = await c
          .post(Uri.parse(kAppDiagnosticUrl), headers: headers, body: jsonStr)
          .timeout(kRequestTimeout);
      if (res.statusCode < 200 || res.statusCode >= 300) {
        throw StateError('提交失败（HTTP ${res.statusCode}），请稍后重试');
      }
      final decoded = jsonDecode(utf8.decode(res.bodyBytes));
      if (decoded is! Map || decoded['ok'] == false) {
        final msg = decoded is Map ? (decoded['message']?.toString() ?? '') : '';
        throw StateError(msg.isNotEmpty ? msg : '提交失败，请稍后重试');
      }
      final data = decoded['data'];
      final reportId = (decoded['report_id'] ?? (data is Map ? data['report_id'] : null) ?? '').toString().trim();
      if (reportId.isEmpty) {
        throw StateError('服务端未返回反馈编号，请稍后重试');
      }
      final storedPath = (decoded['stored_path'] ?? (data is Map ? data['stored_path'] : null))?.toString();

      final fp = (rawDiag['latestCrashFingerprint'] ?? '').toString().trim();
      if (includeDiagnostics && fp.isNotEmpty) {
        await _prefs.setString(kLastCrashFingerprintKey, fp);
      }

      if (telemetry != null) {
        unawaited(telemetry.track('error_reported', props: {
          'category': category,
          'with_logs': includeDiagnostics,
          'trigger': trigger,
        }));
      }

      return FeedbackSubmitResult(
        reportId: reportId,
        verifiedByGate: verifiedByGate,
        storedPath: storedPath,
      );
    } on TimeoutException {
      throw StateError('反馈提交超时，请检查网络后重试');
    } on SocketException {
      throw StateError('网络连接失败，无法提交反馈');
    } on FormatException {
      throw StateError('服务器响应格式异常，请稍后重试');
    } finally {
      if (ownsClient) c.close();
    }
  }
}

extension on String {
  String ifEmpty(String fallback) => isEmpty ? fallback : this;
}
