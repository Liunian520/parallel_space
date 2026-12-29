import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:http/http.dart' as http;
import 'package:provider/provider.dart';

import '../models/campus_models.dart';
import '../models/location_models.dart';
import '../services/campus_search_service.dart';
import '../services/clone_actions.dart' show showGlassSnack;
import '../services/native_bridge.dart';
import '../state/location_store.dart';
import 'glass.dart';

/// 打开「高校教室定位与共建分布」底部面板，选中或保存后返回对应的 [CampusClassroom]。
Future<CampusClassroom?> showCampusClassroomSheet(
  BuildContext context, {
  required GeoPoint currentPoint,
  required double currentAltitude,
  http.Client? httpClient,
}) =>
    showModalBottomSheet<CampusClassroom>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (_) => CampusClassroomSheet(
        currentPoint: currentPoint,
        currentAltitude: currentAltitude,
        httpClient: httpClient,
      ),
    );

/// 类小区「学校 → 楼栋 → 单元/楼层/方位 → 教室号」选点与分享面板。
class CampusClassroomSheet extends StatefulWidget {
  const CampusClassroomSheet({
    super.key,
    required this.currentPoint,
    required this.currentAltitude,
    this.httpClient,
  });

  final GeoPoint currentPoint;
  final double currentAltitude;
  final http.Client? httpClient;

  @override
  State<CampusClassroomSheet> createState() => _CampusClassroomSheetState();
}

class _CampusClassroomSheetState extends State<CampusClassroomSheet> {
  final _searchCtrl = TextEditingController();
  final _localFilterCtrl = TextEditingController();
  final _importCtrl = TextEditingController();
  final _cloudSchoolCtrl = TextEditingController();

  int _tab = 0; // 0=搜高校楼栋 1=我的教室 2=分享与共建
  bool _searchingUni = false;
  bool _loadingBldg = false;
  bool _cloudBusy = false;

  bool _uniFromCache = false;
  String? _uniWarning;
  String? _uniError;
  List<CampusPoi> _universities = const [];

  CampusPoi? _selectedUni;
  String _bldgSource = 'none';
  bool _bldgFromCache = false;
  String? _bldgWarning;
  String? _bldgError;
  List<CampusPoi> _buildings = const [];
  String _bldgCategory = '全部';

  String? _exportSchool;
  int _uniSeq = 0;
  int _bldgSeq = 0;

  @override
  void dispose() {
    _searchCtrl.dispose();
    _localFilterCtrl.dispose();
    _importCtrl.dispose();
    _cloudSchoolCtrl.dispose();
    super.dispose();
  }

  String _activeSourceLabel(LocationStore loc) {
    if (loc.hasCampusProxy) return '代理服务';
    if (loc.hasAmapWebKey) return '高德 Web';
    return 'OSM 免费';
  }

  String _formatSourceLabel(String src) => switch (src) {
        'amap' => '高德数据',
        'proxy' => '代理数据',
        'osm' => 'OSM 数据',
        'cache' => '本地缓存',
        _ => '',
      };

  Future<void> _searchUniversities({bool forceRefresh = false}) async {
    final q = _searchCtrl.text.trim();
    if (q.isEmpty) {
      showGlassSnack(context, '请先输入高校或校区名称');
      return;
    }
    final loc = context.read<LocationStore>();
    final seq = ++_uniSeq;
    _bldgSeq++;
    setState(() {
      _searchingUni = true;
      _loadingBldg = false;
      _selectedUni = null;
      _buildings = const [];
      _uniWarning = null;
      _uniError = null;
    });

    final res = await CampusSearchService.searchUniversities(
      q,
      amapWebKey: loc.amapWebKey,
      proxyBaseUrl: loc.campusProxyBaseUrl,
      forceRefresh: forceRefresh,
      client: widget.httpClient,
      readCache: loc.getCachedCampusQuery,
      writeCache: loc.putCachedCampusQuery,
    );
    if (!mounted || seq != _uniSeq) return;
    setState(() {
      _searchingUni = false;
      _universities = res.items;
      _uniFromCache = res.fromCache;
      _uniWarning = res.warning;
      _uniError = res.error;
    });
  }

  Future<void> _selectUniversity(CampusPoi uni, {bool forceRefresh = false}) async {
    final loc = context.read<LocationStore>();
    final seq = ++_bldgSeq;
    setState(() {
      _selectedUni = uni;
      _loadingBldg = true;
      _bldgCategory = '全部';
      _bldgWarning = null;
      _bldgError = null;
      if (_cloudSchoolCtrl.text.trim().isEmpty) {
        _cloudSchoolCtrl.text = uni.school.isNotEmpty ? uni.school : uni.name;
      }
    });

    final res = await CampusSearchService.fetchCampusBuildings(
      uni,
      amapWebKey: loc.amapWebKey,
      proxyBaseUrl: loc.campusProxyBaseUrl,
      forceRefresh: forceRefresh,
      client: widget.httpClient,
      readCache: loc.getCachedCampusQuery,
      writeCache: loc.putCachedCampusQuery,
    );
    if (!mounted || seq != _bldgSeq) return;
    setState(() {
      _loadingBldg = false;
      _buildings = res.items;
      _bldgSource = res.source;
      _bldgFromCache = res.fromCache;
      _bldgWarning = res.warning;
      _bldgError = res.error;
    });
  }

