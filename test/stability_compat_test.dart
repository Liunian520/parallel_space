import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:parallel_space/config/app_version.dart';
import 'package:parallel_space/main.dart';
import 'package:parallel_space/models/app_info.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/screens/add_clone_screen.dart';
import 'package:parallel_space/screens/clone_detail_screen.dart';
import 'package:parallel_space/screens/shizuku_clone_screen.dart';
import 'package:parallel_space/services/native_bridge.dart';
import 'package:parallel_space/services/update_manifest.dart';
import 'package:parallel_space/services/update_service.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/theme/app_theme.dart';
import 'package:parallel_space/widgets/compat_mode_section.dart';
import 'package:parallel_space/widgets/glass.dart';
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

void _setScreen(WidgetTester t, Size size, {double textScale = 1.0}) {
  t.view.devicePixelRatio = 2;
  t.view.physicalSize = size * 2;
  t.platformDispatcher.textScaleFactorTestValue = textScale;
  addTearDown(t.view.reset);
  addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);
}

Map<String, Object> _singleClonePrefs() {
  final c1 = CloneApp(
    uid: 'w:com.phoenix.read',
    packageName: 'com.phoenix.read',
    appName: '红果免费短剧',
    version: '6.3.9',
    category: AppCategory.video,
    userAdded: true,
  );
  return {
    'clones.v1.userOnly': true,
    'clones.v1.listPolicy': 3,
    'clones.v1': jsonEncode([c1.toJson()]),
  };
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('NativeBridge 兼容模式通道往返', () {
    testWidgets('getCloneCompatMode / setCloneCompatMode / clearCloneCrashGuard 与 deleteVirtual 清理', (t) async {
      final native = FakeNative(work: [
        {...FakeNative.app('com.phoenix.read', '红果免费短剧'), 'userId': 0},
      ]);
      native.install(t);
      FakeNative.virtualAvailable = true;

      final def = await NativeBridge.getCloneCompatMode('com.phoenix.read', userId: 0);
      expect(def['compatMode'], isFalse);
      expect(def['universalBinderGuard'], isTrue);
      expect(def['skipWindowInsets'], isFalse);

      final saved = await NativeBridge.setCloneCompatMode(
        pkg: 'com.phoenix.read',
        userId: 0,
        compatMode: true,
        universalBinderGuard: false,
        skipWindowInsets: true,
      );
      expect(saved['r'], 'ok');
      expect(saved['compatMode'], isTrue);
      expect(saved['universalBinderGuard'], isFalse);
      expect(saved['skipWindowInsets'], isTrue);

      final loaded = await NativeBridge.getCloneCompatMode('com.phoenix.read', userId: 0);
      expect(loaded['compatMode'], isTrue);
      expect(loaded['universalBinderGuard'], isFalse);
      expect(loaded['skipWindowInsets'], isTrue);

      native.cloneCrashGuard['com.phoenix.read#0'] = {'crashCount': 2, 'autoRescued': true};
      await NativeBridge.clearCloneCrashGuard('com.phoenix.read', userId: 0);
      expect(native.cloneCrashGuard.containsKey('com.phoenix.read#0'), isFalse);

      await NativeBridge.deleteVirtual('com.phoenix.read', userId: 0);
      final afterDelete = await NativeBridge.getCloneCompatMode('com.phoenix.read', userId: 0);
      expect(afterDelete['compatMode'], isFalse);
      expect(afterDelete['universalBinderGuard'], isTrue);
    });
  });

  group('CompatModeSection 与 CloneDetailScreen 集成', () {
    testWidgets('开关极简兼容模式、通用守卫与窗口边距，并支持跳转 Shizuku 原生引擎', (t) async {
      _setScreen(t, const Size(411, 891));
      final native = FakeNative(work: [
        {...FakeNative.app('com.phoenix.read', '红果免费短剧'), 'userId': 0},
      ]);
      native.cloneRuntimeSeed['com.phoenix.read#0'] = {
        'running': true,
        'pids': [5001],
        'memoryKb': 40960,
      };
      native.install(t);
      FakeNative.virtualAvailable = true;

      final prefs = await _freshPrefs(_singleClonePrefs());
      await t.pumpWidget(
        buildProviders(prefs, child: const MaterialApp(home: CloneDetailScreen(uid: 'w:com.phoenix.read'))),
      );
      await t.pump();
      await t.element(find.byType(CloneDetailScreen)).read<CloneStore>().refresh();
      await _pumpFrames(t, 20);

      await t.scrollUntilVisible(find.text('稳定性与兼容'), 250, scrollable: find.byType(Scrollable).first);
      expect(find.byType(CompatModeSection), findsOneWidget);
      expect(find.text('极简兼容模式'), findsOneWidget);
      expect(find.text('通用系统服务守卫'), findsOneWidget);
      expect(find.text('关闭窗口边距干预'), findsOneWidget);

      // 1. 先切换「关闭窗口边距干预」
      final insetSwitchFinder = find.descendant(
        of: find.ancestor(of: find.text('关闭窗口边距干预'), matching: find.byType(ListTile)),
        matching: find.byType(Switch),
      );
      await t.ensureVisible(insetSwitchFinder);
      await _pumpFrames(t, 4);
      await t.tap(insetSwitchFinder);
      await _pumpFrames(t, 12);
      expect(native.cloneCompatMode['com.phoenix.read#0']?['skipWindowInsets'], isTrue);

      // 2. 开启「极简兼容模式」后，「关闭窗口边距干预」自动变为禁用且显示开启态
      final compatSwitchFinder = find.descendant(
        of: find.ancestor(of: find.text('极简兼容模式'), matching: find.byType(ListTile)),
        matching: find.byType(Switch),
      );
      await t.ensureVisible(compatSwitchFinder);
      await _pumpFrames(t, 4);
      await t.tap(compatSwitchFinder);
      await _pumpFrames(t, 12);
      expect(native.cloneCompatMode['com.phoenix.read#0']?['compatMode'], isTrue);
      expect(find.text('极简兼容模式已自动关闭窗口边距干预'), findsOneWidget);
      final disabledInsetSwitch = t.widget<Switch>(insetSwitchFinder);
      expect(disabledInsetSwitch.onChanged, isNull);
      expect(disabledInsetSwitch.value, isTrue);

      // 3. 切换「通用系统服务守卫」
      final guardSwitchFinder = find.descendant(
        of: find.ancestor(of: find.text('通用系统服务守卫'), matching: find.byType(ListTile)),
        matching: find.byType(Switch),
      );
      await t.ensureVisible(guardSwitchFinder);
      await _pumpFrames(t, 4);
      await t.tap(guardSwitchFinder);
      await _pumpFrames(t, 12);
      expect(native.cloneCompatMode['com.phoenix.read#0']?['universalBinderGuard'], isFalse);

      // 4. 点击「改用 Shizuku 原生极稳引擎」跳转到 ShizukuCloneScreen
      await t.scrollUntilVisible(find.text('改用 Shizuku 原生极稳引擎'), 200, scrollable: find.byType(Scrollable).first);
      await _pumpFrames(t, 4);
      await t.tap(find.text('改用 Shizuku 原生极稳引擎'));
      await _pumpFrames(t, 20);
      expect(find.byType(ShizukuCloneScreen), findsOneWidget);
    });

    testWidgets('连续异常自救与 Shizuku 推荐横幅展示、窄屏无溢出及「知道了」清除', (t) async {
      for (final scenario in ['autoRescued', 'recommendShizuku']) {
        for (final dark in [false, true]) {
          _setScreen(t, const Size(320, 568), textScale: 1.3);
          final native = FakeNative(work: [
            {...FakeNative.app('com.phoenix.read', '红果免费短剧'), 'userId': 0},
          ]);
          native.appCompatRules['com.phoenix.read'] = {
            'compatMode': true,
            'universalBinderGuard': true,
            'skipWindowInsets': false,
            'recommendShizuku': false,
            'note': '云端推荐极简模式',
          };
          native.cloneCrashGuard['com.phoenix.read#0'] = {
            'crashCount': 2,
            'lastCrashReason': 'GUEST_STALL_9.5S',
            'autoRescued': scenario == 'autoRescued',
            'recommendShizuku': scenario == 'recommendShizuku',
          };
          native.install(t);
          FakeNative.virtualAvailable = true;

          final prefs = await _freshPrefs({
            ..._singleClonePrefs(),
            's.theme': dark ? 2 : 1,
          });
          final clone = CloneApp(
            uid: 'w:com.phoenix.read',
            packageName: 'com.phoenix.read',
            appName: '红果免费短剧',
            version: '6.3.9',
            category: AppCategory.video,
            userAdded: true,
          );
          final theme = AppTheme.build(
            ColorScheme.fromSeed(
              seedColor: const Color(0xFF2F7CF6),
              brightness: dark ? Brightness.dark : Brightness.light,
            ),
          );

          await t.pumpWidget(
            buildProviders(
              prefs,
              child: Effects(
                reduced: true,
                child: MaterialApp(
                  theme: theme,
                  home: Scaffold(
                    body: SingleChildScrollView(
                      padding: const EdgeInsets.all(16),
                      child: CompatModeSection(
                        key: ValueKey('$scenario-$dark'),
                        clone: clone,
                      ),
                    ),
                  ),
                ),
              ),
            ),
          );
          await t.element(find.byType(CompatModeSection)).read<CloneStore>().refresh();
          await _pumpFrames(t, 15);
          expect(find.byType(CompatModeSection), findsOneWidget);
          expect(t.takeException(), isNull);
          expect(find.text('知道了'), findsOneWidget);

          if (!dark && scenario == 'autoRescued') {
            expect(find.textContaining('已自动为你开启极简兼容模式'), findsOneWidget);
            expect(find.textContaining('云端推荐极简模式'), findsOneWidget);
            await t.tap(find.text('知道了'));
            await _pumpFrames(t, 10);
            expect(native.methods, contains('clearCloneCrashGuard'));
            expect(native.cloneCrashGuard.containsKey('com.phoenix.read#0'), isFalse);
          } else if (!dark && scenario == 'recommendShizuku') {
            expect(find.textContaining('建议改用 Shizuku 原生极稳引擎'), findsOneWidget);
          }
        }
      }
    });
  });

  group('云端应用兼容规则 Bootstrap 同步', () {
    testWidgets('BootstrapPayload.tryParse 解析 app_compat_rules 且 UpdateService 自动同步原生', (t) async {
      final native = FakeNative();
      native.install(t);
      final prefs = await _freshPrefs();

      final mockClient = MockClient((req) async {
        expect(req.url.path, contains('/api/v1/app/bootstrap'));
        return http.Response(
          jsonEncode({
            'ok': true,
            'data': {
              'maintenance': {'enabled': false, 'message': ''},
              'update': {'has_update': false, 'message': '已是最新'},
              'config': {
                'auto_check_enabled': true,
                'custom': {
                  'app_compat_rules': {
                    'version': 5,
                    'apps': {
                      'com.phoenix.read': {
                        'compatMode': true,
                        'universalBinderGuard': true,
                        'skipWindowInsets': true,
                        'recommendShizuku': false,
                        'note': '测试云端应用规则',
                      },
                    },
                  },
                },
              },
            },
          }),
          200,
          headers: {'content-type': 'application/json; charset=utf-8'},
        );
      });

      final service = UpdateService(
        prefs,
        httpClient: mockClient,
        versionProvider: () async => (
          packageName: 'com.parallelspace.parallel_space',
          code: kAppVersionCode,
          name: kAppVersionName,
        ),
      );

      final result = await service.check(force: true);
      await _pumpFrames(t, 5);
      expect(result.fromBootstrap, isTrue);
      expect(native.methods, contains('syncAppCompatRules'));
      expect(native.appCompatRuleVersion, 5);
      expect(native.appCompatRules['com.phoenix.read']?['compatMode'], isTrue);
      expect(native.appCompatRules['com.phoenix.read']?['note'], '测试云端应用规则');

      final parsed = BootstrapPayload.tryParse({
        'ok': true,
        'data': {
          'maintenance': {'enabled': false, 'message': ''},
          'config': {
            'custom': {
              'app_compat_rules': '{"version":8,"apps":{"com.demo.app":{"compatMode":true}}}',
            },
          },
        },
      });
      expect(parsed?.appCompatRulesJson, contains('"version":8'));
    });
  });

  group('AddCloneScreen Shizuku 极稳引擎分流引导', () {
    testWidgets('顶部提示跳转与克隆失败弹窗均提供 Shizuku 原生引擎入口', (t) async {
      _setScreen(t, const Size(411, 891));
      final native = FakeNative(
        personal: [
          FakeNative.app('com.bank.app', '某银行', cat: 'productivity'),
        ],
      );
      native.cloneResult = 'rejected';
      native.install(t);
      FakeNative.virtualAvailable = true;

      final prefs = await _freshPrefs({
        'clones.v1.userOnly': true,
        'clones.v1.listPolicy': 3,
        'clones.v1': '[]',
      });

      await t.pumpWidget(
        buildProviders(prefs, child: const MaterialApp(home: AddCloneScreen())),
      );
      await t.element(find.byType(AddCloneScreen)).read<CloneStore>().refresh();
      await _pumpFrames(t, 20);

      expect(find.text('顽固应用闪退？试试 Shizuku 原生极稳引擎 →'), findsOneWidget);

      // 触发克隆失败弹窗，验证「改用 Shizuku 原生引擎」按钮可跳转
      await t.tap(find.text('某银行'));
      await _pumpFrames(t, 15);
      await t.tap(find.text('创建分身'));
      await _pumpFrames(t, 15);

      expect(find.text('无法创建分身'), findsOneWidget);
      expect(find.text('改用 Shizuku 原生引擎'), findsOneWidget);

      await t.tap(find.text('改用 Shizuku 原生引擎'));
      await _pumpFrames(t, 20);
      expect(find.byType(ShizukuCloneScreen), findsOneWidget);
    });
  });
}
