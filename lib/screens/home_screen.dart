import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../models/clone_app.dart';
import '../services/clone_actions.dart';
import '../services/clone_filter.dart';
import '../services/native_bridge.dart';
import '../services/update_manifest.dart';
import '../services/update_service.dart';
import '../state/clone_store.dart';
import '../state/location_store.dart';
import '../state/settings_store.dart';
import '../theme/app_theme.dart';
import '../widgets/announcement_sheet.dart';
import '../widgets/empty_state.dart';
import '../widgets/glass.dart';
import '../widgets/group_tag_sheet.dart';
import '../widgets/pressable.dart';
import '../widgets/reorderable_clone_grid.dart';
import '../widgets/text_input_dialog.dart';
import '../widgets/update_sheet.dart';
import '../widgets/work_onboarding.dart';
import 'add_clone_screen.dart';
import 'clone_detail_screen.dart';
import 'mock_location_screen.dart';
import 'private_space_screen.dart';
import 'vault_screen.dart';

/// 移除分身：在工作资料中隐藏该应用（数据保留，可再次复制恢复）。若正在模拟定位则先停止。
Future<bool> deleteClone(BuildContext context, CloneApp c) async {
  final store = context.read<CloneStore>();
  final vs = await NativeBridge.virtualStatus();
  String r;
  String? detail;
  if (vs['available'] == true) {
    // 只删这个实例（userId）的数据；同一应用的其他分身不受影响
    final m = await NativeBridge.deleteVirtual(c.packageName, userId: c.userId);
    r = m['r'] as String? ?? 'error';
    detail = m['detail'] as String?;
  } else {
    r = await NativeBridge.hideWorkApp(c.packageName);
  }
  if (r != 'ok') {
    if (context.mounted) showGlassSnack(context, '移除失败：${detail ?? r}');
    return false;
  }
  // 引擎已经删掉。停模拟定位可以因界面卸下而跳过，名单和默认必须落盘。
  if (context.mounted) {
    final loc = context.read<LocationStore>();
    if (loc.activeCloneUid == c.uid) loc.stopRoute();
  }
  if (store.mockingUid == c.uid) {
    try {
      await NativeBridge.stopMock();
    } catch (_) {}
  }
  store.remove(c.uid);
  return true;
}

Future<bool> confirmDelete(BuildContext context, CloneApp c) async =>
    await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('删除分身'),
        content: Text('「${c.customName}」将从虚拟空间中删除，不会影响个人空间中的原应用。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(
            style: FilledButton.styleFrom(backgroundColor: Theme.of(ctx).colorScheme.error),
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('删除'),
          ),
        ],
      ),
    ) ??
    false;

