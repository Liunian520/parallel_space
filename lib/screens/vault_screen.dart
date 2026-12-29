import 'dart:async';

import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../models/clone_app.dart';
import '../services/clone_actions.dart';
import '../services/a11y_jump.dart';
import '../services/native_bridge.dart';
import '../services/totp.dart';
import '../services/vault_group.dart';
import '../state/clone_store.dart';
import '../widgets/app_icon.dart';
import '../widgets/blob_background.dart';
import '../widgets/glass.dart';

/// 主应用里的密码本：添加 / 编辑 / 删除都在这里完成。
/// 悬浮工具箱只读，共用原生 `vault_plain.json`。
class VaultScreen extends StatefulWidget {
  const VaultScreen({super.key, this.initialPackage = '', this.openEditor = false});

  /// 从工具箱或分身详情带入时预填所属分身。
  final String initialPackage;

  /// 为 true 时打开后直接弹出添加对话框（预填 [initialPackage]）。
  final bool openEditor;

  @override
  State<VaultScreen> createState() => _VaultScreenState();
}

class _VaultScreenState extends State<VaultScreen> {
  var _loading = true;
  var _encrypted = false;
  var _locked = false;
  var _deviceSecure = true;
  var _secBusy = false;
  String? _error;
  List<VaultEntry> _entries = const [];
  String _currentPkg = '';
  String _query = '';
  int _labelGen = 0;
  String _labelKey = '';
  Map<String, String> _asyncLabels = const {};
  final _search = TextEditingController();
  Timer? _totpTimer;
  int _totpEpochSec = DateTime.now().millisecondsSinceEpoch ~/ 1000;

  @override
  void initState() {
    super.initState();
    _boot();
  }

  @override
  void dispose() {
    _totpTimer?.cancel();
    _search.dispose();
    super.dispose();
  }

  void _syncTotpTimer() {
    final hasTotp = _entries.any((e) => e.totp.isNotEmpty);
    if (!hasTotp) {
      _totpTimer?.cancel();
      _totpTimer = null;
      return;
    }
    _totpEpochSec = DateTime.now().millisecondsSinceEpoch ~/ 1000;
    _totpTimer ??= Timer.periodic(const Duration(seconds: 1), (_) {
      if (!mounted) return;
      setState(() => _totpEpochSec = DateTime.now().millisecondsSinceEpoch ~/ 1000);
    });
  }

