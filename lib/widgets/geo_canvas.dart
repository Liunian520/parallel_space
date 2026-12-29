import 'dart:collection';
import 'dart:io';
import 'dart:math';
import 'dart:ui' as ui;

import 'package:flutter/foundation.dart';
import 'package:flutter/gestures.dart';
import 'package:flutter/material.dart';
import 'package:http/http.dart' as http;

import '../data/mock_locations.dart';
import '../models/location_models.dart';
import '../services/china_coord.dart';

/// 地图底图风格（支持高德中文矢量图 / 卫星图 / 离线经纬网格）。
enum MapTileStyle {
  amapVector('标准地图'),
  amapSatellite('卫星图'),
  gridOnly('离线网格');

  const MapTileStyle(this.label);
  final String label;

  MapTileStyle get next => switch (this) {
        MapTileStyle.amapVector => MapTileStyle.amapSatellite,
        MapTileStyle.amapSatellite => MapTileStyle.gridOnly,
        MapTileStyle.gridOnly => MapTileStyle.amapVector,
      };
}

/// 高德中文瓦片内存 LRU 缓存（离线、异常或测试环境下静默降级到经纬网格）。
class AmapTileCache {
  AmapTileCache._();

  static const int _maxEntries = 96;
  static const int _maxInFlight = 8;
  static final LinkedHashMap<String, ui.Image> _images = LinkedHashMap();
  static final Set<String> _inFlight = {};
  static final Set<String> _failed = {};

  @visibleForTesting
  static bool? debugAllowNetwork;

  static bool get _networkAllowed {
    if (debugAllowNetwork != null) return debugAllowNetwork!;
    if (kIsWeb) return false;
    try {
      if (Platform.environment.containsKey('FLUTTER_TEST')) return false;
    } catch (_) {}
    return true;
  }

  static String _urlFor(MapTileStyle style, int z, int x, int y, {bool labelOverlay = false}) {
    final hostIdx = ((x + y).abs() % 4) + 1;
    if (style == MapTileStyle.amapSatellite) {
      if (labelOverlay) {
        return 'https://webst0$hostIdx.is.autonavi.com/appmaptile?style=8&x=$x&y=$y&z=$z';
      }
      return 'https://webst0$hostIdx.is.autonavi.com/appmaptile?style=6&x=$x&y=$y&z=$z';
    }
    return 'https://webrd0$hostIdx.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x=$x&y=$y&z=$z';
  }

  static ui.Image? getTile(
    MapTileStyle style,
    int z,
    int x,
    int y, {
    bool labelOverlay = false,
    VoidCallback? onLoaded,
  }) {
    if (style == MapTileStyle.gridOnly) return null;
    final key = '${style.name}_${labelOverlay ? 'L' : 'B'}_${z}_${x}_$y';
    final cached = _images.remove(key);
    if (cached != null) {
      _images[key] = cached;
      return cached;
    }
    if (!_networkAllowed || _inFlight.contains(key) || _failed.contains(key) || _inFlight.length >= _maxInFlight) {
      return null;
    }
    _inFlight.add(key);
    final url = _urlFor(style, z, x, y, labelOverlay: labelOverlay);
    _fetch(key, url, onLoaded);
    return null;
  }

  static Future<void> _fetch(String key, String url, VoidCallback? onLoaded) async {
    try {
      final resp = await http
          .get(Uri.parse(url), headers: const {'User-Agent': 'AlterEgo/1.3'})
          .timeout(const Duration(seconds: 5));
      if (resp.statusCode == 200 && resp.bodyBytes.isNotEmpty) {
        final codec = await ui.instantiateImageCodec(resp.bodyBytes);
        final frame = await codec.getNextFrame();
        if (_images.length >= _maxEntries) {
          final oldestKey = _images.keys.first;
          _images.remove(oldestKey)?.dispose();
        }
        _images[key] = frame.image;
        onLoaded?.call();
      } else {
        _failed.add(key);
      }
    } catch (_) {
      _failed.add(key);
    } finally {
      _inFlight.remove(key);
    }
  }
}

/// 视口：中心点 + 横向经度跨度（WGS-84 存储）。
class GeoViewport {
  const GeoViewport(this.center, this.span);
  final GeoPoint center;
  final double span; // 视口宽度对应的经度跨度（度）

  static const minSpan = 0.001, maxSpan = 360.0;

  GeoViewport copyWith({GeoPoint? center, double? span}) {
    final sp = (span ?? this.span).clamp(minSpan, maxSpan);
    final c = center ?? this.center;
    var lng = c.lng;
    while (lng > 180) {
      lng -= 360;
    }
    while (lng < -180) {
      lng += 360;
    }
    return GeoViewport(GeoPoint(c.lat.clamp(-85.0, 85.0), lng), sp);
  }

