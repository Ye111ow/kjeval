# 端口检查（Windows）：start.cmd 启动前调用。检查本项目 dev 模式要监听的端口是否落在系统保留的端口段内
# （Hyper-V、WSL、Docker 等经 Windows NAT 服务 winnat 动态保留，保留段内的端口无法绑定，程序会报 Address already in use）。
# 有冲突时说明原因并询问是否修复；修复需要管理员权限：暂停 winnat，把这些端口登记为管理排除，再启动 winnat。
# 用法：bin\port-check.ps1          检查（有冲突时询问）
#       bin\port-check.ps1 -Fix     以管理员身份执行修复（由检查步骤自动调用）
param([switch]$Fix)
$ErrorActionPreference = "Continue"
# dev 模式：分站 6018～6020、测试接口 6118～6120、链路代理 6218～6220、链路故障服务 7300、主机 7400/7401、心跳 7500/7501、仿真 I/O 站 5602
$ports = @(5602, 6018, 6019, 6020, 6118, 6119, 6120, 6218, 6219, 6220, 7300, 7400, 7401, 7500, 7501)

function Get-Blocked {
    $out = netsh interface ipv4 show excludedportrange protocol=tcp
    $hit = @()
    foreach ($line in $out) {
        if ($line -match '^\s*(\d+)\s+(\d+)\s*(\*)?\s*$') {
            $lo = [int]$Matches[1]; $hi = [int]$Matches[2]; $admin = [bool]$Matches[3]
            foreach ($p in $ports) { if ($p -ge $lo -and $p -le $hi -and -not $admin) { $hit += $p } }
        }
    }
    return @($hit | Sort-Object -Unique)
}

if ($Fix) {
    Write-Host "暂停 winnat，登记端口，再启动 winnat ……"
    net stop winnat
    foreach ($p in $ports) { netsh interface ipv4 add excludedportrange protocol=tcp startport=$p numberofports=1 store=persistent | Out-Null }
    net start winnat
    $left = Get-Blocked
    if ($left.Count -gt 0) {
        Write-Host ("端口 {0} 仍被保留，请把本窗口截图发给作者。" -f ($left -join "、")) -ForegroundColor Red
        Read-Host "按回车关闭"
        exit 1
    }
    Write-Host "端口已登记，可以关闭本窗口，回到原来的窗口继续。" -ForegroundColor Green
    Start-Sleep -Seconds 3
    exit 0
}

$blocked = Get-Blocked
if ($blocked.Count -eq 0) { exit 0 }
Write-Host ""
Write-Host ("端口 {0} 落在系统保留的端口段内（通常由 Hyper-V、WSL 或 Docker 保留），程序无法使用这些端口。" -f ($blocked -join "、")) -ForegroundColor Yellow
Write-Host "修复方法：暂停 Windows NAT 服务（winnat），把本项目的端口登记为管理排除，再启动 winnat；需要管理员权限，期间 WSL、Docker 的网络会中断约 10 秒。" -ForegroundColor Yellow
$yes = Read-Host "输入 y 修复（会弹出管理员权限确认），直接回车则跳过"
if ($yes -ne "y") { exit 2 }
Start-Process powershell -Verb RunAs -Wait -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "`"$PSCommandPath`"", "-Fix")
$blocked = Get-Blocked
if ($blocked.Count -gt 0) {
    Write-Host ("端口 {0} 仍未解除，系统可能无法完整启动。" -f ($blocked -join "、")) -ForegroundColor Red
    exit 2
}
Write-Host "端口检查通过。" -ForegroundColor Green
exit 0