class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key, required this.onOpenSettings});
  final VoidCallback onOpenSettings;

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> {
  final TextEditingController _searchCtrl = TextEditingController();
  bool _searchExpanded = false;
  String _query = '';
  String _scope = 'all';
  bool _stoppingAll = false;

  @override
  void dispose() {
    _searchCtrl.dispose();
    super.dispose();
  }

  void _add(BuildContext context) =>
      Navigator.of(context).push(CupertinoPageRoute(builder: (_) => const AddCloneScreen()));

  Future<void> _rename(BuildContext context) async {
    final settings = context.read<SettingsStore>();
    final v = await showTextInputDialog(context, title: '自定义标题', initial: settings.spaceTitle, maxLength: 10);
    if (v != null && v.isNotEmpty) settings.set((s) => s.spaceTitle = v);
  }

  Future<void> _stopOne(CloneStore store, CloneApp c) async {
    final r = await NativeBridge.stopVirtual(c.packageName, userId: c.userId);
    if (!mounted) return;
    if (r['r'] == 'ok') {
      store.markStopped(c.uid);
      showGlassSnack(context, '已停止「${c.customName}」');
    } else {
      showGlassSnack(context, r['detail']?.toString() ?? '停止失败');
    }
  }

  Future<void> _stopAllRunning(CloneStore store) async {
    if (_stoppingAll || !store.engineAvailable) return;
    setState(() => _stoppingAll = true);
    final items = [
      for (final c in store.clones) {'pkg': c.packageName, 'userId': c.userId},
    ];
    final res = await NativeBridge.stopAllVirtualClones(items);
    if (!mounted) return;
    setState(() => _stoppingAll = false);
    if (res['r'] == 'ok') {
      store.clearAllRunning();
      final stopped = (res['stopped'] as num?)?.toInt() ?? 0;
      final freedKb = (res['freedMemoryKb'] as num?)?.toInt() ?? 0;
      showGlassSnack(
        context,
        stopped == 0 ? '当前没有运行中的分身' : '已清理 $stopped 个后台分身（释放 ${formatMemoryKb(freedKb)}）',
      );
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '清理失败');
    }
  }

  Future<void> _editGroupTag(CloneStore store, CloneApp c) async {
    final picked = await showGroupTagSheet(
      context,
      cloneName: c.customName,
      currentTag: c.groupTag,
      existingTags: store.allGroupTags,
    );
    if (picked == null || !mounted) return;
    final normalized = CloneApp.normalizeGroupTag(picked);
    store.update(c, (x) => x.groupTag = normalized);
    showGlassSnack(
      context,
      normalized == null ? '已清除「${c.customName}」的分组标签' : '已将「${c.customName}」归入「$normalized」',
    );
  }

  @override
  Widget build(BuildContext context) {
    final store = context.watch<CloneStore>();
    final loc = context.watch<LocationStore>();
    final title = context.select<SettingsStore, String>((s) => s.spaceTitle);
    final tapToLaunch = context.select<SettingsStore, bool>((s) => s.tapCardToLaunch);
    final homeLayout = context.select<SettingsStore, HomeCardLayout>((s) => s.homeCardLayout);
    final bannerAnns = context.select<UpdateService, List<AppAnnouncement>>((u) => u.bannerAnnouncements);
    final maint = context.select<UpdateService, AppMaintenance>((u) => u.maintenance);
    final availUpd = context.select<UpdateService, UpdateManifest?>((u) => u.availableManifest);
    final dlState = context.select<UpdateService, UpdateDownloadState>((u) => u.downloadState);
    final tt = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;
    final visible = store.visibleClones;
    final ready = store.ready;
    final bootPending =
        !ready && !store.initialCheckDone && store.workState == WorkState.unknown && store.engineError == null;
    final showCachedClones = bootPending && !store.isEmpty;
    final uiReady = ready || showCachedClones;
    final runningUids = store.runningUids;
    final chips = buildHomeFilterChips(visible, runningUids: runningUids);
    final effectiveScope = resolveEffectiveScope(_scope, chips);
    if (_scope != effectiveScope) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted && _scope != effectiveScope) {
          setState(() => _scope = effectiveScope);
        }
      });
    }
    final filtered = filterVisibleClones(
      visible,
      query: _query,
      scope: effectiveScope,
      runningUids: runningUids,
    );
    final isFiltering = _query.trim().isNotEmpty || effectiveScope != 'all';

    final String subtitleText;
    if (bootPending && !showCachedClones) {
      subtitleText = '';
    } else if (!uiReady) {
      subtitleText = '进程内虚拟引擎分身（不依赖工作资料）';
    } else if (isFiltering) {
      subtitleText = '显示 ${filtered.length} / ${visible.length} 个分身';
    } else if (store.runningCount > 0) {
      subtitleText = '${visible.length} 个分身 · ${store.runningCount} 个运行中';
    } else {
      subtitleText = '${visible.length} 个分身 · 长按拖拽排序';
    }

    Widget headerButton(IconData icon, String tip, VoidCallback onTap) => Padding(
          padding: const EdgeInsets.only(left: 8),
          child: Glass(
            radius: 20,
            child: Tooltip(
              message: tip,
              child: Pressable(
                radius: 20,
                onTap: onTap,
                child: Padding(padding: const EdgeInsets.all(12), child: Icon(icon)),
              ),
            ),
          ),
        );

    final Widget body;
    if (bootPending && !showCachedClones) {
      // 首次异步探测未完成且本地尚无分身：先保持纯净渐变底，避免“正在检测…”引导卡一闪而过
      body = const SizedBox.shrink(key: ValueKey('boot_pending'));
    } else if (!uiReady) {
      // 引擎未就绪且工作资料也非 ready：说明虚拟化 / 遗留工作资料状态
      body = const WorkOnboarding(key: ValueKey('onboarding'));
    } else if (store.isEmpty) {
      body = EmptyState(key: const ValueKey('empty'), onAdd: () => _add(context));
    } else {
      final headerSlivers = <Widget>[
        SliverToBoxAdapter(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(20, 6, 20, 4),
            child: Glass(
              radius: 18,
              padding: const EdgeInsets.fromLTRB(12, 2, 6, 2),
              child: Row(
                children: [
                  Icon(Icons.search_rounded, size: 20, color: s.onSurfaceVariant),
                  const SizedBox(width: 8),
                  Expanded(
                    child: (_searchExpanded || _query.isNotEmpty)
                        ? TextField(
                            controller: _searchCtrl,
                            autofocus: true,
                            onChanged: (v) => setState(() => _query = v),
                            textInputAction: TextInputAction.search,
                            style: tt.bodyMedium,
                            decoration: InputDecoration(
                              hintText: '搜索分身、包名或分组',
                              hintStyle: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant),
                              border: InputBorder.none,
                              isDense: true,
                              contentPadding: const EdgeInsets.symmetric(vertical: 10),
                            ),
                          )
                        : InkWell(
                            borderRadius: BorderRadius.circular(12),
                            onTap: () => setState(() => _searchExpanded = true),
                            child: Padding(
                              padding: const EdgeInsets.symmetric(vertical: 10),
                              child: Text(
                                '搜索分身、包名或分组',
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant),
                              ),
                            ),
                          ),
                  ),
                  if (_searchExpanded || _query.isNotEmpty)
                    IconButton(
                      tooltip: '清空搜索',
                      visualDensity: VisualDensity.compact,
                      onPressed: () {
                        _searchCtrl.clear();
                        setState(() {
                          _query = '';
                          _searchExpanded = false;
                        });
                      },
                      icon: Icon(Icons.close_rounded, size: 18, color: s.onSurfaceVariant),
                    ),
                  Tooltip(
                    message: tapToLaunch ? '当前：单击直接打开分身（点击切换为进详情）' : '当前：单击进详情（点击切换为直接打开）',
                    child: InkWell(
                      borderRadius: BorderRadius.circular(12),
                      onTap: () {
                        final next = !tapToLaunch;
                        context.read<SettingsStore>().set((st) => st.tapCardToLaunch = next);
                        showGlassSnack(
                          context,
                          next ? '已切换为「单击卡片直接打开分身」' : '已切换为「单击卡片进入分身详情」',
                        );
                      },
                      child: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                        decoration: BoxDecoration(
                          color: tapToLaunch
                              ? s.primary.withValues(alpha: 0.16)
                              : s.surfaceContainerHighest.withValues(alpha: 0.55),
                          borderRadius: BorderRadius.circular(12),
                        ),
                        child: Row(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            Icon(
                              tapToLaunch ? Icons.flash_on_rounded : Icons.touch_app_outlined,
                              size: 15,
                              color: tapToLaunch ? s.primary : s.onSurfaceVariant,
                            ),
                            const SizedBox(width: 4),
                            Text(
                              tapToLaunch ? '直启' : '详情',
                              style: tt.labelSmall?.copyWith(
                                color: tapToLaunch ? s.primary : s.onSurfaceVariant,
                                fontWeight: FontWeight.w700,
                              ),
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(width: 4),
                  PopupMenuButton<HomeCardLayout>(
                    key: const ValueKey('home_layout_switch'),
                    tooltip: '排列方式：${homeLayout.label}（点击切换）',
                    initialValue: homeLayout,
                    padding: EdgeInsets.zero,
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(18)),
                    onSelected: (picked) {
                      if (picked == homeLayout) return;
                      context.read<SettingsStore>().set((st) => st.homeCardLayout = picked);
                      showGlassSnack(context, '已切换为「${picked.label}」');
                    },
                    itemBuilder: (_) => [
                      for (final v in HomeCardLayout.values)
                        PopupMenuItem<HomeCardLayout>(
                          value: v,
                          child: Row(
                            children: [
                              Icon(
                                v.icon,
                                size: 20,
                                color: v == homeLayout ? s.primary : s.onSurfaceVariant,
                              ),
                              const SizedBox(width: 10),
                              Expanded(
                                child: Text(
                                  v.menuLabel,
                                  style: tt.bodyMedium?.copyWith(
                                    color: v == homeLayout ? s.primary : null,
                                    fontWeight: v == homeLayout ? FontWeight.w700 : null,
                                  ),
                                ),
                              ),
                              if (v == homeLayout) Icon(Icons.check_rounded, size: 18, color: s.primary),
                            ],
                          ),
                        ),
                    ],
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
                      decoration: BoxDecoration(
                        color: s.surfaceContainerHighest.withValues(alpha: 0.55),
                        borderRadius: BorderRadius.circular(12),
                      ),
                      child: Icon(homeLayout.icon, size: 16, color: s.onSurfaceVariant),
                    ),
                  ),
                ],
              ),
            ),
          ),
        ),
        SliverToBoxAdapter(
          child: SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.fromLTRB(20, 4, 20, 4),
            child: Row(
              children: [
                for (var i = 0; i < chips.length; i++) ...[
                  ChoiceChip(
                    label: Text(chips[i].displayText),
                    selected: effectiveScope == chips[i].scope,
                    showCheckmark: false,
                    visualDensity: VisualDensity.compact,
                    shape: const StadiumBorder(),
                    onSelected: (_) => setState(() => _scope = chips[i].scope),
                  ),
                  const SizedBox(width: 8),
                  if (chips[i].scope == 'running' && store.engineAvailable && store.runningCount > 0) ...[
                    ActionChip(
                      avatar: Icon(Icons.cleaning_services_rounded, size: 15, color: s.error),
                      label: Text(_stoppingAll ? '清理中…' : '清理后台'),
                      visualDensity: VisualDensity.compact,
                      shape: const StadiumBorder(),
                      onPressed: _stoppingAll ? null : () => _stopAllRunning(store),
                    ),
                    const SizedBox(width: 8),
                  ],
                ],
                if (!chips.any((c) => c.scope == 'running') && store.engineAvailable && store.runningCount > 0) ...[
                  ActionChip(
                    avatar: Icon(Icons.cleaning_services_rounded, size: 15, color: s.error),
                    label: Text(_stoppingAll ? '清理中…' : '清理后台'),
                    visualDensity: VisualDensity.compact,
                    shape: const StadiumBorder(),
                    onPressed: _stoppingAll ? null : () => _stopAllRunning(store),
                  ),
                  const SizedBox(width: 8),
                ],
                ActionChip(
                  avatar: Icon(Icons.my_location_rounded, size: 15, color: loc.globalMockActive ? s.tertiary : s.primary),
                  label: Text(loc.globalMockActive ? '定位运行中' : '定位工具'),
                  visualDensity: VisualDensity.compact,
                  shape: const StadiumBorder(),
                  onPressed: () => Navigator.of(context).push(
                    CupertinoPageRoute(builder: (_) => const MockLocationScreen()),
                  ),
                ),
              ],
            ),
          ),
        ),
      ];

      body = ReorderableCloneGrid(
        key: const ValueKey('grid'),
        clones: filtered,
        layout: homeLayout,
        reorderEnabled: !isFiltering,
        tapToLaunch: tapToLaunch,
        isRunning: (c) => store.isRunning(c.uid),
        onStop: store.engineAvailable ? (c) => _stopOne(store, c) : null,
        onSetGroup: (c) => _editGroupTag(store, c),
        headerSlivers: headerSlivers,
        emptySliver: SliverFillRemaining(
          hasScrollBody: false,
          child: Center(
            child: Padding(
              padding: const EdgeInsets.fromLTRB(24, 24, 24, 120),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(Icons.search_off_rounded, size: 44, color: s.onSurfaceVariant),
                  const SizedBox(height: 10),
                  Text('没有找到匹配的分身', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w700)),
                  const SizedBox(height: 6),
                  Text('试试更换关键词或重置筛选条件', style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant)),
                  const SizedBox(height: 14),
                  FilledButton.tonalIcon(
                    onPressed: () {
                      _searchCtrl.clear();
                      setState(() {
                        _query = '';
                        _searchExpanded = false;
                        _scope = 'all';
                      });
                    },
                    icon: const Icon(Icons.restart_alt_rounded, size: 18),
                    label: const Text('重置筛选'),
                  ),
                ],
              ),
            ),
          ),
        ),
        onReorder: store.reorderByUid,
        onTap: (c) => Navigator.of(context).push(CupertinoPageRoute(builder: (_) => CloneDetailScreen(uid: c.uid))),
        onOpen: (c) => openClone(Navigator.of(context), c),
        onOpenFreeform: store.engineAvailable ? (c) => openCloneFreeform(Navigator.of(context), c) : null,
        onPin: (c) => pinCloneToHome(context, c),
        onRename: (c) => renameClone(context, c),
        onAnother: (c) => cloneAnotherInstance(context, c),
        onOpenPackage: (c) => openPackage(Navigator.of(context), c.packageName),
        showPackageLaunch: (c) => store.instancesOf(c.packageName).length > 1,
        isDefault: store.isDefaultClone,
        mockingUid: store.mockingUid,
        isMocking: (c) => store.mockingUid == c.uid || store.isCloneMocking(c.uid),
        onDelete: (c) async {
          if (!await confirmDelete(context, c) || !context.mounted) return;
          if (await deleteClone(context, c) && context.mounted) showGlassSnack(context, '已移除「${c.customName}」');
        },
      );
    }

    return Stack(children: [
      SafeArea(
        bottom: false,
        child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(24, 20, 16, 4),
            child: Row(children: [
              Expanded(
                child: GestureDetector(
                  onLongPress: () => _rename(context),
                  onDoubleTap: () => _rename(context),
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    ShaderMask(
                      shaderCallback: (r) => AppTheme.brandGradient(s).createShader(r),
                      child: Text(title,
                          maxLines: 1, overflow: TextOverflow.ellipsis, style: tt.headlineMedium?.copyWith(color: Colors.white)),
                    ),
                    const SizedBox(height: 4),
                    Text(
                      subtitleText,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant),
                    ),
                  ]),
                ),
              ),
              if (uiReady)
                headerButton(Icons.key_rounded, '密码本', () => openVaultScreen(context)),
              if (uiReady)
                headerButton(Icons.lock_person_rounded, '私密空间',
                    () => Navigator.of(context).push(CupertinoPageRoute(builder: (_) => const PrivateSpaceScreen()))),
              headerButton(Icons.tune_rounded, '设置', widget.onOpenSettings),
            ]),
          ),
          if (!store.engineAvailable && ready && (!store.status.linked || !store.status.canInteract))
            const Padding(
              padding: EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: _SetupBanner(),
            )
          else if (!store.engineAvailable && ready)
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: _EngineBanner(error: store.engineError),
            ),
          if (maint.enabled)
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: _MaintenanceBanner(message: maint.message),
            ),
          if (loc.globalMockActive)
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: _GlobalMockBanner(
                name: loc.globalMockName,
                routeName: (!loc.isPerCloneRoute && loc.isActive) ? loc.activeRoute?.name : null,
                routeProgress: (!loc.isPerCloneRoute && loc.isActive) ? loc.progress : null,
                routePaused: (!loc.isPerCloneRoute && loc.isActive) ? loc.isPaused : false,
                onToggleRoute: (!loc.isPerCloneRoute && loc.isActive)
                    ? (loc.isPaused ? loc.resumeRoute : loc.pauseRoute)
                    : null,
                onManage: () => Navigator.of(context).push(
                  CupertinoPageRoute(builder: (_) => const MockLocationScreen()),
                ),
                onStop: () async {
                  if (loc.isActive && !loc.isPerCloneRoute) loc.stopRoute();
                  await NativeBridge.stopMock();
                  if (!context.mounted) return;
                  loc.setGlobalMockState(active: false);
                  if (store.mockingUid != null) store.setMocking(null);
                  showGlassSnack(context, '已停止全局模拟定位');
                },
              ),
            ),
          if (loc.isActive && loc.isPerCloneRoute && loc.activeRoute != null)
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: _CloneRouteBanner(
                cloneName: store.byId(loc.activeCloneUid ?? '')?.customName,
                routeName: loc.activeRoute!.name,
                progress: loc.progress,
                paused: loc.isPaused,
                onToggle: loc.isPaused ? loc.resumeRoute : loc.pauseRoute,
                onManage: () => Navigator.of(context).push(
                  CupertinoPageRoute(builder: (_) => MockLocationScreen(initialTargetUid: loc.activeCloneUid)),
                ),
                onStop: () async {
                  final uid = loc.activeCloneUid;
                  final targetClone = uid != null ? store.byId(uid) : null;
                  loc.stopRoute();
                  if (targetClone != null) {
                    await NativeBridge.setCloneLocation(
                      pkg: targetClone.packageName,
                      userId: targetClone.userId,
                      enabled: false,
                      lat: targetClone.mockLat,
                      lng: targetClone.mockLng,
                    );
                    store.setCloneMocking(targetClone.uid, false);
                  }
                  if (!context.mounted) return;
                  showGlassSnack(context, '已停止分身路线模拟');
                },
              ),
            ),
          if (!bootPending && (!ready || store.isEmpty))
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 6),
              child: Align(
                alignment: Alignment.centerLeft,
                child: ActionChip(
                  avatar: Icon(Icons.my_location_rounded, size: 16, color: s.primary),
                  label: const Text('开发者模拟定位工具（系统全局）'),
                  visualDensity: VisualDensity.compact,
                  shape: const StadiumBorder(),
                  onPressed: () => Navigator.of(context).push(
                    CupertinoPageRoute(builder: (_) => const MockLocationScreen()),
                  ),
                ),
              ),
            ),
          if (availUpd != null || dlState.isBusy || dlState.phase == UpdateDownloadPhase.ready)
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: _UpdateBanner(manifest: availUpd, downloadState: dlState),
            ),
          if (bannerAnns.isNotEmpty)
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 8),
              child: _AnnouncementBanner(
                ann: bannerAnns.first,
                totalCount: bannerAnns.length,
                onOpenAll: () => showAnnouncementsSheet(context, context.read<UpdateService>()),
                onDismiss: () => context.read<UpdateService>().dismissAnnouncement(bannerAnns.first.id),
              ),
            ),
          const SizedBox(height: 4),
          Expanded(child: AnimatedSwitcher(duration: const Duration(milliseconds: 250), child: body)),
        ]),
      ),
      if (uiReady && !store.isEmpty)
        Positioned(
          right: 20,
          bottom: 16 + MediaQuery.paddingOf(context).bottom,
          child: FloatingActionButton.extended(
            heroTag: 'fab',
            onPressed: () => _add(context),
            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(24)),
            icon: const Icon(Icons.add_rounded),
            label: const Text('添加分身', style: TextStyle(fontWeight: FontWeight.w700)),
          ),
        ),
    ]);
  }
}


