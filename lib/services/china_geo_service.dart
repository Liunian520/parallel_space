import 'dart:async';
import 'dart:collection';
import 'dart:convert';
import 'dart:io';

import 'package:http/http.dart' as http;

import '../models/location_models.dart';
import 'china_coord.dart';
import 'native_bridge.dart';

/// 地理检索候选点（标准 WGS-84 坐标）。
class GeoSearchHit {
  const GeoSearchHit({
    required this.name,
    required this.detail,
    required this.point,
    this.source = 'system',
  });

  final String name;
  final String detail;
  final GeoPoint point;
  final String source;
}

/// 三级兜底中文地理检索与反地理编码服务（解决无 GMS / 国内 Android 机内置 Geocoder 不可用痛点）：
/// 1) 优先调用系统原生 `Geocoder`
/// 2) 失败或无结果且配置了高德 Web服务 Key 时直连高德 v3 POI / Regeo（自动 GCJ-02 ⇄ WGS-84 纠偏）
/// 3) 最后无感降级到 OpenStreetMap Nominatim 免费开源地理编码
class ChinaGeoService {
  ChinaGeoService._();

  static const int _maxReverseCache = 64;
  static final LinkedHashMap<String, String> _reverseCache = LinkedHashMap();

  static bool get _isFlutterTest {
    try {
      return Platform.environment.containsKey('FLUTTER_TEST');
    } catch (_) {
      return false;
    }
  }

  static bool _allowNetwork(http.Client? client) => client != null || !_isFlutterTest;

  /// 清空反地理编码内存缓存（便于测试或设置切换后强制重查）。
  static void clearCache() => _reverseCache.clear();

  static Future<List<GeoSearchHit>> search(
    String query, {
    String amapWebKey = '',
    http.Client? client,
    bool skipNative = false,
  }) async {
    final q = query.trim();
    if (q.isEmpty) return const [];

    if (!skipNative) {
      final sysRaw = await NativeBridge.geocodeSearch(q);
      final sysHits = <GeoSearchHit>[];
      for (final m in sysRaw) {
        final lat = (m['lat'] as num?)?.toDouble();
        final lng = (m['lng'] as num?)?.toDouble();
        if (lat == null || lng == null || !lat.isFinite || !lng.isFinite || lat.abs() > 90 || lng.abs() > 180) {
          continue;
        }
        final name = m['name']?.toString().trim() ?? '';
        final detail = m['detail']?.toString().trim() ?? '';
        sysHits.add(
          GeoSearchHit(
            name: name.isEmpty ? q : name,
            detail: detail,
            point: GeoPoint(lat, lng),
            source: 'system',
          ),
        );
      }
      if (sysHits.isNotEmpty) return sysHits;
    }

    if (!_allowNetwork(client)) return const [];

    final ownClient = client == null;
    final c = client ?? http.Client();
    try {
      final key = amapWebKey.trim();
      if (key.isNotEmpty) {
        final amapHits = await _searchAmap(q, key, c);
        if (amapHits.isNotEmpty) return amapHits;
      }
      return await _searchNominatim(q, c);
    } finally {
      if (ownClient) c.close();
    }
  }

  static Future<String?> reverse(
    double lat,
    double lng, {
    String amapWebKey = '',
    http.Client? client,
    bool skipNative = false,
  }) async {
    if (!lat.isFinite || !lng.isFinite || lat.abs() > 90 || lng.abs() > 180) {
      return null;
    }
    final key = amapWebKey.trim();
    final cacheKey = '${lat.toStringAsFixed(4)},${lng.toStringAsFixed(4)},${key.isNotEmpty ? 'A' : 'O'}';
    final useCache = client == null && !_isFlutterTest;
    if (useCache) {
      final cached = _reverseCache.remove(cacheKey);
      if (cached != null) {
        _reverseCache[cacheKey] = cached;
        return cached;
      }
    }

    if (!skipNative) {
      final sysLabel = await NativeBridge.reverseGeocode(lat, lng);
      if (sysLabel != null && sysLabel.trim().isNotEmpty) {
        final clean = sysLabel.trim();
        if (useCache) _rememberReverse(cacheKey, clean);
        return clean;
      }
    }

    if (!_allowNetwork(client)) return null;

    final ownClient = client == null;
    final c = client ?? http.Client();
    try {
      String? label;
      if (key.isNotEmpty && isInChina(lat, lng)) {
        label = await _reverseAmap(lat, lng, key, c);
      }
      label ??= await _reverseNominatim(lat, lng, c);
      if (label != null && label.trim().isNotEmpty) {
        final clean = label.trim();
        if (useCache) _rememberReverse(cacheKey, clean);
        return clean;
      }
      return null;
    } finally {
      if (ownClient) c.close();
    }
  }

  static void _rememberReverse(String key, String value) {
    if (_reverseCache.length >= _maxReverseCache) {
      _reverseCache.remove(_reverseCache.keys.first);
    }
    _reverseCache[key] = value;
  }

