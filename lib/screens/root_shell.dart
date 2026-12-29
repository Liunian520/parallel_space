import 'dart:async';

import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../services/clone_actions.dart';
import '../services/native_bridge.dart';
import '../services/telemetry_service.dart';
import '../state/clone_store.dart';
import '../state/location_store.dart';
import '../widgets/blob_background.dart';
import '../widgets/floating_nav_bar.dart';
import 'home_screen.dart';
import 'settings_screen.dart';
import 'vault_screen.dart';
import '../services/update_service.dart';
import '../state/settings_store.dart';
import '../widgets/update_sheet.dart';

class RootShell extends StatefulWidget {
  const RootShell({super.key, required this.navigatorKey});
  final GlobalKey<NavigatorState> navigatorKey;

  @override
  State<RootShell> createState() => _RootShellState();
}

class _RootShellState extends State<RootShell> with WidgetsBindingObserver {
  int _index = 0;
  Timer? _freezeTimer;
  bool _freezing = false;
  bool _burning = false;
  bool _checkingUpdate = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    NativeBridge.listen(
      onOpenClone: _openFromShortcut,
      onMockChanged: _syncMock,
      onPinned: PinWatcher.notifyPinned,
      onPermChanged: (overlay, _) async {
        if (!mounted) return;
        final settings = context.read<SettingsStore>();
        if (settings.toolboxOverlay && overlay) {
          await NativeBridge.setToolboxOnlyInClone(settings.toolboxOnlyInClone);
          await NativeBridge.setToolboxEnabled(true);
        }
      },
      onOpenVault: _openVault,
      onOpenUpdate: _handleOpenUpdate,
      onToolboxScopeChanged: (onlyInClone) {
        if (!mounted) return;
        final settings = context.read<SettingsStore>();
        if (settings.toolboxOnlyInClone != onlyInClone) {
          settings.set((s) => s.toolboxOnlyInClone = onlyInClone);
        }
      },
    );
    _freezeTimer = Timer.periodic(const Duration(seconds: 30), (_) => _autoFreeze());
    WidgetsBinding.instance.addPostFrameCallback((_) async {
      if (!mounted) return;
      final store = context.read<CloneStore>();
      var armedAny = false;
      for (final c in store.clones) {
        if (c.ephemeral && c.autoBurnOnReturn && (c.pendingBurn || c.armedForBurn)) {
          if (!c.armedForBurn) {
            store.setArmedForBurn(c, true);
          }
          armedAny = true;
        }
      }
      if (armedAny) {
        await _burnArmedEphemeralClones();
        if (!mounted) return;
      }
      await store.refresh();
      if (!mounted) return;
      NativeBridge.updateWidget(store.widgetItems());
      await _syncMock();
      final id = await NativeBridge.launchCloneId();
      if (id != null) await _openFromShortcut(id);
      final vault = await NativeBridge.launchVault();
      if (vault != null && vault['open'] == true) {
        _openVault(vault['pkg'] is String ? vault['pkg'] as String : '');
      }
      final updAction = await NativeBridge.launchUpdateAction();
      if (!mounted) return;
      _autoFreeze();
      final settings = context.read<SettingsStore>();
      await NativeBridge.setToolboxOnlyInClone(settings.toolboxOnlyInClone);
      await NativeBridge.setToolboxEnabled(settings.toolboxOverlay);
      if (!mounted) return;
      final upd = context.read<UpdateService>();
      upd.autoCheck = settings.autoCheckUpdate;
      await upd.syncNativeDownloadState();
      if (!mounted) return;
      if (updAction != null && updAction['open'] == true) {
        final installPath = updAction['installPath'] is String ? updAction['installPath'] as String : null;
        await _handleOpenUpdate(installPath);
        if (!mounted) return;
      }
      final launchedElsewhere = id != null || (vault != null && vault['open'] == true) || (updAction != null && updAction['open'] == true);
      await _runAutoUpdateCheck(coldStart: true, allowSheet: !launchedElsewhere);
      if (mounted) {
        unawaited(TelemetryService.maybeOf(context)?.onAppLaunch());
      }
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _freezeTimer?.cancel();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.paused) {
      final store = context.read<CloneStore>();
      for (final c in store.clones) {
        if (c.pendingBurn && !c.armedForBurn) {
          store.setArmedForBurn(c, true);
        }
      }
      return;
    }
    if (state == AppLifecycleState.resumed) {
      _syncMock(); // 可能在快捷开关 / 通知中被停止
      final settings = context.read<SettingsStore>();
      NativeBridge.setToolboxOnlyInClone(settings.toolboxOnlyInClone);
      NativeBridge.setToolboxEnabled(settings.toolboxOverlay);
      final upd = context.read<UpdateService>();
      upd.syncNativeDownloadState();
      _runAutoUpdateCheck(coldStart: false, allowSheet: true);
      unawaited(TelemetryService.maybeOf(context)?.onAppResume());
      // 先焚毁已触发阅后即焚的无痕沙盒，再刷新列表避免误召回
      _burnArmedEphemeralClones().then((_) {
        if (!mounted) return;
        // 系统设置中可能开关了工作应用 / 卸载了应用
        context.read<CloneStore>().refresh().then((_) => _autoFreeze());
      });
    }
  }

