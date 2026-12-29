import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';

import '../models/app_info.dart';
import '../models/clone_app.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import '../widgets/blob_background.dart';
import '../widgets/glass.dart';

/// 容器默认自动宏开关与本机沙盒 MCP 接口控制台。
class SandboxAutomationScreen extends StatefulWidget {
  const SandboxAutomationScreen({super.key});

  @override
  State<SandboxAutomationScreen> createState() => _SandboxAutomationScreenState();
}

class _CustomPreset {
  const _CustomPreset(this.label, this.terms);
  final String label;
  final List<String> terms;
}

class _A11yStatus {
  const _A11yStatus({
    required this.on,
    this.connected = true,
    this.canPerformGestures = true,
  });

  final bool on;
  final bool connected;
  final bool canPerformGestures;

  bool get needsReconnect => on && (!connected || !canPerformGestures);

  @override
  bool operator ==(Object other) =>
      other is _A11yStatus &&
      other.on == on &&
      other.connected == connected &&
      other.canPerformGestures == canPerformGestures;

  @override
  int get hashCode => Object.hash(on, connected, canPerformGestures);
}

const _kCustomPresets = <_CustomPreset>[
  _CustomPreset('每日签到', ['签到', '立即签到', '打卡']),
  _CustomPreset('领取福利', ['立即领取', '开心收下', '领取']),
  _CustomPreset('关闭提醒', ['我知道了', '暂不开启', '以后再说']),
  _CustomPreset('跳过引导', ['立即体验', '跳过引导', '进入应用']),
];

class _SandboxAutomationScreenState extends State<SandboxAutomationScreen> with WidgetsBindingObserver {
  bool _autoSkipSplash = true;
  bool _autoLogin = true;
  bool _autoClickCustom = false;
  String _customClickText = '';

  bool _autoDismissUpdate = true;
  bool _autoDismissTeenMode = true;
  bool _autoDismissReview = false;
  bool _autoAgreeLogin = true;
  bool _autoSwitchPasswordLogin = true;
  bool _autoFillTotp = true;
  bool _customClickOncePerDay = false;
  bool _autoSkipHongguoAds = true;
  List<String> _excludedCloneUids = const [];
  bool _hostMacroEnabled = false;
  String _hostMacroScope = 'selected';
  bool _hostMacroAutoLogin = false;
  List<String> _hostMacroPackages = const [];
  List<String> _hostMacroExcludedPackages = const [];
  final ValueNotifier<_A11yStatus> _a11yNotifier = ValueNotifier<_A11yStatus>(const _A11yStatus(on: false));

  int _splashSkipped = 0;
  int _popupsDismissed = 0;
  int _autoLogins = 0;
  int _totpFilled = 0;
  int _customClicked = 0;
  int _hongguoAdsSkipped = 0;

  bool _running = false;
  int _port = 18765;
  String _token = '';
  String _url = 'http://127.0.0.1:18765/mcp';
  int _toolCount = 15;
  bool _showToken = false;
  bool _showMcpConfig = false;
  bool _statsExpanded = false;
  bool _loginExpanded = false;
  bool _popupsExpanded = false;
  List<Map<String, dynamic>> _logs = const [];
  bool _busy = false;
  late final TextEditingController _portCtrl = TextEditingController(text: '18765');

  int get _totalHits =>
      _splashSkipped + _popupsDismissed + _autoLogins + _totpFilled + _customClicked + _hongguoAdsSkipped;

  List<bool> get _allMacroStates => [
        _autoSkipSplash,
        _autoLogin,
        _autoClickCustom,
        _autoDismissUpdate,
        _autoDismissTeenMode,
        _autoDismissReview,
        _autoSkipHongguoAds,
      ];

  List<bool> get _popupMacroStates => [
        _autoDismissUpdate,
        _autoDismissTeenMode,
        _autoDismissReview,
      ];

  int get _enabledMacroCount => _allMacroStates.where((e) => e).length;

  int get _popupEnabledCount => _popupMacroStates.where((e) => e).length;

  String get _loginSummary {
    if (!_autoLogin) return '密码本有账号时自动填入登录';
    final parts = <String>[
      if (_autoSwitchPasswordLogin) '切密码',
      if (_autoAgreeLogin) '勾协议',
      if (_autoFillTotp) '2FA',
    ];
    return parts.isEmpty ? '仅基础填入并登录' : '已启用：${parts.join(' · ')}';
  }

  String get _popupSummary {
    final parts = <String>[
      if (_autoDismissUpdate) '更新提醒',
      if (_autoDismissTeenMode) '青少年',
      if (_autoDismissReview) '好评与通知',
    ];
    return parts.isEmpty ? '已全部关闭 · 点击展开' : parts.join(' · ');
  }

  String get _customClickSummary {
    final text = _customClickText.trim();
    if (!_autoClickCustom) {
      return text.isEmpty ? '点击「签到」「我知道了」等按钮' : '已配：$text';
    }
    if (text.isEmpty) return '点击配置按钮文字与预设';
    return _customClickOncePerDay ? '每日一次 · $text' : text;
  }

