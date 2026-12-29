import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

import '../models/app_info.dart';
import 'clone_enumeration.dart';

enum MockResult { ok, notMockApp, error }

/// 工作资料状态。
enum WorkState {
  /// 尚未检测
  unknown,

  /// Alter Ego 创建的工作资料可用
  ready,

  /// 工作资料存在但“工作应用”被关闭
  paused,

  /// 尚未创建
  none,

  /// 已存在其他软件 / 公司 / 系统（如三星安全文件夹）创建的工作资料（Android 只允许一个）
  foreign,

  /// 设备不支持工作资料
  unsupported,

  /// 当前实例运行在工作资料内
  inside,
}

class WorkProfileStatus {
  const WorkProfileStatus({
    this.state = WorkState.unknown,
    this.provisioningAllowed = false,
    this.xspace = false,
    this.rom = '',
    this.romLabel = '',
    this.romNote = '',
    this.sdk = 0,
    this.linked = true,
    this.canInteract = true,
    this.canRequestInteract = false,
  });
  final WorkState state;
  final bool provisioningAllowed;

  /// 系统自带的“应用双开 / 分身”空间存在（它不是工作资料，Alter Ego 不会使用它）。
  final bool xspace;

  /// ROM 标识：hyperos / miui / harmony / emui / magicos / coloros / oxygenos / originos / funtouch / oneui / stock …
  final String rom;
  final String romLabel;

  /// 该 ROM 关于工作资料的已知限制说明。
  final String romNote;
  final int sdk;

  /// 跨资料操作通道是否可用（已授权 interact-across-profiles 且可启动 ProfileOp）。
  final bool linked;

  /// API 30+ CrossProfileApps.canInteractAcrossProfiles
  final bool canInteract;

  /// 系统是否提供授权页（canRequestInteractAcrossProfiles）
  final bool canRequestInteract;

  bool get isMiui => rom == 'hyperos' || rom == 'miui';

  static WorkProfileStatus fromMap(Map? m) => m == null
      ? const WorkProfileStatus(state: WorkState.unsupported)
      : WorkProfileStatus(
          state: WorkState.values.where((s) => s.name == m['state']).firstOrNull ?? WorkState.unsupported,
          provisioningAllowed: m['provisioningAllowed'] == true,
          xspace: m['xspace'] == true,
          rom: m['rom'] is String ? m['rom'] as String : '',
          romLabel: m['romLabel'] is String ? m['romLabel'] as String : '',
          romNote: m['romNote'] is String ? m['romNote'] as String : '',
          sdk: (m['sdk'] as num?)?.toInt() ?? 0,
          linked: m['linked'] != false,
          canInteract: m['canInteract'] != false,
          canRequestInteract: m['canRequestInteract'] == true,
        );
}

/// 固定快捷方式请求结果。
class PinResponse {
  const PinResponse(this.result, this.sid, this.rom);

  /// 'requested' | 'exists' | 'perm_denied' | 'unsupported' | 'no_profile' | 'error'
  final String result;
  final String sid;
  final String rom;
}

class UsageInfo {
  const UsageInfo(this.foregroundMs, this.lastUsedMs, [this.label = '']);
  final int foregroundMs;
  final int lastUsedMs;
  final String label;
}

/// 与 Android 原生层（MainActivity.kt）通信。所有调用在非 Android 平台安全降级。
class NativeBridge {
  NativeBridge._();
  static const _ch = MethodChannel('parallel_space/native');

  @visibleForTesting
  static bool? debugIsAndroid;
  static bool get _android => debugIsAndroid ?? (!kIsWeb && defaultTargetPlatform == TargetPlatform.android);
  static bool get isAndroid => _android;

  static Future<T?> _call<T>(String m, [Object? args]) async {
    if (!_android) return null;
    try {
      return await _ch.invokeMethod<T>(m, args);
    } on PlatformException {
      return null;
    } on MissingPluginException {
      return null;
    }
  }

  static void Function(Map<String, dynamic> state)? onJoystickChanged;
  static void Function(Map<String, dynamic> state)? onRoutePlaybackChanged;

  /// 原生 → Dart 事件。
  static void listen({
    required void Function(String cloneId) onOpenClone,
    VoidCallback? onMockChanged,
    void Function(String sid)? onPinned,
    void Function(bool overlay, bool accessibility)? onPermChanged,
    void Function(String pkg)? onOpenVault,
    void Function(String? installPath)? onOpenUpdate,
    void Function(bool onlyInClone)? onToolboxScopeChanged,
  }) {
    _ch.setMethodCallHandler((call) async {
      if (call.method == 'openClone' && call.arguments is String) onOpenClone(call.arguments as String);
      if (call.method == 'mockChanged') onMockChanged?.call();
      if (call.method == 'joystickChanged' && call.arguments is Map) {
        onJoystickChanged?.call(Map<String, dynamic>.from(call.arguments as Map));
      }
      if (call.method == 'routePlaybackChanged' && call.arguments is Map) {
        onRoutePlaybackChanged?.call(Map<String, dynamic>.from(call.arguments as Map));
      }
      if (call.method == 'a11yShizukuResult') onShizukuResult?.call(call.arguments?.toString() ?? 'error');
      if (call.method == 'mockShizukuResult') onMockShizukuResult?.call(call.arguments?.toString() ?? 'error');
      if (call.method == 'shizukuClonePerm') onShizukuClonePerm?.call(call.arguments?.toString() ?? 'error');
      if (call.method == 'wirelessAdbChanged' && call.arguments is Map) {
        onWirelessAdbChanged?.call(Map<String, dynamic>.from(call.arguments as Map));
      }
      if (call.method == 'pinResult' && call.arguments is String) onPinned?.call(call.arguments as String);
      if (call.method == 'permPossiblyChanged' && call.arguments is Map) {
        final m = call.arguments as Map;
        onPermChanged?.call(m['overlay'] == true, m['accessibility'] == true);
      }
      if (call.method == 'openVault') {
        final m = call.arguments;
        final pkg = m is Map && m['pkg'] is String ? m['pkg'] as String : '';
        onOpenVault?.call(pkg);
      }
      if (call.method == 'openUpdate') {
        final m = call.arguments;
        final p = m is Map && m['installPath'] is String ? (m['installPath'] as String) : null;
        onOpenUpdate?.call(p != null && p.isNotEmpty ? p : null);
      }
      if (call.method == 'toolboxScopeChanged' && call.arguments is bool) {
        onToolboxScopeChanged?.call(call.arguments as bool);
      }
    });
  }

  static Future<String?> launchCloneId() => _call<String>('getLaunchCloneId');

  /// 冷启动时是否要打开密码本（工具箱「去密码本添加」）。
  static Future<Map?> launchVault() => _call<Map>('getLaunchVault');

  /// 冷启动 / 从通知点回时是否需要打开更新面板或直接安装已校验 APK。
  static Future<Map?> launchUpdateAction() => _call<Map>('getLaunchUpdateAction');

  // ---------------- 桌面快捷方式 ----------------
  static Future<PinResponse> pinShortcut({
    required String id,
    required String pkg,
    required String label,
    bool force = false,
  }) async {
    final m = await _call<Map>('pinShortcut', {'id': id, 'pkg': pkg, 'label': label, 'force': force});
    if (m == null) return PinResponse(_android ? 'error' : 'unsupported', '', '');
    return PinResponse('${m['r'] ?? 'error'}', '${m['sid'] ?? ''}', '${m['rom'] ?? ''}');
  }

