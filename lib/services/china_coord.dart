import 'dart:math';

import '../models/location_models.dart';

/// 支持的三类地理坐标系。
enum CoordSystem {
  wgs84('GPS (WGS-84)', 'WGS-84'),
  gcj02('高德/腾讯 (GCJ-02)', 'GCJ-02'),
  bd09('百度 (BD-09)', 'BD-09');

  const CoordSystem(this.label, this.shortLabel);
  final String label;
  final String shortLabel;
}

const double _a = 6378245.0;
const double _ee = 0.00669342162296594323;
const double _xPi = pi * 3000.0 / 180.0;
const double _maxMercatorLat = 85.05112878;

/// 是否位于中国境内矩形粗判区间（含港澳台，境外不做 GCJ-02/BD-09 偏移）。
bool isInChina(double lat, double lng) =>
    lng >= 72.004 && lng <= 137.8347 && lat >= 0.8293 && lat <= 55.8271;

double _transformLat(double x, double y) {
  var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(x.abs());
  ret += (20.0 * sin(6.0 * x * pi) + 20.0 * sin(2.0 * x * pi)) * 2.0 / 3.0;
  ret += (20.0 * sin(y * pi) + 40.0 * sin(y / 3.0 * pi)) * 2.0 / 3.0;
  ret += (160.0 * sin(y / 12.0 * pi) + 320 * sin(y * pi / 30.0)) * 2.0 / 3.0;
  return ret;
}

double _transformLng(double x, double y) {
  var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(x.abs());
  ret += (20.0 * sin(6.0 * x * pi) + 20.0 * sin(2.0 * x * pi)) * 2.0 / 3.0;
  ret += (20.0 * sin(x * pi) + 40.0 * sin(x / 3.0 * pi)) * 2.0 / 3.0;
  ret += (150.0 * sin(x / 12.0 * pi) + 300.0 * sin(x / 30.0 * pi)) * 2.0 / 3.0;
  return ret;
}

(double dLat, double dLng) _gcjDelta(double lat, double lng) {
  final radLat = lat / 180.0 * pi;
  var magic = sin(radLat);
  magic = 1 - _ee * magic * magic;
  final sqrtMagic = sqrt(magic);
  var dLat = _transformLat(lng - 105.0, lat - 35.0);
  var dLng = _transformLng(lng - 105.0, lat - 35.0);
  dLat = (dLat * 180.0) / ((_a * (1 - _ee)) / (magic * sqrtMagic) * pi);
  dLng = (dLng * 180.0) / (_a / sqrtMagic * cos(radLat) * pi);
  return (dLat, dLng);
}

/// WGS-84 → GCJ-02（高德 / 腾讯 / 国测局火星坐标）。
GeoPoint wgs84ToGcj02(double lat, double lng) {
  if (!isInChina(lat, lng)) return GeoPoint(lat, lng);
  final (dLat, dLng) = _gcjDelta(lat, lng);
  return GeoPoint(lat + dLat, lng + dLng);
}

/// GCJ-02 → WGS-84（5 次不动点迭代精化，境内误差 < 0.1 米）。
GeoPoint gcj02ToWgs84(double lat, double lng) {
  if (!isInChina(lat, lng)) return GeoPoint(lat, lng);
  var wLat = lat;
  var wLng = lng;
  for (var i = 0; i < 5; i++) {
    final g = wgs84ToGcj02(wLat, wLng);
    wLat += lat - g.lat;
    wLng += lng - g.lng;
  }
  return GeoPoint(wLat, wLng);
}

/// GCJ-02 → BD-09（百度坐标）。
GeoPoint gcj02ToBd09(double lat, double lng) {
  if (!isInChina(lat, lng)) return GeoPoint(lat, lng);
  final z = sqrt(lng * lng + lat * lat) + 0.00002 * sin(lat * _xPi);
  final theta = atan2(lat, lng) + 0.000003 * cos(lng * _xPi);
  return GeoPoint(z * sin(theta) + 0.006, z * cos(theta) + 0.0065);
}

/// BD-09 → GCJ-02。
GeoPoint bd09ToGcj02(double lat, double lng) {
  if (!isInChina(lat, lng)) return GeoPoint(lat, lng);
  final x = lng - 0.0065;
  final y = lat - 0.006;
  final z = sqrt(x * x + y * y) - 0.00002 * sin(y * _xPi);
  final theta = atan2(y, x) - 0.000003 * cos(x * _xPi);
  return GeoPoint(z * sin(theta), z * cos(theta));
}

