import 'dart:async';

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../data/mock_locations.dart';
import '../models/clone_app.dart';
import '../models/location_models.dart';
import '../screens/mock_location_screen.dart';
import '../screens/route_editor_sheet.dart';
import '../services/china_coord.dart';
import '../services/clone_actions.dart';
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import '../state/location_store.dart';
import '../theme/app_theme.dart';
import 'glass.dart';
import 'map_picker_sheet.dart';
import 'text_input_dialog.dart';
import 'pressable.dart';
import 'section_tile.dart';

export 'map_picker_sheet.dart' show PickedLocation, PointPickerSheet, showChinaMapPickerSheet;

/// 分身详情中的“虚拟定位”分组：定点 / 收藏 / 路线模拟。
class LocationSection extends StatefulWidget {
  const LocationSection({super.key, required this.clone});
  final CloneApp clone;

  @override
  State<LocationSection> createState() => _LocationSectionState();
}

class _LocationSectionState extends State<LocationSection> {
  bool _routeMode = false;
  String? _routeId;
  SpeedMode? _speed;
  bool? _loop;
  bool _showAllChina = false;
  Map<String, int> _stats = const {};

  CloneApp get clone => widget.clone;

  bool _usePerClone(CloneStore store) => store.engineAvailable && clone.mockScope != 'global';

