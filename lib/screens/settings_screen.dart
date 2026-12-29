import 'dart:async';

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../config/app_version.dart';
import '../services/backup_service.dart';
import '../services/clone_data_backup.dart';
import '../services/telemetry_service.dart';
import '../services/update_service.dart';
import '../widgets/announcement_sheet.dart';
import '../widgets/feedback_sheet.dart';
import '../widgets/update_sheet.dart';
import '../services/clone_actions.dart';
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import '../state/settings_store.dart';
import '../widgets/blob_background.dart';
import '../widgets/glass.dart';
import '../widgets/pressable.dart';
import '../widgets/section_tile.dart';
import 'compat_screen.dart';
import 'clone_runtime_screen.dart';
import 'lan_transfer_screen.dart';
import 'private_space_screen.dart';
import 'sandbox_automation_screen.dart';
import 'shizuku_clone_screen.dart';
import 'toolbox_screen.dart';
import 'vault_screen.dart';
import 'usage_screen.dart';
import 'webdav_backup_screen.dart';

class SettingsScreen extends StatelessWidget {
  const SettingsScreen({super.key, this.embedded = false});
  final bool embedded;

  void _push(BuildContext context, Widget page) => Navigator.of(context).push(CupertinoPageRoute(builder: (_) => page));

  @override
  Widget build(BuildContext context) {
    final st = context.watch<SettingsStore>();
    final tt = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;

    final body = SafeArea(
      bottom: false,
      child: ListView(
        physics: const BouncingScrollPhysics(),
        padding: const EdgeInsets.fromLTRB(20, 14, 20, 140),
        children: [
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 4),
            child: Text('设置', style: tt.headlineMedium),
          ),
          SectionCard(title: '核心功能', children: [
            ..._spaceTiles(context),
            GlassTile(
              icon: Icons.lock_person_rounded,
              title: '私密空间',
              subtitle: '指纹 / PIN 解锁，后台自动上锁',
              onTap: () => _push(context, const PrivateSpaceScreen()),
            ),
            GlassTile(
              icon: Icons.key_rounded,
              title: '密码本',
              subtitle: '添加与管理分身账号，工具箱一键填入',
              onTap: () => openVaultScreen(context),
            ),
            GlassTile(
              icon: Icons.widgets_rounded,
              title: '工具箱',
              subtitle: '悬浮小窗、无障碍填入与诊断日志',
              trailing: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Switch(
                    value: st.toolboxOverlay,
                    onChanged: (v) => applyToolboxEnabled(context, v),
                  ),
                  const SizedBox(width: 4),
                  const Icon(Icons.chevron_right_rounded),
                ],
              ),
              onTap: () => _push(context, const ToolboxScreen()),
            ),
            GlassTile(
              icon: Icons.filter_center_focus_rounded,
              title: '工具箱显示范围',
              subtitle: st.toolboxOnlyInClone
                  ? '当前：仅在分身应用内显示（点此切换）'
                  : '当前：桌面及其他应用也保留（点此切换）',
              trailing: const Icon(Icons.chevron_right_rounded),
              onTap: () => _showToolboxScopeSheet(context),
            ),
            GlassTile(
              icon: Icons.memory_rounded,
              title: '运行与存储管理',
              subtitle: '实时查看分身内存、数据体积与一键强杀',
              onTap: () => _push(context, const CloneRuntimeScreen()),
            ),
            GlassTile(
              icon: Icons.smart_toy_outlined,
              title: '自动化与沙盒接口',
              subtitle: '自动跳过开屏、自动登录开关与本机 MCP 服务',
              onTap: () => _push(context, const SandboxAutomationScreen()),
            ),
          ]),
          SectionCard(title: '权限与数据', children: [
            GlassTile(
              icon: Icons.phonelink_setup_rounded,
              title: '机型适配检查',
              subtitle: '悬浮窗、无障碍、快捷方式、自启动与相机自检',
              onTap: () => _push(context, const CompatScreen()),
            ),
            GlassTile(
              icon: Icons.battery_saver_rounded,
              title: '忽略电池优化',
              subtitle: '防止后台被系统清理，保障悬浮窗与虚拟定位',
              onTap: () async {
                final r = await NativeBridge.requestIgnoreBattery();
                if (context.mounted && r == 'ok') showGlassSnack(context, '已忽略电池优化');
              },
            ),
            GlassTile(
              icon: Icons.backup_rounded,
              title: '备份与迁移',
              subtitle: '配置导出导入、分身数据整包备份与恢复',
              onTap: () => _showBackupSheet(context),
            ),
            GlassTile(
              icon: Icons.query_stats_rounded,
              title: '今日应用用量',
              subtitle: '查看各应用前台使用时长（需使用情况权限）',
              onTap: () => _push(context, const UsageScreen()),
            ),
          ]),
          SectionCard(title: '外观与显示', children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 6, 16, 4),
              child: SizedBox(
                width: double.infinity,
                child: SegmentedButton<ThemeMode>(
                  segments: const [
                    ButtonSegment(value: ThemeMode.system, icon: Icon(Icons.brightness_auto_rounded), label: FittedBox(child: Text('跟随系统'))),
                    ButtonSegment(value: ThemeMode.light, icon: Icon(Icons.light_mode_rounded), label: Text('浅色')),
                    ButtonSegment(value: ThemeMode.dark, icon: Icon(Icons.dark_mode_rounded), label: Text('深色')),
                  ],
                  selected: {st.themeMode},
                  onSelectionChanged: (v) => st.set((s) => s.themeMode = v.first),
                ),
              ),
            ),
            GlassTile(
              icon: Icons.wallpaper_rounded,
              title: '动态取色',
              subtitle: '跟随系统壁纸颜色（Android 12+）',
              trailing: Switch(value: st.useDynamicColor, onChanged: (v) => st.set((s) => s.useDynamicColor = v)),
            ),
            AnimatedOpacity(
              duration: const Duration(milliseconds: 250),
              opacity: st.useDynamicColor ? 0.4 : 1,
              child: IgnorePointer(
                ignoring: st.useDynamicColor,
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(16, 4, 16, 8),
                  child: Row(mainAxisAlignment: MainAxisAlignment.spaceBetween, children: [
                    for (final c in SettingsStore.seedOptions)
                      Pressable(
                        radius: 22,
                        onTap: () => st.set((s) => s.seed = c),
                        child: AnimatedContainer(
                          duration: const Duration(milliseconds: 250),
                          curve: Curves.easeOutBack,
                          width: st.seed == c ? 44 : 36,
                          height: st.seed == c ? 44 : 36,
                          decoration: BoxDecoration(
                            shape: BoxShape.circle,
                            gradient: LinearGradient(colors: [c, Color.lerp(c, const Color(0xFF00E5FF), 0.5)!]),
                            border: Border.all(color: st.seed == c ? s.onSurface : Colors.transparent, width: 3),
                          ),
                          child: st.seed == c ? const Icon(Icons.check_rounded, color: Colors.white, size: 20) : null,
                        ),
                      ),
                  ]),
                ),
              ),
            ),
            GlassTile(
              icon: Icons.speed_rounded,
              title: '精简特效',
              subtitle: '关闭实时模糊与背景动画，更流畅省电（推荐）',
              trailing: Switch(value: st.reduceEffects, onChanged: (v) => st.set((s) => s.reduceEffects = v)),
            ),
            GlassTile(
              icon: Icons.touch_app_rounded,
              title: '单击卡片直接打开',
              subtitle: '点首页卡片直接启动，角标或菜单进详情',
              trailing: Switch(value: st.tapCardToLaunch, onChanged: (v) => st.set((s) => s.tapCardToLaunch = v)),
              onTap: () => st.set((s) => s.tapCardToLaunch = !s.tapCardToLaunch),
            ),
          ]),
          SectionCard(title: '更新与关于', children: [
            Builder(builder: (context) {
              final st = context.watch<SettingsStore>();
              final upd = context.watch<UpdateService>();
              return GlassTile(
                icon: Icons.system_update_rounded,
                title: '自动更新',
                subtitle: '自动检测新版本，Wi-Fi 下提前静默下载好',
                trailing: Switch.adaptive(
                  value: st.autoCheckUpdate,
                  onChanged: (v) {
                    st.set((s) => s.autoCheckUpdate = v);
                    upd.autoCheck = v;
                    upd.silentWifiDownload = v;
                  },
                ),
              );
            }),
            Builder(builder: (context) {
              final upd = context.watch<UpdateService>();
              final avail = upd.availableManifest;
              final dl = upd.downloadState;
              final String sub;
              if (dl.isBusy) {
                final pct = (dl.progress * 100).toStringAsFixed(0);
                final spd = dl.speedLabel.isNotEmpty ? ' · ${dl.speedLabel}' : '';
                sub = '正在后台下载 ${avail?.versionName ?? dl.versionName}（$pct%$spd）';
              } else if (avail != null && dl.isReadyFor(avail.versionCode)) {
                sub = '新版本 ${avail.versionName} 已下载完成，点击安装';
              } else if (avail != null) {
                sub = '发现新版本 ${avail.versionName} · 点击查看更新详情';
              } else {
                sub = '当前版本 $kAppVersionName（build $kAppVersionCode）';
              }
              return GlassTile(
                icon: Icons.upgrade_rounded,
                title: '检查更新',
                subtitle: sub,
                onTap: () {
                  if (avail != null) {
                    showUpdateSheet(context, upd, avail);
                  } else {
                    checkForUpdates(context, force: true);
                  }
                },
              );
            }),
            Builder(builder: (context) {
              final upd = context.watch<UpdateService>();
              final unread = upd.unreadAnnouncementCount;
              final total = upd.allAnnouncements.length;
              final sub = unread > 0
                  ? '有 $unread 条未读公告 · 点击查看'
                  : (total > 0 ? '共有 $total 条历史或当前公告' : '查看版本通知与服务公告');
              return GlassTile(
                icon: Icons.campaign_rounded,
                title: '公告通知',
                subtitle: sub,
                trailing: unread > 0
                    ? Container(
                        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                        decoration: BoxDecoration(
                          color: s.primary,
                          borderRadius: BorderRadius.circular(999),
                        ),
                        child: Text(
                          '$unread',
                          style: tt.labelSmall?.copyWith(color: s.onPrimary, fontWeight: FontWeight.w700),
                        ),
                      )
                    : null,
                onTap: () {
                  unawaited(TelemetryService.maybeOf(context)?.trackFeature('announcement_center'));
                  showAnnouncementsSheet(context, upd);
                },
              );
            }),
            Builder(builder: (context) {
              final upd = context.watch<UpdateService>();
              if (!upd.features.diagnosticUpload) return const SizedBox.shrink();
              return GlassTile(
                icon: Icons.feedback_outlined,
                title: '问题反馈与诊断日志',
                subtitle: '提交使用问题或建议，可附带脱敏日志生成反馈编号',
                onTap: () {
                  unawaited(TelemetryService.maybeOf(context)?.trackFeature('feedback_sheet'));
                  showFeedbackSheet(context);
                },
              );
            }),
            GlassTile(
              icon: Icons.insights_rounded,
              title: '匿名统计与体验改进',
              subtitle: '仅统计版本号与基础模块使用次数，不采集账号与分身隐私',
              trailing: Switch.adaptive(
                value: st.analyticsEnabled,
                onChanged: (v) {
                  st.set((x) => x.analyticsEnabled = v);
                  final tel = TelemetryService.maybeOf(context);
                  tel?.setEnabled(v);
                  if (v && tel != null) {
                    unawaited(tel.onAppResume());
                  }
                },
              ),
            ),
            GlassTile(
              icon: Icons.info_outline_rounded,
              title: '关于与使用说明',
              subtitle: '隐私本地存储 · 桌面小组件与快捷开关说明',
              onTap: () => _showAboutAndTipsDialog(context),
            ),
          ]),
          const _OpenSourceFooter(),
        ],
      ),
    );

    return embedded ? body : Scaffold(body: BlobBackground(child: body));
  }

  static void _showToolboxScopeSheet(BuildContext context) {
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (sheetCtx) {
        final onlyInClone = sheetCtx.watch<SettingsStore>().toolboxOnlyInClone;
        return GlassSheet(
          padding: const EdgeInsets.fromLTRB(12, 12, 12, 16),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Center(
                child: Container(
                  width: 40,
                  height: 4,
                  margin: const EdgeInsets.only(bottom: 12),
                  decoration: BoxDecoration(
                    color: Theme.of(sheetCtx).colorScheme.outlineVariant,
                    borderRadius: BorderRadius.circular(2),
                  ),
                ),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(12, 4, 12, 8),
                child: Text('工具箱显示范围', style: Theme.of(sheetCtx).textTheme.titleLarge),
              ),
              GlassTile(
                icon: Icons.visibility_outlined,
                title: '仅在分身应用内显示',
                subtitle: '离开分身应用后自动隐藏悬浮窗，回到分身立即显示',
                trailing: onlyInClone ? const Icon(Icons.check_circle_rounded) : null,
                onTap: () async {
                  Navigator.pop(sheetCtx);
                  await applyToolboxOnlyInClone(context, true);
                },
              ),
              GlassTile(
                icon: Icons.public_rounded,
                title: '桌面及其他应用也保留',
                subtitle: '切到桌面或其他应用时也保留悬浮窗，方便跨应用使用',
                trailing: !onlyInClone ? const Icon(Icons.check_circle_rounded) : null,
                onTap: () async {
                  Navigator.pop(sheetCtx);
                  await applyToolboxOnlyInClone(context, false);
                },
              ),
            ],
          ),
        );
      },
    );
  }

  static void _showBackupSheet(BuildContext context) {
    showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (sheetCtx) => GlassSheet(
        padding: const EdgeInsets.fromLTRB(12, 12, 12, 16),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Center(
              child: Container(
                width: 40,
                height: 4,
                margin: const EdgeInsets.only(bottom: 12),
                decoration: BoxDecoration(
                  color: Theme.of(sheetCtx).colorScheme.outlineVariant,
                  borderRadius: BorderRadius.circular(2),
                ),
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(12, 4, 12, 8),
              child: Text('备份与迁移', style: Theme.of(sheetCtx).textTheme.titleLarge),
            ),
            GlassTile(
              icon: Icons.save_alt_rounded,
              title: '导出配置到文件',
              subtitle: '分身名单、备注、收藏位置、设置（不含登录数据和 PIN）',
              onTap: () {
                Navigator.pop(sheetCtx);
                exportBackup(context, share: false);
              },
            ),
            GlassTile(
              icon: Icons.share_rounded,
              title: '分享配置备份',
              onTap: () {
                Navigator.pop(sheetCtx);
                exportBackup(context, share: true);
              },
            ),
            GlassTile(
              icon: Icons.settings_backup_restore_rounded,
              title: '导入配置备份',
              subtitle: '校验文件后可选择合并或覆盖，不会恢复登录状态',
              onTap: () {
                Navigator.pop(sheetCtx);
                importBackup(context);
              },
            ),
            GlassTile(
              icon: Icons.folder_zip_rounded,
              title: '备份分身数据',
              subtitle: '导出应用数据、登录状态和独立设备标识。换机或重装后可恢复',
              onTap: () {
                Navigator.pop(sheetCtx);
                exportCloneData(context);
              },
            ),
            GlassTile(
              icon: Icons.restore_rounded,
              title: '恢复分身数据',
              subtitle: '从备份文件恢复。已有分身可覆盖或再新建一份',
              onTap: () {
                Navigator.pop(sheetCtx);
                importCloneData(context);
              },
            ),
            GlassTile(
              icon: Icons.wifi_tethering_rounded,
              title: '局域网极速快传',
              subtitle: '同 Wi-Fi 扫码或输口令跨机直传分身，不经云端',
              onTap: () {
                Navigator.pop(sheetCtx);
                Navigator.of(context).push(CupertinoPageRoute(builder: (_) => const LanTransferScreen()));
              },
            ),
            GlassTile(
              icon: Icons.cloud_sync_rounded,
              title: 'WebDAV 加密云备份',
              subtitle: '端到端加密同步配置至坚果云 / Alist / Nextcloud / NAS',
              onTap: () {
                Navigator.pop(sheetCtx);
                Navigator.of(context).push(CupertinoPageRoute(builder: (_) => const WebDavBackupScreen()));
              },
            ),
          ],
        ),
      ),
    );
  }

  static void _showAboutAndTipsDialog(BuildContext context) {
    showAboutDialog(
      context: context,
      applicationName: 'Alter Ego',
      applicationVersion: kAppVersionName,
      applicationIcon: const Icon(Icons.layers_rounded, size: 40),
      children: const [
        Text('分身由进程内虚拟引擎（NewBlackbox/Bcore）运行，不依赖系统工作资料。'
            '部分应用在 HyperOS 上可能无法虚拟化，失败时会给出明确提示。'
            '虚拟定位通过系统模拟位置接口实现，对整台设备生效。'),
        SizedBox(height: 12),
        Text('隐私政策：分身与密码本的所有数据仅存储于本机，不上传私人信息；匿名统计仅包含版本号与基础模块使用次数（可随时在设置页关闭），反馈日志仅在您主动提交时经脱敏上传。'),
        SizedBox(height: 12),
        Text('桌面小组件：长按桌面 → 小组件 → Alter Ego：显示主屏前 4 个分身，点击直接打开。'),
        SizedBox(height: 8),
        Text('快捷设置开关：下拉通知栏 → 编辑 → 拖入“虚拟定位”，一键开关上次的模拟位置。'),
      ],
    );
  }

  static bool _leftoverProfile(WorkState s) =>
      s == WorkState.ready || s == WorkState.paused || s == WorkState.foreign || s == WorkState.inside;

  static List<Widget> _spaceTiles(BuildContext context) {
    final store = context.watch<CloneStore>();
    final ws = store.status;
    if (store.engineAvailable) {
      final engineLabel = store.engineName.isEmpty ? 'NewBlackbox/Bcore' : store.engineName;
      return [
        GlassTile(
          icon: Icons.layers_rounded,
          title: '虚拟分身引擎',
          subtitle: '$engineLabel · 已就绪 · 不依赖工作资料',
        ),
        GlassTile(
          icon: Icons.developer_board_rounded,
          title: '原生系统引擎（免装 Shizuku）',
          subtitle: '内置无线调试激活系统多开用户，兼容强加固与大型应用',
          onTap: () => Navigator.of(context).push(CupertinoPageRoute(builder: (_) => const ShizukuCloneScreen())),
        ),
        if (_leftoverProfile(ws.state))
          GlassTile(
            icon: Icons.delete_forever_rounded,
            title: '删除残留工作资料',
            subtitle: '早期版本留在系统里的工作资料，不影响当前虚拟分身',
            danger: true,
            onTap: () => confirmWipeWorkProfile(context, leftover: true),
          ),
      ];
    }
    final err = store.engineError == null || store.engineError!.isEmpty ? '' : ' · ${store.engineError}';
    return [
      GlassTile(
        icon: Icons.work_rounded,
        title: '工作资料',
        subtitle: '${_stateText(ws.state)}${ws.romLabel.isEmpty ? '' : ' · ${ws.romLabel}'}$err',
        trailing: IconButton(tooltip: '重新检测', onPressed: store.refresh, icon: const Icon(Icons.refresh_rounded)),
      ),
      if (ws.state == WorkState.ready || ws.state == WorkState.paused)
        GlassTile(
          icon: Icons.delete_forever_rounded,
          title: '删除工作资料',
          subtitle: '删除全部分身及其数据（不可恢复）',
          danger: true,
          onTap: () => confirmWipeWorkProfile(context),
        ),
    ];
  }

  static String _stateText(WorkState s) => switch (s) {
        WorkState.ready => '已就绪',
        WorkState.paused => '工作应用已关闭',
        WorkState.none => '尚未创建',
        WorkState.foreign => '已存在其他工作资料',
        WorkState.unsupported => '设备不支持',
        WorkState.inside => '当前在工作资料内',
        WorkState.unknown => '检测中',
      };
}

