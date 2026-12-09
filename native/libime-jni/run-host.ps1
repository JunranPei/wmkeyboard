$ErrorActionPreference = 'Stop'
$hostDirectory = 'D:\.gradle\smileboard-libime-host'
New-Item -ItemType Directory -Force $hostDirectory | Out-Null
$runtimeCp = (Get-Content 'D:\.gradle\smileboard-pinyin-host-test\runtime-final.txt' -Raw).Trim()
$production = Join-Path $PWD 'core/input/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes'
$probeCp = "$hostDirectory;$production;$runtimeCp"
javac -encoding UTF-8 -cp $probeCp -d $hostDirectory native/libime-jni/HostIntegrationProbe.java
if ($LASTEXITCODE -ne 0) { throw 'Cannot compile host integration probe' }
$linuxCp = ($probeCp.Split(';') | ForEach-Object { $_.Replace('\','/') -replace '^[dD]:/','/drive/' }) -join ':'
[IO.File]::WriteAllText((Join-Path $hostDirectory 'classpath.txt'),$linuxCp)
wsl -d Ubuntu-20.04 --exec bash /mnt/d/workplace/SmileBoard/native/libime-jni/run-host.sh
if ($LASTEXITCODE -ne 0) { throw 'Host integration probe failed' }
