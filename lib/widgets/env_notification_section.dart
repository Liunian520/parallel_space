import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../models/clone_app.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import 'glass.dart';
import 'section_tile.dart';

class _EnvPreset {
  const _EnvPreset(this.label, this.localeTag, this.timeZoneId);

  final String label;
  final String localeTag;
  final String timeZoneId;
}

const List<_EnvPreset> _kEnvPresets = [
  _EnvPreset('跟随系统（默认）', '', ''),
  _EnvPreset('中国 · 简体中文', 'zh-CN', 'Asia/Shanghai'),
  _EnvPreset('日本 · 东京', 'ja-JP', 'Asia/Tokyo'),
  _EnvPreset('新加坡 · 英文', 'en-SG', 'Asia/Singapore'),
  _EnvPreset('美国 · 纽约美东', 'en-US', 'America/New_York'),
  _EnvPreset('美国 · 洛杉矶美西', 'en-US', 'America/Los_Angeles'),
  _EnvPreset('英国 · 伦敦', 'en-GB', 'Europe/London'),
  _EnvPreset('德国 · 柏林', 'de-DE', 'Europe/Berlin'),
  _EnvPreset('韩国 · 首尔', 'ko-KR', 'Asia/Seoul'),
];

/// 单分身独立环境沙盒（防截屏、独立语言/时区）与通知隐私护盾（静默、脱敏、本地防撤回记录）。
class EnvNotificationSection extends StatefulWidget {
  const EnvNotificationSection({super.key, required this.clone});

  final CloneApp clone;

  @override
  State<EnvNotificationSection> createState() => _EnvNotificationSectionState();
}

