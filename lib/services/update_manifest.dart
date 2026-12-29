import 'dart:convert';

import '../config/update_config.dart';

/// 远端维护提示状态。
class AppMaintenance {
  const AppMaintenance({this.enabled = false, this.message = ''});

  final bool enabled;
  final String message;

  static AppMaintenance tryParse(Object? raw) {
    if (raw is! Map) return const AppMaintenance();
    final enabled = raw['enabled'] == true || raw['enabled'] == 1 || raw['enabled'] == 'true';
    final msg = raw['message'] is String ? (raw['message'] as String).trim() : '';
    return AppMaintenance(enabled: enabled, message: msg);
  }
}

/// 远端应用内公告（支持顶部胶囊与弹窗公告）。
class AppAnnouncement {
  const AppAnnouncement({
    required this.id,
    required this.title,
    required this.content,
    this.style = 'banner',
    this.placement = 'capsule_top',
    this.priority = 0,
    this.enabled = true,
    this.until,
    this.actionUrl,
    this.actionLabel,
    this.autoDismissMs,
    this.icon,
    this.showProgress = false,
  });

  final String id;
  final String title;
  final String content;

  /// `'banner'`（顶部胶囊/卡片）或 `'dialog'`（启动弹窗）。
  final String style;

  /// 服务端标准位置字段：`'capsule_top'` | `'dialog'`。
  final String placement;
  final int priority;
  final bool enabled;
  final DateTime? until;
  final String? actionUrl;
  final String? actionLabel;
  final int? autoDismissMs;
  final String? icon;
  final bool showProgress;

  bool get isDialog => style == 'dialog' || placement == 'dialog';

  bool isActiveAt(DateTime now) {
    if (!enabled) return false;
    if (title.trim().isEmpty && content.trim().isEmpty) return false;
    final u = until;
    if (u != null && !now.isBefore(u)) return false;
    return true;
  }

  static AppAnnouncement? tryParse(Object? raw) {
    if (raw is! Map) return null;
    final m = <String, dynamic>{for (final e in raw.entries) '${e.key}': e.value};
    final title = (m['title'] is String ? m['title'] as String : '').trim();
    final bodyRaw = m['content'] ?? m['message'] ?? m['body'];
    final content = (bodyRaw is String ? bodyRaw : '').trim();
    if (title.isEmpty && content.isEmpty) return null;

    final enabledRaw = m['enabled'];
    final enabled = enabledRaw == null
        ? true
        : (enabledRaw == true || enabledRaw == 1 || enabledRaw == 'true');

    final styleRaw = m['placement'] ?? m['style'] ?? m['type'] ?? m['display_type'];
    final normalizedStyle = (styleRaw is String ? styleRaw.trim().toLowerCase() : '');
    final isDialogMode = normalizedStyle == 'dialog' || normalizedStyle == 'modal' || normalizedStyle == 'popup';
    final style = isDialogMode ? 'dialog' : 'banner';
    final placement = isDialogMode ? 'dialog' : 'capsule_top';

    final priRaw = m['priority'];
    final priority = switch (priRaw) {
      int i => i,
      num n => n.toInt(),
      String s => int.tryParse(s.trim()) ?? 0,
      _ => 0,
    };

    DateTime? until;
    final untilRaw = m['until'] ?? m['expires_at'] ?? m['end_at'];
    if (untilRaw is String && untilRaw.trim().isNotEmpty) {
      until = DateTime.tryParse(untilRaw.trim());
    }

    String? actionUrl;
    final urlRaw = m['action_url'] ?? m['actionUrl'] ?? m['url'];
    if (urlRaw is String) {
      final u = urlRaw.trim();
      if (u.startsWith('https://') || u.startsWith('http://')) {
        actionUrl = u;
      }
    }

    final labelRaw = m['action_label'] ?? m['actionLabel'];
    final actionLabel = (labelRaw is String && labelRaw.trim().isNotEmpty) ? labelRaw.trim() : null;

    int? autoDismissMs;
    final dismissRaw = m['auto_dismiss_ms'] ?? m['autoDismissMs'];
    final dismissParsed = switch (dismissRaw) {
      int i => i,
      num n => n.toInt(),
      String s => int.tryParse(s.trim()),
      _ => null,
    };
    if (dismissParsed != null && dismissParsed >= 2000 && dismissParsed <= 30000) {
      autoDismissMs = dismissParsed;
    }

    final iconRaw = m['icon'];
    final icon = (iconRaw is String && iconRaw.trim().isNotEmpty) ? iconRaw.trim().toLowerCase() : null;

    final spRaw = m['show_progress'] ?? m['showProgress'];
    final showProgress = spRaw == true || spRaw == 1 || spRaw == 'true';

    final rawId = m['id'];
    final parsedId = rawId == null ? '' : '$rawId'.trim();
    final id = parsedId.isNotEmpty ? parsedId : '$title|$content';

    return AppAnnouncement(
      id: id,
      title: title,
      content: content,
      style: style,
      placement: placement,
      priority: priority,
      enabled: enabled,
      until: until,
      actionUrl: actionUrl,
      actionLabel: actionLabel,
      autoDismissMs: autoDismissMs,
      icon: icon,
      showProgress: showProgress,
    );
  }
}

