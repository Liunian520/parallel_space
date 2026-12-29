import 'dart:async';
import 'dart:convert';

import 'package:http/http.dart' as http;

import '../models/campus_models.dart';
import '../models/location_models.dart';
import 'china_coord.dart';

/// 高校与校园楼栋查询结果。
class CampusSearchResult {
  const CampusSearchResult({
    required this.items,
    this.source = 'none',
    this.fromCache = false,
    this.quotaExceeded = false,
    this.warning,
    this.error,
  });

  final List<CampusPoi> items;
  final String source;
  final bool fromCache;
  final bool quotaExceeded;
  final String? warning;
  final String? error;
}

/// 校园建筑分类器，便于筛选教学楼/实验楼/图书馆/宿舍等。
class CampusBuildingCategory {
  CampusBuildingCategory._();

  static const List<String> filters = [
    '全部',
    '教学楼',
    '实验楼',
    '图书馆',
    '宿舍',
    '体育馆',
    '食堂',
    '校园建筑',
  ];

  static String classifyBuilding(String name, {String rawType = ''}) {
    final text = '$name $rawType';
    if (RegExp(r'图书|阅览').hasMatch(text)) {
      return '图书馆';
    }
    if (RegExp(r'实验|实训|工程|科研|计算中心|测试中心').hasMatch(text)) {
      return '实验楼';
    }
    if (RegExp(r'体育|操场|田径|游泳|球馆|球场|健身').hasMatch(text)) {
      return '体育馆';
    }
    if (RegExp(r'食堂|餐厅|餐饮|美食').hasMatch(text)) {
      return '食堂';
    }
    if (RegExp(r'宿舍|公寓|[男女]生楼|\d+号舍|\d+舍|紫荆|学生园').hasMatch(text)) {
      return '宿舍';
    }
    if (RegExp(r'教学|教楼|教[一二三四五六七八九十\d]|理教|文教|主楼|逸夫|明德|博学|求是|阶梯').hasMatch(text)) {
      return '教学楼';
    }
    return '校园建筑';
  }
}

/// 高校 POI 搜索、校园楼栋枚举、30 天缓存复用及云端同校共建客户端。
class CampusSearchService {
  CampusSearchService._();

  static const String amapPlaceTextUrl = 'https://restapi.amap.com/v5/place/text';
  static const String amapPlaceAroundUrl = 'https://restapi.amap.com/v5/place/around';
  static const String nominatimSearchUrl = 'https://nominatim.openstreetmap.org/search';
  static const String overpassUrl = 'https://overpass-api.de/api/interpreter';
  static const Duration _timeout = Duration(seconds: 12);

  static String? normalizeProxyBase(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return null;
    final uri = Uri.tryParse(trimmed);
    if (uri == null || (uri.scheme != 'http' && uri.scheme != 'https') || uri.host.isEmpty) {
      return null;
    }
    return trimmed.endsWith('/') ? trimmed.substring(0, trimmed.length - 1) : trimmed;
  }

  static List<CampusPoi> dedupPois(List<CampusPoi> raw, {double minMeters = 15.0}) {
    final out = <CampusPoi>[];
    for (final poi in raw) {
      if (!out.any((existing) => RouteMath.distance(existing.point, poi.point) < minMeters)) {
        out.add(poi);
      }
    }
    return out;
  }

  static GeoPoint? _parseLngLatPair(Object? raw, {required bool isGcj02}) {
    final text = raw?.toString().trim() ?? '';
    if (text.isEmpty) return null;
    final parts = text.split(',');
    if (parts.length < 2) return null;
    final lng = double.tryParse(parts[0].trim());
    final lat = double.tryParse(parts[1].trim());
    if (lat == null || lng == null || !lat.isFinite || !lng.isFinite || lat.abs() > 90 || lng.abs() > 180) {
      return null;
    }
    return isGcj02 ? gcj02ToWgs84(lat, lng) : GeoPoint(lat, lng);
  }

