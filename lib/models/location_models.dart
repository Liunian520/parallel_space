import 'dart:math';

/// 收藏的定位点。
class FavoriteLocation {
  FavoriteLocation({required this.id, required this.name, required this.lat, required this.lng});
  final String id;
  String name;
  final double lat;
  final double lng;

  Map<String, dynamic> toJson() => {'id': id, 'name': name, 'lat': lat, 'lng': lng};

  static FavoriteLocation? fromJson(Object? o) {
    if (o is! Map) return null;
    final lat = o['lat'], lng = o['lng'], name = o['name'];
    if (lat is! num || lng is! num || name is! String || name.trim().isEmpty) return null;
    if (lat.abs() > 90 || lng.abs() > 180) return null;
    final id = o['id'] is String ? o['id'] as String : 'f${name.hashCode.abs()}_${lat}_$lng';
    return FavoriteLocation(id: id, name: name.trim(), lat: lat.toDouble(), lng: lng.toDouble());
  }
}

/// 速度模式。
enum SpeedMode { walk, bike, drive }

extension SpeedModeX on SpeedMode {
  String get label => const {SpeedMode.walk: '步行', SpeedMode.bike: '骑行', SpeedMode.drive: '驾车'}[this]!;

  /// 米/秒
  double get mps => const {SpeedMode.walk: 1.4, SpeedMode.bike: 4.5, SpeedMode.drive: 13.9}[this]!;

  static SpeedMode parse(Object? s) => SpeedMode.values.where((e) => e.name == s).firstOrNull ?? SpeedMode.walk;
}

/// 一条路线（≥2 个点），[loop] = 循环，否则单程。
class MockRoute {
  MockRoute({
    required this.id,
    required this.name,
    required this.points,
    this.altitudes,
    this.loop = false,
    this.speed = SpeedMode.walk,
    this.realisticPhysics = true,
    this.roadSnapped = false,
  });

  final String id;
  String name;
  final List<GeoPoint> points;
  final List<double>? altitudes;
  bool loop;
  SpeedMode speed;
  bool realisticPhysics;
  bool roadSnapped;

  bool get hasAltitudes => altitudes != null && altitudes!.length == points.length;

  double get lengthMeters => RouteMath.totalLength(points, loop: loop);

  MockRoute copyWith({
    String? id,
    String? name,
    List<GeoPoint>? points,
    List<double>? altitudes,
    bool clearAltitudes = false,
    bool? loop,
    SpeedMode? speed,
    bool? realisticPhysics,
    bool? roadSnapped,
  }) =>
      MockRoute(
        id: id ?? this.id,
        name: name ?? this.name,
        points: points ?? this.points,
        altitudes: clearAltitudes ? null : (altitudes ?? this.altitudes),
        loop: loop ?? this.loop,
        speed: speed ?? this.speed,
        realisticPhysics: realisticPhysics ?? this.realisticPhysics,
        roadSnapped: roadSnapped ?? this.roadSnapped,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'points': [for (final p in points) [p.lat, p.lng]],
        if (hasAltitudes) 'altitudes': altitudes,
        'loop': loop,
        'speed': speed.name,
        'realisticPhysics': realisticPhysics,
        'roadSnapped': roadSnapped,
      };

  static MockRoute? fromJson(Object? o) {
    if (o is! Map || o['name'] is! String || o['points'] is! List) return null;
    final rawPts = o['points'] as List;
    final pts = <GeoPoint>[];
    final validIndices = <int>[];
    for (var i = 0; i < rawPts.length; i++) {
      final p = rawPts[i];
      if (p is List && p.length >= 2 && p[0] is num && p[1] is num) {
        final la = (p[0] as num).toDouble(), lo = (p[1] as num).toDouble();
        if (la.isFinite && lo.isFinite && la.abs() <= 90 && lo.abs() <= 180) {
          pts.add(GeoPoint(la, lo));
          validIndices.add(i);
        }
      }
    }
    if (pts.length < 2) return null;

    List<double>? parsedAlts;
    final rawAlts = o['altitudes'];
    if (rawAlts is List && rawAlts.length == rawPts.length) {
      final filtered = <double>[];
      var allValid = true;
      for (final idx in validIndices) {
        final v = rawAlts[idx];
        if (v is num && v.toDouble().isFinite) {
          filtered.add(v.toDouble());
        } else {
          allValid = false;
          break;
        }
      }
      if (allValid && filtered.length == pts.length) {
        parsedAlts = List<double>.unmodifiable(filtered);
      }
    }

    return MockRoute(
      id: o['id'] is String ? o['id'] as String : 'r${(o['name'] as String).hashCode.abs()}',
      name: o['name'] as String,
      points: pts,
      altitudes: parsedAlts,
      loop: o['loop'] == true,
      speed: SpeedModeX.parse(o['speed']),
      realisticPhysics: o['realisticPhysics'] != false,
      roadSnapped: o['roadSnapped'] == true,
    );
  }
}