  String get _hostMacroSummary {
    if (!_hostMacroEnabled) return '在手机普通 App 内运行上方规则（需无障碍）';
    final a11y = _a11yNotifier.value;
    if (!a11y.on) return '未开启无障碍服务 · 点击去授权';
    if (a11y.needsReconnect) return '需重开无障碍以启用手势上滑 · 点击查看';
    if (_hostMacroScope == 'all') {
      return _hostMacroExcludedPackages.isEmpty
          ? '全部真实应用 · 自动保护系统与支付'
          : '全部真实应用 · 已排除 ${_hostMacroExcludedPackages.length} 个';
    }
    return _hostMacroPackages.isEmpty
        ? '已启用，点击选择适用应用（如红果短剧）'
        : '仅 ${_hostMacroPackages.length} 个已选应用 · 规则同步';
  }

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _init();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _a11yNotifier.dispose();
    _portCtrl.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refreshA11yStatus();
    }
  }

  _A11yStatus _parseA11yStatus(Map<String, dynamic> st) {
    return _A11yStatus(
      on: st['on'] == true,
      connected: st['connected'] != false,
      canPerformGestures: st['canPerformGestures'] != false,
    );
  }

  Future<void> _refreshA11yStatus() async {
    final st = await NativeBridge.a11yStatus();
    if (!mounted) return;
    final next = _parseA11yStatus(st);
    if (_a11yNotifier.value != next) {
      setState(() => _a11yNotifier.value = next);
    }
  }

  Future<void> _init() async {
    final results = await Future.wait([
      NativeBridge.getAutoMacroConfig(),
      NativeBridge.sandboxServerStatus(),
      NativeBridge.a11yStatus(),
    ]);
    if (!mounted) return;
    setState(() {
      _applyMacroConfig(results[0]);
      _applyStatus(results[1]);
      _a11yNotifier.value = _parseA11yStatus(results[2]);
    });
  }

  List<String> _cleanPkgList(Object? raw) {
    if (raw is! List) return const [];
    final out = <String>[];
    final seen = <String>{};
    for (final item in raw) {
      final s = item?.toString().trim() ?? '';
      if (s.isNotEmpty && seen.add(s)) out.add(s);
    }
    return List.unmodifiable(out);
  }

  void _applyMacroConfig(Map<String, dynamic> cfg) {
    _autoSkipSplash = cfg['autoSkipSplash'] != false;
    _autoLogin = cfg['autoLogin'] != false;
    _autoClickCustom = cfg['autoClickCustom'] == true;
    _customClickText = cfg['customClickText']?.toString().trim() ?? '';
    _autoDismissUpdate = cfg['autoDismissUpdate'] != false;
    _autoDismissTeenMode = cfg['autoDismissTeenMode'] != false;
    _autoDismissReview = cfg['autoDismissReview'] == true;
    _autoAgreeLogin = cfg['autoAgreeLogin'] != false;
    _autoSwitchPasswordLogin = cfg['autoSwitchPasswordLogin'] != false;
    _autoFillTotp = cfg['autoFillTotp'] != false;
    _customClickOncePerDay = cfg['customClickOncePerDay'] == true;
    _autoSkipHongguoAds = cfg['autoSkipHongguoAds'] != false;
    _hostMacroEnabled = cfg['hostMacroEnabled'] == true;
    _hostMacroScope = cfg['hostMacroScope']?.toString() == 'all' ? 'all' : 'selected';
    _hostMacroAutoLogin = cfg['hostMacroAutoLogin'] == true;
    if (cfg.containsKey('hostMacroPackages')) {
      _hostMacroPackages = _cleanPkgList(cfg['hostMacroPackages']);
    }
    if (cfg.containsKey('hostMacroExcludedPackages')) {
      _hostMacroExcludedPackages = _cleanPkgList(cfg['hostMacroExcludedPackages']);
    }

    if (cfg.containsKey('excludedCloneUids')) {
      _excludedCloneUids = _cleanPkgList(cfg['excludedCloneUids']);
    }

    final rawStats = cfg['stats'];
    if (rawStats is Map) {
      _applyStats(Map<String, dynamic>.from(rawStats));
    }
  }

  void _applyStats(Map<String, dynamic> st) {
    _splashSkipped = (st['splashSkipped'] as num?)?.toInt() ?? 0;
    _popupsDismissed = (st['popupsDismissed'] as num?)?.toInt() ?? 0;
    _autoLogins = (st['autoLogins'] as num?)?.toInt() ?? 0;
    _totpFilled = (st['totpFilled'] as num?)?.toInt() ?? 0;
    _customClicked = (st['customClicked'] as num?)?.toInt() ?? 0;
    _hongguoAdsSkipped = (st['hongguoAdsSkipped'] as num?)?.toInt() ?? 0;
  }

  Future<bool> _saveMacroConfig({
    bool? autoSkipSplash,
    bool? autoLogin,
    bool? autoClickCustom,
    String? customClickText,
    bool? autoDismissUpdate,
    bool? autoDismissTeenMode,
    bool? autoDismissReview,
    bool? autoAgreeLogin,
    bool? autoSwitchPasswordLogin,
    bool? autoFillTotp,
    bool? customClickOncePerDay,
    bool? autoSkipHongguoAds,
    List<String>? excludedCloneUids,
    bool? hostMacroEnabled,
    String? hostMacroScope,
    bool? hostMacroAutoLogin,
    List<String>? hostMacroPackages,
    List<String>? hostMacroExcludedPackages,
    String? toast,
  }) async {
    final nextSkip = autoSkipSplash ?? _autoSkipSplash;
    final nextLogin = autoLogin ?? _autoLogin;
    final nextCustom = autoClickCustom ?? _autoClickCustom;
    final nextText = (customClickText ?? _customClickText).trim();
    final nextDismissUpdate = autoDismissUpdate ?? _autoDismissUpdate;
    final nextDismissTeen = autoDismissTeenMode ?? _autoDismissTeenMode;
    final nextDismissReview = autoDismissReview ?? _autoDismissReview;
    final nextAgreeLogin = autoAgreeLogin ?? _autoAgreeLogin;
    final nextSwitchPwd = autoSwitchPasswordLogin ?? _autoSwitchPasswordLogin;
    final nextFillTotp = autoFillTotp ?? _autoFillTotp;
    final nextOncePerDay = customClickOncePerDay ?? _customClickOncePerDay;
    final nextSkipHongguo = autoSkipHongguoAds ?? _autoSkipHongguoAds;
    final nextExcluded = excludedCloneUids ?? _excludedCloneUids;
    final nextHostEnabled = hostMacroEnabled ?? _hostMacroEnabled;
    final nextHostScope = hostMacroScope ?? _hostMacroScope;
    final nextHostAutoLogin = hostMacroAutoLogin ?? _hostMacroAutoLogin;
    final nextHostPackages = hostMacroPackages ?? _hostMacroPackages;
    final nextHostExcluded = hostMacroExcludedPackages ?? _hostMacroExcludedPackages;

    setState(() => _busy = true);
    final res = await NativeBridge.setAutoMacroConfig(
      autoSkipSplash: nextSkip,
      autoLogin: nextLogin,
      autoClickCustom: nextCustom,
      customClickText: nextText,
      autoDismissUpdate: nextDismissUpdate,
      autoDismissTeenMode: nextDismissTeen,
      autoDismissReview: nextDismissReview,
      autoAgreeLogin: nextAgreeLogin,
      autoSwitchPasswordLogin: nextSwitchPwd,
      autoFillTotp: nextFillTotp,
      customClickOncePerDay: nextOncePerDay,
      autoSkipHongguoAds: nextSkipHongguo,
      excludedCloneUids: nextExcluded,
      hostMacroEnabled: nextHostEnabled,
      hostMacroScope: nextHostScope,
      hostMacroAutoLogin: nextHostAutoLogin,
      hostMacroPackages: nextHostPackages,
      hostMacroExcludedPackages: nextHostExcluded,
    );
    if (!mounted) return false;
    final ok = res['r'] == 'ok';
    setState(() {
      _busy = false;
      if (ok) _applyMacroConfig(res);
    });
    if (!ok) {
      showGlassSnack(context, res['detail']?.toString() ?? '保存失败');
    } else if (toast != null) {
      showGlassSnack(context, toast);
    }
    return ok;
  }

  String _mergePresetTerms(String rawText, _CustomPreset preset) {
    final merged = <String>[];
    final seen = <String>{};
    final existing = rawText
        .split(RegExp(r'[,，、;；\s]+'))
        .map((e) => e.trim())
        .where((e) => e.isNotEmpty);
    for (final t in existing) {
      if (seen.add(t)) merged.add(t);
    }
    for (final t in preset.terms) {
      if (seen.add(t)) merged.add(t);
    }
    return merged.take(12).join('、');
  }

  Future<void> _resetStats() async {
    setState(() => _busy = true);
    final res = await NativeBridge.resetAutoMacroStats();
    if (!mounted) return;
    final ok = res['r'] == 'ok';
    setState(() {
      _busy = false;
      if (ok) {
        final rawStats = res['stats'];
        if (rawStats is Map) {
          _applyStats(Map<String, dynamic>.from(rawStats));
        } else {
          _applyStats(const {});
        }
      }
    });
    if (ok) {
      showGlassSnack(context, '已清零自动宏累计统计');
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '清零失败');
    }
  }

  Future<void> _openExclusionSheet() async {
    CloneStore? store;
    try {
      store = Provider.of<CloneStore?>(context, listen: false);
    } catch (_) {
      store = null;
    }
    final clones = store?.clones ?? const <CloneApp>[];
    final selected = Set<String>.from(_excludedCloneUids);
    var sheetBusy = false;

    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (sheetCtx) {
        return StatefulBuilder(
          builder: (ctx, setSheetState) {
            final s = Theme.of(ctx).colorScheme;
            final tt = Theme.of(ctx).textTheme;
            Future<void> persist(Set<String> next) async {
              if (_busy || sheetBusy) return;
              final prev = Set<String>.from(selected);
              setSheetState(() {
                sheetBusy = true;
                selected
                  ..clear()
                  ..addAll(next);
              });
              final ok = await _saveMacroConfig(
                excludedCloneUids: next.toList(growable: false),
              );
              if (!ctx.mounted) return;
              setSheetState(() {
                sheetBusy = false;
                if (!ok) {
                  selected
                    ..clear()
                    ..addAll(prev);
                }
              });
            }

            return GlassSheet(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const _SheetDragHandle(),
                  Row(
                    children: [
                      Expanded(
                        child: Text(
                          '分身排除名单',
                          style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800),
                        ),
                      ),
                      if (selected.isNotEmpty)
                        TextButton(
                          onPressed: (_busy || sheetBusy) ? null : () => persist(<String>{}),
                          child: const Text('清空'),
                        ),
                      IconButton(
                        tooltip: '关闭',
                        onPressed: () => Navigator.of(ctx).pop(),
                        icon: const Icon(Icons.close_rounded),
                      ),
                    ],
                  ),
                  Text(
                    '勾选的分身启动时不会触发任何自动跳过、弹窗清理或自动登录（建议为银行、支付类应用开启）。',
                    style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                  ),
                  const SizedBox(height: 12),
                  if (clones.isEmpty)
                    Padding(
                      padding: const EdgeInsets.symmetric(vertical: 16),
                      child: Center(
                        child: Text(
                          '当前还没有已添加的分身',
                          style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant),
                        ),
                      ),
                    )
                  else
                    for (final c in clones)
                      CheckboxListTile(
                        value: selected.contains(c.uid),
                        contentPadding: EdgeInsets.zero,
                        controlAffinity: ListTileControlAffinity.trailing,
                        title: Text(c.customName, maxLines: 1, overflow: TextOverflow.ellipsis),
                        subtitle: Text(
                          c.userId > 0 ? '${c.packageName} · 实例 ${c.userId + 1}' : c.packageName,
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                        ),
                        onChanged: (_busy || sheetBusy)
                            ? null
                            : (checked) {
                                final next = Set<String>.from(selected);
                                if (checked == true) {
                                  next.add(c.uid);
                                } else {
                                  next.remove(c.uid);
                                }
                                persist(next);
                              },
                      ),
                ],
              ),
            );
          },
        );
      },
    );
  }

  void _applyStatus(Map<String, dynamic> st) {
    _running = st['running'] == true;
    _port = (st['port'] as num?)?.toInt() ?? _port;
    _token = st['token']?.toString() ?? _token;
    _url = st['url']?.toString() ?? 'http://127.0.0.1:$_port/mcp';
    _toolCount = (st['toolCount'] as num?)?.toInt() ?? 15;
    _portCtrl.text = '$_port';
    final rawLogs = st['logs'];
    final next = <Map<String, dynamic>>[];
    if (rawLogs is List) {
      for (final e in rawLogs) {
        if (e is Map) next.add(Map<String, dynamic>.from(e));
      }
    }
    _logs = next;
  }

  Future<void> _toggleServer(bool enable) async {
    setState(() => _busy = true);
    if (enable) {
      final parsedPort = int.tryParse(_portCtrl.text.trim()) ?? 18765;
      final res = await NativeBridge.sandboxServerStart(port: parsedPort);
      if (!mounted) return;
      setState(() {
        _busy = false;
        if (res['r'] == 'ok') _applyStatus(res);
      });
      if (res['r'] == 'ok') {
        showGlassSnack(context, '已开启本机沙盒 MCP 服务（$_url）');
      } else {
        showGlassSnack(context, res['detail']?.toString() ?? '启动失败');
      }
    } else {
      final res = await NativeBridge.sandboxServerStop();
      final status = await NativeBridge.sandboxServerStatus();
      if (!mounted) return;
      setState(() {
        _busy = false;
        _applyStatus(status);
        if (res['running'] == false) _running = false;
      });
      showGlassSnack(context, '已关闭沙盒 MCP 服务');
    }
  }

  Future<void> _rotateToken() async {
    setState(() => _busy = true);
    final res = await NativeBridge.sandboxServerRotateToken();
    if (!mounted) return;
    final ok = res['r'] == 'ok';
    setState(() {
      _busy = false;
      if (ok) {
        _applyStatus(res);
        _showToken = true;
      }
    });
    if (ok) {
      showGlassSnack(context, '已轮换 Bearer 访问令牌');
    } else {
      showGlassSnack(context, '轮换令牌失败：${res['detail'] ?? res['r'] ?? 'unknown'}');
      await _init();
    }
  }

  void _copyMcpConfigJson() {
    final json = const JsonEncoder.withIndent('  ').convert({
      'mcpServers': {
        'alter-ego-sandbox': {
          'url': _url,
          'headers': {'Authorization': 'Bearer $_token'},
        },
      },
    });
    Clipboard.setData(ClipboardData(text: json));
    showGlassSnack(context, '已复制 MCP 配置 JSON（先在电脑执行 adb forward）');
  }

  Future<void> _openHostMacroSheet() async {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (_) => _HostMacroSheet(
        a11yNotifier: _a11yNotifier,
        initialEnabled: _hostMacroEnabled,
        initialScope: _hostMacroScope,
        initialAllowAutoLogin: _hostMacroAutoLogin,
        initialSelectedPackages: _hostMacroPackages,
        initialExcludedPackages: _hostMacroExcludedPackages,
        onRefreshA11y: _refreshA11yStatus,
        onSave: ({
          bool? hostMacroEnabled,
          String? hostMacroScope,
          bool? hostMacroAutoLogin,
          List<String>? hostMacroPackages,
          List<String>? hostMacroExcludedPackages,
          String? toast,
        }) =>
            _saveMacroConfig(
          hostMacroEnabled: hostMacroEnabled,
          hostMacroScope: hostMacroScope,
          hostMacroAutoLogin: hostMacroAutoLogin,
          hostMacroPackages: hostMacroPackages,
          hostMacroExcludedPackages: hostMacroExcludedPackages,
          toast: toast,
        ),
      ),
    );
  }

  Future<void> _openCustomClickSheet() async {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (_) => _CustomClickSheet(
        initialText: _customClickText,
        initialOncePerDay: _customClickOncePerDay,
        initialAutoEnabled: _autoClickCustom,
        mergePreset: _mergePresetTerms,
        onSave: ({
          bool? autoClickCustom,
          String? customClickText,
          bool? customClickOncePerDay,
          String? toast,
        }) =>
            _saveMacroConfig(
          autoClickCustom: autoClickCustom,
          customClickText: customClickText,
          customClickOncePerDay: customClickOncePerDay,
          toast: toast,
        ),
      ),
    );
  }

  Widget _compactSwitch({
    Key? key,
    required bool value,
    required ValueChanged<bool>? onChanged,
  }) {
    return SizedBox(
      height: 30,
      child: Align(
        alignment: Alignment.centerRight,
        widthFactor: 0.84,
        child: Transform.scale(
          scale: 0.82,
          alignment: Alignment.centerRight,
          child: Switch(
            key: key,
            value: value,
            materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
            onChanged: onChanged,
          ),
        ),
      ),
    );
  }

  Widget _sectionDivider(ColorScheme s, {double indent = 40}) {
    return Divider(
      height: 1,
      thickness: 0.6,
      indent: indent,
      color: s.outlineVariant.withValues(alpha: 0.28),
    );
  }

  Widget _statPill(ColorScheme s, TextTheme tt, String label, int value) {
    final active = value > 0;
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 3),
      decoration: BoxDecoration(
        color: s.surface.withValues(alpha: 0.72),
        borderRadius: BorderRadius.circular(999),
        border: Border.all(
          color: (active ? s.primary : s.outlineVariant).withValues(alpha: active ? 0.22 : 0.20),
        ),
      ),
      child: Text.rich(
        TextSpan(
          children: [
            TextSpan(
              text: '$label ',
              style: tt.labelSmall?.copyWith(
                color: s.onSurfaceVariant,
                fontWeight: FontWeight.w500,
              ),
            ),
            TextSpan(
              text: '$value',
              style: tt.labelSmall?.copyWith(
                color: active ? s.primary : s.onSurfaceVariant,
                fontWeight: FontWeight.w700,
                fontFeatures: const [FontFeature.tabularFigures()],
              ),
            ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final maskedToken = _token.isEmpty
        ? '尚未生成'
        : (_showToken ? _token : '${_token.substring(0, _token.length.clamp(0, 6))}••••••');

    return Scaffold(
      body: BlobBackground(
        child: SafeArea(
          bottom: false,
          child: Column(
            children: [
              AppBar(
                primary: false,
                backgroundColor: Colors.transparent,
                surfaceTintColor: Colors.transparent,
                title: const Text('自动化与沙盒接口'),
                actions: [
                  IconButton(
                    tooltip: '刷新状态',
                    onPressed: _busy ? null : _init,
                    icon: const Icon(Icons.refresh_rounded),
                  ),
                ],
              ),
              Expanded(
                child: SingleChildScrollView(
                  padding: const EdgeInsets.fromLTRB(16, 4, 16, 28),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                    Glass(
                      padding: const EdgeInsets.fromLTRB(14, 12, 14, 8),
                      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                        Row(
                          crossAxisAlignment: CrossAxisAlignment.center,
                          children: [
                            Expanded(
                              child: Wrap(
                                spacing: 6,
                                runSpacing: 4,
                                crossAxisAlignment: WrapCrossAlignment.center,
                                children: [
                                  Text(
                                    '分身自动宏',
                                    style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800),
                                  ),
                                  Container(
                                    padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
                                    decoration: BoxDecoration(
                                      color: s.primaryContainer.withValues(alpha: 0.6),
                                      borderRadius: BorderRadius.circular(999),
                                    ),
                                    child: Text(
                                      '$_enabledMacroCount/${_allMacroStates.length} 已开',
                                      style: tt.labelSmall?.copyWith(
                                        color: s.onPrimaryContainer,
                                        fontWeight: FontWeight.w700,
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                            ),
                            const SizedBox(width: 8),
                            Material(
                              color: (_excludedCloneUids.isEmpty
                                      ? s.surfaceContainerHighest
                                      : s.errorContainer)
                                  .withValues(alpha: 0.55),
                              shape: StadiumBorder(
                                side: BorderSide(
                                  color: (_excludedCloneUids.isEmpty ? s.outlineVariant : s.error)
                                      .withValues(alpha: 0.28),
                                ),
                              ),
                              clipBehavior: Clip.antiAlias,
                              child: InkWell(
                                onTap: _busy ? null : _openExclusionSheet,
                                child: Padding(
                                  padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 5),
                                  child: Row(
                                    mainAxisSize: MainAxisSize.min,
                                    children: [
                                      Icon(
                                        Icons.block_rounded,
                                        size: 14,
                                        color: _excludedCloneUids.isEmpty
                                            ? s.onSurfaceVariant
                                            : s.onErrorContainer,
                                      ),
                                      const SizedBox(width: 4),
                                      Text(
                                        _excludedCloneUids.isEmpty
                                            ? '排除名单'
                                            : '排除 ${_excludedCloneUids.length}',
                                        style: tt.labelSmall?.copyWith(
                                          fontWeight: FontWeight.w600,
                                          color: _excludedCloneUids.isEmpty
                                              ? s.onSurfaceVariant
                                              : s.onErrorContainer,
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            ),
                          ],
                        ),
                        const SizedBox(height: 8),
                        Material(
                          color: s.primaryContainer.withValues(alpha: 0.30),
                          shape: RoundedRectangleBorder(
                            borderRadius: BorderRadius.circular(12),
                            side: BorderSide(color: s.primary.withValues(alpha: 0.14)),
                          ),
                          clipBehavior: Clip.antiAlias,
                          child: InkWell(
                            onTap: () => setState(() => _statsExpanded = !_statsExpanded),
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Padding(
                                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
                                  child: Row(
                                    children: [
                                      Icon(Icons.auto_awesome_rounded, size: 15, color: s.primary),
                                      const SizedBox(width: 6),
                                      Expanded(
                                        child: Text(
                                          _totalHits > 0
                                              ? '累计已处理 $_totalHits 次'
                                              : (_hostMacroEnabled
                                                  ? '分身+真实环境 · 累计 0 次'
                                                  : '免无障碍运行 · 累计 0 次'),
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                          style: tt.labelMedium?.copyWith(fontWeight: FontWeight.w700),
                                        ),
                                      ),
                                      if (_totalHits > 0)
                                        TextButton(
                                          style: TextButton.styleFrom(
                                            visualDensity: VisualDensity.compact,
                                            padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                                            minimumSize: Size.zero,
                                            tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                                          ),
                                          onPressed: _busy ? null : _resetStats,
                                          child: const Text('清零'),
                                        ),
                                      const SizedBox(width: 2),
                                      _AnimatedChevron(
                                        expanded: _statsExpanded,
                                        color: s.onSurfaceVariant,
                                      ),
                                    ],
                                  ),
                                ),
                                _CollapsibleBody(
                                  expanded: _statsExpanded,
                                  child: Padding(
                                    padding: const EdgeInsets.fromLTRB(10, 0, 10, 8),
                                    child: Wrap(
                                      spacing: 6,
                                      runSpacing: 5,
                                      children: [
                                        _statPill(s, tt, '跳过开屏', _splashSkipped),
                                        _statPill(s, tt, '关闭弹窗', _popupsDismissed),
                                        _statPill(s, tt, '自动登录', _autoLogins),
                                        _statPill(s, tt, '2FA 填入', _totpFilled),
                                        _statPill(s, tt, '红果跳广告', _hongguoAdsSkipped),
                                        _statPill(s, tt, '自定义点击', _customClicked),
                                      ],
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ),
                        ),
                        const SizedBox(height: 6),
                        _CompactMacroRow(
                          icon: Icons.skip_next_rounded,
                          title: '自动跳过开屏',
                          summary: '启动时自动点击开屏「跳过」',
                          active: _autoSkipSplash,
                          onTap: _busy
                              ? null
                              : () {
                                  final next = !_autoSkipSplash;
                                  _saveMacroConfig(
                                    autoSkipSplash: next,
                                    toast: next ? '已开启自动跳过开屏' : '已关闭自动跳过开屏',
                                  );
                                },
                          trailing: _compactSwitch(
                            key: const ValueKey('macro_switch_splash'),
                            value: _autoSkipSplash,
                            onChanged: _busy
                                ? null
                                : (v) => _saveMacroConfig(
                                      autoSkipSplash: v,
                                      toast: v ? '已开启自动跳过开屏' : '已关闭自动跳过开屏',
                                    ),
                          ),
                        ),
                        _sectionDivider(s),
                        _CompactMacroRow(
                          icon: Icons.login_rounded,
                          title: '自动填入并登录',
                          summary: _loginSummary,
                          active: _autoLogin,
                          onTap: _autoLogin
                              ? () => setState(() => _loginExpanded = !_loginExpanded)
                              : null,
                          trailing: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              if (_autoLogin)
                                SizedBox(
                                  width: 26,
                                  height: 26,
                                  child: Center(
                                    child: _AnimatedChevron(
                                      expanded: _loginExpanded,
                                      color: s.onSurfaceVariant,
                                    ),
                                  ),
                                ),
                              _compactSwitch(
                                key: const ValueKey('macro_switch_login'),
                                value: _autoLogin,
                                onChanged: _busy
                                    ? null
                                    : (v) {
                                        if (!v) {
                                          setState(() => _loginExpanded = false);
                                        }
                                        _saveMacroConfig(
                                          autoLogin: v,
                                          toast: v ? '已开启自动填入并登录' : '已关闭自动填入并登录',
                                        );
                                      },
                              ),
                            ],
                          ),
                        ),
                        _CollapsibleBody(
                          expanded: _autoLogin && _loginExpanded,
                          child: _MacroSubGroup(
                            padding: const EdgeInsets.fromLTRB(10, 8, 10, 8),
                            children: [
                              Align(
                                alignment: Alignment.centerLeft,
                                child: Wrap(
                                  spacing: 6,
                                  runSpacing: 6,
                                  children: [
                                    FilterChip(
                                      label: const Text('自动切密码登录'),
                                      selected: _autoSwitchPasswordLogin,
                                      shape: const StadiumBorder(),
                                      materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                                      labelPadding: const EdgeInsets.symmetric(horizontal: 4),
                                      visualDensity: VisualDensity.compact,
                                      onSelected: _busy
                                          ? null
                                          : (v) => _saveMacroConfig(
                                                autoSwitchPasswordLogin: v,
                                                toast: v ? '已开启自动切密码登录' : '已关闭自动切密码登录',
                                              ),
                                    ),
                                    FilterChip(
                                      label: const Text('自动勾选协议'),
                                      selected: _autoAgreeLogin,
                                      shape: const StadiumBorder(),
                                      materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                                      labelPadding: const EdgeInsets.symmetric(horizontal: 4),
                                      visualDensity: VisualDensity.compact,
                                      onSelected: _busy
                                          ? null
                                          : (v) => _saveMacroConfig(
                                                autoAgreeLogin: v,
                                                toast: v ? '已开启自动勾选协议' : '已关闭自动勾选协议',
                                              ),
                                    ),
                                    FilterChip(
                                      label: const Text('自动填 2FA 码'),
                                      selected: _autoFillTotp,
                                      shape: const StadiumBorder(),
                                      materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                                      labelPadding: const EdgeInsets.symmetric(horizontal: 4),
                                      visualDensity: VisualDensity.compact,
                                      onSelected: _busy
                                          ? null
                                          : (v) => _saveMacroConfig(
                                                autoFillTotp: v,
                                                toast: v ? '已开启自动填 2FA 码' : '已关闭自动填 2FA 码',
                                              ),
                                    ),
                                  ],
                                ),
                              ),
                            ],
                          ),
                        ),
                        _sectionDivider(s),
                        _CompactMacroRow(
                          icon: Icons.cleaning_services_rounded,
                          title: '烦人弹窗清理',
                          summary: _popupSummary,
                          active: _popupEnabledCount > 0,
                          onTap: () => setState(() => _popupsExpanded = !_popupsExpanded),
                          trailing: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Container(
                                padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                                decoration: BoxDecoration(
                                  color: (_popupEnabledCount > 0
                                          ? s.primaryContainer
                                          : s.surfaceContainerHighest)
                                      .withValues(alpha: 0.65),
                                  borderRadius: BorderRadius.circular(999),
                                ),
                                child: Text(
                                  '$_popupEnabledCount/${_popupMacroStates.length}',
                                  style: tt.labelSmall?.copyWith(
                                    fontWeight: FontWeight.w700,
                                    color: _popupEnabledCount > 0
                                        ? s.onPrimaryContainer
                                        : s.onSurfaceVariant,
                                  ),
                                ),
                              ),
                              const SizedBox(width: 2),
                              _AnimatedChevron(
                                expanded: _popupsExpanded,
                                color: s.onSurfaceVariant,
                              ),
                            ],
                          ),
                        ),
                        _CollapsibleBody(
                          expanded: _popupsExpanded,
                          child: _MacroSubGroup(
                            children: [
                              _CompactMacroRow(
                                icon: Icons.system_update_alt_rounded,
                                title: '自动跳过更新提醒',
                                summary: '点击「暂不更新 / 以后再说」',
                                active: _autoDismissUpdate,
                                dense: true,
                                onTap: _busy
                                    ? null
                                    : () {
                                        final next = !_autoDismissUpdate;
                                        _saveMacroConfig(
                                          autoDismissUpdate: next,
                                          toast: next ? '已开启自动跳过更新提醒' : '已关闭自动跳过更新提醒',
                                        );
                                      },
                                trailing: _compactSwitch(
                                  key: const ValueKey('macro_switch_update'),
                                  value: _autoDismissUpdate,
                                  onChanged: _busy
                                      ? null
                                      : (v) => _saveMacroConfig(
                                            autoDismissUpdate: v,
                                            toast: v ? '已开启自动跳过更新提醒' : '已关闭自动跳过更新提醒',
                                          ),
                                ),
                              ),
                              _sectionDivider(s, indent: 36),
                              _CompactMacroRow(
                                icon: Icons.child_care_rounded,
                                title: '自动关闭青少年模式',
                                summary: '点击「我知道了 / 暂不开启」',
                                active: _autoDismissTeenMode,
                                dense: true,
                                onTap: _busy
                                    ? null
                                    : () {
                                        final next = !_autoDismissTeenMode;
                                        _saveMacroConfig(
                                          autoDismissTeenMode: next,
                                          toast: next ? '已开启自动关闭青少年模式' : '已关闭自动关闭青少年模式',
                                        );
                                      },
                                trailing: _compactSwitch(
                                  key: const ValueKey('macro_switch_teen'),
                                  value: _autoDismissTeenMode,
                                  onChanged: _busy
                                      ? null
                                      : (v) => _saveMacroConfig(
                                            autoDismissTeenMode: v,
                                            toast: v ? '已开启自动关闭青少年模式' : '已关闭自动关闭青少年模式',
                                          ),
                                ),
                              ),
                              _sectionDivider(s, indent: 36),
                              _CompactMacroRow(
                                icon: Icons.notifications_off_rounded,
                                title: '自动拒绝好评与通知',
                                summary: '拒绝求好评或开启通知弹窗',
                                active: _autoDismissReview,
                                dense: true,
                                onTap: _busy
                                    ? null
                                    : () {
                                        final next = !_autoDismissReview;
                                        _saveMacroConfig(
                                          autoDismissReview: next,
                                          toast: next ? '已开启自动拒绝好评与通知' : '已关闭自动拒绝好评与通知',
                                        );
                                      },
                                trailing: _compactSwitch(
                                  key: const ValueKey('macro_switch_review'),
                                  value: _autoDismissReview,
                                  onChanged: _busy
                                      ? null
                                      : (v) => _saveMacroConfig(
                                            autoDismissReview: v,
                                            toast: v ? '已开启自动拒绝好评与通知' : '已关闭自动拒绝好评与通知',
                                          ),
                                ),
                              ),
                            ],
                          ),
                        ),
                        _sectionDivider(s),
                        _CompactMacroRow(
                          icon: Icons.touch_app_rounded,
                          title: '自动点击指定文字',
                          summary: _customClickSummary,
                          summaryColor: (_autoClickCustom && _customClickText.isEmpty) ? s.primary : null,
                          active: _autoClickCustom,
                          onTap: _busy ? null : _openCustomClickSheet,
                          trailing: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              IconButton(
                                tooltip: '配置指定文字',
                                visualDensity: VisualDensity.compact,
                                padding: EdgeInsets.zero,
                                constraints: const BoxConstraints.tightFor(width: 28, height: 28),
                                iconSize: 18,
                                color: (_autoClickCustom && _customClickText.isEmpty)
                                    ? s.primary
                                    : s.onSurfaceVariant,
                                onPressed: _busy ? null : _openCustomClickSheet,
                                icon: const Icon(Icons.tune_rounded),
                              ),
                              const SizedBox(width: 2),
                              _compactSwitch(
                                key: const ValueKey('macro_switch_custom'),
                                value: _autoClickCustom,
                                onChanged: _busy
                                    ? null
                                    : (v) => _saveMacroConfig(
                                          autoClickCustom: v,
                                          toast: v
                                              ? (_customClickText.isEmpty
                                                  ? '已开启，点右侧配置按钮填写文字'
                                                  : '已开启自动点击指定文字')
                                              : '已关闭自动点击指定文字',
                                        ),
                              ),
                            ],
                          ),
                        ),
                        _sectionDivider(s),
                        _CompactMacroRow(
                          icon: Icons.movie_filter_rounded,
                          title: '红果短剧自动跳广告',
                          summary: '红果短剧/漫剧前台守护 · 自动跳过/关闭/上滑广告',
                          active: _autoSkipHongguoAds,
                          onTap: _busy
                              ? null
                              : () {
                                  final next = !_autoSkipHongguoAds;
                                  _saveMacroConfig(
                                    autoSkipHongguoAds: next,
                                    toast: next ? '已开启红果短剧自动跳广告' : '已关闭红果短剧自动跳广告',
                                  );
                                },
                          trailing: _compactSwitch(
                            key: const ValueKey('macro_switch_hongguo'),
                            value: _autoSkipHongguoAds,
                            onChanged: _busy
                                ? null
                                : (v) => _saveMacroConfig(
                                      autoSkipHongguoAds: v,
                                      toast: v ? '已开启红果短剧自动跳广告' : '已关闭红果短剧自动跳广告',
                                    ),
                          ),
                        ),
                        _sectionDivider(s),
                        _CompactMacroRow(
                          icon: Icons.smartphone_rounded,
                          title: '真实手机环境（无障碍）',
                          summary: _hostMacroSummary,
                          summaryColor: (_hostMacroEnabled &&
                                  (!_a11yNotifier.value.on || _a11yNotifier.value.needsReconnect))
                              ? s.error
                              : ((_hostMacroEnabled &&
                                      _hostMacroScope == 'selected' &&
                                      _hostMacroPackages.isEmpty)
                                  ? s.primary
                                  : null),
                          active: _hostMacroEnabled,
                          onTap: _busy ? null : _openHostMacroSheet,
                          trailing: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              IconButton(
                                tooltip: '配置真实手机环境',
                                visualDensity: VisualDensity.compact,
                                padding: EdgeInsets.zero,
                                constraints: const BoxConstraints.tightFor(width: 28, height: 28),
                                iconSize: 18,
                                color: (_hostMacroEnabled &&
                                        (!_a11yNotifier.value.on || _a11yNotifier.value.needsReconnect))
                                    ? s.error
                                    : ((_hostMacroEnabled &&
                                            _hostMacroScope == 'selected' &&
                                            _hostMacroPackages.isEmpty)
                                        ? s.primary
                                        : s.onSurfaceVariant),
                                onPressed: _busy ? null : _openHostMacroSheet,
                                icon: const Icon(Icons.tune_rounded),
                              ),
                              const SizedBox(width: 2),
                              _compactSwitch(
                                key: const ValueKey('macro_switch_host_env'),
                                value: _hostMacroEnabled,
                                onChanged: _busy
                                    ? null
                                    : (v) async {
                                        final ok = await _saveMacroConfig(
                                          hostMacroEnabled: v,
                                          toast: v ? '已开启真实手机环境自动宏' : '已关闭真实手机环境自动宏',
                                        );
                                        if (!ok || !mounted || !v) return;
                                        if (!_a11yNotifier.value.on ||
                                            _a11yNotifier.value.needsReconnect ||
                                            (_hostMacroScope == 'selected' &&
                                                _hostMacroPackages.isEmpty)) {
                                          await _openHostMacroSheet();
                                        }
                                      },
                              ),
                            ],
                          ),
                        ),
                      ]),
                    ),
                    const SizedBox(height: 12),
                    Glass(
                      padding: const EdgeInsets.all(14),
                      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                        Row(children: [
                          Expanded(
                            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                              Row(
                                children: [
                                  AnimatedContainer(
                                    duration: const Duration(milliseconds: 200),
                                    width: 7,
                                    height: 7,
                                    decoration: BoxDecoration(
                                      shape: BoxShape.circle,
                                      color: _running
                                          ? s.primary
                                          : s.outlineVariant.withValues(alpha: 0.7),
                                    ),
                                  ),
                                  const SizedBox(width: 6),
                                  Expanded(
                                    child: Text(
                                      '本机沙盒 MCP 接口',
                                      style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800),
                                    ),
                                  ),
                                ],
                              ),
                              const SizedBox(height: 2),
                              Text(
                                '仅绑定 127.0.0.1（$_toolCount 个工具 · 默认关闭 · 进阶开发者使用）',
                                style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                              ),
                            ]),
                          ),
                          _compactSwitch(
                            value: _running,
                            onChanged: _busy ? null : _toggleServer,
                          ),
                        ]),
                        if (!_running)
                          Align(
                            alignment: Alignment.centerLeft,
                            child: TextButton.icon(
                              style: TextButton.styleFrom(
                                visualDensity: VisualDensity.compact,
                                padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                                minimumSize: Size.zero,
                                tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                              ),
                              onPressed: () => setState(() => _showMcpConfig = !_showMcpConfig),
                              icon: _AnimatedChevron(
                                expanded: _showMcpConfig,
                                color: s.primary,
                              ),
                              label: Text(_showMcpConfig ? '收起进阶配置' : '展开进阶配置'),
                            ),
                          ),
                        _CollapsibleBody(
                          expanded: _running || _showMcpConfig,
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              const SizedBox(height: 10),
                              TextField(
                                controller: _portCtrl,
                                enabled: !_running && !_busy,
                                keyboardType: TextInputType.number,
                                decoration: _roundedInputDecoration(
                                  s,
                                  labelText: '监听端口（1024–65535）',
                                ),
                              ),
                              const SizedBox(height: 10),
                              Text('端点：$_url', style: tt.bodySmall?.copyWith(fontFamily: 'monospace')),
                              const SizedBox(height: 4),
                              Text('Bearer 令牌：$maskedToken', style: tt.bodySmall?.copyWith(fontFamily: 'monospace')),
                              const SizedBox(height: 10),
                              Wrap(spacing: 8, runSpacing: 8, children: [
                                OutlinedButton.icon(
                                  onPressed: () => setState(() => _showToken = !_showToken),
                                  icon: Icon(_showToken ? Icons.visibility_off_rounded : Icons.visibility_rounded, size: 17),
                                  label: Text(_showToken ? '隐藏令牌' : '查看令牌'),
                                ),
                                FilledButton.tonalIcon(
                                  onPressed: _token.isEmpty
                                      ? null
                                      : () {
                                          Clipboard.setData(ClipboardData(text: _token));
                                          showGlassSnack(context, '已复制 Bearer 令牌');
                                        },
                                  icon: const Icon(Icons.copy_rounded, size: 17),
                                  label: const Text('复制令牌'),
                                ),
                                OutlinedButton.icon(
                                  onPressed: _busy ? null : _rotateToken,
                                  icon: const Icon(Icons.refresh_rounded, size: 17),
                                  label: const Text('轮换令牌'),
                                ),
                                OutlinedButton.icon(
                                  onPressed: () {
                                    Clipboard.setData(ClipboardData(text: 'adb forward tcp:$_port tcp:$_port'));
                                    showGlassSnack(context, '已复制 adb forward 命令');
                                  },
                                  icon: const Icon(Icons.terminal_rounded, size: 17),
                                  label: const Text('复制 ADB 转发命令'),
                                ),
                                FilledButton.tonalIcon(
                                  onPressed: _token.isEmpty ? null : _copyMcpConfigJson,
                                  icon: const Icon(Icons.data_object_rounded, size: 17),
                                  label: const Text('复制 MCP 配置 JSON'),
                                ),
                              ]),
                              if (_logs.isNotEmpty) ...[
                                const SizedBox(height: 12),
                                Text('最近调用审计', style: tt.labelLarge?.copyWith(fontWeight: FontWeight.w700)),
                                const SizedBox(height: 6),
                                for (final log in _logs.take(6))
                                  Padding(
                                    padding: const EdgeInsets.only(bottom: 4),
                                    child: Row(children: [
                                      Icon(
                                        log['ok'] == true ? Icons.check_circle_outline_rounded : Icons.error_outline_rounded,
                                        size: 14,
                                        color: log['ok'] == true ? s.primary : s.error,
                                      ),
                                      const SizedBox(width: 6),
                                      Expanded(
                                        child: Text(
                                          '${log['method']} · ${log['detail']}',
                                          maxLines: 1,
                                          overflow: TextOverflow.ellipsis,
                                          style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                                        ),
                                      ),
                                    ]),
                                  ),
                              ],
                            ],
                          ),
                        ),
                      ]),
                    ),
                  ],
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// 紧凑单行自动宏开关/分组入口，便于后续继续扩展更多自动宏而不显拥挤。
class _CompactMacroRow extends StatelessWidget {
  const _CompactMacroRow({
    required this.icon,
    required this.title,
    this.summary,
    this.summaryColor,
    this.trailing,
    this.onTap,
    this.active = true,
    this.dense = false,
  });

  final IconData icon;
  final String title;
  final String? summary;
  final Color? summaryColor;
  final Widget? trailing;
  final VoidCallback? onTap;
  final bool active;
  final bool dense;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final iconBoxSize = dense ? 24.0 : 28.0;
    final iconColor = active ? s.primary : s.onSurfaceVariant;

    return Material(
      type: MaterialType.transparency,
      child: InkWell(
        borderRadius: BorderRadius.circular(12),
        onTap: onTap,
        child: Padding(
          padding: dense
              ? const EdgeInsets.symmetric(horizontal: 4, vertical: 5)
              : const EdgeInsets.symmetric(horizontal: 2, vertical: 7),
          child: Row(
            children: [
              AnimatedContainer(
                duration: const Duration(milliseconds: 180),
                curve: Curves.easeOutCubic,
                width: iconBoxSize,
                height: iconBoxSize,
                alignment: Alignment.center,
                decoration: BoxDecoration(
                  color: iconColor.withValues(alpha: 0.12),
                  borderRadius: BorderRadius.circular(dense ? 8 : 9),
                ),
                child: Icon(icon, size: dense ? 14 : 16, color: iconColor),
              ),
              SizedBox(width: dense ? 8 : 10),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Text(
                      title,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: (dense ? tt.bodySmall : tt.bodyMedium)?.copyWith(
                        fontWeight: FontWeight.w600,
                        color: active ? s.onSurface : s.onSurface.withValues(alpha: 0.78),
                      ),
                    ),
                    if (summary != null)
                      Text(
                        summary!,
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: tt.labelSmall?.copyWith(
                          color: summaryColor ?? s.onSurfaceVariant,
                        ),
                      ),
                  ],
                ),
              ),
              if (trailing != null) ...[
                const SizedBox(width: 6),
                trailing!,
              ],
            ],
          ),
        ),
      ),
    );
  }
}

/// 自定义点击文字底部配置弹窗（由自身 State 管理草稿输入控制器，避免退场动画期提前释放）。
class _CustomClickSheet extends StatefulWidget {
  const _CustomClickSheet({
    required this.initialText,
    required this.initialOncePerDay,
    required this.initialAutoEnabled,
    required this.mergePreset,
    required this.onSave,
  });

  final String initialText;
  final bool initialOncePerDay;
  final bool initialAutoEnabled;
  final String Function(String currentText, _CustomPreset preset) mergePreset;
  final Future<bool> Function({
    bool? autoClickCustom,
    String? customClickText,
    bool? customClickOncePerDay,
    String? toast,
  }) onSave;

  @override
  State<_CustomClickSheet> createState() => _CustomClickSheetState();
}

class _CustomClickSheetState extends State<_CustomClickSheet> {
  late final TextEditingController _ctrl = TextEditingController(text: widget.initialText);
  late bool _oncePerDay = widget.initialOncePerDay;
  late bool _autoEnabled = widget.initialAutoEnabled;
  bool _sheetBusy = false;

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  Future<void> _runLocked(Future<void> Function() fn) async {
    if (_sheetBusy) return;
    setState(() => _sheetBusy = true);
    try {
      await fn();
    } finally {
      if (mounted) setState(() => _sheetBusy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final hasText = _ctrl.text.trim().isNotEmpty;
    final enableOnSave = !_autoEnabled && hasText;

    return GlassSheet(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          const _SheetDragHandle(),
          Row(
            children: [
              Expanded(
                child: Text(
                  '自动点击指定文字',
                  style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800),
                ),
              ),
              if (hasText)
                TextButton(
                  onPressed: _sheetBusy
                      ? null
                      : () => _runLocked(() async {
                            final ok = await widget.onSave(
                              customClickText: '',
                              toast: '已清空指定文字',
                            );
                            if (ok && mounted) _ctrl.clear();
                          }),
                  child: const Text('清空'),
                ),
              IconButton(
                tooltip: '关闭',
                onPressed: () => Navigator.of(context).pop(),
                icon: const Icon(Icons.close_rounded),
              ),
            ],
          ),
          Text(
            '启动分身后自动查找并点击匹配的按钮文字（支持逗号或顿号分隔，最多 12 项）。',
            style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
          ),
          const SizedBox(height: 10),
          Wrap(
            spacing: 6,
            runSpacing: 6,
            children: [
              for (final preset in _kCustomPresets)
                ActionChip(
                  label: Text(preset.label),
                  shape: const StadiumBorder(),
                  materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  visualDensity: VisualDensity.compact,
                  onPressed: _sheetBusy
                      ? null
                      : () => _runLocked(() async {
                            final nextText = widget.mergePreset(_ctrl.text, preset);
                            final ok = await widget.onSave(
                              customClickText: nextText,
                              toast: '已填入「${preset.label}」预设并保存',
                            );
                            if (ok && mounted) {
                              _ctrl.value = TextEditingValue(
                                text: nextText,
                                selection: TextSelection.collapsed(offset: nextText.length),
                              );
                            }
                          }),
                ),
            ],
          ),
          const SizedBox(height: 10),
          TextField(
            controller: _ctrl,
            enabled: !_sheetBusy,
            onChanged: (_) => setState(() {}),
            decoration: _roundedInputDecoration(
              s,
              labelText: '要自动点击的按钮文字',
              hintText: '例如：签到、我知道了（逗号分隔）',
            ),
          ),
          const SizedBox(height: 10),
          Wrap(
            alignment: WrapAlignment.spaceBetween,
            crossAxisAlignment: WrapCrossAlignment.center,
            spacing: 8,
            runSpacing: 8,
            children: [
              FilterChip(
                label: const Text('每个分身每日仅触发一次'),
                selected: _oncePerDay,
                shape: const StadiumBorder(),
                materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                visualDensity: VisualDensity.compact,
                onSelected: _sheetBusy
                    ? null
                    : (v) => _runLocked(() async {
                          final ok = await widget.onSave(
                            customClickOncePerDay: v,
                            toast: v ? '已开启每日仅触发一次' : '已关闭每日仅触发一次',
                          );
                          if (ok && mounted) _oncePerDay = v;
                        }),
              ),
              FilledButton.tonal(
                onPressed: _sheetBusy
                    ? null
                    : () => _runLocked(() async {
                          final ok = await widget.onSave(
                            autoClickCustom: enableOnSave ? true : null,
                            customClickText: _ctrl.text,
                            toast: enableOnSave ? '已保存并开启自动点击指定文字' : '已保存自动点击文字',
                          );
                          if (ok && mounted) {
                            if (enableOnSave) _autoEnabled = true;
                            if (context.mounted) Navigator.of(context).pop();
                          }
                        }),
                child: Text(enableOnSave ? '保存并开启' : '保存'),
              ),
            ],
          ),
        ],
      ),
    );
  }
}

