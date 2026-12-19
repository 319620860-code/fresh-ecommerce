# 打开生产监控看板：建立 SSH 隧道 → 打开浏览器。
#
# 为什么 Grafana 不直接开在公网：
#   它是纯内部工具，公网可达等于把「系统有多少请求、慢在哪、支付成了几单」摊给所有人看。
#   因此 Grafana 只监听服务器回环地址，只有持有 SSH 私钥的人才能通过隧道访问。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File deploy\monitoring\start-grafana.ps1
param(
    [string]$SshKey = "$env:USERPROFILE\.ssh\xianda_deploy",
    [string]$RemoteHost = "root@47.99.0.67",
    [int]$LocalPort = 3001,
    [int]$RemotePort = 3001,
    [switch]$NoBrowser
)

$ErrorActionPreference = "Stop"

function Test-Port([int]$port) {
    try {
        return Test-NetConnection -ComputerName 127.0.0.1 -Port $port -InformationLevel Quiet -WarningAction SilentlyContinue
    } catch {
        return $false
    }
}

$tunnel = $null
if (Test-Port $LocalPort) {
    Write-Host "[tunnel] 本地 $LocalPort 已在监听，复用现有隧道" -ForegroundColor Green
} else {
    Write-Host "[tunnel] 正在建立到 $RemoteHost 的 SSH 隧道（$LocalPort -> $RemotePort）..." -ForegroundColor Yellow
    $tunnel = Start-Process -FilePath "ssh" -PassThru -WindowStyle Hidden -ArgumentList @(
        "-i", $SshKey, "-N",
        "-o", "StrictHostKeyChecking=no",
        "-o", "ServerAliveInterval=30",
        "-o", "ExitOnForwardFailure=yes",
        "-L", "$LocalPort`:127.0.0.1:$RemotePort",
        $RemoteHost
    )
    $ok = $false
    for ($i = 0; $i -lt 30; $i++) {
        Start-Sleep -Milliseconds 400
        if (Test-Port $LocalPort) { $ok = $true; break }
    }
    if (-not $ok) {
        throw "SSH 隧道建立失败：请确认私钥 $SshKey 可用、服务器 22 端口可达、且 Grafana 已在服务器启动"
    }
    Write-Host "[tunnel] 已就绪（PID $($tunnel.Id)）" -ForegroundColor Green
}

$url = "http://127.0.0.1:$LocalPort/d/xianda-prod-overview?orgId=1&from=now-6h&to=now&refresh=30s"
Write-Host ""
Write-Host "看板地址：$url" -ForegroundColor Green
Write-Host "停止隧道：Stop-Process -Id $($tunnel.Id)（若复用了已有隧道则无需处理）" -ForegroundColor DarkGray

if (-not $NoBrowser) {
    Start-Process $url
}

if ($tunnel) {
    Write-Host ""
    Write-Host "隧道在前台保持中，关闭该窗口即断开..." -ForegroundColor DarkGray
    Wait-Process -Id $tunnel.Id
}