class GeoPoint {
  const GeoPoint(this.lat, this.lng);
  final double lat;
  final double lng;
  @override
  bool operator ==(Object other) => other is GeoPoint && other.lat == lat && other.lng == lng;
  @override
  int get hashCode => Object.hash(lat, lng);
  @override
  String toString() => 'GeoPoint($lat, $lng)';
}

/// 路线某一时刻的状态。
class RouteSample {
  const RouteSample(
    this.point,
    this.bearing,
    this.progress,
    this.finished, {
    this.altitude,
    this.turnAngleDeg = 0.0,
    this.effectiveSpeedMps,
  });
  final GeoPoint point;
  final double bearing; // 0..360
  final double progress; // 0..1（循环时为当前圈进度）
  final bool finished;
  final double? altitude;
  final double turnAngleDeg; // 0..180
  final double? effectiveSpeedMps;
}

/// 与 Kotlin MockLocationService 中的实现保持一致（用于预览与单元测试）。
class RouteMath {
  static const earthR = 6371000.0;

  static double distance(GeoPoint a, GeoPoint b) {
    final p1 = a.lat * pi / 180, p2 = b.lat * pi / 180;
    final dp = p2 - p1, dl = (b.lng - a.lng) * pi / 180;
    final h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2);
    return 2 * earthR * atan2(sqrt(h), sqrt(max(0.0, 1 - h)));
  }

  static double bearing(GeoPoint a, GeoPoint b) {
    final p1 = a.lat * pi / 180, p2 = b.lat * pi / 180, dl = (b.lng - a.lng) * pi / 180;
    final y = sin(dl) * cos(p2);
    final x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl);
    return (atan2(y, x) * 180 / pi + 360) % 360;
  }

  static List<GeoPoint> _path(List<GeoPoint> pts, bool loop) =>
      loop && pts.length > 2 && pts.first != pts.last ? [...pts, pts.first] : pts;

  static double totalLength(List<GeoPoint> pts, {bool loop = false}) {
    final p = _path(pts, loop);
    var t = 0.0;
    for (var i = 1; i < p.length; i++) {
      t += distance(p[i - 1], p[i]);
    }
    return t;
  }

  /// 走过 [traveled] 米后的位置。线性插值经纬度（短段误差可忽略），并处理经度跨 ±180。
  static RouteSample sample(List<GeoPoint> pts, double traveled, {bool loop = false}) {
    if (pts.isEmpty) return const RouteSample(GeoPoint(0, 0), 0, 1, true);
    if (pts.length == 1) return RouteSample(pts.first, 0, 1, true);
    final p = _path(pts, loop);
    final total = totalLength(pts, loop: loop);
    if (total <= 0) return RouteSample(p.first, 0, 1, !loop);
    var d = max(0.0, traveled);
    var finished = false;
    if (loop) {
      d = d % total;
    } else if (d >= total) {
      d = total;
      finished = true;
    }
    final normD = d;
    for (var i = 1; i < p.length; i++) {
      final seg = distance(p[i - 1], p[i]);
      if (d <= seg || i == p.length - 1) {
        final f = seg <= 0 ? 1.0 : (d / seg).clamp(0.0, 1.0);
        final a = p[i - 1], b = p[i];
        var dLng = b.lng - a.lng;
        if (dLng > 180) dLng -= 360;
        if (dLng < -180) dLng += 360;
        var lng = a.lng + dLng * f;
        if (lng > 180) lng -= 360;
        if (lng < -180) lng += 360;
        final prog = finished ? 1.0 : (normD / total).clamp(0.0, 1.0);
        return RouteSample(GeoPoint(a.lat + (b.lat - a.lat) * f, lng), bearing(a, b), prog, finished);
      }
      d -= seg;
    }
    return RouteSample(p.last, 0, 1, true);
  }
}

/// P1 拟真运动物理引擎：弯道减速、低频自然速度波动、海拔沿程插值。
class RoutePhysics {
  RoutePhysics._();