  static ({List<CampusPoi> items, bool quotaExceeded, String? warning, String? error}) _parseAmapResponse(
    String body, {
    String defaultSchool = '',
    bool classify = false,
  }) {
    final Object? decoded;
    try {
      decoded = jsonDecode(body);
    } catch (_) {
      return (items: const [], quotaExceeded: false, warning: null, error: '高德接口响应格式无效');
    }
    if (decoded is! Map) {
      return (items: const [], quotaExceeded: false, warning: null, error: '高德接口响应结构异常');
    }
    final status = decoded['status']?.toString() ?? '0';
    final infocode = decoded['infocode']?.toString() ?? '';
    final info = decoded['info']?.toString() ?? '';
    if (status != '1') {
      if (infocode == '10003' || infocode == '10004' || infocode == '10044') {
        return (
          items: const [],
          quotaExceeded: true,
          warning: '高德搜索月配额或并发已达上限，已自动切换免费开源地图检索',
          error: null,
        );
      }
      if (infocode == '10009') {
        return (
          items: const [],
          quotaExceeded: false,
          warning: '高德 Key 平台类型不匹配，请使用「Web服务」类型的 Key（已自动切换免费检索）',
          error: null,
        );
      }
      if (infocode == '10001' || infocode == '10002') {
        return (
          items: const [],
          quotaExceeded: false,
          warning: '高德 Web服务 Key 无效或未启用该服务，已自动切换免费检索',
          error: null,
        );
      }
      return (
        items: const [],
        quotaExceeded: false,
        warning: null,
        error: info.isNotEmpty ? '高德搜索返回异常：$info' : '高德搜索失败（$infocode）',
      );
    }

    final poisRaw = decoded['pois'];
    if (poisRaw is! List) {
      return (items: const [], quotaExceeded: false, warning: null, error: null);
    }
    final out = <CampusPoi>[];
    for (final entry in poisRaw) {
      if (entry is! Map) continue;
      final name = entry['name']?.toString().trim() ?? '';
      if (name.isEmpty) continue;
      final pt = _parseLngLatPair(entry['location'], isGcj02: true);
      if (pt == null) continue;
      final rawType = entry['type']?.toString() ?? '';
      final city = entry['cityname']?.toString().trim() ?? '';
      final ad = entry['adname']?.toString().trim() ?? '';
      final addr = entry['address']?.toString().trim() ?? '';
      final address = [city, ad, addr].where((e) => e.isNotEmpty).join(' · ');
      out.add(
        CampusPoi(
          id: entry['id']?.toString().trim().isNotEmpty == true
              ? 'amap:${entry['id']}'
              : 'amap:${name.hashCode.abs()}',
          name: name,
          school: defaultSchool.isNotEmpty ? defaultSchool : name,
          category: classify ? CampusBuildingCategory.classifyBuilding(name, rawType: rawType) : '高校校区',
          address: address,
          point: pt,
          source: 'amap',
        ),
      );
    }
    return (items: dedupPois(out, minMeters: 15.0), quotaExceeded: false, warning: null, error: null);
  }

  static List<CampusPoi> _parseProxyItems(String body, {String defaultSchool = '', bool classify = false}) {
    final decoded = jsonDecode(body);
    Object? rawList;
    String coordSys = 'wgs84';
    if (decoded is Map) {
      final data = decoded['data'];
      if (data is Map) {
        coordSys = data['coordSys']?.toString().toLowerCase() ?? coordSys;
        rawList = data['items'] ?? data['pois'];
      }
      coordSys = decoded['coordSys']?.toString().toLowerCase() ?? coordSys;
      rawList ??= decoded['items'] ?? decoded['pois'];
    } else if (decoded is List) {
      rawList = decoded;
    }
    if (rawList is! List) return const [];

    final isGcj = coordSys == 'gcj02';
    final out = <CampusPoi>[];
    for (final entry in rawList) {
      if (entry is! Map) continue;
      final name = entry['name']?.toString().trim() ?? '';
      final lat = entry['lat'];
      final lng = entry['lng'];
      if (name.isEmpty || lat is! num || lng is! num) continue;
      final la = lat.toDouble();
      final lo = lng.toDouble();
      if (!la.isFinite || !lo.isFinite || la.abs() > 90 || lo.abs() > 180) continue;
      final pt = isGcj ? gcj02ToWgs84(la, lo) : GeoPoint(la, lo);
      final rawCat = entry['category']?.toString().trim() ?? '';
      out.add(
        CampusPoi(
          id: entry['id']?.toString().trim().isNotEmpty == true
              ? entry['id'].toString().trim()
              : 'proxy:${name.hashCode.abs()}',
          name: name,
          school: entry['school']?.toString().trim().isNotEmpty == true
              ? entry['school'].toString().trim()
              : defaultSchool,
          category: rawCat.isNotEmpty
              ? rawCat
              : (classify ? CampusBuildingCategory.classifyBuilding(name) : '高校校区'),
          address: entry['address']?.toString().trim() ?? '',
          point: pt,
          source: 'proxy',
        ),
      );
    }
    return dedupPois(out, minMeters: 15.0);
  }

