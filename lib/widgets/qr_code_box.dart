import 'package:flutter/material.dart';

import '../services/qr_matrix.dart';

/// 离线二维码画布组件：带白底静默区，直接从 [QrMatrix] 绘制高对比黑块。
class QrCodeBox extends StatelessWidget {
  const QrCodeBox({super.key, required this.data, this.size = 196});

  final String data;
  final double size;

  @override
  Widget build(BuildContext context) {
    final matrix = QrMatrix.encode(data);
    return RepaintBoundary(
      child: Container(
        width: size,
        height: size,
        padding: const EdgeInsets.all(14),
        decoration: BoxDecoration(
          color: Colors.white,
          borderRadius: BorderRadius.circular(18),
          boxShadow: const [
            BoxShadow(color: Color(0x18000000), blurRadius: 12, offset: Offset(0, 4)),
          ],
        ),
        child: CustomPaint(
          painter: _QrPainter(matrix),
        ),
      ),
    );
  }
}

class _QrPainter extends CustomPainter {
  _QrPainter(this.matrix);

  final QrMatrix matrix;

  @override
  void paint(Canvas canvas, Size size) {
    final n = matrix.size;
    final cell = size.width / n;
    final paint = Paint()
      ..color = Colors.black
      ..isAntiAlias = false;
    for (var r = 0; r < n; r++) {
      for (var c = 0; c < n; c++) {
        if (!matrix.isDark(r, c)) continue;
        canvas.drawRect(
          Rect.fromLTWH(c * cell, r * cell, cell + 0.35, cell + 0.35),
          paint,
        );
      }
    }
  }

  @override
  bool shouldRepaint(_QrPainter old) => old.matrix.size != matrix.size;
}
