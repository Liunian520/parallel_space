import 'package:flutter/material.dart';

import '../services/backup_service.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../widgets/blob_background.dart';
import '../widgets/glass.dart';

/// WebDAV 端到端加密云备份页面（坚果云 / Alist / Nextcloud / NAS）。
class WebDavBackupScreen extends StatefulWidget {
  const WebDavBackupScreen({super.key});

  @override
  State<WebDavBackupScreen> createState() => _WebDavBackupScreenState();
}

class _WebDavBackupScreenState extends State<WebDavBackupScreen> {
  final _urlCtrl = TextEditingController();
  final _userCtrl = TextEditingController();
  final _passCtrl = TextEditingController();
  final _pathCtrl = TextEditingController(text: '/AlterEgo/alter_ego_backup.json.enc');
  final _secretCtrl = TextEditingController();
  bool _obscurePass = true;
  bool _obscureSecret = true;
  bool _showAdvancedPath = false;
  bool _busy = false;
  int _lastSyncMs = 0;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void dispose() {
    _urlCtrl.dispose();
    _userCtrl.dispose();
    _passCtrl.dispose();
    _pathCtrl.dispose();
    _secretCtrl.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    final cfg = await NativeBridge.webdavGetConfig();
    if (!mounted) return;
    setState(() {
      _urlCtrl.text = cfg['serverUrl']?.toString() ?? '';
      _userCtrl.text = cfg['username']?.toString() ?? '';
      _passCtrl.text = cfg['password']?.toString() ?? '';
      final p = cfg['remotePath']?.toString() ?? '';
      if (p.isNotEmpty) _pathCtrl.text = p;
      _lastSyncMs = (cfg['lastSyncMs'] as num?)?.toInt() ?? 0;
    });
  }

  Future<bool> _saveConfig({bool silent = false}) async {
    setState(() => _busy = true);
    final res = await NativeBridge.webdavSaveConfig(
      serverUrl: _urlCtrl.text.trim(),
      username: _userCtrl.text.trim(),
      password: _passCtrl.text,
      remotePath: _pathCtrl.text.trim(),
    );
    if (!mounted) return false;
    setState(() => _busy = false);
    if (res['r'] == 'ok') {
      if (!silent) showGlassSnack(context, 'WebDAV 配置已安全保存');
      return true;
    }
    showGlassSnack(context, res['detail']?.toString() ?? '配置保存失败');
    return false;
  }

  Future<void> _test() async {
    setState(() => _busy = true);
    final res = await NativeBridge.webdavTest(
      serverUrl: _urlCtrl.text.trim(),
      username: _userCtrl.text.trim(),
      password: _passCtrl.text,
    );
    if (!mounted) return;
    setState(() => _busy = false);
    showGlassSnack(
      context,
      res['r'] == 'ok' ? (res['detail']?.toString() ?? '连接成功') : (res['detail']?.toString() ?? '连接失败'),
    );
  }

