import 'dart:async';

import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../models/clone_app.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import 'section_tile.dart';

/// 分身「隐私围栏」：剪贴板护盾与单分身独立断网隔离。
class PrivacySandboxSection extends StatefulWidget {
  const PrivacySandboxSection({super.key, required this.clone});

  final CloneApp clone;

  @override
  State<PrivacySandboxSection> createState() => _PrivacySandboxSectionState();
}

class _PrivacySandboxSectionState extends State<PrivacySandboxSection> {
  bool _clipboardShield = false;
  bool _networkBlocked = false;
  bool _albumIsolation = false;
  int _blockedClipCount = 0;
  int _blockedMediaCount = 0;
  int _allowUntilMs = 0;
  String _proxyMode = 'none';
  String _proxyHost = '';
  int _proxyPort = 0;
  String _proxyUser = '';
  String _proxyPass = '';
  bool _proxyBypassLan = true;
  bool _busy = false;
  Timer? _clipTimer;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void didUpdateWidget(PrivacySandboxSection oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.clone.uid != widget.clone.uid) _load();
  }

  @override
  void dispose() {
    _clipTimer?.cancel();
    _clipTimer = null;
    super.dispose();
  }

  void _syncClipTimer() {
    final now = DateTime.now().millisecondsSinceEpoch;
    if (_clipboardShield && _allowUntilMs > now) {
      _clipTimer ??= Timer.periodic(const Duration(seconds: 1), (_) {
        if (!mounted) {
          _clipTimer?.cancel();
          _clipTimer = null;
          return;
        }
        final cur = DateTime.now().millisecondsSinceEpoch;
        if (!_clipboardShield || _allowUntilMs <= cur) {
          _clipTimer?.cancel();
          _clipTimer = null;
        }
        setState(() {});
      });
    } else {
      _clipTimer?.cancel();
      _clipTimer = null;
    }
  }

  void _applyRecord(Map<String, dynamic> m) {
    _clipboardShield = m['clipboardShield'] == true;
    _networkBlocked = m['networkBlocked'] == true;
    _albumIsolation = m['albumIsolation'] == true;
    _blockedClipCount = (m['blockedClipCount'] as num?)?.toInt() ?? _blockedClipCount;
    _blockedMediaCount = (m['blockedMediaCount'] as num?)?.toInt() ?? _blockedMediaCount;
    _allowUntilMs = (m['allowClipUntilMs'] as num?)?.toInt() ?? 0;
    _proxyMode = (m['proxyMode']?.toString() ?? 'none').toLowerCase();
    _proxyHost = m['proxyHost']?.toString() ?? '';
    _proxyPort = (m['proxyPort'] as num?)?.toInt() ?? 0;
    _proxyUser = m['proxyUser']?.toString() ?? '';
    _proxyPass = m['proxyPass']?.toString() ?? '';
    _proxyBypassLan = m['proxyBypassLan'] != false;
    _syncClipTimer();
  }

  Future<void> _load() async {
    final loadingUid = widget.clone.uid;
    final m = await NativeBridge.getClonePrivacy(widget.clone.packageName, userId: widget.clone.userId);
    if (!mounted || widget.clone.uid != loadingUid) return;
    setState(() => _applyRecord(m));
  }

  Future<void> _save({bool? shield, bool? offline, bool? album}) async {
    final nextShield = shield ?? _clipboardShield;
    final nextNet = offline ?? _networkBlocked;
    final nextAlbum = album ?? _albumIsolation;
    setState(() => _busy = true);
    final res = await NativeBridge.setClonePrivacy(
      pkg: widget.clone.packageName,
      userId: widget.clone.userId,
      clipboardShield: nextShield,
      networkBlocked: nextNet,
      albumIsolation: nextAlbum,
    );
    if (!mounted) return;
    setState(() {
      _busy = false;
      if (res['r'] == 'ok') _applyRecord(res);
    });
    if (res['r'] == 'ok') {
      if (album != null) {
        showGlassSnack(context, nextAlbum ? '已开启独立虚拟相册（屏蔽读取主手机相册）' : '已关闭独立虚拟相册');
      } else if (offline != null) {
        showGlassSnack(context, nextNet ? '已开启单分身独立断网（不影响真机）' : '已恢复该分身联网');
      } else {
        showGlassSnack(context, nextShield ? '已开启剪贴板护盾' : '已关闭剪贴板护盾');
      }
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '隐私设置保存失败');
    }
  }

  Future<void> _grant15s() async {
    setState(() => _busy = true);
    final res = await NativeBridge.grantClipboardWindow(
      widget.clone.packageName,
      userId: widget.clone.userId,
      durationMs: 15000,
    );
    if (!mounted) return;
    setState(() {
      _busy = false;
      if (res['r'] == 'ok') {
        _allowUntilMs = (res['allowClipUntilMs'] as num?)?.toInt() ?? _allowUntilMs;
        _syncClipTimer();
      }
    });
    if (res['r'] == 'ok') {
      showGlassSnack(context, '已放行剪贴板读取 15 秒，可切回分身粘贴');
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '临时放行失败');
    }
  }

  Future<void> _configureProxy() async {
    final saved = await showDialog<Map<String, dynamic>>(
      context: context,
      builder: (_) => _ProxyConfigDialog(
        initialMode: _proxyMode,
        initialHost: _proxyHost,
        initialPort: _proxyPort,
        initialUser: _proxyUser,
        initialPass: _proxyPass,
        initialBypassLan: _proxyBypassLan,
      ),
    );
    if (saved == null || !mounted) return;
    setState(() => _busy = true);
    final res = await NativeBridge.setCloneProxy(
      pkg: widget.clone.packageName,
      userId: widget.clone.userId,
      proxyMode: saved['mode'] as String,
      proxyHost: saved['host'] as String,
      proxyPort: saved['port'] as int,
      proxyUser: saved['user'] as String,
      proxyPass: saved['pass'] as String,
      proxyBypassLan: saved['bypass'] as bool,
    );
    if (!mounted) return;
    setState(() {
      _busy = false;
      if (res['r'] == 'ok') _applyRecord(res);
    });
    if (res['r'] == 'ok') {
      final mode = _proxyMode;
      showGlassSnack(
        context,
        mode == 'none' ? '已恢复直连网络' : '已设置独立代理 ${mode.toUpperCase()} $_proxyHost:$_proxyPort',
      );
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '代理保存失败');
    }
  }

  String _proxySubtitle() {
    if (_networkBlocked) return '已开启断网隔离（代理暂挂起）';
    if (_proxyMode == 'none' || _proxyHost.isEmpty || _proxyPort <= 0) {
      return '未配置（直连），支持按分身独立指定 HTTP / SOCKS5';
    }
    final auth = _proxyUser.isNotEmpty ? ' · 含账号密码' : '';
    return '${_proxyMode.toUpperCase()} $_proxyHost:$_proxyPort$auth';
  }

  @override
  Widget build(BuildContext context) {
    final engineAvailable = context.select<CloneStore, bool>((s) => s.engineAvailable);
    if (!engineAvailable) return const SizedBox.shrink();

    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final now = DateTime.now().millisecondsSinceEpoch;
    final remSec = ((_allowUntilMs - now) / 1000).ceil();
    final allowActive = _allowUntilMs > now && remSec > 0;

    return SectionCard(title: '隐私围栏', children: [
      GlassTile(
        icon: Icons.content_paste_off_rounded,
        title: '剪贴板护盾',
        subtitle: _clipboardShield
            ? '拦截后台静默读取（已拦截 $_blockedClipCount 次）；工具箱复制自动放行 15 秒'
            : '开启后阻止分身读取系统剪贴板（防口令/验证码窃取）',
        trailing: Switch(
          value: _clipboardShield,
          onChanged: _busy ? null : (v) => _save(shield: v),
        ),
      ),
      if (_clipboardShield)
        Padding(
          padding: const EdgeInsets.fromLTRB(16, 0, 16, 10),
          child: Row(children: [
            Expanded(
              child: Text(
                allowActive ? '当前处于临时放行期（约 $remSec 秒）' : '如需从主空间粘贴，可临时放行 15 秒',
                style: tt.bodySmall?.copyWith(color: allowActive ? s.primary : s.onSurfaceVariant),
              ),
            ),
            const SizedBox(width: 8),
            FilledButton.tonal(
              onPressed: _busy ? null : _grant15s,
              child: const Text('放行 15 秒'),
            ),
          ]),
        ),
      GlassTile(
        icon: Icons.wifi_off_rounded,
        title: '独立断网隔离',
        subtitle: _networkBlocked ? '已屏蔽网络与 Wi-Fi 状态（真机与其它分身正常联网）' : '禁止该分身访问网络，杜绝广告与隐私上报',
        trailing: Switch(
          value: _networkBlocked,
          onChanged: _busy ? null : (v) => _save(offline: v),
        ),
      ),
      GlassTile(
        icon: Icons.photo_library_outlined,
        title: '独立虚拟相册',
        subtitle: _albumIsolation
            ? (_blockedMediaCount > 0 ? '已屏蔽扫描真机相册（累计拦截 $_blockedMediaCount 次）' : '已阻止该分身读取主手机相册与图库，仅保留分身沙盒目录')
            : '禁止该分身读取主手机相册照片与视频，防止后台偷扫',
        trailing: Switch(
          value: _albumIsolation,
          onChanged: _busy ? null : (v) => _save(album: v),
        ),
      ),
      GlassTile(
        icon: Icons.vpn_lock_rounded,
        title: '独立代理出口',
        subtitle: _proxySubtitle(),
        onTap: _busy ? null : _configureProxy,
      ),
    ]);
  }
}

