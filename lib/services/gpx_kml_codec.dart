import '../models/location_models.dart';
import 'china_coord.dart';

/// 解析后的标准轨迹数据（内部统一为 WGS-84）。
class ImportedTrack {
  const ImportedTrack({
    required this.format, // 'gpx' | 'kml'
    required this.name,
    required this.points,
    this.altitudes,
    this.suggestedSpeed,
  });

  final String format;
  final String name;
  final List<GeoPoint> points;
  final List<double>? altitudes;
  final SpeedMode? suggestedSpeed;
}

/// 标准 GPX 1.1 / KML 2.2 轨迹编解码器（纯 Dart，零第三方 XML 依赖）。
class GpxKmlCodec {
  GpxKmlCodec._();

  static final _trkRe = RegExp(r'<trk\b[^>]*>(.*?)</trk>', caseSensitive: false, dotAll: true);
  static final _rteRe = RegExp(r'<rte\b[^>]*>(.*?)</rte>', caseSensitive: false, dotAll: true);
  static final _metaRe = RegExp(r'<metadata\b[^>]*>(.*?)</metadata>', caseSensitive: false, dotAll: true);
  static final _docRe = RegExp(r'<Document\b[^>]*>(.*?)</Document>', caseSensitive: false, dotAll: true);
  static final _placemarkRe = RegExp(r'<Placemark\b[^>]*>(.*?)</Placemark>', caseSensitive: false, dotAll: true);
  static final _nameRe = RegExp(r'<name\b[^>]*>(.*?)</name>', caseSensitive: false, dotAll: true);
  static final _latAttrRe = RegExp(r'''\blat\s*=\s*["'](-?\d+(?:\.\d+)?)["']''', caseSensitive: false);
  static final _lonAttrRe = RegExp(r'''\blon\s*=\s*["'](-?\d+(?:\.\d+)?)["']''', caseSensitive: false);
  static final _eleRe = RegExp(r'<ele\b[^>]*>\s*(-?\d+(?:\.\d+)?)\s*</ele>', caseSensitive: false);
  static final _timeRe = RegExp(r'<time\b[^>]*>\s*([^<]+?)\s*</time>', caseSensitive: false);
  static final _lineStringRe = RegExp(r'<LineString\b[^>]*>(.*?)</LineString>', caseSensitive: false, dotAll: true);
  static final _gxCoordRe = RegExp(
    r'<gx:coord\b[^>]*>\s*(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)(?:\s+(-?\d+(?:\.\d+)?))?\s*</gx:coord>',
    caseSensitive: false,
  );
  static final _coordsRe = RegExp(r'<coordinates\b[^>]*>(.*?)</coordinates>', caseSensitive: false, dotAll: true);

  /// 解析 GPX 或 KML 文本；可选指定源坐标系（导入后统一转成 WGS-84）。
  static ImportedTrack? parse(
    String raw, {
    CoordSystem sourceCoord = CoordSystem.wgs84,
    int maxPoints = 800,
  }) {
    final text = raw.trim();
    if (text.isEmpty) return null;

    if (RegExp(r'<(?:trkpt|rtept|wpt)\b', caseSensitive: false).hasMatch(text)) {
      return _parseGpx(text, sourceCoord: sourceCoord, maxPoints: maxPoints);
    }
    if (RegExp(r'<(?:coordinates|gx:coord)\b', caseSensitive: false).hasMatch(text)) {
      return _parseKml(text, sourceCoord: sourceCoord, maxPoints: maxPoints);
    }
    return null;
  }

