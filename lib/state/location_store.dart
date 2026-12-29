import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../data/mock_locations.dart';
import '../models/campus_models.dart';
import '../models/location_models.dart';
import '../services/native_bridge.dart';

/// 收藏定位点 + 用户路线 + 路线回放引擎。
///
/// 回放在 Dart 侧以计时器推进（与 Kotlin 共用相同的 RouteMath 插值），
/// 每一步通过 NativeBridge.startMock 把插值坐标推给系统级模拟定位服务；
/// 该前台服务会持续重推最后坐标，因此 App 退到后台时位置会停在当前点。
class LocationStore extends ChangeNotifier {
  LocationStore(this._prefs, {DateTime Function()? now}) : _now = now ?? DateTime.now {
    _load();
  }

  final DateTime Function() _now;

  static const _favKey = 'loc.favorites.v1';
  static const _routeKey = 'loc.routes.v1';
  static const _advKey = 'loc.adv.v1';
  static const _recentKey = 'loc.recent.v1';
  static const _globalKey = 'loc.global.v1';
  static const _classroomsKey = 'loc.campus.classrooms.v1';
  static const _campusCfgKey = 'loc.campus.cfg.v1';
  static const _campusCacheKey = 'loc.campus.cache.v1';
  static const Duration campusCacheTtl = Duration(days: 30);
  static const int _maxCampusCacheEntries = 40;
  final SharedPreferences _prefs;

  final List<FavoriteLocation> _favorites = [];
  final List<FavoriteLocation> _recent = [];
  final List<MockRoute> _routes = [];
  final List<CampusClassroom> _classrooms = [];
  String _amapWebKey = '';
  String _campusProxyBaseUrl = '';
  double _campusGroundAltitude = 35.0;
  final Map<String, ({int savedAtMs, List<CampusPoi> items})> _campusCache = {};

  List<FavoriteLocation> get favorites => List.unmodifiable(_favorites);
  List<FavoriteLocation> get recentLocations => List.unmodifiable(_recent);
  String get amapWebKey => _amapWebKey;
  String get campusProxyBaseUrl => _campusProxyBaseUrl;
  double get campusGroundAltitude => _campusGroundAltitude;
  bool get hasAmapWebKey => _amapWebKey.trim().isNotEmpty;
  bool get hasCampusProxy => _campusProxyBaseUrl.trim().isNotEmpty;
  int get campusCacheCount => _campusCache.length;

  /// 按「学校 → 楼栋 → 楼座/楼层 → 教室」排序的高校教室档案。
  List<CampusClassroom> get classrooms {
    final sorted = [..._classrooms]..sort((a, b) {
        final sc = a.school.compareTo(b.school);
        if (sc != 0) return sc;
        final bl = a.building.compareTo(b.building);
        if (bl != 0) return bl;
        final un = a.unit.compareTo(b.unit);
        if (un != 0) return un;
        final fl = a.floor.compareTo(b.floor);
        if (fl != 0) return fl;
        return a.room.compareTo(b.room);
      });
    return List.unmodifiable(sorted);
  }

  /// 三级树形视图：学校 -> 楼栋 -> 教室列表。
  Map<String, Map<String, List<CampusClassroom>>> get classroomsTree {
    final tree = <String, Map<String, List<CampusClassroom>>>{};
    for (final c in classrooms) {
      final byBldg = tree.putIfAbsent(c.school, () => <String, List<CampusClassroom>>{});
      byBldg.putIfAbsent(c.building, () => <CampusClassroom>[]).add(c);
    }
    return {
      for (final e in tree.entries)
        e.key: Map.unmodifiable({
          for (final b in e.value.entries) b.key: List<CampusClassroom>.unmodifiable(b.value),
        }),
    };
  }

  /// 高级定位参数（供开发者定位工具、定点与路线模拟共用）。
  double altitude = 35.0;
  double accuracy = 5.0;
  bool jitterEnabled = true;
  double jitterMeters = 2.5;
  bool isolateSideChannels = true;
  double get effectiveJitterMeters => jitterEnabled ? jitterMeters : 0.0;

  /// 独立系统级全局定位状态（可不绑定任何分身直接使用）。
  bool globalMockActive = false;
  String globalMockName = '北京天安门';
  double globalMockLat = 39.908722;
  double globalMockLng = 116.397499;

  /// 悬浮定位摇杆实时状态。
  bool joystickActive = false;
  String joystickMode = 'clone';
  String joystickPkg = '';
  int joystickUserId = 0;
  String joystickLabel = '';
  double? joystickLat;
  double? joystickLng;
  double joystickSpeed = 0.0;
  double joystickBearing = 0.0;
  bool joystickCruising = false;
  int joystickSpeedPreset = 0;

  /// 内置预设 + 用户自建路线。
  List<MockRoute> get routes => [...presetRoutes(), ..._routes];
  List<MockRoute> get userRoutes => List.unmodifiable(_routes);

  // ---- 回放状态 ----
  Timer? _timer;
  double _traveledMeters = 0; // 当前已行进路程（动态速度积分）
  DateTime? _lastTickAt; // 最近一次积分时钟（暂停时为 null）
  double _elapsedSec = 0; // 播放累计秒数（驱动自然变速曲线）
  double _currentSpeedMps = 0;
  double _speedMultiplier = 1.0;
  bool _isCornerSlowdown = false;
  bool _nativeRouteActive = false;
  bool _nativeRoutePaused = false;
  MockRoute? _route;
  String? _cloneUid; // 回放绑定的分身
  bool _perClone = false;
  String? _pkg;
  int _userId = 0;
  RouteSample? _sample;
  final Map<String, ({GeoPoint point, DateTime at})> _lastJumpTrack = {};