class _ProxyConfigDialog extends StatefulWidget {
  const _ProxyConfigDialog({
    required this.initialMode,
    required this.initialHost,
    required this.initialPort,
    required this.initialUser,
    required this.initialPass,
    required this.initialBypassLan,
  });

  final String initialMode;
  final String initialHost;
  final int initialPort;
  final String initialUser;
  final String initialPass;
  final bool initialBypassLan;

  @override
  State<_ProxyConfigDialog> createState() => _ProxyConfigDialogState();
}

class _ProxyConfigDialogState extends State<_ProxyConfigDialog> {
  late String _mode = widget.initialMode == 'http' || widget.initialMode == 'socks5' ? widget.initialMode : 'none';
  late bool _bypassLan = widget.initialBypassLan;
  late final _hostCtrl = TextEditingController(text: widget.initialHost);
  late final _portCtrl = TextEditingController(text: widget.initialPort > 0 ? '${widget.initialPort}' : '');
  late final _userCtrl = TextEditingController(text: widget.initialUser);
  late final _passCtrl = TextEditingController(text: widget.initialPass);
  bool _testing = false;
  String? _statusText;
  bool _statusOk = false;

  @override
  void dispose() {
    _hostCtrl.dispose();
    _portCtrl.dispose();
    _userCtrl.dispose();
    _passCtrl.dispose();
    super.dispose();
  }

