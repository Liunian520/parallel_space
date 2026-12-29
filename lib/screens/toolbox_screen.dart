import 'package:flutter/cupertino.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:provider/provider.dart';

import '../services/clone_actions.dart';
import '../services/a11y_jump.dart';
import '../services/native_bridge.dart';
import '../state/settings_store.dart';
import '../widgets/blob_background.dart';
import '../widgets/section_tile.dart';
import 'compat_screen.dart';
import 'shizuku_clone_screen.dart';
import 'vault_screen.dart';

String _openMessage(String raw) {
  final code = NativeBridge.compatOpenCode(raw);
  final hint = NativeBridge.compatOpenHint(raw);
  return switch (code) {
    'rom' => '已打开厂商设置',
    'details' => '已打开应用详情',
    'settings' => '已打开系统设置',
    'ok' || 'requested' => '已跳转',
    'error' => hint.isEmpty ? '没有打开权限页' : hint,
    _ => '已尝试打开',
  };
}

Future<void> openPermissionPage(BuildContext context, String id) async {
  // 等一帧，避免对话框刚关掉时 HyperOS 把 startActivity 吞掉
  await Future<void>.delayed(const Duration(milliseconds: 80));
  if (!context.mounted) return;
  final r = await NativeBridge.compatOpen(id);
  if (!context.mounted) return;
  showGlassSnack(context, _openMessage(r));
}

/// 打开或关闭分身里的悬浮小窗，并在缺少悬浮窗权限时带去系统页面。
Future<void> applyToolboxEnabled(BuildContext context, bool on) async {
  context.read<SettingsStore>().set((s) => s.toolboxOverlay = on);
  await NativeBridge.setToolboxEnabled(on);
  if (!on || !context.mounted) return;
  final granted = await NativeBridge.overlayGranted();
  if (granted != false || !context.mounted) return;
  final go = await showDialog<bool>(
    context: context,
    builder: (ctx) => AlertDialog(
      title: const Text('需要悬浮窗权限'),
      content: const Text('分身运行时，工具箱要显示在其他应用上层。接下来会打开系统的悬浮窗权限页。各厂商的页面不一样，打不开时会提示手动路径。'),
      actions: [
        TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('稍后')),
        FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('去开启')),
      ],
    ),
  );
  if (go == true && context.mounted) await openPermissionPage(context, 'overlay');
}

/// 设置悬浮工具箱是否仅在分身应用内显示，并立即同步到原生服务。
Future<void> applyToolboxOnlyInClone(BuildContext context, bool onlyInClone) async {
  context.read<SettingsStore>().set((s) => s.toolboxOnlyInClone = onlyInClone);
  await NativeBridge.setToolboxOnlyInClone(onlyInClone);
}

/// 一次性引导开启无障碍服务。
Future<void> maybeShowA11yGuide(BuildContext context) async {
  final seen = await NativeBridge.a11yGuideSeen();
  if (seen || !context.mounted) return;
  final on = await NativeBridge.compatReport();
  // 粗略：报告里 accessibility 已 ok 就不再提示
  final items = on?['items'];
  if (items is List) {
    for (final raw in items) {
      if (raw is Map && raw['id'] == 'accessibility' && raw['status'] == 'ok') {
        await NativeBridge.a11yGuideMark();
        return;
      }
    }
  }
  if (!context.mounted) return;
  final go = await showDialog<bool>(
    context: context,
    builder: (ctx) => AlertDialog(
      title: const Text('开启一键填入'),
      content: const Text(
        '打开「Alter Ego」无障碍服务后，点「一键填入」会自动写入当前登录框的账号和密码。\n\n'
        '我们不会记录按键，也不会保存你在其他应用里输入的内容，只在你点填入时读取当前窗口。\n\n'
        '部分应用（游戏、银行、使用私有控件或加固的登录页）可能填不进去，这时可以用「复制账号 / 复制密码」后长按粘贴。',
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('稍后')),
        FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('去开启')),
      ],
    ),
  );
  await NativeBridge.a11yGuideMark();
  if (go == true && context.mounted) await openAccessibilitySmart(context);
}

class ToolboxScreen extends StatefulWidget {
  const ToolboxScreen({super.key});

  @override
  State<ToolboxScreen> createState() => _ToolboxScreenState();
}