/// 统一填充式圆角输入框装饰。
InputDecoration _roundedInputDecoration(
  ColorScheme s, {
  required String labelText,
  String? hintText,
}) {
  return InputDecoration(
    labelText: labelText,
    hintText: hintText,
    isDense: true,
    filled: true,
    fillColor: s.surfaceContainerHighest.withValues(alpha: 0.35),
    contentPadding: const EdgeInsets.symmetric(horizontal: 12, vertical: 11),
    border: OutlineInputBorder(
      borderRadius: BorderRadius.circular(14),
      borderSide: BorderSide(color: s.outlineVariant.withValues(alpha: 0.35)),
    ),
    enabledBorder: OutlineInputBorder(
      borderRadius: BorderRadius.circular(14),
      borderSide: BorderSide(color: s.outlineVariant.withValues(alpha: 0.35)),
    ),
    focusedBorder: OutlineInputBorder(
      borderRadius: BorderRadius.circular(14),
      borderSide: BorderSide(color: s.primary, width: 1.4),
    ),
  );
}

/// 底部弹窗顶部柔和拖拽指示条。
class _SheetDragHandle extends StatelessWidget {
  const _SheetDragHandle();

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Center(
      child: Container(
        width: 36,
        height: 4,
        margin: const EdgeInsets.only(bottom: 10),
        decoration: BoxDecoration(
          color: s.outlineVariant.withValues(alpha: 0.65),
          borderRadius: BorderRadius.circular(999),
        ),
      ),
    );
  }
}