/// 虚拟引擎不可用时的诚实提示（不假装已分身）。
class _EngineBanner extends StatelessWidget {
  const _EngineBanner({this.error});
  final String? error;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final detail = (error == null || error!.isEmpty) ? '引擎未就绪' : error!;
    return Glass(
      padding: const EdgeInsets.fromLTRB(14, 12, 14, 12),
      child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Icon(Icons.warning_amber_rounded, color: s.error),
        const SizedBox(width: 10),
        Expanded(
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Text('虚拟分身引擎不可用', style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700)),
            const SizedBox(height: 4),
            Text(
              '当前无法创建或启动虚拟分身。$detail\n'
              '本版本以 NewBlackbox/Bcore 进程内虚拟化为主；工作资料路径已降级，澎湃 OS 上常因无法授权跨空间而不可用。',
              style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant, height: 1.4),
            ),
          ]),
        ),
      ]),
    );
  }
}

/// 跨资料授权 + 静默 ProfileOp 初始化（绝不打开工作资料 Flutter 页）。
class _SetupBanner extends StatefulWidget {
  const _SetupBanner();
  @override
  State<_SetupBanner> createState() => _SetupBannerState();
}

class _SetupBannerState extends State<_SetupBanner> {
  bool _busy = false;
  String? _lastDetail;