  Future<void> _boot() async {
    if (widget.initialPackage.isNotEmpty) {
      _currentPkg = widget.initialPackage;
    } else {
      final uid = await NativeBridge.toolboxCurrentUid() ?? '';
      _currentPkg = uid.isNotEmpty ? uid : (await NativeBridge.toolboxCurrentPackage() ?? '');
    }
    if (!mounted) return;
    await _reload();
    if (!mounted) return;
    if (widget.openEditor && !_locked) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) _edit();
      });
    }
  }

  Future<void> _reload() async {
    setState(() => _loading = true);
    final results = await Future.wait<dynamic>([
      NativeBridge.vaultList(),
      NativeBridge.vaultSecurityStatus(),
    ]);
    if (!mounted) return;
    final raw = results[0] as Map?;
    final sec = results[1] as Map<String, dynamic>;
    final list = raw?['entries'];
    final locked = raw?['locked'] == true || sec['locked'] == true;
    final encrypted = raw?['encrypted'] == true || sec['encrypted'] == true;
    setState(() {
      _loading = false;
      _locked = locked;
      _encrypted = encrypted;
      _deviceSecure = sec['deviceSecure'] != false;
      _error = raw?['error'] is String ? raw!['error'] as String : null;
      _entries = [
        if (!locked && list is List) ...list.map(VaultEntry.fromMap).nonNulls,
      ];
    });
    _syncTotpTimer();
    if (locked) return;
    final pkgs = _entries.map((e) => e.packageName).where((p) => p.isNotEmpty).toSet().toList()..sort();
    final key = pkgs.join('\n');
    if (key != _labelKey) {
      _labelKey = key;
      unawaited(_resolveLabels(pkgs));
    }
  }

  Future<void> _unlockVault() async {
    if (_secBusy) return;
    setState(() => _secBusy = true);
    final code = await NativeBridge.vaultUnlock();
    if (!mounted) return;
    setState(() => _secBusy = false);
    if (code == 'ok') {
      await _reload();
    } else if (code == 'unavailable') {
      showGlassSnack(context, '请先在系统设置开启指纹或锁屏密码');
    } else if (code != 'cancelled') {
      showGlassSnack(context, '解锁失败：$code');
    }
  }

  Future<void> _toggleEncryption() async {
    final target = !_encrypted;
    if (target && !_deviceSecure) {
      showGlassSnack(context, '开启硬件加密前，请先在手机设置锁屏密码或指纹');
      return;
    }
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text(target ? '开启密码本硬件加密？' : '关闭密码本硬件加密？'),
        content: Text(
          target
              ? '开启后密码本将改用 Android Keystore 硬件密钥（AES-256-GCM）存储，读写或悬浮填入需先验证指纹/设备锁屏。'
              : '关闭后将验证一次身份，并恢复为标准本机文件存储（工具箱可随时零等待读取）。',
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: Text(target ? '开启加密' : '关闭加密')),
        ],
      ),
    );
    if (ok != true || !mounted) return;
    setState(() => _secBusy = true);
    final res = await NativeBridge.vaultSetEncrypted(target);
    if (!mounted) return;
    setState(() => _secBusy = false);
    if (res['r'] == 'ok') {
      showGlassSnack(context, target ? '已开启 Android Keystore 硬件加密' : '已切换为免锁存储');
      await _reload();
    } else {
      showGlassSnack(context, '切换失败：${res['r']}');
    }
  }

  Future<void> _resolveLabels(List<String> pkgs) async {
    final gen = ++_labelGen;
    final names = await NativeBridge.vaultAppLabels(pkgs);
    if (!mounted || gen != _labelGen) return;
    final applied = acceptVaultLabelResponse(
      responseGen: gen,
      currentGen: _labelGen,
      names: names,
      queryNow: _query,
    );
    if (!mounted || applied == null) return;
    setState(() => _asyncLabels = applied.names);
  }

  Future<void> _edit({VaultEntry? existing}) async {
    final saved = await showModalBottomSheet<bool>(
      context: context,
      isScrollControlled: true,
      useSafeArea: true,
      backgroundColor: Colors.transparent,
      builder: (_) => _VaultEditorSheet(
        existing: existing,
        initialPackage: existing?.cloneUid ??
            (widget.initialPackage.isNotEmpty ? widget.initialPackage : _currentPkg),
      ),
    );
    if (saved == true && mounted) await _reload();
  }

  Future<void> _delete(VaultEntry e) async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('删除这条账号？'),
        content: Text('「${e.label}」会从本机密码本里去掉，无法恢复。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('删除')),
        ],
      ),
    );
    if (ok != true) return;
    final r = await NativeBridge.vaultDelete(e.id);
    if (!mounted) return;
    if (r == 'ok') {
      await _reload();
    } else {
      showGlassSnack(context, '删除失败');
    }
  }

  Future<void> _copy(VaultEntry e, String which) async {
    final r = await NativeBridge.vaultCopy(e.id, which);
    if (!mounted) return;
    showGlassSnack(context, switch (r) {
      'copied_user' => '已复制账号',
      'copied_pass' => '已复制密码',
      'copied_totp' => '已复制 2FA 验证码',
      'empty' => switch (which) {
          'user' => '没有账号可复制',
          'totp' => '没有 2FA 密钥',
          _ => '没有密码可复制',
        },
      _ => '复制失败',
    });
  }

  @override
  Widget build(BuildContext context) {
    final tt = Theme.of(context).textTheme;
    final s = Theme.of(context).colorScheme;
    final store = context.watch<CloneStore>();
    final titles = <String, String>{
      for (final c in store.clones) 'w:${c.packageName}': c.customName,
      for (final c in store.clones) c.packageName: c.customName,
      for (final c in store.clones) c.uid: c.customName,
    };
    final syncAppNames = <String, List<String>>{};
    final cloneNames = <String, String>{};
    for (final c in store.clones) {
      final app = c.appName.trim();
      if (app.isNotEmpty) (syncAppNames[c.packageName] ??= []).add(app);
      final custom = c.customName.trim();
      if (custom.isNotEmpty) cloneNames[c.uid] = custom;
    }
    final filtered = filterVaultEntries(
      _entries,
      _query,
      syncAppNames: syncAppNames,
      asyncAppLabels: _asyncLabels,
      cloneNames: cloneNames,
    );
    final groups = groupVaultEntries(
      filtered,
      currentPackage: _currentPkg.isNotEmpty ? _currentPkg : widget.initialPackage,
      titles: titles,
    );

    return Scaffold(
      body: BlobBackground(
        child: SafeArea(
          child: Column(
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(8, 4, 16, 0),
                child: Row(children: [
                  IconButton(onPressed: () => Navigator.pop(context), icon: const Icon(Icons.arrow_back_rounded)),
                  Expanded(child: Text('密码本', style: tt.headlineMedium, maxLines: 1, overflow: TextOverflow.ellipsis)),
                  IconButton(
                    tooltip: _encrypted ? '硬件加密已开启（点按管理）' : '开启硬件加密锁',
                    onPressed: _secBusy ? null : _toggleEncryption,
                    icon: Icon(
                      _encrypted ? Icons.enhanced_encryption_rounded : Icons.no_encryption_gmailerrorred_rounded,
                      color: _encrypted ? s.primary : s.onSurfaceVariant,
                    ),
                  ),
                  const SizedBox(width: 4),
                  FilledButton.tonalIcon(
                    onPressed: _secBusy ? null : (_locked ? _unlockVault : () => _edit()),
                    icon: Icon(_locked ? Icons.lock_open_rounded : Icons.add_rounded),
                    label: Text(_locked ? '解锁' : '添加'),
                  ),
                ]),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(20, 4, 20, 8),
                child: Text(
                  '在这里管理账号和密码。分身里的工具箱只能查看、一键填入和复制，不再负责添加。',
                  style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant),
                ),
              ),
              const Padding(
                padding: EdgeInsets.fromLTRB(20, 0, 20, 10),
                child: A11yStatusBanner(),
              ),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 20),
                child: Glass(
                  radius: 18,
                  padding: const EdgeInsets.symmetric(horizontal: 12),
                  child: TextField(
                    controller: _search,
                    onChanged: (v) => setState(() => _query = v),
                    decoration: InputDecoration(
                      hintText: '搜索备注名、账号、应用或分身…',
                      border: InputBorder.none,
                      prefixIcon: const Icon(Icons.search_rounded),
                      suffixIcon: _query.isEmpty
                          ? null
                          : IconButton(
                              onPressed: () {
                                _search.clear();
                                setState(() => _query = '');
                              },
                              icon: const Icon(Icons.close_rounded),
                            ),
                    ),
                  ),
                ),
              ),
              Expanded(
                child: _loading
                    ? const Center(child: CircularProgressIndicator())
                    : _locked
                        ? Center(
                            child: Padding(
                              padding: const EdgeInsets.all(24),
                              child: Glass(
                                padding: const EdgeInsets.all(20),
                                child: Column(mainAxisSize: MainAxisSize.min, children: [
                                  Icon(Icons.lock_rounded, size: 46, color: s.primary),
                                  const SizedBox(height: 12),
                                  Text('密码本已硬件加密锁定', style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w700)),
                                  const SizedBox(height: 6),
                                  Text(
                                    '账号数据使用 Android Keystore AES-256-GCM 密文存储，请先验证指纹或设备锁屏解锁。',
                                    textAlign: TextAlign.center,
                                    style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
                                  ),
                                  const SizedBox(height: 16),
                                  FilledButton.icon(
                                    onPressed: _secBusy ? null : _unlockVault,
                                    icon: const Icon(Icons.fingerprint_rounded),
                                    label: const Text('解锁密码本'),
                                  ),
                                ]),
                              ),
                            ),
                          )
                        : RefreshIndicator(
                        onRefresh: _reload,
                        child: ListView(
                          physics: const AlwaysScrollableScrollPhysics(parent: BouncingScrollPhysics()),
                          padding: const EdgeInsets.fromLTRB(20, 12, 20, 40),
                          children: [
                            if (_error != null)
                              Padding(
                                padding: const EdgeInsets.only(bottom: 12),
                                child: Text(_error!, style: TextStyle(color: s.error)),
                              ),
                            if (groups.isEmpty)
                              Padding(
                                padding: const EdgeInsets.only(top: 48),
                                child: Column(children: [
                                  Icon(Icons.key_off_rounded, size: 48, color: s.onSurfaceVariant),
                                  const SizedBox(height: 12),
                                  Text(
                                    _query.isEmpty ? '还没有账号' : '没有匹配的账号',
                                    style: tt.titleMedium,
                                  ),
                                  const SizedBox(height: 8),
                                  Text(
                                    _query.isEmpty
                                        ? '点右上角「添加」，选择所属分身后保存。'
                                        : '试试别的关键字。',
                                    textAlign: TextAlign.center,
                                    style: tt.bodyMedium?.copyWith(color: s.onSurfaceVariant),
                                  ),
                                  if (_query.isEmpty) ...[
                                    const SizedBox(height: 16),
                                    FilledButton.icon(
                                      onPressed: () => _edit(),
                                      icon: const Icon(Icons.add_rounded),
                                      label: const Text('添加第一条'),
                                    ),
                                  ],
                                ]),
                              )
                            else
                              for (final g in groups) ...[
                                Padding(
                                  padding: const EdgeInsets.fromLTRB(4, 8, 4, 8),
                                  child: Row(children: [
                                    if (g.entries.isNotEmpty)
                                      AppIcon(
                                        packageName: g.entries.first.packageName,
                                        label: g.title,
                                        size: 28,
                                      ),
                                    const SizedBox(width: 10),
                                    Expanded(
                                      child: Text(
                                        g.current ? '当前分身 · ${g.title}' : g.title,
                                        style: tt.titleMedium,
                                      ),
                                    ),
                                  ]),
                                ),
                                Glass(
                                  padding: const EdgeInsets.symmetric(vertical: 4),
                                  child: Column(
                                    children: [
                                      for (final e in g.entries)
                                        _EntryTile(
                                          entry: e,
                                          epochSeconds: _totpEpochSec,
                                          onEdit: () => _edit(existing: e),
                                          onDelete: () => _delete(e),
                                          onCopyUser: () => _copy(e, 'user'),
                                          onCopyPass: () => _copy(e, 'pass'),
                                          onCopyTotp: () => _copy(e, 'totp'),
                                        ),
                                    ],
                                  ),
                                ),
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
}

class _EntryTile extends StatefulWidget {
  const _EntryTile({
    required this.entry,
    required this.epochSeconds,
    required this.onEdit,
    required this.onDelete,
    required this.onCopyUser,
    required this.onCopyPass,
    required this.onCopyTotp,
  });

  final VaultEntry entry;
  final int epochSeconds;
  final VoidCallback onEdit;
  final VoidCallback onDelete;
  final VoidCallback onCopyUser;
  final VoidCallback onCopyPass;
  final VoidCallback onCopyTotp;

  @override
  State<_EntryTile> createState() => _EntryTileState();
}

class _EntryTileState extends State<_EntryTile> {
  var _showPass = false;

  @override
  Widget build(BuildContext context) {
    final e = widget.entry;
    final s = Theme.of(context).colorScheme;
    final passText = e.password.isEmpty
        ? '未填写密码'
        : _showPass
            ? e.password
            : '•' * e.password.length.clamp(6, 12);
    final totpCode = e.totp.isEmpty ? null : TotpEngine.generateAtEpochSeconds(e.totp, widget.epochSeconds);
    return ListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
      title: Text(e.label, style: const TextStyle(fontWeight: FontWeight.w700)),
      subtitle: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(e.username.isEmpty ? '未填写账号' : e.username),
          const SizedBox(height: 2),
          Row(children: [
            Expanded(child: Text(passText, style: TextStyle(color: s.onSurfaceVariant, fontSize: 12))),
            TextButton(
              onPressed: e.password.isEmpty ? null : () => setState(() => _showPass = !_showPass),
              child: Text(_showPass ? '隐藏' : '显示'),
            ),
          ]),
          if (totpCode != null) ...[
            const SizedBox(height: 2),
            Row(children: [
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                decoration: BoxDecoration(
                  color: s.primaryContainer.withValues(alpha: 0.65),
                  borderRadius: BorderRadius.circular(10),
                ),
                child: Text(
                  TotpEngine.formatCode(totpCode.code),
                  style: TextStyle(
                    color: s.onPrimaryContainer,
                    fontWeight: FontWeight.w800,
                    fontFamily: 'monospace',
                    fontSize: 13,
                  ),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  '2FA · ${totpCode.remainingSeconds}s',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(
                    color: totpCode.remainingSeconds <= 5 ? s.error : s.onSurfaceVariant,
                    fontSize: 12,
                    fontWeight: FontWeight.w600,
                  ),
                ),
              ),
              TextButton(
                onPressed: widget.onCopyTotp,
                child: const Text('复制验证码'),
              ),
            ]),
          ],
          if (e.note.isNotEmpty)
            Text(e.note, style: TextStyle(color: s.onSurfaceVariant, fontSize: 12)),
        ],
      ),
      isThreeLine: true,
      trailing: PopupMenuButton<String>(
        onSelected: (v) {
          switch (v) {
            case 'copy_user':
              widget.onCopyUser();
            case 'copy_pass':
              widget.onCopyPass();
            case 'copy_totp':
              widget.onCopyTotp();
            case 'edit':
              widget.onEdit();
            case 'delete':
              widget.onDelete();
          }
        },
        itemBuilder: (_) => [
          const PopupMenuItem(value: 'copy_user', child: Text('复制账号')),
          const PopupMenuItem(value: 'copy_pass', child: Text('复制密码')),
          if (e.totp.isNotEmpty) const PopupMenuItem(value: 'copy_totp', child: Text('复制 2FA 验证码')),
          const PopupMenuItem(value: 'edit', child: Text('编辑')),
          const PopupMenuItem(value: 'delete', child: Text('删除')),
        ],
      ),
    );
  }
}

