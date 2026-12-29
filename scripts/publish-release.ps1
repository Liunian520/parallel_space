<#
.SYNOPSIS
  Alter Ego / 流年 App 更新服务「零源站占用 + 直传云存储 + CF 优选与直连/代理自动竞速」发版脚本。

.DESCRIPTION
  1. 绝不向用户源站 (app.liunianai.cn) 上传 APK 二进制：严格走 prepare-upload -> 云存储直传 PUT -> commit-upload；
     只传几百字节的元数据 JSON，不占用源站带宽与 PHP 内存。
  2. 发版前自动探测系统代理与真实物理网卡（绕过 singbox_tun / Clash TUN Fake-IP），
     并发对 Cloudflare 边缘节点 IP（直连）与系统代理进行真实上传吞吐测速对比，选出最快链路。
  3. 对 r2 / b2 等多个云存储目标并发直传，并在主线路卡顿（<32 KB/s 持续 20s）或超时时自动切换备用链路。
  4. 支持 `-BenchmarkOnly` 仅做「直连 + CF 优选 vs 代理」上传测速对比，不请求源站、不触发发版。

.EXAMPLE
  .\scripts\publish-release.ps1 -BenchmarkOnly

.EXAMPLE
  $env:LIUNIAN_AGENT_TOKEN = '<YOUR_TOKEN>'
  .\scripts\publish-release.ps1 -Changelog "v1.3.55 更新说明..."
#>
[CmdletBinding()]
param(
  [string]$ApkPath = '',
  [string]$AppKey = 'parallel-space',
  [string]$PackageName = 'com.parallelspace.parallel_space',
  [string]$Channel = 'stable',
  [string]$VersionName = '',
  [int]$VersionCode = 0,
  [string]$Changelog = '',
  [string]$ChangelogFile = '',
  [string]$MinOsVersion = 'Android 8.0+',
  [switch]$Draft,
  [string]$Proxy = '',
  [string]$Token = '',
  [switch]$BenchmarkOnly,
  [ValidateRange(128, 2048)]
  [int]$ProbeSizeKB = 512,
  [string[]]$OnlyDrivers = @(),
  [string]$ServiceBaseUrl = 'https://app.liunianai.cn'
)

$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$ScriptDir = if ($PSScriptRoot) { $PSScriptRoot } else { Split-Path -Parent $MyInvocation.MyCommand.Path }
$ProjectRoot = Split-Path -Parent $ScriptDir
if (-not (Test-Path (Join-Path $ProjectRoot 'pubspec.yaml'))) {
  $ProjectRoot = (Get-Location).Path
}

