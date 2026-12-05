# lab 模式地址配置（Windows，需「以管理员身份运行」PowerShell）。
# 前提：已安装「Microsoft KM-TEST 环回适配器」（设备管理器 → 操作 → 添加过时硬件 → 网络适配器 → Microsoft → KM-TEST 环回适配器），
#       并把它重命名为 KJLAB（或用 -Adapter 参数指定名称）。
# 用法：.\bin\lab-alias.ps1 up      添加 172.22.17~36 测评地址
#       .\bin\lab-alias.ps1 down    删除
#       .\bin\lab-alias.ps1 check   检查
param([string]$Action = "up", [string]$Adapter = "KJLAB")
$addrs = @("172.22.17.10", "172.22.17.11", "172.22.17.20", "172.22.17.31", "172.22.17.33")
foreach ($n in 18..36) { $addrs += @("172.22.$n.2", "172.22.$n.10", "172.22.$n.20", "172.22.$n.100") }
$have = @(Get-NetIPAddress -InterfaceAlias $Adapter -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -like "172.22.*" } | ForEach-Object { $_.IPAddress })
if ($Action -eq "check") {
    Write-Output ("适配器 {0} 上的 172.22 地址数：{1} / {2}" -f $Adapter, $have.Count, $addrs.Count)
    exit 0
}
foreach ($a in $addrs) {
    if ($Action -eq "up" -and -not ($have -contains $a)) {
        New-NetIPAddress -InterfaceAlias $Adapter -IPAddress $a -PrefixLength 32 -SkipAsSource $true | Out-Null
    } elseif ($Action -eq "down" -and ($have -contains $a)) {
        Remove-NetIPAddress -InterfaceAlias $Adapter -IPAddress $a -Confirm:$false
    }
}
Write-Output ("已{0} {1} 个地址" -f $(if ($Action -eq "up") { "添加" } else { "删除" }), $addrs.Count)
