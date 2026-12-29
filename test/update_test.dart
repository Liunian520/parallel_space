import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:parallel_space/config/update_config.dart';
import 'package:parallel_space/screens/home_screen.dart';
import 'package:parallel_space/screens/settings_screen.dart';
import 'package:parallel_space/services/update_manifest.dart';
import 'package:parallel_space/services/update_service.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/state/location_store.dart';
import 'package:parallel_space/state/private_space_store.dart';
import 'package:parallel_space/state/settings_store.dart';
import 'package:parallel_space/widgets/section_tile.dart';
import 'package:parallel_space/widgets/update_sheet.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'fake_native.dart';

Future<SharedPreferences> _freshPrefs([Map<String, Object> initial = const {}]) async {
  SharedPreferences.setMockInitialValues(initial);
  return SharedPreferences.getInstance();
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('versionCode scheme', () {
    test('1.2.4 → 10204；1.3.x → 12300+patch', () {
      expect(encodeVersionCode(1, 2, 4), 10204);
      expect(encodeVersionCode(1, 3, 0), 12300);
      expect(encodeVersionCode(1, 3, 6), 12306);
      expect(encodeVersionCode(1, 3, 13), 12313);
      expect(encodeVersionCode(1, 3, 14), 12314);
      expect(versionCodeFromName('1.2.4'), 10204);
      expect(versionCodeFromName('1.3.0+12300'), 12300);
      expect(versionCodeFromName('1.3.13'), 12313);
      expect(versionCodeFromName('1.3.14'), 12314);
      expect(versionCodeFromName('bogus'), isNull);
    });
  });

  group('update URLs', () {
    test('bootstrap primary & multi-source fallback candidates', () {
      expect(kUpdateServiceBaseUrl, 'https://app.liunianai.cn');
      expect(kUpdateBootstrapUrl, 'https://app.liunianai.cn/api/v1/app/bootstrap');
      expect(kUpdateDownloadPageUrl, 'https://app.liunianai.cn/apps/parallel-space');
      expect(
        buildBootstrapUri(channel: 'beta').toString(),
        'https://app.liunianai.cn/api/v1/app/bootstrap?channel=beta',
      );

      expect(kUpdateManifestUrl, contains('raw.githubusercontent.com'));
      expect(kUpdateManifestUrl, contains('update_manifest.txt'));
      expect(kUpdateManifestJsDelivrUrl, contains('cdn.jsdelivr.net'));
      expect(kUpdateManifestGhProxyUrl, contains('ghproxy'));
      expect(kUpdateManifestDiskUrl, startsWith('https://link.liunianai.cn/f/'));
      expect(kUpdateShareFallbackUrl, startsWith('https://link.liunianai.cn/'));

      final c = kUpdateManifestHttpCandidates;
      expect(c.length, 4);
      expect(c[0], kUpdateManifestUrl);
      expect(c[1], kUpdateManifestJsDelivrUrl);
      expect(c[2], kUpdateManifestGhProxyUrl);
      expect(c[3], kUpdateManifestDiskUrl);
      expect(kUpdateManifestUrl, isNot(contains('n8afhu')), reason: 'app must not use shield short link as primary');
    });

    test('cacheBustUrl appends epochMs', () {
      final a = cacheBustUrl('https://example.com/m.txt', epochMs: 42);
      expect(a, 'https://example.com/m.txt?t=42');
      final b = cacheBustUrl('https://example.com/m.txt?x=1', epochMs: 99);
      expect(b, 'https://example.com/m.txt?x=1&t=99');
    });
  });

  group('UpdateManifest.tryParse & shouldOfferUpdate', () {
    test('valid with apkShareUrl', () {
      final m = UpdateManifest.tryParse({
        'versionName': '1.3.6',
        'versionCode': 12306,
        'apkUrl': 'https://link.liunianai.cn/f/disk/a/parallel_space.apk',
        'apkShareUrl': 'https://link.liunianai.cn/abcd',
        'sha256': 'a' * 64,
        'size': 19970000,
        'notes': 'fix',
        'publishedAt': '2026-10-27T00:00:00+08:00',
      });
      expect(m, isNotNull);
      expect(m!.apkShareUrl, 'https://link.liunianai.cn/abcd');
      expect(m.isNewerThanApp(currentCode: 10305, currentName: '1.3.5'), isTrue);
      expect(m.isNewerThanApp(currentCode: 12302, currentName: '1.3.2'), isTrue);
      expect(m.isNewerThanApp(currentCode: 12306, currentName: '1.3.6'), isFalse);
      expect(m.isNewerThanApp(currentCode: 12311, currentName: '1.3.11'), isFalse);
      expect(
        UpdateManifest.tryParse({
          'versionName': '1.3.12',
          'versionCode': 12312,
          'apkUrl': 'https://link.liunianai.cn/f/x.apk',
          'sha256': 'b' * 64,
          'size': 1,
        })!.isNewerThanApp(currentCode: 12311, currentName: '1.3.11'),
        isTrue,
      );
    });

    test('ABI offset & shouldOfferUpdate pinned/forced/rebuild rules', () {
      final m = UpdateManifest(
        versionName: '1.3.47',
        versionCode: 14347,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/260',
        sha256: 'c' * 64,
        size: 1024,
        notes: 'ok',
      );
      expect(m.shouldOfferUpdate(currentCode: 14344, currentName: '1.3.44'), isTrue);
      expect(m.shouldOfferUpdate(currentCode: 14347, currentName: '1.3.47'), isFalse);
      expect(m.shouldOfferUpdate(currentCode: 12347, currentName: '1.3.47'), isFalse);

      final forced = UpdateManifest(
        versionName: '1.3.47',
        versionCode: 14347,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/260',
        sha256: 'c' * 64,
        size: 1024,
        notes: '',
        isForced: true,
      );
      expect(forced.shouldOfferUpdate(currentCode: 14344, currentName: '1.3.44', serverHasUpdate: false), isTrue);

      final rebuild = UpdateManifest(
        versionName: '1.3.47',
        versionCode: 14347,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/261',
        sha256: 'd' * 64,
        size: 1024,
        notes: '',
        sameVersionRebuild: true,
      );
      expect(rebuild.shouldOfferUpdate(currentCode: 14347, currentName: '1.3.47'), isTrue);

      final pinnedRollback = UpdateManifest(
        versionName: '1.3.44',
        versionCode: 14344,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/252',
        sha256: 'e' * 64,
        size: 1024,
        notes: '',
        pinned: true,
      );
      expect(pinnedRollback.shouldOfferUpdate(currentCode: 14347, currentName: '1.3.47'), isTrue);
      expect(pinnedRollback.shouldOfferUpdate(currentCode: 14344, currentName: '1.3.44'), isFalse);

      // Regression: isForced on same/older version must NOT loop infinitely.
      expect(forced.shouldOfferUpdate(currentCode: 14347, currentName: '1.3.47', serverHasUpdate: true), isFalse);
      expect(forced.shouldOfferUpdate(currentCode: 14348, currentName: '1.3.48', serverHasUpdate: true), isFalse);

      // Regression: pinned comparison normalizes ABI offset so base 12356 vs arm64 14356 (same version) does NOT loop.
      final pinnedBase = UpdateManifest(
        versionName: '1.3.56',
        versionCode: 12356,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/262',
        sha256: 'f' * 64,
        size: 1024,
        notes: '',
        pinned: true,
      );
      expect(pinnedBase.shouldOfferUpdate(currentCode: 14356, currentName: '1.3.56'), isFalse);
    });

    test('missing fields → null', () {
      expect(UpdateManifest.tryParse({'versionName': '1.0.0'}), isNull);
      expect(UpdateManifest.tryParse({'versionCode': 1, 'apkUrl': 'ftp://x', 'sha256': 'a' * 64, 'size': 1, 'versionName': '1.0.0'}), isNull);
      expect(UpdateManifest.tryParse({'versionName': '1.0.0', 'versionCode': 1, 'apkUrl': 'https://x', 'sha256': 'dead', 'size': 1}), isNull);
    });

    test('sha normalized to lowercase hex', () {
      final m = UpdateManifest.tryParse({
        'versionName': '1.0.0',
        'versionCode': '10000',
        'apkUrl': 'http://example.com/a.apk',
        'sha256': 'AA' * 32,
        'size': 10,
      });
      expect(m!.sha256, 'aa' * 32);
      expect(m.apkShareUrl, isNull);
    });

    test('JSON string roundtrip', () {
      final raw =
          '{"versionName":"1.3.0","versionCode":10300,"apkUrl":"https://x/a.apk","sha256":"${'ab' * 32}","size":12,"notes":""}';
      expect(UpdateManifest.tryParse(jsonDecode(raw)), isNotNull);
    });
  });

  group('BootstrapPayload.tryParse', () {
    test('parses live has_update=true with announcements sorting, expiration & maintenance', () {
      final now = DateTime.parse('2026-11-25T18:00:00+08:00');
      final payload = BootstrapPayload.tryParse({
        'ok': true,
        'message': 'ok',
        'data': {
          'maintenance': {'enabled': true, 'message': '例行维护'},
          'config': {
            'features': {'auto_check_update': true},
          },
          'announcements': [
            {
              'id': 'low',
              'title': '低优先级通知',
              'content': '内容1',
              'style': 'banner',
              'priority': 1,
              'enabled': true,
              'until': '2026-11-26T00:00:00+08:00',
              'action_url': 'https://app.liunianai.cn/apps/parallel-space',
            },
            {
              'id': 'high',
              'title': '置顶公告',
              'content': '内容2',
              'style': 'dialog',
              'priority': 10,
              'enabled': true,
            },
            {
              'id': 'expired',
              'title': '过期公告',
              'content': '不应出现',
              'enabled': true,
              'until': '2026-11-25T17:00:00+08:00',
            },
            {
              'id': 'bad_scheme',
              'title': '链接安全测试',
              'content': '内容3',
              'priority': 2,
              'enabled': true,
              'action_url': 'javascript:alert(1)',
            },
          ],
          'update': {
            'has_update': true,
            'same_version_rebuild': false,
            'channel': 'stable',
            'pinned': false,
            'is_forced': true,
            'min_os_version': 'Android 8.0+',
            'version_code': 14347,
            'version_name': '1.3.47',
            'changelog': 'Phase 1 发布',
            'file_size': 21739240,
            'sha256': 'AB' * 32,
            'download_url': 'https://app.liunianai.cn/api/v1/app/download/260',
            'store_url': null,
            'release_id': 260,
          },
          'force_update': true,
        },
      }, now: now);

      expect(payload, isNotNull);
      expect(payload!.maintenance.enabled, isTrue);
      expect(payload.maintenance.message, '例行维护');
      expect(payload.hasUpdate, isTrue);
      expect(payload.forceUpdate, isTrue);
      expect(payload.manifest!.versionCode, 14347);
      expect(payload.manifest!.sha256, 'ab' * 32);
      expect(payload.manifest!.isForced, isTrue);
      expect(payload.manifest!.minOsVersion, 'Android 8.0+');
      expect(payload.manifest!.apkShareUrl, kUpdateDownloadPageUrl);

      expect(payload.announcements.map((a) => a.id).toList(), ['high', 'bad_scheme', 'low']);
      expect(payload.announcements[0].isDialog, isTrue);
      expect(payload.announcements[1].actionUrl, isNull);
      expect(payload.announcements[2].actionUrl, 'https://app.liunianai.cn/apps/parallel-space');
    });

    test('parses has_update=false & rejects invalid sha256', () {
      final upToDate = BootstrapPayload.tryParse({
        'ok': true,
        'data': {
          'update': {'has_update': false, 'message': '已是最新版本'},
          'announcements': [],
          'force_update': false,
          'maintenance': {'enabled': false, 'message': ''},
        },
      });
      expect(upToDate, isNotNull);
      expect(upToDate!.hasUpdate, isFalse);
      expect(upToDate.updateMessage, '已是最新版本');
      expect(upToDate.manifest, isNull);

      final badSha = BootstrapPayload.tryParse({
        'ok': true,
        'data': {
          'update': {
            'has_update': true,
            'version_code': 14348,
            'version_name': '1.3.48',
            'download_url': 'https://app.liunianai.cn/api/v1/app/download/261',
            'file_size': 1024,
            'sha256': 'not-a-sha',
          },
        },
      });
      expect(badSha, isNotNull);
      expect(badSha!.hasUpdate, isFalse);
      expect(badSha.manifest, isNull);
    });
  });

  group('UpdateService bootstrap, fallback & download', () {
    test('primary bootstrap sends exact public client headers (no auth token) & returns available', () async {
      final prefs = await _freshPrefs();
      late http.Request captured;
      final client = MockClient((req) async {
        captured = req;
        return http.Response(
          jsonEncode({
            'ok': true,
            'data': {
              'maintenance': {'enabled': false, 'message': ''},
              'announcements': [
                {'id': 'a1', 'title': '版本通知', 'content': '欢迎体验 1.3.47', 'style': 'banner', 'priority': 5},
              ],
              'update': {
                'has_update': true,
                'version_code': 14347,
                'version_name': '1.3.47',
                'changelog': '新版本',
                'file_size': 21739240,
                'sha256': 'f' * 64,
                'download_url': 'https://app.liunianai.cn/api/v1/app/download/260',
              },
              'force_update': false,
            },
          }),
          200,
          headers: {'content-type': 'application/json; charset=utf-8'},
        );
      });

      final svc = UpdateService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14344, name: '1.3.44'),
      );
      final res = await svc.check(force: true);

      expect(res.kind, UpdateCheckResultKind.available);
      expect(res.fromBootstrap, isTrue);
      expect(res.manifest?.versionName, '1.3.47');
      expect(svc.bannerAnnouncements, hasLength(1));

      expect(captured.url.toString(), 'https://app.liunianai.cn/api/v1/app/bootstrap?channel=stable');
      expect(captured.headers['X-App-Package'], 'com.parallelspace.parallel_space');
      expect(captured.headers['X-App-Version-Code'], '14344');
      expect(captured.headers['X-App-Version-Name'], '1.3.44');
      expect(captured.headers['X-App-Channel'], 'stable');
      expect(captured.headers.keys.map((k) => k.toLowerCase()), isNot(contains('authorization')));
      expect(captured.url.queryParameters.containsKey('token'), isFalse);
    });

    test('falls back to legacy manifest when bootstrap returns 503', () async {
      final prefs = await _freshPrefs();
      final requestedHosts = <String>[];
      final client = MockClient((req) async {
        requestedHosts.add(req.url.host);
        if (req.url.host == 'app.liunianai.cn') {
          return http.Response('{"ok":false}', 503);
        }
        return http.Response(
          jsonEncode({
            'versionName': '1.3.47',
            'versionCode': 12347,
            'apkUrl': 'https://link.liunianai.cn/f/test.apk',
            'sha256': 'e' * 64,
            'size': 2000,
            'notes': 'fallback manifest',
          }),
          200,
        );
      });

      final svc = UpdateService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14344, name: '1.3.44'),
      );
      final res = await svc.check(force: true);

      expect(requestedHosts.first, 'app.liunianai.cn');
      expect(res.kind, UpdateCheckResultKind.available);
      expect(res.fromBootstrap, isFalse);
      expect(res.manifest?.notes, 'fallback manifest');
    });

    test('download verifies SHA-256 and deletes tampered file on mismatch', () async {
      final tmp = await Directory.systemTemp.createTemp('upd_dl_test');
      const pathProviderChannel = MethodChannel('plugins.flutter.io/path_provider');
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(
        pathProviderChannel,
        (call) async => call.method == 'getTemporaryDirectory' ? tmp.path : null,
      );
      addTearDown(() async {
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(
          pathProviderChannel,
          null,
        );
        if (await tmp.exists()) await tmp.delete(recursive: true);
      });

      final apkBytes = utf8.encode('PK\x03\x04fake-apk-payload');
      final realSha = sha256.convert(apkBytes).toString();
      final prefs = await _freshPrefs();

      final goodClient = MockClient((_) async => http.Response.bytes(
            apkBytes,
            200,
            headers: {'content-type': 'application/vnd.android.package-archive'},
          ));
      final svcGood = UpdateService(prefs, httpClient: goodClient);
      final validManifest = UpdateManifest(
        versionName: '1.3.47',
        versionCode: 14347,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/260',
        sha256: realSha,
        size: apkBytes.length,
        notes: '',
      );
      final outFile = await svcGood.download(validManifest);
      expect(await outFile.exists(), isTrue);
      expect(await outFile.readAsBytes(), apkBytes);

      final badManifest = UpdateManifest(
        versionName: '1.3.47',
        versionCode: 14347,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/260',
        sha256: '0' * 64,
        size: apkBytes.length,
        notes: '',
      );
      await expectLater(
        () => svcGood.download(badManifest),
        throwsA(isA<StateError>().having((e) => e.message, 'message', contains('SHA-256'))),
      );
      expect(await outFile.exists(), isFalse);
    });
  });

  group('Forced update, maintenance & announcement UI', () {
    testWidgets('forced update sheet hides 稍后 & blocks back; maintenance dialog & banner dismiss work', (t) async {
      final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
      native.install(t);
      FakeNative.virtualAvailable = true;

      final client = MockClient((_) async => http.Response(
            jsonEncode({
              'ok': true,
              'data': {
                'maintenance': {'enabled': true, 'message': '今晚停机升级'},
                'announcements': [
                  {
                    'id': 'banner_1',
                    'title': '公告标题',
                    'content': '单分身定位已上线',
                    'style': 'banner',
                    'priority': 5,
                    'enabled': true,
                  },
                ],
                'update': {'has_update': false},
                'force_update': false,
              },
            }),
            200,
            headers: {'content-type': 'application/json; charset=utf-8'},
          ));

      final prefs = await _freshPrefs();
      final upd = UpdateService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14347, name: '1.3.47'),
      );
      final checkRes = await upd.check(force: true);
      expect(checkRes.fromBootstrap, isTrue);
      expect(upd.maintenance.enabled, isTrue);
      final store = CloneStore(prefs);
      await store.refresh();

      await t.pumpWidget(
        MultiProvider(
          providers: [
            ChangeNotifierProvider.value(value: store),
            ChangeNotifierProvider(create: (_) => SettingsStore(prefs)),
            ChangeNotifierProvider(create: (_) => LocationStore(prefs)),
            ChangeNotifierProvider(create: (_) => PrivateSpaceStore(prefs)..attach()),
            ChangeNotifierProvider.value(value: upd),
          ],
          child: MaterialApp(
            home: Scaffold(body: HomeScreen(onOpenSettings: () {})),
          ),
        ),
      );
      await t.pump();

      expect(find.text('今晚停机升级'), findsOneWidget);
      expect(find.text('公告标题'), findsOneWidget);
      expect(find.text('单分身定位已上线'), findsOneWidget);

      await t.tap(find.byTooltip('关闭公告'));
      await t.pump();
      expect(find.text('公告标题'), findsNothing);
      expect(upd.bannerAnnouncements, isEmpty);

      // Show forced update sheet via Builder context
      final ctx = t.element(find.byType(HomeScreen));
      showUpdateSheet(
        ctx,
        upd,
        UpdateManifest(
          versionName: '1.3.48',
          versionCode: 14348,
          apkUrl: 'https://app.liunianai.cn/api/v1/app/download/261',
          sha256: 'a' * 64,
          size: 2048,
          notes: '关键安全修复',
          isForced: true,
          minOsVersion: 'Android 8.0+',
        ),
      );
      await t.pump();
      for (var i = 0; i < 20; i++) {
        await t.pump(const Duration(milliseconds: 30));
      }
      expect(find.text('发现新版本 1.3.48'), findsOneWidget);
      expect(find.text('必须更新'), findsOneWidget);
      expect(find.textContaining('Android 8.0+'), findsOneWidget);
      expect(find.text('稍后'), findsNothing);
    });
  });

  group('Auto-popup cadence, snooze, silent Wi-Fi download & CF acceleration UI', () {
    test('coldStart check cadence & per-version snooze rules', () async {
      final t0 = DateTime.parse('2026-11-26T09:00:00Z');
      final prefs = await _freshPrefs({
        'upd.lastCheckMs': t0.millisecondsSinceEpoch,
      });
      final svc = UpdateService(prefs);

      expect(svc.shouldAutoCheck(coldStart: true, now: t0.add(const Duration(seconds: 30))), isFalse);
      expect(svc.shouldAutoCheck(coldStart: true, now: t0.add(const Duration(seconds: 65))), isTrue);
      expect(svc.shouldAutoCheck(coldStart: false, now: t0.add(const Duration(minutes: 10))), isFalse);
      expect(svc.shouldAutoCheck(coldStart: false, now: t0.add(const Duration(minutes: 16))), isTrue);

      final m52 = UpdateManifest(
        versionName: '1.3.52',
        versionCode: 14352,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/265',
        sha256: 'a' * 64,
        size: 1024,
        notes: 'notes',
      );
      expect(svc.shouldAutoShowSheet(m52, now: t0), isTrue);
      svc.snoozeAutoPrompt(14352, now: t0);
      expect(svc.shouldAutoShowSheet(m52, now: t0.add(const Duration(hours: 2))), isFalse);
      expect(svc.shouldAutoShowSheet(m52, now: t0.add(const Duration(hours: 7))), isTrue);

      // Newer version immediately breaks snooze of previous version
      final m53 = UpdateManifest(
        versionName: '1.3.53',
        versionCode: 14353,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/266',
        sha256: 'b' * 64,
        size: 1024,
        notes: 'newer',
      );
      expect(svc.shouldAutoShowSheet(m53, now: t0.add(const Duration(minutes: 1))), isTrue);

      // Forced updates ignore snooze
      final forced52 = UpdateManifest(
        versionName: '1.3.52',
        versionCode: 14352,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/265',
        sha256: 'a' * 64,
        size: 1024,
        notes: 'forced',
        isForced: true,
      );
      expect(svc.shouldAutoShowSheet(forced52, now: t0.add(const Duration(minutes: 1))), isTrue);
    });

    testWidgets('auto-pops update sheet without announcements & triggers silent Wi-Fi background download', (t) async {
      final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')])
        ..wifiConnected = true;
      native.install(t);
      FakeNative.virtualAvailable = true;

      final client = MockClient((_) async => http.Response(
            jsonEncode({
              'ok': true,
              'data': {
                'maintenance': {'enabled': false, 'message': ''},
                'announcements': [],
                'update': {
                  'has_update': true,
                  'version_code': 14352,
                  'version_name': '1.3.52',
                  'changelog': '新增后台静默下载与 CF 加速',
                  'file_size': 22100000,
                  'sha256': 'c' * 64,
                  'download_url': 'https://app.liunianai.cn/api/v1/app/download/265',
                },
                'force_update': false,
              },
            }),
            200,
            headers: {'content-type': 'application/json; charset=utf-8'},
          ));

      final prefs = await _freshPrefs();
      final upd = UpdateService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14351, name: '1.3.51'),
        preferNativeDownload: true,
      );
      final store = CloneStore(prefs);
      await store.refresh();

      await t.pumpWidget(
        MultiProvider(
          providers: [
            ChangeNotifierProvider.value(value: store),
            ChangeNotifierProvider(create: (_) => SettingsStore(prefs)),
            ChangeNotifierProvider(create: (_) => LocationStore(prefs)),
            ChangeNotifierProvider(create: (_) => PrivateSpaceStore(prefs)..attach()),
            ChangeNotifierProvider.value(value: upd),
          ],
          child: MaterialApp(home: Scaffold(body: HomeScreen(onOpenSettings: () {}))),
        ),
      );
      await t.pump();

      final ctx = t.element(find.byType(HomeScreen));
      final checkRes = await upd.check(force: false, coldStart: true);
      expect(checkRes.kind, UpdateCheckResultKind.available);
      expect(upd.bannerAnnouncements, isEmpty);

      // Trigger handleBootstrapUi even with announcements == []
      handleBootstrapUi(ctx, upd, checkRes, manual: false);
      for (var i = 0; i < 20; i++) {
        await t.pump(const Duration(milliseconds: 30));
      }

      // Sheet popped automatically without any announcement entry
      expect(find.text('发现新版本 1.3.52'), findsOneWidget);
      expect(find.text('新增后台静默下载与 CF 加速'), findsOneWidget);

      // Even before any tap, Wi-Fi silent background download started automatically when Wi-Fi is connected
      final dlCalls = native.calls.where((c) => c.method == 'startUpdateDownload').toList();
      expect(dlCalls, hasLength(1));
      expect((dlCalls.first.arguments as Map)['silent'], isTrue);
      expect((dlCalls.first.arguments as Map)['cfAuto'], isTrue);
      expect((dlCalls.first.arguments as Map)['cfThreads'], 4);
      expect(upd.downloadState.phase, UpdateDownloadPhase.downloading);

      // Leaving the sheet ("收起到后台") keeps background download running & displays Home banner
      await t.tap(find.text('收起到后台'));
      for (var i = 0; i < 15; i++) {
        await t.pump(const Duration(milliseconds: 30));
      }
      expect(find.text('发现新版本 1.3.52'), findsNothing);
      expect(find.textContaining('正在后台下载 1.3.52 · 25%'), findsOneWidget);
      expect(find.textContaining('4.0 MB/s'), findsOneWidget);
      expect(find.textContaining('后台加速下载中'), findsOneWidget);
    });

    testWidgets('closing sheet during Dart fallback download finishes ready in background', (t) async {
      final tmp = await t.runAsync(() => Directory.systemTemp.createTemp('upd_bg_test'));
      final tmpDir = tmp!;
      const pathProviderChannel = MethodChannel('plugins.flutter.io/path_provider');
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(
        pathProviderChannel,
        (call) async => call.method == 'getTemporaryDirectory' ? tmpDir.path : null,
      );
      addTearDown(() async {
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(
          pathProviderChannel,
          null,
        );
        if (tmpDir.existsSync()) tmpDir.deleteSync(recursive: true);
      });

      final apkBytes = utf8.encode('PK\x03\x04bg-apk-payload');
      final realSha = sha256.convert(apkBytes).toString();
      final client = MockClient((_) async => http.Response.bytes(
            apkBytes,
            200,
            headers: {'content-type': 'application/vnd.android.package-archive'},
          ));
      final prefs = await _freshPrefs();
      final upd = UpdateService(prefs, httpClient: client, preferNativeDownload: false);
      final store = CloneStore(prefs);

      await t.pumpWidget(
        MultiProvider(
          providers: [
            ChangeNotifierProvider.value(value: store),
            ChangeNotifierProvider(create: (_) => SettingsStore(prefs)),
            ChangeNotifierProvider(create: (_) => LocationStore(prefs)),
            ChangeNotifierProvider(create: (_) => PrivateSpaceStore(prefs)..attach()),
            ChangeNotifierProvider.value(value: upd),
          ],
          child: MaterialApp(home: Scaffold(body: HomeScreen(onOpenSettings: () {}))),
        ),
      );
      await t.pump();

      final manifest = UpdateManifest(
        versionName: '1.3.52',
        versionCode: 14352,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/265',
        sha256: realSha,
        size: apkBytes.length,
        notes: '后台任务测试',
      );
      showUpdateSheet(t.element(find.byType(HomeScreen)), upd, manifest);
      for (var i = 0; i < 15; i++) {
        await t.pump(const Duration(milliseconds: 30));
      }

      // Start update and close sheet while Dart fallback download continues in background
      await t.tap(find.text('立即更新'));
      await t.pump();
      final sheetTitle = find.text('发现新版本 1.3.52');
      if (sheetTitle.evaluate().isNotEmpty) {
        Navigator.of(t.element(sheetTitle)).pop();
      }
      for (var i = 0; i < 40 && upd.downloadState.phase != UpdateDownloadPhase.ready; i++) {
        await t.pump(const Duration(milliseconds: 20));
        await t.runAsync(() => Future<void>.delayed(const Duration(milliseconds: 20)));
      }
      for (var i = 0; i < 15; i++) {
        await t.pump(const Duration(milliseconds: 30));
      }

      expect(upd.downloadState.phase, UpdateDownloadPhase.ready);
      expect(find.textContaining('已下载完成'), findsOneWidget);
      expect(find.text('安装'), findsOneWidget);
    });

    testWidgets('CF acceleration settings dialog probes edges & Settings stays 4 cards', (t) async {
      final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
      native.install(t);
      FakeNative.virtualAvailable = true;
      await t.binding.setSurfaceSize(const Size(411, 2000));
      addTearDown(() => t.binding.setSurfaceSize(null));

      final prefs = await _freshPrefs();
      final upd = UpdateService(prefs);
      final store = CloneStore(prefs);
      await store.refresh();

      await t.pumpWidget(
        MultiProvider(
          providers: [
            ChangeNotifierProvider.value(value: store),
            ChangeNotifierProvider(create: (_) => SettingsStore(prefs)),
            ChangeNotifierProvider(create: (_) => LocationStore(prefs)),
            ChangeNotifierProvider(create: (_) => PrivateSpaceStore(prefs)..attach()),
            ChangeNotifierProvider.value(value: upd),
          ],
          child: const MaterialApp(home: SettingsScreen()),
        ),
      );
      await t.pump();

      // Settings card count invariant
      expect(find.byType(SectionCard), findsNWidgets(4));
      expect(find.text('自动更新'), findsOneWidget);

      final manifest = UpdateManifest(
        versionName: '1.3.52',
        versionCode: 14352,
        apkUrl: 'https://app.liunianai.cn/api/v1/app/download/265',
        sha256: 'd' * 64,
        size: 10240,
        notes: 'cf test',
      );
      showCfAccelDialog(t.element(find.byType(SettingsScreen)), upd, manifest);
      for (var i = 0; i < 15; i++) {
        await t.pump(const Duration(milliseconds: 25));
      }
      expect(find.text('Cloudflare 下载加速设置'), findsOneWidget);
      await t.tap(find.text('6 线程'));
      await t.pump();
      expect(upd.cfThreadCount, 6);

      await t.tap(find.text('立即测速优选'));
      for (var i = 0; i < 10; i++) {
        await t.pump(const Duration(milliseconds: 25));
      }
      expect(find.text('104.16.132.229'), findsOneWidget);
      await t.tap(find.text('采用').first);
      await t.pump();
      expect(upd.cfCustomHost, '104.16.132.229');
    });
  });

  test('security guard: no agent token embedded in source or test files', () {
    final forbidden = '${'lnau'}_';
    for (final dirName in ['lib', 'android/app/src', 'test']) {
      final dir = Directory(dirName);
      if (!dir.existsSync()) continue;
      for (final ent in dir.listSync(recursive: true)) {
        if (ent is! File) continue;
        final path = ent.path.replaceAll('\\', '/');
        if (path.endsWith('.dart') || path.endsWith('.kt') || path.endsWith('.java') || path.endsWith('.xml')) {
          final content = ent.readAsStringSync();
          expect(content.contains(forbidden), isFalse, reason: 'Found agent token marker in $path');
        }
      }
    }
  });
}
