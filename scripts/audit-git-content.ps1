# PrimeBackup Porting - Audits publishable repository content for secrets, runtime data, and personal paths.
# Copyright (C) 2026 PrimeBackup Porting contributors (anonymous)
# SPDX-License-Identifier: LGPL-3.0-only

param()

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$errors = [System.Collections.Generic.List[string]]::new()

function Add-Finding([string]$message) {
	$errors.Add($message)
}

Push-Location $root
try {
	if (-not (Test-Path -LiteralPath (Join-Path $root '.git'))) {
		throw 'This audit must run inside the initialized Git worktree.'
	}

	$files = @(& git ls-files --cached --others --exclude-standard)
	if ($LASTEXITCODE -ne 0) {
		throw 'Unable to list Git files.'
	}

	$forbiddenPathPatterns = @(
		'^TestServer/',
		'^Outsourcing/',
		'^runtime/(cache|stage)/',
		'^vendor/[^/]+/(build|.*\.egg-info)/',
		'^vendor/[^/]+/.*\.egg-info/',
		'^build/',
		'^dist/',
		'^\.gradle/',
		'\.pyc$',
		'\.pyo$',
		'\.sqlite3?$',
		'\.(zip|7z|tar\.gz)$',
		'(^|/)manager\.properties$',
		'(^|/)manager-users\.json$',
		'(^|/)manager-messages\.json$',
		'\.jar$'
	)
	foreach ($file in $files) {
		foreach ($pattern in $forbiddenPathPatterns) {
			if ($file -match $pattern -and $file -ne 'gradle/wrapper/gradle-wrapper.jar') {
				Add-Finding "Forbidden file is included in repository: $file"
				break
			}
		}
	}

	$textExtensions = @(
		'.md', '.txt', '.json', '.properties', '.yml', '.yaml', '.gradle',
		'.java', '.py', '.js', '.css', '.html', '.ps1', '.sh', '.bat', '.cmd',
		'.xml', '.toml', '.lock', '.gitignore', '.gitattributes', '.kts'
	)
	$rootNormalized = $root.Replace('\', '/')
	$homeNormalized = ([string]$env:USERPROFILE).Replace('\', '/')
	$userName = [string]$env:USERNAME
	$dynamicPatterns = @(
		[Regex]::Escape($rootNormalized),
		[Regex]::Escape($homeNormalized),
		'(?i)\b[A-Z]:[\\/]+Users[\\/]+[^\\/\s''"<>]+',
		'(?-i)(?:^|[\s"''=(])/(?:home|Users)/[^/\s''"<>]+',
		'(?:^|[\s"''=(])\\\\[A-Za-z0-9._-]+\\[A-Za-z0-9._$-]+',
		'(?i)\b(?:ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|gho_[A-Za-z0-9]{20,}|ghs_[A-Za-z0-9]{20,})',
		'(?i)\b[0-9]{5,}@qq\.com\b',
		'(?i)\b(?:token|secret|password)\s*[:=]\s*["'']?[A-Za-z0-9_\-]{24,}'
	)
	if ($userName.Length -ge 4) {
		$dynamicPatterns += "(?i)[\\/]Users[\\/]$([Regex]::Escape($userName))([\\/]|`r|`n|$)"
	}

	foreach ($file in $files) {
		if ($file -eq 'gradle/wrapper/gradle-wrapper.jar') {
			continue
		}
		$fullPath = Join-Path $root $file
		if (-not (Test-Path -LiteralPath $fullPath -PathType Leaf)) {
			continue
		}
		$extension = [IO.Path]::GetExtension($file).ToLowerInvariant()
		if ($textExtensions -notcontains $extension -and
				[IO.Path]::GetFileName($file) -notin @('.gitignore', '.gitattributes', 'gradlew')) {
			continue
		}
		$content = [IO.File]::ReadAllText($fullPath)
		foreach ($pattern in $dynamicPatterns) {
			if ([Regex]::IsMatch($content, $pattern)) {
				Add-Finding "Potential personal path, credential, or private identifier in: $file"
				break
			}
		}
		if ($file -notmatch '^vendor/' -and $content -match '(?i)\b[A-Z]:\\[^\s''"<>]+') {
			Add-Finding "Absolute Windows path found in project file: $file"
		}
	}

	if ($errors.Count -gt 0) {
		Write-Host 'Repository content audit failed:' -ForegroundColor Red
		$errors | Sort-Object -Unique | ForEach-Object { Write-Host " - $_" }
		exit 1
	}
	Write-Host "Repository content audit passed ($($files.Count) files checked)."
} finally {
	Pop-Location
}