  Future<void> _openDataSourceDialog() async {
    final loc = context.read<LocationStore>();
    final res = await showDialog<({String key, String proxy})>(
      context: context,
      builder: (_) => _DataSourceDialog(
        initialKey: loc.amapWebKey,
        initialProxy: loc.campusProxyBaseUrl,
        cacheCount: loc.campusCacheCount,
        onClearCache: () {
          loc.clearCampusCache();
          showGlassSnack(context, '已清空本地 30 天高校搜索缓存');
        },
      ),
    );
    if (res != null && mounted) {
      loc.updateCampusConfig(amapWebKey: res.key, campusProxyBaseUrl: res.proxy);
      showGlassSnack(context, '已更新高校检索数据源配置');
    }
  }

  Future<void> _openRoomDetailDialog({
    required String initialSchool,
    required String initialBuilding,
    required GeoPoint basePoint,
    bool editablePlace = false,
  }) async {
    final loc = context.read<LocationStore>();
    final res = await showDialog<({CampusClassroom draft, bool save, double groundAltitude})>(
      context: context,
      builder: (_) => _RoomDetailDialog(
        initialSchool: initialSchool,
        initialBuilding: initialBuilding,
        basePoint: basePoint,
        groundAltitude: widget.currentAltitude,
        editablePlace: editablePlace,
      ),
    );
    if (res == null || !mounted) return;
    if ((res.groundAltitude - loc.campusGroundAltitude).abs() > 0.05) {
      loc.updateCampusConfig(campusGroundAltitude: res.groundAltitude);
    }
    final chosen = res.save ? loc.saveClassroom(res.draft) : res.draft;
    Navigator.pop(context, chosen);
  }

