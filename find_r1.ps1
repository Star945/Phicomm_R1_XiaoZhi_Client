# 斐讯 R1 / 小讯 局域网 IP 快速定位脚本
# 1. 秒查上次缓存 IP
# 2. 自动识别本机在用物理网卡及其真实掩码（支持 /24、/23、/22，例如 192.168.68.0/23 会同时扫描 68 和 69 段）
# 3. 多线程直连 8080 端口发送原始 HTTP /api/act?op=ping（彻底绕过系统代理/TUN 干扰，2~4 秒扫完整个局域网）

param(
    [switch]$NoPrompt
)

$ErrorActionPreference = 'SilentlyContinue'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$cacheFile = Join-Path $env:TEMP 'r1_last_ip.txt'

function Probe-R1Raw([string]$ip, [int]$connectMs = 450, [int]$readMs = 900) {
    $tcp = $null
    try {
        $tcp = New-Object System.Net.Sockets.TcpClient
        $ar = $tcp.BeginConnect([System.Net.IPAddress]::Parse($ip), 8080, $null, $null)
        if (-not $ar.AsyncWaitHandle.WaitOne($connectMs, $false)) { return $null }
        $tcp.EndConnect($ar)
        $stream = $tcp.GetStream()
        $stream.ReadTimeout = $readMs
        $stream.WriteTimeout = $readMs
        $reqBytes = [System.Text.Encoding]::ASCII.GetBytes("GET /api/act?op=ping HTTP/1.0`r`nHost: $ip`:8080`r`nConnection: close`r`n`r`n")
        $stream.Write($reqBytes, 0, $reqBytes.Length)
        $stream.Flush()
        $buf = New-Object byte[] 2048
        $sb = New-Object System.Text.StringBuilder
        while ($true) {
            $n = $stream.Read($buf, 0, $buf.Length)
            if ($n -le 0) { break }
            [void]$sb.Append([System.Text.Encoding]::UTF8.GetString($buf, 0, $n))
            if ($sb.Length -gt 4096) { break }
        }
        $raw = $sb.ToString()
        if ($raw -match 'pong') {
            $idx = $raw.IndexOf("`r`n`r`n")
            $body = if ($idx -ge 0) { $raw.Substring($idx + 4).Trim() } else { $raw.Trim() }
            $info = $body
            try {
                $obj = $body | ConvertFrom-Json
                if ($obj -and $obj.msg) { $info = $obj.msg }
            } catch {}
            return [pscustomobject]@{ IP = $ip; Info = $info }
        }
    } catch {} finally {
        if ($tcp) { try { $tcp.Close() } catch {} }
    }
    return $null
}

function Get-ScanTargets {
    $upIfaces = Get-NetAdapter |
        Where-Object {
            $_.Status -eq 'Up' -and
            $_.Name -notmatch 'Loopback|vEthernet|WSL|Docker|VMware|VirtualBox|ZeroTier|Tailscale|Clash|Meta|Mihomo|Wintun|蓝牙|Bluetooth' -and
            $_.InterfaceDescription -notmatch 'Hyper-V|ZeroTier|Tailscale|Wintun|TAP-|TUN|Meta Tunnel|Virtual|Loopback|Bluetooth'
        } |
        Select-Object -ExpandProperty InterfaceIndex

    $ips = Get-NetIPAddress -AddressFamily IPv4 |
        Where-Object {
            ($upIfaces -contains $_.InterfaceIndex) -and
            $_.AddressState -eq 'Preferred' -and
            $_.IPAddress -notlike '127.*' -and
            $_.IPAddress -notlike '169.254.*' -and
            $_.IPAddress -notlike '198.18.*'
        }

    $targets = New-Object System.Collections.Generic.List[string]
    $descList = @()
    foreach ($a in $ips) {
        $bytes = [System.Net.IPAddress]::Parse($a.IPAddress).GetAddressBytes()
        [Array]::Reverse($bytes)
        $ipInt = [BitConverter]::ToUInt32($bytes, 0)
        $prefix = [int]$a.PrefixLength
        if ($prefix -lt 22) { $prefix = 24 }  # 防止超大私网段扫描过久，最大扫 /22 (1022)
        if ($prefix -gt 30) { continue }
        $mask = ([uint32]::MaxValue) -shl (32 - $prefix)
        $net = $ipInt -band $mask
        $bcast = $net -bor (-bnot $mask)
        $netBytes = [BitConverter]::GetBytes($net); [Array]::Reverse($netBytes)
        $descList += ("{0}/{1} ({2})" -f ([System.Net.IPAddress]::new($netBytes).IPAddressToString), $prefix, $a.InterfaceAlias)
        for ($cur = $net + 1; $cur -lt $bcast; $cur++) {
            if ($cur -eq $ipInt) { continue }
            $cb = [BitConverter]::GetBytes([uint32]$cur); [Array]::Reverse($cb)
            $targets.Add([System.Net.IPAddress]::new($cb).IPAddressToString)
        }
    }
    return [pscustomobject]@{
        Targets = ($targets | Select-Object -Unique)
        Desc    = ($descList | Select-Object -Unique)
    }
}

Write-Host "==========================================" -ForegroundColor Cyan
Write-Host "  斐讯 R1 (小讯) 局域网 IP 快速定位工具" -ForegroundColor Cyan
Write-Host "==========================================" -ForegroundColor Cyan

$found = @()

# 1. 秒查上次缓存 IP
if (Test-Path $cacheFile) {
    $lastIp = (Get-Content $cacheFile -Raw).Trim()
    if ($lastIp -match '^\d+\.\d+\.\d+\.\d+$') {
        Write-Host "[1/2] 优先核验上次记录 IP: $lastIp ..." -ForegroundColor DarkGray
        $hit = Probe-R1Raw -ip $lastIp -connectMs 500 -readMs 900
        if ($hit) { $found += $hit }
    }
}

