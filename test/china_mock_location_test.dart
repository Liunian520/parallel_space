import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:parallel_space/data/mock_locations.dart';
import 'package:parallel_space/main.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/models/location_models.dart';
import 'package:parallel_space/screens/mock_location_screen.dart';
import 'package:parallel_space/services/china_coord.dart';
import 'package:parallel_space/services/china_geo_service.dart';
import 'package:parallel_space/services/native_bridge.dart';
import 'package:parallel_space/services/road_routing_service.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/state/location_store.dart';
import 'package:parallel_space/widgets/geo_canvas.dart';
import 'package:parallel_space/widgets/map_picker_sheet.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'fake_native.dart';

Future<SharedPreferences> _freshPrefs([Map<String, Object> v = const {}]) async {
  SharedPreferences.setMockInitialValues(v);
  return SharedPreferences.getInstance();
}

Future<void> _settle(WidgetTester t, [int frames = 20]) async {
  for (var i = 0; i < frames; i++) {
    await t.pump(const Duration(milliseconds: 50));
  }
}

void _setScreen(WidgetTester t, Size logical, {double textScale = 1.0}) {
  t.view.devicePixelRatio = 2;
  t.view.physicalSize = logical * 2;
  t.platformDispatcher.textScaleFactorTestValue = textScale;
  addTearDown(t.view.reset);
  addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);
}

Future<void> _scrollThrough(WidgetTester t) async {
  final sc = find.byType(Scrollable);
  if (sc.evaluate().isEmpty) return;
  for (var i = 0; i < 18; i++) {
    await t.drag(sc.first, const Offset(0, -320), warnIfMissed: false);
    await t.pump(const Duration(milliseconds: 50));
  }
}