  Future<void> _authorize() async {
    setState(() => _busy = true);
    final r = await NativeBridge.requestInteractAcrossProfiles();
    if (!mounted) return;
    setState(() => _busy = false);
    showGlassSnack(
      context,
      switch (r) {
        'ok' => '已打开系统授权页，请允许「关联工作应用 / 跨空间」后返回',
        'already' => '已授权，可点「完成初始化」',
        'settings' => '请在应用详情中允许跨空间相关权限后返回',
        'unsupported' => '当前系统未提供标准授权页（澎湃 OS 可能限制工作资料管理）',
        _ => '无法打开授权页：$r',
      },
    );
    await Future<void>.delayed(const Duration(milliseconds: 400));
    if (mounted) await context.read<CloneStore>().refresh();
  }

  Future<void> _init() async {
    setState(() {
      _busy = true;
      _lastDetail = null;
    });
    final m = await NativeBridge.repairWorkLink();
    final r = m['r'] as String? ?? 'error';
    final detail = m['detail'] as String? ?? '';
    if (!mounted) return;
    if (r == 'need_permission' || r == 'security') {
      setState(() {
        _busy = false;
        _lastDetail = detail;
      });
      await showDialog<void>(
        context: context,
        builder: (ctx) => AlertDialog(
          title: const Text('需要跨空间授权'),
          content: Text(
            '系统未允许 Alter Ego 在个人空间与工作资料之间启动操作通道'
            '（CrossProfileApps.canInteractAcrossProfiles = false）。\n\n'
            '请先点「授权跨空间」，在系统页允许关联后返回再试。\n\n详情：$detail',
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('关闭')),
            FilledButton(
              onPressed: () {
                Navigator.pop(ctx);
                _authorize();
              },
              child: const Text('去授权'),
            ),
          ],
        ),
      );
      return;
    }
    if (r == 'ok') {
      await Future<void>.delayed(const Duration(milliseconds: 800));
      if (!mounted) return;
      await context.read<CloneStore>().refresh();
      if (!mounted) return;
      setState(() => _busy = false);
      showGlassSnack(context, '已请求完成初始化');
      return;
    }
    setState(() {
      _busy = false;
      _lastDetail = detail;
    });
    if (!mounted) return;
    await showDialog<void>(
      context: context,
      builder: (ctx) {
        final st = context.read<CloneStore>().status;
        return AlertDialog(
          title: const Text('无法完成初始化'),
          content: Text(
            [
              if (st.isMiui) '澎湃 OS / HyperOS 可能限制了工作资料管理通道。' else '系统拒绝了跨资料启动。',
              '',
              '结果：$r',
              '详情：$detail',
              '',
              '可选：打开系统工作资料设置，或删除工作资料后重试。本应用不会使用 VirtualApp 等私有虚拟化引擎。',
            ].join('\n'),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('关闭')),
            TextButton(
              onPressed: () {
                Navigator.pop(ctx);
                NativeBridge.openWorkProfileSettings();
              },
              child: const Text('系统设置'),
            ),
          ],
        );
      },
    );
  }

  @override
  Widget build(BuildContext context) {
    final store = context.watch<CloneStore>();
    final st = store.status;
    final s = Theme.of(context).colorScheme;
    final needAuth = !st.canInteract;
    return Glass(
      padding: const EdgeInsets.fromLTRB(14, 12, 10, 12),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          Icon(needAuth ? Icons.admin_panel_settings_rounded : Icons.link_rounded, color: s.primary),
          const SizedBox(width: 10),
          Expanded(
            child: Text(
              needAuth
                  ? '需要系统授权「跨空间 / 关联工作应用」，否则无法在工作资料中静默安装或删除分身。'
                  : '已授权跨空间，但操作通道尚未完成初始化。',
              style: Theme.of(context).textTheme.bodySmall?.copyWith(color: s.onSurfaceVariant),
            ),
          ),
        ]),
        if (_lastDetail != null) ...[
          const SizedBox(height: 6),
          Text(_lastDetail!, style: Theme.of(context).textTheme.labelSmall?.copyWith(color: s.error)),
        ],
        const SizedBox(height: 8),
        Row(children: [
          if (needAuth || st.canRequestInteract)
            TextButton(onPressed: _busy ? null : _authorize, child: const Text('授权跨空间')),
          TextButton(
            onPressed: _busy ? null : _init,
            child: _busy
                ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                : const Text('完成初始化'),
          ),
        ]),
      ]),
    );
  }
}