class _EnvNotificationSectionState extends State<EnvNotificationSection> {
  bool _busy = false;
  bool _secureScreen = false;
  String _localeTag = '';
  String _timeZoneId = '';
  bool _mute = false;
  bool _redact = false;
  bool _recordHistory = false;
  int _mutedCount = 0;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void didUpdateWidget(EnvNotificationSection oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.clone.uid != widget.clone.uid) _load();
  }

  Future<void> _load() async {
    final loadingUid = widget.clone.uid;
    final results = await Future.wait([
      NativeBridge.getCloneEnv(widget.clone.packageName, userId: widget.clone.userId),
      NativeBridge.getCloneNotificationRule(widget.clone.packageName, userId: widget.clone.userId),
    ]);
    if (!mounted || widget.clone.uid != loadingUid) return;
    final env = results[0];
    final rule = results[1];
    setState(() {
      _secureScreen = env['secureScreen'] == true;
      _localeTag = (env['localeTag'] as String?)?.trim() ?? '';
      _timeZoneId = (env['timeZoneId'] as String?)?.trim() ?? '';
      _mute = rule['mute'] == true;
      _redact = rule['redact'] == true;
      _recordHistory = rule['recordHistory'] == true;
      _mutedCount = (rule['mutedCount'] as num?)?.toInt() ?? 0;
    });
  }

  Future<void> _saveEnv({bool? secureScreen, String? localeTag, String? timeZoneId}) async {
    final nextSecure = secureScreen ?? _secureScreen;
    final nextLocale = (localeTag ?? _localeTag).trim();
    final nextTz = (timeZoneId ?? _timeZoneId).trim();
    setState(() => _busy = true);
    final res = await NativeBridge.setCloneEnv(
      pkg: widget.clone.packageName,
      userId: widget.clone.userId,
      secureScreen: nextSecure,
      localeTag: nextLocale,
      timeZoneId: nextTz,
    );
    if (!mounted) return;
    setState(() {
      _busy = false;
      if (res['r'] == 'ok') {
        _secureScreen = res['secureScreen'] == true;
        _localeTag = (res['localeTag'] as String?)?.trim() ?? '';
        _timeZoneId = (res['timeZoneId'] as String?)?.trim() ?? '';
      }
    });
    if (res['r'] != 'ok') {
      showGlassSnack(context, res['detail']?.toString() ?? '没有保存环境设置');
      return;
    }
    if (localeTag != null || timeZoneId != null) {
      showGlassSnack(context, '语言与时区设置已保存，重开该分身后生效');
    } else if (secureScreen != null) {
      showGlassSnack(context, nextSecure ? '已开启防截屏与多任务隐私保护' : '已关闭防截屏与多任务保护');
    }
  }

  Future<void> _saveRule({bool? mute, bool? redact, bool? recordHistory}) async {
    final nextMute = mute ?? _mute;
    final nextRedact = redact ?? _redact;
    final nextRecord = recordHistory ?? _recordHistory;
    setState(() => _busy = true);
    final res = await NativeBridge.setCloneNotificationRule(
      pkg: widget.clone.packageName,
      userId: widget.clone.userId,
      mute: nextMute,
      redact: nextRedact,
      recordHistory: nextRecord,
    );
    if (!mounted) return;
    setState(() {
      _busy = false;
      if (res['r'] == 'ok') {
        _mute = res['mute'] == true;
        _redact = res['redact'] == true;
        _recordHistory = res['recordHistory'] == true;
        _mutedCount = (res['mutedCount'] as num?)?.toInt() ?? _mutedCount;
      }
    });
    if (res['r'] != 'ok') {
      showGlassSnack(context, res['detail']?.toString() ?? '没有保存通知隐私规则');
    } else {
      showGlassSnack(context, '通知隐私规则已更新');
    }
  }

  String _envSubtitle() {
    if (_localeTag.isEmpty && _timeZoneId.isEmpty) {
      return '当前跟随真机语言与时区（可按国家/地区一键伪装）';
    }
    for (final p in _kEnvPresets) {
      if (p.localeTag == _localeTag && p.timeZoneId == _timeZoneId) {
        return '已锁定：${p.label}（$_localeTag · $_timeZoneId）';
      }
    }
    final parts = <String>[
      if (_localeTag.isNotEmpty) '语言 $_localeTag',
      if (_timeZoneId.isNotEmpty) '时区 $_timeZoneId',
    ];
    return '已锁定：${parts.join(' · ')}';
  }

  Future<void> _pickRegion() async {
    final selected = await showModalBottomSheet<_EnvPreset>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => _RegionPickerSheet(currentLocale: _localeTag, currentTimeZone: _timeZoneId),
    );
    if (selected == null || !mounted) return;
    if (selected.label == '__custom__') {
      final custom = await showDialog<_EnvPreset>(
        context: context,
        builder: (_) => _CustomEnvDialog(initialLocale: _localeTag, initialTimeZone: _timeZoneId),
      );
      if (custom == null || !mounted) return;
      await _saveEnv(localeTag: custom.localeTag, timeZoneId: custom.timeZoneId);
      return;
    }
    await _saveEnv(localeTag: selected.localeTag, timeZoneId: selected.timeZoneId);
  }

  Future<void> _openHistorySheet() async {
    if (_busy) return;
    setState(() => _busy = true);
    final res = await NativeBridge.listCloneNotificationHistory(
      pkg: widget.clone.packageName,
      userId: widget.clone.userId,
      limit: 100,
    );
    if (!mounted) return;
    setState(() => _busy = false);
    final raw = (res['items'] as List?) ?? const [];
    final items = raw.whereType<Map>().map((m) => Map<String, dynamic>.from(m)).toList();
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (_) => _NotificationHistorySheet(
        clone: widget.clone,
        initialItems: items,
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    bool engineAvailable = true;
    try {
      engineAvailable = context.select<CloneStore, bool>((s) => s.engineAvailable);
    } on ProviderNotFoundException {
      engineAvailable = true;
    }
    if (!engineAvailable) return const SizedBox.shrink();

    return SectionCard(title: '环境与通知隐私', children: [
      GlassTile(
        icon: Icons.screenshot_monitor_rounded,
        title: '防截屏与多任务保护',
        subtitle: _secureScreen ? '已禁止分身内截屏/录屏，并在最近任务中隐藏内容' : '防止切换任务或系统截屏泄露该分身页面内容',
        trailing: Switch(
          value: _secureScreen,
          onChanged: _busy ? null : (v) => _saveEnv(secureScreen: v),
        ),
      ),
      GlassTile(
        icon: Icons.language_rounded,
        title: '独立语言与时区',
        subtitle: _envSubtitle(),
        onTap: _busy ? null : _pickRegion,
      ),
      GlassTile(
        icon: Icons.notifications_off_rounded,
        title: '通知静默免打扰',
        subtitle: _mute
            ? (_mutedCount > 0 ? '已静默免打扰（累计拦截 $_mutedCount 条横幅提示）' : '已开启，分身消息不弹窗、不震动、不出现在状态栏')
            : '屏蔽该分身的前台弹窗与状态栏横幅打扰',
        trailing: Switch(
          value: _mute,
          onChanged: _busy ? null : (v) => _saveRule(mute: v),
        ),
      ),
      GlassTile(
        icon: Icons.visibility_off_rounded,
        title: '通知内容防偷窥',
        subtitle: _redact
            ? '状态栏与锁屏仅显示「${widget.clone.customName} · 收到一条新消息」'
            : '在锁屏与通知栏隐藏发件人姓名和具体消息正文',
        trailing: Switch(
          value: _redact,
          onChanged: _busy ? null : (v) => _saveRule(redact: v),
        ),
      ),
      GlassTile(
        icon: Icons.history_rounded,
        title: '通知防撤回本地记录',
        subtitle: _recordHistory ? '已开启，本地保存最近 200 条通知原文供防撤回查看' : '仅保存在本机沙盒，消息被撤回或静默拦截后仍可回看',
        trailing: Switch(
          value: _recordHistory,
          onChanged: _busy ? null : (v) => _saveRule(recordHistory: v),
        ),
      ),
      GlassTile(
        icon: Icons.mark_chat_read_outlined,
        title: '查看通知历史',
        subtitle: '查看该分身已捕获的通知原文与状态',
        onTap: _busy ? null : _openHistorySheet,
      ),
    ]);
  }
}

