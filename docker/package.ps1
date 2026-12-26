# BlockPivot offline deployment packager (no Docker required on this host).
#
# Produces two self-contained archives under dist\:
#   blockpivot-daemon-<version>-win64.zip   jlink runtime + app jar + start script
#   blockpivot-site-<version>.zip           PHP storefront + nginx conf + sql schema
#
# Usage:  powershell -ExecutionPolicy Bypass -File docker\package.ps1
# Requirements: JAVA_HOME pointing at a complete JDK (jlink/jdeps available).

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$dist = Join-Path $repoRoot 'dist'
if (Test-Path $dist) { Remove-Item -Recurse -Force $dist }
New-Item -ItemType Directory -Force $dist | Out-Null

$javaHome = $env:JAVA_HOME
if (-not $javaHome -or -not (Test-Path (Join-Path $javaHome 'bin\jlink.exe'))) {
    throw "JAVA_HOME must point at a complete JDK with jlink (got: $javaHome)"
}

# ---- 1. Gradle installDist: the canonical app layout -------------------------
$gradle = Join-Path $env:USERPROFILE '.gradle\wrapper\dists\gradle-8.14.5-bin\3w1tvbe412g1z3jsd16ketrw6\gradle-8.14.5\bin\gradle.bat'
& $gradle --no-daemon -q installDist
if ($LASTEXITCODE -ne 0) { throw 'gradle installDist failed' }

# ---- 2. jlink a minimal server runtime --------------------------------------
$jdeps = Join-Path $javaHome 'bin\jdeps.exe'
$jlink = Join-Path $javaHome 'bin\jlink.exe'
$appJar = Get-ChildItem (Join-Path $repoRoot 'build\install\blockpivot\lib\blockpivot-*.jar') | Select-Object -First 1
$modules = & $jdeps --print-module-deps --ignore-missing-deps $appJar.FullName
if (-not $modules) { $modules = 'java.base,java.sql,java.net.http,jdk.crypto.ec' }
Write-Host "jdeps modules: $modules"
$runtimeDir = Join-Path $dist 'blockpivot-runtime'
& $jlink --add-modules $modules --strip-debug --no-header-files --no-man-pages `
    --compress zip-6 --output $runtimeDir
if ($LASTEXITCODE -ne 0) { throw 'jlink failed' }

# ---- 3. Daemon pack ---------------------------------------------------------
$daemonPack = Join-Path $dist 'blockpivot-daemon'
New-Item -ItemType Directory -Force $daemonPack | Out-Null
Copy-Item (Join-Path $repoRoot 'build\install\blockpivot\lib') (Join-Path $daemonPack 'lib') -Recurse
Copy-Item $runtimeDir (Join-Path $daemonPack 'runtime') -Recurse

$startBat = @'
@echo off
rem BlockPivot daemon launcher. All secrets come from the environment.
setlocal
set DIR=%~dp0
if "%BP_DAEMON_API_KEY%"=="" (echo BP_DAEMON_API_KEY is required & exit /b 1)
if "%BP_DAEMON_API_KEY_SALT_HEX%"=="" (echo BP_DAEMON_API_KEY_SALT_HEX is required & exit /b 1)
if "%BP_DAEMON_ADMIN_PROOF%"=="" (echo BP_DAEMON_ADMIN_PROOF is required & exit /b 1)
if "%BP_DAEMON_APPROVAL_SECRET_HEX%"=="" (echo BP_DAEMON_APPROVAL_SECRET_HEX is required & exit /b 1)
if "%BP_DAEMON_ROOT%"=="" set BP_DAEMON_ROOT=%DIR%data
if not exist "%BP_DAEMON_ROOT%" mkdir "%BP_DAEMON_ROOT%"
"%DIR%runtime\bin\java.exe" -cp "%DIR%lib\*" com.blockpivot.daemon.http.DaemonMain
'@
Set-Content (Join-Path $daemonPack 'start-daemon.bat') $startBat -Encoding UTF8

$startSh = @'
#!/bin/sh
# BlockPivot daemon launcher (Linux). All secrets come from the environment.
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
: "${BP_DAEMON_API_KEY:?BP_DAEMON_API_KEY is required}"
: "${BP_DAEMON_API_KEY_SALT_HEX:?BP_DAEMON_API_KEY_SALT_HEX is required}"
: "${BP_DAEMON_ADMIN_PROOF:?BP_DAEMON_ADMIN_PROOF is required}"
: "${BP_DAEMON_APPROVAL_SECRET_HEX:?BP_DAEMON_APPROVAL_SECRET_HEX is required}"
BP_DAEMON_ROOT="${BP_DAEMON_ROOT:-$DIR/data}"
mkdir -p "$BP_DAEMON_ROOT"
exec "$DIR/runtime/bin/java" -cp "$DIR/lib/*" com.blockpivot.daemon.http.DaemonMain
'@
Set-Content (Join-Path $daemonPack 'start-daemon.sh') $startSh -Encoding UTF8

Copy-Item (Join-Path $repoRoot 'docker\README.md') (Join-Path $daemonPack 'DEPLOY.md')
Copy-Item (Join-Path $repoRoot 'README.md') (Join-Path $daemonPack 'ABOUT.md')

# ---- 4. Site pack ------------------------------------------------------------
$sitePack = Join-Path $dist 'blockpivot-site'
New-Item -ItemType Directory -Force $sitePack | Out-Null
Copy-Item (Join-Path $repoRoot 'www') (Join-Path $sitePack 'www') -Recurse
Copy-Item (Join-Path $repoRoot 'docker\nginx-site.conf') (Join-Path $sitePack 'nginx-site.conf')
Copy-Item (Join-Path $repoRoot 'docker\Dockerfile.site') (Join-Path $sitePack 'Dockerfile.site')
Copy-Item (Join-Path $repoRoot 'deploy\Caddyfile.example') (Join-Path $sitePack 'Caddyfile.example') -ErrorAction SilentlyContinue

# ---- 5. Zip both -------------------------------------------------------------
$version = '0.1.0'
Compress-Archive -Path $daemonPack -DestinationPath (Join-Path $dist "blockpivot-daemon-$version-win64.zip")
Compress-Archive -Path $sitePack -DestinationPath (Join-Path $dist "blockpivot-site-$version.zip")
Remove-Item $daemonPack, $sitePack, $runtimeDir -Recurse -Force -ErrorAction SilentlyContinue

Get-ChildItem $dist | Format-Table Name, @{L='MB';E={[math]::Round($_.Length/1MB,1)}} -AutoSize
Write-Host "Done. Archives are in $dist"
