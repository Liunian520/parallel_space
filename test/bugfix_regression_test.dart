import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:parallel_space/models/app_info.dart';
import 'package:parallel_space/models/location_models.dart';
import 'package:parallel_space/screens/settings_screen.dart';
import 'package:parallel_space/services/native_bridge.dart';
import 'package:parallel_space/services/telemetry_service.dart';
import 'package:parallel_space/services/update_service.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/state/location_store.dart';
import 'package:parallel_space/state/private_space_store.dart';
import 'package:parallel_space/state/settings_store.dart';
import 'package:parallel_space/widgets/section_tile.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'fake_native.dart';

Future<SharedPreferences> _freshPrefs([Map<String, Object> values = const {}]) async {
  SharedPreferences.setMockInitialValues(values);
  return SharedPreferences.getInstance();
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('Bugfix regressions', () {
    test('CloneStore persists armed ephemeral burn UIDs across cold-start reload while keeping CloneApp JSON transient', () async {
      final prefs = await _freshPrefs({'clones.v1.userOnly': true});
      final store1 = CloneStore(prefs);
      store1.debugSetStatus(const WorkProfileStatus(state: WorkState.ready));
      store1.addFromApp(AppInfo(packageName: 'com.example.anon', name: 'Anon', version: '1.0'));
      final clone = store1.byPackage('com.example.anon')!;
      store1.update(clone, (c) {
        c.ephemeral = true;
        c.autoBurnOnReturn = true;
        c.pendingBurn = true;
      });
      store1.setArmedForBurn(clone, true);
      expect(clone.armedForBurn, isTrue);
      expect(clone.toJson().containsKey('pb'), isFalse);
      expect(clone.toJson().containsKey('ab'), isFalse);

      final store2 = CloneStore(prefs);
      final reloaded = store2.byPackage('com.example.anon')!;
      expect(reloaded.armedForBurn, isTrue);
      expect(reloaded.pendingBurn, isFalse);

      store2.setArmedForBurn(reloaded, false);
      expect(CloneStore(prefs).byPackage('com.example.anon')!.armedForBurn, isFalse);
    });

    test('LocationStore.startRoute returns MockResult directly without duplicate startMock calls', () async {
      final prefs = await _freshPrefs();
      final loc = LocationStore(prefs);
      addTearDown(loc.dispose);

      // Fewer than 2 route points returns MockResult.error immediately without calling native.
      const ch = MethodChannel('parallel_space/native');
      var startMockCalls = 0;
      NativeBridge.debugIsAndroid = true;
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(ch, (call) async {
        if (call.method == 'startMock') {
          startMockCalls++;
          return 'not_mock_app';
        }
        return null;
      });
      addTearDown(() {
        NativeBridge.debugIsAndroid = null;
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(ch, null);
      });

      final tooShort = MockRoute(
        id: 'short',
        name: 'Short',
        points: const [GeoPoint(39.9, 116.4)],
      );
      expect(await loc.startRoute(tooShort, 'w:com.t.app'), MockResult.error);
      expect(startMockCalls, 0);

      final valid = MockRoute(
        id: 'valid',
        name: 'Valid',
        points: const [GeoPoint(39.9, 116.4), GeoPoint(39.91, 116.41)],
      );
      expect(await loc.startRoute(valid, 'w:com.t.app'), MockResult.notMockApp);
      expect(startMockCalls, 1);
      expect(loc.isActive, isFalse);
    });

    test('CloneStore.importClones replace=true preserves userAdded, deviceIdIsolated, ephemeral, and autoBurnOnReturn', () async {
      final prefs = await _freshPrefs({'clones.v1.userOnly': true});
      final store = CloneStore(prefs);
      store.debugSetStatus(const WorkProfileStatus(state: WorkState.ready));
      store.addFromApp(AppInfo(packageName: 'com.t.keep', name: 'KeepApp', version: '1.0'));
      final orig = store.byPackage('com.t.keep')!;
      store.update(orig, (c) {
        c.customLabel = '自定义名';
        c.fingerprintLock = true;
        c.passwordLock = true;
        c.deviceIdIsolated = true;
        c.ephemeral = true;
        c.autoBurnOnReturn = false;
      });

      final res = store.importClones(const [], replace: true);
      expect(res.applied, 0);
      expect(res.missing, 0);

      final after = store.byPackage('com.t.keep')!;
      expect(after.userAdded, isTrue);
      expect(after.deviceIdIsolated, isTrue);
      expect(after.ephemeral, isTrue);
      expect(after.autoBurnOnReturn, isFalse);
      // Mutable configuration flags reset on replace=true
      expect(after.customLabel, isNull);
      expect(after.fingerprintLock, isFalse);
      expect(after.passwordLock, isFalse);
    });

    test('PrivateSpaceStore.changePin requires unlocked state', () async {
      final prefs = await _freshPrefs();
      final priv = PrivateSpaceStore(prefs);
      expect(priv.setPin('1234'), isTrue);
      priv.lock();
      expect(priv.unlocked, isFalse);
      expect(priv.changePin('5678'), isFalse);
      expect(priv.unlockWithPin('5678'), 'wrong');
      expect(priv.unlockWithPin('1234'), 'ok');
      expect(priv.changePin('5678'), isTrue);
      priv.lock();
      expect(priv.unlockWithPin('5678'), 'ok');
    });

    testWidgets('SettingsScreen preserves 4 SectionCard layout invariant', (t) async {
      final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
      native.install(t);
      FakeNative.virtualAvailable = true;
      await t.binding.setSurfaceSize(const Size(411, 2000));
      addTearDown(() => t.binding.setSurfaceSize(null));

      final prefs = await _freshPrefs();
      final client = MockClient((_) async => http.Response('{"ok":true,"data":{}}', 200));
      final store = CloneStore(prefs);
      await store.refresh();
      final tel = TelemetryService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );
      final upd = UpdateService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );

      await t.pumpWidget(
        MultiProvider(
          providers: [
            ChangeNotifierProvider.value(value: store),
            ChangeNotifierProvider.value(value: SettingsStore(prefs)),
            ChangeNotifierProvider(create: (_) => LocationStore(prefs)),
            ChangeNotifierProvider(create: (_) => PrivateSpaceStore(prefs)..attach()),
            ChangeNotifierProvider.value(value: upd),
            ChangeNotifierProvider.value(value: tel),
          ],
          child: const MaterialApp(home: SettingsScreen()),
        ),
      );
      await t.pump();

      expect(find.byType(SectionCard), findsNWidgets(4));
      expect(find.text('工具箱显示范围'), findsOneWidget);

      await t.tap(find.text('工具箱显示范围'));
      await t.pumpAndSettle();
      expect(find.text('桌面及其他应用也保留'), findsOneWidget);
      await t.tap(find.text('桌面及其他应用也保留'));
      await t.pumpAndSettle();
      expect(native.methods, contains('setToolboxOnlyInClone'));
      expect(native.toolboxOnlyInClone, isFalse);
      expect(prefs.getBool('s.toolboxOnlyInClone'), isFalse);
    });

    testWidgets('SettingsScreen narrow 320x568 @ 1.3x has no overflow', (t) async {
      final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
      native.install(t);
      FakeNative.virtualAvailable = true;
      await t.binding.setSurfaceSize(const Size(320, 568));
      addTearDown(() => t.binding.setSurfaceSize(null));

      final prefs = await _freshPrefs();
      final client = MockClient((_) async => http.Response('{"ok":true,"data":{}}', 200));
      final store = CloneStore(prefs);
      await store.refresh();
      final tel = TelemetryService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );
      final upd = UpdateService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );

      await t.pumpWidget(
        MultiProvider(
          providers: [
            ChangeNotifierProvider.value(value: store),
            ChangeNotifierProvider.value(value: SettingsStore(prefs)),
            ChangeNotifierProvider(create: (_) => LocationStore(prefs)),
            ChangeNotifierProvider(create: (_) => PrivateSpaceStore(prefs)..attach()),
            ChangeNotifierProvider.value(value: upd),
            ChangeNotifierProvider.value(value: tel),
          ],
          child: MediaQuery(
            data: const MediaQueryData(size: Size(320, 568), textScaler: TextScaler.linear(1.3)),
            child: const MaterialApp(home: SettingsScreen()),
          ),
        ),
      );
      await t.pumpAndSettle();
      expect(t.takeException(), isNull);
    });
  });
}
