# -*- coding: utf-8 -*-
"""在桌面创建「鲜达生鲜」快捷方式，指向绿色包的 demo.bat，并使用绿叶图标。

说明：.cmd/.bat 本身无法嵌入图标，必须使用 Windows 快捷方式（.lnk）承载自定义图标。
这里用 COM 接口（WScript.Shell）创建 .lnk：
  - TargetPath       : 绿色包内的 demo.bat
  - WorkingDirectory : 绿色包目录（demo.bat 内部用相对路径找 app/ sql/ config.txt，必须一致）
  - IconLocation     : 自制绿叶 .ico
"""
import os

try:
    import win32com.client  # pywin32
    HAVE_PYWIN32 = True
except ImportError:
    HAVE_PYWIN32 = False

DESKTOP = os.path.join(os.path.expanduser('~'), 'Desktop')
PKG_DIR = r'D:\fresh-demo'
DEMO_BAT = os.path.join(PKG_DIR, 'demo.bat')
ICON = os.path.join(PKG_DIR, 'app', 'leaf.ico')
LNK = os.path.join(DESKTOP, '鲜达生鲜.lnk')

# 校验前置条件
for p in (DEMO_BAT, ICON):
    if not os.path.exists(p):
        raise SystemExit(f'[错误] 文件不存在: {p}')
if not os.path.isdir(DESKTOP):
    raise SystemExit(f'[错误] 未找到桌面目录: {DESKTOP}')

print('目标脚本  :', DEMO_BAT)
print('工作目录  :', PKG_DIR)
print('图标文件  :', ICON)
print('快捷方式  :', LNK)

if not HAVE_PYWIN32:
    print('\n[提示] 未安装 pywin32，改用 PowerShell WScript.Shell 创建快捷方式（效果等价）。')
    raise SystemExit(2)

shell = win32com.client.Dispatch('WScript.Shell')
lnk = shell.CreateShortCut(LNK)
lnk.Targetpath = DEMO_BAT
lnk.WorkingDirectory = PKG_DIR
lnk.IconLocation = ICON + ',0'
lnk.Description = '鲜达生鲜 B2C 生鲜电商平台 · 一键演示启动（绿色便携版）'
lnk.WindowStyle = 1
lnk.save()
print('\n[完成] 桌面快捷方式已创建:', LNK)