  bool get isPlaying => _route != null && (_nativeRouteActive ? !_nativeRoutePaused : _timer != null);
  bool get isPaused => _route != null && (_nativeRouteActive ? _nativeRoutePaused : _timer == null);
  bool get isActive => _route != null;
  bool get isPerCloneRoute => _perClone;
  bool get isNativeRoutePlayback => _nativeRouteActive;
  MockRoute? get activeRoute => _route;
  String? get activeCloneUid => _cloneUid;
  RouteSample? get sample => _sample;
  double get currentSpeedMps => _currentSpeedMps;
  double get speedMultiplier => _speedMultiplier;
  bool get isCornerSlowdown => _isCornerSlowdown;

  double get progress => _sample?.progress ?? 0;

  void _load() {
    _favorites.clear();
    _recent.clear();
    _routes.clear();
    _classrooms.clear();
    _campusCache.clear();
    _amapWebKey = '';
    _campusProxyBaseUrl = '';
    _campusGroundAltitude = 35.0;
    final f = _prefs.getString(_favKey);
    if (f != null) {
      try {
        for (final e in jsonDecode(f) as List) {
          final x = FavoriteLocation.fromJson(e);
          if (x != null) _favorites.add(x);
        }
      } catch (_) {}
    }
    final recRaw = _prefs.getString(_recentKey);
    if (recRaw != null) {
      try {
        for (final e in jsonDecode(recRaw) as List) {
          final x = FavoriteLocation.fromJson(e);
          if (x != null) _recent.add(x);
        }
      } catch (_) {}
    }
    final r = _prefs.getString(_routeKey);
    if (r != null) {
      try {
        for (final e in jsonDecode(r) as List) {
          final x = MockRoute.fromJson(e);
          if (x != null) _routes.add(x);
        }
      } catch (_) {}
    }
    final advRaw = _prefs.getString(_advKey);
    if (advRaw != null) {
      try {
        final m = jsonDecode(advRaw);
        if (m is Map) {
          if (m['alt'] is num) altitude = (m['alt'] as num).toDouble().clamp(-100.0, 6000.0);
          if (m['acc'] is num) accuracy = (m['acc'] as num).toDouble().clamp(1.0, 100.0);
          if (m['jitOn'] is bool) jitterEnabled = m['jitOn'] as bool;
          if (m['jitM'] is num) jitterMeters = (m['jitM'] as num).toDouble().clamp(0.5, 20.0);
          if (m['isoSc'] is bool) isolateSideChannels = m['isoSc'] as bool;
        }
      } catch (_) {}
    }
    final gRaw = _prefs.getString(_globalKey);
    if (gRaw != null) {
      try {
        final m = jsonDecode(gRaw);
        if (m is Map) {
          final nm = m['name']?.toString().trim() ?? '';
          final la = m['lat'];
          final lo = m['lng'];
          if (la is num && lo is num && la.abs() <= 90 && lo.abs() <= 180) {
            globalMockLat = la.toDouble();
            globalMockLng = lo.toDouble();
            if (nm.isNotEmpty) globalMockName = nm;
          }
        }
      } catch (_) {}
    }
    final crRaw = _prefs.getString(_classroomsKey);
    if (crRaw != null) {
      try {
        for (final e in jsonDecode(crRaw) as List) {
          final x = CampusClassroom.fromJson(e);
          if (x != null) _classrooms.add(x);
        }
      } catch (_) {}
    }
    final cfgRaw = _prefs.getString(_campusCfgKey);
    if (cfgRaw != null) {
      try {
        final m = jsonDecode(cfgRaw);
        if (m is Map) {
          _amapWebKey = m['amapKey']?.toString().trim() ?? '';
          _campusProxyBaseUrl = m['proxyUrl']?.toString().trim() ?? '';
          final ga = m['groundAlt'];
          if (ga is num && ga.toDouble().isFinite) {
            _campusGroundAltitude = ga.toDouble().clamp(-100.0, 5000.0);
          }
        }
      } catch (_) {}
    }
    final ccRaw = _prefs.getString(_campusCacheKey);
    if (ccRaw != null) {
      try {
        final m = jsonDecode(ccRaw);
        final nowMs = _now().millisecondsSinceEpoch;
        if (m is Map) {
          for (final entry in m.entries) {
            final k = entry.key.toString();
            final v = entry.value;
            if (v is! Map) continue;
            final ts = v['ts'];
            final itemsRaw = v['items'];
            if (ts is! num || itemsRaw is! List) continue;
            final age = nowMs - ts.toInt();
            if (age < 0 || age > campusCacheTtl.inMilliseconds) continue;
            final list = <CampusPoi>[];
            for (final p in itemsRaw) {
              final poi = CampusPoi.fromJson(p);
              if (poi != null) list.add(poi);
            }
            if (list.isNotEmpty) {
              _campusCache[k] = (savedAtMs: ts.toInt(), items: List.unmodifiable(list));
            }
          }
        }
      } catch (_) {}
    }
  }

  void _saveFav() => _prefs.setString(_favKey, jsonEncode([for (final f in _favorites) f.toJson()]));
  void _saveRecent() => _prefs.setString(_recentKey, jsonEncode([for (final f in _recent) f.toJson()]));
  void _saveRoutes() => _prefs.setString(_routeKey, jsonEncode([for (final r in _routes) r.toJson()]));
  void _saveClassrooms() => _prefs.setString(_classroomsKey, jsonEncode([for (final c in _classrooms) c.toJson()]));
  void _saveCampusCfg() => _prefs.setString(
        _campusCfgKey,
        jsonEncode({
          'amapKey': _amapWebKey,
          'proxyUrl': _campusProxyBaseUrl,
          'groundAlt': _campusGroundAltitude,
        }),
      );
  void _saveCampusCache() => _prefs.setString(
        _campusCacheKey,
        jsonEncode({
          for (final e in _campusCache.entries)
            e.key: {
              'ts': e.value.savedAtMs,
              'items': [for (final p in e.value.items) p.toJson()],
            },
        }),
      );
  void _saveAdv() => _prefs.setString(
        _advKey,
        jsonEncode({
          'alt': altitude,
          'acc': accuracy,
          'jitOn': jitterEnabled,
          'jitM': jitterMeters,
          'isoSc': isolateSideChannels,
        }),
      );
  void _saveGlobal() => _prefs.setString(
        _globalKey,
        jsonEncode({'name': globalMockName, 'lat': globalMockLat, 'lng': globalMockLng}),
      );

