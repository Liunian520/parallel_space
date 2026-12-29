<#
.SYNOPSIS
  Alter Ego / 流年应用云控平台 (app.liunianai.cn) Agent Token 运维脚本（统计 / 公告 / 配置 / 诊断反馈 / Link 防护）。

.EXAMPLE
  .\scripts\app-ops.ps1 -Action status
  .\scripts\app-ops.ps1 -Action announcements
  .\scripts\app-ops.ps1 -Action set-announcement -Id "ae_v1356" -Title "版本公告" -Body "新增公告中心与隐私统计开关" -Placement dialog
  .\scripts\app-ops.ps1 -Action diagnostics -Limit 10
#>
[CmdletBinding()]
param(
  [ValidateSet(
    'status',
    'app-info',
    'update-app',
    'upload-icon',
    'announcements',
    'set-announcement',
    'clear-announcements',
    'config',
    'set-config',
    'diagnostics',
    'diagnostic-detail',
    'link-provision',
    'link-rotate-gate',
    'link-rotate-analytics'
  )]
  [string]$Action = 'status',
  [string]$AppKey = 'parallel-space',
  [string]$Token = '',
  [string]$ServiceBaseUrl = 'https://app.liunianai.cn',
  [string]$Proxy = '',
  [int]$Days = 7,
  [int]$Limit = 20,

  # app metadata params
  [string]$Name = '',
  [string]$Tagline = '',
  [string]$Description = '',
  [string]$IconUrl = '',
  [string]$FilenamePrefix = '',
  [string]$Visibility = '',
  [string]$ImagePath = '',
  [switch]$StrictLsky,

  # announcement params
  [string]$Id = '',
  [string]$Title = '',
  [string]$Body = '',
  [ValidateSet('capsule_top', 'dialog')]
  [string]$Placement = 'capsule_top',
  [int]$Priority = 10,
  [string]$Until = '',
  [string]$ActionUrl = '',
  [string]$Icon = '',
  [int]$AutoDismissMs = 0,
  [switch]$ShowProgress,
  [switch]$ReplaceAll,

  # config & diagnostics params
  [string]$PatchJson = '',
  [string]$ReportId = '',
  [switch]$RawJson
)

$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch {}

