# PrimeBackup Porting - Builds the embedded Windows CPython runtime used by the universal mod.
# Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
# SPDX-License-Identifier: LGPL-3.0-only

param(
	[string]$Output = ''
)

$ErrorActionPreference = 'Stop'
$version = '3.13.11'
$root = Split-Path -Parent $PSScriptRoot
function Get-Sha256Hex([string]$Path) {
	$stream = [IO.File]::OpenRead($Path)
	try {
		$sha = [Security.Cryptography.SHA256]::Create()
		try {
			return ([BitConverter]::ToString($sha.ComputeHash($stream))).Replace('-', '').ToLowerInvariant()
		} finally {
			$sha.Dispose()
		}
	} finally {
		$stream.Dispose()
	}
}
if (-not $Output) {
	$Output = Join-Path $root 'build\runtime\primebackup-venv.zip'
}
$work = Join-Path $PSScriptRoot "stage\embedded-venv-win-x64"
$base = Join-Path $work 'python'
$venv = Join-Path $work 'venv'
$download = Join-Path $PSScriptRoot "cache\python-$version-embed-amd64.zip"
$buildTools = Join-Path $PSScriptRoot 'cache\build-tools'
$requirements = Join-Path $PSScriptRoot 'requirements.lock'
$mcdrSource = Join-Path $root 'vendor\MCDReforged'

New-Item -ItemType Directory -Force (Split-Path -Parent $download), (Split-Path -Parent $base), (Split-Path -Parent $Output) | Out-Null
if (-not (Test-Path -LiteralPath $download)) {
	Invoke-WebRequest "https://www.python.org/ftp/python/$version/python-$version-embed-amd64.zip" -OutFile $download -UseBasicParsing
}
if (-not (Test-Path -LiteralPath (Join-Path $base 'python.exe'))) {
	if (Test-Path -LiteralPath $base) {
		Remove-Item -LiteralPath $base -Recurse -Force
	}
	Expand-Archive -LiteralPath $download -DestinationPath $base
}

$venvPython = Join-Path $venv 'Scripts\python.exe'
if (-not (Test-Path -LiteralPath $venvPython)) {
	py -3.13 -m pip install --disable-pip-version-check --upgrade --target $buildTools virtualenv==21.17.5
	if ($LASTEXITCODE -ne 0) {
		throw 'Failed to install the venv build tool'
	}
	$env:PYTHONPATH = $buildTools
	py -3.13 -m virtualenv --python (Join-Path $base 'python.exe') --clear $venv
	if ($LASTEXITCODE -ne 0) {
		throw 'Failed to create the embedded virtual environment'
	}
}

$lockHash = (Get-Sha256Hex $requirements).ToUpperInvariant()
$dependencyMarker = Join-Path $venv '.primebackup-dependencies'
$dependencyMarkerValue = "venv-v2:$lockHash"
$needsInstall = -not (Test-Path -LiteralPath $dependencyMarker)
if (-not $needsInstall) {
	$needsInstall = (Get-Content -LiteralPath $dependencyMarker -Raw).Trim() -ne $dependencyMarkerValue
}
if ($needsInstall) {
	Remove-Item Env:PYTHONPATH -ErrorAction SilentlyContinue
	& $venvPython -m pip install --disable-pip-version-check --no-compile --upgrade -r $requirements
	if ($LASTEXITCODE -ne 0) {
		throw 'Failed to install runtime requirements into the embedded venv'
	}
	& $venvPython -m pip install --disable-pip-version-check --no-compile --upgrade setuptools==80.9.0 wheel==0.45.1
	if ($LASTEXITCODE -ne 0) {
		throw 'Failed to install Python build tools into the embedded venv'
	}
	& $venvPython -m pip install --disable-pip-version-check --no-compile --upgrade --no-deps --no-build-isolation $mcdrSource
	if ($LASTEXITCODE -ne 0) {
		throw 'Failed to install MCDReforged into the embedded venv'
	}
	Set-Content -LiteralPath $dependencyMarker -Value $dependencyMarkerValue -Encoding ascii
}

