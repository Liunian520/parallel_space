import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';

import '../config/app_version.dart';
import '../models/clone_app.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/clone_data_backup.dart';
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import '../widgets/blob_background.dart';
import '../widgets/glass.dart';
import '../widgets/qr_code_box.dart';

/// 分身「局域网极速快传」页面：同 Wi-Fi P2P 直传 `.aebak` 迁移包或快照（不经外网中转）。
class LanTransferScreen extends StatefulWidget {
  const LanTransferScreen({
    super.key,
    this.initialPkg,
    this.initialUserId,
    this.initialSnapId,
    this.initialSnapName,
  });

  final String? initialPkg;
  final int? initialUserId;
  final String? initialSnapId;
  final String? initialSnapName;

  @override
  State<LanTransferScreen> createState() => _LanTransferScreenState();
}

class _LanTransferScreenState extends State<LanTransferScreen> {
  int _tab = 0; // 0 = 发送, 1 = 接收
  CloneApp? _selected;
  bool _includeApk = true;
  bool _busy = false;
  Map<String, dynamic>? _sendSession;
  String? _recvStatus;
  late final TextEditingController _inputCtrl = TextEditingController();

  bool get _hasSnapshotTarget =>
      widget.initialSnapId != null && widget.initialSnapId!.trim().isNotEmpty;