/// 远端更新清单（兼容旧版清单与流年 App 更新服务 bootstrap 元数据）。
class UpdateManifest {
  const UpdateManifest({
    required this.versionName,
    required this.versionCode,
    required this.apkUrl,
    required this.sha256,
    required this.size,
    required this.notes,
    this.publishedAt,
    this.apkShareUrl,
    this.isForced = false,
    this.pinned = false,
    this.sameVersionRebuild = false,
    this.minOsVersion,
    this.channel,
    this.releaseId,
    this.storeUrl,
  });

  final String versionName;
  final int versionCode;

  /// APK 下载入口（流年更新服务直链 `/api/v1/app/download/{id}` 或网盘永久直链）。
  final String apkUrl;

  /// 可选：分享/详情页短链，供浏览器回退。
  final String? apkShareUrl;

  final String sha256;
  final int size;
  final String notes;
  final DateTime? publishedAt;
  final bool isForced;
  final bool pinned;
  final bool sameVersionRebuild;
  final String? minOsVersion;
  final String? channel;
  final int? releaseId;
  final String? storeUrl;

  /// 宽容解析（旧版 manifest 格式）；缺必填字段返回 null。
  static UpdateManifest? tryParse(Object? raw) {
    if (raw is! Map) return null;
    final m = <String, dynamic>{for (final e in raw.entries) '${e.key}': e.value};
    final name = m['versionName'];
    final code = m['versionCode'];
    final url = m['apkUrl'];
    final sha = m['sha256'];
    final size = m['size'];
    if (name is! String || name.trim().isEmpty) return null;
    final vc = _parseInt(code);
    if (vc == null || vc <= 0) return null;
    if (url is! String || !_isHttpUrl(url)) return null;
    final hex = _normalizeSha256(sha);
    if (hex == null) return null;
    final sz = _parseInt(size);
    if (sz == null || sz <= 0) return null;
    final notes = m['notes'] is String ? (m['notes'] as String) : '';
    DateTime? published;
    final pa = m['publishedAt'];
    if (pa is String && pa.trim().isNotEmpty) published = DateTime.tryParse(pa.trim());
    String? share;
    final su = m['apkShareUrl'];
    if (su is String && _isHttpUrl(su)) {
      share = su.trim();
    }
    String? minOs;
    final mo = m['minOsVersion'] ?? m['min_os_version'];
    if (mo is String && mo.trim().isNotEmpty) minOs = mo.trim();
    String? ch;
    final chRaw = m['channel'];
    if (chRaw is String && chRaw.trim().isNotEmpty) ch = chRaw.trim();
    String? store;
    final stRaw = m['storeUrl'] ?? m['store_url'];
    if (stRaw is String && _isHttpUrl(stRaw)) store = stRaw.trim();
    return UpdateManifest(
      versionName: name.trim(),
      versionCode: vc,
      apkUrl: url.trim(),
      sha256: hex,
      size: sz,
      notes: notes.trim(),
      publishedAt: published,
      apkShareUrl: share,
      isForced: m['isForced'] == true || m['is_forced'] == true,
      pinned: m['pinned'] == true,
      sameVersionRebuild: m['sameVersionRebuild'] == true || m['same_version_rebuild'] == true,
      minOsVersion: minOs,
      channel: ch,
      releaseId: _parseInt(m['releaseId'] ?? m['release_id']),
      storeUrl: store,
    );
  }