/// 旋转展开指示箭头。
class _AnimatedChevron extends StatelessWidget {
  const _AnimatedChevron({required this.expanded, required this.color});

  final bool expanded;
  final Color color;

  @override
  Widget build(BuildContext context) {
    return AnimatedRotation(
      turns: expanded ? 0.5 : 0.0,
      duration: const Duration(milliseconds: 180),
      curve: Curves.easeOutCubic,
      child: Icon(Icons.expand_more_rounded, size: 18, color: color),
    );
  }
}

/// 折叠区平滑尺寸容器，收起时不挂载子组件。
class _CollapsibleBody extends StatelessWidget {
  const _CollapsibleBody({required this.expanded, required this.child});

  final bool expanded;
  final Widget child;

  @override
  Widget build(BuildContext context) {
    return ClipRect(
      child: AnimatedSize(
        duration: const Duration(milliseconds: 200),
        curve: Curves.easeOutCubic,
        alignment: Alignment.topCenter,
        child: expanded ? child : const SizedBox(width: double.infinity),
      ),
    );
  }
}

/// 展开后的嵌套子宏分组容器。
class _MacroSubGroup extends StatelessWidget {
  const _MacroSubGroup({
    required this.children,
    this.padding = const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
  });

  final List<Widget> children;
  final EdgeInsetsGeometry padding;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Container(
      margin: const EdgeInsets.only(top: 2, bottom: 8),
      padding: padding,
      decoration: BoxDecoration(
        color: s.surfaceContainerHighest.withValues(alpha: 0.35),
        borderRadius: BorderRadius.circular(12),
        border: Border.all(color: s.outlineVariant.withValues(alpha: 0.22)),
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: children,
      ),
    );
  }
}

