import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:http/http.dart' as http;

import '../models/location_models.dart';
import 'china_coord.dart';

/// 真实道路贴路规划结果。
class RoadSnapResult {
  const RoadSnapResult({
    required this.ok,
    this.points = const [],
    this.distanceMeters = 0,
    this.durationSeconds = 0,
    this.error,
  });

  final bool ok;
  final List<GeoPoint> points;
  final double distanceMeters;
  final double durationSeconds;
  final String? error;
}

/// 基于 OSRM 公共路由接口的真实道路贴路服务（WGS-84）。
///
/// 免 API Key，根据出行方式（步行/骑行/驾车）将手绘途经点贴合到真实道路折线，
/// 并在超密时保留首尾做等步长抽稀。
class RoadRoutingService {
  RoadRoutingService._();

  static const defaultBaseUrl = 'https://router.project-osrm.org';

  static String osrmProfile(SpeedMode mode) => switch (mode) {
        SpeedMode.walk => 'foot',
        SpeedMode.bike => 'bicycle',
        SpeedMode.drive => 'driving',
      };

  /// 按最大点数与最小步长抽稀折线（始终保留首尾点）。
  static List<GeoPoint> simplifyPolyline(
    List<GeoPoint> pts, {
    int maxPoints = 600,
    double minStepMeters = 1.5,
  }) {
    if (pts.length <= 2) return List.of(pts);
    final filtered = <GeoPoint>[pts.first];
    for (var i = 1; i < pts.length - 1; i++) {
      final p = pts[i];
      if (RouteMath.distance(filtered.last, p) >= minStepMeters) {
        filtered.add(p);
      }
    }
    if (pts.last != filtered.last) {
      filtered.add(pts.last);
    }
    if (filtered.length <= maxPoints) return filtered;

    final sampled = <GeoPoint>[filtered.first];
    final step = (filtered.length - 1) / (maxPoints - 1);
    for (var k = 1; k < maxPoints - 1; k++) {
      final idx = (k * step).round().clamp(1, filtered.length - 2);
      final p = filtered[idx];
      if (p != sampled.last) sampled.add(p);
    }
    if (filtered.last != sampled.last) sampled.add(filtered.last);
    return sampled;
  }

  static List<GeoPoint> _downsampleWaypoints(List<GeoPoint> pts, {int maxWaypoints = 25}) {
    if (pts.length <= maxWaypoints) return List.of(pts);
    final out = <GeoPoint>[pts.first];
    final step = (pts.length - 1) / (maxWaypoints - 1);
    for (var i = 1; i < maxWaypoints - 1; i++) {
      out.add(pts[(i * step).round().clamp(1, pts.length - 2)]);
    }
    out.add(pts.last);
    return out;
  }

  /// 调用高德驾车/步行/骑行规划（中国境内且已配置高德 Web服务 Key 时优先），失败或未配置时降级 OSRM。
  static Future<RoadSnapResult> snapToRoad(
    List<GeoPoint> waypoints, {
    required SpeedMode mode,
    bool loop = false,
    http.Client? client,
    String baseUrl = defaultBaseUrl,
    String amapWebKey = '',
  }) async {
    final valid = [
      for (final p in waypoints)
        if (p.lat.isFinite && p.lng.isFinite && p.lat.abs() <= 90 && p.lng.abs() <= 180) p,
    ];
    if (valid.length < 2) {
      return const RoadSnapResult(ok: false, error: '至少需要 2 个有效途经点才能贴路');
    }

    final reqPts = _downsampleWaypoints(valid, maxWaypoints: loop ? 24 : 25);
    if (loop && RouteMath.distance(reqPts.first, reqPts.last) > 15.0) {
      reqPts.add(reqPts.first);
    }

    final ownClient = client == null;
    final c = client ?? http.Client();
    try {
      final key = amapWebKey.trim();
      if (key.isNotEmpty && isInChina(reqPts.first.lat, reqPts.first.lng)) {
        final amapRes = await _snapViaAmap(reqPts, mode: mode, loop: loop, key: key, client: c);
        if (amapRes != null) return amapRes;
      }

      final profile = osrmProfile(mode);
      final coords = reqPts.map((p) => '${p.lng.toStringAsFixed(6)},${p.lat.toStringAsFixed(6)}').join(';');
      final cleanBase = baseUrl.endsWith('/') ? baseUrl.substring(0, baseUrl.length - 1) : baseUrl;
      final uri = Uri.parse('$cleanBase/route/v1/$profile/$coords?overview=full&geometries=geojson&steps=false');

      final resp = await c
          .get(uri, headers: const {'User-Agent': 'AlterEgo/1.3'})
          .timeout(const Duration(seconds: 12));
      if (resp.statusCode != 200) {
        return RoadSnapResult(ok: false, error: '道路服务返回异常状态（HTTP ${resp.statusCode}）');
      }
      final bodyText = utf8.decode(resp.bodyBytes);
      final decoded = jsonDecode(bodyText);
      if (decoded is! Map) {
        return const RoadSnapResult(ok: false, error: '道路规划响应格式无效');
      }
      if (decoded['code'] != 'Ok') {
        return const RoadSnapResult(ok: false, error: '未找到可通行的道路路线');
      }
      final routes = decoded['routes'];
      if (routes is! List || routes.isEmpty || routes.first is! Map) {
        return const RoadSnapResult(ok: false, error: '未返回有效道路轨迹');
      }
      final r0 = routes.first as Map;
      final geom = r0['geometry'];
      final rawCoords = geom is Map ? geom['coordinates'] : null;
      if (rawCoords is! List) {
        return const RoadSnapResult(ok: false, error: '道路几何坐标缺失');
      }

      final snapped = <GeoPoint>[];
      for (final item in rawCoords) {
        if (item is List && item.length >= 2 && item[0] is num && item[1] is num) {
          final lng = (item[0] as num).toDouble();
          final lat = (item[1] as num).toDouble();
          if (lat.isFinite && lng.isFinite && lat.abs() <= 90 && lng.abs() <= 180) {
            snapped.add(GeoPoint(lat, lng));
          }
        }
      }
      final cleaned = simplifyPolyline(snapped, maxPoints: 600, minStepMeters: 1.5);
      if (loop && cleaned.length > 2 && RouteMath.distance(cleaned.first, cleaned.last) < 5.0) {
        cleaned.removeLast();
      }
      if (cleaned.length < 2) {
        return const RoadSnapResult(ok: false, error: '道路轨迹有效坐标点不足');
      }
      final dist = (r0['distance'] is num)
          ? (r0['distance'] as num).toDouble()
          : RouteMath.totalLength(cleaned, loop: loop);
      final dur = (r0['duration'] is num) ? (r0['duration'] as num).toDouble() : 0.0;
      return RoadSnapResult(
        ok: true,
        points: cleaned,
        distanceMeters: max(0.0, dist),
        durationSeconds: max(0.0, dur),
      );
    } on TimeoutException {
      return const RoadSnapResult(ok: false, error: '道路规划服务超时，请稍后重试');
    } catch (_) {
      return const RoadSnapResult(ok: false, error: '道路规划请求失败，请检查网络连接');
    } finally {
      if (ownClient) c.close();
    }
  }

