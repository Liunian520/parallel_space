import 'dart:async';

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../models/app_info.dart';
import '../models/clone_app.dart';
import '../services/clone_actions.dart';
import '../services/clone_filter.dart';
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import '../state/private_space_store.dart';
import '../widgets/app_icon.dart';
import '../widgets/blob_background.dart';
import '../widgets/clone_gms_section.dart';
import '../widgets/compat_mode_section.dart';
import '../widgets/glass.dart';
import '../widgets/group_tag_sheet.dart';
import '../widgets/default_clone_section.dart';
import '../widgets/device_identity_section.dart';
import '../widgets/env_notification_section.dart';
import '../widgets/location_section.dart';
import '../widgets/privacy_sandbox_section.dart';
import '../widgets/section_tile.dart';
import '../widgets/snapshot_section.dart';
import 'clone_runtime_screen.dart';
import 'home_screen.dart';
import 'vault_screen.dart';

enum _DetailTab {
  all('全部'),
  quick('常用'),
  privacy('隐私与环境'),
  location('定位'),
  backup('备份与省电');

  const _DetailTab(this.label);
  final String label;
}

class CloneDetailScreen extends StatefulWidget {
  const CloneDetailScreen({super.key, required this.uid});
  final String uid;

  @override
  State<CloneDetailScreen> createState() => _CloneDetailScreenState();
}

class _CloneDetailScreenState extends State<CloneDetailScreen> {
  static const _freezeOptions = [0, 5, 15, 30, 60, 180];
  int _reloadEpoch = 0;
  _DetailTab _tab = _DetailTab.all;

  bool _showTab(_DetailTab target) => _tab == _DetailTab.all || _tab == target;

  Future<void> _rename(BuildContext context, CloneStore store, CloneApp c) => renameClone(context, c);

  Future<void> _stopProcess(BuildContext context, CloneStore store, CloneApp c) async {
    final r = await NativeBridge.stopVirtual(c.packageName, userId: c.userId);
    if (!context.mounted) return;
    if (r['r'] == 'ok') {
      store.markStopped(c.uid);
      showGlassSnack(context, '已停止「${c.customName}」进程');
    } else {
      showGlassSnack(context, r['detail']?.toString() ?? '停止失败');
    }
  }

  Future<void> _editGroupTag(BuildContext context, CloneStore store, CloneApp c) async {
    final picked = await showGroupTagSheet(
      context,
      cloneName: c.customName,
      currentTag: c.groupTag,
      existingTags: store.allGroupTags,
    );
    if (picked == null || !context.mounted) return;
    final normalized = CloneApp.normalizeGroupTag(picked);
    store.update(c, (x) => x.groupTag = normalized);
    showGlassSnack(
      context,
      normalized == null ? '已清除「${c.customName}」的分组标签' : '已将「${c.customName}」归入「$normalized」',
    );
  }

  Future<void> _toggleFingerprint(BuildContext context, CloneStore store, CloneApp c, bool v) async {
    if (v) {
      final ok = await context.read<PrivateSpaceStore>().canUseBiometrics();
      if (!context.mounted) return;
      if (!ok) {
        showGlassSnack(context, '此设备未录入指纹/面容或不支持生物识别');
        return;
      }
    }
    store.update(c, (c) => c.fingerprintLock = v);
  }

  void _togglePassword(BuildContext context, CloneStore store, CloneApp c, bool v) {
    if (v && !context.read<PrivateSpaceStore>().hasPin) {
      showGlassSnack(context, '请先在私密空间中设置 PIN，密码锁使用同一个 PIN');
      return;
    }
    store.update(c, (c) => c.passwordLock = v);
  }