class _MaintenanceBanner extends StatelessWidget {
  const _MaintenanceBanner({required this.message});
  final String message;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final text = message.trim().isNotEmpty ? message.trim() : '云端更新服务维护中，稍后自动恢复';
    return Glass(
      padding: const EdgeInsets.fromLTRB(12, 10, 12, 10),
      child: Row(crossAxisAlignment: CrossAxisAlignment.center, children: [
        Icon(Icons.engineering_rounded, color: s.tertiary, size: 20),
        const SizedBox(width: 10),
        Expanded(
          child: Text(
            text,
            maxLines: 2,
            overflow: TextOverflow.ellipsis,
            style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
          ),
        ),
      ]),
    );
  }
}

class _AnnouncementBanner extends StatefulWidget {
  const _AnnouncementBanner({
    required this.ann,
    required this.totalCount,
    required this.onOpenAll,
    required this.onDismiss,
  });
  final AppAnnouncement ann;
  final int totalCount;
  final VoidCallback onOpenAll;
  final VoidCallback onDismiss;

  @override
  State<_AnnouncementBanner> createState() => _AnnouncementBannerState();
}

class _AnnouncementBannerState extends State<_AnnouncementBanner> with SingleTickerProviderStateMixin {
  AnimationController? _autoCtrl;

