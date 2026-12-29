# BSLab Muscle Link (v2.6.2) Windows 一键安装脚本
# 支持两种模式：
#   1) 零云端纯局域网模式（默认留空中转地址，无需任何服务器）
#   2) 自建中转模式（填入自建 mlnk-v1 中转地址，支持公网远程与按需 QUIC 穿墙）
$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$DefaultRelay = if ($env:MLNK_DEFAULT_RELAY) { $env:MLNK_DEFAULT_RELAY.Trim() } else { "" }
$InstallDir = Join-Path $env:LOCALAPPDATA "BSLab\muscle-link"
$DataDir = Join-Path $env:USERPROFILE ".dsh\muscle-link"
$EndpointPath = Join-Path $DataDir "ipc-endpoint.json"
$ProfileDir = Join-Path $env:USERPROFILE ".dsh\profiles\desktop"
$BinSrc = Join-Path $ScriptDir "dsh-hostd.exe"
$BridgeSrc = Join-Path $ScriptDir "host-bridge"
$PluginPkg = "dsh-muscle-link-bslab"

Write-Host "=== BSLab Muscle Link (Windows v2.6.2) 安装向导 ==="

if (-not (Test-Path $BinSrc)) {
    throw "未找到 $BinSrc，请确认安装包包含 Windows 版 dsh-hostd.exe。"
}
if (-not (Test-Path $BridgeSrc)) {
    throw "未找到 $BridgeSrc。"
}

if (-not [string]::IsNullOrWhiteSpace($DefaultRelay)) {
    $InputRelay = Read-Host "请输入中转服务地址 [默认: $DefaultRelay，输入 lan 使用纯局域网模式]"
    if ($InputRelay.Trim() -eq "lan") {
        $RelayUrl = ""
    } elseif ([string]::IsNullOrWhiteSpace($InputRelay)) {
        $RelayUrl = $DefaultRelay.TrimEnd('/')
    } else {
        $RelayUrl = $InputRelay.Trim().TrimEnd('/')
    }
} else {
    Write-Host "提示：直接回车将启用「零云端纯局域网模式」（无需任何云服务器）；"
    Write-Host "      如需外网远程连接，请输入自建中转地址（例如 https://relay.example.com/mlnk）。"
    $InputRelay = Read-Host "请输入中转服务地址 [留空=纯局域网模式]"
    $RelayUrl = if ([string]::IsNullOrWhiteSpace($InputRelay)) { "" } else { $InputRelay.Trim().TrimEnd('/') }
}

$DefaultName = $env:COMPUTERNAME
$InputName = Read-Host "请输入此电脑显示名称 [默认: $DefaultName]"
$DeviceName = if ([string]::IsNullOrWhiteSpace($InputName)) { $DefaultName } else { $InputName.Trim() }

# 1. 安装二进制与桌面插件
New-Item -ItemType Directory -Force -Path $InstallDir, $DataDir | Out-Null
$BinDest = Join-Path $InstallDir "dsh-hostd.exe"
Copy-Item -Path $BinSrc -Destination $BinDest -Force

$BridgeDest = Join-Path $InstallDir "host-bridge"
if (Test-Path $BridgeDest) { Remove-Item -Recurse -Force $BridgeDest }
Copy-Item -Path $BridgeSrc -Destination $BridgeDest -Recurse -Force
Write-Host "[1/4] 已安装程序至 $InstallDir"