  double degPerPx(Size s) => span / max(1.0, s.width);

  Offset toPx(GeoPoint p, Size s, {bool gcjMercator = false}) {
    if (gcjMercator) {
      final z = zoomForSpan(span, s.width);
      final cGcj = wgs84ToGcj02(center.lat, center.lng);
      final pGcj = wgs84ToGcj02(p.lat, p.lng);
      final (cx, cy) = latLngToWorldPx(cGcj.lat, cGcj.lng, z);
      final (px, py) = latLngToWorldPx(pGcj.lat, pGcj.lng, z);
      return Offset(s.width / 2 + (px - cx), s.height / 2 + (py - cy));
    }
    final k = degPerPx(s);
    var dLng = p.lng - center.lng;
    if (dLng > 180) dLng -= 360;
    if (dLng < -180) dLng += 360;
    return Offset(s.width / 2 + dLng / k, s.height / 2 - (p.lat - center.lat) / k);
  }

  GeoPoint toGeo(Offset o, Size s, {bool gcjMercator = false}) {
    if (gcjMercator) {
      final z = zoomForSpan(span, s.width);
      final cGcj = wgs84ToGcj02(center.lat, center.lng);
      final (cx, cy) = latLngToWorldPx(cGcj.lat, cGcj.lng, z);
      final gcj = worldPxToLatLng(cx + (o.dx - s.width / 2), cy + (o.dy - s.height / 2), z);
      return gcj02ToWgs84(gcj.lat, gcj.lng);
    }
    final k = degPerPx(s);
    var lng = center.lng + (o.dx - s.width / 2) * k;
    if (lng > 180) lng -= 360;
    if (lng < -180) lng += 360;
    final lat = (center.lat - (o.dy - s.height / 2) * k).clamp(-90.0, 90.0);
    return GeoPoint(lat, lng);
  }

  /// 根据跨度选择网格步长。
  static double gridStep(double span) {
    const steps = [90.0, 30, 10, 5, 2, 1, 0.5, 0.2, 0.1, 0.05, 0.02, 0.01, 0.005, 0.002, 0.001, 0.0005, 0.0002];
    for (final s in steps) {
      if (span / s >= 3) return s.toDouble();
    }
    return steps.last.toDouble();
  }
}

/// 可拖动/缩放的中国高德底图 + 经纬度网格。点击回调 [onTap]。
class GeoCanvas extends StatefulWidget {
  const GeoCanvas({
    super.key,
    required this.viewport,
    required this.onViewport,
    this.onViewportEnd,
    this.onTap,
    this.pin,
    this.myLocation,
    this.centerCrosshair = false,
    this.route = const [],
    this.loop = false,
    this.marker,
    this.tileStyle = MapTileStyle.amapVector,
    this.showTiles = true,
  });

  final GeoViewport viewport;
  final ValueChanged<GeoViewport> onViewport;
  final VoidCallback? onViewportEnd;
  final ValueChanged<GeoPoint>? onTap;
  final GeoPoint? pin;
  final GeoPoint? myLocation; // 当前真实定位蓝点
  final bool centerCrosshair;
  final List<GeoPoint> route;
  final bool loop;
  final GeoPoint? marker; // 回放中的当前位置
  final MapTileStyle tileStyle;
  final bool showTiles;

  @override
  State<GeoCanvas> createState() => _GeoCanvasState();
}

class _GeoCanvasState extends State<GeoCanvas> {
  GeoViewport? _start;
  Offset _focal = Offset.zero;
  int _tileRevision = 0;