  static Future<List<GeoSearchHit>> _searchAmap(String query, String key, http.Client client) async {
    try {
      final uri = Uri.https('restapi.amap.com', '/v3/place/text', {
        'key': key,
        'keywords': query,
        'offset': '8',
        'page': '1',
        'extensions': 'base',
        'output': 'json',
      });
      final resp = await client.get(uri).timeout(const Duration(seconds: 6));
      if (resp.statusCode != 200) return const [];
      final decoded = jsonDecode(utf8.decode(resp.bodyBytes));
      if (decoded is! Map || decoded['status']?.toString() != '1') return const [];
      final pois = decoded['pois'];
      if (pois is! List) return const [];

      final out = <GeoSearchHit>[];
      for (final raw in pois) {
        if (raw is! Map) continue;
        final loc = raw['location']?.toString() ?? '';
        final parts = loc.split(',');
        if (parts.length != 2) continue;
        final gcjLng = double.tryParse(parts[0].trim());
        final gcjLat = double.tryParse(parts[1].trim());
        if (gcjLat == null || gcjLng == null || !gcjLat.isFinite || !gcjLng.isFinite) continue;
        final wgs = gcj02ToWgs84(gcjLat, gcjLng);
        final name = raw['name']?.toString().trim() ?? '';
        if (name.isEmpty) continue;
        final city = raw['cityname']?.toString().trim() ?? '';
        final ad = raw['adname']?.toString().trim() ?? '';
        final addr = raw['address'] is String ? (raw['address'] as String).trim() : '';
        final detail = [city, ad, addr].where((e) => e.isNotEmpty && e != '[]').join(' ');
        out.add(GeoSearchHit(name: name, detail: detail, point: wgs, source: 'amap'));
      }
      return out;
    } catch (_) {
      return const [];
    }
  }

  static Future<List<GeoSearchHit>> _searchNominatim(String query, http.Client client) async {
    try {
      final uri = Uri.https('nominatim.openstreetmap.org', '/search', {
        'format': 'jsonv2',
        'limit': '8',
        'accept-language': 'zh-CN',
        'q': query,
      });
      final resp = await client
          .get(uri, headers: const {'User-Agent': 'AlterEgo/1.3'})
          .timeout(const Duration(seconds: 7));
      if (resp.statusCode != 200) return const [];
      final decoded = jsonDecode(utf8.decode(resp.bodyBytes));
      if (decoded is! List) return const [];

      final out = <GeoSearchHit>[];
      for (final raw in decoded) {
        if (raw is! Map) continue;
        final lat = double.tryParse(raw['lat']?.toString() ?? '');
        final lng = double.tryParse(raw['lon']?.toString() ?? '');
        if (lat == null || lng == null || !lat.isFinite || !lng.isFinite || lat.abs() > 90 || lng.abs() > 180) {
          continue;
        }
        final disp = raw['display_name']?.toString().trim() ?? '';
        final shortName = raw['name']?.toString().trim() ?? '';
        final title = shortName.isNotEmpty
            ? shortName
            : (disp.split(',').first.trim().isNotEmpty ? disp.split(',').first.trim() : query);
        out.add(
          GeoSearchHit(
            name: title,
            detail: disp,
            point: GeoPoint(lat, lng),
            source: 'osm',
          ),
        );
      }
      return out;
    } catch (_) {
      return const [];
    }
  }

  static Future<String?> _reverseAmap(double lat, double lng, String key, http.Client client) async {
    try {
      final gcj = wgs84ToGcj02(lat, lng);
      final uri = Uri.https('restapi.amap.com', '/v3/geocode/regeo', {
        'key': key,
        'location': '${gcj.lng.toStringAsFixed(6)},${gcj.lat.toStringAsFixed(6)}',
        'radius': '200',
        'extensions': 'base',
        'output': 'json',
      });
      final resp = await client.get(uri).timeout(const Duration(seconds: 6));
      if (resp.statusCode != 200) return null;
      final decoded = jsonDecode(utf8.decode(resp.bodyBytes));
      if (decoded is! Map || decoded['status']?.toString() != '1') return null;
      final regeo = decoded['regeocode'];
      if (regeo is! Map) return null;
      final formatted = regeo['formatted_address']?.toString().trim() ?? '';
      if (formatted.isNotEmpty && formatted != '[]') return formatted;
      final comp = regeo['addressComponent'];
      if (comp is Map) {
        final parts = [
          comp['province']?.toString().trim() ?? '',
          comp['city'] is String ? (comp['city'] as String).trim() : '',
          comp['district']?.toString().trim() ?? '',
          comp['township']?.toString().trim() ?? '',
        ].where((e) => e.isNotEmpty && e != '[]').toList();
        if (parts.isNotEmpty) return parts.join('');
      }
      return null;
    } catch (_) {
      return null;
    }
  }

  static Future<String?> _reverseNominatim(double lat, double lng, http.Client client) async {
    try {
      final uri = Uri.https('nominatim.openstreetmap.org', '/reverse', {
        'format': 'jsonv2',
        'zoom': '16',
        'accept-language': 'zh-CN',
        'lat': lat.toStringAsFixed(6),
        'lon': lng.toStringAsFixed(6),
      });
      final resp = await client
          .get(uri, headers: const {'User-Agent': 'AlterEgo/1.3'})
          .timeout(const Duration(seconds: 6));
      if (resp.statusCode != 200) return null;
      final decoded = jsonDecode(utf8.decode(resp.bodyBytes));
      if (decoded is! Map) return null;
      final addr = decoded['address'];
      if (addr is Map) {
        final pieces = <String>[
          for (final k in const ['state', 'city', 'county', 'suburb', 'road'])
            if ((addr[k]?.toString().trim() ?? '').isNotEmpty) addr[k].toString().trim(),
        ];
        final seen = <String>{};
        final dedup = [
          for (final p in pieces)
            if (seen.add(p)) p,
        ];
        final name = decoded['name']?.toString().trim() ?? '';
        if (name.isNotEmpty && seen.add(name)) dedup.add(name);
        if (dedup.isNotEmpty) return dedup.join('');
      }
      final disp = decoded['display_name']?.toString().trim() ?? '';
      return disp.isNotEmpty ? disp : null;
    } catch (_) {
      return null;
    }
  }
}
