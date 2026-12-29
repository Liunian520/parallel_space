import 'package:flutter/material.dart';

import '../models/app_info.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../widgets/blob_background.dart';
import '../widgets/glass.dart';

/// 原生系统克隆引擎管理页面（内置无线调试 ADB 双核引擎，免装 Shizuku + 兼容外部 Shizuku）。
class ShizukuCloneScreen extends StatefulWidget {
  const ShizukuCloneScreen({super.key});

  @override
  State<ShizukuCloneScreen> createState() => _ShizukuCloneScreenState();
}

class _ShizukuCloneScreenState extends State<ShizukuCloneScreen> with WidgetsBindingObserver {
  bool _loading = true;
  bool _busy = false;

  // 内置无线调试 ADB 状态
  bool _pairingSupported = true;
  bool _wirelessPaired = false;
  bool _wirelessConnected = false;
  bool _pairingServiceRunning = false;
  bool _notificationsEnabled = true;
  String _discoveredHost = '127.0.0.1';
  int _discoveredPort = -1;
  int _lastConnectPort = -1;
  String _wirelessError = '';

  // 外部 Shizuku 兼容状态
  bool _installed = false;
  bool _running = false;
  bool _shizukuGranted = false;
  bool _engineReady = false;

  List<Map<String, dynamic>> _users = const [];
  int? _selectedUserId;
  List<Map<String, dynamic>> _apps = const [];

  void Function(String)? _prevShizukuPermCb;
  void Function(Map<String, dynamic>)? _prevWirelessCb;
  late final void Function(String) _shizukuPermCb;
  late final void Function(Map<String, dynamic>) _wirelessCb;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _prevShizukuPermCb = NativeBridge.onShizukuClonePerm;
    _prevWirelessCb = NativeBridge.onWirelessAdbChanged;

    _shizukuPermCb = (code) {
      if (!mounted) return;
      if (code == 'ok') {
        showGlassSnack(context, 'Shizuku 权限已授予');
        _refresh(showSpinner: false);
      } else if (code == 'denied') {
        showGlassSnack(context, 'Shizuku 授权已拒绝');
      } else {
        showGlassSnack(context, 'Shizuku 授权失败：$code');
      }
    };
    _wirelessCb = (st) {
      if (!mounted) return;
      final wasConnected = _wirelessConnected;
      final nowConnected = st['connected'] == true;
      setState(() => _applyWirelessMap(st));
      if (!wasConnected && nowConnected) {
        showGlassSnack(context, '内置无线调试已激活');
        _refresh(showSpinner: false);
      }
    };