/// 真实手机环境（无障碍）配置底部弹窗：集中收纳权限状态、生效范围、自动登录开关与应用清单。
class _HostMacroSheet extends StatefulWidget {
  const _HostMacroSheet({
    required this.a11yNotifier,
    required this.initialEnabled,
    required this.initialScope,
    required this.initialAllowAutoLogin,
    required this.initialSelectedPackages,
    required this.initialExcludedPackages,
    required this.onRefreshA11y,
    required this.onSave,
  });

  final ValueNotifier<_A11yStatus> a11yNotifier;
  final bool initialEnabled;
  final String initialScope;
  final bool initialAllowAutoLogin;
  final List<String> initialSelectedPackages;
  final List<String> initialExcludedPackages;
  final Future<void> Function() onRefreshA11y;
  final Future<bool> Function({
    bool? hostMacroEnabled,
    String? hostMacroScope,
    bool? hostMacroAutoLogin,
    List<String>? hostMacroPackages,
    List<String>? hostMacroExcludedPackages,
    String? toast,
  }) onSave;

  @override
  State<_HostMacroSheet> createState() => _HostMacroSheetState();
}

class _HostMacroSheetState extends State<_HostMacroSheet> {
  static const _hostAppPkg = 'com.parallelspace.parallel_space';
  static const _hongguoPkgs = <String>{'com.phoenix.read', 'com.kylin.read'};