$ScriptDir = if ($PSScriptRoot) { $PSScriptRoot } else { Split-Path -Parent $MyInvocation.MyCommand.Path }
$resolvedToken = $Token
if ([string]::IsNullOrWhiteSpace($resolvedToken)) {
  $resolvedToken = [string]$env:LIUNIAN_AGENT_TOKEN
}
if ([string]::IsNullOrWhiteSpace($resolvedToken)) {
  $localCfg = Join-Path $ScriptDir 'agent.local.ps1'
  if (Test-Path $localCfg) {
    $cfg = . $localCfg
    if ($cfg -is [hashtable] -and $cfg.AgentToken) {
      $cand = [string]$cfg.AgentToken
      if (-not [string]::IsNullOrWhiteSpace($cand) -and $cand -notmatch 'YOUR_') {
        $resolvedToken = $cand.Trim()
      }
    }
  }
}
if ([string]::IsNullOrWhiteSpace($resolvedToken)) {
  throw '缺少 Agent 令牌：请传入 -Token、设置 $env:LIUNIAN_AGENT_TOKEN，或在 scripts/agent.local.ps1 中配置 AgentToken'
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

function Get-DetectedProxy {
  param([string]$ExplicitProxy)
  if (-not [string]::IsNullOrWhiteSpace($ExplicitProxy)) { return $ExplicitProxy.Trim() }
  foreach ($envName in @('HTTPS_PROXY', 'https_proxy', 'HTTP_PROXY', 'http_proxy', 'ALL_PROXY', 'all_proxy')) {
    $ev = [Environment]::GetEnvironmentVariable($envName)
    if (-not [string]::IsNullOrWhiteSpace($ev)) { return $ev.Trim() }
  }
  try {
    $reg = Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' -ErrorAction Stop
    if ($reg.ProxyEnable -eq 1 -and -not [string]::IsNullOrWhiteSpace($reg.ProxyServer)) {
      $raw = [string]$reg.ProxyServer
      if ($raw -match '=') {
        $parts = $raw -split ';'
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
        $raw = $picked
      }
      if ($raw -and ($raw -notmatch '^[a-zA-Z0-9+.-]+://')) { $raw = 'http://' + $raw }
      return $raw
    }
  } catch {}
  return ''
}

function Invoke-AgentApi {
  param(
    [string]$Method,
    [string]$Path,
    [object]$BodyObj = $null,
    [string]$RawJsonBody = '',
    [string[]]$FormFields = @()
  )
  $uri = ($ServiceBaseUrl.TrimEnd('/')) + $Path
  $tmpBody = $null
  $argsBase = New-Object System.Collections.Generic.List[string]
  $argsBase.Add('-4')
  $argsBase.Add('-sS')
  $argsBase.Add('--connect-timeout'); $argsBase.Add('10')
  $argsBase.Add('--max-time'); $argsBase.Add('30')
  $argsBase.Add('-X'); $argsBase.Add($Method)
  $argsBase.Add('-H'); $argsBase.Add("Authorization: Bearer $resolvedToken")
  $argsBase.Add('-H'); $argsBase.Add('Accept: application/json')

  if ($FormFields -and $FormFields.Count -gt 0) {
    foreach ($field in $FormFields) {
      if (-not [string]::IsNullOrWhiteSpace($field)) {
        $argsBase.Add('-F'); $argsBase.Add($field)
      }
    }
  } else {
    $jsonText = ''
    if (-not [string]::IsNullOrWhiteSpace($RawJsonBody)) {
      $jsonText = $RawJsonBody.Trim()
    } elseif ($null -ne $BodyObj) {
      $jsonText = ($BodyObj | ConvertTo-Json -Depth 12)
    }
    if (-not [string]::IsNullOrWhiteSpace($jsonText)) {
      $tmpBody = Join-Path ([System.IO.Path]::GetTempPath()) ("ae_ops_" + [Guid]::NewGuid().ToString('N').Substring(0, 8) + '.json')
      [System.IO.File]::WriteAllBytes($tmpBody, [System.Text.Encoding]::UTF8.GetBytes($jsonText))
      $argsBase.Add('-H'); $argsBase.Add('Content-Type: application/json; charset=utf-8')
      $argsBase.Add('--data-binary'); $argsBase.Add("@$tmpBody")
    }
  }

  $detectedProxy = Get-DetectedProxy -ExplicitProxy $Proxy
  $attempts = New-Object System.Collections.Generic.List[object]
  if (-not [string]::IsNullOrWhiteSpace($detectedProxy)) {
    $attempts.Add(@('-x', $detectedProxy))
  }
  $attempts.Add(@('--noproxy', '*'))
  $attempts.Add(@())

  try {
    $lastErr = ''
    foreach ($extra in $attempts) {
      $fullArgs = $argsBase.ToArray() + $extra + @($uri)
      $psi = New-Object System.Diagnostics.ProcessStartInfo
      $psi.FileName = 'curl.exe'
      $psi.Arguments = Format-ProcessArguments -ArgList $fullArgs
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
        if (-not $proc.WaitForExit(35000)) {
          try { $proc.Kill() } catch {}
          $lastErr = 'curl timeout'
          continue
        }
        [void]$proc.WaitForExit()
        $stdout = $outTask.GetAwaiter().GetResult()
        $stderr = $errTask.GetAwaiter().GetResult()
        if ($proc.ExitCode -eq 0 -and -not [string]::IsNullOrWhiteSpace($stdout)) {
          try {
            $parsed = $stdout | ConvertFrom-Json
            if ($parsed.PSObject.Properties.Name -contains 'ok' -and -not $parsed.ok) {
              throw ("API 返回失败 ($Method $Path): " + ($parsed | ConvertTo-Json -Depth 8 -Compress))
            }
            return $parsed
          } catch {
            $lastErr = "Invalid JSON: $stdout"
          }
        } else {
          $lastErr = "curl exit=$($proc.ExitCode) $($stderr.Trim())"
        }
      } finally {
        $proc.Dispose()
      }
    }
    throw "请求失败 ($Method $uri): $lastErr"
  } finally {
    if ($tmpBody) { Remove-Item -Force $tmpBody -ErrorAction SilentlyContinue }
  }
}