# 2. 缓存未命中：多线程并发探测本机真实局域网段（支持 /24、/23、/22）
if ($found.Count -eq 0) {
    $scan = Get-ScanTargets
    if (-not $scan.Targets -or $scan.Targets.Count -eq 0) {
        Write-Host "未检测到可用的物理局域网网卡，请检查电脑 Wi-Fi / 有线连接。" -ForegroundColor Red
        if (-not $NoPrompt) { Read-Host "按回车退出" }
        exit 1
    }

    Write-Host ("[2/2] 正在并发扫描: " + ($scan.Desc -join ', ') + "，共 $($scan.Targets.Count) 个地址 ...") -ForegroundColor Yellow

    $worker = {
        param([string]$ip)
        $tcp = $null
        try {
            $tcp = New-Object System.Net.Sockets.TcpClient
            $ar = $tcp.BeginConnect([System.Net.IPAddress]::Parse($ip), 8080, $null, $null)
            if (-not $ar.AsyncWaitHandle.WaitOne(380, $false)) { return $null }
            $tcp.EndConnect($ar)
            $stream = $tcp.GetStream()
            $stream.ReadTimeout = 800
            $stream.WriteTimeout = 800
            $reqBytes = [System.Text.Encoding]::ASCII.GetBytes("GET /api/act?op=ping HTTP/1.0`r`nHost: $ip`:8080`r`nConnection: close`r`n`r`n")
            $stream.Write($reqBytes, 0, $reqBytes.Length)
            $stream.Flush()
            $buf = New-Object byte[] 2048
            $sb = New-Object System.Text.StringBuilder
            while ($true) {
                $n = $stream.Read($buf, 0, $buf.Length)
                if ($n -le 0) { break }
                [void]$sb.Append([System.Text.Encoding]::UTF8.GetString($buf, 0, $n))
                if ($sb.Length -gt 4096) { break }
            }
            $raw = $sb.ToString()
            if ($raw -match 'pong') {
                $idx = $raw.IndexOf("`r`n`r`n")
                $body = if ($idx -ge 0) { $raw.Substring($idx + 4).Trim() } else { $raw.Trim() }
                $info = $body
                try {
                    $obj = $body | ConvertFrom-Json
                    if ($obj -and $obj.msg) { $info = $obj.msg }
                } catch {}
                return [pscustomobject]@{ IP = $ip; Info = $info }
            }
        } catch {} finally {
            if ($tcp) { try { $tcp.Close() } catch {} }
        }
        return $null
    }

    $pool = [RunspaceFactory]::CreateRunspacePool(1, 96)
    $pool.Open()
    $jobs = New-Object System.Collections.Generic.List[object]
    foreach ($ip in $scan.Targets) {
        $ps = [PowerShell]::Create()
        $ps.RunspacePool = $pool
        [void]$ps.AddScript($worker).AddArgument($ip)
        $jobs.Add([pscustomobject]@{ PS = $ps; Handle = $ps.BeginInvoke() })
    }
    foreach ($j in $jobs) {
        try {
            $res = $j.PS.EndInvoke($j.Handle)
            if ($res) {
                foreach ($r in $res) {
                    if ($r -and $r.IP) { $found += $r }
                }
            }
        } catch {} finally {
            $j.PS.Dispose()
        }
    }
    $pool.Close()
    $pool.Dispose()
}

if ($found.Count -eq 0) {
    Write-Host ""
    Write-Host "未在当前局域网找到运行 8080 服务的 R1 音箱。" -ForegroundColor Red
    Write-Host "排查建议：确认电脑与 R1 连在同一个路由器/Wi-Fi，且 R1 已开机启动完成。" -ForegroundColor DarkYellow
    if (-not $NoPrompt) { Read-Host "按回车退出" }
    exit 1
}

$target = $found[0]
Set-Content -Path $cacheFile -Value $target.IP -Encoding ASCII
try { Set-Clipboard -Value $target.IP } catch {}

Write-Host ""
foreach ($item in $found) {
    Write-Host "  找到 R1 IP : $($item.IP)  (已复制到剪贴板)" -ForegroundColor Green
    Write-Host "  状态摘要   : $($item.Info)" -ForegroundColor Gray
    Write-Host "  PC 控制台  : http://$($item.IP):8080/" -ForegroundColor Cyan
    Write-Host "  手机 /m 版 : http://$($item.IP):8080/m" -ForegroundColor Cyan
    Write-Host "  无线 ADB   : adb connect $($item.IP):5555" -ForegroundColor DarkGray
    Write-Host ""
}

if ($NoPrompt) { exit 0 }

Write-Host "请选择操作（直接回车默认打开 PC 控制台）：" -ForegroundColor White
Write-Host "  [1] 打开 PC 控制台 (http://$($target.IP):8080/)"
Write-Host "  [2] 打开 /m 手机版 (http://$($target.IP):8080/m)"
Write-Host "  [3] 无线连接 ADB ($($target.IP):5555)"
Write-Host "  [0] 仅查看并退出"
$choice = Read-Host "输入数字"

switch ($choice) {
    '2' { Start-Process "http://$($target.IP):8080/m" }
    '3' {
        $adb = Join-Path $PSScriptRoot 'QtScrcpy-win-x64-v4.2.1\adb.exe'
        if (-not (Test-Path $adb)) { $adb = 'adb' }
        & $adb connect "$($target.IP):5555"
        Read-Host "按回车退出"
    }
    '0' { }
    default { Start-Process "http://$($target.IP):8080/" }
}