  void updateCampusConfig({
    String? amapWebKey,
    String? campusProxyBaseUrl,
    double? campusGroundAltitude,
  }) {
    var changed = false;
    if (amapWebKey != null) {
      final clean = amapWebKey.trim();
      if (clean != _amapWebKey) {
        _amapWebKey = clean;
        changed = true;
      }
    }
    if (campusProxyBaseUrl != null) {
      final clean = campusProxyBaseUrl.trim();
      if (clean != _campusProxyBaseUrl) {
        _campusProxyBaseUrl = clean;
        changed = true;
      }
    }
    if (campusGroundAltitude != null && campusGroundAltitude.isFinite) {
      final clean = campusGroundAltitude.clamp(-100.0, 5000.0);
      if ((clean - _campusGroundAltitude).abs() > 1e-6) {
        _campusGroundAltitude = clean;
        changed = true;
      }
    }
    if (changed) {
      _saveCampusCfg();
      notifyListeners();
    }
  }

  CampusClassroom saveClassroom(CampusClassroom item) {
    final cleanId =
        item.id.trim().isEmpty ? 'cr_${_now().microsecondsSinceEpoch.toRadixString(36)}' : item.id.trim();
    final entry = item.copyWith(id: cleanId, updatedAtMs: _now().millisecondsSinceEpoch);
    final idx = _classrooms.indexWhere((e) => e.id == cleanId || e.dedupKey == entry.dedupKey);
    late final CampusClassroom stored;
    if (idx == -1) {
      _classrooms.add(entry);
      stored = entry;
    } else {
      stored = entry.copyWith(id: _classrooms[idx].id);
      _classrooms[idx] = stored;
    }
    _saveClassrooms();
    notifyListeners();
    return stored;
  }

  void removeClassroom(String id) {
    final before = _classrooms.length;
    _classrooms.removeWhere((e) => e.id == id);
    if (_classrooms.length != before) {
      _saveClassrooms();
      notifyListeners();
    }
  }

  void removeCampusSchool(String school) {
    final before = _classrooms.length;
    _classrooms.removeWhere((e) => e.school == school);
    if (_classrooms.length != before) {
      _saveClassrooms();
      notifyListeners();
    }
  }

  int importClassrooms(List<CampusClassroom> incoming, {bool replace = false}) {
    if (replace) _classrooms.clear();
    var count = 0;
    for (final raw in incoming) {
      final idx = _classrooms.indexWhere((e) => e.dedupKey == raw.dedupKey);
      if (idx == -1) {
        _classrooms.add(
          raw.copyWith(
            id: raw.id.trim().isEmpty ? 'cr_${_now().microsecondsSinceEpoch.toRadixString(36)}_$count' : raw.id,
          ),
        );
        count++;
      } else {
        _classrooms[idx] = raw.copyWith(id: _classrooms[idx].id);
        count++;
      }
    }
    if (count > 0 || replace) {
      _saveClassrooms();
      notifyListeners();
    }
    return count;
  }

  List<CampusPoi>? getCachedCampusQuery(String key) {
    final entry = _campusCache[key];
    if (entry == null) return null;
    final age = _now().millisecondsSinceEpoch - entry.savedAtMs;
    if (age < 0 || age > campusCacheTtl.inMilliseconds) {
      _campusCache.remove(key);
      _saveCampusCache();
      return null;
    }
    return entry.items;
  }

  void putCachedCampusQuery(String key, List<CampusPoi> items) {
    if (items.isEmpty) return;
    final nowMs = _now().millisecondsSinceEpoch;
    _campusCache.removeWhere((_, v) {
      final age = nowMs - v.savedAtMs;
      return age < 0 || age > campusCacheTtl.inMilliseconds;
    });
    _campusCache[key] = (savedAtMs: nowMs, items: List.unmodifiable(items));
    while (_campusCache.length > _maxCampusCacheEntries) {
      final oldestKey = _campusCache.entries
          .reduce((a, b) => a.value.savedAtMs <= b.value.savedAtMs ? a : b)
          .key;
      _campusCache.remove(oldestKey);
    }
    _saveCampusCache();
    notifyListeners();
  }

  void clearCampusCache() {
    if (_campusCache.isEmpty) return;
    _campusCache.clear();
    _saveCampusCache();
    notifyListeners();
  }

  void updateAdvanced({
    double? altitude,
    double? accuracy,
    bool? jitterEnabled,
    double? jitterMeters,
    bool? isolateSideChannels,
  }) {
    if (altitude != null && altitude.isFinite) this.altitude = altitude.clamp(-100.0, 6000.0);
    if (accuracy != null && accuracy.isFinite) this.accuracy = accuracy.clamp(1.0, 100.0);
    if (jitterEnabled != null) this.jitterEnabled = jitterEnabled;
    if (jitterMeters != null && jitterMeters.isFinite) this.jitterMeters = jitterMeters.clamp(0.5, 20.0);
    if (isolateSideChannels != null) this.isolateSideChannels = isolateSideChannels;
    _saveAdv();
    notifyListeners();
  }

