import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../services/clone_actions.dart';
import '../services/native_bridge.dart';
import '../services/update_manifest.dart';
import '../services/update_service.dart';
import 'announcement_sheet.dart';
import 'glass.dart';

bool _updateSheetOpen = false;
int _updateSheetSeq = 0;
int _activeSheetToken = 0;

Future<void> checkForUpdates(BuildContext context, {bool force = true}) async {
  final svc = context.read<UpdateService>();
  showGlassSnack(context, '正在检查更新…');
  final r = await svc.check(force: force);
  if (!context.mounted) return;
  switch (r.kind) {
    case UpdateCheckResultKind.upToDate:
    case UpdateCheckResultKind.available:
      await handleBootstrapUi(context, svc, r, manual: force);
    case UpdateCheckResultKind.skippedInsideWork:
      showGlassSnack(context, r.message ?? '请在主空间检查更新');
    case UpdateCheckResultKind.error:
      // 直链失败时提供浏览器打开官方下载页回退
      showGlassSnack(context, r.message ?? '检查更新失败');
      if (force) {
        final open = await showDialog<bool>(
          context: context,
          builder: (ctx) => AlertDialog(
            title: const Text('检查更新失败'),
            content: Text(r.message ?? '无法获取更新信息'),
            actions: [
              TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
              FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('浏览器打开')),
            ],
          ),
        );
        if (open == true && context.mounted) {
          await svc.openShareFallback();
        }
      }
  }
}

/// 统一处理启动引导 / 手动检查返回结果：维护提示 → 静默预下载 / 更新弹窗 → 公告弹窗（非强更时）。
Future<void> handleBootstrapUi(
  BuildContext context,
  UpdateService svc,
  UpdateCheckResult r, {
  required bool manual,
}) async {
  if (!context.mounted) return;
  if (r.maintenance.enabled) {
    await showMaintenanceDialog(context, r.maintenance);
    if (!context.mounted) return;
  }

  if (r.kind == UpdateCheckResultKind.available && r.manifest != null) {
    final m = r.manifest!;
    await svc.syncNativeDownloadState(manifest: m);
    if (!context.mounted) return;

    if (!manual &&
        svc.silentWifiDownload &&
        !svc.downloadState.isActiveFor(m.versionCode) &&
        !svc.downloadState.isReadyFor(m.versionCode)) {
      final isWifi = await NativeBridge.isWifiConnected();
      if (!context.mounted) return;
      if (isWifi) {
        await svc.startBackgroundDownload(m, silent: true);
        if (!context.mounted) return;
      }
    }

    if (manual || svc.shouldAutoShowSheet(m)) {
      await showUpdateSheet(context, svc, m);
      if (!context.mounted) return;
    }
  } else if (manual && r.kind == UpdateCheckResultKind.upToDate) {
    showGlassSnack(context, r.message ?? '已是最新版本');
  }

  if (!r.forceUpdate) {
    for (final ann in svc.pendingDialogAnnouncements()) {
      if (!context.mounted) return;
      svc.markDialogShown(ann.id);
      await showAnnouncementDialog(context, ann, svc);
    }
  }
}

Future<String> installDownloadedApk(
  BuildContext context,
  UpdateService svc, {
  String? explicitPath,
}) async {
  if (!await NativeBridge.canInstallPackages()) {
    if (!context.mounted) return 'need_permission';
    showGlassSnack(context, '请允许安装未知应用后返回继续');
    await NativeBridge.openUnknownAppSources();
    return 'need_permission';
  }
  final r = await svc.installReadyUpdate(explicitPath: explicitPath);
  if (!context.mounted) return r;
  if (r == 'need_permission') {
    await NativeBridge.openUnknownAppSources();
    if (context.mounted) {
      showGlassSnack(context, '请允许安装未知应用；部分澎湃 OS 还会二次拦截安装');
    }
  } else if (r == 'ok') {
    showGlassSnack(context, '已唤起系统安装器');
  } else if (r == 'missing') {
    showGlassSnack(context, '安装包文件不存在或已被清理，请重新下载');
  } else {
    showGlassSnack(context, '无法唤起安装器：$r');
  }
  return r;
}

