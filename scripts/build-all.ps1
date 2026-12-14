# PrimeBackup Porting - Builds the mod, optional compatibility matrix, checksums, and stops the reusable Gradle daemon.
# Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
# SPDX-License-Identifier: LGPL-3.0-only

param(
	[switch]$SkipClean,
	[switch]$VerifyMatrix
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$dist = Join-Path $root 'dist'
New-Item -ItemType Directory -Force $dist | Out-Null

if ($VerifyMatrix) {
	$targets = @(
		@{ Minecraft = '26.2'; FabricApi = '0.161.2+26.2' },
		@{ Minecraft = '26.3'; FabricApi = '0.169.4+26.3' },
		@{ Minecraft = '26.4'; FabricApi = '0.169.4+26.4' }
	)
	foreach ($target in $targets) {
		& (Join-Path $root 'gradlew.bat') compileJava `
			"-Pminecraft_version=$($target.Minecraft)" `
			"-Pfabric_api_version=$($target.FabricApi)"
		if ($LASTEXITCODE -ne 0) {
			throw "Compatibility compile failed for Minecraft $($target.Minecraft)"
		}
	}
}

if (-not $SkipClean) {
	& (Join-Path $root 'gradlew.bat') clean
}
& (Join-Path $root 'gradlew.bat') build
if ($LASTEXITCODE -ne 0) {
	throw 'Universal build failed'
}
$jar = Get-ChildItem (Join-Path $root 'build\libs') -Filter 'primebackup-server-porting-*.jar' |
	Where-Object Name -NotMatch 'sources' |
	Sort-Object LastWriteTime -Descending |
	Select-Object -First 1
$versionLine = Select-String -LiteralPath (Join-Path $root 'gradle.properties') -Pattern '^mod_version=(.+)$' |
	Select-Object -First 1
$version = if ($versionLine) { $versionLine.Matches[0].Groups[1].Value.Trim() } else { 'dev' }
$universal = Join-Path $dist 'primebackup-server-porting.jar'
$versioned = Join-Path $dist "primebackup-server-porting-$version.jar"
Copy-Item -Force -LiteralPath $jar.FullName -Destination $universal
Copy-Item -Force -LiteralPath $jar.FullName -Destination $versioned
$stream = [IO.File]::OpenRead($versioned)
try {
	$sha = [Security.Cryptography.SHA256]::Create()
	try {
		$hash = ([BitConverter]::ToString($sha.ComputeHash($stream))).Replace('-', '').ToLowerInvariant()
	} finally {
		$sha.Dispose()
	}
} finally {
	$stream.Dispose()
}
"$hash  $(Split-Path -Leaf $versioned)" | Set-Content -LiteralPath "$versioned.sha256" -Encoding ascii
Write-Host "Release artifact: $versioned"

# Build runs multiple Gradle invocations. Stop the reusable daemon so a local
# build does not leave a background Java process consuming memory afterward.
& (Join-Path $root 'gradlew.bat') --stop | Out-Null