function Format-ProcessArguments {
  param([string[]]$ArgList)
  $quoted = foreach ($a in $ArgList) {
    if ($null -eq $a -or $a.Length -eq 0) {
      '""'
    } elseif ($a -match '[\s"\\]') {
      $escaped = ($a -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1'
      '"' + $escaped + '"'
    } else {
      $a
    }
  }
  return ($quoted -join ' ')
}

function Invoke-CurlProcess {
  param(
    [string[]]$Arguments,
    [int]$TimeoutMs = 450000
  )
  $psi = New-Object System.Diagnostics.ProcessStartInfo
  $psi.FileName = 'curl.exe'
  $psi.Arguments = Format-ProcessArguments -ArgList $Arguments
  $psi.UseShellExecute = $false
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $psi.CreateNoWindow = $true
  $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
  $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8

  $proc = New-Object System.Diagnostics.Process
  $proc.StartInfo = $psi
  try {
    [void]$proc.Start()
    $outTask = $proc.StandardOutput.ReadToEndAsync()
    $errTask = $proc.StandardError.ReadToEndAsync()
    $exited = $proc.WaitForExit($TimeoutMs)
    if (-not $exited) {
      try { $proc.Kill() } catch {}
      return [PSCustomObject]@{
        ExitCode = -1
        StdOut   = ''
        StdErr   = "Process timed out after ${TimeoutMs}ms"
      }
    }
    [void]$proc.WaitForExit()
    return [PSCustomObject]@{
      ExitCode = $proc.ExitCode
      StdOut   = $outTask.GetAwaiter().GetResult()
      StdErr   = $errTask.GetAwaiter().GetResult()
    }
  } finally {
    $proc.Dispose()
  }
}

function Normalize-ProxyUrl {
  param([string]$Raw)
  if ([string]::IsNullOrWhiteSpace($Raw)) { return '' }
  $val = $Raw.Trim()
  if ($val -match '=') {
    $parts = $val -split ';'
    $picked = ''
    foreach ($p in $parts) {
      if ($p -match '^\s*https=(.+)$') { $picked = $Matches[1].Trim(); break }
    }
    if (-not $picked) {
      foreach ($p in $parts) {
        if ($p -match '^\s*http=(.+)$') { $picked = $Matches[1].Trim(); break }
      }
    }
    if (-not $picked) {
      foreach ($p in $parts) {
        if ($p -match '^\s*socks\d*=(.+)$') {
          $s = $Matches[1].Trim()
          if ($s -notmatch '^[a-zA-Z0-9+.-]+://') { $s = 'socks5://' + $s }
          $picked = $s
          break
        }
      }
    }
    if (-not $picked) {
      $picked = ($parts[0] -replace '^\s*[^=]+=', '').Trim()
    }
    $val = $picked
  }
  if ($val -and ($val -notmatch '^[a-zA-Z0-9+.-]+://')) {
    $val = 'http://' + $val
  }
  return $val
}

function Get-DetectedProxy {
  param([string]$ExplicitProxy)
  if (-not [string]::IsNullOrWhiteSpace($ExplicitProxy)) {
    return Normalize-ProxyUrl $ExplicitProxy
  }
  foreach ($envName in @('HTTPS_PROXY', 'https_proxy', 'HTTP_PROXY', 'http_proxy', 'ALL_PROXY', 'all_proxy')) {
    $ev = [Environment]::GetEnvironmentVariable($envName)
    if (-not [string]::IsNullOrWhiteSpace($ev)) {
      return Normalize-ProxyUrl $ev
    }
  }
  try {
    $reg = Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' -ErrorAction Stop
    if ($reg.ProxyEnable -eq 1 -and -not [string]::IsNullOrWhiteSpace($reg.ProxyServer)) {
      return Normalize-ProxyUrl ([string]$reg.ProxyServer)
    }
  } catch {}
  return ''
}

function Get-PhysicalIpv4Interfaces {
  $virtualPattern = '(?i)(singbox|clash|mihomo|wintun|tun|tap|tailscale|wireguard|zerotier|vethernet|vmware|virtualbox|hyper-v|loopback|teredo|isatap)'
  $results = @()
  try {
    $routes = Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction Stop | Sort-Object RouteMetric
    $ips = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction Stop
    foreach ($rt in $routes) {
      $alias = [string]$rt.InterfaceAlias
      if ($alias -match $virtualPattern) { continue }
      $matchIps = $ips | Where-Object {
        $_.InterfaceIndex -eq $rt.ifIndex -and
        $_.IPAddress -notlike '127.*' -and
        $_.IPAddress -notlike '169.254.*' -and
        $_.IPAddress -notlike '172.18.*' -and
        $_.IPAddress -notlike '198.18.*'
      }
      foreach ($ipObj in $matchIps) {
        $isWifi = $alias -match '(?i)(wlan|wi-fi|wifi|wireless)'
        $results += [PSCustomObject]@{
          InterfaceIndex = [int]$rt.ifIndex
          Alias          = $alias
          IpAddress      = [string]$ipObj.IPAddress
          RouteMetric    = [int]$rt.RouteMetric
          IsWifi         = $isWifi
        }
      }
    }
  } catch {}
  return @($results | Sort-Object @{ Expression = { $_.IsWifi } }, @{ Expression = { $_.RouteMetric } })
}

function ConvertFrom-Ipv4UInt32 {
  param([string]$Ip)
  $addr = $null
  if (-not [System.Net.IPAddress]::TryParse($Ip, [ref]$addr)) { return $null }
  if ($addr.AddressFamily -ne [System.Net.Sockets.AddressFamily]::InterNetwork) { return $null }
  $b = $addr.GetAddressBytes()
  return ([uint32]$b[0] -shl 24) -bor ([uint32]$b[1] -shl 16) -bor ([uint32]$b[2] -shl 8) -bor ([uint32]$b[3])
}

function Test-IsCloudflareIpv4 {
  param([string]$Ip)
  $val = ConvertFrom-Ipv4UInt32 $Ip
  if ($null -eq $val) { return $false }
  $cidrs = @(
    @('104.16.0.0', 13),
    @('104.24.0.0', 14),
    @('172.64.0.0', 13),
    @('162.158.0.0', 15),
    @('188.114.96.0', 20),
    @('198.41.128.0', 17),
    @('141.101.64.0', 18),
    @('108.162.192.0', 18),
    @('190.93.240.0', 20),
    @('173.245.48.0', 20),
    @('103.21.244.0', 22),
    @('103.22.200.0', 22),
    @('103.31.4.0', 22),
    @('197.234.240.0', 22),
    @('131.0.72.0', 22)
  )
  foreach ($pair in $cidrs) {
    $net = ConvertFrom-Ipv4UInt32 $pair[0]
    $prefix = [int]$pair[1]
    $mask = if ($prefix -eq 0) { [uint32]0 } else { ([uint32]::MaxValue -shl (32 - $prefix)) -band [uint32]::MaxValue }
    if (($val -band $mask) -eq ($net -band $mask)) { return $true }
  }
  return $false
}

function Resolve-RealIpv4ViaDoH {
  param(
    [string]$HostName,
    [string]$PhysicalIp = ''
  )
  if ([string]::IsNullOrWhiteSpace($HostName)) { return @() }
  $endpoints = @(
    @{ url = "https://223.5.5.5/resolve?name=$([Uri]::EscapeDataString($HostName))&type=A"; accept = 'application/json' },
    @{ url = "https://1.1.1.1/dns-query?name=$([Uri]::EscapeDataString($HostName))&type=A"; accept = 'application/dns-json' }
  )
  $ips = New-Object System.Collections.Generic.List[string]
  foreach ($ep in $endpoints) {
    $args = @('-4', '-sS', '--connect-timeout', '4', '--max-time', '6', '-H', "Accept: $($ep.accept)")
    if (-not [string]::IsNullOrWhiteSpace($PhysicalIp)) {
      $args += @('--interface', $PhysicalIp, '--noproxy', '*')
    }
    $args += $ep.url
    $res = Invoke-CurlProcess -Arguments $args -TimeoutMs 10000
    if ($res.ExitCode -eq 0 -and -not [string]::IsNullOrWhiteSpace($res.StdOut)) {
      try {
        $json = $res.StdOut | ConvertFrom-Json
        foreach ($ans in @($json.Answer)) {
          if ([int]$ans.type -eq 1 -and -not [string]::IsNullOrWhiteSpace($ans.data)) {
            $cand = [string]$ans.data
            if ($cand -notlike '198.18.*' -and $cand -notlike '127.*' -and -not $ips.Contains($cand)) {
              $ips.Add($cand)
            }
          }
        }
      } catch {}
    }
    if ($ips.Count -gt 0) { break }
  }
  return $ips.ToArray()
}

# 自包含的并发 Worker 脚本块（兼容 Windows PowerShell 5.1 RunspacePool）
$ProbeWorkerScript = {
  param(
    [string]$Label,
    [string]$Mode,
    [string]$EdgeIp,
    [string[]]$CurlArgs,
    [int]$TimeoutMs
  )
  function Format-ArgStr([string[]]$List) {
    $q = foreach ($a in $List) {
      if ($null -eq $a -or $a.Length -eq 0) { '""' }
      elseif ($a -match '[\s"\\]') {
        $e = ($a -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1'
        '"' + $e + '"'
      } else { $a }
    }
    return ($q -join ' ')
  }
  $psi = New-Object System.Diagnostics.ProcessStartInfo
  $psi.FileName = 'curl.exe'
  $psi.Arguments = Format-ArgStr $CurlArgs
  $psi.UseShellExecute = $false
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $psi.CreateNoWindow = $true
  $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
  $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8
  $proc = New-Object System.Diagnostics.Process
  $proc.StartInfo = $psi
  try {
    [void]$proc.Start()
    $outT = $proc.StandardOutput.ReadToEndAsync()
    $errT = $proc.StandardError.ReadToEndAsync()
    if (-not $proc.WaitForExit($TimeoutMs)) {
      try { $proc.Kill() } catch {}
      return [PSCustomObject]@{
        Label = $Label; Mode = $Mode; EdgeIp = $EdgeIp
        HttpCode = 0; ConnSec = 0.0; TlsSec = 0.0; TotalSec = ($TimeoutMs / 1000.0)
        SpeedBps = 0.0; ExitCode = -1; Error = 'timeout'
      }
    }
    [void]$proc.WaitForExit()
    $stdout = $outT.GetAwaiter().GetResult()
    $stderr = $errT.GetAwaiter().GetResult()
    $code = 0; $conn = 0.0; $tls = 0.0; $tot = 0.0; $spd = 0.0
    if ($stdout -match 'CODE=(\d+)\s+CONN=([0-9.]+)\s+TLS=([0-9.]+)\s+TOTAL=([0-9.]+)\s+SPEED=([0-9.]+)') {
      $code = [int]$Matches[1]
      $conn = [double]::Parse($Matches[2], [System.Globalization.CultureInfo]::InvariantCulture)
      $tls = [double]::Parse($Matches[3], [System.Globalization.CultureInfo]::InvariantCulture)
      $tot = [double]::Parse($Matches[4], [System.Globalization.CultureInfo]::InvariantCulture)
      $spd = [double]::Parse($Matches[5], [System.Globalization.CultureInfo]::InvariantCulture)
    }
    return [PSCustomObject]@{
      Label = $Label; Mode = $Mode; EdgeIp = $EdgeIp
      HttpCode = $code; ConnSec = $conn; TlsSec = $tls; TotalSec = $tot
      SpeedBps = $spd; ExitCode = $proc.ExitCode
      Error = $(if ($proc.ExitCode -ne 0) { ($stderr -split "`r?`n")[0] } else { '' })
    }
  } finally {
    $proc.Dispose()
  }
}

function Invoke-ParallelCurlProbes {
  param(
    [object[]]$Tasks,
    [int]$MaxConcurrency = 8
  )
  if (-not $Tasks -or $Tasks.Count -eq 0) { return @() }
  $pool = [runspacefactory]::CreateRunspacePool(1, [Math]::Min($MaxConcurrency, [Math]::Max(1, $Tasks.Count)))
  $pool.Open()
  $handles = New-Object System.Collections.Generic.List[object]
  try {
    foreach ($t in $Tasks) {
      $ps = [powershell]::Create()
      $ps.RunspacePool = $pool
      [void]$ps.AddScript($ProbeWorkerScript.ToString()).AddParameter('Label', [string]$t.Label).AddParameter('Mode', [string]$t.Mode).AddParameter('EdgeIp', [string]$t.EdgeIp).AddParameter('CurlArgs', [string[]]$t.CurlArgs).AddParameter('TimeoutMs', [int]$t.TimeoutMs)
      $ar = $ps.BeginInvoke()
      $handles.Add([PSCustomObject]@{ Ps = $ps; Ar = $ar })
    }
    $out = New-Object System.Collections.Generic.List[object]
    foreach ($h in $handles) {
      try {
        $res = $h.Ps.EndInvoke($h.Ar)
        if ($res) { $out.Add($res[0]) }
      } finally {
        $h.Ps.Dispose()
      }
    }
    return $out.ToArray()
  } finally {
    $pool.Close()
    $pool.Dispose()
  }
}

function Measure-UploadRoutes {
  param(
    [string]$PhysicalIp,
    [string]$ProxyUrl,
    [int]$ProbeKB,
    [string[]]$ExtraCfIps = @()
  )
  $candidates = New-Object System.Collections.Generic.List[string]
  foreach ($ip in @(
    '104.17.148.22',
    '104.18.2.161',
    '104.19.240.93',
    '104.20.157.5',
    '104.21.49.253',
    '162.159.135.42',
    '162.159.136.42',
    '172.64.155.209',
    '172.67.198.22',
    '188.114.97.3'
  )) { $candidates.Add($ip) }
  foreach ($ip in $ExtraCfIps) {
    if ((Test-IsCloudflareIpv4 $ip) -and -not $candidates.Contains($ip)) {
      $candidates.Add($ip)
    }
  }

  $tmpProbe = Join-Path ([System.IO.Path]::GetTempPath()) ("ae_up_probe_" + [Guid]::NewGuid().ToString('N').Substring(0, 8) + '.bin')
  $bytes = New-Object byte[] ($ProbeKB * 1024)
  (New-Object System.Random 20261126).NextBytes($bytes)
  [System.IO.File]::WriteAllBytes($tmpProbe, $bytes)

  $fmt = 'CODE=%{http_code} CONN=%{time_connect} TLS=%{time_appconnect} TOTAL=%{time_total} SPEED=%{speed_upload}'
  $tasks = New-Object System.Collections.Generic.List[object]
  try {
    if (-not [string]::IsNullOrWhiteSpace($PhysicalIp)) {
      foreach ($ip in $candidates) {
        $tasks.Add([PSCustomObject]@{
          Label     = "直连 CF $ip"
          Mode      = 'direct-cf'
          EdgeIp    = $ip
          TimeoutMs = 15000
          CurlArgs  = @(
            '-4', '-sS', '--interface', $PhysicalIp, '--noproxy', '*',
            '--connect-timeout', '4', '--max-time', '10',
            '-o', 'NUL', '-H', 'Expect:',
            '--resolve', "speed.cloudflare.com:443:$ip",
            '-w', $fmt, '-X', 'POST', '--data-binary', "@$tmpProbe",
            'https://speed.cloudflare.com/__up'
          )
        })
      }
    }
    if (-not [string]::IsNullOrWhiteSpace($ProxyUrl)) {
      $tasks.Add([PSCustomObject]@{
        Label     = "代理 ($ProxyUrl)"
        Mode      = 'proxy'
        EdgeIp    = ''
        TimeoutMs = 18000
        CurlArgs  = @(
          '-4', '-sS', '-x', $ProxyUrl,
          '--connect-timeout', '5', '--max-time', '12',
          '-o', 'NUL', '-H', 'Expect:',
          '-w', $fmt, '-X', 'POST', '--data-binary', "@$tmpProbe",
          'https://speed.cloudflare.com/__up'
        )
      })
    } else {
      $tasks.Add([PSCustomObject]@{
        Label     = '系统默认直连 (DNS)'
        Mode      = 'default'
        EdgeIp    = ''
        TimeoutMs = 18000
        CurlArgs  = @(
          '-4', '-sS', '--connect-timeout', '5', '--max-time', '12',
          '-o', 'NUL', '-H', 'Expect:',
          '-w', $fmt, '-X', 'POST', '--data-binary', "@$tmpProbe",
          'https://speed.cloudflare.com/__up'
        )
      })
    }

    $raw = Invoke-ParallelCurlProbes -Tasks ($tasks.ToArray()) -MaxConcurrency 8
  } finally {
    Remove-Item -Force $tmpProbe -ErrorAction SilentlyContinue
  }

  $okDirect = @($raw | Where-Object { $_.Mode -eq 'direct-cf' -and $_.HttpCode -eq 200 } | Sort-Object SpeedBps -Descending)
  $okOther  = @($raw | Where-Object { $_.Mode -ne 'direct-cf' -and $_.HttpCode -eq 200 } | Sort-Object SpeedBps -Descending)
  $allRanked = @($raw | Sort-Object @{ Expression = { if ($_.HttpCode -eq 200) { 0 } else { 1 } } }, @{ Expression = { -$_.SpeedBps } })
  $bestOk = @($raw | Where-Object { $_.HttpCode -eq 200 } | Sort-Object SpeedBps -Descending)

  return [PSCustomObject]@{
    All          = $allRanked
    OkDirectCf   = $okDirect
    BestDirectCf = if ($okDirect.Count -gt 0) { $okDirect[0] } else { $null }
    BestOther    = if ($okOther.Count -gt 0) { $okOther[0] } else { $null }
    Winner       = if ($bestOk.Count -gt 0) { $bestOk[0] } else { $null }
  }
}

function Invoke-ControlJson {
  param(
    [string]$Method,
    [string]$Uri,
    [string]$Token,
    [string]$JsonBody = '',
    [string]$ProxyUrl = '',
    [string]$PhysicalIp = '',
    [switch]$AllowUnauth
  )
  $tmpBody = $null
  $argsBase = New-Object System.Collections.Generic.List[string]
  $argsBase.Add('-4')
  $argsBase.Add('-sS')
  $argsBase.Add('--connect-timeout')
  $argsBase.Add('10')
  $argsBase.Add('--max-time')
  $argsBase.Add('30')
  $argsBase.Add('-X')
  $argsBase.Add($Method)
  if (-not $AllowUnauth -and -not [string]::IsNullOrWhiteSpace($Token)) {
    $argsBase.Add('-H')
    $argsBase.Add("Authorization: Bearer $Token")
  }
  if (-not [string]::IsNullOrWhiteSpace($JsonBody)) {
    $tmpBody = Join-Path ([System.IO.Path]::GetTempPath()) ("ae_ctrl_" + [Guid]::NewGuid().ToString('N').Substring(0, 8) + '.json')
    [System.IO.File]::WriteAllBytes($tmpBody, [System.Text.Encoding]::UTF8.GetBytes($JsonBody))
    $argsBase.Add('-H')
    $argsBase.Add('Content-Type: application/json')
    $argsBase.Add('--data-binary')
    $argsBase.Add("@$tmpBody")
  }

  $attempts = New-Object System.Collections.Generic.List[object]
  if (-not [string]::IsNullOrWhiteSpace($PhysicalIp)) {
    $attempts.Add(@('--interface', $PhysicalIp, '--noproxy', '*'))
  }
  if (-not [string]::IsNullOrWhiteSpace($ProxyUrl)) {
    $attempts.Add(@('-x', $ProxyUrl))
  }
  $attempts.Add(@())

  try {
    $lastErr = ''
    foreach ($extra in $attempts) {
      $fullArgs = $argsBase.ToArray() + $extra + @($Uri)
      $res = Invoke-CurlProcess -Arguments $fullArgs -TimeoutMs 40000
      if ($res.ExitCode -eq 0 -and -not [string]::IsNullOrWhiteSpace($res.StdOut)) {
        try {
          return ($res.StdOut | ConvertFrom-Json)
        } catch {
          $lastErr = "Invalid JSON response"
        }
      } else {
        $lastErr = "curl exit=$($res.ExitCode) $($res.StdErr)"
      }
    }
    throw "Control API call failed ($Method $Uri): $lastErr"
  } finally {
    if ($tmpBody) { Remove-Item -Force $tmpBody -ErrorAction SilentlyContinue }
  }
}

function Build-TargetUploadPlan {
  param(
    [object]$Target,
    [object]$Bench,
    [string]$PhysicalIp,
    [string]$ProxyUrl
  )
  $drv = [string]$Target.driver
  $putUrl = [string]$Target.put_url
  $uriObj = [Uri]$putUrl
  $targetHost = $uriObj.Host

  $dohIps = if ($PhysicalIp) { Resolve-RealIpv4ViaDoH -HostName $targetHost -PhysicalIp $PhysicalIp } else { @() }
  $isCfHost = ($targetHost -like '*.cloudflarestorage.com') -or (@($dohIps | Where-Object { Test-IsCloudflareIpv4 $_ }).Count -gt 0)

  # 只允许通过 strict HTTPS HEAD 验证的 (host, IP/proxy) 线路上场，防止错误 IP 导致 403/TLS 失败浪费时间
  $tlsProbeTasks = New-Object System.Collections.Generic.List[object]
  $fmtHead = 'CODE=%{http_code} CONN=%{time_connect} TLS=%{time_appconnect} TOTAL=%{time_total} SPEED=%{speed_upload}'

  $candDirectIps = New-Object System.Collections.Generic.List[string]
  if ($isCfHost) {
    foreach ($r in @($Bench.OkDirectCf | Select-Object -First 4)) {
      if (-not $candDirectIps.Contains($r.EdgeIp)) { $candDirectIps.Add($r.EdgeIp) }
    }
  }
  foreach ($ip in $dohIps) {
    if (-not $candDirectIps.Contains($ip)) { $candDirectIps.Add($ip) }
  }

  if ($PhysicalIp) {
    foreach ($ip in $candDirectIps) {
      $tlsProbeTasks.Add([PSCustomObject]@{
        Label     = "直连 $ip"
        Mode      = 'direct'
        EdgeIp    = $ip
        TimeoutMs = 8000
        CurlArgs  = @(
          '-4', '-sS', '-I', '--interface', $PhysicalIp, '--noproxy', '*',
          '--connect-timeout', '4', '--max-time', '6',
          '--resolve', "${targetHost}:443:${ip}",
          '-o', 'NUL', '-w', $fmtHead, "https://${targetHost}/"
        )
      })
    }
  }
  if (-not [string]::IsNullOrWhiteSpace($ProxyUrl)) {
    $tlsProbeTasks.Add([PSCustomObject]@{
      Label     = "代理 $ProxyUrl"
      Mode      = 'proxy'
      EdgeIp    = ''
      TimeoutMs = 9000
      CurlArgs  = @(
        '-4', '-sS', '-I', '-x', $ProxyUrl,
        '--connect-timeout', '5', '--max-time', '7',
        '-o', 'NUL', '-w', $fmtHead, "https://${targetHost}/"
      )
    })
  }

  $headRes = if ($tlsProbeTasks.Count -gt 0) { Invoke-ParallelCurlProbes -Tasks ($tlsProbeTasks.ToArray()) -MaxConcurrency 6 } else { @() }
  $validHeads = @($headRes | Where-Object { $_.ExitCode -eq 0 -and $_.HttpCode -ge 200 -and $_.HttpCode -lt 500 })

  $directWinsBench = ($null -ne $Bench.BestDirectCf) -and (
    ($null -eq $Bench.BestOther) -or ($Bench.BestDirectCf.SpeedBps -ge $Bench.BestOther.SpeedBps)
  )

  # 按「实测上传速率优先 + 代理 vs 直连对比」组装按优先级排列的候选线路（仅 CF 宿主优先直连优选 IP，非 CF 海外存储存在代理时优先代理）
  $routes = New-Object System.Collections.Generic.List[object]
  $directHeads = @($validHeads | Where-Object { $_.Mode -eq 'direct' })
  $proxyHeads  = @($validHeads | Where-Object { $_.Mode -eq 'proxy' })
  $preferDirect = $isCfHost -and $directWinsBench

  if ($preferDirect) {
    foreach ($dh in ($directHeads | Sort-Object {
      $edgeKey = $_.EdgeIp
      $bMatch = $Bench.OkDirectCf | Where-Object { $_.EdgeIp -eq $edgeKey } | Select-Object -First 1
      if ($bMatch) { -$bMatch.SpeedBps } else { $_.TlsSec * 1000.0 }
    } | Select-Object -First 2)) {
      $routes.Add([PSCustomObject]@{
        Label    = "直连($($dh.EdgeIp))"
        CurlOpts = @('--interface', $PhysicalIp, '--noproxy', '*', '--resolve', "${targetHost}:443:$($dh.EdgeIp)")
      })
    }
    foreach ($ph in $proxyHeads) {
      $routes.Add([PSCustomObject]@{
        Label    = "代理备用"
        CurlOpts = @('-x', $ProxyUrl)
      })
    }
  } else {
    foreach ($ph in $proxyHeads) {
      $routes.Add([PSCustomObject]@{
        Label    = "代理优选"
        CurlOpts = @('-x', $ProxyUrl)
      })
    }
    foreach ($dh in ($directHeads | Sort-Object TlsSec | Select-Object -First 2)) {
      $routes.Add([PSCustomObject]@{
        Label    = "直连备用($($dh.EdgeIp))"
        CurlOpts = @('--interface', $PhysicalIp, '--noproxy', '*', '--resolve', "${targetHost}:443:$($dh.EdgeIp)")
      })
    }
  }

  # 兜底：若上述 TLS 探活全为空，仍保留物理网卡 / 默认线路兜底一次
  if ($routes.Count -eq 0) {
    if ($PhysicalIp) {
      $routes.Add([PSCustomObject]@{
        Label    = "物理网卡直连"
        CurlOpts = @('--interface', $PhysicalIp, '--noproxy', '*')
      })
    }
    if ($ProxyUrl) {
      $routes.Add([PSCustomObject]@{
        Label    = "系统代理"
        CurlOpts = @('-x', $ProxyUrl)
      })
    }
  }
  $routes.Add([PSCustomObject]@{ Label = '系统默认路由'; CurlOpts = @() })

  $extraHeaders = @()
  if ($Target.headers) {
    foreach ($prop in $Target.headers.PSObject.Properties) {
      $extraHeaders += [PSCustomObject]@{ Name = [string]$prop.Name; Value = [string]$prop.Value }
    }
  }

  return [PSCustomObject]@{
    Driver       = $drv
    Host         = $targetHost
    PutUrl       = $putUrl
    ExtraHeaders = $extraHeaders
    Routes       = @($routes.ToArray() | Select-Object -First 4)
  }
}

# ==================== 1. 探测本机网络：物理网卡 + 代理 + CF 优选竞速 ====================
$detectedProxy = Get-DetectedProxy -ExplicitProxy $Proxy
$physNics = Get-PhysicalIpv4Interfaces
$primaryPhys = if ($physNics.Count -gt 0) { $physNics[0] } else { $null }
$physIp = if ($primaryPhys) { $primaryPhys.IpAddress } else { '' }

Write-Host '=== 网络环境探测（不访问源站）===' -ForegroundColor Cyan
if ($primaryPhys) {
  Write-Host ("物理出口网卡: {0} ({1}, Metric={2})" -f $primaryPhys.Alias, $physIp, $primaryPhys.RouteMetric)
} else {
  Write-Host "物理出口网卡: 未发现独立物理 IPv4，将使用系统默认路由" -ForegroundColor Yellow
}
if ($detectedProxy) {
  Write-Host ("检测到系统/指定代理: {0}" -f $detectedProxy)
} else {
  Write-Host "检测到系统/指定代理: 无（纯直连）"
}

Write-Host ("正在并发测速对比：直连(绕过TUN) + CF 边缘节点 vs 代理（每次 {0} KB）..." -f $ProbeSizeKB)
$bench = Measure-UploadRoutes -PhysicalIp $physIp -ProxyUrl $detectedProxy -ProbeKB $ProbeSizeKB

Write-Host ''
Write-Host '模式        | 节点/链路                      | 状态 | TLS(s) | 上传速度' -ForegroundColor Cyan
Write-Host '------------+--------------------------------+------+--------+------------'
foreach ($r in $bench.All) {
  $spdKbs = [Math]::Round($r.SpeedBps / 1024.0, 1)
  $statusStr = if ($r.HttpCode -eq 200) { 'OK  ' } else { ('ERR' + $r.HttpCode) }
  Write-Host ("{0,-11} | {1,-30} | {2,-4} | {3,6:N2} | {4,7:N1} KB/s" -f $r.Mode, $r.Label, $statusStr, $r.TlsSec, $spdKbs)
}
Write-Host ''
if ($bench.Winner) {
  $winKbs = [Math]::Round($bench.Winner.SpeedBps / 1024.0, 1)
  Write-Host ("最快上传线路: [{0}] -> {1:N1} KB/s" -f $bench.Winner.Label, $winKbs) -ForegroundColor Green
  if ($bench.BestDirectCf -and $bench.BestOther -and $bench.BestOther.SpeedBps -gt 0) {
    $ratio = [Math]::Round($bench.BestDirectCf.SpeedBps / $bench.BestOther.SpeedBps, 2)
    if ($ratio -ge 1.0) {
      Write-Host ("对比结论: 直连 + 优选 CF 节点比代理快 {0} 倍（将优先直连，代理自动兜底）" -f $ratio) -ForegroundColor Green
    } else {
      Write-Host ("对比结论: 当前代理比直连更快，将优先走代理并保留直连兜底") -ForegroundColor Green
    }
  }
} else {
  Write-Host "警告: 所有公开测速节点均未成功，将在上传阶段按系统默认与备用链路自动重试" -ForegroundColor Yellow
}

if ($BenchmarkOnly) {
  Write-Host "已开启 -BenchmarkOnly：测速完成，未向 $ServiceBaseUrl 发送任何请求。"
  exit 0
}

# ==================== 2. 解析 APK 与版本元数据 ====================
$pubspecPath = Join-Path $ProjectRoot 'pubspec.yaml'
$pubspecRaw = Get-Content $pubspecPath -Raw
if ($pubspecRaw -match '(?m)^version:\s*([0-9]+\.[0-9]+\.[0-9]+)\+([0-9]+)') {
  if ([string]::IsNullOrWhiteSpace($VersionName)) { $VersionName = $Matches[1] }
  if ($VersionCode -le 0) { $VersionCode = [int]$Matches[2] }
}
if (-not $ApkPath) {
  $alterEgoApk = Join-Path $ProjectRoot "build\app\outputs\flutter-apk\alter_ego_v${VersionName}_arm64.apk"
  $legacyNamedApk = Join-Path $ProjectRoot "build\app\outputs\flutter-apk\parallel_space_v${VersionName}_arm64.apk"
  $splitApk = Join-Path $ProjectRoot 'build\app\outputs\flutter-apk\app-arm64-v8a-release.apk'
  if (Test-Path $alterEgoApk) { $ApkPath = $alterEgoApk }
  elseif (Test-Path $legacyNamedApk) { $ApkPath = $legacyNamedApk }
  elseif (Test-Path $splitApk) { $ApkPath = $splitApk }
  else { throw "未找到 ARM64 Release APK，请先执行 .\scripts\build-release-arm64.ps1 或显式传入 -ApkPath" }
}
$apkItem = Get-Item $ApkPath -ErrorAction Stop
$fileSize = [int64]$apkItem.Length
$fileSha = (Get-FileHash $apkItem.FullName -Algorithm SHA256).Hash.ToLowerInvariant()

# 尽量用 aapt2 提取 APK 真实的 split versionCode（如 14354），避免和 pubspec 基础码混淆
$aapt2Candidates = @(
  'C:\Users\LiunianSauce\Desktop\appphpstart\timetable-importer\android-sdk\build-tools\30.0.3\aapt2.exe'
)
if ($env:ANDROID_HOME) {
  $btDir = Join-Path $env:ANDROID_HOME 'build-tools'
  if (Test-Path $btDir) {
    $foundAapt2 = Get-ChildItem $btDir -Recurse -Filter 'aapt2.exe' -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1
    if ($foundAapt2) { $aapt2Candidates += $foundAapt2.FullName }
  }
}
$userSetVersionCode = $PSBoundParameters.ContainsKey('VersionCode') -and $VersionCode -gt 0
$userSetVersionName = $PSBoundParameters.ContainsKey('VersionName') -and -not [string]::IsNullOrWhiteSpace($VersionName)
foreach ($a2 in $aapt2Candidates) {
  if (Test-Path $a2) {
    $badging = & $a2 dump badging $apkItem.FullName | Select-Object -First 5 | Out-String
    if ($badging -match "versionCode='(\d+)'\s+versionName='([^']+)'") {
      if (-not $userSetVersionCode) { $VersionCode = [int]$Matches[1] }
      if (-not $userSetVersionName) { $VersionName = $Matches[2] }
    }
    break
  }
}
if (-not $userSetVersionCode -and $VersionCode -lt 14000 -and $apkItem.Name -match 'arm64') {
  $VersionCode += 2000
}

if ([string]::IsNullOrWhiteSpace($Token)) {
  $Token = [string]$env:LIUNIAN_AGENT_TOKEN
}
if ([string]::IsNullOrWhiteSpace($Token)) {
  $localAgentPath = Join-Path $ScriptDir 'agent.local.ps1'
  if (Test-Path $localAgentPath) {
    $localCfg = . $localAgentPath
    if ($localCfg -is [hashtable] -and $localCfg.AgentToken) {
      $cand = [string]$localCfg.AgentToken
      if (-not [string]::IsNullOrWhiteSpace($cand) -and $cand -notmatch 'YOUR_') {
        $Token = $cand.Trim()
      }
    }
  }
}
if ([string]::IsNullOrWhiteSpace($Token)) {
  throw '缺少 Agent 令牌：请传入 -Token、设置 $env:LIUNIAN_AGENT_TOKEN 或配置 scripts/agent.local.ps1'
}

if (-not $Changelog -and $ChangelogFile -and (Test-Path $ChangelogFile)) {
  $Changelog = (Get-Content $ChangelogFile -Raw -Encoding UTF8).Trim()
}
if (-not $Changelog) {
  $Changelog = "v${VersionName} 正式发布"
}

Write-Host ''
Write-Host ("=== 准备两段式云端直传发版 (APK 零流量经过源站) ===" ) -ForegroundColor Cyan
Write-Host ("APK: {0} ({1:N0} 字节, SHA-256: {2})" -f $apkItem.Name, $fileSize, $fileSha)
Write-Host ("版本: {0} (versionCode={1}, channel={2})" -f $VersionName, $VersionCode, $Channel)

$prepPayload = @{
  package_name = $PackageName
  channel      = $Channel
  version_code = $VersionCode
  version_name = $VersionName
  file_name    = $apkItem.Name
  file_size    = $fileSize
  sha256       = $fileSha
} | ConvertTo-Json -Depth 4

$prepResp = Invoke-ControlJson -Method 'POST' `
  -Uri "$ServiceBaseUrl/api/v1/agent/apps/$AppKey/releases/prepare-upload" `
  -Token $Token -JsonBody $prepPayload -ProxyUrl $detectedProxy -PhysicalIp $physIp

if (-not $prepResp.ok) {
  throw ("prepare-upload 失败: " + ($prepResp | ConvertTo-Json -Depth 6 -Compress))
}

$sessionUid = [string]$prepResp.data.session_uid
$targets = if ($null -ne $prepResp.data.targets) { @($prepResp.data.targets | Where-Object { $null -ne $_ }) } else { @() }
if ($OnlyDrivers.Count -gt 0) {
  $filtered = @($targets | Where-Object { $OnlyDrivers -contains [string]$_.driver })
  if ($filtered.Count -eq 0) {
    $avail = ($targets | ForEach-Object { $_.driver }) -join ', '
    throw ("-OnlyDrivers ($($OnlyDrivers -join ', ')) 未匹配到任何可用节点，可选节点: $avail")
  }
  $targets = $filtered
}
Write-Host ("prepare-upload 成功 session_uid={0}, 云镜像节点={1}" -f $sessionUid, (($targets | ForEach-Object { $_.driver }) -join ', '))

# ==================== 3. 为每个镜像制定路由方案并发直传 ====================
$plans = foreach ($t in $targets) {
  Build-TargetUploadPlan -Target $t -Bench $bench -PhysicalIp $physIp -ProxyUrl $detectedProxy
}

foreach ($pl in $plans) {
  $routeNames = ($pl.Routes | ForEach-Object { $_.Label }) -join ' -> '
  Write-Host ("[{0}] 宿主={1}，计划线路序: {2}" -f $pl.Driver, $pl.Host, $routeNames)
}

$uploadWorker = {
  param(
    [string]$Driver,
    [string]$PutUrl,
    [string]$FilePath,
    [object[]]$ExtraHeaders,
    [object[]]$Routes
  )
  function Format-ArgStr([string[]]$List) {
    $q = foreach ($a in $List) {
      if ($null -eq $a -or $a.Length -eq 0) { '""' }
      elseif ($a -match '[\s"\\]') {
        $e = ($a -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1'
        '"' + $e + '"'
      } else { $a }
    }
    return ($q -join ' ')
  }
  $logs = New-Object System.Collections.Generic.List[string]
  $routeIndex = 0
  foreach ($rt in $Routes) {
    $routeIndex++
    $isLast = ($routeIndex -eq $Routes.Count)
    $spdLimit = if ($isLast) { '2048' } else { '32768' }
    $spdTime  = if ($isLast) { '45' } else { '20' }
    $maxTime  = if ($isLast) { '420' } else { '240' }
    $connTime = if ($isLast) { '20' } else { '15' }

    $curlArgs = New-Object System.Collections.Generic.List[string]
    $curlArgs.Add('-4'); $curlArgs.Add('-sS')
    $curlArgs.Add('--connect-timeout'); $curlArgs.Add($connTime)
    $curlArgs.Add('--speed-limit'); $curlArgs.Add($spdLimit)
    $curlArgs.Add('--speed-time'); $curlArgs.Add($spdTime)
    $curlArgs.Add('--max-time'); $curlArgs.Add($maxTime)
    $curlArgs.Add('-H'); $curlArgs.Add('Expect:')
    foreach ($opt in @($rt.CurlOpts)) { $curlArgs.Add([string]$opt) }
    foreach ($h in $ExtraHeaders) {
      $curlArgs.Add('-H')
      $curlArgs.Add("$($h.Name): $($h.Value)")
    }
    $curlArgs.Add('-o'); $curlArgs.Add('NUL')
    $curlArgs.Add('-w'); $curlArgs.Add('CODE=%{http_code} SIZE=%{size_upload} SPEED=%{speed_upload} TOTAL=%{time_total}')
    $curlArgs.Add('-X'); $curlArgs.Add('PUT')
    $curlArgs.Add('--upload-file'); $curlArgs.Add($FilePath)
    $curlArgs.Add($PutUrl)

    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = 'curl.exe'
    $psi.Arguments = Format-ArgStr ($curlArgs.ToArray())
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
    $psi.StandardErrorEncoding = [System.Text.Encoding]::UTF8

    $proc = New-Object System.Diagnostics.Process
    $proc.StartInfo = $psi
    try {
      [void]$proc.Start()
      $outT = $proc.StandardOutput.ReadToEndAsync()
      $errT = $proc.StandardError.ReadToEndAsync()
      $waitMs = (([int]$maxTime + 15) * 1000)
      if (-not $proc.WaitForExit($waitMs)) {
        try { $proc.Kill() } catch {}
        $logs.Add("  [$Driver] 线路 $($rt.Label): 超时放弃，切换下一条")
        continue
      }
      [void]$proc.WaitForExit()
      $stdout = $outT.GetAwaiter().GetResult()
      $stderr = $errT.GetAwaiter().GetResult()
      if ($proc.ExitCode -eq 0 -and $stdout -match 'CODE=(20[0-4])\s+SIZE=(\d+)\s+SPEED=([0-9.]+)\s+TOTAL=([0-9.]+)') {
        $httpCode = [int]$Matches[1]
        $upBytes  = [int64]$Matches[2]
        $upSpeed  = [double]::Parse($Matches[3], [System.Globalization.CultureInfo]::InvariantCulture)
        $upTot    = [double]::Parse($Matches[4], [System.Globalization.CultureInfo]::InvariantCulture)
        $logs.Add("  [$Driver] 线路 $($rt.Label): 成功 HTTP $httpCode ($upBytes 字节, $([Math]::Round($upSpeed/1024.0, 1)) KB/s, ${upTot}s)")
        return [PSCustomObject]@{
          Driver = $Driver; Ok = $true; Route = $rt.Label
          SpeedBps = $upSpeed; TotalSec = $upTot; Logs = $logs.ToArray()
        }
      }
      $errLine = ($stderr -split "`r?`n")[0]
      $logs.Add("  [$Driver] 线路 $($rt.Label): 失败 exit=$($proc.ExitCode) $stdout $errLine")
    } finally {
      $proc.Dispose()
    }
  }
  return [PSCustomObject]@{
    Driver = $Driver; Ok = $false; Route = ''; SpeedBps = 0.0; TotalSec = 0.0; Logs = $logs.ToArray()
  }
}

Write-Host '正在并发上传所有云镜像节点...' -ForegroundColor Cyan
$pool = [runspacefactory]::CreateRunspacePool(1, [Math]::Max(1, $plans.Count))
$pool.Open()
$uploadResults = @()
try {
  $jobs = foreach ($pl in $plans) {
    $ps = [powershell]::Create()
    $ps.RunspacePool = $pool
    [void]$ps.AddScript($uploadWorker.ToString()).AddParameter('Driver', [string]$pl.Driver).AddParameter('PutUrl', [string]$pl.PutUrl).AddParameter('FilePath', [string]$apkItem.FullName).AddParameter('ExtraHeaders', $pl.ExtraHeaders).AddParameter('Routes', $pl.Routes)
    [PSCustomObject]@{ Ps = $ps; Ar = $ps.BeginInvoke() }
  }
  foreach ($j in $jobs) {
    try {
      $res = $j.Ps.EndInvoke($j.Ar)
      if ($res) { $uploadResults += $res[0] }
    } finally {
      $j.Ps.Dispose()
    }
  }
} finally {
  $pool.Close()
  $pool.Dispose()
}

foreach ($ur in $uploadResults) {
  foreach ($line in $ur.Logs) { Write-Host $line }
}
$okDrivers = @($uploadResults | Where-Object { $_.Ok } | ForEach-Object { $_.Driver })
if ($okDrivers.Count -eq 0) {
  throw '全部云存储节点均上传失败，已取消提交发版。'
}

# ==================== 4. 提交发版元数据 (commit-upload) ====================
$commitPayload = @{
  session_uid      = $sessionUid
  uploaded_drivers = $okDrivers
  changelog        = $Changelog
  min_os_version   = $MinOsVersion
  publish          = (-not [bool]$Draft)
} | ConvertTo-Json -Depth 4

$commitResp = Invoke-ControlJson -Method 'POST' `
  -Uri "$ServiceBaseUrl/api/v1/agent/apps/$AppKey/releases/commit-upload" `
  -Token $Token -JsonBody $commitPayload -ProxyUrl $detectedProxy -PhysicalIp $physIp

if (-not $commitResp.ok) {
  throw ("commit-upload 失败: " + ($commitResp | ConvertTo-Json -Depth 6 -Compress))
}

Write-Host ("commit-upload 完成: " + ($commitResp | ConvertTo-Json -Depth 6 -Compress)) -ForegroundColor Green

# ==================== 5. 线上更新检查与 CDN 分片抽验 ====================
if (-not $Draft) {
  try {
    $prevCode = [Math]::Max(1, $VersionCode - 1)
    $bootUrl = "$ServiceBaseUrl/api/v1/app/bootstrap?channel=$([Uri]::EscapeDataString($Channel))"
    $bootArgs = @('-4', '-sS', '--connect-timeout', '8', '--max-time', '15',
      '-H', "X-App-Package: $PackageName",
      '-H', "X-App-Version-Code: $prevCode",
      '-H', "X-App-Version-Name: 0.0.0",
      '-H', "X-App-Channel: $Channel"
    )
    if ($physIp) {
      $bootArgs += @('--interface', $physIp, '--noproxy', '*')
    } elseif (-not [string]::IsNullOrWhiteSpace($detectedProxy)) {
      $bootArgs += @('-x', $detectedProxy)
    }
    $bootArgs += $bootUrl
    $bootRes = Invoke-CurlProcess -Arguments $bootArgs -TimeoutMs 20000
    if ($bootRes.ExitCode -eq 0 -and -not [string]::IsNullOrWhiteSpace($bootRes.StdOut)) {
      $bj = $bootRes.StdOut | ConvertFrom-Json
      $upd = $bj.data.update
      Write-Host ("线上 bootstrap 校验: has_update={0}, version_name={1}, version_code={2}, sha_match={3}" -f `
        $upd.has_update, $upd.version_name, $upd.version_code, ($upd.sha256 -eq $fileSha))
      if ($upd.download_url) {
        $rngArgs = @('-4', '-sS', '-L', '-D', '-', '-o', 'NUL', '-H', 'Range: bytes=0-1023')
        if ($physIp) {
          $rngArgs += @('--interface', $physIp, '--noproxy', '*')
        } elseif (-not [string]::IsNullOrWhiteSpace($detectedProxy)) {
          $rngArgs += @('-x', $detectedProxy)
        }
        $rngArgs += [string]$upd.download_url
        $rngRes = Invoke-CurlProcess -Arguments $rngArgs -TimeoutMs 20000
        $rangeLine = ($rngRes.StdOut -split "`r?`n" | Where-Object { $_ -match '^(HTTP/|content-range:|server:)' }) -join ' | '
        Write-Host ("CDN 下载分片校验: $rangeLine")
      }
    } else {
      Write-Warning ("线上 bootstrap 校验未返回有效结果: exit=$($bootRes.ExitCode) $($bootRes.StdErr)")
    }
  } catch {
    Write-Warning ("线上发版后校验异常（不影响已完成发版）: " + $_.Exception.Message)
  }
}