class _ToolboxScreenState extends State<ToolboxScreen> with WidgetsBindingObserver {
  bool? _overlay;
  bool? _a11y;
  bool _a11yRestricted = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refreshPerms();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) maybeShowA11yGuide(context);
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) _onResumed();
  }

  Future<void> _refreshPerms() async {
    final o = await NativeBridge.overlayGranted();
    final st = await loadA11yState();
    if (!mounted) return;
    setState(() {
      _overlay = o;
      _a11y = st == A11yState.on;
      _a11yRestricted = st == A11yState.restricted;
    });
  }

  Future<void> _onResumed() async {
    await _refreshPerms();
    if (!mounted) return;
    final settings = context.read<SettingsStore>();
    await NativeBridge.setToolboxOnlyInClone(settings.toolboxOnlyInClone);
    if (settings.toolboxOverlay && _overlay == true) {
      await NativeBridge.setToolboxEnabled(true);
    }
  }

  @override
  Widget build(BuildContext context) {
    final st = context.watch<SettingsStore>();
    final tt = Theme.of(context).textTheme;
    return Scaffold(
      body: BlobBackground(
        child: SafeArea(
          child: ListView(
            physics: const BouncingScrollPhysics(),
            padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
            children: [
              Row(children: [
                IconButton(onPressed: () => Navigator.pop(context), icon: const Icon(Icons.arrow_back_rounded)),
                Text('工具箱', style: tt.headlineMedium),
              ]),
              const Padding(
                padding: EdgeInsets.fromLTRB(4, 8, 4, 0),
                child: Text('分身应用在前台时，屏幕上会出现一个可拖动、可收起的小窗，闲置或收起后会自动吸附并贴边收纳到屏幕侧边，点侧边把手或拖出即可展开。可打开密码本进行一键填入和复制；添加账号请到 App 密码本页。'),
              ),
              SectionCard(title: '悬浮小窗', children: [
                GlassTile(
                  icon: Icons.picture_in_picture_alt_rounded,
                  title: '分身运行时显示',
                  subtitle: '关闭后，打开分身不会再出现小窗',
                  trailing: Switch(
                    value: st.toolboxOverlay,
                    onChanged: (v) async {
                      await applyToolboxEnabled(context, v);
                      await _refreshPerms();
                    },
                  ),
                ),
                GlassTile(
                  icon: Icons.layers_rounded,
                  title: '悬浮窗权限',
                  subtitle: _overlay == true
                      ? '已允许'
                      : '小米、华为、荣耀、OPPO、vivo、三星、魅族和 Pixel 会各自跳到对应页面',
                  onTap: () async {
                    await openPermissionPage(context, 'overlay');
                    await _refreshPerms();
                  },
                ),
                GlassTile(
                  icon: Icons.accessibility_new_rounded,
                  title: '无障碍填入',
                  subtitle: _a11y == true
                      ? '● 已开启，可作为特殊页面或工作资料的一键填入兜底'
                      : _a11yRestricted
                          ? '● 未开启（虚拟分身已支持免无障碍直填）：如需兜底，需先「允许受限制的设置」'
                          : '● 未开启（虚拟分身已支持免无障碍直填）：可选开启用于特殊页面或工作资料兜底',
                  trailing: Container(
                    width: 10,
                    height: 10,
                    decoration: BoxDecoration(
                      color: _a11y == true ? Colors.green : Colors.orange,
                      shape: BoxShape.circle,
                    ),
                  ),
                  onTap: () async {
                    await openAccessibilitySmart(context);
                    await _refreshPerms();
                  },
                ),
              ]),
              SectionCard(title: '工具箱显示范围', children: [
                Padding(
                  padding: const EdgeInsets.fromLTRB(16, 12, 16, 4),
                  child: SizedBox(
                    width: double.infinity,
                    child: SegmentedButton<bool>(
                      showSelectedIcon: false,
                      style: const ButtonStyle(visualDensity: VisualDensity.compact),
                      segments: const [
                        ButtonSegment<bool>(
                          value: true,
                          label: FittedBox(fit: BoxFit.scaleDown, child: Text('仅分身内显示')),
                        ),
                        ButtonSegment<bool>(
                          value: false,
                          label: FittedBox(fit: BoxFit.scaleDown, child: Text('切出后仍保留')),
                        ),
                      ],
                      selected: {st.toolboxOnlyInClone},
                      onSelectionChanged: (sel) => applyToolboxOnlyInClone(context, sel.first),
                    ),
                  ),
                ),
                GlassTile(
                  icon: Icons.visibility_outlined,
                  title: '仅在分身应用内显示',
                  subtitle: st.toolboxOnlyInClone
                      ? '离开分身应用后自动隐藏悬浮窗，回到分身立即显示'
                      : '切到桌面或其他应用时也保留悬浮窗，方便跨应用使用',
                  trailing: Switch(
                    value: st.toolboxOnlyInClone,
                    onChanged: (v) => applyToolboxOnlyInClone(context, v),
                  ),
                  onTap: () => applyToolboxOnlyInClone(context, !st.toolboxOnlyInClone),
                ),
              ]),
              const _A11yPermanentCard(),
              SectionCard(title: '密码本', children: [
                GlassTile(
                  icon: Icons.key_rounded,
                  title: '打开密码本',
                  subtitle: '在 App 里添加和管理账号；工具箱只负责填入和复制',
                  onTap: () => openVaultScreen(context),
                ),
              ]),
              SectionCard(title: '权限状态', children: [
                GlassTile(
                  icon: Icons.phonelink_setup_rounded,
                  title: '机型适配检查',
                  subtitle: '区分能读到的结果和需要自己确认的项',
                  onTap: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const CompatScreen())),
                ),
              ]),
              SectionCard(title: '诊断', children: [
                GlassTile(
                  icon: Icons.bug_report_rounded,
                  title: '工具箱诊断日志',
                  subtitle: '悬浮窗消失或崩溃时，可查看、复制或分享最近日志',
                  onTap: () => Navigator.of(context).push(
                    MaterialPageRoute(builder: (_) => const ToolboxCrashLogScreen()),
                  ),
                ),
              ]),
            ],
          ),
        ),
      ),
    );
  }
}


