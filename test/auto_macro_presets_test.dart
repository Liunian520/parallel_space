import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'package:parallel_space/screens/sandbox_automation_screen.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'fake_native.dart';

Future<void> _pumpFrames(WidgetTester t, [int count = 12]) async {
  for (var i = 0; i < count; i++) {
    await t.pump(const Duration(milliseconds: 24));
  }
}

void main() {
  testWidgets('SandboxAutomationScreen：累计统计清零、登录增强、弹窗清理、预设标签与分身排除名单在窄屏无溢出', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(320, 568) * 2;
    t.platformDispatcher.textScaleFactorTestValue = 1.3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);

    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
      {...FakeNative.app('com.eg.android.AlipayGphone', '支付宝'), 'userId': 0},
    ]);
    native.autoMacroConfig['stats'] = <String, Object?>{
      'splashSkipped': 3,
      'popupsDismissed': 2,
      'autoLogins': 1,
      'totpFilled': 1,
      'customClicked': 4,
      'hongguoAdsSkipped': 2,
      'lastHitAtMs': 1000,
    };
    native.install(t);
    FakeNative.virtualAvailable = true;

    SharedPreferences.setMockInitialValues({
      'clones.v1.userOnly': true,
      'clones.v1.listPolicy': 3,
      'clones.v1': '[{"uid":"w:com.tencent.mm","pkg":"com.tencent.mm","appName":"微信","ua":true},'
          '{"uid":"w:com.eg.android.AlipayGphone","pkg":"com.eg.android.AlipayGphone","appName":"支付宝","ua":true}]',
    });
    final prefs = await SharedPreferences.getInstance();
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: const MaterialApp(home: SandboxAutomationScreen()),
      ),
    );
    await _pumpFrames(t, 20);

    // 1. 默认收起态校验 + 展开统计并清零
    expect(find.text('5/7 已开'), findsOneWidget);
    expect(find.text('累计已处理 13 次'), findsOneWidget);
    expect(find.text('跳过开屏 3'), findsNothing);
    expect(find.text('自动勾选协议'), findsNothing);
    expect(find.text('自动跳过更新提醒'), findsNothing);

    await t.tap(find.text('累计已处理 13 次'));
    await _pumpFrames(t, 12);
    expect(find.text('跳过开屏 3'), findsOneWidget);
    expect(find.text('关闭弹窗 2'), findsOneWidget);
    expect(find.text('自动登录 1'), findsOneWidget);
    expect(find.text('2FA 填入 1'), findsOneWidget);
    expect(find.text('自定义点击 4'), findsOneWidget);
    expect(find.text('红果跳广告 2'), findsOneWidget);

    await t.tap(find.text('清零'));
    await _pumpFrames(t, 15);
    expect(native.methods, contains('resetAutoMacroStats'));
    expect(find.text('跳过开屏 0'), findsOneWidget);
    expect(find.text('清零'), findsNothing);

    // 2. 展开登录增强 FilterChip（切密码登录 / 勾选协议 / 2FA）
    await t.ensureVisible(find.text('自动填入并登录'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('自动填入并登录'));
    await _pumpFrames(t, 12);
    expect(find.text('自动切密码登录'), findsOneWidget);
    expect(find.text('自动勾选协议'), findsOneWidget);
    expect(find.text('自动填 2FA 码'), findsOneWidget);
    await t.ensureVisible(find.text('自动勾选协议'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('自动勾选协议'));
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['autoAgreeLogin'], isFalse);

    // 3. 展开烦人弹窗清理分组并切换开关
    await t.ensureVisible(find.text('烦人弹窗清理'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('烦人弹窗清理'));
    await _pumpFrames(t, 12);

    final reviewSwitch = find.byKey(const ValueKey('macro_switch_review'));
    await t.ensureVisible(reviewSwitch);
    await _pumpFrames(t, 5);
    await t.tap(reviewSwitch);
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['autoDismissReview'], isTrue);

    final updateSwitch = find.byKey(const ValueKey('macro_switch_update'));
    await t.ensureVisible(updateSwitch);
    await _pumpFrames(t, 5);
    await t.tap(updateSwitch);
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['autoDismissUpdate'], isFalse);

    // 3b. 红果短剧自动跳广告开关切换（默认开启 -> 关闭 -> 再开启）
    final hongguoSwitch = find.byKey(const ValueKey('macro_switch_hongguo'));
    await t.ensureVisible(hongguoSwitch);
    await _pumpFrames(t, 5);
    await t.tap(hongguoSwitch);
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['autoSkipHongguoAds'], isFalse);
    await t.tap(hongguoSwitch);
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['autoSkipHongguoAds'], isTrue);

    // 4. 开启自定义点击并打开底部弹窗配置预设与每日一次
    final customSwitch = find.byKey(const ValueKey('macro_switch_custom'));
    await t.ensureVisible(customSwitch);
    await _pumpFrames(t, 5);
    await t.tap(customSwitch);
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['autoClickCustom'], isTrue);

    await t.ensureVisible(find.byTooltip('配置指定文字'));
    await _pumpFrames(t, 5);
    await t.tap(find.byTooltip('配置指定文字'));
    await _pumpFrames(t, 15);

    await t.ensureVisible(find.text('每日签到'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('每日签到'));
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['customClickText'], '签到、立即签到、打卡');

    await t.ensureVisible(find.text('每个分身每日仅触发一次'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('每个分身每日仅触发一次'));
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['customClickOncePerDay'], isTrue);

    await t.ensureVisible(find.widgetWithText(FilledButton, '保存'));
    await _pumpFrames(t, 5);
    await t.tap(find.widgetWithText(FilledButton, '保存'));
    await _pumpFrames(t, 15);
    expect(find.text('每日一次 · 签到、立即签到、打卡'), findsOneWidget);

    // 5. 顶部排除名单胶囊弹窗勾选支付宝
    await t.ensureVisible(find.text('排除名单'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('排除名单'));
    await _pumpFrames(t, 15);

    expect(find.text('支付宝'), findsOneWidget);
    await t.tap(find.text('支付宝'));
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['excludedCloneUids'], ['w:com.eg.android.AlipayGphone']);

    await t.tap(find.byTooltip('关闭'));
    await _pumpFrames(t, 15);
    expect(find.text('排除 1'), findsOneWidget);
    expect(t.takeException(), isNull);
  });

  testWidgets('SandboxAutomationScreen：未保存的指定文字草稿不污染已保存配置，且支持保存并开启', (t) async {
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

    SharedPreferences.setMockInitialValues({
      'clones.v1.userOnly': true,
      'clones.v1.listPolicy': 3,
    });
    final prefs = await SharedPreferences.getInstance();
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: const MaterialApp(home: SandboxAutomationScreen()),
      ),
    );
    await _pumpFrames(t, 20);

    // 1. 打开指定文字配置弹窗并输入未保存草稿后直接关闭
    await t.ensureVisible(find.byTooltip('配置指定文字'));
    await _pumpFrames(t, 5);
    await t.tap(find.byTooltip('配置指定文字'));
    await _pumpFrames(t, 15);

    await t.enterText(find.byType(TextField).first, '临时草稿');
    await _pumpFrames(t, 5);
    expect(find.widgetWithText(FilledButton, '保存并开启'), findsOneWidget);

    await t.tap(find.byTooltip('关闭'));
    await _pumpFrames(t, 20);

    // 未保存草稿不应进入主界面摘要，切换其他开关也不应将其持久化
    expect(find.textContaining('临时草稿'), findsNothing);
    await t.tap(find.byKey(const ValueKey('macro_switch_splash')));
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['customClickText'], '');

    // 2. 再次打开弹窗输入有效文字并点击「保存并开启」
    await t.ensureVisible(find.byTooltip('配置指定文字'));
    await _pumpFrames(t, 5);
    await t.tap(find.byTooltip('配置指定文字'));
    await _pumpFrames(t, 15);

    await t.enterText(find.byType(TextField).first, '签到');
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.widgetWithText(FilledButton, '保存并开启'));
    await _pumpFrames(t, 5);
    await t.tap(find.widgetWithText(FilledButton, '保存并开启'));
    await _pumpFrames(t, 20);

    expect(native.autoMacroConfig['customClickText'], '签到');
    expect(native.autoMacroConfig['autoClickCustom'], isTrue);
    expect(find.text('签到'), findsOneWidget);
    expect(t.takeException(), isNull);
  });

  testWidgets('SandboxAutomationScreen：真实手机环境（无障碍）单行入口、范围切换、红果快捷选择与授权引导在窄屏无溢出', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(320, 568) * 2;
    t.platformDispatcher.textScaleFactorTestValue = 1.3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);

    final native = FakeNative(
      personal: [
        FakeNative.app('com.phoenix.read', '红果免费短剧'),
        FakeNative.app('com.tencent.mm', '微信'),
      ],
      work: [
        {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
      ],
    );
    native.a11yOn = false;
    native.install(t);
    FakeNative.virtualAvailable = true;

    SharedPreferences.setMockInitialValues({
      'clones.v1.userOnly': true,
      'clones.v1.listPolicy': 3,
    });
    final prefs = await SharedPreferences.getInstance();
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: const MaterialApp(home: SandboxAutomationScreen()),
      ),
    );
    await _pumpFrames(t, 20);

    // 保持原 5/7 已开，主界面仅多 1 行紧凑入口
    expect(find.text('5/7 已开'), findsOneWidget);
    expect(find.text('真实手机环境（无障碍）'), findsOneWidget);

    // 打开开关：未开启无障碍时自动弹出配置弹窗
    final hostSwitch = find.byKey(const ValueKey('macro_switch_host_env'));
    await t.ensureVisible(hostSwitch);
    await _pumpFrames(t, 5);
    await t.tap(hostSwitch);
    await _pumpFrames(t, 18);
    expect(native.autoMacroConfig['hostMacroEnabled'], isTrue);

    // 弹窗内显示未开启无障碍提示与「去开启」
    expect(find.widgetWithText(FilledButton, '去开启'), findsOneWidget);
    await t.tap(find.widgetWithText(FilledButton, '去开启'));
    await _pumpFrames(t, 10);
    expect(native.methods, contains('a11yOpen'));

    // 一键勾选红果短剧
    await t.ensureVisible(find.text('一键勾选红果短剧'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('一键勾选红果短剧'));
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['hostMacroPackages'], ['com.phoenix.read']);

    // 切换为「全部应用」并开启「真实环境允许自动登录」
    await t.ensureVisible(find.text('全部应用'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('全部应用'));
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['hostMacroScope'], 'all');

    final hostLoginSwitch = find.byKey(const ValueKey('host_macro_switch_login'));
    await t.ensureVisible(hostLoginSwitch);
    await _pumpFrames(t, 5);
    await t.tap(hostLoginSwitch);
    await _pumpFrames(t, 15);
    expect(native.autoMacroConfig['hostMacroAutoLogin'], isTrue);

    await t.ensureVisible(find.byTooltip('关闭'));
    await _pumpFrames(t, 5);
    await t.tap(find.byTooltip('关闭'));
    await _pumpFrames(t, 15);
    expect(t.takeException(), isNull);
  });

  testWidgets('SandboxAutomationScreen：无障碍缺少手势能力时提示去重开且窄屏无溢出', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(320, 568) * 2;
    t.platformDispatcher.textScaleFactorTestValue = 1.3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);

    final native = FakeNative(
      personal: [
        FakeNative.app('com.phoenix.read', '红果免费短剧'),
      ],
    );
    native.a11yOn = true;
    native.a11yConnected = true;
    native.a11yGestures = false;
    native.autoMacroConfig['hostMacroEnabled'] = true;
    native.autoMacroConfig['hostMacroPackages'] = ['com.phoenix.read'];
    native.install(t);
    FakeNative.virtualAvailable = true;

    SharedPreferences.setMockInitialValues({
      'clones.v1.userOnly': true,
      'clones.v1.listPolicy': 3,
    });
    final prefs = await SharedPreferences.getInstance();
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: const MaterialApp(home: SandboxAutomationScreen()),
      ),
    );
    await _pumpFrames(t, 20);

    expect(find.text('需重开无障碍以启用手势上滑 · 点击查看'), findsOneWidget);

    await t.ensureVisible(find.text('真实手机环境（无障碍）'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('真实手机环境（无障碍）'));
    await _pumpFrames(t, 15);

    expect(find.text('无障碍已开但缺少手势上滑权限，请先关闭再重新开启一次'), findsOneWidget);
    expect(find.widgetWithText(FilledButton, '去重开'), findsOneWidget);

    await t.tap(find.widgetWithText(FilledButton, '去重开'));
    await _pumpFrames(t, 10);
    expect(native.methods, contains('a11yOpen'));

    await t.ensureVisible(find.byTooltip('关闭'));
    await _pumpFrames(t, 5);
    await t.tap(find.byTooltip('关闭'));
    await _pumpFrames(t, 15);
    expect(t.takeException(), isNull);
  });

  testWidgets('SandboxAutomationScreen：未勾选应用警告条与实时运行诊断复制在窄屏无溢出', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(320, 568) * 2;
    t.platformDispatcher.textScaleFactorTestValue = 1.3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);

    final native = FakeNative(
      personal: [
        FakeNative.app('com.phoenix.read', '红果免费短剧'),
      ],
    );
    native.a11yOn = true;
    native.a11yConnected = true;
    native.a11yGestures = true;
    native.autoMacroConfig['hostMacroEnabled'] = true;
    native.autoMacroConfig['hostMacroScope'] = 'selected';
    native.autoMacroConfig['hostMacroPackages'] = <String>[];
    native.hostMacroDiagnostics = {
      'connected': true,
      'canPerformGestures': true,
      'hostEnabled': true,
      'hostScope': 'selected',
      'selectedCount': 0,
      'selectedPackages': const <String>[],
      'autoSkipSplash': true,
      'autoSkipHongguoAds': true,
      'eventCount': 12,
      'lastEventAtMs': 1700000000000,
      'lastEventPkg': 'com.phoenix.read',
      'lastEventAllowed': false,
      'lastRejectReason': 'not_selected_pkg',
      'lastEvalNodes': 0,
      'lastEvalAct': '',
      'lastDecision': '',
      'lastActionMethod': '',
    };
    native.install(t);
    FakeNative.virtualAvailable = true;

    SharedPreferences.setMockInitialValues({
      'clones.v1.userOnly': true,
      'clones.v1.listPolicy': 3,
    });
    final prefs = await SharedPreferences.getInstance();
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: const MaterialApp(home: SandboxAutomationScreen()),
      ),
    );
    await _pumpFrames(t, 20);

    await t.ensureVisible(find.text('真实手机环境（无障碍）'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('真实手机环境（无障碍）'));
    await _pumpFrames(t, 15);

    expect(find.text('还未勾选任何应用，规则不会生效 · 请点下方一键勾选或切到全部应用'), findsOneWidget);
    expect(find.text('运行诊断'), findsOneWidget);
    expect(find.text('已监听 12 次 · 最近：com.phoenix.read · 状态：未在选定列表'), findsOneWidget);

    await t.ensureVisible(find.widgetWithText(TextButton, '复制诊断'));
    await _pumpFrames(t, 5);
    await t.tap(find.widgetWithText(TextButton, '复制诊断'));
    await _pumpFrames(t, 15);

    await t.ensureVisible(find.byTooltip('关闭'));
    await _pumpFrames(t, 5);
    await t.tap(find.byTooltip('关闭'));
    await _pumpFrames(t, 15);
    expect(t.takeException(), isNull);
  });
}