Future<void> showMaintenanceDialog(BuildContext context, AppMaintenance maintenance) async {
  final msg = maintenance.message.trim().isNotEmpty
      ? maintenance.message.trim()
      : '更新服务或云端能力正在维护中，部分在线功能可能暂不可用，请稍后再试。';
  await showDialog<void>(
    context: context,
    builder: (ctx) => AlertDialog(
      icon: const Icon(Icons.engineering_rounded),
      title: const Text('服务维护提示'),
      content: SingleChildScrollView(child: Text(msg)),
      actions: [
        FilledButton(onPressed: () => Navigator.pop(ctx), child: const Text('知道了')),
      ],
    ),
  );
}

Future<void> showAnnouncementDialog(
  BuildContext context,
  AppAnnouncement ann,
  UpdateService svc,
) async {
  final title = ann.title.trim().isNotEmpty ? ann.title.trim() : '公告通知';
  final body = ann.content.trim().isNotEmpty ? ann.content.trim() : title;
  await showDialog<void>(
    context: context,
    builder: (ctx) => AlertDialog(
      icon: Icon(announcementIconData(ann.icon)),
      title: Text(title),
      content: SingleChildScrollView(child: Text(body)),
      actions: [
        TextButton(
          onPressed: () {
            svc.dismissAnnouncement(ann.id);
            Navigator.pop(ctx);
          },
          child: const Text('不再提醒'),
        ),
        if (ann.actionUrl != null)
          TextButton(
            onPressed: () {
              svc.markAnnouncementRead(ann.id);
              final url = ann.actionUrl!;
              Navigator.pop(ctx);
              NativeBridge.openUrl(url);
            },
            child: Text(ann.actionLabel ?? '查看详情'),
          ),
        FilledButton(
          onPressed: () {
            svc.markAnnouncementRead(ann.id);
            Navigator.pop(ctx);
          },
          child: const Text('知道了'),
        ),
      ],
    ),
  );
}

Future<void> showUpdateSheet(BuildContext context, UpdateService svc, UpdateManifest m) async {
  if (_updateSheetOpen) return;
  final token = ++_updateSheetSeq;
  _activeSheetToken = token;
  _updateSheetOpen = true;
  try {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      isDismissible: !m.isForced,
      enableDrag: !m.isForced,
      backgroundColor: Colors.transparent,
      builder: (ctx) => PopScope(
        canPop: !m.isForced,
        child: _UpdateSheet(svc: svc, manifest: m, sheetToken: token),
      ),
    );
  } finally {
    if (_activeSheetToken == token) {
      _updateSheetOpen = false;
    }
  }
}

