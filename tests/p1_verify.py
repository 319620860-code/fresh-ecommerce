# 生成测试商品图：1200×900 彩色渐变 + 圆形果实 + 叶片（模拟蔬果摄影）
import zlib
import struct

W, H = 1200, 900

def px(x, y):
    # 对角渐变（暖橙 → 绿），叠加圆形与叶片制造细节
    r = int(40 + 180 * x / W)
    g = int(140 + 80 * y / H)
    b = int(60 + 40 * x / W)
    # 中心圆形果实（红苹果感）
    cx, cy, rad = W * 0.5, H * 0.52, 260
    d2 = (x - cx) ** 2 + (y - cy) ** 2
    if d2 < rad * rad:
        shade = 1 - (d2 / (rad * rad)) * 0.35
        r, g, b = int(210 * shade), int(50 * shade), int(55 * shade)
    # 左上叶片（绿）
    lx, ly = W * 0.28, H * 0.3
    if (x - lx) ** 2 / 180 ** 2 + (y - ly) ** 2 / 90 ** 2 < 1:
        r, g, b = 40, 160, 70
    # 右下小果（橙）
    sx, sy = W * 0.72, H * 0.72
    if (x - sx) ** 2 + (y - sy) ** 2 < 90 ** 2:
        r, g, b = 245, 158, 11
    return bytes([r, g, b])

rows = b''
for y in range(H):
    row = bytearray(b'\x00')
    for x in range(W):
        row += px(x, y)
    rows += bytes(row)

def chunk(t, d):
    c = t + d
    return struct.pack('>I', len(d)) + c + struct.pack('>I', zlib.crc32(c))

png = (b'\x89PNG\r\n\x1a\n'
       + chunk(b'IHDR', struct.pack('>IIBBBBB', W, H, 8, 2, 0, 0, 0))
       + chunk(b'IDAT', zlib.compress(rows, 6))
       + chunk(b'IEND', b''))

import os
out = os.path.join(os.environ.get('TEMP', '/tmp'), 'p1-test-apple.png')
with open(out, 'wb') as f:
    f.write(png)
print(out, len(png), 'bytes')