  /// 搜索高校或校区列表（缓存 -> 代理 -> 高德 Web服务 Key -> OSM Nominatim 兜底）。
  static Future<CampusSearchResult> searchUniversities(
    String query, {
    String amapWebKey = '',
    String proxyBaseUrl = '',
    bool forceRefresh = false,
    http.Client? client,
    List<CampusPoi>? Function(String key)? readCache,
    void Function(String key, List<CampusPoi> items)? writeCache,
  }) async {
    final q = query.trim();
    if (q.isEmpty) return const CampusSearchResult(items: []);

    final proxyBase = normalizeProxyBase(proxyBaseUrl);
    final key = amapWebKey.trim();
    final tier = proxyBase != null ? 'proxy' : (key.isNotEmpty ? 'amap' : 'osm');
    final cacheKey = '$tier|uni:${q.toLowerCase()}';
    if (!forceRefresh) {
      final cached = readCache?.call(cacheKey);
      if (cached != null && cached.isNotEmpty) {
        return CampusSearchResult(items: cached, source: 'cache', fromCache: true);
      }
    }

    final ownClient = client == null;
    final httpClient = client ?? http.Client();
    bool quotaExceeded = false;
    String? warning;
    String? lastError;

    try {
      if (proxyBase != null) {
        try {
          final uri = Uri.parse('$proxyBase/api/v1/campus/search').replace(queryParameters: {'q': q});
          final resp = await httpClient.get(uri, headers: const {'User-Agent': 'AlterEgo/1.3'}).timeout(_timeout);
          if (resp.statusCode == 200) {
            final items = _parseProxyItems(utf8.decode(resp.bodyBytes));
            if (items.isNotEmpty) {
              writeCache?.call(cacheKey, items);
              return CampusSearchResult(items: items, source: 'proxy');
            }
          }
        } catch (_) {
          lastError = '代理查询失败，已自动切换备用检索';
        }
      }

      if (key.isNotEmpty) {
        try {
          final uri = Uri.parse(amapPlaceTextUrl).replace(queryParameters: {
            'key': key,
            'keywords': q,
            'types': '141201',
            'page_size': '15',
          });
          final resp = await httpClient.get(uri, headers: const {'User-Agent': 'AlterEgo/1.3'}).timeout(_timeout);
          if (resp.statusCode == 200) {
            var parsed = _parseAmapResponse(utf8.decode(resp.bodyBytes));
            if (!parsed.quotaExceeded && parsed.warning == null && parsed.error == null && parsed.items.isEmpty) {
              final retryKeywords = q.contains('校区') ? q : '$q 校区';
              final retryUri = Uri.parse(amapPlaceTextUrl).replace(queryParameters: {
                'key': key,
                'keywords': retryKeywords,
                'page_size': '15',
              });
              final retryResp =
                  await httpClient.get(retryUri, headers: const {'User-Agent': 'AlterEgo/1.3'}).timeout(_timeout);
              if (retryResp.statusCode == 200) {
                parsed = _parseAmapResponse(utf8.decode(retryResp.bodyBytes));
              }
            }
            quotaExceeded = parsed.quotaExceeded;
            warning = parsed.warning;
            lastError = parsed.error ?? lastError;
            if (parsed.items.isNotEmpty) {
              writeCache?.call(cacheKey, parsed.items);
              return CampusSearchResult(
                items: parsed.items,
                source: 'amap',
                quotaExceeded: quotaExceeded,
                warning: warning,
              );
            }
          } else {
            lastError = '高德接口返回 HTTP ${resp.statusCode}';
          }
        } catch (e) {
          lastError = '高德请求异常，已自动尝试免费开源检索';
        }
      }

      // 免费开源 OSM Nominatim 兜底
      try {
        final uri = Uri.parse(nominatimSearchUrl).replace(queryParameters: {
          'format': 'jsonv2',
          'accept-language': 'zh-CN',
          'countrycodes': 'cn',
          'limit': '12',
          'q': q,
        });
        final resp = await httpClient.get(uri, headers: const {'User-Agent': 'AlterEgo/1.3'}).timeout(_timeout);
        if (resp.statusCode == 200) {
          final decoded = jsonDecode(utf8.decode(resp.bodyBytes));
          if (decoded is List) {
            final out = <CampusPoi>[];
            for (final item in decoded) {
              if (item is! Map) continue;
              final la = double.tryParse(item['lat']?.toString() ?? '');
              final lo = double.tryParse(item['lon']?.toString() ?? '');
              if (la == null || lo == null || !la.isFinite || !lo.isFinite) continue;
              final display = item['display_name']?.toString().trim() ?? '';
              final nameRaw = item['name']?.toString().trim() ?? '';
              final name = nameRaw.isNotEmpty
                  ? nameRaw
                  : (display.isNotEmpty ? display.split(',').first.trim() : q);
              out.add(
                CampusPoi(
                  id: 'osm:${item['osm_id'] ?? item['place_id'] ?? name.hashCode.abs()}',
                  name: name,
                  school: name,
                  category: '高校校区',
                  address: display,
                  point: GeoPoint(la, lo),
                  source: 'osm',
                ),
              );
            }
            final deduped = dedupPois(out, minMeters: 15.0);
            if (deduped.isNotEmpty) {
              writeCache?.call(cacheKey, deduped);
              return CampusSearchResult(
                items: deduped,
                source: 'osm',
                quotaExceeded: quotaExceeded,
                warning: warning,
              );
            }
          }
        } else {
          lastError ??= 'OSM 检索返回 HTTP ${resp.statusCode}';
        }
      } catch (_) {
        lastError ??= '网络请求超时，请检查网络连接或稍后再试';
      }

      return CampusSearchResult(
        items: const [],
        source: 'none',
        quotaExceeded: quotaExceeded,
        warning: warning,
        error: lastError ?? '未找到匹配的高校或校区',
      );
    } finally {
      if (ownClient) httpClient.close();
    }
  }

