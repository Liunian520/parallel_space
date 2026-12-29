import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/main.dart';
import 'package:parallel_space/models/app_info.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/screens/clone_detail_screen.dart';
import 'package:parallel_space/screens/home_screen.dart';
import 'package:parallel_space/services/backup_codec.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/state/settings_store.dart';
import 'package:parallel_space/theme/app_theme.dart';
import 'package:parallel_space/widgets/clone_card.dart';
import 'package:parallel_space/widgets/glass.dart';
import 'package:parallel_space/widgets/reorderable_clone_grid.dart';
import 'package:provider/provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'fake_native.dart';

Future<SharedPreferences> _freshPrefs([Map<String, Object> initial = const {}]) async {
  SharedPreferences.setMockInitialValues(initial);
  return SharedPreferences.getInstance();
}

Future<void> _pumpFrames(WidgetTester t, [int count = 20]) async {
  for (var i = 0; i < count; i++) {
    await t.pump(const Duration(milliseconds: 40));
  }
}

void _setScreen(WidgetTester t, Size size, {double textScale = 1.0}) {
  t.view.devicePixelRatio = 2;
  t.view.physicalSize = size * 2;
  t.platformDispatcher.textScaleFactorTestValue = textScale;
  addTearDown(t.view.reset);
  addTearDown(t.platformDispatcher.clearTextScaleFactorTestValue);
}

