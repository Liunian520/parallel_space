import 'package:flutter/material.dart';

import '../models/clone_app.dart';
import 'glass.dart';

const List<String> kPresetGroupTags = ['工作', '生活', '游戏', '小号', '隐私'];

/// 弹出底部分组标签选择/自定义面板。
///
/// 返回 `null` 表示取消；返回 `''` 表示清除分组；返回非空字符串表示新分组名。
Future<String?> showGroupTagSheet(
  BuildContext context, {
  required String cloneName,
  String? currentTag,
  List<String> existingTags = const [],
}) {
  return showModalBottomSheet<String>(
    context: context,
    isScrollControlled: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => _GroupTagSheet(
      cloneName: cloneName,
      currentTag: currentTag,
      existingTags: existingTags,
    ),
  );
}

class _GroupTagSheet extends StatefulWidget {
  const _GroupTagSheet({
    required this.cloneName,
    required this.currentTag,
    required this.existingTags,
  });

  final String cloneName;
  final String? currentTag;
  final List<String> existingTags;

  @override
  State<_GroupTagSheet> createState() => _GroupTagSheetState();
}

class _GroupTagSheetState extends State<_GroupTagSheet> {
  late final TextEditingController _ctrl;
  late final List<String> _suggestions;

  @override
  void initState() {
    super.initState();
    final initial = CloneApp.normalizeGroupTag(widget.currentTag) ?? '';
    _ctrl = TextEditingController(text: initial);
    final seen = <String>{};
    final list = <String>[];
    for (final t in [...kPresetGroupTags, ...widget.existingTags]) {
      final norm = CloneApp.normalizeGroupTag(t);
      if (norm != null && seen.add(norm)) list.add(norm);
    }
    _suggestions = list;
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final currentNormalized = CloneApp.normalizeGroupTag(widget.currentTag);
    final inputNormalized = CloneApp.normalizeGroupTag(_ctrl.text);

    return GlassSheet(
      padding: const EdgeInsets.fromLTRB(20, 14, 20, 20),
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
                color: s.outlineVariant,
                borderRadius: BorderRadius.circular(2),
              ),
            ),
          ),
          Text('设置分组标签', style: tt.titleLarge?.copyWith(fontWeight: FontWeight.w800)),
          const SizedBox(height: 4),
          Text(
            '为「${widget.cloneName}」选择或输入分组，首页可按标签一键筛选',
            style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
          ),
          const SizedBox(height: 14),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              for (final tag in _suggestions)
                ChoiceChip(
                  label: Text(tag),
                  selected: inputNormalized == tag,
                  onSelected: (selected) {
                    setState(() {
                      if (selected) {
                        _ctrl.text = tag;
                        _ctrl.selection = TextSelection.collapsed(offset: tag.length);
                      } else {
                        _ctrl.clear();
                      }
                    });
                  },
                ),
            ],
          ),
          const SizedBox(height: 14),
          TextField(
            controller: _ctrl,
            maxLength: 12,
            textInputAction: TextInputAction.done,
            onChanged: (_) => setState(() {}),
            onSubmitted: (_) => Navigator.pop(context, CloneApp.normalizeGroupTag(_ctrl.text) ?? ''),
            decoration: InputDecoration(
              labelText: '自定义分组名',
              hintText: '如：副业、出海、常用',
              counterText: '',
              filled: true,
              border: OutlineInputBorder(
                borderRadius: BorderRadius.circular(16),
                borderSide: BorderSide.none,
              ),
              suffixIcon: _ctrl.text.isNotEmpty
                  ? IconButton(
                      tooltip: '清空',
                      icon: const Icon(Icons.close_rounded, size: 18),
                      onPressed: () => setState(() => _ctrl.clear()),
                    )
                  : null,
            ),
          ),
          const SizedBox(height: 16),
          Row(
            children: [
              if (currentNormalized != null)
                TextButton(
                  onPressed: () => Navigator.pop(context, ''),
                  style: TextButton.styleFrom(foregroundColor: s.error),
                  child: const Text('清除分组'),
                ),
              const Spacer(),
              TextButton(
                onPressed: () => Navigator.pop(context),
                child: const Text('取消'),
              ),
              const SizedBox(width: 8),
              FilledButton(
                onPressed: () => Navigator.pop(context, CloneApp.normalizeGroupTag(_ctrl.text) ?? ''),
                child: const Text('保存'),
              ),
            ],
          ),
        ],
      ),
    );
  }
}