  bool get _useGcjMercator => widget.showTiles && widget.tileStyle != MapTileStyle.gridOnly;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final gcjMercator = _useGcjMercator;
    return LayoutBuilder(builder: (context, box) {
      final size = box.biggest;
      return RawGestureDetector(
        behavior: HitTestBehavior.opaque,
        gestures: <Type, GestureRecognizerFactory>{
          if (widget.onTap != null)
            TapGestureRecognizer: GestureRecognizerFactoryWithHandlers<TapGestureRecognizer>(
              () => TapGestureRecognizer(debugOwner: this),
              (TapGestureRecognizer instance) {
                instance.onTapUp = (d) =>
                    widget.onTap!(widget.viewport.toGeo(d.localPosition, size, gcjMercator: gcjMercator));
              },
            ),
          ScaleGestureRecognizer: GestureRecognizerFactoryWithHandlers<ScaleGestureRecognizer>(
            () => ScaleGestureRecognizer(debugOwner: this),
            (ScaleGestureRecognizer instance) {
              // 使用较小的 pan slop（8px < 列表垂直滚动 18px），确保在 ListView / 底部弹窗内
              // 任意方向拖动地图时稳定抢占手势竞技场，同时小幅误触仍可响应点击选点。
              instance
                ..gestureSettings = const DeviceGestureSettings(touchSlop: 4.0)
                ..onStart = (d) {
                  _start = widget.viewport;
                  _focal = d.localFocalPoint;
                }
                ..onUpdate = (d) {
                  final st = _start;
                  if (st == null) return;
                  final span = (st.span / d.scale).clamp(GeoViewport.minSpan, GeoViewport.maxSpan);
                  final anchor = st.toGeo(_focal, size, gcjMercator: gcjMercator);
                  final tmp = GeoViewport(anchor, span);
                  final shifted = tmp.toGeo(
                    Offset(size.width - d.localFocalPoint.dx, size.height - d.localFocalPoint.dy),
                    size,
                    gcjMercator: gcjMercator,
                  );
                  widget.onViewport(st.copyWith(center: shifted, span: span));
                }
                ..onEnd = (_) {
                  _start = null;
                  widget.onViewportEnd?.call();
                };
            },
          ),
        },
        child: ClipRRect(
          borderRadius: BorderRadius.circular(20),
          child: CustomPaint(
            size: size,
            painter: _GeoPainter(
              s,
              widget.viewport,
              widget.pin,
              widget.myLocation,
              widget.centerCrosshair,
              widget.route,
              widget.loop,
              widget.marker,
              widget.tileStyle,
              widget.showTiles,
              _tileRevision,
              () {
                if (mounted) setState(() => _tileRevision++);
              },
            ),
          ),
        ),
      );
    });
  }
}

class _GeoPainter extends CustomPainter {
  _GeoPainter(
    this.s,
    this.vp,
    this.pin,
    this.myLocation,
    this.centerCrosshair,
    this.route,
    this.loop,
    this.marker,
    this.tileStyle,
    this.showTiles,
    this.tileRevision,
    this.onTileLoaded,
  );

  final ColorScheme s;
  final GeoViewport vp;
  final GeoPoint? pin;
  final GeoPoint? myLocation;
  final bool centerCrosshair;
  final List<GeoPoint> route;
  final bool loop;
  final GeoPoint? marker;
  final MapTileStyle tileStyle;
  final bool showTiles;
  final int tileRevision;
  final VoidCallback onTileLoaded;

