# MindustryDevKit Java scaffold build script (Windows PowerShell 5.1+ / PowerShell 7+)
#
# Usage:
#   $env:MINDUSTRY_JAR = "C:\path\to\Mindustry.jar"
#   powershell -ExecutionPolicy Bypass -File java/build.ps1
#   powershell -ExecutionPolicy Bypass -File java/build.ps1 -GameJar "C:\path\to\Mindustry.jar"
#
# Game jar resolution: -GameJar parameter > MINDUSTRY_JAR / MINDUSTRY_GAME_JAR env > relative
# Mindustry.jar next to the repository. Java: -JavaHome > JAVA_HOME > javac on PATH.
param(
    [string]$GameJar = "",
    [string]$JavaHome = "",
    [string]$OutDir = ""
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
if([string]::IsNullOrWhiteSpace($OutDir)){ $OutDir = Join-Path $root "build\classes" }

if([string]::IsNullOrWhiteSpace($GameJar)){
    $GameJar = if($env:MINDUSTRY_JAR){ $env:MINDUSTRY_JAR } elseif($env:MINDUSTRY_GAME_JAR){ $env:MINDUSTRY_GAME_JAR } else { "" }
}
if([string]::IsNullOrWhiteSpace($GameJar)){
    foreach($cand in @((Join-Path $root "Mindustry.jar"), (Join-Path (Split-Path -Parent $root) "Mindustry.jar"))){
        if(Test-Path -LiteralPath $cand){ $GameJar = $cand; break }
    }
}
if([string]::IsNullOrWhiteSpace($GameJar) -or -not (Test-Path -LiteralPath $GameJar)){
    throw "Mindustry game jar not found. Pass -GameJar <path> or set MINDUSTRY_JAR (current: '$GameJar')."
}
$GameJar = (Resolve-Path -LiteralPath $GameJar).Path

$javac = $null
if(-not [string]::IsNullOrWhiteSpace($JavaHome)){
    $cand = Join-Path $JavaHome "bin\javac.exe"
    if(Test-Path -LiteralPath $cand){ $javac = $cand }
}
if(-not $javac -and $env:JAVA_HOME){
    $cand = Join-Path $env:JAVA_HOME "bin\javac.exe"
    if(Test-Path -LiteralPath $cand){ $javac = $cand }
}
if(-not $javac){
    $cmd = Get-Command javac -ErrorAction SilentlyContinue
    if($cmd){ $javac = $cmd.Source }
}
if(-not $javac){ throw "javac not found. Install a JDK (17+) and put it on PATH or set JAVA_HOME." }

$sources = @(Get-ChildItem -Path (Join-Path $root "src") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName })
if($sources.Count -eq 0){ throw "No Java sources under $root\src" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
Write-Host "Compiling $($sources.Count) MindustryDevKit Java sources -> $OutDir"
& $javac -encoding UTF-8 --release 17 -cp $GameJar -d $OutDir @sources
if($LASTEXITCODE -ne 0){ throw "javac failed ($LASTEXITCODE)" }
Write-Host "BUILD_OK $OutDir"
