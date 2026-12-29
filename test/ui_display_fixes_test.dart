import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/main.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/screens/camera_diag_screen.dart';
import 'package:parallel_space/screens/lan_transfer_screen.dart';
import 'package:parallel_space/screens/settings_screen.dart';
import 'package:parallel_space/screens/shizuku_clone_screen.dart';
import 'package:parallel_space/screens/vault_screen.dart';
import 'package:parallel_space/screens/webdav_backup_screen.dart';
import 'package:parallel_space/services/clone_data_backup.dart';
import 'package:parallel_space/services/update_manifest.dart';
import 'package:parallel_space/services/update_service.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/theme/app_theme.dart';
import 'package:parallel_space/widgets/env_notification_section.dart';
import 'package:parallel_space/widgets/floating_nav_bar.dart';
import 'package:parallel_space/widgets/glass.dart';
import 'package:parallel_space/widgets/snapshot_section.dart';
import 'package:parallel_space/widgets/update_sheet.dart';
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

void _setNarrowScreen(WidgetTester t) {
  t.view.devicePixelRatio = 2;
  t.view.physicalSize = const Size(320, 568) * 2;
  t.platformDispatcher.textScaleFactorTestValue = 1.3;
  addTearDown(t.view.reset);
  addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);
}

ThemeData _lightTheme() => AppTheme.build(ColorScheme.fromSeed(seedColor: const Color(0xFF2F7CF6)));
ThemeData _darkTheme() => AppTheme.build(
      ColorScheme.fromSeed(seedColor: const Color(0xFF2F7CF6), brightness: Brightness.dark),
    );

void _expectNoRawBackticks(WidgetTester t) {
  for (final widget in t.widgetList<Text>(find.byType(Text))) {
    final data = widget.data ?? widget.textSpan?.toPlainText() ?? '';
    expect(data.contains('`'), isFalse, reason: 'UI 文案不应包含原始反引号: $data');
  }
}