  late bool _enabled = widget.initialEnabled;
  late String _scope = widget.initialScope;
  late bool _allowAutoLogin = widget.initialAllowAutoLogin;
  late List<String> _selectedPkgs = List<String>.from(widget.initialSelectedPackages);
  late List<String> _excludedPkgs = List<String>.from(widget.initialExcludedPackages);
  final TextEditingController _searchCtrl = TextEditingController();

  List<AppInfo> _apps = const [];
  Map<String, dynamic> _diag = const {};
  bool _loadingApps = true;
  bool _sheetBusy = false;

  @override
  void initState() {
    super.initState();
    widget.a11yNotifier.addListener(_onA11yChanged);
    _loadApps();
    _loadDiagnostics();
  }

  @override
  void dispose() {
    widget.a11yNotifier.removeListener(_onA11yChanged);
    _searchCtrl.dispose();
    super.dispose();
  }

  void _onA11yChanged() {
    if (mounted) {
      _loadDiagnostics();
    }
  }

  Future<void> _loadDiagnostics() async {
    final diag = await NativeBridge.getHostMacroDiagnostics();
    if (!mounted) return;
    setState(() => _diag = diag);
  }

  String _diagReasonLabel(String raw) {
    if (raw.isEmpty) return '等待触发';
    if (raw.startsWith('ok:')) return '已触发(${raw.substring(3)})';
    switch (raw) {
      case 'host_disabled':
        return '总开关未开';
      case 'all_rules_disabled':
        return '规则全未开';
      case 'not_selected_pkg':
        return '未在选定列表';
      case 'protected_pkg':
        return '系统/支付保护';
      case 'tree_empty':
        return '未读到窗口控件';
      case 'no_rule_matched':
        return '当前页未命中规则';
      case 'countdown_waiting':
        final sec = (_diag['lastCountdownSec'] as num?)?.toInt() ?? 0;
        return sec > 0 ? '倒计时等待中(${sec}s)' : '倒计时等待中';
      case 'user_scrolling':
      case 'user_interacting':
        return '检测到手动操作，已暂停';
      case 'user_interrupted':
        return '检测到手动触控，已礼让';
      case 'swipe_settling':
      case 'same_card_cooldown':
      case 'swipe_cooldown':
        return '翻页稳定中';
      case 'gesture_timeout':
        return '手势等待超时，已冷却';
      case 'action_failed':
        return '动作执行失败';
      default:
        return raw;
    }
  }