    NativeBridge.onShizukuClonePerm = _shizukuPermCb;
    NativeBridge.onWirelessAdbChanged = _wirelessCb;
    _refresh(showSpinner: true);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    if (identical(NativeBridge.onShizukuClonePerm, _shizukuPermCb)) {
      NativeBridge.onShizukuClonePerm = _prevShizukuPermCb;
    }
    if (identical(NativeBridge.onWirelessAdbChanged, _wirelessCb)) {
      NativeBridge.onWirelessAdbChanged = _prevWirelessCb;
    }
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed && mounted) {
      _refresh(showSpinner: false);
    }
  }

  void _applyWirelessMap(Map<String, dynamic> w) {
    _pairingSupported = w['pairingSupported'] != false;
    _wirelessPaired = w['paired'] == true;
    _wirelessConnected = w['connected'] == true;
    _pairingServiceRunning = w['pairingServiceRunning'] == true;
    _notificationsEnabled = w['notificationsEnabled'] != false;
    final host = w['discoveredPairingHost']?.toString() ?? '';
    if (host.isNotEmpty) _discoveredHost = host;
    _discoveredPort = (w['discoveredPairingPort'] as num?)?.toInt() ?? -1;
    _lastConnectPort = (w['lastConnectPort'] as num?)?.toInt() ?? -1;
    _wirelessError = w['lastError']?.toString() ?? '';
    _engineReady = _wirelessConnected || _shizukuGranted;
  }

  Future<void> _refresh({bool showSpinner = false}) async {
    if (showSpinner) setState(() => _loading = true);
    final st = await NativeBridge.shizukuCloneStatus();
    if (!mounted) return;
    final usersRaw = (st['users'] as List?) ?? const [];
    final parsedUsers = usersRaw.whereType<Map>().map((e) => Map<String, dynamic>.from(e)).toList();
    final cloneUsers = parsedUsers.where((u) => ((u['id'] as num?)?.toInt() ?? 0) > 0).toList();
    var sel = _selectedUserId;
    if (sel == null || !cloneUsers.any((u) => (u['id'] as num?)?.toInt() == sel)) {
      final preferred = cloneUsers.where((u) => u['kind'] == 'clone' || u['kind'] == 'managed').firstOrNull;
      sel = (preferred?['id'] as num?)?.toInt() ?? (cloneUsers.firstOrNull?['id'] as num?)?.toInt();
    }

    final wirelessRaw = st['wirelessAdb'];
    final wirelessMap = wirelessRaw is Map ? Map<String, dynamic>.from(wirelessRaw) : const <String, dynamic>{};
    final wirelessConnected = wirelessMap['connected'] == true;
    final shizukuGranted = st.containsKey('shizukuGranted')
        ? st['shizukuGranted'] == true
        : (!wirelessConnected && st['granted'] == true);

    setState(() {
      _loading = false;
      if (wirelessMap.isNotEmpty) {
        _applyWirelessMap(wirelessMap);
      } else {
        _wirelessConnected = false;
      }
      _installed = st['installed'] == true;
      _running = st['running'] == true;
      _shizukuGranted = shizukuGranted;
      _engineReady = _wirelessConnected || _shizukuGranted || st['granted'] == true;
      _users = cloneUsers;
      _selectedUserId = sel;
      if (!_engineReady || sel == null) _apps = const [];
    });
    if (_engineReady && sel != null) {
      await _loadApps(sel);
    }
  }

  Future<void> _loadApps(int userId) async {
    final res = await NativeBridge.shizukuCloneListApps(userId);
    if (!mounted || _selectedUserId != userId) return;
    final raw = (res['apps'] as List?) ?? const [];
    setState(() {
      _apps = raw.whereType<Map>().map((e) => Map<String, dynamic>.from(e)).toList();
    });
  }

  Future<void> _startPairingAndJump() async {
    setState(() => _busy = true);
    final st = await NativeBridge.wirelessAdbStartPairing();
    if (!mounted) return;
    setState(() {
      _busy = false;
      _applyWirelessMap(st);
    });
    if (!_notificationsEnabled) {
      showGlassSnack(context, '请先允许通知权限以接收配对码通知，授权后再点击「去无线调试设置」');
      return;
    }
    final opened = await NativeBridge.openWirelessDebuggingSettings();
    if (!mounted) return;
    if (!opened) {
      showGlassSnack(context, '请手动前往 系统设置 → 开发者选项 → 无线调试');
    } else {
      showGlassSnack(context, '已开启通知栏配对助手，请在「使用配对码配对设备」后下拉通知填入 6 位数字');
    }
  }

  Future<void> _stopPairingService() async {
    setState(() => _busy = true);
    final st = await NativeBridge.wirelessAdbStopPairing();
    if (!mounted) return;
    setState(() {
      _busy = false;
      _applyWirelessMap(st);
    });
  }

  Future<void> _reconnectWireless() async {
    setState(() => _busy = true);
    final res = await NativeBridge.wirelessAdbConnect();
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      showGlassSnack(context, '内置无线调试重连成功');
      await _refresh(showSpinner: false);
    } else {
      final detail = res['detail']?.toString() ?? '连接失败，请确认系统「无线调试」已打开';
      if (res['status'] is Map) {
        setState(() => _applyWirelessMap(Map<String, dynamic>.from(res['status'] as Map)));
      }
      showGlassSnack(context, detail);
    }
  }

  Future<void> _disconnectWireless() async {
    setState(() => _busy = true);
    await NativeBridge.wirelessAdbDisconnect();
    if (!mounted) return;
    setState(() => _busy = false);
    showGlassSnack(context, '已断开内置无线调试');
    await _refresh(showSpinner: false);
  }

  Future<void> _showManualPairDialog() async {
    final confirmed = await showDialog<({int port, String code})>(
      context: context,
      builder: (_) => _ManualPairDialog(initialPort: _discoveredPort),
    );
    if (confirmed == null || !mounted) return;

    setState(() => _busy = true);
    final res = await NativeBridge.wirelessAdbPair(
      host: _discoveredHost.isEmpty ? '127.0.0.1' : _discoveredHost,
      port: confirmed.port,
      code: confirmed.code,
    );
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      final connected = res['connected'] == true;
      showGlassSnack(context, connected ? '配对并激活成功！' : '配对成功，正在自动连接…');
      await _refresh(showSpinner: false);
    } else {
      if (res['status'] is Map) {
        setState(() => _applyWirelessMap(Map<String, dynamic>.from(res['status'] as Map)));
      }
      showGlassSnack(context, res['detail']?.toString() ?? '配对失败，请确认端口和配对码正确');
    }
  }

  Future<void> _showManualConnectDialog() async {
    final port = await showDialog<int>(
      context: context,
      builder: (_) => _ManualConnectDialog(initialPort: _lastConnectPort),
    );
    if (port == null || !mounted) return;

    setState(() => _busy = true);
    final res = await NativeBridge.wirelessAdbConnect(host: '127.0.0.1', port: port);
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      showGlassSnack(context, '内置无线调试连接成功');
      await _refresh(showSpinner: false);
    } else {
      if (res['status'] is Map) {
        setState(() => _applyWirelessMap(Map<String, dynamic>.from(res['status'] as Map)));
      }
      showGlassSnack(context, res['detail']?.toString() ?? '连接失败，请核对无线调试主界面端口或重新配对');
    }
  }

  Future<void> _requestPerm() async {
    setState(() => _busy = true);
    final code = await NativeBridge.shizukuCloneRequestPermission();
    if (!mounted) return;
    setState(() => _busy = false);
    if (code == 'ok') {
      showGlassSnack(context, 'Shizuku 权限已就绪');
      await _refresh(showSpinner: false);
    } else if (code == 'requested') {
      showGlassSnack(context, '请在弹出的 Shizuku 授权框中点击「始终允许」');
    } else {
      showGlassSnack(context, '请先打开并启动 Shizuku 服务');
    }
  }

  Future<void> _ensureUser() async {
    setState(() => _busy = true);
    final res = await NativeBridge.shizukuCloneEnsureUser();
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      final uid = (res['userId'] as num?)?.toInt();
      if (uid != null) _selectedUserId = uid;
      showGlassSnack(context, '原生系统分身空间（user $uid）已就绪');
      await _refresh(showSpinner: false);
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '创建系统分身失败（部分 ROM 需先允许开发者选项）');
    }
  }

  Future<void> _pickAndInstall() async {
    final uid = _selectedUserId;
    if (uid == null) {
      showGlassSnack(context, '请先创建或选择一个原生系统用户');
      return;
    }
    setState(() => _busy = true);
    final personal = await NativeBridge.listPersonalApps();
    if (!mounted) return;
    setState(() => _busy = false);
    final existingPkgs = {for (final a in _apps) a['pkg']?.toString() ?? ''};
    final candidates = personal
        .where((a) => !a.system && !existingPkgs.contains(a.packageName))
        .toList()
      ..sort((a, b) => a.name.compareTo(b.name));
    final picked = await showModalBottomSheet<AppInfo>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (ctx) => _PersonalAppPickerSheet(apps: candidates),
    );
    if (picked == null || !mounted) return;
    setState(() => _busy = true);
    final res = await NativeBridge.shizukuCloneInstall(picked.packageName, userId: uid);
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      showGlassSnack(context, '已将「${picked.name}」安装至原生分身空间');
      await _loadApps(uid);
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '安装失败');
    }
  }

  Future<void> _launchApp(String pkg) async {
    final uid = _selectedUserId;
    if (uid == null) return;
    final res = await NativeBridge.shizukuCloneLaunch(pkg, userId: uid);
    if (!mounted) return;
    if (res['r'] != 'ok') {
      showGlassSnack(context, res['detail']?.toString() ?? '启动失败');
    }
  }

  Future<void> _uninstallApp(String pkg, String label) async {
    final uid = _selectedUserId;
    if (uid == null) return;
    setState(() => _busy = true);
    final res = await NativeBridge.shizukuCloneUninstall(pkg, userId: uid);
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      showGlassSnack(context, '已从原生分身移除「$label」');
      await _loadApps(uid);
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '卸载失败');
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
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
                title: const Text('原生极稳引擎（无线调试）'),
                actions: [
                  IconButton(
                    tooltip: '刷新状态',
                    onPressed: (_loading || _busy) ? null : () => _refresh(showSpinner: true),
                    icon: const Icon(Icons.refresh_rounded),
                  ),
                ],
              ),
              Expanded(
                child: _loading
                    ? const Center(child: CircularProgressIndicator())
                    : SingleChildScrollView(
                        padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            _buildWirelessAdbCard(s, tt),
                            const SizedBox(height: 12),
                            _buildShizukuCompatCard(s, tt),
                            if (_engineReady) ...[
                              const SizedBox(height: 12),
                              _buildAppsCard(s, tt),
                            ],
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

  Widget _buildWirelessAdbCard(ColorScheme s, TextTheme tt) {
    final pairStatusLabel = _wirelessConnected
        ? '内置无线调试已连接'
        : _wirelessPaired
            ? '已配对（待重连）'
            : '未配对';
    return Glass(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text('内置无线调试引擎（免装 Shizuku）', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
          const SizedBox(height: 4),
          Text(
            _pairingSupported
                ? '①点下方按钮开启配对通知 → ②去「无线调试 → 使用配对码配对设备」后下拉通知填入 6 位数字 → ③配对一次即可激活原生分身、无障碍常驻与定位授权。'
                : '当前系统低于 Android 11，不支持免电脑无线配对，请使用下方 Shizuku 兼容模式或电脑 ADB。',
            style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
          ),
          const SizedBox(height: 8),
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: [
              _StatusPill(label: pairStatusLabel, ok: _wirelessConnected),
              if (_pairingServiceRunning) const _StatusPill(label: '配对服务监听中', ok: true),
              if (_pairingServiceRunning && _discoveredPort > 0)
                _StatusPill(label: '发现端口 $_discoveredPort', ok: true),
            ],
          ),
          if (!_notificationsEnabled && _pairingSupported && !_wirelessConnected) ...[
            const SizedBox(height: 6),
            Text(
              '当前未开启通知权限：系统「无线调试」弹窗切回应用会断开，请开启通知权限后在通知栏输入配对码。',
              style: tt.bodySmall?.copyWith(color: s.error),
            ),
          ],
          if (_wirelessError.isNotEmpty && !_wirelessConnected) ...[
            const SizedBox(height: 6),
            Text(_wirelessError, style: tt.bodySmall?.copyWith(color: s.error)),
          ],
          const SizedBox(height: 10),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              if (!_wirelessConnected && _pairingSupported) ...[
                if (!_pairingServiceRunning)
                  FilledButton.icon(
                    onPressed: _busy ? null : _startPairingAndJump,
                    icon: const Icon(Icons.wifi_tethering_rounded, size: 17),
                    label: const Text('开启配对并前往无线调试'),
                  )
                else ...[
                  FilledButton.tonalIcon(
                    onPressed: _busy ? null : _stopPairingService,
                    icon: const Icon(Icons.stop_circle_outlined, size: 17),
                    label: const Text('停止配对服务'),
                  ),
                  OutlinedButton.icon(
                    onPressed: _busy ? null : NativeBridge.openWirelessDebuggingSettings,
                    icon: const Icon(Icons.open_in_new_rounded, size: 17),
                    label: const Text('去无线调试设置'),
                  ),
                ],
                if (_wirelessPaired)
                  FilledButton.tonalIcon(
                    onPressed: _busy ? null : _reconnectWireless,
                    icon: const Icon(Icons.bolt_rounded, size: 17),
                    label: const Text('一键重连'),
                  ),
                OutlinedButton.icon(
                  onPressed: _busy ? null : _showManualPairDialog,
                  icon: const Icon(Icons.pin_rounded, size: 17),
                  label: const Text('手动输入配对码'),
                ),
                OutlinedButton.icon(
                  onPressed: _busy ? null : _showManualConnectDialog,
                  icon: const Icon(Icons.lan_rounded, size: 17),
                  label: const Text('输入连接端口直连'),
                ),
              ],
              if (_wirelessConnected)
                OutlinedButton.icon(
                  onPressed: _busy ? null : _disconnectWireless,
                  icon: const Icon(Icons.link_off_rounded, size: 17),
                  label: const Text('断开无线调试'),
                ),
              if (_engineReady)
                FilledButton.tonalIcon(
                  onPressed: _busy ? null : _ensureUser,
                  icon: const Icon(Icons.person_add_alt_1_rounded, size: 17),
                  label: Text(_users.isEmpty ? '创建原生分身空间' : '激活原生分身空间'),
                ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _buildShizukuCompatCard(ColorScheme s, TextTheme tt) {
    return Glass(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text('兼容模式：外部 Shizuku（可选）', style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w800)),
          const SizedBox(height: 6),
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: [
              _StatusPill(label: _installed ? 'Shizuku 已安装' : '未安装 Shizuku', ok: _installed),
              _StatusPill(label: _running ? '服务运行中' : '服务未启动', ok: _running),
              _StatusPill(label: _shizukuGranted ? '已授权' : '未授权', ok: _shizukuGranted),
            ],
          ),
          const SizedBox(height: 10),
          Wrap(
            spacing: 8,
            runSpacing: 8,
            children: [
              if (!_installed)
                FilledButton.tonalIcon(
                  onPressed: NativeBridge.openShizukuDownload,
                  icon: const Icon(Icons.open_in_new_rounded, size: 17),
                  label: const Text('下载 Shizuku'),
                )
              else if (!_shizukuGranted)
                FilledButton.icon(
                  onPressed: _busy ? null : _requestPerm,
                  icon: const Icon(Icons.verified_user_rounded, size: 17),
                  label: const Text('授权 Shizuku'),
                ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _buildAppsCard(ColorScheme s, TextTheme tt) {
    return Glass(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  _selectedUserId == null ? '原生分身应用' : '原生用户 $_selectedUserId 内应用',
                  style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800),
                ),
              ),
              FilledButton.tonalIcon(
                onPressed: _busy || _selectedUserId == null ? null : _pickAndInstall,
                icon: const Icon(Icons.add_rounded, size: 17),
                label: const Text('安装应用'),
              ),
            ],
          ),
          if (_users.length > 1) ...[
            const SizedBox(height: 8),
            Wrap(
              spacing: 8,
              runSpacing: 6,
              children: [
                for (final u in _users)
                  ChoiceChip(
                    label: Text('user ${u['id']} (${u['kind']})'),
                    selected: (u['id'] as num?)?.toInt() == _selectedUserId,
                    onSelected: _busy
                        ? null
                        : (_) {
                            final uid = (u['id'] as num?)?.toInt();
                            if (uid != null) {
                              setState(() => _selectedUserId = uid);
                              _loadApps(uid);
                            }
                          },
                  ),
              ],
            ),
          ],
          const SizedBox(height: 10),
          if (_selectedUserId == null)
            Text('点击上方「创建原生分身空间」后即可安装原生分身应用', style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant))
          else if (_apps.isEmpty)
            Text('当前原生分身空间还没有安装任何第三方应用', style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant))
          else
            for (final app in _apps)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Row(
                  children: [
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            app['label']?.toString() ?? app['pkg']?.toString() ?? '',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700),
                          ),
                          Text(
                            app['pkg']?.toString() ?? '',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                          ),
                        ],
                      ),
                    ),
                    TextButton(
                      onPressed: _busy ? null : () => _launchApp(app['pkg']?.toString() ?? ''),
                      child: const Text('启动'),
                    ),
                    IconButton(
                      tooltip: '卸载',
                      onPressed: _busy
                          ? null
                          : () => _uninstallApp(
                                app['pkg']?.toString() ?? '',
                                app['label']?.toString() ?? '',
                              ),
                      icon: Icon(Icons.delete_outline_rounded, color: s.error, size: 20),
                    ),
                  ],
                ),
              ),
        ],
      ),
    );
  }
}