  @override
  void initState() {
    super.initState();
    _syncAutoDismiss();
  }

  @override
  void didUpdateWidget(covariant _AnnouncementBanner oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.ann.id != widget.ann.id || oldWidget.ann.autoDismissMs != widget.ann.autoDismissMs) {
      _disposeAutoCtrl();
      _syncAutoDismiss();
    }
  }

  void _syncAutoDismiss() {
    final ms = widget.ann.autoDismissMs;
    if (ms == null || ms < 2000) return;
    final ctrl = AnimationController(vsync: this, duration: Duration(milliseconds: ms));
    _autoCtrl = ctrl;
    ctrl.addStatusListener((status) {
      if (status == AnimationStatus.completed && mounted) {
        widget.onDismiss();
      }
    });
    ctrl.forward();
  }

  void _disposeAutoCtrl() {
    _autoCtrl?.dispose();
    _autoCtrl = null;
  }

  @override
  void dispose() {
    _disposeAutoCtrl();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final ann = widget.ann;
    final hasTitle = ann.title.trim().isNotEmpty;
    final hasContent = ann.content.trim().isNotEmpty;
    final url = ann.actionUrl;
    final ctrl = _autoCtrl;
    return Glass(
      padding: const EdgeInsets.fromLTRB(12, 8, 4, 8),
      child: InkWell(
        borderRadius: BorderRadius.circular(18),
        onTap: url != null ? () => NativeBridge.openUrl(url) : widget.onOpenAll,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Row(crossAxisAlignment: CrossAxisAlignment.center, children: [
              Icon(announcementIconData(ann.icon), color: s.primary, size: 20),
              const SizedBox(width: 10),
              Expanded(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    if (hasTitle)
                      Text(
                        ann.title.trim(),
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: tt.labelMedium?.copyWith(fontWeight: FontWeight.w700),
                      ),
                    if (hasContent)
                      Text(
                        ann.content.trim(),
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                        style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                      ),
                  ],
                ),
              ),
              if (widget.totalCount > 1)
                GestureDetector(
                  onTap: widget.onOpenAll,
                  child: Container(
                    margin: const EdgeInsets.only(left: 6),
                    padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                    decoration: BoxDecoration(
                      color: s.primaryContainer.withValues(alpha: 0.75),
                      borderRadius: BorderRadius.circular(999),
                    ),
                    child: Text(
                      '1/${widget.totalCount}',
                      style: tt.labelSmall?.copyWith(color: s.onPrimaryContainer, fontWeight: FontWeight.w700),
                    ),
                  ),
                ),
              if (url != null) ...[
                const SizedBox(width: 4),
                Icon(Icons.open_in_new_rounded, size: 16, color: s.primary),
              ],
              IconButton(
                tooltip: '关闭公告',
                visualDensity: VisualDensity.compact,
                onPressed: widget.onDismiss,
                icon: Icon(Icons.close_rounded, size: 18, color: s.onSurfaceVariant),
              ),
            ]),
            if (ctrl != null && ann.showProgress) ...[
              const SizedBox(height: 6),
              AnimatedBuilder(
                animation: ctrl,
                builder: (_, _) => ClipRRect(
                  borderRadius: BorderRadius.circular(2),
                  child: LinearProgressIndicator(
                    value: (1.0 - ctrl.value).clamp(0.0, 1.0),
                    minHeight: 2,
                  ),
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

class _UpdateBanner extends StatelessWidget {
  const _UpdateBanner({required this.manifest, required this.downloadState});
  final UpdateManifest? manifest;
  final UpdateDownloadState downloadState;

  @override
  Widget build(BuildContext context) {
    final svc = context.read<UpdateService>();
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final code = manifest?.versionCode ?? downloadState.versionCode;
    final verLabel = (manifest?.versionName ?? downloadState.versionName).trim();
    final isReady = (code > 0 && downloadState.isReadyFor(code)) ||
        (manifest == null && downloadState.phase == UpdateDownloadPhase.ready);
    final isBusy = downloadState.isBusy && (manifest == null || downloadState.isActiveFor(manifest!.versionCode));
    final isFailed = downloadState.phase == UpdateDownloadPhase.failed &&
        (manifest == null || downloadState.versionCode == manifest!.versionCode);

    final IconData icon;
    final String title;
    final String subtitle;
    if (isReady) {
      icon = Icons.install_mobile_rounded;
      title = '新版本 ${verLabel.isNotEmpty ? verLabel : ''} 已下载完成';
      subtitle = '安装包已就绪 · 点击立即安装';
    } else if (isBusy) {
      icon = Icons.downloading_rounded;
      final pct = (downloadState.progress * 100).toStringAsFixed(0);
      title = '正在后台下载 ${verLabel.isNotEmpty ? verLabel : '新版本'} · $pct%';
      subtitle = [
        if (downloadState.speedLabel.isNotEmpty) downloadState.speedLabel,
        '后台加速下载中，可正常使用',
      ].join(' · ');
    } else if (isFailed) {
      icon = Icons.sync_problem_rounded;
      title = '新版本 ${verLabel.isNotEmpty ? verLabel : ''} 下载中断';
      subtitle = '已保留下载进度 · 点击继续更新';
    } else {
      icon = Icons.system_update_rounded;
      title = '发现新版本 ${manifest!.versionName}（${manifest!.sizeLabel}）';
      subtitle = manifest!.notes.isNotEmpty ? manifest!.notes.replaceAll('\n', ' ') : '点击查看更新并一键升级';
    }

    return Glass(
      padding: const EdgeInsets.fromLTRB(12, 10, 12, 10),
      child: InkWell(
        borderRadius: BorderRadius.circular(18),
        onTap: () {
          if (isReady) {
            installDownloadedApk(context, svc, explicitPath: downloadState.filePath);
          } else if (manifest != null) {
            showUpdateSheet(context, svc, manifest!);
          } else {
            checkForUpdates(context, force: true);
          }
        },
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(children: [
              Icon(icon, color: isFailed ? s.error : s.primary, size: 20),
              const SizedBox(width: 10),
              Expanded(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text(
                    title,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: tt.labelLarge?.copyWith(fontWeight: FontWeight.w700),
                  ),
                  const SizedBox(height: 2),
                  Text(
                    subtitle,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                  ),
                ]),
              ),
              const SizedBox(width: 6),
              Text(
                isReady ? '安装' : (isBusy ? '详情' : '更新'),
                style: tt.labelMedium?.copyWith(color: s.primary, fontWeight: FontWeight.w700),
              ),
            ]),
            if (isBusy) ...[
              const SizedBox(height: 8),
              ClipRRect(
                borderRadius: BorderRadius.circular(4),
                child: LinearProgressIndicator(
                  value: downloadState.progress > 0 ? downloadState.progress : null,
                  minHeight: 3,
                ),
              ),
            ],
          ],
        ),
      ),
    );
  }
}