  /// 获取某所高校或校区周边的具体教学楼/实验楼/图书馆/宿舍楼列表。
  static Future<CampusSearchResult> fetchCampusBuildings(
    CampusPoi university, {
    String amapWebKey = '',
    String proxyBaseUrl = '',
    bool forceRefresh = false,
    http.Client? client,
    List<CampusPoi>? Function(String key)? readCache,
    void Function(String key, List<CampusPoi> items)? writeCache,
  }) async {
    final schoolName = university.school.isNotEmpty ? university.school : university.name;
    final proxyBase = normalizeProxyBase(proxyBaseUrl);
    final key = amapWebKey.trim();
    final tier = proxyBase != null ? 'proxy' : (key.isNotEmpty ? 'amap' : 'osm');
    final cacheKey =
        '$tier|bldg:${schoolName.toLowerCase()}|${university.point.lat.toStringAsFixed(3)}|${university.point.lng.toStringAsFixed(3)}';
    if (!forceRefresh) {
      final cached = readCache?.call(cacheKey);
      if (cached != null && cached.isNotEmpty) {
        return CampusSearchResult(items: cached, source: 'cache', fromCache: true);
      }
    }

    final ownClient = client == null;
    final httpClient = client ?? http.Client();
    bool quotaExceeded = false;
    String? warning;
    String? lastError;

    try {
      if (proxyBase != null) {
        try {
          final uri = Uri.parse('$proxyBase/api/v1/campus/buildings').replace(queryParameters: {
            'school': schoolName,
            'lat': university.point.lat.toStringAsFixed(6),
            'lng': university.point.lng.toStringAsFixed(6),
          });
          final resp = await httpClient.get(uri, headers: const {'User-Agent': 'AlterEgo/1.3'}).timeout(_timeout);
          if (resp.statusCode == 200) {
            final items = _parseProxyItems(
              utf8.decode(resp.bodyBytes),
              defaultSchool: schoolName,
              classify: true,
            );
            if (items.isNotEmpty) {
              writeCache?.call(cacheKey, items);
              return CampusSearchResult(items: items, source: 'proxy');
            }
          }
        } catch (_) {
          lastError = '代理拉取楼栋失败，已自动切换备用检索';
        }
      }

      if (key.isNotEmpty) {
        try {
          final gcjCenter = wgs84ToGcj02(university.point.lat, university.point.lng);
          final uri = Uri.parse(amapPlaceAroundUrl).replace(queryParameters: {
            'key': key,
            'location': '${gcjCenter.lng.toStringAsFixed(6)},${gcjCenter.lat.toStringAsFixed(6)}',
            'radius': '1500',
            'keywords': '教学楼|实验楼|图书馆|学院|综合楼|宿舍|体育馆',
            'page_size': '25',
          });
          final resp = await httpClient.get(uri, headers: const {'User-Agent': 'AlterEgo/1.3'}).timeout(_timeout);
          if (resp.statusCode == 200) {
            final parsed = _parseAmapResponse(
              utf8.decode(resp.bodyBytes),
              defaultSchool: schoolName,
              classify: true,
            );
            quotaExceeded = parsed.quotaExceeded;
            warning = parsed.warning;
            lastError = parsed.error ?? lastError;
            if (parsed.items.isNotEmpty) {
              writeCache?.call(cacheKey, parsed.items);
              return CampusSearchResult(
                items: parsed.items,
                source: 'amap',
                quotaExceeded: quotaExceeded,
                warning: warning,
              );
            }
          } else {
            lastError = '高德周边搜索返回 HTTP ${resp.statusCode}';
          }
        } catch (_) {
          lastError = '高德周边请求异常，已自动切换免费 OSM 建筑检索';
        }
      }

      // 免费开源 OSM Overpass 建筑检索兜底
      try {
        final la = university.point.lat.toStringAsFixed(6);
        final lo = university.point.lng.toStringAsFixed(6);
        final ql = '[out:json][timeout:12];'
            '(way["building"]["name"](around:1200,$la,$lo);'
            'node["building"]["name"](around:1200,$la,$lo););out center 40;';
        final resp = await httpClient
            .post(
              Uri.parse(overpassUrl),
              headers: const {
                'User-Agent': 'AlterEgo/1.3',
                'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
              },
              body: 'data=${Uri.encodeQueryComponent(ql)}',
            )
            .timeout(_timeout);
        if (resp.statusCode == 200) {
          final decoded = jsonDecode(utf8.decode(resp.bodyBytes));
          if (decoded is Map && decoded['elements'] is List) {
            final out = <CampusPoi>[];
            for (final elem in decoded['elements'] as List) {
              if (elem is! Map) continue;
              final tags = elem['tags'];
              if (tags is! Map) continue;
              final name = tags['name']?.toString().trim() ?? '';
              if (name.isEmpty) continue;
              final center = elem['center'];
              final latRaw = elem['lat'] ?? (center is Map ? center['lat'] : null);
              final lonRaw = elem['lon'] ?? (center is Map ? center['lon'] : null);
              if (latRaw is! num || lonRaw is! num) continue;
              final eLat = latRaw.toDouble();
              final eLng = lonRaw.toDouble();
              if (!eLat.isFinite || !eLng.isFinite) continue;
              final rawType = '${tags['building'] ?? ''} ${tags['amenity'] ?? ''}';
              out.add(
                CampusPoi(
                  id: 'osm:${elem['type'] ?? 'way'}:${elem['id'] ?? name.hashCode.abs()}',
                  name: name,
                  school: schoolName,
                  category: CampusBuildingCategory.classifyBuilding(name, rawType: rawType),
                  address: university.name,
                  point: GeoPoint(eLat, eLng),
                  source: 'osm',
                ),
              );
            }
            final deduped = dedupPois(out, minMeters: 15.0);
            if (deduped.isNotEmpty) {
              writeCache?.call(cacheKey, deduped);
              return CampusSearchResult(
                items: deduped,
                source: 'osm',
                quotaExceeded: quotaExceeded,
                warning: warning,
              );
            }
          }
        } else {
          lastError ??= 'OSM Overpass 返回 HTTP ${resp.statusCode}';
        }
      } catch (_) {
        lastError ??= '校园建筑检索超时，可直接将该校区设为基点后手动微调/添加教室';
      }

      return CampusSearchResult(
        items: const [],
        source: 'none',
        quotaExceeded: quotaExceeded,
        warning: warning,
        error: lastError ?? '暂未拉取到该校区的独立楼栋标注，可直接点下面用校区坐标创建教室',
      );
    } finally {
      if (ownClient) httpClient.close();
    }
  }