function Show-ResultJson {
  param([object]$Obj)
  $Obj | ConvertTo-Json -Depth 12
}

$basePath = "/api/v1/agent/apps/$AppKey"

switch ($Action) {
  'status' {
    $linkResp = Invoke-AgentApi -Method 'GET' -Path "$basePath/link?refresh=1&days=$Days"
    $telResp  = Invoke-AgentApi -Method 'GET' -Path "$basePath/telemetry/summary?days=$Days"
    if ($RawJson) {
      Show-ResultJson @{ link = $linkResp.data; telemetry = $telResp.data }
      break
    }
    $ld = $linkResp.data
    $lb = if ($ld -and $ld.link_binding) { $ld.link_binding } else { $ld }
    $td = $telResp.data
    Write-Host "=== 应用运维总览 [$AppKey] (近 ${Days} 天) ===" -ForegroundColor Cyan
    if ($lb) {
      Write-Host ("Link 绑定状态 : sync_status={0}, last_synced={1}" -f $lb.sync_status, $lb.last_synced_at)
      if ($lb.gate) {
        $m = $lb.gate.metrics
        Write-Host ("Link 盾防护   : enabled={0}, app_id={1}, mode={2}, sessions={3}, challenges={4}, pass={5}, fail={6}, passRate={7}" -f `
          $lb.gate.enabled, $lb.gate.app_id, $lb.gate.embed_mode, $m.sessions, $m.challenges, $m.verifyOk, $m.verifyFail, $m.passRate)
      }
      if ($lb.analytics) {
        $a = $lb.analytics
        $modeLabel = if ($a.client_direct -eq $true) { 'direct' } else { 'proxy' }
        Write-Host ("Link 统计     : enabled={0}, mode={1}, site_id={2}, today_dau={3}, today_events={4}, 7d_devices={5}, range_events={6}, last={7}" -f `
          $a.enabled, $modeLabel, $a.site_id, $a.today_dau, $a.today_events, $a.active_devices_7d, $a.range_events, $a.last_event_at)
      }
    }
    if ($td) {
      $seriesArr = if ($null -ne $td.series) { @($td.series | Where-Object { $null -ne $_ }) } else { @() }
      $todayCnt = if ($seriesArr.Count -gt 0) { $seriesArr[$seriesArr.Count - 1].devices } else { 0 }
      Write-Host ("Heartbeat 指标: today_dau={0}, total_device_days_{1}d={2}" -f $todayCnt, $Days, $td.total_device_days)
      if ($seriesArr.Count -gt 0) {
        Write-Host "近 ${Days} 日设备活跃趋势:" -ForegroundColor Gray
        $seriesArr | Format-Table -AutoSize | Out-String | Write-Host
      }
    }
  }

  'announcements' {
    $resp = Invoke-AgentApi -Method 'GET' -Path "$basePath/announcements"
    if ($RawJson) { Show-ResultJson $resp; break }
    $items = if ($null -ne $resp.data.announcements) { @($resp.data.announcements | Where-Object { $null -ne $_ }) } else { @() }
    Write-Host "=== [$AppKey] 当前公告数: $($items.Count) ===" -ForegroundColor Cyan
    if ($items.Count -eq 0) {
      Write-Host '（暂无公告）'
    } else {
      $items | Select-Object id, placement, priority, enabled, title, body, until, action_url | Format-Table -Wrap -AutoSize | Out-String | Write-Host
    }
  }

  'set-announcement' {
    if ([string]::IsNullOrWhiteSpace($Title) -and [string]::IsNullOrWhiteSpace($Body)) {
      throw '请至少传入 -Title 或 -Body'
    }
    if ([string]::IsNullOrWhiteSpace($Id)) {
      $Id = 'ann_' + (Get-Date -Format 'yyyyMMdd_HHmmss')
    }
    $newItem = [ordered]@{
      id        = $Id.Trim()
      title     = $Title.Trim()
      body      = $Body.Trim()
      enabled   = $true
      placement = $Placement
      priority  = $Priority
    }
    if (-not [string]::IsNullOrWhiteSpace($Until)) { $newItem.until = $Until.Trim() }
    if (-not [string]::IsNullOrWhiteSpace($ActionUrl)) { $newItem.action_url = $ActionUrl.Trim() }
    if (-not [string]::IsNullOrWhiteSpace($Icon)) { $newItem.icon = $Icon.Trim() }
    if ($AutoDismissMs -ge 2000 -and $AutoDismissMs -le 30000) { $newItem.auto_dismiss_ms = $AutoDismissMs }
    if ($ShowProgress) { $newItem.show_progress = $true }

    $merged = New-Object System.Collections.Generic.List[object]
    if (-not $ReplaceAll) {
      $existingResp = Invoke-AgentApi -Method 'GET' -Path "$basePath/announcements"
      $oldList = if ($null -ne $existingResp.data.announcements) { @($existingResp.data.announcements | Where-Object { $null -ne $_ }) } else { @() }
      foreach ($old in $oldList) {
        if ([string]$old.id -ne $newItem.id) {
          $merged.Add($old)
        }
      }
    }
    $merged.Add([PSCustomObject]$newItem)
    $putResp = Invoke-AgentApi -Method 'PUT' -Path "$basePath/announcements" -BodyObj @{ announcements = $merged.ToArray() }
    if ($RawJson) { Show-ResultJson $putResp; break }
    Write-Host ("公告已更新: id={0}, placement={1}, 总数={2}" -f $newItem.id, $newItem.placement, $merged.Count) -ForegroundColor Green
  }

  'clear-announcements' {
    $putResp = Invoke-AgentApi -Method 'PUT' -Path "$basePath/announcements" -BodyObj @{ announcements = @() }
    if ($RawJson) { Show-ResultJson $putResp; break }
    Write-Host "已清空 [$AppKey] 全部公告。" -ForegroundColor Green
  }

  'config' {
    $resp = Invoke-AgentApi -Method 'GET' -Path "$basePath/config"
    Show-ResultJson $resp.data
  }

  'set-config' {
    if ([string]::IsNullOrWhiteSpace($PatchJson)) {
      throw '请传入 -PatchJson（例如 ''{"custom":{"feedback_label":"加入交流群"}}''）'
    }
    $null = $PatchJson | ConvertFrom-Json
    $resp = Invoke-AgentApi -Method 'PATCH' -Path "$basePath/config" -RawJsonBody $PatchJson
    Show-ResultJson $resp.data
  }

  'diagnostics' {
    $resp = Invoke-AgentApi -Method 'GET' -Path "$basePath/diagnostics?limit=$Limit"
    if ($RawJson) { Show-ResultJson $resp; break }
    $items = if ($null -ne $resp.data.reports) { @($resp.data.reports | Where-Object { $null -ne $_ }) } else { @() }
    if ($items.Count -eq 0 -and $null -ne $resp.data.items) { $items = @($resp.data.items | Where-Object { $null -ne $_ }) }
    $total = $resp.data.total
    Write-Host "=== [$AppKey] 最近诊断与反馈 (显示 $($items.Count) 条 / 累计 $total 条) ===" -ForegroundColor Cyan
    if ($items.Count -eq 0) {
      Write-Host '（暂无上报记录）'
    } else {
      $items | Select-Object report_id, received_at, version_name, trigger, has_crash, user_note | Format-Table -Wrap -AutoSize | Out-String | Write-Host
    }
  }

  'diagnostic-detail' {
    if ([string]::IsNullOrWhiteSpace($ReportId)) {
      throw '请传入 -ReportId（UUID 诊断编号）'
    }
    $resp = Invoke-AgentApi -Method 'GET' -Path "$basePath/diagnostics/$($ReportId.Trim())"
    Show-ResultJson $resp.data
  }

  'link-provision' {
    $resp = Invoke-AgentApi -Method 'POST' -Path "$basePath/link/provision" -BodyObj @{}
    Show-ResultJson $resp
  }

  'link-rotate-gate' {
    $resp = Invoke-AgentApi -Method 'POST' -Path "$basePath/link/rotate-gate-secret" -BodyObj @{}
    Show-ResultJson $resp
  }

  'link-rotate-analytics' {
    $resp = Invoke-AgentApi -Method 'POST' -Path "$basePath/link/rotate-analytics-key" -BodyObj @{}
    Show-ResultJson $resp
  }

  'app-info' {
    $resp = Invoke-AgentApi -Method 'GET' -Path $basePath
    if ($RawJson) { Show-ResultJson $resp; break }
    $app = $resp.data.app
    Write-Host "=== 应用信息 [$($app.slug)] ===" -ForegroundColor Cyan
    [PSCustomObject]@{
      id              = $app.id
      slug            = $app.slug
      name            = $app.name
      tagline         = $app.tagline
      description     = $app.description
      icon_url        = $app.icon_url
      filename_prefix = $app.filename_prefix
      visibility      = $app.visibility
      primary_package = $app.primary_package
      download_page   = $app.download_page_url
    } | Format-List | Out-String | Write-Host
  }

  'update-app' {
    $payload = [ordered]@{}
    if (-not [string]::IsNullOrWhiteSpace($Name)) { $payload.name = $Name.Trim() }
    if (-not [string]::IsNullOrWhiteSpace($Tagline)) { $payload.tagline = $Tagline.Trim() }
    if (-not [string]::IsNullOrWhiteSpace($Description)) { $payload.description = $Description.Trim() }
    if (-not [string]::IsNullOrWhiteSpace($IconUrl)) { $payload.icon_url = $IconUrl.Trim() }
    if (-not [string]::IsNullOrWhiteSpace($FilenamePrefix)) { $payload.filename_prefix = $FilenamePrefix.Trim() }
    if (-not [string]::IsNullOrWhiteSpace($Visibility)) { $payload.visibility = $Visibility.Trim() }
    if ($payload.Count -eq 0) {
      throw '请至少传入一个要更新的字段：-Name / -Tagline / -Description / -IconUrl / -FilenamePrefix / -Visibility'
    }
    $resp = Invoke-AgentApi -Method 'PATCH' -Path $basePath -BodyObj $payload
    if ($RawJson) { Show-ResultJson $resp; break }
    $app = $resp.data.app
    Write-Host "=== 已更新应用信息 [$($app.slug)] ===" -ForegroundColor Green
    [PSCustomObject]@{
      slug            = $app.slug
      name            = $app.name
      tagline         = $app.tagline
      description     = $app.description
      icon_url        = $app.icon_url
      filename_prefix = $app.filename_prefix
      visibility      = $app.visibility
      download_page   = $app.download_page_url
    } | Format-List | Out-String | Write-Host
  }

  'upload-icon' {
    if ([string]::IsNullOrWhiteSpace($ImagePath)) {
      throw '请传入 -ImagePath（本地图标文件路径，如 assets\brand\alter_ego_icon_256.webp）'
    }
    if (-not (Test-Path -LiteralPath $ImagePath)) {
      throw "图标文件不存在: $ImagePath"
    }
    $resolvedImage = (Resolve-Path -LiteralPath $ImagePath).Path
    $fields = New-Object System.Collections.Generic.List[string]
    $fields.Add("image=@$resolvedImage")
    if ($StrictLsky) {
      $fields.Add('strict_lsky=true')
    }
    $resp = Invoke-AgentApi -Method 'POST' -Path "$basePath/icon" -FormFields ($fields.ToArray())
    if ($RawJson) { Show-ResultJson $resp; break }
    $d = $resp.data
    $img = if ($d.image) { $d.image } else { $d }
    Write-Host "=== 已上传并绑定应用图标 [$AppKey] ===" -ForegroundColor Green
    [PSCustomObject]@{
      icon_url = if ($d.icon_url) { $d.icon_url } else { $img.url }
      storage  = $img.storage
      size     = $img.size
      width    = $img.width
      height   = $img.height
      mimetype = $img.mimetype
      sha256   = $img.sha256
    } | Format-List | Out-String | Write-Host
  }
}
