# SPDX-License-Identifier: GPL-3.0-only
# Builds the polish library for the phone (arm64) and the emulator (x86_64) and puts it where Gradle packs it:
#   myna\src\main\jniLibs\<abi>\libmynapolish.so
#
#   powershell -ExecutionPolicy Bypass -File build.ps1
#
# Needs Rust with the Android targets (rustup target add aarch64-linux-android x86_64-linux-android) and the
# NDK the app uses. Log: build.log (UTF-8). Git Bash puts its own link.exe ahead of Microsoft's, which breaks
# the build scripts Cargo compiles for this PC, so Git's folders are taken off the PATH.
$root = $PSScriptRoot
$ndk = Join-Path $env:LOCALAPPDATA "Android\Sdk\ndk\27.1.12297006\toolchains\llvm\prebuilt\windows-x86_64\bin"
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = Join-Path $ndk "aarch64-linux-android28-clang.cmd"
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER = Join-Path $ndk "x86_64-linux-android28-clang.cmd"
# Android 15 phones may use 16 KB memory pages.
$env:RUSTFLAGS = "-C link-arg=-Wl,-z,max-page-size=16384"
$clean = ($env:PATH -split ";") | Where-Object { $_ -and $_ -notmatch "\\Git\\(usr|mingw64)\\bin" -and $_ -notmatch "^/|\\MinGW\\" }
$env:PATH = $clean -join ";"
(Get-Process -Id $PID).PriorityClass = "BelowNormal"
Set-Location $root
$log = Join-Path $root "build.log"
"" | Set-Content -Encoding utf8 $log
$failed = 0
foreach ($pair in @(@("aarch64-linux-android", "arm64-v8a"), @("x86_64-linux-android", "x86_64"))) {
    cmd /c "cargo build --release --target $($pair[0]) >> `"$log`" 2>&1"
    if ($LASTEXITCODE -ne 0) { $failed = 1; continue }
    $out = Join-Path $root "..\src\main\jniLibs\$($pair[1])"
    New-Item -ItemType Directory -Force $out | Out-Null
    Copy-Item (Join-Path $root "target\$($pair[0])\release\libmynapolish.so") $out -Force
}
"build exit $failed" | Add-Content -Encoding utf8 $log
exit $failed
