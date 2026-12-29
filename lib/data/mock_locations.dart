import '../models/location_models.dart';

class PresetLocation {
  const PresetLocation(
    this.name,
    this.lat,
    this.lng, {
    this.region = '中国',
    this.keywords = '',
  });

  final String name;
  final double lat;
  final double lng;
  final String region;
  final String keywords;

  bool get isChina => region == '中国';
}

/// 预设坐标均采用系统标准 WGS-84（境内占比为主，涵盖全国重点城市及热门地标）。
const presetLocations = <PresetLocation>[
  PresetLocation('北京天安门', 39.908722, 116.397499, keywords: '北京 故宫 东城 beijing'),
  PresetLocation('上海外滩', 31.240018, 121.490317, keywords: '上海 陆家嘴 黄浦 shanghai'),
  PresetLocation('深圳', 22.543096, 114.057865, keywords: '深圳 福田 市民中心 南山 shenzhen'),
  PresetLocation('广州塔', 23.106414, 113.324553, keywords: '广州 天河 珠江新城 guangzhou'),
  PresetLocation('杭州西湖', 30.259244, 120.130791, keywords: '杭州 浙江 西湖 hangzhou'),
  PresetLocation('成都', 30.572815, 104.066801, keywords: '成都 春熙路 天府广场 四川 chengdu'),
  PresetLocation('重庆解放碑', 29.557200, 106.577000, keywords: '重庆 渝中 洪崖洞 chongqing'),
  PresetLocation('武汉光谷', 30.505600, 114.400500, keywords: '武汉 湖北 武昌 wuhan'),
  PresetLocation('南京新街口', 32.041800, 118.784100, keywords: '南京 江苏 nanjing'),
  PresetLocation('西安钟楼', 34.259400, 108.947000, keywords: '西安 陕西 xian'),
  PresetLocation('苏州金鸡湖', 31.317600, 120.706800, keywords: '苏州 园区 江苏 suzhou'),
  PresetLocation('天津之眼', 39.153800, 117.186200, keywords: '天津 tianjin'),
  PresetLocation('长沙五一广场', 28.194500, 112.976500, keywords: '长沙 湖南 changsha'),
  PresetLocation('郑州二七广场', 34.752400, 113.666000, keywords: '郑州 河南 zhengzhou'),
  PresetLocation('青岛五四广场', 36.063700, 120.380100, keywords: '青岛 山东 qingdao'),
  PresetLocation('厦门鼓浪屿', 24.444600, 118.067200, keywords: '厦门 福建 xiamen'),
  PresetLocation('大连星海广场', 38.882500, 121.588100, keywords: '大连 辽宁 dalian'),
  PresetLocation('沈阳中街', 41.799500, 123.457000, keywords: '沈阳 辽宁 shenyang'),
  PresetLocation('哈尔滨中央大街', 45.774500, 126.620300, keywords: '哈尔滨 黑龙江 harbin'),
  PresetLocation('合肥政务区', 31.820600, 117.227200, keywords: '合肥 安徽 hefei'),
  PresetLocation('福州三坊七巷', 26.086100, 119.296600, keywords: '福州 福建 fuzhou'),
  PresetLocation('昆明滇池', 24.956200, 102.660600, keywords: '昆明 云南 kunming'),
  PresetLocation('济南泉城广场', 36.661500, 117.020900, keywords: '济南 山东 jinan'),
  PresetLocation('南宁青秀山', 22.793200, 108.393500, keywords: '南宁 广西 nanning'),
  PresetLocation('贵阳甲秀楼', 26.571800, 106.719200, keywords: '贵阳 贵州 guiyang'),
  PresetLocation('海口骑楼老街', 20.044200, 110.342200, keywords: '海口 海南 haikou'),
  PresetLocation('香港', 22.279693, 114.162281, keywords: '香港 中环 维多利亚港 hongkong'),
  PresetLocation('澳门大三巴', 22.197600, 113.540800, keywords: '澳门 macau'),
  PresetLocation('台北101', 25.033964, 121.564468, keywords: '台北 台湾 taipei'),
  PresetLocation('东京', 35.681236, 139.767125, region: '海外', keywords: '日本 tokyo'),
  PresetLocation('首尔', 37.566535, 126.977969, region: '海外', keywords: '韩国 seoul'),
  PresetLocation('新加坡', 1.283404, 103.860727, region: '海外', keywords: 'singapore'),
  PresetLocation('伦敦', 51.507351, -0.127758, region: '海外', keywords: '英国 london'),
  PresetLocation('巴黎', 48.858370, 2.294481, region: '海外', keywords: '法国 paris'),
  PresetLocation('纽约', 40.758896, -73.985130, region: '海外', keywords: '美国 new york'),
  PresetLocation('旧金山', 37.774929, -122.419416, region: '海外', keywords: '美国 硅谷 san francisco'),
];

List<PresetLocation> get chinaPresetLocations =>
    presetLocations.where((p) => p.isChina).toList(growable: false);

List<PresetLocation> get overseasPresetLocations =>
    presetLocations.where((p) => !p.isChina).toList(growable: false);

/// 按名称、区域或关键词离线检索预设地点（优先返回中国境内结果）。
List<PresetLocation> searchPresetLocations(String query) {
  final q = query.trim().toLowerCase();
  if (q.isEmpty) return chinaPresetLocations;
  return presetLocations.where((p) {
    return p.name.toLowerCase().contains(q) ||
        p.keywords.toLowerCase().contains(q) ||
        p.region.toLowerCase().contains(q);
  }).toList(growable: false);
}

/// 离线无反地理编码服务时，查找最近的已知城市地标用于友好显示。
PresetLocation? nearestPresetLocation(double lat, double lng, {double maxKm = 50}) {
  PresetLocation? best;
  var bestMeters = maxKm * 1000.0;
  final target = GeoPoint(lat, lng);
  for (final p in presetLocations) {
    final d = RouteMath.distance(target, GeoPoint(p.lat, p.lng));
    if (d < bestMeters) {
      bestMeters = d;
      best = p;
    }
  }
  return best;
}

/// 内置预设路线（只读，不进入备份）。
List<MockRoute> presetRoutes() => [
      MockRoute(id: 'preset:bund', name: '外滩漫步', points: const [
        GeoPoint(31.2450, 121.4905),
        GeoPoint(31.2405, 121.4903),
        GeoPoint(31.2365, 121.4875),
        GeoPoint(31.2325, 121.4855),
      ]),
      MockRoute(id: 'preset:westlake', name: '西湖环湖骑行', loop: true, speed: SpeedMode.bike, points: const [
        GeoPoint(30.2593, 120.1308),
        GeoPoint(30.2470, 120.1450),
        GeoPoint(30.2400, 120.1500),
        GeoPoint(30.2290, 120.1440),
        GeoPoint(30.2405, 120.1265),
      ]),
      MockRoute(id: 'preset:changan', name: '长安街驾车', speed: SpeedMode.drive, points: const [
        GeoPoint(39.9087, 116.3500),
        GeoPoint(39.9087, 116.3975),
        GeoPoint(39.9087, 116.4500),
      ]),
    ];