  @override
  void initState() {
    super.initState();
    final loc = context.read<LocationStore>();
    if (loc.activeCloneUid == clone.uid) {
      _routeMode = true;
      _routeId = loc.activeRoute?.id;
    }
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) unawaited(_refreshStats());
    });
  }

  Future<void> _refreshStats() async {
    final store = context.read<CloneStore>();
    final loc = context.read<LocationStore>();
    if (!_usePerClone(store) || !(store.isCloneMocking(clone.uid) || loc.activeCloneUid == clone.uid)) {
      if (_stats.isNotEmpty && mounted) setState(() => _stats = const {});
      return;
    }
    final st = await NativeBridge.getCloneLocationStats(clone.packageName, userId: clone.userId);
    if (!mounted) return;
    setState(() => _stats = st);
  }

  // ---------------- 定点 ----------------
  Future<void> _start(CloneStore store, LocationStore loc) async {
    if (loc.activeCloneUid == clone.uid) loc.stopRoute();
    if (_usePerClone(store)) {
      final ok = await NativeBridge.setCloneLocation(
        pkg: clone.packageName,
        userId: clone.userId,
        enabled: true,
        lat: clone.mockLat,
        lng: clone.mockLng,
        accuracy: loc.accuracy,
        altitude: loc.altitude,
        jitterMeters: loc.effectiveJitterMeters,
        isolateSideChannels: loc.isolateSideChannels,
      );
      if (!mounted) return;
      if (ok) {
        store.setCloneMocking(clone.uid, true);
        loc.recordRecent(clone.mockName, clone.mockLat, clone.mockLng);
        unawaited(_refreshStats());
        showGlassSnack(context, '已开启分身独立定位：${clone.mockName}（不影响真机）');
      } else {
        showGlassSnack(context, '启动失败：当前设备不支持或非 Android 环境');
      }
      return;
    }
    if (loc.isActive && !loc.isPerCloneRoute) loc.stopRoute();
    final r = await NativeBridge.startMock(
      clone.mockLat,
      clone.mockLng,
      altitude: loc.altitude,
      accuracy: loc.accuracy,
      jitterMeters: loc.effectiveJitterMeters,
    );
    if (!mounted) return;
    switch (r) {
      case MockResult.ok:
        store.setMocking(clone.uid);
        loc.setGlobalMockState(active: true, name: clone.mockName, lat: clone.mockLat, lng: clone.mockLng);
        loc.recordRecent(clone.mockName, clone.mockLat, clone.mockLng);
        showGlassSnack(context, '已开始模拟：${clone.mockName}（系统全局生效）');
      case MockResult.notMockApp:
        showMockGuideSheet(context);
      case MockResult.error:
        showGlassSnack(context, '启动失败：当前设备不支持或非 Android 环境');
    }
  }

  Future<void> _stop(CloneStore store, LocationStore loc) async {
    if (loc.activeCloneUid == clone.uid) loc.stopRoute();
    final stoppedClone = store.isCloneMocking(clone.uid);
    if (loc.joystickActive &&
        ((loc.joystickMode == 'clone' && loc.joystickPkg == clone.packageName && loc.joystickUserId == clone.userId) ||
            (loc.joystickMode == 'global' && store.mockingUid == clone.uid))) {
      await NativeBridge.stopLocationJoystick();
      await loc.refreshJoystickState();
    }
    if (stoppedClone) {
      await NativeBridge.setCloneLocation(
        pkg: clone.packageName,
        userId: clone.userId,
        enabled: false,
        lat: clone.mockLat,
        lng: clone.mockLng,
      );
      store.setCloneMocking(clone.uid, false);
    }
    if (store.mockingUid == clone.uid) {
      if (loc.isActive && !loc.isPerCloneRoute) loc.stopRoute();
      await NativeBridge.stopMock();
      store.setMocking(null);
      loc.setGlobalMockState(active: false);
    }
    if (_stats.isNotEmpty && mounted) setState(() => _stats = const {});
    if (mounted) {
      showGlassSnack(
        context,
        stoppedClone ? '已停止「${clone.customName}」的独立定位' : '已停止虚拟定位，系统恢复真实位置',
      );
    }
  }

  Future<void> _toggleJoystick(CloneStore store, LocationStore loc) async {
    if (loc.joystickActive) {
      await NativeBridge.stopLocationJoystick();
      await loc.refreshJoystickState();
      if (mounted) showGlassSnack(context, '已关闭悬浮定位摇杆');
      return;
    }
    final perClone = _usePerClone(store);
    if (loc.activeCloneUid == clone.uid || (!perClone && loc.isActive && !loc.isPerCloneRoute)) {
      loc.stopRoute();
    }
    final r = await NativeBridge.startLocationJoystick(
      mode: perClone ? 'clone' : 'global',
      pkg: perClone ? clone.packageName : '',
      userId: perClone ? clone.userId : 0,
      label: clone.customName,
      lat: clone.mockLat,
      lng: clone.mockLng,
      altitude: loc.altitude,
      accuracy: loc.accuracy,
      jitterMeters: loc.effectiveJitterMeters,
      isolateSideChannels: loc.isolateSideChannels,
      speedPreset: loc.joystickSpeedPreset,
    );
    if (!mounted) return;
    switch (r) {
      case 'ok':
        if (perClone) {
          store.setCloneMocking(clone.uid, true);
        } else {
          store.setMocking(clone.uid);
          loc.setGlobalMockState(active: true, name: clone.mockName, lat: clone.mockLat, lng: clone.mockLng);
        }
        loc.recordRecent(clone.mockName, clone.mockLat, clone.mockLng);
        await loc.refreshJoystickState();
        if (mounted) showGlassSnack(context, '已开启悬浮定位摇杆：${clone.customName}');
      case 'no_overlay':
        showGlassSnack(context, '需要开启悬浮窗权限才能使用定位摇杆');
        await NativeBridge.compatOpen('overlay');
      case 'not_mock_app':
        showMockGuideSheet(context);
      default:
        showGlassSnack(context, '摇杆启动失败：当前设备不支持或非 Android 环境');
    }
  }

  void _set(CloneStore store, LocationStore loc, String name, double lat, double lng) {
    store.update(clone, (c) {
      c.mockName = name;
      c.mockLat = lat;
      c.mockLng = lng;
    });
    // 运行中（定点模式）切换位置时立即推送新坐标；路线回放中不打断路线。
    if (store.isCloneMocking(clone.uid) && loc.activeCloneUid != clone.uid) {
      NativeBridge.setCloneLocation(
        pkg: clone.packageName,
        userId: clone.userId,
        enabled: true,
        lat: lat,
        lng: lng,
        accuracy: loc.accuracy,
        altitude: loc.altitude,
        jitterMeters: loc.effectiveJitterMeters,
        isolateSideChannels: loc.isolateSideChannels,
      );
    }
    if (store.mockingUid == clone.uid && (!loc.isActive || loc.isPerCloneRoute)) {
      NativeBridge.updateMock(
        lat,
        lng,
        altitude: loc.altitude,
        accuracy: loc.accuracy,
        jitterMeters: loc.effectiveJitterMeters,
      );
      loc.setGlobalMockState(active: true, name: name, lat: lat, lng: lng);
    }
  }

  Future<void> _manual(CloneStore store, LocationStore loc) async {
    var inputSys = CoordSystem.wgs84;
    final pasteCtrl = TextEditingController();
    final lat = TextEditingController(text: clone.mockLat.toStringAsFixed(6));
    final lng = TextEditingController(text: clone.mockLng.toStringAsFixed(6));
    final name = TextEditingController(text: clone.mockName);
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setDlg) => AlertDialog(
          title: const Text('输入经纬度'),
          content: SingleChildScrollView(
            child: Column(mainAxisSize: MainAxisSize.min, children: [
              DropdownButtonFormField<CoordSystem>(
                initialValue: inputSys,
                decoration: const InputDecoration(labelText: '输入坐标系'),
                items: [
                  for (final sys in CoordSystem.values) DropdownMenuItem(value: sys, child: Text(sys.label)),
                ],
                onChanged: (v) {
                  if (v != null) setDlg(() => inputSys = v);
                },
              ),
              const SizedBox(height: 6),
              TextField(
                controller: pasteCtrl,
                decoration: InputDecoration(
                  labelText: '快速粘贴（纬度, 经度）',
                  hintText: '例：39.908722, 116.397499',
                  suffixIcon: IconButton(
                    tooltip: '解析填充',
                    icon: const Icon(Icons.auto_fix_high_rounded),
                    onPressed: () {
                      final p = tryParseLatLngText(pasteCtrl.text);
                      if (p == null) return;
                      lat.text = p.lat.toStringAsFixed(6);
                      lng.text = p.lng.toStringAsFixed(6);
                    },
                  ),
                ),
                onChanged: (v) {
                  final p = tryParseLatLngText(v);
                  if (p != null) {
                    lat.text = p.lat.toStringAsFixed(6);
                    lng.text = p.lng.toStringAsFixed(6);
                  }
                },
              ),
              TextField(controller: name, maxLength: 16, decoration: const InputDecoration(labelText: '名称')),
              TextField(
                controller: lat,
                keyboardType: const TextInputType.numberWithOptions(decimal: true, signed: true),
                decoration: const InputDecoration(labelText: '纬度（-90 ~ 90）'),
              ),
              TextField(
                controller: lng,
                keyboardType: const TextInputType.numberWithOptions(decimal: true, signed: true),
                decoration: const InputDecoration(labelText: '经度（-180 ~ 180）'),
              ),
            ]),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
            FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('确定')),
          ],
        ),
      ),
    );
    final la = double.tryParse(lat.text.trim());
    final lo = double.tryParse(lng.text.trim());
    final nm = name.text.trim();
    disposeAfterDialog([pasteCtrl, lat, lng, name]);
    if (ok != true || !mounted) return;
    if (la == null || lo == null || !la.isFinite || !lo.isFinite || la.abs() > 90 || lo.abs() > 180) {
      showGlassSnack(context, '坐标格式不正确');
      return;
    }
    final wgs = toWgs84(la, lo, inputSys);
    _set(store, loc, nm.isEmpty ? '自定义位置' : nm, wgs.lat, wgs.lng);
  }

  Future<void> _pick(CloneStore store, LocationStore loc) async {
    final r = await showChinaMapPickerSheet(
      context,
      initial: GeoPoint(clone.mockLat, clone.mockLng),
      initialName: clone.mockName,
      autoLocate: true,
    );
    if (r != null && mounted) {
      _set(store, loc, r.name, r.point.lat, r.point.lng);
      loc.recordRecent(r.name, r.point.lat, r.point.lng);
    }
  }

  Future<void> _saveFavorite(LocationStore loc) async {
    final ctrl = TextEditingController(text: clone.mockName);
    final name = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('收藏当前位置'),
        content: SingleChildScrollView(
          child: TextField(controller: ctrl, autofocus: true, maxLength: 16, decoration: const InputDecoration(labelText: '名称')),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, ctrl.text.trim()), child: const Text('收藏')),
        ],
      ),
    );
    disposeAfterDialog([ctrl]);
    if (name == null || !mounted) return;
    loc.addFavorite(name, clone.mockLat, clone.mockLng);
    showGlassSnack(context, '已收藏「${name.isEmpty ? '未命名' : name}」');
  }

  Future<void> _manageFavorite(LocationStore loc, FavoriteLocation f) async {
    final ctrl = TextEditingController(text: f.name);
    final r = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('管理收藏'),
        content: SingleChildScrollView(
          child: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
            TextField(controller: ctrl, maxLength: 16, decoration: const InputDecoration(labelText: '名称')),
            Text('${f.lat.toStringAsFixed(5)}, ${f.lng.toStringAsFixed(5)}'),
          ]),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(ctx, '__delete'),
            style: TextButton.styleFrom(foregroundColor: Theme.of(ctx).colorScheme.error),
            child: const Text('删除'),
          ),
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, ctrl.text.trim()), child: const Text('保存')),
        ],
      ),
    );
    disposeAfterDialog([ctrl]);
    if (r == null) return;
    if (r == '__delete') {
      loc.removeFavorite(f.id);
    } else {
      loc.renameFavorite(f.id, r);
    }
  }

  // ---------------- 路线 ----------------
  MockRoute? _selected(LocationStore loc) {
    final all = loc.routes;
    return all.where((r) => r.id == _routeId).firstOrNull ?? (all.isEmpty ? null : all.first);
  }

  Future<void> _startRoute(CloneStore store, LocationStore loc, MockRoute base) async {
    if (base.points.length < 2) {
      showGlassSnack(context, '路线坐标点不足，无法开始模拟');
      return;
    }
    final route = base.copyWith(
      loop: _loop ?? base.loop,
      speed: _speed ?? base.speed,
    );
    final perClone = _usePerClone(store);
    final r = await loc.startRoute(
      route,
      clone.uid,
      perClone: perClone,
      packageName: clone.packageName,
      userId: clone.userId,
    );
    if (!mounted) return;
    switch (r) {
      case MockResult.ok:
        if (perClone) {
          store.setCloneMocking(clone.uid, true);
          unawaited(_refreshStats());
          showGlassSnack(context, '开始分身独立路线：${route.name} · ${route.speed.label}');
        } else {
          store.setMocking(clone.uid);
          showGlassSnack(context, '开始路线模拟：${route.name} · ${route.speed.label}');
        }
      case MockResult.notMockApp:
        if (perClone) {
          showGlassSnack(context, '启动失败：当前设备不支持或非 Android 环境');
        } else {
          showMockGuideSheet(context);
        }
      case MockResult.error:
        showGlassSnack(context, '启动失败：当前设备不支持或非 Android 环境');
    }
  }

  Future<void> _editRoute(LocationStore loc, [MockRoute? r]) async {
    final saved = await showModalBottomSheet<MockRoute>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (_) => RouteEditorSheet(initial: r),
    );
    if (saved != null && mounted) setState(() => _routeId = saved.id);
  }

  @override
  Widget build(BuildContext context) {
    final store = context.watch<CloneStore>();
    final loc = context.watch<LocationStore>();
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final perClone = _usePerClone(store);
    final scope = perClone ? 'clone' : 'global';
    final routeRunningHere = loc.activeCloneUid == clone.uid;
    final running = (perClone ? store.isCloneMocking(clone.uid) : store.mockingUid == clone.uid) && !routeRunningHere;
    final otherRunning = !perClone && store.mockingUid != null && store.mockingUid != clone.uid;

    return SectionCard(title: '虚拟定位', children: [
      GlassTile(
        icon: Icons.location_on_rounded,
        title: '启用虚拟定位',
        subtitle: perClone ? '仅对当前分身生效，不影响真机与其他分身' : '为该分身保存模拟位置或路线',
        trailing: Switch(
          value: clone.mockEnabled,
          onChanged: (v) async {
            if (!v && (store.isCloneMocking(clone.uid) || store.mockingUid == clone.uid || loc.activeCloneUid == clone.uid)) {
              await _stop(store, loc);
            }
            store.update(clone, (c) => c.mockEnabled = v);
          },
        ),
      ),
      AnimatedSize(
        duration: const Duration(milliseconds: 300),
        curve: Curves.easeOutCubic,
        child: !clone.mockEnabled
            ? const SizedBox(width: double.infinity)
            : Padding(
                padding: const EdgeInsets.fromLTRB(16, 4, 16, 14),
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  if (store.engineAvailable) ...[
                    Text('生效范围', style: tt.labelMedium?.copyWith(color: s.onSurfaceVariant)),
                    const SizedBox(height: 6),
                    SizedBox(
                      width: double.infinity,
                      child: SegmentedButton<String>(
                        showSelectedIcon: false,
                        segments: const [
                          ButtonSegment(
                            value: 'clone',
                            label: FittedBox(fit: BoxFit.scaleDown, child: Text('仅此分身（推荐）')),
                          ),
                          ButtonSegment(
                            value: 'global',
                            label: FittedBox(fit: BoxFit.scaleDown, child: Text('系统全局')),
                          ),
                        ],
                        selected: {scope},
                        onSelectionChanged: (v) async {
                          final next = v.first;
                          if (next == clone.mockScope) return;
                          if (store.isCloneMocking(clone.uid) || store.mockingUid == clone.uid || loc.activeCloneUid == clone.uid) {
                            await _stop(store, loc);
                          }
                          if (!mounted) return;
                          store.update(clone, (c) => c.mockScope = next);
                        },
                      ),
                    ),
                    const SizedBox(height: 12),
                  ],
                  SizedBox(
                    width: double.infinity,
                    child: SegmentedButton<bool>(
                      segments: const [
                        ButtonSegment(value: false, icon: Icon(Icons.place_rounded), label: Text('定点')),
                        ButtonSegment(value: true, icon: Icon(Icons.route_rounded), label: Text('路线')),
                      ],
                      selected: {_routeMode},
                      onSelectionChanged: (v) => setState(() => _routeMode = v.first),
                    ),
                  ),
                  const SizedBox(height: 12),
                  if (!_routeMode) ..._pointUi(store, loc, s, tt, running, otherRunning) else ..._routeUi(store, loc, s, tt, routeRunningHere),
                  if (perClone) ...[
                    const SizedBox(height: 6),
                    SwitchListTile(
                      contentPadding: EdgeInsets.zero,
                      title: const Text('防回弹隔离（Wi-Fi 与基站）'),
                      subtitle: Text(
                        loc.isolateSideChannels ? '屏蔽周边 Wi-Fi 扫描与基站侧信道' : '已关闭侧信道隔离',
                        style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                      ),
                      value: loc.isolateSideChannels,
                      onChanged: (v) {
                        loc.updateAdvanced(isolateSideChannels: v);
                        if (loc.activeCloneUid == clone.uid) {
                          unawaited(loc.syncAdvancedParams(mode: 'clone', pkg: clone.packageName, userId: clone.userId));
                        } else if (store.isCloneMocking(clone.uid)) {
                          NativeBridge.setCloneLocation(
                            pkg: clone.packageName,
                            userId: clone.userId,
                            enabled: true,
                            lat: clone.mockLat,
                            lng: clone.mockLng,
                            accuracy: loc.accuracy,
                            altitude: loc.altitude,
                            jitterMeters: loc.effectiveJitterMeters,
                            isolateSideChannels: v,
                          );
                        }
                      },
                    ),
                    if (((_stats['wifiBlocked'] ?? 0) + (_stats['cellBlocked'] ?? 0) + (_stats['locationServed'] ?? 0)) > 0)
                      Padding(
                        padding: const EdgeInsets.only(bottom: 4),
                        child: Text(
                          '已拦截 Wi-Fi ${_stats['wifiBlocked'] ?? 0} 次 · 基站 ${_stats['cellBlocked'] ?? 0} 次 · 推送定位 ${_stats['locationServed'] ?? 0} 次',
                          style: tt.labelSmall?.copyWith(color: s.primary),
                        ),
                      ),
                  ],
                  const SizedBox(height: 10),
                  Text(
                    perClone
                        ? '说明：分身独立定位仅注入当前分身进程的系统位置接口，无需开启开发者选项，也不会影响手机上其他应用和分身；多个分身可同时设在不同城市。'
                        : '说明：系统全局模式下，手机的 GPS 与网络定位会被整体替换，直到点击“停止”；需在开发者选项中将“Alter Ego”设为模拟位置信息应用。'
                            '路线回放由原生前台保活服务持续推进，切后台或息屏仍可持续模拟，可在通知栏暂停或停止。',
                    style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant, height: 1.5),
                  ),
                ]),
              ),
      ),
    ]);
  }

  List<Widget> _pointUi(CloneStore store, LocationStore loc, ColorScheme s, TextTheme tt, bool running, bool otherRunning) => [
        Container(
          width: double.infinity,
          padding: const EdgeInsets.fromLTRB(14, 8, 4, 8),
          decoration: BoxDecoration(borderRadius: BorderRadius.circular(20), color: s.primaryContainer.withValues(alpha: 0.5)),
          child: Row(children: [
            Icon(running ? Icons.my_location_rounded : Icons.place_outlined, color: s.primary),
            const SizedBox(width: 10),
            Expanded(
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Text(clone.mockName, maxLines: 1, overflow: TextOverflow.ellipsis, style: tt.titleMedium),
                Text('${clone.mockLat.toStringAsFixed(5)}, ${clone.mockLng.toStringAsFixed(5)}',
                    style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant)),
              ]),
            ),
            if (running) Text('模拟中', style: tt.labelMedium?.copyWith(color: s.tertiary, fontWeight: FontWeight.w700)),
            IconButton(tooltip: '收藏当前位置', onPressed: () => _saveFavorite(loc), icon: const Icon(Icons.star_border_rounded)),
          ]),
        ),
        if (loc.favorites.isNotEmpty) ...[
          const SizedBox(height: 12),
          Text('我的收藏 · 点按应用，长按管理', style: tt.labelMedium?.copyWith(color: s.onSurfaceVariant)),
          const SizedBox(height: 6),
          Wrap(spacing: 8, runSpacing: 8, children: [
            for (final f in loc.favorites)
              GestureDetector(
                onLongPress: () => _manageFavorite(loc, f),
                child: ActionChip(
                  avatar: Icon(Icons.star_rounded, size: 16, color: s.tertiary),
                  label: ConstrainedBox(constraints: const BoxConstraints(maxWidth: 140), child: Text(f.name, overflow: TextOverflow.ellipsis)),
                  shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
                  onPressed: () => _set(store, loc, f.name, f.lat, f.lng),
                ),
              ),
          ]),
        ],
        const SizedBox(height: 12),
        Row(
          children: [
            Expanded(child: Text('中国热门城市', style: tt.labelMedium?.copyWith(color: s.onSurfaceVariant))),
            InkWell(
              borderRadius: BorderRadius.circular(8),
              onTap: () => setState(() => _showAllChina = !_showAllChina),
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                child: Text(
                  _showAllChina ? '收起' : '更多 (${chinaPresetLocations.length})',
                  style: tt.labelSmall?.copyWith(color: s.primary, fontWeight: FontWeight.w700),
                ),
              ),
            ),
          ],
        ),
        const SizedBox(height: 6),
        Wrap(spacing: 8, runSpacing: 8, children: [
          for (final p in (_showAllChina ? chinaPresetLocations : chinaPresetLocations.take(10)))
            ChoiceChip(
              label: Text(p.name),
              selected: clone.mockName == p.name && clone.mockLat == p.lat,
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
              onSelected: (_) => _set(store, loc, p.name, p.lat, p.lng),
            ),
        ]),
        const SizedBox(height: 10),
        Row(children: [
          Expanded(
            child: OutlinedButton.icon(
              onPressed: () => _manual(store, loc),
              icon: const Icon(Icons.edit_location_alt_rounded),
              label: const FittedBox(child: Text('输入坐标')),
            ),
          ),
          const SizedBox(width: 10),
          Expanded(
            child: OutlinedButton.icon(
              onPressed: () => _pick(store, loc),
              icon: const Icon(Icons.public_rounded),
              label: const FittedBox(child: Text('地图选点')),
            ),
          ),
        ]),
        const SizedBox(height: 8),
        SizedBox(
          width: double.infinity,
          child: OutlinedButton.icon(
            onPressed: () => Navigator.of(context).push(
              CupertinoPageRoute(builder: (_) => MockLocationScreen(initialTargetUid: clone.uid)),
            ),
            icon: const Icon(Icons.developer_mode_rounded, size: 18),
            label: const FittedBox(fit: BoxFit.scaleDown, child: Text('高级定位中心（微漂移 / 开发者工具）')),
          ),
        ),
        const SizedBox(height: 8),
        SizedBox(
          width: double.infinity,
          child: loc.joystickActive
              ? FilledButton.tonalIcon(
                  onPressed: () => _toggleJoystick(store, loc),
                  icon: const Icon(Icons.gamepad_rounded, size: 18),
                  label: const FittedBox(fit: BoxFit.scaleDown, child: Text('关闭悬浮定位摇杆')),
                )
              : OutlinedButton.icon(
                  onPressed: () => _toggleJoystick(store, loc),
                  icon: const Icon(Icons.gamepad_rounded, size: 18),
                  label: const FittedBox(fit: BoxFit.scaleDown, child: Text('开启悬浮定位摇杆')),
                ),
        ),
        const SizedBox(height: 14),
        _BigButton(
          label: running ? '停止' : (otherRunning ? '切换到此位置并开始模拟' : '开始模拟'),
          danger: running,
          onTap: () => running ? _stop(store, loc) : _start(store, loc),
        ),
      ];

  List<Widget> _routeUi(CloneStore store, LocationStore loc, ColorScheme s, TextTheme tt, bool here) {
    final sel = here ? loc.activeRoute : _selected(loc);
    final speed = here ? loc.activeRoute!.speed : (_speed ?? sel?.speed ?? SpeedMode.walk);
    final loop = here ? loc.activeRoute!.loop : (_loop ?? sel?.loop ?? false);
    return [
      for (final r in loc.routes)
        _RouteTile(
          route: r,
          selected: sel?.id == r.id,
          enabled: !here,
          onTap: () => setState(() {
            _routeId = r.id;
            _speed = null;
            _loop = null;
          }),
          onEdit: r.id.startsWith('preset:') ? null : () => _editRoute(loc, r),
          onDelete: r.id.startsWith('preset:') ? null : () => loc.removeRoute(r.id),
        ),
      Align(
        alignment: Alignment.centerLeft,
        child: TextButton.icon(
          onPressed: here ? null : () => _editRoute(loc),
          icon: const Icon(Icons.add_road_rounded),
          label: const Text('新建路线'),
        ),
      ),
      Column(children: [
        SizedBox(
          width: double.infinity,
          child: SegmentedButton<SpeedMode>(
            showSelectedIcon: false,
            segments: [
              for (final m in SpeedMode.values)
                ButtonSegment(value: m, label: FittedBox(child: Text('${m.label} ${(m.mps * 3.6).toStringAsFixed(0)}km/h'))),
            ],
            selected: {speed},
            onSelectionChanged: (v) {
              if (here) {
                loc.setRouteSpeedMode(v.first);
              } else {
                setState(() => _speed = v.first);
              }
            },
          ),
        ),
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          title: const Text('循环往复'),
          subtitle: Text(loop ? '到达终点后回到起点继续' : '单程，到达终点后停在终点'),
          value: loop,
          onChanged: (v) {
            if (here) {
              loc.setRouteLoop(v);
            } else {
              setState(() => _loop = v);
            }
          },
        ),
      ]),
      if (here && loc.sample != null) _PlaybackPanel(loc: loc),
      const SizedBox(height: 10),
      if (!here)
        _BigButton(
          label: sel == null ? '请先选择路线' : '开始路线模拟',
          onTap: sel == null ? null : () => _startRoute(store, loc, sel),
        )
      else
        Row(children: [
          Expanded(
            child: _BigButton(
              label: loc.isPaused ? ((loc.sample?.finished ?? false) ? '重新开始' : '继续') : '暂停',
              tonal: true,
              onTap: loc.isPaused ? loc.resumeRoute : loc.pauseRoute,
            ),
          ),
          const SizedBox(width: 10),
          Expanded(child: _BigButton(label: '停止', danger: true, onTap: () => _stop(store, loc))),
        ]),
    ];
  }
}