class ToolboxCrashLogScreen extends StatefulWidget {
  const ToolboxCrashLogScreen({super.key});

  @override
  State<ToolboxCrashLogScreen> createState() => _ToolboxCrashLogScreenState();
}

class _ToolboxCrashLogScreenState extends State<ToolboxCrashLogScreen> {
  String _log = '加载中…';
  bool _busy = false;

  @override
  void initState() {
    super.initState();
    _reload();
  }

  Future<void> _reload() async {
    final text = await NativeBridge.toolboxCrashLog();
    if (!mounted) return;
    setState(() => _log = text);
  }

  Future<void> _copy() async {
    await Clipboard.setData(ClipboardData(text: _log));
    if (!mounted) return;
    showGlassSnack(context, '已复制日志');
  }

  /// 最近 50 条日志（按 `---` 分隔的条目；无分隔符时按行）。
  Future<void> _copyRecent() async {
    await Clipboard.setData(ClipboardData(text: recentLogEntries(_log, 50)));
    if (!mounted) return;
    showGlassSnack(context, '已复制最近 50 行');
  }

  Future<void> _share() async {
    setState(() => _busy = true);
    final r = await NativeBridge.toolboxCrashLogShare();
    if (!mounted) return;
    setState(() => _busy = false);
    if (r != 'ok') showGlassSnack(context, '分享失败');
  }

