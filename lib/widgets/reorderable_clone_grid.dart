import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../models/clone_app.dart';
import '../state/settings_store.dart';
import 'clone_card.dart';

/// 自适应列数的懒加载网格/列表（SliverGrid.builder，只构建可见卡片），长按拖拽实时排序。
///
/// 支持一行两个（双列）、一行三个（三列）与列表式三种排列模式；
/// 卡片高度随系统字体缩放增加，避免大字体下溢出。
class ReorderableCloneGrid extends StatefulWidget {
  const ReorderableCloneGrid({
    super.key,
    required this.clones,
    required this.onReorder,
    required this.onTap,
    required this.onOpen,
    this.onOpenFreeform,
    required this.onDelete,
    required this.onPin,
    this.onRename,
    this.onAnother,
    this.onOpenPackage,
    this.showPackageLaunch,
    this.isDefault,
    this.isRunning,
    this.onStop,
    this.onSetGroup,
    this.layout = HomeCardLayout.grid2,
    this.tapToLaunch = false,
    this.reorderEnabled = true,
    this.headerSlivers = const [],
    this.emptySliver,
    this.mockingUid,
    this.isMocking,
    this.padding = const EdgeInsets.fromLTRB(20, 8, 20, 140),
  });

  final List<CloneApp> clones;
  final void Function(String fromUid, String toUid) onReorder;
  final ValueChanged<CloneApp> onTap;
  final ValueChanged<CloneApp> onOpen;
  final ValueChanged<CloneApp>? onOpenFreeform;
  final ValueChanged<CloneApp> onDelete;
  final ValueChanged<CloneApp> onPin;
  final ValueChanged<CloneApp>? onRename;
  final ValueChanged<CloneApp>? onAnother;

  /// 同一应用有多份分身时，未指定具体分身的打开。
  final ValueChanged<CloneApp>? onOpenPackage;
  final bool Function(CloneApp clone)? showPackageLaunch;
  final bool Function(CloneApp clone)? isDefault;
  final bool Function(CloneApp clone)? isRunning;
  final ValueChanged<CloneApp>? onStop;
  final ValueChanged<CloneApp>? onSetGroup;
  final HomeCardLayout layout;
  final bool tapToLaunch;
  final bool reorderEnabled;
  final List<Widget> headerSlivers;
  final Widget? emptySliver;
  final String? mockingUid;
  final bool Function(CloneApp clone)? isMocking;
  final EdgeInsets padding;

  /// 默认双列模式列数（公开以便既有测试与兼容调用）。
  static int columnsFor(double width) => (width / 190).floor().clamp(2, 6);

  /// 按指定排列方式计算列数。
  static int columnsForLayout(double width, HomeCardLayout layout) => switch (layout) {
        HomeCardLayout.list => 1,
        HomeCardLayout.grid2 => columnsFor(width),
        HomeCardLayout.grid3 => (width / 120).floor().clamp(3, 6),
      };

  /// 卡片高度：基础 160，字体放大时按比例增加（textScaler 最大 1.3）。
  static double extentFor(TextScaler scaler, {bool withChip = true}) =>
      (withChip ? 170.0 : 150.0) + (scaler.scale(14) - 14) / 14 * 90;

  /// 按指定排列方式与字体缩放计算卡片高度。
  static double extentForLayout(
    TextScaler scaler,
    HomeCardLayout layout, {
    bool withChip = true,
  }) {
    final scaleDelta = (scaler.scale(14) - 14) / 14;
    return switch (layout) {
      HomeCardLayout.grid2 => extentFor(scaler, withChip: withChip),
      HomeCardLayout.grid3 => (withChip ? 158.0 : 142.0) + scaleDelta * 88,
      HomeCardLayout.list => (withChip ? 102.0 : 84.0) + scaleDelta * 72,
    };
  }

  @override
  State<ReorderableCloneGrid> createState() => _ReorderableCloneGridState();
}

class _ReorderableCloneGridState extends State<ReorderableCloneGrid> {
  static const _gap = 14.0;
  String? _dragging;

