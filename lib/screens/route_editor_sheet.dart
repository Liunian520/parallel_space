import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';

import '../data/mock_locations.dart';
import '../models/location_models.dart';
import '../services/china_coord.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/gpx_kml_codec.dart';
import '../services/native_bridge.dart';
import '../services/road_routing_service.dart';
import '../state/location_store.dart';
import '../widgets/geo_canvas.dart';
import '../widgets/glass.dart';
import '../widgets/text_input_dialog.dart';

typedef RoadSnapper = Future<RoadSnapResult> Function(List<GeoPoint> waypoints, SpeedMode mode, bool loop);

/// 多点路线编辑：支持地图选点、OSRM 沿道路贴路、GPX/KML 导入导出与拟真物理设置。
class RouteEditorSheet extends StatefulWidget {
  const RouteEditorSheet({super.key, this.initial, this.roadSnapper});
  final MockRoute? initial;
  final RoadSnapper? roadSnapper;

  @override
  State<RouteEditorSheet> createState() => _RouteEditorSheetState();
}

class _RouteEditorSheetState extends State<RouteEditorSheet> {
  late final _name = TextEditingController(text: widget.initial?.name ?? '我的路线');
  late List<GeoPoint> _pts = [...?widget.initial?.points];
  late List<double>? _altitudes =
      widget.initial?.hasAltitudes == true ? List<double>.from(widget.initial!.altitudes!) : null;
  late bool _loop = widget.initial?.loop ?? false;
  late SpeedMode _speed = widget.initial?.speed ?? SpeedMode.walk;
  late bool _realisticPhysics = widget.initial?.realisticPhysics ?? true;
  late bool _roadSnapped = widget.initial?.roadSnapped ?? false;
  List<GeoPoint>? _preSnapPoints;
  bool _snapping = false;
  int _snapEpoch = 0;

  late GeoViewport _vp = _initialViewport();
  MapTileStyle _tileStyle = MapTileStyle.amapVector;
  GeoPoint? _myLocation;
  bool _locating = false;

  GeoViewport _initialViewport() {
    if (_pts.isEmpty) {
      return GeoViewport(GeoPoint(presetLocations.first.lat, presetLocations.first.lng), 0.05);
    }
    return _computeViewport(_pts);
  }

  static GeoViewport _computeViewport(List<GeoPoint> pts) {
    if (pts.isEmpty) {
      return GeoViewport(GeoPoint(presetLocations.first.lat, presetLocations.first.lng), 0.05);
    }
    if (pts.length == 1) return GeoViewport(pts.first, 0.03);
    var minLat = pts.first.lat, maxLat = pts.first.lat;
    var minLng = pts.first.lng, maxLng = pts.first.lng;
    for (final p in pts) {
      minLat = min(minLat, p.lat);
      maxLat = max(maxLat, p.lat);
      minLng = min(minLng, p.lng);
      maxLng = max(maxLng, p.lng);
    }
    final center = GeoPoint((minLat + maxLat) / 2, (minLng + maxLng) / 2);
    final rawSpan = max(maxLng - minLng, (maxLat - minLat) * 1.15) * 1.35;
    return GeoViewport(center, rawSpan.clamp(0.005, 180.0));
  }