  Future<void> _clear() async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('清空日志？'),
        content: const Text('只清除本机上的工具箱诊断日志，不影响密码本。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('清空')),
        ],
      ),
    );
    if (ok != true) return;
    final r = await NativeBridge.toolboxCrashLogClear();
    await _reload();
    if (!mounted) return;
    showGlassSnack(context, r == 'ok' ? '已清空' : '清空失败：$r');
  }

  @override
  Widget build(BuildContext context) {
    final tt = Theme.of(context).textTheme;
    return Scaffold(
      body: BlobBackground(
        child: SafeArea(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Padding(
                padding: const EdgeInsets.fromLTRB(8, 4, 8, 0),
                child: Row(children: [
                  IconButton(onPressed: () => Navigator.pop(context), icon: const Icon(Icons.arrow_back_rounded)),
                  Expanded(child: Text('工具箱诊断日志', style: tt.headlineMedium)),
                  IconButton(onPressed: _busy ? null : _reload, icon: const Icon(Icons.refresh_rounded)),
                ]),
              ),
              Padding(
                padding: const EdgeInsets.fromLTRB(20, 4, 20, 8),
                child: Text(
                  '记录悬浮窗启动、看门狗重挂、addView 失败和未捕获异常。下次小球消失时把这里的内容发我即可定位。',
                  style: tt.bodySmall,
                ),
              ),
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: 12),
                child: Wrap(spacing: 8, runSpacing: 8, children: [
                  FilledButton.tonalIcon(onPressed: _busy ? null : _copy, icon: const Icon(Icons.copy_rounded), label: const Text('复制全部')),
                  FilledButton.icon(onPressed: _busy ? null : _copyRecent, icon: const Icon(Icons.content_paste_rounded), label: const Text('复制最近 50 行')),
                  FilledButton.tonalIcon(onPressed: _busy ? null : _share, icon: const Icon(Icons.share_rounded), label: const Text('分享')),
                  FilledButton.tonalIcon(onPressed: _busy ? null : _clear, icon: const Icon(Icons.delete_outline_rounded), label: const Text('清空')),
                ]),
              ),
              const SizedBox(height: 8),
              Expanded(
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(16, 0, 16, 24),
                  child: DecoratedBox(
                    decoration: BoxDecoration(
                      color: Theme.of(context).colorScheme.surface.withValues(alpha: 0.72),
                      borderRadius: BorderRadius.circular(16),
                    ),
                    child: SingleChildScrollView(
                      padding: const EdgeInsets.all(14),
                      child: SelectableText(_log, style: tt.bodySmall?.copyWith(fontFamily: 'monospace')),
                    ),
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


/// 取日志末尾 [n] 条：条目以 `\n---\n` 分隔，否则按行。
String recentLogEntries(String log, int n) {
  final s = log.trim();
  if (s.isEmpty) return '';
  final parts = s.contains('\n---') ? s.split(RegExp(r'\n---\n?')) : s.split('\n');
  final kept = parts.where((e) => e.trim().isNotEmpty).toList();
  final tail = kept.length > n ? kept.sublist(kept.length - n) : kept;
  return tail.map((e) => e.trim()).join('\n');
}


/// 1.3.27：无障碍常驻模式。授权一次 WRITE_SECURE_SETTINGS 后，被系统关掉会自动重开。
class _A11yPermanentCard extends StatefulWidget {
  const _A11yPermanentCard();
  @override
  State<_A11yPermanentCard> createState() => _A11yPermanentCardState();
}

class _A11yPermanentCardState extends State<_A11yPermanentCard> {
  Map<String, dynamic> _s = const {};
  late final void Function(String) _shizukuCb;

  @override
  void initState() {
    super.initState();
    _shizukuCb = (r) {
      _toast(r == 'ok' ? '已开启常驻模式' : r == 'denied' ? 'Shizuku 授权被拒绝' : '失败：$r');
      _load();
    };
    NativeBridge.onShizukuResult = _shizukuCb;
    _load();
  }

  @override
  void dispose() {
    if (identical(NativeBridge.onShizukuResult, _shizukuCb)) {
      NativeBridge.onShizukuResult = null;
    }
    super.dispose();
  }

  Future<void> _load() async {
    final s = await NativeBridge.a11yKeepStatus();
    if (mounted) setState(() => _s = s);
  }

  void _toast(String m) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(m)));
  }

  @override
  Widget build(BuildContext context) {
    final permanent = _s['permanent'] == true;
    final adb = (_s['adb'] ?? 'adb shell pm grant com.parallelspace.parallel_space android.permission.WRITE_SECURE_SETTINGS').toString();
    final wirelessConnected = _s['wirelessAdbConnected'] == true;
    final wirelessPaired = _s['wirelessAdbPaired'] == true;
    final shizukuRunning = _s['shizukuRunning'] == true;
    final shizukuSub = wirelessConnected
        ? '内置无线调试已连接，点一下即可完成授权（免装 Shizuku）'
        : wirelessPaired
            ? '内置无线调试已配对，点一下自动重连并开启常驻'
            : shizukuRunning
                ? 'Shizuku 已运行，点一下授权即可'
                : '点此使用「内置无线调试」一键激活（无需安装 Shizuku / 电脑）';
    return SectionCard(title: '无障碍常驻（推荐，一次设置）', children: [
      GlassTile(
        icon: permanent ? Icons.verified_rounded : Icons.shield_outlined,
        title: permanent ? '已开启常驻：被系统关掉会自动重新打开' : '未开启常驻：无障碍被系统关掉后需手动重开',
        subtitle: '开启后，打开 App、开机、启动工具箱时都会自动恢复无障碍',
      ),
      if (!permanent) ...[
        GlassTile(
          icon: Icons.bolt_rounded,
          title: '① 内置无线调试 / Shizuku 一键开启（免电脑）',
          subtitle: shizukuSub,
          onTap: () async {
            if (!wirelessConnected && !wirelessPaired && !shizukuRunning) {
              await Navigator.of(context).push(
                CupertinoPageRoute(builder: (_) => const ShizukuCloneScreen()),
              );
              await _load();
              return;
            }
            final r = await NativeBridge.a11yGrantShizuku();
            switch (r) {
              case 'ok':
                _toast('已开启常驻模式');
                break;
              case 'requested':
                _toast('请在弹窗里允许 Alter Ego 使用 Shizuku');
                break;
              case 'not_installed':
              case 'not_running':
                _toast('请先在「原生极稳引擎」完成无线调试配对或启动 Shizuku');
                break;
              default:
                _toast('失败：$r');
            }
            await _load();
          },
        ),
        GlassTile(
          icon: Icons.admin_panel_settings_rounded,
          title: '② 已 Root：一键开启',
          subtitle: _s['root'] == true ? '检测到 su，点一下并在 Root 管理器里允许' : '未检测到 Root，可跳过',
          onTap: () async {
            final r = await NativeBridge.a11yGrantRoot();
            _toast(r == 'ok' ? '已开启常驻模式' : '失败：$r');
            await _load();
          },
        ),
        GlassTile(
          icon: Icons.computer_rounded,
          title: '③ 电脑 adb（点此复制命令）',
          subtitle: adb,
          onTap: () async {
            await Clipboard.setData(ClipboardData(text: adb));
            _toast('已复制，手机连电脑开 USB 调试后在终端运行');
          },
        ),
      ],
    ]);
  }
}
