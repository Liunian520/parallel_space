import 'package:flutter/material.dart';

import '../models/clone_app.dart';
import '../state/settings_store.dart';
import 'app_icon.dart';
import 'glass.dart';
import 'pressable.dart';

/// 首页网格/列表中的分身卡片（真实应用图标；不使用实时模糊）。
class CloneCard extends StatelessWidget {
  const CloneCard({
    super.key,
    required this.clone,
    required this.onTap,
    required this.onOpen,
    this.onOpenDetail,
    this.onOpenFreeform,
    required this.onDelete,
    required this.onPin,
    this.onRename,
    this.onAnother,
    this.onOpenPackage,
    this.onStop,
    this.onSetGroup,
    this.layout = HomeCardLayout.grid2,
    this.isDefault = false,
    this.running = false,
    this.tapToLaunch = false,
    this.mocking = false,
    this.dragging = false,
  });

  final CloneApp clone;
  final VoidCallback onTap;
  final VoidCallback onOpen;
  final VoidCallback? onOpenDetail;
  final VoidCallback? onOpenFreeform;
  final VoidCallback onDelete;
  final VoidCallback onPin;
  final VoidCallback? onRename;
  final VoidCallback? onAnother;
  final VoidCallback? onOpenPackage;
  final VoidCallback? onStop;
  final VoidCallback? onSetGroup;
  final HomeCardLayout layout;
  final bool isDefault;
  final bool running;
  final bool tapToLaunch;
  final bool mocking;
  final bool dragging;