  String _diagSummaryText(_A11yStatus a11y) {
    if (_diag.isEmpty) {
      return a11y.on
          ? (a11y.connected ? '正在读取运行诊断…' : '服务未连接 · 请关闭并重开无障碍')
          : '服务未连接 · 请先开启无障碍';
    }
    final connected = _diag['connected'] == true;
    if (!connected) {
      return '服务未连接 · 请关闭并重开无障碍';
    }
    final eventCount = (_diag['eventCount'] as num?)?.toInt() ?? 0;
    if (eventCount == 0) {
      return '已连接，尚未收到应用事件（请切去打开红果后再回来看）';
    }
    final lastPkg = _diag['lastEventPkg']?.toString().trim() ?? '';
    final reason = _diag['lastRejectReason']?.toString().trim() ?? '';
    return '已监听 $eventCount 次 · 最近：${lastPkg.isEmpty ? '无' : lastPkg} · 状态：${_diagReasonLabel(reason)}';
  }

  void _copyDiagnostics(_A11yStatus a11y) {
    final buf = StringBuffer()
      ..writeln('a11yOn=${a11y.on} connected=${_diag['connected'] ?? a11y.connected} gestures=${_diag['canPerformGestures'] ?? a11y.canPerformGestures}')
      ..writeln('hostEnabled=${_diag['hostEnabled'] ?? _enabled} scope=${_diag['hostScope'] ?? _scope} selected=${_diag['selectedPackages'] ?? _selectedPkgs}')
      ..writeln('autoSkipSplash=${_diag['autoSkipSplash'] ?? true} autoSkipHongguoAds=${_diag['autoSkipHongguoAds'] ?? true}')
      ..writeln('eventCount=${_diag['eventCount'] ?? 0} lastPkg=${_diag['lastEventPkg'] ?? ''} allowed=${_diag['lastEventAllowed'] ?? ''}')
      ..writeln('lastEvalNodes=${_diag['lastEvalNodes'] ?? 0} visited=${_diag['lastVisitedNodes'] ?? 0} probeHits=${_diag['lastProbeHits'] ?? 0} captureMs=${_diag['lastCaptureDurationMs'] ?? 0} countdownSec=${_diag['lastCountdownSec'] ?? 0} lastEvalAct=${_diag['lastEvalAct'] ?? ''}')
      ..writeln('lastDecision=${_diag['lastDecision'] ?? ''} method=${_diag['lastActionMethod'] ?? ''} reason=${_diag['lastRejectReason'] ?? ''}');
    Clipboard.setData(ClipboardData(text: buf.toString().trim()));
    if (mounted) {
      showGlassSnack(context, '已复制真实环境运行诊断');
    }
  }

  Future<void> _loadApps() async {
    final list = await NativeBridge.listPersonalApps();
    if (!mounted) return;
    final filtered = list
        .where((a) => !a.system && a.packageName != _hostAppPkg)
        .toList(growable: false);
    setState(() {
      _apps = filtered;
      _loadingApps = false;
    });
  }

  Future<void> _runLocked(Future<void> Function() fn) async {
    if (_sheetBusy) return;
    setState(() => _sheetBusy = true);
    try {
      await fn();
    } finally {
      if (mounted) setState(() => _sheetBusy = false);
    }
  }

  List<AppInfo> get _visibleApps {
    final q = _searchCtrl.text.trim().toLowerCase();
    final activeSet = (_scope == 'all' ? _excludedPkgs : _selectedPkgs).toSet();
    final list = q.isEmpty
        ? List<AppInfo>.from(_apps)
        : _apps
            .where((a) =>
                a.name.toLowerCase().contains(q) ||
                a.packageName.toLowerCase().contains(q))
            .toList();
    list.sort((a, b) {
      final aChecked = activeSet.contains(a.packageName) ? 0 : 1;
      final bChecked = activeSet.contains(b.packageName) ? 0 : 1;
      if (aChecked != bChecked) return aChecked.compareTo(bChecked);
      final aHg = _hongguoPkgs.contains(a.packageName) ? 0 : 1;
      final bHg = _hongguoPkgs.contains(b.packageName) ? 0 : 1;
      if (aHg != bHg) return aHg.compareTo(bHg);
      return a.name.compareTo(b.name);
    });
    return list;
  }

  List<AppInfo> get _unselectedHongguoApps {
    if (_scope != 'selected') return const [];
    final selectedSet = _selectedPkgs.toSet();
    return _apps
        .where((a) => _hongguoPkgs.contains(a.packageName) && !selectedSet.contains(a.packageName))
        .toList(growable: false);
  }