  static Future<RoadSnapResult?> _snapViaAmap(
    List<GeoPoint> wgsPts, {
    required SpeedMode mode,
    required bool loop,
    required String key,
    required http.Client client,
  }) async {
    try {
      String gcjStr(GeoPoint wgs) {
        final g = wgs84ToGcj02(wgs.lat, wgs.lng);
        return '${g.lng.toStringAsFixed(6)},${g.lat.toStringAsFixed(6)}';
      }

      final pathSeg = switch (mode) {
        SpeedMode.walk => 'walking',
        SpeedMode.bike => 'bicycling',
        SpeedMode.drive => 'driving',
      };

      Future<(List<GeoPoint>, double, double)?> fetchLeg(List<GeoPoint> legPts) async {
        final params = <String, String>{
          'key': key,
          'origin': gcjStr(legPts.first),
          'destination': gcjStr(legPts.last),
          'show_fields': 'polyline,cost',
        };
        if (pathSeg == 'driving' && legPts.length > 2) {
          params['waypoints'] = legPts.sublist(1, legPts.length - 1).map(gcjStr).join(';');
        }
        final uri = Uri.https('restapi.amap.com', '/v5/direction/$pathSeg', params);
        final resp = await client.get(uri).timeout(const Duration(seconds: 8));
        if (resp.statusCode != 200) return null;
        final decoded = jsonDecode(utf8.decode(resp.bodyBytes));
        if (decoded is! Map || decoded['status']?.toString() != '1') return null;
        final route = decoded['route'];
        if (route is! Map) return null;
        final paths = route['paths'];
        if (paths is! List || paths.isEmpty || paths.first is! Map) return null;
        final p0 = paths.first as Map;
        final steps = p0['steps'];
        if (steps is! List) return null;
        final pts = <GeoPoint>[];
        for (final st in steps) {
          if (st is! Map) continue;
          final poly = st['polyline']?.toString() ?? '';
          for (final pair in poly.split(';')) {
            final xy = pair.split(',');
            if (xy.length != 2) continue;
            final gLng = double.tryParse(xy[0].trim());
            final gLat = double.tryParse(xy[1].trim());
            if (gLat == null || gLng == null || !gLat.isFinite || !gLng.isFinite) continue;
            final wgs = gcj02ToWgs84(gLat, gLng);
            if (pts.isEmpty || RouteMath.distance(pts.last, wgs) >= 0.3) {
              pts.add(wgs);
            }
          }
        }
        if (pts.length < 2) return null;
        final d = double.tryParse(p0['distance']?.toString() ?? '') ?? RouteMath.totalLength(pts);
        final cost = p0['cost'];
        final dur = (cost is Map ? double.tryParse(cost['duration']?.toString() ?? '') : null) ?? 0.0;
        return (pts, d, dur);
      }

      final allPts = <GeoPoint>[];
      var totalDist = 0.0;
      var totalDur = 0.0;
      if (pathSeg == 'driving' && wgsPts.length <= 18) {
        final r = await fetchLeg(wgsPts);
        if (r == null) return null;
        allPts.addAll(r.$1);
        totalDist = r.$2;
        totalDur = r.$3;
      } else {
        if (wgsPts.length > 6) return null;
        for (var i = 0; i < wgsPts.length - 1; i++) {
          final r = await fetchLeg([wgsPts[i], wgsPts[i + 1]]);
          if (r == null) return null;
          for (final p in r.$1) {
            if (allPts.isEmpty || RouteMath.distance(allPts.last, p) >= 0.3) {
              allPts.add(p);
            }
          }
          totalDist += r.$2;
          totalDur += r.$3;
        }
      }

      final cleaned = simplifyPolyline(allPts, maxPoints: 600, minStepMeters: 1.5);
      if (loop && cleaned.length > 2 && RouteMath.distance(cleaned.first, cleaned.last) < 5.0) {
        cleaned.removeLast();
      }
      if (cleaned.length < 2) return null;
      return RoadSnapResult(
        ok: true,
        points: cleaned,
        distanceMeters: max(0.0, totalDist > 0 ? totalDist : RouteMath.totalLength(cleaned, loop: loop)),
        durationSeconds: max(0.0, totalDur),
      );
    } catch (_) {
      return null;
    }
  }
}