Map<String, Object> _singleClonePrefs() {
  final clone = CloneApp(
    uid: 'w:com.tencent.mm',
    packageName: 'com.tencent.mm',
    appName: '微信',
    userId: 0,
  )..userAdded = true;
  return {
    'clones.v1.userOnly': true,
    'clones.v1.listPolicy': 3,
    'clones.v1': jsonEncode([clone.toJson()]),
  };
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('EnvNotificationSection：语言与时区弹窗、通知历史弹窗均使用 GlassSheet 且窄屏无溢出', (t) async {
    _setNarrowScreen(t);
    final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
    native.cloneNotifHistory.add({
      'tsMs': 1700000000000,
      'pkg': 'com.tencent.mm',
      'userId': 0,
      'cloneName': '微信',
      'title': '测试通知',
      'text': '验证码 1234',
      'muted': true,
      'redacted': false,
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
      Effects(
        reduced: true,
        child: MaterialApp(
          theme: _lightTheme(),
          home: Scaffold(
            body: SingleChildScrollView(
              padding: const EdgeInsets.all(16),
              child: EnvNotificationSection(clone: clone),
            ),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 15);
    expect(t.takeException(), isNull);

    await t.ensureVisible(find.text('独立语言与时区'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('独立语言与时区'));
    await _pumpFrames(t, 15);
    expect(find.byType(GlassSheet), findsOneWidget);
    expect(find.text('选择独立语言与时区'), findsOneWidget);
    expect(t.takeException(), isNull);

    await t.tap(find.text('跟随系统（默认）'));
    await _pumpFrames(t, 15);
    expect(find.byType(GlassSheet), findsNothing);

    await t.ensureVisible(find.text('查看通知历史'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('查看通知历史'));
    await _pumpFrames(t, 15);
    expect(find.byType(GlassSheet), findsOneWidget);
    expect(find.text('通知防撤回记录'), findsOneWidget);
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('SettingsScreen：备份与迁移底部弹窗使用 GlassSheet 且窄屏无溢出', (t) async {
    _setNarrowScreen(t);
    final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
    native.install(t);
    FakeNative.virtualAvailable = true;
    final prefs = await _freshPrefs(_singleClonePrefs());

    await t.pumpWidget(
      buildProviders(
        prefs,
        child: Effects(
          reduced: true,
          child: MaterialApp(
            theme: _lightTheme(),
            home: const SettingsScreen(),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 20);
    expect(t.takeException(), isNull);

    final sc = find.byType(Scrollable).first;
    for (var i = 0; i < 12 && find.text('备份与迁移').evaluate().isEmpty; i++) {
      await t.drag(sc, const Offset(0, -240), warnIfMissed: false);
      await t.pump(const Duration(milliseconds: 40));
    }
    await t.ensureVisible(find.text('备份与迁移'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('备份与迁移'));
    await _pumpFrames(t, 15);

    expect(find.byType(GlassSheet), findsOneWidget);
    expect(find.text('备份与迁移'), findsAtLeastNWidgets(1));
    expect(find.text('导出配置到文件'), findsOneWidget);
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('ShizukuCloneScreen：安装应用选择器使用 GlassSheet 且文案不含原始反引号', (t) async {
    _setNarrowScreen(t);
    final native = FakeNative(personal: [FakeNative.app('com.tencent.mm', '微信')])
      ..shizukuCloneInstalled = true
      ..shizukuCloneRunning = true
      ..shizukuCloneGranted = true
      ..shizukuUsers.add({'id': 999, 'kind': 'clone'});
    native.install(t);

    await t.pumpWidget(
      Effects(
        reduced: true,
        child: MaterialApp(
          theme: _lightTheme(),
          home: const ShizukuCloneScreen(),
        ),
      ),
    );
    await _pumpFrames(t, 20);
    expect(t.takeException(), isNull);
    _expectNoRawBackticks(t);

    await t.ensureVisible(find.text('安装应用'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('安装应用'));
    await _pumpFrames(t, 15);

    expect(find.byType(GlassSheet), findsOneWidget);
    expect(find.text('选择要安装到原生分身的应用'), findsOneWidget);
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('VaultScreen：添加账号弹窗使用 GlassSheet 且窄屏无溢出', (t) async {
    _setNarrowScreen(t);
    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
    ]);
    native.install(t);
    FakeNative.virtualAvailable = true;
    final prefs = await _freshPrefs(_singleClonePrefs());

    await t.pumpWidget(
      buildProviders(
        prefs,
        child: Effects(
          reduced: true,
          child: MaterialApp(
            theme: _lightTheme(),
            home: const VaultScreen(),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 25);
    expect(t.takeException(), isNull);

    await t.ensureVisible(find.text('添加第一条'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('添加第一条'));
    await _pumpFrames(t, 15);

    expect(find.byType(GlassSheet), findsOneWidget);
    expect(find.text('添加账号'), findsOneWidget);
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('LanTransferScreen：接收分身页面不含原始反引号且窄屏无溢出', (t) async {
    _setNarrowScreen(t);
    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
    ]);
    native.install(t);
    FakeNative.virtualAvailable = true;
    final prefs = await _freshPrefs(_singleClonePrefs());

    await t.pumpWidget(
      buildProviders(
        prefs,
        child: Effects(
          reduced: true,
          child: MaterialApp(
            theme: _lightTheme(),
            home: const LanTransferScreen(),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 20);
    expect(t.takeException(), isNull);

    await t.tap(find.text('接收分身'));
    await _pumpFrames(t, 15);
    _expectNoRawBackticks(t);
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('GlassSheet：浅色/深色主题与精简特效开关下均安全渲染不越界', (t) async {
    for (final dark in [false, true]) {
      for (final reduced in [true, false]) {
        await t.pumpWidget(
          Effects(
            reduced: reduced,
            child: MaterialApp(
              theme: _lightTheme(),
              darkTheme: _darkTheme(),
              themeMode: dark ? ThemeMode.dark : ThemeMode.light,
              home: const Scaffold(
                body: GlassSheet(child: Text('ok')),
              ),
            ),
          ),
        );
        await t.pump();
        expect(find.text('ok'), findsOneWidget);
        expect(t.takeException(), isNull);
      }
    }
  });

  testWidgets('FloatingNavBar：浅色/深色与精简特效开关下高可读不越界', (t) async {
    _setNarrowScreen(t);
    for (final dark in [false, true]) {
      for (final reduced in [true, false]) {
        await t.pumpWidget(
          Effects(
            reduced: reduced,
            child: MaterialApp(
              theme: _lightTheme(),
              darkTheme: _darkTheme(),
              themeMode: dark ? ThemeMode.dark : ThemeMode.light,
              home: Scaffold(
                body: Center(
                  child: FloatingNavBar(
                    index: 0,
                    onChanged: (_) {},
                    items: const [
                      NavItem(Icons.grid_view_outlined, Icons.grid_view_rounded, '分身'),
                      NavItem(Icons.settings_outlined, Icons.settings_rounded, '设置'),
                    ],
                  ),
                ),
              ),
            ),
          ),
        );
        await t.pump();
        expect(find.text('分身'), findsOneWidget);
        expect(t.takeException(), isNull);
      }
    }
  });

  testWidgets('CameraDiagScreen：窄屏渲染与按钮换行无溢出', (t) async {
    _setNarrowScreen(t);
    final native = FakeNative();
    native.install(t);

    await t.pumpWidget(
      Effects(
        reduced: true,
        child: MaterialApp(
          theme: _lightTheme(),
          home: const CameraDiagScreen(),
        ),
      ),
    );
    await _pumpFrames(t, 15);
    expect(find.text('相机自检'), findsOneWidget);
    expect(find.text('开始自检'), findsOneWidget);
    expect(find.text('刷新日志'), findsOneWidget);
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('UpdateSheet：精简交互保留隐藏加速设置入口', (t) async {
    _setNarrowScreen(t);
    final native = FakeNative();
    native.install(t);
    final prefs = await _freshPrefs();
    final upd = UpdateService(prefs);
    final manifest = UpdateManifest(
      versionName: '1.3.55',
      versionCode: 14355,
      apkUrl: 'https://app.liunianai.cn/api/v1/app/download/270',
      sha256: 'a' * 64,
      size: 20480,
      notes: '精简体验更新',
    );

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: upd,
        child: Effects(
          reduced: true,
          child: MaterialApp(
            theme: _lightTheme(),
            home: Builder(
              builder: (ctx) => Scaffold(
                body: Center(
                  child: FilledButton(
                    onPressed: () => showUpdateSheet(ctx, upd, manifest),
                    child: const Text('打开更新'),
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
    await t.tap(find.text('打开更新'));
    await _pumpFrames(t, 15);

    expect(find.byType(GlassSheet), findsOneWidget);
    expect(find.text('立即更新'), findsOneWidget);
    expect(find.text('稍后'), findsOneWidget);
    expect(find.text('后台下载'), findsNothing);
    expect(find.text('加速设置'), findsNothing);
    expect(t.takeException(), isNull);

    await t.tap(find.byIcon(Icons.tune_rounded));
    await _pumpFrames(t, 15);
    expect(find.text('Cloudflare 下载加速设置'), findsOneWidget);
    await t.tap(find.text('完成'));
    await _pumpFrames(t, 10);
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('exportCloneData：合并且使用 GlassSheet，单分身跳过范围选择', (t) async {
    _setNarrowScreen(t);
    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
    ]);
    native.install(t);
    FakeNative.virtualAvailable = true;
    final prefs = await _freshPrefs(_singleClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: Effects(
          reduced: true,
          child: MaterialApp(
            theme: _lightTheme(),
            home: Builder(
              builder: (ctx) => Scaffold(
                body: Center(
                  child: FilledButton(
                    onPressed: () => exportCloneData(ctx),
                    child: const Text('导出分身'),
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 15);
    await t.tap(find.text('导出分身'));
    await _pumpFrames(t, 15);

    expect(find.byType(GlassSheet), findsOneWidget);
    expect(find.text('备份分身数据'), findsOneWidget);
    expect(find.text('将备份：微信'), findsOneWidget);
    expect(find.byType(ChoiceChip), findsNothing);
    expect(find.text('分享'), findsOneWidget);
    expect(find.text('保存到文件'), findsOneWidget);
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('SnapshotSection：创建状态快照自动预填默认名称', (t) async {
    _setNarrowScreen(t);
    final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
    native.install(t);
    FakeNative.virtualAvailable = true;
    final prefs = await _freshPrefs(_singleClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: Effects(
          reduced: true,
          child: MaterialApp(
            theme: _lightTheme(),
            home: Scaffold(
              body: ListView(
                children: [SnapshotSection(clone: store.clones.first)],
              ),
            ),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 15);

    await t.tap(find.text('创建状态快照'));
    await _pumpFrames(t, 15);
    final tf = t.widget<TextField>(find.byType(TextField));
    expect(tf.controller?.text, startsWith('快照 '));
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('WebDavBackupScreen：一键预设坚果云地址且默认收起远端路径', (t) async {
    _setNarrowScreen(t);
    final native = FakeNative();
    native.install(t);
    final prefs = await _freshPrefs();

    await t.pumpWidget(
      buildProviders(
        prefs,
        child: Effects(
          reduced: true,
          child: MaterialApp(
            theme: _lightTheme(),
            home: const WebDavBackupScreen(),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 15);
    expect(find.text('远端备份文件路径'), findsNothing);
    expect(find.text('坚果云（推荐）'), findsOneWidget);

    await t.tap(find.text('坚果云（推荐）'));
    await _pumpFrames(t, 10);
    final urlField = t.widget<TextField>(find.byType(TextField).first);
    expect(urlField.controller?.text, 'https://dav.jianguoyun.com/dav');
    expect(t.takeException(), isNull);

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });
}