  /// 预留云端同校共建读取接口：`GET $proxyBase/api/v1/campus/classrooms?school=...`。
  static Future<({List<CampusClassroom> items, String? error})> fetchCloudClassrooms({
    required String proxyBaseUrl,
    required String school,
    http.Client? client,
  }) async {
    final base = normalizeProxyBase(proxyBaseUrl);
    if (base == null) {
      return (items: const <CampusClassroom>[], error: '请先在「数据源」填写有效的云端代理/共建服务地址');
    }
    final ownClient = client == null;
    final httpClient = client ?? http.Client();
    try {
      final uri = Uri.parse('$base/api/v1/campus/classrooms').replace(
        queryParameters: {if (school.trim().isNotEmpty) 'school': school.trim()},
      );
      final resp = await httpClient.get(uri, headers: const {'User-Agent': 'AlterEgo/1.3'}).timeout(_timeout);
      if (resp.statusCode != 200) {
        return (items: const <CampusClassroom>[], error: '云端拉取失败（HTTP ${resp.statusCode}）');
      }
      final parsed = CampusShareCodec.decode(utf8.decode(resp.bodyBytes));
      return (items: parsed.items, error: parsed.error);
    } catch (_) {
      return (items: const <CampusClassroom>[], error: '连接云端共建服务失败，请检查网络或服务地址');
    } finally {
      if (ownClient) httpClient.close();
    }
  }