  Future<void> _burnArmedEphemeralClones() async {
    if (_burning || !mounted) return;
    final store = context.read<CloneStore>();
    final loc = context.read<LocationStore>();
    final targets = store.clones
        .where((c) => c.ephemeral && c.autoBurnOnReturn && c.armedForBurn)
        .toList(growable: false);
    if (targets.isEmpty) return;
    _burning = true;
    try {
      final vs = await NativeBridge.virtualStatus();
      if (vs['available'] != true) return;
      for (final c in targets) {
        try {
          await NativeBridge.stopVirtual(c.packageName, userId: c.userId);
          final res = await NativeBridge.deleteVirtual(c.packageName, userId: c.userId);
          if (res['r'] != 'ok') {
            if (mounted) {
              showGlassSnack(context, '自动焚毁无痕沙盒「${c.customName}」失败，将在下次返回时重试');
            }
            continue;
          }
          store.update(c, (x) => x.pendingBurn = false);
          store.setArmedForBurn(c, false);
          if (loc.activeCloneUid == c.uid) loc.stopRoute();
          if (store.mockingUid == c.uid) {
            await NativeBridge.stopMock();
          }
          store.remove(c.uid);
          if (mounted) {
            showGlassSnack(context, '已自动焚毁无痕沙盒「${c.customName}」并清空全部痕迹');
          }
        } catch (_) {
          if (mounted) {
            showGlassSnack(context, '自动焚毁无痕沙盒「${c.customName}」失败，将在下次返回时重试');
          }
        }
      }
    } finally {
      _burning = false;
    }
  }

  Future<void> _runAutoUpdateCheck({required bool coldStart, required bool allowSheet}) async {
    if (_checkingUpdate || !mounted) return;
    final settings = context.read<SettingsStore>();
    final upd = context.read<UpdateService>();
    upd.autoCheck = settings.autoCheckUpdate;
    if (!settings.autoCheckUpdate || !upd.shouldAutoCheck(coldStart: coldStart)) return;
    _checkingUpdate = true;
    try {
      final r = await upd.check(force: false, coldStart: coldStart);
      if (!mounted || !allowSheet) return;
      if (r.kind != UpdateCheckResultKind.error && r.kind != UpdateCheckResultKind.skippedInsideWork) {
        await handleBootstrapUi(context, upd, r, manual: false);
      }
    } finally {
      _checkingUpdate = false;
    }
  }

  Future<void> _handleOpenUpdate(String? installPath) async {
    if (!mounted) return;
    final upd = context.read<UpdateService>();
    final nav = widget.navigatorKey.currentState;
    final ctx = nav?.context ?? context;
    if (installPath != null && installPath.trim().isNotEmpty) {
      await installDownloadedApk(ctx, upd, explicitPath: installPath.trim());
      return;
    }
    final m = upd.availableManifest;
    if (m != null && ctx.mounted) {
      await showUpdateSheet(ctx, upd, m);
    } else {
      await checkForUpdates(ctx, force: true);
    }
  }