  void _fitViewport(List<GeoPoint> pts) {
    if (pts.isEmpty) return;
    _vp = _computeViewport(pts);
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) _locate(silent: true);
    });
  }

  @override
  void dispose() {
    _name.dispose();
    super.dispose();
  }

  Future<void> _locate({required bool silent}) async {
    if (_locating) return;
    setState(() => _locating = true);
    final res = await NativeBridge.getCurrentLocation(requestPermission: !silent);
    if (!mounted) return;
    setState(() => _locating = false);
    if (res['r'] == 'ok') {
      final lat = (res['lat'] as num?)?.toDouble();
      final lng = (res['lng'] as num?)?.toDouble();
      if (lat != null && lng != null && lat.isFinite && lng.isFinite && lat.abs() <= 90 && lng.abs() <= 180) {
        final pt = GeoPoint(lat, lng);
        setState(() {
          _myLocation = pt;
          if (!silent || _pts.isEmpty) {
            _vp = GeoViewport(pt, 0.02);
          }
        });
      }
    }
  }

  Future<void> _snapToRoad() async {
    if (_snapping || _pts.length < 2) return;
    final epoch = ++_snapEpoch;
    setState(() => _snapping = true);
    final snapper = widget.roadSnapper;
    var amapKey = '';
    if (snapper == null) {
      try {
        amapKey = context.read<LocationStore>().amapWebKey;
      } catch (_) {}
    }
    final res = await (snapper != null
        ? snapper(List.of(_pts), _speed, _loop)
        : RoadRoutingService.snapToRoad(List.of(_pts), mode: _speed, loop: _loop, amapWebKey: amapKey));
    if (!mounted) return;
    setState(() => _snapping = false);
    if (epoch != _snapEpoch) return;
    if (!res.ok) {
      showGlassSnack(context, res.error ?? '贴路失败，请检查网络或调整途经点');
      return;
    }
    setState(() {
      _preSnapPoints ??= List.of(_pts);
      _pts = List.of(res.points);
      _altitudes = null;
      _roadSnapped = true;
      _fitViewport(_pts);
    });
    final km = RouteMath.totalLength(_pts, loop: _loop) / 1000;
    showGlassSnack(context, '已沿真实道路贴路：${_pts.length} 个点 · ${km.toStringAsFixed(2)} km');
  }

  void _restoreStraight() {
    final backup = _preSnapPoints;
    if (backup == null) return;
    setState(() {
      _snapEpoch++;
      _pts = List.of(backup);
      _preSnapPoints = null;
      _altitudes = null;
      _roadSnapped = false;
      _fitViewport(_pts);
    });
    showGlassSnack(context, '已恢复贴路前的手绘途经点');
  }

  void _reverseRoute() {
    if (_pts.length < 2) return;
    setState(() {
      _snapEpoch++;
      _pts = _pts.reversed.toList();
      if (_altitudes != null && _altitudes!.length == _pts.length) {
        _altitudes = _altitudes!.reversed.toList();
      }
      _preSnapPoints = null;
    });
    showGlassSnack(context, '已反转路线方向');
  }

  bool _applyImportedText(String raw, CoordSystem sourceCoord) {
    final track = GpxKmlCodec.parse(raw, sourceCoord: sourceCoord);
    if (track == null) return false;
    setState(() {
      _snapEpoch++;
      _pts = List.of(track.points);
      _altitudes = track.altitudes != null ? List<double>.from(track.altitudes!) : null;
      _preSnapPoints = null;
      _roadSnapped = false;
      if (track.suggestedSpeed != null) _speed = track.suggestedSpeed!;
      final curName = _name.text.trim();
      if ((curName.isEmpty || curName == '我的路线') && track.name.trim().isNotEmpty) {
        _name.text = track.name.trim();
      }
      _fitViewport(_pts);
    });
    final altTag = track.altitudes != null ? '（含海拔数据）' : '';
    showGlassSnack(context, '已导入 ${track.format.toUpperCase()} 轨迹：${track.points.length} 个点$altTag');
    return true;
  }

  Future<void> _showImportDialog() async {
    var sourceCoord = CoordSystem.wgs84;
    final pasteCtrl = TextEditingController();
    final res = await showDialog<({String raw, CoordSystem coord})?>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => AlertDialog(
          title: const Text('导入 GPX / KML 轨迹'),
          content: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                DropdownButtonFormField<CoordSystem>(
                  initialValue: sourceCoord,
                  decoration: const InputDecoration(labelText: '源文件坐标系', isDense: true),
                  items: [
                    for (final sys in CoordSystem.values) DropdownMenuItem(value: sys, child: Text(sys.label)),
                  ],
                  onChanged: (v) {
                    if (v != null) setDlg(() => sourceCoord = v);
                  },
                ),
                const SizedBox(height: 10),
                OutlinedButton.icon(
                  onPressed: () async {
                    final content = await NativeBridge.openFile(mimeTypes: const ['*/*']);
                    if (!ctx.mounted) return;
                    if (content != null && content.trim().isNotEmpty) {
                      Navigator.pop(ctx, (raw: content, coord: sourceCoord));
                    }
                  },
                  icon: const Icon(Icons.folder_open_rounded, size: 18),
                  label: const FittedBox(fit: BoxFit.scaleDown, child: Text('从手机选择 .gpx / .kml 文件')),
                ),
                const SizedBox(height: 10),
                TextField(
                  controller: pasteCtrl,
                  minLines: 3,
                  maxLines: 5,
                  decoration: const InputDecoration(
                    labelText: '或粘贴 GPX / KML 文本内容',
                    hintText: '<gpx>...</gpx> 或 <kml>...</kml>',
                    border: OutlineInputBorder(),
                  ),
                ),
              ],
            ),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('取消')),
            FilledButton(
              onPressed: () => Navigator.pop(ctx, (raw: pasteCtrl.text, coord: sourceCoord)),
              child: const Text('解析导入'),
            ),
          ],
        ),
      ),
    );
    disposeAfterDialog([pasteCtrl]);
    if (res == null || !mounted) return;
    if (res.raw.trim().isEmpty) {
      showGlassSnack(context, '请先选择文件或粘贴 GPX / KML 文本');
      return;
    }
    if (!_applyImportedText(res.raw, res.coord)) {
      showGlassSnack(context, '未识别到有效的 GPX / KML 轨迹（至少需 2 个坐标点）');
    }
  }

  MockRoute _buildDraftRoute(double defaultAlt) => MockRoute(
        id: widget.initial?.id ?? 'draft',
        name: _name.text.trim().isEmpty ? '我的路线' : _name.text.trim(),
        points: List.of(_pts),
        altitudes: (_altitudes != null && _altitudes!.length == _pts.length) ? List.of(_altitudes!) : null,
        loop: _loop,
        speed: _speed,
        realisticPhysics: _realisticPhysics,
        roadSnapped: _roadSnapped,
      );

  static String _safeFileBase(String rawName) {
    final cleaned = rawName.trim().replaceAll(RegExp(r'[\\/:*?"<>|]+'), '_');
    return cleaned.isEmpty ? 'alter_ego_route' : cleaned;
  }

  Future<void> _showExportDialog() async {
    if (_pts.length < 2) return;
    final defaultAlt = context.read<LocationStore>().altitude;
    final draft = _buildDraftRoute(defaultAlt);
    final base = _safeFileBase(draft.name);
    final choice = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('导出标准轨迹'),
        content: Text('当前路线共 ${draft.points.length} 个点（${(draft.lengthMeters / 1000).toStringAsFixed(2)} km）'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('取消')),
          TextButton(onPressed: () => Navigator.pop(ctx, 'copy_gpx'), child: const Text('复制 GPX')),
          TextButton(onPressed: () => Navigator.pop(ctx, 'share_gpx'), child: const Text('分享轨迹')),
          TextButton(onPressed: () => Navigator.pop(ctx, 'save_kml'), child: const Text('存为 .kml')),
          FilledButton(onPressed: () => Navigator.pop(ctx, 'save_gpx'), child: const Text('存为 .gpx')),
        ],
      ),
    );
    if (choice == null || !mounted) return;
    switch (choice) {
      case 'copy_gpx':
        await Clipboard.setData(ClipboardData(text: GpxKmlCodec.toGpx(draft, defaultAltitude: defaultAlt)));
        if (mounted) showGlassSnack(context, '已复制 GPX 轨迹文本到剪贴板');
      case 'share_gpx':
        final r = await NativeBridge.shareFile(
          '$base.gpx',
          GpxKmlCodec.toGpx(draft, defaultAltitude: defaultAlt),
          mimeType: 'application/gpx+xml',
        );
        if (mounted && r != 'ok') {
          showGlassSnack(context, '分享失败，可尝试保存或复制 GPX');
        }
      case 'save_gpx':
        final r = await NativeBridge.saveFile(
          '$base.gpx',
          GpxKmlCodec.toGpx(draft, defaultAltitude: defaultAlt),
          mimeType: 'application/gpx+xml',
        );
        if (!mounted) return;
        if (r == 'ok') {
          showGlassSnack(context, '已保存为 $base.gpx');
        } else if (r != 'cancelled') {
          showGlassSnack(context, '保存失败，可先复制 GPX 文本');
        }
      case 'save_kml':
        final r = await NativeBridge.saveFile(
          '$base.kml',
          GpxKmlCodec.toKml(draft, defaultAltitude: defaultAlt),
          mimeType: 'application/vnd.google-earth.kml+xml',
        );
        if (!mounted) return;
        if (r == 'ok') {
          showGlassSnack(context, '已保存为 $base.kml');
        } else if (r != 'cancelled') {
          showGlassSnack(context, '保存失败，可先复制 GPX 文本');
        }
    }
  }

  void _onMapTap(GeoPoint p) {
    final defaultAlt = context.read<LocationStore>().altitude;
    setState(() {
      _snapEpoch++;
      _pts.add(p);
      if (_altitudes != null && _altitudes!.length == _pts.length - 1) {
        _altitudes!.add(defaultAlt);
      } else {
        _altitudes = null;
      }
      _preSnapPoints = null;
      _roadSnapped = false;
    });
  }

  void _undoPoint() {
    if (_pts.isEmpty) return;
    setState(() {
      _snapEpoch++;
      _pts.removeLast();
      if (_altitudes != null && _altitudes!.length > _pts.length) {
        _altitudes!.removeLast();
      }
      _preSnapPoints = null;
      _roadSnapped = false;
    });
  }

  void _clearPoints() {
    if (_pts.isEmpty) return;
    setState(() {
      _snapEpoch++;
      _pts.clear();
      _altitudes = null;
      _preSnapPoints = null;
      _roadSnapped = false;
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final km = RouteMath.totalLength(_pts, loop: _loop) / 1000;
    final h = (MediaQuery.sizeOf(context).height * 0.32).clamp(150.0, 320.0);
    final hasAlts = _altitudes != null && _altitudes!.length == _pts.length;
    return GlassSheet(
      scrollable: true,
      child: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Expanded(child: Text(widget.initial == null ? '新建路线' : '编辑路线', style: tt.titleLarge)),
          IconButton(
            tooltip: '切换地图底图',
            onPressed: () => setState(() => _tileStyle = _tileStyle.next),
            icon: const Icon(Icons.layers_rounded),
          ),
          IconButton(tooltip: '撤销', onPressed: _pts.isEmpty ? null : _undoPoint, icon: const Icon(Icons.undo_rounded)),
          IconButton(
              tooltip: '清空', onPressed: _pts.isEmpty ? null : _clearPoints, icon: const Icon(Icons.delete_sweep_rounded)),
        ]),
        Text('点击地图依次添加途经点（至少 2 个），拖动平移，双指或按钮缩放',
            style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant)),
        const SizedBox(height: 8),
        SizedBox(
          height: 36,
          child: ListView(scrollDirection: Axis.horizontal, children: [
            for (final p in chinaPresetLocations)
              Padding(
                padding: const EdgeInsets.only(right: 6),
                child: ActionChip(
                  visualDensity: VisualDensity.compact,
                  label: Text(p.name),
                  onPressed: () => setState(() => _vp = GeoViewport(GeoPoint(p.lat, p.lng), 0.05)),
                ),
              ),
          ]),
        ),
        const SizedBox(height: 8),
        SizedBox(
          height: h,
          child: Stack(children: [
            Positioned.fill(
              child: GeoCanvas(
                viewport: _vp,
                onViewport: (v) => setState(() => _vp = v),
                route: List.unmodifiable(_pts),
                myLocation: _myLocation,
                tileStyle: _tileStyle,
                loop: _loop,
                onTap: _onMapTap,
              ),
            ),
            Positioned(
              right: 8,
              top: 8,
              child: ZoomButtons(viewport: _vp, onViewport: (v) => setState(() => _vp = v)),
            ),
            Positioned(
              left: 8,
              bottom: 8,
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
                  onPressed: _locating ? null : () => _locate(silent: false),
                  icon: _locating
                      ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.gps_fixed_rounded, size: 15),
                  label: const Text('回真机', maxLines: 1, overflow: TextOverflow.ellipsis),
                ),
              ),
            ),
          ]),
        ),
        const SizedBox(height: 8),
        Wrap(
          spacing: 8,
          runSpacing: 6,
          children: [
            FilledButton.tonalIcon(
              onPressed: (_pts.length < 2 || _snapping) ? null : _snapToRoad,
              icon: _snapping
                  ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                  : const Icon(Icons.alt_route_rounded, size: 18),
              label: Text(_snapping ? '贴路规划中…' : '沿道路贴路'),
            ),
            if (_preSnapPoints != null)
              OutlinedButton.icon(
                onPressed: _restoreStraight,
                icon: const Icon(Icons.undo_rounded, size: 18),
                label: const Text('恢复直线'),
              ),
            OutlinedButton.icon(
              onPressed: _pts.length < 2 ? null : _reverseRoute,
              icon: const Icon(Icons.swap_horiz_rounded, size: 18),
              label: const Text('反转路线'),
            ),
            OutlinedButton.icon(
              onPressed: _showImportDialog,
              icon: const Icon(Icons.file_upload_outlined, size: 18),
              label: const Text('导入 GPX/KML'),
            ),
            OutlinedButton.icon(
              onPressed: _pts.length < 2 ? null : _showExportDialog,
              icon: const Icon(Icons.file_download_outlined, size: 18),
              label: const Text('导出 GPX'),
            ),
          ],
        ),
        const SizedBox(height: 8),
        Text(
          '${_pts.length} 个点 · ${km.toStringAsFixed(2)} km'
          '${_roadSnapped ? ' · 已贴路' : ''}'
          '${hasAlts ? ' · 含海拔' : ''}',
          style: tt.titleSmall,
        ),
        const SizedBox(height: 8),
        TextField(
          controller: _name,
          maxLength: 24,
          decoration: const InputDecoration(labelText: '路线名称', isDense: true, counterText: ''),
        ),
        const SizedBox(height: 10),
        SizedBox(
          width: double.infinity,
          child: SegmentedButton<SpeedMode>(
            showSelectedIcon: false,
            segments: [
              for (final m in SpeedMode.values)
                ButtonSegment(value: m, label: FittedBox(fit: BoxFit.scaleDown, child: Text(m.label))),
            ],
            selected: {_speed},
            onSelectionChanged: (v) => setState(() => _speed = v.first),
          ),
        ),
        const SizedBox(height: 8),
        Wrap(
          spacing: 8,
          runSpacing: 6,
          children: [
            FilterChip(label: const Text('循环'), selected: _loop, onSelected: (v) => setState(() => _loop = v)),
            FilterChip(
              label: const Text('拟真变速'),
              selected: _realisticPhysics,
              onSelected: (v) => setState(() => _realisticPhysics = v),
            ),
          ],
        ),
        Padding(
          padding: const EdgeInsets.only(top: 4),
          child: Text(
            _realisticPhysics ? '拟真变速已开启：遇弯道自动减速，直道叠加自然速度波动' : '已切换为恒定速度模拟',
            style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
          ),
        ),
        const SizedBox(height: 14),
        SizedBox(
          width: double.infinity,
          child: FilledButton(
            style: FilledButton.styleFrom(
              padding: const EdgeInsets.symmetric(vertical: 16),
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
            ),
            onPressed: _pts.length < 2
                ? null
                : () {
                    final r = context.read<LocationStore>().saveRoute(
                          id: widget.initial?.id,
                          name: _name.text,
                          points: List.of(_pts),
                          altitudes: hasAlts ? List.of(_altitudes!) : null,
                          loop: _loop,
                          speed: _speed,
                          realisticPhysics: _realisticPhysics,
                          roadSnapped: _roadSnapped,
                        );
                    Navigator.pop(context, r);
                  },
            child: Text(_pts.length < 2 ? '至少添加 2 个点' : '保存路线'),
          ),
        ),
      ]),
    );
  }
}
