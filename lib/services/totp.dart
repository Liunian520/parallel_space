import 'dart:typed_data';

import 'package:crypto/crypto.dart';

class TotpSpec {
  const TotpSpec({
    required this.secretBase32,
    this.digits = TotpEngine.defaultDigits,
    this.period = TotpEngine.defaultPeriod,
    this.algorithm = TotpEngine.defaultAlgorithm,
  });

  final String secretBase32;
  final int digits;
  final int period;
  final String algorithm;
}

class TotpCode {
  const TotpCode({
    required this.code,
    required this.remainingSeconds,
    required this.period,
  });

  final String code;
  final int remainingSeconds;
  final int period;
}

/// 离线 RFC 6238 TOTP 引擎（与原生 TotpEngine.java 保持逐位一致）。
class TotpEngine {
  TotpEngine._();

  static const int defaultDigits = 6;
  static const int defaultPeriod = 30;
  static const String defaultAlgorithm = 'SHA1';
  static const int _minSecretBytes = 4;

  static TotpSpec? parseInput(String raw) {
    final trimmed = raw.trim();
    if (trimmed.isEmpty) return null;

    if (trimmed.toLowerCase().startsWith('otpauth://')) {
      return _parseOtpAuth(trimmed);
    }
    final clean = _cleanBase32(trimmed);
    if (clean == null || _decodeBase32(clean) == null) return null;
    return TotpSpec(secretBase32: clean);
  }

  static TotpSpec? _parseOtpAuth(String raw) {
    final Uri uri;
    try {
      uri = Uri.parse(raw);
    } catch (_) {
      return null;
    }
    if (uri.scheme.toLowerCase() != 'otpauth') return null;
    if (uri.host.toLowerCase() != 'totp') return null;
    if (uri.queryParameters.isEmpty) return null;

    String? secret;
    var digits = defaultDigits;
    var period = defaultPeriod;
    var algorithm = defaultAlgorithm;

    for (final entry in uri.queryParameters.entries) {
      final k = entry.key.toLowerCase();
      final v = entry.value;
      if (k == 'secret') {
        secret = v;
      } else if (k == 'digits') {
        final d = int.tryParse(v.trim());
        if (d != 6 && d != 8) return null;
        digits = d!;
      } else if (k == 'period') {
        final p = int.tryParse(v.trim());
        if (p == null || p < 10 || p > 300) return null;
        period = p;
      } else if (k == 'algorithm') {
        final alg = v.trim().toUpperCase();
        if (alg != 'SHA1' && alg != 'SHA256' && alg != 'SHA512') return null;
        algorithm = alg;
      }
    }

    if (secret == null) return null;
    final clean = _cleanBase32(secret);
    if (clean == null || _decodeBase32(clean) == null) return null;
    return TotpSpec(
      secretBase32: clean,
      digits: digits,
      period: period,
      algorithm: algorithm,
    );
  }

  static String? canonicalize(String raw) {
    final spec = parseInput(raw);
    if (spec == null) return null;
    if (spec.digits == defaultDigits &&
        spec.period == defaultPeriod &&
        spec.algorithm == defaultAlgorithm) {
      return spec.secretBase32;
    }
    return 'otpauth://totp/AlterEgo?secret=${spec.secretBase32}'
        '&digits=${spec.digits}&period=${spec.period}&algorithm=${spec.algorithm}';
  }

  static TotpCode? generate(String raw, {DateTime? now}) {
    final epochSeconds = (now ?? DateTime.now()).millisecondsSinceEpoch ~/ 1000;
    return generateAtEpochSeconds(raw, epochSeconds);
  }

  static TotpCode? generateAtEpochSeconds(String raw, int epochSeconds) {
    final spec = parseInput(raw);
    if (spec == null) return null;
    final key = _decodeBase32(spec.secretBase32);
    if (key == null) return null;

    final period = spec.period;
    final counter = epochSeconds >= 0
        ? epochSeconds ~/ period
        : (epochSeconds - period + 1) ~/ period;
    final elapsed = ((epochSeconds % period) + period) % period;
    final remaining = period - elapsed;

    final msg = Uint8List(8);
    var c = counter;
    for (var i = 7; i >= 0; i--) {
      msg[i] = c & 0xff;
      c = c >> 8;
    }

    final hashAlg = switch (spec.algorithm) {
      'SHA256' => sha256,
      'SHA512' => sha512,
      _ => sha1,
    };
    final digest = Hmac(hashAlg, key).convert(msg).bytes;
    final offset = digest.last & 0x0f;
    final binary = ((digest[offset] & 0x7f) << 24) |
        ((digest[offset + 1] & 0xff) << 16) |
        ((digest[offset + 2] & 0xff) << 8) |
        (digest[offset + 3] & 0xff);

    var mod = 1;
    for (var i = 0; i < spec.digits; i++) {
      mod *= 10;
    }
    final otp = (binary & 0x7fffffff) % mod;
    return TotpCode(
      code: otp.toString().padLeft(spec.digits, '0'),
      remainingSeconds: remaining,
      period: period,
    );
  }

  static String formatCode(String code) {
    if (code.length == 6) return '${code.substring(0, 3)} ${code.substring(3)}';
    if (code.length == 8) return '${code.substring(0, 4)} ${code.substring(4)}';
    return code;
  }

  static String? _cleanBase32(String input) {
    final sb = StringBuffer();
    var sawPadding = false;
    for (var i = 0; i < input.length; i++) {
      final code = input.codeUnitAt(i);
      if (code == 0x20 || code == 0x09 || code == 0x0d || code == 0x0a || code == 0x2d) {
        continue;
      }
      if (code == 0x3d) {
        sawPadding = true;
        continue;
      }
      if (sawPadding) return null;
      final upper = (code >= 0x61 && code <= 0x7a) ? code - 32 : code;
      final validAlpha = upper >= 0x41 && upper <= 0x5a;
      final validDigit = upper >= 0x32 && upper <= 0x37;
      if (!validAlpha && !validDigit) return null;
      sb.writeCharCode(upper);
    }
    return sb.isEmpty ? null : sb.toString();
  }

  static Uint8List? _decodeBase32(String cleanUpper) {
    if (cleanUpper.isEmpty) return null;
    final out = <int>[];
    var buffer = 0;
    var bitsLeft = 0;
    for (var i = 0; i < cleanUpper.length; i++) {
      final code = cleanUpper.codeUnitAt(i);
      final int val;
      if (code >= 0x41 && code <= 0x5a) {
        val = code - 0x41;
      } else if (code >= 0x32 && code <= 0x37) {
        val = 26 + (code - 0x32);
      } else {
        return null;
      }
      buffer = (buffer << 5) | val;
      bitsLeft += 5;
      if (bitsLeft >= 8) {
        bitsLeft -= 8;
        out.add((buffer >> bitsLeft) & 0xff);
      }
    }
    if (out.length < _minSecretBytes) return null;
    return Uint8List.fromList(out);
  }
}