  Future<void> _togglePackage(String pkg, bool checked) async {
    final isAll = _scope == 'all';
    final next = List<String>.from(isAll ? _excludedPkgs : _selectedPkgs);
    if (checked) {
      if (!next.contains(pkg)) next.add(pkg);
    } else {
      next.remove(pkg);
    }
    await _runLocked(() async {
      final ok = await widget.onSave(
        hostMacroEnabled: (!isAll && checked && !_enabled) ? true : null,
        hostMacroPackages: isAll ? null : next,
        hostMacroExcludedPackages: isAll ? next : null,
      );
      if (ok && mounted) {
        if (!isAll && checked && !_enabled) _enabled = true;
        if (isAll) {
          _excludedPkgs = next;
        } else {
          _selectedPkgs = next;
        }
        await _loadDiagnostics();
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final activeList = _scope == 'all' ? _excludedPkgs : _selectedPkgs;
    final visible = _visibleApps;
    final quickHongguo = _unselectedHongguoApps;

    return GlassSheet(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          const _SheetDragHandle(),
          Row(
            children: [
              Expanded(
                child: Text(
                  '真实手机环境（无障碍）',
                  style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800),
                ),
              ),
              if (activeList.isNotEmpty)
                TextButton(
                  onPressed: _sheetBusy
                      ? null
                      : () => _runLocked(() async {
                            final isAll = _scope == 'all';
                            final ok = await widget.onSave(
                              hostMacroPackages: isAll ? null : const [],
                              hostMacroExcludedPackages: isAll ? const [] : null,
                              toast: isAll ? '已清空排除名单' : '已清空选定应用',
                            );
                            if (ok && mounted) {
                              if (isAll) {
                                _excludedPkgs = const [];
                              } else {
                                _selectedPkgs = const [];
                              }
                              await _loadDiagnostics();
                            }
                          }),
                  child: const Text('清空'),
                ),
              IconButton(
                tooltip: '关闭',
                onPressed: () => Navigator.of(context).pop(),
                icon: const Icon(Icons.close_rounded),
              ),
            ],
          ),
          ValueListenableBuilder<_A11yStatus>(
            valueListenable: widget.a11yNotifier,
            builder: (ctx, a11y, _) {
              final ok = a11y.on && !a11y.needsReconnect;
              final bg = (ok ? s.primaryContainer : s.errorContainer).withValues(alpha: 0.45);
              final fg = ok ? s.onPrimaryContainer : s.onErrorContainer;
              final message = !a11y.on
                  ? '需开启无障碍服务才能在真实 App 内识别和点击'
                  : (a11y.needsReconnect
                      ? '无障碍已开但缺少手势上滑权限，请先关闭再重新开启一次'
                      : '无障碍服务已连接 · 规则实时就绪');
              final actionLabel = !a11y.on ? '去开启' : '去重开';
              return Container(
                padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                decoration: BoxDecoration(
                  color: bg,
                  borderRadius: BorderRadius.circular(12),
                  border: Border.all(
                    color: (ok ? s.primary : s.error).withValues(alpha: 0.22),
                  ),
                ),
                child: Row(
                  children: [
                    Icon(
                      ok ? Icons.verified_user_rounded : Icons.accessibility_new_rounded,
                      size: 16,
                      color: fg,
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(
                        message,
                        style: tt.labelSmall?.copyWith(
                          color: fg,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                    if (!ok) ...[
                      const SizedBox(width: 6),
                      FilledButton.tonal(
                        style: FilledButton.styleFrom(
                          visualDensity: VisualDensity.compact,
                          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                          minimumSize: Size.zero,
                          tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                        ),
                        onPressed: _sheetBusy
                            ? null
                            : () async {
                                await NativeBridge.a11yOpen(force: true);
                                await widget.onRefreshA11y();
                              },
                        child: Text(actionLabel),
                      ),
                    ],
                  ],
                ),
              );
            },
          ),
          if (_enabled && _scope == 'selected' && _selectedPkgs.isEmpty) ...[
            const SizedBox(height: 8),
            Container(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
              decoration: BoxDecoration(
                color: s.tertiaryContainer.withValues(alpha: 0.48),
                borderRadius: BorderRadius.circular(10),
                border: Border.all(color: s.tertiary.withValues(alpha: 0.25)),
              ),
              child: Row(
                children: [
                  Icon(Icons.info_outline_rounded, size: 15, color: s.onTertiaryContainer),
                  const SizedBox(width: 7),
                  Expanded(
                    child: Text(
                      '还未勾选任何应用，规则不会生效 · 请点下方一键勾选或切到全部应用',
                      style: tt.labelSmall?.copyWith(
                        color: s.onTertiaryContainer,
                        fontWeight: FontWeight.w600,
                      ),
                    ),
                  ),
                ],
              ),
            ),
          ],
          const SizedBox(height: 8),
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 7),
            decoration: BoxDecoration(
              color: s.surfaceContainerHighest.withValues(alpha: 0.36),
              borderRadius: BorderRadius.circular(10),
              border: Border.all(color: s.outlineVariant.withValues(alpha: 0.24)),
            ),
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.center,
              children: [
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        '运行诊断',
                        style: tt.labelSmall?.copyWith(
                          color: s.onSurfaceVariant,
                          fontWeight: FontWeight.w700,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        _diagSummaryText(widget.a11yNotifier.value),
                        style: tt.labelSmall?.copyWith(color: s.onSurface),
                      ),
                    ],
                  ),
                ),
                IconButton(
                  tooltip: '刷新诊断',
                  visualDensity: VisualDensity.compact,
                  padding: EdgeInsets.zero,
                  constraints: const BoxConstraints.tightFor(width: 28, height: 28),
                  iconSize: 16,
                  onPressed: _sheetBusy
                      ? null
                      : () async {
                          await widget.onRefreshA11y();
                          await _loadDiagnostics();
                        },
                  icon: const Icon(Icons.refresh_rounded),
                ),
                const SizedBox(width: 4),
                TextButton(
                  style: TextButton.styleFrom(
                    visualDensity: VisualDensity.compact,
                    padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                    minimumSize: Size.zero,
                    tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  ),
                  onPressed: _sheetBusy
                      ? null
                      : () => _copyDiagnostics(widget.a11yNotifier.value),
                  child: const Text('复制诊断'),
                ),
              ],
            ),
          ),
          const SizedBox(height: 10),
          SegmentedButton<String>(
            showSelectedIcon: false,
            segments: const [
              ButtonSegment<String>(
                value: 'selected',
                label: Text('仅选定应用', maxLines: 1, overflow: TextOverflow.ellipsis),
              ),
              ButtonSegment<String>(
                value: 'all',
                label: Text('全部应用', maxLines: 1, overflow: TextOverflow.ellipsis),
              ),
            ],
            selected: {_scope},
            onSelectionChanged: _sheetBusy
                ? null
                : (sel) {
                    final nextScope = sel.first;
                    if (nextScope == _scope) return;
                    _runLocked(() async {
                      final ok = await widget.onSave(
                        hostMacroScope: nextScope,
                        toast: nextScope == 'all'
                            ? '已切为全部真实应用（自动保护系统与支付）'
                            : '已切为仅选定真实应用',
                      );
                      if (ok && mounted) {
                        _scope = nextScope;
                        await _loadDiagnostics();
                      }
                    });
                  },
          ),
          const SizedBox(height: 6),
          Row(
            children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      '真实环境允许自动登录',
                      style: tt.bodyMedium?.copyWith(fontWeight: FontWeight.w600),
                    ),
                    Text(
                      '默认关闭；开启后将匹配密码本填入真实 App 登录页',
                      style: tt.labelSmall?.copyWith(color: s.onSurfaceVariant),
                    ),
                  ],
                ),
              ),
              Transform.scale(
                scale: 0.82,
                alignment: Alignment.centerRight,
                child: Switch(
                  key: const ValueKey('host_macro_switch_login'),
                  value: _allowAutoLogin,
                  materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  onChanged: _sheetBusy
                      ? null
                      : (v) => _runLocked(() async {
                            final ok = await widget.onSave(
                              hostMacroAutoLogin: v,
                              toast: v ? '已允许真实环境自动登录' : '已关闭真实环境自动登录',
                            );
                            if (ok && mounted) _allowAutoLogin = v;
                          }),
                ),
              ),
            ],
          ),
          if (quickHongguo.isNotEmpty) ...[
            const SizedBox(height: 4),
            Align(
              alignment: Alignment.centerLeft,
              child: ActionChip(
                avatar: const Icon(Icons.movie_filter_rounded, size: 16),
                label: const Text('一键勾选红果短剧'),
                shape: const StadiumBorder(),
                materialTapTargetSize: MaterialTapTargetSize.shrinkWrap,
                visualDensity: VisualDensity.compact,
                onPressed: _sheetBusy
                    ? null
                    : () => _runLocked(() async {
                          final next = List<String>.from(_selectedPkgs);
                          for (final hg in quickHongguo) {
                            if (!next.contains(hg.packageName)) next.add(hg.packageName);
                          }
                          final ok = await widget.onSave(
                            hostMacroEnabled: true,
                            hostMacroPackages: next,
                            toast: '已添加红果短剧并开启',
                          );
                          if (ok && mounted) {
                            _enabled = true;
                            _selectedPkgs = next;
                            await _loadDiagnostics();
                          }
                        }),
              ),
            ),
          ],
          const SizedBox(height: 8),
          Text(
            _scope == 'all'
                ? '已自动跳过系统、桌面、输入法与支付/银行类；下方可额外勾选排除：'
                : '勾选要启用自动宏的真实应用（系统与支付类已内置保护）：',
            style: tt.labelSmall?.copyWith(color: s.onSurfaceVariant),
          ),
          const SizedBox(height: 6),
          TextField(
            controller: _searchCtrl,
            enabled: !_sheetBusy,
            onChanged: (_) => setState(() {}),
            decoration: _roundedInputDecoration(
              s,
              labelText: '搜索真实应用',
              hintText: '输入名称或包名（如：红果）',
            ),
          ),
          const SizedBox(height: 6),
          if (_loadingApps)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 18),
              child: Center(child: CircularProgressIndicator()),
            )
          else if (visible.isEmpty)
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 16),
              child: Center(
                child: Text(
                  _apps.isEmpty ? '没有读取到普通应用列表' : '没有匹配的应用',
                  style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant),
                ),
              ),
            )
          else
            ConstrainedBox(
              constraints: const BoxConstraints(maxHeight: 220),
              child: ListView.builder(
                shrinkWrap: true,
                itemCount: visible.length,
                itemBuilder: (_, idx) {
                  final app = visible[idx];
                  final checked = activeList.contains(app.packageName);
                  return CheckboxListTile(
                    value: checked,
                    dense: true,
                    contentPadding: EdgeInsets.zero,
                    controlAffinity: ListTileControlAffinity.trailing,
                    title: Text(app.name, maxLines: 1, overflow: TextOverflow.ellipsis),
                    subtitle: Text(
                      app.packageName,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: tt.labelSmall?.copyWith(color: s.onSurfaceVariant),
                    ),
                    onChanged: _sheetBusy
                        ? null
                        : (v) => _togglePackage(app.packageName, v == true),
                  );
                },
              ),
            ),
        ],
      ),
    );
  }
}