  Future<void> _confirmClearSchool(LocationStore loc, String school, int count) async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('清空本校教室'),
        content: Text('确定删除「$school」的全部 $count 间教室记录吗？此操作不可撤销。'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('取消')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('确定删除')),
        ],
      ),
    );
    if (ok == true && mounted) {
      loc.removeCampusSchool(school);
      showGlassSnack(context, '已清空「$school」的全部教室记录');
    }
  }

  List<CampusClassroom> _itemsForExport(LocationStore loc) {
    final all = loc.classrooms;
    if (_exportSchool == null || _exportSchool!.isEmpty) return all;
    return [
      for (final c in all)
        if (c.school == _exportSchool) c,
    ];
  }

  Future<void> _copyShareCode(LocationStore loc) async {
    final items = _itemsForExport(loc);
    if (items.isEmpty) {
      showGlassSnack(context, '暂无可导出的高校教室记录');
      return;
    }
    final code = CampusShareCodec.encodeShareCode(items, school: _exportSchool);
    await Clipboard.setData(ClipboardData(text: code));
    if (mounted) showGlassSnack(context, '已复制 ${items.length} 条教室分享码，可直接发给同学导入');
  }

  Future<void> _saveShareFile(LocationStore loc, {required bool share}) async {
    final items = _itemsForExport(loc);
    if (items.isEmpty) {
      showGlassSnack(context, '暂无可导出的高校教室记录');
      return;
    }
    final content = CampusShareCodec.encodeJson(items, school: _exportSchool);
    final filename = 'campus_classrooms.aeclass.json';
    final res = share
        ? await NativeBridge.shareFile(filename, content, mimeType: 'application/json')
        : await NativeBridge.saveFile(filename, content, mimeType: 'application/json');
    if (!mounted) return;
    if (res == 'ok' || res == 'saved') {
      showGlassSnack(context, share ? '已打开系统分享' : '已保存教室分布文件 $filename');
    } else if (res != 'cancelled') {
      showGlassSnack(context, '导出未能完成：$res');
    }
  }

  Future<void> _importFromText(LocationStore loc, String raw) async {
    final parsed = CampusShareCodec.decode(raw);
    if (parsed.error != null) {
      showGlassSnack(context, parsed.error!);
      return;
    }
    final n = loc.importClassrooms(parsed.items);
    _importCtrl.clear();
    if (mounted) {
      showGlassSnack(context, '已成功导入 $n 条高校教室记录');
      setState(() => _tab = 1);
    }
  }

  Future<void> _importFromFile(LocationStore loc) async {
    final raw = await NativeBridge.openFile(mimeTypes: const ['application/json', 'text/plain', '*/*']);
    if (!mounted || raw == null || raw.trim().isEmpty) return;
    await _importFromText(loc, raw);
  }

  Future<void> _pullCloud(LocationStore loc) async {
    final school = _cloudSchoolCtrl.text.trim();
    if (school.isEmpty) {
      showGlassSnack(context, '请先填写要拉取的学校名称');
      return;
    }
    setState(() => _cloudBusy = true);
    final res = await CampusSearchService.fetchCloudClassrooms(
      proxyBaseUrl: loc.campusProxyBaseUrl,
      school: school,
      client: widget.httpClient,
    );
    if (!mounted) return;
    setState(() => _cloudBusy = false);
    if (res.error != null) {
      showGlassSnack(context, res.error!);
      return;
    }
    final n = loc.importClassrooms(res.items);
    showGlassSnack(context, '已从云端拉取并更新 $n 条「$school」教室记录');
  }

  Future<void> _pushCloud(LocationStore loc) async {
    final school = _cloudSchoolCtrl.text.trim();
    if (school.isEmpty) {
      showGlassSnack(context, '请先填写要上传共建的学校名称');
      return;
    }
    final items = loc.classrooms.where((c) => c.school == school).toList(growable: false);
    if (items.isEmpty) {
      showGlassSnack(context, '「我的教室」里还没有「$school」的记录');
      return;
    }
    setState(() => _cloudBusy = true);
    final res = await CampusSearchService.uploadCloudClassrooms(
      proxyBaseUrl: loc.campusProxyBaseUrl,
      school: school,
      items: items,
      client: widget.httpClient,
    );
    if (!mounted) return;
    setState(() => _cloudBusy = false);
    if (!res.ok) {
      showGlassSnack(context, res.error ?? '云端上传失败');
      return;
    }
    showGlassSnack(context, '已上传 ${res.accepted} 条「$school」教室分布参与同校共建');
  }

  @override
  Widget build(BuildContext context) {
    final loc = context.watch<LocationStore>();
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;

    return GlassSheet(
      padding: const EdgeInsets.fromLTRB(18, 16, 18, 20),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            children: [
              Icon(Icons.school_rounded, color: s.primary, size: 22),
              const SizedBox(width: 8),
              Expanded(
                child: Text(
                  '高校教室定位',
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800),
                ),
              ),
              TextButton.icon(
                onPressed: _openDataSourceDialog,
                style: TextButton.styleFrom(visualDensity: VisualDensity.compact),
                icon: const Icon(Icons.tune_rounded, size: 16),
                label: Text(_activeSourceLabel(loc)),
              ),
            ],
          ),
          const SizedBox(height: 6),
          Wrap(
            spacing: 6,
            runSpacing: 6,
            children: [
              ChoiceChip(
                label: const Text('搜高校楼栋'),
                selected: _tab == 0,
                showCheckmark: false,
                visualDensity: VisualDensity.compact,
                onSelected: (_) => setState(() => _tab = 0),
              ),
              ChoiceChip(
                label: Text('我的教室（${loc.classrooms.length}）'),
                selected: _tab == 1,
                showCheckmark: false,
                visualDensity: VisualDensity.compact,
                onSelected: (_) => setState(() => _tab = 1),
              ),
              ChoiceChip(
                label: const Text('分享与共建'),
                selected: _tab == 2,
                showCheckmark: false,
                visualDensity: VisualDensity.compact,
                onSelected: (_) => setState(() => _tab = 2),
              ),
            ],
          ),
          const SizedBox(height: 12),
          if (_tab == 0)
            _buildSearchTab(loc, s, tt)
          else if (_tab == 1)
            _buildVaultTab(loc, s, tt)
          else
            _buildShareTab(loc, s, tt),
        ],
      ),
    );
  }

  Widget _buildSearchTab(LocationStore loc, ColorScheme s, TextTheme tt) {
    final filteredBuildings = _bldgCategory == '全部'
        ? _buildings
        : [
            for (final b in _buildings)
              if (b.category == _bldgCategory) b,
          ];

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (!loc.hasAmapWebKey && !loc.hasCampusProxy)
          Container(
            width: double.infinity,
            margin: const EdgeInsets.only(bottom: 10),
            padding: const EdgeInsets.all(10),
            decoration: BoxDecoration(
              color: s.secondaryContainer.withValues(alpha: 0.45),
              borderRadius: BorderRadius.circular(12),
            ),
            child: Text(
              '当前使用免费开源 OSM 检索；点击右上角可配置高德 Web服务 Key，获取更全国内高校教学楼并自动缓存 30 天。',
              style: tt.bodySmall?.copyWith(color: s.onSecondaryContainer),
            ),
          ),
        Row(
          children: [
            Expanded(
              child: TextField(
                controller: _searchCtrl,
                textInputAction: TextInputAction.search,
                onSubmitted: (_) => _searchUniversities(),
                decoration: const InputDecoration(
                  hintText: '输入高校或校区名，如：清华大学',
                  isDense: true,
                  prefixIcon: Icon(Icons.search_rounded, size: 20),
                ),
              ),
            ),
            const SizedBox(width: 8),
            FilledButton(
              onPressed: _searchingUni ? null : () => _searchUniversities(),
              child: _searchingUni
                  ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                  : const Text('搜索'),
            ),
          ],
        ),
        if ((_selectedUni == null ? _uniWarning : _bldgWarning) != null) ...[
          const SizedBox(height: 8),
          Container(
            width: double.infinity,
            padding: const EdgeInsets.all(10),
            decoration: BoxDecoration(
              color: s.tertiaryContainer.withValues(alpha: 0.55),
              borderRadius: BorderRadius.circular(12),
            ),
            child: Text(
              (_selectedUni == null ? _uniWarning : _bldgWarning)!,
              style: tt.bodySmall?.copyWith(color: s.onTertiaryContainer),
            ),
          ),
        ],
        if (_selectedUni == null) ...[
          if (_uniFromCache) ...[
            const SizedBox(height: 6),
            Row(
              children: [
                Icon(Icons.bolt_rounded, size: 15, color: s.primary),
                const SizedBox(width: 4),
                Expanded(
                  child: Text('已命中 30 天本地缓存（本次 0 额度消耗）', style: tt.labelSmall?.copyWith(color: s.primary)),
                ),
                TextButton(
                  onPressed: () => _searchUniversities(forceRefresh: true),
                  child: const Text('刷新'),
                ),
              ],
            ),
          ],
          if (_uniError != null) ...[
            const SizedBox(height: 10),
            Text(_uniError!, style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant)),
          ],
          const SizedBox(height: 8),
          for (final u in _universities)
            Padding(
              padding: const EdgeInsets.only(bottom: 6),
              child: Material(
                color: s.surfaceContainerHigh.withValues(alpha: 0.65),
                borderRadius: BorderRadius.circular(14),
                child: ListTile(
                  dense: true,
                  leading: Icon(Icons.account_balance_rounded, size: 20, color: s.primary),
                  title: Text(u.name, maxLines: 1, overflow: TextOverflow.ellipsis),
                  subtitle: u.address.isEmpty ? null : Text(u.address, maxLines: 1, overflow: TextOverflow.ellipsis),
                  trailing: const Icon(Icons.chevron_right_rounded),
                  onTap: () => _selectUniversity(u),
                ),
              ),
            ),
          if (_universities.isEmpty && !_searchingUni && _uniError == null) ...[
            const SizedBox(height: 8),
            OutlinedButton.icon(
              onPressed: () => _openRoomDetailDialog(
                initialSchool: _searchCtrl.text.trim(),
                initialBuilding: '',
                basePoint: widget.currentPoint,
                editablePlace: true,
              ),
              icon: const Icon(Icons.add_location_alt_outlined, size: 18),
              label: const Text('直接用当前地图位置添加教室'),
            ),
          ],
        ] else ...[
          const SizedBox(height: 8),
          Row(
            children: [
              TextButton.icon(
                onPressed: () {
                  _bldgSeq++;
                  setState(() {
                    _loadingBldg = false;
                    _selectedUni = null;
                    _buildings = const [];
                  });
                },
                style: TextButton.styleFrom(visualDensity: VisualDensity.compact),
                icon: const Icon(Icons.arrow_back_rounded, size: 16),
                label: const Text('换校'),
              ),
              const SizedBox(width: 4),
              Expanded(
                child: Text(
                  _selectedUni!.name,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w700),
                ),
              ),
              if (!_loadingBldg && _bldgFromCache)
                TextButton(
                  onPressed: () => _selectUniversity(_selectedUni!, forceRefresh: true),
                  child: const Text('刷新缓存'),
                )
              else if (!_loadingBldg && _formatSourceLabel(_bldgSource).isNotEmpty)
                Text(_formatSourceLabel(_bldgSource), style: tt.labelSmall),
            ],
          ),
          if (_loadingBldg)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 20),
              child: Center(child: CircularProgressIndicator(strokeWidth: 2.5)),
            )
          else ...[
            if (_buildings.isNotEmpty) ...[
              Wrap(
                spacing: 6,
                runSpacing: 4,
                children: [
                  for (final cat in CampusBuildingCategory.filters)
                    ChoiceChip(
                      label: Text(cat),
                      selected: _bldgCategory == cat,
                      showCheckmark: false,
                      visualDensity: VisualDensity.compact,
                      onSelected: (_) => setState(() => _bldgCategory = cat),
                    ),
                ],
              ),
              const SizedBox(height: 8),
              for (final b in filteredBuildings)
                Padding(
                  padding: const EdgeInsets.only(bottom: 6),
                  child: Material(
                    color: s.surfaceContainerHigh.withValues(alpha: 0.65),
                    borderRadius: BorderRadius.circular(14),
                    child: ListTile(
                      dense: true,
                      leading: Icon(Icons.apartment_rounded, size: 20, color: s.primary),
                      title: Text(b.name, maxLines: 1, overflow: TextOverflow.ellipsis),
                      subtitle: Text(
                        b.address.isEmpty ? b.category : '${b.category} · ${b.address}',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                      ),
                      trailing: const Icon(Icons.meeting_room_outlined, size: 18),
                      onTap: () => _openRoomDetailDialog(
                        initialSchool: b.school.isNotEmpty ? b.school : _selectedUni!.name,
                        initialBuilding: b.name,
                        basePoint: b.point,
                      ),
                    ),
                  ),
                ),
            ] else if (_bldgError != null)
              Padding(
                padding: const EdgeInsets.symmetric(vertical: 6),
                child: Text(_bldgError!, style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant)),
              ),
            const SizedBox(height: 6),
            OutlinedButton.icon(
              onPressed: () => _openRoomDetailDialog(
                initialSchool: _selectedUni!.name,
                initialBuilding: '',
                basePoint: _selectedUni!.point,
                editablePlace: true,
              ),
              icon: const Icon(Icons.add_rounded, size: 18),
              label: const Text('手动补录本校教学楼与教室'),
            ),
          ],
        ],
      ],
    );
  }

  Widget _buildVaultTab(LocationStore loc, ColorScheme s, TextTheme tt) {
    final kw = _localFilterCtrl.text.trim().toLowerCase();
    final tree = loc.classroomsTree;
    final visibleSchools = <String, Map<String, List<CampusClassroom>>>{};
    for (final sc in tree.entries) {
      final matchingBuildings = <String, List<CampusClassroom>>{};
      for (final b in sc.value.entries) {
        final list = [
          for (final c in b.value)
            if (kw.isEmpty ||
                c.school.toLowerCase().contains(kw) ||
                c.building.toLowerCase().contains(kw) ||
                c.unit.toLowerCase().contains(kw) ||
                c.room.toLowerCase().contains(kw) ||
                formatFloorLabel(c.floor).toLowerCase().contains(kw))
              c,
        ];
        if (list.isNotEmpty) matchingBuildings[b.key] = list;
      }
      if (matchingBuildings.isNotEmpty) visibleSchools[sc.key] = matchingBuildings;
    }

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Wrap(
          spacing: 8,
          runSpacing: 6,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            FilledButton.tonalIcon(
              onPressed: () => _openRoomDetailDialog(
                initialSchool: _selectedUni?.name ?? '',
                initialBuilding: '',
                basePoint: widget.currentPoint,
                editablePlace: true,
              ),
              icon: const Icon(Icons.add_location_alt_rounded, size: 18),
              label: const Text('用当前地图点新建教室'),
            ),
          ],
        ),
        const SizedBox(height: 8),
        TextField(
          controller: _localFilterCtrl,
          onChanged: (_) => setState(() {}),
          decoration: const InputDecoration(
            hintText: '筛选学校、教学楼、楼层或教室号',
            isDense: true,
            prefixIcon: Icon(Icons.filter_list_rounded, size: 20),
          ),
        ),
        const SizedBox(height: 10),
        if (visibleSchools.isEmpty)
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 14),
            child: Text(
              loc.classrooms.isEmpty
                  ? '还没有保存高校教室。可以在「搜高校楼栋」中点选教学楼，或直接用当前地图点新建，也可以在「分享与共建」导入同学分享的教室分布。'
                  : '没有匹配「${_localFilterCtrl.text.trim()}」的教室记录。',
              style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
            ),
          )
        else
          for (final sc in visibleSchools.entries) ...[
            Builder(
              builder: (_) {
                final schoolRoomCount = sc.value.values.fold<int>(0, (sum, list) => sum + list.length);
                return Container(
                  width: double.infinity,
                  margin: const EdgeInsets.only(bottom: 10),
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: s.surfaceContainerHigh.withValues(alpha: 0.58),
                    borderRadius: BorderRadius.circular(16),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Row(
                        children: [
                          Icon(Icons.account_balance_rounded, size: 18, color: s.primary),
                          const SizedBox(width: 6),
                          Expanded(
                            child: Text(
                              sc.key,
                              maxLines: 1,
                              overflow: TextOverflow.ellipsis,
                              style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w800),
                            ),
                          ),
                          IconButton(
                            tooltip: '分享本校',
                            visualDensity: VisualDensity.compact,
                            onPressed: () => setState(() {
                              _exportSchool = sc.key;
                              _cloudSchoolCtrl.text = sc.key;
                              _tab = 2;
                            }),
                            icon: const Icon(Icons.ios_share_rounded, size: 18),
                          ),
                          IconButton(
                            tooltip: '清空本校',
                            visualDensity: VisualDensity.compact,
                            onPressed: () => _confirmClearSchool(loc, sc.key, schoolRoomCount),
                            icon: Icon(Icons.delete_sweep_outlined, size: 18, color: s.error),
                          ),
                        ],
                      ),
                      for (final bldg in sc.value.entries) ...[
                        const SizedBox(height: 6),
                        Text(
                          bldg.key,
                          style: tt.labelLarge?.copyWith(color: s.primary, fontWeight: FontWeight.w700),
                        ),
                        const SizedBox(height: 4),
                        for (final c in bldg.value)
                          Row(
                            children: [
                              Expanded(
                                child: InkWell(
                                  borderRadius: BorderRadius.circular(10),
                                  onTap: () => Navigator.pop(context, c),
                                  child: Padding(
                                    padding: const EdgeInsets.symmetric(vertical: 6, horizontal: 6),
                                    child: Text(
                                      '${c.unit.isNotEmpty ? '${c.unit} · ' : ''}${formatFloorLabel(c.floor)} ${c.room}（${c.wing.label} · ${c.altitude.toStringAsFixed(0)}m）',
                                      maxLines: 2,
                                      overflow: TextOverflow.ellipsis,
                                      style: tt.bodyMedium,
                                    ),
                                  ),
                                ),
                              ),
                              IconButton(
                                tooltip: '删除教室',
                                visualDensity: VisualDensity.compact,
                                onPressed: () => loc.removeClassroom(c.id),
                                icon: const Icon(Icons.close_rounded, size: 17),
                              ),
                            ],
                          ),
                      ],
                    ],
                  ),
                );
              },
            ),
          ],
      ],
    );
  }

  Widget _buildShareTab(LocationStore loc, ColorScheme s, TextTheme tt) {
    final schools = loc.classroomsTree.keys.toList(growable: false);
    final selectedSchool = (_exportSchool != null && schools.contains(_exportSchool)) ? _exportSchool : null;

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text('导出或分享给同校同学', style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w800)),
        const SizedBox(height: 6),
        DropdownButtonFormField<String?>(
          key: ValueKey('export_${selectedSchool ?? 'all'}_${schools.length}'),
          initialValue: selectedSchool,
          decoration: const InputDecoration(labelText: '导出范围', isDense: true),
          items: [
            DropdownMenuItem<String?>(value: null, child: Text('全部学校（共 ${loc.classrooms.length} 间）')),
            for (final sc in schools) DropdownMenuItem<String?>(value: sc, child: Text(sc)),
          ],
          onChanged: (v) => setState(() => _exportSchool = v),
        ),
        const SizedBox(height: 8),
        Wrap(
          spacing: 8,
          runSpacing: 6,
          children: [
            FilledButton.tonalIcon(
              onPressed: () => _copyShareCode(loc),
              icon: const Icon(Icons.copy_all_rounded, size: 17),
              label: const Text('复制分享码'),
            ),
            OutlinedButton.icon(
              onPressed: () => _saveShareFile(loc, share: false),
              icon: const Icon(Icons.save_alt_rounded, size: 17),
              label: const Text('保存文件'),
            ),
            OutlinedButton.icon(
              onPressed: () => _saveShareFile(loc, share: true),
              icon: const Icon(Icons.share_rounded, size: 17),
              label: const Text('分享文件'),
            ),
          ],
        ),
        const SizedBox(height: 14),
        Text('导入教室分布', style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w800)),
        const SizedBox(height: 6),
        TextField(
          controller: _importCtrl,
          maxLines: 3,
          decoration: const InputDecoration(
            labelText: '粘贴分享码或 JSON 内容',
            hintText: '支持 AECLASS1: 分享码或 .aeclass.json 文件内容',
          ),
        ),
        const SizedBox(height: 8),
        Wrap(
          spacing: 8,
          runSpacing: 6,
          children: [
            FilledButton(
              onPressed: () => _importFromText(loc, _importCtrl.text),
              child: const Text('解析并导入'),
            ),
            OutlinedButton.icon(
              onPressed: () => _importFromFile(loc),
              icon: const Icon(Icons.folder_open_rounded, size: 17),
              label: const Text('从文件导入'),
            ),
          ],
        ),
        const SizedBox(height: 14),
        Text('云端同校共建（预留通道）', style: tt.titleSmall?.copyWith(fontWeight: FontWeight.w800)),
        const SizedBox(height: 4),
        Text(
          loc.hasCampusProxy
              ? '当前共建服务：${loc.campusProxyBaseUrl}'
              : '未配置云端代理/共建地址，点右上角「数据源」填写后即可拉取或上传同校教室分布。',
          style: tt.bodySmall?.copyWith(color: s.onSurfaceVariant),
        ),
        const SizedBox(height: 8),
        TextField(
          controller: _cloudSchoolCtrl,
          decoration: const InputDecoration(labelText: '共建学校名称', isDense: true),
        ),
        const SizedBox(height: 8),
        Wrap(
          spacing: 8,
          runSpacing: 6,
          children: [
            OutlinedButton.icon(
              onPressed: _cloudBusy ? null : () => _pullCloud(loc),
              icon: const Icon(Icons.cloud_download_outlined, size: 17),
              label: const Text('从云端拉取'),
            ),
            FilledButton.tonalIcon(
              onPressed: _cloudBusy ? null : () => _pushCloud(loc),
              icon: const Icon(Icons.cloud_upload_outlined, size: 17),
              label: const Text('上传本校共建'),
            ),
          ],
        ),
      ],
    );
  }
}

