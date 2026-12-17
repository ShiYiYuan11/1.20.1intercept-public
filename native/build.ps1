



param(
    [string]$Gcc = 'D:\mc-tools\w64devkit\bin\gcc.exe',
    [string]$Jdk = 'D:\ZuluJDK17\zulu17.68.203-ca-fx-jdk17.0.20.1-win_x64\zulu17.68.203-ca-fx-jdk17.0.20.1-win_x64',
    [string]$Out = ''
)

$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
if ([string]::IsNullOrWhiteSpace($Out)) {
    $Out = Join-Path $here 'out'
}

if (-not (Test-Path $Gcc)) { throw "gcc not found: $Gcc" }
$inc1 = Join-Path $Jdk 'include'
$inc2 = Join-Path $Jdk 'include\win32'
if (-not (Test-Path (Join-Path $inc1 'jni.h'))) { throw "jni.h not found under: $Jdk" }

New-Item -ItemType Directory -Force -Path $Out | Out-Null


$env:PATH = (Split-Path -Parent $Gcc) + ';' + $env:PATH

$src = Join-Path $here 'intercept_lock.c'
$dll = Join-Path $Out 'intercept_lock.dll'
$mh = Join-Path $here 'vendor\minhook'

& $Gcc -shared -O2 -s -Wall `
    -I"$inc1" -I"$inc2" -I"$mh\include" -I"$mh\src" -I$here `
    -o $dll $src `
    "$mh\src\hook.c" "$mh\src\buffer.c" "$mh\src\trampoline.c" "$mh\src\hde\hde64.c" `
    -lkernel32
if ($LASTEXITCODE -ne 0) { throw "gcc failed: $LASTEXITCODE" }

$item = Get-Item $dll
'{0}  {1} bytes' -f $item.Name, $item.Length