class _VaultEditorSheet extends StatefulWidget {
  const _VaultEditorSheet({this.existing, required this.initialPackage});

  final VaultEntry? existing;
  final String initialPackage;

  @override
  State<_VaultEditorSheet> createState() => _VaultEditorSheetState();
}

class _VaultEditorSheetState extends State<_VaultEditorSheet> {
  late final _label = TextEditingController(text: widget.existing?.label ?? '');
  late final _user = TextEditingController(text: widget.existing?.username ?? '');
  late final _pass = TextEditingController(text: widget.existing?.password ?? '');
  late final _totp = TextEditingController(text: widget.existing?.totp ?? '');
  late final _note = TextEditingController(text: widget.existing?.note ?? '');
  // initialPackage 可能是包名，也可能是实例 id（w:包名#N）
  late String _pkg = widget.existing?.packageName ??
      (widget.initialPackage.startsWith('w:') ? CloneApp.pkgOf(widget.initialPackage) : widget.initialPackage);
  late String _cloneUid = (widget.existing?.cloneUid.isNotEmpty ?? false)
      ? widget.existing!.cloneUid
      : widget.initialPackage.startsWith('w:')
          ? widget.initialPackage
          : (_pkg.isEmpty ? '' : CloneApp.uidFor(_pkg));
  var _obscure = true;
  var _busy = false;
  String? _sheetError;