class _DataSourceDialog extends StatefulWidget {
  const _DataSourceDialog({
    required this.initialKey,
    required this.initialProxy,
    required this.cacheCount,
    required this.onClearCache,
  });

  final String initialKey;
  final String initialProxy;
  final int cacheCount;
  final VoidCallback onClearCache;

  @override
  State<_DataSourceDialog> createState() => _DataSourceDialogState();
}

class _DataSourceDialogState extends State<_DataSourceDialog> {
  late final _keyCtrl = TextEditingController(text: widget.initialKey);
  late final _proxyCtrl = TextEditingController(text: widget.initialProxy);
  late bool _obscureKey = widget.initialKey.isNotEmpty;
  late int _cacheCount = widget.cacheCount;

  @override
  void dispose() {
    _keyCtrl.dispose();
    _proxyCtrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('高校检索数据源与配额'),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              '个人高德 Web服务 Key 基础搜索免费额度约 5,000 次/月（3 QPS）。本工具仅在点击搜索时请求，并自动本地缓存 30 天，超限或未填 Key 时自动切换免费的 OpenStreetMap 检索。',
              style: Theme.of(context).textTheme.bodySmall,
            ),
            const SizedBox(height: 12),
            TextField(
              controller: _keyCtrl,
              obscureText: _obscureKey,
              decoration: InputDecoration(
                labelText: '高德 Web服务 Key（仅存本机，可留空）',
                hintText: '请在高德控制台创建「Web服务」类型 Key',
                suffixIcon: IconButton(
                  tooltip: _obscureKey ? '显示' : '隐藏',
                  icon: Icon(_obscureKey ? Icons.visibility_outlined : Icons.visibility_off_outlined),
                  onPressed: () => setState(() => _obscureKey = !_obscureKey),
                ),
              ),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: _proxyCtrl,
              decoration: const InputDecoration(
                labelText: '服务端代理 / 同校共建地址（可选）',
                hintText: '例：https://app.liunianai.cn',
              ),
            ),
            const SizedBox(height: 10),
            OutlinedButton.icon(
              onPressed: () {
                widget.onClearCache();
                setState(() => _cacheCount = 0);
              },
              icon: const Icon(Icons.cleaning_services_outlined, size: 17),
              label: Text('清空 30 天搜索缓存（当前 $_cacheCount 条）'),
            ),
          ],
        ),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context), child: const Text('取消')),
        FilledButton(
          onPressed: () => Navigator.pop(
            context,
            (key: _keyCtrl.text.trim(), proxy: _proxyCtrl.text.trim()),
          ),
          child: const Text('保存配置'),
        ),
      ],
    );
  }
}

