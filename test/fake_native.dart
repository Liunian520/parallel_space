import 'dart:convert';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/services/native_bridge.dart';

const _png =
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==';

/// 模拟原生层（MethodChannel parallel_space/native），记录所有调用。
class FakeNative {
  FakeNative({
    this.state = 'ready',
    this.rom = 'hyperos',
    List<Map<String, Object?>>? work,
    List<Map<String, Object?>>? personal,
  })  : work = work ?? [],
        personal = personal ?? [];

  static const channel = MethodChannel('parallel_space/native');
  static const updateProgressChannel = MethodChannel('parallel_space/update_download_progress');
  String state;
  String rom;
  bool provisioningAllowed = true;
  String provisionResult = 'ok';
  String pinResult = 'requested';
  bool linked = true;
  bool canInteract = true;
  bool canRequestInteract = false;

  /// 默认关闭：既有 widget 测试仍走工作资料路径。
  static bool virtualAvailable = false;
  String wipeResult = 'ok';
  String cloneResult = 'ok';
  bool isMocking = false;
  bool nativeRouteEnabled = false;
  Map<String, Map<String, int>> cloneLocationStats = {};
  Map<String, Object?> joystickState = {'running': false};
  Map<String, Object?> routePlaybackState = {'running': false};
  Map<String, Object?>? realLocation;
  bool locationPermissionGranted = true;
  Map<String, Object?> mockEnvStatus = {
    'devOptionsEnabled': true,
    'mockAppSelected': true,
    'locationPermGranted': true,
    'gpsEnabled': true,
    'serviceRunning': false,
    'shizukuInstalled': true,
    'shizukuRunning': true,
    'shizukuGranted': true,
    'rootAvailable': false,
    'adbCommand': 'adb shell appops set com.parallelspace.parallel_space android:mock_location allow',
  };
  String grantMockShizukuResult = 'ok';
  String grantMockRootResult = 'ok';
  Map<String, Object?>? verifyMockResult;
  List<Map<String, Object?>> geocodeResults = const [];
  String? reverseGeoLabel;
  final List<Map<String, Object?>> work;
  final List<Map<String, Object?>> personal;
  final List<MethodCall> calls = [];

  /// launchWorkApp 时工作资料中没有该应用（模拟需先复制）。
  final Set<String> missingInWork = {};
  bool overlayGranted = false;
  bool toolboxOnlyInClone = true;
  String currentPackage = '';
  String vaultUnlockResult = 'ok';
  bool vaultOpen = true;
  bool vaultEncrypted = false;
  bool vaultDeviceSecure = true;
  bool cloneBridgeReady = true;
  final List<Map<String, Object?>> vault = [];
  final Map<String, Map<String, Object?>> cloneLocations = {};
  final Map<String, List<Map<String, Object?>>> cloneSnapshots = {};
  final Map<String, Map<String, Object?>> clonePrivacy = {};
  final Map<String, Map<String, Object?>> cloneEnv = {};
  final Map<String, Map<String, Object?>> cloneCompatMode = {};
  final Map<String, Map<String, Object?>> cloneCrashGuard = {};
  final Map<String, Map<String, Object?>> appCompatRules = {};
  final Map<String, Map<String, Object?>> cloneNotifRules = {};
  final List<Map<String, Object?>> cloneNotifHistory = [];
  final Map<String, Map<String, Object?>> cloneRuntimeSeed = {};
  Map<String, Object?> autoMacroConfig = {
    'autoSkipSplash': true,
    'autoLogin': true,
    'autoClickCustom': false,
    'customClickText': '',
    'autoDismissUpdate': true,
    'autoDismissTeenMode': true,
    'autoDismissReview': false,
    'autoAgreeLogin': true,
    'autoSwitchPasswordLogin': true,
    'autoFillTotp': true,
    'customClickOncePerDay': false,
    'autoSkipHongguoAds': true,
    'excludedCloneUids': <String>[],
    'hostMacroEnabled': false,
    'hostMacroScope': 'selected',
    'hostMacroAutoLogin': false,
    'hostMacroPackages': <String>[],
    'hostMacroExcludedPackages': <String>[],
    'updatedAtMs': 0,
    'stats': <String, Object?>{
      'splashSkipped': 0,
      'popupsDismissed': 0,
      'autoLogins': 0,
      'totpFilled': 0,
      'customClicked': 0,
      'hongguoAdsSkipped': 0,
      'lastHitAtMs': 0,
    },
  };
  Map<String, Object?> webdavConfig = {
    'serverUrl': '',
    'username': '',
    'password': '',
    'remotePath': '/AlterEgo/alter_ego_backup.json.enc',
    'lastSyncMs': 0,
  };
  String webdavUploadedBackup = '';
  bool shizukuCloneInstalled = true;
  bool shizukuCloneRunning = true;
  bool shizukuCloneGranted = true;
  bool wirelessAdbPairingSupported = true;
  bool wirelessAdbPaired = false;
  bool wirelessAdbConnected = false;
  bool wirelessAdbPairingServiceRunning = false;
  bool wirelessAdbNotificationsEnabled = true;
  int? lastWirelessConnectPort;
  String wirelessAdbDiscoveredHost = '127.0.0.1';
  int wirelessAdbDiscoveredPort = -1;
  String wirelessAdbLastError = '';
  final List<Map<String, Object?>> shizukuUsers = [];
  final Map<int, List<Map<String, Object?>>> shizukuUserApps = {};
  int oemCompatRuleVersion = 0;
  String lastSyncedOemRulesJson = '';
  int appCompatRuleVersion = 0;
  String lastSyncedAppCompatRulesJson = '';
  bool? a11yOn;
  bool a11yConnected = true;
  bool a11yGestures = true;
  Map<String, Object?>? hostMacroDiagnostics;
  bool sandboxServerRunning = false;
  int sandboxServerPort = 18765;
  String sandboxServerToken = '0123456789abcdef0123456789abcdef';
  bool lanSendActive = false;
  String lanSendUrl = 'aebak://192.168.1.8:45678/123456';
  bool wifiConnected = false;
  bool canInstallPackages = true;
  Map<String, Object?>? launchUpdateAction;
  Map<String, Object?> updateDownloadStatus = const {'state': 'idle'};
  List<Map<String, Object?>> cfProbeEdges = const [
    {'ip': '104.16.132.229', 'colo': 'HKG', 'rttMs': 42, 'speedKbps': 6400, 'score': 6474.0},
    {'ip': '172.67.198.22', 'colo': 'SJC', 'rttMs': 135, 'speedKbps': 2800, 'score': 2831.0},
  ];
  Map<String, Object?> deviceMetaSeed = const {
    'brand': 'Redmi',
    'manufacturer': 'Xiaomi',
    'model': 'TestDevice',
    'release': '15',
    'sdk': 35,
    'abi': 'arm64-v8a',
    'rom': 'hyperos',
    'romLabel': '小米 HyperOS 2.0',
  };
  Map<String, Object?> diagnosticPayloadSeed = const {
    'device': {
      'brand': 'Redmi',
      'model': 'TestDevice',
      'sdk': 35,
      'release': '15',
      'abi': 'arm64-v8a',
      'rom': 'hyperos',
    },
    'last_crash': '',
    'logs': '2026-11-26 20:00:00 INFO virtual engine ready',
    'hasRecentCrash': false,
    'latestCrashFingerprint': '',
  };
  bool linkGateCancelled = false;
  String linkGateTokenResult = 'gt_test_verified_token';
  String? openFileResult;
  List<String>? lastOpenFileMimeTypes;
  String saveFileResult = 'ok';
  String shareFileResult = 'ok';
  String? lastSavedFileName;
  String? lastSavedFileContent;
  String? lastSavedFileMimeType;

  Iterable<String> get methods => calls.map((c) => c.method);

  static Map<String, Object?> app(String pkg, String label, {String cat = 'social', String ver = '1.0', bool system = false}) =>
      {'pkg': pkg, 'label': label, 'ver': ver, 'cat': cat, 'system': system};

  void install(WidgetTester? t) {
    virtualAvailable = false;
    NativeBridge.debugIsAndroid = true;
    final m = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    m.setMockMethodCallHandler(channel, _handle);
    m.setMockMethodCallHandler(updateProgressChannel, (_) async => null);
    addTearDown(() {
      m.setMockMethodCallHandler(channel, null);
      m.setMockMethodCallHandler(updateProgressChannel, null);
      NativeBridge.debugIsAndroid = null;
    });
  }

