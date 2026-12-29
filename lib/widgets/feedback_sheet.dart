import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../services/clone_actions.dart';
import '../services/feedback_service.dart';
import '../services/native_bridge.dart';
import '../services/telemetry_service.dart';
import '../services/update_service.dart';
import 'glass.dart';

Future<void> showFeedbackSheet(
  BuildContext context, {
  String initialCategory = 'bug',
  String initialNote = '',
  FeedbackService? feedbackService,
}) async {
  final upd = context.read<UpdateService>();
  final telemetry = TelemetryService.maybeOf(context);
  final service = feedbackService ?? FeedbackService(await SharedPreferences.getInstance());
  if (!context.mounted) return;
  await showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    backgroundColor: Colors.transparent,
    builder: (ctx) => _FeedbackSheet(
      updateService: upd,
      telemetry: telemetry,
      feedbackService: service,
      initialCategory: initialCategory,
      initialNote: initialNote,
    ),
  );
}

class _FeedbackSheet extends StatefulWidget {
  const _FeedbackSheet({
    required this.updateService,
    required this.telemetry,
    required this.feedbackService,
    required this.initialCategory,
    required this.initialNote,
  });

  final UpdateService updateService;
  final TelemetryService? telemetry;
  final FeedbackService feedbackService;
  final String initialCategory;
  final String initialNote;

  @override
  State<_FeedbackSheet> createState() => _FeedbackSheetState();
}

class _FeedbackSheetState extends State<_FeedbackSheet> {
  static const List<({String id, String label})> _categories = [
    (id: 'bug', label: '闪退/打不开'),
    (id: 'compat', label: '分身兼容问题'),
    (id: 'feature', label: '功能建议'),
    (id: 'other', label: '其他'),
  ];

  late String _category;
  late final TextEditingController _noteCtrl;
  bool _includeDiagnostics = true;
  bool _submitting = false;
  bool _verifyingGate = false;
  bool _gateDisabledByServer = false;
  String? _gateToken;
  DateTime? _gateExpiresAt;
  String? _error;
  FeedbackSubmitResult? _result;

  @override
  void initState() {
    super.initState();
    _category = _categories.any((c) => c.id == widget.initialCategory) ? widget.initialCategory : 'bug';
    _noteCtrl = TextEditingController(text: widget.initialNote);
  }

  @override
  void dispose() {
    _noteCtrl.dispose();
    super.dispose();
  }

  bool get _needsGate =>
      !_gateDisabledByServer &&
      widget.feedbackService.needsGateVerification(
        gateEnabled: widget.updateService.linkGate.enabled,
        bootstrapLoaded: widget.updateService.hasBootstrapData,
        remoteGateRequired: widget.updateService.gateFeedbackRequired,
      );

  String? get _validGateToken {
    final token = _gateToken?.trim();
    if (token == null || token.isEmpty) return null;
    final exp = _gateExpiresAt;
    if (exp != null && !DateTime.now().add(const Duration(seconds: 15)).isBefore(exp)) {
      return null;
    }
    return token;
  }

  bool get _gateVerified => _validGateToken != null;

  Future<void> _verifyGateOnly() async {
    if (_submitting || _verifyingGate) return;
    setState(() {
      _verifyingGate = true;
      _error = null;
    });
    try {
      final res = await widget.feedbackService.requestGateChallenge();
      if (!mounted) return;
      setState(() {
        _verifyingGate = false;
        if (!res.enabled) {
          _gateDisabledByServer = true;
          _gateToken = null;
          _gateExpiresAt = null;
        } else {
          _gateToken = res.gateToken;
          _gateExpiresAt = res.expiresAt;
        }
      });
    } on FeedbackCancelledException catch (e) {
      if (!mounted) return;
      setState(() {
        _verifyingGate = false;
        _error = e.message;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _verifyingGate = false;
        _error = '$e'.replaceFirst('Bad state: ', '');
      });
    }
  }

