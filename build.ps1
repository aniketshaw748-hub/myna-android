# SPDX-License-Identifier: GPL-3.0-only
# Builds Myna (keyboard + engine) with the Gradle in ..\_tools, at below-normal priority.
#   powershell -ExecutionPolicy Bypass -File build.ps1 assembleDebug -PmynaEmulator=true
#   powershell -ExecutionPolicy Bypass -File build.ps1 assembleRelease
# Output: app\build\outputs\apk\<type>\Myna_<version>-<type>.apk ; log: build.log
$root = $PSScriptRoot
$gradle = Join-Path $root "..\_tools\gradle-9.7.1\bin\gradle.bat"
(Get-Process -Id $PID).PriorityClass = "BelowNormal"   # child processes inherit it
Set-Location $root
& $gradle @args --console=plain *> (Join-Path $root "build.log")
"build exit $LASTEXITCODE" | Add-Content (Join-Path $root "build.log")
exit $LASTEXITCODE