  @override
  Widget build(BuildContext context) {
    final tt = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;
    final dark = Theme.of(context).brightness == Brightness.dark;
    final runningColor = dark ? const Color(0xFF4ADE80) : const Color(0xFF16A34A);
    final isAlive = running && !clone.frozen;
    final baseStatus = clone.frozen
        ? '已冻结'
        : (isAlive ? '运行中' : (clone.version.isEmpty ? '分身' : 'v${clone.version}'));
    final group = CloneApp.normalizeGroupTag(clone.groupTag);
    final statusLabel = group == null ? baseStatus : '$baseStatus · $group';
    final detailAction = onOpenDetail ?? onTap;

    final card = switch (layout) {
      HomeCardLayout.grid2 => _buildGrid2Card(tt, s, runningColor, isAlive, statusLabel, detailAction),
      HomeCardLayout.grid3 => _buildGrid3Card(tt, s, runningColor, isAlive, statusLabel, detailAction),
      HomeCardLayout.list => _buildListCard(tt, s, runningColor, isAlive, statusLabel, detailAction),
    };
    if (!dragging) return card;
    return DecoratedBox(
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(layout == HomeCardLayout.grid2 ? 28 : 22),
        boxShadow: [BoxShadow(color: s.primary.withValues(alpha: 0.35), blurRadius: 24, offset: const Offset(0, 10))],
      ),
      child: card,
    );
  }

  Widget _buildGrid2Card(
    TextTheme tt,
    ColorScheme s,
    Color runningColor,
    bool isAlive,
    String statusLabel,
    VoidCallback detailAction,
  ) {
    return Glass(
      child: Pressable(
        onTap: tapToLaunch ? onOpen : onTap,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(14, 10, 2, 12),
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
              Padding(
                padding: const EdgeInsets.only(top: 6),
                child: _buildIconStack(s, runningColor, isAlive, size: 52),
              ),
              const Spacer(),
              // 紧凑尺寸：320dp 宽屏幕上 48dp 的默认按钮会让这一行溢出
              _buildMenuButton(s, detailAction, isAlive),
            ]),
            const Spacer(),
            Padding(
              padding: const EdgeInsets.only(right: 10),
              child: Text(clone.customName, maxLines: 1, overflow: TextOverflow.ellipsis, style: tt.titleMedium),
            ),
            const SizedBox(height: 2),
            Padding(
              padding: const EdgeInsets.only(right: 8),
              child: Row(children: [
                Expanded(
                  child: Row(children: [
                    Flexible(child: _buildStatusText(tt, s, runningColor, isAlive, statusLabel)),
                    if (clone.locked) ...[
                      const SizedBox(width: 4),
                      Icon(Icons.lock_rounded, size: 13, color: s.onSurfaceVariant),
                    ],
                  ]),
                ),
                if (!dragging) ...[
                  const SizedBox(width: 4),
                  _CornerActionButton(
                    icon: tapToLaunch ? Icons.tune_rounded : Icons.play_arrow_rounded,
                    tooltip: tapToLaunch ? '分身详情' : '直接打开',
                    onTap: tapToLaunch ? detailAction : onOpen,
                  ),
                ],
              ]),
            ),
            if (clone.mockEnabled) ...[
              const SizedBox(height: 6),
              Padding(
                padding: const EdgeInsets.only(right: 10),
                child: _LocationChip(name: clone.mockName, active: mocking),
              ),
            ],
          ]),
        ),
      ),
    );
  }

  Widget _buildGrid3Card(
    TextTheme tt,
    ColorScheme s,
    Color runningColor,
    bool isAlive,
    String statusLabel,
    VoidCallback detailAction,
  ) {
    return Glass(
      radius: 22,
      child: Pressable(
        onTap: tapToLaunch ? onOpen : onTap,
        child: Stack(
          children: [
            Center(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(6, 14, 6, 8),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.center,
                  children: [
                    _buildIconStack(s, runningColor, isAlive, size: 40, compactBadge: true),
                    const SizedBox(height: 6),
                    Text(
                      clone.customName,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      textAlign: TextAlign.center,
                      style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700),
                    ),
                    const SizedBox(height: 2),
                    Row(
                      mainAxisSize: MainAxisSize.min,
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        Flexible(
                          child: _buildStatusText(tt, s, runningColor, isAlive, statusLabel, fontSize: 11),
                        ),
                        if (clone.locked) ...[
                          const SizedBox(width: 3),
                          Icon(Icons.lock_rounded, size: 11, color: s.onSurfaceVariant),
                        ],
                      ],
                    ),
                    if (clone.mockEnabled) ...[
                      const SizedBox(height: 4),
                      _LocationChip(name: clone.mockName, active: mocking, compact: true),
                    ],
                  ],
                ),
              ),
            ),
            if (!dragging)
              Positioned(
                top: 0,
                right: 0,
                child: _buildMenuButton(s, detailAction, isAlive, compact: true),
              ),
          ],
        ),
      ),
    );
  }

  Widget _buildListCard(
    TextTheme tt,
    ColorScheme s,
    Color runningColor,
    bool isAlive,
    String statusLabel,
    VoidCallback detailAction,
  ) {
    return Glass(
      radius: 22,
      child: Pressable(
        onTap: tapToLaunch ? onOpen : onTap,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(12, 10, 4, 10),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.center,
            children: [
              _buildIconStack(s, runningColor, isAlive, size: 46),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  mainAxisAlignment: MainAxisAlignment.center,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        Flexible(
                          child: Text(
                            clone.customName,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: tt.titleMedium,
                          ),
                        ),
                        if (clone.locked) ...[
                          const SizedBox(width: 4),
                          Icon(Icons.lock_rounded, size: 14, color: s.onSurfaceVariant),
                        ],
                      ],
                    ),
                    const SizedBox(height: 2),
                    _buildStatusText(tt, s, runningColor, isAlive, statusLabel),
                    if (clone.mockEnabled) ...[
                      const SizedBox(height: 4),
                      _LocationChip(name: clone.mockName, active: mocking, compact: true),
                    ],
                  ],
                ),
              ),
              if (!dragging) ...[
                const SizedBox(width: 6),
                _CornerActionButton(
                  icon: tapToLaunch ? Icons.tune_rounded : Icons.play_arrow_rounded,
                  tooltip: tapToLaunch ? '分身详情' : '直接打开',
                  onTap: tapToLaunch ? detailAction : onOpen,
                ),
              ],
              _buildMenuButton(s, detailAction, isAlive),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildIconStack(
    ColorScheme s,
    Color runningColor,
    bool isAlive, {
    required double size,
    bool compactBadge = false,
  }) {
    final badgeFontSize = compactBadge ? 8.5 : 9.0;
    final badgeHPad = compactBadge ? 4.0 : 5.0;
    final dotSize = compactBadge ? 9.5 : 11.0;
    return Stack(clipBehavior: Clip.none, children: [
      Opacity(
        opacity: clone.frozen ? 0.45 : 1,
        child: AppIcon(packageName: clone.packageName, label: clone.customName, size: size),
      ),
      if (clone.frozen)
        Positioned.fill(
          child: Center(child: Icon(Icons.ac_unit_rounded, color: s.primary, size: size * 0.46)),
        ),
      if (isAlive)
        Positioned(
          right: -2,
          top: -2,
          child: Container(
            width: dotSize,
            height: dotSize,
            decoration: BoxDecoration(
              color: runningColor,
              shape: BoxShape.circle,
              border: Border.all(color: s.surface, width: 1.8),
            ),
          ),
        ),
      if (clone.ephemeral)
        Positioned(
          right: compactBadge ? -6 : -8,
          bottom: compactBadge ? -3 : -4,
          child: Container(
            padding: EdgeInsets.symmetric(horizontal: badgeHPad, vertical: 1),
            decoration: BoxDecoration(color: s.errorContainer, borderRadius: BorderRadius.circular(6)),
            child: Text(
              '阅后即焚',
              style: TextStyle(color: s.onErrorContainer, fontSize: badgeFontSize, fontWeight: FontWeight.w800),
            ),
          ),
        )
      else if (isDefault)
        Positioned(
          right: compactBadge ? -5 : -6,
          bottom: compactBadge ? -3 : -4,
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 1),
            decoration: BoxDecoration(color: s.primary, borderRadius: BorderRadius.circular(6)),
            child: Text('默认', style: TextStyle(color: s.onPrimary, fontSize: badgeFontSize, fontWeight: FontWeight.w800)),
          ),
        ),
    ]);
  }

  Widget _buildStatusText(
    TextTheme tt,
    ColorScheme s,
    Color runningColor,
    bool isAlive,
    String statusLabel, {
    double? fontSize,
  }) {
    return Text(
      statusLabel,
      maxLines: 1,
      overflow: TextOverflow.ellipsis,
      style: tt.bodySmall?.copyWith(
        fontSize: fontSize,
        color: isAlive ? runningColor : s.onSurfaceVariant,
        fontWeight: isAlive ? FontWeight.w600 : null,
      ),
    );
  }

  Widget _buildMenuButton(
    ColorScheme s,
    VoidCallback detailAction,
    bool isAlive, {
    bool compact = false,
  }) {
    return PopupMenuButton<String>(
      tooltip: '更多操作',
      padding: EdgeInsets.zero,
      constraints: const BoxConstraints(minWidth: 160),
      style: IconButton.styleFrom(
        minimumSize: compact ? const Size(26, 26) : const Size(36, 36),
        tapTargetSize: MaterialTapTargetSize.shrinkWrap,
      ),
      icon: Icon(Icons.more_vert_rounded, size: compact ? 17 : 22, color: s.onSurfaceVariant),
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(20)),
      onSelected: (v) => switch (v) {
        'detail' => detailAction(),
        'open' => onOpen(),
        'freeform' => onOpenFreeform?.call(),
        'stop' => onStop?.call(),
        'group' => onSetGroup?.call(),
        'pin' => onPin(),
        'rename' => onRename?.call(),
        'another' => onAnother?.call(),
        'generic' => onOpenPackage?.call(),
        _ => onDelete(),
      },
      itemBuilder: (_) => [
        if (tapToLaunch)
          const PopupMenuItem(
              value: 'detail', child: ListTile(leading: Icon(Icons.tune_rounded), title: Text('分身详情与设置'))),
        if (onRename != null)
          const PopupMenuItem(value: 'rename', child: ListTile(leading: Icon(Icons.edit_rounded), title: Text('改名'))),
        if (onAnother != null)
          const PopupMenuItem(
              value: 'another', child: ListTile(leading: Icon(Icons.library_add_rounded), title: Text('再分身一个'))),
        const PopupMenuItem(value: 'open', child: ListTile(leading: Icon(Icons.open_in_new_rounded), title: Text('打开'))),
        if (onOpenFreeform != null)
          const PopupMenuItem(
              value: 'freeform',
              child: ListTile(leading: Icon(Icons.picture_in_picture_alt_rounded), title: Text('以小窗打开'))),
        if (isAlive && onStop != null)
          const PopupMenuItem(
              value: 'stop', child: ListTile(leading: Icon(Icons.stop_circle_outlined), title: Text('强制停止'))),
        if (onSetGroup != null)
          const PopupMenuItem(
              value: 'group', child: ListTile(leading: Icon(Icons.label_outline_rounded), title: Text('设置分组标签'))),
        if (onOpenPackage != null)
          const PopupMenuItem(
            value: 'generic',
            child: ListTile(leading: Icon(Icons.star_outline_rounded), title: Text('按默认打开')),
          ),
        const PopupMenuItem(
            value: 'pin', child: ListTile(leading: Icon(Icons.add_to_home_screen_rounded), title: Text('添加到桌面'))),
        PopupMenuItem(
            value: 'delete',
            child: ListTile(
              leading: const Icon(Icons.delete_outline_rounded),
              title: Text(clone.ephemeral ? '立即焚毁' : '删除分身'),
            )),
      ],
    );
  }
}