  @override
  Widget build(BuildContext context) {
    final store = context.watch<CloneStore>();
    final priv = context.watch<PrivateSpaceStore>();
    final c = store.byId(widget.uid);
    final tt = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;

    if (c == null) return const Scaffold(body: Center(child: Text('分身不存在')));
    // 私密分身：私密空间被自动锁定后（例如 App 进入后台），详情页同步隐藏。
    if (c.isPrivate && !priv.unlocked && priv.hasPin) {
      return Scaffold(
        body: BlobBackground(
          child: Center(
            child: Column(mainAxisSize: MainAxisSize.min, children: [
              Icon(Icons.lock_rounded, size: 48, color: s.primary),
              const SizedBox(height: 12),
              Text('私密空间已锁定', style: tt.titleLarge),
              const SizedBox(height: 16),
              FilledButton(onPressed: () => Navigator.of(context).maybePop(), child: const Text('返回')),
            ]),
          ),
        ),
      );
    }
    final running = store.isRunning(c.uid) && !c.frozen;
    final memKb = store.runningMemoryKb(c.uid);
    final group = CloneApp.normalizeGroupTag(c.groupTag);
    final dark = Theme.of(context).brightness == Brightness.dark;
    final runningColor = dark ? const Color(0xFF4ADE80) : const Color(0xFF16A34A);
    final tabs = [
      for (final tab in _DetailTab.values)
        if (tab != _DetailTab.privacy || store.engineAvailable) tab,
    ];
    if (!tabs.contains(_tab)) {
      _tab = _DetailTab.all;
    }

    return Scaffold(
      body: BlobBackground(
        child: CustomScrollView(physics: const BouncingScrollPhysics(), slivers: [
          SliverAppBar(backgroundColor: Colors.transparent, surfaceTintColor: Colors.transparent, title: const Text('分身详情')),
          SliverPadding(
            padding: const EdgeInsets.fromLTRB(20, 8, 20, 40),
            sliver: SliverList.list(children: [
              Glass(
                padding: const EdgeInsets.all(24),
                child: Column(children: [
                  AppIcon(packageName: c.packageName, label: c.customName, size: 88),
                  const SizedBox(height: 16),
                  Text(c.customName,
                      maxLines: 2, textAlign: TextAlign.center, style: tt.headlineSmall?.copyWith(fontWeight: FontWeight.w800)),
                  const SizedBox(height: 4),
                  Text(
                    [if (c.customName != c.appName) c.appName, if (c.userId > 0) '实例 ${c.userId + 1}', if (c.version.isNotEmpty) 'v${c.version}', c.category.label].join(' · '),
                    textAlign: TextAlign.center,
                    style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant),
                  ),
                  const SizedBox(height: 4),
                  Text(c.packageName, style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant)),
                  const SizedBox(height: 12),
                  Wrap(
                    alignment: WrapAlignment.center,
                    spacing: 8,
                    runSpacing: 6,
                    children: [
                      if (store.engineAvailable)
                        _DetailStatusPill(
                          color: c.frozen ? s.primary : (running ? runningColor : s.onSurfaceVariant),
                          icon: c.frozen ? Icons.ac_unit_rounded : (running ? Icons.circle : Icons.bedtime_outlined),
                          iconSize: running ? 9 : 13,
                          label: c.frozen
                              ? '已冻结'
                              : (running
                                  ? (memKb > 0 ? '运行中 · ${formatMemoryKb(memKb)}' : '运行中')
                                  : '已休眠'),
                        ),
                      _DetailStatusPill(
                        color: group != null ? s.primary : s.onSurfaceVariant,
                        icon: Icons.label_outline_rounded,
                        label: group != null ? '分组：$group' : '+ 分组',
                        onTap: () => _editGroupTag(context, store, c),
                      ),
                      if (c.locked)
                        _DetailStatusPill(
                          color: s.secondary,
                          icon: Icons.lock_rounded,
                          label: '已加锁',
                        ),
                      if (c.ephemeral)
                        _DetailStatusPill(
                          color: s.error,
                          icon: Icons.local_fire_department_rounded,
                          label: '阅后即焚',
                        ),
                    ],
                  ),
                  const SizedBox(height: 16),
                  Wrap(alignment: WrapAlignment.center, spacing: 12, runSpacing: 10, children: [
                    FilledButton.icon(
                      onPressed: () => openClone(Navigator.of(context), c),
                      icon: const Icon(Icons.open_in_new_rounded),
                      label: const Text('打开'),
                    ),
                    if (store.engineAvailable)
                      FilledButton.tonalIcon(
                        onPressed: () => openCloneFreeform(Navigator.of(context), c),
                        icon: const Icon(Icons.picture_in_picture_alt_rounded),
                        label: const Text('小窗打开'),
                      ),
                    if (store.engineAvailable && running)
                      FilledButton.tonalIcon(
                        style: FilledButton.styleFrom(
                          foregroundColor: s.error,
                          backgroundColor: s.errorContainer.withValues(alpha: 0.72),
                        ),
                        onPressed: () => _stopProcess(context, store, c),
                        icon: const Icon(Icons.stop_circle_outlined),
                        label: const Text('强杀'),
                      ),
                    FilledButton.tonalIcon(
                      onPressed: () => _rename(context, store, c),
                      icon: const Icon(Icons.edit_rounded),
                      label: const Text('改名'),
                    ),
                    FilledButton.tonalIcon(
                      onPressed: () async {
                        final n = await cloneAnotherInstance(context, c);
                        if (n != null && context.mounted) {
                          unawaited(Navigator.of(context)
                              .pushReplacement(CupertinoPageRoute(builder: (_) => CloneDetailScreen(uid: n.uid))));
                        }
                      },
                      icon: const Icon(Icons.library_add_rounded),
                      label: const Text('再分身一个'),
                    ),
                    FilledButton.tonalIcon(
                      onPressed: () => pinCloneToHome(context, c),
                      icon: const Icon(Icons.add_to_home_screen_rounded),
                      label: const Text('添加到桌面'),
                    ),
                  ]),
                ]),
              ),
              Padding(
                padding: const EdgeInsets.only(top: 14, bottom: 2),
                child: Wrap(
                  spacing: 8,
                  runSpacing: 6,
                  children: [
                    for (final tab in tabs)
                      ChoiceChip(
                        label: Text(tab.label),
                        selected: _tab == tab,
                        showCheckmark: false,
                        visualDensity: VisualDensity.compact,
                        shape: const StadiumBorder(),
                        onSelected: (_) => setState(() => _tab = tab),
                      ),
                  ],
                ),
              ),
              if (c.ephemeral && _showTab(_DetailTab.quick))
                SectionCard(title: '无痕临时沙盒', children: [
                  GlassTile(
                    icon: Icons.auto_delete_rounded,
                    title: '退出分身返回后自动焚毁',
                    subtitle: c.autoBurnOnReturn
                        ? '已开启，从临时分身返回 Alter Ego 时将自动清空进程与本地数据'
                        : '已关闭自动焚毁，可在需要时点击下方手动彻底清理',
                    trailing: Switch(
                      value: c.autoBurnOnReturn,
                      onChanged: (v) => store.update(c, (x) => x.autoBurnOnReturn = v),
                    ),
                  ),
                  GlassTile(
                    icon: Icons.local_fire_department_rounded,
                    title: '立即焚毁并清空全部痕迹',
                    subtitle: '立即结束进程并永久删除该临时沙盒所有本地数据与配置',
                    danger: true,
                    onTap: () async {
                      if (!await confirmDelete(context, c) || !context.mounted) return;
                      if (await deleteClone(context, c) && context.mounted) Navigator.of(context).pop();
                    },
                  ),
                ]),
              if (_showTab(_DetailTab.quick)) DefaultCloneSection(clone: c),
              if (_showTab(_DetailTab.quick))
                SectionCard(title: '隐私', children: [
                  GlassTile(
                    icon: Icons.fingerprint_rounded,
                    title: '指纹解锁',
                    subtitle: '打开分身前通过系统生物识别验证',
                    trailing: Switch(value: c.fingerprintLock, onChanged: (v) => _toggleFingerprint(context, store, c, v)),
                  ),
                  GlassTile(
                    icon: Icons.password_rounded,
                    title: '密码锁',
                    subtitle: '打开前输入 App PIN（与私密空间相同）',
                    trailing: Switch(value: c.passwordLock, onChanged: (v) => _togglePassword(context, store, c, v)),
                  ),
                  GlassTile(
                    icon: Icons.lock_person_rounded,
                    title: '放入私密空间',
                    subtitle: priv.hasPin ? '从主屏和桌面小组件中隐藏' : '需先在私密空间中设置 PIN',
                    trailing: Switch(
                      value: c.isPrivate,
                      onChanged: (v) {
                        if (v && !priv.hasPin) {
                          showGlassSnack(context, '请先打开主屏右上角的私密空间并设置 PIN');
                          return;
                        }
                        store.update(c, (c) => c.isPrivate = v);
                      },
                    ),
                  ),
                ]),
              if (_showTab(_DetailTab.quick))
                CompatModeSection(key: ValueKey('compat-${c.uid}-$_reloadEpoch'), clone: c),
              if (_showTab(_DetailTab.privacy))
                DeviceIdentitySection(key: ValueKey('dev-${c.uid}-$_reloadEpoch'), clone: c),
              if (_showTab(_DetailTab.privacy))
                PrivacySandboxSection(key: ValueKey('priv-${c.uid}-$_reloadEpoch'), clone: c),
              if (_showTab(_DetailTab.privacy))
                EnvNotificationSection(key: ValueKey('env-${c.uid}-$_reloadEpoch'), clone: c),
              if (_showTab(_DetailTab.privacy) && store.engineAvailable)
                CloneGmsSection(key: ValueKey('gms-${c.uid}-$_reloadEpoch'), clone: c),
              if (_showTab(_DetailTab.location))
                LocationSection(key: ValueKey('loc-${c.uid}-$_reloadEpoch'), clone: c),
              if (_showTab(_DetailTab.backup))
                SnapshotSection(
                  clone: c,
                  onRestored: () {
                    if (mounted) setState(() => _reloadEpoch++);
                  },
                ),
              if (_showTab(_DetailTab.backup))
                SectionCard(title: '省电', children: [
                  if (store.engineAvailable) ...[
                    GlassTile(
                      icon: Icons.stop_circle_outlined,
                      title: '停止运行中的进程',
                      subtitle: '立即强杀该分身后台进程并释放内存',
                      onTap: () => _stopProcess(context, store, c),
                    ),
                    GlassTile(
                      icon: Icons.memory_rounded,
                      title: '运行与存储管理',
                      subtitle: '查看所有分身内存与快照空间占用',
                      onTap: () => Navigator.of(context).push(
                        CupertinoPageRoute(builder: (_) => const CloneRuntimeScreen()),
                      ),
                    ),
                  ],
                  GlassTile(
                    icon: Icons.ac_unit_rounded,
                    title: '冻结后台',
                    subtitle: '由系统暂停该应用：不能运行、不在后台耗电，打开分身时自动解冻',
                    trailing: Switch(value: c.frozen, onChanged: (v) => setCloneFrozen(context, c, v)),
                  ),
                  GlassTile(
                    icon: Icons.timer_outlined,
                    title: '自动冻结',
                    subtitle: c.autoFreezeMin == 0 ? '关闭' : '闲置 ${_fmtMin(c.autoFreezeMin)} 后自动冻结',
                    trailing: PopupMenuButton<int>(
                      tooltip: '选择时间',
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18)),
                      initialValue: c.autoFreezeMin,
                      onSelected: (v) => store.update(c, (c) {
                        c.autoFreezeMin = v;
                        c.lastActiveMs = DateTime.now().millisecondsSinceEpoch;
                      }),
                      itemBuilder: (_) => [
                        for (final m in _freezeOptions) PopupMenuItem(value: m, child: Text(m == 0 ? '关闭' : _fmtMin(m))),
                      ],
                      child: const Padding(padding: EdgeInsets.all(8), child: Icon(Icons.expand_more_rounded)),
                    ),
                  ),
                  GlassTile(
                      icon: Icons.query_stats_rounded,
                      title: '用量统计',
                      subtitle: store.engineAvailable
                          ? '这里只统计个人空间中的原应用，不包含分身'
                          : '工作资料与个人空间由系统隔离，无法从这里读取该分身的用量',
                    ),
                ]),
              if (_showTab(_DetailTab.quick))
                SectionCard(title: '密码本', children: [
                  GlassTile(
                    icon: Icons.key_rounded,
                    title: '管理此分身账号',
                    subtitle: '添加或编辑该分身的登录账号，工具箱可一键填入',
                    onTap: () => openVaultScreen(context, initialPackage: c.uid, openEditor: true),
                  ),
                ]),
              if (_showTab(_DetailTab.quick))
                SectionCard(title: '管理', children: [
                  GlassTile(
                    icon: Icons.delete_forever_rounded,
                    title: '移除分身',
                    subtitle: store.engineAvailable
                        ? '从 Alter Ego 删除这份分身，不影响个人空间中的原应用'
                        : '隐藏工作资料中的这份应用，数据保留；不影响个人空间中的原应用',
                    danger: true,
                    onTap: () async {
                      if (!await confirmDelete(context, c) || !context.mounted) return;
                      if (await deleteClone(context, c) && context.mounted) Navigator.of(context).pop();
                    },
                  ),
                ]),
            ]),
          ),
        ]),
      ),
    );
  }

  static String _fmtMin(int m) => m >= 60 ? '${m ~/ 60} 小时' : '$m 分钟';
}

class _DetailStatusPill extends StatelessWidget {
  const _DetailStatusPill({
    required this.color,
    required this.icon,
    required this.label,
    this.iconSize = 13,
    this.onTap,
  });

  final Color color;
  final IconData icon;
  final String label;
  final double iconSize;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final child = Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.13),
        borderRadius: BorderRadius.circular(999),
      ),
      child: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(icon, size: iconSize, color: color),
          const SizedBox(width: 5),
          Flexible(
            child: Text(
              label,
              maxLines: 1,
              overflow: TextOverflow.ellipsis,
              style: Theme.of(context).textTheme.labelSmall?.copyWith(
                    color: color,
                    fontWeight: FontWeight.w700,
                  ),
            ),
          ),
        ],
      ),
    );
    if (onTap == null) return child;
    return Material(
      color: Colors.transparent,
      child: InkWell(
        borderRadius: BorderRadius.circular(999),
        onTap: onTap,
        child: child,
      ),
    );
  }
}