  Map<String, dynamic> toJson() => {
        'versionName': versionName,
        'versionCode': versionCode,
        'apkUrl': apkUrl,
        'sha256': sha256,
        'size': size,
        'notes': notes,
        if (publishedAt != null) 'publishedAt': publishedAt!.toIso8601String(),
        if (apkShareUrl != null) 'apkShareUrl': apkShareUrl,
        if (isForced) 'isForced': true,
        if (pinned) 'pinned': true,
        if (sameVersionRebuild) 'sameVersionRebuild': true,
        if (minOsVersion != null) 'minOsVersion': minOsVersion,
        if (channel != null) 'channel': channel,
        if (releaseId != null) 'releaseId': releaseId,
        if (storeUrl != null) 'storeUrl': storeUrl,
      };

  static int? _parseInt(Object? raw) => switch (raw) {
        int i => i,
        num n => n.toInt(),
        String s => int.tryParse(s.trim()),
        _ => null,
      };

  static bool _isHttpUrl(String u) {
    final t = u.trim();
    return t.startsWith('https://') || t.startsWith('http://');
  }

  static String? _normalizeSha256(Object? raw) {
    if (raw is! String) return null;
    final hex = raw.trim().toLowerCase().replaceAll(RegExp(r'[^0-9a-f]'), '');
    return hex.length == 64 ? hex : null;
  }

  bool isNewerThan(int currentVersionCode) => versionCode > currentVersionCode;

  /// 是否比本机更新。
  ///
  /// 1. **优先 versionName**（1.3.x → 12300+patch）：Flutter `--split-per-abi` 会给
  ///    arm64 加上 2000（12311→14311），若只用 versionCode 会把「清单 12312」判成
  ///    不如本机，永远「已是最新」。
  /// 2. 再比清单 versionCode 与本机 buildNumber；并尝试剥掉 1000/2000/3000 的 ABI 偏移。
  bool isNewerThanApp({required int currentCode, required String currentName}) {
    final curName = _encodeName(currentName);
    final remoteName = _encodeName(versionName);
    // versionName 是主判据，可免疫 Flutter split-per-abi 的 +1000/+2000/+3000。
    if (curName != null && remoteName != null) {
      return remoteName > curName;
    }
    if (versionCode > currentCode) return true;
    // 名字解析失败时，尝试剥掉 ABI 偏移再比。
    for (final abi in const [1, 2, 3]) {
      final base = currentCode - abi * 1000;
      if (base >= 10000 && versionCode > base) return true;
    }
    return false;
  }

  /// 综合服务端钉选、同版本重包与强更策略，判定是否应向当前设备提示更新。
  bool shouldOfferUpdate({
    required int currentCode,
    required String currentName,
    bool serverHasUpdate = true,
  }) {
    if (!serverHasUpdate && !isForced) return false;
    if (sameVersionRebuild) return true;
    if (pinned) {
      final curN = _encodeName(currentName);
      final remN = _encodeName(versionName);
      if (curN != null && remN != null) return remN != curN;
      int baseCode(int c) {
        for (final abi in const [1, 2, 3]) {
          final b = c - abi * 1000;
          if (b >= 10000 && (c % 1000 == b % 1000)) return b;
        }
        return c;
      }
      return baseCode(versionCode) != baseCode(currentCode);
    }
    return isNewerThanApp(currentCode: currentCode, currentName: currentName);
  }

