import 'dart:convert';
import 'dart:io';

import 'package:fake_async/fake_async.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:parallel_space/models/location_models.dart';
import 'package:parallel_space/screens/route_editor_sheet.dart';
import 'package:parallel_space/services/china_coord.dart';
import 'package:parallel_space/services/gpx_kml_codec.dart';
import 'package:parallel_space/services/road_routing_service.dart';
import 'package:parallel_space/state/location_store.dart';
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

void main() {
  group('P1 拟真物理引擎 & MockRoute 模型', () {
    test('直道与急弯转角识别、减速系数与自然波动范围校验', () {
      const straight = [GeoPoint(30.0, 120.0), GeoPoint(30.0, 120.002)];
      expect(RoutePhysics.turnAngleAt(straight, 20.0), 0.0);
      expect(RoutePhysics.turnSlowdownFactor(0.0), 1.0);
      expect(RoutePhysics.turnSlowdownFactor(20.0), 1.0);

      // 先向东 33 米，再向北 50 米（90° 急弯）
      const bend = [
        GeoPoint(30.0, 120.0),
        GeoPoint(30.0, 120.00034),
        GeoPoint(30.00045, 120.00034),
      ];
      final turnBeforeBend = RoutePhysics.turnAngleAt(bend, 15.0, lookAheadMeters: 35.0);
      expect(turnBeforeBend, greaterThan(80.0));
      expect(RoutePhysics.turnSlowdownFactor(turnBeforeBend), lessThan(0.6));

      final bendSpeed = RoutePhysics.effectiveSpeedMps(
        baseSpeedMps: SpeedMode.drive.mps,
        turnDeg: turnBeforeBend,
        elapsedSeconds: 5.0,
        realisticPhysics: true,
      );
      final straightSpeed = RoutePhysics.effectiveSpeedMps(
        baseSpeedMps: SpeedMode.drive.mps,
        turnDeg: 0.0,
        elapsedSeconds: 5.0,
        realisticPhysics: true,
      );
      expect(bendSpeed, lessThan(straightSpeed * 0.65));

      for (var tSec = 0.0; tSec <= 300.0; tSec += 1.5) {
        final f = RoutePhysics.naturalSpeedFactor(tSec);
        expect(f, inInclusiveRange(0.88, 1.12));
      }

      // 关闭拟真物理时精确回到固定速度
      expect(
        RoutePhysics.effectiveSpeedMps(
          baseSpeedMps: 4.5,
          turnDeg: 90.0,
          elapsedSeconds: 12.0,
          realisticPhysics: false,
        ),
        4.5,
      );
    });

    test('海拔线性插值 & MockRoute JSON 向后兼容与字段保留', () {
      final r = MockRoute(
        id: 'r_alt',
        name: '爬坡测试',
        points: const [GeoPoint(30.0, 120.0), GeoPoint(30.0, 120.001)],
        altitudes: const [100.0, 200.0],
        loop: false,
        speed: SpeedMode.bike,
        realisticPhysics: false,
        roadSnapped: true,
      );
      final total = r.lengthMeters;
      final mid = RoutePhysics.sampleWithPhysics(r, total * 0.5, elapsedSeconds: 3.0);
      expect(mid.altitude, closeTo(150.0, 0.5));
      expect(mid.effectiveSpeedMps, closeTo(SpeedMode.bike.mps, 1e-6));

      final encoded = r.toJson();
      final decoded = MockRoute.fromJson(encoded)!;
      expect(decoded.altitudes, equals([100.0, 200.0]));
      expect(decoded.realisticPhysics, isFalse);
      expect(decoded.roadSnapped, isTrue);

      // 旧格式 JSON 缺省 realisticPhysics=true、roadSnapped=false、altitudes=null
      final legacy = MockRoute.fromJson({
        'id': 'r_legacy',
        'name': '旧路线',
        'points': [
          [30.0, 120.0],
          [30.01, 120.01],
        ],
      })!;
      expect(legacy.realisticPhysics, isTrue);
      expect(legacy.roadSnapped, isFalse);
      expect(legacy.altitudes, isNull);
    });

    test('LocationStore 拟真回放：弯道降速推进且透传插值海拔', () {
      final native = FakeNative();
      native.install(null);

      fakeAsync((async) {
        late LocationStore loc;
        final clk = async.getClock(DateTime(2026));
        prefsWith({}).then((p) => loc = LocationStore(p, now: clk.now));
        async.flushMicrotasks();

        // 从 (0,0) 向东 25 米拐 90° 向北 80 米（前段即检测到前方急弯并减速），对比同等长度直道
        final sharpRoute = MockRoute(
          id: 'r_bend',
          name: '急弯',
          points: const [
            GeoPoint(0.0, 0.0),
            GeoPoint(0.0, 0.00022),
            GeoPoint(0.00072, 0.00022),
          ],
          altitudes: const [50.0, 100.0, 200.0],
          speed: SpeedMode.drive,
          realisticPhysics: true,
        );
        final straightRoute = MockRoute(
          id: 'r_flat',
          name: '直道',
          points: const [
            GeoPoint(0.0, 0.0),
            GeoPoint(0.0, 0.00094),
          ],
          speed: SpeedMode.drive,
          realisticPhysics: false,
        );

        loc.startRoute(sharpRoute, 'clone', perClone: true, packageName: 'com.tencent.mm', userId: 0);
        async.flushMicrotasks();
        expect(loc.isCornerSlowdown, isTrue);
        expect(loc.currentSpeedMps, lessThan(SpeedMode.drive.mps * 0.7));

        async.elapse(const Duration(seconds: 2));
        final bendDist = sharpRoute.lengthMeters * loc.progress;
        final lastCloneCall = native.calls.where((c) => c.method == 'setCloneLocation').last;
        final pushedAlt = ((lastCloneCall.arguments as Map)['altitude'] as num).toDouble();
        expect(pushedAlt, greaterThan(50.0));
        expect(pushedAlt, lessThan(200.0));
        loc.stopRoute();

        loc.startRoute(straightRoute, 'clone');
        async.flushMicrotasks();
        async.elapse(const Duration(seconds: 2));
        final straightDist = straightRoute.lengthMeters * loc.progress;
        expect(bendDist, lessThan(straightDist * 0.85));
        loc.stopRoute();
      }, initialTime: DateTime(2026));
    });
  });

  group('P1 RoadRoutingService (OSRM)', () {
    test('正常 GeoJSON 坐标解析、profile 映射与循环闭合', () async {
      Uri? capturedUri;
      final client = MockClient((req) async {
        capturedUri = req.url;
        return http.Response(
          jsonEncode({
            'code': 'Ok',
            'routes': [
              {
                'distance': 420.5,
                'duration': 96.2,
                'geometry': {
                  'type': 'LineString',
                  'coordinates': [
                    [120.1489, 30.2596],
                    [120.1499, 30.2602],
                    [120.1510, 30.2610],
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
        const [GeoPoint(30.2596, 120.1489), GeoPoint(30.2610, 120.1510)],
        mode: SpeedMode.bike,
        loop: true,
        client: client,
      );
      expect(res.ok, isTrue);
      expect(res.points.length, 3);
      expect(res.points.first.lat, closeTo(30.2596, 1e-6));
      expect(res.points.first.lng, closeTo(120.1489, 1e-6));
      expect(res.distanceMeters, closeTo(420.5, 0.1));
      expect(capturedUri.toString(), contains('/route/v1/bicycle/'));
      // loop=true 自动闭合起点，请求中共有 3 组分号分隔的坐标
      expect(';'.allMatches(capturedUri!.path).length, 2);
    });

    test('超密点列抽稀与 HTTP/OSRM 失败错误提示', () async {
      final dense = [
        for (var i = 0; i < 1200; i++) GeoPoint(30.0 + i * 0.0001, 120.0 + i * 0.0001),
      ];
      final slim = RoadRoutingService.simplifyPolyline(dense, maxPoints: 300, minStepMeters: 1.5);
      expect(slim.length, lessThanOrEqualTo(300));
      expect(slim.first, dense.first);
      expect(slim.last, dense.last);

      final failClient = MockClient(
        (_) async => http.Response('{"code":"NoRoute"}', 200, headers: {'content-type': 'application/json'}),
      );
      final noRoute = await RoadRoutingService.snapToRoad(
        const [GeoPoint(30.0, 120.0), GeoPoint(31.0, 121.0)],
        mode: SpeedMode.drive,
        client: failClient,
      );
      expect(noRoute.ok, isFalse);
      expect(noRoute.error, isNotNull);

      final errClient = MockClient((_) async => throw const SocketException('offline'));
      final netErr = await RoadRoutingService.snapToRoad(
        const [GeoPoint(30.0, 120.0), GeoPoint(31.0, 121.0)],
        mode: SpeedMode.walk,
        client: errClient,
      );
      expect(netErr.ok, isFalse);
      expect(netErr.error, contains('网络'));
    });
  });

  group('P1 GpxKmlCodec', () {
    test('GPX 1.1 往返、海拔与时间戳速度推断、实体转义', () {
      final src = MockRoute(
        id: 'r1',
        name: '西湖 <晨跑> & 测试',
        points: const [GeoPoint(30.250000, 120.140000), GeoPoint(30.251800, 120.140000)],
        altitudes: const [21.5, 34.0],
        speed: SpeedMode.walk,
      );
      final xml = GpxKmlCodec.toGpx(src);
      expect(xml, contains('西湖 &lt;晨跑&gt; &amp; 测试'));

      final parsed = GpxKmlCodec.parse(xml)!;
      expect(parsed.format, 'gpx');
      expect(parsed.name, '西湖 <晨跑> & 测试');
      expect(parsed.points.length, 2);
      expect(parsed.points.first.lat, closeTo(30.25, 1e-6));
      expect(parsed.altitudes, equals([21.5, 34.0]));

      // 自闭合 <trkpt/>、倒序属性 lon/lat、<rtept> 与 <time> 推断驾车速度
      const timedGpx = '''
<gpx version="1.1">
  <trk><name><![CDATA[高速路段]]></name><trkseg>
    <trkpt lon='120.000000' lat='30.000000'><time>2026-01-01T08:00:00Z</time></trkpt>
    <trkpt lat="30.010000" lon="120.000000"><time>2026-01-01T08:01:00Z</time></trkpt>
  </trkseg></trk>
</gpx>
''';
      final driveTrack = GpxKmlCodec.parse(timedGpx)!;
      expect(driveTrack.name, '高速路段');
      expect(driveTrack.suggestedSpeed, SpeedMode.drive);

      const rteOnlyGpx = '<gpx><rte><name>自闭合</name><rtept lat="31.23" lon="121.47"/><rtept lat="31.24" lon="121.48"/></rte></gpx>';
      final rte = GpxKmlCodec.parse(rteOnlyGpx)!;
      expect(rte.points.length, 2);
      expect(rte.name, '自闭合');
    });

    test('KML 2.2 往返、GCJ-02 转 WGS-84 与非法输入拒绝', () {
      final src = MockRoute(
        id: 'k1',
        name: 'KML 山道',
        points: const [GeoPoint(30.2596, 120.1489), GeoPoint(30.2650, 120.1550)],
        altitudes: const [88.0, 125.0],
      );
      final kml = GpxKmlCodec.toKml(src);
      final back = GpxKmlCodec.parse(kml)!;
      expect(back.format, 'kml');
      expect(back.name, 'KML 山道');
      expect(back.altitudes, equals([88.0, 125.0]));

      // 指定 GCJ-02 导入时应修正为中国对应 WGS-84（相对 GCJ-02 有几百米偏移）
      final gcjP1 = wgs84ToGcj02(30.2596, 120.1489);
      final gcjP2 = wgs84ToGcj02(30.2650, 120.1550);
      final kmlGcj = '''
<kml><Document><Placemark><name>火星坐标</name><LineString><coordinates>
${gcjP1.lng},${gcjP1.lat},10 ${gcjP2.lng},${gcjP2.lat},20
</coordinates></LineString></Placemark></Document></kml>
''';
      final converted = GpxKmlCodec.parse(kmlGcj, sourceCoord: CoordSystem.gcj02)!;
      expect(converted.points.first.lat, closeTo(30.2596, 1e-4));
      expect(converted.points.first.lng, closeTo(120.1489, 1e-4));

      expect(GpxKmlCodec.parse(''), isNull);
      expect(GpxKmlCodec.parse('<gpx><trkpt lat="30.0" lon="120.0"/></gpx>'), isNull);
      expect(GpxKmlCodec.parse('not xml at all'), isNull);
    });
  });

  group('P1 RouteEditorSheet Widget 交互与溢出检查', () {
    testWidgets('贴路 + 恢复直线 + 粘贴与文件导入 GPX + 导出 .gpx + 拟真变速保存', (t) async {
      _setScreen(t, const Size(411, 890));
      final native = FakeNative()
        ..openFileResult = '''
<gpx version="1.1">
  <trk><name>文件导入轨迹</name><trkseg>
    <trkpt lat="30.250000" lon="120.140000"><ele>18.0</ele></trkpt>
    <trkpt lat="30.255000" lon="120.145000"><ele>42.0</ele></trkpt>
  </trkseg></trk>
</gpx>
''';
      native.install(t);
      final prefs = await _freshPrefs();
      final loc = LocationStore(prefs);

      MockRoute? savedResult;
      final initial = MockRoute(
        id: 'edit_1',
        name: '我的路线',
        points: const [GeoPoint(30.250, 120.140), GeoPoint(30.254, 120.146)],
      );

      await t.pumpWidget(
        ChangeNotifierProvider.value(
          value: loc,
          child: MaterialApp(
            home: Builder(
              builder: (ctx) => Scaffold(
                body: Center(
                  child: ElevatedButton(
                    onPressed: () async {
                      savedResult = await showModalBottomSheet<MockRoute>(
                        context: ctx,
                        isScrollControlled: true,
                        backgroundColor: Colors.transparent,
                        builder: (_) => RouteEditorSheet(
                          initial: initial,
                          roadSnapper: (pts, mode, loop) async => const RoadSnapResult(
                            ok: true,
                            points: [
                              GeoPoint(30.250, 120.140),
                              GeoPoint(30.252, 120.142),
                              GeoPoint(30.253, 120.144),
                              GeoPoint(30.254, 120.146),
                            ],
                            distanceMeters: 780,
                          ),
                        ),
                      );
                    },
                    child: const Text('打开编辑器'),
                  ),
                ),
              ),
            ),
          ),
        ),
      );
      await t.tap(find.text('打开编辑器'));
      await _settle(t, 12);

      // 1. 沿道路贴路 + 恢复直线
      final snapBtn = find.text('沿道路贴路');
      await t.ensureVisible(snapBtn);
      await t.tap(snapBtn);
      await _settle(t, 8);
      expect(find.textContaining('4 个点 · '), findsAtLeastNWidgets(1));
      expect(find.textContaining('km · 已贴路'), findsOneWidget);
      expect(find.text('恢复直线'), findsOneWidget);

      await t.tap(find.text('恢复直线'));
      await _settle(t, 8);
      expect(find.textContaining('2 个点 · '), findsOneWidget);
      expect(find.text('恢复直线'), findsNothing);

      // 2. 通过「从手机选择 .gpx / .kml 文件」导入（验证传入 mimeTypes: ['*/*'] 且含海拔标记）
      final importBtn = find.text('导入 GPX/KML');
      await t.ensureVisible(importBtn);
      await t.tap(importBtn);
      await _settle(t, 8);
      await t.tap(find.text('从手机选择 .gpx / .kml 文件'));
      await _settle(t, 8);
      expect(native.lastOpenFileMimeTypes, equals(['*/*']));
      expect(find.textContaining('· 含海拔'), findsOneWidget);
      expect(find.text('文件导入轨迹'), findsOneWidget);

      // 3. 粘贴 GPX 文本覆盖导入（验证粘贴路径）
      await t.ensureVisible(importBtn);
      await t.tap(importBtn);
      await _settle(t, 8);
      await t.enterText(
        find.widgetWithText(TextField, '或粘贴 GPX / KML 文本内容'),
        '<gpx><trk><name>粘贴轨迹</name><trkseg>'
        '<trkpt lat="31.20" lon="121.40"><ele>10</ele></trkpt>'
        '<trkpt lat="31.21" lon="121.41"><ele>20</ele></trkpt>'
        '<trkpt lat="31.22" lon="121.42"><ele>30</ele></trkpt>'
        '</trkseg></trk></gpx>',
      );
      await t.tap(find.text('解析导入'));
      await _settle(t, 8);
      expect(find.textContaining('3 个点 · '), findsAtLeastNWidgets(1));
      expect(find.textContaining('· 含海拔'), findsOneWidget);

      // 4. 导出 .gpx（校验传递正确 MIME 与合法 XML）
      final exportBtn = find.text('导出 GPX');
      await t.ensureVisible(exportBtn);
      await t.tap(exportBtn);
      await _settle(t, 8);
      await t.tap(find.text('存为 .gpx'));
      await _settle(t, 8);
      expect(native.lastSavedFileName, endsWith('.gpx'));
      expect(native.lastSavedFileMimeType, 'application/gpx+xml');
      expect(native.lastSavedFileContent, contains('<gpx'));

      // 5. 切换拟真变速 chip 并保存路线
      final physChip = find.widgetWithText(FilterChip, '拟真变速');
      await t.ensureVisible(physChip);
      await t.tap(physChip);
      await _settle(t, 5);
      expect(find.text('已切换为恒定速度模拟'), findsOneWidget);

      final saveBtn = find.text('保存路线');
      await t.ensureVisible(saveBtn);
      await t.tap(saveBtn);
      await _settle(t, 10);

      expect(savedResult, isNotNull);
      expect(savedResult!.points.length, 3);
      expect(savedResult!.altitudes, equals([10.0, 20.0, 30.0]));
      expect(savedResult!.realisticPhysics, isFalse);
    });

    testWidgets('极窄屏幕 320x568 @ 1.3x 亮色与深色模式零溢出且无原始反引号', (t) async {
      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        _setScreen(t, const Size(320, 568), textScale: 1.3);
        final native = FakeNative();
        native.install(t);
        final prefs = await _freshPrefs();
        final loc = LocationStore(prefs);
        final initial = MockRoute(
          id: 'narrow_1',
          name: '窄屏测试',
          points: const [GeoPoint(30.25, 120.14), GeoPoint(30.26, 120.15)],
          altitudes: const [30.0, 45.0],
          roadSnapped: true,
        );

        await t.pumpWidget(
          ChangeNotifierProvider.value(
            value: loc,
            child: MaterialApp(
              themeMode: mode,
              theme: ThemeData.light(useMaterial3: true),
              darkTheme: ThemeData.dark(useMaterial3: true),
              home: Scaffold(body: RouteEditorSheet(initial: initial)),
            ),
          ),
        );
        await _settle(t, 12);
        expect(t.takeException(), isNull, reason: 'No overflow on RouteEditorSheet in $mode');
        for (final w in t.widgetList<Text>(find.byType(Text))) {
          final txt = w.data ?? w.textSpan?.toPlainText() ?? '';
          expect(txt.contains('`'), isFalse, reason: 'Unexpected raw backtick: $txt');
        }
      }
    });
  });
}

Future<SharedPreferences> prefsWith(Map<String, Object> init) async => _freshPrefs(init);
