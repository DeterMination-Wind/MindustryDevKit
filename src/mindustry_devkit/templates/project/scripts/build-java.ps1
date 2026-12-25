# Compile this project's Java sources (if any) against the Mindustry game jar.
# Game jar: -GameJar > MINDUSTRY_JAR / MINDUSTRY_GAME_JAR env > Mindustry.jar in project/parent.
# Java: -JavaHome > JAVA_HOME > javac on PATH.
param(
    [string]$GameJar = "",
    [string]$JavaHome = "",
    [string]$OutDir = ""
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
if([string]::IsNullOrWhiteSpace($OutDir)){ $OutDir = Join-Path $root "java\build\classes" }
$src = Join-Path $root "java\src"
if(-not (Test-Path -LiteralPath $src)){ Write-Host "No java/src directory; nothing to compile."; exit 0 }
$sources = @(Get-ChildItem -Path $src -Recurse -Filter "*.java" | ForEach-Object { $_.FullName })
if($sources.Count -eq 0){ Write-Host "No Java sources; nothing to compile."; exit 0 }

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

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
& $javac -encoding UTF-8 --release 17 -cp $GameJar -d $OutDir @sources
if($LASTEXITCODE -ne 0){ throw "javac failed ($LASTEXITCODE)" }
Write-Host "BUILD_OK $OutDir"