  /// 与 [encodeVersionCode] 一致：1.3.x 用 12300+patch。
  static int? _encodeName(String name) {
    final m = RegExp(r'^(\d+)\.(\d+)\.(\d+)').firstMatch(name.trim());
    if (m == null) return null;
    final major = int.parse(m[1]!);
    final minor = int.parse(m[2]!);
    final patch = int.parse(m[3]!);
    if (major == 1 && minor == 3) return 12300 + patch;
    return major * 10000 + minor * 100 + patch;
  }

  String get sizeLabel {
    if (size >= 1024 * 1024) return '${(size / (1024 * 1024)).toStringAsFixed(1)} MB';
    if (size >= 1024) return '${(size / 1024).toStringAsFixed(0)} KB';
    return '$size B';
  }
}

/// 远端功能特性开关（`data.config.features`）。
class BootstrapFeatures {
  const BootstrapFeatures({
    this.autoCheckUpdate = true,
    this.diagnosticUpload = true,
  });

  final bool autoCheckUpdate;
  final bool diagnosticUpload;

  static BootstrapFeatures tryParse(Object? raw) {
    if (raw is! Map) return const BootstrapFeatures();
    bool flag(String k, bool def) {
      final v = raw[k];
      if (v is bool) return v;
      if (v is num) return v != 0;
      if (v is String) {
        final t = v.trim().toLowerCase();
        if (t == 'true' || t == '1') return true;
        if (t == 'false' || t == '0') return false;
      }
      return def;
    }

    return BootstrapFeatures(
      autoCheckUpdate: flag('auto_check_update', true),
      diagnosticUpload: flag('diagnostic_upload', true),
    );
  }
}

/// Link 盾下发配置（`data.link.gate`）。
class LinkGateBootstrap {
  const LinkGateBootstrap({
    this.enabled = false,
    this.embedPage,
    this.embedRev,
    this.defaultScope = 'auth:login',
  });

  final bool enabled;
  final String? embedPage;
  final String? embedRev;
  final String defaultScope;

  static LinkGateBootstrap tryParse(Object? raw) {
    if (raw is! Map) return const LinkGateBootstrap();
    final en = raw['enabled'] == true || raw['enabled'] == 1 || raw['enabled'] == 'true';
    final ep = raw['embed_page'] is String ? (raw['embed_page'] as String).trim() : '';
    final rev = raw['embed_rev']?.toString().trim() ?? '';
    final scope = raw['default_scope'] is String && (raw['default_scope'] as String).trim().isNotEmpty
        ? (raw['default_scope'] as String).trim()
        : 'auth:login';
    return LinkGateBootstrap(
      enabled: en,
      embedPage: (ep.startsWith('https://') || ep.startsWith('http://')) ? ep : null,
      embedRev: rev.isNotEmpty ? rev : null,
      defaultScope: scope,
    );
  }
}

/// Link 统计下发配置（`data.link.analytics`）。
class LinkAnalyticsBootstrap {
  const LinkAnalyticsBootstrap({
    this.enabled = true,
    this.mode = 'proxy',
    this.proxyEndpoint,
  });

  final bool enabled;
  final String mode;
  final String? proxyEndpoint;

  static LinkAnalyticsBootstrap tryParse(Object? raw) {
    if (raw is! Map) return const LinkAnalyticsBootstrap();
    final enRaw = raw['enabled'];
    final en = enRaw == null ? true : (enRaw == true || enRaw == 1 || enRaw == 'true');
    final mode = (raw['mode'] is String && (raw['mode'] as String).trim().isNotEmpty)
        ? (raw['mode'] as String).trim().toLowerCase()
        : 'proxy';
    final ep = raw['proxy_endpoint'] is String ? (raw['proxy_endpoint'] as String).trim() : '';
    return LinkAnalyticsBootstrap(
      enabled: en,
      mode: mode,
      proxyEndpoint: ep.startsWith('https://app.liunianai.cn/') ? ep : null,
    );
  }
}

