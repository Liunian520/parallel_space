import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/main.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/screens/add_clone_screen.dart';
import 'package:parallel_space/screens/sandbox_automation_screen.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/widgets/clone_card.dart';
import 'package:parallel_space/widgets/env_notification_section.dart';
import 'package:parallel_space/widgets/section_tile.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'fake_native.dart';

Future<SharedPreferences> _freshPrefs([Map<String, Object> initial = const {}]) async {
  SharedPreferences.setMockInitialValues(initial);
  return SharedPreferences.getInstance();
}

Future<void> _pumpFrames(WidgetTester t, [int count = 20]) async {
  for (var i = 0; i < count; i++) {
    await t.pump(const Duration(milliseconds: 40));
  }
}

void _setScreen(WidgetTester t, Size logical, {double textScale = 1.0}) {
  t.view.devicePixelRatio = 2;
  t.view.physicalSize = logical * 2;
  t.platformDispatcher.textScaleFactorTestValue = textScale;
  addTearDown(t.view.reset);
  addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('CloneApp：无痕临时沙盒字段 JSON 往返且运行期瞬态标志不持久化', () {
    final c = CloneApp(
      uid: 'w:com.tencent.mm#2',
      packageName: 'com.tencent.mm',
      appName: '微信',
      customLabel: '微信 · 临时3',
      userId: 2,
      ephemeral: true,
      autoBurnOnReturn: false,
    )
      ..pendingBurn = true
      ..armedForBurn = true;
    final raw = c.toJson();
    expect(raw['eph'], true);
    expect(raw['burnRet'], false);
    expect(raw.containsKey('pendingBurn'), false);
    expect(raw.containsKey('armedForBurn'), false);

    final restored = CloneApp.fromJson(jsonDecode(jsonEncode(raw)) as Map<String, dynamic>);
    expect(restored, isNotNull);
    expect(restored!.ephemeral, true);
    expect(restored.autoBurnOnReturn, false);
    expect(restored.pendingBurn, false);
    expect(restored.armedForBurn, false);
  });

  testWidgets('EnvNotificationSection：窄屏 320x568 1.3x 字号下环境与通知防撤回全流程', (t) async {
    _setScreen(t, const Size(320, 568), textScale: 1.3);
    final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
    native.cloneNotifHistory.add({
      'tsMs': 1700000000000,
      'pkg': 'com.tencent.mm',
      'userId': 0,
      'cloneName': '微信',
      'title': '张三',
      'text': '验证码 8842',
      'muted': true,
      'redacted': true,
    });
    native.install(t);
    FakeNative.virtualAvailable = true;

    final clone = CloneApp(
      uid: 'w:com.tencent.mm',
      packageName: 'com.tencent.mm',
      appName: '微信',
      userId: 0,
    )..userAdded = true;

    await t.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: SingleChildScrollView(
            padding: const EdgeInsets.all(16),
            child: EnvNotificationSection(clone: clone),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 15);
    expect(t.takeException(), isNull);

    // 1. 开启防截屏与多任务保护
    final secureTile = find.ancestor(of: find.text('防截屏与多任务保护'), matching: find.byType(GlassTile));
    await t.tap(find.descendant(of: secureTile, matching: find.byType(Switch)));
    await _pumpFrames(t, 15);
    expect(native.cloneEnv['com.tencent.mm#0']?['secureScreen'], true);

    // 2. 选择独立语言与时区：日本 · 东京
    await t.tap(find.text('独立语言与时区'));
    await _pumpFrames(t, 15);
    expect(t.takeException(), isNull);
    final jp = find.text('日本 · 东京');
    await t.ensureVisible(jp);
    await t.tap(jp);
    await _pumpFrames(t, 15);
    expect(native.cloneEnv['com.tencent.mm#0']?['localeTag'], 'ja-JP');
    expect(native.cloneEnv['com.tencent.mm#0']?['timeZoneId'], 'Asia/Tokyo');

    // 3. 开启静默免打扰、防偷窥与通知防撤回本地记录
    for (final label in ['通知静默免打扰', '通知内容防偷窥', '通知防撤回本地记录']) {
      final tile = find.ancestor(of: find.text(label), matching: find.byType(GlassTile));
      final sw = find.descendant(of: tile, matching: find.byType(Switch));
      await t.ensureVisible(sw);
      await t.tap(sw);
      await _pumpFrames(t, 12);
    }
    expect(native.cloneNotifRules['com.tencent.mm#0']?['mute'], true);
    expect(native.cloneNotifRules['com.tencent.mm#0']?['redact'], true);
    expect(native.cloneNotifRules['com.tencent.mm#0']?['recordHistory'], true);

    // 4. 打开通知历史弹窗并清空记录
    final histBtn = find.text('查看通知历史');
    await t.ensureVisible(histBtn);
    await t.tap(histBtn);
    await _pumpFrames(t, 15);
    expect(t.takeException(), isNull);
    expect(find.text('张三'), findsOneWidget);
    expect(find.text('验证码 8842'), findsOneWidget);
    expect(find.text('已静默'), findsOneWidget);
    expect(find.text('已防偷窥'), findsOneWidget);

    await t.tap(find.text('清空记录'));
    await _pumpFrames(t, 15);
    expect(find.text('暂无本地通知记录'), findsOneWidget);
    expect(native.cloneNotifHistory, isEmpty);
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('无痕临时沙盒：AddCloneScreen 创建并标记阅后即焚，paused->resumed 返回后自动焚毁', (t) async {
    _setScreen(t, const Size(390, 844));
    final regularClone = CloneApp(
      uid: 'w:com.eg.android.AlipayGphone',
      packageName: 'com.eg.android.AlipayGphone',
      appName: '支付宝',
      userId: 0,
    )..userAdded = true;

    final native = FakeNative(
      work: [
        {...FakeNative.app('com.eg.android.AlipayGphone', '支付宝', cat: 'productivity'), 'userId': 0},
      ],
      personal: [
        FakeNative.app('com.tencent.mm', '微信'),
        FakeNative.app('com.eg.android.AlipayGphone', '支付宝', cat: 'productivity'),
      ],
    );
    native.install(t);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs({
      'clones.v1.userOnly': true,
      'clones.v1.listPolicy': 3,
      'clones.v1': jsonEncode([regularClone.toJson()]),
    });

    await t.pumpWidget(buildProviders(prefs, child: const ParallelSpaceApp()));
    await _pumpFrames(t, 25);

    expect(find.text('添加分身'), findsOneWidget);
    await t.tap(find.text('添加分身'));
    await _pumpFrames(t, 20);
    expect(find.byType(AddCloneScreen), findsOneWidget);

    // 选择微信并点无痕临时启动
    final wechat = find.text('微信');
    await t.ensureVisible(wechat);
    await t.tap(wechat);
    await _pumpFrames(t, 15);

    final ephemBtn = find.text('无痕临时启动（阅后即焚）');
    expect(ephemBtn, findsOneWidget);
    await t.ensureVisible(ephemBtn);
    await t.tap(ephemBtn);
    await _pumpFrames(t, 25);

    expect(native.methods, contains('cloneVirtual'));
    expect(native.methods, contains('launchVirtual'));
    expect(native.clonePrivacy['com.tencent.mm#0']?['clipboardShield'], true);
    expect(native.cloneEnv['com.tencent.mm#0']?['secureScreen'], true);

    final rootCtx = t.element(find.byType(Navigator).first);
    final store = rootCtx.read<CloneStore>();
    final created = store.byInstance('com.tencent.mm', 0);
    expect(created, isNotNull);
    expect(created!.ephemeral, true);
    expect(created.autoBurnOnReturn, true);
    expect(created.pendingBurn, true);
    expect(created.deviceIdIsolated, true);

    // 返回主屏幕验证 CloneCard 上显示「阅后即焚」角标
    rootCtx.read<CloneStore>(); // ensure mounted
    Navigator.of(t.element(find.byType(AddCloneScreen))).pop();
    await _pumpFrames(t, 20);

    expect(find.byType(CloneCard), findsNWidgets(2));
    expect(find.text('阅后即焚'), findsOneWidget);

    // 模拟切出到临时分身再返回 Alter Ego（paused -> resumed）
    native.calls.clear();
    t.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    await _pumpFrames(t, 5);
    expect(created.armedForBurn, true);

    t.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await _pumpFrames(t, 25);

    expect(native.methods, contains('stopVirtual'));
    expect(native.methods, contains('deleteVirtual'));
    expect(store.byInstance('com.tencent.mm', 0), isNull);
    expect(store.byInstance('com.eg.android.AlipayGphone', 0), isNotNull);
    expect(native.work.any((e) => e['pkg'] == 'com.tencent.mm'), false);
    expect(native.work.any((e) => e['pkg'] == 'com.eg.android.AlipayGphone'), true);
    expect(find.byType(CloneCard), findsOneWidget);
    expect(find.text('阅后即焚'), findsNothing);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('SandboxAutomationScreen：展示升级后的 15 个 MCP 工具数', (t) async {
    _setScreen(t, const Size(390, 844));
    final native = FakeNative();
    native.install(t);
    FakeNative.virtualAvailable = true;
    final prefs = await _freshPrefs();

    await t.pumpWidget(buildProviders(prefs, child: const MaterialApp(home: SandboxAutomationScreen())));
    await _pumpFrames(t, 20);

    expect(find.textContaining('15 个工具'), findsOneWidget);
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });
}
