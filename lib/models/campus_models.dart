import 'dart:convert';
import 'dart:io';
import 'dart:math';

import 'location_models.dart';

/// 每层楼默认估算层高（米），用于自动计算楼层海拔高度。
const double kDefaultFloorHeightMeters = 3.8;

/// 规范化楼层（允许 B2 ~ 30F，跳过不存在的 0 层并默认回落 1F）。
int normalizeFloor(int floor) {
  final clamped = floor.clamp(-2, 30);
  return clamped == 0 ? 1 : clamped;
}

/// 格式化楼层显示文案（如 `B1`、`3F`）。
String formatFloorLabel(int floor) {
  final f = normalizeFloor(floor);
  return f < 0 ? 'B${-f}' : '${f}F';
}

/// 按地面基础海拔估算指定楼层的海拔高度。
double computeFloorAltitude(double groundAltitude, int floor) {
  final f = normalizeFloor(floor);
  final steps = f > 0 ? f - 1 : f;
  return (groundAltitude + steps * kDefaultFloorHeightMeters).clamp(-100.0, 6000.0);
}

/// 楼栋内部区域方位微调（约 12 米偏移，避免同楼固定重合在一个死点）。
enum BuildingWing {
  center('中心', 0, 0),
  east('东翼', 0, 12),
  west('西翼', 0, -12),
  north('北侧', 12, 0),
  south('南侧', -12, 0);

  const BuildingWing(this.label, this.northMeters, this.eastMeters);

  final String label;
  final double northMeters;
  final double eastMeters;

  /// 根据基准坐标计算叠加方位偏移后的 WGS-84 坐标。
  GeoPoint applyOffset(GeoPoint base) {
    final cosLat = cos(base.lat * pi / 180.0).abs().clamp(0.01, 1.0);
    final lat = (base.lat + northMeters / 111320.0).clamp(-90.0, 90.0);
    final lng = (base.lng + eastMeters / (111320.0 * cosLat)).clamp(-180.0, 180.0);
    return GeoPoint(lat, lng);
  }

  static BuildingWing parse(Object? raw) {
    final s = raw?.toString().trim() ?? '';
    for (final w in BuildingWing.values) {
      if (w.name == s || w.label == s) return w;
    }
    return BuildingWing.center;
  }
}

/// 高校或校园楼栋搜索结果（内部统一存储为标准 WGS-84 坐标）。
class CampusPoi {
  const CampusPoi({
    required this.id,
    required this.name,
    this.school = '',
    this.category = '校园建筑',
    this.address = '',
    required this.point,
    this.source = 'osm',
  });

  final String id;
  final String name;
  final String school;
  final String category;
  final String address;
  final GeoPoint point;
  final String source;

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        'school': school,
        'category': category,
        'address': address,
        'lat': point.lat,
        'lng': point.lng,
        'source': source,
      };

  static CampusPoi? fromJson(Object? o) {
    if (o is! Map) return null;
    final name = o['name']?.toString().trim() ?? '';
    final lat = o['lat'];
    final lng = o['lng'];
    if (name.isEmpty || lat is! num || lng is! num) return null;
    final la = lat.toDouble();
    final lo = lng.toDouble();
    if (!la.isFinite || !lo.isFinite || la.abs() > 90 || lo.abs() > 180) return null;
    final idRaw = o['id']?.toString().trim() ?? '';
    return CampusPoi(
      id: idRaw.isEmpty ? 'poi_${name.hashCode.abs()}_${la.toStringAsFixed(5)}_${lo.toStringAsFixed(5)}' : idRaw,
      name: name,
      school: o['school']?.toString().trim() ?? '',
      category: (o['category']?.toString().trim() ?? '').isEmpty ? '校园建筑' : o['category'].toString().trim(),
      address: o['address']?.toString().trim() ?? '',
      point: GeoPoint(la, lo),
      source: (o['source']?.toString().trim() ?? '').isEmpty ? 'osm' : o['source'].toString().trim(),
    );
  }
}