Future<void> showCfAccelDialog(
  BuildContext context,
  UpdateService svc,
  UpdateManifest? manifest,
) async {
  final customCtrl = TextEditingController(text: svc.cfCustomHost);
  var cfAuto = svc.cfAutoOptimize;
  var silentWifi = svc.silentWifiDownload;
  var threads = svc.cfThreadCount;
  var probing = false;
  String? probeError;
  List<Map<String, dynamic>> probedEdges = const [];

  await showDialog<void>(
    context: context,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setState) {
        final s = Theme.of(ctx).colorScheme;
        final tt = Theme.of(ctx).textTheme;
        Future<void> runProbe() async {
          final targetUrl = manifest?.apkUrl ?? svc.availableManifest?.apkUrl ?? '';
          if (targetUrl.isEmpty) {
            setState(() => probeError = '当前暂无待测速的安装包直链');
            return;
          }
          setState(() {
            probing = true;
            probeError = null;
          });
          final res = await NativeBridge.probeCfEdges(
            url: targetUrl,
            customHost: customCtrl.text.trim(),
          );
          if (!ctx.mounted) return;
          final rawEdges = res['edges'];
          final parsed = <Map<String, dynamic>>[
            if (rawEdges is List)
              for (final e in rawEdges)
                if (e is Map) Map<String, dynamic>.from(e),
          ];
          setState(() {
            probing = false;
            probedEdges = parsed;
            if (parsed.isEmpty) {
              probeError = (res['error'] as String?) ?? '未测得可用加速节点，将自动走系统默认链路';
            }
          });
        }

        return AlertDialog(
          title: const Text('Cloudflare 下载加速设置'),
          content: SizedBox(
            width: 360,
            child: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    title: const Text('Cloudflare 智能优选加速'),
                    subtitle: const Text('自动并发探测最低延迟与最快 Anycast 边缘节点'),
                    value: cfAuto,
                    onChanged: (v) {
                      setState(() => cfAuto = v);
                      svc.cfAutoOptimize = v;
                    },
                  ),
                  SwitchListTile(
                    contentPadding: EdgeInsets.zero,
                    title: const Text('Wi-Fi 下后台静默下载'),
                    subtitle: const Text('发现新版后自动在后台分片预下载'),
                    value: silentWifi,
                    onChanged: (v) {
                      setState(() => silentWifi = v);
                      svc.silentWifiDownload = v;
                    },
                  ),
                  const SizedBox(height: 8),
                  Text('并发分片线程数', style: tt.labelMedium),
                  const SizedBox(height: 6),
                  Wrap(
                    spacing: 8,
                    children: [
                      for (final n in const [2, 4, 6])
                        ChoiceChip(
                          label: Text('$n 线程'),
                          selected: threads == n,
                          onSelected: (_) {
                            setState(() => threads = n);
                            svc.cfThreadCount = n;
                          },
                        ),
                    ],
                  ),
                  const SizedBox(height: 12),
                  TextField(
                    controller: customCtrl,
                    decoration: const InputDecoration(
                      labelText: '自定义 CF 优选 IP / 域名（可选）',
                      hintText: '留空自动优选，如 104.16.132.229',
                      border: OutlineInputBorder(),
                      isDense: true,
                    ),
                    onChanged: (v) => svc.cfCustomHost = v.trim(),
                  ),
                  const SizedBox(height: 10),
                  Row(children: [
                    FilledButton.tonalIcon(
                      onPressed: probing ? null : runProbe,
                      icon: probing
                          ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                          : const Icon(Icons.speed_rounded, size: 18),
                      label: Text(probing ? '测速中…' : '立即测速优选'),
                    ),
                    const SizedBox(width: 8),
                    if (customCtrl.text.trim().isNotEmpty)
                      TextButton(
                        onPressed: () {
                          customCtrl.clear();
                          svc.cfCustomHost = '';
                          setState(() {});
                        },
                        child: const Text('恢复自动'),
                      ),
                  ]),
                  if (probeError != null) ...[
                    const SizedBox(height: 8),
                    Text(probeError!, style: tt.bodySmall?.copyWith(color: s.error)),
                  ],
                  if (probedEdges.isNotEmpty) ...[
                    const SizedBox(height: 8),
                    Text('点击节点即可设为优先加速入口：', style: tt.labelSmall?.copyWith(color: s.onSurfaceVariant)),
                    const SizedBox(height: 4),
                    for (final edge in probedEdges.take(4))
                      ListTile(
                        dense: true,
                        contentPadding: EdgeInsets.zero,
                        leading: const Icon(Icons.bolt_rounded, size: 18),
                        title: Text('${edge['ip']}'),
                        subtitle: Text(
                          [
                            if ((edge['colo']?.toString() ?? '').isNotEmpty) 'CF-${edge['colo']}',
                            '${edge['rttMs'] ?? 0}ms',
                            '${edge['speedKbps'] ?? 0} KB/s',
                          ].join(' · '),
                        ),
                        trailing: TextButton(
                          onPressed: () {
                            final ip = edge['ip']?.toString() ?? '';
                            customCtrl.text = ip;
                            svc.cfCustomHost = ip;
                            setState(() {});
                          },
                          child: const Text('采用'),
                        ),
                      ),
                  ],
                ],
              ),
            ),
          ),
          actions: [
            FilledButton(
              onPressed: () {
                svc.cfCustomHost = customCtrl.text.trim();
                Navigator.pop(ctx);
              },
              child: const Text('完成'),
            ),
          ],
        );
      },
    ),
  );
  customCtrl.dispose();
}

