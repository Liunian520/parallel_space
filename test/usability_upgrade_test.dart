import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/main.dart';
import 'package:parallel_space/models/app_info.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/screens/clone_detail_screen.dart';
import 'package:parallel_space/screens/home_screen.dart';
import 'package:parallel_space/screens/settings_screen.dart';
import 'package:parallel_space/services/backup_codec.dart';
import 'package:parallel_space/services/clone_filter.dart';
import 'package:parallel_space/state/clone_store.dart';
import 'package:parallel_space/state/settings_store.dart';
import 'package:parallel_space/theme/app_theme.dart';
import 'package:parallel_space/widgets/clone_card.dart';
import 'package:parallel_space/widgets/glass.dart';
import 'package:parallel_space/widgets/group_tag_sheet.dart';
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

Map<String, Object> _multiClonePrefs() {
  final c1 = CloneApp(
    uid: 'w:com.tencent.mm',
    packageName: 'com.tencent.mm',
    appName: '微信',
    version: '8.0.50',
    category: AppCategory.social,
    customLabel: '工作微信',
    groupTag: '工作',
    userAdded: true,
  );
  final c2 = CloneApp(
    uid: 'w:com.eg.android.AlipayGphone',
    packageName: 'com.eg.android.AlipayGphone',
    appName: '支付宝',
    version: '10.6.0',
    category: AppCategory.productivity,
    frozen: true,
    userAdded: true,
  );
  final c3 = CloneApp(
    uid: 'w:com.tencent.tmgp.sgame',
    packageName: 'com.tencent.tmgp.sgame',
    appName: '王者荣耀',
    version: '9.4.1',
    category: AppCategory.game,
    groupTag: '游戏',
    userAdded: true,
  );
  return {
    'clones.v1.userOnly': true,
    'clones.v1.listPolicy': 3,
    'clones.v1': jsonEncode([c1.toJson(), c2.toJson(), c3.toJson()]),
  };
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  group('CloneFilter & 模型持久化单元测试', () {
    test('buildHomeFilterChips 与 filterVisibleClones 支持状态、分组、分类及关键词搜索', () {
      final wechat = CloneApp(
        uid: 'w:com.tencent.mm',
        packageName: 'com.tencent.mm',
        appName: '微信',
        customLabel: '主号微信',
        category: AppCategory.social,
        groupTag: '工作',
      );
      final alipay = CloneApp(
        uid: 'w:com.eg.android.AlipayGphone',
        packageName: 'com.eg.android.AlipayGphone',
        appName: '支付宝',
        category: AppCategory.productivity,
        frozen: true,
      );
      final game = CloneApp(
        uid: 'w:com.tencent.tmgp.sgame',
        packageName: 'com.tencent.tmgp.sgame',
        appName: '王者荣耀',
        category: AppCategory.game,
        groupTag: '娱乐',
      );
      final visible = [wechat, alipay, game];
      // 冻结应用即便在 runningUids 中，也不计入运行中（与筛选逻辑一致）
      final runningUids = {wechat.uid, alipay.uid};

      final chips = buildHomeFilterChips(visible, runningUids: runningUids);
      expect(chips.map((c) => c.scope), [
        'all',
        'running',
        'frozen',
        'group:工作',
        'group:娱乐',
        'cat:social',
        'cat:game',
        'cat:productivity',
      ]);

      expect(
        filterVisibleClones(visible, query: '', scope: 'running', runningUids: runningUids).map((c) => c.uid),
        [wechat.uid],
      );
      expect(
        filterVisibleClones(visible, query: '', scope: 'frozen', runningUids: runningUids).map((c) => c.uid),
        [alipay.uid],
      );
      expect(
        filterVisibleClones(visible, query: '', scope: 'group:娱乐', runningUids: runningUids).map((c) => c.uid),
        [game.uid],
      );
      expect(
        filterVisibleClones(visible, query: 'tencent.tmgp', scope: 'all', runningUids: runningUids).map((c) => c.uid),
        [game.uid],
      );
      expect(
        filterVisibleClones(visible, query: '工作', scope: 'all', runningUids: runningUids).map((c) => c.uid),
        [wechat.uid],
      );
      expect(
        filterVisibleClones(visible, query: '效率办公', scope: 'all', runningUids: runningUids).map((c) => c.uid),
        [alipay.uid],
      );

      expect(resolveEffectiveScope('group:已删除', chips), 'all');
      expect(resolveEffectiveScope('running', chips), 'running');
      expect(formatMemoryKb(0), '0 KB');
      expect(formatMemoryKb(512), '512 KB');
      expect(formatMemoryKb(24576), '24.0 MB');
      expect(formatMemoryKb(1572864), '1.5 GB');
    });

    test('CloneApp.groupTag 与 SettingsStore.tapCardToLaunch 序列化及备份兼容', () async {
      expect(CloneApp.normalizeGroupTag('   '), isNull);
      expect(CloneApp.normalizeGroupTag('  工作  '), '工作');
      expect(CloneApp.normalizeGroupTag('一二三四五六七八九十甲乙丙丁'), '一二三四五六七八九十甲乙');
      expect(CloneApp.normalizeGroupTag('😀😀😀😀😀😀😀😀😀😀😀😀😀'), '😀😀😀😀😀😀😀😀😀😀😀😀');

      final c = CloneApp(
        uid: 'w:com.tencent.mm',
        packageName: 'com.tencent.mm',
        appName: '微信',
        groupTag: '  生活号  ',
        userAdded: true,
      );
      final json = c.toJson();
      expect(json['grp'], '生活号');
      final decoded = CloneApp.fromJson(json)!;
      expect(decoded.groupTag, '生活号');

      final prefs = await _freshPrefs();
      final settings = SettingsStore(prefs);
      expect(settings.tapCardToLaunch, isFalse);
      settings.set((s) => s.tapCardToLaunch = true);
      expect(prefs.getBool('s.tapLaunch'), isTrue);
      expect(SettingsStore(prefs).tapCardToLaunch, isTrue);

      final encoded = BackupCodec.encode(BackupData(
        clones: [c],
        favorites: const [],
        routes: const [],
        settings: settings.toBackup(),
      ));
      final parsed = BackupCodec.decode(encoded);
      expect(parsed.clones.single.groupTag, '生活号');
      expect(parsed.settings['tapOpen'], isTrue);

      final settings2 = SettingsStore(await _freshPrefs());
      settings2.applyBackup(parsed.settings);
      expect(settings2.tapCardToLaunch, isTrue);
    });
  });

  group('HomeScreen 与 CloneDetailScreen 顺手度交互', () {
    testWidgets('HomeScreen：搜索、筛选胶囊、禁拖排序、运行状态展示与一键清理后台', (t) async {
      _setScreen(t, const Size(411, 891));
      final native = FakeNative(work: [
        {...FakeNative.app('com.tencent.mm', '微信'), 'cat': 'social', 'ver': '8.0.50'},
        {...FakeNative.app('com.eg.android.AlipayGphone', '支付宝'), 'cat': 'productivity', 'ver': '10.6.0'},
        {...FakeNative.app('com.tencent.tmgp.sgame', '王者荣耀'), 'cat': 'game', 'ver': '9.4.1'},
      ]);
      native.cloneRuntimeSeed['com.tencent.mm#0'] = {
        'running': true,
        'pids': [2001],
        'memoryKb': 65536,
        'dataBytes': 1024,
      };
      native.install(t);
      FakeNative.virtualAvailable = true;

      final prefs = await _freshPrefs(_multiClonePrefs());
      await t.pumpWidget(
        buildProviders(
          prefs,
          child: const MaterialApp(home: ParallelSpaceApp()),
        ),
      );
      await _pumpFrames(t, 25);

      expect(find.byType(CloneCard), findsNWidgets(3));
      expect(find.text('3 个分身 · 1 个运行中'), findsOneWidget);
      expect(find.text('运行中 (1)'), findsOneWidget);
      expect(find.text('清理后台'), findsOneWidget);
      expect(find.byType(LongPressDraggable<String>), findsNWidgets(3));

      // 点击「运行中 (1)」筛选：仅显示运行中的分身，并禁用拖拽排序
      await t.tap(find.text('运行中 (1)'));
      await _pumpFrames(t, 10);
      expect(find.byType(CloneCard), findsOneWidget);
      expect(find.text('工作微信'), findsOneWidget);
      expect(find.text('显示 1 / 3 个分身'), findsOneWidget);
      expect(find.byType(LongPressDraggable<String>), findsNothing);

      // 重置到全部并输入无结果关键词，验证空状态与重置筛选按钮
      await t.tap(find.text('全部 (3)'));
      await _pumpFrames(t, 10);
      await t.tap(find.text('搜索分身、包名或分组'));
      await _pumpFrames(t, 8);
      await t.enterText(find.byType(TextField), '不存在的应用xyz');
      await _pumpFrames(t, 10);
      expect(find.byType(CloneCard), findsNothing);
      expect(find.text('没有找到匹配的分身'), findsOneWidget);

      await t.tap(find.text('重置筛选'));
      await _pumpFrames(t, 10);
      expect(find.byType(CloneCard), findsNWidgets(3));
      expect(find.byType(LongPressDraggable<String>), findsNWidgets(3));

      // 一键清理后台
      await t.tap(find.text('清理后台'));
      await _pumpFrames(t, 15);
      expect(native.methods, contains('stopAllVirtualClones'));
      expect(find.text('运行中 (1)'), findsNothing);
      expect(find.text('清理后台'), findsNothing);
      expect(find.text('3 个分身 · 长按拖拽排序'), findsOneWidget);
    });

    testWidgets('HomeScreen：单击卡片直启切换、角标双路径与分组标签弹窗', (t) async {
      _setScreen(t, const Size(411, 891));
      final native = FakeNative(work: [
        {...FakeNative.app('com.tencent.mm', '微信'), 'cat': 'social', 'ver': '8.0.50'},
        {...FakeNative.app('com.eg.android.AlipayGphone', '支付宝'), 'cat': 'productivity', 'ver': '10.6.0'},
        {...FakeNative.app('com.tencent.tmgp.sgame', '王者荣耀'), 'cat': 'game', 'ver': '9.4.1'},
      ]);
      native.install(t);
      FakeNative.virtualAvailable = true;

      final prefs = await _freshPrefs(_multiClonePrefs());
      await t.pumpWidget(buildProviders(prefs, child: const MaterialApp(home: ParallelSpaceApp())));
      await _pumpFrames(t, 25);

      // 默认模式（详情模式）：点角标「直接打开」直接启动而不进详情
      await t.tap(find.byTooltip('直接打开').first);
      await _pumpFrames(t, 15);
      expect(native.methods, contains('launchVirtual'));
      expect(find.byType(CloneDetailScreen), findsNothing);
      native.calls.clear();

      // 切换为「单击卡片直接打开」模式
      await t.tap(find.text('详情'));
      await _pumpFrames(t, 10);
      expect(find.text('直启'), findsOneWidget);

      // 点击卡片标题「工作微信」直接启动，不进入详情
      await t.tap(find.text('工作微信'));
      await _pumpFrames(t, 15);
      expect(native.methods, contains('launchVirtual'));
      expect(find.byType(CloneDetailScreen), findsNothing);
      native.calls.clear();

      // 点击角标「分身详情」进入详情页
      await t.tap(find.byTooltip('分身详情').first);
      await _pumpFrames(t, 20);
      expect(find.byType(CloneDetailScreen), findsOneWidget);
      await t.pageBack();
      await _pumpFrames(t, 20);
      expect(find.byType(CloneDetailScreen), findsNothing);

      // 通过卡片 ⋮ 菜单设置分组标签（使用 GlassSheet）
      final alipayCard = find.ancestor(of: find.text('支付宝'), matching: find.byType(CloneCard));
      await t.tap(find.descendant(of: alipayCard, matching: find.byTooltip('更多操作')));
      await _pumpFrames(t, 10);
      await t.tap(find.text('设置分组标签'));
      await _pumpFrames(t, 15);
      expect(find.byType(GlassSheet), findsOneWidget);
      await t.tap(find.widgetWithText(ChoiceChip, '小号'));
      await _pumpFrames(t, 8);
      await t.tap(find.widgetWithText(FilledButton, '保存'));
      await _pumpFrames(t, 15);
      expect(find.byType(GlassSheet), findsNothing);
      expect(find.text('小号 (1)'), findsOneWidget);
    });

    testWidgets('CloneDetailScreen：顶部运行状态、强杀按钮、分组修改与分区导航', (t) async {
      _setScreen(t, const Size(411, 891));
      final native = FakeNative(work: [
        {...FakeNative.app('com.tencent.mm', '微信'), 'cat': 'social', 'ver': '8.0.50'},
      ]);
      native.cloneRuntimeSeed['com.tencent.mm#0'] = {
        'running': true,
        'pids': [3001],
        'memoryKb': 65536,
        'dataBytes': 2048,
      };
      native.install(t);
      FakeNative.virtualAvailable = true;

      final prefs = await _freshPrefs(_multiClonePrefs());
      await t.pumpWidget(
        buildProviders(prefs, child: const MaterialApp(home: CloneDetailScreen(uid: 'w:com.tencent.mm'))),
      );
      await t.pump();
      await t.element(find.byType(CloneDetailScreen)).read<CloneStore>().refresh();
      await _pumpFrames(t, 20);

      expect(find.text('运行中 · 64.0 MB'), findsOneWidget);
      expect(find.text('分组：工作'), findsOneWidget);
      expect(find.text('强杀'), findsOneWidget);

      // 切换分区：定位
      await t.tap(find.widgetWithText(ChoiceChip, '定位'));
      await _pumpFrames(t, 10);
      expect(find.text('虚拟定位'), findsOneWidget);
      expect(find.text('密码本'), findsNothing);
      expect(find.text('时间机器快照'), findsNothing);

      // 切换分区：隐私与环境
      await t.tap(find.widgetWithText(ChoiceChip, '隐私与环境'));
      await _pumpFrames(t, 10);
      expect(find.text('隐私围栏'), findsOneWidget);
      expect(find.text('虚拟定位'), findsNothing);
      await t.scrollUntilVisible(find.text('环境与通知隐私'), 200, scrollable: find.byType(Scrollable).first);
      expect(find.text('环境与通知隐私'), findsOneWidget);

      // 切回「全部」
      await t.scrollUntilVisible(
        find.widgetWithText(ChoiceChip, '全部'),
        -250,
        scrollable: find.byType(Scrollable).first,
      );
      await _pumpFrames(t, 5);
      await t.tap(find.widgetWithText(ChoiceChip, '全部'));
      await _pumpFrames(t, 10);
      expect(find.text('隐私'), findsOneWidget);

      // 点击顶部「分组：工作」胶囊快速修改分组
      await t.scrollUntilVisible(
        find.text('分组：工作'),
        -250,
        scrollable: find.byType(Scrollable).first,
      );
      await _pumpFrames(t, 5);
      await t.tap(find.text('分组：工作'));
      await _pumpFrames(t, 15);
      expect(find.byType(GlassSheet), findsOneWidget);
      await t.tap(find.widgetWithText(ChoiceChip, '隐私'));
      await _pumpFrames(t, 8);
      await t.tap(find.widgetWithText(FilledButton, '保存'));
      await _pumpFrames(t, 15);
      expect(find.text('分组：隐私'), findsOneWidget);

      // 点击顶部「强杀」按钮实时更新状态
      await t.ensureVisible(find.text('强杀'));
      await _pumpFrames(t, 5);
      await t.tap(find.text('强杀'));
      await _pumpFrames(t, 15);
      expect(native.methods, contains('stopVirtual'));
      expect(find.text('已休眠'), findsOneWidget);
      expect(find.text('强杀'), findsNothing);
    });

    testWidgets('SettingsScreen 与窄屏 320x568 @ 1.3x（浅/深色）无溢出且无 BackdropFilter', (t) async {
      for (final dark in [false, true]) {
        _setScreen(t, const Size(320, 568), textScale: 1.3);
        final native = FakeNative(work: [
          {...FakeNative.app('com.tencent.mm', '微信'), 'cat': 'social', 'ver': '8.0.50'},
          {...FakeNative.app('com.eg.android.AlipayGphone', '支付宝'), 'cat': 'productivity', 'ver': '10.6.0'},
          {...FakeNative.app('com.tencent.tmgp.sgame', '王者荣耀'), 'cat': 'game', 'ver': '9.4.1'},
        ]);
        native.cloneRuntimeSeed['com.tencent.mm#0'] = {
          'running': true,
          'pids': [4001],
          'memoryKb': 32768,
        };
        native.install(t);
        FakeNative.virtualAvailable = true;

        final prefs = await _freshPrefs({
          ..._multiClonePrefs(),
          's.theme': dark ? 2 : 1,
        });
        final theme = AppTheme.build(
          ColorScheme.fromSeed(
            seedColor: const Color(0xFF2F7CF6),
            brightness: dark ? Brightness.dark : Brightness.light,
          ),
        );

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
        expect(t.takeException(), isNull);
        expect(find.byType(BackdropFilter), findsNothing);

        await t.pumpWidget(
          buildProviders(
            prefs,
            child: Effects(
              reduced: true,
              child: MaterialApp(
                theme: theme,
                home: const CloneDetailScreen(uid: 'w:com.tencent.mm'),
              ),
            ),
          ),
        );
        await _pumpFrames(t, 20);
        expect(t.takeException(), isNull);

        await t.pumpWidget(
          buildProviders(
            prefs,
            child: Effects(
              reduced: true,
              child: MaterialApp(
                theme: theme,
                home: const SettingsScreen(),
              ),
            ),
          ),
        );
        await _pumpFrames(t, 20);
        expect(t.takeException(), isNull);
        await t.scrollUntilVisible(find.text('单击卡片直接打开'), 200);
        await _pumpFrames(t, 5);
        await t.tap(find.text('单击卡片直接打开'));
        await _pumpFrames(t, 10);
        expect(t.element(find.byType(SettingsScreen)).read<SettingsStore>().tapCardToLaunch, isTrue);

        // 验证分组弹窗在窄屏无溢出且不含反引号
        await t.pumpWidget(
          Effects(
            reduced: true,
            child: MaterialApp(
              theme: theme,
              home: Scaffold(
                body: Builder(
                  builder: (ctx) => Center(
                    child: FilledButton(
                      onPressed: () => showGroupTagSheet(
                        ctx,
                        cloneName: '超长分身名称测试测试测试',
                        currentTag: '工作',
                        existingTags: const ['工作', '出海', '日常使用'],
                      ),
                      child: const Text('打开分组'),
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
        await _pumpFrames(t, 10);
        await t.tap(find.text('打开分组'));
        await _pumpFrames(t, 15);
        expect(find.byType(GlassSheet), findsOneWidget);
        expect(t.takeException(), isNull);
        for (final w in t.widgetList<Text>(find.byType(Text))) {
          final s = w.data ?? w.textSpan?.toPlainText() ?? '';
          expect(s.contains('`'), isFalse, reason: 'UI 不应出现原始反引号: $s');
        }
      }
    });
  });
}