/// 高校教室档案（类小区“学校 → 楼栋 → 楼座/单元 → 楼层 → 教室号”结构）。
class CampusClassroom {
  CampusClassroom({
    required this.id,
    required this.school,
    required this.building,
    this.unit = '',
    int floor = 1,
    required this.room,
    this.wing = BuildingWing.center,
    required this.lat,
    required this.lng,
    double altitude = 35.0,
    this.note = '',
    int? updatedAtMs,
  })  : floor = normalizeFloor(floor),
        altitude = altitude.isFinite ? altitude.clamp(-100.0, 6000.0) : 35.0,
        updatedAtMs = updatedAtMs ?? DateTime.now().millisecondsSinceEpoch;

  final String id;
  final String school;
  final String building;
  final String unit;
  final int floor;
  final String room;
  final BuildingWing wing;
  final double lat;
  final double lng;
  final double altitude;
  final String note;
  final int updatedAtMs;

  String get displayTitle => '$building${unit.isNotEmpty ? ' $unit' : ''} ${formatFloorLabel(floor)} $room';

  String get fullLabel => '$school · $displayTitle';

  String get dedupKey =>
      '${school.trim().toLowerCase()}|${building.trim().toLowerCase()}|${unit.trim().toLowerCase()}|$floor|${room.trim().toLowerCase()}';

  CampusClassroom copyWith({
    String? id,
    String? school,
    String? building,
    String? unit,
    int? floor,
    String? room,
    BuildingWing? wing,
    double? lat,
    double? lng,
    double? altitude,
    String? note,
    int? updatedAtMs,
  }) =>
      CampusClassroom(
        id: id ?? this.id,
        school: school ?? this.school,
        building: building ?? this.building,
        unit: unit ?? this.unit,
        floor: floor ?? this.floor,
        room: room ?? this.room,
        wing: wing ?? this.wing,
        lat: lat ?? this.lat,
        lng: lng ?? this.lng,
        altitude: altitude ?? this.altitude,
        note: note ?? this.note,
        updatedAtMs: updatedAtMs ?? this.updatedAtMs,
      );

  Map<String, dynamic> toJson() => {
        'id': id,
        'school': school,
        'building': building,
        if (unit.isNotEmpty) 'unit': unit,
        'floor': floor,
        'room': room,
        'wing': wing.name,
        'lat': lat,
        'lng': lng,
        'altitude': altitude,
        if (note.isNotEmpty) 'note': note,
        'updatedAtMs': updatedAtMs,
      };

  static CampusClassroom? fromJson(Object? o) {
    if (o is! Map) return null;
    final school = o['school']?.toString().trim() ?? '';
    final building = o['building']?.toString().trim() ?? '';
    final room = o['room']?.toString().trim() ?? '';
    final lat = o['lat'];
    final lng = o['lng'];
    if (school.isEmpty || building.isEmpty || room.isEmpty || lat is! num || lng is! num) {
      return null;
    }
    final la = lat.toDouble();
    final lo = lng.toDouble();
    if (!la.isFinite || !lo.isFinite || la.abs() > 90 || lo.abs() > 180) return null;
    final unit = o['unit']?.toString().trim() ?? '';
    final floorRaw = o['floor'];
    final floor = floorRaw is num ? normalizeFloor(floorRaw.toInt()) : 1;
    final altRaw = o['altitude'];
    final alt = altRaw is num && altRaw.toDouble().isFinite ? altRaw.toDouble() : 35.0;
    final tsRaw = o['updatedAtMs'];
    final idRaw = o['id']?.toString().trim() ?? '';
    return CampusClassroom(
      id: idRaw.isEmpty ? 'cr_${school.hashCode.abs()}_${building.hashCode.abs()}_${floor}_${room.hashCode.abs()}' : idRaw,
      school: school,
      building: building,
      unit: unit,
      floor: floor,
      room: room,
      wing: BuildingWing.parse(o['wing']),
      lat: la,
      lng: lo,
      altitude: alt,
      note: o['note']?.toString().trim() ?? '',
      updatedAtMs: tsRaw is num ? tsRaw.toInt() : null,
    );
  }
}

