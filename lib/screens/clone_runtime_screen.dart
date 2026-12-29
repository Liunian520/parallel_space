import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../models/clone_app.dart';
import '../screens/clone_detail_screen.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import '../widgets/app_icon.dart';
import '../widgets/blob_background.dart';
import '../widgets/glass.dart';

/// 分身进程运行状态、内存/空间统计与一键清理页面。
class CloneRuntimeScreen extends StatefulWidget {
  const CloneRuntimeScreen({super.key});

  @override
  State<CloneRuntimeScreen> createState() => _CloneRuntimeScreenState();
}

class _CloneRuntimeScreenState extends State<CloneRuntimeScreen> {
  final Map<String, Map<String, dynamic>> _statsByKey = {};
  int _runningCount = 0;
  int _totalMemoryKb = 0;
  int _totalDataBytes = 0;
  int _totalSnapshotBytes = 0;
  bool _loading = true;
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) => _refresh());
  }

  static String _key(String pkg, int userId) => '$pkg#$userId';

  List<Map<String, Object?>> _cloneItems(CloneStore store) => [
        for (final c in store.clones) {'pkg': c.packageName, 'userId': c.userId},
      ];

  Future<void> _refresh() async {
    if (!mounted) return;
    final store = context.read<CloneStore>();
    setState(() => _loading = true);
    final res = await NativeBridge.getCloneRuntimeStats(_cloneItems(store));
    if (!mounted) return;

    final map = <String, Map<String, dynamic>>{};
    final rawItems = res['items'];
    if (rawItems is List) {
      for (final raw in rawItems) {
        if (raw is Map) {
          final m = Map<String, dynamic>.from(raw);
          final pkg = m['pkg']?.toString() ?? '';
          final uid = (m['userId'] as num?)?.toInt() ?? 0;
          if (pkg.isNotEmpty) map[_key(pkg, uid)] = m;
        }
      }
    }
    setState(() {
      _loading = false;
      _statsByKey
        ..clear()
        ..addAll(map);
      _runningCount = (res['runningCount'] as num?)?.toInt() ?? 0;
      _totalMemoryKb = (res['totalMemoryKb'] as num?)?.toInt() ?? 0;
      _totalDataBytes = (res['totalDataBytes'] as num?)?.toInt() ?? 0;
      _totalSnapshotBytes = (res['totalSnapshotBytes'] as num?)?.toInt() ?? 0;
    });
  }

  Future<void> _stopOne(CloneApp c) async {
    final store = context.read<CloneStore>();
    setState(() => _busy = true);
    final res = await NativeBridge.stopVirtual(c.packageName, userId: c.userId);
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      store.markStopped(c.uid);
      showGlassSnack(context, '已停止「${c.customName}」');
      await _refresh();
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '停止失败');
    }
  }

  Future<void> _stopAll() async {
    final store = context.read<CloneStore>();
    setState(() => _busy = true);
    final res = await NativeBridge.stopAllVirtualClones(_cloneItems(store));
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      store.clearAllRunning();
      final stopped = (res['stopped'] as num?)?.toInt() ?? 0;
      final freedKb = (res['freedMemoryKb'] as num?)?.toInt() ?? 0;
      final tip = stopped == 0 ? '当前没有运行中的分身' : '已清理 $stopped 个后台分身（释放 ${_fmtMemKb(freedKb)}）';
      showGlassSnack(context, tip);
      await _refresh();
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '清理失败');
    }
  }

  static String _fmtMemKb(int kb) {
    if (kb >= 1024 * 1024) return '${(kb / (1024 * 1024)).toStringAsFixed(1)} GB';
    if (kb >= 1024) return '${(kb / 1024).toStringAsFixed(1)} MB';
    return '$kb KB';
  }

  static String _fmtBytes(int bytes) {
    if (bytes >= 1024 * 1024 * 1024) return '${(bytes / (1024 * 1024 * 1024)).toStringAsFixed(2)} GB';
    if (bytes >= 1024 * 1024) return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB';
    if (bytes >= 1024) return '${(bytes / 1024).toStringAsFixed(0)} KB';
    return '$bytes B';
  }

  @override
  Widget build(BuildContext context) {
    final store = context.watch<CloneStore>();
    final tt = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;
    final sorted = List<CloneApp>.from(store.clones)
      ..sort((a, b) {
        final sa = _statsByKey[_key(a.packageName, a.userId)];
        final sb = _statsByKey[_key(b.packageName, b.userId)];
        final ra = sa?['running'] == true ? 1 : 0;
        final rb = sb?['running'] == true ? 1 : 0;
        if (ra != rb) return rb.compareTo(ra);
        final fa = ((sa?['dataBytes'] as num?)?.toInt() ?? 0) + ((sa?['snapshotBytes'] as num?)?.toInt() ?? 0);
        final fb = ((sb?['dataBytes'] as num?)?.toInt() ?? 0) + ((sb?['snapshotBytes'] as num?)?.toInt() ?? 0);
        return fb.compareTo(fa);
      });

    return Scaffold(
      body: BlobBackground(
        child: SafeArea(
          bottom: false,
          child: Column(
            children: [
              AppBar(
                primary: false,
                backgroundColor: Colors.transparent,
                surfaceTintColor: Colors.transparent,
                title: const Text('运行与存储管理'),
                actions: [
                  IconButton(
                    tooltip: '刷新状态',
                    onPressed: _loading || _busy ? null : _refresh,
                    icon: const Icon(Icons.refresh_rounded),
                  ),
                ],
              ),
              Expanded(
                child: RefreshIndicator(
                  onRefresh: _refresh,
                  child: ListView(
                    physics: const AlwaysScrollableScrollPhysics(parent: BouncingScrollPhysics()),
                    padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
            children: [
              Glass(
                padding: const EdgeInsets.all(16),
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text('资源总览', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
                  const SizedBox(height: 8),
                  Wrap(spacing: 12, runSpacing: 6, children: [
                    Text('运行中 $_runningCount 个', style: tt.bodyMedium?.copyWith(color: s.primary, fontWeight: FontWeight.w700)),
                    Text('内存 ${_fmtMemKb(_totalMemoryKb)}', style: tt.bodyMedium),
                    Text('数据 ${_fmtBytes(_totalDataBytes)}', style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
                    Text('快照 ${_fmtBytes(_totalSnapshotBytes)}', style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
                  ]),
                  const SizedBox(height: 12),
                  SizedBox(
                    width: double.infinity,
                    child: FilledButton.tonalIcon(
                      onPressed: _busy || !store.engineAvailable ? null : _stopAll,
                      icon: const Icon(Icons.cleaning_services_rounded, size: 18),
                      label: const Text('一键清理后台分身'),
                    ),
                  ),
                ]),
              ),
              const SizedBox(height: 14),
              if (sorted.isEmpty)
                Padding(
                  padding: const EdgeInsets.only(top: 40),
                  child: Center(child: Text('还没有分身', style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant))),
                )
              else
                Glass(
                  padding: const EdgeInsets.symmetric(vertical: 6),
                  child: Column(
                    children: [
                      for (final c in sorted)
                        Builder(builder: (_) {
                          final st = _statsByKey[_key(c.packageName, c.userId)];
                          final running = st?['running'] == true;
                          final memKb = (st?['memoryKb'] as num?)?.toInt() ?? 0;
                          final dataB = (st?['dataBytes'] as num?)?.toInt() ?? 0;
                          final snapB = (st?['snapshotBytes'] as num?)?.toInt() ?? 0;
                          final statusText = running ? '运行中 · ${_fmtMemKb(memKb)}' : '已休眠';
                          final sub = '$statusText\n数据 ${_fmtBytes(dataB)} · 快照 ${_fmtBytes(snapB)}';
                          return ListTile(
                            leading: AppIcon(packageName: c.packageName, label: c.customName, size: 40),
                            title: Text(c.customName, maxLines: 1, overflow: TextOverflow.ellipsis),
                            subtitle: Text(sub, maxLines: 2, overflow: TextOverflow.ellipsis),
                            trailing: running
                                ? TextButton(
                                    onPressed: _busy ? null : () => _stopOne(c),
                                    child: Text('强杀', style: TextStyle(color: s.error, fontWeight: FontWeight.w700)),
                                  )
                                : Icon(Icons.chevron_right_rounded, color: s.onSurfaceVariant),
                            onTap: () async {
                              await Navigator.of(context).push(
                                CupertinoPageRoute(builder: (_) => CloneDetailScreen(uid: c.uid)),
                              );
                              if (mounted) await _refresh();
                            },
                          );
                        }),
                    ],
                  ),
                ),
            ],
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
