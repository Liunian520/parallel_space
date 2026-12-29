import 'dart:convert';

import 'package:fake_async/fake_async.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/main.dart' show ParallelSpaceApp, buildProviders;
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/models/location_models.dart';
import 'package:parallel_space/screens/mock_location_screen.dart';
import 'package:parallel_space/services/native_bridge.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/state/location_store.dart';
import 'package:parallel_space/widgets/glass.dart';
import 'package:parallel_space/widgets/location_section.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'fake_native.dart';

Future<SharedPreferences> _freshPrefs([Map<String, Object> init = const {}]) async {
  SharedPreferences.setMockInitialValues(init);
  return SharedPreferences.getInstance();
}

void _setScreen(WidgetTester t, Size size, {double textScale = 1.0}) {
  t.view.physicalSize = size;
  t.view.devicePixelRatio = 1.0;
  t.platformDispatcher.textScaleFactorTestValue = textScale;
  addTearDown(() {
    t.view.resetPhysicalSize();
    t.view.resetDevicePixelRatio();
    t.platformDispatcher.clearTextScaleFactorTestValue();
  });
}

Future<void> _settle(WidgetTester t, [int n = 10]) async {
  for (var i = 0; i < n; i++) {
    await t.pump(const Duration(milliseconds: 50));
  }
}

Future<void> _scrollThrough(WidgetTester t) async {
  final list = find.byType(Scrollable).first;
  for (var i = 0; i < 6; i++) {
    await t.drag(list, const Offset(0, -350), warnIfMissed: false);
    await t.pump(const Duration(milliseconds: 40));
  }
  for (var i = 0; i < 6; i++) {
    await t.drag(list, const Offset(0, 350), warnIfMissed: false);
    await t.pump(const Duration(milliseconds: 40));
  }
}

Map<String, Object> _seededClonePrefs({
  String pkg = 'com.tencent.mm',
  String name = '微信',
  bool mockEnabled = true,
  double mockLat = 39.908722,
  double mockLng = 116.397499,
  String mockName = '北京天安门',
}) =>
    {
      'clones.v1.userOnly': true,
      'clones.v1.listPolicy': 3,
      'clones.v1': jsonEncode([
        CloneApp(
          uid: 'w:$pkg',
          packageName: pkg,
          appName: name,
          userId: 0,
          userAdded: true,
          mockEnabled: mockEnabled,
          mockLat: mockLat,
          mockLng: mockLng,
          mockName: mockName,
        ).toJson(),
      ]),
    };

