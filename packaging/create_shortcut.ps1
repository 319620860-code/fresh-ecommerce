# 在桌面创建「鲜达生鲜」快捷方式（.lnk），指向绿色包 demo.bat，使用绿叶图标
# 用系统自带 WScript.Shell COM，无需任何第三方依赖

$ErrorActionPreference = 'Stop'

$desktop = [Environment]::GetFolderPath('Desktop')
$pkgDir   = 'D:\fresh-demo'
$demoBat  = Join-Path $pkgDir 'demo.bat'
$icon     = Join-Path $pkgDir 'app\leaf.ico'
$lnk      = Join-Path $desktop '鲜达生鲜.lnk'

foreach ($p in @($demoBat, $icon)) {
    if (-not (Test-Path $p)) { throw "前置文件不存在: $p" }
}

$shell = New-Object -ComObject WScript.Shell
$sc = $shell.CreateShortcut($lnk)
$sc.TargetPath       = $demoBat
$sc.WorkingDirectory = $pkgDir
$sc.IconLocation     = "$icon,0"
$sc.Description      = '鲜达生鲜 B2C 生鲜电商平台 · 一键演示启动（绿色便携版）'
$sc.WindowStyle      = 1
$sc.Save()

if (Test-Path $lnk) {
    Write-Output "[完成] 桌面快捷方式已创建: $lnk"
} else {
    throw "快捷方式创建失败"
}