class _OpenSourceFooter extends StatelessWidget {
  const _OpenSourceFooter();

  static const _url = 'https://github.com/Liunian520/parallel_space';

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    return Padding(
      padding: const EdgeInsets.fromLTRB(8, 28, 8, 12),
      child: Column(children: [
        Text('本项目开源', style: tt.titleMedium),
        const SizedBox(height: 4),
        Text('作者 流年似水', style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
        const SizedBox(height: 6),
        InkWell(
          onTap: () async {
            final r = await NativeBridge.openUrl(_url);
            if (context.mounted && r != 'ok') showGlassSnack(context, '无法打开链接');
          },
          child: Text(
            _url,
            textAlign: TextAlign.center,
            style: tt.bodyMedium?.copyWith(color: s.primary, decoration: TextDecoration.underline),
          ),
        ),
      ]),
    );
  }
}


Future<bool> _ask(BuildContext context, String title, String body, String ok) async =>
    await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(title),
        content: Text(body),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(
            style: FilledButton.styleFrom(backgroundColor: Theme.of(ctx).colorScheme.error),
            onPressed: () => Navigator.pop(ctx, true),
            child: Text(ok),
          ),
        ],
      ),
    ) ??
    false;

/// 删除工作资料：两次确认后由资料内的资料所有者执行 wipeData；不可用时打开系统设置。
/// [leftover] 为真时，这是虚拟引擎已接管后的清理，不会动当前虚拟分身。
Future<void> confirmWipeWorkProfile(BuildContext context, {bool leftover = false}) async {
  final body = leftover
      ? '只删除系统里残留的工作资料。Alter Ego 里用虚拟引擎创建的分身和个人空间中的应用都不受影响。'
      : '工作资料中的所有分身、登录状态和数据都会被永久删除，个人空间中的应用不受影响。';
  if (!await _ask(context, '删除工作资料？', body, '继续') || !context.mounted) {
    return;
  }
  if (!await _ask(context, '再次确认', '此操作不可恢复。确定删除工作资料吗？', '永久删除') || !context.mounted) return;
  final store = context.read<CloneStore>();
  final r = await NativeBridge.wipeWorkProfile();
  if (!context.mounted) return;
  showGlassSnack(context, switch (r) {
    'ok' || 'pending' => '工作资料正在删除…',
    'settings' => '请在系统设置中删除工作资料',
    'no_profile' => '没有可删除的工作资料',
    _ => '删除失败，请在系统设置中删除',
  });
  for (var i = 0; i < 5; i++) {
    await Future<void>.delayed(const Duration(seconds: 1));
    await store.refresh();
    if (store.status.state != WorkState.ready && store.status.state != WorkState.paused) break;
  }
}
