import 'dart:convert';

import 'package:fake_async/fake_async.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:parallel_space/main.dart' show buildProviders;
import 'package:parallel_space/models/location_models.dart';
import 'package:parallel_space/screens/mock_location_screen.dart';
import 'package:parallel_space/screens/route_editor_sheet.dart';
import 'package:parallel_space/services/gpx_kml_codec.dart';
import 'package:parallel_space/services/native_bridge.dart';
import 'package:parallel_space/services/road_routing_service.dart';
import 'package:parallel_space/state/location_store.dart';
import 'package:parallel_space/widgets/geo_canvas.dart';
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
    await t.drag(list, const Offset(0, -350));
    await t.pump(const Duration(milliseconds: 40));
  }
  for (var i = 0; i < 6; i++) {
    await t.drag(list, const Offset(0, 350));
    await t.pump(const Duration(milliseconds: 40));
  }
}

void main() {
  group('P1 审查缺陷回归验证', () {
    test('RouteMath.sample 10 段折线 progress 单调推进且 25%/50%/75% 精确对应', () {
      final pts = [for (var i = 0; i < 11; i++) GeoPoint(30.0, 120.0 + i * 0.001)];
      final total = RouteMath.totalLength(pts);
      expect(total, greaterThan(900));

      final s25 = RouteMath.sample(pts, total * 0.25);
      final s50 = RouteMath.sample(pts, total * 0.50);
      final s75 = RouteMath.sample(pts, total * 0.75);
      final sEnd = RouteMath.sample(pts, total + 10);

      expect(s25.progress, closeTo(0.25, 0.01));
      expect(s50.progress, closeTo(0.50, 0.01));
      expect(s75.progress, closeTo(0.75, 0.01));
      expect(s25.finished, isFalse);
      expect(sEnd.finished, isTrue);
      expect(sEnd.progress, 1.0);
    });

    test('GpxKmlCodec：稀疏 <ele> 线性补齐 + KML LineString 优先忽略 POI 点 + gx:coord 解析', () {
      const sparseGpx = '''
<gpx version="1.1"><trk><name>稀疏高程</name><trkseg>
  <trkpt lat="30.000" lon="120.000"><ele>100</ele></trkpt>
  <trkpt lat="30.001" lon="120.000"></trkpt>
  <trkpt lat="30.002" lon="120.000"><ele>200</ele></trkpt>
  <trkpt lat="30.003" lon="120.000"></trkpt>
</trkseg></trk></gpx>
''';
      final gpx = GpxKmlCodec.parse(sparseGpx)!;
      expect(gpx.points.length, 4);
      expect(gpx.altitudes, equals([100.0, 150.0, 200.0, 200.0]));

      // 仅 1 个有效 <ele> 时不应伪造整条海拔
      const singleEleGpx = '''
<gpx version="1.1"><trk><trkseg>
  <trkpt lat="30.000" lon="120.000"><ele>50</ele></trkpt>
  <trkpt lat="30.001" lon="120.000"></trkpt>
</trkseg></trk></gpx>
''';
      expect(GpxKmlCodec.parse(singleEleGpx)!.altitudes, isNull);

      // KML 含独立 Point POI 时，应仅提取 LineString
      const kmlWithPoi = '''
<kml><Document>
  <Placemark><name>终点打卡点</name><Point><coordinates>116.40,39.90,50</coordinates></Point></Placemark>
  <Placemark><name>主步道</name><LineString><coordinates>
    120.140,30.250,20 120.145,30.255,35
  </coordinates></LineString></Placemark>
</Document></kml>
''';
      final kml = GpxKmlCodec.parse(kmlWithPoi)!;
      expect(kml.format, 'kml');
      expect(kml.points.length, 2);
      expect(kml.points.first.lat, closeTo(30.250, 1e-4));

      // KML Google Earth <gx:Track> / <gx:coord>
      const gxKml = '''
<kml xmlns:gx="http://www.google.com/kml/ext/2.2">
  <Document><Placemark><name>山地环线</name><gx:Track>
    <gx:coord>120.10 30.20 60</gx:coord>
    <gx:coord>120.11 30.21 85</gx:coord>
  </gx:Track></Placemark></Document>
</kml>
''';
      final gx = GpxKmlCodec.parse(gxKml)!;
      expect(gx.format, 'kml');
      expect(gx.name, '山地环线');
      expect(gx.points.length, 2);
      expect(gx.altitudes, equals([60.0, 85.0]));
    });

    test('RoadRoutingService 闭环模式自动去除闭合尾点重复坐标', () async {
      final client = MockClient((_) async {
        return http.Response(
          jsonEncode({
            'code': 'Ok',
            'routes': [
              {
                'distance': 600,
                'duration': 120,
                'geometry': {
                  'type': 'LineString',
                  'coordinates': [
                    [120.14000, 30.25000],
                    [120.14200, 30.25200],
                    [120.14000, 30.25001], // 距起点约 1.1m 的闭合尾点
                  ],
                },
              },
            ],
          }),
          200,
          headers: {'content-type': 'application/json; charset=utf-8'},
        );
      });

      final res = await RoadRoutingService.snapToRoad(
        const [GeoPoint(30.25, 120.14), GeoPoint(30.252, 120.142)],
        mode: SpeedMode.walk,
        loop: true,
        client: client,
      );
      expect(res.ok, isTrue);
      expect(res.points.length, 2);
    });

    test('LocationStore 启动路线关闭冲突摇杆，且 pauseRoute 推送 speed=0', () {
      final native = FakeNative();
      native.install(null);

      fakeAsync((async) {
        late LocationStore loc;
        final clk = async.getClock(DateTime(2026));
        _freshPrefs({}).then((p) => loc = LocationStore(p, now: clk.now));
        async.flushMicrotasks();

        loc.syncJoystickState({
          'running': true,
          'mode': 'global',
          'lat': 30.25,
          'lng': 120.14,
          'speed': 1.4,
        });
        expect(loc.joystickActive, isTrue);

        final route = MockRoute(
          id: 'r_pause',
          name: '暂停测试',
          points: const [GeoPoint(0.0, 0.0), GeoPoint(0.0, 0.005)],
          speed: SpeedMode.drive,
        );
        loc.startRoute(route, 'global');
        async.flushMicrotasks();

        expect(native.methods, contains('stopLocationJoystick'));
        expect(loc.joystickActive, isFalse);
        expect(loc.globalMockActive, isTrue);

        async.elapse(const Duration(seconds: 2));
        loc.pauseRoute();
        final lastUpd = native.calls.where((c) => c.method == 'updateMock').last;
        expect(((lastUpd.arguments as Map)['speed'] as num).toDouble(), 0.0);
        loc.stopRoute();
        loc.dispose();
      }, initialTime: DateTime(2026));
    });
  });

  group('P2 原生前台保活路线引擎通道', () {
    test('LocationStore.startRoute 走原生前台通道、实时同步状态并支持切回恢复', () async {
      final native = FakeNative()..nativeRouteEnabled = true;
      native.install(null);
      final prefs = await _freshPrefs();
      final loc = LocationStore(prefs);
      addTearDown(loc.dispose);

      // 绑定原生 -> Dart 回调监听（与 lib/main.dart 一致）
      NativeBridge.onRoutePlaybackChanged = loc.syncRoutePlaybackState;
      NativeBridge.listen(
        onOpenClone: (_) {},
      );
      addTearDown(() => NativeBridge.onRoutePlaybackChanged = null);

      final route = MockRoute(
        id: 'r_native',
        name: '原生保活路线',
        points: const [GeoPoint(30.25, 120.14), GeoPoint(30.26, 120.15)],
        altitudes: const [25.0, 65.0],
        speed: SpeedMode.bike,
      );
      loc.saveRoute(
        id: route.id,
        name: route.name,
        points: route.points,
        altitudes: route.altitudes,
        speed: route.speed,
      );

      final res = await loc.startRoute(
        route,
        'w:com.tencent.mm',
        perClone: true,
        packageName: 'com.tencent.mm',
        userId: 0,
      );
      expect(res, MockResult.ok);
      expect(loc.isNativeRoutePlayback, isTrue);
      expect(loc.isPlaying, isTrue);
      expect(native.methods, contains('startRoutePlayback'));

      // 模拟原生 ForegroundService 推送过弯减速与海拔
      await FakeNative.emit('routePlaybackChanged', {
        'running': true,
        'paused': false,
        'finished': false,
        'mode': 'clone',
        'cloneUid': 'w:com.tencent.mm',
        'pkg': 'com.tencent.mm',
        'userId': 0,
        'routeId': 'r_native',
        'routeName': '原生保活路线',
        'lat': 30.255,
        'lng': 120.145,
        'bearing': 42.0,
        'progress': 0.5,
        'speedMps': 2.5,
        'altitude': 45.0,
        'hasAltitude': true,
        'turnAngleDeg': 85.0,
        'cornerSlowdown': true,
        'loop': false,
        'realisticPhysics': true,
        'baseSpeedMps': 4.5,
      });
      expect(loc.progress, closeTo(0.5, 1e-4));
      expect(loc.isCornerSlowdown, isTrue);
      expect(loc.currentSpeedMps, closeTo(2.5, 1e-4));
      expect(loc.sample?.altitude, closeTo(45.0, 1e-4));

      loc.pauseRoute();
      expect(loc.isPaused, isTrue);
      expect(native.methods, contains('pauseRoutePlayback'));

      loc.resumeRoute();
      expect(loc.isPlaying, isTrue);
      expect(native.methods, contains('resumeRoutePlayback'));

      // 模拟 App 重建恢复时调用 refreshRoutePlaybackState 重新接管正在运行的原生路线
      final loc2 = LocationStore(prefs);
      addTearDown(loc2.dispose);
      await loc2.refreshRoutePlaybackState();
      expect(loc2.isNativeRoutePlayback, isTrue);
      expect(loc2.activeRoute?.name, '原生保活路线');

      loc.stopRoute();
      expect(loc.isActive, isFalse);
      expect(native.methods, contains('stopRoutePlayback'));
    });
  });

  group('P2 UI 交互、高密轨迹绘制与窄屏防溢出', () {
    testWidgets('RouteEditorSheet：反转路线同步海拔 + 导出菜单含分享轨迹', (t) async {
      _setScreen(t, const Size(411, 890));
      final native = FakeNative();
      native.install(t);
      final prefs = await _freshPrefs();
      final loc = LocationStore(prefs);

      MockRoute? saved;
      final initial = MockRoute(
        id: 'rev_1',
        name: '山顶下行',
        points: const [GeoPoint(30.25, 120.14), GeoPoint(30.26, 120.15)],
        altitudes: const [100.0, 300.0],
      );

      await t.pumpWidget(
        ChangeNotifierProviderWidget(
          loc: loc,
          child: MaterialApp(
            home: Builder(
              builder: (ctx) => Scaffold(
                body: Center(
                  child: ElevatedButton(
                    onPressed: () async {
                      saved = await showModalBottomSheet<MockRoute>(
                        context: ctx,
                        isScrollControlled: true,
                        backgroundColor: Colors.transparent,
                        builder: (_) => RouteEditorSheet(initial: initial),
                      );
                    },
                    child: const Text('打开'),
                  ),
                ),
              ),
            ),
          ),
        ),
      );
      await t.tap(find.text('打开'));
      await _settle(t, 10);

      final revBtn = find.text('反转路线');
      await t.ensureVisible(revBtn);
      await t.tap(revBtn);
      await _settle(t, 6);

      await t.ensureVisible(find.text('导出 GPX'));
      await t.tap(find.text('导出 GPX'));
      await _settle(t, 6);
      await t.tap(find.text('分享轨迹'));
      await _settle(t, 6);
      expect(native.methods, contains('shareFile'));

      await t.ensureVisible(find.text('保存路线'));
      await t.tap(find.text('保存路线'));
      await _settle(t, 10);
      expect(saved, isNotNull);
      expect(saved!.points.first.lat, closeTo(30.26, 1e-6));
      expect(saved!.altitudes, equals([300.0, 100.0]));
    });

    testWidgets('MockLocationScreen：路线模拟卡片直启暂停停止 + 高密折线 + 320x568@1.3x 零溢出', (t) async {
      final native = FakeNative()..nativeRouteEnabled = true;
      native.install(t);
      final prefs = await _freshPrefs();

      _setScreen(t, const Size(411, 900));
      await t.pumpWidget(
        ChangeNotifierProviderWidget(
          loc: LocationStore(prefs),
          withCloneStore: true,
          prefs: prefs,
          child: const MaterialApp(home: MockLocationScreen()),
        ),
      );
      await _settle(t, 15);

      Future<void> scrollMarginTo(Finder target) async {
        for (var i = 0; i < 20 && target.evaluate().isEmpty; i++) {
          await t.dragFrom(const Offset(8, 300), const Offset(0, -240));
          await t.pump(const Duration(milliseconds: 50));
        }
        await t.ensureVisible(target);
        await _settle(t, 4);
      }

      await scrollMarginTo(find.text('路线模拟'));
      expect(find.text('路线模拟'), findsOneWidget);
      final startBtn = find.text('开始路线模拟');
      await scrollMarginTo(startBtn);
      await t.tap(startBtn);
      await _settle(t, 10);
      expect(native.methods, contains('startRoutePlayback'));
      await scrollMarginTo(find.text('停止路线'));
      expect(find.text('暂停路线'), findsOneWidget);
      expect(find.text('停止路线'), findsOneWidget);

      await t.tap(find.text('停止路线'));
      await _settle(t, 10);
      expect(native.methods, contains('stopRoutePlayback'));

      // 高密 GeoCanvas 100 点 + 320x568 @ 1.3x 浅色与深色零溢出且无原始反引号
      final densePts = [for (var i = 0; i < 100; i++) GeoPoint(30.25 + i * 0.0001, 120.14 + i * 0.0001)];
      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        _setScreen(t, const Size(320, 568), textScale: 1.3);
        final loc = LocationStore(prefs)
          ..saveRoute(id: 'dense', name: '高密路测', points: densePts, roadSnapped: true);
        await t.pumpWidget(
          ChangeNotifierProviderWidget(
            loc: loc,
            withCloneStore: true,
            prefs: prefs,
            child: MaterialApp(
              themeMode: mode,
              theme: ThemeData.light(useMaterial3: true),
              darkTheme: ThemeData.dark(useMaterial3: true),
              home: Scaffold(
                body: Column(
                  children: [
                    SizedBox(
                      height: 160,
                      width: 300,
                      child: GeoCanvas(
                        viewport: GeoViewport(densePts.first, 0.02),
                        onViewport: (_) {},
                        route: densePts,
                        marker: densePts[40],
                      ),
                    ),
                    const Expanded(child: MockLocationScreen()),
                  ],
                ),
              ),
            ),
          ),
        );
        await _settle(t, 15);
        await _scrollThrough(t);
        expect(t.takeException(), isNull, reason: 'No overflow on P2 MockLocationScreen in $mode');
        for (final w in t.widgetList<Text>(find.byType(Text))) {
          final txt = w.data ?? w.textSpan?.toPlainText() ?? '';
          expect(txt.contains('`'), isFalse, reason: 'Unexpected raw backtick: $txt');
        }
      }
    });
  });
}

// 简化 Provider 装配（如使用 CloneStore 则复用 buildProviders）
class ChangeNotifierProviderWidget extends StatelessWidget {
  const ChangeNotifierProviderWidget({
    super.key,
    required this.loc,
    required this.child,
    this.withCloneStore = false,
    this.prefs,
  });

  final LocationStore loc;
  final Widget child;
  final bool withCloneStore;
  final SharedPreferences? prefs;

  @override
  Widget build(BuildContext context) {
    if (withCloneStore && prefs != null) {
      return buildProviders(prefs!, child: child);
    }
    return ChangeNotifierProvider<LocationStore>.value(value: loc, child: child);
  }
}