  /// 旧式 INSTALL_SHORTCUT 广播（部分国产启动器仍支持；无法确认结果）。
  static Future<bool> pinLegacy({required String id, required String pkg, required String label}) async =>
      await _call<String>('pinLegacy', {'id': id, 'pkg': pkg, 'label': label}) == 'sent';

  static Future<bool> isPinned(String sid) async => await _call<bool>('isPinned', {'sid': sid}) ?? false;

  // ---------------- 厂商适配 ----------------
  /// 打开本 ROM 的“桌面快捷方式”权限页（找不到时回退到应用详情）。'rom' | 'details' | 'error'
  static Future<String> openShortcutPermission() async => await _call<String>('openShortcutPermission') ?? 'error';

  /// 打开自启动 / 后台运行管理页。
  static Future<String> cameraSelfTest() async => await _call<String>('cameraSelfTest') ?? '自检失败';
  static Future<String> cameraDiagLog() async => await _call<String>('cameraDiagLog') ?? '';
  static Future<void> clearCameraDiag() async => _call<bool>('clearCameraDiag');

  static Future<String> openAutoStart() async => await _call<String>('openAutoStart') ?? 'error';

  /// 请求忽略电池优化。'ok'（已豁免）| 'requested' | 'error'
  static Future<String> requestIgnoreBattery() async => await _call<String>('requestIgnoreBattery') ?? 'error';

  static Future<bool> isIgnoringBattery() async => await _call<bool>('isIgnoringBattery') ?? false;

  /// ROM 信息：rom、romLabel、shortcutPerm（true/false/null）、hasAutoStart。
  static Future<Map> romInfo() async => await _call<Map>('romInfo') ?? const {};

  // ---------------- 虚拟定位 ----------------
  static void Function(String r)? onMockShizukuResult;

  static Future<MockResult> startMock(
    double lat,
    double lng, {
    double? altitude,
    double? accuracy,
    double? jitterMeters,
  }) async {
    final r = await _call<String>('startMock', {
      'lat': lat,
      'lng': lng,
      'altitude': ?altitude,
      'accuracy': ?accuracy,
      'jitterMeters': ?jitterMeters,
    });
    return switch (r) { 'ok' => MockResult.ok, 'not_mock_app' => MockResult.notMockApp, _ => MockResult.error };
  }

  /// 服务运行中时仅更新坐标与高级参数（不重建测试 Provider）。
  static Future<void> updateMock(
    double lat,
    double lng, {
    double bearing = 0,
    double speed = 0,
    double? altitude,
    double? accuracy,
    double? jitterMeters,
  }) =>
      _call('updateMock', {
        'lat': lat,
        'lng': lng,
        'bearing': bearing,
        'speed': speed,
        'altitude': ?altitude,
        'accuracy': ?accuracy,
        'jitterMeters': ?jitterMeters,
      });

  static Future<void> stopMock() => _call('stopMock');
  static Future<bool> isMocking() async => await _call<bool>('isMocking') ?? false;
  static Future<void> openDevSettings() => _call('openDevSettings');
  static Future<void> openLocationSettings() => _call('openLocationSettings');

