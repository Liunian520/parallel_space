import 'package:flutter/material.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// 首页分身卡片排列方式：一行两个（双列）、一行三个（三列）、列表式。
enum HomeCardLayout {
  grid2('grid2', '一行两个', '一行两个（双列）', Icons.grid_view_rounded),
  grid3('grid3', '一行三个', '一行三个（三列）', Icons.apps_rounded),
  list('list', '列表式', '列表式', Icons.view_list_rounded);

  const HomeCardLayout(this.storageKey, this.label, this.menuLabel, this.icon);

  final String storageKey;
  final String label;
  final String menuLabel;
  final IconData icon;

  static HomeCardLayout fromStorage(Object? raw) {
    if (raw is String) {
      for (final v in values) {
        if (v.storageKey == raw) return v;
      }
    }
    return HomeCardLayout.grid2;
  }
}

/// 全局设置（持久化）。读取时容忍类型错误（旧版本 / 损坏数据），不让启动崩溃。
class SettingsStore extends ChangeNotifier {
  SettingsStore(this._prefs) {
    T? get<T>(String k) {
      final v = _prefs.get(k);
      return v is T ? v : null;
    }

    spaceTitle = get<String>('s.title') ?? spaceTitle;
    // 旧版默认产品名「平行空间」写进了 prefs；升级后迁移为 Alter Ego（用户自定义标题保留）。
    if (isLegacyProductTitle(spaceTitle)) {
      spaceTitle = kDefaultSpaceTitle;
      _prefs.setString('s.title', spaceTitle);
    }
    final ti = get<int>('s.theme') ?? 0;
    themeMode = ThemeMode.values[ti.clamp(0, ThemeMode.values.length - 1)];
    useDynamicColor = get<bool>('s.dyn') ?? useDynamicColor;
    final seedV = get<int>('s.seed');
    if (seedV != null) seed = Color(seedV);
    final dynSeedV = get<int>('s.dynSeed');
    if (dynSeedV != null) cachedDynamicSeed = Color(dynSeedV);
    reduceEffects = get<bool>('s.fx') ?? reduceEffects;
    autoCheckUpdate = get<bool>('s.updAuto') ?? autoCheckUpdate;
    toolboxOverlay = get<bool>('s.toolbox') ?? toolboxOverlay;
    toolboxOnlyInClone = get<bool>('s.toolboxOnlyInClone') ?? toolboxOnlyInClone;
    analyticsEnabled = get<bool>('s.analytics') ?? analyticsEnabled;
    tapCardToLaunch = get<bool>('s.tapLaunch') ?? tapCardToLaunch;
    homeCardLayout = HomeCardLayout.fromStorage(get<String>('s.homeLayout'));
    // 1.1.x 的模拟通知 / 免打扰设置已移除
    for (final k in const ['s.nt', 's.badge', 's.silent', 's.dnd', 's.dndS', 's.dndE']) {
      _prefs.remove(k);
    }
  }

  final SharedPreferences _prefs;

  /// 桌面大标题 / 关于页等处的产品名默认值。
  static const String kDefaultSpaceTitle = 'Alter Ego';

  /// 需要自动迁移的旧默认名（不含用户自定义如「我的空间」）。
  static bool isLegacyProductTitle(String t) {
    final s = t.trim();
    if (s == kDefaultSpaceTitle) return false;
    final lower = s.toLowerCase();
    return s == '平行空间' ||
        lower == 'parallel space' ||
        lower == 'parallel_space' ||
        lower == 'alterego' ||
        lower == 'alter ego';
  }

  String spaceTitle = kDefaultSpaceTitle;
  ThemeMode themeMode = ThemeMode.system;
  bool useDynamicColor = true;
  Color seed = seedOptions.first;

  /// 上次成功读取到的系统动态壁纸主色（纯本机启动首帧防跳色缓存，不纳入备份）。
  Color? cachedDynamicSeed;

  void cacheDynamicSeed(Color color) {
    final argb = color.toARGB32();
    if (cachedDynamicSeed?.toARGB32() == argb) return;
    cachedDynamicSeed = Color(argb);
    _prefs.setInt('s.dynSeed', argb);
  }

