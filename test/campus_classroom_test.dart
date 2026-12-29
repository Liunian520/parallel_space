import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:parallel_space/main.dart' show buildProviders;
import 'package:parallel_space/models/campus_models.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/models/location_models.dart';
import 'package:parallel_space/screens/mock_location_screen.dart';
import 'package:parallel_space/services/campus_search_service.dart';
import 'package:parallel_space/services/china_coord.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/state/location_store.dart';
import 'package:parallel_space/widgets/campus_classroom_sheet.dart';
import 'package:parallel_space/widgets/glass.dart';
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
  for (var i = 0; i < 6; i++) {
    await t.dragFrom(const Offset(8, 360), const Offset(0, -300));
    await t.pump(const Duration(milliseconds: 40));
  }
  for (var i = 0; i < 6; i++) {
    await t.dragFrom(const Offset(8, 200), const Offset(0, 300));
    await t.pump(const Duration(milliseconds: 40));
  }
}

http.Response _jsonResp(Object data, [int status = 200]) => http.Response.bytes(
      utf8.encode(jsonEncode(data)),
      status,
      headers: const {'content-type': 'application/json; charset=utf-8'},
    );

void main() {
  group('高校教室模型、楼层海拔与分享编解码', () {
    test('normalizeFloor、formatFloorLabel、computeFloorAltitude 与 BuildingWing.applyOffset 准确计算', () {
      expect(normalizeFloor(0), 1);
      expect(normalizeFloor(-9), -2);
      expect(normalizeFloor(88), 30);

      expect(formatFloorLabel(-1), 'B1');
      expect(formatFloorLabel(1), '1F');
      expect(formatFloorLabel(3), '3F');

      expect(computeFloorAltitude(35.0, 1), closeTo(35.0, 1e-6));
      expect(computeFloorAltitude(35.0, 3), closeTo(35.0 + 2 * kDefaultFloorHeightMeters, 1e-6));
      expect(computeFloorAltitude(35.0, -1), closeTo(35.0 - kDefaultFloorHeightMeters, 1e-6));

      const base = GeoPoint(39.991234, 116.326789);
      final east = BuildingWing.east.applyOffset(base);
      final north = BuildingWing.north.applyOffset(base);
      expect(east.lng, greaterThan(base.lng));
      expect(north.lat, greaterThan(base.lat));
      expect(RouteMath.distance(base, east), closeTo(12.0, 0.5));
      expect(RouteMath.distance(base, north), closeTo(12.0, 0.5));
    });

    test('CampusShareCodec 往返编解码（AECLASS1 分享码 + JSON）与 LocationStore 导入去重', () async {
      final rooms = [
        CampusClassroom(
          id: 'c1',
          school: '示例理工大学',
          building: '第一教学楼',
          unit: 'A座',
          floor: 3,
          room: '305',
          wing: BuildingWing.east,
          lat: 39.991234,
          lng: 116.326789,
          altitude: 42.6,
          note: '高数大教室',
        ),
        CampusClassroom(
          id: 'c2',
          school: '示例理工大学',
          building: '逸夫实验楼',
          floor: -1,
          room: 'B102',
          wing: BuildingWing.west,
          lat: 39.992100,
          lng: 116.325900,
          altitude: 31.2,
        ),
      ];

      final code = CampusShareCodec.encodeShareCode(rooms, school: '示例理工大学');
      expect(code.startsWith(CampusShareCodec.sharePrefix), isTrue);
      final decodedCode = CampusShareCodec.decode(code);
      expect(decodedCode.error, isNull);
      expect(decodedCode.school, '示例理工大学');
      expect(decodedCode.items.length, 2);
      expect(decodedCode.items.first.displayTitle, '第一教学楼 A座 3F 305');

      final jsonStr = CampusShareCodec.encodeJson(rooms, school: '示例理工大学');
      final decodedJson = CampusShareCodec.decode(jsonStr);
      expect(decodedJson.error, isNull);
      expect(decodedJson.items.length, 2);

      expect(CampusShareCodec.decode('AECLASS1:not-valid-base64').error, isNotNull);
      expect(CampusShareCodec.decode('').error, isNotNull);

      final prefs = await _freshPrefs();
      final store = LocationStore(prefs);
      expect(store.importClassrooms(decodedCode.items), 2);
      expect(store.classrooms.length, 2);
      // 再次导入相同记录应按 dedupKey 去重不膨胀
      store.importClassrooms(decodedJson.items);
      expect(store.classrooms.length, 2);
    });
  });

  group('高校检索、坐标纠偏、30天缓存与降级兜底', () {
    test('高德 v5 返回 GCJ-02 正确纠偏回 WGS-84，保留 25m 相邻楼栋并过滤 <15m 重复点', () async {
      const wgsUni = GeoPoint(39.999000, 116.326000);
      const wgsBldgA = GeoPoint(39.999400, 116.326400);
      const wgsBldgB = GeoPoint(39.999625, 116.326400); // ~25m 北侧
      const wgsBldgDup = GeoPoint(39.999440, 116.326400); // ~4.4m 应被 15m 去重

      GeoPoint shift(GeoPoint w) => wgs84ToGcj02(w.lat, w.lng);
      String gcjStr(GeoPoint g) => '${g.lng.toStringAsFixed(6)},${g.lat.toStringAsFixed(6)}';

      var httpCalls = 0;
      final client = MockClient((req) async {
        httpCalls++;
        if (req.url.host == 'restapi.amap.com' && req.url.path == '/v5/place/text') {
          return _jsonResp({
            'status': '1',
            'infocode': '10000',
            'pois': [
              {
                'id': 'u1',
                'name': '示例大学',
                'location': gcjStr(shift(wgsUni)),
                'cityname': '北京市',
                'adname': '海淀区',
                'address': '学院路1号',
              },
            ],
          });
        }
        if (req.url.host == 'restapi.amap.com' && req.url.path == '/v5/place/around') {
          return _jsonResp({
            'status': '1',
            'infocode': '10000',
            'pois': [
              {
                'id': 'b1',
                'name': '博学楼',
                'location': gcjStr(shift(wgsBldgA)),
                'address': '教学区',
              },
              {
                'id': 'b_dup',
                'name': '博学楼东门',
                'location': gcjStr(shift(wgsBldgDup)),
                'address': '4米内重复点',
              },
              {
                'id': 'b2',
                'name': '逸夫实验楼',
                'location': gcjStr(shift(wgsBldgB)),
                'address': '科研区',
              },
            ],
          });
        }
        return http.Response('not found', 404);
      });

      var fakeNow = DateTime(2026, 11, 1, 10, 0);
      final prefs = await _freshPrefs();
      final store = LocationStore(prefs, now: () => fakeNow);

      final uniRes1 = await CampusSearchService.searchUniversities(
        '示例大学',
        amapWebKey: 'test-amap-key',
        client: client,
        readCache: store.getCachedCampusQuery,
        writeCache: store.putCachedCampusQuery,
      );
      expect(uniRes1.source, 'amap');
      expect(uniRes1.fromCache, isFalse);
      expect(uniRes1.items.length, 1);
      expect(RouteMath.distance(uniRes1.items.first.point, wgsUni), lessThan(1.0));
      expect(httpCalls, 1);

      // 30 天内命中缓存（0 HTTP 请求）
      fakeNow = DateTime(2026, 11, 20, 10, 0);
      final uniRes2 = await CampusSearchService.searchUniversities(
        '示例大学',
        amapWebKey: 'test-amap-key',
        client: client,
        readCache: store.getCachedCampusQuery,
        writeCache: store.putCachedCampusQuery,
      );
      expect(uniRes2.fromCache, isTrue);
      expect(httpCalls, 1);

      // 超过 30 天（第 31 天）自动过期重查
      fakeNow = DateTime(2026, 12, 2, 11, 0);
      final uniRes3 = await CampusSearchService.searchUniversities(
        '示例大学',
        amapWebKey: 'test-amap-key',
        client: client,
        readCache: store.getCachedCampusQuery,
        writeCache: store.putCachedCampusQuery,
      );
      expect(uniRes3.fromCache, isFalse);
      expect(httpCalls, 2);

      // 拉取楼栋保留 25m 相邻楼、过滤 4.4m 重复点
      final bldgRes = await CampusSearchService.fetchCampusBuildings(
        uniRes1.items.first,
        amapWebKey: 'test-amap-key',
        client: client,
        readCache: store.getCachedCampusQuery,
        writeCache: store.putCachedCampusQuery,
      );
      expect(bldgRes.items.map((e) => e.name).toList(), ['博学楼', '逸夫实验楼']);
      expect(bldgRes.items.first.category, '教学楼');
      expect(bldgRes.items.last.category, '实验楼');
      expect(RouteMath.distance(bldgRes.items.first.point, wgsBldgA), lessThan(1.0));
    });

    test('高德配额超限(10003)与平台不匹配(10009)自动降级到免费 OSM，并验证代理与云端共建预留接口', () async {
      // 1) 10003 超额降级到 OSM Nominatim / Overpass
      final quotaClient = MockClient((req) async {
        if (req.url.host == 'restapi.amap.com') {
          return _jsonResp({'status': '0', 'infocode': '10003', 'info': 'DAILY_QUERY_OVER_LIMIT'});
        }
        if (req.url.host == 'nominatim.openstreetmap.org') {
          return _jsonResp([
            {
              'osm_id': 901,
              'name': '开源大学',
              'display_name': '开源大学, 海淀区, 北京市',
              'lat': '39.990100',
              'lon': '116.320100',
            },
          ]);
        }
        if (req.url.host == 'overpass-api.de') {
          return _jsonResp({
            'elements': [
              {
                'type': 'way',
                'id': 8801,
                'center': {'lat': 39.9905, 'lon': 116.3204},
                'tags': {'name': '理科教学楼', 'building': 'university'},
              },
            ],
          });
        }
        return http.Response('unexpected host', 404);
      });

      final uniOsm = await CampusSearchService.searchUniversities(
        '开源大学',
        amapWebKey: 'test-amap-key',
        client: quotaClient,
      );
      expect(uniOsm.source, 'osm');
      expect(uniOsm.quotaExceeded, isTrue);
      expect(uniOsm.warning, contains('月配额'));
      expect(uniOsm.items.single.name, '开源大学');

      final bldgOsm = await CampusSearchService.fetchCampusBuildings(
        uniOsm.items.single,
        amapWebKey: 'test-amap-key',
        client: quotaClient,
      );
      expect(bldgOsm.source, 'osm');
      expect(bldgOsm.quotaExceeded, isTrue);
      expect(bldgOsm.items.single.name, '理科教学楼');
      expect(bldgOsm.items.single.category, '教学楼');

      // 2) 10009 Key 平台类型不匹配提示
      final platMismatchClient = MockClient((req) async {
        if (req.url.host == 'restapi.amap.com') {
          return _jsonResp({'status': '0', 'infocode': '10009', 'info': 'USERKEY_PLAT_NOMATCH'});
        }
        if (req.url.host == 'nominatim.openstreetmap.org') {
          return _jsonResp([]);
        }
        return _jsonResp([]);
      });
      final mismatchRes = await CampusSearchService.searchUniversities(
        '某大学',
        amapWebKey: 'test-wrong-platform-key',
        client: platMismatchClient,
      );
      expect(mismatchRes.warning, contains('Web服务'));

      // 3) 服务端代理优先于直连高德，且预留云端拉取/上传接口可用
      final proxyClient = MockClient((req) async {
        if (req.url.host == 'proxy.example.com' && req.url.path == '/api/v1/campus/search') {
          return _jsonResp({
            'coordSys': 'wgs84',
            'items': [
              {'id': 'p1', 'name': '代理高校', 'lat': 31.23, 'lng': 121.47, 'address': '上海'},
            ],
          });
        }
        if (req.url.host == 'proxy.example.com' &&
            req.url.path == '/api/v1/campus/classrooms' &&
            req.method == 'GET') {
          return http.Response.bytes(
            utf8.encode(
              CampusShareCodec.encodeJson([
                CampusClassroom(
                  id: 'cl1',
                  school: '代理高校',
                  building: '明德楼',
                  floor: 2,
                  room: '201',
                  lat: 31.2305,
                  lng: 121.4705,
                ),
              ]),
            ),
            200,
            headers: const {'content-type': 'application/json; charset=utf-8'},
          );
        }
        if (req.url.host == 'proxy.example.com' &&
            req.url.path == '/api/v1/campus/classrooms' &&
            req.method == 'POST') {
          return _jsonResp({'ok': true, 'accepted': 1});
        }
        return http.Response('unexpected call', 500);
      });

      final proxyRes = await CampusSearchService.searchUniversities(
        '代理高校',
        amapWebKey: 'test-amap-key',
        proxyBaseUrl: 'https://proxy.example.com/',
        client: proxyClient,
      );
      expect(proxyRes.source, 'proxy');
      expect(proxyRes.items.single.name, '代理高校');

      final pulled = await CampusSearchService.fetchCloudClassrooms(
        proxyBaseUrl: 'https://proxy.example.com',
        school: '代理高校',
        client: proxyClient,
      );
      expect(pulled.error, isNull);
      expect(pulled.items.single.room, '201');

      final pushed = await CampusSearchService.uploadCloudClassrooms(
        proxyBaseUrl: 'https://proxy.example.com',
        school: '代理高校',
        items: pulled.items,
        client: proxyClient,
      );
      expect(pushed.ok, isTrue);
      expect(pushed.accepted, 1);
    });
  });

  group('高校教室 UI 联动与窄屏兼容', () {
    testWidgets('MockLocationScreen：配置 Key -> 搜高校/楼栋 -> 选 3F 东翼 305 保存定位 -> 导出导入与 320x568 窄屏', (t) async {
      final native = FakeNative()..state = 'ready';
      native.install(t);

      const uniPt = GeoPoint(39.999000, 116.326000);
      const bldgPt = GeoPoint(39.999400, 116.326400);
      final gcjUni = wgs84ToGcj02(uniPt.lat, uniPt.lng);
      final gcjBldg = wgs84ToGcj02(bldgPt.lat, bldgPt.lng);

      final client = MockClient((req) async {
        if (req.url.path == '/v5/place/text') {
          return _jsonResp({
            'status': '1',
            'infocode': '10000',
            'pois': [
              {
                'id': 'u1',
                'name': '测试大学东校区',
                'location': '${gcjUni.lng},${gcjUni.lat}',
                'cityname': '北京市',
                'adname': '海淀区',
                'address': '学府路8号',
              },
            ],
          });
        }
        if (req.url.path == '/v5/place/around') {
          return _jsonResp({
            'status': '1',
            'infocode': '10000',
            'pois': [
              {
                'id': 'b1',
                'name': '博学楼',
                'location': '${gcjBldg.lng},${gcjBldg.lat}',
                'address': '主教学区',
              },
            ],
          });
        }
        return _jsonResp({});
      });

      final prefs = await _freshPrefs();
      _setScreen(t, const Size(411, 900));

      Future<void> scrollTo(Finder f) async {
        for (var i = 0; i < 25 && f.evaluate().isEmpty; i++) {
          await t.dragFrom(const Offset(8, 360), const Offset(0, -240));
          await t.pump(const Duration(milliseconds: 40));
        }
        for (var i = 0; i < 30 && f.evaluate().isEmpty; i++) {
          await t.dragFrom(const Offset(8, 200), const Offset(0, 240));
          await t.pump(const Duration(milliseconds: 40));
        }
        await t.ensureVisible(f);
        await _settle(t, 4);
      }

      await t.pumpWidget(
        buildProviders(
          prefs,
          child: MaterialApp(
            home: MockLocationScreen(campusHttpClient: client),
          ),
        ),
      );
      await t.pump();
      final rootEl = t.element(find.byType(MockLocationScreen));
      final loc = rootEl.read<LocationStore>();
      await rootEl.read<CloneStore>().refresh();
      await _settle(t, 12);

      // 打开高校教室面板
      final openBtn = find.text('高校教室');
      await scrollTo(openBtn);
      await t.tap(openBtn);
      await _settle(t, 10);
      expect(find.text('高校教室定位'), findsOneWidget);

      // 配置高德 Web服务 Key（测试虚拟 Key）
      await t.tap(find.text('OSM 免费'));
      await _settle(t, 6);
      await t.enterText(find.widgetWithText(TextField, '高德 Web服务 Key（仅存本机，可留空）'), 'test-amap-key');
      await t.tap(find.text('保存配置'));
      await _settle(t, 6);
      expect(loc.amapWebKey, 'test-amap-key');
      expect(find.text('高德 Web'), findsOneWidget);

      // 搜索高校 -> 选中校区 -> 选中教学楼 -> 3F 东翼 305 -> 保存并定位
      await t.enterText(find.widgetWithText(TextField, '输入高校或校区名，如：清华大学'), '测试大学');
      await t.tap(find.widgetWithText(FilledButton, '搜索'));
      await _settle(t, 10);
      expect(find.text('测试大学东校区'), findsOneWidget);

      await t.tap(find.text('测试大学东校区'));
      await _settle(t, 10);
      expect(find.text('博学楼'), findsOneWidget);

      await t.tap(find.text('博学楼'));
      await _settle(t, 6);
      expect(find.text('设置楼层与教室定位'), findsOneWidget);

      await t.tap(find.widgetWithText(ChoiceChip, '3F'));
      await t.tap(find.widgetWithText(ChoiceChip, '东翼'));
      await t.enterText(find.widgetWithText(TextField, '教室号（如 305、阶梯二）'), '305');
      await t.tap(find.text('保存并定位'));
      await _settle(t, 10);

      expect(loc.classrooms.length, 1);
      expect(loc.classrooms.first.floor, 3);
      expect(loc.classrooms.first.wing, BuildingWing.east);
      expect(loc.altitude, closeTo(35.0 + 2 * kDefaultFloorHeightMeters, 0.01));
      expect(find.textContaining('博学楼 3F 305'), findsWidgets);

      // 重新打开检查「我的教室」树形结构与「分享与共建」文件保存/分享码导入去重
      await scrollTo(find.text('管理全部'));
      await t.tap(find.text('管理全部'));
      await _settle(t, 10);

      await t.tap(find.text('我的教室（1）'));
      await _settle(t, 6);
      final sheet = find.byType(CampusClassroomSheet);
      expect(find.descendant(of: sheet, matching: find.text('测试大学东校区')), findsOneWidget);
      expect(find.descendant(of: sheet, matching: find.text('博学楼')), findsOneWidget);
      expect(find.descendant(of: sheet, matching: find.textContaining('3F 305')), findsOneWidget);

      await t.tap(find.text('分享与共建'));
      await _settle(t, 6);
      await t.tap(find.text('保存文件'));
      await _settle(t, 6);
      expect(native.lastSavedFileName, 'campus_classrooms.aeclass.json');
      final exportedJson = native.lastSavedFileContent!;
      final parsedExport = CampusShareCodec.decode(exportedJson);
      expect(parsedExport.items.length, 1);

      final shareCode = CampusShareCodec.encodeShareCode(parsedExport.items);
      await t.enterText(find.widgetWithText(TextField, '粘贴分享码或 JSON 内容'), shareCode);
      await t.tap(find.text('解析并导入'));
      await _settle(t, 6);
      expect(loc.classrooms.length, 1);

      // 关闭弹窗后测试 320x568 @ 1.3x 浅/深色零溢出（MockLocationScreen + CampusClassroomSheet 3 个 Tab）
      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        _setScreen(t, const Size(320, 568), textScale: 1.3);
        await t.pumpWidget(
          buildProviders(
            prefs,
            child: MaterialApp(
              key: ValueKey('campus_app_$mode'),
              themeMode: mode,
              theme: ThemeData.light(useMaterial3: true),
              darkTheme: ThemeData.dark(useMaterial3: true),
              home: MockLocationScreen(
                key: ValueKey('campus_narrow_$mode'),
                campusHttpClient: client,
              ),
            ),
          ),
        );
        await _settle(t, 12);
        await _scrollThrough(t);
        expect(t.takeException(), isNull, reason: 'Zero overflow on MockLocationScreen with campus in $mode');

        await scrollTo(find.text('管理全部'));
        await t.tap(find.text('管理全部'));
        await _settle(t, 10);
        for (final tabLabel in ['搜高校楼栋', '我的教室（1）', '分享与共建']) {
          await t.tap(find.text(tabLabel));
          await _settle(t, 6);
          expect(t.takeException(), isNull, reason: 'Zero overflow on CampusClassroomSheet ($tabLabel, $mode)');
        }
        for (final w in t.widgetList<Text>(find.byType(Text))) {
          final txt = w.data ?? w.textSpan?.toPlainText() ?? '';
          expect(txt.contains('`'), isFalse, reason: 'Unexpected raw backtick: $txt');
        }
      }
    });
  });

  group('审计回归测试（信封解包 / 缓存按源隔离 / 海拔不叠加 / 清空确认 / 异步竞态）', () {
    test('data 包装信封解析、云端 accepted 读取与按数据源隔离的 30 天缓存', () async {
      // 1) data 包装信封解码与云端 upload accepted 读取
      final wrapped = CampusShareCodec.decode(
        jsonEncode({
          'ok': true,
          'data': {
            'schema': CampusShareCodec.schemaV1,
            'school': '包装大学',
            'items': [
              CampusClassroom(
                id: 'w1',
                school: '包装大学',
                building: '主楼',
                floor: 4,
                room: '402',
                lat: 39.91,
                lng: 116.41,
              ).toJson(),
            ],
          },
        }),
      );
      expect(wrapped.error, isNull);
      expect(wrapped.school, '包装大学');
      expect(wrapped.items.single.room, '402');

      final cloudClient = MockClient((req) async {
        if (req.url.path == '/api/v1/campus/classrooms' && req.method == 'POST') {
          return _jsonResp({'ok': true, 'data': {'accepted': 2}});
        }
        return _jsonResp({}, 404);
      });
      final uploadRes = await CampusSearchService.uploadCloudClassrooms(
        proxyBaseUrl: 'https://proxy.example.com',
        school: '包装大学',
        items: wrapped.items,
        client: cloudClient,
      );
      expect(uploadRes.ok, isTrue);
      expect(uploadRes.accepted, 2);

      // 2) 先无 Key 走 OSM 缓存，再配高德 Key 不应命中旧 OSM 缓存
      final tierClient = MockClient((req) async {
        if (req.url.host == 'nominatim.openstreetmap.org') {
          return _jsonResp([
            {'osm_id': 1, 'name': '开源检索大学', 'lat': '39.99', 'lon': '116.32'},
          ]);
        }
        if (req.url.host == 'restapi.amap.com') {
          final gcj = wgs84ToGcj02(39.991, 116.321);
          return _jsonResp({
            'status': '1',
            'infocode': '10000',
            'pois': [
              {'id': 'a1', 'name': '高德检索大学', 'location': '${gcj.lng},${gcj.lat}', 'address': '海淀'},
            ],
          });
        }
        return _jsonResp({});
      });

      final prefs = await _freshPrefs();
      final store = LocationStore(prefs);
      final resOsm = await CampusSearchService.searchUniversities(
        '测试隔离',
        amapWebKey: '',
        client: tierClient,
        readCache: store.getCachedCampusQuery,
        writeCache: store.putCachedCampusQuery,
      );
      expect(resOsm.source, 'osm');
      expect(resOsm.items.single.name, '开源检索大学');

      final resAmap = await CampusSearchService.searchUniversities(
        '测试隔离',
        amapWebKey: 'test-amap-key',
        client: tierClient,
        readCache: store.getCachedCampusQuery,
        writeCache: store.putCachedCampusQuery,
      );
      expect(resAmap.source, 'amap');
      expect(resAmap.fromCache, isFalse);
      expect(resAmap.items.single.name, '高德检索大学');
    });

    testWidgets('连续选择 3F 海拔不叠加、清空本校二次确认与换校竞态取消', (t) async {
      final native = FakeNative()..state = 'ready';
      native.install(t);

      Completer<http.Response>? bldgCompleter;
      final gcjUni = wgs84ToGcj02(39.999, 116.326);
      final gcjBldg = wgs84ToGcj02(39.9994, 116.3264);

      final client = MockClient((req) async {
        if (req.url.path == '/v5/place/text') {
          final kw = req.url.queryParameters['keywords'] ?? '';
          return _jsonResp({
            'status': '1',
            'infocode': '10000',
            'pois': [
              {
                'id': 'u1',
                'name': kw.contains('延迟') ? '延迟大学' : '测试大学东校区',
                'location': '${gcjUni.lng},${gcjUni.lat}',
                'address': '海淀',
              },
            ],
          });
        }
        if (req.url.path == '/v5/place/around') {
          if (bldgCompleter != null) {
            return bldgCompleter.future;
          }
          return _jsonResp({
            'status': '1',
            'infocode': '10000',
            'pois': [
              {'id': 'b1', 'name': '博学楼', 'location': '${gcjBldg.lng},${gcjBldg.lat}', 'address': '主教学区'},
            ],
          });
        }
        return _jsonResp({});
      });

      final prefs = await _freshPrefs();
      _setScreen(t, const Size(411, 900));

      Future<void> scrollTo(Finder f) async {
        for (var i = 0; i < 25 && f.evaluate().isEmpty; i++) {
          await t.dragFrom(const Offset(8, 360), const Offset(0, -240));
          await t.pump(const Duration(milliseconds: 40));
        }
        for (var i = 0; i < 30 && f.evaluate().isEmpty; i++) {
          await t.dragFrom(const Offset(8, 200), const Offset(0, 240));
          await t.pump(const Duration(milliseconds: 40));
        }
        await t.ensureVisible(f);
        await _settle(t, 4);
      }

      await t.pumpWidget(
        buildProviders(
          prefs,
          child: MaterialApp(home: MockLocationScreen(campusHttpClient: client)),
        ),
      );
      await t.pump();
      final rootEl = t.element(find.byType(MockLocationScreen));
      final loc = rootEl.read<LocationStore>()..updateCampusConfig(amapWebKey: 'test-amap-key');
      await rootEl.read<CloneStore>().refresh();
      await _settle(t, 10);

      // 第一次选择 3F -> 42.6m，groundAltitude 仍保持 35.0m
      await scrollTo(find.text('高校教室'));
      await t.tap(find.text('高校教室'));
      await _settle(t, 10);
      await t.enterText(find.widgetWithText(TextField, '输入高校或校区名，如：清华大学'), '测试大学');
      await t.tap(find.widgetWithText(FilledButton, '搜索'));
      await _settle(t, 8);
      await t.tap(find.text('测试大学东校区'));
      await _settle(t, 8);
      await t.tap(find.text('博学楼'));
      await _settle(t, 6);
      await t.tap(find.widgetWithText(ChoiceChip, '3F'));
      await t.enterText(find.widgetWithText(TextField, '教室号（如 305、阶梯二）'), '305');
      await t.tap(find.text('保存并定位'));
      await _settle(t, 10);

      expect(loc.altitude, closeTo(42.6, 0.01));
      expect(loc.campusGroundAltitude, closeTo(35.0, 0.01));

      // 第二次再选择另一间 3F 教室 -> 海拔仍为 42.6m（绝不叠加成 50.2m）
      await scrollTo(find.text('管理全部'));
      await t.tap(find.text('管理全部'));
      await _settle(t, 10);
      await t.tap(find.text('我的教室（1）'));
      await _settle(t, 6);
      await t.tap(find.text('用当前地图点新建教室'));
      await _settle(t, 6);
      await t.enterText(find.widgetWithText(TextField, '学校名称（如：北京大学）'), '测试大学东校区');
      await t.enterText(find.widgetWithText(TextField, '教学楼 / 建筑名（如：第一教学楼）'), '第二教学楼');
      await t.tap(find.widgetWithText(ChoiceChip, '3F'));
      await t.enterText(find.widgetWithText(TextField, '教室号（如 305、阶梯二）'), '308');
      await t.tap(find.text('保存并定位'));
      await _settle(t, 10);

      expect(loc.classrooms.length, 2);
      expect(loc.altitude, closeTo(42.6, 0.01));
      expect(loc.campusGroundAltitude, closeTo(35.0, 0.01));

      // 清空本校二次确认：取消保留，确定删除
      await scrollTo(find.text('管理全部'));
      await t.tap(find.text('管理全部'));
      await _settle(t, 10);
      await t.tap(find.text('我的教室（2）'));
      await _settle(t, 6);
      await t.tap(find.byTooltip('清空本校'));
      await _settle(t, 6);
      expect(find.text('清空本校教室'), findsOneWidget);
      await t.tap(find.text('取消'));
      await _settle(t, 6);
      expect(loc.classrooms.length, 2);

      await t.tap(find.byTooltip('清空本校'));
      await _settle(t, 6);
      await t.tap(find.text('确定删除'));
      await _settle(t, 6);
      expect(loc.classrooms, isEmpty);

      // 异步竞态取消：点进高校拉楼栋尚未返回时点击「换校」，延迟结果到达不闪回
      await t.tap(find.text('搜高校楼栋'));
      await _settle(t, 6);
      bldgCompleter = Completer<http.Response>();
      await t.enterText(find.widgetWithText(TextField, '输入高校或校区名，如：清华大学'), '延迟大学');
      await t.tap(find.widgetWithText(FilledButton, '搜索'));
      await _settle(t, 8);
      await t.tap(find.widgetWithText(ListTile, '延迟大学'));
      await _settle(t, 2);
      await t.tap(find.text('换校'));
      await _settle(t, 4);
      bldgCompleter.complete(
        _jsonResp({
          'status': '1',
          'infocode': '10000',
          'pois': [
            {'id': 'stale', 'name': '不该闪回的旧教学楼', 'location': '${gcjBldg.lng},${gcjBldg.lat}'},
          ],
        }),
      );
      await _settle(t, 8);
      expect(find.text('不该闪回的旧教学楼'), findsNothing);
      expect(find.widgetWithText(ListTile, '延迟大学'), findsOneWidget);
    });
  });

  group('定位面板 5 步流式排版与折叠交互', () {
    testWidgets('就绪默认收起、1-5步说明/摘要/折叠切换及 320x568 @ 1.3x 浅深色零溢出', (t) async {
      final native = FakeNative(
        work: [FakeNative.app('com.tencent.mm', '微信')],
        personal: [FakeNative.app('com.tencent.mm', '微信')],
      )
        ..state = 'ready'
        ..realLocation = {'lat': 39.908722, 'lng': 116.397499}
        ..reverseGeoLabel = '北京天安门'
        ..mockEnvStatus = {
          'devOptionsEnabled': true,
          'mockAppSelected': true,
          'locationPermGranted': true,
          'gpsEnabled': true,
          'shizukuInstalled': true,
          'rootAvailable': false,
          'adbCommand': 'adb shell appops set com.parallelspace.parallel_space android:mock_location allow',
        };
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
            mockEnabled: false,
            mockLat: 39.908722,
            mockLng: 116.397499,
            mockName: '北京天安门',
          ).toJson(),
        ]),
      });
      _setScreen(t, const Size(411, 900));

      Future<void> scrollTo(Finder f) async {
        for (var i = 0; i < 25 && f.evaluate().isEmpty; i++) {
          await t.dragFrom(const Offset(8, 360), const Offset(0, -240));
          await t.pump(const Duration(milliseconds: 40));
        }
        for (var i = 0; i < 30 && f.evaluate().isEmpty; i++) {
          await t.dragFrom(const Offset(8, 200), const Offset(0, 240));
          await t.pump(const Duration(milliseconds: 40));
        }
        await t.ensureVisible(f);
        await _settle(t, 4);
      }

      await t.pumpWidget(
        buildProviders(
          prefs,
          child: const MaterialApp(home: MockLocationScreen(initialTargetUid: 'w:com.tencent.mm')),
        ),
      );
      await t.pump();
      await t.element(find.byType(MockLocationScreen)).read<CloneStore>().refresh();
      await _settle(t, 15);

      // 1) 顶部环境状态全绿时显示「已就绪」且默认收起按钮；点「配置」展开，再点「收起」折叠
      expect(find.text('已就绪'), findsOneWidget);
      expect(find.text('前往开发者选项'), findsNothing);
      await t.tap(find.text('配置'));
      await _settle(t, 6);
      expect(find.text('前往开发者选项'), findsOneWidget);

      final envCard = find.ancestor(of: find.text('开发者模拟定位工具状态'), matching: find.byType(Glass)).first;
      await t.tap(find.descendant(of: envCard, matching: find.text('收起')));
      await _settle(t, 6);
      expect(find.text('前往开发者选项'), findsNothing);

      // 2) 第 1 步对象说明与第 3 步控制副标题联动
      expect(find.text('选择定位对象'), findsOneWidget);
      expect(find.textContaining('免开系统开发者模拟位置'), findsOneWidget);
      await scrollTo(find.text('当前将作用于：微信'));
      expect(find.text('当前将作用于：微信'), findsOneWidget);

      await scrollTo(find.text('系统全局（开发者工具）'));
      await t.tap(find.text('系统全局（开发者工具）'));
      await _settle(t, 6);
      expect(find.textContaining('作用于整部手机所有应用'), findsOneWidget);
      await scrollTo(find.text('当前将作用于：系统全局'));
      expect(find.text('当前将作用于：系统全局'), findsOneWidget);

      // 3) 第 4 步拟真与防检测参数：始终展示摘要，默认展开且可收起/展开
      final step3Title = find.text('拟真与防检测参数');
      await scrollTo(step3Title);
      final step3Card = find.ancestor(of: step3Title, matching: find.byType(Glass)).first;
      expect(find.textContaining('微漂移 ±2.5m · 精度 5m'), findsOneWidget);
      expect(find.text('防回弹隔离（Wi-Fi 与基站）'), findsOneWidget);

      await t.tap(find.descendant(of: step3Card, matching: find.text('收起')));
      await _settle(t, 6);
      expect(find.text('防回弹隔离（Wi-Fi 与基站）'), findsNothing);
      expect(find.textContaining('微漂移 ±2.5m · 精度 5m'), findsOneWidget);

      await t.tap(find.descendant(of: step3Card, matching: find.text('展开')));
      await _settle(t, 6);
      expect(find.text('防回弹隔离（Wi-Fi 与基站）'), findsOneWidget);

      // 4) 320x568 @ 1.3x 浅/深色零溢出且无反引号（测试默认态与展开/收起切换态）
      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        _setScreen(t, const Size(320, 568), textScale: 1.3);
        await t.pumpWidget(
          buildProviders(
            prefs,
            child: MaterialApp(
              key: ValueKey('ux_narrow_$mode'),
              themeMode: mode,
              theme: ThemeData.light(useMaterial3: true),
              darkTheme: ThemeData.dark(useMaterial3: true),
              home: MockLocationScreen(
                key: ValueKey('ux_screen_$mode'),
                initialTargetUid: 'w:com.tencent.mm',
              ),
            ),
          ),
        );
        await t.pump();
        await t.element(find.byType(MockLocationScreen)).read<CloneStore>().refresh();
        await _settle(t, 12);
        await _scrollThrough(t);
        expect(t.takeException(), isNull, reason: 'Zero overflow (default) in $mode');

        await scrollTo(find.text('配置'));
        await t.tap(find.text('配置'));
        await _settle(t, 4);
        final advHeader = find.text('拟真与防检测参数');
        await scrollTo(advHeader);
        final advCard = find.ancestor(of: advHeader, matching: find.byType(Glass)).first;
        await t.tap(find.descendant(of: advCard, matching: find.text('收起')));
        await _settle(t, 4);
        await _scrollThrough(t);
        expect(t.takeException(), isNull, reason: 'Zero overflow (toggled) in $mode');

        for (final w in t.widgetList<Text>(find.byType(Text))) {
          final txt = w.data ?? w.textSpan?.toPlainText() ?? '';
          expect(txt.contains('`'), isFalse, reason: 'Unexpected raw backtick: $txt');
        }
      }
    });

    testWidgets('分身免配置自动折叠、切全局恢复待配置，以及长足迹/收藏窄屏零溢出', (t) async {
      final native = FakeNative(
        work: [FakeNative.app('com.tencent.mm', '微信')],
        personal: [FakeNative.app('com.tencent.mm', '微信')],
      )
        ..state = 'ready'
        ..realLocation = {'lat': 39.908722, 'lng': 116.397499}
        ..reverseGeoLabel = '清华大学经管学院 · 舜德楼 4F 东翼 402 超长教室名称演示测试'
        ..mockEnvStatus = {
          'devOptionsEnabled': true,
          'mockAppSelected': false,
          'locationPermGranted': true,
          'gpsEnabled': true,
          'shizukuInstalled': false,
          'rootAvailable': false,
          'adbCommand': 'adb shell appops set com.parallelspace.parallel_space android:mock_location allow',
        };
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
            mockEnabled: false,
            mockLat: 39.908722,
            mockLng: 116.397499,
            mockName: '清华大学经管学院 · 舜德楼 4F 东翼 402 超长教室名称演示测试',
          ).toJson(),
        ]),
      });
      _setScreen(t, const Size(411, 900));

      await t.pumpWidget(
        buildProviders(
          prefs,
          child: const MaterialApp(home: MockLocationScreen(initialTargetUid: 'w:com.tencent.mm')),
        ),
      );
      await t.pump();
      final screenElem = t.element(find.byType(MockLocationScreen));
      await screenElem.read<CloneStore>().refresh();
      screenElem.read<LocationStore>()
        ..recordRecent('测试大学东校区 · 博学楼 3F 东翼 305 高等数学阶梯教室超长名称', 39.91, 116.40)
        ..addFavorite('清华大学经管学院舜德楼四层东侧报告厅阶梯教室超长收藏名称', 40.00, 116.32);
      await _settle(t, 15);

      // 1) 虚拟引擎分身模式下默认免开系统模拟位置：展示「分身免配置」且自动收起开发者引导按钮
      expect(find.text('分身免配置'), findsOneWidget);
      expect(find.text('前往开发者选项'), findsNothing);
      await t.tap(find.text('配置'));
      await _settle(t, 6);
      expect(find.text('前往开发者选项'), findsOneWidget);

      final envCard = find.ancestor(of: find.text('开发者模拟定位工具状态'), matching: find.byType(Glass)).first;
      await t.tap(find.descendant(of: envCard, matching: find.text('收起')));
      await _settle(t, 6);
      expect(find.text('前往开发者选项'), findsNothing);

      // 2) 切换回「系统全局（开发者工具）」后恢复「待配置」并自动展开引导按钮
      await t.tap(find.text('系统全局（开发者工具）'));
      await _settle(t, 6);
      expect(find.text('待配置'), findsOneWidget);
      expect(find.text('前往开发者选项'), findsOneWidget);

      // 3) 320x568 @ 1.3x 浅/深色下长名称坐标栏、最近足迹与收藏 Chip 均零溢出且无反引号
      for (final mode in [ThemeMode.light, ThemeMode.dark]) {
        _setScreen(t, const Size(320, 568), textScale: 1.3);
        await t.pumpWidget(
          buildProviders(
            prefs,
            child: MaterialApp(
              key: ValueKey('per_clone_narrow_$mode'),
              themeMode: mode,
              theme: ThemeData.light(useMaterial3: true),
              darkTheme: ThemeData.dark(useMaterial3: true),
              home: MockLocationScreen(
                key: ValueKey('per_clone_screen_$mode'),
                initialTargetUid: 'w:com.tencent.mm',
              ),
            ),
          ),
        );
        await t.pump();
        await t.element(find.byType(MockLocationScreen)).read<CloneStore>().refresh();
        await _settle(t, 12);
        await _scrollThrough(t);
        expect(t.takeException(), isNull, reason: 'Zero overflow with long recent/favorite/address in $mode');

        for (final w in t.widgetList<Text>(find.byType(Text))) {
          final txt = w.data ?? w.textSpan?.toPlainText() ?? '';
          expect(txt.contains('`'), isFalse, reason: 'Unexpected raw backtick: $txt');
        }
      }
    });
  });
}
