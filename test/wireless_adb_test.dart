import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/screens/shizuku_clone_screen.dart';

import 'fake_native.dart';

Future<void> _pumpFrames(WidgetTester t, [int count = 15]) async {
  for (var i = 0; i < count; i++) {
    await t.pump(const Duration(milliseconds: 50));
  }
}

void main() {
  testWidgets('免装 Shizuku：开启内置无线调试配对、手动配对并创建/安装原生分身应用', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(390, 844) * 2;
    addTearDown(t.view.reset);

    final native = FakeNative(
      personal: [FakeNative.app('com.tencent.mm', '微信')],
    )
      ..shizukuCloneInstalled = false
      ..shizukuCloneRunning = false
      ..shizukuCloneGranted = false
      ..wirelessAdbPaired = false
      ..wirelessAdbConnected = false;
    native.install(t);

    await t.pumpWidget(const MaterialApp(home: ShizukuCloneScreen()));
    await _pumpFrames(t, 20);

    expect(find.text('未安装 Shizuku'), findsOneWidget);
    expect(find.text('未配对'), findsOneWidget);

    await t.ensureVisible(find.text('开启配对并前往无线调试'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('开启配对并前往无线调试'));
    await _pumpFrames(t, 15);
    expect(native.methods, contains('wirelessAdbStartPairing'));
    expect(native.methods, contains('openWirelessDebuggingSettings'));
    expect(find.text('配对服务监听中'), findsOneWidget);

    ScaffoldMessenger.of(t.element(find.byType(ShizukuCloneScreen))).clearSnackBars();
    await _pumpFrames(t, 5);

    await t.ensureVisible(find.text('手动输入配对码'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('手动输入配对码'));
    await _pumpFrames(t, 10);

    final fields = find.byType(TextField);
    expect(fields, findsNWidgets(2));
    await t.enterText(fields.at(0), '37123');
    await t.enterText(fields.at(1), '12345'); // 先验证 5 位配对码拦截
    await _pumpFrames(t, 5);
    await t.tap(find.text('立即配对'));
    await _pumpFrames(t, 5);
    expect(find.text('请输入正确的 6 位数字配对码'), findsOneWidget);

    await t.enterText(fields.at(1), '654321');
    await _pumpFrames(t, 5);
    await t.tap(find.text('立即配对'));
    await _pumpFrames(t, 20);

    expect(native.methods, contains('wirelessAdbPair'));
    expect(find.text('内置无线调试已连接'), findsOneWidget);
    expect(find.text('创建原生分身空间'), findsOneWidget);

    ScaffoldMessenger.of(t.element(find.byType(ShizukuCloneScreen))).clearSnackBars();
    await _pumpFrames(t, 5);

    await t.ensureVisible(find.text('创建原生分身空间'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('创建原生分身空间'));
    await _pumpFrames(t, 20);
    expect(native.methods, contains('shizukuCloneEnsureUser'));
    expect(find.text('原生用户 999 内应用'), findsOneWidget);

    ScaffoldMessenger.of(t.element(find.byType(ShizukuCloneScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.text('安装应用'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('安装应用'));
    await _pumpFrames(t, 15);
    await t.tap(find.text('微信').last);
    await _pumpFrames(t, 20);
    expect(native.methods, contains('shizukuCloneInstall'));
    expect(find.text('微信'), findsOneWidget);
  });

  testWidgets('已配对状态下支持一键重连与断开内置无线调试', (t) async {
    final native = FakeNative()
      ..shizukuCloneInstalled = false
      ..shizukuCloneRunning = false
      ..shizukuCloneGranted = false
      ..wirelessAdbPaired = true
      ..wirelessAdbConnected = false;
    native.install(t);

    await t.pumpWidget(const MaterialApp(home: ShizukuCloneScreen()));
    await _pumpFrames(t, 20);

    expect(find.text('已配对（待重连）'), findsOneWidget);
    await t.ensureVisible(find.text('一键重连'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('一键重连'));
    await _pumpFrames(t, 20);
    expect(native.methods, contains('wirelessAdbConnect'));
    expect(find.text('内置无线调试已连接'), findsOneWidget);

    ScaffoldMessenger.of(t.element(find.byType(ShizukuCloneScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.text('断开无线调试'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('断开无线调试'));
    await _pumpFrames(t, 20);
    expect(native.methods, contains('wirelessAdbDisconnect'));
    expect(find.text('已配对（待重连）'), findsOneWidget);

    ScaffoldMessenger.of(t.element(find.byType(ShizukuCloneScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.text('输入连接端口直连'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('输入连接端口直连'));
    await _pumpFrames(t, 10);
    await t.enterText(find.byType(TextField), '43210');
    await _pumpFrames(t, 5);
    await t.tap(find.text('立即连接'));
    await _pumpFrames(t, 20);
    expect(native.lastWirelessConnectPort, 43210);
    expect(find.text('内置无线调试已连接'), findsOneWidget);
  });

  testWidgets('未开启通知权限时拦截直接跳转并提示原因', (t) async {
    final native = FakeNative()
      ..shizukuCloneInstalled = false
      ..wirelessAdbNotificationsEnabled = false;
    native.install(t);

    await t.pumpWidget(const MaterialApp(home: ShizukuCloneScreen()));
    await _pumpFrames(t, 20);

    expect(find.textContaining('当前未开启通知权限'), findsOneWidget);
    await t.ensureVisible(find.text('开启配对并前往无线调试'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('开启配对并前往无线调试'));
    await _pumpFrames(t, 15);
    expect(native.methods, contains('wirelessAdbStartPairing'));
    expect(native.methods, isNot(contains('openWirelessDebuggingSettings')));
  });

  testWidgets('ShizukuCloneScreen 在 320x568 @ 1.3x 浅色与深色模式均无溢出', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(320, 568) * 2;
    t.platformDispatcher.textScaleFactorTestValue = 1.3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);

    for (final mode in [ThemeMode.light, ThemeMode.dark]) {
      final native = FakeNative(
        personal: [FakeNative.app('com.tencent.mm', '微信')],
      )
        ..shizukuCloneInstalled = false
        ..shizukuCloneRunning = false
        ..shizukuCloneGranted = false
        ..wirelessAdbPaired = true
        ..wirelessAdbConnected = true;
      native.shizukuUsers.add({'id': 999, 'name': 'AlterEgoClone', 'flags': '1000010', 'kind': 'clone'});
      native.shizukuUserApps[999] = [
        {'pkg': 'com.tencent.mm', 'label': '微信'},
      ];
      native.install(t);

      await t.pumpWidget(
        MaterialApp(
          key: ValueKey('wadb-narrow-${mode.name}'),
          themeMode: mode,
          theme: ThemeData.light(useMaterial3: true),
          darkTheme: ThemeData.dark(useMaterial3: true),
          home: const ShizukuCloneScreen(),
        ),
      );
      await _pumpFrames(t, 20);
      expect(t.takeException(), isNull);
    }
  });
}
