import 'app_info.dart';

/// 一个分身实例：虚拟引擎里某个用户（userId）下的应用。同一应用可有多个实例，数据互相独立。
class CloneApp {
  CloneApp({
    required this.uid,
    required this.packageName,
    required this.appName,
    this.userId = 0,
    this.version = '',
    this.category = AppCategory.other,
    this.customLabel,
    this.fingerprintLock = false,
    this.passwordLock = false,
    this.mockEnabled = false,
    this.mockName = '北京天安门',
    this.mockLat = 39.908722,
    this.mockLng = 116.397499,
    this.mockScope = 'clone',
    this.isPrivate = false,
    this.frozen = false,
    this.autoFreezeMin = 0,
    this.userAdded = false,
    this.deviceIdIsolated = false,
    this.ephemeral = false,
    this.autoBurnOnReturn = true,
    this.pendingBurn = false,
    this.armedForBurn = false,
    this.groupTag,
    this.launchKey,
    int? lastActiveMs,
  }) : lastActiveMs = lastActiveMs ?? DateTime.now().millisecondsSinceEpoch;

  factory CloneApp.fromApp(AppInfo a) => CloneApp(
        uid: uidFor(a.packageName, a.userId),
        packageName: a.packageName,
        appName: a.name,
        userId: a.userId,
        version: a.version,
        category: a.category,
        frozen: a.suspended,
        userAdded: true,
      );

  /// 实例 id：第一个分身沿用旧格式 `w:包名`（老数据无需迁移），其余为 `w:包名#userId`。
  static String uidFor(String pkg, [int userId = 0]) => userId <= 0 ? 'w:$pkg' : 'w:$pkg#$userId';

  /// 从实例 id 解析 userId（无 # 后缀 = 0）。
  static int userIdOf(String id) {
    final i = id.lastIndexOf('#');
    if (i < 0) return 0;
    return (int.tryParse(id.substring(i + 1)) ?? 0).clamp(0, 999);
  }

  /// 默认分身的身份。32 位小写十六进制，不使用会复用的 userId。
  static bool isLaunchKey(String value) => RegExp(r'^[0-9a-f]{32}$').hasMatch(value);

  /// 从实例 id 解析包名。
  static String pkgOf(String id) {
    var body = id.startsWith('w:') ? id.substring(2) : id;
    final i = body.lastIndexOf('#');
    if (i >= 0) body = body.substring(0, i);
    return body;
  }

  final String uid;
  final String packageName;

  /// 虚拟引擎用户 id（0 = 该应用的第一个分身）。
  final int userId;
  String appName;
  String version;
  AppCategory category;

  /// 自定义名称（为空则使用应用名）。
  String? customLabel;

  bool fingerprintLock;
  bool passwordLock;

  // 虚拟定位
  bool mockEnabled;
  String mockName;
  double mockLat;
  double mockLng;

  /// `clone`（默认，仅此分身独立生效）| `global`（系统全局模拟位置）。
  String mockScope;

  // 私密空间
  bool isPrivate;

  // 省电：冻结（系统暂停应用）/ 自动冻结（0 = 关闭）
  bool frozen;
  int autoFreezeMin;
  int lastActiveMs;

  /// 仅「添加分身」写入为 true；同步绝不能把系统预装变成用户分身。
  bool userAdded;

  /// 是否对该分身使用单独保存的 Android ID。真正的标识在原生文件里，这里只记开关。
  bool deviceIdIsolated;

  /// 用户把这一份设为默认时写入的标记。空表示没设过。数字 userId 会复用，不能当默认身份。
  String? launchKey;

  /// 无痕临时沙盒标记（阅后即焚：独立标识/防截屏/护盾，返回宿主后可自动彻底焚毁）。
  bool ephemeral;
  bool autoBurnOnReturn;

  /// 运行期状态：已通过启动路径打开，切至后台后 armedForBurn 置 true，返回时触发焚毁（持久化以防进程重启）。
  bool pendingBurn;
  bool armedForBurn;

  /// 用户自定义分组标签（如「工作」「游戏」「小号」），为空表示未分组。
  String? groupTag;