  @override
  void paint(Canvas canvas, Size size) {
    final gcjMercator = showTiles && tileStyle != MapTileStyle.gridOnly;

    // 1. 底层背景与经纬网格（离线/加载中兜底）
    canvas.drawRect(
      Offset.zero & size,
      Paint()
        ..shader = LinearGradient(
          colors: [s.primaryContainer, s.tertiaryContainer],
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
        ).createShader(Offset.zero & size),
    );

    final step = GeoViewport.gridStep(vp.span);
    final tl = vp.toGeo(Offset.zero, size, gcjMercator: false);
    final br = vp.toGeo(Offset(size.width, size.height), size, gcjMercator: false);
    final line = Paint()..color = s.onPrimaryContainer.withValues(alpha: 0.13);
    final label = TextPainter(textDirection: TextDirection.ltr);
    String fmt(double v) => step >= 1 ? v.toStringAsFixed(0) : v.toStringAsFixed((-log(step) / ln10).ceil());

    final halfLng = vp.span / 2;
    for (var lng = ((vp.center.lng - halfLng) / step).floor() * step; lng <= vp.center.lng + halfLng; lng += step) {
      final x = vp.toPx(GeoPoint(vp.center.lat, lng), size, gcjMercator: false).dx;
      canvas.drawLine(Offset(x, 0), Offset(x, size.height), line..strokeWidth = lng.abs() < 1e-9 ? 2 : 1);
      label
        ..text = TextSpan(text: fmt(lng), style: TextStyle(fontSize: 9, color: s.onPrimaryContainer.withValues(alpha: 0.45)))
        ..layout();
      label.paint(canvas, Offset(x + 2, size.height - 12));
    }
    for (var lat = (br.lat / step).floor() * step; lat <= tl.lat; lat += step) {
      final y = vp.toPx(GeoPoint(lat, vp.center.lng), size, gcjMercator: false).dy;
      canvas.drawLine(Offset(0, y), Offset(size.width, y), line..strokeWidth = lat.abs() < 1e-9 ? 2 : 1);
      label
        ..text = TextSpan(text: fmt(lat), style: TextStyle(fontSize: 9, color: s.onPrimaryContainer.withValues(alpha: 0.45)))
        ..layout();
      label.paint(canvas, Offset(2, y + 1));
    }

    // 2. 高德中文地图瓦片层（GCJ-02 Web Mercator 精准对齐）
    var hasAnyTile = false;
    if (gcjMercator) {
      hasAnyTile = _paintTiles(canvas, size);
    }

    // 3. 预设城市圆点（仅离线网格或缩得很远时显示，避免遮挡真实底图街道文字）
    if (!hasAnyTile || vp.span > 10) {
      final dot = Paint()..color = s.primary.withValues(alpha: 0.65);
      for (final c in presetLocations) {
        final o = vp.toPx(GeoPoint(c.lat, c.lng), size, gcjMercator: gcjMercator);
        if (!(Offset.zero & size).inflate(20).contains(o)) continue;
        canvas.drawCircle(o, 3, dot);
        if (vp.span < 60) {
          label
            ..text = TextSpan(
              text: c.name,
              style: TextStyle(
                fontSize: 10,
                color: hasAnyTile ? Colors.black87 : s.onPrimaryContainer.withValues(alpha: 0.78),
                fontWeight: FontWeight.w600,
              ),
            )
            ..layout();
          label.paint(canvas, o + const Offset(5, -6));
        }
      }
    }

    // 4. 路线
    if (route.isNotEmpty) {
      final pts = [for (final p in route) vp.toPx(p, size, gcjMercator: gcjMercator)];
      final path = Path()..moveTo(pts.first.dx, pts.first.dy);
      for (final p in pts.skip(1)) {
        path.lineTo(p.dx, p.dy);
      }
      if (loop && pts.length > 2) path.close();
      canvas.drawPath(
        path,
        Paint()
          ..color = s.primary
          ..style = PaintingStyle.stroke
          ..strokeWidth = 3.5
          ..strokeJoin = StrokeJoin.round
          ..strokeCap = StrokeCap.round,
      );
      if (pts.length <= 24) {
        for (var i = 0; i < pts.length; i++) {
          canvas.drawCircle(pts[i], 9, Paint()..color = i == 0 ? s.tertiary : s.primary);
          label
            ..text = TextSpan(text: '${i + 1}', style: TextStyle(fontSize: 10, color: s.onPrimary, fontWeight: FontWeight.w700))
            ..layout();
          label.paint(canvas, pts[i] - Offset(label.width / 2, label.height / 2));
        }
      } else {
        void drawEndBadge(Offset pos, String txt, Color bg) {
          canvas.drawCircle(pos, 10, Paint()..color = bg);
          label
            ..text = TextSpan(text: txt, style: TextStyle(fontSize: 10, color: Colors.white, fontWeight: FontWeight.w700))
            ..layout();
          label.paint(canvas, pos - Offset(label.width / 2, label.height / 2));
        }

        drawEndBadge(pts.first, '起', s.tertiary);
        if (!loop && RouteMath.distance(route.first, route.last) > 8.0) {
          drawEndBadge(pts.last, '终', s.error);
        }
      }
    }

    // 5. 当前真实定位蓝点
    if (myLocation != null) {
      final o = vp.toPx(myLocation!, size, gcjMercator: gcjMercator);
      canvas.drawCircle(o, 15, Paint()..color = const Color(0xFF2563EB).withValues(alpha: 0.22));
      canvas.drawCircle(o, 6, Paint()..color = const Color(0xFF2563EB));
      canvas.drawCircle(
        o,
        6,
        Paint()
          ..color = Colors.white
          ..style = PaintingStyle.stroke
          ..strokeWidth = 2,
      );
    }

    void drawPin(GeoPoint p, Color c) {
      final o = vp.toPx(p, size, gcjMercator: gcjMercator);
      canvas.drawCircle(o, 14, Paint()..color = c.withValues(alpha: 0.2));
      canvas.drawCircle(o, 6, Paint()..color = c);
      canvas.drawCircle(
        o,
        6,
        Paint()
          ..color = Colors.white
          ..style = PaintingStyle.stroke
          ..strokeWidth = 2,
      );
    }

    if (pin != null) drawPin(pin!, s.error);
    if (marker != null) drawPin(marker!, s.tertiary);

    // 6. 居中十字准星（拖动选点模式）
    if (centerCrosshair) {
      final c = Offset(size.width / 2, size.height / 2);
      final crossPaint = Paint()
        ..color = s.error.withValues(alpha: 0.7)
        ..strokeWidth = 1.4;
      canvas.drawLine(c - const Offset(16, 0), c - const Offset(6, 0), crossPaint);
      canvas.drawLine(c + const Offset(6, 0), c + const Offset(16, 0), crossPaint);
      canvas.drawLine(c - const Offset(0, 16), c - const Offset(0, 6), crossPaint);
      canvas.drawLine(c + const Offset(0, 6), c + const Offset(0, 16), crossPaint);
      canvas.drawCircle(c, 16, Paint()..color = s.error.withValues(alpha: 0.14));
      canvas.drawCircle(c, 5.5, Paint()..color = s.error);
      canvas.drawCircle(
        c,
        5.5,
        Paint()
          ..color = Colors.white
          ..style = PaintingStyle.stroke
          ..strokeWidth = 2,
      );
    }
  }