  static ImportedTrack? _parseGpx(
    String text, {
    required CoordSystem sourceCoord,
    required int maxPoints,
  }) {
    final tag = RegExp(r'<trkpt\b', caseSensitive: false).hasMatch(text)
        ? 'trkpt'
        : (RegExp(r'<rtept\b', caseSensitive: false).hasMatch(text) ? 'rtept' : 'wpt');
    final ptRe = RegExp(
      '<$tag\\b([^>]*)/>|<$tag\\b([^>]*)>(.*?)</$tag>',
      caseSensitive: false,
      dotAll: true,
    );

    final pts = <GeoPoint>[];
    final alts = <double?>[];
    final timed = <({int idx, DateTime time})>[];

    for (final m in ptRe.allMatches(text)) {
      final attrs = m.group(1) ?? m.group(2) ?? '';
      final body = m.group(3) ?? '';
      final latM = _latAttrRe.firstMatch(attrs);
      final lonM = _lonAttrRe.firstMatch(attrs);
      if (latM == null || lonM == null) continue;
      final lat = double.tryParse(latM.group(1)!);
      final lon = double.tryParse(lonM.group(1)!);
      if (lat == null || lon == null || !lat.isFinite || !lon.isFinite || lat.abs() > 90 || lon.abs() > 180) {
        continue;
      }
      final wgs = toWgs84(lat, lon, sourceCoord);
      final curIdx = pts.length;
      pts.add(wgs);

      final eleM = _eleRe.firstMatch(body);
      final ele = eleM != null ? double.tryParse(eleM.group(1)!) : null;
      alts.add((ele != null && ele.isFinite) ? ele.clamp(-500.0, 12000.0) : null);

      final timeM = _timeRe.firstMatch(body);
      final dt = timeM != null ? DateTime.tryParse(timeM.group(1)!.trim()) : null;
      if (dt != null) {
        timed.add((idx: curIdx, time: dt.toUtc()));
      }
    }

    if (pts.length < 2) return null;

    SpeedMode? suggested;
    if (timed.length >= 2) {
      final firstT = timed.first;
      final lastT = timed.last;
      final sec = lastT.time.difference(firstT.time).inMilliseconds / 1000.0;
      if (sec > 1.0 && lastT.idx > firstT.idx) {
        final sliceDist = RouteMath.totalLength(pts.sublist(firstT.idx, lastT.idx + 1));
        if (sliceDist > 5.0) {
          final mps = sliceDist / sec;
          if (mps < 2.8) {
            suggested = SpeedMode.walk;
          } else if (mps < 8.0) {
            suggested = SpeedMode.bike;
          } else {
            suggested = SpeedMode.drive;
          }
        }
      }
    }

    final normalizedAlts = _normalizeAltitudes(alts);
    final (thinnedPts, thinnedAlts) = _thinWithAltitudes(
      pts,
      normalizedAlts,
      maxPoints: maxPoints,
    );

    final name = _extractXmlName(_trkRe.firstMatch(text)?.group(1)) ??
        _extractXmlName(_rteRe.firstMatch(text)?.group(1)) ??
        _extractXmlName(_metaRe.firstMatch(text)?.group(1)) ??
        _extractXmlName(text) ??
        'GPX 导入路线';

    return ImportedTrack(
      format: 'gpx',
      name: name,
      points: List.unmodifiable(thinnedPts),
      altitudes: thinnedAlts == null ? null : List.unmodifiable(thinnedAlts),
      suggestedSpeed: suggested,
    );
  }

  static void _appendCoordinatesFromFragments(
    Iterable<String> coordBlocks,
    CoordSystem sourceCoord,
    List<GeoPoint> pts,
    List<double?> alts,
  ) {
    for (final rawBlock in coordBlocks) {
      final inner = _stripCdata(rawBlock).trim();
      if (inner.isEmpty) continue;
      for (final token in inner.split(RegExp(r'\s+'))) {
        if (token.isEmpty) continue;
        final parts = token.split(',');
        if (parts.length < 2) continue;
        final lng = double.tryParse(parts[0].trim());
        final lat = double.tryParse(parts[1].trim());
        if (lat == null || lng == null || !lat.isFinite || !lonIsValid(lng) || lat.abs() > 90) {
          continue;
        }
        pts.add(toWgs84(lat, lng, sourceCoord));
        final ele = parts.length >= 3 ? double.tryParse(parts[2].trim()) : null;
        alts.add((ele != null && ele.isFinite) ? ele.clamp(-500.0, 12000.0) : null);
      }
    }
  }