  /// 计算两个航向角的最小夹角（0..180°）。
  static double angleDeltaDeg(double a, double b) {
    var d = (b - a) % 360.0;
    if (d < 0) d += 360.0;
    if (d > 180.0) d = 360.0 - d;
    return d.abs();
  }

  /// 检测当前里程 [traveled] 前方的转向角度（综合半程与全程前瞻，防止急弯漏检）。
  static double turnAngleAt(
    List<GeoPoint> pts,
    double traveled, {
    bool loop = false,
    double lookAheadMeters = 35.0,
  }) {
    if (pts.length < 2) return 0.0;
    if (pts.length == 2 && !loop) return 0.0;
    final total = RouteMath.totalLength(pts, loop: loop);
    if (total <= 1.0) return 0.0;
    final now = RouteMath.sample(pts, traveled, loop: loop);
    if (!loop && now.finished) return 0.0;

    final mid = RouteMath.sample(pts, traveled + lookAheadMeters * 0.5, loop: loop);
    final far = RouteMath.sample(pts, traveled + lookAheadMeters, loop: loop);
    return max(
      angleDeltaDeg(now.bearing, mid.bearing),
      angleDeltaDeg(now.bearing, far.bearing),
    );
  }

  /// 按转弯角度计算弯道减速系数（<=20° 不减速，20°..90° 平滑降至 0.55，急弯最低 0.42）。
  static double turnSlowdownFactor(double turnDeg) {
    final t = turnDeg.abs().clamp(0.0, 180.0);
    if (t <= 20.0) return 1.0;
    if (t <= 90.0) return 1.0 - ((t - 20.0) / 70.0) * 0.45;
    return (0.55 - ((t - 90.0) / 90.0) * 0.13).clamp(0.42, 0.55);
  }

  /// 平滑低频自然速度波动系数（0.88..1.12），模拟真实步行/骑行/驾驶节奏。
  static double naturalSpeedFactor(double elapsedSeconds) {
    final v = 1.0 + 0.07 * sin(elapsedSeconds * 0.23) + 0.04 * sin(elapsedSeconds * 0.61 + 1.1);
    return v.clamp(0.88, 1.12);
  }

  /// 计算当前综合拟真速度（米/秒）。
  static double effectiveSpeedMps({
    required double baseSpeedMps,
    required double turnDeg,
    required double elapsedSeconds,
    required bool realisticPhysics,
  }) {
    if (baseSpeedMps <= 0) return 0.0;
    if (!realisticPhysics) return baseSpeedMps;
    final raw = baseSpeedMps * turnSlowdownFactor(turnDeg) * naturalSpeedFactor(elapsedSeconds);
    return raw.clamp(min(baseSpeedMps, 0.3), baseSpeedMps * 1.15);
  }

  /// 按里程沿折线线性插值海拔（米）；无有效海拔序列时返回 null。
  static double? altitudeAt(
    List<GeoPoint> pts,
    List<double>? altitudes,
    double traveled, {
    bool loop = false,
  }) {
    if (pts.isEmpty || altitudes == null || altitudes.length != pts.length) return null;
    if (pts.length == 1) return altitudes.first.isFinite ? altitudes.first : null;
    final p = RouteMath._path(pts, loop);
    final alts = p.length > pts.length ? [...altitudes, altitudes.first] : altitudes;
    final total = RouteMath.totalLength(pts, loop: loop);
    if (total <= 0) return alts.first.isFinite ? alts.first : null;
    var d = max(0.0, traveled);
    if (loop) {
      d = d % total;
    } else if (d >= total) {
      d = total;
    }
    for (var i = 1; i < p.length; i++) {
      final seg = RouteMath.distance(p[i - 1], p[i]);
      if (d <= seg || i == p.length - 1) {
        final f = seg <= 0 ? 1.0 : (d / seg).clamp(0.0, 1.0);
        final a = alts[i - 1], b = alts[i];
        if (!a.isFinite || !b.isFinite) return null;
        return a + (b - a) * f;
      }
      d -= seg;
    }
    return alts.last.isFinite ? alts.last : null;
  }

