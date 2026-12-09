$ErrorActionPreference = 'Stop'
$baseDir = 'D:\.gradle\smileboard-libime-benchmark'
$runtimeCp = (Get-Content 'D:\.gradle\smileboard-pinyin-host-test\runtime-final.txt' -Raw).Trim()
$productionClasses = Join-Path $PWD 'core/input/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes'
$probeClasses = Join-Path $baseDir 'wm-probe'
New-Item -ItemType Directory -Force $probeClasses | Out-Null
$probeCp = "$productionClasses;$probeClasses;$runtimeCp"
javac -encoding UTF-8 -cp $probeCp -d $probeClasses tools/libime-benchmark/WmProbe.java
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
foreach ($pair in @(@('cases.tsv', 'wm.tsv'), @('glide-cases.tsv', 'wm-glide.tsv'))) {
    java '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dwmkeyboard.engine.lib=D:/.gradle/smileboard-rust/host-target/release/wm_engine_jni.dll' -cp $probeCp WmProbe (Join-Path $baseDir $pair[0]) 'D:\.gradle\smileboard-pinyin-host-test' > (Join-Path $baseDir $pair[1])
    if ($LASTEXITCODE -ne 0) { throw "WmProbe failed: $($pair[0])" }
}