class _RoomDetailDialog extends StatefulWidget {
  const _RoomDetailDialog({
    required this.initialSchool,
    required this.initialBuilding,
    required this.basePoint,
    required this.groundAltitude,
    required this.editablePlace,
  });

  final String initialSchool;
  final String initialBuilding;
  final GeoPoint basePoint;
  final double groundAltitude;
  final bool editablePlace;

  @override
  State<_RoomDetailDialog> createState() => _RoomDetailDialogState();
}

class _RoomDetailDialogState extends State<_RoomDetailDialog> {
  static String _formatAltInput(double v) =>
      (v - v.roundToDouble()).abs() < 0.05 ? v.round().toString() : v.toStringAsFixed(1);

  late final _schoolCtrl = TextEditingController(text: widget.initialSchool);
  late final _buildingCtrl = TextEditingController(text: widget.initialBuilding);
  late final _groundCtrl = TextEditingController(text: _formatAltInput(widget.groundAltitude));
  final _unitCtrl = TextEditingController();
  final _roomCtrl = TextEditingController();
  final _noteCtrl = TextEditingController();
  int _floor = 1;
  BuildingWing _wing = BuildingWing.center;
  String? _errMsg;

  double get _effectiveGroundAltitude {
    final parsed = double.tryParse(_groundCtrl.text.trim());
    if (parsed == null || !parsed.isFinite) return widget.groundAltitude;
    return parsed.clamp(-100.0, 5000.0);
  }