  Future<void> _upload() async {
    final pass = _secretCtrl.text;
    if (pass.length < 4) {
      showGlassSnack(context, '请填写至少 4 位的端到端加密口令');
      return;
    }
    if (!await _saveConfig(silent: true) || !mounted) return;
    final json = buildBackupJson(context);
    setState(() => _busy = true);
    final res = await NativeBridge.webdavUpload(content: json, passphrase: pass);
    if (!mounted) return;
    setState(() {
      _busy = false;
      if (res['r'] == 'ok') {
        _lastSyncMs = (res['lastSyncMs'] as num?)?.toInt() ?? DateTime.now().millisecondsSinceEpoch;
      }
    });
    if (res['r'] == 'ok') {
      showGlassSnack(context, '已端到端加密上传至 WebDAV（${res['bytes'] ?? 0} 字节）');
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '上传失败');
    }
  }

  Future<void> _downloadAndRestore() async {
    final pass = _secretCtrl.text;
    if (pass.length < 4) {
      showGlassSnack(context, '请输入解密口令（至少 4 位）');
      return;
    }
    if (!await _saveConfig(silent: true) || !mounted) return;
    setState(() => _busy = true);
    final res = await NativeBridge.webdavDownload(passphrase: pass);
    if (!mounted) return;
    setState(() => _busy = false);
    if (res['r'] != 'ok') {
      showGlassSnack(context, res['detail']?.toString() ?? '下载或解密失败');
      return;
    }
    final content = res['content']?.toString() ?? '';
    if (content.isEmpty) {
      showGlassSnack(context, '云端备份内容为空');
      return;
    }
    await applyBackupText(context, content);
  }

  static String _fmtTs(int ms) {
    if (ms <= 0) return '尚未同步';
    final d = DateTime.fromMillisecondsSinceEpoch(ms);
    String p2(int v) => v.toString().padLeft(2, '0');
    return '${d.year}-${p2(d.month)}-${p2(d.day)} ${p2(d.hour)}:${p2(d.minute)}';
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
                title: const Text('WebDAV 加密云备份'),
              ),
              Expanded(
                child: ListView(
                  padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
          children: [
            Glass(
              padding: const EdgeInsets.all(16),
              child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
                Text('服务器连接（本地加密 · 零明文上传）', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
                const SizedBox(height: 4),
                Text(
                  '上传前在本机用口令执行 AES-256-GCM 加密，云端只能看到加密密文。支持坚果云、Alist、Nextcloud 或 NAS。',
                  style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                ),
                const SizedBox(height: 12),
                Wrap(spacing: 8, runSpacing: 6, children: [
                  ActionChip(
                    avatar: const Icon(Icons.cloud_done_outlined, size: 16),
                    label: const Text('坚果云（推荐）'),
                    onPressed: _busy
                        ? null
                        : () {
                            setState(() => _urlCtrl.text = 'https://dav.jianguoyun.com/dav');
                            showGlassSnack(context, '已填入坚果云地址，填写账号与应用密码即可');
                          },
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.dns_outlined, size: 16),
                    label: const Text('Alist / 本地 NAS'),
                    onPressed: _busy
                        ? null
                        : () {
                            if (_urlCtrl.text.trim().isEmpty) {
                              setState(() => _urlCtrl.text = 'http://');
                            }
                            showGlassSnack(context, '请填写你的 Alist 或 NAS 的 WebDAV 地址');
                          },
                  ),
                ]),
                const SizedBox(height: 8),
                TextField(
                  controller: _urlCtrl,
                  enabled: !_busy,
                  keyboardType: TextInputType.url,
                  decoration: const InputDecoration(
                    labelText: 'WebDAV 地址',
                    hintText: '如：https://dav.jianguoyun.com/dav',
                  ),
                ),
                const SizedBox(height: 10),
                TextField(
                  controller: _userCtrl,
                  enabled: !_busy,
                  decoration: const InputDecoration(labelText: '账号 / 用户名'),
                ),
                const SizedBox(height: 10),
                TextField(
                  controller: _passCtrl,
                  enabled: !_busy,
                  obscureText: _obscurePass,
                  decoration: InputDecoration(
                    labelText: '应用密码 / 授权码',
                    suffixIcon: IconButton(
                      onPressed: () => setState(() => _obscurePass = !_obscurePass),
                      icon: Icon(_obscurePass ? Icons.visibility_rounded : Icons.visibility_off_rounded),
                    ),
                  ),
                ),
                const SizedBox(height: 6),
                Align(
                  alignment: Alignment.centerLeft,
                  child: TextButton.icon(
                    onPressed: _busy ? null : () => setState(() => _showAdvancedPath = !_showAdvancedPath),
                    icon: Icon(_showAdvancedPath ? Icons.expand_less_rounded : Icons.tune_rounded, size: 17),
                    label: Text(_showAdvancedPath ? '收起远端路径设置' : '高级：自定义远端路径（已自动预设）'),
                  ),
                ),
                if (_showAdvancedPath) ...[
                  const SizedBox(height: 6),
                  TextField(
                    controller: _pathCtrl,
                    enabled: !_busy,
                    decoration: const InputDecoration(labelText: '远端备份文件路径'),
                  ),
                ],
                const SizedBox(height: 14),
                Wrap(spacing: 8, runSpacing: 8, children: [
                  OutlinedButton.icon(
                    onPressed: _busy ? null : () => _saveConfig(),
                    icon: const Icon(Icons.save_rounded, size: 17),
                    label: const Text('保存配置'),
                  ),
                  FilledButton.tonalIcon(
                    onPressed: _busy ? null : _test,
                    icon: const Icon(Icons.wifi_find_rounded, size: 17),
                    label: const Text('测试连接'),
                  ),
                ]),
              ]),
            ),
            const SizedBox(height: 16),
            Glass(
              padding: const EdgeInsets.all(16),
              child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
                Text('加密同步操作', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
                const SizedBox(height: 4),
                Text(
                  '上次同步：${_fmtTs(_lastSyncMs)}',
                  style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                ),
                const SizedBox(height: 12),
                TextField(
                  controller: _secretCtrl,
                  enabled: !_busy,
                  obscureText: _obscureSecret,
                  decoration: InputDecoration(
                    labelText: '端到端加密口令（至少 4 位，不上传服务器）',
                    suffixIcon: IconButton(
                      onPressed: () => setState(() => _obscureSecret = !_obscureSecret),
                      icon: Icon(_obscureSecret ? Icons.visibility_rounded : Icons.visibility_off_rounded),
                    ),
                  ),
                ),
                const SizedBox(height: 14),
                Wrap(spacing: 10, runSpacing: 8, children: [
                  FilledButton.icon(
                    onPressed: _busy ? null : _upload,
                    icon: const Icon(Icons.cloud_upload_rounded, size: 18),
                    label: const Text('加密上传备份'),
                  ),
                  FilledButton.tonalIcon(
                    onPressed: _busy ? null : _downloadAndRestore,
                    icon: const Icon(Icons.cloud_download_rounded, size: 18),
                    label: const Text('下载并恢复'),
                  ),
                ]),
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
