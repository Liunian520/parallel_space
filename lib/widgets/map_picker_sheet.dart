import 'dart:async';

import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../data/mock_locations.dart';
import '../models/location_models.dart';
import '../services/china_coord.dart';
import '../services/china_geo_service.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../state/location_store.dart';
import 'geo_canvas.dart';
import 'glass.dart';

/// 地图选点返回结果（标准 WGS-84 坐标 + 解析后的中文地名）。
class PickedLocation {
  const PickedLocation(this.point, this.name);
  final GeoPoint point;
  final String name;
}

/// 弹出中国地图选点面板（默认自动定位到当前真实位置附近，支持搜索、图层切换、三坐标系与方向微调）。
Future<PickedLocation?> showChinaMapPickerSheet(
  BuildContext context, {
  required GeoPoint initial,
  String? initialName,
  bool autoLocate = true,
}) {
  return showModalBottomSheet<PickedLocation>(
    context: context,
    isScrollControlled: true,
    backgroundColor: Colors.transparent,
    builder: (_) => _ChinaMapPickerSheet(
      initial: initial,
      initialName: initialName,
      autoLocate: autoLocate,
    ),
  );
}

/// 兼容历史接口的单点选点面板（默认定位到当前位置附近，返回 GeoPoint）。
class PointPickerSheet extends StatelessWidget {
  const PointPickerSheet({
    super.key,
    required this.initial,
    this.initialName,
    this.autoLocate = true,
  });

  final GeoPoint initial;
  final String? initialName;
  final bool autoLocate;

  @override
  Widget build(BuildContext context) {
    return _ChinaMapPickerSheet(
      initial: initial,
      initialName: initialName,
      autoLocate: autoLocate,
      popGeoPointOnly: true,
    );
  }
}

class _ChinaMapPickerSheet extends StatefulWidget {
  const _ChinaMapPickerSheet({
    required this.initial,
    this.initialName,
    this.autoLocate = true,
    this.popGeoPointOnly = false,
  });

  final GeoPoint initial;
  final String? initialName;
  final bool autoLocate;
  final bool popGeoPointOnly;

  @override
  State<_ChinaMapPickerSheet> createState() => _ChinaMapPickerSheetState();
}

class _ChinaMapPickerSheetState extends State<_ChinaMapPickerSheet> {
  static const _nudgeSteps = [10.0, 50.0, 200.0];

  late GeoPoint _selected = widget.initial;
  late GeoViewport _vp = GeoViewport(widget.initial, 0.02);
  late String _addressName = _fallbackName(widget.initial, widget.initialName);

  final TextEditingController _searchCtrl = TextEditingController();
  GeoPoint? _myLocation;
  GeoPoint? _resolvedAddressPoint;
  bool _locating = false;
  bool _searching = false;
  bool _userInteracted = false;
  MapTileStyle _tileStyle = MapTileStyle.amapVector;
  CoordSystem _coordSys = CoordSystem.wgs84;
  int _nudgeIdx = 0;
  List<_SearchCandidate> _searchResults = const [];
  Timer? _geoDebounce;
  int _geoSeq = 0;

