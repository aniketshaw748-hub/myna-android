# SPDX-License-Identifier: GPL-3.0-only
# Builds Myna (keyboard + engine) with the Gradle in ..\_tools, at below-normal priority.
#   powershell -ExecutionPolicy Bypass -File build.ps1 assembleDebug -PmynaEmulator=true
#   powershell -ExecutionPolicy Bypass -File build.ps1 assembleRelease
# Output: app\build\outputs\apk\<type>\Myna_<version>-<type>.apk ; log: build.log
$root = $PSScriptRoot
$gradle = Join-Path $root "..\_tools\gradle-9.7.1\bin\gradle.bat"
(Get-Process -Id $PID).PriorityClass = "BelowNormal"   # child processes inherit it
# The polish library (Rust) first: Gradle packs whatever is in myna\src\main\jniLibs. Without Rust on this PC
# the app still builds, just without the polish step.
if (Get-Command cargo -ErrorAction SilentlyContinue) {
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $root "myna\polish\build.ps1")
    if ($LASTEXITCODE -ne 0) {
        # Say so in build.log too: it would otherwise still end with the last run's "build exit 0".
        "polish library failed to build: see myna\polish\build.log`r`nbuild exit 1" | Set-Content (Join-Path $root "build.log")
        exit 1
    }
}
Set-Location $root
& $gradle @args --console=plain *> (Join-Path $root "build.log")
"build exit $LASTEXITCODE" | Add-Content (Join-Path $root "build.log")
exit $LASTEXITCODE
