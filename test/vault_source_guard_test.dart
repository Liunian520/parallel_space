import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/services/backup_codec.dart';

void main() {
  final overlay = File(
    'android/app/src/main/kotlin/com/parallelspace/parallel_space/ToolboxOverlayService.kt',
  ).readAsStringSync();
  final kotlinRoot = Directory('android/app/src/main/kotlin');
  final heading = File(
    'android/app/src/main/java/com/parallelspace/parallel_space/VaultAppHeading.java',
  ).readAsStringSync();
  final vaultGroup = File('lib/services/vault_group.dart').readAsStringSync();
  final detail = File('lib/screens/clone_detail_screen.dart').readAsStringSync();
  final store = File(
    'android/app/src/main/kotlin/com/parallelspace/parallel_space/VaultStore.kt',
  ).readAsStringSync();

  test('悬浮窗保持不可聚焦，分段不新增输入、写回或重建', () {
    expect(overlay.contains('FLAG_NOT_FOCUSABLE'), isTrue);
    expect(overlay.contains('VaultAppHeading.sections'), isTrue);
    expect(overlay.contains('cu == uid || (cu == pkg && CloneId.userId(uid) == 0)'), isTrue);
    expect(overlay.contains('e.pkg == pkg && CloneId.userId(uid) == 0'), isTrue);
    expect('requestRebuild("label_memo")'.allMatches(overlay).length, 1);
    for (final banned in ['EditText', 'SearchView', '未安装', 'reliablyUninstalled', 'VaultStore.persist', 'VaultStore.upsert']) {
      expect(overlay.contains(banned), isFalse, reason: banned);
    }
    final resolve = overlay.substring(
      overlay.indexOf('private fun resolveSectionHeading'),
      overlay.indexOf('private fun lookupSectionHeading'),
    );
    expect(resolve.contains('requestRebuild'), isFalse);
    expect(resolve.contains('refreshVaultAsync'), isFalse);
    expect(resolve.contains('invalidateCache'), isFalse);
    expect(resolve.contains('ToolboxCrashLog'), isFalse);
  });

  test('Kotlin 主源码不把查找失败写成未安装', () {
    final files = kotlinRoot
        .listSync(recursive: true)
        .whereType<File>()
        .where((f) => f.path.endsWith('.kt'));
    for (final file in files) {
      final text = file.readAsStringSync();
      expect(text.contains('未安装'), isFalse, reason: file.path);
      expect(text.contains('reliablyUninstalled'), isFalse, reason: file.path);
    }
  });

  test('未安装三个字只出现在可靠卸载的返回值附近', () {
    final lines = heading.split('\n');
    final hits = [
      for (var i = 0; i < lines.length; i++)
        if (lines[i].contains('未安装')) i,
    ];
    expect(hits, isNotEmpty);
    for (final i in hits) {
      final from = i >= 3 ? i - 3 : 0;
      final window = lines.sublist(from, i + 1).join('\n');
      expect(window.contains('RELIABLY_UNINSTALLED'), isTrue, reason: lines[i]);
    }
  });

  test('搜索实现不读取密码与2FA密钥字段', () {
    final start = vaultGroup.indexOf('List<VaultEntry> filterVaultEntries(');
    final end = vaultGroup.indexOf('/// 合并多源条目');
    final body = vaultGroup.substring(start, end);
    expect(body.contains('.password'), isFalse);
    expect(body.contains("['pass']"), isFalse);
    expect(body.contains('.totp'), isFalse);
    expect(body.contains("['totp']"), isFalse);
    expect(body.contains('label'), isTrue);
    expect(body.contains('username'), isTrue);
    expect(body.contains('packageName'), isTrue);
    expect(body.contains('note'), isTrue);
    expect(body.contains('cloneUid'), isTrue);
  });

  test('分身详情入口和密码本存储核心不变量保持一致', () {
    expect(
      detail.contains('openVaultScreen(context, initialPackage: c.uid, openEditor: true)'),
      isTrue,
    );
    expect(store.contains('vault_plain.json'), isTrue);
    expect(store.contains('.tmp'), isTrue);
    expect(store.contains('TotpEngine.canonicalize'), isTrue);
    expect(store.contains('mergeById'), isTrue);
    expect(store.contains('"totp"'), isTrue);
  });

  test('应用名读取一次返回完整结果，不在 catch 里重写 val', () {
    final controller = File(
      'android/app/src/main/kotlin/com/parallelspace/parallel_space/ToolboxController.kt',
    ).readAsStringSync();
    final start = controller.indexOf('private fun appLabelState');
    final end = controller.indexOf('private class AppLabelLookup');
    expect(start, greaterThan(0));
    expect(end, greaterThan(start));
    final body = controller.substring(start, end);
    expect(RegExp(r'^\s*(kind|label)\s*=', multiLine: true).hasMatch(body), isFalse);
    expect(body.contains('NameNotFoundException'), isTrue);
    expect(body.contains('kindFromLookup(false, null, true, false)'), isTrue);
    expect(body.contains('kindFromLookup(false, null, false, true)'), isTrue);
    expect(body.contains('channelLabel'), isTrue);
    expect(body.contains('ToolboxCrashLog'), isFalse);
    expect(body.contains('print('), isFalse);
  });

  test('配置备份白名单不含搜索词', () {
    expect(
      BackupCodec.settingKeys,
      {
        'title',
        'theme',
        'dyn',
        'seed',
        'fx',
        'updAuto',
        'toolbox',
        'toolboxOnlyInClone',
        'analytics',
        'tapOpen',
        'homeLayout',
      },
    );
  });
}