  Future<void> _submit() async {
    if (_submitting || _verifyingGate) return;
    final note = _noteCtrl.text.trim();
    if (note.isEmpty && !_includeDiagnostics) {
      setState(() => _error = '请简单描述问题，或勾选附带脱敏诊断日志');
      return;
    }
    final pendingToken = _validGateToken;
    setState(() {
      _submitting = true;
      _error = null;
    });
    try {
      final res = await widget.feedbackService.submitFeedback(
        category: _category,
        note: note,
        includeDiagnostics: _includeDiagnostics,
        updateService: widget.updateService,
        telemetry: widget.telemetry,
        preVerifiedGateToken: pendingToken,
      );
      if (!mounted) return;
      setState(() {
        _submitting = false;
        _result = res;
      });
    } on FeedbackCancelledException catch (e) {
      if (!mounted) return;
      setState(() {
        _submitting = false;
        if (pendingToken != null) {
          _gateToken = null;
          _gateExpiresAt = null;
        }
        _error = e.message;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _submitting = false;
        if (pendingToken != null) {
          _gateToken = null;
          _gateExpiresAt = null;
        }
        _error = '$e'.replaceFirst('Bad state: ', '');
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final remoteUrl = widget.updateService.feedbackUrl;
    final remoteLabel = widget.updateService.feedbackLabel ?? '官方支持渠道';

    return GlassSheet(
      padding: const EdgeInsets.fromLTRB(22, 12, 22, 22),
      child: _result != null ? _buildSuccess(context, _result!, s, tt) : _buildForm(context, s, tt, remoteUrl, remoteLabel),
    );
  }

  Widget _buildSuccess(BuildContext context, FeedbackSubmitResult res, ColorScheme s, TextTheme tt) {
    return Column(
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
        const SizedBox(height: 16),
        Row(children: [
          Icon(Icons.check_circle_rounded, color: s.primary, size: 28),
          const SizedBox(width: 10),
          Expanded(
            child: Text('反馈已收到', style: tt.titleLarge?.copyWith(fontWeight: FontWeight.w800)),
          ),
        ]),
        const SizedBox(height: 10),
        Text(
          '我们已生成您的专属诊断编号，排查问题或联系支持时请提供此编号：',
          style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant, height: 1.4),
        ),
        const SizedBox(height: 12),
        Glass(
          radius: 16,
          padding: const EdgeInsets.fromLTRB(14, 12, 10, 12),
          child: Row(children: [
            Expanded(
              child: SelectableText(
                res.reportId,
                style: tt.titleSmall?.copyWith(fontFamily: 'monospace', fontWeight: FontWeight.w700),
              ),
            ),
            TextButton.icon(
              onPressed: () {
                Clipboard.setData(ClipboardData(text: res.reportId));
                showGlassSnack(context, '已复制反馈编号');
              },
              icon: const Icon(Icons.copy_rounded, size: 16),
              label: const Text('复制'),
            ),
          ]),
        ),
        if (res.verifiedByGate) ...[
          const SizedBox(height: 10),
          Row(
            children: [
              Icon(Icons.verified_user_rounded, size: 16, color: s.primary),
              const SizedBox(width: 6),
              Text(
                '已完成 Link 盾安全验证',
                style: tt.bodySmall?.copyWith(color: s.primary, fontWeight: FontWeight.w600),
              ),
            ],
          ),
        ],
        const SizedBox(height: 18),
        SizedBox(
          width: double.infinity,
          child: FilledButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('完成'),
          ),
        ),
      ],
    );
  }

