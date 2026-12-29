import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/models/location_models.dart';
import 'package:parallel_space/screens/vault_screen.dart';
import 'package:parallel_space/services/native_bridge.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/state/location_store.dart';
import 'package:parallel_space/widgets/location_section.dart';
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

  testWidgets('VaultScreen：支持 TOTP 密钥校验、实时预览、保存与复制验证码', (t) async {
    final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
    native.install(t);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs(_dualClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: const MaterialApp(
          home: VaultScreen(initialPackage: 'w:com.tencent.mm', openEditor: true),
        ),
      ),
    );
    await t.pump();
    await _pumpFrames(t, 25);

    // Editor opens automatically; enter label, username, password, invalid TOTP first
    final fields = find.byType(TextField);
    expect(fields, findsAtLeastNWidgets(6));
    await t.enterText(fields.at(1), '主账号');
    await t.enterText(fields.at(2), 'alice@example.com');
    await t.enterText(fields.at(3), 'pass123');
    await t.enterText(fields.at(4), 'not-valid-base32!');
    await t.pump();

    expect(find.textContaining('密钥格式无效'), findsOneWidget);
    await t.tap(find.widgetWithText(FilledButton, '保存'));
    await _pumpFrames(t, 15);
    expect(native.methods.where((m) => m == 'vaultUpsert'), isEmpty);

    // Replace with valid RFC 6238 Base32 secret -> live 6-digit preview shown
    await t.enterText(fields.at(4), 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ');
    await t.pump();
    expect(find.textContaining('预览动态码：'), findsOneWidget);

    await t.tap(find.widgetWithText(FilledButton, '保存'));
    await _pumpFrames(t, 25);

    final upserts = native.calls.where((c) => c.method == 'vaultUpsert').toList();
    expect(upserts, hasLength(1));
    expect((upserts.single.arguments as Map)['totp'], 'GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ');

    // Vault list tile shows 2FA countdown and Copy OTP action
    expect(find.textContaining('2FA · '), findsOneWidget);
    expect(find.text('复制验证码'), findsOneWidget);

    await t.tap(find.text('复制验证码'));
    await _pumpFrames(t, 10);

    final copies = native.calls.where((c) => c.method == 'vaultCopy').toList();
    expect(copies, hasLength(1));
    expect((copies.single.arguments as Map)['which'], 'totp');
    expect(find.text('已复制 2FA 验证码'), findsOneWidget);

    // Unmount so periodic 1s TOTP ticker disposes cleanly
    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  testWidgets('LocationSection：默认仅此分身生效、双分身互不干扰、切系统全局才调用 startMock', (t) async {
    final native = FakeNative(
      work: [
        FakeNative.app('com.tencent.mm', '微信'),
        {'pkg': 'com.tencent.mm', 'label': '微信', 'userId': 1},
      ],
    );
    native.install(t);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs(_dualClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();
    final loc = LocationStore(prefs);
    addTearDown(loc.stopRoute);

    final cloneA = store.clones.first;
    final cloneB = store.clones[1];

    Widget buildHost(CloneApp target) => MultiProvider(
          providers: [
            ChangeNotifierProvider.value(value: store),
            ChangeNotifierProvider.value(value: loc),
          ],
          child: MaterialApp(
            home: Scaffold(
              body: SingleChildScrollView(
                child: LocationSection(clone: target),
              ),
            ),
          ),
        );

    await t.pumpWidget(buildHost(cloneA));
    await _pumpFrames(t, 5);

    // Turn on mock location switch for cloneA and wait for AnimatedCrossFade
    await t.tap(find.byType(Switch).first);
    await _pumpFrames(t, 20);

    // Virtual engine available -> scope selector shown, defaults to 'clone'
    expect(find.text('生效范围'), findsOneWidget);
    expect(find.text('仅此分身（推荐）'), findsOneWidget);
    expect(find.text('系统全局'), findsOneWidget);
    expect(cloneA.mockScope, 'clone');

    // Start location on cloneA -> uses setCloneLocation, NOT startMock
    await t.ensureVisible(find.text('开始模拟'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('开始模拟'));
    await _pumpFrames(t, 10);

    expect(native.methods.where((m) => m == 'startMock'), isEmpty);
    final setCallsA = native.calls.where((c) => c.method == 'setCloneLocation').toList();
    expect(setCallsA, hasLength(1));
    expect((setCallsA.single.arguments as Map)['pkg'], 'com.tencent.mm');
    expect((setCallsA.single.arguments as Map)['userId'], 0);
    expect((setCallsA.single.arguments as Map)['enabled'], true);
    expect(store.isCloneMocking(cloneA.uid), isTrue);

    // Switch detail panel to cloneB -> turn on mock switch -> stays independent & starts simultaneously
    await t.pumpWidget(buildHost(cloneB));
    await _pumpFrames(t, 5);
    await t.tap(find.byType(Switch).first);
    await _pumpFrames(t, 20);
    expect(find.text('开始模拟'), findsOneWidget);

    await t.ensureVisible(find.text('开始模拟'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('开始模拟'));
    await _pumpFrames(t, 10);

    expect(store.isCloneMocking(cloneA.uid), isTrue);
    expect(store.isCloneMocking(cloneB.uid), isTrue);
    expect(native.cloneLocations['com.tencent.mm#0']?['enabled'], true);
    expect(native.cloneLocations['com.tencent.mm#1']?['enabled'], true);
    expect(native.methods.where((m) => m == 'startMock'), isEmpty);

    // Switch cloneB to global scope -> stops cloneB per-clone mock first, then start calls startMock
    await t.ensureVisible(find.text('系统全局'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('系统全局'));
    await _pumpFrames(t, 10);
    expect(cloneB.mockScope, 'global');
    expect(store.isCloneMocking(cloneB.uid), isFalse);
    expect(store.isCloneMocking(cloneA.uid), isTrue);

    await t.ensureVisible(find.text('开始模拟'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('开始模拟'));
    await _pumpFrames(t, 10);
    expect(native.methods.where((m) => m == 'startMock'), hasLength(1));

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });

  test('LocationStore 与 CloneStore：单分身路线推进与删分身清理独立定位状态', () async {
    final native = FakeNative(
      work: [FakeNative.app('com.tencent.mm', '微信')],
    );
    native.install(null);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs(_dualClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();

    var now = DateTime(2026, 11, 25, 10, 0, 0);
    final loc = LocationStore(prefs, now: () => now);

    final cloneA = store.clones.first;
    final route = MockRoute(
      id: 'r1',
      name: '短路线',
      points: const [GeoPoint(39.9000, 116.4000), GeoPoint(39.9010, 116.4010)],
      speed: SpeedMode.walk,
    );

    final res = await loc.startRoute(
      route,
      cloneA.uid,
      perClone: true,
      packageName: cloneA.packageName,
      userId: cloneA.userId,
    );
    expect(res, MockResult.ok);
    expect(loc.isPerCloneRoute, isTrue);
    expect(native.methods.where((m) => m == 'startMock'), isEmpty);
    expect(native.methods.where((m) => m == 'setCloneLocation'), isNotEmpty);

    loc.stopRoute();
    expect(loc.isPerCloneRoute, isFalse);

    // CloneStore per-clone mock persistence & cleanup on remove
    store.setCloneMocking(cloneA.uid, true);
    final restored = CloneStore(prefs);
    expect(restored.isCloneMocking(cloneA.uid), isTrue);

    store.remove(cloneA.uid);
    expect(store.isCloneMocking(cloneA.uid), isFalse);
    final afterDelete = CloneStore(prefs);
    expect(afterDelete.isCloneMocking(cloneA.uid), isFalse);
  });
}