Map<String, Object> _stressClonePrefs({String? layout}) {
  final clones = [
    CloneApp(
      uid: 'w:com.tencent.mm',
      packageName: 'com.tencent.mm',
      appName: '微信',
      version: '8.0.50',
      category: AppCategory.social,
      customLabel: '工作微信超长名字防溢出测试',
      groupTag: '工作沟通',
      passwordLock: true,
      mockEnabled: true,
      mockLat: 39.9088,
      mockLng: 116.3975,
      mockName: '北京天安门广场东侧超长地名测试',
      userAdded: true,
    ),
    CloneApp(
      uid: 'w:com.eg.android.AlipayGphone',
      packageName: 'com.eg.android.AlipayGphone',
      appName: '支付宝',
      version: '10.6.0',
      category: AppCategory.productivity,
      frozen: true,
      ephemeral: true,
      groupTag: '支付备用',
      userAdded: true,
    ),
    CloneApp(
      uid: 'w:com.tencent.tmgp.sgame',
      packageName: 'com.tencent.tmgp.sgame',
      appName: '王者荣耀',
      version: '9.4.1',
      category: AppCategory.game,
      groupTag: '游戏',
      mockEnabled: true,
      mockLat: 31.2304,
      mockLng: 121.4737,
      mockName: '上海市中心',
      userAdded: true,
    ),
  ];
  return {
    'clones.v1.userOnly': true,
    'clones.v1.listPolicy': 3,
    'clones.v1': jsonEncode([for (final c in clones) c.toJson()]),
    's.homeLayout': ?layout,
  };
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('首页卡片排列方式单元测试', () {
    test('SettingsStore 与 BackupCodec 持久化并恢复 HomeCardLayout（兼容异常值）', () async {
      final badPrefs = await _freshPrefs({'s.homeLayout': 12345});
      expect(SettingsStore(badPrefs).homeCardLayout, HomeCardLayout.grid2);

      final unknownPrefs = await _freshPrefs({'s.homeLayout': 'unknown_mode'});
      expect(SettingsStore(unknownPrefs).homeCardLayout, HomeCardLayout.grid2);

      for (final layout in HomeCardLayout.values) {
        final prefs = await _freshPrefs();
        final store = SettingsStore(prefs);
        store.set((s) => s.homeCardLayout = layout);
        expect(prefs.getString('s.homeLayout'), layout.storageKey);
        expect(SettingsStore(prefs).homeCardLayout, layout);

        final encoded = BackupCodec.encode(BackupData(
          clones: const [],
          favorites: const [],
          routes: const [],
          settings: store.toBackup(),
        ));
        final parsed = BackupCodec.decode(encoded);
        expect(parsed.settings['homeLayout'], layout.storageKey);

        final restored = SettingsStore(await _freshPrefs());
        restored.applyBackup(parsed.settings);
        expect(restored.homeCardLayout, layout);
      }
    });

    test('ReorderableCloneGrid.columnsForLayout 与 extentForLayout 计算合理且兼容旧方法', () {
      expect(ReorderableCloneGrid.columnsFor(280), 2);
      expect(ReorderableCloneGrid.columnsFor(370), 2);
      expect(ReorderableCloneGrid.columnsFor(600), 3);

      expect(ReorderableCloneGrid.columnsForLayout(280, HomeCardLayout.grid2), 2);
      expect(ReorderableCloneGrid.columnsForLayout(370, HomeCardLayout.grid2), 2);
      expect(ReorderableCloneGrid.columnsForLayout(600, HomeCardLayout.grid2), 3);

      expect(ReorderableCloneGrid.columnsForLayout(280, HomeCardLayout.grid3), 3);
      expect(ReorderableCloneGrid.columnsForLayout(370, HomeCardLayout.grid3), 3);
      expect(ReorderableCloneGrid.columnsForLayout(520, HomeCardLayout.grid3), 4);
      expect(ReorderableCloneGrid.columnsForLayout(900, HomeCardLayout.grid3), 6);

      expect(ReorderableCloneGrid.columnsForLayout(280, HomeCardLayout.list), 1);
      expect(ReorderableCloneGrid.columnsForLayout(1200, HomeCardLayout.list), 1);

      for (final layout in HomeCardLayout.values) {
        final normal = ReorderableCloneGrid.extentForLayout(TextScaler.noScaling, layout);
        final scaled = ReorderableCloneGrid.extentForLayout(const TextScaler.linear(1.3), layout);
        expect(scaled, greaterThan(normal));
      }
    });
  });

  group('HomeScreen 三种排列方式切换与交互', () {
    testWidgets('可以在首页一键切换 一行两个 / 一行三个 / 列表式 并保持交互与持久化', (t) async {
      _setScreen(t, const Size(411, 891));
      final native = FakeNative(work: [
        {...FakeNative.app('com.tencent.mm', '微信'), 'cat': 'social', 'ver': '8.0.50'},
        {...FakeNative.app('com.eg.android.AlipayGphone', '支付宝'), 'cat': 'productivity', 'ver': '10.6.0'},
        {...FakeNative.app('com.tencent.tmgp.sgame', '王者荣耀'), 'cat': 'game', 'ver': '9.4.1'},
      ]);
      native.cloneRuntimeSeed['com.tencent.mm#0'] = {
        'running': true,
        'pids': [2001],
        'memoryKb': 49152,
        'dataBytes': 1024,
      };
      native.install(t);
      FakeNative.virtualAvailable = true;

      final prefs = await _freshPrefs(_stressClonePrefs());
      await t.pumpWidget(
        buildProviders(prefs, child: const MaterialApp(home: ParallelSpaceApp())),
      );
      await _pumpFrames(t, 25);

      int crossAxisCount() {
        final grid = t.widget<SliverGrid>(find.byType(SliverGrid));
        return (grid.gridDelegate as SliverGridDelegateWithFixedCrossAxisCount).crossAxisCount;
      }

      // 默认：一行两个（双列）
      expect(crossAxisCount(), 2);
      expect(find.byType(CloneCard), findsNWidgets(3));
      expect(find.byType(LongPressDraggable<String>), findsNWidgets(3));

      // 切换为「一行三个（三列）」
      await t.tap(find.byKey(const ValueKey('home_layout_switch')));
      await _pumpFrames(t, 10);
      await t.tap(find.text('一行三个（三列）'));
      await _pumpFrames(t, 15);
      expect(crossAxisCount(), 3);
      expect(prefs.getString('s.homeLayout'), 'grid3');
      expect(t.element(find.byType(HomeScreen)).read<SettingsStore>().homeCardLayout, HomeCardLayout.grid3);
      expect(find.byType(LongPressDraggable<String>), findsNWidgets(3));

      // 在三列模式下点击卡片进入详情页并返回
      ScaffoldMessenger.of(t.element(find.byType(HomeScreen))).removeCurrentSnackBar();
      await _pumpFrames(t, 5);
      await t.tap(find.text('王者荣耀'));
      await _pumpFrames(t, 20);
      expect(find.byType(CloneDetailScreen), findsOneWidget);
      await t.pageBack();
      await _pumpFrames(t, 20);
      expect(find.byType(CloneDetailScreen), findsNothing);

      // 切换为「列表式」
      await t.tap(find.byKey(const ValueKey('home_layout_switch')));
      await _pumpFrames(t, 10);
      await t.tap(find.text('列表式'));
      await _pumpFrames(t, 15);
      expect(crossAxisCount(), 1);
      expect(prefs.getString('s.homeLayout'), 'list');
      expect(t.element(find.byType(HomeScreen)).read<SettingsStore>().homeCardLayout, HomeCardLayout.list);
      expect(find.byType(LongPressDraggable<String>), findsNWidgets(3));

      // 列表模式下点未加锁分身的角标「直接打开」正常启动而不进详情
      ScaffoldMessenger.of(t.element(find.byType(HomeScreen))).removeCurrentSnackBar();
      await _pumpFrames(t, 5);
      native.calls.clear();
      final quickOpenBtn = find.byTooltip('直接打开').last;
      await t.ensureVisible(quickOpenBtn);
      await _pumpFrames(t, 5);
      await t.tap(quickOpenBtn);
      await _pumpFrames(t, 15);
      expect(native.methods, contains('launchVirtual'));
      expect(find.byType(CloneDetailScreen), findsNothing);

      // 切换回「一行两个（双列）」
      await t.tap(find.byKey(const ValueKey('home_layout_switch')));
      await _pumpFrames(t, 10);
      await t.tap(find.text('一行两个（双列）'));
      await _pumpFrames(t, 15);
      expect(crossAxisCount(), 2);
      expect(prefs.getString('s.homeLayout'), 'grid2');
    });

    testWidgets('320x568 @ 1.3x 极窄屏与暗色/亮色下，三种布局均零溢出且无 BackdropFilter', (t) async {
      _setScreen(t, const Size(320, 568), textScale: 1.3);
      final native = FakeNative(work: [
        {...FakeNative.app('com.tencent.mm', '微信'), 'cat': 'social', 'ver': '8.0.50'},
        {...FakeNative.app('com.eg.android.AlipayGphone', '支付宝'), 'cat': 'productivity', 'ver': '10.6.0'},
        {...FakeNative.app('com.tencent.tmgp.sgame', '王者荣耀'), 'cat': 'game', 'ver': '9.4.1'},
      ]);
      native.cloneRuntimeSeed['com.tencent.mm#0'] = {
        'running': true,
        'pids': [2001],
        'memoryKb': 49152,
        'dataBytes': 1024,
      };
      native.install(t);
      FakeNative.virtualAvailable = true;

      for (final dark in [false, true]) {
        final theme = AppTheme.build(
          ColorScheme.fromSeed(
            seedColor: const Color(0xFF2F7CF6),
            brightness: dark ? Brightness.dark : Brightness.light,
          ),
        );
        for (final layout in HomeCardLayout.values) {
          final prefs = await _freshPrefs({
            ..._stressClonePrefs(layout: layout.storageKey),
            's.theme': dark ? 2 : 1,
          });
          await t.pumpWidget(
            buildProviders(
              prefs,
              child: Effects(
                reduced: true,
                child: MaterialApp(
                  theme: theme,
                  home: Scaffold(body: HomeScreen(onOpenSettings: () {})),
                ),
              ),
            ),
          );
          await t.element(find.byType(HomeScreen)).read<CloneStore>().refresh();
          await _pumpFrames(t, 20);
          expect(t.takeException(), isNull, reason: '${theme.brightness} + ${layout.storageKey} 不应溢出或报错');
          expect(find.byType(BackdropFilter), findsNothing);
        }
      }

      // 极窄屏展开搜索输入框后，右侧「直启/详情 + 视图切换」仍无溢出
      await t.tap(find.text('搜索分身、包名或分组'));
      await _pumpFrames(t, 10);
      expect(t.takeException(), isNull);
    });
  });
}