class _RegionPickerSheet extends StatelessWidget {
  const _RegionPickerSheet({required this.currentLocale, required this.currentTimeZone});

  final String currentLocale;
  final String currentTimeZone;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final maxH = MediaQuery.sizeOf(context).height * 0.78;
    return GlassSheet(
      scrollable: false,
      padding: const EdgeInsets.fromLTRB(12, 12, 12, 12),
      child: ConstrainedBox(
        constraints: BoxConstraints(maxHeight: maxH),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Center(
              child: Container(
                width: 40,
                height: 4,
                decoration: BoxDecoration(color: s.outlineVariant, borderRadius: BorderRadius.circular(2)),
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(12, 12, 12, 8),
              child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                Text('选择独立语言与时区', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w700)),
                const SizedBox(height: 4),
                Text('仅对该分身进程独立生效，不影响真机与其他分身', style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant)),
              ]),
            ),
            Flexible(
              child: ListView(
                shrinkWrap: true,
                padding: const EdgeInsets.fromLTRB(4, 4, 4, 8),
                children: [
                  for (final p in _kEnvPresets)
                    ListTile(
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
                      leading: Icon(
                        p.localeTag == currentLocale && p.timeZoneId == currentTimeZone
                            ? Icons.radio_button_checked_rounded
                            : Icons.radio_button_off_rounded,
                        color: p.localeTag == currentLocale && p.timeZoneId == currentTimeZone
                            ? s.primary
                            : s.onSurfaceVariant,
                      ),
                      title: Text(p.label),
                      subtitle: p.localeTag.isEmpty && p.timeZoneId.isEmpty
                          ? const Text('使用手机当前语言与时区')
                          : Text('${p.localeTag} · ${p.timeZoneId}'),
                      onTap: () => Navigator.pop(context, p),
                    ),
                  const Divider(height: 12),
                  ListTile(
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
                    leading: Icon(Icons.tune_rounded, color: s.primary),
                    title: const Text('自定义语言与时区'),
                    subtitle: const Text('手动填写 BCP-47 语言标签与 IANA 时区名'),
                    onTap: () => Navigator.pop(context, const _EnvPreset('__custom__', '', '')),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _CustomEnvDialog extends StatefulWidget {
  const _CustomEnvDialog({required this.initialLocale, required this.initialTimeZone});

  final String initialLocale;
  final String initialTimeZone;

  @override
  State<_CustomEnvDialog> createState() => _CustomEnvDialogState();
}

class _CustomEnvDialogState extends State<_CustomEnvDialog> {
  late final _localeCtrl = TextEditingController(text: widget.initialLocale);
  late final _tzCtrl = TextEditingController(text: widget.initialTimeZone);

  @override
  void dispose() {
    _localeCtrl.dispose();
    _tzCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('自定义语言与时区'),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextField(
              controller: _localeCtrl,
              decoration: const InputDecoration(
                labelText: '语言标签（如 ja-JP / en-US）',
                hintText: '留空则跟随系统',
              ),
            ),
            const SizedBox(height: 12),
            TextField(
              controller: _tzCtrl,
              decoration: const InputDecoration(
                labelText: '时区 ID（如 Asia/Tokyo / UTC）',
                hintText: '留空则跟随系统',
              ),
            ),
          ],
        ),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context), child: const Text('取消')),
        FilledButton(
          onPressed: () => Navigator.pop(
            context,
            _EnvPreset('custom', _localeCtrl.text.trim(), _tzCtrl.text.trim()),
          ),
          child: const Text('保存'),
        ),
      ],
    );
  }
}

class _NotificationHistorySheet extends StatefulWidget {
  const _NotificationHistorySheet({required this.clone, required this.initialItems});

  final CloneApp clone;
  final List<Map<String, dynamic>> initialItems;