class _CornerActionButton extends StatelessWidget {
  const _CornerActionButton({
    required this.icon,
    required this.tooltip,
    required this.onTap,
  });

  final IconData icon;
  final String tooltip;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Tooltip(
      message: tooltip,
      child: Material(
        color: s.primary.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(10),
        child: InkWell(
          borderRadius: BorderRadius.circular(10),
          onTap: onTap,
          child: SizedBox(
            width: 28,
            height: 28,
            child: Icon(icon, size: 17, color: s.primary),
          ),
        ),
      ),
    );
  }
}

class _LocationChip extends StatelessWidget {
  const _LocationChip({required this.name, required this.active, this.compact = false});
  final String name;
  final bool active;
  final bool compact;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final c = active ? s.tertiary : s.onSurfaceVariant;
    return Container(
      padding: EdgeInsets.symmetric(horizontal: compact ? 6 : 8, vertical: compact ? 2 : 3),
      decoration: BoxDecoration(color: c.withValues(alpha: 0.14), borderRadius: BorderRadius.circular(10)),
      child: Row(mainAxisSize: MainAxisSize.min, children: [
        Icon(active ? Icons.my_location_rounded : Icons.location_on_outlined, size: compact ? 11 : 12, color: c),
        const SizedBox(width: 3),
        Flexible(
          child: Text(
            name,
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
            style: TextStyle(fontSize: compact ? 10 : 11, color: c, fontWeight: FontWeight.w600),
          ),
        ),
      ]),
    );
  }
}
