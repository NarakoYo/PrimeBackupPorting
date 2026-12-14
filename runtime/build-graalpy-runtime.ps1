# PrimeBackup Porting - Builds the experimental Windows GraalPy runtime pack.
# Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
# SPDX-License-Identifier: LGPL-3.0-only

param(
	[string]$Version = '25.6.5'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$cache = Join-Path $PSScriptRoot 'cache'
$stage = Join-Path $PSScriptRoot "stage\graalpy-$Version-win-x64"
$outputDir = Join-Path $root 'dist\runtime'
$archive = Join-Path $cache "graalpy3.13-community-$Version-windows-amd64.zip"
$output = Join-Path $outputDir "primebackup-runtime-graalpy-$Version-win-x64.zip"

New-Item -ItemType Directory -Force $cache, (Split-Path -Parent $stage), $outputDir | Out-Null
if (-not (Test-Path -LiteralPath $archive)) {
	Invoke-WebRequest "https://github.com/oracle/graalpython/releases/download/graal-$Version/graalpy3.13-community-$Version-windows-amd64.zip" -OutFile $archive -UseBasicParsing
}
$entry = Get-ChildItem -LiteralPath $stage -Filter 'graalpy.exe' -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $entry) {
	if (Test-Path -LiteralPath $stage) {
		Remove-Item -LiteralPath $stage -Recurse -Force
	}
	Expand-Archive -LiteralPath $archive -DestinationPath $stage
	$entry = Get-ChildItem -LiteralPath $stage -Filter 'graalpy.exe' -Recurse | Select-Object -First 1
}
if (-not $entry) {
	throw 'graalpy.exe was not found in the GraalPy distribution'
}
$manifest = [ordered]@{
	schemaVersion = 1
	backend = 'GRAALPY'
	graalpy = $Version
	python = '3.13'
	platform = 'win-x64'
	entrypoint = $entry.FullName.Substring($stage.Length + 1).Replace('\', '/')
	portableProfile = $true
	createdAt = [DateTimeOffset]::UtcNow.ToString('o')
}
$manifest | ConvertTo-Json | Set-Content -Encoding utf8 (Join-Path $stage 'primebackup-runtime.json')

if (Test-Path -LiteralPath $output) {
	Remove-Item -Force -LiteralPath $output
}
Compress-Archive -Path (Join-Path $stage '*') -DestinationPath $output -CompressionLevel Optimal
$hash = (Get-FileHash -LiteralPath $output -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  $(Split-Path -Leaf $output)" | Set-Content -Encoding ascii "$output.sha256"
Write-Host "Created $output"

