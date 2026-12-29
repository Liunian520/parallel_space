import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../config/app_version.dart';
import '../models/clone_app.dart';
import '../models/device_identity.dart';
import '../screens/lan_transfer_screen.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import 'section_tile.dart';
import 'text_input_dialog.dart';

/// 分身「时间机器」快照面板：快速存档、3 秒原地回滚、改名与删除。
class SnapshotSection extends StatefulWidget {
  const SnapshotSection({super.key, required this.clone, this.onRestored});

  final CloneApp clone;
  final VoidCallback? onRestored;

  @override
  State<SnapshotSection> createState() => _SnapshotSectionState();
}

class _SnapshotSectionState extends State<SnapshotSection> {
  List<Map<String, dynamic>> _items = const [];
  int _totalBytes = 0;
  int _maxCount = 10;
  bool _loading = false;
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void didUpdateWidget(SnapshotSection oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.clone.uid != widget.clone.uid) _load();
  }

  Future<void> _load() async {
    if (!mounted) return;
    setState(() => _loading = true);
    final res = await NativeBridge.listCloneSnapshots(widget.clone.packageName, userId: widget.clone.userId);
    if (!mounted) return;
    final raw = res['items'];
    final next = <Map<String, dynamic>>[];
    if (raw is List) {
      for (final item in raw) {
        if (item is Map) next.add(Map<String, dynamic>.from(item));
      }
    }
    setState(() {
      _loading = false;
      _items = next;
      _totalBytes = (res['totalBytes'] as num?)?.toInt() ?? 0;
      _maxCount = (res['maxCount'] as num?)?.toInt() ?? 10;
    });
  }

  String _defaultSnapshotName() {
    final n = DateTime.now();
    String two(int v) => v.toString().padLeft(2, '0');
    return '快照 ${two(n.month)}-${two(n.day)} ${two(n.hour)}:${two(n.minute)}';
  }

  Future<void> _create() async {
    final name = await showTextInputDialog(
      context,
      title: '创建状态快照',
      initial: _defaultSnapshotName(),
      maxLength: 40,
      hint: '例如：主号登录态 / 更新前存档',
      helper: '仅打包登录态、数据与隔离设置，不含 APK 本体（约 1–3 秒）',
    );
    if (name == null || !mounted) return;
    setState(() => _busy = true);
    final c = widget.clone;
    final res = await NativeBridge.createCloneSnapshot(
      pkg: c.packageName,
      userId: c.userId,
      appName: c.appName,
      customLabel: c.customLabel,
      name: name,
      appVersion: kAppVersionName,
    );
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      final snap = res['snapshot'];
      final label = snap is Map ? (snap['name']?.toString() ?? '新快照') : '新快照';
      showGlassSnack(context, '已保存快照「$label」');
      await _load();
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '创建快照失败');
    }
  }

  Future<void> _restore(Map<String, dynamic> item) async {
    final id = item['id']?.toString() ?? '';
    final name = item['name']?.toString() ?? '此快照';
    if (id.isEmpty) return;
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('回滚到此快照？'),
        content: Text('会将「${widget.clone.customName}」的数据、设备标识与位置状态恢复到「$name」，之后的改动会被覆盖。快照本身会保留。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('立即回滚')),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    setState(() => _busy = true);
    final c = widget.clone;
    final store = context.read<CloneStore>();
    final res = await NativeBridge.restoreCloneSnapshot(pkg: c.packageName, userId: c.userId, snapId: id);
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      final results = await Future.wait<Map<String, dynamic>?>([
        NativeBridge.getCloneLocation(c.packageName, userId: c.userId),
        NativeBridge.getCloneIdentity(c.packageName, userId: c.userId),
      ]);
      if (!mounted) return;
      final loc = results[0] ?? const <String, dynamic>{};
      final idMap = results[1];
      final enabled = loc['enabled'] == true;
      final lat = (loc['lat'] as num?)?.toDouble();
      final lng = (loc['lng'] as num?)?.toDouble();
      final id = idMap != null ? DeviceIdentity.fromMap(idMap) : null;
      store.setCloneMocking(c.uid, enabled);
      store.update(c, (x) {
        x.mockEnabled = enabled;
        if (lat != null &&
            lng != null &&
            lat.isFinite &&
            lng.isFinite &&
            lat.abs() <= 90 &&
            lng.abs() <= 180 &&
            (enabled || lat != 0 || lng != 0)) {
          x.mockLat = lat;
          x.mockLng = lng;
        }
        if (id != null) {
          x.deviceIdIsolated = id.enabled;
        }
      });
      widget.onRestored?.call();
      showGlassSnack(context, '已回滚至「$name」，重新打开分身即可生效');
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '回滚失败');
    }
  }

  Future<void> _rename(Map<String, dynamic> item) async {
    final id = item['id']?.toString() ?? '';
    final oldName = item['name']?.toString() ?? '';
    if (id.isEmpty) return;
    final next = await showTextInputDialog(context, title: '重命名快照', initial: oldName, maxLength: 40);
    if (next == null || next.isEmpty || !mounted) return;
    setState(() => _busy = true);
    final res = await NativeBridge.renameCloneSnapshot(
      pkg: widget.clone.packageName,
      userId: widget.clone.userId,
      snapId: id,
      name: next,
    );
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      await _load();
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '改名失败');
    }
  }

  Future<void> _delete(Map<String, dynamic> item) async {
    final id = item['id']?.toString() ?? '';
    final name = item['name']?.toString() ?? '快照';
    if (id.isEmpty) return;
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('删除快照'),
        content: Text('确定删除「$name」吗？删除后无法恢复。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('删除')),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    setState(() => _busy = true);
    final res = await NativeBridge.deleteCloneSnapshot(
      pkg: widget.clone.packageName,
      userId: widget.clone.userId,
      snapId: id,
    );
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      showGlassSnack(context, '已删除「$name」');
      await _load();
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '删除失败');
    }
  }

  static String _fmtBytes(int bytes) {
    if (bytes >= 1024 * 1024 * 1024) return '${(bytes / (1024 * 1024 * 1024)).toStringAsFixed(2)} GB';
    if (bytes >= 1024 * 1024) return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB';
    if (bytes >= 1024) return '${(bytes / 1024).toStringAsFixed(0)} KB';
    return '$bytes B';
  }

  static String _fmtTime(int ms) {
    if (ms <= 0) return '刚刚';
    final d = DateTime.fromMillisecondsSinceEpoch(ms);
    String two(int n) => n.toString().padLeft(2, '0');
    return '${two(d.month)}-${two(d.day)} ${two(d.hour)}:${two(d.minute)}';
  }

  @override
  Widget build(BuildContext context) {
    final engineAvailable = context.select<CloneStore, bool>((s) => s.engineAvailable);
    if (!engineAvailable) return const SizedBox.shrink();

    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final summary = _loading && _items.isEmpty
        ? '正在读取快照索引…'
        : (_items.isEmpty ? '支持一键保存干净登录态，出错随时回滚' : '已存 ${_items.length}/$_maxCount 份 · 占用 ${_fmtBytes(_totalBytes)}');

    return SectionCard(title: '时间机器快照', children: [
      GlassTile(
        icon: Icons.history_rounded,
        title: '状态快照',
        subtitle: summary,
        trailing: _busy
            ? const SizedBox(width: 20, height: 20, child: CircularProgressIndicator(strokeWidth: 2))
            : null,
      ),
      Padding(
        padding: const EdgeInsets.fromLTRB(16, 2, 16, 10),
        child: SizedBox(
          width: double.infinity,
          child: FilledButton.tonalIcon(
            onPressed: _busy ? null : _create,
            icon: const Icon(Icons.add_a_photo_outlined, size: 18),
            label: const Text('创建状态快照'),
          ),
        ),
      ),
      for (final item in _items)
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 0, 8, 6),
          child: Container(
            padding: const EdgeInsets.fromLTRB(12, 8, 4, 8),
            decoration: BoxDecoration(
              color: s.surfaceContainerHighest.withValues(alpha: 0.45),
              borderRadius: BorderRadius.circular(16),
            ),
            child: Row(children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      item['name']?.toString() ?? '未命名快照',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700),
                    ),
                    const SizedBox(height: 2),
                    Text(
                      '${_fmtTime((item['createdAtMs'] as num?)?.toInt() ?? 0)} · ${_fmtBytes((item['sizeBytes'] as num?)?.toInt() ?? 0)}',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                    ),
                  ],
                ),
              ),
              TextButton(
                onPressed: _busy ? null : () => _restore(item),
                child: const Text('回滚'),
              ),
              PopupMenuButton<String>(
                tooltip: '快照操作',
                onSelected: (v) {
                  if (v == 'lan') {
                    Navigator.of(context).push(
                      CupertinoPageRoute(
                        builder: (_) => LanTransferScreen(
                          initialPkg: widget.clone.packageName,
                          initialUserId: widget.clone.userId,
                          initialSnapId: item['id']?.toString(),
                          initialSnapName: item['name']?.toString(),
                        ),
                      ),
                    );
                  }
                  if (v == 'rename') _rename(item);
                  if (v == 'delete') _delete(item);
                },
                itemBuilder: (_) => const [
                  PopupMenuItem(value: 'lan', child: Text('局域网发送')),
                  PopupMenuItem(value: 'rename', child: Text('重命名')),
                  PopupMenuItem(value: 'delete', child: Text('删除')),
                ],
              ),
            ]),
          ),
        ),
    ]);
  }
}