  void syncJoystickState(Map<String, dynamic> raw) {
    joystickActive = raw['running'] == true;
    final m = raw['mode']?.toString();
    if (m == 'global' || m == 'clone') joystickMode = m!;
    joystickPkg = raw['pkg']?.toString() ?? '';
    final uidRaw = raw['userId'];
    joystickUserId = uidRaw is num ? uidRaw.toInt() : 0;
    joystickLabel = raw['label']?.toString() ?? '';
    final la = raw['lat'];
    final lo = raw['lng'];
    if (la is num && lo is num && la.isFinite && lo.isFinite && la.abs() <= 90 && lo.abs() <= 180) {
      joystickLat = la.toDouble();
      joystickLng = lo.toDouble();
      if (joystickActive && joystickMode == 'global') {
        globalMockActive = true;
        globalMockLat = joystickLat!;
        globalMockLng = joystickLng!;
      }
    }
    final sp = raw['speed'];
    joystickSpeed = sp is num && sp.isFinite ? sp.toDouble() : 0.0;
    final br = raw['bearing'];
    joystickBearing = br is num && br.isFinite ? br.toDouble() : 0.0;
    joystickCruising = raw['cruising'] == true;
    final pr = raw['speedPreset'];
    if (pr is num) joystickSpeedPreset = pr.toInt().clamp(0, 3);
    notifyListeners();
  }

  Future<void> refreshJoystickState() async {
    final st = await NativeBridge.getLocationJoystickState();
    syncJoystickState(st);
  }

  void setGlobalMockState({
    required bool active,
    String? name,
    double? lat,
    double? lng,
  }) {
    globalMockActive = active;
    var coordsChanged = false;
    if (name != null && name.trim().isNotEmpty) {
      globalMockName = name.trim();
      coordsChanged = true;
    }
    if (lat != null && lng != null && lat.isFinite && lng.isFinite && lat.abs() <= 90 && lng.abs() <= 180) {
      globalMockLat = lat;
      globalMockLng = lng;
      coordsChanged = true;
    }
    if (coordsChanged) _saveGlobal();
    notifyListeners();
  }

  void recordRecent(String name, double lat, double lng) {
    if (!lat.isFinite || !lng.isFinite || lat.abs() > 90 || lng.abs() > 180) return;
    final label = name.trim().isEmpty ? '已选位置' : name.trim();
    final target = GeoPoint(lat, lng);
    _recent.removeWhere((e) => RouteMath.distance(target, GeoPoint(e.lat, e.lng)) < 25.0);
    _recent.insert(
      0,
      FavoriteLocation(
        id: 'h${DateTime.now().microsecondsSinceEpoch.toRadixString(36)}',
        name: label,
        lat: lat,
        lng: lng,
      ),
    );
    if (_recent.length > 10) {
      _recent.removeRange(10, _recent.length);
    }
    _saveRecent();
    notifyListeners();
  }

  void clearRecent() {
    if (_recent.isEmpty) return;
    _recent.clear();
    _saveRecent();
    notifyListeners();
  }

  // ---- 收藏 ----
  FavoriteLocation addFavorite(String name, double lat, double lng) {
    final f = FavoriteLocation(
      id: 'f${DateTime.now().microsecondsSinceEpoch.toRadixString(36)}',
      name: name.trim().isEmpty ? '未命名' : name.trim(),
      lat: lat,
      lng: lng,
    );
    _favorites.insert(0, f);
    _saveFav();
    notifyListeners();
    return f;
  }

  void renameFavorite(String id, String name) {
    final f = _favorites.where((e) => e.id == id).firstOrNull;
    if (f != null && name.trim().isNotEmpty) {
      f.name = name.trim();
      _saveFav();
      notifyListeners();
    }
  }

  void removeFavorite(String id) {
    _favorites.removeWhere((e) => e.id == id);
    _saveFav();
    notifyListeners();
  }

  // ---- 用户路线 ----
  MockRoute saveRoute({
    String? id,
    required String name,
    required List<GeoPoint> points,
    List<double>? altitudes,
    bool loop = false,
    SpeedMode speed = SpeedMode.walk,
    bool realisticPhysics = true,
    bool roadSnapped = false,
  }) {
    final rid = id ?? 'r${DateTime.now().microsecondsSinceEpoch.toRadixString(36)}';
    final validAlts =
        (altitudes != null && altitudes.length == points.length) ? List<double>.unmodifiable(altitudes) : null;
    final route = MockRoute(
      id: rid,
      name: name.trim().isEmpty ? '未命名路线' : name.trim(),
      points: points,
      altitudes: validAlts,
      loop: loop,
      speed: speed,
      realisticPhysics: realisticPhysics,
      roadSnapped: roadSnapped,
    );
    final i = _routes.indexWhere((e) => e.id == rid);
    if (i == -1) {
      _routes.insert(0, route);
    } else {
      _routes[i] = route;
    }
    _saveRoutes();
    notifyListeners();
    return route;
  }

  /// 删除路线。正在回放的是独立副本，不受影响。
  void removeRoute(String id) {
    _routes.removeWhere((e) => e.id == id);
    _saveRoutes();
    notifyListeners();
  }

  /// 导入备份：replace 时清空后写入；否则按 id 合并（跳过已存在）。返回新增数量。
  int importData(List<FavoriteLocation> favs, List<MockRoute> routes, {required bool replace}) {
    if (replace) {
      stopRoute();
      _favorites.clear();
      _routes.clear();
    }
    var n = 0;
    for (final f in favs) {
      if (_favorites.any((e) => e.id == f.id)) continue;
      _favorites.add(f);
      n++;
    }
    for (final r in routes) {
      if (r.id.startsWith('preset:') || _routes.any((e) => e.id == r.id)) continue;
      _routes.add(r);
      n++;
    }
    _saveFav();
    _saveRoutes();
    notifyListeners();
    return n;
  }