GeoPoint wgs84ToBd09(double lat, double lng) {
  final g = wgs84ToGcj02(lat, lng);
  return gcj02ToBd09(g.lat, g.lng);
}

GeoPoint bd09ToWgs84(double lat, double lng) {
  final g = bd09ToGcj02(lat, lng);
  return gcj02ToWgs84(g.lat, g.lng);
}

/// 从任意坐标系转换到系统标准 WGS-84。
GeoPoint toWgs84(double lat, double lng, CoordSystem from) => switch (from) {
      CoordSystem.wgs84 => GeoPoint(lat, lng),
      CoordSystem.gcj02 => gcj02ToWgs84(lat, lng),
      CoordSystem.bd09 => bd09ToWgs84(lat, lng),
    };

/// 从系统标准 WGS-84 转换到目标展示坐标系。
GeoPoint fromWgs84(double lat, double lng, CoordSystem to) => switch (to) {
      CoordSystem.wgs84 => GeoPoint(lat, lng),
      CoordSystem.gcj02 => wgs84ToGcj02(lat, lng),
      CoordSystem.bd09 => wgs84ToBd09(lat, lng),
    };

/// 解析粘贴的坐标文本（支持中英文逗号、空格分隔；若为中国常见的 `经度, 纬度` 顺序会自动识别纠正）。
GeoPoint? tryParseLatLngText(String raw) {
  final matches = RegExp(r'-?\d+(?:\.\d+)?').allMatches(raw.trim()).toList();
  if (matches.length < 2) return null;
  final first = double.tryParse(matches[0].group(0)!);
  final second = double.tryParse(matches[1].group(0)!);
  if (first == null || second == null || !first.isFinite || !second.isFinite) return null;

  if (first.abs() <= 90 && second.abs() <= 180) {
    // 若符合中国大陆常见 "lng, lat" 顺序（如高德/百度拾取器输出 116.39, 39.90），自动对调
    if (first >= 73.0 && first <= 136.0 && second >= 18.0 && second <= 54.0) {
      return GeoPoint(second, first);
    }
    return GeoPoint(first, second);
  }
  if (first >= 73.0 && first <= 136.0 && second >= 18.0 && second <= 54.0) {
    return GeoPoint(second, first);
  }
  return null;
}

/// 按正北 / 正东方向偏移指定米数。
GeoPoint offsetPointMeters(
  GeoPoint origin, {
  required double northMeters,
  required double eastMeters,
}) {
  const metersPerDegLat = 111319.9;
  final dLat = northMeters / metersPerDegLat;
  final cosLat = cos(origin.lat * pi / 180.0).abs().clamp(0.01, 1.0);
  final dLng = eastMeters / (metersPerDegLat * cosLat);
  var lng = origin.lng + dLng;
  while (lng > 180.0) {
    lng -= 360.0;
  }
  while (lng < -180.0) {
    lng += 360.0;
  }
  final lat = (origin.lat + dLat).clamp(-85.0, 85.0);
  return GeoPoint(lat, lng);
}

/// 根据视口经度跨度和画布宽度计算最匹配的连续 Web Mercator 缩放等级。
double zoomForSpan(double span, double widthPx) {
  final safeSpan = span.clamp(0.0005, 360.0);
  final safeWidth = max(1.0, widthPx);
  final z = log((safeWidth * 360.0) / (256.0 * safeSpan)) / ln2;
  return z.clamp(1.0, 18.0);
}

/// 经纬度 → Web Mercator 世界像素坐标。
(double x, double y) latLngToWorldPx(double lat, double lng, double zoom) {
  final scale = 256.0 * pow(2.0, zoom);
  final x = (lng + 180.0) / 360.0 * scale;
  final clampedLat = lat.clamp(-_maxMercatorLat, _maxMercatorLat);
  final sinLat = sin(clampedLat * pi / 180.0);
  final y = (0.5 - log((1.0 + sinLat) / (1.0 - sinLat)) / (4.0 * pi)) * scale;
  return (x, y);
}

/// Web Mercator 世界像素坐标 → 经纬度。
GeoPoint worldPxToLatLng(double x, double y, double zoom) {
  final scale = 256.0 * pow(2.0, zoom);
  var lng = x / scale * 360.0 - 180.0;
  while (lng > 180.0) {
    lng -= 360.0;
  }
  while (lng < -180.0) {
    lng += 360.0;
  }
  final n = pi - 2.0 * pi * y / scale;
  final lat = (180.0 / pi * atan(0.5 * (exp(n) - exp(-n)))).clamp(-_maxMercatorLat, _maxMercatorLat);
  return GeoPoint(lat, lng);
}
