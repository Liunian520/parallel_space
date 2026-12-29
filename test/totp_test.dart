import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/services/totp.dart';
import 'package:parallel_space/services/vault_group.dart';

String _toBase32(List<int> bytes) {
  const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  final sb = StringBuffer();
  var buffer = 0;
  var bits = 0;
  for (final b in bytes) {
    buffer = (buffer << 8) | (b & 0xff);
    bits += 8;
    while (bits >= 5) {
      bits -= 5;
      sb.write(alphabet[(buffer >> bits) & 0x1f]);
    }
  }
  if (bits > 0) {
    sb.write(alphabet[(buffer << (5 - bits)) & 0x1f]);
  }
  return sb.toString();
}

void main() {
  final secret20 = _toBase32(ascii.encode('12345678901234567890'));
  final secret32 = _toBase32(ascii.encode('12345678901234567890123456789012'));
  final secret64 = _toBase32(
    ascii.encode('1234567890123456789012345678901234567890123456789012345678901234'),
  );

  group('TotpEngine RFC 6238 & 解析', () {
    test('RFC 6238 Appendix B 向量与 Java 端逐位一致', () {
      const times = [59, 1111111109, 1111111111, 1234567890, 2000000000];
      const sha1Expected = ['94287082', '07081804', '14050471', '89005924', '69279037'];
      const sha256Expected = ['46119246', '68084774', '67062674', '91819424', '90698825'];
      const sha512Expected = ['90693936', '25091201', '99943326', '93441116', '38618901'];

      for (var i = 0; i < times.length; i++) {
        final t = times[i];
        final c1 = TotpEngine.generateAtEpochSeconds(
          'otpauth://totp/Test?secret=$secret20&digits=8&period=30&algorithm=SHA1',
          t,
        );
        final c256 = TotpEngine.generateAtEpochSeconds(
          'otpauth://totp/Test?secret=$secret32&digits=8&period=30&algorithm=SHA256',
          t,
        );
        final c512 = TotpEngine.generateAtEpochSeconds(
          'otpauth://totp/Test?secret=$secret64&digits=8&period=30&algorithm=SHA512',
          t,
        );

        expect(c1?.code, sha1Expected[i], reason: 'SHA1 t=$t');
        expect(c256?.code, sha256Expected[i], reason: 'SHA256 t=$t');
        expect(c512?.code, sha512Expected[i], reason: 'SHA512 t=$t');
      }

      final c6 = TotpEngine.generateAtEpochSeconds(secret20, 59);
      expect(c6?.code, '287082');
    });

    test('Base32 清洗、otpauth 归一化与自定义参数保留', () {
      expect(
        TotpEngine.canonicalize(' jbsw y3dp-ehpk 3pxp == '),
        'JBSWY3DPEHPK3PXP',
      );
      expect(
        TotpEngine.canonicalize(
          'otpauth://totp/Google:alice%40example.com?secret=$secret20&issuer=Google&digits=6&period=30&algorithm=SHA1',
        ),
        secret20,
      );
      expect(
        TotpEngine.canonicalize(
          'otpauth://totp/Custom?secret=jbswy3dpehpk3pxp&digits=8&period=60&algorithm=sha256',
        ),
        'otpauth://totp/AlterEgo?secret=JBSWY3DPEHPK3PXP&digits=8&period=60&algorithm=SHA256',
      );
    });

    test('非法输入全部拒绝', () {
      for (final bad in [
        '',
        '   ',
        '12345678',
        'JBSW=3DP',
        'GEZD',
        'otpauth://hotp/Foo?secret=$secret20',
        'otpauth://totp/Foo?secret=$secret20&digits=7',
        'otpauth://totp/Foo?secret=$secret20&period=5',
        'otpauth://totp/Foo?secret=$secret20&period=301',
        'otpauth://totp/Foo?secret=$secret20&algorithm=MD5',
      ]) {
        expect(TotpEngine.parseInput(bad), isNull, reason: 'should reject $bad');
        expect(TotpEngine.canonicalize(bad), isNull);
        expect(TotpEngine.generateAtEpochSeconds(bad, 59), isNull);
      }
    });

    test('倒计时边界与格式化输出', () {
      expect(TotpEngine.generateAtEpochSeconds(secret20, 0)?.remainingSeconds, 30);
      expect(TotpEngine.generateAtEpochSeconds(secret20, 29)?.remainingSeconds, 1);
      expect(TotpEngine.generateAtEpochSeconds(secret20, 30)?.remainingSeconds, 30);
      expect(
        TotpEngine.generateAtEpochSeconds('otpauth://totp/X?secret=$secret20&period=60', 61)?.remainingSeconds,
        59,
      );

      expect(TotpEngine.formatCode('081804'), '081 804');
      expect(TotpEngine.formatCode('94287082'), '9428 7082');
      expect(TotpEngine.formatCode('12345'), '12345');
    });

    test('VaultEntry 解析 totp 且搜索不匹配密钥原文', () {
      final entry = VaultEntry.fromMap({
        'id': 'v1',
        'pkg': 'com.example.app',
        'clone': '工作号',
        'label': '主账号',
        'user': 'alice',
        'pass': 'secret-pass',
        'note': '备忘',
        'totp': 'JBSWY3DPEHPK3PXP',
      })!;
      final noTotp = VaultEntry.fromMap({
        'id': 'v2',
        'pkg': 'com.example.app',
        'label': '备用',
        'user': 'bob',
      })!;
      expect(entry.totp, 'JBSWY3DPEHPK3PXP');
      expect(noTotp.totp, '');

      expect(filterVaultEntries([entry], 'JBSWY3DP'), isEmpty);
      expect(filterVaultEntries([entry], 'secret-pass'), isEmpty);
      expect(filterVaultEntries([entry], 'alice'), hasLength(1));
    });
  });
}