  bool _paintTiles(Canvas canvas, Size size) {
    final z = zoomForSpan(vp.span, size.width);
    final tz = z.round().clamp(3, 18);
    final maxTile = 1 << tz;
    final scaleRatio = pow(2.0, z - tz).toDouble();
    final tilePx = 256.0 * scaleRatio;

    final cGcj = wgs84ToGcj02(vp.center.lat, vp.center.lng);
    final (cx, cy) = latLngToWorldPx(cGcj.lat, cGcj.lng, z);
    final leftWorld = cx - size.width / 2;
    final topWorld = cy - size.height / 2;

    final minTx = (leftWorld / tilePx).floor();
    final maxTx = ((leftWorld + size.width) / tilePx).floor();
    final minTy = (topWorld / tilePx).floor().clamp(0, maxTile - 1);
    final maxTy = ((topWorld + size.height) / tilePx).floor().clamp(0, maxTile - 1);

    // 防止极端视口请求过多瓦片
    if ((maxTx - minTx + 1) * (maxTy - minTy + 1) > 48) return false;

    final paint = Paint()..filterQuality = FilterQuality.medium;
    var painted = false;
    for (var ty = minTy; ty <= maxTy; ty++) {
      for (var tx = minTx; tx <= maxTx; tx++) {
        final wrappedTx = ((tx % maxTile) + maxTile) % maxTile;
        final dst = Rect.fromLTWH(
          tx * tilePx - leftWorld,
          ty * tilePx - topWorld,
          tilePx + 0.6,
          tilePx + 0.6,
        );
        final baseImg = AmapTileCache.getTile(tileStyle, tz, wrappedTx, ty, onLoaded: onTileLoaded);
        if (baseImg != null) {
          painted = true;
          final src = Rect.fromLTWH(0, 0, baseImg.width.toDouble(), baseImg.height.toDouble());
          canvas.drawImageRect(baseImg, src, dst, paint);
        }
        if (tileStyle == MapTileStyle.amapSatellite) {
          final labelImg = AmapTileCache.getTile(tileStyle, tz, wrappedTx, ty, labelOverlay: true, onLoaded: onTileLoaded);
          if (labelImg != null) {
            final src = Rect.fromLTWH(0, 0, labelImg.width.toDouble(), labelImg.height.toDouble());
            canvas.drawImageRect(labelImg, src, dst, paint);
          }
        }
      }
    }
    return painted;
  }

  @override
  bool shouldRepaint(covariant _GeoPainter o) =>
      o.vp != vp ||
      o.pin != pin ||
      o.myLocation != myLocation ||
      o.centerCrosshair != centerCrosshair ||
      o.route != route ||
      o.loop != loop ||
      o.marker != marker ||
      o.tileStyle != tileStyle ||
      o.showTiles != showTiles ||
      o.tileRevision != tileRevision ||
      o.s != s;
}

/// 缩放按钮组。
class ZoomButtons extends StatelessWidget {
  const ZoomButtons({super.key, required this.viewport, required this.onViewport});
  final GeoViewport viewport;
  final ValueChanged<GeoViewport> onViewport;

  @override
  Widget build(BuildContext context) {
    return Column(mainAxisSize: MainAxisSize.min, children: [
      IconButton.filledTonal(
        tooltip: '放大',
        onPressed: () => onViewport(viewport.copyWith(span: viewport.span / 2.5)),
        icon: const Icon(Icons.add_rounded),
      ),
      IconButton.filledTonal(
        tooltip: '缩小',
        onPressed: () => onViewport(viewport.copyWith(span: viewport.span * 2.5)),
        icon: const Icon(Icons.remove_rounded),
      ),
    ]);
  }
}
