# ALSA Mobile

在 Android 手机 / 模拟器上运行 [AzurLaneAutoScript (ALAS)](https://github.com/LmeSzinc/AzurLaneAutoScript) 的原生外壳：Kotlin + Jetpack Compose 应用 + Shizuku 特权进程 + proot 运行完整 ALAS 环境，用虚拟屏在后台自动挂机《碧蓝航线》。

> 工程基于 [MaaFwApp](https://github.com/Aliothmoon/MaaFwApp) 改造，运行时形态参考 [ALAS-AOS](https://github.com/Shinarin/ALAS-AOS)。

## 功能特性

- **挂机页**：虚拟屏实时预览（1280×720）、当前任务、石油 / 物资 / 钻石的当前值及本次启动以来的变动（红=减少，绿=增加）、战斗场次与任务计数，一键开启 / 停止 / 继续挂机。
- **ALAS 控制台**：WebUI 竖屏适配，任务子项在原位手风琴展开、不跳转；「设置 → 关于」附相关开源项目地址。
- **任务体系**：沿用上游 ALAS 的任务与配置（日常、委托、科研、活动图刷图等），并新增「储藏室石油管理」：可设定石油阈值（低于阈值不提取）与单次提取量（2000）。
- **任务优先级**：大世界「每月开荒 / 侵蚀 1 练级 / 短猫相接」以及配置为无限出击（出击次数 0 = 不限制）的战斗任务（活动图、主线、大型作战等）属于无限任务，优先级降到最低：任何其他到期任务先做，运行中也会被新到期的任务打断，只在空档时继续。
- **战斗自动编队**：困难图刷图支持跨队配队 + 战斗配队；出现低心情提示或心情不足以打下一张图时，自动换到另一队并点击游戏内「推荐」，原队待机休息。
- **双日志**：ALAS 日志与挂载器日志分开记录，支持查看与导出。
- **应用内检查更新**：「设置 → 关于」可检查新版本，按设备 ABI 自动选包下载安装；查询与下载先走 GitHub 官方，失败自动回退 gh 镜像源（gh-proxy / ghfast / ghproxy.net / hk.gh-proxy 等），下载中断后换源带 Range 续传。
- **性能优化**：x86_64 帧转换使用 SSSE3 SIMD、原生 OCR 加速库、桥接协议缓冲读写 + TCP_NODELAY。

## 下载安装

1. 前往本仓库的 [Releases](https://github.com/jadbumw/ALSA-Mobile/releases) 页面，按设备架构下载对应的 APK：
   - 安卓手机（64 位 arm64）：`ALAS-Mobile-<版本>-arm64-v8a.apk`
   - x86_64 安卓模拟器（已在 MuMu 模拟器验证）：`ALAS-Mobile-<版本>-x86_64.apk`
2. 安装后安装、启动 [Shizuku](https://github.com/RikkaApps/Shizuku)（root 方式启动），在应用内完成授权。
3. 首次启动会自动解压内置的 Linux rootfs 环境并部署 ALAS，请预留约 **2 GB** 存储空间。

| 项 | 说明 |
|---|---|
| 系统 | Android 9+（API 28+，仅 64 位）；x86_64 包已在 MuMu 模拟器（Android 15）验证 |
| 特权 | Shizuku（root 启动） |
| 游戏 | 《碧蓝航线》`com.bilibili.azurlane` |
| APK 架构 | arm64-v8a（手机）/ x86_64（模拟器），按架构分别出包 |

> `arm64-v8a` 包使用上游 ALAS-AOS 的 arm64 rootfs，已完成打包与安装兼容性校验（minSdk 28 / arm64-v8a native-code），尚未在 arm64 真机上完成完整挂机验证；如遇问题请带日志反馈。

## 从源码构建

`app/src/main/jniLibs`（原生桥接库 `libbridge.so` / `liblauncher.so`）、`app/src/main/prootLibs`（proot 运行库）以及 `BUILD_MANIFEST` 均已包含在仓库中，可直接参与打包（无需本机 NDK）。

由于 GitHub 单文件 100 MB 限制，`rootfs.tar.xz`（约 300 MB）通过 **Releases 附件**分发，不直接存放在 git 仓库中：

1. 按目标 ABI 从对应 Release 下载 `rootfs-<abi>.tar.xz`（`rootfs-arm64-v8a.tar.xz` 或 `rootfs-x86_64.tar.xz`），重命名为 `rootfs.tar.xz` 并放到：
   `app/src/main/assets/rootfs/<abi>/rootfs.tar.xz`
   （同目录下的 `BUILD_MANIFEST` 已在仓库中，保持不动即可。）
2. 准备 JDK 21 与 Android SDK，执行构建：

```powershell
$env:ANDROID_HOME = '<你的 Android SDK 路径>'
$env:ANDROID_SDK_ROOT = '<你的 Android SDK 路径>'
$env:JAVA_HOME = '<你的 JDK 21 路径>'
.\gradlew.bat :app:assembleDebug --no-daemon --console=plain
```

- 产物路径：`app/build/outputs/apk/debug/app-debug.apk`。
- 版本号由 git 生成：`versionCode` = 提交数，`versionName` = `git describe --tags`（在发布 tag 上时就是 tag 名）。
- 发货 ABI 为 `arm64-v8a` 与 `x86_64`（见 `build-logic` 中的 `SHIPPED_ABIS`），发布包按架构分别打包（见 Releases 的命名）。
- 只构单个 ABI 时可在 `local.properties` 写 `build.debugAbi=arm64-v8a`（或 `x86_64`）；若本机只放了一个 ABI 的 rootfs，打出的 APK 只含该架构内容，直接分享给对应架构设备即可。若两个 ABI 的 rootfs 都在，需出包后剔除另一个 ABI 的 rootfs 再对齐签名。

## 目录结构

| 路径 | 内容 |
|---|---|
| `app/` | Android 主模块（Kotlin / Compose，包名 `com.alsamobile`） |
| `app/src/main/assets/alas/` | 运行时打包的 ALAS 补丁、overlay、移动端样式与原生 OCR 库 |
| `app/src/main/jniLibs/` | 桥接与启动器原生库（`libbridge.so`、`liblauncher.so`） |
| `app/src/main/prootLibs/` | proot 运行库与 busybox |
| `build-logic/` | Gradle 构建约定插件（ABI 过滤、版本号、签名配置等） |
| `hidden-api/`、`annotation-api/`、`ksp-processor/` | 编译期依赖的注解与 KSP 代码生成模块 |

## 许可与致谢

- 本项目基于 [MaaFwApp](https://github.com/Aliothmoon/MaaFwApp)（AGPL-3.0）改造，仓库根目录 `LICENSE` 为 AGPL-3.0。
- 包含移植 / 裁剪自 [AzurLaneAutoScript](https://github.com/LmeSzinc/AzurLaneAutoScript)（GPL-3.0，commit `7d6a415e3ef5ed049fd7024311c16158fcd2af28`）的任务逻辑与模板资产。
- 其他依赖与参考项目：[ALAS-AOS](https://github.com/Shinarin/ALAS-AOS)、[MaaFramework](https://github.com/MaaXYZ/MaaFramework)、[Shizuku](https://github.com/RikkaApps/Shizuku)。
- 详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

> 游戏自动化可能违反游戏运营方用户协议并带来账号风险，请自行评估。