  @override
  void dispose() {
    _schoolCtrl.dispose();
    _buildingCtrl.dispose();
    _groundCtrl.dispose();
    _unitCtrl.dispose();
    _roomCtrl.dispose();
    _noteCtrl.dispose();
    super.dispose();
  }

  CampusClassroom _buildDraft({required bool requireRoom}) {
    final school = _schoolCtrl.text.trim().isEmpty ? '我的高校' : _schoolCtrl.text.trim();
    final building = _buildingCtrl.text.trim().isEmpty ? '校园选点' : _buildingCtrl.text.trim();
    final rawRoom = _roomCtrl.text.trim();
    final roomName = rawRoom.isNotEmpty ? rawRoom : (requireRoom ? '' : '${formatFloorLabel(_floor)} 教室');
    final pt = _wing.applyOffset(widget.basePoint);
    final estAlt = computeFloorAltitude(_effectiveGroundAltitude, _floor);
    return CampusClassroom(
      id: 'cr_${DateTime.now().microsecondsSinceEpoch.toRadixString(36)}',
      school: school,
      building: building,
      unit: _unitCtrl.text.trim(),
      floor: _floor,
      room: roomName,
      wing: _wing,
      lat: pt.lat,
      lng: pt.lng,
      altitude: estAlt,
      note: _noteCtrl.text.trim(),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final tt = Theme.of(context).textTheme;
    final estAlt = computeFloorAltitude(_effectiveGroundAltitude, _floor);

    return AlertDialog(
      title: const Text('设置楼层与教室定位'),
      content: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (!widget.editablePlace)
              Text(
                '${widget.initialSchool} · ${widget.initialBuilding}',
                style: tt.titleSmall?.copyWith(color: s.primary, fontWeight: FontWeight.w700),
              )
            else ...[
              TextField(
                controller: _schoolCtrl,
                decoration: const InputDecoration(labelText: '学校名称（如：北京大学）'),
              ),
              const SizedBox(height: 6),
              TextField(
                controller: _buildingCtrl,
                decoration: const InputDecoration(labelText: '教学楼 / 建筑名（如：第一教学楼）'),
              ),
            ],
            const SizedBox(height: 8),
            TextField(
              controller: _unitCtrl,
              decoration: const InputDecoration(labelText: '楼座 / 单元（可选，如 A座）'),
            ),
            const SizedBox(height: 10),
            Row(
              children: [
                Text('楼层', style: tt.labelLarge?.copyWith(fontWeight: FontWeight.w700)),
                const Spacer(),
                Text(
                  '海拔 ${estAlt.toStringAsFixed(0)} m',
                  style: tt.labelMedium?.copyWith(color: s.primary),
                ),
              ],
            ),
            Row(
              children: [
                IconButton(
                  tooltip: '降一层',
                  onPressed: _floor <= -2
                      ? null
                      : () => setState(() {
                            final next = _floor - 1;
                            _floor = next == 0 ? -1 : normalizeFloor(next);
                          }),
                  icon: const Icon(Icons.remove_circle_outline_rounded),
                ),
                Text(formatFloorLabel(_floor), style: tt.titleMedium?.copyWith(fontWeight: FontWeight.w800)),
                IconButton(
                  tooltip: '升一层',
                  onPressed: _floor >= 30
                      ? null
                      : () => setState(() {
                            final next = _floor + 1;
                            _floor = next == 0 ? 1 : normalizeFloor(next);
                          }),
                  icon: const Icon(Icons.add_circle_outline_rounded),
                ),
              ],
            ),
            Wrap(
              spacing: 6,
              runSpacing: 4,
              children: [
                for (final f in const [-1, 1, 2, 3, 4, 5, 6, 8])
                  ChoiceChip(
                    label: Text(formatFloorLabel(f)),
                    selected: _floor == f,
                    showCheckmark: false,
                    visualDensity: VisualDensity.compact,
                    onSelected: (_) => setState(() => _floor = f),
                  ),
              ],
            ),
            const SizedBox(height: 10),
            Text('楼内区域微调（约 12m）', style: tt.labelLarge?.copyWith(fontWeight: FontWeight.w700)),
            const SizedBox(height: 4),
            Wrap(
              spacing: 6,
              runSpacing: 4,
              children: [
                for (final w in BuildingWing.values)
                  ChoiceChip(
                    label: Text(w.label),
                    selected: _wing == w,
                    showCheckmark: false,
                    visualDensity: VisualDensity.compact,
                    onSelected: (_) => setState(() => _wing = w),
                  ),
              ],
            ),
            const SizedBox(height: 8),
            TextField(
              controller: _roomCtrl,
              decoration: const InputDecoration(labelText: '教室号（如 305、阶梯二）'),
            ),
            const SizedBox(height: 6),
            TextField(
              controller: _groundCtrl,
              onChanged: (_) => setState(() {}),
              keyboardType: const TextInputType.numberWithOptions(decimal: true, signed: true),
              decoration: const InputDecoration(labelText: '地面基准海拔（米，默认 35）', isDense: true),
            ),
            const SizedBox(height: 6),
            TextField(
              controller: _noteCtrl,
              decoration: const InputDecoration(labelText: '备注（可选，如 高数教室）'),
            ),
            if (_errMsg != null) ...[
              const SizedBox(height: 6),
              Text(_errMsg!, style: tt.bodySmall?.copyWith(color: s.error)),
            ],
          ],
        ),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(context), child: const Text('取消')),
        OutlinedButton(
          onPressed: () {
            if (widget.editablePlace && (_schoolCtrl.text.trim().isEmpty || _buildingCtrl.text.trim().isEmpty)) {
              setState(() => _errMsg = '请填写学校和楼栋名称');
              return;
            }
            Navigator.pop(
              context,
              (draft: _buildDraft(requireRoom: false), save: false, groundAltitude: _effectiveGroundAltitude),
            );
          },
          child: const Text('仅定位到此'),
        ),
        FilledButton(
          onPressed: () {
            if (_schoolCtrl.text.trim().isEmpty ||
                _buildingCtrl.text.trim().isEmpty ||
                _roomCtrl.text.trim().isEmpty) {
              setState(() => _errMsg = '请填写学校、楼栋与教室号后再保存');
              return;
            }
            Navigator.pop(
              context,
              (draft: _buildDraft(requireRoom: true), save: true, groundAltitude: _effectiveGroundAltitude),
            );
          },
          child: const Text('保存并定位'),
        ),
      ],
    );
  }
}