void main() {
  group('P3 防瞬移智能顾问', () {
    test('TeleportAdvisor.evaluate 精准区分 safe / caution / high 并生成过渡路线', () {
      const beijing = GeoPoint(39.908722, 116.397499);
      const nearby = GeoPoint(39.912000, 116.401000); // < 1km
      const suburban = GeoPoint(40.100000, 116.397499); // ~21km
      const shanghai = GeoPoint(31.230416, 121.473701); // ~1068km

      final rSafe = TeleportAdvisor.evaluate(beijing, nearby, const Duration(seconds: 2));
      expect(rSafe.level, TeleportRiskLevel.safe);
      expect(rSafe.recommendedCooldownMinutes, 0);

      final rCaution = TeleportAdvisor.evaluate(beijing, suburban, const Duration(seconds: 30));
      expect(rCaution.level, TeleportRiskLevel.caution);
      expect(rCaution.impliedSpeedKmh, greaterThan(140));
      expect(rCaution.recommendedCooldownMinutes, greaterThan(0));

      final rHigh = TeleportAdvisor.evaluate(beijing, shanghai, const Duration(seconds: 10));
      expect(rHigh.level, TeleportRiskLevel.high);
      expect(rHigh.distanceKm, greaterThan(900));
      expect(rHigh.recommendedCooldownMinutes, greaterThanOrEqualTo(15));

      final rSlowTrip = TeleportAdvisor.evaluate(beijing, shanghai, const Duration(hours: 12));
      expect(rSlowTrip.level, TeleportRiskLevel.safe);

      final transit = TeleportAdvisor.buildTransitRoute(beijing, shanghai, name: '京沪线');
      expect(transit.id.startsWith('transit:'), isTrue);
      expect(transit.name, '京沪线');
      expect(transit.points, equals([beijing, shanghai]));
      expect(transit.speed, SpeedMode.drive);
      expect(transit.realisticPhysics, isTrue);
      expect(transit.loop, isFalse);
    });
  });

  group('P3 LocationStore 热调参、进度跳转与原生同步', () {
    test('Dart 回退模式下实时调倍速、切模式、切循环与 seekRoute 立即推坐标', () {
      final native = FakeNative();
      native.install(null);

      fakeAsync((async) {
        late LocationStore loc;
        final clk = async.getClock(DateTime(2026));
        _freshPrefs().then((p) => loc = LocationStore(p, now: clk.now));
        async.flushMicrotasks();

        final route = MockRoute(
          id: 'r_dart_p3',
          name: 'Dart 热调参测试',
          points: const [GeoPoint(30.25, 120.14), GeoPoint(30.26, 120.14)],
          speed: SpeedMode.walk,
          loop: false,
          realisticPhysics: true,
        );
        loc.startRoute(route, 'global');
        async.flushMicrotasks();
        expect(loc.isNativeRoutePlayback, isFalse);
        expect(loc.speedMultiplier, 1.0);

        loc.setSpeedMultiplier(2.5);
        expect(loc.speedMultiplier, 2.5);
        var lastUpd = native.calls.where((c) => c.method == 'updateMock').last;
        expect(((lastUpd.arguments as Map)['speed'] as num).toDouble(), greaterThan(2.5));

        loc.setRouteSpeedMode(SpeedMode.bike);
        expect(loc.activeRoute?.speed, SpeedMode.bike);

        loc.setRouteLoop(true);
        expect(loc.activeRoute?.loop, isTrue);

        loc.setRouteRealisticPhysics(false);
        expect(loc.activeRoute?.realisticPhysics, isFalse);

        loc.seekRoute(0.5);
        expect(loc.progress, closeTo(0.5, 0.02));
        lastUpd = native.calls.where((c) => c.method == 'updateMock').last;
        expect(((lastUpd.arguments as Map)['lat'] as num).toDouble(), closeTo(30.255, 1e-4));

        loc.stopRoute();
        loc.dispose();
      }, initialTime: DateTime(2026));
    });

    test('原生路线模式下热调参发 updateRoutePlayback，且 syncRoutePlaybackState 同步 speedMultiplier', () async {
      final native = FakeNative()..nativeRouteEnabled = true;
      native.install(null);
      final prefs = await _freshPrefs();
      final loc = LocationStore(prefs);
      addTearDown(loc.dispose);

      NativeBridge.onRoutePlaybackChanged = loc.syncRoutePlaybackState;
      NativeBridge.listen(onOpenClone: (_) {});
      addTearDown(() => NativeBridge.onRoutePlaybackChanged = null);

      final route = MockRoute(
        id: 'r_native_p3',
        name: '原生热调参',
        points: const [GeoPoint(30.25, 120.14), GeoPoint(30.26, 120.15)],
        speed: SpeedMode.walk,
      );
      await loc.startRoute(route, 'w:com.tencent.mm', perClone: true, packageName: 'com.tencent.mm', userId: 0);

      loc.setSpeedMultiplier(3.0);
      loc.setRouteSpeedMode(SpeedMode.drive);
      loc.setRouteLoop(true);
      loc.setRouteRealisticPhysics(false);
      loc.seekRoute(0.4);
      await loc.syncAdvancedParams(mode: 'clone', pkg: 'com.tencent.mm', userId: 0);

      final updCalls = native.calls.where((c) => c.method == 'updateRoutePlayback').toList();
      expect(updCalls.length, 5);
      expect(((updCalls[0].arguments as Map)['speedMultiplier'] as num).toDouble(), 3.0);
      expect(((updCalls[1].arguments as Map)['baseSpeedMps'] as num).toDouble(), SpeedMode.drive.mps);
      expect((updCalls[2].arguments as Map)['loop'], isTrue);
      expect((updCalls[3].arguments as Map)['realisticPhysics'], isFalse);
      expect(((updCalls[4].arguments as Map)['seekProgress'] as num).toDouble(), closeTo(0.4, 1e-6));

      final paramCall = native.calls.where((c) => c.method == 'updateLocationParams').last;
      expect((paramCall.arguments as Map)['mode'], 'clone');
      expect((paramCall.arguments as Map)['pkg'], 'com.tencent.mm');

      await FakeNative.emit('routePlaybackChanged', {
        'running': true,
        'paused': false,
        'finished': false,
        'mode': 'clone',
        'cloneUid': 'w:com.tencent.mm',
        'pkg': 'com.tencent.mm',
        'userId': 0,
        'routeId': 'r_native_p3',
        'routeName': '原生热调参',
        'lat': 30.255,
        'lng': 120.145,
        'progress': 0.5,
        'speedMps': 8.0,
        'speedMultiplier': 2.5,
        'loop': true,
        'baseSpeedMps': SpeedMode.drive.mps,
      });
      expect(loc.speedMultiplier, closeTo(2.5, 1e-6));
      loc.stopRoute();
    });
  });

  group('P3 UI 闭环：定位中心、分身详情与首页恢复横幅', () {
    testWidgets('MockLocationScreen：侧信道战绩、防瞬移过渡建议、热倍速进度条及 320x568@1.3x 零溢出', (t) async {
      final native = FakeNative(
        work: [FakeNative.app('com.tencent.mm', '微信')],
        personal: [FakeNative.app('com.tencent.mm', '微信')],
      )
        ..state = 'ready'
        ..nativeRouteEnabled = true
        ..cloneLocationStats = {
          'com.tencent.mm#0': {
            'wifiBlocked': 7,
            'cellBlocked': 3,
            'locationServed': 42,
            'updatedAtMs': 1700000000,
          },
        };
      native.install(t);
      FakeNative.virtualAvailable = true;
      addTearDown(() => FakeNative.virtualAvailable = false);

      final prefs = await _freshPrefs(_seededClonePrefs());
      _setScreen(t, const Size(411, 900));

      await t.pumpWidget(
        buildProviders(
          prefs,
          child: const MaterialApp(
            home: MockLocationScreen(initialTargetUid: 'w:com.tencent.mm'),
          ),
        ),
      );
      await t.pump();
      await t.element(find.byType(MockLocationScreen)).read<CloneStore>().refresh();
      await _settle(t, 15);

      // 开启分身定点定位，展示侧信道真实拦截统计
      final startStatic = find.text('开始分身独立定位');
      await t.scrollUntilVisible(startStatic, 240, scrollable: find.byType(Scrollable).first);
      await t.ensureVisible(startStatic);
      await _settle(t, 4);
      await t.tap(startStatic);
      await _settle(t, 10);
      await t.scrollUntilVisible(
        find.textContaining('已拦截 Wi-Fi 7 次'),
        -120,
        scrollable: find.byType(Scrollable).first,
      );
      expect(find.textContaining('已拦截 Wi-Fi 7 次'), findsOneWidget);
      expect(find.textContaining('基站 3 次'), findsOneWidget);

      // 远距点击上海外滩触发防瞬移顾问卡片
      final shanghaiChip = find.text('上海外滩');
      await t.scrollUntilVisible(shanghaiChip, 200, scrollable: find.byType(Scrollable).first);
      await t.ensureVisible(shanghaiChip);
      await _settle(t, 4);
      await t.tap(shanghaiChip);
      await _settle(t, 8);

      final transitBtn = find.text('改走平滑路线');
      await t.scrollUntilVisible(transitBtn, -220, scrollable: find.byType(Scrollable).first);
      await t.ensureVisible(transitBtn);
      await _settle(t, 4);
      expect(find.textContaining('高风险远距瞬移'), findsOneWidget);
      await t.tap(transitBtn);
      await _settle(t, 10);
      expect(native.methods, contains('startRoutePlayback'));

      // 路线回放中支持 2× 倍速与进度条跳转
      final x2Chip = find.text('2×');
      await t.scrollUntilVisible(x2Chip, 220, scrollable: find.byType(Scrollable).first);
      await t.ensureVisible(x2Chip);
      await _settle(t, 4);
      await t.tap(x2Chip);
      await _settle(t, 6);
      expect(
        native.calls.any(
          (c) => c.method == 'updateRoutePlayback' && ((c.arguments as Map)['speedMultiplier'] as num?) == 2.0,
        ),
        isTrue,
      );

      final routeSlider = find.descendant(
        of: find.ancestor(of: x2Chip, matching: find.byType(Glass)).first,
        matching: find.byType(Slider),
      );
      await t.ensureVisible(routeSlider.first);
      await _settle(t, 4);
      await t.tapAt(t.getCenter(routeSlider.first) + const Offset(40, 0));
      await _settle(t, 6);
      expect(
        native.calls.any(
          (c) => c.method == 'updateRoutePlayback' && (c.arguments as Map)['seekProgress'] != null,
        ),
        isTrue,
      );

      // 路线运行中调整防回弹隔离仅走 updateLocationParams，不推送静态 setCloneLocation 覆盖路线坐标
      final callsBeforeParam = native.calls.where((c) => c.method == 'setCloneLocation').length;
      final isoSwitch = find.text('防回弹隔离（Wi-Fi 与基站）');
      await t.scrollUntilVisible(isoSwitch, -220, scrollable: find.byType(Scrollable).first);
      await t.ensureVisible(isoSwitch);
      await _settle(t, 4);
      await t.tap(isoSwitch);
      await _settle(t, 6);
      expect(native.methods, contains('updateLocationParams'));
      expect(native.calls.where((c) => c.method == 'setCloneLocation').length, callsBeforeParam);

      // 窄屏 320x568 @ 1.3x 浅/深色零溢出且无原始反引号
      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        _setScreen(t, const Size(320, 568), textScale: 1.3);
        await t.pumpWidget(
          buildProviders(
            prefs,
            child: MaterialApp(
              themeMode: mode,
              theme: ThemeData.light(useMaterial3: true),
              darkTheme: ThemeData.dark(useMaterial3: true),
              home: const MockLocationScreen(initialTargetUid: 'w:com.tencent.mm'),
            ),
          ),
        );
        await _settle(t, 15);
        await _scrollThrough(t);
        expect(t.takeException(), isNull, reason: 'Zero overflow on P3 MockLocationScreen in $mode');
        for (final w in t.widgetList<Text>(find.byType(Text))) {
          final txt = w.data ?? w.textSpan?.toPlainText() ?? '';
          expect(txt.contains('`'), isFalse, reason: 'Unexpected raw backtick: $txt');
        }
      }
    });

    testWidgets('LocationSection：运行中支持实时调速/切循环/拖拽进度 + 显示「后台保活」与拦截战绩', (t) async {
      final native = FakeNative(
        work: [FakeNative.app('com.tencent.mm', '微信')],
        personal: [FakeNative.app('com.tencent.mm', '微信')],
      )
        ..state = 'ready'
        ..nativeRouteEnabled = true
        ..cloneLocationStats = {
          'com.tencent.mm#0': {
            'wifiBlocked': 12,
            'cellBlocked': 4,
            'locationServed': 88,
            'updatedAtMs': 1700000000,
          },
        };
      native.install(t);
      FakeNative.virtualAvailable = true;
      addTearDown(() => FakeNative.virtualAvailable = false);

      final prefs = await _freshPrefs(_seededClonePrefs());
      _setScreen(t, const Size(411, 900));

      late CloneApp clone;
      await t.pumpWidget(
        buildProviders(
          prefs,
          child: MaterialApp(
            home: Builder(
              builder: (ctx) {
                clone = CloneApp.fromJson(
                  jsonDecode(prefs.getString('clones.v1')!)[0] as Map<String, dynamic>,
                )!;
                return Scaffold(
                  body: ListView(
                    children: [LocationSection(clone: clone)],
                  ),
                );
              },
            ),
          ),
        ),
      );
      await t.pump();
      await t.element(find.byType(LocationSection)).read<CloneStore>().refresh();
      await _settle(t, 12);

      await t.tap(find.text('路线'));
      await _settle(t, 8);
      final startBtn = find.text('开始路线模拟');
      await t.ensureVisible(startBtn);
      await _settle(t, 4);
      await t.tap(startBtn);
      await _settle(t, 10);

      expect(find.text('后台保活'), findsOneWidget);
      expect(find.textContaining('已拦截 Wi-Fi 12 次'), findsOneWidget);

      await t.ensureVisible(find.text('2×'));
      await _settle(t, 4);
      await t.tap(find.text('2×'));
      await _settle(t, 6);
      expect(
        native.calls.any(
          (c) => c.method == 'updateRoutePlayback' && ((c.arguments as Map)['speedMultiplier'] as num?) == 2.0,
        ),
        isTrue,
      );

      await t.ensureVisible(find.text('循环往复'));
      await _settle(t, 4);
      await t.tap(find.text('循环往复'));
      await _settle(t, 6);
      expect(
        native.calls.any(
          (c) => c.method == 'updateRoutePlayback' && (c.arguments as Map)['loop'] == true,
        ),
        isTrue,
      );

      final slider = find.byType(Slider).first;
      await t.ensureVisible(slider);
      await _settle(t, 4);
      await t.tapAt(t.getCenter(slider) + const Offset(35, 0));
      await _settle(t, 6);
      expect(
        native.calls.any(
          (c) => c.method == 'updateRoutePlayback' && (c.arguments as Map)['seekProgress'] != null,
        ),
        isTrue,
      );
    });

    testWidgets('HomeScreen / RootShell：冷启动自动恢复运行中的分身原生路线并展示停止横幅', (t) async {
      final native = FakeNative(
        work: [FakeNative.app('com.tencent.mm', '微信')],
        personal: [FakeNative.app('com.tencent.mm', '微信')],
      )
        ..state = 'ready'
        ..nativeRouteEnabled = true
        ..routePlaybackState = {
          'running': true,
          'paused': false,
          'finished': false,
          'mode': 'clone',
          'cloneUid': 'w:com.tencent.mm',
          'pkg': 'com.tencent.mm',
          'userId': 0,
          'routeId': 'r_commute',
          'routeName': '通勤测试',
          'lat': 30.25,
          'lng': 120.14,
          'bearing': 90.0,
          'progress': 0.45,
          'speedMps': 4.5,
          'speedMultiplier': 1.0,
          'loop': false,
          'realisticPhysics': true,
          'baseSpeedMps': 4.5,
        };
      native.install(t);
      FakeNative.virtualAvailable = true;
      addTearDown(() => FakeNative.virtualAvailable = false);

      final prefs = await _freshPrefs(_seededClonePrefs());
      _setScreen(t, const Size(411, 900));

      await t.pumpWidget(buildProviders(prefs, child: const ParallelSpaceApp()));
      await _settle(t, 25);

      expect(find.textContaining('分身路线模拟中'), findsOneWidget);
      expect(find.textContaining('通勤测试'), findsOneWidget);
      expect(native.methods, contains('getRoutePlaybackState'));

      await t.tap(find.text('停止路线'));
      await _settle(t, 12);
      expect(native.methods, contains('stopRoutePlayback'));
      expect(
        native.calls.any(
          (c) => c.method == 'setCloneLocation' && (c.arguments as Map)['enabled'] == false,
        ),
        isTrue,
      );
      expect(find.textContaining('分身路线模拟中'), findsNothing);
    });
  });

  group('P4 定位体验收官（跟随 / 删除自定义路线 / 多分身总览与全部停止）', () {
    testWidgets('MockLocationScreen：跟随开关、自定义路线删除确认、正在模拟分身总览与全部停止（含窄屏检查）', (t) async {
      final native = FakeNative(
        work: [
          FakeNative.app('com.tencent.mm', '微信'),
          FakeNative.app('com.tencent.mobileqq', 'QQ'),
        ],
        personal: [
          FakeNative.app('com.tencent.mm', '微信'),
          FakeNative.app('com.tencent.mobileqq', 'QQ'),
        ],
      )
        ..state = 'ready'
        ..nativeRouteEnabled = true;
      native.install(t);
      FakeNative.virtualAvailable = true;
      addTearDown(() => FakeNative.virtualAvailable = false);

      final prefs = await _freshPrefs({
        'clones.v1.userOnly': true,
        'clones.v1.listPolicy': 3,
        'clones.v1': jsonEncode([
          CloneApp(
            uid: 'w:com.tencent.mm',
            packageName: 'com.tencent.mm',
            appName: '微信',
            userId: 0,
            userAdded: true,
            mockEnabled: true,
            mockLat: 39.908722,
            mockLng: 116.397499,
            mockName: '北京天安门',
          ).toJson(),
          CloneApp(
            uid: 'w:com.tencent.mobileqq',
            packageName: 'com.tencent.mobileqq',
            appName: 'QQ',
            userId: 0,
            userAdded: true,
            mockEnabled: true,
            mockLat: 31.230416,
            mockLng: 121.473701,
            mockName: '上海人民广场',
          ).toJson(),
        ]),
      });
      _setScreen(t, const Size(411, 900));

      Future<void> scrollTo(Finder f) async {
        for (var i = 0; i < 20 && f.evaluate().isEmpty; i++) {
          await t.dragFrom(const Offset(8, 300), const Offset(0, -220));
          await t.pump(const Duration(milliseconds: 50));
        }
        for (var i = 0; i < 25 && f.evaluate().isEmpty; i++) {
          await t.dragFrom(const Offset(8, 300), const Offset(0, 220));
          await t.pump(const Duration(milliseconds: 50));
        }
        await t.ensureVisible(f);
        await _settle(t, 4);
      }

      await t.pumpWidget(
        buildProviders(
          prefs,
          child: const MaterialApp(
            home: MockLocationScreen(initialTargetUid: 'w:com.tencent.mm'),
          ),
        ),
      );
      await t.pump();
      final rootEl = t.element(find.byType(MockLocationScreen));
      final store = rootEl.read<CloneStore>();
      final loc = rootEl.read<LocationStore>();
      await store.refresh();
      await _settle(t, 12);

      // 无模拟运行中的分身时不显示总览卡片
      expect(find.textContaining('正在模拟的分身'), findsNothing);

      // 保存并选中自定义路线，再点击删除（需二次确认）
      loc.saveRoute(
        name: '测试删除路线',
        points: const [
          GeoPoint(39.908722, 116.397499),
          GeoPoint(39.915000, 116.405000),
        ],
      );
      await _settle(t, 6);

      final routeCardTitle = find.text('路线模拟');
      await scrollTo(routeCardTitle);
      final routeCard = find.ancestor(of: routeCardTitle, matching: find.byType(Glass)).first;
      final routeRowScroll = find.descendant(of: routeCard, matching: find.byType(Scrollable)).first;
      final customRouteChip = find.text('测试删除路线');
      await t.scrollUntilVisible(customRouteChip, 150, scrollable: routeRowScroll, maxScrolls: 15);
      await t.ensureVisible(customRouteChip);
      await _settle(t, 4);
      await t.tap(customRouteChip);
      await _settle(t, 6);

      final deleteRouteBtn = find.byTooltip('删除路线');
      await scrollTo(deleteRouteBtn);
      expect(deleteRouteBtn, findsOneWidget);
      await t.tap(deleteRouteBtn);
      await _settle(t, 6);
      expect(find.text('删除自定义路线'), findsOneWidget);
      await t.tap(find.text('删除'));
      await _settle(t, 8);
      expect(loc.routes.any((r) => r.name == '测试删除路线'), isFalse);

      // 开启分身路线模拟 + 第二个分身独立模拟，验证「跟随」开关与多端总览「全部停止」
      final startRouteBtn = find.text('开始路线模拟');
      await scrollTo(startRouteBtn);
      await t.tap(startRouteBtn);
      await _settle(t, 8);
      store.setCloneMocking('w:com.tencent.mm', true);
      store.setCloneMocking('w:com.tencent.mobileqq', true);
      await _settle(t, 6);

      final followChip = find.widgetWithText(FilterChip, '跟随');
      await scrollTo(followChip);
      expect(followChip, findsOneWidget);
      expect(t.widget<FilterChip>(followChip).selected, isTrue);
      await t.tap(followChip);
      await _settle(t, 4);
      expect(t.widget<FilterChip>(followChip).selected, isFalse);

      final overviewTitle = find.text('正在模拟的分身（2）');
      await scrollTo(overviewTitle);
      expect(overviewTitle, findsOneWidget);

      final overviewCard = find.ancestor(of: overviewTitle, matching: find.byType(Glass)).first;
      final qqOverviewChip = find.descendant(of: overviewCard, matching: find.widgetWithText(ActionChip, 'QQ'));
      await scrollTo(qqOverviewChip);
      await t.tap(qqOverviewChip);
      await _settle(t, 6);
      await scrollTo(find.text('上海人民广场'));
      expect(find.text('上海人民广场'), findsOneWidget);

      final stopAllBtn = find.text('全部停止');
      await scrollTo(stopAllBtn);
      await t.tap(stopAllBtn);
      await _settle(t, 10);

      expect(native.methods, contains('stopRoutePlayback'));
      expect(
        native.calls.any(
          (c) =>
              c.method == 'setCloneLocation' &&
              (c.arguments as Map)['pkg'] == 'com.tencent.mm' &&
              (c.arguments as Map)['enabled'] == false,
        ),
        isTrue,
      );
      expect(
        native.calls.any(
          (c) =>
              c.method == 'setCloneLocation' &&
              (c.arguments as Map)['pkg'] == 'com.tencent.mobileqq' &&
              (c.arguments as Map)['enabled'] == false,
        ),
        isTrue,
      );
      expect(find.textContaining('正在模拟的分身'), findsNothing);

      // 窄屏 320x568 @ 1.3x 浅/深色零溢出且无原始反引号（同时渲染总览卡与跟随开关）
      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        _setScreen(t, const Size(320, 568), textScale: 1.3);
        await t.pumpWidget(
          buildProviders(
            prefs,
            child: MaterialApp(
              themeMode: mode,
              theme: ThemeData.light(useMaterial3: true),
              darkTheme: ThemeData.dark(useMaterial3: true),
              home: MockLocationScreen(
                key: ValueKey('p4_narrow_$mode'),
                initialTargetUid: 'w:com.tencent.mm',
              ),
            ),
          ),
        );
        await t.pump();
        final narrowEl = t.element(find.byType(MockLocationScreen));
        final narrowStore = narrowEl.read<CloneStore>();
        final narrowLoc = narrowEl.read<LocationStore>();
        await narrowStore.refresh();
        await _settle(t, 4);
        await narrowLoc.startRoute(
          narrowLoc.routes.first,
          'w:com.tencent.mm',
          perClone: true,
          packageName: 'com.tencent.mm',
          userId: 0,
        );
        narrowStore.setCloneMocking('w:com.tencent.mm', true);
        narrowStore.setCloneMocking('w:com.tencent.mobileqq', true);
        await _settle(t, 15);
        await scrollTo(find.widgetWithText(FilterChip, '跟随'));
        expect(find.widgetWithText(FilterChip, '跟随'), findsOneWidget);
        await scrollTo(find.text('正在模拟的分身（2）'));
        expect(find.text('正在模拟的分身（2）'), findsOneWidget);
        await _scrollThrough(t);
        expect(t.takeException(), isNull, reason: 'Zero overflow on P4 MockLocationScreen in $mode');
        for (final w in t.widgetList<Text>(find.byType(Text))) {
          final txt = w.data ?? w.textSpan?.toPlainText() ?? '';
          expect(txt.contains('`'), isFalse, reason: 'Unexpected raw backtick: $txt');
        }
      }
    });
  });
}