class _GlobalMockBanner extends StatelessWidget {
  const _GlobalMockBanner({
    required this.name,
    this.routeName,
    this.routeProgress,
    this.routePaused = false,
    this.onToggleRoute,
    required this.onManage,
    required this.onStop,
  });

  final String name;
  final String? routeName;
  final double? routeProgress;
  final bool routePaused;
  final VoidCallback? onToggleRoute;
  final VoidCallback onManage;
  final VoidCallback onStop;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final pct = routeProgress != null ? ' ${(routeProgress! * 100).toStringAsFixed(0)}%' : '';
    final label = routeName != null ? '全局虚拟定位运行中 · $routeName$pct' : '全局虚拟定位运行中 · $name';
    return Glass(
      padding: const EdgeInsets.fromLTRB(12, 8, 6, 8),
      child: Row(
        children: [
          Icon(routeName != null ? Icons.route_rounded : Icons.my_location_rounded, color: s.tertiary, size: 18),
          const SizedBox(width: 8),
          Expanded(
            child: InkWell(
              onTap: onManage,
              child: Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: tt.labelMedium?.copyWith(fontWeight: FontWeight.w700),
              ),
            ),
          ),
          if (onToggleRoute != null)
            IconButton(
              tooltip: routePaused ? '继续路线' : '暂停路线',
              visualDensity: VisualDensity.compact,
              iconSize: 18,
              onPressed: onToggleRoute,
              icon: Icon(routePaused ? Icons.play_arrow_rounded : Icons.pause_rounded),
            ),
          TextButton(onPressed: onManage, child: const Text('管理')),
          TextButton(
            onPressed: onStop,
            style: TextButton.styleFrom(foregroundColor: s.error),
            child: const Text('停止'),
          ),
        ],
      ),
    );
  }
}