  Future<void> _test() async {
    final host = _hostCtrl.text.trim();
    final port = int.tryParse(_portCtrl.text.trim()) ?? 0;
    if (_mode == 'none' || host.isEmpty || port < 1 || port > 65535) {
      setState(() {
        _statusOk = false;
        _statusText = '请填写有效的服务器地址和端口（1–65535）';
      });
      return;
    }
    setState(() {
      _testing = true;
      _statusText = null;
    });
    final res = await NativeBridge.testCloneProxy(proxyMode: _mode, proxyHost: host, proxyPort: port);
    if (!mounted) return;
    setState(() {
      _testing = false;
      _statusOk = res['reachable'] == true;
      if (_statusOk) {
        final ms = (res['latencyMs'] as num?)?.toInt() ?? 0;
        _statusText = '连接成功 · $ms ms';
      } else {
        _statusText = res['detail']?.toString() ?? '无法连接到代理服务器';
      }
    });
  }

  void _save() {
    if (_mode == 'none') {
      Navigator.pop(context, {
        'mode': 'none',
        'host': '',
        'port': 0,
        'user': '',
        'pass': '',
        'bypass': _bypassLan,
      });
      return;
    }
    final host = _hostCtrl.text.trim();
    final port = int.tryParse(_portCtrl.text.trim()) ?? 0;
    if (host.isEmpty || port < 1 || port > 65535) {
      setState(() {
        _statusOk = false;
        _statusText = '请输入有效的服务器地址与端口（1–65535）';
      });
      return;
    }
    Navigator.pop(context, {
      'mode': _mode,
      'host': host,
      'port': port,
      'user': _userCtrl.text.trim(),
      'pass': _passCtrl.text,
      'bypass': _bypassLan,
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final enabled = _mode != 'none';
    return AlertDialog(
      title: const Text('独立代理出口'),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            SizedBox(
              width: double.infinity,
              child: SegmentedButton<String>(
                segments: const [
                  ButtonSegment(value: 'none', label: Text('直连')),
                  ButtonSegment(value: 'http', label: Text('HTTP')),
                  ButtonSegment(value: 'socks5', label: Text('SOCKS5')),
                ],
                selected: {_mode},
                onSelectionChanged: (v) => setState(() {
                  _mode = v.first;
                  _statusText = null;
                }),
              ),
            ),
            if (enabled) ...[
              const SizedBox(height: 12),
              TextField(
                controller: _hostCtrl,
                decoration: const InputDecoration(labelText: '代理地址 / 主机名', hintText: '例如 127.0.0.1 或 192.168.1.5'),
              ),
              const SizedBox(height: 8),
              TextField(
                controller: _portCtrl,
                keyboardType: TextInputType.number,
                decoration: const InputDecoration(labelText: '端口', hintText: '例如 7890'),
              ),
              const SizedBox(height: 8),
              TextField(
                controller: _userCtrl,
                decoration: const InputDecoration(labelText: '用户名（可选）'),
              ),
              const SizedBox(height: 8),
              TextField(
                controller: _passCtrl,
                obscureText: true,
                decoration: const InputDecoration(labelText: '密码（可选）'),
              ),
              const SizedBox(height: 6),
              SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('局域网地址直连绕过'),
                value: _bypassLan,
                onChanged: (v) => setState(() => _bypassLan = v),
              ),
              SizedBox(
                width: double.infinity,
                child: OutlinedButton.icon(
                  onPressed: _testing ? null : _test,
                  icon: _testing
                      ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.network_check_rounded, size: 18),
                  label: const Text('测试连通'),
                ),
              ),
            ] else ...[
              const SizedBox(height: 12),
              Text(
                '当前分身将直连系统默认网络；选择 HTTP 或 SOCKS5 可单独指定出口（仅分身内 Java/OkHttp 网络生效，不影响真机与其他分身）。',
                style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
              ),
            ],
            if (_statusText != null) ...[
              const SizedBox(height: 8),
              Text(
                _statusText!,
                style: tt.bodySmall?.copyWith(color: _statusOk ? s.primary : s.error, fontWeight: FontWeight.w600),
              ),
            ],
          ],
        ),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context), child: const Text('取消')),
        FilledButton(onPressed: _save, child: const Text('保存')),
      ],
    );
  }
}