  Map<String, Object?> get _status => {
        'state': state,
        'provisioningAllowed': provisioningAllowed,
        'xspace': rom == 'hyperos',
        'rom': rom,
        'romLabel': rom == 'hyperos' ? '小米 HyperOS' : '原生 Android',
        'romNote': rom == 'hyperos' ? '系统的「应用双开」不是工作资料' : '',
        'sdk': 35,
        'linked': linked,
        'canInteract': canInteract,
        'canRequestInteract': canRequestInteract,
      };

  Future<Object?> _handle(MethodCall call) async {
    calls.add(call);
    final a = call.arguments is Map ? call.arguments as Map : const {};
    switch (call.method) {
      case 'workStatus':
        return _status;
      case 'listWorkApps':
        return {..._status, 'apps': state == 'ready' ? work : []};
      case 'listPersonalApps':
        final inWork = work.map((e) => e['pkg']).toSet();
        return [for (final p in personal) {...p, 'inWork': inWork.contains(p['pkg'])}];
      case 'provisionWork':
        if (provisionResult == 'ok') state = 'ready';
        return provisionResult;
      case 'cloneIntoWork':
        if (cloneResult != 'ok') return cloneResult;
        final pkg = a['pkg'] as String;
        missingInWork.remove(pkg);
        if (!work.any((e) => e['pkg'] == pkg)) {
          work.add(personal.firstWhere((e) => e['pkg'] == pkg, orElse: () => app(pkg, pkg)));
        }
        return 'ok';
      case 'hideWorkApp':
        work.removeWhere((e) => e['pkg'] == a['pkg']);
        return 'ok';
      case 'isInWork':
        return work.any((e) => e['pkg'] == a['pkg']) && !missingInWork.contains(a['pkg']);
      case 'launchWorkApp':
        return missingInWork.contains(a['pkg']) ? 'not_found' : 'ok';
      case 'suspendWorkApp':
        return 'ok';
      case 'icons':
        final bytes = Uint8List.fromList(base64Decode(_png));
        return {for (final p in (a['pkgs'] as List)) p: bytes};
      case 'pinShortcut':
        return {'r': pinResult, 'sid': 'clone_${a['pkg']}', 'rom': rom};
      case 'isPinned':
        return false;
      case 'openShortcutPermission':
      case 'openAutoStart':
        return 'rom';
      case 'pinLegacy':
        return 'sent';
      case 'repairWorkLink':
        if (!canInteract) {
          return {'r': 'need_permission', 'detail': 'canInteractAcrossProfiles=false', 'canRequest': canRequestInteract};
        }
        linked = true;
        return {'r': 'ok', 'detail': 'started ProfileOpActivity'};
      case 'requestInteractAcrossProfiles':
        canInteract = true;
        linked = true;
        return 'ok';
      case 'virtualStatus':
      case 'retryVirtualEngine':
        return {
          'available': virtualAvailable,
          'engine': 'fake',
          'license': 'test',
          'userId': 0,
          if (!virtualAvailable) 'error': 'disabled_in_test',
        };
      case 'listVirtualClones':
        if (!virtualAvailable) return {'complete': false, 'error': 'not_ready', 'apps': <Map<String, dynamic>>[]};
        return {'complete': true, 'apps': work};
      case 'recoverableClones':
        return <Map<String, dynamic>>[];
      case 'cloneVirtual':
        if (!virtualAvailable) return {'r': 'engine_unavailable'};
        final pkg = a['pkg'] as String;
        final want = a['userId'];
        final wantId = want is int ? want : (want is num ? want.toInt() : 0);
        int target;
        if (wantId < 0) {
          var id = 0;
          while (work.any((e) => e['pkg'] == pkg && (e['userId'] ?? 0) == id)) {
            id++;
          }
          target = id;
        } else {
          target = wantId;
        }
        if (!work.any((e) => e['pkg'] == pkg && (e['userId'] ?? 0) == target)) {
          final base = personal.firstWhere((e) => e['pkg'] == pkg, orElse: () => app(pkg, pkg));
          work.add({...base, 'userId': target, 'inWork': true});
        }
        return {'r': cloneResult == 'ok' ? 'ok' : cloneResult, 'userId': target};
      case 'launchVirtual':
        if (!virtualAvailable) return {'r': 'engine_unavailable'};
        final pkg = a['pkg'] as String?;
        if (pkg != null && missingInWork.contains(pkg)) return {'r': 'not_found'};
        return {'r': 'ok'};
      case 'deleteVirtual':
        if (!virtualAvailable) return {'r': 'engine_unavailable'};
        final delUid = a['userId'];
        final delId = delUid is int ? delUid : (delUid is num ? delUid.toInt() : 0);
        work.removeWhere((e) => e['pkg'] == a['pkg'] && (e['userId'] ?? 0) == delId);
        cloneLocations.remove('${a['pkg']}#$delId');
        clonePrivacy.remove('${a['pkg']}#$delId');
        cloneEnv.remove('${a['pkg']}#$delId');
        cloneCompatMode.remove('${a['pkg']}#$delId');
        cloneCrashGuard.remove('${a['pkg']}#$delId');
        cloneNotifRules.remove('${a['pkg']}#$delId');
        cloneNotifHistory.removeWhere((h) => h['pkg'] == a['pkg'] && ((h['userId'] as num?)?.toInt() ?? 0) == delId);
        return {'r': 'ok'};
      case 'isInsideWorkProfile':
        return false;
      case 'canInstallPackages':
        return canInstallPackages;
      case 'fetchUpdateManifestViaWeb':
        return null;
      case 'installApk':
        return 'ok';
      case 'getLaunchUpdateAction':
        final act = launchUpdateAction;
        launchUpdateAction = null;
        return act;
      case 'startUpdateDownload':
        updateDownloadStatus = {
          'state': 'downloading',
          'versionCode': a['versionCode'] ?? 0,
          'versionName': a['versionName'] ?? '',
          'downloadedBytes': ((a['size'] as num?)?.toInt() ?? 0) ~/ 4,
          'totalBytes': a['size'] ?? 0,
          'progress': 0.25,
          'speedBps': 4 * 1024 * 1024,
          'activeThreads': a['cfThreads'] ?? 4,
          'edgeIp': '104.16.132.229',
          'edgeColo': 'HKG',
          'edgeRttMs': 42,
          'resumedBytes': 0,
          'filePath': null,
          'error': null,
          'stageText': '4 线程加速 · CF-HKG (42ms)',
          'silent': a['silent'] == true,
        };
        return {'r': 'ok', 'snapshot': Map<String, Object?>.from(updateDownloadStatus)};
      case 'cancelUpdateDownload':
        updateDownloadStatus = {
          ...updateDownloadStatus,
          'state': 'cancelled',
          'speedBps': 0,
          'activeThreads': 0,
          'stageText': '已暂停，断点进度已保留',
        };
        return 'ok';
      case 'getUpdateDownloadStatus':
        return Map<String, Object?>.from(updateDownloadStatus);
      case 'probeCfEdges':
        return {
          'r': 'ok',
          'host': 'cfile.lnyun.site',
          'isCloudflare': true,
          'rangeSupported': true,
          'contentLength': 22069188,
          'edges': cfProbeEdges,
        };
      case 'isWifiConnected':
        return wifiConnected;
      case 'openPersonalSpace':
        return 'ok';
      case 'openWorkProfileSettings':
        return 'android.settings.SYNC_SETTINGS';
      case 'wipeWorkProfile':
        if (wipeResult == 'ok') {
          state = 'none';
          work.clear();
        }
        return wipeResult;
      case 'isMocking':
        return isMocking;
      case 'getLaunchCloneId':
        return null;
      case 'startMock':
        isMocking = true;
        return 'ok';
      case 'stopMock':
        isMocking = false;
        return 'ok';
      case 'getMockEnvStatus':
        return {
          ...mockEnvStatus,
          'wirelessAdbConnected': wirelessAdbConnected,
          'wirelessAdbPaired': wirelessAdbPaired,
          'serviceRunning': isMocking,
          'locationPermGranted': locationPermissionGranted,
        };
      case 'verifyMockLocation':
        if (verifyMockResult != null) return Map<String, Object?>.from(verifyMockResult!);
        return {
          'verdict': isMocking ? 'ok' : (mockEnvStatus['mockAppSelected'] != true ? 'not_mock_app' : 'not_running'),
          'active': isMocking,
          'mockAppSelected': mockEnvStatus['mockAppSelected'] == true,
          'locationPermGranted': locationPermissionGranted,
          'gpsEnabled': mockEnvStatus['gpsEnabled'] != false,
          'syncedCount': isMocking ? 3 : 0,
          'totalCount': 3,
          'minDistanceMeters': isMocking ? 1.2 : null,
          'lastError': null,
          'providers': const [],
        };
      case 'grantMockShizuku':
        if (grantMockShizukuResult == 'ok') {
          mockEnvStatus = {...mockEnvStatus, 'mockAppSelected': true};
        }
        return grantMockShizukuResult;
      case 'grantMockRoot':
        if (grantMockRootResult == 'ok') {
          mockEnvStatus = {...mockEnvStatus, 'mockAppSelected': true};
        }
        return grantMockRootResult;
      case 'getCurrentLocation':
        if (!locationPermissionGranted) return const {'r': 'need_permission'};
        final loc = realLocation;
        if (loc == null) return const {'r': 'unavailable'};
        return {'r': 'ok', ...loc};
      case 'geocodeSearch':
        return geocodeResults;
      case 'reverseGeocode':
        return reverseGeoLabel;
      case 'openLocationSettings':
        return null;
      case 'setCloneLocation':
        final pkg = '${a['pkg'] ?? ''}';
        final uid = a['userId'];
        final userId = uid is int ? uid : (uid is num ? uid.toInt() : 0);
        final key = '$pkg#$userId';
        if (a['enabled'] == true) {
          cloneLocations[key] = {
            'enabled': true,
            'lat': a['lat'] ?? 0.0,
            'lng': a['lng'] ?? 0.0,
            'bearing': a['bearing'] ?? 0.0,
            'speed': a['speed'] ?? 0.0,
            'accuracy': a['accuracy'] ?? 8.0,
            'altitude': a['altitude'] ?? 35.0,
            'jitterMeters': a['jitterMeters'] ?? 0.0,
            'isolateSideChannels': a['isolateSideChannels'] ?? true,
          };
        } else {
          cloneLocations.remove(key);
          cloneLocationStats.remove(key);
        }
        return 'ok';
      case 'getCloneLocation':
        final pkg = '${a['pkg'] ?? ''}';
        final uid = a['userId'];
        final userId = uid is int ? uid : (uid is num ? uid.toInt() : 0);
        final key = '$pkg#$userId';
        return cloneLocations[key] ??
            const {
              'enabled': false,
              'lat': 0.0,
              'lng': 0.0,
              'bearing': 0.0,
              'speed': 0.0,
              'accuracy': 8.0,
              'altitude': 35.0,
              'jitterMeters': 0.0,
              'isolateSideChannels': true,
            };
      case 'startLocationJoystick':
        if (!overlayGranted) return 'no_overlay';
        final jMode = a['mode'] == 'global' ? 'global' : 'clone';
        if (jMode == 'global' && mockEnvStatus['mockAppSelected'] != true) {
          return 'not_mock_app';
        }
        if (jMode == 'global') {
          isMocking = true;
        } else {
          final jPkg = '${a['pkg'] ?? ''}';
          final jUid = a['userId'];
          final jUserId = jUid is int ? jUid : (jUid is num ? jUid.toInt() : 0);
          cloneLocations['$jPkg#$jUserId'] = {
            'enabled': true,
            'lat': a['lat'] ?? 0.0,
            'lng': a['lng'] ?? 0.0,
            'bearing': 0.0,
            'speed': 0.0,
            'accuracy': a['accuracy'] ?? 5.0,
            'altitude': a['altitude'] ?? 35.0,
            'jitterMeters': a['jitterMeters'] ?? 0.0,
            'isolateSideChannels': a['isolateSideChannels'] ?? true,
          };
        }
        joystickState = {
          'running': true,
          'mode': jMode,
          'pkg': '${a['pkg'] ?? ''}',
          'userId': a['userId'] ?? 0,
          'label': '${a['label'] ?? ''}',
          'lat': a['lat'] ?? 0.0,
          'lng': a['lng'] ?? 0.0,
          'bearing': 0.0,
          'speed': 0.0,
          'cruising': false,
          'speedPreset': a['speedPreset'] ?? 0,
          'collapsed': false,
        };
        return 'ok';
      case 'stopLocationJoystick':
        joystickState = {...joystickState, 'running': false, 'speed': 0.0, 'cruising': false};
        return 'ok';
      case 'getLocationJoystickState':
        return Map<String, Object?>.from(joystickState);
      case 'startRoutePlayback':
        if (!nativeRouteEnabled) return null;
        final rMode = a['mode'] == 'global' ? 'global' : 'clone';
        if (rMode == 'global' && mockEnvStatus['mockAppSelected'] != true) {
          return 'not_mock_app';
        }
        final lats = (a['lats'] as List?) ?? const [];
        final lngs = (a['lngs'] as List?) ?? const [];
        if (lats.length < 2 || lats.length != lngs.length) return 'error';
        if (rMode == 'global') {
          isMocking = true;
        } else {
          final rPkg = '${a['pkg'] ?? ''}';
          final rUid = (a['userId'] as num?)?.toInt() ?? 0;
          cloneLocations['$rPkg#$rUid'] = {
            'enabled': true,
            'lat': lats.first,
            'lng': lngs.first,
            'bearing': 0.0,
            'speed': a['baseSpeedMps'] ?? 1.4,
            'accuracy': a['accuracy'] ?? 5.0,
            'altitude': a['altitude'] ?? 35.0,
            'jitterMeters': a['jitterMeters'] ?? 0.0,
            'isolateSideChannels': a['isolateSideChannels'] ?? true,
          };
        }
        routePlaybackState = {
          'running': true,
          'paused': false,
          'finished': false,
          'mode': rMode,
          'cloneUid': '${a['cloneUid'] ?? ''}',
          'pkg': '${a['pkg'] ?? ''}',
          'userId': (a['userId'] as num?)?.toInt() ?? 0,
          'routeId': '${a['routeId'] ?? ''}',
          'routeName': '${a['routeName'] ?? '路线模拟'}',
          'lat': lats.first,
          'lng': lngs.first,
          'bearing': 0.0,
          'progress': 0.0,
          'speedMps': a['baseSpeedMps'] ?? 1.4,
          'altitude': a['altitude'],
          'hasAltitude': a['alts'] != null,
          'turnAngleDeg': 0.0,
          'cornerSlowdown': false,
          'loop': a['loop'] == true,
          'realisticPhysics': a['realisticPhysics'] != false,
          'baseSpeedMps': a['baseSpeedMps'] ?? 1.4,
          'speedMultiplier': a['speedMultiplier'] ?? 1.0,
        };
        return 'ok';
      case 'updateRoutePlayback':
        if (!nativeRouteEnabled) return null;
        final nextBase = (a['baseSpeedMps'] as num?)?.toDouble() ??
            ((routePlaybackState['baseSpeedMps'] as num?)?.toDouble() ?? 1.4);
        final nextMult = (a['speedMultiplier'] as num?)?.toDouble() ??
            ((routePlaybackState['speedMultiplier'] as num?)?.toDouble() ?? 1.0);
        final nextLoop = a['loop'] is bool ? a['loop'] as bool : (routePlaybackState['loop'] == true);
        final nextReal = a['realisticPhysics'] is bool
            ? a['realisticPhysics'] as bool
            : (routePlaybackState['realisticPhysics'] != false);
        final nextProg = (a['seekProgress'] as num?)?.toDouble().clamp(0.0, 1.0) ??
            ((routePlaybackState['progress'] as num?)?.toDouble() ?? 0.0);
        routePlaybackState = {
          ...routePlaybackState,
          'baseSpeedMps': nextBase,
          'speedMultiplier': nextMult,
          'speedMps': routePlaybackState['paused'] == true ? 0.0 : nextBase * nextMult,
          'loop': nextLoop,
          'realisticPhysics': nextReal,
          'progress': nextProg,
        };
        return 'ok';
      case 'updateLocationParams':
        final uMode = a['mode'] == 'global' ? 'global' : 'clone';
        if (uMode == 'clone') {
          final uPkg = '${a['pkg'] ?? ''}';
          final uUid = (a['userId'] as num?)?.toInt() ?? 0;
          final k = '$uPkg#$uUid';
          final existing = cloneLocations[k];
          if (existing != null && existing['enabled'] == true) {
            cloneLocations[k] = {
              ...existing,
              if (a['accuracy'] != null) 'accuracy': a['accuracy'],
              if (a['altitude'] != null) 'altitude': a['altitude'],
              if (a['jitterMeters'] != null) 'jitterMeters': a['jitterMeters'],
              if (a['isolateSideChannels'] != null) 'isolateSideChannels': a['isolateSideChannels'],
            };
          }
        }
        return 'ok';
      case 'getCloneLocationStats':
        final sPkg = '${a['pkg'] ?? ''}';
        final sUid = (a['userId'] as num?)?.toInt() ?? 0;
        final st = cloneLocationStats['$sPkg#$sUid'];
        return st ?? const {'wifiBlocked': 0, 'cellBlocked': 0, 'locationServed': 0, 'updatedAtMs': 0};
      case 'pauseRoutePlayback':
        if (!nativeRouteEnabled) return null;
        routePlaybackState = {...routePlaybackState, 'paused': true, 'speedMps': 0.0, 'cornerSlowdown': false};
        return 'ok';
      case 'resumeRoutePlayback':
        if (!nativeRouteEnabled) return null;
        routePlaybackState = {
          ...routePlaybackState,
          'paused': false,
          'finished': false,
          'speedMps': routePlaybackState['baseSpeedMps'] ?? 1.4,
        };
        return 'ok';
      case 'stopRoutePlayback':
        if (!nativeRouteEnabled) return null;
        routePlaybackState = {'running': false};
        return 'ok';
      case 'getRoutePlaybackState':
        return Map<String, Object?>.from(routePlaybackState);
      case 'listCloneLocations':
        return Map<String, Object?>.from(cloneLocations);
      case 'setToolboxEnabled':
      case 'vaultLock':
        if (call.method == 'vaultLock') vaultOpen = false;
        return 'ok';
      case 'setToolboxOnlyInClone':
        final args = call.arguments as Map?;
        toolboxOnlyInClone = args?['onlyInClone'] != false;
        return 'ok';
      case 'toolboxOnlyInClone':
        return toolboxOnlyInClone;
      case 'overlayGranted':
        return overlayGranted;
      case 'toolboxCurrentPackage':
        return currentPackage;
      case 'permissionStatus':
        return {
          'brand': 'Redmi',
          'romLabel': '小米 HyperOS 2.0',
          'model': 'Test',
          'sdk': 35,
          'release': '15',
          'abi': 'arm64-v8a',
          'brandTip': '',
          'harmonyNote': '',
          'items': [
            {
              'id': 'overlay',
              'group': 'detectable',
              'title': '悬浮窗',
              'status': overlayGranted ? 'granted' : 'denied',
              'badge': overlayGranted ? '已允许' : '未允许',
              'detail': '尚未允许显示悬浮窗',
              'canOpen': true,
              'openId': 'overlay',
            },
            {
              'id': 'clone-cam',
              'group': 'clone',
              'title': '分身里的相机和麦克风',
              'status': 'unknown',
              'badge': '未知',
              'detail': '分身相机未知',
              'canOpen': false,
              'openId': 'camera-diag',
            },
          ],
        };
      case 'compatReport':
        return {
          'rom': rom,
          'romLabel': rom == 'hyperos' ? '小米 HyperOS 2.0' : '原生 Android',
          'romVersion': rom == 'hyperos' ? '2.0' : '',
          'brand': rom == 'hyperos' ? 'Redmi' : 'Google',
          'family': rom == 'hyperos' ? 'XIAOMI' : 'STOCK',
          'model': 'Test',
          'sdk': 35,
          'release': '15',
          'abi': 'arm64-v8a',
          'brandTip': rom == 'hyperos' ? 'HyperOS：请打开悬浮窗、无障碍、自启动、后台弹出。' : '请打开悬浮窗与无障碍。',
          'harmonyNext': false,
          'harmonyNote': '',
          'items': [
            {'id': 'overlay', 'title': '悬浮窗', 'status': overlayGranted ? 'ok' : 'off', 'detail': '尚未允许显示悬浮窗', 'canOpen': true},
            {'id': 'accessibility', 'title': '无障碍填入', 'status': 'off', 'detail': '未开启', 'canOpen': true},
            {'id': 'abi', 'title': '64 位', 'status': 'ok', 'detail': '当前进程是 64 位', 'canOpen': false},
          ],
        };
      case 'compatOpen':
        return 'rom';
      case 'compatChains':
        return {
          'XIAOMI': {
            'overlay': ['miui:PermissionsEditorActivity', 'ACTION_MANAGE_OVERLAY_PERMISSION:package', 'APPLICATION_DETAILS', 'SETTINGS'],
            'accessibility': ['ACTION_ACCESSIBILITY_SETTINGS', 'APPLICATION_DETAILS', 'SETTINGS'],
            'autostart': ['miui:AutoStartManagementActivity', 'APPLICATION_DETAILS', 'SETTINGS'],
            'shortcut': ['miui:PermissionsEditorActivity', 'APPLICATION_DETAILS', 'SETTINGS'],
            'notification': ['ACTION_APP_NOTIFICATION_SETTINGS', 'APPLICATION_DETAILS', 'SETTINGS'],
            'battery': ['ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS', 'APPLICATION_DETAILS', 'SETTINGS'],
          },
        };
      case 'a11yGuideSeen':
        return true;
      case 'a11yStatus':
        return a11yOn == null
            ? null
            : {
                'on': a11yOn,
                'connected': a11yConnected,
                'canPerformGestures': a11yGestures,
                'restricted': false,
              };
      case 'a11yOpen':
        return 'list';
      case 'a11yGuideMark':
        return 'ok';
      case 'toolboxCrashLog':
        return '（测试环境无工具箱日志）';
      case 'toolboxCrashLogClear':
        return 'ok';
      case 'toolboxCrashLogShare':
        return 'ok';
      case 'vaultCopy':
        if (a['which'] == 'totp' || a['which'] == 'otp') return 'copied_totp';
        return (a['which'] == 'user' || a['which'] == 'username') ? 'copied_user' : 'copied_pass';
      case 'openUrl':
        return 'ok';
      case 'vaultUnlock':
        if (vaultUnlockResult != 'ok') return vaultUnlockResult;
        vaultOpen = true;
        return 'ok';
      case 'vaultSecurityStatus':
        return {
          'encrypted': vaultEncrypted,
          'locked': vaultEncrypted && !vaultOpen,
          'deviceSecure': vaultDeviceSecure,
        };
      case 'vaultSetEncrypted':
        final enable = a['enabled'] == true;
        if (enable && !vaultDeviceSecure) {
          return {'r': 'keystore_unavailable', 'encrypted': vaultEncrypted, 'locked': vaultEncrypted && !vaultOpen};
        }
        vaultEncrypted = enable;
        vaultOpen = true;
        return {'r': 'ok', 'encrypted': vaultEncrypted, 'locked': false};
      case 'getLaunchVault':
        return null;
      case 'vaultList':
        final locked = vaultEncrypted && !vaultOpen;
        return {
          'locked': locked,
          'encrypted': vaultEncrypted,
          'entries': locked ? <Object?>[] : vault,
        };
      case 'vaultAppLabels':
        return {'labels': <String, dynamic>{}};
      case 'vaultUpsert':
        final id = a['id'] is String && (a['id'] as String).isNotEmpty ? a['id'] as String : 'id${vault.length + 1}';
        vault.removeWhere((e) => e['id'] == id);
        vault.add({
          'id': id,
          'pkg': a['pkg'] ?? '',
          'clone': a['clone'] ?? '',
          'label': a['label'] is String && (a['label'] as String).trim().isNotEmpty ? a['label'] : '未命名',
          'user': a['user'] ?? '',
          'pass': a['pass'] ?? '',
          'note': a['note'] ?? '',
          'totp': a['totp'] ?? '',
        });
        return 'ok';
      case 'vaultDelete':
        vault.removeWhere((e) => e['id'] == a['id']);
        return 'ok';
      case 'vaultFill':
        return 'copied';
      case 'vaultFillTotp':
        return 'filled_totp';
      case 'cloneBridgeStatus':
        return {
          'ready': cloneBridgeReady,
          'engine': virtualAvailable,
        };
      case 'stopVirtual':
        final sk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final cur = cloneRuntimeSeed[sk];
        if (cur != null) {
          cur['running'] = false;
          cur['memoryKb'] = 0;
          cur['pids'] = <int>[];
        }
        return {'r': 'ok'};
      case 'listCloneSnapshots':
        final lsk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final items = List<Map<String, Object?>>.from(cloneSnapshots[lsk] ?? const []);
        var total = 0;
        for (final s in items) {
          total += (s['sizeBytes'] as num?)?.toInt() ?? 0;
        }
        return {'items': items, 'totalBytes': total, 'maxCount': 10};
      case 'createCloneSnapshot':
        final csk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final list = cloneSnapshots.putIfAbsent(csk, () => []);
        final id = 'snap_${DateTime.now().millisecondsSinceEpoch}_${list.length}';
        final rawName = (a['name'] as String?)?.trim() ?? '';
        final snap = <String, Object?>{
          'id': id,
          'pkg': a['pkg'] ?? '',
          'userId': (a['userId'] as num?)?.toInt() ?? 0,
          'name': rawName.isEmpty ? '快照' : rawName,
          'fileName': '$id.aebak',
          'createdAtMs': DateTime.now().millisecondsSinceEpoch,
          'sizeBytes': 4096,
          'appVersion': a['appVersion'] ?? '1.3.48',
          'hasIdentity': false,
          'hasLocation': cloneLocations[csk]?['enabled'] == true,
        };
        list.insert(0, snap);
        if (list.length > 10) list.removeRange(10, list.length);
        return {'r': 'ok', 'snapshot': snap};
      case 'restoreCloneSnapshot':
        final rsk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final rid = a['snapId'] as String? ?? '';
        final rlist = cloneSnapshots[rsk] ?? const [];
        final exists = rlist.any((s) => s['id'] == rid);
        if (!exists) return {'r': 'not_found', 'detail': '快照不存在'};
        return {'r': 'ok', 'hasIdentity': false, 'hasLocation': true, 'hasPrivacy': true};
      case 'renameCloneSnapshot':
        final nsk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final nid = a['snapId'] as String? ?? '';
        final nlist = cloneSnapshots[nsk] ?? const [];
        for (final s in nlist) {
          if (s['id'] == nid) {
            s['name'] = (a['name'] as String?)?.trim() ?? '快照';
            return {'r': 'ok', 'snapshot': s};
          }
        }
        return {'r': 'not_found', 'detail': '快照不存在'};
      case 'deleteCloneSnapshot':
        final dsk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final did = a['snapId'] as String? ?? '';
        final dlist = cloneSnapshots[dsk];
        final before = dlist?.length ?? 0;
        dlist?.removeWhere((s) => s['id'] == did);
        return (dlist?.length ?? 0) < before ? {'r': 'ok'} : {'r': 'not_found', 'detail': '快照不存在'};
      case 'getClonePrivacy':
        final pk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        return Map<String, Object?>.from(
          clonePrivacy[pk] ??
              const {
                'clipboardShield': false,
                'networkBlocked': false,
                'albumIsolation': false,
                'allowClipUntilMs': 0,
                'blockedClipCount': 0,
                'blockedMediaCount': 0,
                'updatedAtMs': 0,
                'proxyMode': 'none',
                'proxyHost': '',
                'proxyPort': 0,
                'proxyUser': '',
                'proxyPass': '',
                'proxyBypassLan': true,
              },
        );
      case 'setClonePrivacy':
        final pk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final prev = clonePrivacy[pk];
        final album = a.containsKey('albumIsolation')
            ? a['albumIsolation'] == true
            : (prev?['albumIsolation'] == true);
        final next = <String, Object?>{
          'clipboardShield': a['clipboardShield'] == true,
          'networkBlocked': a['networkBlocked'] == true,
          'albumIsolation': album,
          'allowClipUntilMs': a['clipboardShield'] == true ? ((prev?['allowClipUntilMs'] as num?)?.toInt() ?? 0) : 0,
          'blockedClipCount': (prev?['blockedClipCount'] as num?)?.toInt() ?? 0,
          'blockedMediaCount': (prev?['blockedMediaCount'] as num?)?.toInt() ?? 0,
          'updatedAtMs': DateTime.now().millisecondsSinceEpoch,
          'proxyMode': prev?['proxyMode'] ?? 'none',
          'proxyHost': prev?['proxyHost'] ?? '',
          'proxyPort': prev?['proxyPort'] ?? 0,
          'proxyUser': prev?['proxyUser'] ?? '',
          'proxyPass': prev?['proxyPass'] ?? '',
          'proxyBypassLan': prev?['proxyBypassLan'] ?? true,
        };
        clonePrivacy[pk] = next;
        return {'r': 'ok', ...next};
      case 'setCloneProxy':
        final pk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final prev = clonePrivacy[pk];
        final mode = (a['proxyMode'] as String?) ?? 'none';
        final next = <String, Object?>{
          'clipboardShield': prev?['clipboardShield'] == true,
          'networkBlocked': prev?['networkBlocked'] == true,
          'allowClipUntilMs': (prev?['allowClipUntilMs'] as num?)?.toInt() ?? 0,
          'blockedClipCount': (prev?['blockedClipCount'] as num?)?.toInt() ?? 0,
          'updatedAtMs': DateTime.now().millisecondsSinceEpoch,
          'proxyMode': mode,
          'proxyHost': mode == 'none' ? '' : (a['proxyHost'] ?? ''),
          'proxyPort': mode == 'none' ? 0 : ((a['proxyPort'] as num?)?.toInt() ?? 0),
          'proxyUser': mode == 'none' ? '' : (a['proxyUser'] ?? ''),
          'proxyPass': mode == 'none' ? '' : (a['proxyPass'] ?? ''),
          'proxyBypassLan': a['proxyBypassLan'] != false,
        };
        clonePrivacy[pk] = next;
        return {'r': 'ok', ...next};
      case 'testCloneProxy':
        return {
          'r': 'ok',
          'reachable': true,
          'latencyMs': 14,
          'mode': a['proxyMode'] ?? 'http',
        };
      case 'launchVirtualFreeform':
        if (!virtualAvailable) return {'r': 'engine_unavailable'};
        return {'r': 'ok', 'mode': a['mode'] ?? 'freeform'};
      case 'lanStartSend':
        lanSendActive = true;
        return {
          'r': 'ok',
          'active': true,
          'url': lanSendUrl,
          'host': '192.168.1.8',
          'port': 45678,
          'pin': '123456',
          'fileName': 'snap_test.aebak',
          'fileSize': 4096,
          'sha256': 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
          'expiresAtMs': DateTime.now().millisecondsSinceEpoch + 600000,
          'downloadCount': 0,
        };
      case 'lanStopSend':
        lanSendActive = false;
        return {'r': 'ok', 'active': false};
      case 'lanSendStatus':
        return lanSendActive
            ? {
                'r': 'ok',
                'active': true,
                'url': lanSendUrl,
                'host': '192.168.1.8',
                'port': 45678,
                'pin': '123456',
                'fileName': 'snap_test.aebak',
                'fileSize': 4096,
                'sha256': 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
                'expiresAtMs': DateTime.now().millisecondsSinceEpoch + 600000,
                'downloadCount': 1,
              }
            : {'r': 'ok', 'active': false};
      case 'lanReceive':
        return {
          'r': 'ok',
          'path': '/tmp/lan_recv_test.aebak',
          'fileSize': 4096,
          'sha256': 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',
          'preview': {
            'r': 'ok',
            'exportedAt': '2026-11-25T22:00:00Z',
            'clones': [
              {
                'packageName': 'com.tencent.mm',
                'userId': 0,
                'displayName': '微信',
                'hasApk': false,
                'exists': true,
              },
            ],
          },
        };
      case 'cloneUiDump':
        return {
          'ok': true,
          'pkg': 'com.tencent.mm',
          'userId': 0,
          'activity': 'LauncherUI',
          'nodes': [
            {'index': 0, 'text': '登录', 'clickable': true, 'editable': false, 'viewId': 'com.tencent.mm:id/login'},
          ],
        };
      case 'cloneUiClick':
        return {'ok': true, 'matchedIndex': 0, 'matchedText': a['text'] ?? ''};
      case 'cloneUiType':
        return {'ok': true, 'reason': 'typed'};
      case 'cloneUiBack':
        return {'ok': true};
      case 'sandboxServerStart':
        sandboxServerRunning = true;
        sandboxServerPort = (a['port'] as num?)?.toInt() ?? 18765;
        return {
          'r': 'ok',
          'running': sandboxServerRunning,
          'port': sandboxServerPort,
          'token': sandboxServerToken,
          'url': 'http://127.0.0.1:$sandboxServerPort/mcp',
          'toolCount': 15,
          'logs': <Object?>[
            {'ts': 1700000000000, 'method': 'server_start', 'detail': '127.0.0.1:$sandboxServerPort', 'ok': true},
          ],
        };
      case 'sandboxServerStop':
        sandboxServerRunning = false;
        return {'r': 'ok', 'running': false};
      case 'sandboxServerStatus':
        return {
          'r': 'ok',
          'running': sandboxServerRunning,
          'port': sandboxServerPort,
          'token': sandboxServerToken,
          'url': 'http://127.0.0.1:$sandboxServerPort/mcp',
          'toolCount': 15,
          'logs': sandboxServerRunning
              ? [
                  {'ts': 1700000000000, 'method': 'server_start', 'detail': '127.0.0.1:$sandboxServerPort', 'ok': true},
                ]
              : <Object?>[],
        };
      case 'sandboxServerRotateToken':
        sandboxServerToken = 'fedcba9876543210fedcba9876543210';
        return {
          'r': 'ok',
          'running': sandboxServerRunning,
          'port': sandboxServerPort,
          'token': sandboxServerToken,
          'url': 'http://127.0.0.1:$sandboxServerPort/mcp',
          'toolCount': 15,
          'logs': <Object?>[],
        };
      case 'getCloneEnv':
        final ek = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        return Map<String, Object?>.from(
          cloneEnv[ek] ?? const {'secureScreen': false, 'localeTag': '', 'timeZoneId': '', 'updatedAtMs': 0},
        );
      case 'setCloneEnv':
        final ek = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final envNext = <String, Object?>{
          'secureScreen': a['secureScreen'] == true,
          'localeTag': (a['localeTag'] as String?)?.trim() ?? '',
          'timeZoneId': (a['timeZoneId'] as String?)?.trim() ?? '',
          'updatedAtMs': DateTime.now().millisecondsSinceEpoch,
        };
        cloneEnv[ek] = envNext;
        return {'r': 'ok', ...envNext};
      case 'getCloneCompatMode':
        final pkg = a['pkg']?.toString() ?? '';
        final ck = '$pkg#${(a['userId'] as num?)?.toInt() ?? 0}';
        final local = cloneCompatMode[ck];
        final cloud = appCompatRules[pkg];
        final guard = cloneCrashGuard[ck];
        final effective = local ??
            cloud ??
            const {
              'compatMode': false,
              'universalBinderGuard': true,
              'skipWindowInsets': false,
              'updatedAtMs': 0,
            };
        return {
          ...effective,
          'crashCount': (guard?['crashCount'] as num?)?.toInt() ?? 0,
          'lastCrashReason': guard?['lastCrashReason']?.toString() ?? '',
          'autoRescued': guard?['autoRescued'] == true,
          'recommendShizuku': (guard?['recommendShizuku'] == true) || (cloud?['recommendShizuku'] == true),
          'cloudNote': cloud?['note']?.toString() ?? '',
          'fromCloudRule': local == null && cloud != null,
        };
      case 'setCloneCompatMode':
        final ck = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final compatNext = <String, Object?>{
          'compatMode': a['compatMode'] == true,
          'universalBinderGuard': a['universalBinderGuard'] != false,
          'skipWindowInsets': a['skipWindowInsets'] == true,
          'updatedAtMs': DateTime.now().millisecondsSinceEpoch,
        };
        cloneCompatMode[ck] = compatNext;
        return {'r': 'ok', ...compatNext};
      case 'clearCloneCrashGuard':
        final ck = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        cloneCrashGuard.remove(ck);
        return {'r': 'ok'};
      case 'getCloneNotificationRule':
        final nk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        return Map<String, Object?>.from(
          cloneNotifRules[nk] ?? const {'mute': false, 'redact': false, 'recordHistory': false, 'mutedCount': 0, 'updatedAtMs': 0},
        );
      case 'setCloneNotificationRule':
        final nk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final prevCnt = (cloneNotifRules[nk]?['mutedCount'] as num?)?.toInt() ?? 0;
        final nextNr = <String, Object?>{
          'mute': a['mute'] == true,
          'redact': a['redact'] == true,
          'recordHistory': a['recordHistory'] == true,
          'mutedCount': prevCnt,
          'updatedAtMs': DateTime.now().millisecondsSinceEpoch,
        };
        cloneNotifRules[nk] = nextNr;
        return {'r': 'ok', ...nextNr};
      case 'listCloneNotificationHistory':
        final fp = (a['pkg'] as String?)?.trim() ?? '';
        final fu = (a['userId'] as num?)?.toInt() ?? -1;
        final lim = (a['limit'] as num?)?.toInt() ?? 100;
        final filtered = cloneNotifHistory.where((h) {
          if (fp.isNotEmpty && h['pkg'] != fp) return false;
          if (fu >= 0 && ((h['userId'] as num?)?.toInt() ?? 0) != fu) return false;
          return true;
        }).take(lim).toList();
        return {'r': 'ok', 'items': filtered};
      case 'clearCloneNotificationHistory':
        final fp = (a['pkg'] as String?)?.trim() ?? '';
        final fu = (a['userId'] as num?)?.toInt() ?? -1;
        cloneNotifHistory.removeWhere((h) {
          final mp = fp.isEmpty || h['pkg'] == fp;
          final mu = fu < 0 || ((h['userId'] as num?)?.toInt() ?? 0) == fu;
          return mp && mu;
        });
        return {'r': 'ok'};
      case 'grantClipboardWindow':
        final pk = '${a['pkg']}#${(a['userId'] as num?)?.toInt() ?? 0}';
        final dur = (a['durationMs'] as num?)?.toInt() ?? 15000;
        final until = DateTime.now().millisecondsSinceEpoch + dur;
        final cur = clonePrivacy.putIfAbsent(pk, () => {
          'clipboardShield': true,
          'networkBlocked': false,
          'blockedClipCount': 0,
        });
        cur['allowClipUntilMs'] = until;
        cur['updatedAtMs'] = DateTime.now().millisecondsSinceEpoch;
        return {'r': 'ok', 'allowClipUntilMs': until};
      case 'listClonePrivacy':
        return clonePrivacy;
      case 'getCloneRunningStates':
        final req = (a['items'] as List?) ?? const [];
        final outItems = <Map<String, Object?>>[];
        var runningCount = 0;
        var totalMemKb = 0;
        for (final raw in req) {
          if (raw is! Map) continue;
          final pkg = raw['pkg']?.toString() ?? '';
          final uid = (raw['userId'] as num?)?.toInt() ?? 0;
          final k = '$pkg#$uid';
          final seed = cloneRuntimeSeed[k];
          final running = seed?['running'] == true;
          final memKb = running ? ((seed?['memoryKb'] as num?)?.toInt() ?? 0) : 0;
          if (running) runningCount++;
          totalMemKb += memKb;
          outItems.add({
            'pkg': pkg,
            'userId': uid,
            'running': running,
            'memoryKb': memKb,
          });
        }
        return {
          'r': 'ok',
          'runningCount': runningCount,
          'totalMemoryKb': totalMemKb,
          'items': outItems,
        };
      case 'getCloneRuntimeStats':
        final req = (a['items'] as List?) ?? const [];
        final outItems = <Map<String, Object?>>[];
        var runningCount = 0;
        var totalMemKb = 0;
        var totalDataBytes = 0;
        var totalSnapBytes = 0;
        for (final raw in req) {
          if (raw is! Map) continue;
          final pkg = raw['pkg']?.toString() ?? '';
          final uid = (raw['userId'] as num?)?.toInt() ?? 0;
          final k = '$pkg#$uid';
          final seed = cloneRuntimeSeed[k];
          final running = seed?['running'] == true;
          final memKb = running ? ((seed?['memoryKb'] as num?)?.toInt() ?? 0) : 0;
          final dataB = (seed?['dataBytes'] as num?)?.toInt() ?? 0;
          var snapB = 0;
          for (final s in cloneSnapshots[k] ?? const []) {
            snapB += (s['sizeBytes'] as num?)?.toInt() ?? 0;
          }
          if (running) runningCount++;
          totalMemKb += memKb;
          totalDataBytes += dataB;
          totalSnapBytes += snapB;
          outItems.add({
            'pkg': pkg,
            'userId': uid,
            'running': running,
            'pids': seed?['pids'] ?? const <int>[],
            'memoryKb': memKb,
            'dataBytes': dataB,
            'snapshotBytes': snapB,
          });
        }
        return {
          'r': 'ok',
          'runningCount': runningCount,
          'totalMemoryKb': totalMemKb,
          'totalDataBytes': totalDataBytes,
          'totalSnapshotBytes': totalSnapBytes,
          'items': outItems,
        };
      case 'stopAllVirtualClones':
        final req = (a['items'] as List?) ?? const [];
        var stopped = 0;
        var freed = 0;
        for (final raw in req) {
          if (raw is! Map) continue;
          final k = '${raw['pkg']}#${(raw['userId'] as num?)?.toInt() ?? 0}';
          final seed = cloneRuntimeSeed[k];
          if (seed != null && seed['running'] == true) {
            stopped++;
            freed += (seed['memoryKb'] as num?)?.toInt() ?? 0;
            seed['running'] = false;
            seed['memoryKb'] = 0;
            seed['pids'] = <int>[];
          }
        }
        return {'r': 'ok', 'stopped': stopped, 'freedMemoryKb': freed};
      case 'getAutoMacroConfig':
        return {
          ...autoMacroConfig,
          'excludedCloneUids': List<String>.from(autoMacroConfig['excludedCloneUids'] as List? ?? const <String>[]),
          'hostMacroPackages': List<String>.from(autoMacroConfig['hostMacroPackages'] as List? ?? const <String>[]),
          'hostMacroExcludedPackages': List<String>.from(
            autoMacroConfig['hostMacroExcludedPackages'] as List? ?? const <String>[],
          ),
          'stats': Map<String, Object?>.from(autoMacroConfig['stats'] as Map? ?? const <String, Object?>{}),
        };
      case 'setAutoMacroConfig':
        final prev = autoMacroConfig;
        final prevStats = Map<String, Object?>.from(prev['stats'] as Map? ?? const <String, Object?>{});
        final rawExcluded = a['excludedCloneUids'];
        final nextExcluded = rawExcluded is List
            ? rawExcluded.map((e) => e.toString().trim()).where((e) => e.isNotEmpty).toSet().toList()
            : List<String>.from(prev['excludedCloneUids'] as List? ?? const <String>[]);
        final rawHostPkgs = a['hostMacroPackages'];
        final nextHostPkgs = rawHostPkgs is List
            ? rawHostPkgs.map((e) => e.toString().trim()).where((e) => e.isNotEmpty).toSet().toList()
            : List<String>.from(prev['hostMacroPackages'] as List? ?? const <String>[]);
        final rawHostExcl = a['hostMacroExcludedPackages'];
        final nextHostExcl = rawHostExcl is List
            ? rawHostExcl.map((e) => e.toString().trim()).where((e) => e.isNotEmpty).toSet().toList()
            : List<String>.from(prev['hostMacroExcludedPackages'] as List? ?? const <String>[]);
        autoMacroConfig = {
          'autoSkipSplash': a['autoSkipSplash'] != false,
          'autoLogin': a['autoLogin'] != false,
          'autoClickCustom': a['autoClickCustom'] == true,
          'customClickText': (a['customClickText'] as String?)?.trim() ?? '',
          'autoDismissUpdate': a['autoDismissUpdate'] is bool ? a['autoDismissUpdate'] as bool : prev['autoDismissUpdate'] != false,
          'autoDismissTeenMode': a['autoDismissTeenMode'] is bool ? a['autoDismissTeenMode'] as bool : prev['autoDismissTeenMode'] != false,
          'autoDismissReview': a['autoDismissReview'] is bool ? a['autoDismissReview'] as bool : prev['autoDismissReview'] == true,
          'autoAgreeLogin': a['autoAgreeLogin'] is bool ? a['autoAgreeLogin'] as bool : prev['autoAgreeLogin'] != false,
          'autoSwitchPasswordLogin': a['autoSwitchPasswordLogin'] is bool
              ? a['autoSwitchPasswordLogin'] as bool
              : prev['autoSwitchPasswordLogin'] != false,
          'autoFillTotp': a['autoFillTotp'] is bool ? a['autoFillTotp'] as bool : prev['autoFillTotp'] != false,
          'customClickOncePerDay': a['customClickOncePerDay'] is bool
              ? a['customClickOncePerDay'] as bool
              : prev['customClickOncePerDay'] == true,
          'autoSkipHongguoAds': a['autoSkipHongguoAds'] is bool
              ? a['autoSkipHongguoAds'] as bool
              : prev['autoSkipHongguoAds'] != false,
          'excludedCloneUids': nextExcluded,
          'hostMacroEnabled': a['hostMacroEnabled'] is bool
              ? a['hostMacroEnabled'] as bool
              : prev['hostMacroEnabled'] == true,
          'hostMacroScope': a['hostMacroScope']?.toString() == 'all'
              ? 'all'
              : (a['hostMacroScope']?.toString() == 'selected'
                  ? 'selected'
                  : (prev['hostMacroScope']?.toString() ?? 'selected')),
          'hostMacroAutoLogin': a['hostMacroAutoLogin'] is bool
              ? a['hostMacroAutoLogin'] as bool
              : prev['hostMacroAutoLogin'] == true,
          'hostMacroPackages': nextHostPkgs,
          'hostMacroExcludedPackages': nextHostExcl,
          'updatedAtMs': DateTime.now().millisecondsSinceEpoch,
          'stats': prevStats,
        };
        return {
          'r': 'ok',
          ...autoMacroConfig,
          'excludedCloneUids': List<String>.from(autoMacroConfig['excludedCloneUids'] as List),
          'hostMacroPackages': List<String>.from(autoMacroConfig['hostMacroPackages'] as List),
          'hostMacroExcludedPackages': List<String>.from(autoMacroConfig['hostMacroExcludedPackages'] as List),
          'stats': Map<String, Object?>.from(prevStats),
        };
      case 'resetAutoMacroStats':
        final emptyStats = <String, Object?>{
          'splashSkipped': 0,
          'popupsDismissed': 0,
          'autoLogins': 0,
          'totpFilled': 0,
          'customClicked': 0,
          'hongguoAdsSkipped': 0,
          'lastHitAtMs': 0,
        };
        autoMacroConfig = {
          ...autoMacroConfig,
          'stats': emptyStats,
        };
        return {'r': 'ok', 'stats': Map<String, Object?>.from(emptyStats)};
      case 'getHostMacroDiagnostics':
        if (hostMacroDiagnostics != null) {
          return Map<String, Object?>.from(hostMacroDiagnostics!);
        }
        return {
          'connected': (a11yOn == true) && a11yConnected,
          'canPerformGestures': a11yGestures,
          'hostEnabled': autoMacroConfig['hostMacroEnabled'] == true,
          'hostScope': autoMacroConfig['hostMacroScope']?.toString() ?? 'selected',
          'selectedCount': (autoMacroConfig['hostMacroPackages'] as List? ?? const []).length,
          'selectedPackages': List<String>.from(autoMacroConfig['hostMacroPackages'] as List? ?? const <String>[]),
          'autoSkipSplash': autoMacroConfig['autoSkipSplash'] != false,
          'autoSkipHongguoAds': autoMacroConfig['autoSkipHongguoAds'] != false,
          'eventCount': 0,
          'lastEventAtMs': 0,
          'lastEventPkg': '',
          'lastEventAllowed': false,
          'lastRejectReason': '',
          'lastEvalNodes': 0,
          'lastEvalAct': '',
          'lastDecision': '',
          'lastActionMethod': '',
        };
      case 'webdavGetConfig':
        return Map<String, Object?>.from(webdavConfig);
      case 'webdavSaveConfig':
        webdavConfig = {
          'serverUrl': (a['serverUrl'] as String?)?.trim() ?? '',
          'username': (a['username'] as String?)?.trim() ?? '',
          'password': (a['password'] as String?) ?? '',
          'remotePath': ((a['remotePath'] as String?)?.trim().isNotEmpty == true)
              ? (a['remotePath'] as String).trim()
              : '/AlterEgo/alter_ego_backup.json.enc',
          'lastSyncMs': (webdavConfig['lastSyncMs'] as num?)?.toInt() ?? 0,
        };
        return {'r': 'ok', ...webdavConfig};
      case 'webdavTest':
        final u = (a['serverUrl'] as String?)?.trim() ?? '';
        if (!u.startsWith('https://') && !u.startsWith('http://192.168.')) {
          return {'r': 'invalid', 'detail': 'WebDAV 地址无效'};
        }
        return {'r': 'ok', 'status': 207, 'detail': '连接成功（HTTP 207）'};
      case 'webdavUpload':
        final pass = (a['passphrase'] as String?) ?? '';
        if (pass.length < 4) return {'r': 'invalid', 'detail': '加密口令至少需要 4 位'};
        webdavUploadedBackup = (a['content'] as String?) ?? '';
        final nowSync = DateTime.now().millisecondsSinceEpoch;
        webdavConfig = {...webdavConfig, 'lastSyncMs': nowSync};
        return {'r': 'ok', 'bytes': webdavUploadedBackup.length + 32, 'lastSyncMs': nowSync};
      case 'webdavDownload':
        final dlPass = (a['passphrase'] as String?) ?? '';
        if (dlPass.length < 4) return {'r': 'invalid', 'detail': '解密口令至少需要 4 位'};
        if (webdavUploadedBackup.isEmpty) return {'r': 'download_failed', 'detail': '云端尚未上传备份'};
        return {'r': 'ok', 'content': webdavUploadedBackup, 'bytes': webdavUploadedBackup.length};
      case 'wirelessAdbStatus':
        return _wirelessStatusMap();
      case 'wirelessAdbStartPairing':
        wirelessAdbPairingServiceRunning = true;
        return _wirelessStatusMap();
      case 'wirelessAdbStopPairing':
        wirelessAdbPairingServiceRunning = false;
        wirelessAdbDiscoveredPort = -1;
        return _wirelessStatusMap();
      case 'wirelessAdbPair':
        final port = (a['port'] as num?)?.toInt() ?? -1;
        final code = (a['code']?.toString() ?? '').replaceAll(RegExp(r'[\s-]'), '');
        if (port < 1 || port > 65535 || !RegExp(r'^\d{6}$').hasMatch(code)) {
          wirelessAdbLastError = '请输入正确的端口或 6 位配对码';
          return {'r': 'error', 'detail': wirelessAdbLastError, 'status': _wirelessStatusMap()};
        }
        wirelessAdbPaired = true;
        wirelessAdbConnected = true;
        wirelessAdbPairingServiceRunning = false;
        wirelessAdbLastError = '';
        return {'r': 'ok', 'connected': true, 'status': _wirelessStatusMap()};
      case 'wirelessAdbConnect':
        lastWirelessConnectPort = (a['port'] as num?)?.toInt();
        if (!wirelessAdbPaired) {
          wirelessAdbLastError = '尚未完成配对';
          return {'r': 'pairing_required', 'detail': wirelessAdbLastError, 'status': _wirelessStatusMap()};
        }
        wirelessAdbConnected = true;
        wirelessAdbLastError = '';
        return {'r': 'ok', 'connected': true, 'status': _wirelessStatusMap()};
      case 'wirelessAdbDisconnect':
        wirelessAdbConnected = false;
        return {'r': 'ok', 'status': _wirelessStatusMap()};
      case 'openWirelessDebuggingSettings':
        return true;
      case 'shizukuCloneStatus':
        final shizukuReady = shizukuCloneRunning && shizukuCloneGranted;
        final anyReady = shizukuReady || wirelessAdbConnected;
        return {
          'installed': shizukuCloneInstalled,
          'running': shizukuCloneRunning,
          'granted': anyReady,
          'shizukuGranted': shizukuReady,
          'backend': wirelessAdbConnected ? 'builtin_adb' : (shizukuReady ? 'shizuku' : 'none'),
          'wirelessAdb': _wirelessStatusMap(),
          'users': anyReady ? shizukuUsers : <Object?>[],
        };
      case 'shizukuCloneRequestPermission':
        if (!shizukuCloneRunning) return 'not_running';
        shizukuCloneGranted = true;
        return 'ok';
      case 'shizukuCloneEnsureUser':
        if (!shizukuCloneGranted && !wirelessAdbConnected) {
          return {'r': 'not_granted', 'detail': '请先激活内置无线调试或授权 Shizuku'};
        }
        if (shizukuUsers.isEmpty) {
          shizukuUsers.add({'id': 999, 'name': 'AlterEgoClone', 'flags': '1000010', 'kind': 'clone'});
        }
        final uid = (shizukuUsers.first['id'] as num).toInt();
        return {'r': 'ok', 'userId': uid, 'created': true};
      case 'shizukuCloneListApps':
        final uid = (a['userId'] as num?)?.toInt() ?? -1;
        return {'r': 'ok', 'userId': uid, 'apps': shizukuUserApps[uid] ?? <Object?>[]};
      case 'shizukuCloneInstall':
        final pkg = a['pkg']?.toString() ?? '';
        final uid = (a['userId'] as num?)?.toInt() ?? 999;
        final list = shizukuUserApps.putIfAbsent(uid, () => []);
        if (!list.any((e) => e['pkg'] == pkg)) {
          final found = personal.firstWhere((e) => e['pkg'] == pkg, orElse: () => app(pkg, pkg));
          list.add({'pkg': pkg, 'label': found['label'] ?? pkg});
        }
        return {'r': 'ok', 'pkg': pkg, 'userId': uid};
      case 'shizukuCloneLaunch':
        return {'r': 'ok'};
      case 'shizukuCloneUninstall':
        final pkg = a['pkg']?.toString() ?? '';
        final uid = (a['userId'] as num?)?.toInt() ?? 999;
        shizukuUserApps[uid]?.removeWhere((e) => e['pkg'] == pkg);
        return {'r': 'ok'};
      case 'syncOemCompatRules':
        lastSyncedOemRulesJson = (a['rulesJson'] as String?) ?? '';
        try {
          final parsed = jsonDecode(lastSyncedOemRulesJson);
          if (parsed is Map && parsed['version'] is num) {
            oemCompatRuleVersion = (parsed['version'] as num).toInt();
          }
        } catch (_) {}
        return {'r': 'ok', 'version': oemCompatRuleVersion, 'families': 1};
      case 'getOemCompatRulesStatus':
        return {'version': oemCompatRuleVersion};
      case 'syncAppCompatRules':
        lastSyncedAppCompatRulesJson = (a['rulesJson'] as String?) ?? '';
        var appCount = 0;
        try {
          final parsed = jsonDecode(lastSyncedAppCompatRulesJson);
          if (parsed is Map) {
            if (parsed['version'] is num) {
              appCompatRuleVersion = (parsed['version'] as num).toInt();
            }
            final appsObj = parsed['apps'];
            if (appsObj is Map) {
              appCompatRules.clear();
              for (final e in appsObj.entries) {
                if (e.value is Map) {
                  appCompatRules['${e.key}'] = {
                    for (final kv in (e.value as Map).entries) '${kv.key}': kv.value,
                  };
                  appCount++;
                }
              }
            }
          }
        } catch (_) {}
        return {'r': 'ok', 'version': appCompatRuleVersion, 'apps': appCount};
      case 'getDeviceMeta':
        return Map<String, Object?>.from(deviceMetaSeed);
      case 'collectDiagnosticPayload':
        return Map<String, Object?>.from(diagnosticPayloadSeed);
      case 'openFile':
        final rawMimes = a['mimeTypes'];
        lastOpenFileMimeTypes = rawMimes is List ? [for (final m in rawMimes) '$m'] : null;
        return openFileResult;
      case 'saveFile':
        lastSavedFileName = a['name']?.toString();
        lastSavedFileContent = a['content']?.toString();
        lastSavedFileMimeType = a['mimeType']?.toString();
        return saveFileResult;
      case 'shareFile':
        return shareFileResult;
      case 'runLinkGate':
        if (linkGateCancelled) {
          return {'r': 'cancelled', 'error': '用户取消验证'};
        }
        return {'r': 'ok', 'gateToken': linkGateTokenResult};
      default:
        return null;
    }
  }

  Map<String, Object?> _wirelessStatusMap() => {
        'sdkInt': 35,
        'pairingSupported': wirelessAdbPairingSupported,
        'paired': wirelessAdbPaired,
        'connected': wirelessAdbConnected,
        'pairingServiceRunning': wirelessAdbPairingServiceRunning,
        'notificationsEnabled': wirelessAdbNotificationsEnabled,
        'discoveredPairingHost': wirelessAdbDiscoveredHost,
        'discoveredPairingPort': wirelessAdbDiscoveredPort,
        'lastHost': '127.0.0.1',
        'lastConnectPort': wirelessAdbPaired ? 41234 : -1,
        'lastError': wirelessAdbLastError,
        'hostIp': '127.0.0.1',
      };

  /// 原生 → Dart 事件。
  static Future<void> emit(String method, Object? args) async {
    await TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger.handlePlatformMessage(
      channel.name,
      const StandardMethodCodec().encodeMethodCall(MethodCall(method, args)),
      (_) {},
    );
  }
}