  // ---- 回放 ----
  Future<MockResult> startRoute(
    MockRoute route,
    String cloneUid, {
    bool perClone = false,
    String? packageName,
    int userId = 0,
  }) async {
    if (route.points.length < 2) return MockResult.error;
    if (perClone && (packageName == null || packageName.isEmpty)) return MockResult.error;

    // 启动路线前关闭同作用域悬浮摇杆，避免互相抢写坐标
    final conflictJoystick = joystickActive &&
        ((!perClone && joystickMode == 'global') ||
            (perClone && joystickMode == 'clone' && joystickPkg == packageName && joystickUserId == userId));
    if (conflictJoystick) {
      await NativeBridge.stopLocationJoystick();
      joystickActive = false;
      joystickCruising = false;
      joystickSpeed = 0.0;
    }

    final wasNative = _nativeRouteActive;
    _timer?.cancel();
    _timer = null;
    _lastTickAt = null;
    const initialMultiplier = 1.0;

    final first = RoutePhysics.sampleWithPhysics(
      route,
      0,
      elapsedSeconds: 0,
      speedMultiplier: initialMultiplier,
    );
    final startAlt = first.altitude ?? altitude;

    final nativeRes = await NativeBridge.startNativeRoute(
      mode: perClone ? 'clone' : 'global',
      cloneUid: cloneUid,
      pkg: packageName ?? '',
      userId: userId,
      routeId: route.id,
      routeName: route.name,
      points: route.points,
      altitudes: route.hasAltitudes ? route.altitudes : null,
      loop: route.loop,
      baseSpeedMps: route.speed.mps,
      speedMultiplier: initialMultiplier,
      realisticPhysics: route.realisticPhysics,
      altitude: startAlt,
      accuracy: accuracy,
      jitterMeters: effectiveJitterMeters,
      isolateSideChannels: isolateSideChannels,
    );
    if (nativeRes == 'not_mock_app') return MockResult.notMockApp;
    if (nativeRes == 'error') return MockResult.error;

    final useNative = nativeRes == 'ok';
    if (!useNative) {
      if (wasNative) {
        await NativeBridge.stopNativeRoute();
      }
      if (perClone) {
        final ok = await NativeBridge.setCloneLocation(
          pkg: packageName!,
          userId: userId,
          enabled: true,
          lat: first.point.lat,
          lng: first.point.lng,
          accuracy: accuracy,
          altitude: startAlt,
          jitterMeters: effectiveJitterMeters,
          isolateSideChannels: isolateSideChannels,
        );
        if (!ok) return MockResult.error;
      } else {
        final r = await NativeBridge.startMock(
          first.point.lat,
          first.point.lng,
          altitude: startAlt,
          accuracy: accuracy,
          jitterMeters: effectiveJitterMeters,
        );
        if (r != MockResult.ok) return r;
      }
    }

    if (!perClone) {
      globalMockActive = true;
      globalMockLat = first.point.lat;
      globalMockLng = first.point.lng;
    }
    _route = route;
    _cloneUid = cloneUid;
    _perClone = perClone;
    _pkg = packageName;
    _userId = userId;
    _traveledMeters = 0;
    _elapsedSec = 0;
    _speedMultiplier = initialMultiplier;
    _sample = first;
    _currentSpeedMps = first.effectiveSpeedMps ?? route.speed.mps;
    _isCornerSlowdown = route.realisticPhysics && first.turnAngleDeg > 25.0;
    _nativeRouteActive = useNative;
    _nativeRoutePaused = false;
    if (useNative) {
      _timer?.cancel();
      _timer = null;
      _lastTickAt = null;
    } else {
      _lastTickAt = _now();
      _startTimer();
    }
    notifyListeners();
    return MockResult.ok;
  }

  void _advanceByClock() {
    final route = _route;
    final last = _lastTickAt;
    if (route == null || last == null) return;
    final now = _now();
    final dtSec = (now.difference(last).inMilliseconds / 1000.0).clamp(0.0, 10.0);
    _lastTickAt = now;

    final cur = _sample ??
        RoutePhysics.sampleWithPhysics(
          route,
          _traveledMeters,
          elapsedSeconds: _elapsedSec,
          speedMultiplier: _speedMultiplier,
        );
    final stepSpeed = cur.finished
        ? 0.0
        : RoutePhysics.effectiveSpeedMps(
            baseSpeedMps: route.speed.mps * _speedMultiplier,
            turnDeg: cur.turnAngleDeg,
            elapsedSeconds: _elapsedSec,
            realisticPhysics: route.realisticPhysics,
          );
    _traveledMeters += dtSec * stepSpeed;
    _elapsedSec += dtSec;
    final total = route.lengthMeters;
    if (route.loop && total > 0) {
      _traveledMeters = _traveledMeters % total;
    }
    final next = RoutePhysics.sampleWithPhysics(
      route,
      _traveledMeters,
      elapsedSeconds: _elapsedSec,
      speedMultiplier: _speedMultiplier,
    );
    _sample = next;
    _currentSpeedMps = next.finished ? 0.0 : (next.effectiveSpeedMps ?? route.speed.mps * _speedMultiplier);
    _isCornerSlowdown = !next.finished && route.realisticPhysics && next.turnAngleDeg > 25.0;
  }