  Widget _buildGateCard(ColorScheme s, TextTheme tt) {
    final verified = _gateVerified;
    final busy = _submitting || _verifyingGate;
    final bgColor = verified
        ? s.primaryContainer.withValues(alpha: 0.45)
        : s.surfaceContainerHighest.withValues(alpha: 0.45);
    final borderColor = verified ? s.primary : s.outlineVariant;
    final statusTitle = verified ? 'Link 盾验证已通过' : 'Link 盾安全验证';
    final statusSubtitle = _verifyingGate
        ? '正在加载安全验证…'
        : (verified ? '验证凭据有效，可直接提交反馈' : '提交前需完成 Link 盾人机验证');

    return Container(
      decoration: BoxDecoration(
        color: bgColor,
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: borderColor),
      ),
      child: Material(
        type: MaterialType.transparency,
        child: InkWell(
          borderRadius: BorderRadius.circular(16),
          onTap: busy ? null : _verifyGateOnly,
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
            child: Row(
              children: [
                Icon(
                  verified ? Icons.verified_user_rounded : Icons.shield_outlined,
                  color: verified ? s.primary : s.onSurfaceVariant,
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        statusTitle,
                        style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        statusSubtitle,
                        style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 8),
                if (_verifyingGate)
                  const SizedBox(
                    width: 18,
                    height: 18,
                    child: CircularProgressIndicator(strokeWidth: 2),
                  )
                else if (verified)
                  Icon(Icons.check_circle_rounded, color: s.primary)
                else
                  FilledButton.tonal(
                    onPressed: busy ? null : _verifyGateOnly,
                    style: FilledButton.styleFrom(
                      visualDensity: VisualDensity.compact,
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                    ),
                    child: const Text('去验证'),
                  ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildForm(
    BuildContext context,
    ColorScheme s,
    TextTheme tt,
    String? remoteUrl,
    String remoteLabel,
  ) {
    final busy = _submitting || _verifyingGate;
    return Column(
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
        const SizedBox(height: 14),
        Row(children: [
          Icon(Icons.feedback_outlined, color: s.primary),
          const SizedBox(width: 8),
          Expanded(
            child: Text('问题反馈与诊断日志', style: tt.titleLarge?.copyWith(fontWeight: FontWeight.w800)),
          ),
        ]),
        const SizedBox(height: 10),
        Text('问题类型', style: tt.labelMedium?.copyWith(color: s.onSurfaceVariant)),
        const SizedBox(height: 6),
        Wrap(
          spacing: 8,
          runSpacing: 6,
          children: [
            for (final c in _categories)
              ChoiceChip(
                label: Text(c.label),
                selected: _category == c.id,
                onSelected: busy ? null : (_) => setState(() => _category = c.id),
              ),
          ],
        ),
        const SizedBox(height: 12),
        TextField(
          controller: _noteCtrl,
          enabled: !busy,
          maxLength: FeedbackService.kMaxNoteChars,
          minLines: 3,
          maxLines: 5,
          decoration: const InputDecoration(
            labelText: '问题描述或建议',
            hintText: '请描述触发步骤、出问题的应用名称或建议内容（例如在哪个页面操作时卡住）',
            border: OutlineInputBorder(),
            alignLabelWithHint: true,
          ),
        ),
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          value: _includeDiagnostics,
          onChanged: busy ? null : (v) => setState(() => _includeDiagnostics = v),
          title: const Text('附带脱敏诊断日志（推荐）'),
          subtitle: Text(
            '仅包含机型、系统版本及已自动抹除敏感词的引擎日志，不含密码本与账号数据',
            style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
          ),
        ),
        if (_needsGate) ...[
          const SizedBox(height: 6),
          _buildGateCard(s, tt),
        ],
        if (_error != null) ...[
          const SizedBox(height: 8),
          Text(_error!, style: tt.bodySmall?.copyWith(color: s.error)),
        ],
        const SizedBox(height: 14),
        SizedBox(
          width: double.infinity,
          child: Wrap(
            alignment: WrapAlignment.end,
            crossAxisAlignment: WrapCrossAlignment.center,
            spacing: 8,
            runSpacing: 8,
            children: [
              if (remoteUrl != null)
                OutlinedButton.icon(
                  onPressed: busy ? null : () => NativeBridge.openUrl(remoteUrl),
                  icon: const Icon(Icons.open_in_new_rounded, size: 16),
                  label: Text(remoteLabel),
                ),
              TextButton(
                onPressed: busy ? null : () => Navigator.pop(context),
                child: const Text('取消'),
              ),
              FilledButton.icon(
                onPressed: busy ? null : _submit,
                icon: _submitting
                    ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                    : const Icon(Icons.send_rounded, size: 18),
                label: Text(_submitting ? '正在提交…' : '提交反馈'),
              ),
            ],
          ),
        ),
      ],
    );
  }
}