  Timer? _pollTimer;
  int _pollGen = 0;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) => _initSelection());
  }

  Future<void> _initSelection() async {
    if (!mounted) return;
    final store = context.read<CloneStore>();
    CloneApp? match;
    if (widget.initialPkg != null) {
      match = store.byInstance(widget.initialPkg!, widget.initialUserId ?? 0);
    }
    match ??= store.clones.isNotEmpty ? store.clones.first : null;
    final status = await NativeBridge.lanSendStatus();
    if (!mounted) return;
    setState(() {
      _selected = match;
      if (status['active'] == true) {
        _sendSession = status;
        _startPolling();
      }
    });
  }

  @override
  void dispose() {
    _pollGen++;
    _pollTimer?.cancel();
    if (_sendSession?['active'] == true) {
      unawaited(NativeBridge.lanStopSend());
    }
    _inputCtrl.dispose();
    super.dispose();
  }

  void _startPolling() {
    _pollTimer?.cancel();
    final gen = ++_pollGen;
    _pollTimer = Timer.periodic(const Duration(seconds: 2), (_) async {
      final st = await NativeBridge.lanSendStatus();
      if (!mounted || gen != _pollGen) return;
      if (st['active'] == true) {
        setState(() => _sendSession = st);
      } else if (_sendSession != null) {
        _pollTimer?.cancel();
        setState(() => _sendSession = null);
      }
    });
  }

  Future<void> _startSend() async {
    final clones = context.read<CloneStore>().clones;
    final selectedValid = _selected != null && (_hasSnapshotTarget || clones.any((c) => c.uid == _selected!.uid));
    final c = selectedValid ? _selected : (clones.isNotEmpty ? clones.first : null);
    if (c == null) {
      showGlassSnack(context, '请先选择要发送的分身');
      return;
    }
    setState(() => _busy = true);
    final res = await NativeBridge.lanStartSend(
      pkg: c.packageName,
      userId: c.userId,
      snapId: widget.initialSnapId,
      includeApk: _hasSnapshotTarget ? false : _includeApk,
      appName: c.appName,
      customLabel: c.customLabel,
      appVersion: kAppVersionName,
    );
    if (!mounted) {
      if (res['r'] == 'ok' && res['active'] == true) {
        unawaited(NativeBridge.lanStopSend());
      }
      return;
    }
    setState(() => _busy = false);
    if (res['r'] == 'ok' && res['active'] == true) {
      setState(() => _sendSession = res);
      _startPolling();
      showGlassSnack(context, '局域网传输通道已开启');
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '启动发送失败');
    }
  }

  Future<void> _stopSend() async {
    _pollGen++;
    _pollTimer?.cancel();
    setState(() => _busy = true);
    await NativeBridge.lanStopSend();
    if (!mounted) return;
    setState(() {
      _busy = false;
      _sendSession = null;
    });
    showGlassSnack(context, '已停止局域网传输');
  }

  Future<void> _pasteInput() async {
    final data = await Clipboard.getData(Clipboard.kTextPlain);
    final txt = data?.text?.trim() ?? '';
    if (txt.isEmpty) {
      if (mounted) showGlassSnack(context, '剪贴板里没有文本');
      return;
    }
    setState(() => _inputCtrl.text = txt);
  }

  Future<void> _receive() async {
    final raw = _inputCtrl.text.trim();
    if (raw.isEmpty) {
      showGlassSnack(context, '请输入发送端展示的 aebak:// 链接或「IP:端口 配对码」');
      return;
    }
    setState(() {
      _busy = true;
      _recvStatus = '正在连接发送端并下载校验 SHA-256…';
    });
    final res = await NativeBridge.lanReceive(raw);
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] != 'ok') {
      final msg = res['detail']?.toString() ?? '接收失败';
      setState(() => _recvStatus = msg);
      showGlassSnack(context, msg);
      return;
    }
    final path = res['path']?.toString() ?? '';
    final rawPreview = res['preview'];
    if (path.isEmpty || rawPreview is! Map) {
      setState(() => _recvStatus = '收到的文件元数据不完整');
      return;
    }
    final size = (res['fileSize'] as num?)?.toInt() ?? 0;
    setState(() => _recvStatus = 'SHA-256 校验通过（${formatBytes(size)}），请选择恢复方式');
    await restoreCloneDataFromPreview(
      context,
      path: path,
      preview: Map<String, dynamic>.from(rawPreview),
    );
  }

  @override
  Widget build(BuildContext context) {
    final store = context.watch<CloneStore>();
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final clones = store.clones;
    final activeUrl = _sendSession?['url']?.toString() ?? '';
    final activePin = _sendSession?['pin']?.toString() ?? '';
    final activeSize = (_sendSession?['fileSize'] as num?)?.toInt() ?? 0;
    final downloads = (_sendSession?['downloadCount'] as num?)?.toInt() ?? 0;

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
                title: const Text('局域网极速快传'),
              ),
              Expanded(
                child: ListView(
                  padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
          children: [
            SizedBox(
              width: double.infinity,
              child: SegmentedButton<int>(
                segments: const [
                  ButtonSegment(value: 0, icon: Icon(Icons.upload_rounded), label: Text('发送分身')),
                  ButtonSegment(value: 1, icon: Icon(Icons.download_rounded), label: Text('接收分身')),
                ],
                selected: {_tab},
                onSelectionChanged: _busy ? null : (v) => setState(() => _tab = v.first),
              ),
            ),
            const SizedBox(height: 16),
            if (_tab == 0)
              Glass(
                padding: const EdgeInsets.all(16),
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text('同 Wi-Fi 点对点传输', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
                  const SizedBox(height: 4),
                  Text(
                    '不经过任何云端服务器，传输前自动停用对应分身并附带 SHA-256 校验（10 分钟后自动关闭）。',
                    style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                  ),
                  const SizedBox(height: 14),
                  if (_hasSnapshotTarget) ...[
                    Container(
                      width: double.infinity,
                      padding: const EdgeInsets.all(12),
                      decoration: BoxDecoration(
                        color: s.primaryContainer.withValues(alpha: 0.45),
                        borderRadius: BorderRadius.circular(14),
                      ),
                      child: Text(
                        '指定快照：${widget.initialSnapName ?? widget.initialSnapId}',
                        style: tt.bodyMedium?.copyWith(fontWeight: FontWeight.w700),
                      ),
                    ),
                    const SizedBox(height: 12),
                  ] else if (clones.isEmpty)
                    Text('当前没有可发送的分身', style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant))
                  else ...[
                    Builder(builder: (_) {
                      final effective = clones.any((c) => c.uid == _selected?.uid)
                          ? _selected!
                          : clones.first;
                      return DropdownButtonFormField<String>(
                        key: ValueKey(effective.uid),
                        isExpanded: true,
                        initialValue: effective.uid,
                        decoration: const InputDecoration(labelText: '选择要发送的分身'),
                        items: [
                          for (final c in clones)
                            DropdownMenuItem(
                              value: c.uid,
                              child: Text(
                                '${c.customName}${c.userId > 0 ? ' (#${c.userId + 1})' : ''}',
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                        ],
                        onChanged: _busy || _sendSession != null
                            ? null
                            : (uid) {
                                if (uid == null) return;
                                setState(() => _selected = store.byId(uid));
                              },
                      );
                    }),
                    const SizedBox(height: 6),
                    SwitchListTile(
                      contentPadding: EdgeInsets.zero,
                      title: const Text('包含安装包（APK）'),
                      subtitle: const Text('若新手机未装该应用请保持开启'),
                      value: _includeApk,
                      onChanged: _busy || _sendSession != null ? null : (v) => setState(() => _includeApk = v),
                    ),
                  ],
                  if (_sendSession == null) ...[
                    const SizedBox(height: 12),
                    SizedBox(
                      width: double.infinity,
                      child: FilledButton.icon(
                        onPressed: _busy || !store.engineAvailable || (!_hasSnapshotTarget && clones.isEmpty)
                            ? null
                            : _startSend,
                        icon: _busy
                            ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                            : const Icon(Icons.wifi_tethering_rounded),
                        label: const Text('开启局域网发送'),
                      ),
                    ),
                  ] else ...[
                    const SizedBox(height: 12),
                    Center(child: QrCodeBox(data: activeUrl, size: 184)),
                    const SizedBox(height: 12),
                    Center(
                      child: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 6),
                        decoration: BoxDecoration(
                          color: s.primaryContainer,
                          borderRadius: BorderRadius.circular(20),
                        ),
                        child: Text(
                          '配对码 $activePin',
                          style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800, color: s.onPrimaryContainer),
                        ),
                      ),
                    ),
                    const SizedBox(height: 10),
                    SelectableText(activeUrl, style: tt.bodySmall?.copyWith(fontFamily: 'monospace')),
                    const SizedBox(height: 4),
                    Text(
                      '文件 ${formatBytes(activeSize)} · 已被拉取 $downloads 次',
                      style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                    ),
                    const SizedBox(height: 12),
                    Wrap(spacing: 10, runSpacing: 8, children: [
                      FilledButton.tonalIcon(
                        onPressed: () {
                          Clipboard.setData(ClipboardData(text: activeUrl));
                          showGlassSnack(context, '已复制传输链接');
                        },
                        icon: const Icon(Icons.copy_rounded, size: 18),
                        label: const Text('复制口令'),
                      ),
                      OutlinedButton.icon(
                        onPressed: _busy ? null : _stopSend,
                        icon: const Icon(Icons.stop_circle_outlined, size: 18),
                        label: const Text('停止传输'),
                      ),
                    ]),
                  ],
                ]),
              )
            else
              Glass(
                padding: const EdgeInsets.all(16),
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                  Text('从另一台手机接收', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
                  const SizedBox(height: 4),
                  Text(
                    '确保两台设备连在同一 Wi-Fi 或热点下，输入发送端显示的「aebak://IP:端口/配对码」。',
                    style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                  ),
                  const SizedBox(height: 12),
                  TextField(
                    controller: _inputCtrl,
                    decoration: const InputDecoration(
                      labelText: '传输链接或口令',
                      hintText: 'aebak://192.168.1.8:45678/123456',
                    ),
                  ),
                  const SizedBox(height: 12),
                  Wrap(spacing: 10, runSpacing: 8, children: [
                    OutlinedButton.icon(
                      onPressed: _busy ? null : _pasteInput,
                      icon: const Icon(Icons.content_paste_rounded, size: 18),
                      label: const Text('粘贴'),
                    ),
                    FilledButton.icon(
                      onPressed: _busy || !store.engineAvailable ? null : _receive,
                      icon: _busy
                          ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                          : const Icon(Icons.download_for_offline_rounded, size: 18),
                      label: const Text('连接并接收校验'),
                    ),
                  ]),
                  if (_recvStatus != null) ...[
                    const SizedBox(height: 12),
                    Text(_recvStatus!, style: tt.bodySmall?.copyWith(color: s.primary)),
                  ],
                ]),
              ),
          ],
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