class _RouteTile extends StatelessWidget {
  const _RouteTile({required this.route, required this.selected, required this.enabled, required this.onTap, this.onEdit, this.onDelete});
  final MockRoute route;
  final bool selected;
  final bool enabled;
  final VoidCallback onTap;
  final VoidCallback? onEdit;
  final VoidCallback? onDelete;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final km = route.lengthMeters / 1000;
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: Pressable(
        radius: 18,
        scale: 0.98,
        onTap: enabled ? onTap : null,
        child: AnimatedContainer(
          duration: const Duration(milliseconds: 200),
          padding: const EdgeInsets.fromLTRB(12, 8, 4, 8),
          decoration: BoxDecoration(
            borderRadius: BorderRadius.circular(18),
            color: selected ? s.primaryContainer.withValues(alpha: 0.6) : s.surfaceContainerHighest.withValues(alpha: 0.3),
            border: Border.all(color: selected ? s.primary : Colors.transparent, width: 1.5),
          ),
          child: Row(children: [
            Icon(route.loop ? Icons.loop_rounded : Icons.route_rounded, color: s.primary),
            const SizedBox(width: 10),
            Expanded(
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Text(route.name, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontWeight: FontWeight.w600)),
                Text(
                  [
                    '${route.points.length} 个点',
                    '${km.toStringAsFixed(km < 10 ? 2 : 1)} km',
                    route.speed.label,
                    if (route.roadSnapped) '贴路',
                    if (route.hasAltitudes) '海拔',
                    if (route.realisticPhysics) '拟真',
                    if (route.id.startsWith('preset:')) '预设',
                  ].join(' · '),
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(fontSize: 12, color: s.onSurfaceVariant),
                ),
              ]),
            ),
            if (onEdit != null && enabled) IconButton(tooltip: '编辑', onPressed: onEdit, icon: const Icon(Icons.edit_rounded, size: 20)),
            if (onDelete != null && enabled) IconButton(tooltip: '删除', onPressed: onDelete, icon: const Icon(Icons.delete_outline_rounded, size: 20)),
          ]),
        ),
      ),
    );
  }
}

