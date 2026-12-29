# Alter Ego — Windows 本机打包说明（无密钥）

本文件只记录本机路径和打包入口，不含签名密码或其他密钥。

## 本机工具

- Flutter 3.47.8（官方 Windows 包，已校验 SHA-256）：`D:\sdk\flutter-3.47.8`
- JDK：`C:\Program Files\Microsoft\jdk-17.0.19.10-hotspot`
- Android SDK（复用已有项目 SDK，仅追加缺件）：`C:\Users\LiunianSauce\Desktop\appphpstart\timetable-importer\android-sdk`
- 项目：`C:\Users\LiunianSauce\Downloads\parallel_space_v1.3.43_source\parallel_space-1.3.43`

未改系统或用户 PATH，也未改其他项目的配置。

## 签名

Release 使用项目内 `android\debug.keystore`（与已发布 1.3.43 同一张历史 debug 证书）。  
不会替换 `%USERPROFILE%\.android\debug.keystore`。

配置备份：

- `android\app\build.gradle.kts.bak-20261125-signing`
- `android\local.properties.bak-20261125`

## 打包

在项目根目录执行（只影响当前终端环境）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build-release-arm64.ps1
```

或手动：

```text
flutter build apk --release --split-per-abi
```

产物通常在 `build\app\outputs\flutter-apk\app-arm64-v8a-release.apk`。
