import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/main.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/screens/clone_detail_screen.dart';
import 'package:parallel_space/screens/lan_transfer_screen.dart';
import 'package:parallel_space/screens/sandbox_automation_screen.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/widgets/privacy_sandbox_section.dart';
import 'package:parallel_space/widgets/qr_code_box.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'fake_native.dart';

Future<SharedPreferences> _freshPrefs([Map<String, Object> initial = const {}]) async {
  SharedPreferences.setMockInitialValues(initial);
  return SharedPreferences.getInstance();
}

Future<void> _pumpFrames(WidgetTester t, [int count = 20]) async {
  for (var i = 0; i < count; i++) {
    await t.pump(const Duration(milliseconds: 30));
  }
}

Map<String, Object> _dualClonePrefs() {
  final a = CloneApp(
    uid: 'w:com.tencent.mm',
    packageName: 'com.tencent.mm',
    appName: '微信',
    userId: 0,
  )..userAdded = true;
  final b = CloneApp(
    uid: 'w:com.tencent.mm#1',
    packageName: 'com.tencent.mm',
    appName: '微信',
    customLabel: '微信·工作',
    userId: 1,
  )..userAdded = true;
  return {
    'clones.v1.userOnly': true,
    'clones.v1.listPolicy': 3,
    'clones.v1': jsonEncode([a.toJson(), b.toJson()]),
  };
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('PrivacySandboxSection：单分身独立代理弹窗、连通测速与保存', (t) async {
    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
    ]);
    native.vault.add({
      'id': 'v1',
      'pkg': 'com.tencent.mm',
      'clone': 'w:com.tencent.mm',
      'label': '主号',
      'user': 'alice',
      'pass': 'pass123',
      'note': '',
      'totp': '',
    });
    native.install(t);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs(_dualClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: MaterialApp(
          home: Scaffold(
            body: ListView(
              children: [PrivacySandboxSection(clone: store.clones.first)],
            ),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 20);

    expect(find.text('独立代理出口'), findsOneWidget);
    await t.tap(find.text('独立代理出口'));
    await _pumpFrames(t, 15);

    await t.tap(find.text('SOCKS5'));
    await _pumpFrames(t, 5);
    final fields = find.byType(TextField);
    expect(fields, findsAtLeastNWidgets(2));
    await t.enterText(fields.at(0), '192.168.1.5');
    await t.enterText(fields.at(1), '7890');
    await _pumpFrames(t, 5);

    await t.ensureVisible(find.text('测试连通'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('测试连通'));
    await _pumpFrames(t, 15);
    expect(native.methods.where((m) => m == 'testCloneProxy'), hasLength(1));
    expect(find.textContaining('连接成功'), findsOneWidget);

    await t.tap(find.widgetWithText(FilledButton, '保存'));
    await _pumpFrames(t, 20);
    expect(native.methods.where((m) => m == 'setCloneProxy'), hasLength(1));
    expect(native.clonePrivacy['com.tencent.mm#0']?['proxyMode'], 'socks5');
    expect(native.clonePrivacy['com.tencent.mm#0']?['proxyHost'], '192.168.1.5');
    expect(native.clonePrivacy['com.tencent.mm#0']?['proxyPort'], 7890);
    expect(find.text('SOCKS5 192.168.1.5:7890'), findsOneWidget);
  });

  testWidgets('CloneDetailScreen：支持点击「小窗打开」触发自由小窗启动', (t) async {
    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
    ]);
    native.vault.add({
      'id': 'v1',
      'pkg': 'com.tencent.mm',
      'clone': 'w:com.tencent.mm',
      'label': '主号',
      'user': 'alice',
      'pass': 'pass123',
      'note': '',
      'totp': '',
    });
    native.install(t);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs(_dualClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      buildProviders(prefs, child: const MaterialApp(home: CloneDetailScreen(uid: 'w:com.tencent.mm'))),
    );
    await t.pump();
    await t.element(find.byType(CloneDetailScreen)).read<CloneStore>().refresh();
    await _pumpFrames(t, 20);

    expect(find.text('小窗打开'), findsOneWidget);
    await t.tap(find.text('小窗打开'));
    await _pumpFrames(t, 15);

    final calls = native.calls.where((c) => c.method == 'launchVirtualFreeform').toList();
    expect(calls, hasLength(1));
    expect((calls.single.arguments as Map)['pkg'], 'com.tencent.mm');
    expect((calls.single.arguments as Map)['mode'], 'freeform');

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('LanTransferScreen：发送展示离线二维码与配对码，接收拉起恢复预览弹窗', (t) async {
    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
    ]);
    native.vault.add({
      'id': 'v1',
      'pkg': 'com.tencent.mm',
      'clone': 'w:com.tencent.mm',
      'label': '主号',
      'user': 'alice',
      'pass': 'pass123',
      'note': '',
      'totp': '',
    });
    native.install(t);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs(_dualClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: const MaterialApp(home: LanTransferScreen()),
      ),
    );
    await _pumpFrames(t, 20);

    expect(find.text('局域网极速快传'), findsOneWidget);
    await t.tap(find.text('开启局域网发送'));
    await _pumpFrames(t, 20);

    expect(native.methods.where((m) => m == 'lanStartSend'), hasLength(1));
    expect(find.byType(QrCodeBox), findsOneWidget);
    expect(find.textContaining('配对码 123456'), findsOneWidget);
    expect(find.textContaining('aebak://192.168.1.8:45678/123456'), findsOneWidget);

    await t.tap(find.text('接收分身'));
    await _pumpFrames(t, 15);
    await t.enterText(find.byType(TextField), 'aebak://192.168.1.8:45678/123456');
    await _pumpFrames(t, 5);
    await t.tap(find.text('连接并接收校验'));
    await _pumpFrames(t, 20);

    expect(native.methods.where((m) => m == 'lanReceive'), hasLength(1));
    expect(find.text('本机已有这个分身'), findsOneWidget);
    await t.tap(find.text('取消'));
    await _pumpFrames(t, 15);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('SandboxAutomationScreen：默认自动宏三开关与一键复制 MCP JSON 配置在窄屏无溢出', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(320, 568) * 2;
    t.platformDispatcher.textScaleFactorTestValue = 1.3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);

    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
    ]);
    native.install(t);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs(_dualClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: const MaterialApp(home: SandboxAutomationScreen()),
      ),
    );
    await _pumpFrames(t, 20);

    // 取消复杂手动宏：仅有 3 个自动宏开关
    expect(find.text('新建自动化宏'), findsNothing);
    expect(find.text('分身自动宏'), findsOneWidget);
    expect(find.text('自动跳过开屏'), findsOneWidget);
    expect(find.text('自动填入并登录'), findsOneWidget);
    expect(find.text('自动点击指定文字'), findsOneWidget);

    expect(t.widget<Switch>(find.byType(Switch).at(0)).value, isTrue);
    expect(t.widget<Switch>(find.byType(Switch).at(1)).value, isTrue);
    expect(t.widget<Switch>(find.byType(Switch).at(2)).value, isFalse);

    await t.tap(find.byType(Switch).at(0));
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['autoSkipSplash'], isFalse);

    ScaffoldMessenger.of(t.element(find.byType(SandboxAutomationScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.byType(Switch).at(2));
    await _pumpFrames(t, 5);
    await t.tap(find.byType(Switch).at(2));
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['autoClickCustom'], isTrue);

    ScaffoldMessenger.of(t.element(find.byType(SandboxAutomationScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.byTooltip('配置指定文字'));
    await _pumpFrames(t, 5);
    await t.tap(find.byTooltip('配置指定文字'));
    await _pumpFrames(t, 15);
    await t.ensureVisible(find.byType(TextField).first);
    await _pumpFrames(t, 5);
    await t.enterText(find.byType(TextField).first, '签到、我知道了');
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.widgetWithText(FilledButton, '保存'));
    await _pumpFrames(t, 5);
    await t.tap(find.widgetWithText(FilledButton, '保存'));
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['customClickText'], '签到、我知道了');

    final sc = find.byType(Scrollable).first;
    ScaffoldMessenger.of(t.element(find.byType(SandboxAutomationScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    for (var i = 0; i < 12 && find.text('本机沙盒 MCP 接口').evaluate().isEmpty; i++) {
      await t.drag(sc, const Offset(0, -240), warnIfMissed: false);
      await t.pump(const Duration(milliseconds: 50));
    }
    expect(find.text('本机沙盒 MCP 接口'), findsOneWidget);

    await t.ensureVisible(find.byType(Switch).last);
    await _pumpFrames(t, 5);
    await t.tap(find.byType(Switch).last);
    await _pumpFrames(t, 20);
    expect(native.methods.where((m) => m == 'sandboxServerStart'), hasLength(1));
    expect(find.text('最近调用审计'), findsOneWidget);

    ScaffoldMessenger.of(t.element(find.byType(SandboxAutomationScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.text('复制 MCP 配置 JSON'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('复制 MCP 配置 JSON'));
    await _pumpFrames(t, 15);
  });
}