class _ManualPairDialog extends StatefulWidget {
  const _ManualPairDialog({required this.initialPort});

  final int initialPort;

  @override
  State<_ManualPairDialog> createState() => _ManualPairDialogState();
}

class _ManualPairDialogState extends State<_ManualPairDialog> {
  late final TextEditingController _portCtrl;
  final TextEditingController _codeCtrl = TextEditingController();
  String? _inlineErr;

  @override
  void initState() {
    super.initState();
    _portCtrl = TextEditingController(text: widget.initialPort > 0 ? '${widget.initialPort}' : '');
  }

  @override
  void dispose() {
    _portCtrl.dispose();
    _codeCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('输入无线调试配对码'),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              '在系统「无线调试 → 使用配对码配对设备」弹窗里可以看到「IP 地址和端口」中的 5 位端口与 6 位 WLAN 配对码。',
              style: Theme.of(context).textTheme.bodySmall,
            ),
            const SizedBox(height: 12),
            TextField(
              controller: _portCtrl,
              keyboardType: TextInputType.number,
              decoration: const InputDecoration(
                labelText: '配对端口（例如 37123）',
                border: OutlineInputBorder(),
                isDense: true,
              ),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: _codeCtrl,
              keyboardType: TextInputType.number,
              maxLength: 8,
              decoration: const InputDecoration(
                labelText: '6 位配对码',
                border: OutlineInputBorder(),
                isDense: true,
                counterText: '',
              ),
            ),
            if (_inlineErr != null) ...[
              const SizedBox(height: 8),
              Text(_inlineErr!, style: TextStyle(color: Theme.of(context).colorScheme.error, fontSize: 12)),
            ],
          ],
        ),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context), child: const Text('取消')),
        FilledButton(
          onPressed: () {
            final port = int.tryParse(_portCtrl.text.trim()) ?? -1;
            final code = _codeCtrl.text.replaceAll(RegExp(r'[\s-]'), '');
            if (port < 1 || port > 65535) {
              setState(() => _inlineErr = '请输入有效端口号（1..65535）');
              return;
            }
            if (!RegExp(r'^\d{6}$').hasMatch(code)) {
              setState(() => _inlineErr = '请输入正确的 6 位数字配对码');
              return;
            }
            Navigator.pop(context, (port: port, code: code));
          },
          child: const Text('立即配对'),
        ),
      ],
    );
  }
}