/// 流年 App 更新服务 `GET /api/v1/app/bootstrap` 响应模型。
class BootstrapPayload {
  const BootstrapPayload({
    required this.hasUpdate,
    required this.forceUpdate,
    required this.autoCheckEnabled,
    required this.maintenance,
    required this.announcements,
    this.manifest,
    this.updateMessage,
    this.oemRulesJson,
    this.appCompatRulesJson,
    this.features = const BootstrapFeatures(),
    this.linkGate = const LinkGateBootstrap(),
    this.linkAnalytics = const LinkAnalyticsBootstrap(),
    this.feedbackUrl,
    this.feedbackLabel,
    this.gateFeedbackRequired = false,
  });

  final bool hasUpdate;
  final bool forceUpdate;
  final bool autoCheckEnabled;
  final AppMaintenance maintenance;
  final List<AppAnnouncement> announcements;
  final UpdateManifest? manifest;
  final String? updateMessage;
  final String? oemRulesJson;
  final String? appCompatRulesJson;
  final BootstrapFeatures features;
  final LinkGateBootstrap linkGate;
  final LinkAnalyticsBootstrap linkAnalytics;
  final String? feedbackUrl;
  final String? feedbackLabel;
  final bool gateFeedbackRequired;

  static BootstrapPayload? tryParse(Object? raw, {DateTime? now}) {
    if (raw is! Map) return null;
    if (raw['ok'] != true) return null;
    final dataRaw = raw['data'];
    if (dataRaw is! Map) return null;
    final data = <String, dynamic>{for (final e in dataRaw.entries) '${e.key}': e.value};

    final cfgRaw = data['config'];
    final cfg = cfgRaw is Map ? <String, dynamic>{for (final e in cfgRaw.entries) '${e.key}': e.value} : const <String, dynamic>{};
    final parsedFeatures = BootstrapFeatures.tryParse(cfg['features']);
    final autoCheckEnabled = parsedFeatures.autoCheckUpdate;

    final linkRaw = data['link'];
    final linkMap = linkRaw is Map
        ? <String, dynamic>{for (final e in linkRaw.entries) '${e.key}': e.value}
        : const <String, dynamic>{};
    final linkGate = LinkGateBootstrap.tryParse(linkMap['gate']);
    final linkAnalytics = LinkAnalyticsBootstrap.tryParse(linkMap['analytics']);

    final maintenance = AppMaintenance.tryParse(data['maintenance'] ?? cfg['maintenance']);

    final ts = now ?? DateTime.now();
    final anns = <AppAnnouncement>[];
    final annRaw = data['announcements'];
    if (annRaw is List) {
      for (final item in annRaw) {
        final parsed = AppAnnouncement.tryParse(item);
        if (parsed != null && parsed.isActiveAt(ts)) {
          anns.add(parsed);
        }
      }
      anns.sort((a, b) => b.priority.compareTo(a.priority));
    }

    final updRaw = data['update'];
    final upd = updRaw is Map
        ? <String, dynamic>{for (final e in updRaw.entries) '${e.key}': e.value}
        : const <String, dynamic>{};

    final serverForce = data['force_update'] == true || upd['is_forced'] == true;
    final rawHasUpdate = upd['has_update'] == true;
    final msg = upd['message'] is String ? (upd['message'] as String).trim() : null;

    UpdateManifest? manifest;
    var effectiveHasUpdate = rawHasUpdate;
    if (upd.isNotEmpty && (rawHasUpdate || serverForce)) {
      final vName = upd['version_name'];
      final vCode = UpdateManifest._parseInt(upd['version_code']);
      final url = upd['download_url'];
      final sha = UpdateManifest._normalizeSha256(upd['sha256']);
      final size = UpdateManifest._parseInt(upd['file_size']);
      final storeUrl = upd['store_url'] is String && UpdateManifest._isHttpUrl(upd['store_url'] as String)
          ? (upd['store_url'] as String).trim()
          : null;

      if (vName is String &&
          vName.trim().isNotEmpty &&
          vCode != null &&
          vCode > 0 &&
          url is String &&
          UpdateManifest._isHttpUrl(url) &&
          sha != null &&
          size != null &&
          size > 0) {
        DateTime? published;
        final pa = upd['published_at'];
        if (pa is String && pa.trim().isNotEmpty) {
          published = DateTime.tryParse(pa.trim());
        }
        final minOs = upd['min_os_version'] is String && (upd['min_os_version'] as String).trim().isNotEmpty
            ? (upd['min_os_version'] as String).trim()
            : null;
        final channel = upd['channel'] is String && (upd['channel'] as String).trim().isNotEmpty
            ? (upd['channel'] as String).trim()
            : null;

        manifest = UpdateManifest(
          versionName: vName.trim(),
          versionCode: vCode,
          apkUrl: url.trim(),
          sha256: sha,
          size: size,
          notes: upd['changelog'] is String ? (upd['changelog'] as String).trim() : '',
          publishedAt: published,
          apkShareUrl: storeUrl ?? kUpdateDownloadPageUrl,
          isForced: serverForce,
          pinned: upd['pinned'] == true,
          sameVersionRebuild: upd['same_version_rebuild'] == true,
          minOsVersion: minOs,
          channel: channel,
          releaseId: UpdateManifest._parseInt(upd['release_id']),
          storeUrl: storeUrl,
        );
      } else {
        // 下载元数据或 SHA-256 缺失/不合法时绝不允许降级安装未校验安装包。
        manifest = null;
        effectiveHasUpdate = false;
      }
    }

    final customRaw = cfg['custom'];
    String? oemRulesJson;
    String? appCompatRulesJson;
    String? feedbackUrl;
    String? feedbackLabel;
    var gateFeedbackRequired = false;
    if (customRaw is Map) {
      final rawRules = customRaw['oem_rules'];
      if (rawRules is Map) {
        oemRulesJson = jsonEncode(rawRules);
      } else if (rawRules is String && rawRules.trim().startsWith('{')) {
        oemRulesJson = rawRules.trim();
      }
      final rawAppRules = customRaw['app_compat_rules'];
      if (rawAppRules is Map) {
        appCompatRulesJson = jsonEncode(rawAppRules);
      } else if (rawAppRules is String && rawAppRules.trim().startsWith('{')) {
        appCompatRulesJson = rawAppRules.trim();
      }
      final fbUrlRaw = customRaw['feedback_url'];
      if (fbUrlRaw is String && UpdateManifest._isHttpUrl(fbUrlRaw)) {
        feedbackUrl = fbUrlRaw.trim();
      }
      final fbLabelRaw = customRaw['feedback_label'];
      if (fbLabelRaw is String && fbLabelRaw.trim().isNotEmpty) {
        feedbackLabel = fbLabelRaw.trim();
      }
      final gateReqRaw = customRaw['gate_feedback_required'];
      gateFeedbackRequired = gateReqRaw == true || gateReqRaw == 1 || gateReqRaw == 'true';
    }

    return BootstrapPayload(
      hasUpdate: effectiveHasUpdate && manifest != null,
      forceUpdate: serverForce && manifest != null,
      autoCheckEnabled: autoCheckEnabled,
      maintenance: maintenance,
      announcements: List<AppAnnouncement>.unmodifiable(anns),
      manifest: manifest,
      updateMessage: msg?.isEmpty == true ? null : msg,
      oemRulesJson: oemRulesJson,
      appCompatRulesJson: appCompatRulesJson,
      features: parsedFeatures,
      linkGate: linkGate,
      linkAnalytics: linkAnalytics,
      feedbackUrl: feedbackUrl,
      feedbackLabel: feedbackLabel,
      gateFeedbackRequired: gateFeedbackRequired,
    );
  }
}
