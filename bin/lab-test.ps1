# lab 模式一键实测（Windows）。由根目录 lab-test.cmd 调用，需要管理员权限（会自动申请）。
# 步骤：检查 Java → 准备环回网卡 KJLAB → 添加 81 个指派地址 → 以 lab 模式启动被测系统 → 记录地址与端口监听
#       → 执行合规测评与闭锁全覆盖测试 → 打开桌面端供截图 → 停止系统并删除地址。
# 所有证据写入 runtime\lab-evidence\<时间>\，并在存在时复制到 -CopyTo 指定的目录。
param([string]$CopyTo = "$env:USERPROFILE\Sync\study\lab实测", [string]$Adapter = "KJLAB")

# 外部命令（java、cmd）会向错误流输出普通信息，不能用 Stop，否则 Windows PowerShell 5.1 会把它当成异常中断
$ErrorActionPreference = "Continue"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

# ---- 管理员权限
$admin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $admin) {
    Write-Host "需要管理员权限，正在重新以管理员身份运行……"
    Start-Process powershell -Verb RunAs -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-NoExit", "-File", "`"$PSCommandPath`"", "-CopyTo", "`"$CopyTo`"", "-Adapter", $Adapter)
    exit
}
# Java 的输出被管道接收时按系统 ANSI 编码（中文 Windows 为 GBK）书写，控制台按同一编码解码，避免中文乱码
[Console]::OutputEncoding = [Text.Encoding]::Default

function Step($n, $text) { Write-Host ""; Write-Host ("==== [{0}/8] {1}" -f $n, $text) -ForegroundColor Cyan }
function Fail($text) { Write-Host $text -ForegroundColor Red; Stop-Transcript | Out-Null; Read-Host "按回车退出"; exit 1 }

$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$ev = Join-Path $root "runtime\lab-evidence\$stamp"
New-Item -ItemType Directory -Force -Path $ev | Out-Null
# 全过程记录到日志，出错时显示原因并停住，便于把错误发回来
Start-Transcript -Path "$ev\00-运行记录.txt" -Force | Out-Null
trap {
    Write-Host ("出错：{0}" -f $_) -ForegroundColor Red
    Write-Host ("运行记录：{0}\00-运行记录.txt" -f $ev) -ForegroundColor Yellow
    Stop-Transcript | Out-Null
    Read-Host "按回车退出"
    exit 1
}

# ---- 1 Java
Step 1 "检查 Java 21"
$java = "java"
if ($env:JAVA_HOME) { $java = Join-Path $env:JAVA_HOME "bin\java.exe" }
if (Test-Path "jre\bin\java.exe") { $java = Join-Path $root "jre\bin\java.exe" }
$ver = (& $java -version 2>&1 | Out-String)
if ($ver -notmatch 'version "(2[1-9]|[3-9]\d)') { Fail "没有找到 Java 21：$ver" }
Write-Host ($ver.Split("`n")[0])
if (-not (Test-Path "ui\target\classes\cn")) {
    Write-Host "尚未编译，正在执行 mvnw.cmd package（需要联网）……"
    & cmd /c "mvnw.cmd -q package -DskipTests"
    if ($LASTEXITCODE -ne 0) { Fail "编译失败" }
}

# ---- 2 环回网卡
Step 2 "准备环回网卡 $Adapter"
$nic = Get-NetAdapter -Name $Adapter -ErrorAction SilentlyContinue
if (-not $nic) {
    $nic = Get-NetAdapter -IncludeHidden -ErrorAction SilentlyContinue | Where-Object { $_.InterfaceDescription -like "*KM-TEST*" -or $_.DriverDescription -like "*KM-TEST*" } | Select-Object -First 1
    if ($nic) {
        Rename-NetAdapter -Name $nic.Name -NewName $Adapter
        Write-Host ("已把环回网卡「{0}」重命名为 {1}" -f $nic.Name, $Adapter)
    }
}
if (-not (Get-NetAdapter -Name $Adapter -ErrorAction SilentlyContinue)) {
    Write-Host "没有找到 Microsoft KM-TEST 环回适配器，即将打开「添加硬件」向导，请按下面的步骤安装：" -ForegroundColor Yellow
    Write-Host "  下一页 → 选「安装我手动从列表选择的硬件（高级）」 → 网络适配器 → 厂商选 Microsoft → 型号选「Microsoft KM-TEST 环回适配器」 → 下一页 → 完成"
    Write-Host "安装完成后，再双击一次 lab-test.cmd。"
    Start-Process hdwwiz.exe
    Stop-Transcript | Out-Null
    Read-Host "按回车退出"; exit 1
}
Write-Host "环回网卡已就绪"

# ---- 3 地址
Step 3 "添加指派地址（172.22.17～36，共 81 个）"
# 新加的地址要先做重复地址检测（DAD），「暂定」状态下绑定会失败；环回网卡上不需要检测，关闭后地址立即可用
Set-NetIPInterface -InterfaceAlias $Adapter -AddressFamily IPv4 -DadTransmits 0 -ErrorAction SilentlyContinue
& "$PSScriptRoot\lab-alias.ps1" up -Adapter $Adapter
for ($i = 0; $i -lt 30; $i++) {
    $states = @(Get-NetIPAddress -InterfaceAlias $Adapter -AddressFamily IPv4 -ErrorAction SilentlyContinue | Where-Object { $_.IPAddress -like "172.22.*" })
    $ready = @($states | Where-Object { $_.AddressState -eq "Preferred" }).Count
    if ($ready -ge 81) { break }
    Start-Sleep -Seconds 1
}
Write-Host ("可用（Preferred）状态的地址：{0} / 81" -f $ready)
if ($ready -lt 81) {
    $states | Group-Object AddressState | ForEach-Object { Write-Host ("  {0}：{1} 个" -f $_.Name, $_.Count) -ForegroundColor Yellow }
}
& "$PSScriptRoot\lab-alias.ps1" check -Adapter $Adapter | Tee-Object -FilePath "$ev\01-地址检查.txt"
Get-NetIPAddress -InterfaceAlias $Adapter -AddressFamily IPv4 | Sort-Object { [version]$_.IPAddress } |
        Format-Table IPAddress, PrefixLength, AddressState -AutoSize | Out-String -Width 120 | Out-File -Encoding utf8 "$ev\02-地址列表.txt"
ipconfig /all | Out-File -Encoding utf8 "$ev\03-ipconfig.txt"

# ---- 4 启动
Step 4 "以 lab 模式启动被测系统"
& cmd /c "bin\kj-system.cmd stop" | Out-Null
# 结束上次运行残留、仍占着 172.22 地址的进程
$stale = @(Get-NetTCPConnection -ErrorAction SilentlyContinue | Where-Object { $_.LocalAddress -like "172.22.*" } | Select-Object -ExpandProperty OwningProcess -Unique)
foreach ($pid2 in $stale) {
    if ($pid2 -gt 4) {
        Write-Host ("结束残留进程 {0}" -f $pid2)
        Stop-Process -Id $pid2 -Force -ErrorAction SilentlyContinue
    }
}
# 检查本项目在 lab 模式下监听的端口是否落在系统保留的端口段内（Hyper-V、WSL 等通过 winnat 动态保留，保留段内的端口无法绑定）
$need = @(5100, 5101, 7300, 7400, 7401, 7500, 7501)   # lab 模式端口；7401、7501 为 dev 模式主机 B 的查询与心跳端口
function Get-Blocked {
    $out = netsh interface ipv4 show excludedportrange protocol=tcp
    $hit = @()
    foreach ($line in $out) {
        if ($line -match '^\s*(\d+)\s+(\d+)\s*(\*)?\s*$') {
            $lo = [int]$Matches[1]; $hi = [int]$Matches[2]; $admin = [bool]$Matches[3]
            foreach ($port in $need) { if ($port -ge $lo -and $port -le $hi -and -not $admin) { $hit += $port } }
        }
    }
    return @($hit | Sort-Object -Unique)
}
$blocked = Get-Blocked
if ($blocked.Count -gt 0) {
    Write-Host ("端口 {0} 落在系统保留的端口段内，无法绑定。" -f ($blocked -join "、")) -ForegroundColor Yellow
    Write-Host "处理方法：临时停止 Windows NAT 服务（winnat）释放保留段，把本项目的端口登记为管理排除（系统以后不再占用），再启动 winnat。" -ForegroundColor Yellow
    Write-Host "停止期间（约 10 秒）WSL、Docker 等的网络会短暂中断。" -ForegroundColor Yellow
    $yes = Read-Host "输入 y 执行，直接回车则跳过"
    if ($yes -eq "y") {
        net stop winnat
        foreach ($port in $need) {
            netsh interface ipv4 add excludedportrange protocol=tcp startport=$port numberofports=1 store=persistent | Out-Null
        }
        net start winnat
        $blocked = Get-Blocked
        netsh interface ipv4 show excludedportrange protocol=tcp | Out-File -Encoding utf8 "$ev\03b-端口排除.txt"
        if ($blocked.Count -gt 0) { Fail ("端口 {0} 仍被保留，请把本窗口截图发回" -f ($blocked -join "、")) }
        Write-Host "端口已登记为管理排除。以后如需撤销：netsh interface ipv4 delete excludedportrange protocol=tcp startport=端口号 numberofports=1" -ForegroundColor Green
    }
}
& cmd /c "bin\kj-system.cmd start lab" | Tee-Object -FilePath "$ev\04-启动.txt"
$want = @("172.22.17.10:7400", "172.22.17.11:7400", "172.22.17.31:7300", "172.22.18.10:5100", "172.22.19.10:5100", "172.22.20.10:5100")
$ok = $false
for ($i = 0; $i -lt 30; $i++) {
    Start-Sleep -Seconds 2
    $listen = Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue | ForEach-Object { "{0}:{1}" -f $_.LocalAddress, $_.LocalPort }
    if (@($want | Where-Object { $listen -contains $_ }).Count -eq $want.Count) { $ok = $true; break }
}
Start-Sleep -Seconds 10
& cmd /c "bin\kj-system.cmd status" | Tee-Object -FilePath "$ev\05-进程状态.txt"
if (-not $ok) {
    Write-Host "部分端口 60 秒内未就绪。各进程日志的最后几行如下（同时保存到证据目录 05b-进程日志.txt）：" -ForegroundColor Yellow
    $tail = foreach ($f in Get-ChildItem "runtime\logs\*.out") { "----- $($f.Name)"; Get-Content $f.FullName -Tail 15 }
    $tail | Tee-Object -FilePath "$ev\05b-进程日志.txt"
    Copy-Item -Recurse -Force "runtime\logs" "$ev\logs" -ErrorAction SilentlyContinue
    $go = Read-Host "被测系统没有完全启动，后面的测评会失败。输入 y 继续，直接回车则停止系统并结束（请把上面的日志截图发回）"
    if ($go -ne "y") {
        & cmd /c "bin\kj-system.cmd stop" | Out-Null
        & "$PSScriptRoot\lab-alias.ps1" down -Adapter $Adapter
        Stop-Transcript | Out-Null
        Read-Host "已停止并删除地址，按回车退出"
        exit 1
    }
}

# ---- 5 监听证据
Step 5 "记录端口监听"
netstat -ano | Select-String "172\.22\." | Select-String "LISTENING" | Out-String -Width 160 | Tee-Object -FilePath "$ev\06-netstat-监听.txt"

# ---- 6 测评
Step 6 "执行合规测评（约 3 分钟）与闭锁全覆盖测试（约 3 分钟）"
& cmd /c "bin\kj-eval.cmd --config config\mine-lab.json --out `"$ev\lab-compliant.json`"" 2>&1 | Tee-Object -FilePath "$ev\07-测评输出.txt"
netstat -ano | Select-String "172\.22\." | Select-String "ESTABLISHED" | Out-String -Width 160 | Out-File -Encoding utf8 "$ev\08-netstat-连接.txt"
& cmd /c "bin\kj-lock.cmd --config config\mine-lab.json --out `"$ev\lab-lock.json`"" 2>&1 | Tee-Object -FilePath "$ev\09-闭锁测试输出.txt"

# ---- 7 桌面端截图
Step 7 "打开桌面端，请截图"
Start-Process cmd -ArgumentList "/c", "bin\kj-ui.cmd --config config\mine-lab.json --user diaodu" -WorkingDirectory $root
Write-Host "桌面端打开后，请截两张图并保存到下面的证据目录：" -ForegroundColor Yellow
Write-Host "  ① 左侧「网络孪生」页（能看到 172.22.17.10、172.22.18.10 等地址）"
Write-Host "  ② 左侧「监控总览」页"
Write-Host "  证据目录：$ev"
Write-Host "  （按 Win+Shift+S 截图，粘贴到画图后另存为 PNG）"
Start-Process explorer.exe $ev
Read-Host "截完图并关闭桌面端后，按回车继续"

# ---- 8 清理与复制
Step 8 "停止系统、删除地址、复制证据"
& cmd /c "bin\kj-system.cmd stop"
& "$PSScriptRoot\lab-alias.ps1" down -Adapter $Adapter
Copy-Item -Recurse -Force "runtime\logs" "$ev\logs" -ErrorAction SilentlyContinue
if (Test-Path (Split-Path -Parent $CopyTo)) {
    $dst = Join-Path $CopyTo "lab-evidence-$stamp"
    New-Item -ItemType Directory -Force -Path $dst | Out-Null
    Copy-Item -Recurse -Force "$ev\*" $dst
    Write-Host "证据已复制到 $dst" -ForegroundColor Green
} else {
    Write-Host "未找到同步目录 $(Split-Path -Parent $CopyTo)，请手动把证据目录复制给我：$ev" -ForegroundColor Yellow
}
Write-Host ""
Write-Host "全部完成。" -ForegroundColor Green
Stop-Transcript | Out-Null