  static ImportedTrack? _parseKml(
    String text, {
    required CoordSystem sourceCoord,
    required int maxPoints,
  }) {
    final pts = <GeoPoint>[];
    final alts = <double?>[];

    // 1. 优先提取 <LineString> 内的轨迹点，避免混入独立 <Point> POI 地标
    final lineBlocks = <String>[];
    for (final ls in _lineStringRe.allMatches(text)) {
      final body = ls.group(1) ?? '';
      for (final cm in _coordsRe.allMatches(body)) {
        lineBlocks.add(cm.group(1) ?? '');
      }
    }
    if (lineBlocks.isNotEmpty) {
      _appendCoordinatesFromFragments(lineBlocks, sourceCoord, pts, alts);
    }

    // 2. 若无 LineString 轨迹，尝试解析 Google Earth <gx:Track>/<gx:coord>
    if (pts.length < 2) {
      pts.clear();
      alts.clear();
      for (final gm in _gxCoordRe.allMatches(text)) {
        final lng = double.tryParse(gm.group(1)!);
        final lat = double.tryParse(gm.group(2)!);
        if (lat == null || lng == null || !lat.isFinite || !lonIsValid(lng) || lat.abs() > 90) {
          continue;
        }
        pts.add(toWgs84(lat, lng, sourceCoord));
        final eleStr = gm.group(3);
        final ele = eleStr != null ? double.tryParse(eleStr) : null;
        alts.add((ele != null && ele.isFinite) ? ele.clamp(-500.0, 12000.0) : null);
      }
    }

    // 3. 兜底：解析全局 <coordinates>
    if (pts.length < 2) {
      pts.clear();
      alts.clear();
      _appendCoordinatesFromFragments(
        [for (final cm in _coordsRe.allMatches(text)) cm.group(1) ?? ''],
        sourceCoord,
        pts,
        alts,
      );
    }

    if (pts.length < 2) return null;

    final normalizedAlts = _normalizeAltitudes(alts);
    final (thinnedPts, thinnedAlts) = _thinWithAltitudes(
      pts,
      normalizedAlts,
      maxPoints: maxPoints,
    );

    final name = _extractXmlName(_placemarkRe.firstMatch(text)?.group(1)) ??
        _extractXmlName(_docRe.firstMatch(text)?.group(1)) ??
        _extractXmlName(text) ??
        'KML 导入路线';

    return ImportedTrack(
      format: 'kml',
      name: name,
      points: List.unmodifiable(thinnedPts),
      altitudes: thinnedAlts == null ? null : List.unmodifiable(thinnedAlts),
    );
  }

  /// 对稀疏海拔序列做缺口线性插值与首尾邻近延拓；至少需要 2 个有效高程才保留序列。
  static List<double>? _normalizeAltitudes(List<double?> raw) {
    final validIdx = <int>[];
    for (var i = 0; i < raw.length; i++) {
      final v = raw[i];
      if (v != null && v.isFinite) validIdx.add(i);
    }
    if (validIdx.length < 2) return null;
    if (validIdx.length == raw.length) {
      return [for (final v in raw) v!];
    }

    final out = List<double>.filled(raw.length, raw[validIdx.first]!);
    for (var i = 0; i < validIdx.first; i++) {
      out[i] = raw[validIdx.first]!;
    }
    for (var k = 0; k < validIdx.length - 1; k++) {
      final aIdx = validIdx[k];
      final bIdx = validIdx[k + 1];
      final aVal = raw[aIdx]!;
      final bVal = raw[bIdx]!;
      out[aIdx] = aVal;
      final span = bIdx - aIdx;
      for (var i = aIdx + 1; i < bIdx; i++) {
        out[i] = aVal + (bVal - aVal) * ((i - aIdx) / span);
      }
    }
    final lastIdx = validIdx.last;
    final lastVal = raw[lastIdx]!;
    for (var i = lastIdx; i < raw.length; i++) {
      out[i] = lastVal;
    }
    return out;
  }

  static bool lonIsValid(double lng) => lng.isFinite && lng.abs() <= 180;

  static (List<GeoPoint>, List<double>?) _thinWithAltitudes(
    List<GeoPoint> pts,
    List<double>? alts, {
    required int maxPoints,
  }) {
    if (pts.length <= maxPoints || maxPoints < 2) return (pts, alts);
    final keptIdx = <int>[0];
    final step = (pts.length - 1) / (maxPoints - 1);
    for (var k = 1; k < maxPoints - 1; k++) {
      final idx = (k * step).round().clamp(1, pts.length - 2);
      if (idx != keptIdx.last) keptIdx.add(idx);
    }
    if (keptIdx.last != pts.length - 1) keptIdx.add(pts.length - 1);
    final outPts = [for (final i in keptIdx) pts[i]];
    final outAlts = alts == null ? null : [for (final i in keptIdx) alts[i]];
    return (outPts, outAlts);
  }

