import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:http/http.dart' as http;
import 'package:provider/provider.dart';

import '../data/mock_locations.dart';
import '../models/campus_models.dart';
import '../models/clone_app.dart';
import '../models/location_models.dart';
import '../services/china_coord.dart';
import '../services/china_geo_service.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import '../state/location_store.dart';
import '../theme/app_theme.dart';
import '../widgets/blob_background.dart';
import '../widgets/campus_classroom_sheet.dart';
import '../widgets/geo_canvas.dart';
import '../widgets/glass.dart';
import '../widgets/location_section.dart' show showMockGuideSheet;
import '../widgets/pressable.dart';
import '../widgets/text_input_dialog.dart';
import 'route_editor_sheet.dart';

/// 独立「高级虚拟定位中心 / 开发者模拟定位工具」。
///
/// 支持直接作为系统开发者选项中的模拟位置工具使用（无需先创建分身），
/// 也支持一键切换作用到指定分身进程，默认定位到当前真实位置附近并聚焦中国境内选点。
class MockLocationScreen extends StatefulWidget {
  const MockLocationScreen({super.key, this.initialTargetUid, this.campusHttpClient});

  final String? initialTargetUid;
  final http.Client? campusHttpClient;

  @override
  State<MockLocationScreen> createState() => _MockLocationScreenState();
}

class _MockLocationScreenState extends State<MockLocationScreen> with WidgetsBindingObserver {
  static const _nudgeSteps = [10.0, 50.0, 200.0];

  final TextEditingController _searchCtrl = TextEditingController();
  late String? _targetUid = widget.initialTargetUid;
  late GeoPoint _point;
  late GeoViewport _vp;
  late String _addressName;

  GeoPoint? _myLocation;
  GeoPoint? _resolvedAddressPoint;
  Map<String, dynamic> _env = const {};
  bool _loadingEnv = true;
  bool _locating = false;
  bool _searching = false;
  bool _granting = false;
  bool _verifying = false;
  int _verifySeq = 0;
  Map<String, dynamic>? _verifyResult;
  bool _userInteracted = false;
  bool _showAllChina = false;
  bool _showOverseas = false;
  bool _envExpanded = false;
  bool _advancedExpanded = true;
  MapTileStyle _tileStyle = MapTileStyle.amapVector;
  CoordSystem _coordSys = CoordSystem.wgs84;
  int _nudgeIdx = 0;
  List<_MapHit> _searchResults = const [];
  Timer? _geoDebounce;
  int _geoSeq = 0;
  Timer? _pushTimer;
  DateTime? _lastPushAt;
  GeoPoint? _pendingPushPoint;
  String? _pendingPushName;
  DateTime? _suppressJoystickSyncUntil;
  void Function(String)? _prevMockShizukuCb;
  LocationStore? _locStore;
  CloneStore? _cloneStore;
  VoidCallback? _locListener;
  bool _joystickWasActive = false;
  String? _joystickMovedCloneUid;
  double? _joystickMovedLat;
  double? _joystickMovedLng;
  String? _selectedRouteId;
  bool _followRoute = true;
  Map<String, int> _cloneStats = const {};
  TeleportAssessment? _teleportWarning;
  GeoPoint? _teleportFrom;
  GeoPoint? _teleportTo;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _prevMockShizukuCb = NativeBridge.onMockShizukuResult;
    NativeBridge.onMockShizukuResult = (r) {
      if (!mounted) return;
      setState(() => _granting = false);
      if (r == 'ok') {
        showGlassSnack(context, '已通过 Shizuku 将 Alter Ego 设为模拟位置工具');
        _refreshEnv();
      } else if (r == 'denied') {
        showGlassSnack(context, 'Shizuku 授权被拒绝');
      } else {
        showGlassSnack(context, 'Shizuku 授权失败：$r');
      }
    };

