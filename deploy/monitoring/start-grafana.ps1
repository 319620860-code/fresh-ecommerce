# 本地 Grafana 启动器：把「生产服务器上的 Prometheus」当成数据源，弹出运维看板。
#
# 为什么 Grafana 跑在本地而不是服务器上：
#   线上那台是 2 核 1G 的 ECS，Java 应用 + MySQL + 隧道已经吃掉大部分内存，
#   再塞一个 Grafana（常驻 150MB 起）会挤压应用堆内存，得不偿失。
#   指标存储（Prometheus）留在服务器上只监听回环地址，Grafana 通过 SSH 隧道读——数据是真实的，
#   但公网始终没有暴露任何指标端点。
#
# 用法：
#   1) 解压 grafana-11.x.windows-amd64.zip 到 D:\grafana（使 D:\grafana\bin\grafana.exe 存在）
#   2) powershell -ExecutionPolicy Bypass -File deploy\monitoring\start-grafana.ps1
#   3) 浏览器打开 http://127.0.0.1:3001 ，左侧 Dashboards → 鲜达生鲜 → 生产运行看板
param(
    [string]$GrafanaHome = "D:\grafana",
    [string]$SshKey = "$env:USERPROFILE\.ssh\xianda_deploy",
    [string]$RemoteHost = "root@47.99.0.67",
    [int]$HttpPort = 3001
)

$ErrorActionPreference = "Stop"
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path
$dashDir = Join-Path $repoRoot "deploy\monitoring\grafana\dashboards"
$provSrc = Join-Path $repoRoot "deploy\monitoring\grafana\provisioning"
$runDir = Join-Path $env:LOCALAPPDATA "xianda-monitoring"

# ---------- 1. 定位 grafana.exe（支持解压后的 grafana-<version> 目录） ----------
$exe = Join-Path $GrafanaHome "bin\grafana.exe"
if (-not (Test-Path $exe)) {
    $candidate = Get-ChildItem -Path $GrafanaHome -Filter "grafana.exe" -Recurse -ErrorAction SilentlyContinue |
        Where-Object { $_.DirectoryName -like "*\bin" } | Select-Object -First 1
    if (-not $candidate) {
        throw "未找到 grafana.exe：请把 grafana-11.x.windows-amd64.zip 解压到 $GrafanaHome"
    }
    $exe = $candidate.FullName
}
$homePath = Split-Path (Split-Path $exe -Parent) -Parent
Write-Host "[grafana] home = $homePath" -ForegroundColor Cyan

# ---------- 2. 起 SSH 隧道（127.0.0.1:9090 → 服务器回环 9090） ----------
$tunnelAlive = Test-NetConnection -ComputerName 127.0.0.1 -Port 9090 -InformationLevel Quiet -WarningAction SilentlyContinue
$tunnel = $null
if ($tunnelAlive) {
    Write-Host "[tunnel] 9090 已在监听，复用现有隧道" -ForegroundColor Green
} else {
    Write-Host "[tunnel] 正在建立到 $RemoteHost 的 SSH 隧道..." -ForegroundColor Yellow
    $tunnel = Start-Process -FilePath "ssh" `
        -ArgumentList @("-i", $SshKey, "-N", "-o", "StrictHostKeyChecking=no",
                        "-o", "ServerAliveInterval=30", "-L", "9090:127.0.0.1:9090", $RemoteHost) `
        -WindowStyle Hidden -PassThru
    for ($i = 0; $i -lt 20; $i++) {
        Start-Sleep -Milliseconds 500
        if (Test-NetConnection -ComputerName 127.0.0.1 -Port 9090 -InformationLevel Quiet -WarningAction SilentlyContinue) {
            $tunnelAlive = $true
            break
        }
    }
    if (-not $tunnelAlive) { throw "SSH 隧道建立失败：请确认私钥 $SshKey 可用、服务器安全组放行 22 端口" }
    Write-Host "[tunnel] 已就绪（PID $($tunnel.Id)）" -ForegroundColor Green
}

# ---------- 3. 生成运行期 provisioning（把看板目录替换成绝对路径） ----------
New-Item -ItemType Directory -Force -Path (Join-Path $runDir "provisioning\datasources") | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $runDir "provisioning\dashboards") | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $runDir "data") | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $runDir "logs") | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $runDir "plugins") | Out-Null
Copy-Item (Join-Path $provSrc "datasources\prometheus.yml") (Join-Path $runDir "provisioning\datasources\prometheus.yml") -Force
(Get-Content (Join-Path $provSrc "dashboards\xianda.yml") -Raw).Replace("DASHBOARD_DIR_PLACEHOLDER", $dashDir) |
    Set-Content (Join-Path $runDir "provisioning\dashboards\xianda.yml") -Encoding UTF8

# ---------- 4. 启动 Grafana（只监听回环，匿名只读，避免演示时被登录页卡住） ----------
$env:GF_PATHS_PROVISIONING = Join-Path $runDir "provisioning"
$env:GF_PATHS_DATA         = Join-Path $runDir "data"
$env:GF_PATHS_LOGS         = Join-Path $runDir "logs"
$env:GF_PATHS_PLUGINS      = Join-Path $runDir "plugins"
$env:GF_SERVER_HTTP_ADDR   = "127.0.0.1"
$env:GF_SERVER_HTTP_PORT   = "$HttpPort"
$env:GF_ANALYTICS_REPORTING_ENABLED = "false"
$env:GF_ANALYTICS_CHECK_FOR_UPDATES = "false"
$env:GF_AUTH_ANONYMOUS_ENABLED = "true"
$env:GF_AUTH_ANONYMOUS_ORG_ROLE = "Viewer"
$env:GF_USERS_ALLOW_SIGN_UP = "false"

Write-Host "[grafana] 启动中：http://127.0.0.1:$HttpPort" -ForegroundColor Cyan
$grafana = Start-Process -FilePath $exe -ArgumentList @("server", "--homepath", $homePath) -PassThru -WindowStyle Hidden

# ---------- 5. 等待就绪并打开浏览器 ----------
for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep -Milliseconds 500
    try {
        $resp = Invoke-WebRequest -Uri "http://127.0.0.1:$HttpPort/api/health" -UseBasicParsing -TimeoutSec 2
        if ($resp.StatusCode -eq 200) { break }
    } catch { }
}
Start-Process "http://127.0.0.1:$HttpPort/d/xianda-prod-overview?orgId=1&from=now-6h&to=now"
Write-Host ""
Write-Host "看板地址：http://127.0.0.1:$HttpPort/d/xianda-prod-overview" -ForegroundColor Green
Write-Host "停止监控：关闭该窗口或执行 Stop-Process -Id $($grafana.Id)" -ForegroundColor DarkGray
if ($tunnel) { Write-Host "SSH 隧道 PID：$($tunnel.Id)（Grafana 关掉后可一并 Stop-Process）" -ForegroundColor DarkGray }

Wait-Process -Id $grafana.Id