  @override
  Widget build(BuildContext context) {
    final items = widget.clones;
    final scaler = MediaQuery.textScalerOf(context);
    final hasMock = items.any((c) => c.mockEnabled);
    final gap = widget.layout == HomeCardLayout.grid2 ? _gap : 10.0;
    final effectivePadding = widget.layout == HomeCardLayout.grid3
        ? widget.padding.copyWith(left: 16, right: 16)
        : widget.padding;
    final extent = widget.layout == HomeCardLayout.grid2
        ? ReorderableCloneGrid.extentFor(scaler)
        : ReorderableCloneGrid.extentForLayout(scaler, widget.layout, withChip: hasMock);
    return LayoutBuilder(builder: (context, box) {
      final cols = ReorderableCloneGrid.columnsForLayout(box.maxWidth - effectivePadding.horizontal, widget.layout);
      final w = (box.maxWidth - effectivePadding.horizontal - gap * (cols - 1)) / cols;
      return CustomScrollView(
        physics: const BouncingScrollPhysics(parent: AlwaysScrollableScrollPhysics()),
        slivers: [
          ...widget.headerSlivers,
          if (items.isEmpty && widget.emptySliver != null)
            widget.emptySliver!
          else
            SliverPadding(
              padding: effectivePadding,
              sliver: SliverGrid.builder(
                gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                  crossAxisCount: cols,
                  mainAxisSpacing: gap,
                  crossAxisSpacing: gap,
                  mainAxisExtent: extent,
                ),
                itemCount: items.length,
                findChildIndexCallback: (key) {
                  final i = items.indexWhere((c) => ValueKey(c.uid) == key);
                  return i < 0 ? null : i;
                },
                itemBuilder: (context, i) => _cell(items[i], w, extent),
              ),
            ),
        ],
      );
    });
  }

  Widget _cell(CloneApp c, double w, double h) {
    final running = widget.isRunning?.call(c) ?? false;
    final isDef = widget.isDefault?.call(c) ?? false;
    final mocking = widget.isMocking?.call(c) ?? (widget.mockingUid == c.uid);
    final card = CloneCard(
      clone: c,
      layout: widget.layout,
      onTap: () => widget.onTap(c),
      onOpen: () => widget.onOpen(c),
      onOpenDetail: () => widget.onTap(c),
      onOpenFreeform: widget.onOpenFreeform == null ? null : () => widget.onOpenFreeform!(c),
      onDelete: () => widget.onDelete(c),
      onPin: () => widget.onPin(c),
      onRename: widget.onRename == null ? null : () => widget.onRename!(c),
      onAnother: widget.onAnother == null ? null : () => widget.onAnother!(c),
      onOpenPackage: widget.onOpenPackage != null && (widget.showPackageLaunch?.call(c) ?? false)
          ? () => widget.onOpenPackage!(c)
          : null,
      onStop: widget.onStop == null ? null : () => widget.onStop!(c),
      onSetGroup: widget.onSetGroup == null ? null : () => widget.onSetGroup!(c),
      isDefault: isDef,
      running: running,
      tapToLaunch: widget.tapToLaunch,
      mocking: mocking,
    );
    if (!widget.reorderEnabled) {
      return RepaintBoundary(key: ValueKey(c.uid), child: card);
    }
    return RepaintBoundary(
      key: ValueKey(c.uid),
      child: DragTarget<String>(
        onWillAcceptWithDetails: (d) {
          if (d.data != c.uid && widget.clones.any((e) => e.uid == d.data)) {
            HapticFeedback.selectionClick();
            widget.onReorder(d.data, c.uid);
          }
          return true;
        },
        builder: (context, _, _) => LongPressDraggable<String>(
          data: c.uid,
          hapticFeedbackOnStart: true,
          onDragStarted: () => setState(() => _dragging = c.uid),
          onDragEnd: (_) => setState(() => _dragging = null),
          feedback: SizedBox(
            width: w,
            height: h,
            child: Transform.scale(
              scale: 1.05,
              child: Material(
                type: MaterialType.transparency,
                child: CloneCard(
                  clone: c,
                  layout: widget.layout,
                  isDefault: isDef,
                  running: running,
                  tapToLaunch: widget.tapToLaunch,
                  mocking: mocking,
                  onTap: () {},
                  onOpen: () {},
                  onDelete: () {},
                  onPin: () {},
                  dragging: true,
                ),
              ),
            ),
          ),
          childWhenDragging: Opacity(opacity: _dragging == c.uid ? 0.25 : 1, child: card),
          child: card,
        ),
      ),
    );
  }
}