class _PlaybackPanel extends StatelessWidget {
  const _PlaybackPanel({required this.loc});
  final LocationStore loc;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final r = loc.activeRoute!;
    final smp = loc.sample!;
    final total = r.lengthMeters;
    final done = total * smp.progress;
    final liveMps = loc.currentSpeedMps > 0.05 ? loc.currentSpeedMps : r.speed.mps * loc.speedMultiplier;
    final speedKmh = liveMps * 3.6;
    final leftSec = liveMps <= 0 ? 0 : ((total - done) / liveMps).round();
    final cornerSlow = loc.isCornerSlowdown && !smp.finished && !loc.isPaused;
    String dur(int sec) => sec >= 3600 ? '${sec ~/ 3600} 小时 ${(sec % 3600) ~/ 60} 分' : '${sec ~/ 60} 分 ${sec % 60} 秒';
    return Container(
      margin: const EdgeInsets.only(top: 4),
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(borderRadius: BorderRadius.circular(20), color: s.tertiaryContainer.withValues(alpha: 0.5)),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Icon(loc.isPaused ? Icons.pause_circle_rounded : Icons.navigation_rounded, color: s.tertiary),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              smp.finished
                  ? '已到达终点'
                  : (loc.isPaused
                      ? '已暂停'
                      : '${speedKmh.toStringAsFixed(1)} km/h · 航向 ${smp.bearing.toStringAsFixed(0)}°'),
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: tt.titleSmall,
            ),
          ),
          Text('${(smp.progress * 100).toStringAsFixed(0)}%', style: tt.titleSmall?.copyWith(color: s.tertiary)),
        ]),
        if (cornerSlow || loc.isNativeRoutePlayback) ...[
          const SizedBox(height: 6),
          Wrap(spacing: 6, runSpacing: 4, children: [
            if (cornerSlow)
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(8),
                  color: s.tertiary.withValues(alpha: 0.16),
                ),
                child: Text(
                  '过弯减速',
                  style: tt.labelSmall?.copyWith(color: s.tertiary, fontWeight: FontWeight.w700),
                ),
              ),
            if (loc.isNativeRoutePlayback)
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(8),
                  color: s.primary.withValues(alpha: 0.14),
                ),
                child: Text(
                  '后台保活',
                  style: tt.labelSmall?.copyWith(color: s.primary, fontWeight: FontWeight.w700),
                ),
              ),
          ]),
        ],
        SliderTheme(
          data: SliderTheme.of(context).copyWith(
            trackHeight: 5,
            thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 7),
            overlayShape: const RoundSliderOverlayShape(overlayRadius: 14),
          ),
          child: Slider(
            value: smp.progress.clamp(0.0, 1.0),
            onChanged: loc.seekRoute,
          ),
        ),
        Wrap(spacing: 6, runSpacing: 4, children: [
          for (final mult in const [0.5, 1.0, 2.0, 3.0])
            ChoiceChip(
              label: Text('${mult == mult.truncateToDouble() ? mult.toInt() : mult}×'),
              selected: (loc.speedMultiplier - mult).abs() < 0.05,
              showCheckmark: false,
              visualDensity: VisualDensity.compact,
              onSelected: (_) => loc.setSpeedMultiplier(mult),
            ),
        ]),
        const SizedBox(height: 8),
        Text(
          '${smp.point.lat.toStringAsFixed(5)}, ${smp.point.lng.toStringAsFixed(5)}'
          '${smp.altitude != null ? ' · 海拔 ${smp.altitude!.toStringAsFixed(0)}m' : ''}\n'
          '${(done / 1000).toStringAsFixed(2)} / ${(total / 1000).toStringAsFixed(2)} km'
          '${r.loop ? ' · 本圈' : ''} · 剩余约 ${dur(leftSec)}',
          style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant, height: 1.5),
        ),
      ]),
    );
  }
}

