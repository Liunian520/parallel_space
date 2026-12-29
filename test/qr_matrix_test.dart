import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:parallel_space/services/qr_matrix.dart';
import 'package:parallel_space/widgets/qr_code_box.dart';

void main() {
  test('QrMatrix：生成 V1–V6 合法寻像图案与暗点确定性', () {
    final shortQr = QrMatrix.encode('hello');
    expect(shortQr.version, 1);
    expect(shortQr.size, 21);

    final lanQr = QrMatrix.encode('aebak://192.168.123.123:45678/123456');
    expect(lanQr.version, 3);
    expect(lanQr.size, 29);

    // 验证 3 个角上的 7x7 Finder 外框与中心 3x3 实心暗块
    bool checkFinder(QrMatrix m, int top, int left) {
      if (!m.isDark(top, left) || !m.isDark(top + 6, left + 6)) return false;
      if (m.isDark(top + 1, left + 1)) return false; // 白色内圈
      if (!m.isDark(top + 3, left + 3)) return false; // 中心黑块
      return true;
    }

    expect(checkFinder(lanQr, 0, 0), isTrue);
    expect(checkFinder(lanQr, 0, lanQr.size - 7), isTrue);
    expect(checkFinder(lanQr, lanQr.size - 7, 0), isTrue);

    // 固定暗点 (4*version + 9, 8)
    expect(lanQr.isDark(lanQr.size - 8, 8), isTrue);

    // 确定性与最大容量支持 (V6 ECC-M 最高 106 字节)
    final lanQr2 = QrMatrix.encode('aebak://192.168.123.123:45678/123456');
    for (var r = 0; r < lanQr.size; r++) {
      for (var c = 0; c < lanQr.size; c++) {
        expect(lanQr2.isDark(r, c), lanQr.isDark(r, c));
      }
    }

    final maxQr = QrMatrix.encode('a' * 106);
    expect(maxQr.version, 6);
    expect(maxQr.size, 41);

    expect(() => QrMatrix.encode('a' * 107), throwsArgumentError);
  });

  testWidgets('QrCodeBox：正常绘制无报错', (t) async {
    await t.pumpWidget(
      const MaterialApp(
        home: Scaffold(
          body: Center(
            child: QrCodeBox(data: 'aebak://192.168.1.8:45678/123456'),
          ),
        ),
      ),
    );
    expect(find.byType(QrCodeBox), findsOneWidget);
    expect(find.byType(CustomPaint), findsWidgets);
  });
}