class _CloneRouteBanner extends StatelessWidget {
  const _CloneRouteBanner({
    this.cloneName,
    required this.routeName,
    required this.progress,
    required this.paused,
    required this.onToggle,
    required this.onManage,
    required this.onStop,
  });

  final String? cloneName;
  final String routeName;
  final double progress;
  final bool paused;
  final VoidCallback onToggle;
  final VoidCallback onManage;
  final VoidCallback onStop;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final pct = (progress * 100).toStringAsFixed(0);
    final who = (cloneName != null && cloneName!.isNotEmpty) ? '$cloneName · ' : '';
    return Glass(
      padding: const EdgeInsets.fromLTRB(12, 8, 6, 8),
      child: Row(
        children: [
          Icon(Icons.route_rounded, color: s.primary, size: 18),
          const SizedBox(width: 8),
          Expanded(
            child: InkWell(
              onTap: onManage,
              child: Text(
                '分身路线模拟中 · $who$routeName $pct%',
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: tt.labelMedium?.copyWith(fontWeight: FontWeight.w700),
              ),
            ),
          ),
          IconButton(
            tooltip: paused ? '继续路线' : '暂停路线',
            visualDensity: VisualDensity.compact,
            iconSize: 18,
            onPressed: onToggle,
            icon: Icon(paused ? Icons.play_arrow_rounded : Icons.pause_rounded),
          ),
          TextButton(onPressed: onManage, child: const Text('管理')),
          TextButton(
            onPressed: onStop,
            style: TextButton.styleFrom(foregroundColor: s.error),
            child: const Text('停止路线'),
          ),
        ],
      ),
    );
  }
}