Remove-Item Env:PYTHONPATH -ErrorAction SilentlyContinue
& $venvPython -c "import mcdreforged, sqlalchemy, pydantic, pathspec, psutil, ruamel.yaml, packaging, lz4, zstandard, blake3, xxhash, pyfastcdc"
if ($LASTEXITCODE -ne 0) {
	throw 'Embedded venv dependency validation failed'
}

$venvScripts = Join-Path $venv 'Scripts'
Copy-Item -LiteralPath (Join-Path $base 'python.exe') -Destination (Join-Path $venvScripts 'python.exe') -Force
$pth = Get-ChildItem -LiteralPath $base -Filter 'python*._pth' | Select-Object -First 1
if (-not $pth) {
	throw 'Embedded Python _pth file was not found'
}
$runtimePth = Join-Path $venvScripts $pth.Name
@(
	$pth.Name.Replace('._pth', '.zip'),
	'.',
	'..\Lib\site-packages',
	'import site'
) | Set-Content -LiteralPath $runtimePth -Encoding ascii

$baseMarker = '__PRIMEBACKUP_BASE_PYTHON__'
$cfgPath = Join-Path $venv 'pyvenv.cfg'
$cfg = Get-Content -LiteralPath $cfgPath
$cfg = $cfg | ForEach-Object {
	if ($_ -match '^home\s*=') {
		"home = $baseMarker"
	} elseif ($_ -match '^base-prefix\s*=') {
		"base-prefix = $baseMarker"
	} elseif ($_ -match '^base-exec-prefix\s*=') {
		"base-exec-prefix = $baseMarker"
	} elseif ($_ -match '^executable\s*=') {
		"executable = $baseMarker\python.exe"
	} elseif ($_ -match '^base-executable\s*=') {
		"base-executable = $baseMarker\python.exe"
	} elseif ($_ -match '^command\s*=') {
		'command = PrimeBackup embedded venv builder'
	} else {
		$_
	}
}
$cfg | Set-Content -LiteralPath $cfgPath -Encoding utf8

# Remove build-machine paths and generated caches so the embedded runtime stays portable.
Get-ChildItem -LiteralPath $venv -Recurse -File -ErrorAction SilentlyContinue |
	Where-Object { $_.Extension -in '.pyc', '.pyo' } |
	Remove-Item -Force
Get-ChildItem -LiteralPath $venv -Recurse -Directory -Filter '__pycache__' -ErrorAction SilentlyContinue |
	Sort-Object FullName -Descending |
	Remove-Item -Recurse -Force
Get-ChildItem -LiteralPath (Join-Path $venv 'Lib\site-packages') -Recurse -File -Filter 'direct_url.json' -ErrorAction SilentlyContinue |
	Remove-Item -Force
Get-ChildItem -LiteralPath $venvScripts -File -ErrorAction SilentlyContinue |
	Where-Object {
		$_.Name -match '^(activate|deactivate|pydoc)' -or
		($_.Extension -eq '.exe' -and $_.Name -notmatch '^pythonw?3?\.exe$')
	} |
	Remove-Item -Force

$manifest = [ordered]@{
	schemaVersion = 2
	backend = 'BUNDLED_CPYTHON'
	runtimeType = 'venv'
	layout = 'portable-venv'
	python = $version
	platform = 'win-x64'
	entrypoint = 'venv/Scripts/python.exe'
	basePython = 'python'
	portableProfile = $false
	createdAt = [DateTimeOffset]::UtcNow.ToString('o')
}
$manifest | ConvertTo-Json | Set-Content -Encoding utf8 (Join-Path $work 'primebackup-runtime.json')

$temporaryOutput = "$Output.tmp.zip"
if (Test-Path -LiteralPath $temporaryOutput) {
	Move-Item -LiteralPath $temporaryOutput -Destination "$temporaryOutput.old" -Force
}
Compress-Archive -Path $venv, (Join-Path $work 'primebackup-runtime.json') -DestinationPath $temporaryOutput -CompressionLevel Optimal
Move-Item -LiteralPath $temporaryOutput -Destination $Output -Force
$hash = Get-Sha256Hex $Output
"$hash  $(Split-Path -Leaf $Output)" | Set-Content -Encoding ascii "$Output.sha256"
Write-Host "Created $Output"