  /// 原生服务状态与界面状态对齐。
  Future<void> _syncMock() async {
    final running = await NativeBridge.isMocking();
    if (!mounted) return;
    final store = context.read<CloneStore>();
    final loc = context.read<LocationStore>();
    if (loc.globalMockActive != running) {
      loc.setGlobalMockState(active: running);
    }
    if (!running) {
      if (loc.isActive && !loc.isPerCloneRoute) loc.stopRoute();
      if (store.mockingUid != null) store.setMocking(null);
    }
    await loc.refreshJoystickState();
    await loc.refreshRoutePlaybackState();
    if (!mounted) return;
    if (loc.isActive && loc.isPerCloneRoute && loc.activeCloneUid != null) {
      final c = store.byId(loc.activeCloneUid!);
      if (c != null && !store.isCloneMocking(c.uid)) {
        store.setCloneMocking(c.uid, true);
      }
    }
  }

  Future<void> _autoFreeze() async {
    if (_freezing || !mounted) return;
    _freezing = true;
    try {
      final store = context.read<CloneStore>();
      if (!store.ready) return;
      for (final c in store.dueForAutoFreeze(DateTime.now())) {
        if (!mounted) return;
        final ok = await setCloneFrozen(context, c, true, quiet: true);
        // 真实分身冻结失败（非资料所有者等）：顺延，避免每 30 秒重复请求系统
        if (!ok && mounted) store.update(c, (c) => c.lastActiveMs = DateTime.now().millisecondsSinceEpoch);
      }
    } finally {
      _freezing = false;
    }
  }

  /// 工具箱「去密码本添加」→ 打开密码本（可预填当前分身）。
  void _openVault(String pkg) {
    final nav = widget.navigatorKey.currentState;
    if (nav == null || !mounted) return;
    nav.popUntil((r) => r.isFirst);
    openVaultScreen(nav.context, initialPackage: pkg, openEditor: pkg.isNotEmpty);
  }

  /// 桌面快捷方式 / 小组件 → 打开对应分身。
  Future<void> _openFromShortcut(String id) async {
    var nav = widget.navigatorKey.currentState;
    if (nav == null || !mounted) return;
    final store = context.read<CloneStore>();
    var c = store.resolve(id);
    if (c == null) {
      await store.refresh();
      if (!mounted) return;
      nav = widget.navigatorKey.currentState;
      if (nav == null) return;
      c = store.resolve(id);
    }
    nav.popUntil((r) => r.isFirst);
    if (c == null) {
      showGlassSnack(context, '找不到这个分身，快捷方式已失效');
      return;
    }
    setState(() => _index = 0);
    await openClone(nav, c);
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      extendBody: true,
      body: BlobBackground(
        child: AnimatedSwitcher(
          duration: const Duration(milliseconds: 350),
          transitionBuilder: (child, a) => FadeTransition(
            opacity: a,
            child: SlideTransition(
              position: Tween(begin: const Offset(0, 0.03), end: Offset.zero).animate(a),
              child: child,
            ),
          ),
          child: _index == 0
              ? HomeScreen(key: const ValueKey('home'), onOpenSettings: () => setState(() => _index = 1))
              : const SettingsScreen(key: ValueKey('settings'), embedded: true),
        ),
      ),
      bottomNavigationBar: SafeArea(
        child: Padding(
          padding: const EdgeInsets.only(left: 20, bottom: 12),
          child: Align(
            alignment: Alignment.bottomLeft,
            heightFactor: 1,
            child: FloatingNavBar(
              index: _index,
              onChanged: (i) => setState(() => _index = i),
              items: const [
                NavItem(Icons.grid_view_outlined, Icons.grid_view_rounded, '分身'),
                NavItem(Icons.settings_outlined, Icons.settings_rounded, '设置'),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
