/*
 * PrimeBackup Porting - Generates cross-platform control-center launchers with automatic agent upgrades.
 * Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
 * SPDX-License-Identifier: LGPL-3.0-only
 */

package dev.primebackup.porting;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

final class ControlScriptGenerator {
	private ControlScriptGenerator() {
	}

	static void write(Path gameDirectory, Path controlRoot) throws IOException {
		Files.createDirectories(controlRoot.resolve("logs"));
		String ps = """
				$ErrorActionPreference = 'Stop'
				$controlHome = Split-Path -Parent $MyInvocation.MyCommand.Path
				$root = Split-Path -Parent $controlHome
				$agent = Join-Path $controlHome 'primebackup-agent.jar'
				$config = Join-Path $root 'config\\primebackup\\manager.properties'
				$logs = Join-Path $controlHome 'logs'
				New-Item -ItemType Directory -Force -Path $logs | Out-Null
				$managerPort = 25580
				$token = ''
				if (Test-Path -LiteralPath $config) {
				    $portLine = Select-String -LiteralPath $config -Pattern '^port=(\\d+)$' | Select-Object -First 1
				    if ($portLine) { $managerPort = [int]$portLine.Matches[0].Groups[1].Value }
				    $tokenLine = Select-String -LiteralPath $config -Pattern '^token=(.+)$' | Select-Object -First 1
				    if ($tokenLine) { $token = $tokenLine.Matches[0].Groups[1].Value }
				}
				function Get-ControlHealth {
				    try { return Invoke-RestMethod -Uri "http://127.0.0.1:$managerPort/health" -TimeoutSec 2 } catch { return $null }
				}
				function Test-ControlHealth {
				    return $null -ne (Get-ControlHealth)
				}
				function Test-ControlCenter {
				    $health = Get-ControlHealth
				    return ($null -ne $health) -and [bool]$health.controlCenter
				}
				function Open-ControlHome {
				    if ($env:PRIMEBACKUP_NO_BROWSER -eq '1') { return }
				    try { Start-Process "http://127.0.0.1:$managerPort/#instances" | Out-Null } catch { }
				}
				$javaConsole = $null
				$javaWindow = $null
				if ($env:JAVA_HOME) {
				    $candidate = Join-Path $env:JAVA_HOME 'bin\\java.exe'
				    if (Test-Path -LiteralPath $candidate) { $javaConsole = $candidate }
				    $windowCandidate = Join-Path $env:JAVA_HOME 'bin\\javaw.exe'
				    if (Test-Path -LiteralPath $windowCandidate) { $javaWindow = $windowCandidate }
				}
				if (-not $javaConsole) {
				    $command = Get-Command java.exe -ErrorAction SilentlyContinue
				    if ($command) { $javaConsole = $command.Source }
				}
				if (-not $javaWindow) { $javaWindow = $javaConsole }
				if (-not $javaConsole) { throw 'Java 25 or newer was not found. Set JAVA_HOME or add java.exe to PATH.' }
				$mutexFactory = [Security.Cryptography.SHA256]::Create()
				$mutexHash = [BitConverter]::ToString($mutexFactory.ComputeHash([Text.Encoding]::UTF8.GetBytes($root.ToLowerInvariant()))).Replace('-', '').Substring(0, 24)
				$mutexFactory.Dispose()
				$launchMutex = New-Object -TypeName System.Threading.Mutex -ArgumentList $false, ("Local\\PrimeBackupControl-$mutexHash")
				$ownsLaunchMutex = $false
				try { $ownsLaunchMutex = $launchMutex.WaitOne(0, $false) } catch [System.Threading.AbandonedMutexException] { $ownsLaunchMutex = $true }
				if (-not $ownsLaunchMutex) {
				    for ($wait = 0; $wait -lt 240; $wait++) {
				        if (Test-ControlCenter) { break }
				        Start-Sleep -Milliseconds 500
				    }
				    if (Test-ControlCenter) { Open-ControlHome }
				    $launchMutex.Dispose()
				    exit 0
				}
				try {
				    $bootstrapClass = 'dev.primebackup.porting.ControlBootstrap'
				    $modClasspath = Join-Path $root 'mods\\*'
				    $stageExit = 2
				    $legacyBootstrapFallback = $false
				    if (Test-Path -LiteralPath (Join-Path $root 'mods')) {
				        & $javaConsole -cp $modClasspath $bootstrapClass stage $root $controlHome
				        $stageExit = $LASTEXITCODE
				    }
				    if ($stageExit -eq 1 -and (Test-Path -LiteralPath $agent)) {
				        $legacyBootstrapFallback = $true
				        $stageExit = 0
				    }
				    if ($stageExit -ne 0 -and $stageExit -ne 10 -and $stageExit -ne 2) {
				        throw "读取模组内嵌管理服务失败（退出码 $stageExit）。"
				    }
				    if ($stageExit -eq 2 -and -not (Test-Path -LiteralPath $agent)) {
				        throw '未在 mods 目录找到 PrimeBackup Porting 模组内嵌的管理服务，且本地没有可用的 primebackup-agent.jar。'
				    }
				    $targetVersion = ''
				    $versionFile = Join-Path $controlHome 'primebackup-agent.mod-version.txt'
				    if (-not $legacyBootstrapFallback -and (Test-Path -LiteralPath $versionFile)) {
				        $targetVersion = (Get-Content -LiteralPath $versionFile -Raw -ErrorAction SilentlyContinue).Trim()
				    }
				    $health = Get-ControlHealth
				    $running = $null -ne $health
				    $runningIsControl = $running -and [bool]$health.controlCenter
				    $runningVersion = if ($running) { [string]$health.version } else { '' }
				    $assetUpdate = $stageExit -eq 10
				    $versionUpdate = $targetVersion -and $runningVersion -and ($targetVersion -ne $runningVersion)
				    if ($runningIsControl -and -not $assetUpdate -and -not $versionUpdate) {
				        Open-ControlHome
				        exit 0
				    }
				    if ($running) {
				        if (-not $token) {
				            throw "检测到 PrimeBackup 服务占用端口 $managerPort，但配置缺少令牌。请先在旧后台关闭管理服务。"
				        }
				        if ($assetUpdate -or $versionUpdate) {
				            Write-Host "检测到模组内嵌管理服务版本更新，正在安全重启控制中心..."
				        }
				        try {
				            Invoke-RestMethod -Method Post -Uri "http://127.0.0.1:$managerPort/api/v1/manager/shutdown" `
				                -Headers @{ 'X-PrimeBackup-Token' = $token; 'Content-Type' = 'application/json' } `
				                -Body '{"confirm":"shutdown"}' -TimeoutSec 10 | Out-Null
				        } catch { }
				        $oldStopped = $false
				        for ($wait = 0; $wait -lt 240; $wait++) {
				            if (-not (Test-ControlHealth)) { $oldStopped = $true; break }
				            Start-Sleep -Milliseconds 500
				        }
				        if (-not $oldStopped) {
				            throw "PrimeBackup 管理器仍占用端口 $managerPort。请先完成停服并关闭旧管理服务，再重新运行本脚本。"
				        }
				    }
				    if ($assetUpdate) {
				        & $javaConsole -cp $modClasspath $bootstrapClass apply $root $controlHome
				        if ($LASTEXITCODE -ne 0) { throw '应用内嵌管理服务更新失败。' }
				    } elseif ($versionUpdate) {
				        & $javaConsole -cp $modClasspath $bootstrapClass install-launchers $root $controlHome
				        if ($LASTEXITCODE -ne 0) { throw '刷新 PrimeBackup 启动脚本失败。' }
				    }
				    $process = Start-Process -FilePath $javaWindow -ArgumentList @(
				        '-Xms64M', '-Xmx384M', '-jar', $agent, '--control', $config
				    ) -WorkingDirectory $root -WindowStyle Hidden -PassThru `
				        -RedirectStandardOutput (Join-Path $logs 'control.out.log') `
				        -RedirectStandardError (Join-Path $logs 'control.err.log')
				    Set-Content -LiteralPath (Join-Path $controlHome 'control.pid') -Value $process.Id -Encoding ascii
				    for ($i = 0; $i -lt 240; $i++) {
				        if (Test-ControlCenter) {
				            Open-ControlHome
				            exit 0
				        }
				        if ($process.HasExited) { break }
				        Start-Sleep -Milliseconds 500
				    }
				    $detail = Get-Content -LiteralPath (Join-Path $logs 'control.err.log') -Tail 60 -ErrorAction SilentlyContinue
				    throw "PrimeBackup control center did not become ready.`n$($detail -join "`n")"
				} finally {
				    try { $launchMutex.ReleaseMutex() } catch { }
				    $launchMutex.Dispose()
				}
				""";
		Files.writeString(controlRoot.resolve("Start-PrimeBackup.ps1"), ps, StandardCharsets.UTF_8);
		String bat = "@echo off\r\n"
				+ "powershell.exe -NoProfile -ExecutionPolicy Bypass -File \"%~dp0Start-PrimeBackup.ps1\"\r\n";
		Files.writeString(controlRoot.resolve("Start-PrimeBackup.bat"), bat, StandardCharsets.UTF_8);
		String sh = """
				#!/usr/bin/env sh
				set -eu
				home=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
				root=$(dirname -- "$home")
				agent="$home/primebackup-agent.jar"
				config="$root/config/primebackup/manager.properties"
				mkdir -p "$home/logs"
				port=25580
				token=''
				if [ -f "$config" ]; then
				    value=$(sed -n 's/^port=\\([0-9][0-9]*\\)$/\\1/p' "$config" | head -n 1)
				    if [ -n "$value" ]; then port="$value"; fi
				    token=$(sed -n 's/^token=//p' "$config" | head -n 1)
				fi
				fetch_health() {
				    if command -v curl >/dev/null 2>&1; then curl -fsS "http://127.0.0.1:$port/health" 2>/dev/null; return $?; fi
				    if command -v wget >/dev/null 2>&1; then wget -q -O - "http://127.0.0.1:$port/health" 2>/dev/null; return $?; fi
				    return 1
				}
				healthy() {
				    fetch_health >/dev/null 2>&1
				}
				is_control_center() {
				    fetch_health 2>/dev/null | grep -q '"controlCenter":true'
				}
				open_control_center() {
				    if [ "${PRIMEBACKUP_NO_BROWSER:-0}" = "1" ]; then return 0; fi
				    url="http://127.0.0.1:$port/#instances"
				    if command -v xdg-open >/dev/null 2>&1; then xdg-open "$url" >/dev/null 2>&1 || true
				    elif command -v open >/dev/null 2>&1; then open "$url" >/dev/null 2>&1 || true; fi
				}
				java_path=$(command -v java || true)
				if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then java_path="$JAVA_HOME/bin/java"; fi
				if [ -z "$java_path" ]; then echo 'Java 25 or newer was not found.' >&2; exit 1; fi
				lock_dir="$home/.launch.lock"
				if ! mkdir "$lock_dir" 2>/dev/null; then
				    i=1
				    while [ "$i" -le 240 ]; do
				        if is_control_center; then break; fi
				        sleep 0.5
				        i=$((i + 1))
				    done
				    if is_control_center; then open_control_center; fi
				    exit 0
				fi
				trap 'rmdir "$lock_dir" 2>/dev/null || true' EXIT HUP INT TERM
				bootstrap_class='dev.primebackup.porting.ControlBootstrap'
				mod_classpath="$root/mods/*"
				stage_status=0
				stage_output=''
				legacy_bootstrap_fallback=false
				if [ -d "$root/mods" ]; then
				    stage_output=$("$java_path" -cp "$mod_classpath" "$bootstrap_class" stage "$root" "$home" 2>&1) || stage_status=$?
				fi
				if [ "$stage_status" -eq 1 ] && [ -f "$agent" ]; then
				    legacy_bootstrap_fallback=true
				    stage_status=0
				fi
				if [ "$stage_status" -ne 0 ] && [ "$stage_status" -ne 10 ] && [ "$stage_status" -ne 2 ]; then
				    printf '%s\\n' "$stage_output" >&2
				    exit 1
				fi
				if [ "$stage_status" -eq 2 ] && [ ! -f "$agent" ]; then
				    printf '%s\\n' "$stage_output" >&2
				    echo '未在 mods 目录找到 PrimeBackup Porting 模组内嵌的管理服务，且本地没有可用的 primebackup-agent.jar。' >&2
				    exit 1
				fi
				asset_update=false
				if [ "$stage_status" -eq 10 ]; then asset_update=true; fi
				target_version=''
				if [ "$legacy_bootstrap_fallback" = false ] && [ -f "$home/primebackup-agent.mod-version.txt" ]; then
				    target_version=$(tr -d '\\r\\n' < "$home/primebackup-agent.mod-version.txt")
				fi
				health_json=''
				if health_json=$(fetch_health); then :; fi
				running=false
				running_is_control=false
				running_version=''
				if [ -n "$health_json" ]; then
				    running=true
				    case "$health_json" in *'"controlCenter":true'*) running_is_control=true ;; esac
				    running_version=$(printf '%s' "$health_json" | sed -n 's/.*"version":"\\([^"]*\\)".*/\\1/p')
				fi
				version_update=false
				if [ -n "$target_version" ] && [ -n "$running_version" ] && [ "$target_version" != "$running_version" ]; then
				    version_update=true
				fi
				if [ "$running_is_control" = true ] && [ "$asset_update" = false ] && [ "$version_update" = false ]; then
				    open_control_center
				    exit 0
				fi
				if [ "$running" = true ]; then
				    if [ -z "$token" ]; then echo "检测到 PrimeBackup 服务占用端口 $port，但配置缺少令牌。请先在旧后台关闭管理服务。" >&2; exit 1; fi
				    if [ "$asset_update" = true ] || [ "$version_update" = true ]; then
				        echo "检测到模组内嵌管理服务版本更新，正在安全重启控制中心..."
				    fi
				    if command -v curl >/dev/null 2>&1; then
				        curl -fsS -X POST -H "X-PrimeBackup-Token: $token" -H 'Content-Type: application/json' -d '{"confirm":"shutdown"}' "http://127.0.0.1:$port/api/v1/manager/shutdown" >/dev/null 2>&1 || true
				    elif command -v wget >/dev/null 2>&1; then
				        wget -q -O /dev/null --header="X-PrimeBackup-Token: $token" --header='Content-Type: application/json' --post-data='{"confirm":"shutdown"}' "http://127.0.0.1:$port/api/v1/manager/shutdown" || true
				    fi
				    old_stopped=false
				    i=1
				    while [ "$i" -le 240 ]; do
				        if ! healthy; then old_stopped=true; break; fi
				        sleep 0.5
				        i=$((i + 1))
				    done
				    if [ "$old_stopped" != true ]; then
				        echo "PrimeBackup 管理器仍占用端口 $port。请先关闭旧管理服务后重试。" >&2
				        exit 1
				    fi
				fi
				if [ "$asset_update" = true ]; then
				    if ! "$java_path" -cp "$mod_classpath" "$bootstrap_class" apply "$root" "$home"; then
				        echo '应用内嵌管理服务更新失败。' >&2
				        exit 1
				    fi
				elif [ "$version_update" = true ]; then
				    if ! "$java_path" -cp "$mod_classpath" "$bootstrap_class" install-launchers "$root" "$home"; then
				        echo '刷新 PrimeBackup 启动脚本失败。' >&2
				        exit 1
				    fi
				fi
				(cd "$root" && nohup "$java_path" -Xms64M -Xmx384M -jar "$agent" --control "$config" >>"$home/logs/control.out.log" 2>>"$home/logs/control.err.log" & echo $! >"$home/control.pid")
				i=1
				while [ "$i" -le 240 ]; do
				    if is_control_center; then break; fi
				    sleep 0.5
				    i=$((i + 1))
				done
				if ! is_control_center; then echo 'PrimeBackup control center did not become ready.' >&2; exit 1; fi
				open_control_center
				""";
		Path shell = controlRoot.resolve("start-primebackup.sh");
		Files.writeString(shell, sh, StandardCharsets.UTF_8);
		try {
			shell.toFile().setExecutable(true);
		} catch (Exception ignored) {
		}
		String rootBat = "@echo off\r\n"
				+ "call \"%~dp0PrimeBackupControl\\Start-PrimeBackup.bat\"\r\n";
		Files.writeString(gameDirectory.resolve("Start-PrimeBackup.bat"), rootBat, StandardCharsets.UTF_8);
		Files.writeString(gameDirectory.resolve("启动PrimeBackup.bat"), rootBat, StandardCharsets.UTF_8);
		String rootPs = "& (Join-Path $PSScriptRoot 'PrimeBackupControl\\Start-PrimeBackup.ps1') @args\n";
		Files.writeString(gameDirectory.resolve("Start-PrimeBackup.ps1"), rootPs, StandardCharsets.UTF_8);
		String rootSh = "#!/usr/bin/env sh\nexec \"$(dirname \"$0\")/PrimeBackupControl/start-primebackup.sh\" \"$@\"\n";
		Path rootShell = gameDirectory.resolve("Start-PrimeBackup.sh");
		Files.writeString(rootShell, rootSh, StandardCharsets.UTF_8);
		try {
			rootShell.toFile().setExecutable(true);
		} catch (Exception ignored) {
		}
	}
}
