import 'dart:convert';
import 'dart:typed_data';

/// 纯 Dart 离线 QR 二维码矩阵生成器（ISO/IEC 18004 Byte 模式，容错等级 M，支持 Version 1–6）。
/// 不依赖任何外部 pub 插件，足以编码最长 106 UTF-8 字节的 `aebak://` 快传链接。
class QrMatrix {
  QrMatrix._(this.version, this.size, this._modules);

  final int version;
  final int size;
  final List<bool> _modules;

  bool isDark(int row, int col) {
    if (row < 0 || col < 0 || row >= size || col >= size) return false;
    return _modules[row * size + col];
  }

  static QrMatrix encode(String text) {
    final bytes = utf8.encode(text);
    final spec = _selectSpec(bytes.length);
    final codewords = _buildCodewords(bytes, spec);

    final size = 17 + 4 * spec.version;
    final reserved = List<bool>.filled(size * size, false);
    final base = List<bool>.filled(size * size, false);

    _drawFinderPatterns(base, reserved, size);
    _drawAlignmentPatterns(base, reserved, size, spec.alignPositions);
    _drawTimingPatterns(base, reserved, size);
    _reserveFormatAreas(base, reserved, size);
    _placeDataBits(base, reserved, size, codewords);

    var bestMask = 0;
    var bestPenalty = 1 << 30;
    List<bool>? bestModules;

    for (var mask = 0; mask < 8; mask++) {
      final candidate = List<bool>.from(base);
      _applyMask(candidate, reserved, size, mask);
      _drawFormatBits(candidate, size, mask);
      final penalty = _evaluatePenalty(candidate, size);
      if (penalty < bestPenalty) {
        bestPenalty = penalty;
        bestMask = mask;
        bestModules = candidate;
      }
    }

    assert(bestMask >= 0);
    return QrMatrix._(spec.version, size, bestModules!);
  }

  static _QrSpec _selectSpec(int byteLen) {
    for (final s in _specs) {
      if (byteLen <= s.maxBytes) return s;
    }
    throw ArgumentError('QR payload too long: $byteLen bytes (max ${_specs.last.maxBytes})');
  }

  static Uint8List _buildCodewords(List<int> input, _QrSpec spec) {
    final totalData = spec.blocks * spec.dataPerBlock;
    final bitBuffer = <int>[];
    void pushBits(int val, int count) {
      for (var i = count - 1; i >= 0; i--) {
        bitBuffer.add((val >> i) & 1);
      }
    }

    // Mode: Byte (0100), Count: 8 bits for V1-V9
    pushBits(0x4, 4);
    pushBits(input.length, 8);
    for (final b in input) {
      pushBits(b & 0xff, 8);
    }

    final capBits = totalData * 8;
    final term = (capBits - bitBuffer.length).clamp(0, 4);
    pushBits(0, term);
    while (bitBuffer.length % 8 != 0) {
      bitBuffer.add(0);
    }

    final dataBytes = <int>[];
    for (var i = 0; i < bitBuffer.length; i += 8) {
      var byte = 0;
      for (var b = 0; b < 8; b++) {
        byte = (byte << 1) | bitBuffer[i + b];
      }
      dataBytes.add(byte);
    }
    var padIdx = 0;
    while (dataBytes.length < totalData) {
      dataBytes.add((padIdx & 1) == 0 ? 0xEC : 0x11);
      padIdx++;
    }

    final ecGen = _rsGenerator(spec.ecPerBlock);
    final dataBlocks = <Uint8List>[];
    final ecBlocks = <Uint8List>[];
    for (var b = 0; b < spec.blocks; b++) {
      final start = b * spec.dataPerBlock;
      final block = Uint8List.fromList(dataBytes.sublist(start, start + spec.dataPerBlock));
      dataBlocks.add(block);
      ecBlocks.add(_rsCompute(block, ecGen, spec.ecPerBlock));
    }

    final out = Uint8List(spec.blocks * (spec.dataPerBlock + spec.ecPerBlock));
    var pos = 0;
    for (var i = 0; i < spec.dataPerBlock; i++) {
      for (var b = 0; b < spec.blocks; b++) {
        out[pos++] = dataBlocks[b][i];
      }
    }
    for (var i = 0; i < spec.ecPerBlock; i++) {
      for (var b = 0; b < spec.blocks; b++) {
        out[pos++] = ecBlocks[b][i];
      }
    }
    return out;
  }

