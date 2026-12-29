import 'package:flutter/material.dart';

import '../services/native_bridge.dart';
import '../services/update_service.dart';
import 'glass.dart';

/// 把服务端可选的 icon 字符串安全映射到 Material Icons。
IconData announcementIconData(String? iconName) => switch ((iconName ?? '').trim().toLowerCase()) {
      'info' || 'notice' => Icons.info_outline_rounded,
      'warning' || 'warn' || 'alert' => Icons.warning_amber_rounded,
      'sparkles' || 'new' || 'star' => Icons.auto_awesome_rounded,
      'gift' || 'event' || 'promo' => Icons.card_giftcard_rounded,
      'bell' || 'ring' => Icons.notifications_active_rounded,
      'shield' || 'security' => Icons.verified_user_rounded,
      _ => Icons.campaign_rounded,
    };

Future<void> showAnnouncementsSheet(BuildContext context, UpdateService svc) async {
  svc.markAllAnnouncementsRead();
  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => _AnnouncementCenterSheet(svc: svc),
  );
}

class _AnnouncementCenterSheet extends StatefulWidget {
  const _AnnouncementCenterSheet({required this.svc});
  final UpdateService svc;

  @override
  State<_AnnouncementCenterSheet> createState() => _AnnouncementCenterSheetState();
}

class _AnnouncementCenterSheetState extends State<_AnnouncementCenterSheet> {
  bool _refreshing = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) _refresh();
    });
  }

  Future<void> _refresh() async {
    if (_refreshing) return;
    setState(() => _refreshing = true);
    try {
      await widget.svc.refreshAnnouncements();
      widget.svc.markAllAnnouncementsRead();
    } finally {
      if (mounted) setState(() => _refreshing = false);
    }
  }

  String _formatUntil(DateTime dt) {
    final l = dt.toLocal();
    final m = l.month.toString().padLeft(2, '0');
    final d = l.day.toString().padLeft(2, '0');
    final hh = l.hour.toString().padLeft(2, '0');
    final mm = l.minute.toString().padLeft(2, '0');
    return '有效期至 ${l.year}-$m-$d $hh:$mm';
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;

    return AnimatedBuilder(
      animation: widget.svc,
      builder: (context, _) {
        final list = widget.svc.allAnnouncements;
        return GlassSheet(
          padding: const EdgeInsets.fromLTRB(20, 12, 20, 20),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Center(
                child: Container(
                  width: 40,
                  height: 4,
                  decoration: BoxDecoration(color: s.outlineVariant, borderRadius: BorderRadius.circular(2)),
                ),
              ),
              const SizedBox(height: 12),
              Row(children: [
                Icon(Icons.campaign_rounded, color: s.primary),
                const SizedBox(width: 8),
                Expanded(
                  child: Text('公告通知', style: tt.titleLarge?.copyWith(fontWeight: FontWeight.w800)),
                ),
                IconButton(
                  tooltip: '刷新公告',
                  onPressed: _refreshing ? null : _refresh,
                  icon: _refreshing
                      ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.refresh_rounded),
                ),
              ]),
              const SizedBox(height: 6),
              if (list.isEmpty)
                Padding(
                  padding: const EdgeInsets.symmetric(vertical: 28),
                  child: Center(
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(Icons.notifications_none_rounded, size: 42, color: s.onSurfaceVariant),
                        const SizedBox(height: 8),
                        Text('暂无新公告', style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
                      ],
                    ),
                  ),
                )
              else
                for (final ann in list) ...[
                  Padding(
                    padding: const EdgeInsets.only(bottom: 10),
                    child: Glass(
                      radius: 20,
                      padding: const EdgeInsets.fromLTRB(14, 12, 14, 12),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Row(children: [
                            Icon(announcementIconData(ann.icon), size: 18, color: s.primary),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                ann.title.isNotEmpty ? ann.title : '系统公告',
                                style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700),
                              ),
                            ),
                            Container(
                              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                              decoration: BoxDecoration(
                                color: s.primaryContainer.withValues(alpha: 0.7),
                                borderRadius: BorderRadius.circular(999),
                              ),
                              child: Text(
                                ann.isDialog ? '弹窗通知' : '顶部公告',
                                style: tt.labelSmall?.copyWith(color: s.onPrimaryContainer, fontWeight: FontWeight.w600),
                              ),
                            ),
                          ]),
                          if (ann.content.isNotEmpty) ...[
                            const SizedBox(height: 6),
                            Text(ann.content, style: tt.bodyMedium?.copyWith(height: 1.45)),
                          ],
                          if (ann.until != null || ann.actionUrl != null) ...[
                            const SizedBox(height: 8),
                            Row(children: [
                              if (ann.until != null)
                                Expanded(
                                  child: Text(
                                    _formatUntil(ann.until!),
                                    style: tt.labelSmall?.copyWith(color: s.onSurfaceVariant),
                                  ),
                                )
                              else
                                const Spacer(),
                              if (ann.actionUrl != null)
                                TextButton.icon(
                                  onPressed: () => NativeBridge.openUrl(ann.actionUrl!),
                                  icon: const Icon(Icons.open_in_new_rounded, size: 16),
                                  label: Text(ann.actionLabel ?? '查看详情'),
                                ),
                            ]),
                          ],
                        ],
                      ),
                    ),
                  ),
                ],
            ],
          ),
        );
      },
    );
  }
}