  @override
  void dispose() {
    _label.dispose();
    _user.dispose();
    _pass.dispose();
    _totp.dispose();
    _note.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    if (_pkg.trim().isEmpty) {
      setState(() => _sheetError = '请选择所属分身');
      return;
    }
    final rawTotp = _totp.text.trim();
    if (rawTotp.isNotEmpty && TotpEngine.canonicalize(rawTotp) == null) {
      setState(() => _sheetError = '2FA 密钥格式不正确（支持 Base32 密钥或 otpauth:// 链接）');
      return;
    }
    setState(() {
      _busy = true;
      _sheetError = null;
    });
    final r = await NativeBridge.vaultUpsert({
      'id': widget.existing?.id ?? '',
      'pkg': _pkg.trim(),
      'clone': _cloneUid.isEmpty ? CloneApp.uidFor(_pkg.trim()) : _cloneUid,
      'label': _label.text.trim(),
      'user': _user.text.trim(),
      'pass': _pass.text,
      'totp': rawTotp,
      'note': _note.text.trim(),
    });
    if (!mounted) return;
    if (r == 'ok') {
      Navigator.pop(context, true);
      return;
    }
    final msg = switch (r) {
      null => '保存失败',
      _ => r == 'error' ? '保存失败' : r,
    };
    setState(() {
      _busy = false;
      _sheetError = msg;
    });
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final clones = context.watch<CloneStore>().clones;
    return GlassSheet(
      scrollable: false,
      padding: const EdgeInsets.fromLTRB(20, 12, 20, 20),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Flexible(
            child: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
              Center(
                child: Container(
                  width: 40,
                  height: 4,
                  margin: const EdgeInsets.only(bottom: 12),
                  decoration: BoxDecoration(
                    color: s.onSurfaceVariant.withValues(alpha: 0.35),
                    borderRadius: BorderRadius.circular(2),
                  ),
                ),
              ),
              Text(
                widget.existing == null ? '添加账号' : '编辑账号',
                style: Theme.of(context).textTheme.titleLarge?.copyWith(fontWeight: FontWeight.w800),
              ),
              const SizedBox(height: 4),
              Text(
                '保存在本机，方便工具箱一键填入。不设生物识别门禁。',
                style: Theme.of(context).textTheme.bodySmall?.copyWith(color: s.onSurfaceVariant),
              ),
              const SizedBox(height: 16),
              InputDecorator(
                decoration: const InputDecoration(
                  labelText: '所属分身',
                  prefixIcon: Icon(Icons.apps_rounded),
                  border: OutlineInputBorder(),
                ),
                child: DropdownButtonHideUnderline(
                  child: DropdownButton<String>(
                    isExpanded: true,
                    value: clones.any((c) => c.uid == _cloneUid)
                        ? _cloneUid
                        : (_pkg.isEmpty ? null : '?$_pkg'),
                    hint: const Text('选择分身'),
                    items: [
                      for (final c in clones)
                        DropdownMenuItem(
                          value: c.uid,
                          child: Row(children: [
                            AppIcon(packageName: c.packageName, label: c.customName, size: 28),
                            const SizedBox(width: 10),
                            Expanded(child: Text(c.customName, overflow: TextOverflow.ellipsis)),
                          ]),
                        ),
                      if (_pkg.isNotEmpty && clones.every((c) => c.uid != _cloneUid))
                        DropdownMenuItem(value: '?$_pkg', child: Text(_pkg)),
                    ],
                    onChanged: (v) {
                      if (v == null) return;
                      if (v.startsWith('?')) return;
                      setState(() {
                        _cloneUid = v;
                        _pkg = CloneApp.pkgOf(v);
                      });
                    },
                  ),
                ),
              ),
              const SizedBox(height: 12),
              TextField(
                controller: _label,
                decoration: const InputDecoration(
                  labelText: '备注名',
                  hintText: '例如主号、学号登录',
                  prefixIcon: Icon(Icons.badge_outlined),
                  border: OutlineInputBorder(),
                ),
                textInputAction: TextInputAction.next,
              ),
              const SizedBox(height: 12),
              TextField(
                controller: _user,
                decoration: const InputDecoration(
                  labelText: '账号',
                  hintText: '用户名 / 手机 / 学号',
                  prefixIcon: Icon(Icons.person_outline_rounded),
                  border: OutlineInputBorder(),
                ),
                textInputAction: TextInputAction.next,
              ),
              const SizedBox(height: 12),
              TextField(
                controller: _pass,
                obscureText: _obscure,
                decoration: InputDecoration(
                  labelText: '密码',
                  prefixIcon: const Icon(Icons.lock_outline_rounded),
                  border: const OutlineInputBorder(),
                  suffixIcon: IconButton(
                    onPressed: () => setState(() => _obscure = !_obscure),
                    icon: Icon(_obscure ? Icons.visibility_rounded : Icons.visibility_off_rounded),
                  ),
                ),
              ),
              const SizedBox(height: 12),
              TextField(
                controller: _totp,
                onChanged: (_) => setState(() {}),
                decoration: const InputDecoration(
                  labelText: '2FA 动态码密钥（可选）',
                  hintText: '粘贴 Base32 密钥或 otpauth:// 链接',
                  prefixIcon: Icon(Icons.verified_user_outlined),
                  border: OutlineInputBorder(),
                ),
                textInputAction: TextInputAction.next,
              ),
              if (_totp.text.trim().isNotEmpty) ...[
                const SizedBox(height: 6),
                Builder(builder: (_) {
                  final preview = TotpEngine.generate(_totp.text.trim());
                  if (preview == null) {
                    return Text(
                      '密钥格式无效：请输入 Base32（A–Z、2–7）或 otpauth://totp/... 链接',
                      style: TextStyle(color: s.error, fontSize: 12),
                    );
                  }
                  return Text(
                    '预览动态码：${TotpEngine.formatCode(preview.code)}（剩余 ${preview.remainingSeconds}s）',
                    style: TextStyle(color: s.primary, fontSize: 12, fontWeight: FontWeight.w600),
                  );
                }),
              ],
              const SizedBox(height: 12),
              TextField(
                controller: _note,
                decoration: const InputDecoration(
                  labelText: '备注（可选）',
                  prefixIcon: Icon(Icons.notes_rounded),
                  border: OutlineInputBorder(),
                ),
                minLines: 1,
                maxLines: 2,
              ),
                  ],
                ),
              ),
            ),
            if (_sheetError != null) ...[
              const SizedBox(height: 10),
              Container(
                width: double.infinity,
                padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                decoration: BoxDecoration(
                  color: Theme.of(context).colorScheme.errorContainer,
                  borderRadius: BorderRadius.circular(12),
                ),
                child: Text(
                  _sheetError!,
                  style: TextStyle(
                    color: Theme.of(context).colorScheme.onErrorContainer,
                    fontSize: 13,
                  ),
                ),
              ),
            ],
            const SizedBox(height: 16),
            Row(children: [
              Expanded(
                child: OutlinedButton(
                  onPressed: _busy ? null : () => Navigator.pop(context, false),
                  child: const Text('取消'),
                ),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: FilledButton(
                  onPressed: _busy ? null : _save,
                  child: _busy
                      ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Text('保存'),
                ),
              ),
            ]),
        ],
      ),
    );
  }
}

/// 打开密码本页的统一入口。
Future<void> openVaultScreen(
  BuildContext context, {
  String initialPackage = '',
  bool openEditor = false,
}) {
  return Navigator.of(context).push(
    CupertinoPageRoute(
      builder: (_) => VaultScreen(initialPackage: initialPackage, openEditor: openEditor),
    ),
  );
}