class _ManualConnectDialog extends StatefulWidget {
  const _ManualConnectDialog({required this.initialPort});

  final int initialPort;

  @override
  State<_ManualConnectDialog> createState() => _ManualConnectDialogState();
}

class _ManualConnectDialogState extends State<_ManualConnectDialog> {
  late final TextEditingController _portCtrl;
  String? _inlineErr;

  @override
  void initState() {
    super.initState();
    _portCtrl = TextEditingController(text: widget.initialPort > 0 ? '${widget.initialPort}' : '');
  }

  @override
  void dispose() {
    _portCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('输入无线调试连接端口'),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              '若系统「自动发现」未找到端口（如分流 VPN 或部分定制系统），请在已配对后查看「无线调试」主界面上方「IP 地址和端口」冒号后的 5 位数字（注意不是配对弹窗里的端口）。',
              style: Theme.of(context).textTheme.bodySmall,
            ),
            const SizedBox(height: 12),
            TextField(
              controller: _portCtrl,
              keyboardType: TextInputType.number,
              decoration: const InputDecoration(
                labelText: '连接端口（例如 41235）',
                border: OutlineInputBorder(),
                isDense: true,
              ),
            ),
            if (_inlineErr != null) ...[
              const SizedBox(height: 8),
              Text(_inlineErr!, style: TextStyle(color: Theme.of(context).colorScheme.error, fontSize: 12)),
            ],
          ],
        ),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context), child: const Text('取消')),
        FilledButton(
          onPressed: () {
            final port = int.tryParse(_portCtrl.text.trim()) ?? -1;
            if (port < 1 || port > 65535) {
              setState(() => _inlineErr = '请输入有效端口号（1..65535）');
              return;
            }
            Navigator.pop(context, port);
          },
          child: const Text('立即连接'),
        ),
      ],
    );
  }
}