  static String? _extractXmlName(String? fragment) {
    if (fragment == null) return null;
    final m = _nameRe.firstMatch(fragment);
    if (m == null) return null;
    final decoded = _unescapeXml(_stripCdata(m.group(1) ?? '')).trim();
    return decoded.isEmpty ? null : decoded;
  }

  static String _stripCdata(String s) {
    final trimmed = s.trim();
    final cdataRe = RegExp(r'<!\[CDATA\[(.*?)\]\]>', dotAll: true);
    return trimmed.replaceAllMapped(cdataRe, (m) => m.group(1) ?? '');
  }

  static String _unescapeXml(String s) => s
      .replaceAll('&lt;', '<')
      .replaceAll('&gt;', '>')
      .replaceAll('&quot;', '"')
      .replaceAll('&apos;', "'")
      .replaceAll('&#39;', "'")
      .replaceAll('&amp;', '&');

  static String _escapeXml(String s) => s
      .replaceAll('&', '&amp;')
      .replaceAll('<', '&lt;')
      .replaceAll('>', '&gt;')
      .replaceAll('"', '&quot;')
      .replaceAll("'", '&apos;');

  /// 导出为标准 GPX 1.1 XML（UTF-8）。
  static String toGpx(MockRoute route, {double defaultAltitude = 35.0}) {
    final safeName = _escapeXml(route.name.trim().isEmpty ? 'Alter Ego 路线' : route.name.trim());
    final buf = StringBuffer()
      ..writeln('<?xml version="1.0" encoding="UTF-8"?>')
      ..writeln('<gpx version="1.1" creator="Alter Ego" xmlns="http://www.topografix.com/GPX/1/1">')
      ..writeln('  <metadata>')
      ..writeln('    <name>$safeName</name>')
      ..writeln('  </metadata>')
      ..writeln('  <trk>')
      ..writeln('    <name>$safeName</name>')
      ..writeln('    <trkseg>');
    final pts = route.loop && route.points.length > 2 && route.points.first != route.points.last
        ? [...route.points, route.points.first]
        : route.points;
    for (var i = 0; i < pts.length; i++) {
      final p = pts[i];
      final altIdx = i < route.points.length ? i : 0;
      final ele = (route.hasAltitudes && altIdx < route.altitudes!.length) ? route.altitudes![altIdx] : defaultAltitude;
      buf
        ..writeln('      <trkpt lat="${p.lat.toStringAsFixed(6)}" lon="${p.lng.toStringAsFixed(6)}">')
        ..writeln('        <ele>${ele.toStringAsFixed(1)}</ele>')
        ..writeln('      </trkpt>');
    }
    buf
      ..writeln('    </trkseg>')
      ..writeln('  </trk>')
      ..writeln('</gpx>');
    return buf.toString();
  }

  /// 导出为标准 KML 2.2 XML（UTF-8）。
  static String toKml(MockRoute route, {double defaultAltitude = 35.0}) {
    final safeName = _escapeXml(route.name.trim().isEmpty ? 'Alter Ego 路线' : route.name.trim());
    final pts = route.loop && route.points.length > 2 && route.points.first != route.points.last
        ? [...route.points, route.points.first]
        : route.points;
    final buf = StringBuffer()
      ..writeln('<?xml version="1.0" encoding="UTF-8"?>')
      ..writeln('<kml xmlns="http://www.opengis.net/kml/2.2">')
      ..writeln('  <Document>')
      ..writeln('    <name>$safeName</name>')
      ..writeln('    <Placemark>')
      ..writeln('      <name>$safeName</name>')
      ..writeln('      <LineString>')
      ..writeln('        <tessellate>1</tessellate>')
      ..writeln('        <coordinates>');
    for (var i = 0; i < pts.length; i++) {
      final p = pts[i];
      final altIdx = i < route.points.length ? i : 0;
      final ele = (route.hasAltitudes && altIdx < route.altitudes!.length) ? route.altitudes![altIdx] : defaultAltitude;
      buf.writeln('          ${p.lng.toStringAsFixed(6)},${p.lat.toStringAsFixed(6)},${ele.toStringAsFixed(1)}');
    }
    buf
      ..writeln('        </coordinates>')
      ..writeln('      </LineString>')
      ..writeln('    </Placemark>')
      ..writeln('  </Document>')
      ..writeln('</kml>');
    return buf.toString();
  }
}