    final store = context.read<CloneStore>();
    final loc = context.read<LocationStore>();
    final targetClone = _targetUid != null ? store.byId(_targetUid!) : null;
    if (targetClone != null) {
      _point = GeoPoint(targetClone.mockLat, targetClone.mockLng);
      _addressName = targetClone.mockName;
    } else {
      _targetUid = null;
      _point = GeoPoint(loc.globalMockLat, loc.globalMockLng);
      _addressName = loc.globalMockName;
    }
    _resolvedAddressPoint = _point;
    _vp = GeoViewport(_point, 0.02);

    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (!mounted) return;
      _refreshEnv();
      _locateMe(initialAuto: true);
      final locStore = context.read<LocationStore>();
      _cloneStore = context.read<CloneStore>();
      _locStore = locStore;
      _joystickWasActive = locStore.joystickActive;
      _locListener = () {
        _syncPointFromJoystick(locStore);
        _syncCameraFromRoute(locStore);
      };
      locStore.addListener(_locListener!);
      locStore.refreshJoystickState();
      locStore.refreshRoutePlaybackState();
    });
  }

  void _syncCameraFromRoute(LocationStore locStore) {
    if (!mounted || !_followRoute) return;
    final store = _cloneStore ?? context.read<CloneStore>();
    if (!_doesRouteMatchTarget(store, locStore, _targetUid)) return;
    final smp = locStore.sample;
    if (smp == null) return;
    final pt = smp.point;
    if ((_vp.center.lat - pt.lat).abs() < 1e-6 && (_vp.center.lng - pt.lng).abs() < 1e-6) return;
    setState(() {
      _vp = _vp.copyWith(center: pt);
    });
  }

  bool _doesRouteMatchTarget(CloneStore store, LocationStore loc, String? uid) {
    if (!loc.isActive) return false;
    if (uid == null) return !loc.isPerCloneRoute;
    return loc.activeCloneUid == uid || (!loc.isPerCloneRoute && store.mockingUid == uid);
  }

  void _persistMovedCloneIfNeeded(CloneStore store, {bool sync = false}) {
    final uid = _joystickMovedCloneUid;
    final la = _joystickMovedLat;
    final lo = _joystickMovedLng;
    if (uid == null || la == null || lo == null) return;
    _joystickMovedCloneUid = null;
    _joystickMovedLat = null;
    _joystickMovedLng = null;
    final c = store.byId(uid);
    if (c == null) return;
    void apply() {
      store.update(c, (x) {
        x.mockLat = la;
        x.mockLng = lo;
      });
    }

    if (sync) {
      apply();
    } else {
      scheduleMicrotask(() {
        if (mounted) apply();
      });
    }
  }

  void _syncPointFromJoystick(LocationStore locStore) {
    if (!mounted) return;
    if (_pendingPushPoint != null) return;
    final suppressUntil = _suppressJoystickSyncUntil;
    if (suppressUntil != null && DateTime.now().isBefore(suppressUntil)) return;
    final store = _cloneStore ?? context.read<CloneStore>();
    final nowActive = locStore.joystickActive;
    if (!nowActive) {
      if (_joystickWasActive) {
        _joystickWasActive = false;
        _persistMovedCloneIfNeeded(store);
      }
      return;
    }
    _joystickWasActive = true;
    final jLat = locStore.joystickLat;
    final jLng = locStore.joystickLng;
    if (jLat == null || jLng == null) return;
    final targetClone = _targetUid != null ? store.byId(_targetUid!) : null;
    final matchesTarget = targetClone == null
        ? locStore.joystickMode == 'global'
        : (locStore.joystickMode == 'clone' &&
                locStore.joystickPkg == targetClone.packageName &&
                locStore.joystickUserId == targetClone.userId) ||
            (locStore.joystickMode == 'global' && store.mockingUid == targetClone.uid);
    if (!matchesTarget) return;
    if (targetClone != null) {
      targetClone.mockLat = jLat;
      targetClone.mockLng = jLng;
      _joystickMovedCloneUid = targetClone.uid;
      _joystickMovedLat = jLat;
      _joystickMovedLng = jLng;
    }
    if ((_point.lat - jLat).abs() < 1e-7 && (_point.lng - jLng).abs() < 1e-7) return;
    final nextPt = GeoPoint(jLat, jLng);
    setState(() {
      _point = nextPt;
      _vp = _vp.copyWith(center: nextPt);
    });
  }

  @override
  void dispose() {
    if (_locStore != null && _locListener != null) {
      _locStore!.removeListener(_locListener!);
    }
    WidgetsBinding.instance.removeObserver(this);
    if (NativeBridge.onMockShizukuResult != _prevMockShizukuCb) {
      NativeBridge.onMockShizukuResult = _prevMockShizukuCb;
    }
    _geoDebounce?.cancel();
    _pushTimer?.cancel();
    _searchCtrl.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      _refreshEnv();
      final loc = context.read<LocationStore>();
      loc.refreshJoystickState();
      loc.refreshRoutePlaybackState();
    }
  }

  bool _isTargetRunning(CloneStore store, LocationStore loc) {
    if (_targetUid == null) {
      return loc.globalMockActive || _env['serviceRunning'] == true;
    }
    final c = store.byId(_targetUid!);
    if (c == null) return false;
    return store.isCloneMocking(c.uid) || store.mockingUid == c.uid;
  }

  Future<void> _refreshEnv() async {
    final env = await NativeBridge.getMockEnvStatus();
    final isMock = await NativeBridge.isMocking();
    if (!mounted) return;
    final loc = context.read<LocationStore>();
    if (loc.globalMockActive != isMock) {
      loc.setGlobalMockState(active: isMock);
    }
    setState(() {
      _env = env;
      _loadingEnv = false;
    });
    unawaited(_refreshCloneStats());
  }

  Future<void> _refreshCloneStats() async {
    final uid = _targetUid;
    final store = context.read<CloneStore>();
    final loc = context.read<LocationStore>();
    final c = uid != null ? store.byId(uid) : null;
    final perCloneRunning = c != null &&
        store.engineAvailable &&
        c.mockScope != 'global' &&
        (store.isCloneMocking(c.uid) || loc.activeCloneUid == c.uid);
    if (!perCloneRunning) {
      if (_cloneStats.isNotEmpty && mounted) {
        setState(() => _cloneStats = const {});
      }
      return;
    }
    final st = await NativeBridge.getCloneLocationStats(c.packageName, userId: c.userId);
    if (!mounted || _targetUid != uid) return;
    setState(() => _cloneStats = st);
  }

  Future<void> _locateMe({bool initialAuto = false}) async {
    if (_locating) return;
    setState(() => _locating = true);
    final res = await NativeBridge.getCurrentLocation(requestPermission: !initialAuto || true);
    if (!mounted) return;
    setState(() => _locating = false);

    if (res['r'] == 'ok') {
      final lat = (res['lat'] as num?)?.toDouble();
      final lng = (res['lng'] as num?)?.toDouble();
      if (lat != null && lng != null && lat.isFinite && lng.isFinite && lat.abs() <= 90 && lng.abs() <= 180) {
        final realPt = GeoPoint(lat, lng);
        final store = context.read<CloneStore>();
        final loc = context.read<LocationStore>();
        final alreadyMocking = _isTargetRunning(store, loc);
        if (!initialAuto) {
          _userInteracted = true;
          setState(() {
            _myLocation = realPt;
            _point = realPt;
            _vp = GeoViewport(realPt, 0.015);
            _markPendingAddressIfMoved(realPt);
          });
          _resolveAddress(realPt, syncActiveName: !alreadyMocking);
          showGlassSnack(
            context,
            alreadyMocking
                ? '地图已回到真机当前位置（模拟定位仍保持运行，选点后点「更新到此点」即可切换）'
                : '已回到真机当前位置，拖动地图选点后点「定位到这里」即可模拟',
          );
        } else {
          setState(() {
            _myLocation = realPt;
            if (!_userInteracted && !alreadyMocking) {
              _point = realPt;
              _vp = GeoViewport(realPt, 0.015);
              _markPendingAddressIfMoved(realPt);
            }
          });
          if (!_userInteracted && !alreadyMocking) {
            _resolveAddress(realPt);
          }
        }
      }
      return;
    }

    if (!initialAuto) {
      final msg = res['r'] == 'need_permission' ? '请授予位置权限以定位到当前位置' : '暂未获取到当前真实位置';
      showGlassSnack(context, msg);
    }
  }

  void _markPendingAddressIfMoved(GeoPoint p) {
    if (_resolvedAddressPoint == null || RouteMath.distance(_resolvedAddressPoint!, p) > 50.0) {
      _addressName = '地图选点（解析中…）';
    }
  }

  String _cleanAddressForSave() => _addressName == '地图选点（解析中…）'
      ? (nearestPresetLocation(_point.lat, _point.lng, maxKm: 30)?.name ?? '地图选点')
      : _addressName;

  void _scheduleReverseGeocode(GeoPoint p) {
    _geoDebounce?.cancel();
    _geoDebounce = Timer(const Duration(milliseconds: 350), () {
      if (mounted) _resolveAddress(p);
    });
  }

  Future<void> _resolveAddress(GeoPoint p, {bool syncActiveName = true}) async {
    final seq = ++_geoSeq;
    final amapKey = context.read<LocationStore>().amapWebKey;
    final label = await ChinaGeoService.reverse(p.lat, p.lng, amapWebKey: amapKey);
    if (!mounted || seq != _geoSeq) return;
    final resolved = (label != null && label.isNotEmpty)
        ? label
        : (nearestPresetLocation(p.lat, p.lng, maxKm: 30)?.name ?? '地图选点');
    _resolvedAddressPoint = p;
    setState(() {
      _addressName = resolved;
    });
    if (syncActiveName && RouteMath.distance(_point, p) < 5.0) {
      final store = context.read<CloneStore>();
      final loc = context.read<LocationStore>();
      if (_targetUid == null) {
        if (loc.globalMockActive || _env['serviceRunning'] == true) {
          loc.setGlobalMockState(active: true, name: resolved);
        }
      } else {
        final c = store.byId(_targetUid!);
        if (c != null && (store.isCloneMocking(c.uid) || store.mockingUid == c.uid)) {
          store.update(c, (x) => x.mockName = resolved);
          if (store.mockingUid == c.uid && loc.globalMockActive) {
            loc.setGlobalMockState(active: true, name: resolved);
          }
        }
      }
    }
  }

  Future<void> _runSearch(String raw) async {
    final q = raw.trim();
    if (q.isEmpty) {
      setState(() => _searchResults = const []);
      return;
    }
    final parsed = tryParseLatLngText(q);
    if (parsed != null) {
      final wgs = toWgs84(parsed.lat, parsed.lng, _coordSys);
      _selectPoint(wgs, nearestPresetLocation(wgs.lat, wgs.lng, maxKm: 20)?.name ?? '坐标定位');
      return;
    }

    final localHits = [
      for (final p in searchPresetLocations(q).take(6))
        _MapHit(p.name, p.region == '中国' ? '中国预设城市' : '海外预设城市', GeoPoint(p.lat, p.lng)),
    ];
    setState(() {
      _searching = true;
      _searchResults = localHits;
    });

    final amapKey = context.read<LocationStore>().amapWebKey;
    final remote = await ChinaGeoService.search(q, amapWebKey: amapKey);
    if (!mounted) return;
    final merged = <_MapHit>[...localHits];
    for (final hit in remote) {
      if (!merged.any((e) => RouteMath.distance(e.point, hit.point) < 15)) {
        merged.add(_MapHit(hit.name, hit.detail, hit.point));
      }
    }
    setState(() {
      _searching = false;
      _searchResults = merged;
    });
    if (merged.isEmpty) {
      showGlassSnack(context, '未找到匹配地点，试试城市名或具体街道');
    }
  }

  void _selectPoint(GeoPoint pt, String name, {double span = 0.015, bool resolveAddress = true}) {
    _userInteracted = true;
    final store = context.read<CloneStore>();
    final loc = context.read<LocationStore>();
    final prevPt = _point;
    final staticRunning = _isTargetRunning(store, loc) && !_doesRouteMatchTarget(store, loc, _targetUid);
    final warn = staticRunning ? loc.recordAndEvaluateJump(from: prevPt, to: pt, cloneUid: _targetUid) : null;
    if (!resolveAddress) {
      _geoDebounce?.cancel();
      _geoSeq++;
    }
    _resolvedAddressPoint = pt;
    setState(() {
      _point = pt;
      _vp = GeoViewport(pt, span);
      _addressName = name;
      _searchResults = const [];
      _teleportWarning = warn;
      _teleportFrom = warn != null ? prevPt : null;
      _teleportTo = warn != null ? pt : null;
    });
    if (resolveAddress) _resolveAddress(pt);
    _schedulePushIfRunning(pt, name, immediate: true);
  }

  void _applyCampusClassroom(CloneStore store, LocationStore loc, CampusClassroom room) {
    loc.updateAdvanced(altitude: room.altitude);
    _selectPoint(
      GeoPoint(room.lat, room.lng),
      room.fullLabel,
      span: 0.004,
      resolveAddress: false,
    );
    if (_isTargetRunning(store, loc) || _doesRouteMatchTarget(store, loc, _targetUid)) {
      _syncParamsIfRunning(store, loc);
    }
    if (mounted) {
      showGlassSnack(context, '已定位到 ${room.fullLabel}（海拔 ${room.altitude.toStringAsFixed(0)}m）');
    }
  }

  Future<void> _openCampusSheet(CloneStore store, LocationStore loc) async {
    final room = await showCampusClassroomSheet(
      context,
      currentPoint: _point,
      currentAltitude: loc.campusGroundAltitude,
      httpClient: widget.campusHttpClient,
    );
    if (!mounted || room == null) return;
    _applyCampusClassroom(store, loc, room);
  }

  void _nudge(double northMeters, double eastMeters) {
    _userInteracted = true;
    final moved = offsetPointMeters(_point, northMeters: northMeters, eastMeters: eastMeters);
    setState(() {
      _point = moved;
      _vp = _vp.copyWith(center: moved);
      _markPendingAddressIfMoved(moved);
    });
    _scheduleReverseGeocode(moved);
    _schedulePushIfRunning(moved, _cleanAddressForSave(), immediate: true);
  }

  Future<void> _verifyLocation(CloneStore store, LocationStore loc) async {
    if (_verifying) return;
    final seq = ++_verifySeq;
    final uid = _targetUid;
    final verifyPoint = (_doesRouteMatchTarget(store, loc, uid) && loc.sample != null)
        ? loc.sample!.point
        : _point;
    setState(() => _verifying = true);
    try {
      final targetClone = uid != null ? store.byId(uid) : null;
      final perClone = targetClone != null && store.engineAvailable && targetClone.mockScope != 'global';

      Map<String, dynamic> result;
      if (perClone) {
        final rec = await NativeBridge.getCloneLocation(targetClone.packageName, userId: targetClone.userId);
        final stats = await NativeBridge.getCloneLocationStats(targetClone.packageName, userId: targetClone.userId);
        final enabled = rec['enabled'] == true;
        final rLat = (rec['lat'] as num?)?.toDouble();
        final rLng = (rec['lng'] as num?)?.toDouble();
        final dist = (enabled && rLat != null && rLng != null && rLat.isFinite && rLng.isFinite)
            ? RouteMath.distance(verifyPoint, GeoPoint(rLat, rLng))
            : null;
        final synced = enabled && dist != null && dist <= 120.0;
        result = {
          'mode': 'clone',
          'verdict': !enabled ? 'not_running' : (synced ? 'ok' : 'unsynced'),
          'syncedCount': synced ? 1 : 0,
          'totalCount': 1,
          'minDistanceMeters': dist,
          'wifiBlocked': stats['wifiBlocked'] ?? 0,
          'cellBlocked': stats['cellBlocked'] ?? 0,
          'locationServed': stats['locationServed'] ?? 0,
        };
        if (mounted && seq == _verifySeq && _targetUid == uid) {
          setState(() => _cloneStats = stats);
        }
      } else {
        final raw = await NativeBridge.verifyMockLocation(verifyPoint.lat, verifyPoint.lng);
        result = {'mode': 'global', ...raw};
      }

      if (!mounted || seq != _verifySeq || _targetUid != uid) return;
      setState(() {
        _verifying = false;
        _verifyResult = result;
      });
    } finally {
      if (mounted && seq == _verifySeq && _verifying) {
        setState(() => _verifying = false);
      }
    }
  }

  static const _scenePresets = <({
    String label,
    bool jitterEnabled,
    double? jitterMeters,
    double accuracy,
  })>[
    (label: '室内签到', jitterEnabled: true, jitterMeters: 2.0, accuracy: 8.0),
    (label: '户外自然', jitterEnabled: true, jitterMeters: 2.5, accuracy: 5.0),
    (label: '精准锁定', jitterEnabled: false, jitterMeters: null, accuracy: 2.0),
  ];

  Widget _buildVerifyResultBox(
    ColorScheme s,
    TextTheme tt,
    Color okColor,
    Color warnColor,
  ) {
    final r = _verifyResult;
    if (r == null) return const SizedBox.shrink();
    final isClone = r['mode'] == 'clone';
    final verdict = '${r['verdict'] ?? 'unsynced'}';
    final synced = (r['syncedCount'] as num?)?.toInt() ?? 0;
    final total = (r['totalCount'] as num?)?.toInt() ?? 0;
    final dist = (r['minDistanceMeters'] as num?)?.toDouble();
    final lastError = '${r['lastError'] ?? ''}'.trim();
    final ok = verdict == 'ok';
    final accent = ok ? okColor : (verdict == 'not_running' ? warnColor : s.error);
    final distHint = dist != null ? ' · 偏差 ${dist.toStringAsFixed(0)}m' : '';

    final String title;
    switch (verdict) {
      case 'ok':
        title = isClone
            ? '分身独立定位已生效$distHint'
            : '模拟生效正常（$synced/$total 通道已同步$distHint）';
      case 'not_mock_app':
        title = '未在开发者选项中选择 Alter Ego 为模拟位置应用';
      case 'no_permission':
        title = '缺少定位权限，无法读取系统定位通道';
      case 'gps_off':
        title = '手机定位服务开关未打开';
      case 'not_running':
        title = isClone ? '当前分身尚未开启独立定位' : '系统模拟定位服务未运行';
      default:
        title = isClone
            ? '分身坐标尚未与当前选中点同步'
            : '系统通道暂未同步（$synced/$total，请稍候重测）';
    }

    String detail;
    if (isClone) {
      final wifiBlocked = (r['wifiBlocked'] as num?)?.toInt() ?? 0;
      final cellBlocked = (r['cellBlocked'] as num?)?.toInt() ?? 0;
      final served = (r['locationServed'] as num?)?.toInt() ?? 0;
      detail = 'Hook 接管定位 $served 次 · 已拦截 Wi-Fi $wifiBlocked 次 · 已拦截基站 $cellBlocked 次';
    } else if (lastError.isNotEmpty) {
      detail = '最近报错：$lastError';
    } else if (ok) {
      detail = '各系统测试通道均已写入目标坐标（含光滑物理微漂移与多源精度分化）';
    } else {
      detail = '请检查上方环境状态卡或重新点击开启后再试';
    }

    return Container(
      width: double.infinity,
      padding: const EdgeInsets.fromLTRB(12, 10, 8, 10),
      decoration: BoxDecoration(
        color: accent.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(14),
        border: Border.all(color: accent.withValues(alpha: 0.35)),
      ),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(
            ok ? Icons.verified_rounded : Icons.health_and_safety_rounded,
            size: 18,
            color: accent,
          ),
          const SizedBox(width: 8),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  title,
                  style: tt.labelLarge?.copyWith(color: accent, fontWeight: FontWeight.w700),
                ),
                const SizedBox(height: 2),
                Text(
                  detail,
                  style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                ),
              ],
            ),
          ),
          IconButton(
            tooltip: '关闭体检结果',
            visualDensity: VisualDensity.compact,
            padding: EdgeInsets.zero,
            constraints: const BoxConstraints(minWidth: 28, minHeight: 28),
            onPressed: () => setState(() => _verifyResult = null),
            icon: Icon(Icons.close_rounded, size: 16, color: s.onSurfaceVariant),
          ),
        ],
      ),
    );
  }

  void _syncParamsIfRunning(CloneStore store, LocationStore loc) {
    final activeRouteHere = _doesRouteMatchTarget(store, loc, _targetUid);
    final targetClone = _targetUid != null ? store.byId(_targetUid!) : null;
    final perClone = targetClone != null && store.engineAvailable && targetClone.mockScope != 'global';
    final joyMatches = loc.joystickActive &&
        (perClone
            ? (loc.joystickMode == 'clone' && loc.joystickPkg == targetClone.packageName && loc.joystickUserId == targetClone.userId)
            : loc.joystickMode == 'global');
    if (activeRouteHere || joyMatches) {
      unawaited(
        loc.syncAdvancedParams(
          mode: perClone ? 'clone' : 'global',
          pkg: perClone ? targetClone.packageName : '',
          userId: perClone ? targetClone.userId : 0,
        ),
      );
      return;
    }
    _pushIfRunning(_point, _addressName);
  }

  void _schedulePushIfRunning(GeoPoint pt, String name, {bool immediate = false}) {
    final now = DateTime.now();
    if (immediate || _lastPushAt == null || now.difference(_lastPushAt!) >= const Duration(milliseconds: 120)) {
      _pushTimer?.cancel();
      _pushTimer = null;
      _pendingPushPoint = null;
      _pendingPushName = null;
      _lastPushAt = now;
      _pushIfRunning(pt, name);
      return;
    }
    _pendingPushPoint = pt;
    _pendingPushName = name;
    _pushTimer?.cancel();
    _pushTimer = Timer(const Duration(milliseconds: 140), _flushPendingPush);
  }

  void _flushPendingPush() {
    _pushTimer?.cancel();
    _pushTimer = null;
    final pt = _pendingPushPoint;
    final name = _pendingPushName;
    _pendingPushPoint = null;
    _pendingPushName = null;
    if (!mounted || pt == null || name == null) return;
    _lastPushAt = DateTime.now();
    _pushIfRunning(pt, name);
  }

  void _pushIfRunning(GeoPoint pt, String name) {
    final store = context.read<CloneStore>();
    final loc = context.read<LocationStore>();
    if (_doesRouteMatchTarget(store, loc, _targetUid)) {
      // 路线回放中不覆盖行进轨迹坐标
      return;
    }
    if (_targetUid == null) {
      if (loc.globalMockActive || _env['serviceRunning'] == true) {
        if (loc.joystickActive && loc.joystickMode == 'global') {
          _suppressJoystickSyncUntil = DateTime.now().add(const Duration(milliseconds: 350));
        }
        NativeBridge.updateMock(
          pt.lat,
          pt.lng,
          altitude: loc.altitude,
          accuracy: loc.accuracy,
          jitterMeters: loc.effectiveJitterMeters,
        );
        loc.setGlobalMockState(active: true, name: name, lat: pt.lat, lng: pt.lng);
      }
      return;
    }
    final c = store.byId(_targetUid!);
    if (c == null) return;
    store.update(c, (x) {
      x.mockName = name;
      x.mockLat = pt.lat;
      x.mockLng = pt.lng;
    });
    if (store.isCloneMocking(c.uid)) {
      if (loc.joystickActive &&
          loc.joystickMode == 'clone' &&
          loc.joystickPkg == c.packageName &&
          loc.joystickUserId == c.userId) {
        _suppressJoystickSyncUntil = DateTime.now().add(const Duration(milliseconds: 350));
      }
      NativeBridge.setCloneLocation(
        pkg: c.packageName,
        userId: c.userId,
        enabled: true,
        lat: pt.lat,
        lng: pt.lng,
        accuracy: loc.accuracy,
        altitude: loc.altitude,
        jitterMeters: loc.effectiveJitterMeters,
        isolateSideChannels: loc.isolateSideChannels,
      );
    } else if (store.mockingUid == c.uid) {
      if (loc.joystickActive && loc.joystickMode == 'global') {
        _suppressJoystickSyncUntil = DateTime.now().add(const Duration(milliseconds: 350));
      }
      NativeBridge.updateMock(
        pt.lat,
        pt.lng,
        altitude: loc.altitude,
        accuracy: loc.accuracy,
        jitterMeters: loc.effectiveJitterMeters,
      );
      loc.setGlobalMockState(active: true, name: name, lat: pt.lat, lng: pt.lng);
    }
  }

  Future<void> _applyPointOnMap(CloneStore store, LocationStore loc) async {
    _userInteracted = true;
    if (!_isTargetRunning(store, loc)) {
      await _startOrStop(store, loc);
      return;
    }
    if (_doesRouteMatchTarget(store, loc, _targetUid)) return;
    final cleanName = _cleanAddressForSave();
    _schedulePushIfRunning(_point, cleanName, immediate: true);
    showGlassSnack(context, '已更新模拟定位：$cleanName');
  }

  Future<void> _startOrStop(CloneStore store, LocationStore loc) async {
    _userInteracted = true;
    final cleanName = _cleanAddressForSave();
    final running = _isTargetRunning(store, loc);
    if (running) {
      if (_targetUid == null) {
        if (loc.isActive && !loc.isPerCloneRoute) loc.stopRoute();
        if (loc.joystickActive && loc.joystickMode == 'global') {
          await NativeBridge.stopLocationJoystick();
          await loc.refreshJoystickState();
        }
        await NativeBridge.stopMock();
        if (!mounted) return;
        loc.setGlobalMockState(active: false);
        if (store.mockingUid != null) store.setMocking(null);
        await _refreshEnv();
        if (mounted) showGlassSnack(context, '已停止系统模拟定位，恢复真实位置');
      } else {
        final c = store.byId(_targetUid!);
        if (c == null) return;
        if (loc.activeCloneUid == c.uid) loc.stopRoute();
        if (loc.joystickActive &&
            ((loc.joystickMode == 'clone' && loc.joystickPkg == c.packageName && loc.joystickUserId == c.userId) ||
                (loc.joystickMode == 'global' && store.mockingUid == c.uid))) {
          await NativeBridge.stopLocationJoystick();
          await loc.refreshJoystickState();
        }
        if (store.isCloneMocking(c.uid)) {
          await NativeBridge.setCloneLocation(
            pkg: c.packageName,
            userId: c.userId,
            enabled: false,
            lat: _point.lat,
            lng: _point.lng,
          );
          store.setCloneMocking(c.uid, false);
        }
        if (store.mockingUid == c.uid) {
          await NativeBridge.stopMock();
          store.setMocking(null);
          loc.setGlobalMockState(active: false);
        }
        if (mounted) showGlassSnack(context, '已停止「${c.customName}」虚拟定位');
      }
      return;
    }

    if (_targetUid == null) {
      if (loc.isActive && !loc.isPerCloneRoute) loc.stopRoute();
      final r = await NativeBridge.startMock(
        _point.lat,
        _point.lng,
        altitude: loc.altitude,
        accuracy: loc.accuracy,
        jitterMeters: loc.effectiveJitterMeters,
      );
      if (!mounted) return;
      switch (r) {
        case MockResult.ok:
          loc.setGlobalMockState(active: true, name: cleanName, lat: _point.lat, lng: _point.lng);
          loc.recordRecent(cleanName, _point.lat, _point.lng);
          await _refreshEnv();
          if (mounted) showGlassSnack(context, '已开启系统级定位：$cleanName');
        case MockResult.notMockApp:
          showMockGuideSheet(context);
        case MockResult.error:
          await _refreshEnv();
          final detail = _env['lastError']?.toString().trim();
          if (mounted) {
            showGlassSnack(
              context,
              (detail != null && detail.isNotEmpty) ? '启动失败：$detail' : '启动失败：当前设备不支持或非 Android 环境',
            );
          }
      }
      return;
    }

    final c = store.byId(_targetUid!);
    if (c == null) return;
    if (loc.activeCloneUid == c.uid) loc.stopRoute();
    store.update(c, (x) {
      x.mockEnabled = true;
      x.mockName = cleanName;
      x.mockLat = _point.lat;
      x.mockLng = _point.lng;
    });
    if (store.engineAvailable && c.mockScope != 'global') {
      final ok = await NativeBridge.setCloneLocation(
        pkg: c.packageName,
        userId: c.userId,
        enabled: true,
        lat: _point.lat,
        lng: _point.lng,
        accuracy: loc.accuracy,
        altitude: loc.altitude,
        jitterMeters: loc.effectiveJitterMeters,
        isolateSideChannels: loc.isolateSideChannels,
      );
      if (!mounted) return;
      if (ok) {
        store.setCloneMocking(c.uid, true);
        loc.recordRecent(cleanName, _point.lat, _point.lng);
        unawaited(_refreshCloneStats());
        showGlassSnack(context, '已为「${c.customName}」开启独立定位：$cleanName');
      } else {
        showGlassSnack(context, '启动失败：当前设备不支持或非 Android 环境');
      }
    } else {
      final r = await NativeBridge.startMock(
        _point.lat,
        _point.lng,
        altitude: loc.altitude,
        accuracy: loc.accuracy,
        jitterMeters: loc.effectiveJitterMeters,
      );
      if (!mounted) return;
      switch (r) {
        case MockResult.ok:
          store.setMocking(c.uid);
          loc.setGlobalMockState(active: true, name: cleanName, lat: _point.lat, lng: _point.lng);
          loc.recordRecent(cleanName, _point.lat, _point.lng);
          await _refreshEnv();
          if (mounted) showGlassSnack(context, '已为「${c.customName}」开启全局定位：$cleanName');
        case MockResult.notMockApp:
          showMockGuideSheet(context);
        case MockResult.error:
          await _refreshEnv();
          final detail = _env['lastError']?.toString().trim();
          if (mounted) {
            showGlassSnack(
              context,
              (detail != null && detail.isNotEmpty) ? '启动失败：$detail' : '启动失败：当前设备不支持或非 Android 环境',
            );
          }
      }
    }
  }

  Future<void> _toggleJoystick(CloneStore store, LocationStore loc) async {
    if (loc.joystickActive) {
      await NativeBridge.stopLocationJoystick();
      await loc.refreshJoystickState();
      _persistMovedCloneIfNeeded(store, sync: true);
      if (mounted) showGlassSnack(context, '已关闭悬浮定位摇杆');
      return;
    }
    final targetClone = _targetUid != null ? store.byId(_targetUid!) : null;
    final useClone = targetClone != null && store.engineAvailable && targetClone.mockScope != 'global';
    final mode = useClone ? 'clone' : 'global';
    if (_doesRouteMatchTarget(store, loc, _targetUid)) {
      loc.stopRoute();
    }
    final label = targetClone?.customName ?? (_addressName.trim().isNotEmpty ? _addressName : '系统全局');
    final r = await NativeBridge.startLocationJoystick(
      mode: mode,
      pkg: useClone ? targetClone.packageName : '',
      userId: useClone ? targetClone.userId : 0,
      label: label,
      lat: _point.lat,
      lng: _point.lng,
      altitude: loc.altitude,
      accuracy: loc.accuracy,
      jitterMeters: loc.effectiveJitterMeters,
      isolateSideChannels: loc.isolateSideChannels,
      speedPreset: loc.joystickSpeedPreset,
    );
    if (!mounted) return;
    switch (r) {
      case 'ok':
        if (useClone) {
          store.update(targetClone, (x) {
            x.mockEnabled = true;
            x.mockName = _addressName;
            x.mockLat = _point.lat;
            x.mockLng = _point.lng;
          });
          store.setCloneMocking(targetClone.uid, true);
          unawaited(_refreshCloneStats());
        } else {
          if (targetClone != null) store.setMocking(targetClone.uid);
          loc.setGlobalMockState(active: true, name: _addressName, lat: _point.lat, lng: _point.lng);
        }
        loc.recordRecent(_addressName, _point.lat, _point.lng);
        await loc.refreshJoystickState();
        await _refreshEnv();
        if (mounted) showGlassSnack(context, '已开启悬浮定位摇杆（拖动摇杆即可实时移动）');
      case 'no_overlay':
        showGlassSnack(context, '需要开启悬浮窗权限才能使用定位摇杆');
        await NativeBridge.compatOpen('overlay');
      case 'not_mock_app':
        showMockGuideSheet(context);
      default:
        showGlassSnack(context, '摇杆启动失败：当前设备不支持或非 Android 环境');
    }
  }

  Future<void> _grantViaShizuku() async {
    setState(() => _granting = true);
    final r = await NativeBridge.grantMockShizuku();
    if (!mounted) return;
    if (r == 'requested') return; // 等待异步回调
    setState(() => _granting = false);
    if (r == 'ok') {
      showGlassSnack(context, '已通过 Shizuku 将 Alter Ego 设为模拟位置工具');
      await _refreshEnv();
    } else if (r == 'not_installed') {
      showGlassSnack(context, '未检测到 Shizuku，可点「前往开发者选项」手动选择 Alter Ego');
    } else if (r == 'not_running') {
      showGlassSnack(context, 'Shizuku 服务未启动，请先在 Shizuku 中开启');
    } else {
      showGlassSnack(context, '授权失败：$r');
    }
  }

  Future<void> _grantViaRoot() async {
    setState(() => _granting = true);
    final r = await NativeBridge.grantMockRoot();
    if (!mounted) return;
    setState(() => _granting = false);
    if (r == 'ok') {
      showGlassSnack(context, '已通过 Root 授予模拟位置权限');
      await _refreshEnv();
    } else {
      showGlassSnack(context, 'Root 授权失败：$r');
    }
  }

  Future<void> _manualCoordInput() async {
    var inputSys = _coordSys;
    final shown = fromWgs84(_point.lat, _point.lng, inputSys);
    final pasteCtrl = TextEditingController();
    final latCtrl = TextEditingController(text: shown.lat.toStringAsFixed(6));
    final lngCtrl = TextEditingController(text: shown.lng.toStringAsFixed(6));
    final nameCtrl = TextEditingController(text: _addressName);

    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => AlertDialog(
          title: const Text('输入精确坐标'),
          content: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                DropdownButtonFormField<CoordSystem>(
                  initialValue: inputSys,
                  decoration: const InputDecoration(labelText: '输入坐标系'),
                  items: [
                    for (final sys in CoordSystem.values) DropdownMenuItem(value: sys, child: Text(sys.label)),
                  ],
                  onChanged: (v) {
                    if (v != null) setDlg(() => inputSys = v);
                  },
                ),
                const SizedBox(height: 8),
                TextField(
                  controller: pasteCtrl,
                  decoration: InputDecoration(
                    labelText: '快速粘贴（纬度, 经度）',
                    hintText: '例：39.908722, 116.397499',
                    suffixIcon: IconButton(
                      tooltip: '解析填充',
                      icon: const Icon(Icons.auto_fix_high_rounded),
                      onPressed: () {
                        final p = tryParseLatLngText(pasteCtrl.text);
                        if (p == null) return;
                        latCtrl.text = p.lat.toStringAsFixed(6);
                        lngCtrl.text = p.lng.toStringAsFixed(6);
                      },
                    ),
                  ),
                  onChanged: (v) {
                    final p = tryParseLatLngText(v);
                    if (p != null) {
                      latCtrl.text = p.lat.toStringAsFixed(6);
                      lngCtrl.text = p.lng.toStringAsFixed(6);
                    }
                  },
                ),
                const SizedBox(height: 6),
                TextField(
                  controller: nameCtrl,
                  maxLength: 20,
                  decoration: const InputDecoration(labelText: '地点备注'),
                ),
                TextField(
                  controller: latCtrl,
                  keyboardType: const TextInputType.numberWithOptions(decimal: true, signed: true),
                  decoration: const InputDecoration(labelText: '纬度（-90 ~ 90）'),
                ),
                TextField(
                  controller: lngCtrl,
                  keyboardType: const TextInputType.numberWithOptions(decimal: true, signed: true),
                  decoration: const InputDecoration(labelText: '经度（-180 ~ 180）'),
                ),
              ],
            ),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
            FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('确定')),
          ],
        ),
      ),
    );
    final la = double.tryParse(latCtrl.text.trim());
    final lo = double.tryParse(lngCtrl.text.trim());
    final nm = nameCtrl.text.trim();
    disposeAfterDialog([pasteCtrl, latCtrl, lngCtrl, nameCtrl]);
    if (ok != true || !mounted) return;
    if (la == null || lo == null || !la.isFinite || !lo.isFinite || la.abs() > 90 || lo.abs() > 180) {
      showGlassSnack(context, '坐标格式不正确');
      return;
    }
    final wgs = toWgs84(la, lo, inputSys);
    _selectPoint(wgs, nm.isEmpty ? '自定义坐标' : nm);
  }

  Future<void> _saveFavorite(LocationStore loc) async {
    final ctrl = TextEditingController(text: _addressName);
    final name = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('收藏当前位置'),
        content: SingleChildScrollView(
          child: TextField(controller: ctrl, autofocus: true, maxLength: 16, decoration: const InputDecoration(labelText: '名称')),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, ctrl.text.trim()), child: const Text('收藏')),
        ],
      ),
    );
    disposeAfterDialog([ctrl]);
    if (name == null || !mounted) return;
    loc.addFavorite(name, _point.lat, _point.lng);
    showGlassSnack(context, '已收藏「${name.isEmpty ? '未命名' : name}」');
  }

  MockRoute? _selectedRoute(LocationStore loc) {
    final all = loc.routes;
    if (all.isEmpty) return null;
    if (_selectedRouteId != null) {
      final hit = all.where((r) => r.id == _selectedRouteId).firstOrNull;
      if (hit != null) return hit;
    }
    return all.first;
  }

  Future<void> _openRouteEditor(LocationStore loc, [MockRoute? r]) async {
    final saved = await showModalBottomSheet<MockRoute>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (_) => RouteEditorSheet(initial: r),
    );
    if (saved != null && mounted) {
      setState(() => _selectedRouteId = saved.id);
    }
  }

  Future<void> _startRouteFromCenter(CloneStore store, LocationStore loc, MockRoute route) async {
    if (route.points.length < 2) {
      showGlassSnack(context, '路线坐标点不足，无法开始模拟');
      return;
    }
    if (mounted) {
      setState(() {
        _followRoute = true;
        if (_teleportWarning != null) {
          _teleportWarning = null;
          _teleportFrom = null;
          _teleportTo = null;
        }
      });
    }
    final targetClone = _targetUid != null ? store.byId(_targetUid!) : null;
    final perClone = targetClone != null && store.engineAvailable && targetClone.mockScope != 'global';
    final cloneUid = targetClone?.uid ?? 'global';

    final res = await loc.startRoute(
      route,
      cloneUid,
      perClone: perClone,
      packageName: perClone ? targetClone.packageName : null,
      userId: perClone ? targetClone.userId : 0,
    );
    if (!mounted) return;
    switch (res) {
      case MockResult.ok:
        if (targetClone != null) {
          if (perClone) {
            store.setCloneMocking(targetClone.uid, true);
            unawaited(_refreshCloneStats());
            showGlassSnack(context, '开始分身路线模拟：${route.name}');
          } else {
            store.setMocking(targetClone.uid);
            showGlassSnack(context, '开始全局路线模拟：${route.name}');
          }
        } else {
          await _refreshEnv();
          if (mounted) showGlassSnack(context, '开始系统路线模拟：${route.name}');
        }
      case MockResult.notMockApp:
        if (perClone) {
          showGlassSnack(context, '启动失败：当前设备不支持或非 Android 环境');
        } else {
          showMockGuideSheet(context);
        }
      case MockResult.error:
        showGlassSnack(context, '启动失败：当前设备不支持或非 Android 环境');
    }
  }

  Future<void> _stopRouteFromCenter(CloneStore store, LocationStore loc) async {
    final wasPerClone = loc.isPerCloneRoute;
    final routeUid = loc.activeCloneUid;
    final targetClone = _targetUid != null ? store.byId(_targetUid!) : null;
    loc.stopRoute();
    if (wasPerClone && routeUid != null) {
      final c = store.byId(routeUid) ?? targetClone;
      if (c != null) {
        await NativeBridge.setCloneLocation(
          pkg: c.packageName,
          userId: c.userId,
          enabled: false,
          lat: _point.lat,
          lng: _point.lng,
        );
        store.setCloneMocking(c.uid, false);
      }
      if (_cloneStats.isNotEmpty && mounted) {
        setState(() => _cloneStats = const {});
      }
    } else if (!wasPerClone) {
      await NativeBridge.stopMock();
      loc.setGlobalMockState(active: false);
      if (store.mockingUid != null) store.setMocking(null);
      await _refreshEnv();
    }
    if (mounted) showGlassSnack(context, '已停止路线模拟');
  }

  void _selectCloneTarget(CloneStore store, CloneApp c) {
    _pushTimer?.cancel();
    _pushTimer = null;
    _pendingPushPoint = null;
    _pendingPushName = null;
    _suppressJoystickSyncUntil = null;
    _persistMovedCloneIfNeeded(store, sync: true);
    setState(() {
      _targetUid = c.uid;
      _point = GeoPoint(c.mockLat, c.mockLng);
      _resolvedAddressPoint = _point;
      _vp = GeoViewport(_point, 0.02);
      _addressName = c.mockName;
      _verifySeq++;
      _verifying = false;
      _verifyResult = null;
      _teleportWarning = null;
      _teleportFrom = null;
      _teleportTo = null;
    });
    unawaited(_refreshCloneStats());
  }

  Future<void> _confirmDeleteRoute(LocationStore loc, MockRoute route) async {
    if (route.id.startsWith('preset:')) return;
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('删除自定义路线'),
        content: Text('确定删除路线「${route.name}」吗？正在回放的独立副本不会受影响。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('删除')),
        ],
      ),
    );
    if (ok == true) {
      loc.removeRoute(route.id);
      if (_selectedRouteId == route.id && mounted) {
        setState(() => _selectedRouteId = null);
      }
      if (mounted) showGlassSnack(context, '已删除路线「${route.name}」');
    }
  }

  Future<void> _stopAllCloneMocks(
    CloneStore store,
    LocationStore loc,
    List<CloneApp> activeClones,
  ) async {
    final activeUids = activeClones.map((e) => e.uid).toSet();
    final routeUid = loc.activeCloneUid;
    if (loc.isActive && (loc.isPerCloneRoute || (store.mockingUid != null && activeUids.contains(store.mockingUid)))) {
      loc.stopRoute();
    }
    if (loc.joystickActive &&
        (loc.joystickMode == 'clone' ||
            (loc.joystickMode == 'global' && store.mockingUid != null && activeUids.contains(store.mockingUid)))) {
      await NativeBridge.stopLocationJoystick();
      await loc.refreshJoystickState();
    }
    for (final c in activeClones) {
      if (store.isCloneMocking(c.uid) || routeUid == c.uid) {
        await NativeBridge.setCloneLocation(
          pkg: c.packageName,
          userId: c.userId,
          enabled: false,
          lat: _point.lat,
          lng: _point.lng,
        );
        store.setCloneMocking(c.uid, false);
      }
      if (store.mockingUid == c.uid) {
        await NativeBridge.stopMock();
        store.setMocking(null);
        loc.setGlobalMockState(active: false);
      }
    }
    if (mounted) {
      if (_cloneStats.isNotEmpty) {
        setState(() => _cloneStats = const {});
      }
      showGlassSnack(context, '已停止全部 ${activeClones.length} 个分身虚拟定位');
    }
  }

  Widget _buildActiveClonesCard(
    CloneStore store,
    LocationStore loc,
    List<CloneApp> activeClones,
    ColorScheme s,
    TextTheme tt,
  ) {
    return Glass(
      padding: const EdgeInsets.all(14),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(Icons.devices_other_rounded, size: 18, color: s.primary),
              const SizedBox(width: 6),
              Expanded(
                child: Text(
                  '正在模拟的分身（${activeClones.length}）',
                  style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700),
                ),
              ),
              TextButton(
                onPressed: () => _stopAllCloneMocks(store, loc, activeClones),
                style: TextButton.styleFrom(
                  foregroundColor: s.error,
                  visualDensity: VisualDensity.compact,
                  padding: const EdgeInsets.symmetric(horizontal: 10),
                ),
                child: const Text('全部停止'),
              ),
            ],
          ),
          const SizedBox(height: 8),
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: [
              for (final c in activeClones)
                ActionChip(
                  avatar: Icon(
                    loc.activeCloneUid == c.uid ? Icons.route_rounded : Icons.location_on_rounded,
                    size: 16,
                    color: _targetUid == c.uid ? s.primary : null,
                  ),
                  label: Text(
                    c.customName,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                  ),
                  side: _targetUid == c.uid ? BorderSide(color: s.primary) : null,
                  visualDensity: VisualDensity.compact,
                  onPressed: () => _selectCloneTarget(store, c),
                ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _buildRouteSimCard(CloneStore store, LocationStore loc, ColorScheme s, TextTheme tt) {
    final sel = _selectedRoute(loc);
    final activeHere = _doesRouteMatchTarget(store, loc, _targetUid);
    final smp = loc.sample;
    final activeRoute = loc.activeRoute;

    return Glass(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(Icons.route_rounded, color: s.primary, size: 20),
              const SizedBox(width: 8),
              Expanded(
                child: Text('路线模拟', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
              ),
              TextButton.icon(
                onPressed: activeHere ? null : () => _openRouteEditor(loc),
                icon: const Icon(Icons.add_road_rounded, size: 17),
                label: const Text('新建路线'),
              ),
            ],
          ),
          const SizedBox(height: 6),
          if (!activeHere) ...[
            if (loc.routes.isNotEmpty) ...[
              SizedBox(
                height: 38,
                child: ListView(
                  scrollDirection: Axis.horizontal,
                  children: [
                    for (final r in loc.routes)
                      Padding(
                        padding: const EdgeInsets.only(right: 6),
                        child: ChoiceChip(
                          label: Text(r.name),
                          selected: sel?.id == r.id,
                          showCheckmark: false,
                          onSelected: (_) => setState(() => _selectedRouteId = r.id),
                        ),
                      ),
                  ],
                ),
              ),
              const SizedBox(height: 8),
            ],
            if (sel != null) ...[
              Text(
                '${sel.points.length} 个点 · ${(sel.lengthMeters / 1000).toStringAsFixed(2)} km · ${sel.speed.label}'
                '${sel.roadSnapped ? ' · 已贴路' : ''}'
                '${sel.hasAltitudes ? ' · 含海拔' : ''}'
                '${sel.realisticPhysics ? ' · 拟真变速' : ''}',
                style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
              ),
              const SizedBox(height: 10),
              Row(
                children: [
                  Expanded(
                    child: FilledButton.tonalIcon(
                      onPressed: () => _startRouteFromCenter(store, loc, sel),
                      icon: const Icon(Icons.play_arrow_rounded, size: 19),
                      label: const FittedBox(fit: BoxFit.scaleDown, child: Text('开始路线模拟')),
                    ),
                  ),
                  if (!sel.id.startsWith('preset:')) ...[
                    const SizedBox(width: 8),
                    IconButton.outlined(
                      tooltip: '编辑路线',
                      onPressed: () => _openRouteEditor(loc, sel),
                      icon: const Icon(Icons.edit_rounded, size: 18),
                    ),
                    const SizedBox(width: 6),
                    IconButton.outlined(
                      tooltip: '删除路线',
                      onPressed: () => _confirmDeleteRoute(loc, sel),
                      icon: Icon(Icons.delete_outline_rounded, size: 18, color: s.error),
                    ),
                  ],
                ],
              ),
            ],
          ] else if (activeRoute != null && smp != null) ...[
            Builder(
              builder: (_) {
                final liveMps = loc.currentSpeedMps > 0.05
                    ? loc.currentSpeedMps
                    : activeRoute.speed.mps * loc.speedMultiplier;
                final kmh = liveMps * 3.6;
                final cornerSlow = loc.isCornerSlowdown && !smp.finished && !loc.isPaused;
                return Container(
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    borderRadius: BorderRadius.circular(16),
                    color: s.tertiaryContainer.withValues(alpha: 0.48),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Expanded(
                            child: Text(
                              activeRoute.name,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700),
                            ),
                          ),
                          if (cornerSlow)
                            Container(
                              margin: const EdgeInsets.only(right: 6),
                              padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(8),
                                color: s.tertiary.withValues(alpha: 0.16),
                              ),
                              child: Text(
                                '过弯减速',
                                style: tt.labelSmall?.copyWith(color: s.tertiary, fontWeight: FontWeight.w700),
                              ),
                            ),
                          Text(
                            '${(smp.progress * 100).toStringAsFixed(0)}%',
                            style: tt.titleSmall?.copyWith(color: s.tertiary, fontWeight: FontWeight.w700),
                          ),
                        ],
                      ),
                      SliderTheme(
                        data: SliderTheme.of(context).copyWith(
                          trackHeight: 5,
                          thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 7),
                          overlayShape: const RoundSliderOverlayShape(overlayRadius: 14),
                        ),
                        child: Slider(
                          value: smp.progress.clamp(0.0, 1.0),
                          onChanged: loc.seekRoute,
                        ),
                      ),
                      Text(
                        smp.finished
                            ? '已到达路线终点'
                            : (loc.isPaused
                                ? '已暂停 · 航向 ${smp.bearing.toStringAsFixed(0)}°'
                                : '${kmh.toStringAsFixed(1)} km/h · 航向 ${smp.bearing.toStringAsFixed(0)}°'
                                    '${smp.altitude != null ? ' · 海拔 ${smp.altitude!.toStringAsFixed(0)}m' : ''}'
                                    '${loc.isNativeRoutePlayback ? ' · 后台保活' : ''}'),
                        style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                      ),
                      const SizedBox(height: 8),
                      Wrap(
                        spacing: 6,
                        runSpacing: 4,
                        children: [
                          for (final mult in const [0.5, 1.0, 2.0, 3.0])
                            ChoiceChip(
                              label: Text('${mult == mult.truncateToDouble() ? mult.toInt() : mult}×'),
                              selected: (loc.speedMultiplier - mult).abs() < 0.05,
                              showCheckmark: false,
                              visualDensity: VisualDensity.compact,
                              onSelected: (_) => loc.setSpeedMultiplier(mult),
                            ),
                          FilterChip(
                            label: const Text('循环'),
                            selected: activeRoute.loop,
                            showCheckmark: false,
                            visualDensity: VisualDensity.compact,
                            onSelected: loc.setRouteLoop,
                          ),
                          FilterChip(
                            label: const Text('跟随'),
                            selected: _followRoute,
                            showCheckmark: false,
                            visualDensity: VisualDensity.compact,
                            onSelected: (v) => setState(() => _followRoute = v),
                          ),
                        ],
                      ),
                    ],
                  ),
                );
              },
            ),
            const SizedBox(height: 10),
            Row(
              children: [
                Expanded(
                  child: FilledButton.tonalIcon(
                    onPressed: loc.isPaused ? loc.resumeRoute : loc.pauseRoute,
                    icon: Icon(loc.isPaused ? Icons.play_arrow_rounded : Icons.pause_rounded, size: 18),
                    label: FittedBox(
                      fit: BoxFit.scaleDown,
                      child: Text(loc.isPaused ? (smp.finished ? '重新开始' : '继续路线') : '暂停路线'),
                    ),
                  ),
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: OutlinedButton.icon(
                    onPressed: () => _stopRouteFromCenter(store, loc),
                    icon: Icon(Icons.stop_rounded, size: 18, color: s.error),
                    label: FittedBox(
                      fit: BoxFit.scaleDown,
                      child: Text('停止路线', style: TextStyle(color: s.error)),
                    ),
                  ),
                ),
              ],
            ),
          ],
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final store = context.watch<CloneStore>();
    final loc = context.watch<LocationStore>();
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final dark = Theme.of(context).brightness == Brightness.dark;
    final okColor = dark ? const Color(0xFF4ADE80) : const Color(0xFF16A34A);
    final warnColor = dark ? const Color(0xFFFBBF24) : const Color(0xFFD97706);

    final isGlobalTarget = _targetUid == null;
    final targetClone = _targetUid != null ? store.byId(_targetUid!) : null;
    final perCloneNoDevNeeded =
        targetClone != null && store.engineAvailable && targetClone.mockScope != 'global';

    final mockAppOk = _env['mockAppSelected'] == true;
    final permOk = _env['locationPermGranted'] == true;
    final gpsOk = _env['gpsEnabled'] == true;
    final envReady = mockAppOk && permOk && gpsOk;
    final envCollapsedDefault = envReady || perCloneNoDevNeeded;
    final showEnvActions = !envCollapsedDefault || _envExpanded;
    final wirelessReady = _env['wirelessAdbConnected'] == true || _env['wirelessAdbPaired'] == true;
    final shizukuInstalled = _env['shizukuInstalled'] == true;
    final rootAvailable = _env['rootAvailable'] == true;
    final adbCmd = _env['adbCommand']?.toString() ?? 'adb shell appops set com.parallelspace.parallel_space android:mock_location allow';

    final running = _isTargetRunning(store, loc);
    final activeRouteMatch = _doesRouteMatchTarget(store, loc, _targetUid);
    final joystickMatchesTarget = loc.joystickActive &&
        ((isGlobalTarget && loc.joystickMode == 'global') ||
            (targetClone != null &&
                loc.joystickMode == 'clone' &&
                loc.joystickPkg == targetClone.packageName &&
                loc.joystickUserId == targetClone.userId));
    final statusLabel = activeRouteMatch
        ? (loc.isPaused ? '路线已暂停' : '路线回放中')
        : (joystickMatchesTarget ? '摇杆控制中' : (running ? '定位生效中' : '未开启'));
    final statusColor = (running || activeRouteMatch || joystickMatchesTarget) ? okColor : s.onSurfaceVariant;

    final activeMockedClones = store.clones
        .where((c) => store.isCloneMocking(c.uid) || loc.activeCloneUid == c.uid || store.mockingUid == c.uid)
        .toList(growable: false);
    final stepMeters = _nudgeSteps[_nudgeIdx];
    final displayPoint = (activeRouteMatch && loc.sample != null) ? loc.sample!.point : _point;
    final shownCoord = fromWgs84(displayPoint.lat, displayPoint.lng, _coordSys);

    final chinaPresets = _showAllChina ? chinaPresetLocations : chinaPresetLocations.take(12).toList(growable: false);

    return Scaffold(
      body: BlobBackground(
        child: SafeArea(
          bottom: false,
          child: Column(
            children: [
              AppBar(
                primary: false,
                backgroundColor: Colors.transparent,
                surfaceTintColor: Colors.transparent,
                title: const Text('高级虚拟定位'),
                actions: [
                  IconButton(
                    tooltip: '开发者定位指南',
                    onPressed: () => showMockGuideSheet(context),
                    icon: const Icon(Icons.help_outline_rounded),
                  ),
                  IconButton(
                    tooltip: '刷新状态',
                    onPressed: _refreshEnv,
                    icon: const Icon(Icons.refresh_rounded),
                  ),
                ],
              ),
              Expanded(
                child: ListView(
                  physics: const BouncingScrollPhysics(),
                  padding: const EdgeInsets.fromLTRB(18, 4, 18, 36),
                  children: [
                    // 顶部：智能环境状态卡（已就绪默认折叠操作按钮，避免首屏冗长）
                    Glass(
                      padding: const EdgeInsets.all(14),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Row(
                            children: [
                              Icon(Icons.developer_mode_rounded, color: s.primary, size: 19),
                              const SizedBox(width: 8),
                              Expanded(
                                child: Text(
                                  '开发者模拟定位工具状态',
                                  maxLines: 2,
                                  overflow: TextOverflow.ellipsis,
                                  style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w800),
                                ),
                              ),
                              if (_loadingEnv) ...[
                                const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2)),
                                const SizedBox(width: 6),
                              ],
                              _StatusBadge(
                                label: envReady ? '已就绪' : (perCloneNoDevNeeded ? '分身免配置' : '待配置'),
                                color: envCollapsedDefault ? okColor : warnColor,
                                icon: envCollapsedDefault ? Icons.check_circle_rounded : Icons.build_circle_outlined,
                              ),
                              if (envCollapsedDefault)
                                TextButton(
                                  onPressed: () => setState(() => _envExpanded = !_envExpanded),
                                  style: TextButton.styleFrom(
                                    visualDensity: VisualDensity.compact,
                                    padding: const EdgeInsets.symmetric(horizontal: 6),
                                  ),
                                  child: Text(_envExpanded ? '收起' : '配置'),
                                ),
                            ],
                          ),
                          const SizedBox(height: 8),
                          Wrap(
                            spacing: 6,
                            runSpacing: 6,
                            children: [
                              _StatusBadge(
                                label: mockAppOk ? '模拟位置应用：已设为 Alter Ego' : '模拟位置应用：未在开发者选项中选中',
                                color: mockAppOk ? okColor : warnColor,
                                icon: mockAppOk ? Icons.check_circle_rounded : Icons.warning_amber_rounded,
                              ),
                              _StatusBadge(
                                label: permOk ? '定位权限：已授权' : '定位权限：未授权',
                                color: permOk ? okColor : warnColor,
                                icon: permOk ? Icons.my_location_rounded : Icons.location_disabled_rounded,
                              ),
                              _StatusBadge(
                                label: gpsOk ? '定位服务：已开启' : '定位服务：未开启',
                                color: gpsOk ? okColor : warnColor,
                                icon: gpsOk ? Icons.gps_fixed_rounded : Icons.gps_off_rounded,
                              ),
                            ],
                          ),
                          if (showEnvActions) ...[
                            const SizedBox(height: 10),
                            Wrap(
                              spacing: 8,
                              runSpacing: 8,
                              children: [
                                FilledButton.tonalIcon(
                                  onPressed: () => NativeBridge.openDevSettings(),
                                  icon: const Icon(Icons.open_in_new_rounded, size: 17),
                                  label: const Text('前往开发者选项'),
                                ),
                                if (!mockAppOk && (wirelessReady || shizukuInstalled))
                                  FilledButton.tonalIcon(
                                    onPressed: _granting ? null : _grantViaShizuku,
                                    icon: const Icon(Icons.bolt_rounded, size: 17),
                                    label: Text(
                                      _granting
                                          ? '授权中…'
                                          : (wirelessReady && !shizukuInstalled
                                              ? '内置无线调试一键设为定位工具'
                                              : 'Shizuku 一键设为定位工具'),
                                    ),
                                  ),
                                if (!mockAppOk && rootAvailable)
                                  OutlinedButton.icon(
                                    onPressed: _granting ? null : _grantViaRoot,
                                    icon: const Icon(Icons.security_rounded, size: 17),
                                    label: const Text('Root 授权'),
                                  ),
                                if (!mockAppOk)
                                  OutlinedButton.icon(
                                    onPressed: () {
                                      Clipboard.setData(ClipboardData(text: adbCmd));
                                      showGlassSnack(context, '已复制 ADB 授权命令');
                                    },
                                    icon: const Icon(Icons.content_copy_rounded, size: 16),
                                    label: const Text('复制 ADB 命令'),
                                  ),
                                if (!gpsOk)
                                  OutlinedButton.icon(
                                    onPressed: () => NativeBridge.openLocationSettings(),
                                    icon: const Icon(Icons.settings_rounded, size: 16),
                                    label: const Text('开启位置服务'),
                                  ),
                              ],
                            ),
                          ],
                        ],
                      ),
                    ),
                    const SizedBox(height: 12),

                    // 第 1 步：先选定定位对象并了解作用范围
                    Glass(
                      padding: const EdgeInsets.all(14),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          _StepHeader(
                            step: '1',
                            title: '选择定位对象',
                            trailing: Container(
                              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                              decoration: BoxDecoration(
                                color: statusColor.withValues(alpha: 0.14),
                                borderRadius: BorderRadius.circular(999),
                              ),
                              child: Text(
                                statusLabel,
                                style: tt.labelSmall?.copyWith(color: statusColor, fontWeight: FontWeight.w700),
                              ),
                            ),
                          ),
                          const SizedBox(height: 10),
                          Wrap(
                            spacing: 8,
                            runSpacing: 6,
                            children: [
                              ChoiceChip(
                                label: const Text('系统全局（开发者工具）'),
                                selected: isGlobalTarget,
                                showCheckmark: false,
                                onSelected: (_) {
                                  _pushTimer?.cancel();
                                  _pushTimer = null;
                                  _pendingPushPoint = null;
                                  _pendingPushName = null;
                                  _suppressJoystickSyncUntil = null;
                                  _persistMovedCloneIfNeeded(store, sync: true);
                                  setState(() {
                                    _targetUid = null;
                                    _point = GeoPoint(loc.globalMockLat, loc.globalMockLng);
                                    _resolvedAddressPoint = _point;
                                    _vp = GeoViewport(_point, 0.02);
                                    _addressName = loc.globalMockName;
                                    _verifySeq++;
                                    _verifying = false;
                                    _verifyResult = null;
                                    _teleportWarning = null;
                                    _teleportFrom = null;
                                    _teleportTo = null;
                                    _cloneStats = const {};
                                  });
                                },
                              ),
                              for (final c in store.clones)
                                ChoiceChip(
                                  label: Text(c.customName, maxLines: 1, overflow: TextOverflow.ellipsis),
                                  selected: _targetUid == c.uid,
                                  showCheckmark: false,
                                  onSelected: (_) => _selectCloneTarget(store, c),
                                ),
                            ],
                          ),
                          const SizedBox(height: 8),
                          Container(
                            width: double.infinity,
                            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                            decoration: BoxDecoration(
                              color: s.surfaceContainerHigh.withValues(alpha: 0.45),
                              borderRadius: BorderRadius.circular(12),
                            ),
                            child: Text(
                              targetClone != null
                                  ? '仅作用于「${targetClone.customName}」分身，免开系统开发者模拟位置，与其他分身互不干扰。'
                                  : '作用于整部手机所有应用，需先在系统开发者选项中选择 Alter Ego。',
                              style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                            ),
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(height: 12),

                    // 第 2 步：中国互动地图选点、高亮结果栏与方向微调
                    Glass(
                      padding: const EdgeInsets.all(14),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          _StepHeader(
                            step: '2',
                            title: '中国地图选点',
                            trailing: ActionChip(
                              avatar: const Icon(Icons.layers_rounded, size: 16),
                              label: Text(_tileStyle.label),
                              visualDensity: VisualDensity.compact,
                              onPressed: () => setState(() => _tileStyle = _tileStyle.next),
                            ),
                          ),
                          const SizedBox(height: 10),
                          TextField(
                            controller: _searchCtrl,
                            textInputAction: TextInputAction.search,
                            onChanged: (v) {
                              if (v.trim().isEmpty) {
                                setState(() => _searchResults = const []);
                              } else {
                                setState(() {
                                  _searchResults = [
                                    for (final p in searchPresetLocations(v).take(6))
                                      _MapHit(p.name, p.region == '中国' ? '中国预设' : '海外预设', GeoPoint(p.lat, p.lng)),
                                  ];
                                });
                              }
                            },
                            onSubmitted: _runSearch,
                            decoration: InputDecoration(
                              hintText: '搜索国内城市、地标，或粘贴经纬度',
                              isDense: true,
                              filled: true,
                              prefixIcon: const Icon(Icons.search_rounded, size: 20),
                              border: OutlineInputBorder(
                                borderRadius: BorderRadius.circular(14),
                                borderSide: BorderSide.none,
                              ),
                              suffixIcon: Row(
                                mainAxisSize: MainAxisSize.min,
                                children: [
                                  if (_searchCtrl.text.isNotEmpty)
                                    IconButton(
                                      tooltip: '清空',
                                      onPressed: () {
                                        _searchCtrl.clear();
                                        setState(() => _searchResults = const []);
                                      },
                                      icon: const Icon(Icons.close_rounded, size: 18),
                                    ),
                                  IconButton(
                                    tooltip: '搜索地址',
                                    onPressed: _searching ? null : () => _runSearch(_searchCtrl.text),
                                    icon: _searching
                                        ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                                        : const Icon(Icons.arrow_forward_rounded, size: 18),
                                  ),
                                ],
                              ),
                            ),
                          ),
                          if (_searchResults.isNotEmpty) ...[
                            const SizedBox(height: 6),
                            ConstrainedBox(
                              constraints: const BoxConstraints(maxHeight: 150),
                              child: Material(
                                color: s.surfaceContainerHigh.withValues(alpha: 0.92),
                                borderRadius: BorderRadius.circular(14),
                                child: ListView.separated(
                                  shrinkWrap: true,
                                  padding: const EdgeInsets.symmetric(vertical: 4),
                                  itemCount: _searchResults.length,
                                  separatorBuilder: (_, _) => const Divider(height: 1),
                                  itemBuilder: (_, i) {
                                    final hit = _searchResults[i];
                                    return ListTile(
                                      dense: true,
                                      visualDensity: VisualDensity.compact,
                                      leading: Icon(Icons.place_rounded, size: 18, color: s.primary),
                                      title: Text(hit.name, maxLines: 1, overflow: TextOverflow.ellipsis),
                                      subtitle: hit.detail.isEmpty
                                          ? null
                                          : Text(hit.detail, maxLines: 1, overflow: TextOverflow.ellipsis),
                                      onTap: () => _selectPoint(hit.point, hit.name),
                                    );
                                  },
                                ),
                              ),
                            ),
                          ],
                          const SizedBox(height: 10),
                          SizedBox(
                            height: 240,
                            child: Stack(
                              children: [
                                Positioned.fill(
                                  child: GeoCanvas(
                                    viewport: _vp,
                                    onViewport: (v) {
                                      _userInteracted = true;
                                      setState(() {
                                        if (activeRouteMatch) _followRoute = false;
                                        _vp = v;
                                        _point = v.center;
                                        _markPendingAddressIfMoved(v.center);
                                      });
                                      _scheduleReverseGeocode(_point);
                                      if (running) _schedulePushIfRunning(_point, _cleanAddressForSave());
                                    },
                                    onViewportEnd: _flushPendingPush,
                                    myLocation: _myLocation,
                                    centerCrosshair: true,
                                    tileStyle: _tileStyle,
                                    route: activeRouteMatch
                                        ? (loc.activeRoute?.points ?? const [])
                                        : const [],
                                    loop: activeRouteMatch &&
                                        (loc.activeRoute?.loop ?? false),
                                    marker: activeRouteMatch
                                        ? loc.sample?.point
                                        : null,
                                    onTap: (p) {
                                      _userInteracted = true;
                                      setState(() {
                                        if (activeRouteMatch) _followRoute = false;
                                        _point = p;
                                        _vp = _vp.copyWith(center: p);
                                        _markPendingAddressIfMoved(p);
                                      });
                                      _scheduleReverseGeocode(p);
                                      _schedulePushIfRunning(p, _cleanAddressForSave(), immediate: true);
                                    },
                                  ),
                                ),
                                Positioned(
                                  right: 8,
                                  top: 8,
                                  child: ZoomButtons(
                                    viewport: _vp,
                                    onViewport: (v) {
                                      _userInteracted = true;
                                      setState(() => _vp = v);
                                    },
                                  ),
                                ),
                                Positioned(
                                  left: 8,
                                  right: 8,
                                  bottom: 8,
                                  child: Row(
                                    mainAxisAlignment: MainAxisAlignment.spaceBetween,
                                    children: [
                                      Flexible(
                                        child: Tooltip(
                                          message: '回到真机当前位置',
                                          child: FilledButton.tonalIcon(
                                            style: FilledButton.styleFrom(
                                              visualDensity: VisualDensity.compact,
                                              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                                              minimumSize: Size.zero,
                                              tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                                              backgroundColor: s.surface.withValues(alpha: 0.92),
                                              foregroundColor: s.onSurface,
                                            ),
                                            onPressed: _locating ? null : () => _locateMe(initialAuto: false),
                                            icon: _locating
                                                ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2))
                                                : const Icon(Icons.gps_fixed_rounded, size: 15),
                                            label: const Text('回真机', maxLines: 1, overflow: TextOverflow.ellipsis),
                                          ),
                                        ),
                                      ),
                                      if (!activeRouteMatch) ...[
                                        const SizedBox(width: 6),
                                        Flexible(
                                          child: FilledButton.icon(
                                            style: FilledButton.styleFrom(
                                              visualDensity: VisualDensity.compact,
                                              padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                                              minimumSize: Size.zero,
                                              tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                                              backgroundColor: running ? okColor : s.primary,
                                              foregroundColor: running
                                                  ? (dark ? const Color(0xFF052E16) : Colors.white)
                                                  : s.onPrimary,
                                            ),
                                            onPressed: () => _applyPointOnMap(store, loc),
                                            icon: Icon(
                                              running ? Icons.check_circle_rounded : Icons.my_location_rounded,
                                              size: 16,
                                            ),
                                            label: Text(
                                              running ? '更新到此点' : '定位到这里',
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                            ),
                                          ),
                                        ),
                                      ],
                                    ],
                                  ),
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(height: 10),
                          // 选中坐标高亮栏（紧贴地图下方，直观查看当前靶心位置）
                          Container(
                            width: double.infinity,
                            padding: const EdgeInsets.fromLTRB(12, 10, 6, 10),
                            decoration: BoxDecoration(
                              color: s.primaryContainer.withValues(alpha: 0.42),
                              borderRadius: BorderRadius.circular(14),
                            ),
                            child: Row(
                              children: [
                                Icon(Icons.place_rounded, size: 20, color: s.primary),
                                const SizedBox(width: 8),
                                Expanded(
                                  child: Column(
                                    crossAxisAlignment: CrossAxisAlignment.start,
                                    children: [
                                      Text(_addressName, maxLines: 2, overflow: TextOverflow.ellipsis, style: tt.titleSmall),
                                      Text(
                                        '${shownCoord.lat.toStringAsFixed(5)}, ${shownCoord.lng.toStringAsFixed(5)} · 海拔 ${(activeRouteMatch ? (loc.sample?.altitude ?? loc.altitude) : loc.altitude).toStringAsFixed(0)}m',
                                        maxLines: 2,
                                        overflow: TextOverflow.ellipsis,
                                        style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                                      ),
                                    ],
                                  ),
                                ),
                                ActionChip(
                                  label: Text(_coordSys.shortLabel),
                                  visualDensity: VisualDensity.compact,
                                  onPressed: () {
                                    const values = CoordSystem.values;
                                    setState(() => _coordSys = values[(_coordSys.index + 1) % values.length]);
                                  },
                                ),
                                IconButton(
                                  tooltip: '复制坐标',
                                  visualDensity: VisualDensity.compact,
                                  onPressed: () {
                                    final text = '${shownCoord.lat.toStringAsFixed(6)}, ${shownCoord.lng.toStringAsFixed(6)}';
                                    Clipboard.setData(ClipboardData(text: text));
                                    showGlassSnack(context, '已复制 ${_coordSys.shortLabel} 坐标');
                                  },
                                  icon: const Icon(Icons.copy_rounded, size: 18),
                                ),
                              ],
                            ),
                          ),
                          if (_teleportWarning != null && _teleportFrom != null && _teleportTo != null) ...[
                            const SizedBox(height: 8),
                            Container(
                              width: double.infinity,
                              padding: const EdgeInsets.fromLTRB(12, 8, 6, 8),
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(14),
                                color: (_teleportWarning!.level == TeleportRiskLevel.high
                                        ? s.errorContainer
                                        : s.tertiaryContainer)
                                    .withValues(alpha: 0.68),
                              ),
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Row(
                                    children: [
                                      Icon(
                                        Icons.warning_amber_rounded,
                                        size: 16,
                                        color: _teleportWarning!.level == TeleportRiskLevel.high
                                            ? s.error
                                            : s.tertiary,
                                      ),
                                      const SizedBox(width: 6),
                                      Expanded(
                                        child: Text(
                                          _teleportWarning!.title,
                                          style: tt.labelMedium?.copyWith(fontWeight: FontWeight.w700),
                                        ),
                                      ),
                                      IconButton(
                                        tooltip: '忽略提示',
                                        visualDensity: VisualDensity.compact,
                                        iconSize: 16,
                                        onPressed: () => setState(() {
                                          _teleportWarning = null;
                                          _teleportFrom = null;
                                          _teleportTo = null;
                                        }),
                                        icon: const Icon(Icons.close_rounded),
                                      ),
                                    ],
                                  ),
                                  Text(
                                    _teleportWarning!.detail,
                                    style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                                  ),
                                  Align(
                                    alignment: Alignment.centerRight,
                                    child: TextButton.icon(
                                      onPressed: () {
                                        final from = _teleportFrom!;
                                        final to = _teleportTo!;
                                        final transit = TeleportAdvisor.buildTransitRoute(
                                          from,
                                          to,
                                          name: '过渡至 $_addressName',
                                        );
                                        _startRouteFromCenter(store, loc, transit);
                                      },
                                      icon: const Icon(Icons.route_rounded, size: 16),
                                      label: const Text('改走平滑路线'),
                                    ),
                                  ),
                                ],
                              ),
                            ),
                          ],
                          const SizedBox(height: 8),
                          // 精密方向微调条
                          Container(
                            width: double.infinity,
                            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                            decoration: BoxDecoration(
                              color: s.surfaceContainerHigh.withValues(alpha: 0.48),
                              borderRadius: BorderRadius.circular(14),
                            ),
                            child: Wrap(
                              alignment: WrapAlignment.spaceBetween,
                              crossAxisAlignment: WrapCrossAlignment.center,
                              spacing: 6,
                              runSpacing: 6,
                              children: [
                                ActionChip(
                                  label: Text('微调 ${stepMeters.toInt()}m'),
                                  visualDensity: VisualDensity.compact,
                                  onPressed: () => setState(() => _nudgeIdx = (_nudgeIdx + 1) % _nudgeSteps.length),
                                ),
                                Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    IconButton.filledTonal(
                                      tooltip: '向西微调',
                                      visualDensity: VisualDensity.compact,
                                      onPressed: () => _nudge(0, -stepMeters),
                                      icon: const Icon(Icons.arrow_back_rounded, size: 18),
                                    ),
                                    const SizedBox(width: 4),
                                    IconButton.filledTonal(
                                      tooltip: '向北微调',
                                      visualDensity: VisualDensity.compact,
                                      onPressed: () => _nudge(stepMeters, 0),
                                      icon: const Icon(Icons.arrow_upward_rounded, size: 18),
                                    ),
                                    const SizedBox(width: 4),
                                    IconButton.filledTonal(
                                      tooltip: '向南微调',
                                      visualDensity: VisualDensity.compact,
                                      onPressed: () => _nudge(-stepMeters, 0),
                                      icon: const Icon(Icons.arrow_downward_rounded, size: 18),
                                    ),
                                    const SizedBox(width: 4),
                                    IconButton.filledTonal(
                                      tooltip: '向东微调',
                                      visualDensity: VisualDensity.compact,
                                      onPressed: () => _nudge(0, stepMeters),
                                      icon: const Icon(Icons.arrow_forward_rounded, size: 18),
                                    ),
                                  ],
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(height: 8),
                          Row(
                            children: [
                              Expanded(
                                child: OutlinedButton.icon(
                                  onPressed: _manualCoordInput,
                                  icon: const Icon(Icons.edit_location_alt_rounded, size: 18),
                                  label: const FittedBox(fit: BoxFit.scaleDown, child: Text('输入坐标')),
                                ),
                              ),
                              const SizedBox(width: 10),
                              Expanded(
                                child: OutlinedButton.icon(
                                  onPressed: () => _saveFavorite(loc),
                                  icon: const Icon(Icons.star_border_rounded, size: 18),
                                  label: const FittedBox(fit: BoxFit.scaleDown, child: Text('收藏位置')),
                                ),
                              ),
                            ],
                          ),
                          const SizedBox(height: 8),
                          SizedBox(
                            width: double.infinity,
                            child: FilledButton.tonalIcon(
                              onPressed: () => _openCampusSheet(store, loc),
                              icon: const Icon(Icons.school_rounded, size: 18),
                              label: FittedBox(
                                fit: BoxFit.scaleDown,
                                child: Row(
                                  mainAxisSize: MainAxisSize.min,
                                  children: [
                                    const Text('高校教室'),
                                    const SizedBox(width: 6),
                                    Text(
                                      '搜楼栋 · 选楼层',
                                      style: tt.labelSmall?.copyWith(color: s.onSurfaceVariant),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                    const SizedBox(height: 12),

                    // 将第 3、4 步放在同一列表子节点内，使选点后立即看到主操作按钮，同时保证高阶开关与控制区联动可见
                    Column(
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        // 第 3 步：启动与控制（紧接地图选点，选完即点）
                        Glass(
                          padding: const EdgeInsets.all(16),
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              _StepHeader(
                                step: '3',
                                title: '启动与控制',
                                subtitle: isGlobalTarget
                                    ? '当前将作用于：系统全局'
                                    : '当前将作用于：${targetClone?.customName ?? '当前分身'}',
                                trailing: OutlinedButton.icon(
                                  onPressed: _verifying ? null : () => _verifyLocation(store, loc),
                                  style: OutlinedButton.styleFrom(
                                    visualDensity: VisualDensity.compact,
                                    padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                                    minimumSize: Size.zero,
                                    tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                                  ),
                                  icon: _verifying
                                      ? const SizedBox(
                                          width: 14,
                                          height: 14,
                                          child: CircularProgressIndicator(strokeWidth: 2),
                                        )
                                      : const Icon(Icons.verified_user_outlined, size: 15),
                                  label: Text(_verifying ? '检测中' : '体检验证'),
                                ),
                              ),
                              const SizedBox(height: 12),
                              SizedBox(
                                width: double.infinity,
                                child: Pressable(
                                  radius: 20,
                                  onTap: () => _startOrStop(store, loc),
                                  child: Ink(
                                    padding: const EdgeInsets.symmetric(vertical: 15, horizontal: 12),
                                    decoration: BoxDecoration(
                                      borderRadius: BorderRadius.circular(20),
                                      gradient: running ? null : AppTheme.brandGradient(s),
                                      color: running ? s.errorContainer : null,
                                    ),
                                    child: Center(
                                      child: Row(
                                        mainAxisSize: MainAxisSize.min,
                                        children: [
                                          Icon(
                                            running ? Icons.stop_rounded : Icons.play_arrow_rounded,
                                            color: running ? s.onErrorContainer : Colors.white,
                                            size: 22,
                                          ),
                                          const SizedBox(width: 6),
                                          Flexible(
                                            child: Text(
                                              running
                                                  ? '停止模拟定位'
                                                  : (isGlobalTarget ? '开启系统模拟定位' : '开始分身独立定位'),
                                              maxLines: 1,
                                              overflow: TextOverflow.ellipsis,
                                              style: TextStyle(
                                                color: running ? s.onErrorContainer : Colors.white,
                                                fontWeight: FontWeight.w700,
                                                fontSize: 16,
                                              ),
                                            ),
                                          ),
                                        ],
                                      ),
                                    ),
                                  ),
                                ),
                              ),
                              const SizedBox(height: 10),
                              SizedBox(
                                width: double.infinity,
                                child: loc.joystickActive
                                    ? FilledButton.tonalIcon(
                                        onPressed: () => _toggleJoystick(store, loc),
                                        icon: const Icon(Icons.gamepad_rounded),
                                        label: const FittedBox(fit: BoxFit.scaleDown, child: Text('关闭悬浮定位摇杆')),
                                      )
                                    : OutlinedButton.icon(
                                        onPressed: () => _toggleJoystick(store, loc),
                                        icon: const Icon(Icons.gamepad_rounded),
                                        label: const FittedBox(fit: BoxFit.scaleDown, child: Text('开启悬浮定位摇杆')),
                                      ),
                              ),
                              if (_verifyResult != null) ...[
                                const SizedBox(height: 10),
                                _buildVerifyResultBox(s, tt, okColor, warnColor),
                              ],
                            ],
                          ),
                        ),
                        const SizedBox(height: 12),

                        // 第 4 步：拟真与防检测参数（带 1 行摘要与可折叠详情，支持运行中热更新）
                        Glass(
                          padding: const EdgeInsets.all(16),
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              _StepHeader(
                                step: '4',
                                title: '拟真与防检测参数',
                                trailing: TextButton.icon(
                                  onPressed: () => setState(() => _advancedExpanded = !_advancedExpanded),
                                  style: TextButton.styleFrom(
                                    visualDensity: VisualDensity.compact,
                                    padding: const EdgeInsets.symmetric(horizontal: 6),
                                  ),
                                  icon: Icon(
                                    _advancedExpanded ? Icons.expand_less_rounded : Icons.expand_more_rounded,
                                    size: 18,
                                  ),
                                  label: Text(_advancedExpanded ? '收起' : '展开'),
                                ),
                              ),
                              const SizedBox(height: 8),
                              Container(
                                width: double.infinity,
                                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                                decoration: BoxDecoration(
                                  color: s.surfaceContainerHigh.withValues(alpha: 0.42),
                                  borderRadius: BorderRadius.circular(10),
                                ),
                                child: Text(
                                  '${loc.jitterEnabled ? '微漂移 ±${loc.jitterMeters.toStringAsFixed(1)}m' : '微漂移关'} · 精度 ${loc.accuracy.toStringAsFixed(0)}m · 海拔 ${loc.altitude.toStringAsFixed(0)}m · ${loc.isolateSideChannels ? '防回弹开' : '防回弹关'}',
                                  style: tt.labelMedium?.copyWith(color: s.onSurfaceVariant),
                                ),
                              ),
                              if (_advancedExpanded) ...[
                                const SizedBox(height: 8),
                                Wrap(
                                  spacing: 6,
                                  runSpacing: 6,
                                  children: [
                                    for (final preset in _scenePresets)
                                      ChoiceChip(
                                        label: Text(preset.label),
                                        visualDensity: VisualDensity.compact,
                                        showCheckmark: false,
                                        selected: loc.jitterEnabled == preset.jitterEnabled &&
                                            (loc.accuracy - preset.accuracy).abs() < 0.2 &&
                                            (preset.jitterMeters == null ||
                                                (loc.jitterMeters - preset.jitterMeters!).abs() < 0.1),
                                        onSelected: (_) {
                                          loc.updateAdvanced(
                                            jitterEnabled: preset.jitterEnabled,
                                            jitterMeters: preset.jitterMeters,
                                            accuracy: preset.accuracy,
                                          );
                                          if (running || activeRouteMatch) {
                                            _syncParamsIfRunning(store, loc);
                                          }
                                          showGlassSnack(context, '已切换为「${preset.label}」参数');
                                        },
                                      ),
                                  ],
                                ),
                                const SizedBox(height: 4),
                                SwitchListTile(
                                  contentPadding: EdgeInsets.zero,
                                  title: const Text('自然微漂移（防静止检测）'),
                                  subtitle: Text(
                                    loc.jitterEnabled
                                        ? '模拟真实 GPS 信号小幅漂移（±${loc.jitterMeters.toStringAsFixed(1)} 米）'
                                        : '已关闭微漂移，推送固定坐标',
                                  ),
                                  value: loc.jitterEnabled,
                                  onChanged: (v) {
                                    loc.updateAdvanced(jitterEnabled: v);
                                    if (running || activeRouteMatch) _syncParamsIfRunning(store, loc);
                                  },
                                ),
                                if (loc.jitterEnabled)
                                  _LabeledSlider(
                                    label: '漂移半径',
                                    valueText: '±${loc.jitterMeters.toStringAsFixed(1)} m',
                                    value: loc.jitterMeters,
                                    min: 0.5,
                                    max: 15.0,
                                    divisions: 29,
                                    onChanged: (v) => loc.updateAdvanced(jitterMeters: v),
                                    onChangeEnd: (_) {
                                      if (running || activeRouteMatch) _syncParamsIfRunning(store, loc);
                                    },
                                  ),
                                _LabeledSlider(
                                  label: '定位精度',
                                  valueText: '${loc.accuracy.toStringAsFixed(0)} m',
                                  value: loc.accuracy,
                                  min: 1.0,
                                  max: 50.0,
                                  divisions: 49,
                                  onChanged: (v) => loc.updateAdvanced(accuracy: v),
                                  onChangeEnd: (_) {
                                    if (running || activeRouteMatch) _syncParamsIfRunning(store, loc);
                                  },
                                ),
                                _LabeledSlider(
                                  label: '海拔高度',
                                  valueText: '${loc.altitude.toStringAsFixed(0)} m',
                                  value: loc.altitude.clamp(-50.0, 4000.0),
                                  min: -50.0,
                                  max: 4000.0,
                                  divisions: 81,
                                  onChanged: (v) => loc.updateAdvanced(altitude: v),
                                  onChangeEnd: (_) {
                                    if (running || activeRouteMatch) _syncParamsIfRunning(store, loc);
                                  },
                                ),
                                SwitchListTile(
                                  contentPadding: EdgeInsets.zero,
                                  title: const Text('防回弹隔离（Wi-Fi 与基站）'),
                                  subtitle: Text(
                                    loc.isolateSideChannels
                                        ? '分身独立定位时屏蔽周边 Wi-Fi 扫描与基站侧信道，防止坐标跳回真机'
                                        : '已关闭侧信道隔离（部分应用可能通过 Wi-Fi 拉回真机位置）',
                                  ),
                                  value: loc.isolateSideChannels,
                                  onChanged: (v) {
                                    loc.updateAdvanced(isolateSideChannels: v);
                                    if (running || activeRouteMatch) _syncParamsIfRunning(store, loc);
                                  },
                                ),
                              ],
                              if (_targetUid != null &&
                                  ((_cloneStats['wifiBlocked'] ?? 0) +
                                          (_cloneStats['cellBlocked'] ?? 0) +
                                          (_cloneStats['locationServed'] ?? 0)) >
                                      0) ...[
                                const SizedBox(height: 6),
                                Container(
                                  width: double.infinity,
                                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                                  decoration: BoxDecoration(
                                    color: s.primaryContainer.withValues(alpha: 0.35),
                                    borderRadius: BorderRadius.circular(10),
                                  ),
                                  child: Row(
                                    children: [
                                      Icon(Icons.verified_user_outlined, size: 16, color: s.primary),
                                      const SizedBox(width: 6),
                                      Expanded(
                                        child: Text(
                                          '已拦截 Wi-Fi ${_cloneStats['wifiBlocked'] ?? 0} 次 · '
                                          '基站 ${_cloneStats['cellBlocked'] ?? 0} 次 · '
                                          '推送定位 ${_cloneStats['locationServed'] ?? 0} 次',
                                          style: tt.labelSmall?.copyWith(color: s.primary),
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ],
                            ],
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 12),
                    _buildRouteSimCard(store, loc, s, tt),
                    if (activeMockedClones.isNotEmpty) ...[
                      const SizedBox(height: 12),
                      _buildActiveClonesCard(store, loc, activeMockedClones, s, tt),
                    ],
                    const SizedBox(height: 14),

                    // 第 5 步：快捷选点与常用地点
                    Glass(
                      padding: const EdgeInsets.all(16),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const _StepHeader(step: '5', title: '快捷选点与常用地点'),
                          const SizedBox(height: 12),
                          if (loc.recentLocations.isNotEmpty) ...[
                            Row(
                              children: [
                                Icon(Icons.history_rounded, size: 17, color: s.primary),
                                const SizedBox(width: 6),
                                Expanded(child: Text('最近足迹', style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700))),
                                TextButton(onPressed: loc.clearRecent, child: const Text('清空')),
                              ],
                            ),
                            Wrap(
                              spacing: 8,
                              runSpacing: 6,
                              children: [
                                for (final r in loc.recentLocations)
                                  ActionChip(
                                    avatar: Icon(Icons.history_rounded, size: 16, color: s.primary),
                                    label: Text(r.name, maxLines: 1, overflow: TextOverflow.ellipsis),
                                    onPressed: () => _selectPoint(GeoPoint(r.lat, r.lng), r.name),
                                  ),
                              ],
                            ),
                            const SizedBox(height: 12),
                          ],
                          if (loc.classrooms.isNotEmpty) ...[
                            Row(
                              children: [
                                Icon(Icons.school_rounded, size: 17, color: s.primary),
                                const SizedBox(width: 6),
                                Expanded(child: Text('常用高校教室', style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700))),
                                TextButton(onPressed: () => _openCampusSheet(store, loc), child: const Text('管理全部')),
                              ],
                            ),
                            Wrap(
                              spacing: 8,
                              runSpacing: 6,
                              children: [
                                for (final c in loc.classrooms.take(8))
                                  ActionChip(
                                    avatar: Icon(Icons.school_rounded, size: 16, color: s.primary),
                                    label: Text(c.displayTitle, maxLines: 1, overflow: TextOverflow.ellipsis),
                                    onPressed: () => _applyCampusClassroom(store, loc, c),
                                  ),
                              ],
                            ),
                            const SizedBox(height: 12),
                          ],
                          if (loc.favorites.isNotEmpty) ...[
                            Row(
                              children: [
                                Icon(Icons.star_rounded, size: 17, color: s.tertiary),
                                const SizedBox(width: 6),
                                Text('我的收藏', style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700)),
                              ],
                            ),
                            const SizedBox(height: 6),
                            Wrap(
                              spacing: 8,
                              runSpacing: 6,
                              children: [
                                for (final f in loc.favorites)
                                  ActionChip(
                                    avatar: Icon(Icons.star_rounded, size: 16, color: s.tertiary),
                                    label: Text(f.name, maxLines: 1, overflow: TextOverflow.ellipsis),
                                    onPressed: () => _selectPoint(GeoPoint(f.lat, f.lng), f.name),
                                  ),
                              ],
                            ),
                            const SizedBox(height: 12),
                          ],
                          Row(
                            children: [
                              Icon(Icons.location_city_rounded, size: 17, color: s.primary),
                              const SizedBox(width: 6),
                              Expanded(child: Text('中国热门城市', style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700))),
                              TextButton(
                                onPressed: () => setState(() => _showAllChina = !_showAllChina),
                                child: Text(_showAllChina ? '收起' : '展开全部'),
                              ),
                            ],
                          ),
                          Wrap(
                            spacing: 8,
                            runSpacing: 6,
                            children: [
                              for (final p in chinaPresets)
                                ChoiceChip(
                                  label: Text(p.name),
                                  selected: _addressName == p.name && (_point.lat - p.lat).abs() < 1e-4,
                                  onSelected: (_) => _selectPoint(GeoPoint(p.lat, p.lng), p.name),
                                ),
                            ],
                          ),
                          const SizedBox(height: 6),
                          Align(
                            alignment: Alignment.centerLeft,
                            child: TextButton(
                              onPressed: () => setState(() => _showOverseas = !_showOverseas),
                              child: Text(_showOverseas ? '隐藏海外预设' : '展开海外预设（${overseasPresetLocations.length}）'),
                            ),
                          ),
                          if (_showOverseas)
                            Wrap(
                              spacing: 8,
                              runSpacing: 6,
                              children: [
                                for (final p in overseasPresetLocations)
                                  ChoiceChip(
                                    label: Text(p.name),
                                    selected: _addressName == p.name && (_point.lat - p.lat).abs() < 1e-4,
                                    onSelected: (_) => _selectPoint(GeoPoint(p.lat, p.lng), p.name),
                                  ),
                              ],
                            ),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _StepHeader extends StatelessWidget {
  const _StepHeader({
    required this.step,
    required this.title,
    this.subtitle,
    this.trailing,
  });

  final String step;
  final String title;
  final String? subtitle;
  final Widget? trailing;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    return Row(
      crossAxisAlignment: CrossAxisAlignment.center,
      children: [
        Container(
          width: 22,
          height: 22,
          alignment: Alignment.center,
          decoration: BoxDecoration(
            color: s.primaryContainer,
            shape: BoxShape.circle,
          ),
          child: Text(
            step,
            style: tt.labelSmall?.copyWith(
              color: s.onPrimaryContainer,
              fontWeight: FontWeight.w800,
            ),
          ),
        ),
        const SizedBox(width: 8),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            mainAxisSize: MainAxisSize.min,
            children: [
              Text(
                title,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800),
              ),
              if (subtitle != null && subtitle!.isNotEmpty)
                Text(
                  subtitle!,
                  maxLines: 2,
                  overflow: TextOverflow.ellipsis,
                  style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                ),
            ],
          ),
        ),
        if (trailing != null) ...[
          const SizedBox(width: 6),
          trailing!,
        ],
      ],
    );
  }
}

class _StatusBadge extends StatelessWidget {
  const _StatusBadge({required this.label, required this.color, required this.icon});
  final String label;
  final Color color;
  final IconData icon;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.14),
        borderRadius: BorderRadius.circular(999),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: 14, color: color),
          const SizedBox(width: 5),
          Flexible(
            child: Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: Theme.of(context).textTheme.labelSmall?.copyWith(color: color, fontWeight: FontWeight.w700),
            ),
          ),
        ],
      ),
    );
  }
}

class _LabeledSlider extends StatelessWidget {
  const _LabeledSlider({
    required this.label,
    required this.valueText,
    required this.value,
    required this.min,
    required this.max,
    required this.divisions,
    required this.onChanged,
    required this.onChangeEnd,
  });

  final String label;
  final String valueText;
  final double value;
  final double min;
  final double max;
  final int divisions;
  final ValueChanged<double> onChanged;
  final ValueChanged<double> onChangeEnd;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Row(
          children: [
            Text(label, style: tt.bodyMedium),
            const Spacer(),
            Text(valueText, style: tt.labelMedium?.copyWith(color: s.primary, fontWeight: FontWeight.w700)),
          ],
        ),
        Slider(
          value: value.clamp(min, max),
          min: min,
          max: max,
          divisions: divisions,
          onChanged: onChanged,
          onChangeEnd: onChangeEnd,
        ),
      ],
    );
  }
}

class _MapHit {
  const _MapHit(this.name, this.detail, this.point);
  final String name;
  final String detail;
  final GeoPoint point;
}