  void _pushDartSample(RouteSample s, double speedMps) {
    final pushAlt = s.altitude ?? altitude;
    if (_perClone && _pkg != null) {
      NativeBridge.setCloneLocation(
        pkg: _pkg!,
        userId: _userId,
        enabled: true,
        lat: s.point.lat,
        lng: s.point.lng,
        bearing: s.bearing,
        speed: speedMps,
        accuracy: accuracy,
        altitude: pushAlt,
        jitterMeters: effectiveJitterMeters,
        isolateSideChannels: isolateSideChannels,
      );
    } else {
      NativeBridge.updateMock(
        s.point.lat,
        s.point.lng,
        bearing: s.bearing,
        speed: speedMps,
        altitude: pushAlt,
        accuracy: accuracy,
        jitterMeters: effectiveJitterMeters,
      );
    }
  }

  void pauseRoute() {
    if (!isPlaying) return;
    if (_nativeRouteActive) {
      _nativeRoutePaused = true;
      _currentSpeedMps = 0;
      _isCornerSlowdown = false;
      NativeBridge.pauseNativeRoute();
      notifyListeners();
      return;
    }
    _advanceByClock();
    _lastTickAt = null;
    _timer?.cancel();
    _timer = null;
    _currentSpeedMps = 0;
    _isCornerSlowdown = false;
    final cur = _sample;
    if (cur != null) {
      _pushDartSample(cur, 0.0);
    }
    notifyListeners();
  }

  void resumeRoute() {
    if (!isPaused) return;
    final route = _route!;
    if (_nativeRouteActive) {
      _nativeRoutePaused = false;
      _currentSpeedMps = _sample?.effectiveSpeedMps ?? (route.speed.mps * _speedMultiplier);
      NativeBridge.resumeNativeRoute();
      notifyListeners();
      return;
    }
    if (_sample?.finished ?? false) {
      _traveledMeters = 0;
      _elapsedSec = 0;
      final reset = RoutePhysics.sampleWithPhysics(
        route,
        0,
        elapsedSeconds: 0,
        speedMultiplier: _speedMultiplier,
      );
      _sample = reset;
      _currentSpeedMps = reset.effectiveSpeedMps ?? (route.speed.mps * _speedMultiplier);
      _isCornerSlowdown = route.realisticPhysics && reset.turnAngleDeg > 25.0;
    } else {
      final cur = _sample;
      _currentSpeedMps = cur?.effectiveSpeedMps ?? (route.speed.mps * _speedMultiplier);
      _isCornerSlowdown = route.realisticPhysics && (cur?.turnAngleDeg ?? 0.0) > 25.0;
    }
    _lastTickAt = _now();
    _startTimer();
    notifyListeners();
  }

  /// P3 运行中动态调节路线倍速（0.25x .. 4.0x），原生前台与 Dart 回退双路径一致生效。
  void setSpeedMultiplier(double multiplier) {
    final route = _route;
    if (route == null || !multiplier.isFinite) return;
    final clamped = multiplier.clamp(0.25, 4.0).toDouble();
    _speedMultiplier = clamped;
    if (_nativeRouteActive) {
      if (!isPaused && !(_sample?.finished ?? false)) {
        _currentSpeedMps = RoutePhysics.effectiveSpeedMps(
          baseSpeedMps: route.speed.mps * clamped,
          turnDeg: _sample?.turnAngleDeg ?? 0.0,
          elapsedSeconds: _elapsedSec,
          realisticPhysics: route.realisticPhysics,
        );
      }
      unawaited(NativeBridge.updateRoutePlayback(speedMultiplier: clamped));
      notifyListeners();
      return;
    }
    final next = RoutePhysics.sampleWithPhysics(
      route,
      _traveledMeters,
      elapsedSeconds: _elapsedSec,
      speedMultiplier: clamped,
    );
    _sample = next;
    if (!isPaused && !next.finished) {
      _currentSpeedMps = next.effectiveSpeedMps ?? (route.speed.mps * clamped);
      _isCornerSlowdown = route.realisticPhysics && next.turnAngleDeg > 25.0;
      _pushDartSample(next, _currentSpeedMps);
    } else {
      _currentSpeedMps = 0.0;
      _isCornerSlowdown = false;
    }
    notifyListeners();
  }

  /// P3 运行中动态切换基础出行模式（步行/骑行/驾车）。
  void setRouteSpeedMode(SpeedMode mode) {
    final route = _route;
    if (route == null || route.speed == mode) return;
    _route = route.copyWith(speed: mode);
    if (_nativeRouteActive) {
      if (!isPaused && !(_sample?.finished ?? false)) {
        _currentSpeedMps = mode.mps * _speedMultiplier;
      }
      unawaited(NativeBridge.updateRoutePlayback(baseSpeedMps: mode.mps));
      notifyListeners();
      return;
    }
    final next = RoutePhysics.sampleWithPhysics(
      _route!,
      _traveledMeters,
      elapsedSeconds: _elapsedSec,
      speedMultiplier: _speedMultiplier,
    );
    _sample = next;
    if (!isPaused && !next.finished) {
      _currentSpeedMps = next.effectiveSpeedMps ?? (mode.mps * _speedMultiplier);
      _pushDartSample(next, _currentSpeedMps);
    }
    notifyListeners();
  }

  /// P3 运行中动态开关循环往复。
  void setRouteLoop(bool loop) {
    final route = _route;
    if (route == null || route.loop == loop) return;
    _route = route.copyWith(loop: loop);
    if (_nativeRouteActive) {
      unawaited(NativeBridge.updateRoutePlayback(loop: loop));
      notifyListeners();
      return;
    }
    final next = RoutePhysics.sampleWithPhysics(
      _route!,
      _traveledMeters,
      elapsedSeconds: _elapsedSec,
      speedMultiplier: _speedMultiplier,
    );
    _sample = next;
    notifyListeners();
  }

