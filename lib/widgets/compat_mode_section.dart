import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:provider/provider.dart';

import '../models/clone_app.dart';
import '../screens/shizuku_clone_screen.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../state/clone_store.dart';
import 'section_tile.dart';

/// 单分身稳定性与兼容设置：极简兼容模式、通用系统服务守卫、窗口边距干预、自救提示与 Shizuku 原生引擎引导。
class CompatModeSection extends StatefulWidget {
  const CompatModeSection({super.key, required this.clone, this.onCompatChanged});

  final CloneApp clone;
  final VoidCallback? onCompatChanged;

  @override
  State<CompatModeSection> createState() => _CompatModeSectionState();
}

class _CompatModeSectionState extends State<CompatModeSection> {
  bool _compatMode = false;
  bool _universalBinderGuard = true;
  bool _skipWindowInsets = false;
  bool _autoRescued = false;
  bool _recommendShizuku = false;
  bool _fromCloudRule = false;
  String _cloudNote = '';
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void didUpdateWidget(CompatModeSection oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (oldWidget.clone.uid != widget.clone.uid) _load();
  }

  Future<void> _load() async {
    final loadingUid = widget.clone.uid;
    final m = await NativeBridge.getCloneCompatMode(
      widget.clone.packageName,
      userId: widget.clone.userId,
    );
    if (!mounted || widget.clone.uid != loadingUid) return;
    setState(() {
      _compatMode = m['compatMode'] == true;
      _universalBinderGuard = m['universalBinderGuard'] != false;
      _skipWindowInsets = m['skipWindowInsets'] == true;
      _autoRescued = m['autoRescued'] == true;
      _recommendShizuku = m['recommendShizuku'] == true;
      _fromCloudRule = m['fromCloudRule'] == true;
      _cloudNote = (m['cloudNote']?.toString() ?? '').trim();
    });
  }

  Future<void> _dismissCrashBanner() async {
    if (_busy) return;
    setState(() => _busy = true);
    await NativeBridge.clearCloneCrashGuard(
      widget.clone.packageName,
      userId: widget.clone.userId,
    );
    if (!mounted) return;
    setState(() {
      _busy = false;
      _autoRescued = false;
      _recommendShizuku = false;
    });
  }

  Future<void> _save({
    bool? compatMode,
    bool? universalBinderGuard,
    bool? skipWindowInsets,
  }) async {
    if (_busy) return;
    final nextCompat = compatMode ?? _compatMode;
    final nextGuard = universalBinderGuard ?? _universalBinderGuard;
    final nextInsets = skipWindowInsets ?? _skipWindowInsets;
    setState(() => _busy = true);
    final res = await NativeBridge.setCloneCompatMode(
      pkg: widget.clone.packageName,
      userId: widget.clone.userId,
      compatMode: nextCompat,
      universalBinderGuard: nextGuard,
      skipWindowInsets: nextInsets,
    );
    if (res['r'] == 'ok' && compatMode == false && (_autoRescued || _recommendShizuku)) {
      await NativeBridge.clearCloneCrashGuard(
        widget.clone.packageName,
        userId: widget.clone.userId,
      );
    }
    if (!mounted) return;
    setState(() {
      _busy = false;
      if (res['r'] == 'ok') {
        _compatMode = res['compatMode'] == true;
        _universalBinderGuard = res['universalBinderGuard'] != false;
        _skipWindowInsets = res['skipWindowInsets'] == true;
        _fromCloudRule = false;
        if (compatMode == false) {
          _autoRescued = false;
          _recommendShizuku = false;
        }
      }
    });
    if (res['r'] == 'ok') {
      widget.onCompatChanged?.call();
      final running = context.read<CloneStore>().isRunning(widget.clone.uid);
      if (compatMode != null) {
        if (nextCompat) {
          showGlassSnack(
            context,
            running ? '已开启极简兼容模式，强杀并重开分身立即生效' : '已开启极简兼容模式，下次启动分身生效',
          );
        } else {
          showGlassSnack(
            context,
            running ? '已恢复完整沙盒模式，强杀并重开分身生效' : '已恢复完整沙盒模式',
          );
        }
      } else if (universalBinderGuard != null) {
        showGlassSnack(context, nextGuard ? '已开启通用系统服务守卫' : '已关闭通用系统服务守卫');
      } else if (skipWindowInsets != null) {
        showGlassSnack(context, nextInsets ? '已关闭窗口边距干预，重开分身生效' : '已恢复窗口边距自动适配');
      }
    } else {
      showGlassSnack(context, res['detail']?.toString() ?? '兼容设置保存失败');
    }
  }