class _UpdateSheet extends StatefulWidget {
  const _UpdateSheet({required this.svc, required this.manifest, required this.sheetToken});
  final UpdateService svc;
  final UpdateManifest manifest;
  final int sheetToken;

  @override
  State<_UpdateSheet> createState() => _UpdateSheetState();
}

class _UpdateSheetState extends State<_UpdateSheet> {
  bool _autoInstallOnReady = false;
  bool _installTriggered = false;
  bool _installing = false;
  String? _localErr;

  @override
  void dispose() {
    if (_activeSheetToken == widget.sheetToken) {
      _updateSheetOpen = false;
    }
    super.dispose();
  }

  Future<void> _startForegroundUpdate() async {
    setState(() {
      _localErr = null;
      _autoInstallOnReady = true;
      _installTriggered = false;
    });
    final ok = await widget.svc.startBackgroundDownload(widget.manifest, silent: false);
    if (!ok && mounted) {
      setState(() => _localErr = '启动下载失败，请尝试浏览器下载');
    }
  }

  Future<void> _triggerInstall(String? filePath) async {
    if (_installing) return;
    setState(() {
      _installing = true;
      _localErr = null;
    });
    try {
      final r = await installDownloadedApk(context, widget.svc, explicitPath: filePath);
      if (!mounted) return;
      if (r == 'ok' && !widget.manifest.isForced) {
        Navigator.pop(context);
      } else if (r != 'ok' && r != 'need_permission') {
        setState(() => _localErr = r);
      }
    } finally {
      if (mounted) setState(() => _installing = false);
    }
  }

  Future<void> _browser() async {
    await widget.svc.openShareFallback(manifest: widget.manifest);
  }

