import '../models/app_info.dart';
import '../models/clone_app.dart';

/// 首页筛选胶囊项。
class CloneFilterChip {
  const CloneFilterChip({
    required this.scope,
    required this.label,
    this.count,
    this.isGroup = false,
    this.isStatus = false,
  });

  /// `'all'` | `'running'` | `'frozen'` | `'group:<tag>'` | `'cat:<categoryName>'`
  final String scope;
  final String label;
  final int? count;
  final bool isGroup;
  final bool isStatus;

  String get displayText => count == null ? label : '$label ($count)';
}

/// 构建首页动态筛选胶囊列表。
List<CloneFilterChip> buildHomeFilterChips(
  List<CloneApp> visible, {
  required Set<String> runningUids,
}) {
  final chips = <CloneFilterChip>[
    CloneFilterChip(scope: 'all', label: '全部', count: visible.length),
  ];

  final runningCount = visible.where((c) => runningUids.contains(c.uid) && !c.frozen).length;
  if (runningCount > 0) {
    chips.add(CloneFilterChip(scope: 'running', label: '运行中', count: runningCount, isStatus: true));
  }

  final frozenCount = visible.where((c) => c.frozen).length;
  if (frozenCount > 0) {
    chips.add(CloneFilterChip(scope: 'frozen', label: '已冻结', count: frozenCount, isStatus: true));
  }

  final groupCounts = <String, int>{};
  for (final c in visible) {
    final tag = CloneApp.normalizeGroupTag(c.groupTag);
    if (tag != null) {
      groupCounts[tag] = (groupCounts[tag] ?? 0) + 1;
    }
  }
  for (final entry in groupCounts.entries) {
    chips.add(CloneFilterChip(
      scope: 'group:${entry.key}',
      label: entry.key,
      count: entry.value,
      isGroup: true,
    ));
  }

  final catCounts = <AppCategory, int>{};
  for (final c in visible) {
    catCounts[c.category] = (catCounts[c.category] ?? 0) + 1;
  }
  if (catCounts.length >= 2) {
    for (final cat in AppCategory.values) {
      final count = catCounts[cat];
      if (count != null && count > 0) {
        chips.add(CloneFilterChip(
          scope: 'cat:${cat.name}',
          label: cat.label,
          count: count,
        ));
      }
    }
  }

  return chips;
}

/// 若当前选中的 scope 已失效（例如运行中全被停止或分组被清空），自动回退到 `'all'`。
String resolveEffectiveScope(String selected, List<CloneFilterChip> chips) {
  if (selected == 'all') return 'all';
  return chips.any((c) => c.scope == selected) ? selected : 'all';
}

/// 按 scope 与搜索关键词过滤首页可见分身。
List<CloneApp> filterVisibleClones(
  List<CloneApp> visible, {
  required String query,
  required String scope,
  required Set<String> runningUids,
}) {
  final q = query.trim().toLowerCase();
  return [
    for (final c in visible)
      if (_matchesScope(c, scope, runningUids) && _matchesQuery(c, q)) c,
  ];
}

bool _matchesScope(CloneApp c, String scope, Set<String> runningUids) {
  if (scope == 'all' || scope.isEmpty) return true;
  if (scope == 'running') return runningUids.contains(c.uid) && !c.frozen;
  if (scope == 'frozen') return c.frozen;
  if (scope.startsWith('group:')) {
    final target = scope.substring('group:'.length);
    return CloneApp.normalizeGroupTag(c.groupTag) == target;
  }
  if (scope.startsWith('cat:')) {
    final target = scope.substring('cat:'.length);
    return c.category.name == target;
  }
  return true;
}

bool _matchesQuery(CloneApp c, String q) {
  if (q.isEmpty) return true;
  final tag = CloneApp.normalizeGroupTag(c.groupTag)?.toLowerCase() ?? '';
  return c.customName.toLowerCase().contains(q) ||
      c.appName.toLowerCase().contains(q) ||
      c.packageName.toLowerCase().contains(q) ||
      tag.contains(q) ||
      c.category.label.toLowerCase().contains(q);
}

/// 格式化内存占用（KB -> KB / MB / GB）。
String formatMemoryKb(int kb) {
  if (kb <= 0) return '0 KB';
  if (kb >= 1024 * 1024) return '${(kb / (1024 * 1024)).toStringAsFixed(1)} GB';
  if (kb >= 1024) return '${(kb / 1024).toStringAsFixed(1)} MB';
  return '$kb KB';
}