  /// 预留云端同校共建上传接口：`POST $proxyBase/api/v1/campus/classrooms`。
  static Future<({bool ok, int accepted, String? error})> uploadCloudClassrooms({
    required String proxyBaseUrl,
    required String school,
    required List<CampusClassroom> items,
    http.Client? client,
  }) async {
    final base = normalizeProxyBase(proxyBaseUrl);
    if (base == null) {
      return (ok: false, accepted: 0, error: '请先在「数据源」填写有效的云端代理/共建服务地址');
    }
    if (items.isEmpty) {
      return (ok: false, accepted: 0, error: '当前没有可上传的教室记录');
    }
    final ownClient = client == null;
    final httpClient = client ?? http.Client();
    try {
      final uri = Uri.parse('$base/api/v1/campus/classrooms');
      final body = jsonEncode({
        'schema': CampusShareCodec.schemaV1,
        'school': school.trim(),
        'items': [for (final item in items.take(CampusShareCodec.maxItems)) item.toJson()],
      });
      final resp = await httpClient
          .post(
            uri,
            headers: const {
              'User-Agent': 'AlterEgo/1.3',
              'Content-Type': 'application/json; charset=utf-8',
            },
            body: body,
          )
          .timeout(_timeout);
      if (resp.statusCode < 200 || resp.statusCode >= 300) {
        return (ok: false, accepted: 0, error: '云端上传失败（HTTP ${resp.statusCode}）');
      }
      final decoded = jsonDecode(utf8.decode(resp.bodyBytes));
      final acceptedRaw = decoded is Map
          ? (decoded['accepted'] ?? (decoded['data'] is Map ? decoded['data']['accepted'] : null))
          : null;
      final accepted = acceptedRaw is num ? acceptedRaw.toInt() : items.length;
      return (ok: true, accepted: accepted, error: null);
    } catch (_) {
      return (ok: false, accepted: 0, error: '连接云端共建服务失败，请检查网络或服务地址');
    } finally {
      if (ownClient) httpClient.close();
    }
  }
}