  static void _drawFinderPatterns(List<bool> m, List<bool> res, int size) {
    void putFinder(int top, int left) {
      for (var dr = -1; dr <= 7; dr++) {
        for (var dc = -1; dc <= 7; dc++) {
          final r = top + dr;
          final c = left + dc;
          if (r < 0 || c < 0 || r >= size || c >= size) continue;
          final in7 = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
          final dark = in7 &&
              (dr == 0 ||
                  dr == 6 ||
                  dc == 0 ||
                  dc == 6 ||
                  (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4));
          m[r * size + c] = dark;
          res[r * size + c] = true;
        }
      }
    }

    putFinder(0, 0);
    putFinder(0, size - 7);
    putFinder(size - 7, 0);
  }

  static void _drawAlignmentPatterns(List<bool> m, List<bool> res, int size, List<int> pos) {
    if (pos.isEmpty) return;
    for (final cr in pos) {
      for (final cc in pos) {
        if (res[cr * size + cc]) continue;
        for (var dr = -2; dr <= 2; dr++) {
          for (var dc = -2; dc <= 2; dc++) {
            final r = cr + dr;
            final c = cc + dc;
            final dist = dr.abs() > dc.abs() ? dr.abs() : dc.abs();
            m[r * size + c] = dist == 0 || dist == 2;
            res[r * size + c] = true;
          }
        }
      }
    }
  }

  static void _drawTimingPatterns(List<bool> m, List<bool> res, int size) {
    for (var i = 8; i < size - 8; i++) {
      final dark = (i & 1) == 0;
      if (!res[6 * size + i]) {
        m[6 * size + i] = dark;
        res[6 * size + i] = true;
      }
      if (!res[i * size + 6]) {
        m[i * size + 6] = dark;
        res[i * size + 6] = true;
      }
    }
  }

  static void _reserveFormatAreas(List<bool> m, List<bool> res, int size) {
    for (var i = 0; i <= 8; i++) {
      if (i != 6) {
        res[8 * size + i] = true;
        res[i * size + 8] = true;
      }
    }
    for (var i = size - 8; i < size; i++) {
      res[8 * size + i] = true;
      res[i * size + 8] = true;
    }
    // Dark module always set at (size - 8, 8)
    m[(size - 8) * size + 8] = true;
    res[(size - 8) * size + 8] = true;
  }

  static void _placeDataBits(List<bool> m, List<bool> res, int size, Uint8List codewords) {
    final totalBits = codewords.length * 8;
    var bitIdx = 0;
    var up = true;
    for (var right = size - 1; right >= 1; right -= 2) {
      if (right == 6) right = 5;
      for (var step = 0; step < size; step++) {
        final r = up ? (size - 1 - step) : step;
        for (var dx = 0; dx < 2; dx++) {
          final c = right - dx;
          if (res[r * size + c]) continue;
          var bit = false;
          if (bitIdx < totalBits) {
            final byteVal = codewords[bitIdx >> 3];
            bit = ((byteVal >> (7 - (bitIdx & 7))) & 1) != 0;
            bitIdx++;
          }
          m[r * size + c] = bit;
        }
      }
      up = !up;
    }
  }

  static void _applyMask(List<bool> m, List<bool> res, int size, int mask) {
    for (var r = 0; r < size; r++) {
      for (var c = 0; c < size; c++) {
        if (res[r * size + c]) continue;
        final invert = switch (mask) {
          0 => ((r + c) & 1) == 0,
          1 => (r & 1) == 0,
          2 => (c % 3) == 0,
          3 => ((r + c) % 3) == 0,
          4 => (((r ~/ 2) + (c ~/ 3)) & 1) == 0,
          5 => ((r * c) & 1) + ((r * c) % 3) == 0,
          6 => ((((r * c) & 1) + ((r * c) % 3)) & 1) == 0,
          7 => ((((r + c) & 1) + ((r * c) % 3)) & 1) == 0,
          _ => false,
        };
        if (invert) m[r * size + c] = !m[r * size + c];
      }
    }
  }

  static void _drawFormatBits(List<bool> m, int size, int mask) {
    // Error correction level M = 00
    final data = mask & 0x7;
    var rem = data << 10;
    for (var i = 4; i >= 0; i--) {
      if (((rem >> (i + 10)) & 1) != 0) {
        rem ^= 0x537 << i;
      }
    }
    final bits = ((data << 10) | rem) ^ 0x5412;

    bool bitAt(int idx) => ((bits >> idx) & 1) != 0;

    // Strip A (MSB 14 -> LSB 0)
    const stripARows = [8, 8, 8, 8, 8, 8, 8, 8, 7, 5, 4, 3, 2, 1, 0];
    const stripACols = [0, 1, 2, 3, 4, 5, 7, 8, 8, 8, 8, 8, 8, 8, 8];
    for (var k = 0; k < 15; k++) {
      final dark = bitAt(14 - k);
      m[stripARows[k] * size + stripACols[k]] = dark;
      if (k < 7) {
        m[(size - 1 - k) * size + 8] = dark;
      } else {
        m[8 * size + (size - 15 + k)] = dark;
      }
    }
  }