/// 高校教室分布的 JSON 文件与压缩文本分享码编解码器。
class CampusShareCodec {
  CampusShareCodec._();

  static const String schemaV1 = 'alter_ego.campus_classrooms.v1';
  static const String sharePrefix = 'AECLASS1:';
  static const int maxItems = 500;
  static const int _maxDecompressedBytes = 2 * 1024 * 1024;

  static Map<String, dynamic> _buildPayload(List<CampusClassroom> items, {String? school}) => {
        'schema': schemaV1,
        'exportedAt': DateTime.now().toUtc().toIso8601String(),
        if (school != null && school.trim().isNotEmpty) 'school': school.trim(),
        'items': [for (final item in items.take(maxItems)) item.toJson()],
      };

  static String encodeJson(List<CampusClassroom> items, {String? school}) =>
      const JsonEncoder.withIndent('  ').convert(_buildPayload(items, school: school));

  static String encodeShareCode(List<CampusClassroom> items, {String? school}) {
    final compact = jsonEncode(_buildPayload(items, school: school));
    final compressed = gzip.encode(utf8.encode(compact));
    return '$sharePrefix${base64Url.encode(compressed)}';
  }

  static ({List<CampusClassroom> items, String? school, String? error}) decode(String raw) {
    final text = raw.trim();
    if (text.isEmpty) {
      return (items: const [], school: null, error: '请输入或粘贴高校教室分享码或 JSON 内容');
    }

    String jsonText;
    if (text.length >= sharePrefix.length && text.substring(0, sharePrefix.length).toUpperCase() == sharePrefix) {
      final body = text.substring(sharePrefix.length).replaceAll(RegExp(r'\s+'), '');
      if (body.isEmpty) {
        return (items: const [], school: null, error: '分享码内容为空');
      }
      try {
        final rawBytes = base64Url.decode(base64Url.normalize(body));
        final inflated = gzip.decode(rawBytes);
        if (inflated.length > _maxDecompressedBytes) {
          return (items: const [], school: null, error: '分享数据体积过大，已拒绝解析');
        }
        jsonText = utf8.decode(inflated);
      } catch (_) {
        return (items: const [], school: null, error: '分享码损坏或格式不正确');
      }
    } else {
      jsonText = text;
    }

    final Object? decoded;
    try {
      decoded = jsonDecode(jsonText);
    } catch (_) {
      return (items: const [], school: null, error: '不是有效的 JSON 或分享码格式');
    }

    String? school;
    List<Object?>? rawItems;
    if (decoded is Map) {
      final data = decoded['data'];
      final schema = (decoded['schema'] ?? (data is Map ? data['schema'] : null))?.toString().trim() ?? '';
      if (schema.isNotEmpty && schema != schemaV1) {
        return (items: const [], school: null, error: '不支持的分享数据版本：$schema');
      }
      final sc = (decoded['school'] ?? (data is Map ? data['school'] : null))?.toString().trim() ?? '';
      if (sc.isNotEmpty) school = sc;
      if (decoded['items'] is List) {
        rawItems = decoded['items'] as List;
      } else if (data is Map && data['items'] is List) {
        rawItems = data['items'] as List;
      }
    } else if (decoded is List) {
      rawItems = decoded;
    }

    if (rawItems == null) {
      return (items: const [], school: school, error: '分享内容缺少有效的 items 列表');
    }

    final parsed = <CampusClassroom>[];
    for (final entry in rawItems.take(maxItems)) {
      final item = CampusClassroom.fromJson(entry);
      if (item != null) parsed.add(item);
    }
    if (parsed.isEmpty) {
      return (items: const [], school: school, error: '未解析到任何有效教室坐标条目');
    }
    return (items: List.unmodifiable(parsed), school: school, error: null);
  }
}