  static String? normalizeGroupTag(String? raw) {
    final trimmed = raw?.trim() ?? '';
    if (trimmed.isEmpty) return null;
    if (trimmed.runes.length <= 12) return trimmed;
    return String.fromCharCodes(trimmed.runes.take(12));
  }

  /// 默认名：第一个分身为应用名，其余为「应用名 分身N」（N = userId + 1）。
  String get defaultName => userId <= 0 ? appName : '$appName 分身${userId + 1}';

  /// 显示名（桌面快捷方式、最近任务、工具箱都用它）。
  String get customName => (customLabel?.trim().isNotEmpty ?? false) ? customLabel!.trim() : defaultName;
  bool get locked => fingerprintLock || passwordLock;

  Map<String, dynamic> toJson() => {
        'uid': uid,
        'pkg': packageName,
        'kind': 'work',
        if (userId > 0) 'u': userId,
        'appName': appName,
        'appVer': version,
        'cat': category.name,
        if (customLabel != null) 'name': customLabel,
        'fp': fingerprintLock,
        'pw': passwordLock,
        'mock': mockEnabled,
        'mockName': mockName,
        'lat': mockLat,
        'lng': mockLng,
        if (mockScope == 'global') 'mockScope': 'global',
        'priv': isPrivate,
        'frozen': frozen,
        'af': autoFreezeMin,
        'last': lastActiveMs,
        'ua': userAdded,
        if (deviceIdIsolated) 'iso': true,
        if (ephemeral) 'eph': true,
        if (!autoBurnOnReturn) 'burnRet': false,
        'grp': ?normalizeGroupTag(groupTag),
        if (launchKey != null && isLaunchKey(launchKey!)) 'lk': launchKey,
      };

  /// 宽容解析。没有包名的旧版“模拟分身”返回 null（迁移时丢弃）。
  static CloneApp? fromJson(Map<String, dynamic> j) {
    T? v<T>(String k) => j[k] is T ? j[k] as T : null;
    double? d(String k) => j[k] is num ? (j[k] as num).toDouble() : null;
    int? i(String k) => j[k] is num ? (j[k] as num).toInt() : null;

    final pkg = v<String>('pkg');
    if (pkg == null || pkg.trim().isEmpty) return null;
    final uid = v<String>('uid');
    final userId = (i('u') ?? (uid == null ? 0 : userIdOf(uid))).clamp(0, 999);
    final lat = d('lat');
    final lng = d('lng');
    final validLoc = lat != null && lng != null && lat.abs() <= 90 && lng.abs() <= 180;
    final name = v<String>('name')?.trim();
    final appName = v<String>('appName')?.trim();
    final lk = v<String>('lk');
    return CloneApp(
      uid: (uid == null || uid.isEmpty) ? uidFor(pkg, userId) : uid,
      packageName: pkg,
      userId: userId,
      appName: (appName == null || appName.isEmpty) ? pkg : appName,
      version: v<String>('appVer') ?? '',
      category: AppCategoryX.parse(j['cat']),
      // 旧版本把“应用名”也存进 name；与应用名相同则视为未自定义
      customLabel: (name == null || name.isEmpty || name == appName) ? null : name,
      fingerprintLock: v<bool>('fp') ?? false,
      passwordLock: v<bool>('pw') ?? false,
      mockEnabled: v<bool>('mock') ?? false,
      mockName: v<String>('mockName') ?? '自定义位置',
      mockLat: validLoc ? lat : 39.908722,
      mockLng: validLoc ? lng : 116.397499,
      mockScope: v<String>('mockScope') == 'global' ? 'global' : 'clone',
      isPrivate: v<bool>('priv') ?? false,
      frozen: v<bool>('frozen') ?? false,
      autoFreezeMin: (i('af') ?? 0).clamp(0, 24 * 60),
      lastActiveMs: i('last'),
      // 缺省 ua：旧数据视为未标记；加载后由 CloneStore 再按预装名单清洗
      userAdded: v<bool>('ua') ?? false,
      deviceIdIsolated: v<bool>('iso') ?? false,
      ephemeral: v<bool>('eph') ?? false,
      autoBurnOnReturn: v<bool>('burnRet') ?? true,
      groupTag: normalizeGroupTag(v<String>('grp')),
      launchKey: lk != null && isLaunchKey(lk) ? lk : null,
    );
  }
}
