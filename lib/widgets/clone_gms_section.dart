import 'package:flutter/material.dart';

import '../models/clone_app.dart';
import '../services/native_bridge.dart';
import 'section_tile.dart';

class CloneGmsSection extends StatefulWidget {
  const CloneGmsSection({super.key, required this.clone});

  final CloneApp clone;

  @override
  State<CloneGmsSection> createState() => _CloneGmsSectionState();
}

class _CloneGmsSectionState extends State<CloneGmsSection> {
  Map<String, dynamic>? _status;
  bool _busy = true;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load({bool install = false}) async {
    final result = await NativeBridge.virtualGms(
      widget.clone.packageName,
      userId: widget.clone.userId,
      install: install,
    );
    if (!mounted) return;
    setState(() {
      _status = result;
      _busy = false;
    });
  }

  Future<void> _install() async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('为分身空间安装 Google 服务？'),
        content: const Text('使用本机已安装的 Google 组件，不下载 APK。同一虚拟空间的分身共用这些组件；不会修改手机个人空间或其他虚拟空间。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('安装')),
        ],
      ),
    );
    if (!mounted || confirmed != true) return;
    setState(() => _busy = true);
    await _load(install: true);
  }

  @override
  Widget build(BuildContext context) {
    final code = _status?['r'];
    final detail = _status?['detail'];
    final subtitle = _busy
        ? '正在检查 Google 组件…'
        : switch (code) {
            'installed' => '组件已安装。请退出并重新打开分身；Google 登录及服务能否使用取决于应用。',
            'available' => '可从本机安装。只影响此分身所在的虚拟空间。',
            'missing_host' => '本机缺少或停用了所需 Google 组件：$detail',
            'install_failed' => '未完成安装：$detail。已安装的组件会保留。',
            _ => '无法读取此分身的 Google 服务状态。',
          };
    return SectionCard(title: 'Google 移动服务', children: [
      GlassTile(
        icon: Icons.extension_outlined,
        title: 'Google Play 服务（GMS）',
        subtitle: subtitle,
        trailing: !_busy && (code == 'available' || code == 'install_failed')
            ? TextButton(onPressed: _install, child: Text(code == 'available' ? '安装' : '重试'))
            : null,
      ),
    ]);
  }
}
