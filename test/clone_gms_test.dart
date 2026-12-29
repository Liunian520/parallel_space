import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/services/native_bridge.dart';
import 'package:parallel_space/widgets/clone_gms_section.dart';

const _channel = MethodChannel('parallel_space/native');
const _packageName = 'com.example.cloned';
const _userId = 7;
const _statusMethod = 'virtualGmsStatus';
const _installMethod = 'installVirtualGms';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  testWidgets('installs for the selected clone only after confirmation', (
    tester,
  ) async {
    final calls = await _pumpSection(
      tester,
      status: {'r': 'available'},
      installResult: {'r': 'installed'},
    );
    final installButton = find.widgetWithText(TextButton, '安装');
    final dialog = find.byType(AlertDialog);
    final confirmButton = find.widgetWithText(FilledButton, '安装');

    _expectCalls(calls, [_statusMethod]);
    expect(find.textContaining('可从本机安装'), findsOneWidget);

    await tester.tap(installButton);
    await tester.pumpAndSettle();
    expect(dialog, findsOneWidget);
    _expectCalls(calls, [_statusMethod]);

    await tester.tap(find.widgetWithText(TextButton, '取消'));
    await tester.pumpAndSettle();
    expect(dialog, findsNothing);
    _expectCalls(calls, [_statusMethod]);

    await tester.tap(installButton);
    await tester.pumpAndSettle();
    await tester.tap(confirmButton);
    await tester.pumpAndSettle();

    _expectCalls(calls, [_statusMethod, _installMethod]);
    expect(dialog, findsNothing);
    expect(find.textContaining('组件已安装'), findsOneWidget);
    expect(installButton, findsNothing);
    expect(find.text('重试'), findsNothing);
  });

  testWidgets('missing host components show details and no install action', (
    tester,
  ) async {
    final calls = await _pumpSection(
      tester,
      status: {'r': 'missing_host', 'detail': 'com.google.android.gms'},
    );

    _expectCalls(calls, [_statusMethod]);
    expect(
      find.text('本机缺少或停用了所需 Google 组件：com.google.android.gms'),
      findsOneWidget,
    );
    expect(find.textContaining('组件已安装'), findsNothing);
    expect(find.text('安装'), findsNothing);
    expect(find.text('重试'), findsNothing);
  });

  testWidgets('failed installation shows the error and offers a retry', (
    tester,
  ) async {
    final calls = await _pumpSection(
      tester,
      status: {'r': 'available'},
      installResult: {'r': 'install_failed', 'detail': 'engine rejected'},
    );

    await tester.tap(find.widgetWithText(TextButton, '安装'));
    await tester.pumpAndSettle();
    await tester.tap(find.widgetWithText(FilledButton, '安装'));
    await tester.pumpAndSettle();

    _expectCalls(calls, [_statusMethod, _installMethod]);
    expect(find.textContaining('未完成安装：engine rejected'), findsOneWidget);
    expect(find.textContaining('组件已安装'), findsNothing);
    expect(find.widgetWithText(TextButton, '重试'), findsOneWidget);
  });
}

Future<List<MethodCall>> _pumpSection(
  WidgetTester tester, {
  required Map<String, Object> status,
  Map<String, Object>? installResult,
}) async {
  final calls = <MethodCall>[];
  final messenger =
      TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  NativeBridge.debugIsAndroid = true;
  messenger.setMockMethodCallHandler(_channel, (call) async {
    calls.add(call);
    return switch (call.method) {
      _statusMethod => status,
      _installMethod => installResult,
      _ => throw MissingPluginException(call.method),
    };
  });
  addTearDown(() {
    messenger.setMockMethodCallHandler(_channel, null);
    NativeBridge.debugIsAndroid = null;
  });

  await tester.pumpWidget(
    MaterialApp(
      home: Scaffold(
        body: CloneGmsSection(
          clone: CloneApp(
            uid: CloneApp.uidFor(_packageName, _userId),
            packageName: _packageName,
            appName: 'Example',
            userId: _userId,
          ),
        ),
      ),
    ),
  );
  await tester.pumpAndSettle();
  return calls;
}

void _expectCalls(List<MethodCall> calls, List<String> methods) {
  expect(calls.map((call) => call.method), orderedEquals(methods));
  for (final call in calls) {
    expect(
      call.arguments,
      {'pkg': _packageName, 'userId': _userId},
      reason: call.method,
    );
  }
}