class _StatusPill extends StatelessWidget {
  const _StatusPill({required this.label, required this.ok});

  final String label;
  final bool ok;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final c = ok ? s.primary : s.onSurfaceVariant;
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
      decoration: BoxDecoration(
        color: c.withValues(alpha: 0.12),
        borderRadius: BorderRadius.circular(10),
      ),
      child: Text(label, style: TextStyle(fontSize: 12, fontWeight: FontWeight.w700, color: c)),
    );
  }
}

class _PersonalAppPickerSheet extends StatelessWidget {
  const _PersonalAppPickerSheet({required this.apps});

  final List<AppInfo> apps;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final maxH = MediaQuery.sizeOf(context).height * 0.72;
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
            const Padding(
              padding: EdgeInsets.fromLTRB(12, 12, 12, 8),
              child: Text('选择要安装到原生分身的应用', style: TextStyle(fontSize: 16, fontWeight: FontWeight.w700)),
            ),
            if (apps.isEmpty)
              const Padding(
                padding: EdgeInsets.all(24),
                child: Center(child: Text('没有可安装的应用')),
              )
            else
              Flexible(
                child: ListView.builder(
                  shrinkWrap: true,
                  itemCount: apps.length,
                  itemBuilder: (_, i) {
                    final a = apps[i];
                    return ListTile(
                      title: Text(a.name, maxLines: 1, overflow: TextOverflow.ellipsis),
                      subtitle: Text(a.packageName, maxLines: 1, overflow: TextOverflow.ellipsis),
                      onTap: () => Navigator.pop(context, a),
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