  @override
  Widget build(BuildContext context) {
    final svc = context.watch<UpdateService>();
    final dl = svc.downloadState;
    final m = widget.manifest;
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;

    final matchesManifest = dl.versionCode == 0 || dl.versionCode == m.versionCode;
    final isBusy = matchesManifest && dl.isBusy;
    final isReady = dl.isReadyFor(m.versionCode);
    final hasResume = matchesManifest && !isBusy && !isReady && dl.resumedBytes > 0 && dl.totalBytes > 0;
    final displayErr = _localErr ?? (matchesManifest && dl.phase == UpdateDownloadPhase.failed ? dl.error : null);

    if (_autoInstallOnReady && !_installTriggered && isReady) {
      _installTriggered = true;
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _triggerInstall(dl.filePath);
      });
    }

    final metaParts = [
      '版本号 ${m.versionCode}',
      m.sizeLabel,
      if (m.minOsVersion != null && m.minOsVersion!.isNotEmpty) m.minOsVersion!,
    ];

    final showProgressBox = isBusy || hasResume || isReady;
    final progressValue = isReady
        ? 1.0
        : (dl.phase == UpdateDownloadPhase.probing && dl.progress == 0
            ? null
            : dl.progress.clamp(0.0, 1.0));
    final statusLine = isReady
        ? '安装包已就绪，点击即可安装'
        : (isBusy
            ? switch (dl.phase) {
                UpdateDownloadPhase.verifying => '正在校验安装包…',
                UpdateDownloadPhase.probing => '正在连接最快下载通道…',
                _ => '正在加速下载更新…',
              }
            : '已保留下载进度，点击即可继续');

    return GlassSheet(
      padding: const EdgeInsets.fromLTRB(24, 12, 24, 24),
      child: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
        Center(
          child: Container(
            width: 40,
            height: 4,
            decoration: BoxDecoration(color: s.outlineVariant, borderRadius: BorderRadius.circular(2)),
          ),
        ),
        const SizedBox(height: 16),
        Row(children: [
          Expanded(
            child: Text(
              '发现新版本 ${m.versionName}',
              style: tt.titleLarge?.copyWith(fontWeight: FontWeight.w800),
            ),
          ),
          if (m.isForced)
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
              decoration: BoxDecoration(
                color: s.errorContainer,
                borderRadius: BorderRadius.circular(999),
              ),
              child: Text(
                '必须更新',
                style: tt.labelSmall?.copyWith(color: s.onErrorContainer, fontWeight: FontWeight.w700),
              ),
            ),
          IconButton(
            onPressed: () => showCfAccelDialog(context, svc, m),
            tooltip: '下载加速设置',
            visualDensity: VisualDensity.compact,
            icon: Icon(Icons.tune_rounded, size: 20, color: s.onSurfaceVariant),
          ),
        ]),
        const SizedBox(height: 6),
        Text(metaParts.join(' · '), style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant)),
        const SizedBox(height: 12),
        ConstrainedBox(
          constraints: const BoxConstraints(maxHeight: 180),
          child: SingleChildScrollView(
            child: Text(
              m.notes.isNotEmpty ? m.notes : '包含性能优化与稳定性修复，建议及时更新到最新版本。',
              style: tt.bodyMedium?.copyWith(height: 1.45),
            ),
          ),
        ),
        if (showProgressBox) ...[
          const SizedBox(height: 14),
          LinearProgressIndicator(value: progressValue),
          const SizedBox(height: 6),
          Row(children: [
            Expanded(
              child: Text(
                statusLine,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                style: tt.labelSmall?.copyWith(color: s.onSurfaceVariant),
              ),
            ),
            const SizedBox(width: 8),
            Text(
              [
                if (dl.speedLabel.isNotEmpty && isBusy) dl.speedLabel,
                '${((isReady ? 1.0 : dl.progress) * 100).toStringAsFixed(0)}%',
              ].join(' · '),
              style: tt.labelSmall?.copyWith(fontWeight: FontWeight.w700),
            ),
          ]),
        ],
        if (displayErr != null) ...[
          const SizedBox(height: 10),
          Text(displayErr, style: tt.bodySmall?.copyWith(color: s.error)),
        ],
        const SizedBox(height: 16),
        SizedBox(
          width: double.infinity,
          child: Wrap(
            alignment: WrapAlignment.end,
            crossAxisAlignment: WrapCrossAlignment.center,
            spacing: 8,
            runSpacing: 8,
            children: [
              if (isReady) ...[
                if (!m.isForced)
                  TextButton(
                    onPressed: _installing
                        ? null
                        : () {
                            svc.snoozeAutoPrompt(m.versionCode);
                            Navigator.pop(context);
                          },
                    child: const Text('稍后'),
                  ),
                FilledButton.icon(
                  onPressed: _installing ? null : () => _triggerInstall(dl.filePath),
                  icon: const Icon(Icons.install_mobile_rounded, size: 18),
                  label: Text(_installing ? '启动安装…' : '立即安装'),
                ),
              ] else if (isBusy) ...[
                TextButton(
                  onPressed: () => svc.cancelBackgroundDownload(deletePart: false),
                  child: const Text('暂停'),
                ),
                if (!m.isForced)
                  FilledButton.tonal(
                    onPressed: () {
                      showGlassSnack(context, '已在后台继续下载，可正常使用其它功能');
                      Navigator.pop(context);
                    },
                    child: const Text('收起到后台'),
                  ),
              ] else ...[
                if (!m.isForced)
                  TextButton(
                    onPressed: () {
                      svc.snoozeAutoPrompt(m.versionCode);
                      Navigator.pop(context);
                    },
                    child: const Text('稍后'),
                  ),
                if (displayErr != null || m.isForced)
                  TextButton(
                    onPressed: _browser,
                    child: const Text('浏览器下载'),
                  ),
                FilledButton(
                  onPressed: _startForegroundUpdate,
                  child: Text(hasResume ? '继续更新' : '立即更新'),
                ),
              ],
            ],
          ),
        ),
      ]),
    );
  }
}