  static Future<Map<String, dynamic>> getMockEnvStatus() async {
    final m = await _call<Map>('getMockEnvStatus');
    return m == null ? const {} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> verifyMockLocation(double lat, double lng) async {
    final m = await _call<Map>('verifyMockLocation', {'lat': lat, 'lng': lng});
    return m == null ? const {'verdict': 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<String> grantMockShizuku() async => await _call<String>('grantMockShizuku') ?? 'error';
  static Future<String> grantMockRoot() async => await _call<String>('grantMockRoot') ?? 'error';

  static Future<Map<String, dynamic>> getCurrentLocation({bool requestPermission = true}) async {
    final m = await _call<Map>('getCurrentLocation', {'requestPermission': requestPermission});
    return m == null ? const {'r': 'unavailable'} : Map<String, dynamic>.from(m);
  }

  static Future<List<Map<String, dynamic>>> geocodeSearch(String query) async {
    final l = await _call<List>('geocodeSearch', {'query': query});
    if (l == null) return const [];
    return [
      for (final e in l)
        if (e is Map) Map<String, dynamic>.from(e),
    ];
  }

  static Future<String?> reverseGeocode(double lat, double lng) async {
    final s = await _call<String>('reverseGeocode', {'lat': lat, 'lng': lng});
    return (s != null && s.trim().isNotEmpty) ? s.trim() : null;
  }

  static Future<bool> setCloneLocation({
    required String pkg,
    required int userId,
    required bool enabled,
    required double lat,
    required double lng,
    double bearing = 0,
    double speed = 0,
    double? accuracy,
    double? altitude,
    double? jitterMeters,
    bool? isolateSideChannels,
  }) async {
    final r = await _call<String>('setCloneLocation', {
      'pkg': pkg,
      'userId': userId,
      'enabled': enabled,
      'lat': lat,
      'lng': lng,
      'bearing': bearing,
      'speed': speed,
      'accuracy': ?accuracy,
      'altitude': ?altitude,
      'jitterMeters': ?jitterMeters,
      'isolateSideChannels': ?isolateSideChannels,
    });
    return r == 'ok';
  }

  static Future<String> startLocationJoystick({
    required String mode,
    String pkg = '',
    int userId = 0,
    required String label,
    required double lat,
    required double lng,
    double altitude = 35.0,
    double accuracy = 5.0,
    double jitterMeters = 0.0,
    bool isolateSideChannels = true,
    int speedPreset = 0,
  }) async {
    final r = await _call<String>('startLocationJoystick', {
      'mode': mode,
      'pkg': pkg,
      'userId': userId,
      'label': label,
      'lat': lat,
      'lng': lng,
      'altitude': altitude,
      'accuracy': accuracy,
      'jitterMeters': jitterMeters,
      'isolateSideChannels': isolateSideChannels,
      'speedPreset': speedPreset,
    });
    return r ?? 'error';
  }

  static Future<bool> stopLocationJoystick() async {
    final r = await _call<String>('stopLocationJoystick');
    return r == 'ok';
  }

  static Future<Map<String, dynamic>> getLocationJoystickState() async {
    final m = await _call<Map>('getLocationJoystickState');
    return m == null ? const {'running': false} : Map<String, dynamic>.from(m);
  }

  /// P2 原生前台保活路线模拟；未实现或非 Android 返回 null，由 Dart 侧回退驱动。
  static Future<String?> startNativeRoute({
    required String mode,
    required String cloneUid,
    String pkg = '',
    int userId = 0,
    required String routeId,
    required String routeName,
    required List<dynamic> points,
    List<double>? altitudes,
    bool loop = false,
    double baseSpeedMps = 1.4,
    double speedMultiplier = 1.0,
    bool realisticPhysics = true,
    double altitude = 35.0,
    double accuracy = 5.0,
    double jitterMeters = 0.0,
    bool isolateSideChannels = true,
  }) async {
    return _call<String>('startRoutePlayback', {
      'mode': mode,
      'cloneUid': cloneUid,
      'pkg': pkg,
      'userId': userId,
      'routeId': routeId,
      'routeName': routeName,
      'lats': [for (final p in points) (p.lat as num).toDouble()],
      'lngs': [for (final p in points) (p.lng as num).toDouble()],
      if (altitudes != null && altitudes.length == points.length) 'alts': altitudes,
      'loop': loop,
      'baseSpeedMps': baseSpeedMps,
      'speedMultiplier': speedMultiplier,
      'realisticPhysics': realisticPhysics,
      'altitude': altitude,
      'accuracy': accuracy,
      'jitterMeters': jitterMeters,
      'isolateSideChannels': isolateSideChannels,
    });
  }

  static Future<bool> updateRoutePlayback({
    double? baseSpeedMps,
    double? speedMultiplier,
    bool? loop,
    bool? realisticPhysics,
    double? seekProgress,
  }) async {
    final r = await _call<String>('updateRoutePlayback', {
      'baseSpeedMps': ?baseSpeedMps,
      'speedMultiplier': ?speedMultiplier,
      'loop': ?loop,
      'realisticPhysics': ?realisticPhysics,
      'seekProgress': ?seekProgress,
    });
    return r == 'ok';
  }

  static Future<bool> updateLocationParams({
    required String mode,
    String pkg = '',
    int userId = 0,
    double? altitude,
    double? accuracy,
    double? jitterMeters,
    bool? isolateSideChannels,
  }) async {
    final r = await _call<String>('updateLocationParams', {
      'mode': mode,
      'pkg': pkg,
      'userId': userId,
      'altitude': ?altitude,
      'accuracy': ?accuracy,
      'jitterMeters': ?jitterMeters,
      'isolateSideChannels': ?isolateSideChannels,
    });
    return r == 'ok';
  }

  static Future<Map<String, int>> getCloneLocationStats(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('getCloneLocationStats', {'pkg': pkg, 'userId': userId});
    if (m == null) {
      return const {'wifiBlocked': 0, 'cellBlocked': 0, 'locationServed': 0, 'updatedAtMs': 0};
    }
    int asInt(Object? v) => v is num ? v.toInt() : 0;
    return {
      'wifiBlocked': asInt(m['wifiBlocked']),
      'cellBlocked': asInt(m['cellBlocked']),
      'locationServed': asInt(m['locationServed']),
      'updatedAtMs': asInt(m['updatedAtMs']),
    };
  }

  static Future<bool> pauseNativeRoute() async => await _call<String>('pauseRoutePlayback') == 'ok';
  static Future<bool> resumeNativeRoute() async => await _call<String>('resumeRoutePlayback') == 'ok';
  static Future<bool> stopNativeRoute() async => await _call<String>('stopRoutePlayback') == 'ok';

  static Future<Map<String, dynamic>> getRoutePlaybackState() async {
    final m = await _call<Map>('getRoutePlaybackState');
    return m == null ? const {'running': false} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> getCloneLocation(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('getCloneLocation', {'pkg': pkg, 'userId': userId});
    return m == null ? const {'enabled': false} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, Map<String, dynamic>>> listCloneLocations() async {
    final m = await _call<Map>('listCloneLocations');
    if (m == null) return const {};
    return {
      for (final e in m.entries)
        if (e.key is String && e.value is Map) e.key as String: Map<String, dynamic>.from(e.value as Map),
    };
  }

  // ---------------- 工作资料（真实分身） ----------------
  static Future<WorkProfileStatus> workProfileStatus() async => _android
      ? WorkProfileStatus.fromMap(await _call<Map>('workStatus'))
      : const WorkProfileStatus(state: WorkState.unsupported);

  /// 'ok' | 'cancelled' | 'exists' | 'unsupported' | 'not_allowed' | 'foreign' | 'error'
  static Future<String> provisionWorkProfile() async => await _call<String>('provisionWork') ?? 'unsupported';

  /// 工作资料状态 + 其中的应用（state != ready 时应用列表为空，调用方不得据此删除数据）。
  static Future<({WorkProfileStatus status, List<AppInfo> apps})> workSnapshot() async {
    final m = await _call<Map>('listWorkApps');
    final st = _android ? WorkProfileStatus.fromMap(m) : const WorkProfileStatus(state: WorkState.unsupported);
    final raw = m?['apps'];
    return (status: st, apps: <AppInfo>[if (raw is List) ...raw.map(AppInfo.fromMap).nonNulls]);
  }

  static Future<List<AppInfo>> listPersonalApps() async {
    final r = await _call<List>('listPersonalApps');
    return <AppInfo>[if (r != null) ...r.map(AppInfo.fromMap).nonNulls];
  }

  /// 由工作资料中的本 App（资料所有者）复制个人空间已安装应用。'ok' | 'unsupported' | 'not_owner' | 'no_profile' | 'error'
  static Future<String> cloneIntoWork(String pkg) async => await _call<String>('cloneIntoWork', {'pkg': pkg}) ?? 'error';

  /// 静默跑 ProfileOpActivity(SETUP)。返回 {r, detail, canRequest?}。
  static Future<Map<String, dynamic>> repairWorkLink() async {
    final m = await _call<Map>('repairWorkLink');
    if (m == null) return {'r': 'error', 'detail': 'null'};
    return Map<String, dynamic>.from(m);
  }

  /// 打开系统跨资料授权页。'ok' | 'already' | 'unsupported' | 'settings' | 'error…'
  static Future<String> requestInteractAcrossProfiles() async =>
      await _call<String>('requestInteractAcrossProfiles') ?? 'unsupported';

  /// 工作资料内实例：切换到个人空间的 Alter Ego 。
  static Future<String> openPersonalSpace() async => await _call<String>('openPersonalSpace') ?? 'error';

  /// 打开系统中可删除工作资料的设置页。
  static Future<String> openWorkProfileSettings() async => await _call<String>('openWorkProfileSettings') ?? 'error';

  static Future<bool> isInsideWorkProfile() async => await _call<bool>('isInsideWorkProfile') ?? false;

  // -------- 虚拟引擎（NewBlackbox）--------
  static Future<Map<String, dynamic>> virtualStatus() async {
    final m = await _call<Map>('virtualStatus');
    return m == null ? {'available': false} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> virtualGms(
    String pkg, {
    required int userId,
    bool install = false,
  }) async {
    final result = await _call<Map>(
      install ? 'installVirtualGms' : 'virtualGmsStatus',
      {'pkg': pkg, 'userId': userId},
    );
    return result == null ? {'r': 'unavailable'} : Map<String, dynamic>.from(result);
  }

  /// 冷启动失败后再初始化一次引擎，并返回最新状态。
  static Future<Map<String, dynamic>> retryVirtualEngine() async {
    final m = await _call<Map>('retryVirtualEngine');
    return m == null ? {'available': false, 'error': 'retry_unavailable'} : Map<String, dynamic>.from(m);
  }

  /// 引擎列举。通道异常、未就绪、部分 user 失败都不是权威空列表。
  static Future<CloneEnumeration> listVirtualClones() async {
    if (!_android) return const CloneEnumeration(authoritative: false, apps: [], error: 'not_android');
    try {
      final raw = await _ch.invokeMethod<Object?>('listVirtualClones');
      return CloneEnumeration.parse(raw);
    } on PlatformException catch (e) {
      return CloneEnumeration(authoritative: false, apps: const [], error: e.message ?? e.code);
    } on MissingPluginException {
      return const CloneEnumeration(authoritative: false, apps: [], error: 'missing');
    }
  }

  /// 磁盘目录、名称文件或已固定快捷方式里还在的分身身份。读不到就是空，不当成失败。
  static Future<List<Map<String, dynamic>>> recoverableClones() async {
    if (!_android) return const [];
    try {
      final raw = await _ch.invokeMethod<Object?>('recoverableClones');
      if (raw is! List) return const [];
      return [
        for (final item in raw)
          if (item is Map) Map<String, dynamic>.from(item),
      ];
    } on PlatformException {
      return const [];
    } on MissingPluginException {
      return const [];
    }
  }

  /// userId < 0：新建一个实例（再分身一个）；返回里带 userId。
  static Future<Map<String, dynamic>> cloneVirtual(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('cloneVirtual', {'pkg': pkg, 'userId': userId});
    return m == null ? {'r': 'error'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> launchVirtual(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('launchVirtual', {'pkg': pkg, 'userId': userId});
    return m == null ? {'r': 'error'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> launchVirtualFreeform(
    String pkg, {
    int userId = 0,
    String mode = 'freeform',
  }) async {
    final m = await _call<Map>('launchVirtualFreeform', {
      'pkg': pkg,
      'userId': userId,
      'mode': mode,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  /// 只删除这个实例（userId）下的应用与数据。
  static Future<Map<String, dynamic>> deleteVirtual(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('deleteVirtual', {'pkg': pkg, 'userId': userId});
    return m == null ? {'r': 'error'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> stopVirtual(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('stopVirtual', {'pkg': pkg, 'userId': userId});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<bool> canInstallPackages() async => await _call<bool>('canInstallPackages') ?? true;

  static Future<String> openUnknownAppSources() async => await _call<String>('openUnknownAppSources') ?? 'error';

  static Future<String> installApk(String path) async => await _call<String>('installApk', {'path': path}) ?? 'error';

  // ---------------- 原生后台更新下载 & Cloudflare 加速 ----------------
  static const _updateProgress = EventChannel('parallel_space/update_download_progress');

  static Stream<Map<String, dynamic>> updateDownloadProgress() => _android
      ? _updateProgress.receiveBroadcastStream().map((e) => e is Map ? Map<String, dynamic>.from(e) : <String, dynamic>{})
      : const Stream.empty();

  static Future<Map<String, dynamic>> startUpdateDownload({
    required String url,
    required int versionCode,
    required String versionName,
    required int size,
    required String sha256,
    bool silent = false,
    bool cfAuto = true,
    String cfCustomHost = '',
    int cfThreads = 4,
  }) async {
    final m = await _call<Map>('startUpdateDownload', {
      'url': url,
      'versionCode': versionCode,
      'versionName': versionName,
      'size': size,
      'sha256': sha256,
      'silent': silent,
      'cfAuto': cfAuto,
      'cfCustomHost': cfCustomHost,
      'cfThreads': cfThreads,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<String> cancelUpdateDownload({bool deletePart = false}) async =>
      await _call<String>('cancelUpdateDownload', {'deletePart': deletePart}) ?? 'error';

  static Future<Map<String, dynamic>?> getUpdateDownloadStatusOrNull({
    int? versionCode,
    int? size,
    String? sha256,
  }) async {
    final m = await _call<Map>('getUpdateDownloadStatus', {
      'versionCode': ?versionCode,
      'size': ?size,
      'sha256': ?sha256,
    });
    return m == null ? null : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> getUpdateDownloadStatus({
    int? versionCode,
    int? size,
    String? sha256,
  }) async =>
      await getUpdateDownloadStatusOrNull(
        versionCode: versionCode,
        size: size,
        sha256: sha256,
      ) ??
      const {'state': 'idle'};

  static Future<Map<String, dynamic>> probeCfEdges({
    required String url,
    String customHost = '',
  }) async {
    final m = await _call<Map>('probeCfEdges', {
      'url': url,
      'customHost': customHost,
    });
    return m == null
        ? {'r': _android ? 'error' : 'unsupported', 'edges': const <Object?>[]}
        : Map<String, dynamic>.from(m);
  }

  static Future<bool> isWifiConnected() async => await _call<bool>('isWifiConnected') ?? false;

  /// Link 盾短链：WebView 跟随后返回 JSON 文本；失败返回 null。
  static Future<String?> fetchUpdateManifestViaWeb(String url) async =>
      await _call<String>('fetchUpdateManifestViaWeb', {'url': url});

  /// 删除整个工作资料。'ok' | 'pending' | 'settings'（已打开系统设置）| 'no_profile' | 'error'
  static Future<String> wipeWorkProfile() async => await _call<String>('wipeWorkProfile') ?? 'error';

  /// 从工作资料中移除（隐藏）应用。
  static Future<String> hideWorkApp(String pkg) async => await _call<String>('hideWorkApp', {'pkg': pkg}) ?? 'error';

  static Future<bool> isInWork(String pkg) async => await _call<bool>('isInWork', {'pkg': pkg}) ?? false;

  /// 只在工作资料中启动，绝不回退到个人空间。'ok' | 'not_found' | 'no_profile' | 'paused' | 'suspended' | 'error'
  static Future<String> launchWorkApp(String pkg) async => await _call<String>('launchWorkApp', {'pkg': pkg}) ?? 'error';

  /// 请求系统开启“工作应用”。'ok' | 'requested' | 'unsupported' | 'no_profile' | 'error'
  static Future<String> unpauseWork() async => await _call<String>('unpauseWork') ?? 'error';

  /// 'ok' | 'not_owner' | 'no_profile' | 'unsupported' | 'error'
  static Future<String> setWorkAppSuspended(String pkg, bool suspended) async =>
      await _call<String>('suspendWorkApp', {'pkg': pkg, 'suspended': suspended}) ?? 'unsupported';

  /// 批量获取真实应用图标（PNG，原生层磁盘缓存）。
  static Future<Map<String, Uint8List>> icons(List<String> pkgs, {required bool work, int size = 144}) async {
    final r = await _call<Map>('icons', {'pkgs': pkgs, 'work': work, 'size': size});
    return {
      if (r != null)
        for (final e in r.entries)
          if (e.key is String && e.value is Uint8List) e.key as String: e.value as Uint8List,
    };
  }

  // ---------------- 显示 ----------------
  /// Android 11+：请求最高刷新率。
  static Future<void> requestHighRefreshRate() => _call('highRefreshRate');

  // ---------------- 用量统计 ----------------
  static Future<bool> hasUsageAccess() async => await _call<bool>('hasUsageAccess') ?? false;
  static Future<void> openUsageAccessSettings() => _call('openUsageSettings');

  /// 今日（本地 0 点起）个人空间各应用前台时长。
  static Future<Map<String, UsageInfo>> usageToday() async {
    final r = await _call<Map>('usageToday');
    if (r == null) return const {};
    return {
      for (final e in r.entries)
        if (e.key is String && e.value is Map)
          e.key as String: UsageInfo(
            ((e.value as Map)['fg'] as num?)?.toInt() ?? 0,
            ((e.value as Map)['last'] as num?)?.toInt() ?? 0,
            ((e.value as Map)['label'] as String?) ?? e.key as String,
          ),
    };
  }

  // ---------------- 备份与轨迹文件 ----------------
  /// 'ok' | 'cancelled' | 'error'
  static Future<String> saveFile(String name, String content, {String? mimeType}) async =>
      await _call<String>('saveFile', {
        'name': name,
        'content': content,
        'mimeType': ?mimeType,
      }) ??
      'error';
  static Future<String> shareFile(String name, String content, {String? mimeType}) async =>
      await _call<String>('shareFile', {
        'name': name,
        'content': content,
        'mimeType': ?mimeType,
      }) ??
      'error';

  /// 返回文件内容；取消返回 null。
  static Future<String?> openFile({List<String>? mimeTypes}) =>
      mimeTypes == null ? _call<String>('openFile') : _call<String>('openFile', {'mimeTypes': mimeTypes});

  // ---------------- 桌面小组件 ----------------
  static Future<void> updateWidget(List<Map<String, Object?>> items) => _call('updateWidget', {'items': items});

  // ---------------- 工具箱 / 密码本 / 机型适配 ----------------
  static Future<String> setToolboxEnabled(bool on) async => await _call<String>('setToolboxEnabled', {'on': on}) ?? 'error';

  static Future<String> setToolboxOnlyInClone(bool onlyInClone) async =>
      await _call<String>('setToolboxOnlyInClone', {'onlyInClone': onlyInClone}) ?? 'error';

  static Future<bool> toolboxOnlyInClone() async => await _call<bool>('toolboxOnlyInClone') ?? true;

  static Future<bool?> overlayGranted() => _call<bool>('overlayGranted');

  static Future<String?> toolboxCurrentPackage() => _call<String>('toolboxCurrentPackage');

  /// 当前分身实例 id（w:包名 / w:包名#userId）。
  static Future<String?> toolboxCurrentUid() => _call<String>('toolboxCurrentUid');

  /// 同步分身显示名到原生（快捷方式名、最近任务名）。
  static Future<void> syncCloneNames(List<Map<String, Object?>> items) => _call('syncCloneNames', {'items': items});

  /// 1.3.27 常驻模式：Shizuku 授权的异步结果（ok / denied / error:..）。
  static void Function(String r)? onShizukuResult;

  /// Shizuku 原生克隆引擎权限申请异步结果。
  static void Function(String code)? onShizukuClonePerm;

  /// 内置无线调试 ADB 状态实时变更通知（含通知栏发现端口、配对及连接结果）。
  static void Function(Map<String, dynamic> state)? onWirelessAdbChanged;

  static Future<Map<String, dynamic>> a11yKeepStatus() async {
    final m = await _call<Map>('a11yKeepStatus');
    return m == null ? const {} : Map<String, dynamic>.from(m);
  }

  static Future<String> a11yGrantShizuku() async => await _call<String>('a11yGrantShizuku') ?? 'error';
  static Future<String> a11yGrantRoot() async => await _call<String>('a11yGrantRoot') ?? 'error';

  /// 打开 Shizuku 官方下载（不内嵌；Shizuku 必须是独立签名的特权进程）。
  static Future<String> openShizukuDownload() async =>
      await _call<String>('openShizukuDownload') ?? 'error';

  /// 无障碍状态：on（已开启）、restricted（可能被「受限制的设置」拦着，true/false/null）。
  static Future<Map<String, dynamic>> a11yStatus() async {
    final m = await _call<Map>('a11yStatus');
    return m == null ? const {} : Map<String, dynamic>.from(m);
  }

  /// 智能跳转到无障碍开关页。返回 on / restricted / details / list / error。
  static Future<String> a11yOpen({bool force = false}) async =>
      await _call<String>('a11yOpen', {'force': force}) ?? 'error';

  static Future<Map?> compatReport() => _call<Map>('compatReport');

  /// 能力状态页的只读报告。不走会写回无障碍的旧检查。
  static Future<Map?> permissionStatus() => _call<Map>('permissionStatus');

  /// 'rom' | 'details' | 'settings' | 'ok' | 'requested' | 'error' | 'none'，说明在 `|` 后面。
  static Future<String> compatOpen(String id) async => await _call<String>('compatOpen', {'id': id}) ?? 'error';

  static String compatOpenHint(String raw) {
    final i = raw.indexOf('|');
    if (i < 0) return '';
    return raw.substring(i + 1);
  }

  static String compatOpenCode(String raw) {
    final i = raw.indexOf('|');
    if (i < 0) return raw;
    return raw.substring(0, i);
  }

  static Future<String> openUrl(String url) async => await _call<String>('openUrl', {'url': url}) ?? 'error';

  /// 'ok' | 'cancelled' | 'need_lock' | 'error'
  static Future<String> vaultUnlock() async => await _call<String>('vaultUnlock') ?? 'error';

  static Future<void> vaultLock() => _call('vaultLock');

  static Future<Map<String, dynamic>> vaultSecurityStatus() async {
    final m = await _call<Map>('vaultSecurityStatus');
    return m == null
        ? const {'encrypted': false, 'locked': false, 'deviceSecure': true}
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> vaultSetEncrypted(bool enabled) async {
    final m = await _call<Map>('vaultSetEncrypted', {'enabled': enabled});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map?> vaultList() => _call<Map>('vaultList');

  /// 只收录解析到的非空应用名。失败和不可见都变成空表，不把异常文本返回给界面。
  static Future<Map<String, String>> vaultAppLabels(List<String> pkgs) async {
    final raw = await _call<Map>('vaultAppLabels', {'pkgs': pkgs});
    final labels = raw?['labels'];
    if (labels is! Map) return const {};
    final out = <String, String>{};
    labels.forEach((key, value) {
      if (key is! String || value is! Map) return;
      if (value['state'] != 'named') return;
      final label = value['label'];
      if (label is String && label.trim().isNotEmpty) out[key] = label.trim();
    });
    return out;
  }

  /// 'ok' 或错误说明。
  static Future<String?> vaultUpsert(Map<String, String> entry) => _call<String>('vaultUpsert', entry);

  static Future<String?> vaultDelete(String id) => _call<String>('vaultDelete', {'id': id});

  /// 'filled_direct' | 'filled' | 'copied' | 'copied_no_field' | 'locked' | 'need_auth' | 'error'
  static Future<String> vaultFill(String id) async => await _call<String>('vaultFill', {'id': id}) ?? 'error';

  /// 'filled_totp' | 'copied_totp' | 'empty' | 'not_found' | 'error'
  static Future<String> vaultFillTotp(String id) async => await _call<String>('vaultFillTotp', {'id': id}) ?? 'error';

  /// which: `user` | `pass` | `totp`
  static Future<String> vaultCopy(String id, String which) async =>
      await _call<String>('vaultCopy', {'id': id, 'which': which}) ?? 'error';

  static Future<Map<String, dynamic>> cloneBridgeStatus() async {
    final m = await _call<Map>('cloneBridgeStatus');
    return m == null ? const {} : Map<String, dynamic>.from(m);
  }

  static Future<Map?> compatChains() => _call<Map>('compatChains');

  static Future<bool> a11yGuideSeen() async => await _call<bool>('a11yGuideSeen') ?? false;

  static Future<void> a11yGuideMark() => _call('a11yGuideMark');

  static Future<String> toolboxCrashLog() async => await _call<String>('toolboxCrashLog') ?? '（无日志）';

  static Future<String> toolboxCrashLogClear() async => await _call<String>('toolboxCrashLogClear') ?? 'error';

  static Future<String> toolboxCrashLogShare() async => await _call<String>('toolboxCrashLogShare') ?? 'error';

  // ---------------- 分身数据备份（二进制，不走 2MB JSON 通道） ----------------
  static const _progress = EventChannel('parallel_space/clone_data_progress');

  static Stream<Map<String, dynamic>> cloneDataProgress() => _android
      ? _progress.receiveBroadcastStream().map((e) => e is Map ? Map<String, dynamic>.from(e) : <String, dynamic>{})
      : const Stream.empty();

  static Future<Map<String, dynamic>> packCloneData({
    required List<Map<String, Object?>> items,
    required String name,
    required String appVersion,
  }) async {
    final m = await _call<Map>('packCloneData', {'items': items, 'name': name, 'appVersion': appVersion});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  /// 'ok' | 'cancelled' | 'error'
  static Future<String> saveBinaryFile(String path, String name) async =>
      await _call<String>('saveBinaryFile', {'path': path, 'name': name}) ?? 'error';

  static Future<String> shareBinaryFile(String path, String name) async =>
      await _call<String>('shareBinaryFile', {'path': path, 'name': name}) ?? 'error';

  /// 选中备份文件后复制到缓存并返回路径；取消返回 null。
  static Future<String?> openBinaryFile() => _call<String>('openBinaryFile');

  static Future<Map<String, dynamic>> previewCloneData(String path) async {
    final m = await _call<Map>('previewCloneData', {'path': path});
    return m == null ? {'r': 'error'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> restoreCloneData({
    required String path,
    required String mode,
    required List<String> existingLabels,
  }) async {
    final m = await _call<Map>('restoreCloneData', {
      'path': path,
      'mode': mode,
      'existingLabels': existingLabels,
    });
    return m == null ? {'r': 'error'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>?> getCloneIdentity(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('getCloneIdentity', {'pkg': pkg, 'userId': userId});
    return m == null ? null : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> setCloneIdentityEnabled(String pkg, {required bool enabled, int userId = 0}) {
    return _identityCall('setCloneIdentityEnabled', {'pkg': pkg, 'userId': userId, 'enabled': enabled});
  }

  static Future<Map<String, dynamic>> regenerateCloneIdentity(String pkg, {int userId = 0}) {
    return _identityCall('regenerateCloneIdentity', {'pkg': pkg, 'userId': userId});
  }

  static Future<Map<String, dynamic>> _identityCall(String method, Map<String, Object?> args) async {
    if (!_android) return {'r': 'unsupported', 'detail': '仅 Android 可写入设备标识'};
    try {
      final m = await _ch.invokeMethod<Map>(method, args);
      if (m == null) return {'r': 'error', 'detail': '没有写入设备标识'};
      return Map<String, dynamic>.from(m);
    } on PlatformException catch (e) {
      return {'r': 'error', 'detail': e.message ?? '没有写入设备标识'};
    } on MissingPluginException {
      return {'r': 'error', 'detail': '没有写入设备标识'};
    }
  }

  // ---------------- 时间机器快照 ----------------
  static Future<Map<String, dynamic>> listCloneSnapshots(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('listCloneSnapshots', {'pkg': pkg, 'userId': userId});
    return m == null ? const {'r': 'error', 'items': <Object?>[], 'totalBytes': 0, 'maxCount': 10} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> createCloneSnapshot({
    required String pkg,
    int userId = 0,
    required String appName,
    String? customLabel,
    String? name,
    required String appVersion,
  }) async {
    final m = await _call<Map>('createCloneSnapshot', {
      'pkg': pkg,
      'userId': userId,
      'appName': appName,
      'customLabel': customLabel,
      'name': name,
      'appVersion': appVersion,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> restoreCloneSnapshot({
    required String pkg,
    int userId = 0,
    required String snapId,
  }) async {
    final m = await _call<Map>('restoreCloneSnapshot', {'pkg': pkg, 'userId': userId, 'snapId': snapId});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> renameCloneSnapshot({
    required String pkg,
    int userId = 0,
    required String snapId,
    required String name,
  }) async {
    final m = await _call<Map>('renameCloneSnapshot', {'pkg': pkg, 'userId': userId, 'snapId': snapId, 'name': name});
    return m == null ? {'r': 'error'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> deleteCloneSnapshot({
    required String pkg,
    int userId = 0,
    required String snapId,
  }) async {
    final m = await _call<Map>('deleteCloneSnapshot', {'pkg': pkg, 'userId': userId, 'snapId': snapId});
    return m == null ? {'r': 'error'} : Map<String, dynamic>.from(m);
  }

  // ---------------- 隐私围栏（剪贴板护盾 + 相册隔离 + 独立断网） ----------------
  static Future<Map<String, dynamic>> getClonePrivacy(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('getClonePrivacy', {'pkg': pkg, 'userId': userId});
    return m == null
        ? const {
            'clipboardShield': false,
            'networkBlocked': false,
            'albumIsolation': false,
            'allowClipUntilMs': 0,
            'blockedClipCount': 0,
            'blockedMediaCount': 0,
          }
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> setClonePrivacy({
    required String pkg,
    int userId = 0,
    required bool clipboardShield,
    required bool networkBlocked,
    bool? albumIsolation,
  }) async {
    final m = await _call<Map>('setClonePrivacy', {
      'pkg': pkg,
      'userId': userId,
      'clipboardShield': clipboardShield,
      'networkBlocked': networkBlocked,
      'albumIsolation': ?albumIsolation,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> grantClipboardWindow(
    String pkg, {
    int userId = 0,
    int durationMs = 15000,
  }) async {
    final m = await _call<Map>('grantClipboardWindow', {
      'pkg': pkg,
      'userId': userId,
      'durationMs': durationMs,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> setCloneProxy({
    required String pkg,
    int userId = 0,
    required String proxyMode,
    String proxyHost = '',
    int proxyPort = 0,
    String proxyUser = '',
    String proxyPass = '',
    bool proxyBypassLan = true,
  }) async {
    final m = await _call<Map>('setCloneProxy', {
      'pkg': pkg,
      'userId': userId,
      'proxyMode': proxyMode,
      'proxyHost': proxyHost,
      'proxyPort': proxyPort,
      'proxyUser': proxyUser,
      'proxyPass': proxyPass,
      'proxyBypassLan': proxyBypassLan,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> testCloneProxy({
    required String proxyMode,
    required String proxyHost,
    required int proxyPort,
  }) async {
    final m = await _call<Map>('testCloneProxy', {
      'proxyMode': proxyMode,
      'proxyHost': proxyHost,
      'proxyPort': proxyPort,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported', 'reachable': false} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, Map<String, dynamic>>> listClonePrivacy() async {
    final m = await _call<Map>('listClonePrivacy');
    if (m == null) return const {};
    return {
      for (final e in m.entries)
        if (e.key is String && e.value is Map) e.key as String: Map<String, dynamic>.from(e.value as Map),
    };
  }

  // ---------------- 分身运行与存储监控 ----------------
  static Future<Map<String, dynamic>> getCloneRunningStates(List<Map<String, Object?>> items) async {
    final m = await _call<Map>('getCloneRunningStates', {'items': items});
    return m == null
        ? const {'r': 'error', 'items': <Object?>[], 'runningCount': 0, 'totalMemoryKb': 0}
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> getCloneRuntimeStats(List<Map<String, Object?>> items) async {
    final m = await _call<Map>('getCloneRuntimeStats', {'items': items});
    return m == null
        ? const {'r': 'error', 'items': <Object?>[], 'runningCount': 0, 'totalMemoryKb': 0, 'totalDataBytes': 0, 'totalSnapshotBytes': 0}
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> stopAllVirtualClones(List<Map<String, Object?>> items) async {
    final m = await _call<Map>('stopAllVirtualClones', {'items': items});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  // ---------------- 分身局域网极速快传 ----------------
  static Future<Map<String, dynamic>> lanStartSend({
    required String pkg,
    int userId = 0,
    String? snapId,
    bool includeApk = true,
    String appName = '',
    String? customLabel,
    String appVersion = '',
  }) async {
    final m = await _call<Map>('lanStartSend', {
      'pkg': pkg,
      'userId': userId,
      'snapId': snapId,
      'includeApk': includeApk,
      'appName': appName,
      'customLabel': customLabel,
      'appVersion': appVersion,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> lanStopSend() async {
    final m = await _call<Map>('lanStopSend');
    return m == null ? {'r': _android ? 'error' : 'unsupported', 'active': false} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> lanSendStatus() async {
    final m = await _call<Map>('lanSendStatus');
    return m == null ? {'r': _android ? 'error' : 'unsupported', 'active': false} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> lanReceive(String input) async {
    final m = await _call<Map>('lanReceive', {'input': input});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  // ---------------- 容器自动化与本机沙盒 MCP ----------------
  static Future<Map<String, dynamic>> cloneUiDump() async {
    final m = await _call<Map>('cloneUiDump');
    return m == null ? {'ok': false, 'reason': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> cloneUiClick({String text = '', String viewId = ''}) async {
    final m = await _call<Map>('cloneUiClick', {'text': text, 'viewId': viewId});
    return m == null ? {'ok': false, 'reason': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> cloneUiType({required String text, String target = ''}) async {
    final m = await _call<Map>('cloneUiType', {'text': text, 'target': target});
    return m == null ? {'ok': false, 'reason': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> cloneUiBack() async {
    final m = await _call<Map>('cloneUiBack');
    return m == null ? {'ok': false, 'reason': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> sandboxServerStart({int port = 18765}) async {
    final m = await _call<Map>('sandboxServerStart', {'port': port});
    return m == null ? {'r': _android ? 'error' : 'unsupported', 'running': false} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> sandboxServerStop() async {
    final m = await _call<Map>('sandboxServerStop');
    return m == null ? {'r': _android ? 'error' : 'unsupported', 'running': false} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> sandboxServerStatus() async {
    final m = await _call<Map>('sandboxServerStatus');
    return m == null
        ? const {'r': 'ok', 'running': false, 'port': 18765, 'token': '', 'url': 'http://127.0.0.1:18765/mcp', 'logs': <Object?>[]}
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> sandboxServerRotateToken() async {
    final m = await _call<Map>('sandboxServerRotateToken');
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  // ---------------- 分身环境与通知沙盒 ----------------
  static Future<Map<String, dynamic>> getCloneEnv(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('getCloneEnv', {'pkg': pkg, 'userId': userId});
    return m == null
        ? const {'secureScreen': false, 'localeTag': '', 'timeZoneId': '', 'updatedAtMs': 0}
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> setCloneEnv({
    required String pkg,
    int userId = 0,
    required bool secureScreen,
    String localeTag = '',
    String timeZoneId = '',
  }) async {
    final m = await _call<Map>('setCloneEnv', {
      'pkg': pkg,
      'userId': userId,
      'secureScreen': secureScreen,
      'localeTag': localeTag,
      'timeZoneId': timeZoneId,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  // ---------------- 分身稳定性与兼容模式 ----------------
  static Future<Map<String, dynamic>> getCloneCompatMode(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('getCloneCompatMode', {'pkg': pkg, 'userId': userId});
    return m == null
        ? const {
            'compatMode': false,
            'universalBinderGuard': true,
            'skipWindowInsets': false,
            'updatedAtMs': 0,
            'crashCount': 0,
            'lastCrashReason': '',
            'autoRescued': false,
            'recommendShizuku': false,
            'cloudNote': '',
            'fromCloudRule': false,
          }
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> setCloneCompatMode({
    required String pkg,
    int userId = 0,
    required bool compatMode,
    required bool universalBinderGuard,
    required bool skipWindowInsets,
  }) async {
    final m = await _call<Map>('setCloneCompatMode', {
      'pkg': pkg,
      'userId': userId,
      'compatMode': compatMode,
      'universalBinderGuard': universalBinderGuard,
      'skipWindowInsets': skipWindowInsets,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> clearCloneCrashGuard(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('clearCloneCrashGuard', {'pkg': pkg, 'userId': userId});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> getCloneNotificationRule(String pkg, {int userId = 0}) async {
    final m = await _call<Map>('getCloneNotificationRule', {'pkg': pkg, 'userId': userId});
    return m == null
        ? const {'mute': false, 'redact': false, 'recordHistory': false, 'mutedCount': 0, 'updatedAtMs': 0}
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> setCloneNotificationRule({
    required String pkg,
    int userId = 0,
    required bool mute,
    required bool redact,
    required bool recordHistory,
  }) async {
    final m = await _call<Map>('setCloneNotificationRule', {
      'pkg': pkg,
      'userId': userId,
      'mute': mute,
      'redact': redact,
      'recordHistory': recordHistory,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> listCloneNotificationHistory({
    String pkg = '',
    int userId = -1,
    int limit = 100,
  }) async {
    final m = await _call<Map>('listCloneNotificationHistory', {
      'pkg': pkg,
      'userId': userId,
      'limit': limit,
    });
    return m == null
        ? const {'r': 'ok', 'items': <Object?>[]}
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> clearCloneNotificationHistory({
    String pkg = '',
    int userId = -1,
  }) async {
    final m = await _call<Map>('clearCloneNotificationHistory', {'pkg': pkg, 'userId': userId});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  // ---------------- 分身默认自动宏开关 ----------------
  static Future<Map<String, dynamic>> getAutoMacroConfig() async {
    final m = await _call<Map>('getAutoMacroConfig');
    return m == null
        ? const {
            'autoSkipSplash': true,
            'autoLogin': true,
            'autoClickCustom': false,
            'customClickText': '',
            'autoDismissUpdate': true,
            'autoDismissTeenMode': true,
            'autoDismissReview': false,
            'autoAgreeLogin': true,
            'autoSwitchPasswordLogin': true,
            'autoFillTotp': true,
            'customClickOncePerDay': false,
            'autoSkipHongguoAds': true,
            'excludedCloneUids': <String>[],
            'hostMacroEnabled': false,
            'hostMacroScope': 'selected',
            'hostMacroAutoLogin': false,
            'hostMacroPackages': <String>[],
            'hostMacroExcludedPackages': <String>[],
            'updatedAtMs': 0,
            'stats': {
              'splashSkipped': 0,
              'popupsDismissed': 0,
              'autoLogins': 0,
              'totpFilled': 0,
              'customClicked': 0,
              'hongguoAdsSkipped': 0,
              'lastHitAtMs': 0,
            },
          }
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> setAutoMacroConfig({
    required bool autoSkipSplash,
    required bool autoLogin,
    required bool autoClickCustom,
    String customClickText = '',
    bool? autoDismissUpdate,
    bool? autoDismissTeenMode,
    bool? autoDismissReview,
    bool? autoAgreeLogin,
    bool? autoSwitchPasswordLogin,
    bool? autoFillTotp,
    bool? customClickOncePerDay,
    bool? autoSkipHongguoAds,
    List<String>? excludedCloneUids,
    bool? hostMacroEnabled,
    String? hostMacroScope,
    bool? hostMacroAutoLogin,
    List<String>? hostMacroPackages,
    List<String>? hostMacroExcludedPackages,
  }) async {
    final args = <String, Object?>{
      'autoSkipSplash': autoSkipSplash,
      'autoLogin': autoLogin,
      'autoClickCustom': autoClickCustom,
      'customClickText': customClickText,
    };
    if (autoDismissUpdate != null) args['autoDismissUpdate'] = autoDismissUpdate;
    if (autoDismissTeenMode != null) args['autoDismissTeenMode'] = autoDismissTeenMode;
    if (autoDismissReview != null) args['autoDismissReview'] = autoDismissReview;
    if (autoAgreeLogin != null) args['autoAgreeLogin'] = autoAgreeLogin;
    if (autoSwitchPasswordLogin != null) args['autoSwitchPasswordLogin'] = autoSwitchPasswordLogin;
    if (autoFillTotp != null) args['autoFillTotp'] = autoFillTotp;
    if (customClickOncePerDay != null) args['customClickOncePerDay'] = customClickOncePerDay;
    if (autoSkipHongguoAds != null) args['autoSkipHongguoAds'] = autoSkipHongguoAds;
    if (excludedCloneUids != null) args['excludedCloneUids'] = excludedCloneUids;
    if (hostMacroEnabled != null) args['hostMacroEnabled'] = hostMacroEnabled;
    if (hostMacroScope != null) args['hostMacroScope'] = hostMacroScope;
    if (hostMacroAutoLogin != null) args['hostMacroAutoLogin'] = hostMacroAutoLogin;
    if (hostMacroPackages != null) args['hostMacroPackages'] = hostMacroPackages;
    if (hostMacroExcludedPackages != null) args['hostMacroExcludedPackages'] = hostMacroExcludedPackages;
    final m = await _call<Map>('setAutoMacroConfig', args);
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> resetAutoMacroStats() async {
    final m = await _call<Map>('resetAutoMacroStats');
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> getHostMacroDiagnostics() async {
    final m = await _call<Map>('getHostMacroDiagnostics');
    return m == null ? const {} : Map<String, dynamic>.from(m);
  }

  // ---------------- WebDAV 端到端加密云备份 ----------------
  static Future<Map<String, dynamic>> webdavGetConfig() async {
    final m = await _call<Map>('webdavGetConfig');
    return m == null
        ? const {
            'serverUrl': '',
            'username': '',
            'password': '',
            'remotePath': '/AlterEgo/alter_ego_backup.json.enc',
            'lastSyncMs': 0,
          }
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> webdavSaveConfig({
    required String serverUrl,
    required String username,
    required String password,
    required String remotePath,
  }) async {
    final m = await _call<Map>('webdavSaveConfig', {
      'serverUrl': serverUrl,
      'username': username,
      'password': password,
      'remotePath': remotePath,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> webdavTest({
    required String serverUrl,
    required String username,
    required String password,
  }) async {
    final m = await _call<Map>('webdavTest', {
      'serverUrl': serverUrl,
      'username': username,
      'password': password,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> webdavUpload({
    required String content,
    required String passphrase,
  }) async {
    final m = await _call<Map>('webdavUpload', {'content': content, 'passphrase': passphrase});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> webdavDownload({required String passphrase}) async {
    final m = await _call<Map>('webdavDownload', {'passphrase': passphrase});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  // ---------------- 内置无线调试 ADB & Shizuku 原生系统引擎 ----------------
  static Future<Map<String, dynamic>> wirelessAdbStatus() async {
    final m = await _call<Map>('wirelessAdbStatus');
    return m == null
        ? const {
            'sdkInt': 0,
            'pairingSupported': false,
            'paired': false,
            'connected': false,
            'pairingServiceRunning': false,
            'discoveredPairingHost': '127.0.0.1',
            'discoveredPairingPort': -1,
            'lastError': '',
          }
        : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> wirelessAdbStartPairing() async {
    final m = await _call<Map>('wirelessAdbStartPairing');
    return m == null ? const {'pairingServiceRunning': false} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> wirelessAdbStopPairing() async {
    final m = await _call<Map>('wirelessAdbStopPairing');
    return m == null ? const {'pairingServiceRunning': false} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> wirelessAdbPair({
    String host = '127.0.0.1',
    required int port,
    required String code,
  }) async {
    final m = await _call<Map>('wirelessAdbPair', {'host': host, 'port': port, 'code': code});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> wirelessAdbConnect({String? host, int? port}) async {
    final m = await _call<Map>('wirelessAdbConnect', {
      'host': ?host,
      'port': ?port,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> wirelessAdbDisconnect() async {
    final m = await _call<Map>('wirelessAdbDisconnect');
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<bool> openWirelessDebuggingSettings() async =>
      await _call<bool>('openWirelessDebuggingSettings') == true;

  static Future<Map<String, dynamic>> shizukuCloneStatus() async {
    final m = await _call<Map>('shizukuCloneStatus');
    return m == null
        ? const {'installed': false, 'running': false, 'granted': false, 'users': <Object?>[]}
        : Map<String, dynamic>.from(m);
  }

  static Future<String> shizukuCloneRequestPermission() async =>
      await _call<String>('shizukuCloneRequestPermission') ?? 'error';

  static Future<Map<String, dynamic>> shizukuCloneEnsureUser() async {
    final m = await _call<Map>('shizukuCloneEnsureUser');
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> shizukuCloneListApps(int userId) async {
    final m = await _call<Map>('shizukuCloneListApps', {'userId': userId});
    return m == null ? const {'r': 'error', 'apps': <Object?>[]} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> shizukuCloneInstall(String pkg, {required int userId}) async {
    final m = await _call<Map>('shizukuCloneInstall', {'pkg': pkg, 'userId': userId});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> shizukuCloneLaunch(String pkg, {required int userId}) async {
    final m = await _call<Map>('shizukuCloneLaunch', {'pkg': pkg, 'userId': userId});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> shizukuCloneUninstall(String pkg, {required int userId}) async {
    final m = await _call<Map>('shizukuCloneUninstall', {'pkg': pkg, 'userId': userId});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  // ---------------- 厂商与云端应用兼容规则热更新 ----------------
  static Future<Map<String, dynamic>> syncOemCompatRules(String rulesJson) async {
    final m = await _call<Map>('syncOemCompatRules', {'rulesJson': rulesJson});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> syncAppCompatRules(String rulesJson) async {
    final m = await _call<Map>('syncAppCompatRules', {'rulesJson': rulesJson});
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> getOemCompatRulesStatus() async {
    final m = await _call<Map>('getOemCompatRulesStatus');
    return m == null ? const {'version': 0} : Map<String, dynamic>.from(m);
  }

  // ---------------- 云端统计设备元信息 / 脱敏诊断 / 按需 Link 盾 ----------------
  static Future<Map<String, dynamic>> deviceMeta() async {
    final m = await _call<Map>('getDeviceMeta');
    return m == null ? const {} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> collectDiagnosticPayload() async {
    final m = await _call<Map>('collectDiagnosticPayload');
    return m == null ? const {} : Map<String, dynamic>.from(m);
  }

  static Future<Map<String, dynamic>> runLinkGate({
    required String embedUrl,
    required String sessionToken,
    String title = '安全验证',
  }) async {
    final m = await _call<Map>('runLinkGate', {
      'embedUrl': embedUrl,
      'sessionToken': sessionToken,
      'title': title,
    });
    return m == null ? {'r': _android ? 'error' : 'unsupported'} : Map<String, dynamic>.from(m);
  }
}