  /// P3 运行中开关拟真变速（弯道减速与自然波动）。
  void setRouteRealisticPhysics(bool enabled) {
    final route = _route;
    if (route == null || route.realisticPhysics == enabled) return;
    _route = route.copyWith(realisticPhysics: enabled);
    if (_nativeRouteActive) {
      if (!isPaused && !(_sample?.finished ?? false)) {
        _currentSpeedMps = RoutePhysics.effectiveSpeedMps(
          baseSpeedMps: _route!.speed.mps * _speedMultiplier,
          turnDeg: _sample?.turnAngleDeg ?? 0.0,
          elapsedSeconds: _elapsedSec,
          realisticPhysics: enabled,
        );
        _isCornerSlowdown = enabled && (_sample?.turnAngleDeg ?? 0.0) > 25.0;
      } else {
        _isCornerSlowdown = false;
      }
      unawaited(NativeBridge.updateRoutePlayback(realisticPhysics: enabled));
      notifyListeners();
      return;
    }
    final next = RoutePhysics.sampleWithPhysics(
      _route!,
      _traveledMeters,
      elapsedSeconds: _elapsedSec,
      speedMultiplier: _speedMultiplier,
    );
    _sample = next;
    if (!isPaused && !next.finished) {
      _currentSpeedMps = next.effectiveSpeedMps ?? (_route!.speed.mps * _speedMultiplier);
      _isCornerSlowdown = enabled && next.turnAngleDeg > 25.0;
      _pushDartSample(next, _currentSpeedMps);
    } else {
      _isCornerSlowdown = false;
    }
    notifyListeners();
  }

  /// P3 拖拽进度条跳转到路线任意位置（0..1）。
  void seekRoute(double progress) {
    final route = _route;
    if (route == null || !progress.isFinite) return;
    final p = progress.clamp(0.0, 1.0).toDouble();
    final total = route.lengthMeters;
    _traveledMeters = total > 0 ? total * p : 0.0;
    if (_nativeRouteActive) {
      if (total > 0) {
        final smp = RoutePhysics.sampleWithPhysics(
          route,
          _traveledMeters,
          elapsedSeconds: _elapsedSec,
          speedMultiplier: _speedMultiplier,
        );
        _sample = RouteSample(
          smp.point,
          smp.bearing,
          p,
          !route.loop && p >= 0.999,
          altitude: smp.altitude,
          turnAngleDeg: smp.turnAngleDeg,
          effectiveSpeedMps: smp.effectiveSpeedMps,
        );
      } else if (_sample != null) {
        final cur = _sample!;
        _sample = RouteSample(
          cur.point,
          cur.bearing,
          p,
          !route.loop && p >= 0.999,
          altitude: cur.altitude,
          turnAngleDeg: cur.turnAngleDeg,
          effectiveSpeedMps: cur.effectiveSpeedMps,
        );
      }
      if (!route.loop && p >= 0.999) {
        _nativeRoutePaused = true;
        _currentSpeedMps = 0.0;
        _isCornerSlowdown = false;
      }
      unawaited(NativeBridge.updateRoutePlayback(seekProgress: p));
      notifyListeners();
      return;
    }

    final next = RoutePhysics.sampleWithPhysics(
      route,
      _traveledMeters,
      elapsedSeconds: _elapsedSec,
      speedMultiplier: _speedMultiplier,
    );
    _sample = next;
    final stillPlaying = _timer != null && (!next.finished || route.loop);
    if (next.finished && !route.loop) {
      _timer?.cancel();
      _timer = null;
      _lastTickAt = null;
      _currentSpeedMps = 0.0;
      _isCornerSlowdown = false;
    } else {
      if (_timer != null) _lastTickAt = _now();
      _currentSpeedMps = stillPlaying ? (next.effectiveSpeedMps ?? (route.speed.mps * _speedMultiplier)) : 0.0;
      _isCornerSlowdown = stillPlaying && route.realisticPhysics && next.turnAngleDeg > 25.0;
    }
    _pushDartSample(next, _currentSpeedMps);
    notifyListeners();
  }

  /// P3 将海拔、精度、漂移与侧信道开关热同步给原生服务，不打断或覆盖正在行进中的路线/摇杆坐标。
  Future<bool> syncAdvancedParams({
    required String mode,
    String pkg = '',
    int userId = 0,
  }) =>
      NativeBridge.updateLocationParams(
        mode: mode,
        pkg: pkg,
        userId: userId,
        altitude: altitude,
        accuracy: accuracy,
        jitterMeters: effectiveJitterMeters,
        isolateSideChannels: isolateSideChannels,
      );

  /// P3 记录定位跳变并评估瞬移风险（非阻断建议；同点或极近距移动不报警）。
  TeleportAssessment? recordAndEvaluateJump({
    required GeoPoint from,
    required GeoPoint to,
    String? cloneUid,
  }) {
    final key = (cloneUid == null || cloneUid.trim().isEmpty) ? '__global__' : cloneUid.trim();
    final now = _now();
    final prev = _lastJumpTrack[key];
    final elapsed = prev != null ? now.difference(prev.at) : const Duration(seconds: 1);
    _lastJumpTrack[key] = (point: to, at: now);
    if (RouteMath.distance(from, to) < 50.0) return null;
    final assessment = TeleportAdvisor.evaluate(from, to, elapsed);
    return assessment.level == TeleportRiskLevel.safe ? null : assessment;
  }

  void stopRoute() {
    final wasNative = _nativeRouteActive;
    _timer?.cancel();
    _timer = null;
    _lastTickAt = null;
    _route = null;
    _cloneUid = null;
    _perClone = false;
    _pkg = null;
    _userId = 0;
    _sample = null;
    _traveledMeters = 0;
    _elapsedSec = 0;
    _currentSpeedMps = 0;
    _speedMultiplier = 1.0;
    _isCornerSlowdown = false;
    _nativeRouteActive = false;
    _nativeRoutePaused = false;
    if (wasNative) {
      NativeBridge.stopNativeRoute();
    }
    notifyListeners();
  }