  @override
  State<_NotificationHistorySheet> createState() => _NotificationHistorySheetState();
}

class _NotificationHistorySheetState extends State<_NotificationHistorySheet> {
  late List<Map<String, dynamic>> _items = List<Map<String, dynamic>>.from(widget.initialItems);
  bool _clearing = false;
  String? _clearError;

  Future<void> _clear() async {
    setState(() {
      _clearing = true;
      _clearError = null;
    });
    final res = await NativeBridge.clearCloneNotificationHistory(pkg: widget.clone.packageName, userId: widget.clone.userId);
    if (!mounted) return;
    setState(() {
      _clearing = false;
      if (res['r'] == 'ok') {
        _items = const [];
      } else {
        _clearError = res['detail']?.toString() ?? '清空失败';
      }
    });
  }

  static String _fmtTs(dynamic raw) {
    final ms = (raw as num?)?.toInt() ?? 0;
    if (ms <= 0) return '';
    final dt = DateTime.fromMillisecondsSinceEpoch(ms);
    String p2(int v) => v.toString().padLeft(2, '0');
    return '${p2(dt.month)}-${p2(dt.day)} ${p2(dt.hour)}:${p2(dt.minute)}:${p2(dt.second)}';
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final maxH = MediaQuery.sizeOf(context).height * 0.78;
    return GlassSheet(
      scrollable: false,
      padding: const EdgeInsets.fromLTRB(12, 12, 12, 12),
      child: ConstrainedBox(
        constraints: BoxConstraints(maxHeight: maxH),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Center(
              child: Container(
                width: 40,
                height: 4,
                decoration: BoxDecoration(color: s.outlineVariant, borderRadius: BorderRadius.circular(2)),
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(12, 12, 4, 8),
              child: Row(children: [
                Expanded(
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    Text('通知防撤回记录', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w700)),
                    Text(
                      '${widget.clone.customName} · 仅存于本机沙盒',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                    ),
                  ]),
                ),
                if (_items.isNotEmpty)
                  TextButton.icon(
                    onPressed: _clearing ? null : _clear,
                    icon: const Icon(Icons.delete_sweep_rounded, size: 18),
                    label: const Text('清空记录'),
                  ),
              ]),
            ),
            if (_clearError != null)
              Padding(
                padding: const EdgeInsets.fromLTRB(12, 0, 12, 8),
                child: Text(
                  _clearError!,
                  style: tt.bodySmall?.copyWith(color: s.error, fontWeight: FontWeight.w600),
                ),
              ),
            if (_items.isEmpty)
              Padding(
                padding: const EdgeInsets.fromLTRB(12, 24, 12, 28),
                child: Center(
                  child: Text('暂无本地通知记录', style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant)),
                ),
              )
            else
              Flexible(
                child: ListView.separated(
                  shrinkWrap: true,
                  padding: const EdgeInsets.fromLTRB(12, 4, 12, 12),
                  itemCount: _items.length,
                  separatorBuilder: (_, _) => const Divider(height: 16),
                  itemBuilder: (_, i) {
                    final item = _items[i];
                    final title = item['title']?.toString().trim() ?? '';
                    final text = item['text']?.toString().trim() ?? '';
                    final muted = item['muted'] == true;
                    final redacted = item['redacted'] == true;
                    final ts = _fmtTs(item['tsMs']);
                    return Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(children: [
                          Expanded(
                            child: Text(
                              title.isEmpty ? '（无标题）' : title,
                              style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700),
                            ),
                          ),
                          if (ts.isNotEmpty)
                            Text(ts, style: tt.labelSmall?.copyWith(color: s.onSurfaceVariant)),
                        ]),
                        if (text.isNotEmpty) ...[
                          const SizedBox(height: 4),
                          Text(text, style: tt.bodySmall?.copyWith(color: s.onSurface)),
                        ],
                        if (muted || redacted) ...[
                          const SizedBox(height: 6),
                          Wrap(spacing: 6, runSpacing: 4, children: [
                            if (muted) _TagChip(label: '已静默', color: s.tertiary),
                            if (redacted) _TagChip(label: '已防偷窥', color: s.primary),
                          ]),
                        ],
                      ],
                    );
                  },
                ),
              ),
          ],
        ),
      ),
    );
  }
}

class _TagChip extends StatelessWidget {
  const _TagChip({required this.label, required this.color});

  final String label;
  final Color color;

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.14),
        borderRadius: BorderRadius.circular(8),
      ),
      child: Text(label, style: TextStyle(fontSize: 11, fontWeight: FontWeight.w700, color: color)),
    );
  }
}