  /// 精简特效（默认开启）：不使用实时模糊、背景静止，适合中低端设备与省电。
  bool reduceEffects = true;

  /// 启动时自动检查更新（最多 12 小时一次）。
  bool autoCheckUpdate = true;

  /// 分身在前台时显示工具箱悬浮窗。默认关闭，避免没授权就拉起前台服务。
  bool toolboxOverlay = false;

  /// 工具箱悬浮窗仅在分身应用处于前台时显示；关闭则在离开分身后继续保留悬浮窗。
  bool toolboxOnlyInClone = true;

  /// 匿名使用统计与运维心跳（仅统计版本与基础模块使用，不含任何分身与账号隐私）。
  bool analyticsEnabled = true;

  /// 单击首页分身卡片直接打开（关闭时点卡片进详情，点角标可直接打开）。
  bool tapCardToLaunch = false;

  /// 首页分身卡片排列方式（一行两个 / 一行三个 / 列表式）。
  HomeCardLayout homeCardLayout = HomeCardLayout.grid2;

  static const seedOptions = <Color>[
    Color(0xFF2F7CF6), // 蓝
    Color(0xFF00BCD4), // 青
    Color(0xFF7C4DFF), // 紫
    Color(0xFF00C853), // 绿
    Color(0xFFFF6D00), // 橙
    Color(0xFFE91E63), // 粉
  ];

  void _persist() {
    _prefs
      ..setString('s.title', spaceTitle)
      ..setInt('s.theme', themeMode.index)
      ..setBool('s.dyn', useDynamicColor)
      ..setInt('s.seed', seed.toARGB32())
      ..setBool('s.fx', reduceEffects)
      ..setBool('s.updAuto', autoCheckUpdate)
      ..setBool('s.toolbox', toolboxOverlay)
      ..setBool('s.toolboxOnlyInClone', toolboxOnlyInClone)
      ..setBool('s.analytics', analyticsEnabled)
      ..setBool('s.tapLaunch', tapCardToLaunch)
      ..setString('s.homeLayout', homeCardLayout.storageKey);
  }

  void set(void Function(SettingsStore s) fn) {
    fn(this);
    _persist();
    notifyListeners();
  }

  /// 备份（键与 BackupCodec.settingKeys 对应，不含任何 PIN 信息）。
  Map<String, dynamic> toBackup() => {
        'title': spaceTitle,
        'theme': themeMode.index,
        'dyn': useDynamicColor,
        'seed': seed.toARGB32(),
        'fx': reduceEffects,
        'updAuto': autoCheckUpdate,
        'toolbox': toolboxOverlay,
        'toolboxOnlyInClone': toolboxOnlyInClone,
        'analytics': analyticsEnabled,
        'tapOpen': tapCardToLaunch,
        'homeLayout': homeCardLayout.storageKey,
      };

  void applyBackup(Map<String, dynamic> m) => set((s) {
        if (m['title'] is String && (m['title'] as String).trim().isNotEmpty) {
          var t = (m['title'] as String).trim();
          if (isLegacyProductTitle(t)) t = kDefaultSpaceTitle;
          s.spaceTitle = t.length > 10 ? t.substring(0, 10) : t;
        }
        if (m['theme'] is int) s.themeMode = ThemeMode.values[(m['theme'] as int).clamp(0, ThemeMode.values.length - 1)];
        if (m['dyn'] is bool) s.useDynamicColor = m['dyn'] as bool;
        if (m['seed'] is int) s.seed = Color(m['seed'] as int);
        if (m['fx'] is bool) s.reduceEffects = m['fx'] as bool;
        if (m['updAuto'] is bool) s.autoCheckUpdate = m['updAuto'] as bool;
        if (m['toolbox'] is bool) s.toolboxOverlay = m['toolbox'] as bool;
        if (m['toolboxOnlyInClone'] is bool) s.toolboxOnlyInClone = m['toolboxOnlyInClone'] as bool;
        if (m['analytics'] is bool) s.analyticsEnabled = m['analytics'] as bool;
        if (m['tapOpen'] is bool) s.tapCardToLaunch = m['tapOpen'] as bool;
        if (m['homeLayout'] is String) s.homeCardLayout = HomeCardLayout.fromStorage(m['homeLayout']);
      });
}