class _BigButton extends StatelessWidget {
  const _BigButton({required this.label, this.onTap, this.danger = false, this.tonal = false});
  final String label;
  final VoidCallback? onTap;
  final bool danger;
  final bool tonal;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final disabled = onTap == null;
    final fg = danger ? s.onErrorContainer : (tonal ? s.onSecondaryContainer : Colors.white);
    return SizedBox(
      width: double.infinity,
      child: Opacity(
        opacity: disabled ? 0.5 : 1,
        child: Pressable(
          radius: 20,
          onTap: onTap,
          child: Ink(
            padding: const EdgeInsets.symmetric(vertical: 16, horizontal: 8),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(20),
              gradient: danger || tonal ? null : AppTheme.brandGradient(s),
              color: danger ? s.errorContainer : (tonal ? s.secondaryContainer : null),
            ),
            child: Center(
              child: Text(label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(color: fg, fontWeight: FontWeight.w700, fontSize: 16)),
            ),
          ),
        ),
      ),
    );
  }
}

void showMockGuideSheet(BuildContext context) {
  showModalBottomSheet(
    context: context,
    isScrollControlled: true,
    backgroundColor: Colors.transparent,
    sheetAnimationStyle: const AnimationStyle(
      duration: Duration(milliseconds: 600),
      reverseDuration: Duration(milliseconds: 250),
      curve: Curves.elasticOut,
    ),
    builder: (ctx) {
      final s = Theme.of(ctx).colorScheme;
      final tt = Theme.of(ctx).textTheme;
      Widget step(int n, String t) => Padding(
            padding: const EdgeInsets.symmetric(vertical: 6),
            child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
              CircleAvatar(
                radius: 12,
                backgroundColor: s.primary,
                child: Text('$n', style: TextStyle(color: s.onPrimary, fontSize: 12, fontWeight: FontWeight.w700)),
              ),
              const SizedBox(width: 12),
              Expanded(child: Text(t, style: tt.bodyMedium?.copyWith(height: 1.5))),
            ]),
          );
      return GlassSheet(
        child: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
          Row(children: [
            Icon(Icons.developer_mode_rounded, color: s.primary, size: 28),
            const SizedBox(width: 10),
            Expanded(child: Text('需要开启模拟位置权限', style: tt.titleLarge)),
          ]),
          const SizedBox(height: 12),
          step(1, '打开“设置 → 关于手机”，连续点击“版本号”7 次开启开发者选项'),
          step(2, '进入“开发者选项 → 选择模拟位置信息应用”'),
          step(3, '选择“Alter Ego”，返回本页再次点击“开始模拟”'),
          const SizedBox(height: 8),
          Text('开启后，模拟位置将对整台设备生效，停止后恢复真实定位。', style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant)),
          const SizedBox(height: 20),
          SizedBox(
            width: double.infinity,
            child: FilledButton.icon(
              style: FilledButton.styleFrom(
                padding: const EdgeInsets.symmetric(vertical: 16),
                shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
              ),
              onPressed: () {
                Navigator.pop(ctx);
                NativeBridge.openDevSettings();
              },
              icon: const Icon(Icons.open_in_new_rounded),
              label: const Text('前往开发者选项'),
            ),
          ),
        ]),
      );
    },
  );
}
