# PrimeBackup Porting - Builds a downloadable Windows CPython runtime pack with pinned dependencies.
# Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
# SPDX-License-Identifier: LGPL-3.0-only

param(
	[switch]$Clean
)

$ErrorActionPreference = 'Stop'
$version = '3.13.11'
$root = Split-Path -Parent $PSScriptRoot
$stage = Join-Path $PSScriptRoot "stage\cpython-$version-win-x64"
$download = Join-Path $PSScriptRoot "cache\python-$version-embed-amd64.zip"
$outputDir = Join-Path $root 'dist\runtime'
$output = Join-Path $outputDir "primebackup-runtime-cpython-$version-win-x64.zip"

if ($Clean -and (Test-Path -LiteralPath $stage)) {
	$resolved = (Resolve-Path -LiteralPath $stage).Path
	$runtimeRoot = (Resolve-Path -LiteralPath $PSScriptRoot).Path
	if (-not $resolved.StartsWith($runtimeRoot + [IO.Path]::DirectorySeparatorChar)) {
		throw "Refusing to clean outside runtime directory: $resolved"
	}
	Remove-Item -Recurse -Force -LiteralPath $resolved
}

New-Item -ItemType Directory -Force (Split-Path -Parent $download), (Split-Path -Parent $stage), $outputDir | Out-Null
if (-not (Test-Path -LiteralPath $download)) {
	Invoke-WebRequest "https://www.python.org/ftp/python/$version/python-$version-embed-amd64.zip" -OutFile $download -UseBasicParsing
}
if (-not (Test-Path -LiteralPath (Join-Path $stage 'python.exe'))) {
	if (Test-Path -LiteralPath $stage) {
		Remove-Item -LiteralPath $stage -Recurse -Force
	}
	Expand-Archive -LiteralPath $download -DestinationPath $stage
}

$sitePackages = Join-Path $stage 'Lib\site-packages'
New-Item -ItemType Directory -Force $sitePackages | Out-Null
py -3.13 -m pip install --disable-pip-version-check --no-compile --upgrade --target $sitePackages -r (Join-Path $PSScriptRoot 'requirements.lock')
py -3.13 -m pip install --disable-pip-version-check --no-compile --upgrade --no-deps --target $sitePackages (Join-Path $root 'vendor\MCDReforged')

$pth = Get-ChildItem -LiteralPath $stage -Filter 'python*._pth' | Select-Object -First 1
if (-not $pth) {
	throw 'Embedded Python _pth file was not found'
}
$pthContent = Get-Content -LiteralPath $pth.FullName
if ($pthContent -notcontains 'Lib\site-packages') {
	$pthContent = @('Lib\site-packages') + $pthContent
	$pthContent | Set-Content -Encoding ascii -LiteralPath $pth.FullName
}

Get-ChildItem -LiteralPath $stage -Recurse -File -ErrorAction SilentlyContinue |
	Where-Object { $_.Extension -in '.pyc', '.pyo' } |
	Remove-Item -Force
Get-ChildItem -LiteralPath $stage -Recurse -Directory -Filter '__pycache__' -ErrorAction SilentlyContinue |
	Sort-Object FullName -Descending |
	Remove-Item -Recurse -Force
Get-ChildItem -LiteralPath $stage -Recurse -File -Filter 'direct_url.json' -ErrorAction SilentlyContinue |
	Remove-Item -Force

$manifest = [ordered]@{
	schemaVersion = 1
	backend = 'BUNDLED_CPYTHON'
	python = $version
	platform = 'win-x64'
	entrypoint = 'python.exe'
	portableProfile = $false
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

