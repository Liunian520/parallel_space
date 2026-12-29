import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:parallel_space/screens/settings_screen.dart';
import 'package:parallel_space/services/feedback_service.dart';
import 'package:parallel_space/services/native_bridge.dart';
import 'package:parallel_space/services/telemetry_service.dart';
import 'package:parallel_space/services/update_manifest.dart';
import 'package:parallel_space/services/update_service.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/state/location_store.dart';
import 'package:parallel_space/state/private_space_store.dart';
import 'package:parallel_space/state/settings_store.dart';
import 'package:parallel_space/widgets/feedback_sheet.dart';
import 'package:parallel_space/widgets/section_tile.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'fake_native.dart';

Future<SharedPreferences> _freshPrefs([Map<String, Object> initial = const {}]) async {
  SharedPreferences.setMockInitialValues(initial);
  return SharedPreferences.getInstance();
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('Cloud announcements & bootstrap parsing', () {
    test('parses server placement=dialog, capsule_top, auto_dismiss_ms, icon, show_progress', () {
      final dialog = AppAnnouncement.tryParse({
        'id': 'dlg_1',
        'title': '维护通知',
        'body': '弹窗内容测试',
        'placement': 'dialog',
        'priority': 20,
        'enabled': true,
      });
      expect(dialog, isNotNull);
      expect(dialog!.isDialog, isTrue);
      expect(dialog.placement, 'dialog');
      expect(dialog.content, '弹窗内容测试');

      final capsule = AppAnnouncement.tryParse({
        'id': 'cap_1',
        'title': '版本公告',
        'body': '支持进度条与自动收起',
        'placement': 'capsule_top',
        'auto_dismiss_ms': 8000,
        'icon': 'sparkles',
        'show_progress': true,
        'action_url': 'https://app.liunianai.cn/apps/parallel-space',
      });
      expect(capsule, isNotNull);
      expect(capsule!.isDialog, isFalse);
      expect(capsule.placement, 'capsule_top');
      expect(capsule.autoDismissMs, 8000);
      expect(capsule.icon, 'sparkles');
      expect(capsule.showProgress, isTrue);

      final outOfRange = AppAnnouncement.tryParse({
        'id': 'cap_bad_ms',
        'title': 'Test',
        'body': 'Body',
        'auto_dismiss_ms': 500,
      });
      expect(outOfRange!.autoDismissMs, isNull);
    });

    test('BootstrapPayload parses features, link gate/analytics, and custom feedback fields', () {
      final p = BootstrapPayload.tryParse({
        'ok': true,
        'data': {
          'maintenance': {'enabled': false, 'message': ''},
          'config': {
            'features': {
              'auto_check_update': false,
              'diagnostic_upload': false,
            },
            'custom': {
              'feedback_url': 'https://app.liunianai.cn/support',
              'feedback_label': '官方支持群',
              'gate_feedback_required': true,
            },
          },
          'link': {
            'gate': {
              'enabled': true,
              'embed_page': 'https://app.liunianai.cn/gate/login-float-app.html',
              'embed_rev': '10',
              'default_scope': 'auth:login',
            },
            'analytics': {
              'enabled': true,
              'mode': 'proxy',
              'proxy_endpoint': 'https://app.liunianai.cn/api/v1/app/analytics/events',
            },
          },
          'announcements': [
            {
              'id': 'dlg_live',
              'title': '弹窗',
              'body': '来自服务端 placement=dialog',
              'placement': 'dialog',
              'priority': 10,
              'enabled': true,
            },
          ],
          'update': {'has_update': false},
          'force_update': false,
        },
      });

      expect(p, isNotNull);
      expect(p!.features.autoCheckUpdate, isFalse);
      expect(p.features.diagnosticUpload, isFalse);
      expect(p.linkGate.enabled, isTrue);
      expect(p.linkGate.embedRev, '10');
      expect(p.linkAnalytics.enabled, isTrue);
      expect(p.linkAnalytics.proxyEndpoint, 'https://app.liunianai.cn/api/v1/app/analytics/events');
      expect(p.feedbackUrl, 'https://app.liunianai.cn/support');
      expect(p.feedbackLabel, '官方支持群');
      expect(p.gateFeedbackRequired, isTrue);
      expect(p.announcements.single.isDialog, isTrue);

      final badUrlPayload = BootstrapPayload.tryParse({
        'ok': true,
        'data': {
          'config': {
            'custom': {'feedback_url': 'javascript:alert(1)'},
          },
          'update': {'has_update': false},
        },
      });
      expect(badUrlPayload!.feedbackUrl, isNull);
    });
  });

  group('TelemetryService (proxy mode & privacy)', () {
    test('persists anonymous deviceId, tracks heartbeat & events, and honors offline queue + opt-out', () async {
      final prefs = await _freshPrefs();
      final native = FakeNative();
      native.install(null);
      addTearDown(() => NativeBridge.debugIsAndroid = null);

      var failAnalytics = true;
      final recordedRequests = <http.Request>[];
      final client = MockClient((req) async {
        recordedRequests.add(req);
        if (req.url.path.endsWith('/telemetry/heartbeat')) {
          return http.Response('{"ok":true,"data":{"device_id":"ok"}}', 200);
        }
        if (req.url.path.endsWith('/analytics/events')) {
          if (failAnalytics) {
            return http.Response('{"ok":false}', 503);
          }
          return http.Response('{"ok":true}', 200);
        }
        return http.Response('{"ok":false}', 404);
      });

      final tel1 = TelemetryService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );
      final devId = tel1.deviceId;
      expect(devId.length, 32);

      final tel2 = TelemetryService(prefs);
      expect(tel2.deviceId, devId);

      // Non-whitelisted event ignored
      await tel1.track('not_in_whitelist');
      expect(tel1.queuedCount, 0);

      // Launch tracks heartbeat + app_open + session_start; 503 queues locally
      await tel1.onAppLaunch();
      expect(tel1.queuedCount, 2);
      expect(recordedRequests.any((r) => r.url.path.endsWith('/telemetry/heartbeat')), isTrue);

      // Recover network and flush
      failAnalytics = false;
      await tel1.flush();
      expect(tel1.queuedCount, 0);

      final analyticsReq = recordedRequests.lastWhere((r) => r.url.path.endsWith('/analytics/events'));
      expect(analyticsReq.headers['X-App-Package'], 'com.parallelspace.parallel_space');
      expect(analyticsReq.headers['X-App-Device-Model'], 'TestDevice');
      expect(analyticsReq.headers['X-App-Sdk'], '35');
      expect(analyticsReq.headers.keys.map((k) => k.toLowerCase()), isNot(contains('authorization')));

      final payload = jsonDecode(analyticsReq.body) as Map<String, dynamic>;
      final events = payload['events'] as List;
      expect(events.map((e) => (e as Map)['name']).toList(), ['app_open', 'session_start']);

      // Turning off analytics drops queue and suppresses all network requests
      failAnalytics = true;
      await tel1.trackFeature('announcement_center');
      expect(tel1.queuedCount, 1);

      final countBeforeOff = recordedRequests.length;
      tel1.setEnabled(false);
      expect(tel1.queuedCount, 0);
      await tel1.track('feature_use', props: {'feature': 'feedback_sheet'});
      await tel1.onAppResume();
      expect(recordedRequests.length, countBeforeOff);
    });

    test('syncEnabledSilent suppresses notifyListeners & flush keeps concurrent queued events', () async {
      final prefs = await _freshPrefs();
      final native = FakeNative();
      native.install(null);

      final postStarted = Completer<void>();
      final gate = Completer<void>();
      var postCount = 0;
      final client = MockClient((req) async {
        if (req.url.path.endsWith('/analytics/events')) {
          postCount++;
          if (postCount == 1) {
            postStarted.complete();
            await gate.future;
            return http.Response('{"ok":true}', 200);
          }
          return http.Response('{"ok":false}', 503);
        }
        return http.Response('{"ok":true}', 200);
      });

      final tel = TelemetryService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );
      var notifications = 0;
      tel.addListener(() => notifications++);

      tel.syncEnabledSilent(false);
      expect(tel.enabled, isFalse);
      expect(notifications, 0);
      tel.syncEnabledSilent(true);
      expect(tel.enabled, isTrue);
      expect(notifications, 0);

      final firstFuture = tel.trackFeature('first_feature');
      await postStarted.future;
      // Enqueue while first POST is in flight; second POST returns 503 so second event must stay queued.
      await tel.trackFeature('second_feature');
      gate.complete();
      await firstFuture;

      expect(postCount, 2);
      expect(tel.queuedCount, 1);
    });
  });

  group('FeedbackService (desensitization & mandatory Link Gate)', () {
    test('sanitizes tokens, passwords, phone numbers and emails', () {
      final sampleToken = '${'lnau'}_12345678_abcdefg';
      final raw = 'Auth Bearer secret.jwt.token key=$sampleToken password=myPass123 email=user@example.com tel=13800138000';
      final cleaned = FeedbackService.sanitizeDiagnosticText(raw);
      expect(cleaned, isNot(contains(sampleToken)));
      expect(cleaned, isNot(contains('secret.jwt.token')));
      expect(cleaned, isNot(contains('myPass123')));
      expect(cleaned, isNot(contains('user@example.com')));
      expect(cleaned, isNot(contains('13800138000')));
      expect(cleaned, contains('[REDACTED]'));
      expect(cleaned, contains('[EMAIL_REDACTED]'));
      expect(cleaned, contains('[PHONE_REDACTED]'));
    });

    test('triggers Link Gate on every submission unless disabled by bootstrap or session', () async {
      final now = DateTime.parse('2026-11-26T22:00:00Z');
      final prefs = await _freshPrefs();
      final native = FakeNative();
      native.install(null);

      var gateSessionEnabled = true;
      final calls = <String>[];
      final client = MockClient((req) async {
        calls.add('${req.method} ${req.url.path}');
        if (req.url.path.endsWith('/gate/session')) {
          if (!gateSessionEnabled) {
            return http.Response(jsonEncode({'ok': true, 'data': {'enabled': false}}), 200);
          }
          return http.Response(
            jsonEncode({
              'ok': true,
              'data': {
                'enabled': true,
                'session_token': 'sess_123',
                'embed_url': 'https://link.liunianai.cn/gate/embed/float',
                'expires_at': 1795878991,
              },
            }),
            200,
          );
        }
        if (req.url.path.endsWith('/gate/verify')) {
          return http.Response(jsonEncode({'ok': true, 'data': {'verified': true}}), 200);
        }
        if (req.url.path.endsWith('/diagnostic')) {
          return http.Response(
            jsonEncode({'ok': true, 'report_id': 'rep-uuid-${calls.length}'}),
            200,
          );
        }
        return http.Response('{"ok":false}', 404);
      });

      final updWithGate = UpdateService(
        prefs,
        httpClient: MockClient((_) async => http.Response(
              jsonEncode({
                'ok': true,
                'data': {
                  'link': {
                    'gate': {'enabled': true, 'default_scope': 'auth:login'},
                    'analytics': {'enabled': true, 'mode': 'proxy'},
                  },
                  'update': {'has_update': false},
                },
              }),
              200,
            )),
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );
      await updWithGate.check(force: true);
      expect(updWithGate.hasBootstrapData, isTrue);
      expect(updWithGate.linkGate.enabled, isTrue);

      final fb = FeedbackService(
        prefs,
        httpClient: client,
        nowProvider: () => now,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );

      // 1st submission must verify Link Gate immediately (no free-submit bypass)
      final r1 = await fb.submitFeedback(
        category: 'bug',
        note: 'First report',
        includeDiagnostics: true,
        updateService: updWithGate,
      );
      expect(r1.verifiedByGate, isTrue);
      expect(r1.reportId, startsWith('rep-uuid-'));
      expect(calls, [
        'GET /api/v1/app/gate/session',
        'POST /api/v1/app/gate/verify',
        'POST /api/v1/app/diagnostic',
      ]);

      // Pre-bootstrap UpdateService (hasBootstrapData == false) must still enforce Link Gate
      calls.clear();
      final updFresh = UpdateService(prefs, httpClient: client);
      expect(updFresh.hasBootstrapData, isFalse);
      final rFresh = await fb.submitFeedback(
        category: 'compat',
        note: 'Pre-bootstrap report',
        includeDiagnostics: false,
        updateService: updFresh,
      );
      expect(rFresh.verifiedByGate, isTrue);
      expect(calls, [
        'GET /api/v1/app/gate/session',
        'POST /api/v1/app/gate/verify',
        'POST /api/v1/app/diagnostic',
      ]);

      // Two-step flow: requestGateChallenge + submitFeedback(preVerifiedGateToken)
      calls.clear();
      native.calls.clear();
      final challenge = await fb.requestGateChallenge();
      expect(challenge.enabled, isTrue);
      expect(challenge.gateToken, 'gt_test_verified_token');
      expect(challenge.expiresAt, DateTime.fromMillisecondsSinceEpoch(1795878991 * 1000));
      expect(native.methods.where((m) => m == 'runLinkGate'), hasLength(1));
      expect(calls, ['GET /api/v1/app/gate/session']);

      final rPre = await fb.submitFeedback(
        category: 'feature',
        note: 'Pre-verified report',
        includeDiagnostics: false,
        updateService: updWithGate,
        preVerifiedGateToken: challenge.gateToken,
      );
      expect(rPre.verifiedByGate, isTrue);
      expect(native.methods.where((m) => m == 'runLinkGate'), hasLength(1));
      expect(calls, [
        'GET /api/v1/app/gate/session',
        'POST /api/v1/app/gate/verify',
        'POST /api/v1/app/diagnostic',
      ]);

      // Server kill-switch via bootstrap disables Link Gate cleanly
      calls.clear();
      final updGateOff = UpdateService(
        prefs,
        httpClient: MockClient((_) async => http.Response(
              jsonEncode({
                'ok': true,
                'data': {
                  'config': {
                    'custom': {'gate_feedback_required': false},
                  },
                  'link': {
                    'gate': {'enabled': false},
                  },
                  'update': {'has_update': false},
                },
              }),
              200,
            )),
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );
      await updGateOff.check(force: true);
      expect(updGateOff.hasBootstrapData, isTrue);
      expect(updGateOff.linkGate.enabled, isFalse);

      final rOff = await fb.submitFeedback(
        category: 'other',
        note: 'Bootstrap disabled gate',
        includeDiagnostics: false,
        updateService: updGateOff,
      );
      expect(rOff.verifiedByGate, isFalse);
      expect(calls, ['POST /api/v1/app/diagnostic']);

      // Server kill-switch via /gate/session enabled=false skips native challenge & verify
      calls.clear();
      native.calls.clear();
      gateSessionEnabled = false;
      final sessionOff = await fb.requestGateChallenge();
      expect(sessionOff.enabled, isFalse);
      expect(sessionOff.gateToken, isNull);
      final rSessOff = await fb.submitFeedback(
        category: 'other',
        note: 'Session disabled gate',
        includeDiagnostics: false,
        updateService: updWithGate,
      );
      expect(rSessOff.verifiedByGate, isFalse);
      expect(native.methods.where((m) => m == 'runLinkGate'), isEmpty);
      expect(calls, [
        'GET /api/v1/app/gate/session',
        'GET /api/v1/app/gate/session',
        'POST /api/v1/app/diagnostic',
      ]);

      // User cancelling Link Gate aborts submission cleanly without posting diagnostic
      calls.clear();
      gateSessionEnabled = true;
      native.linkGateCancelled = true;
      await expectLater(
        () => fb.submitFeedback(
          category: 'other',
          note: 'Cancelled report',
          includeDiagnostics: false,
          updateService: updWithGate,
        ),
        throwsA(isA<FeedbackCancelledException>()),
      );
      expect(calls, ['GET /api/v1/app/gate/session']);
    });

    test('maps TimeoutException, SocketException, and malformed JSON to user-friendly StateError', () async {
      final prefs = await _freshPrefs();
      final native = FakeNative();
      native.install(null);
      final upd = UpdateService(prefs, httpClient: MockClient((_) async => http.Response('{}', 200)));

      Future<void> expectStateMsg(Future<Object> Function() call, String expectedSubstr) async {
        await expectLater(
          call,
          throwsA(isA<StateError>().having((e) => e.message, 'message', contains(expectedSubstr))),
        );
      }

      final fbTimeout = FeedbackService(
        prefs,
        httpClient: MockClient((_) async => throw TimeoutException('timed out')),
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );
      await expectStateMsg(
        () => fbTimeout.submitFeedback(category: 'bug', note: 'timeout case', includeDiagnostics: false, updateService: upd),
        '超时',
      );

      final fbSocket = FeedbackService(
        prefs,
        httpClient: MockClient((_) async => throw const SocketException('offline')),
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );
      await expectStateMsg(
        () => fbSocket.submitFeedback(category: 'bug', note: 'socket case', includeDiagnostics: false, updateService: upd),
        '网络连接失败',
      );

      final fbBadJson = FeedbackService(
        prefs,
        httpClient: MockClient((_) async => http.Response('not-json', 200)),
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );
      await expectStateMsg(
        () => fbBadJson.submitFeedback(category: 'bug', note: 'bad json case', includeDiagnostics: false, updateService: upd),
        '格式异常',
      );
    });
  });

  group('Settings UI integration (Announcements, Telemetry toggle, Feedback)', () {
    testWidgets('Settings keeps 4 SectionCards and opens Announcements & Feedback sheets cleanly', (t) async {
      final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
      native.install(t);
      FakeNative.virtualAvailable = true;
      await t.binding.setSurfaceSize(const Size(411, 2000));
      addTearDown(() => t.binding.setSurfaceSize(null));

      final prefs = await _freshPrefs();
      final client = MockClient((req) async {
        if (req.url.path.endsWith('/api/v1/app/announcements')) {
          return http.Response(
            jsonEncode({
              'ok': true,
              'data': {
                'announcements': [
                  {
                    'id': 'a_ui_1',
                    'title': '云端新公告标题',
                    'body': '公告中心与反馈上线啦',
                    'placement': 'dialog',
                    'priority': 10,
                    'enabled': true,
                  },
                ],
              },
            }),
            200,
            headers: {'content-type': 'application/json; charset=utf-8'},
          );
        }
        return http.Response('{"ok":true,"data":{"device_id":"x"}}', 200);
      });

      final store = CloneStore(prefs);
      await store.refresh();
      final tel = TelemetryService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );
      final settings = SettingsStore(prefs);
      final upd = UpdateService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14356, name: '1.3.56'),
      );

      await t.pumpWidget(
        MultiProvider(
          providers: [
            ChangeNotifierProvider.value(value: store),
            ChangeNotifierProvider.value(value: settings),
            ChangeNotifierProvider(create: (_) => LocationStore(prefs)),
            ChangeNotifierProvider(create: (_) => PrivateSpaceStore(prefs)..attach()),
            ChangeNotifierProvider.value(value: upd),
            ChangeNotifierProvider.value(value: tel),
          ],
          child: const MaterialApp(home: SettingsScreen()),
        ),
      );
      await t.pump();

      // Invariant: strictly 4 cards
      expect(find.byType(SectionCard), findsNWidgets(4));
      expect(find.text('公告通知'), findsOneWidget);
      expect(find.text('问题反馈与诊断日志'), findsOneWidget);
      expect(find.text('匿名统计与体验改进'), findsOneWidget);

      // Toggle telemetry switch inside SettingsScreen
      final telSwitch = find.descendant(
        of: find.ancestor(of: find.text('匿名统计与体验改进'), matching: find.byType(ListTile)),
        matching: find.byType(Switch),
      );
      expect(t.widget<Switch>(telSwitch).value, isTrue);
      await t.scrollUntilVisible(telSwitch, 200, scrollable: find.byType(Scrollable).first);
      await t.pumpAndSettle();
      await t.tap(telSwitch);
      await t.pump();
      expect(t.widget<Switch>(telSwitch).value, isFalse);
      expect(settings.analyticsEnabled, isFalse);
      expect(tel.enabled, isFalse);

      // Open announcements center sheet
      await t.ensureVisible(find.text('公告通知'));
      await t.tap(find.text('公告通知'));
      await t.pumpAndSettle();
      expect(find.byTooltip('刷新公告'), findsOneWidget);
      expect(find.text('云端新公告标题'), findsOneWidget);
      expect(find.text('公告中心与反馈上线啦'), findsOneWidget);
      Navigator.of(t.element(find.text('云端新公告标题'))).pop();
      await t.pumpAndSettle();

      // Open feedback sheet
      await t.ensureVisible(find.text('问题反馈与诊断日志'));
      await t.tap(find.text('问题反馈与诊断日志'));
      await t.pumpAndSettle();
      expect(find.text('附带脱敏诊断日志（推荐）'), findsOneWidget);
      expect(find.text('Link 盾安全验证'), findsOneWidget);
      expect(find.text('去验证'), findsOneWidget);
      expect(find.text('提交反馈'), findsOneWidget);
    });

    testWidgets('Feedback sheet supports Link Gate pre-verify, direct submit, token reset on failure, and 320dp @ 1.3x layout',
        (t) async {
      final native = FakeNative();
      native.install(t);
      await t.binding.setSurfaceSize(const Size(411, 840));
      addTearDown(() => t.binding.setSurfaceSize(null));

      final prefs = await _freshPrefs();
      var failDiagnosticOnce = false;
      var reportCounter = 0;
      final calls = <String>[];
      final client = MockClient((req) async {
        calls.add('${req.method} ${req.url.path}');
        if (req.url.path.endsWith('/api/v1/app/bootstrap')) {
          return http.Response(
            jsonEncode({
              'ok': true,
              'data': {
                'link': {
                  'gate': {'enabled': true, 'default_scope': 'auth:login'},
                },
                'update': {'has_update': false},
              },
            }),
            200,
          );
        }
        if (req.url.path.endsWith('/gate/session')) {
          return http.Response(
            jsonEncode({
              'ok': true,
              'data': {
                'enabled': true,
                'session_token': 'sess_ui_1',
                'embed_url': 'https://link.liunianai.cn/gate/embed/float',
                'expires_at': DateTime.now().add(const Duration(minutes: 5)).millisecondsSinceEpoch ~/ 1000,
              },
            }),
            200,
          );
        }
        if (req.url.path.endsWith('/gate/verify')) {
          return http.Response(jsonEncode({'ok': true, 'data': {'verified': true}}), 200);
        }
        if (req.url.path.endsWith('/diagnostic')) {
          if (failDiagnosticOnce) {
            failDiagnosticOnce = false;
            return http.Response(
              '{"ok":false,"message":"临时服务错误"}',
              500,
              headers: {'content-type': 'application/json; charset=utf-8'},
            );
          }
          reportCounter++;
          return http.Response(
            jsonEncode({'ok': true, 'report_id': 'rep-ui-$reportCounter'}),
            200,
            headers: {'content-type': 'application/json; charset=utf-8'},
          );
        }
        return http.Response('{"ok":true,"data":{"device_id":"x"}}', 200);
      });

      final upd = UpdateService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14359, name: '1.3.59'),
      );
      await upd.check(force: true);
      final tel = TelemetryService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14359, name: '1.3.59'),
      );
      final fb = FeedbackService(
        prefs,
        httpClient: client,
        versionProvider: () async => (packageName: 'com.parallelspace.parallel_space', code: 14359, name: '1.3.59'),
      );

      Future<void> mountHost({TextScaler scaler = TextScaler.noScaling}) async {
        await t.pumpWidget(
          MultiProvider(
            providers: [
              ChangeNotifierProvider.value(value: upd),
              ChangeNotifierProvider.value(value: tel),
            ],
            child: MaterialApp(
              builder: (context, child) => MediaQuery(
                data: MediaQuery.of(context).copyWith(textScaler: scaler),
                child: child!,
              ),
              home: Scaffold(
                body: Builder(
                  builder: (ctx) => Center(
                    child: FilledButton(
                      onPressed: () => showFeedbackSheet(ctx, feedbackService: fb),
                      child: const Text('打开反馈'),
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
      }

      // 1. Pre-verify via 去验证 -> submit without duplicate runLinkGate
      calls.clear();
      native.calls.clear();
      await mountHost();
      await t.tap(find.text('打开反馈'));
      await t.pumpAndSettle();

      expect(find.text('Link 盾安全验证'), findsOneWidget);
      expect(find.text('去验证'), findsOneWidget);

      await t.tap(find.text('去验证'));
      await t.pumpAndSettle();
      expect(find.text('Link 盾验证已通过'), findsOneWidget);
      expect(find.text('验证凭据有效，可直接提交反馈'), findsOneWidget);
      expect(native.methods.where((m) => m == 'runLinkGate'), hasLength(1));

      await t.enterText(find.byType(TextField), '分身打开微信闪退');
      await t.tap(find.text('提交反馈'));
      await t.pumpAndSettle();

      expect(native.methods.where((m) => m == 'runLinkGate'), hasLength(1));
      expect(calls, containsAllInOrder([
        'GET /api/v1/app/gate/session',
        'POST /api/v1/app/gate/verify',
        'POST /api/v1/app/diagnostic',
      ]));
      expect(find.text('反馈已收到'), findsOneWidget);
      expect(find.text('rep-ui-1'), findsOneWidget);
      expect(find.text('已完成 Link 盾安全验证'), findsOneWidget);

      await t.tap(find.text('完成'));
      await t.pumpAndSettle();

      // 2. Failure after pre-verify clears consumed token so retry resets to 去验证
      calls.clear();
      native.calls.clear();
      failDiagnosticOnce = true;
      await t.tap(find.text('打开反馈'));
      await t.pumpAndSettle();

      await t.tap(find.text('去验证'));
      await t.pumpAndSettle();
      expect(find.text('Link 盾验证已通过'), findsOneWidget);

      await t.tap(find.text('提交反馈'));
      await t.pumpAndSettle();
      expect(find.textContaining('500'), findsOneWidget);
      expect(find.text('Link 盾安全验证'), findsOneWidget);
      expect(find.text('去验证'), findsOneWidget);

      await t.tap(find.text('取消'));
      await t.pumpAndSettle();

      // 3. Direct submit on narrow 320dp screen with 1.3x text scaling
      calls.clear();
      native.calls.clear();
      await t.binding.setSurfaceSize(const Size(320, 640));
      await mountHost(scaler: const TextScaler.linear(1.3));
      await t.tap(find.text('打开反馈'));
      await t.pumpAndSettle();
      expect(t.takeException(), isNull);

      final submitBtn = find.text('提交反馈');
      await t.ensureVisible(submitBtn);
      await t.tap(submitBtn);
      await t.pumpAndSettle();
      expect(t.takeException(), isNull);

      expect(native.methods.where((m) => m == 'runLinkGate'), hasLength(1));
      expect(find.text('反馈已收到'), findsOneWidget);
      expect(find.text('rep-ui-2'), findsOneWidget);
      expect(find.text('已完成 Link 盾安全验证'), findsOneWidget);
    });
  });
}