  static SpeedMode _speedModeFromMps(double mps) {
    if (mps < 2.8) return SpeedMode.walk;
    if (mps < 8.0) return SpeedMode.bike;
    return SpeedMode.drive;
  }

  void syncRoutePlaybackState(Map<String, dynamic> raw) {
    final active = raw['running'] == true;
    if (!active) {
      if (_nativeRouteActive) {
        _nativeRouteActive = false;
        _nativeRoutePaused = false;
        _route = null;
        _cloneUid = null;
        _perClone = false;
        _pkg = null;
        _userId = 0;
        _sample = null;
        _currentSpeedMps = 0;
        _speedMultiplier = 1.0;
        _isCornerSlowdown = false;
        notifyListeners();
      }
      return;
    }
    final mode = raw['mode']?.toString() == 'global' ? 'global' : 'clone';
    final perClone = mode == 'clone';
    final pkg = raw['pkg']?.toString() ?? '';
    final uid = (raw['userId'] as num?)?.toInt() ?? 0;
    final cidRaw = raw['cloneUid']?.toString().trim() ?? '';
    final cid = cidRaw.isNotEmpty
        ? cidRaw
        : (perClone && pkg.isNotEmpty ? (uid > 0 ? 'w:$pkg#$uid' : 'w:$pkg') : 'global');
    final rid = raw['routeId']?.toString() ?? '';
    final rName = raw['routeName']?.toString().trim() ?? '';
    final la = raw['lat'];
    final lo = raw['lng'];
    if (la is! num || lo is! num || !la.isFinite || !lo.isFinite || la.abs() > 90 || lo.abs() > 180) {
      return;
    }
    final lat = la.toDouble();
    final lng = lo.toDouble();
    final bearing = (raw['bearing'] is num && (raw['bearing'] as num).isFinite)
        ? (raw['bearing'] as num).toDouble()
        : 0.0;
    final progress = (raw['progress'] is num && (raw['progress'] as num).isFinite)
        ? (raw['progress'] as num).toDouble().clamp(0.0, 1.0)
        : 0.0;
    final finished = raw['finished'] == true;
    final paused = raw['paused'] == true;
    final speedMps = (raw['speedMps'] is num && (raw['speedMps'] as num).isFinite)
        ? (raw['speedMps'] as num).toDouble()
        : 0.0;
    final turnDeg = (raw['turnAngleDeg'] is num && (raw['turnAngleDeg'] as num).isFinite)
        ? (raw['turnAngleDeg'] as num).toDouble()
        : 0.0;
    final altVal = (raw['hasAltitude'] == true && raw['altitude'] is num && (raw['altitude'] as num).isFinite)
        ? (raw['altitude'] as num).toDouble()
        : null;
    final loopFlag = raw['loop'] == true;
    final realistic = raw['realisticPhysics'] != false;
    final baseMps = (raw['baseSpeedMps'] is num && (raw['baseSpeedMps'] as num).isFinite)
        ? (raw['baseSpeedMps'] as num).toDouble()
        : SpeedMode.walk.mps;
    final sm = raw['speedMultiplier'];
    if (sm is num && sm.isFinite) {
      _speedMultiplier = sm.toDouble().clamp(0.25, 4.0);
    }

    if (_route == null || _route!.id != rid) {
      final matched = rid.isEmpty ? null : routes.where((r) => r.id == rid).firstOrNull;
      _route = matched ??
          MockRoute(
            id: rid.isEmpty ? 'native_route' : rid,
            name: rName.isEmpty ? '路线模拟' : rName,
            points: [GeoPoint(lat, lng), GeoPoint(lat, lng)],
            loop: loopFlag,
            speed: _speedModeFromMps(baseMps),
            realisticPhysics: realistic,
          );
    } else {
      _route = _route!.copyWith(
        loop: loopFlag,
        speed: _speedModeFromMps(baseMps),
        realisticPhysics: realistic,
      );
    }

    _timer?.cancel();
    _timer = null;
    _lastTickAt = null;
    _nativeRouteActive = true;
    _nativeRoutePaused = paused;
    _cloneUid = cid;
    _perClone = perClone;
    _pkg = pkg.isEmpty ? null : pkg;
    _userId = uid;
    _currentSpeedMps = (paused || finished) ? 0.0 : speedMps;
    _isCornerSlowdown = !paused && !finished && (raw['cornerSlowdown'] == true);
    _sample = RouteSample(
      GeoPoint(lat, lng),
      bearing,
      progress,
      finished,
      altitude: altVal,
      turnAngleDeg: turnDeg,
      effectiveSpeedMps: speedMps,
    );
    if (!perClone) {
      globalMockActive = true;
      globalMockLat = lat;
      globalMockLng = lng;
    }
    notifyListeners();
  }

  Future<void> refreshRoutePlaybackState() async {
    final st = await NativeBridge.getRoutePlaybackState();
    syncRoutePlaybackState(st);
  }

  void _startTimer() {
    _timer?.cancel();
    _timer = Timer.periodic(const Duration(milliseconds: 500), (_) => _tick());
  }

  void _tick() {
    final route = _route;
    if (route == null || _nativeRouteActive) return;
    _advanceByClock();
    final s = _sample!;
    final speed = s.finished ? 0.0 : _currentSpeedMps;
    _pushDartSample(s, speed);
    if (s.finished && !route.loop) {
      _timer?.cancel();
      _timer = null;
      _lastTickAt = null;
      _currentSpeedMps = 0;
      _isCornerSlowdown = false;
    }
    notifyListeners();
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }
}
