import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/main.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/screens/clone_detail_screen.dart';
import 'package:parallel_space/screens/clone_runtime_screen.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/widgets/privacy_sandbox_section.dart';
import 'package:parallel_space/widgets/snapshot_section.dart';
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

  testWidgets('SnapshotSection：创建、列表展示、回滚、重命名与删除快照闭环', (t) async {
    final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
    native.install(t);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs(_dualClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();
    final cloneA = store.clones.first;

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: MaterialApp(
          home: Scaffold(
            body: ListView(
              children: [SnapshotSection(clone: cloneA)],
            ),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 20);

    expect(find.text('时间机器快照'), findsOneWidget);
    expect(find.text('创建状态快照'), findsOneWidget);

    await t.tap(find.text('创建状态快照'));
    await _pumpFrames(t, 15);
    await t.enterText(find.byType(TextField), '主号干净态');
    await _pumpFrames(t, 5);
    await t.tap(find.widgetWithText(FilledButton, '保存'));
    await _pumpFrames(t, 25);

    expect(native.methods.where((m) => m == 'createCloneSnapshot'), hasLength(1));
    expect(find.text('主号干净态'), findsOneWidget);
    expect(find.textContaining('已存 1/10 份'), findsOneWidget);

    await t.tap(find.text('回滚'));
    await _pumpFrames(t, 15);
    expect(find.text('回滚到此快照？'), findsOneWidget);
    await t.tap(find.widgetWithText(FilledButton, '立即回滚'));
    await _pumpFrames(t, 25);

    expect(native.methods.where((m) => m == 'restoreCloneSnapshot'), hasLength(1));
    expect(native.methods.where((m) => m == 'getCloneLocation'), hasLength(1));

    await t.tap(find.byTooltip('快照操作'));
    await _pumpFrames(t, 15);
    await t.tap(find.text('重命名'));
    await _pumpFrames(t, 15);
    await t.enterText(find.byType(TextField), '双十一存档');
    await _pumpFrames(t, 5);
    await t.tap(find.widgetWithText(FilledButton, '保存'));
    await _pumpFrames(t, 25);

    expect(native.methods.where((m) => m == 'renameCloneSnapshot'), hasLength(1));
    expect(find.text('双十一存档'), findsOneWidget);

    await t.tap(find.byTooltip('快照操作'));
    await _pumpFrames(t, 15);
    await t.tap(find.text('删除'));
    await _pumpFrames(t, 15);
    expect(find.text('删除快照'), findsOneWidget);
    await t.tap(find.widgetWithText(FilledButton, '删除'));
    await _pumpFrames(t, 25);

    expect(native.methods.where((m) => m == 'deleteCloneSnapshot'), hasLength(1));
    expect(find.text('双十一存档'), findsNothing);
  });

  testWidgets('PrivacySandboxSection：剪贴板护盾开关、15秒放行与独立断网隔离', (t) async {
    final native = FakeNative(work: [FakeNative.app('com.tencent.mm', '微信')]);
    native.install(t);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs(_dualClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();
    final cloneA = store.clones.first;

    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: MaterialApp(
          home: Scaffold(
            body: ListView(
              children: [PrivacySandboxSection(clone: cloneA)],
            ),
          ),
        ),
      ),
    );
    await _pumpFrames(t, 20);

    expect(find.text('隐私围栏'), findsOneWidget);
    expect(find.text('剪贴板护盾'), findsOneWidget);
    expect(find.text('独立断网隔离'), findsOneWidget);
    expect(find.text('放行 15 秒'), findsNothing);

    await t.tap(find.byType(Switch).at(0));
    await _pumpFrames(t, 20);
    expect(native.clonePrivacy['com.tencent.mm#0']?['clipboardShield'], isTrue);
    expect(find.text('放行 15 秒'), findsOneWidget);

    await t.tap(find.text('放行 15 秒'));
    await _pumpFrames(t, 20);
    expect(native.methods.where((m) => m == 'grantClipboardWindow'), hasLength(1));
    expect(find.textContaining('临时放行期'), findsOneWidget);

    await t.tap(find.byType(Switch).at(1));
    await _pumpFrames(t, 20);
    expect(native.clonePrivacy['com.tencent.mm#0']?['networkBlocked'], isTrue);
    expect(native.clonePrivacy['com.tencent.mm#1'], isNull);
  });

  testWidgets('CloneRuntimeScreen：展示进程内存/磁盘汇总，支持单分身强杀与一键清理全部后台', (t) async {
    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 1},
    ]);
    native.install(t);
    FakeNative.virtualAvailable = true;
    native.cloneRuntimeSeed['com.tencent.mm#0'] = {
      'running': true,
      'memoryKb': 81920,
      'dataBytes': 2097152,
      'pids': [4321],
    };
    native.cloneRuntimeSeed['com.tencent.mm#1'] = {
      'running': false,
      'memoryKb': 0,
      'dataBytes': 1048576,
      'pids': <int>[],
    };
    native.cloneSnapshots['com.tencent.mm#0'] = [
      {
        'id': 'snap_1_0',
        'pkg': 'com.tencent.mm',
        'userId': 0,
        'name': '基线',
        'fileName': 'snap_1_0.aebak',
        'createdAtMs': 1700000000000,
        'sizeBytes': 4096,
      }
    ];

    final prefs = await _freshPrefs(_dualClonePrefs());
    final store = CloneStore(prefs);
    await store.refresh();
    await t.pumpWidget(
      ChangeNotifierProvider.value(
        value: store,
        child: const MaterialApp(home: CloneRuntimeScreen()),
      ),
    );
    await _pumpFrames(t, 25);

    expect(find.text('运行与存储管理'), findsOneWidget);
    expect(find.text('运行中 1 个'), findsOneWidget);
    expect(find.text('内存 80.0 MB'), findsOneWidget);
    expect(find.text('数据 3.0 MB'), findsOneWidget);
    expect(find.text('快照 4 KB'), findsOneWidget);
    expect(find.text('强杀'), findsOneWidget);

    await t.tap(find.text('强杀'));
    await _pumpFrames(t, 25);
    expect(native.methods.where((m) => m == 'stopVirtual'), hasLength(1));
    expect(find.text('运行中 0 个'), findsOneWidget);

    native.cloneRuntimeSeed['com.tencent.mm#1'] = {
      'running': true,
      'memoryKb': 51200,
      'dataBytes': 1048576,
      'pids': [5678],
    };
    await t.tap(find.byTooltip('刷新状态'));
    await _pumpFrames(t, 25);
    expect(find.text('运行中 1 个'), findsOneWidget);

    await t.tap(find.text('一键清理后台分身'));
    await _pumpFrames(t, 25);
    expect(native.methods.where((m) => m == 'stopAllVirtualClones'), hasLength(1));
    expect(find.text('运行中 0 个'), findsOneWidget);
  });

  testWidgets('CloneDetailScreen：窄屏渲染隐私围栏、时间机器与强制停止按钮无溢出', (t) async {
    t.view.devicePixelRatio = 2;
    t.view.physicalSize = const Size(320, 568) * 2;
    t.platformDispatcher.textScaleFactorTestValue = 1.3;
    addTearDown(t.view.reset);
    addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);

    final native = FakeNative(work: [
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 0},
      {...FakeNative.app('com.tencent.mm', '微信'), 'userId': 1},
    ]);
    native.install(t);
    FakeNative.virtualAvailable = true;

    final prefs = await _freshPrefs(_dualClonePrefs());
    await t.pumpWidget(
      buildProviders(prefs, child: const MaterialApp(home: CloneDetailScreen(uid: 'w:com.tencent.mm'))),
    );
    await t.pump();
    await t.element(find.byType(CloneDetailScreen)).read<CloneStore>().refresh();
    await _pumpFrames(t, 25);

    final sc = find.byType(Scrollable).first;
    var sawPrivacy = false;
    var sawSnapshot = false;
    var sawStop = false;
    for (var i = 0; i < 20; i++) {
      if (find.text('隐私围栏').evaluate().isNotEmpty) sawPrivacy = true;
      if (find.text('时间机器快照').evaluate().isNotEmpty) sawSnapshot = true;
      if (find.text('停止运行中的进程').evaluate().isNotEmpty) {
        sawStop = true;
        break;
      }
      await t.drag(sc, const Offset(0, -280), warnIfMissed: false);
      await t.pump(const Duration(milliseconds: 50));
    }
    expect(sawPrivacy, isTrue);
    expect(sawSnapshot, isTrue);
    expect(sawStop, isTrue);

    await t.ensureVisible(find.text('停止运行中的进程'));
    await _pumpFrames(t, 5);
    await t.tap(find.text('停止运行中的进程'));
    await _pumpFrames(t, 20);
    expect(native.methods.where((m) => m == 'stopVirtual'), hasLength(1));

    for (var i = 0; i < 6; i++) {
      await t.drag(sc, const Offset(0, -320), warnIfMissed: false);
      await t.pump(const Duration(milliseconds: 50));
    }

    await t.pumpWidget(const SizedBox());
    await t.pump();
  });
}