# 2. 若填写了中转地址，则注册主机身份（通过标准输入传入密码）
if (-not [string]::IsNullOrWhiteSpace($RelayUrl)) {
    $AccountEmail = Read-Host "请输入你的中转账号邮箱"
    if ([string]::IsNullOrWhiteSpace($AccountEmail)) {
        throw "账号邮箱不能为空。"
    }

    $SecurePwd = Read-Host "请输入账号密码（输入时不显示）" -AsSecureString
    $Bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($SecurePwd)
    try {
        $PlainPwd = [System.Runtime.InteropServices.Marshal]::PtrToStringAuto($Bstr)
    } finally {
        [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($Bstr)
    }
    if ([string]::IsNullOrEmpty($PlainPwd)) {
        throw "账号密码不能为空。"
    }

    $PlainPwd | & $BinDest enroll `
        --data-dir $DataDir `
        --relay-url $RelayUrl `
        --email $AccountEmail `
        --device-name $DeviceName `
        --password-stdin
    if ($LASTEXITCODE -ne 0) {
        $PlainPwd = $null
        throw "主机身份注册失败，请检查账号密码与网络。"
    }
    $PlainPwd = $null
    Write-Host "[2/4] 主机身份已注册到中转服务（$RelayUrl）"
} else {
    Write-Host "[2/4] 已选择零云端纯局域网模式，跳过中转注册"
}

# 3. 注册登录自启计划任务（默认零公网监听端口，按需 QUIC 双向穿墙）
$TaskName = "BSLab-DSH-Hostd"
$RelayArg = if (-not [string]::IsNullOrWhiteSpace($RelayUrl)) { "--relay-url `"$RelayUrl`" " } else { "" }
$HostdArgs = "--data-dir `"$DataDir`" $RelayArg--direct-scope lan-only --allow-root `"$env:USERPROFILE`" --device-name `"$DeviceName`" --rescue-terminal-enabled"
$Action = New-ScheduledTaskAction -Execute $BinDest -Argument $HostdArgs
$Trigger = New-ScheduledTaskTrigger -AtLogOn
$Settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName $TaskName -Action $Action -Trigger $Trigger -Settings $Settings -Force | Out-Null
Start-ScheduledTask -TaskName $TaskName

$Ready = $false
for ($i = 0; $i -lt 20; $i++) {
    if (Test-Path $EndpointPath) {
        $Ready = $true
        break
    }
    Start-Sleep -Milliseconds 400
}
if ($Ready) {
    Write-Host "[3/4] 已注册并启动计划任务 ($TaskName)，守护进程已在线 ($EndpointPath)"
} else {
    Write-Host "[3/4] 已注册并启动计划任务 ($TaskName)，暂未检测到 $EndpointPath，可在任务计划程序中查看状态。"
}

# 4. 备份并挂载 DSH 桌面端插件
$DisableInput = Read-Host "如仍需电脑连电脑请选 N（新旧并存）；仅手机连电脑可选 Y 停用旧插件 [y/N]"
$DisableOld = ($DisableInput -match '^[Yy]$')

$Utf8NoBom = [System.Text.UTF8Encoding]::new($false)

if (Test-Path $ProfileDir) {
    $Ts = Get-Date -Format "yyyyMMddHHmmss"
    $PkgPath = Join-Path $ProfileDir "package.json"
    $YmlPath = Join-Path $ProfileDir "cordis.patch.yml"
    if (Test-Path $PkgPath) { Copy-Item $PkgPath "$PkgPath.bak.$Ts" -Force }
    if (Test-Path $YmlPath) { Copy-Item $YmlPath "$YmlPath.bak.$Ts" -Force }

    $NmDir = Join-Path $ProfileDir "node_modules"
    New-Item -ItemType Directory -Force -Path $NmDir | Out-Null
    $OldLinkPath = Join-Path $NmDir "dsh-muscle-link"
    if (Test-Path $OldLinkPath) { Remove-Item -Recurse -Force $OldLinkPath }
    $LinkPath = Join-Path $NmDir $PluginPkg
    if (Test-Path $LinkPath) { Remove-Item -Recurse -Force $LinkPath }
    New-Item -ItemType Junction -Path $LinkPath -Target $BridgeDest | Out-Null

    if (Test-Path $PkgPath) {
        $Pkg = Get-Content $PkgPath -Raw -Encoding UTF8 | ConvertFrom-Json
    } else {
        $Pkg = [pscustomobject]@{ name = "dsh-profile-desktop"; private = $true; dependencies = [pscustomobject]@{}; dsh = [pscustomobject]@{ profile = [pscustomobject]@{ bundles = @() } } }
    }
    if (-not $Pkg.dependencies) { $Pkg | Add-Member -NotePropertyName dependencies -NotePropertyValue ([pscustomobject]@{}) }
    if ($Pkg.dependencies.PSObject.Properties.Name -contains "dsh-muscle-link") {
        $Pkg.dependencies.PSObject.Properties.Remove("dsh-muscle-link")
    }
    $LinkSpec = "link:$($BridgeDest -replace '\\','/')"
    if ($Pkg.dependencies.PSObject.Properties.Name -contains $PluginPkg) {
        $Pkg.dependencies.$PluginPkg = $LinkSpec
    } else {
        $Pkg.dependencies | Add-Member -NotePropertyName $PluginPkg -NotePropertyValue $LinkSpec
    }
    if (-not $Pkg.dsh) { $Pkg | Add-Member -NotePropertyName dsh -NotePropertyValue ([pscustomobject]@{}) }
    if (-not $Pkg.dsh.profile) { $Pkg.dsh | Add-Member -NotePropertyName profile -NotePropertyValue ([pscustomobject]@{}) }
    $Bundles = @()
    if ($Pkg.dsh.profile.bundles) { $Bundles = @($Pkg.dsh.profile.bundles | Where-Object { $_ -ne "dsh-muscle-link" }) }
    if ($DisableOld) { $Bundles = @($Bundles | Where-Object { $_ -ne "ds-harness-remote" }) }
    if ($Bundles -notcontains $PluginPkg) { $Bundles += $PluginPkg }
    $Pkg.dsh.profile.bundles = $Bundles
    $PkgJson = ($Pkg | ConvertTo-Json -Depth 10) + "`n"
    [System.IO.File]::WriteAllText($PkgPath, $PkgJson, $Utf8NoBom)

    $Lines = if (Test-Path $YmlPath) { Get-Content $YmlPath -Encoding UTF8 } else { @() }
    if ($DisableOld) {
        $OutLines = New-Object System.Collections.Generic.List[string]
        $InDhr = $false
        $AddedDisabled = $false
        foreach ($Line in $Lines) {
            if ($Line.StartsWith("- id: ds-harness-remote")) {
                $InDhr = $true
                $AddedDisabled = $false
                $OutLines.Add($Line)
                continue
            }
            if ($InDhr -and ($Line -match '^- ' -or $Line.StartsWith("#"))) {
                if (-not $AddedDisabled) { $OutLines.Add("  disabled: true"); $AddedDisabled = $true }
                $InDhr = $false
            }
            if ($InDhr) {
                if ($Line -match '^  disabled:') { $OutLines.Add("  disabled: true"); $AddedDisabled = $true; continue }
                if ($Line -match '^    enabled:\s*true\s*$') { $OutLines.Add("    enabled: false"); continue }
                if ($Line -match '^  config:' -and -not $AddedDisabled) { $OutLines.Add("  disabled: true"); $AddedDisabled = $true }
            }
            $OutLines.Add($Line)
        }
        if ($InDhr -and -not $AddedDisabled) { $OutLines.Add("  disabled: true") }
        $Lines = $OutLines.ToArray()
    }
    $Yml = ($Lines -join "`n")
    $Yml = [regex]::Replace($Yml, "(?s)\n?# >>> dsh-muscle-link(?:-bslab)? begin >>>.*?# <<< dsh-muscle-link(?:-bslab)? end <<<\n?", "`n")
    $EndpointJson = $EndpointPath | ConvertTo-Json -Compress
    $Block = @"
# >>> dsh-muscle-link-bslab begin >>>
- id: muscle-link
  name: "$PluginPkg"
  config:
    enabled: true
    hostdSocketPath: $EndpointJson
# <<< dsh-muscle-link-bslab end <<<
"@
    $Yml = (($Yml.TrimEnd() + "`n`n" + $Block).TrimStart() + "`n")
    [System.IO.File]::WriteAllText($YmlPath, $Yml, $Utf8NoBom)
    Write-Host "[4/4] 已挂载 DSH 桌面端插件 $PluginPkg（原配置已自动备份）"
} else {
    Write-Host "提示：未找到 $ProfileDir，请先启动一次 DSH 桌面端后重试，或参考《使用指南.md》手动挂载。"
}

Write-Host ""
Write-Host "安装完成！接下来只需 2 步："
Write-Host "  1. 完全退出并重新打开 DSH 桌面端。"
Write-Host "  2. 点击左下角「Muscle Link」状态按钮 ->「生成配对码」，用安卓端（v2.6.2）扫码即可连接。"
