# 在桌面创建「鲜达生鲜」快捷方式（.lnk），指向本绿色包内的 demo.bat，使用绿叶图标
# 用系统自带 WScript.Shell COM，无需任何第三方依赖；依据本脚本所在目录自动定位绿色包
$ErrorActionPreference = 'Stop'

$desktop = [Environment]::GetFolderPath('Desktop')
$pkgDir  = $PSScriptRoot
$entry   = Join-Path $pkgDir '启动鲜达.vbs'
$icon    = Join-Path $pkgDir 'app\leaf.ico'
$lnk     = Join-Path $desktop '鲜达生鲜.lnk'

if (-not (Test-Path $entry)) { throw "未找到启动脚本: $entry" }

$shell = New-Object -ComObject WScript.Shell
$sc = $shell.CreateShortcut($lnk)
$sc.TargetPath       = $entry
$sc.WorkingDirectory = $pkgDir
$sc.IconLocation     = "$icon,0"
$sc.Description      = '鲜达生鲜 B2C 生鲜电商平台 · 一键演示启动（绿色便携版）'
$sc.WindowStyle      = 1
$sc.Save()

if (Test-Path $lnk) {
    Write-Output "完成：桌面已生成「鲜达生鲜」快捷方式"
} else {
    throw "快捷方式创建失败"
}