  Widget? _buildBanner(BuildContext context) {
    final showGuardBanner = _recommendShizuku || _autoRescued;
    if (!showGuardBanner && _cloudNote.isEmpty) return null;

    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final isAlert = _recommendShizuku || _autoRescued;
    final accent = _recommendShizuku ? s.error : s.primary;
    final bg = _recommendShizuku
        ? s.errorContainer.withValues(alpha: 0.55)
        : s.primaryContainer.withValues(alpha: 0.45);

    final baseText = _recommendShizuku
        ? '虚拟引擎连续异常，建议改用 Shizuku 原生极稳引擎'
        : _autoRescued
            ? '检测到连续启动异常，已自动为你开启极简兼容模式'
            : (_fromCloudRule ? '已匹配云端兼容建议：$_cloudNote' : '云端兼容提示：$_cloudNote');
    final text = (isAlert && _cloudNote.isNotEmpty) ? '$baseText · $_cloudNote' : baseText;

    return Padding(
      padding: const EdgeInsets.fromLTRB(12, 8, 12, 4),
      child: Container(
        width: double.infinity,
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
        decoration: BoxDecoration(
          color: bg,
          borderRadius: BorderRadius.circular(16),
          border: Border.all(color: accent.withValues(alpha: 0.28)),
        ),
        child: Row(
          crossAxisAlignment: CrossAxisAlignment.center,
          children: [
            Icon(
              _recommendShizuku ? Icons.warning_amber_rounded : Icons.auto_fix_high_rounded,
              size: 18,
              color: accent,
            ),
            const SizedBox(width: 8),
            Expanded(
              child: Text(
                text,
                style: tt.bodySmall?.copyWith(color: s.onSurface, height: 1.35),
              ),
            ),
            if (showGuardBanner)
              TextButton(
                style: TextButton.styleFrom(
                  padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                  minimumSize: Size.zero,
                  tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                ),
                onPressed: _busy ? null : _dismissCrashBanner,
                child: const Text('知道了'),
              ),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final store = context.watch<CloneStore>();
    if (!store.engineAvailable) return const SizedBox.shrink();

    final banner = _buildBanner(context);

    return SectionCard(
      title: '稳定性与兼容',
      children: [
        ?banner,
        GlassTile(
          icon: Icons.shield_outlined,
          title: '极简兼容模式',
          subtitle: '遇到闪退、白屏、卡顿或排版异常时开启：暂停自动宏、视图桥、窗口边距与附加定位/隐私钩子（重启分身生效）',
          trailing: Switch(
            value: _compatMode,
            onChanged: _busy ? null : (v) => _save(compatMode: v),
          ),
        ),
        GlassTile(
          icon: Icons.verified_user_outlined,
          title: '通用系统服务守卫',
          subtitle: '自动修正未适配系统服务的包名与身份校验，减少高版本系统闪退',
          trailing: Switch(
            value: _universalBinderGuard,
            onChanged: _busy ? null : (v) => _save(universalBinderGuard: v),
          ),
        ),
        GlassTile(
          icon: Icons.crop_free_rounded,
          title: '关闭窗口边距干预',
          subtitle: _compatMode ? '极简兼容模式已自动关闭窗口边距干预' : '页面顶部多出黑边或全面屏布局错位时单独开启',
          trailing: Switch(
            value: _compatMode ? true : _skipWindowInsets,
            onChanged: (_busy || _compatMode) ? null : (v) => _save(skipWindowInsets: v),
          ),
        ),
        GlassTile(
          icon: Icons.bolt_rounded,
          title: '改用 Shizuku 原生极稳引擎',
          subtitle: '若此应用在虚拟沙盒中仍闪退或触发风控，使用系统原生多用户近乎零故障',
          trailing: const Icon(Icons.chevron_right_rounded),
          onTap: () => Navigator.of(context).push(
            CupertinoPageRoute(builder: (_) => const ShizukuCloneScreen()),
          ),
        ),
      ],
    );
  }
}