  @override
  void initState() {
    super.initState();
    _resolvedAddressPoint = widget.initial;
    if (widget.autoLocate) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _locateMe(initialAuto: true);
      });
    }
  }

  @override
  void dispose() {
    _geoDebounce?.cancel();
    _searchCtrl.dispose();
    super.dispose();
  }

  String _readAmapKey() {
    try {
      return context.read<LocationStore>().amapWebKey;
    } catch (_) {
      return '';
    }
  }

  static String _fallbackName(GeoPoint p, String? preferred) {
    final clean = preferred?.trim() ?? '';
    if (clean.isNotEmpty) return clean;
    return nearestPresetLocation(p.lat, p.lng, maxKm: 30)?.name ?? '地图选点';
  }

  Future<void> _locateMe({bool initialAuto = false}) async {
    if (_locating) return;
    setState(() => _locating = true);
    final res = await NativeBridge.getCurrentLocation(requestPermission: true);
    if (!mounted) return;
    setState(() => _locating = false);

    if (res['r'] == 'ok') {
      final lat = (res['lat'] as num?)?.toDouble();
      final lng = (res['lng'] as num?)?.toDouble();
      if (lat != null && lng != null && lat.isFinite && lng.isFinite && lat.abs() <= 90 && lng.abs() <= 180) {
        final realPt = GeoPoint(lat, lng);
        setState(() {
          _myLocation = realPt;
          if (!initialAuto || !_userInteracted) {
            _selected = realPt;
            _vp = GeoViewport(realPt, 0.015);
            if (_resolvedAddressPoint == null || RouteMath.distance(_resolvedAddressPoint!, realPt) > 50.0) {
              _addressName = '地图选点（解析中…）';
            }
          }
        });
        if (!initialAuto || !_userInteracted) {
          _resolveAddress(realPt);
        }
      }
      return;
    }

    if (!initialAuto) {
      final msg = res['r'] == 'need_permission' ? '请授予位置权限以定位到当前位置' : '暂未获取到当前真实位置，可搜索中国城市或手动选点';
      showGlassSnack(context, msg);
    }
  }

  void _markPendingAddressIfMoved(GeoPoint p) {
    if (_resolvedAddressPoint == null || RouteMath.distance(_resolvedAddressPoint!, p) > 50.0) {
      _addressName = '地图选点（解析中…）';
    }
  }

  void _scheduleReverseGeocode(GeoPoint p) {
    _geoDebounce?.cancel();
    _geoDebounce = Timer(const Duration(milliseconds: 350), () {
      if (mounted) _resolveAddress(p);
    });
  }

  Future<void> _resolveAddress(GeoPoint p) async {
    final seq = ++_geoSeq;
    final label = await ChinaGeoService.reverse(p.lat, p.lng, amapWebKey: _readAmapKey());
    if (!mounted || seq != _geoSeq) return;
    _resolvedAddressPoint = p;
    setState(() {
      if (label != null && label.isNotEmpty) {
        _addressName = label;
      } else {
        _addressName = nearestPresetLocation(p.lat, p.lng, maxKm: 30)?.name ?? '地图选点';
      }
    });
  }

  Future<void> _runSearch(String raw) async {
    final q = raw.trim();
    if (q.isEmpty) {
      setState(() => _searchResults = const []);
      return;
    }

    final parsed = tryParseLatLngText(q);
    if (parsed != null) {
      final wgs = toWgs84(parsed.lat, parsed.lng, _coordSys);
      _applyPickedPoint(wgs, nearestPresetLocation(wgs.lat, wgs.lng, maxKm: 20)?.name ?? '坐标定位');
      setState(() => _searchResults = const []);
      return;
    }

    final localHits = [
      for (final p in searchPresetLocations(q).take(5))
        _SearchCandidate(p.name, p.region == '中国' ? '中国预设城市' : '海外预设城市', GeoPoint(p.lat, p.lng)),
    ];
    setState(() {
      _searching = true;
      _searchResults = localHits;
    });

    final remote = await ChinaGeoService.search(q, amapWebKey: _readAmapKey());
    if (!mounted) return;
    final merged = <_SearchCandidate>[...localHits];
    for (final hit in remote) {
      if (!merged.any((e) => RouteMath.distance(e.point, hit.point) < 100)) {
        merged.add(_SearchCandidate(hit.name, hit.detail, hit.point));
      }
    }
    setState(() {
      _searching = false;
      _searchResults = merged;
    });
    if (merged.isEmpty) {
      showGlassSnack(context, '未找到匹配地点，试试城市名或具体街道');
    }
  }

  void _applyPickedPoint(GeoPoint pt, String name, {double span = 0.015}) {
    _userInteracted = true;
    _resolvedAddressPoint = pt;
    setState(() {
      _selected = pt;
      _vp = GeoViewport(pt, span);
      _addressName = name;
      _searchResults = const [];
    });
    _resolveAddress(pt);
  }

  void _nudge(double northMeters, double eastMeters) {
    _userInteracted = true;
    final moved = offsetPointMeters(_selected, northMeters: northMeters, eastMeters: eastMeters);
    setState(() {
      _selected = moved;
      _vp = _vp.copyWith(center: moved);
      _markPendingAddressIfMoved(moved);
    });
    _scheduleReverseGeocode(moved);
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final mapH = (MediaQuery.sizeOf(context).height * 0.36).clamp(180.0, 360.0);
    final stepMeters = _nudgeSteps[_nudgeIdx];
    final shownCoord = fromWgs84(_selected.lat, _selected.lng, _coordSys);

    return GlassSheet(
      scrollable: true,
      padding: const EdgeInsets.fromLTRB(18, 14, 18, 18),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(child: Text('中国地图选点', style: tt.titleLarge?.copyWith(fontWeight: FontWeight.w800))),
              TextButton.icon(
                onPressed: () => setState(() => _tileStyle = _tileStyle.next),
                icon: const Icon(Icons.layers_rounded, size: 17),
                label: Text(_tileStyle.label),
              ),
            ],
          ),
          Text('默认优先定位到当前真实位置附近，拖动准星或搜索国内地点', style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant)),
          const SizedBox(height: 10),
          TextField(
            controller: _searchCtrl,
            textInputAction: TextInputAction.search,
            onChanged: (v) {
              if (v.trim().isEmpty) {
                setState(() => _searchResults = const []);
              } else {
                setState(() {
                  _searchResults = [
                    for (final p in searchPresetLocations(v).take(5))
                      _SearchCandidate(p.name, p.region == '中国' ? '中国预设' : '海外预设', GeoPoint(p.lat, p.lng)),
                  ];
                });
              }
            },
            onSubmitted: _runSearch,
            decoration: InputDecoration(
              hintText: '搜中国城市/地标，或粘贴经纬度',
              isDense: true,
              filled: true,
              prefixIcon: const Icon(Icons.search_rounded, size: 20),
              border: OutlineInputBorder(
                borderRadius: BorderRadius.circular(14),
                borderSide: BorderSide.none,
              ),
              suffixIcon: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  if (_searchCtrl.text.isNotEmpty)
                    IconButton(
                      tooltip: '清空',
                      onPressed: () {
                        _searchCtrl.clear();
                        setState(() => _searchResults = const []);
                      },
                      icon: const Icon(Icons.close_rounded, size: 18),
                    ),
                  IconButton(
                    tooltip: '搜索地址',
                    onPressed: _searching ? null : () => _runSearch(_searchCtrl.text),
                    icon: _searching
                        ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                        : const Icon(Icons.arrow_forward_rounded, size: 18),
                  ),
                ],
              ),
            ),
          ),
          if (_searchResults.isNotEmpty) ...[
            const SizedBox(height: 6),
            ConstrainedBox(
              constraints: const BoxConstraints(maxHeight: 140),
              child: Material(
                color: s.surfaceContainerHigh.withValues(alpha: 0.92),
                borderRadius: BorderRadius.circular(14),
                child: ListView.separated(
                  shrinkWrap: true,
                  padding: const EdgeInsets.symmetric(vertical: 4),
                  itemCount: _searchResults.length,
                  separatorBuilder: (_, _) => const Divider(height: 1),
                  itemBuilder: (_, i) {
                    final item = _searchResults[i];
                    return ListTile(
                      dense: true,
                      visualDensity: VisualDensity.compact,
                      leading: Icon(Icons.place_rounded, size: 18, color: s.primary),
                      title: Text(item.name, maxLines: 1, overflow: TextOverflow.ellipsis),
                      subtitle: item.detail.isEmpty
                          ? null
                          : Text(item.detail, maxLines: 1, overflow: TextOverflow.ellipsis),
                      onTap: () => _applyPickedPoint(item.point, item.name),
                    );
                  },
                ),
              ),
            ),
          ],
          const SizedBox(height: 10),
          SizedBox(
            height: mapH,
            child: Stack(
              children: [
                Positioned.fill(
                  child: GeoCanvas(
                    viewport: _vp,
                    onViewport: (v) {
                      _userInteracted = true;
                      setState(() {
                        _vp = v;
                        _selected = v.center;
                        _markPendingAddressIfMoved(v.center);
                      });
                      _scheduleReverseGeocode(_selected);
                    },
                    myLocation: _myLocation,
                    centerCrosshair: true,
                    tileStyle: _tileStyle,
                    onTap: (p) {
                      _userInteracted = true;
                      setState(() {
                        _selected = p;
                        _vp = _vp.copyWith(center: p);
                        _markPendingAddressIfMoved(p);
                      });
                      _scheduleReverseGeocode(p);
                    },
                  ),
                ),
                Positioned(
                  right: 8,
                  top: 8,
                  child: ZoomButtons(
                    viewport: _vp,
                    onViewport: (v) {
                      _userInteracted = true;
                      setState(() => _vp = v);
                    },
                  ),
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
                      onPressed: _locating ? null : () => _locateMe(initialAuto: false),
                      icon: _locating
                          ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2))
                          : const Icon(Icons.gps_fixed_rounded, size: 15),
                      label: const Text('回真机', maxLines: 1, overflow: TextOverflow.ellipsis),
                    ),
                  ),
                ),
              ],
            ),
          ),
          const SizedBox(height: 10),
          SizedBox(
            width: double.infinity,
            child: Wrap(
              alignment: WrapAlignment.spaceBetween,
              crossAxisAlignment: WrapCrossAlignment.center,
              spacing: 6,
              runSpacing: 6,
              children: [
                ActionChip(
                  label: Text('步长 ${stepMeters.toInt()}m'),
                  visualDensity: VisualDensity.compact,
                  onPressed: () => setState(() => _nudgeIdx = (_nudgeIdx + 1) % _nudgeSteps.length),
                ),
                Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    IconButton.filledTonal(
                      tooltip: '向西微调',
                      visualDensity: VisualDensity.compact,
                      onPressed: () => _nudge(0, -stepMeters),
                      icon: const Icon(Icons.arrow_back_rounded, size: 18),
                    ),
                    const SizedBox(width: 4),
                    IconButton.filledTonal(
                      tooltip: '向北微调',
                      visualDensity: VisualDensity.compact,
                      onPressed: () => _nudge(stepMeters, 0),
                      icon: const Icon(Icons.arrow_upward_rounded, size: 18),
                    ),
                    const SizedBox(width: 4),
                    IconButton.filledTonal(
                      tooltip: '向南微调',
                      visualDensity: VisualDensity.compact,
                      onPressed: () => _nudge(-stepMeters, 0),
                      icon: const Icon(Icons.arrow_downward_rounded, size: 18),
                    ),
                    const SizedBox(width: 4),
                    IconButton.filledTonal(
                      tooltip: '向东微调',
                      visualDensity: VisualDensity.compact,
                      onPressed: () => _nudge(0, stepMeters),
                      icon: const Icon(Icons.arrow_forward_rounded, size: 18),
                    ),
                  ],
                ),
              ],
            ),
          ),
          const SizedBox(height: 8),
          Container(
            width: double.infinity,
            padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
            decoration: BoxDecoration(
              color: s.primaryContainer.withValues(alpha: 0.4),
              borderRadius: BorderRadius.circular(14),
            ),
            child: Row(
              children: [
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(_addressName, maxLines: 1, overflow: TextOverflow.ellipsis, style: tt.titleSmall),
                      Text(
                        '${shownCoord.lat.toStringAsFixed(5)}, ${shownCoord.lng.toStringAsFixed(5)}',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 6),
                ActionChip(
                  label: Text(_coordSys.shortLabel),
                  visualDensity: VisualDensity.compact,
                  onPressed: () {
                    const values = CoordSystem.values;
                    setState(() => _coordSys = values[(_coordSys.index + 1) % values.length]);
                  },
                ),
              ],
            ),
          ),
          const SizedBox(height: 12),
          SizedBox(
            width: double.infinity,
            child: FilledButton(
              style: FilledButton.styleFrom(
                padding: const EdgeInsets.symmetric(vertical: 15),
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18)),
              ),
              onPressed: () {
                final cleanName = _addressName == '地图选点（解析中…）'
                    ? (nearestPresetLocation(_selected.lat, _selected.lng, maxKm: 30)?.name ?? '地图选点')
                    : _addressName;
                if (widget.popGeoPointOnly) {
                  Navigator.pop(context, _selected);
                } else {
                  Navigator.pop(context, PickedLocation(_selected, cleanName));
                }
              },
              child: const Text('使用此位置'),
            ),
          ),
        ],
      ),
    );
  }
}

class _SearchCandidate {
  const _SearchCandidate(this.name, this.detail, this.point);
  final String name;
  final String detail;
  final GeoPoint point;
}