  /// 综合采样：位置、航向、进度、海拔、弯道夹角与当前拟真速度。
  static RouteSample sampleWithPhysics(
    MockRoute route,
    double traveled, {
    double elapsedSeconds = 0.0,
    double speedMultiplier = 1.0,
  }) {
    final safeMult = speedMultiplier.isFinite ? speedMultiplier.clamp(0.25, 4.0) : 1.0;
    final base = RouteMath.sample(route.points, traveled, loop: route.loop);
    final turnDeg = base.finished ? 0.0 : turnAngleAt(route.points, traveled, loop: route.loop);
    final eff = base.finished
        ? 0.0
        : effectiveSpeedMps(
            baseSpeedMps: route.speed.mps * safeMult,
            turnDeg: turnDeg,
            elapsedSeconds: elapsedSeconds,
            realisticPhysics: route.realisticPhysics,
          );
    final alt = altitudeAt(route.points, route.altitudes, traveled, loop: route.loop);
    return RouteSample(
      base.point,
      base.bearing,
      base.progress,
      base.finished,
      altitude: alt,
      turnAngleDeg: turnDeg,
      effectiveSpeedMps: eff,
    );
  }
}

/// 瞬移风险等级。
enum TeleportRiskLevel { safe, caution, high }

/// 瞬移风险评估结果（非阻断建议，供定位页提示与一键转路线过渡）。
class TeleportAssessment {
  const TeleportAssessment({
    required this.distanceMeters,
    required this.distanceKm,
    required this.impliedSpeedKmh,
    required this.recommendedCooldownMinutes,
    required this.level,
    required this.title,
    required this.detail,
  });

  final double distanceMeters;
  final double distanceKm;
  final double impliedSpeedKmh;
  final int recommendedCooldownMinutes;
  final TeleportRiskLevel level;
  final String title;
  final String detail;
}

/// P3 防瞬移智能顾问：结合两次定位的球面距离与时间间隔评估跳跃风险，并可一键生成平滑过渡路线。
class TeleportAdvisor {
  TeleportAdvisor._();

  static TeleportAssessment evaluate(GeoPoint from, GeoPoint to, Duration elapsed) {
    final meters = RouteMath.distance(from, to);
    final km = meters / 1000.0;
    final safeSeconds = max(elapsed.inMilliseconds / 1000.0, 1.0);
    final impliedSpeedKmh = (meters / safeSeconds) * 3.6;

    if (km < 2.0) {
      return TeleportAssessment(
        distanceMeters: meters,
        distanceKm: km,
        impliedSpeedKmh: impliedSpeedKmh,
        recommendedCooldownMinutes: 0,
        level: TeleportRiskLevel.safe,
        title: '短距平滑切换',
        detail: '位移 ${meters.toStringAsFixed(0)} m，符合正常步行或同城移动范围。',
      );
    }

    if (km >= 50.0 && impliedSpeedKmh > 300.0) {
      final mins = (km / 800.0 * 60.0).ceil().clamp(15, 120);
      return TeleportAssessment(
        distanceMeters: meters,
        distanceKm: km,
        impliedSpeedKmh: impliedSpeedKmh,
        recommendedCooldownMinutes: mins,
        level: TeleportRiskLevel.high,
        title: '高风险远距瞬移（${km.toStringAsFixed(1)} km）',
        detail: '推算速度超 ${impliedSpeedKmh.toStringAsFixed(0)} km/h，建议冷却 $mins 分钟或改走平滑过渡路线。',
      );
    }

    if (km >= 10.0 && impliedSpeedKmh > 140.0) {
      final mins = (km / 120.0 * 60.0).ceil().clamp(3, 60);
      return TeleportAssessment(
        distanceMeters: meters,
        distanceKm: km,
        impliedSpeedKmh: impliedSpeedKmh,
        recommendedCooldownMinutes: mins,
        level: TeleportRiskLevel.caution,
        title: '跨区快速移动（${km.toStringAsFixed(1)} km）',
        detail: '推算速度约 ${impliedSpeedKmh.toStringAsFixed(0)} km/h，建议冷却 $mins 分钟或改走路线模拟。',
      );
    }

    return TeleportAssessment(
      distanceMeters: meters,
      distanceKm: km,
      impliedSpeedKmh: impliedSpeedKmh,
      recommendedCooldownMinutes: 0,
      level: TeleportRiskLevel.safe,
      title: '合理位移节奏',
      detail: '位移 ${km.toStringAsFixed(1)} km，时间间隔与速度处于合理范围。',
    );
  }

  static MockRoute buildTransitRoute(GeoPoint from, GeoPoint to, {String? name}) {
    final cleanName = name?.trim().isNotEmpty == true ? name!.trim() : '平滑过渡路线';
    return MockRoute(
      id: 'transit:${DateTime.now().microsecondsSinceEpoch.toRadixString(36)}',
      name: cleanName,
      points: [from, to],
      loop: false,
      speed: SpeedMode.drive,
      realisticPhysics: true,
    );
  }
}
