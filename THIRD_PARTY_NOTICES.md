# 第三方项目与许可证说明

> 更新：2026-12-23
> 本仓库现已包含移植自 ALAS（AzurLaneAutoScript）的识别/任务逻辑（Kotlin 实现）与裁剪模板资产（按钮目录 JSON 与 `cn/` 下模板图）；以下记录为运行时依赖、移植来源与合规约束。

## 1. 运行时依赖

| 组件 | 版本 | 许可证 | 用法 |
|---|---|---|---|
| AndroidX Core KTX | 1.15.0 | Apache-2.0 | Android 基础扩展 |
| AndroidX Activity Compose | 1.9.3 | Apache-2.0 | Compose 宿主 Activity |
| AndroidX Lifecycle | 2.8.7 | Apache-2.0 | ViewModel 与生命周期状态收集 |
| Jetpack Compose BOM / UI / Material3 | 2024.12.01 | Apache-2.0 | UI |
| Kotlin & kotlinx.coroutines | 2.0.21 / 1.9.0 | Apache-2.0 | 语言与异步 |
| kotlinx.serialization | 1.7.3 | Apache-2.0 | 配置/能力模型序列化能力 |
| Shizuku API / Provider | 13.1.5 | MIT | Shizuku binder 与权限桥 |
| ML Kit text-recognition-chinese | 16.0.1 | 以 Google 官方条款为准（ML Kit Terms / Google APIs ToS） | 离线中文 OCR（仅在设备端识别） |
| JUnit | 4.13.2 | EPL-1.0 | 单元测试（仅测试期） |

构建时会由 Gradle 自动收集各依赖的许可证文件；发布 APK 前应保留所需的 NOTICE / 许可证文本。

## 2. 架构参考项目

| 项目 | 链接 | 许可证 | 用途与边界 |
|---|---|---|---|
| AzurLaneAutoScript（ALAS） | https://github.com/LmeSzinc/AzurLaneAutoScript | GPL-3.0（以仓库 LICENSE 为准） | 任务体系、调度、识别按钮流与游戏知识参考；本仓库含其移植的 Kotlin 实现与裁剪模板资产（清单见 §3） |
| ALAS-AOS | https://github.com/Shinarin/ALAS-AOS | AGPL-3.0 | Android 虚拟屏 + Shizuku 特权进程实现分析；仅参考公开文档与架构，未复制代码；下载参考文件已移除 |
| MaaFwApp / MaaFramework | https://github.com/Aliothmoon/MaaFwApp · https://github.com/MaaXYZ/MaaFramework | AGPL-3.0 / 以仓库为准 | 虚拟屏、Shizuku、动作与识别解耦思路参考；未复制代码 |
| Shizuku | https://github.com/RikkaApps/Shizuku | Apache-2.0 / API MIT | 授权与特权桥运行时 |

## 3. ALAS 移植内容清单

以下内容从上游 ALAS 仓库移植/裁剪而来，受 GPL-3.0 约束：

- **移植包**：`com.alsamobile.alas.**`（`app/src/main/java/com/alsamobile/alas/`），含公共契约（`api`）、识别核心（`core`：颜色/模板匹配、按钮目录、OCR、设备控制）与任务调度引擎（`engine`：任务顺序调度、取消、状态与日志）。
- **资产**：`app/src/main/assets/alas/**`
  - `buttons_cn.json`：按钮目录（名称、区域、期望颜色、点击区域、模板路径）；
  - `cn/` 下 376 个按 area 预先裁剪的模板图（`commission/ daily/ dorm/ exercise/ handler/ research/ reward/ ui/ ui_white/` 子目录）。
- **来源仓库与版本**：https://github.com/LmeSzinc/AzurLaneAutoScript ，commit `7d6a415e3ef5ed049fd7024311c16158fcd2af28`（以仓库 `LICENSE` 文件为准，该 LICENSE 为 GNU GPL v3，29 June 2007）。

### 合规义务

1. 对外分发包含上述移植内容的衍生作品时，须按 **GPL-3.0** 公开对应的衍生源码（包括本项目对 ALAS 逻辑的移植与修改部分）。
2. 保留原许可证与版权声明；在发布页与文档中注明来源仓库、commit 以及本项目所做的修改。
3. 不得把 GPL 代码复制后仅修改名称或闭源分发；若引入新的受版权保护资产，须先核实其许可证兼容性。

## 4. 后续引入组件的许可证提示

计划但尚未引入：

| 组件 | 预期用途 | 许可证 |
|---|---|---|
| OpenCV | 模板匹配、透视变换、图像处理 | Apache-2.0 |
| Room / SQLite | 本地配置与任务历史 | Apache-2.0 |
| Accessible / 厂商 SDK 等 | 按需评估 | 以实际来源为准 |

## 5. 合规规则

1. 若直接复用、修改或分发 ALAS / ALAS-AOS / MaaFwApp 的代码、截图模板、OCR 模型或其他受版权保护资产，必须：
   - 保留原许可证与版权声明；
   - 按对应许可证公开本项目的衍生源码（ALAS 部分为 GPL-3.0；ALAS-AOS / MaaFwApp 部分为 AGPL-3.0）；
   - 在发布页与文档中明确来源与修改说明。
2. 不得把 GPL/AGPL 代码复制后仅修改名称或闭源分发。
3. 本项目的最终许可证由用户确认；在未决定前，不把项目宣称为可闭源分发。
4. 游戏自动化可能违反游戏运营方用户协议并触发风控；许可证合规不能替代对游戏条款与账号风险的评估。
