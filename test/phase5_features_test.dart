import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/main.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/screens/shizuku_clone_screen.dart';
import 'package:parallel_space/screens/vault_screen.dart';
import 'package:parallel_space/screens/webdav_backup_screen.dart';
import 'package:parallel_space/services/update_manifest.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/widgets/privacy_sandbox_section.dart';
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
  return {
    'clones.v1.userOnly': true,
    'clones.v1.listPolicy': 3,
    'clones.v1': jsonEncode([a.toJson()]),
  };
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('PrivacySandboxSection：窄屏切换独立虚拟相册开关无溢出', (t) async {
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

    expect(find.text('独立虚拟相册'), findsOneWidget);
    await t.ensureVisible(find.byType(Switch).at(2));
    await _pumpFrames(t, 5);
    await t.tap(find.byType(Switch).at(2));
    await _pumpFrames(t, 20);
    expect(native.clonePrivacy['com.tencent.mm#0']?['albumIsolation'], isTrue);
  });

  testWidgets('VaultScreen：支持开启/关闭可选硬件加密锁并完整解锁流程', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(320, 568) * 2;
    t.platformDispatcher.textScaleFactorTestValue = 1.3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);

    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
    ]);
    native.vault.add({
      'id': 'v1',
      'pkg': 'com.tencent.mm',
      'clone': 'w:com.tencent.mm',
      'label': '主号',
      'user': 'alice',
      'pass': 'secret',
      'note': '',
      'totp': '',
    });
    native.install(t);
    final prefs = await _freshPrefs(_dualClonePrefs());

    await t.pumpWidget(buildProviders(prefs, child: const MaterialApp(home: VaultScreen())));
    await _pumpFrames(t, 25);
    expect(find.text('主号'), findsOneWidget);

    await t.tap(find.byIcon(Icons.no_encryption_gmailerrorred_rounded));
    await _pumpFrames(t, 15);
    expect(find.text('开启密码本硬件加密？'), findsOneWidget);
    await t.tap(find.widgetWithText(FilledButton, '开启加密'));
    await _pumpFrames(t, 25);
    expect(native.vaultEncrypted, isTrue);

    // 模拟锁屏/超时后重新进入，验证拦截态与解锁闭环
    native.vaultOpen = false;
    await t.pumpWidget(const SizedBox());
    await t.pump();
    await t.pumpWidget(buildProviders(prefs, child: const MaterialApp(home: VaultScreen())));
    await _pumpFrames(t, 25);

    expect(find.text('密码本已硬件加密锁定'), findsOneWidget);
    expect(find.text('解锁密码本'), findsOneWidget);
    await t.tap(find.text('解锁密码本'));
    await _pumpFrames(t, 25);
    expect(native.methods, contains('vaultUnlock'));
    expect(native.vaultOpen, isTrue);
    expect(find.text('主号'), findsOneWidget);

    await t.tap(find.byIcon(Icons.enhanced_encryption_rounded));
    await _pumpFrames(t, 15);
    await t.tap(find.widgetWithText(FilledButton, '关闭加密'));
    await _pumpFrames(t, 25);
    expect(native.vaultEncrypted, isFalse);
  });

  testWidgets('WebDavBackupScreen：保存配置、测试连通、端到端加密上传与恢复无溢出', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(320, 568) * 2;
    t.platformDispatcher.textScaleFactorTestValue = 1.3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);

    final native = FakeNative();
    native.install(t);
    final prefs = await _freshPrefs(_dualClonePrefs());

    await t.pumpWidget(buildProviders(prefs, child: const MaterialApp(home: WebDavBackupScreen())));
    await _pumpFrames(t, 20);

    final fields = find.byType(TextField);
    expect(fields, findsAtLeastNWidgets(3));
    await t.enterText(fields.at(0), 'https://dav.jianguoyun.com/dav');
    await t.enterText(fields.at(1), 'alice');
    await t.enterText(fields.at(2), 'appkey');
    await _pumpFrames(t, 5);

    await t.ensureVisible(find.text('保存配置'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('保存配置'));
    await _pumpFrames(t, 15);
    expect(native.methods, contains('webdavSaveConfig'));

    ScaffoldMessenger.of(t.element(find.byType(WebDavBackupScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.text('测试连接'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('测试连接'));
    await _pumpFrames(t, 15);
    expect(native.methods, contains('webdavTest'));

    final sc = find.byType(Scrollable).first;
    ScaffoldMessenger.of(t.element(find.byType(WebDavBackupScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    for (var i = 0; i < 10 && find.text('下载并恢复').evaluate().isEmpty; i++) {
      await t.drag(sc, const Offset(0, -240), warnIfMissed: false);
      await t.pump(const Duration(milliseconds: 50));
    }

    await t.ensureVisible(find.byType(TextField).last);
    await _pumpFrames(t, 5);
    await t.enterText(find.byType(TextField).last, 'pass1234');
    await _pumpFrames(t, 5);

    await t.ensureVisible(find.text('加密上传备份'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('加密上传备份'));
    await _pumpFrames(t, 20);
    expect(native.webdavUploadedBackup, isNotEmpty);

    ScaffoldMessenger.of(t.element(find.byType(WebDavBackupScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.text('下载并恢复'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('下载并恢复'));
    await _pumpFrames(t, 20);
    expect(find.text('导入备份'), findsOneWidget);
    await t.tap(find.widgetWithText(FilledButton, '合并'));
    await _pumpFrames(t, 20);
  });

  testWidgets('ShizukuCloneScreen：创建原生用户、安装并启动应用在窄屏无溢出', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(320, 568) * 2;
    t.platformDispatcher.textScaleFactorTestValue = 1.3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);

    final native = FakeNative(
      personal: [FakeNative.app('com.tencent.mm', '微信')],
    )
      ..shizukuCloneInstalled = true
      ..shizukuCloneRunning = true
      ..shizukuCloneGranted = true;
    native.install(t);

    await t.pumpWidget(const MaterialApp(home: ShizukuCloneScreen()));
    await _pumpFrames(t, 20);

    expect(find.text('Shizuku 已安装'), findsOneWidget);
    expect(find.text('服务运行中'), findsOneWidget);
    expect(find.text('已授权'), findsOneWidget);

    await t.ensureVisible(find.text('创建原生分身空间'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('创建原生分身空间'));
    await _pumpFrames(t, 25);
    expect(native.methods, contains('shizukuCloneEnsureUser'));
    expect(find.text('原生用户 999 内应用'), findsOneWidget);

    ScaffoldMessenger.of(t.element(find.byType(ShizukuCloneScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.text('安装应用'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('安装应用'));
    await _pumpFrames(t, 20);
    await t.tap(find.text('微信').last);
    await _pumpFrames(t, 25);
    expect(native.methods, contains('shizukuCloneInstall'));
    expect(find.text('微信'), findsOneWidget);

    ScaffoldMessenger.of(t.element(find.byType(ShizukuCloneScreen))).clearSnackBars();
    await _pumpFrames(t, 5);
    await t.ensureVisible(find.text('启动'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('启动'));
    await _pumpFrames(t, 15);
    expect(native.methods, contains('shizukuCloneLaunch'));
  });

  test('BootstrapPayload.tryParse 解析云端机型规则配置 oem_rules', () {
    final payload = BootstrapPayload.tryParse({
      'ok': true,
      'data': {
        'maintenance': {'enabled': false, 'message': ''},
        'config': {
          'custom': {
            'oem_rules': {
              'version': 7,
              'families': {
                'XIAOMI': {
                  'overlay': [
                    {'action': 'miui.intent.action.APP_PERM_EDITOR'},
                  ],
                },
              },
            },
          },
        },
      },
    });
    expect(payload, isNotNull);
    expect(payload!.oemRulesJson, isNotNull);
    expect(payload.oemRulesJson, isNotEmpty);
    final decoded = jsonDecode(payload.oemRulesJson!) as Map<String, dynamic>;
    expect(decoded['version'], 7);
    expect((decoded['families'] as Map)['XIAOMI'], isA<Map>());
  });
}
