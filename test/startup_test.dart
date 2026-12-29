// ignore_for_file: deprecated_member_use, depend_on_referenced_packages
import 'dart:convert';
import 'dart:typed_data';
import 'package:dynamic_color/dynamic_color.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_color_utilities/material_color_utilities.dart';
import 'package:parallel_space/main.dart';
import 'package:parallel_space/models/clone_app.dart';
import 'package:parallel_space/screens/root_shell.dart';
import 'package:parallel_space/state/settings_store.dart';
import 'package:parallel_space/widgets/work_onboarding.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'fake_native.dart';

void main() {
  final seeds = <String, Map<String, Object>>{
    'empty': {},
    'v1.0 legacy': {
      'clones.v1': '[{"uid":"a1","app":"wechat","index":2,"name":"工作号","color":4283215696,"fp":true},{"uid":"a2","app":"qq","index":2}]',
      'clones.v1.seq': 2, 's.theme': 2, 's.dyn': true, 's.seed': 4280391411, 's.title': '我的空间',
    },
    'corrupt': {
      'clones.v1': '{not json', 's.theme': 'dark', 's.dndS': 'x', 'loc.fav': '[1,2', 's.seed': 'blue',
    },
  };
  for (final dyn in [false, true]) {
  for (final seed in seeds.entries) {
    testWidgets('startup dyn=$dyn prefs=${seed.key}', (t) async {
      final errors = <Object>[];
      final old = FlutterError.onError;
      FlutterError.onError = (d) => errors.add('${d.exception}\n${d.stack}');
      if (dyn) {
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.setMockMethodCallHandler(
            DynamicColorPlugin.channel, (c) async => c.method == 'getCorePalette' ? Int64List.fromList(CorePalette.of(0xFF3366FF).asList()) : null);
      }
      SharedPreferences.setMockInitialValues(seed.value);
      final prefs = await SharedPreferences.getInstance();
      await t.pumpWidget(buildProviders(prefs, child: const ParallelSpaceApp()));
      for (var i = 0; i < 30; i++) {
        await t.pump(const Duration(milliseconds: 60));
      }
      FlutterError.onError = old;
      expect(errors, isEmpty, reason: errors.join('\n---\n'));
      expect(find.byType(ErrorCard), findsNothing);
      expect(find.text(seed.key == 'v1.0 legacy' ? '我的空间' : 'Alter Ego'), findsWidgets);
    });
  }
  }

  testWidgets('ErrorWidget.builder 显示可读错误卡片', (t) async {
    final prev = ErrorWidget.builder;
    final prevOn = FlutterError.onError;
    installErrorGuards();
    final w = ErrorWidget.builder(FlutterErrorDetails(exception: StateError('boom')));
    await t.pumpWidget(w);
    expect(find.text('页面出错了'), findsOneWidget);
    expect(find.textContaining('boom'), findsOneWidget);
    ErrorWidget.builder = prev;
    FlutterError.onError = prevOn;
  });

  testWidgets('首帧预热防闪屏：预热虚拟引擎可用时第1帧直出分身网格，无引导页闪现', (t) async {
    final native = FakeNative(
      work: [FakeNative.app('com.tencent.mm', '微信')],
      personal: [FakeNative.app('com.tencent.mm', '微信')],
    )..state = 'ready';
    native.install(t);
    FakeNative.virtualAvailable = true;
    addTearDown(() => FakeNative.virtualAvailable = false);

    SharedPreferences.setMockInitialValues({
      'clones.v1.userOnly': true,
      'clones.v1.listPolicy': 3,
      'clones.v1': jsonEncode([
        CloneApp(
          uid: 'w:com.tencent.mm',
          packageName: 'com.tencent.mm',
          appName: '微信',
          userId: 0,
          userAdded: true,
        ).toJson(),
      ]),
    });
    final prefs = await SharedPreferences.getInstance();

    await t.pumpWidget(
      buildProviders(
        prefs,
        initialVirtualStatus: const {'available': true, 'engine': 'NewBlackbox'},
        child: const ParallelSpaceApp(),
      ),
    );

    // 刚渲染出第 1 帧时（尚未跑完异步刷新），直接呈现稳态首页，不闪出引导卡或孤立定位胶囊
    expect(find.byType(WorkOnboarding), findsNothing);
    expect(find.text('正在检测虚拟引擎…'), findsNothing);
    expect(find.text('开发者模拟定位工具（系统全局）'), findsNothing);
    expect(find.byTooltip('密码本'), findsOneWidget);
    expect(find.text('添加分身'), findsOneWidget);
    expect(find.text('微信'), findsOneWidget);
  });

  testWidgets('预热超时兜底：未传预热状态时第1帧不闪引导页，确认不可用后再诚实提示', (t) async {
    final native = FakeNative()..state = 'none';
    native.install(t);
    FakeNative.virtualAvailable = false;

    // 1) 本地已有分身但首帧预热超时：第 1 帧优先平稳展示已缓存分身，不闪白/引导页
    SharedPreferences.setMockInitialValues({
      'clones.v1.userOnly': true,
      'clones.v1.listPolicy': 3,
      'clones.v1': jsonEncode([
        CloneApp(
          uid: 'w:com.tencent.mm',
          packageName: 'com.tencent.mm',
          appName: '微信',
          userId: 0,
          userAdded: true,
        ).toJson(),
      ]),
    });
    final prefsWithClone = await SharedPreferences.getInstance();
    await t.pumpWidget(
      buildProviders(
        prefsWithClone,
        child: const ParallelSpaceApp(key: ValueKey('cached_clones_boot')),
      ),
    );
    expect(find.byType(WorkOnboarding), findsNothing);
    expect(find.text('正在检测虚拟引擎…'), findsNothing);
    expect(find.text('微信'), findsOneWidget);

    for (var i = 0; i < 12; i++) {
      await t.pump(const Duration(milliseconds: 50));
    }
    expect(find.byType(WorkOnboarding), findsOneWidget);
    expect(find.text('虚拟分身引擎未就绪'), findsOneWidget);

    // 2) 本地无分身且未拿到预热状态：先彻底卸载旧 Provider 树，再验证全新冷启动首帧静默等待
    await t.pumpWidget(const SizedBox.shrink());
    SharedPreferences.setMockInitialValues({});
    final emptyPrefs = await SharedPreferences.getInstance();
    await t.pumpWidget(
      buildProviders(
        emptyPrefs,
        child: const ParallelSpaceApp(key: ValueKey('empty_boot')),
      ),
    );
    expect(find.byType(WorkOnboarding), findsNothing);
    expect(find.byKey(const ValueKey('boot_pending')), findsOneWidget);

    for (var i = 0; i < 12; i++) {
      await t.pump(const Duration(milliseconds: 50));
    }
    expect(find.byType(WorkOnboarding), findsOneWidget);
    expect(find.text('虚拟分身引擎未就绪'), findsOneWidget);
  });

  testWidgets('动态壁纸主色缓存与首帧注入：第1帧即命中目标主色，不发生颜色跳变', (t) async {
    final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    final paletteInts = Int64List.fromList(CorePalette.of(0xFF8E24AA).asList());
    messenger.setMockMethodCallHandler(
      DynamicColorPlugin.channel,
      (c) async => c.method == 'getCorePalette' ? paletteInts : null,
    );
    addTearDown(() => messenger.setMockMethodCallHandler(DynamicColorPlugin.channel, null));

    final prefetched = await prefetchDynamicSeed();
    expect(prefetched, isNotNull);

    SharedPreferences.setMockInitialValues({});
    final prefs = await SharedPreferences.getInstance();
    await t.pumpWidget(
      buildProviders(
        prefs,
        initialVirtualStatus: const {'available': true},
        child: ParallelSpaceApp(key: const ValueKey('dyn_prefetch'), initialDynamicSeed: prefetched),
      ),
    );

    final frame1Primary = Theme.of(t.element(find.byType(RootShell))).colorScheme.primary;
    for (var i = 0; i < 6; i++) {
      await t.pump(const Duration(milliseconds: 50));
    }
    final settledPrimary = Theme.of(t.element(find.byType(RootShell))).colorScheme.primary;
    expect(frame1Primary, equals(settledPrimary));
    expect(frame1Primary, isNot(equals(ColorScheme.fromSeed(seedColor: SettingsStore.seedOptions.first).primary)));
    expect(prefs.getInt('s.dynSeed'), equals(prefetched!.toARGB32()));

    // 模拟下次冷启动系统动态取色首帧尚未返回（返回 null），先卸载旧 Provider 树再挂载验证命中 s.dynSeed 缓存
    await t.pumpWidget(const SizedBox.shrink());
    messenger.setMockMethodCallHandler(DynamicColorPlugin.channel, (_) async => null);
    await t.pumpWidget(
      buildProviders(
        prefs,
        initialVirtualStatus: const {'available': true},
        child: const ParallelSpaceApp(key: ValueKey('dyn_cached_fallback')),
      ),
    );
    final cachedFrame1Primary = Theme.of(t.element(find.byType(RootShell))).colorScheme.primary;
    expect(cachedFrame1Primary, equals(settledPrimary));
  });
}