Map<String, Object> _seededClonePrefs() {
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

  group('ChinaCoord & 中国预设坐标工具', () {
    test('WGS-84 / GCJ-02 / BD-09 三坐标系中国境内往返误差 < 2 米，境外不偏移', () {
      expect(isInChina(39.908722, 116.397499), isTrue); // 北京天安门
      expect(isInChina(31.230416, 121.473701), isTrue); // 上海外滩
      expect(isInChina(22.543096, 114.057865), isTrue); // 深圳市民中心
      expect(isInChina(35.6895, 139.6917), isFalse); // 东京

      for (final p in [
        const GeoPoint(39.908722, 116.397499),
        const GeoPoint(31.230416, 121.473701),
        const GeoPoint(30.259610, 120.148930),
      ]) {
        final gcj = wgs84ToGcj02(p.lat, p.lng);
        expect(RouteMath.distance(p, gcj), inInclusiveRange(50, 1500));

        final backWgs = gcj02ToWgs84(gcj.lat, gcj.lng);
        expect(RouteMath.distance(p, backWgs), lessThan(1.0));

        final bd = wgs84ToBd09(p.lat, p.lng);
        expect(RouteMath.distance(gcj, bd), greaterThan(200));

        final backFromBd = bd09ToWgs84(bd.lat, bd.lng);
        expect(RouteMath.distance(p, backFromBd), lessThan(2.0));

        expect(
          RouteMath.distance(
            toWgs84(bd.lat, bd.lng, CoordSystem.bd09),
            p,
          ),
          lessThan(2.0),
        );
        expect(
          RouteMath.distance(
            fromWgs84(p.lat, p.lng, CoordSystem.gcj02),
            gcj,
          ),
          lessThan(0.01),
        );
      }

      // 境外保持原值
      const tokyo = GeoPoint(35.6895, 139.6917);
      expect(wgs84ToGcj02(tokyo.lat, tokyo.lng), tokyo);
      expect(wgs84ToBd09(tokyo.lat, tokyo.lng), tokyo);
    });

    test('tryParseLatLngText 支持中文逗号、空格以及国内常见的经度在前格式', () {
      final standard = tryParseLatLngText('39.908722, 116.397499');
      expect(standard, isNotNull);
      expect(standard!.lat, closeTo(39.908722, 1e-6));
      expect(standard.lng, closeTo(116.397499, 1e-6));

      // 高德/百度常见经度在前（116.39, 39.90）自动纠正
      final swapped = tryParseLatLngText('116.397499，39.908722');
      expect(swapped, isNotNull);
      expect(swapped!.lat, closeTo(39.908722, 1e-6));
      expect(swapped.lng, closeTo(116.397499, 1e-6));

      final spaced = tryParseLatLngText('31.230416 121.473701');
      expect(spaced, isNotNull);
      expect(spaced!.lat, closeTo(31.230416, 1e-6));
      expect(spaced.lng, closeTo(121.473701, 1e-6));

      expect(tryParseLatLngText('invalid text'), isNull);
    });

    test('offsetPointMeters 方向偏移与 Web Mercator 投影往返一致', () {
      const origin = GeoPoint(30.25961, 120.14893);
      final moved = offsetPointMeters(origin, northMeters: 200, eastMeters: 50);
      expect(moved.lat, greaterThan(origin.lat));
      expect(moved.lng, greaterThan(origin.lng));
      expect(RouteMath.distance(origin, moved), closeTo(sqrt(200 * 200 + 50 * 50), 5.0));

      final z = zoomForSpan(0.02, 360);
      expect(z, inInclusiveRange(1.0, 18.0));
      final (px, py) = latLngToWorldPx(origin.lat, origin.lng, z);
      final roundTrip = worldPxToLatLng(px, py, z);
      expect(roundTrip.lat, closeTo(origin.lat, 1e-5));
      expect(roundTrip.lng, closeTo(origin.lng, 1e-5));
    });

    test('中国预设地点库含大量国内城市与地标且支持关键词和就近检索', () {
      expect(chinaPresetLocations.length, greaterThanOrEqualTo(25));
      for (final p in chinaPresetLocations) {
        expect(p.region, '中国');
        expect(isInChina(p.lat, p.lng), isTrue, reason: '${p.name} should be inside China');
      }
      expect(overseasPresetLocations, isNotEmpty);

      final hz = searchPresetLocations('杭州');
      expect(hz, isNotEmpty);
      expect(hz.first.name, contains('杭州'));

      final nearest = nearestPresetLocation(39.9087, 116.3975, maxKm: 50);
      expect(nearest, isNotNull);
      expect(nearest!.name, contains('北京'));
    });

    test('LocationStore 持久化高阶参数、最近足迹去重与 10 条上限、全局状态', () async {
      final prefs = await _freshPrefs();
      final store = LocationStore(prefs);
      expect(store.effectiveJitterMeters, greaterThan(0));

      store.updateAdvanced(altitude: 88.0, accuracy: 5.0, jitterEnabled: false, jitterMeters: 6.5);
      expect(store.altitude, 88.0);
      expect(store.accuracy, 5.0);
      expect(store.jitterEnabled, isFalse);
      expect(store.effectiveJitterMeters, 0.0);

      store.updateAdvanced(jitterEnabled: true);
      expect(store.effectiveJitterMeters, 6.5);

      for (var i = 0; i < 12; i++) {
        store.recordRecent('地点$i', 30.0 + i * 0.01, 120.0 + i * 0.01);
      }
      expect(store.recentLocations.length, 10);
      expect(store.recentLocations.first.name, '地点11');

      // 近距离重复点自动去重并置顶
      store.recordRecent('地点5新称呼', 30.05001, 120.05001);
      expect(store.recentLocations.length, 10);
      expect(store.recentLocations.first.name, '地点5新称呼');

      final reloaded = LocationStore(prefs);
      expect(reloaded.altitude, 88.0);
      expect(reloaded.accuracy, 5.0);
      expect(reloaded.jitterMeters, 6.5);
      expect(reloaded.recentLocations.first.name, '地点5新称呼');

      reloaded.clearRecent();
      expect(reloaded.recentLocations, isEmpty);

      reloaded.setGlobalMockState(active: true, name: '杭州·西湖', lat: 30.25, lng: 120.14);
      expect(reloaded.globalMockActive, isTrue);
      expect(reloaded.globalMockName, '杭州·西湖');

      // 防回弹隔离持久化与摇杆状态同步
      expect(reloaded.isolateSideChannels, isTrue);
      reloaded.updateAdvanced(isolateSideChannels: false);
      final reloaded2 = LocationStore(prefs);
      expect(reloaded2.isolateSideChannels, isFalse);

      reloaded2.syncJoystickState({
        'running': true,
        'mode': 'global',
        'lat': 31.23,
        'lng': 121.47,
        'speed': 3.2,
        'bearing': 90.0,
        'cruising': true,
        'speedPreset': 1,
      });
      expect(reloaded2.joystickActive, isTrue);
      expect(reloaded2.joystickLat, closeTo(31.23, 1e-6));
      expect(reloaded2.joystickLng, closeTo(121.47, 1e-6));
      expect(reloaded2.joystickSpeed, closeTo(3.2, 1e-4));
      expect(reloaded2.joystickCruising, isTrue);
      expect(reloaded2.joystickSpeedPreset, 1);

      // 分身路线启动时透传 jitterMeters 与 isolateSideChannels
      final native = FakeNative();
      native.install(null);
      final route = MockRoute(
        id: 'r_p0',
        name: 'P0路线',
        points: const [GeoPoint(30.25, 120.14), GeoPoint(30.26, 120.15)],
      );
      final res = await reloaded2.startRoute(
        route,
        'w:com.tencent.mm',
        perClone: true,
        packageName: 'com.tencent.mm',
        userId: 0,
      );
      expect(res, MockResult.ok);
      final setCall = native.calls.where((c) => c.method == 'setCloneLocation').last;
      final args = setCall.arguments as Map;
      expect((args['jitterMeters'] as num).toDouble(), closeTo(6.5, 0.1));
      expect(args['isolateSideChannels'], isFalse);
      reloaded2.stopRoute();
    });
  });

  group('中国地图选点器 & 开发者定位工具中心 UI', () {
    testWidgets('showChinaMapPickerSheet：自动定位到当前位置附近、搜索地标、方向微调与三坐标系切换', (t) async {
      _setScreen(t, const Size(411, 890));
      final native = FakeNative()
        ..realLocation = {'lat': 30.25961, 'lng': 120.14893}
        ..reverseGeoLabel = '浙江省杭州市西湖区灵隐路'
        ..geocodeResults = [
          {'name': '陆家嘴东方明珠', 'detail': '上海市浦东新区世纪大道1号', 'lat': 31.2397, 'lng': 121.4998},
        ];
      native.install(t);
      final prefs = await _freshPrefs();

      PickedLocation? picked;
      await t.pumpWidget(
        buildProviders(
          prefs,
          child: MaterialApp(
            home: Builder(
              builder: (ctx) => Scaffold(
                body: Center(
                  child: ElevatedButton(
                    onPressed: () async {
                      picked = await showChinaMapPickerSheet(
                        ctx,
                        initial: const GeoPoint(35.6895, 139.6917),
                        initialName: '东京',
                      );
                    },
                    child: const Text('打开选点'),
                  ),
                ),
              ),
            ),
          ),
        ),
      );
      await _settle(t, 10);

      await t.tap(find.text('打开选点'));
      await _settle(t, 20);

      // 自动定位到当前杭州真实位置附近
      expect(native.methods, contains('getCurrentLocation'));
      expect(find.text('中国地图选点'), findsOneWidget);
      expect(find.text('浙江省杭州市西湖区灵隐路'), findsOneWidget);

      // 切换图层：标准地图 -> 卫星图 -> 离线网格
      expect(find.text('标准地图'), findsOneWidget);
      await t.tap(find.text('标准地图'));
      await _settle(t, 5);
      expect(find.text('卫星图'), findsOneWidget);

      // 步长微调：10m -> 50m -> 向北微调
      await t.tap(find.text('步长 10m'));
      await _settle(t, 5);
      expect(find.text('步长 50m'), findsOneWidget);

      await t.tap(find.byTooltip('向北微调'));
      await _settle(t, 12);

      // 坐标系切换：WGS-84 -> GCJ-02 -> BD-09
      expect(find.text('WGS-84'), findsOneWidget);
      await t.tap(find.text('WGS-84'));
      await _settle(t, 5);
      expect(find.text('GCJ-02'), findsOneWidget);

      // 搜索远程地理编码地点并选中
      await t.enterText(find.byType(TextField).first, '明珠');
      await _settle(t, 5);
      await t.tap(find.byTooltip('搜索地址'));
      await _settle(t, 10);
      expect(find.text('陆家嘴东方明珠'), findsOneWidget);
      await t.tap(find.text('陆家嘴东方明珠').first);
      await _settle(t, 10);

      // 确认返回标准 WGS-84 PickedLocation
      await t.ensureVisible(find.text('使用此位置'));
      await t.tap(find.text('使用此位置'));
      await _settle(t, 10);

      expect(picked, isNotNull);
      expect(picked!.point.lat, closeTo(31.2397, 0.01));
      expect(picked!.point.lng, closeTo(121.4998, 0.01));
    });

    testWidgets('MockLocationScreen：无需分身即可作为系统开发者模拟定位工具，支持 Shizuku 授权、输入 GCJ-02 与高阶参数', (t) async {
      _setScreen(t, const Size(411, 900));
      final native = FakeNative()
        ..realLocation = {'lat': 39.908722, 'lng': 116.397499}
        ..reverseGeoLabel = '北京市东城区天安门广场'
        ..mockEnvStatus = {
          'devOptionsEnabled': true,
          'mockAppSelected': false,
          'locationPermGranted': true,
          'gpsEnabled': true,
          'shizukuInstalled': true,
          'rootAvailable': false,
          'adbCommand': 'adb shell appops set com.parallelspace.parallel_space android:mock_location allow',
        };
      native.install(t);
      final prefs = await _freshPrefs();

      await t.pumpWidget(
        buildProviders(
          prefs,
          child: const MaterialApp(home: MockLocationScreen()),
        ),
      );
      await _settle(t, 20);

      expect(find.text('高级虚拟定位'), findsOneWidget);
      expect(find.text('开发者模拟定位工具状态'), findsOneWidget);
      expect(find.text('模拟位置应用：未在开发者选项中选中'), findsOneWidget);
      expect(find.text('定位权限：已授权'), findsOneWidget);
      expect(find.text('北京市东城区天安门广场'), findsOneWidget);

      // 复制 ADB 命令
      String? copiedText;
      final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      messenger.setMockMethodCallHandler(SystemChannels.platform, (call) async {
        if (call.method == 'Clipboard.setData') {
          copiedText = (call.arguments as Map?)?['text']?.toString();
        }
        return null;
      });
      addTearDown(() => messenger.setMockMethodCallHandler(SystemChannels.platform, null));

      await t.tap(find.text('复制 ADB 命令'));
      await _settle(t, 5);
      expect(copiedText, contains('android:mock_location allow'));

      // Shizuku 一键设为模拟位置工具
      await t.tap(find.text('Shizuku 一键设为定位工具'));
      await _settle(t, 15);
      expect(native.methods, contains('grantMockShizuku'));
      expect(find.text('模拟位置应用：已设为 Alter Ego'), findsOneWidget);

      t.state<ScaffoldMessengerState>(find.byType(ScaffoldMessenger).first).removeCurrentSnackBar();
      await _settle(t, 5);

      // 输入 GCJ-02 坐标并自动转为 WGS-84 存储/推送
      await t.ensureVisible(find.text('输入坐标'));
      await _settle(t, 5);
      await t.tap(find.text('输入坐标'));
      await _settle(t, 10);

      await t.tap(find.text('GPS (WGS-84)'));
      await _settle(t, 8);
      await t.tap(find.text('高德/腾讯 (GCJ-02)').last);
      await _settle(t, 8);

      final gcjSh = wgs84ToGcj02(31.230416, 121.473701);
      final dialogFields = find.byType(TextField);
      await t.enterText(dialogFields.at(dialogFields.evaluate().length - 3), '上海人民广场');
      await t.enterText(dialogFields.at(dialogFields.evaluate().length - 2), gcjSh.lat.toStringAsFixed(6));
      await t.enterText(dialogFields.at(dialogFields.evaluate().length - 1), gcjSh.lng.toStringAsFixed(6));
      await t.tap(find.widgetWithText(FilledButton, '确定'));
      await _settle(t, 10);

      // 调整高阶参数后开启系统级模拟定位，透传 altitude / accuracy / jitterMeters
      final storeContext = t.element(find.byType(MockLocationScreen));
      storeContext.read<LocationStore>().updateAdvanced(
        altitude: 120.0,
        accuracy: 6.0,
        jitterEnabled: true,
        jitterMeters: 4.5,
      );
      await _settle(t, 5);

      await t.ensureVisible(find.text('开启系统模拟定位'));
      await _settle(t, 4);
      await t.tap(find.text('开启系统模拟定位'));
      await _settle(t, 15);

      final startCall = native.calls.where((c) => c.method == 'startMock').last;
      final args = startCall.arguments as Map;
      expect((args['lat'] as num).toDouble(), closeTo(31.230416, 0.001));
      expect((args['lng'] as num).toDouble(), closeTo(121.473701, 0.001));
      expect((args['altitude'] as num).toDouble(), closeTo(120.0, 0.1));
      expect((args['accuracy'] as num).toDouble(), closeTo(6.0, 0.1));
      expect((args['jitterMeters'] as num).toDouble(), closeTo(4.5, 0.1));

      expect(find.text('停止模拟定位'), findsOneWidget);
      t.state<ScaffoldMessengerState>(find.byType(ScaffoldMessenger).first).removeCurrentSnackBar();
      await _settle(t, 5);
      await t.tap(find.text('停止模拟定位'));
      await _settle(t, 12);
      expect(native.methods, contains('stopMock'));

      // 防回弹开关与悬浮定位摇杆启动/关闭交互
      final isoSwitch = find.text('防回弹隔离（Wi-Fi 与基站）');
      await t.ensureVisible(isoSwitch);
      await _settle(t, 4);
      await t.tap(isoSwitch);
      await _settle(t, 5);
      expect(storeContext.read<LocationStore>().isolateSideChannels, isFalse);

      // 未授悬浮窗时点击开启摇杆：引导前往悬浮窗权限页
      final joyBtn = find.text('开启悬浮定位摇杆');
      await t.ensureVisible(joyBtn);
      await _settle(t, 4);
      await t.tap(joyBtn);
      await _settle(t, 10);
      expect(native.methods, contains('startLocationJoystick'));
      expect(native.calls.any((c) => c.method == 'compatOpen' && (c.arguments as Map?)?['id'] == 'overlay'), isTrue);
      expect(find.text('开启悬浮定位摇杆'), findsOneWidget);

      t.state<ScaffoldMessengerState>(find.byType(ScaffoldMessenger).first).removeCurrentSnackBar();
      await _settle(t, 5);

      // 授予悬浮窗权限后再次开启摇杆：进入运行态并可一键关闭
      native.overlayGranted = true;
      await t.tap(find.text('开启悬浮定位摇杆'));
      await _settle(t, 12);
      expect(find.text('关闭悬浮定位摇杆'), findsOneWidget);

      await t.tap(find.text('关闭悬浮定位摇杆'));
      await _settle(t, 10);
      expect(native.methods, contains('stopLocationJoystick'));
      expect(find.text('开启悬浮定位摇杆'), findsOneWidget);
    });

    testWidgets('GeoCanvas 在 ListView 与底部选点弹窗内垂直/斜向拖动不被滚动劫持并实时推送坐标', (t) async {
      _setScreen(t, const Size(411, 900));
      final native = FakeNative(
        work: [FakeNative.app('com.tencent.mm', '微信')],
        personal: [FakeNative.app('com.tencent.mm', '微信')],
      )
        ..state = 'ready'
        ..realLocation = {'lat': 39.908722, 'lng': 116.397499};
      native.install(t);
      FakeNative.virtualAvailable = true;
      addTearDown(() => FakeNative.virtualAvailable = false);

      final prefs = await _freshPrefs(_seededClonePrefs());
      await t.pumpWidget(
        buildProviders(
          prefs,
          child: const MaterialApp(home: MockLocationScreen()),
        ),
      );
      await t.pump();
      await t.element(find.byType(MockLocationScreen)).read<CloneStore>().refresh();
      await _settle(t, 20);

      Future<void> scrollOuterTo(Finder target, double dyStep) async {
        for (var i = 0; i < 20 && target.evaluate().isEmpty; i++) {
          await t.dragFrom(const Offset(8, 300), Offset(0, dyStep));
          await t.pump(const Duration(milliseconds: 50));
        }
        await t.ensureVisible(target);
        await _settle(t, 4);
      }

      // 1) 开启系统全局模拟定位，随后在 ListView 内垂直 & 斜向拖动 GeoCanvas
      final startBtn = find.text('开启系统模拟定位');
      await scrollOuterTo(startBtn, -220);
      await t.tap(startBtn);
      await _settle(t, 12);
      expect(find.text('停止模拟定位'), findsOneWidget);

      final canvasFinder = find.byType(GeoCanvas);
      await scrollOuterTo(canvasFinder, 220);

      final ctx = t.element(find.byType(MockLocationScreen));
      final locBefore = ctx.read<LocationStore>();
      final lat0 = locBefore.globalMockLat;
      final lng0 = locBefore.globalMockLng;

      await t.drag(canvasFinder, const Offset(0, -100));
      await _settle(t, 8);
      await t.drag(canvasFinder, const Offset(-70, 90));
      await _settle(t, 10);

      final updCalls = native.calls.where((c) => c.method == 'updateMock').toList();
      expect(updCalls, isNotEmpty);
      final lastUpd = updCalls.last.arguments as Map;
      final movedLat = (lastUpd['lat'] as num).toDouble();
      final movedLng = (lastUpd['lng'] as num).toDouble();
      expect((movedLat - lat0).abs(), greaterThan(1e-4));
      expect((movedLng - lng0).abs(), greaterThan(1e-4));

      // 2) 切换到分身独立模式：开启后垂直拖动地图触发 setCloneLocation
      final cloneChip = find.text('微信');
      await scrollOuterTo(cloneChip, 220);
      await t.tap(cloneChip);
      await _settle(t, 8);

      final startCloneBtn = find.text('开始分身独立定位');
      await scrollOuterTo(startCloneBtn, -220);
      await t.tap(startCloneBtn);
      await _settle(t, 10);

      await scrollOuterTo(canvasFinder, 220);

      final cloneCallsBefore = native.calls.where((c) => c.method == 'setCloneLocation').length;
      await t.drag(canvasFinder, const Offset(0, -90));
      await _settle(t, 10);
      final cloneCallsAfter = native.calls.where((c) => c.method == 'setCloneLocation').toList();
      expect(cloneCallsAfter.length, greaterThan(cloneCallsBefore));
      final lastCloneArgs = cloneCallsAfter.last.arguments as Map;
      expect(((lastCloneArgs['lat'] as num).toDouble() - 39.908722).abs(), greaterThan(1e-4));
    });

    testWidgets('showChinaMapPickerSheet：垂直拖动 GeoCanvas 修改选中坐标并返回', (t) async {
      _setScreen(t, const Size(411, 890));
      final native = FakeNative()..realLocation = {'lat': 39.908722, 'lng': 116.397499};
      native.install(t);
      final prefs = await _freshPrefs();

      PickedLocation? picked;
      await t.pumpWidget(
        buildProviders(
          prefs,
          child: MaterialApp(
            home: Builder(
              builder: (ctx) => Scaffold(
                body: Center(
                  child: ElevatedButton(
                    onPressed: () async {
                      picked = await showChinaMapPickerSheet(
                        ctx,
                        initial: const GeoPoint(39.908722, 116.397499),
                        initialName: '北京天安门',
                      );
                    },
                    child: const Text('打开选点'),
                  ),
                ),
              ),
            ),
          ),
        ),
      );
      await _settle(t, 10);
      await t.tap(find.text('打开选点'));
      await _settle(t, 15);

      await t.drag(find.byType(GeoCanvas), const Offset(0, -90));
      await _settle(t, 10);

      await t.ensureVisible(find.text('使用此位置'));
      await t.tap(find.text('使用此位置'));
      await _settle(t, 10);

      expect(picked, isNotNull);
      expect((picked!.point.lat - 39.908722).abs(), greaterThan(1e-4));
    });

    testWidgets('HomeScreen：定位工具入口、无分身直达以及全局模拟定位状态横幅', (t) async {
      _setScreen(t, const Size(411, 890));
      final native = FakeNative(
        work: [FakeNative.app('com.tencent.mm', '微信')],
        personal: [FakeNative.app('com.tencent.mm', '微信')],
      )
        ..state = 'ready'
        ..isMocking = true;
      native.install(t);
      FakeNative.virtualAvailable = true;

      final prefs = await _freshPrefs({
        ..._seededClonePrefs(),
        'loc.globalMockName.v1': '北京·天安门',
        'loc.globalMockActive.v1': true,
      });

      await t.pumpWidget(buildProviders(prefs, child: const ParallelSpaceApp()));
      await _settle(t, 25);

      // 首页顶部展示全局模拟定位运行横幅与筛选栏「定位运行中」胶囊
      expect(find.textContaining('全局虚拟定位运行中'), findsOneWidget);
      expect(find.text('定位运行中'), findsOneWidget);

      // 停止全局模拟定位后，横幅消失且入口恢复「定位工具」
      await t.tap(find.text('停止'));
      await _settle(t, 15);
      expect(native.methods, contains('stopMock'));
      expect(find.textContaining('全局虚拟定位运行中'), findsNothing);
      expect(find.text('定位工具'), findsOneWidget);

      await t.tap(find.text('定位工具'));
      await _settle(t, 20);
      expect(find.text('高级虚拟定位'), findsOneWidget);
    });

    testWidgets('极窄屏幕 320x568 @ 1.3x 浅色与深色模式零溢出且无原始反引号', (t) async {
      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        _setScreen(t, const Size(320, 568), textScale: 1.3);
        final native = FakeNative()
          ..realLocation = {'lat': 30.25961, 'lng': 120.14893}
          ..mockEnvStatus = {
            'devOptionsEnabled': true,
            'mockAppSelected': false,
            'locationPermGranted': true,
            'gpsEnabled': false,
            'shizukuInstalled': true,
            'rootAvailable': true,
            'adbCommand': 'adb shell appops set com.parallelspace.parallel_space android:mock_location allow',
          };
        native.install(t);
        final prefs = await _freshPrefs();

        await t.pumpWidget(
          buildProviders(
            prefs,
            child: MaterialApp(
              themeMode: mode,
              theme: ThemeData.light(useMaterial3: true),
              darkTheme: ThemeData.dark(useMaterial3: true),
              home: const MockLocationScreen(),
            ),
          ),
        );
        await _settle(t, 20);
        await _scrollThrough(t);
        await _settle(t, 5);

        expect(t.takeException(), isNull, reason: 'No overflow on MockLocationScreen in $mode');
        for (final w in t.widgetList<Text>(find.byType(Text))) {
          final txt = w.data ?? w.textSpan?.toPlainText() ?? '';
          expect(txt.contains('`'), isFalse, reason: 'Unexpected raw backtick in UI text: $txt');
        }
      }
    });

    testWidgets('地图底部「定位到这里 / 更新到此点」直接模拟选中点，「回真机」不覆盖运行中的模拟位置', (t) async {
      _setScreen(t, const Size(411, 900));
      final native = FakeNative()
        ..state = 'ready'
        ..realLocation = {'lat': 39.908722, 'lng': 116.397499};
      native.install(t);
      final prefs = await _freshPrefs();

      await t.pumpWidget(
        buildProviders(
          prefs,
          child: const MaterialApp(home: MockLocationScreen()),
        ),
      );
      await _settle(t, 20);

      // 1) 拖动地图将靶心移到远离真机坐标的位置，然后点击「定位到这里」
      final canvasFinder = find.byType(GeoCanvas);
      await t.drag(canvasFinder, const Offset(0, -100));
      await _settle(t, 8);

      await t.tap(find.text('定位到这里'));
      await _settle(t, 12);

      final startCalls = native.calls.where((c) => c.method == 'startMock').toList();
      expect(startCalls, hasLength(1));
      final startArgs = startCalls.last.arguments as Map;
      final startedLat = (startArgs['lat'] as num).toDouble();
      expect((startedLat - 39.908722).abs(), greaterThan(1e-4));
      expect(find.text('更新到此点'), findsOneWidget);

      // 2) 再次拖动并点「更新到此点」推送新坐标
      await t.drag(canvasFinder, const Offset(-80, -60));
      await _settle(t, 8);
      await t.tap(find.text('更新到此点'));
      await _settle(t, 10);

      final updAfterPick = native.calls.where((c) => c.method == 'updateMock').toList();
      expect(updAfterPick, isNotEmpty);
      final pickedLat = ((updAfterPick.last.arguments as Map)['lat'] as num).toDouble();
      expect((pickedLat - startedLat).abs(), greaterThan(1e-4));

      // 3) 点击「回真机」仅将地图视口移回真机位置，绝不覆盖正在运行的模拟位置
      final updCountBeforeRecenter = updAfterPick.length;
      await t.tap(find.text('回真机'));
      await _settle(t, 10);

      final updAfterRecenter = native.calls.where((c) => c.method == 'updateMock').toList();
      expect(updAfterRecenter.length, updCountBeforeRecenter);
      expect(find.textContaining('39.90872'), findsOneWidget);
      final loc = t.element(find.byType(MockLocationScreen)).read<LocationStore>();
      expect((loc.globalMockLat - 39.908722).abs(), greaterThan(1e-4));
    });

    test('ChinaGeoService 无 GMS 三级中文检索与高德 GCJ-02/OSM 降级纠偏', () async {
      const targetWgs = GeoPoint(39.908722, 116.397499);
      final targetGcj = wgs84ToGcj02(targetWgs.lat, targetWgs.lng);

      final amapClient = MockClient((req) async {
        if (req.url.host == 'restapi.amap.com' && req.url.path == '/v3/place/text') {
          return http.Response.bytes(
            utf8.encode(
              jsonEncode({
                'status': '1',
                'pois': [
                  {
                    'name': '天安门广场',
                    'cityname': '北京市',
                    'adname': '东城区',
                    'address': '长安街',
                    'location': '${targetGcj.lng},${targetGcj.lat}',
                  },
                ],
              }),
            ),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (req.url.host == 'restapi.amap.com' && req.url.path == '/v3/geocode/regeo') {
          return http.Response.bytes(
            utf8.encode(
              jsonEncode({
                'status': '1',
                'regeocode': {'formatted_address': '北京市东城区东华门街道天安门'},
              }),
            ),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        return http.Response('unexpected', 404);
      });

      final amapHits = await ChinaGeoService.search(
        '天安门',
        amapWebKey: 'test-amap-key',
        client: amapClient,
        skipNative: true,
      );
      expect(amapHits, hasLength(1));
      expect(amapHits.single.source, 'amap');
      expect(amapHits.single.name, '天安门广场');
      expect(RouteMath.distance(amapHits.single.point, targetWgs), lessThan(1.5));

      final amapRev = await ChinaGeoService.reverse(
        targetWgs.lat,
        targetWgs.lng,
        amapWebKey: 'test-amap-key',
        client: amapClient,
        skipNative: true,
      );
      expect(amapRev, '北京市东城区东华门街道天安门');

      final osmClient = MockClient((req) async {
        if (req.url.host == 'nominatim.openstreetmap.org' && req.url.path == '/search') {
          return http.Response.bytes(
            utf8.encode(
              jsonEncode([
                {
                  'name': '西湖风景名胜区',
                  'display_name': '西湖风景名胜区, 西湖区, 杭州市, 浙江省',
                  'lat': '30.241200',
                  'lon': '120.148500',
                },
              ]),
            ),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (req.url.host == 'nominatim.openstreetmap.org' && req.url.path == '/reverse') {
          return http.Response.bytes(
            utf8.encode(
              jsonEncode({
                'name': '断桥残雪',
                'address': {'state': '浙江省', 'city': '杭州市', 'county': '西湖区', 'road': '白堤'},
              }),
            ),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        return http.Response('unexpected', 404);
      });

      final osmHits = await ChinaGeoService.search('西湖', client: osmClient, skipNative: true);
      expect(osmHits, hasLength(1));
      expect(osmHits.single.source, 'osm');
      expect(osmHits.single.name, '西湖风景名胜区');
      expect(osmHits.single.point.lat, closeTo(30.2412, 1e-4));

      final osmRev = await ChinaGeoService.reverse(30.2586, 120.1514, client: osmClient, skipNative: true);
      expect(osmRev, '浙江省杭州市西湖区白堤断桥残雪');
    });

    test('RoadRoutingService 中国高德贴路优先与失败自动降级 OSRM', () async {
      const p1 = GeoPoint(39.9087, 116.3975);
      const p2 = GeoPoint(39.9140, 116.4040);
      final g1 = wgs84ToGcj02(p1.lat, p1.lng);
      final gm = wgs84ToGcj02(39.9115, 116.4010);
      final g2 = wgs84ToGcj02(p2.lat, p2.lng);

      final amapClient = MockClient((req) async {
        if (req.url.host == 'restapi.amap.com' && req.url.path == '/v5/direction/walking') {
          return http.Response.bytes(
            utf8.encode(
              jsonEncode({
                'status': '1',
                'route': {
                  'paths': [
                    {
                      'distance': '880',
                      'cost': {'duration': '640'},
                      'steps': [
                        {'polyline': '${g1.lng},${g1.lat};${gm.lng},${gm.lat};${g2.lng},${g2.lat}'},
                      ],
                    },
                  ],
                },
              }),
            ),
            200,
          );
        }
        return http.Response('unexpected', 404);
      });

      final amapSnap = await RoadRoutingService.snapToRoad(
        const [p1, p2],
        mode: SpeedMode.walk,
        amapWebKey: 'test-amap-key',
        client: amapClient,
      );
      expect(amapSnap.ok, isTrue);
      expect(amapSnap.points, hasLength(3));
      expect(RouteMath.distance(amapSnap.points[1], const GeoPoint(39.9115, 116.4010)), lessThan(2.0));

      final fallbackClient = MockClient((req) async {
        if (req.url.host == 'restapi.amap.com') {
          return http.Response(jsonEncode({'status': '0', 'info': 'DAILY_QUERY_OVER_LIMIT'}), 200);
        }
        if (req.url.host == 'router.project-osrm.org') {
          return http.Response(
            jsonEncode({
              'code': 'Ok',
              'routes': [
                {
                  'distance': 900.0,
                  'duration': 650.0,
                  'geometry': {
                    'coordinates': [
                      [p1.lng, p1.lat],
                      [116.4005, 39.9110],
                      [p2.lng, p2.lat],
                    ],
                  },
                },
              ],
            }),
            200,
          );
        }
        return http.Response('unexpected', 404);
      });

      final osrmSnap = await RoadRoutingService.snapToRoad(
        const [p1, p2],
        mode: SpeedMode.walk,
        amapWebKey: 'test-amap-key',
        client: fallbackClient,
      );
      expect(osrmSnap.ok, isTrue);
      expect(osrmSnap.points, hasLength(3));
      expect(osrmSnap.points[1].lat, closeTo(39.9110, 1e-4));
    });

    testWidgets('MockLocationScreen：一键体检验证、防检测场景预设、拖动防旧地名残留及 320x568 窄屏零溢出', (t) async {
      _setScreen(t, const Size(411, 900));
      final native = FakeNative()
        ..state = 'ready'
        ..realLocation = {'lat': 39.908722, 'lng': 116.397499}
        ..reverseGeoLabel = '北京天安门';
      native.install(t);
      final prefs = await _freshPrefs();

      await t.pumpWidget(
        buildProviders(
          prefs,
          child: const MaterialApp(home: MockLocationScreen()),
        ),
      );
      await _settle(t, 20);
      expect(find.text('北京天安门'), findsOneWidget);

      // 1) 拖动地图离开 >50m 时立刻清除旧地名，显示「地图选点（解析中…）」而非继续误报旧城市名
      final canvasFinder = find.byType(GeoCanvas);
      await t.drag(canvasFinder, const Offset(0, -140));
      await t.pump(const Duration(milliseconds: 50));
      expect(find.text('地图选点（解析中…）'), findsOneWidget);

      native.reverseGeoLabel = '新地标位置';
      await _settle(t, 12);
      expect(find.text('新地标位置'), findsOneWidget);

      // 2) 一键体检验证（未开启 -> 开启后同步正常）
      final verifyBtn = find.text('体检验证');
      await t.dragFrom(const Offset(8, 360), const Offset(0, -240));
      await _settle(t, 4);
      await t.ensureVisible(verifyBtn);
      await t.tap(verifyBtn);
      await _settle(t, 8);
      expect(find.text('系统模拟定位服务未运行'), findsOneWidget);

      await t.tap(find.text('开启系统模拟定位'));
      await _settle(t, 12);
      await t.tap(verifyBtn);
      await _settle(t, 8);
      expect(find.textContaining('模拟生效正常（3/3 通道已同步'), findsOneWidget);

      // 3) Step 4 防检测场景预设（室内签到 / 精准锁定）热更新生效
      final indoorChip = find.text('室内签到');
      await t.ensureVisible(indoorChip);
      await t.tap(indoorChip);
      await _settle(t, 6);
      final loc = t.element(find.byType(MockLocationScreen)).read<LocationStore>();
      expect(loc.jitterEnabled, isTrue);
      expect(loc.jitterMeters, closeTo(2.0, 0.01));
      expect(loc.accuracy, closeTo(8.0, 0.01));

      await t.tap(find.text('精准锁定'));
      await _settle(t, 6);
      expect(loc.jitterEnabled, isFalse);
      expect(loc.accuracy, closeTo(2.0, 0.01));

      // 4) 展开体检结果与场景预设在 320x568 @ 1.3x 浅/深色下零溢出
      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        _setScreen(t, const Size(320, 568), textScale: 1.3);
        await t.pumpWidget(
          buildProviders(
            prefs,
            child: MaterialApp(
              key: ValueKey('upgrade_narrow_$mode'),
              themeMode: mode,
              theme: ThemeData.light(useMaterial3: true),
              darkTheme: ThemeData.dark(useMaterial3: true),
              home: MockLocationScreen(key: ValueKey('upgrade_screen_$mode')),
            ),
          ),
        );
        await _settle(t, 15);
        final narrowVerify = find.text('体检验证');
        for (var i = 0;
            i < 25 && (narrowVerify.evaluate().isEmpty || t.getCenter(narrowVerify).dy > 500);
            i++) {
          await t.dragFrom(const Offset(8, 360), const Offset(0, -200));
          await t.pump(const Duration(milliseconds: 40));
        }
        await t.tap(narrowVerify);
        await _settle(t, 8);
        expect(find.byTooltip('关闭体检结果'), findsOneWidget);
        for (var i = 0; i < 6; i++) {
          await t.dragFrom(const Offset(8, 360), const Offset(0, -300));
          await t.pump(const Duration(milliseconds: 40));
        }
        for (var i = 0; i < 6; i++) {
          await t.dragFrom(const Offset(8, 200), const Offset(0, 300));
          await t.pump(const Duration(milliseconds: 40));
        }
        expect(t.takeException(), isNull, reason: 'Zero overflow with verify box & presets in $mode');
      }
    });

    testWidgets('MockLocationScreen：路线回放体检使用实时轨迹点，切换目标自动解除检测锁定', (t) async {
      _setScreen(t, const Size(411, 900));
      final native = FakeNative(
        work: [FakeNative.app('com.tencent.mm', '微信')],
        personal: [FakeNative.app('com.tencent.mm', '微信')],
      )
        ..state = 'ready'
        ..realLocation = {'lat': 39.908722, 'lng': 116.397499};
      native.install(t);
      FakeNative.virtualAvailable = true;
      addTearDown(() => FakeNative.virtualAvailable = false);

      final prefs = await _freshPrefs(_seededClonePrefs());
      await t.pumpWidget(
        buildProviders(
          prefs,
          child: const MaterialApp(home: MockLocationScreen()),
        ),
      );
      await t.pump();
      await t.element(find.byType(MockLocationScreen)).read<CloneStore>().refresh();
      await _settle(t, 20);

      Future<void> scrollUntilHittable(Finder f, double dyStep) async {
        for (var i = 0; i < 20; i++) {
          if (f.evaluate().isNotEmpty) {
            final y = t.getCenter(f).dy;
            if (y >= 40 && y <= 840) break;
          }
          await t.dragFrom(const Offset(8, 360), Offset(0, dyStep));
          await t.pump(const Duration(milliseconds: 40));
        }
      }

      // 1) 路线回放激活时，即使地图中心仍在 39.908722，点「体检验证」也应传实时轨迹坐标 31.230416
      final loc = t.element(find.byType(MockLocationScreen)).read<LocationStore>();
      await loc.startRoute(
        MockRoute(
          id: 'r:sh_verify',
          name: '外滩路线',
          points: const [
            GeoPoint(31.230416, 121.473701),
            GeoPoint(31.240416, 121.483701),
          ],
        ),
        'global',
      );
      await _settle(t, 4);

      final verifyBtn = find.text('体检验证');
      await scrollUntilHittable(verifyBtn, -220);
      await t.tap(verifyBtn);
      await _settle(t, 8);

      final verifyCalls = native.calls.where((c) => c.method == 'verifyMockLocation').toList();
      expect(verifyCalls, isNotEmpty);
      final vArgs = verifyCalls.last.arguments as Map;
      expect((vArgs['lat'] as num).toDouble(), closeTo(31.230416, 0.02));
      expect((vArgs['lng'] as num).toDouble(), closeTo(121.473701, 0.02));
      loc.stopRoute();
      await _settle(t, 4);

      // 2) 点「体检验证」处于异步等待中时切换分身，按钮应立即解锁且旧结果不再回写污染新分身
      final pendingVerify = Completer<Map<String, Object?>>();
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
          .setMockMethodCallHandler(FakeNative.channel, (call) async {
        final a = call.arguments is Map ? call.arguments as Map : const {};
        switch (call.method) {
          case 'verifyMockLocation':
            return await pendingVerify.future;
          case 'getCloneLocation':
            return {
              'enabled': true,
              'lat': a['lat'] ?? 39.908722,
              'lng': a['lng'] ?? 116.397499,
              'bearing': 0.0,
              'speed': 0.0,
              'accuracy': 5.0,
              'altitude': 35.0,
              'jitterMeters': 2.5,
              'isolateSideChannels': true,
            };
          case 'getCloneLocationStats':
            return {'wifiBlocked': 4, 'cellBlocked': 2, 'locationServed': 9, 'updatedAtMs': 0};
          default:
            return null;
        }
      });

      await scrollUntilHittable(verifyBtn, -220);
      await t.tap(verifyBtn);
      await t.pump();
      expect(find.text('检测中'), findsOneWidget);

      final wechatChip = find.widgetWithText(ChoiceChip, '微信');
      await scrollUntilHittable(wechatChip, 240);
      await t.tap(wechatChip);
      await _settle(t, 4);

      expect(find.text('检测中'), findsNothing);
      pendingVerify.complete(const {'verdict': 'not_running', 'syncedCount': 0, 'totalCount': 3});
      await _settle(t, 6);
      expect(find.text('系统模拟定位服务未运行'), findsNothing);

      await scrollUntilHittable(verifyBtn, -220);
      await t.tap(verifyBtn);
      await _settle(t, 6);
      expect(find.textContaining('分身独立定位已生效'), findsOneWidget);
      expect(find.text('Hook 接管定位 9 次 · 已拦截 Wi-Fi 4 次 · 已拦截基站 2 次'), findsOneWidget);
    });
  });
}
