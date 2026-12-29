# Local Windows packaging entry for this checkout only.
# Does not modify user/machine PATH or other projects. Contains no secrets.
$ErrorActionPreference = 'Stop'
$Project = Split-Path -Parent $PSScriptRoot
if (-not (Test-Path (Join-Path $Project 'pubspec.yaml'))) {
  $Project = 'C:\Users\LiunianSauce\Downloads\parallel_space_v1.3.43_source\parallel_space-1.3.43'
}
$Flutter = 'D:\sdk\flutter-3.47.8\bin\flutter.bat'
$JavaHome = 'C:\Program Files\Microsoft\jdk-17.0.19.10-hotspot'
$AndroidSdk = 'C:\Users\LiunianSauce\Desktop\appphpstart\timetable-importer\android-sdk'

$env:JAVA_HOME = $JavaHome
$env:ANDROID_HOME = $AndroidSdk
$env:ANDROID_SDK_ROOT = $AndroidSdk
$env:Path = "$JavaHome\bin;D:\sdk\flutter-3.47.8\bin;" + $env:Path

Set-Location $Project
Write-Host "Project: $Project"
Write-Host "Flutter: $Flutter"
& $Flutter --version
if ($LASTEXITCODE -ne 0) { throw "flutter --version failed" }
& $Flutter pub get
if ($LASTEXITCODE -ne 0) { throw "flutter pub get failed" }
& $Flutter analyze
if ($LASTEXITCODE -ne 0) { throw "flutter analyze failed" }
& $Flutter test
if ($LASTEXITCODE -ne 0) { throw "flutter test failed" }
& $Flutter build apk --release --split-per-abi
if ($LASTEXITCODE -ne 0) { throw "flutter build failed" }
Write-Host "Build finished. APKs under build\app\outputs\flutter-apk\"