  static int _evaluatePenalty(List<bool> m, int size) {
    var penalty = 0;
    // Rule 1: 5+ consecutive same-color modules in rows/cols
    for (var r = 0; r < size; r++) {
      var run = 1;
      for (var c = 1; c < size; c++) {
        if (m[r * size + c] == m[r * size + c - 1]) {
          run++;
        } else {
          if (run >= 5) penalty += 3 + (run - 5);
          run = 1;
        }
      }
      if (run >= 5) penalty += 3 + (run - 5);
    }
    for (var c = 0; c < size; c++) {
      var run = 1;
      for (var r = 1; r < size; r++) {
        if (m[r * size + c] == m[(r - 1) * size + c]) {
          run++;
        } else {
          if (run >= 5) penalty += 3 + (run - 5);
          run = 1;
        }
      }
      if (run >= 5) penalty += 3 + (run - 5);
    }
    // Rule 2: 2x2 same-color blocks
    for (var r = 0; r < size - 1; r++) {
      for (var c = 0; c < size - 1; c++) {
        final v = m[r * size + c];
        if (m[r * size + c + 1] == v && m[(r + 1) * size + c] == v && m[(r + 1) * size + c + 1] == v) {
          penalty += 3;
        }
      }
    }
    // Rule 4: dark ratio deviation from 50%
    var darkCount = 0;
    for (final v in m) {
      if (v) darkCount++;
    }
    final pct = (darkCount * 100) / m.length;
    final k = ((pct - 50).abs() / 5).floor();
    penalty += k * 10;
    return penalty;
  }

  // GF(256) with polynomial 0x11D
  static final _gfTables = _initGf();

  static ({Uint8List exp, Uint8List log}) _initGf() {
    final exp = Uint8List(256);
    final log = Uint8List(256);
    var x = 1;
    for (var i = 0; i < 255; i++) {
      exp[i] = x;
      log[x] = i;
      x <<= 1;
      if (x >= 256) x ^= 0x11D;
    }
    return (exp: exp, log: log);
  }

  static int _gfMul(int a, int b) {
    if (a == 0 || b == 0) return 0;
    final s = _gfTables.log[a] + _gfTables.log[b];
    return _gfTables.exp[s >= 255 ? s - 255 : s];
  }

  static Uint8List _rsGenerator(int ecCount) {
    var poly = <int>[1];
    for (var k = 0; k < ecCount; k++) {
      final root = _gfTables.exp[k];
      final next = List<int>.filled(poly.length + 1, 0);
      for (var i = 0; i < poly.length; i++) {
        next[i] ^= poly[i];
        next[i + 1] ^= _gfMul(poly[i], root);
      }
      poly = next;
    }
    return Uint8List.fromList(poly);
  }

  static Uint8List _rsCompute(Uint8List data, Uint8List gen, int ecCount) {
    final buf = Uint8List(data.length + ecCount);
    buf.setRange(0, data.length, data);
    for (var i = 0; i < data.length; i++) {
      final coef = buf[i];
      if (coef == 0) continue;
      for (var j = 0; j < gen.length; j++) {
        buf[i + j] ^= _gfMul(gen[j], coef);
      }
    }
    return Uint8List.fromList(buf.sublist(data.length));
  }

  static const _specs = [
    _QrSpec(version: 1, maxBytes: 14, blocks: 1, dataPerBlock: 16, ecPerBlock: 10, alignPositions: []),
    _QrSpec(version: 2, maxBytes: 26, blocks: 1, dataPerBlock: 28, ecPerBlock: 16, alignPositions: [6, 18]),
    _QrSpec(version: 3, maxBytes: 42, blocks: 1, dataPerBlock: 44, ecPerBlock: 26, alignPositions: [6, 22]),
    _QrSpec(version: 4, maxBytes: 62, blocks: 2, dataPerBlock: 32, ecPerBlock: 18, alignPositions: [6, 26]),
    _QrSpec(version: 5, maxBytes: 84, blocks: 2, dataPerBlock: 43, ecPerBlock: 24, alignPositions: [6, 30]),
    _QrSpec(version: 6, maxBytes: 106, blocks: 4, dataPerBlock: 27, ecPerBlock: 16, alignPositions: [6, 34]),
  ];
}

class _QrSpec {
  const _QrSpec({
    required this.version,
    required this.maxBytes,
    required this.blocks,
    required this.dataPerBlock,
    required this.ecPerBlock,
    required this.alignPositions,
  });

  final int version;
  final int maxBytes;
  final int blocks;
  final int dataPerBlock;
  final int ecPerBlock;
  final List<int> alignPositions;
}
