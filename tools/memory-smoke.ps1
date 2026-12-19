# memory-smoke.ps1 - 离线跑一遍玩法记忆（MemoryStore）的读写/索引/搜索/重建。
# 不启动 Minecraft：只编译主类，再用 JDK 跑 tools/memory-smoke/MemSmoke.java。
#
#   powershell -NoProfile -ExecutionPolicy Bypass -File tools\memory-smoke.ps1
#
# 需要 JAVA_HOME（或 PATH 里有 java），以及先跑过一次 `gradle build`（要 build/classes/java/main）。
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$classes = Join-Path $root 'build\classes\java\main'
if (-not (Test-Path $classes)) {
    Write-Host "missing $classes - run: `$env:JAVA_HOME=...; gradle build" -ForegroundColor Yellow
    exit 1
}
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { (Get-Command java -ErrorAction SilentlyContinue).Source }
$javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\javac.exe' } else { (Get-Command javac -ErrorAction SilentlyContinue).Source }
if (-not $java -or -not $javac) { Write-Host 'java/javac not found (set JAVA_HOME)' -ForegroundColor Yellow; exit 1 }

# 输出目录和临时目录都放在工程的 build/ 下：有的环境禁止 JVM 写用户目录（含 %TEMP%）
$out = Join-Path $root 'build\smoke-classes'
$tmp = Join-Path $root 'build\smoke-tmp'
New-Item -ItemType Directory -Force -Path $out | Out-Null
New-Item -ItemType Directory -Force -Path $tmp | Out-Null
foreach ($main in @('MemSmoke', 'SkillSmoke')) {
    $src = Join-Path $PSScriptRoot "memory-smoke\$main.java"
    & $javac -encoding UTF-8 -cp $classes -d $out $src
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    Write-Host "== $main =="
    & $java '-Dfile.encoding=UTF-8' "-Djava.io.tmpdir=$tmp" -cp "$classes;$out" $main
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
}
exit 0
