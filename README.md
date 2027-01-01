# 困困搬运助手 v2.0（Kyant0/AndroidLiquidGlass 液态玻璃版）

已迁移为 **Gradle + Kotlin + Jetpack Compose** 工程，直接接入 [`io.github.kyant0:backdrop:2.0.2`](https://github.com/Kyant0/AndroidLiquidGlass)，实现真实背景采样、饱和度增强（`vibrancy()`）、实时模糊（`blur()`）与边缘透镜折射（`lens()`）。

## 构建方式

1. 用 **Android Studio（Meerkat / 2024.3+ 或更高）** 打开本目录。
2. 等待 Gradle Sync 拉取 `io.github.kyant0:backdrop:2.0.2` 与 Jetpack Compose 依赖。
3. 点击 Run 或在终端执行 `./gradlew assembleDebug` 即可生成 APK（产物位于 `app/build/outputs/apk/debug/`）。

## 系统要求

- `minSdk = 26`（Android 8.0+ 可安装运行）
- **Android 12（API 31+）**：支持 `RenderEffect` 实时背景模糊
- **Android 13（API 33+）**：支持 `RuntimeShader` 边缘透镜折射与色散

## 功能保留

- 已集成「困困搬运助手」Logo 与全套桌面图标。
- 已解锁截图/录屏，默认隐藏手机号与密码，支持单个切换和右上角一键切换，且日志中自动脱敏手机号。
- 完整保留 `Api.java` / `Pipeline.java` / `Db.java` / `CrawlerService.java` 的全部修复：分片上传、多条连续发布、软天空站内实时查重防误判。
