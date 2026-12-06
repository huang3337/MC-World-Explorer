# 文档目录

从使用问题进入对应说明，或展开开发、版本和决策分类。**[CURRENT](progress/CURRENT.md) 是现行代码版本、发布状态、验证结论及下一步的唯一记录入口**；其他文档不复制动态状态。

<details>
<summary><strong>使用与排查</strong></summary>

| 文档 | 用途 |
|---|---|
| [项目首页](../README.md) | 下载、快速开始与基本操作 |
| [常见问题](FAQ.md) | 版本安排和使用行为；历史说明以文中适用版本为准 |
| [资源解析范围](MODEL_PROTOCOL_CAPABILITIES.md) | 当前本体支持什么、哪些内容可能降级 |
| [未解析内容诊断](MODEL_GAP_TRIAGE.md) | 从方块 ID、原因和资源来源定位问题 |
| [方块颜色规则](方块颜色规则.md) | 颜色与简化显示规则，区分实际纹理染色和替代外观 |

</details>

<details>
<summary><strong>开发与扩展</strong></summary>

| 文档 | 用途 |
|---|---|
| [SDK 使用指南](SDK_GUIDE.md) | 无 UI 核心库 `:mc-world-explorer-sdk` 的引入方式、glTF 2.0（`.glb` / `.gltf`）/ OBJ 三维导出与二维 PNG 导出示例 |
| [插件开发说明](PLUGIN_DEVELOPMENT.md) | [可直接发给 Agent 的扩展构建提示词](PLUGIN_DEVELOPMENT.md#agent-prompt)、core.1 接口、编译示例和安装验证 |
| [界面设计规范](UI_DESIGN_GUIDE.md) | 主界面与资源、诊断、插件分区约定 |
| [构建与发布准备](RELEASING.md) | 可复用的 Windows 打包方式与发布前核对 |
| [项目上下文](../PROJECT_CONTEXT.md) | 接手时核对项目架构、状态与约束 |
| [项目路线](../PROJECT_ROADMAP.md) | 产品方向与功能范围 |
| [项目结构](../PROJECT_STRUCTURE.md) | 正式源码、资源、测试与工具的目录说明 |

从源码运行需要 JDK 21。在项目根目录执行：

```powershell
.\run-app.bat
```

Windows 下也可双击根目录的 `run-app.bat`。启动器默认使用本机已有的 Gradle 依赖。首次使用需要下载 Gradle，缺少项目依赖时可在提示处按 Y 联网重试，或直接运行 `.\run-app.bat --online`。批处理在 `build/windows-client/` 准备独立客户端，让 Windows 的显卡偏好只关联本项目。配置和缓存仍位于项目根目录。[渲染与重启设置](FAQ.md#render-settings)

JAR、SDK 构件与 Gradle 测试结果位于 `build/core-0.9.2/`，应用与 SDK 版本以构建元数据为准。本体不会构建或预装专用 Mod 插件，也不恢复旧探索版本的专用插件生成器。无 UI 开发者 SDK 用法见 [SDK 使用指南](SDK_GUIDE.md)，插件编译与接口限制见上方开发说明。

</details>

<details>
<summary><strong>版本进度 · 由新到旧</strong></summary>

[当前进度](progress/CURRENT.md)记录接续位置，[版本进度目录](progress/README.md)汇总各阶段。各版功能与限制见 [0.9.2 版本说明](releases/V0.9.2.md)、[0.8.1 版本说明](releases/V0.8.1.md)、[0.7.9 版本说明](releases/V0.7.9.md)、[0.7.5 版本说明](releases/V0.7.5.md)与 [0.7.4 版本说明](releases/V0.7.4.md)。

| 版本 | 记录 |
|---|---|
| [V0.9.2](progress/V0.9.2.md) | 方块级精确三维 AABB 裁剪与静态自发光 / 增强 PBR 材质导出 |
| [V0.9.1](progress/V0.9.1.md) | Blender 友好按方块/按类型拆分导出与 Y 轴高度裁剪 |
| [V0.9.0](progress/V0.9.0.md) | 可复用三维资产导出闭环（glTF 2.0 / 实例化 / 视口重定位） |
| [V0.8.2](progress/V0.8.2.md) | 历史遗留收口、1.13–1.19.4 默认状态补全与导出公共抽象层 |
| [V0.8.1](progress/V0.8.1.md) | 物理双模块拆分（SDK + App）与无 UI 开发者 SDK（关联 Issue #1） |
| [V0.8.0](progress/V0.8.0.md) | GPU 顶点群系着色与双层共面遮罩合成管线升级 |
| [V0.7.9](progress/V0.7.9.md) | 国内镜像双源检查更新、软件内模态遮罩与旧版数据导入 |
| [V0.7.8](progress/V0.7.8.md) | 1.8–1.12.2 JSON/Forge V1 与 1.6.1–1.7.10 平面纹理三维适配 |
| [V0.7.7](progress/V0.7.7.md) | 1.13–1.21.x 客户端准入、旧版群系解码与原版世界着色回退 |
| [V0.7.6](progress/V0.7.6.md) | 预扁平化存档兼容、Forge 数字 ID 还原与传统维度发现 |
| [V0.7.5](progress/V0.7.5.md) | 地图工具、模型解析、统一设置与三维遮挡的分期验证 |
| [V0.7.4](progress/V0.7.4.md) | 纯本体通用解析、三维交互与本期收尾 |
| [V0.7.3](progress/V0.7.3.md) | 实例资源接入与通用模型解析 |
| [V0.7.2](progress/V0.7.2.md) | 资源驱动的完整与非完整方块 |
| [V0.7.1](progress/V0.7.1.md) | 三维视觉资源基础 |
| [V0.7](progress/V0.7.md) | 地图浏览工作区与界面层级 |
| [V0.6](progress/V0.6.md) | 小范围三维预览，发布版本为 V0.6.0 |
| [V0.5](progress/V0.5.md) | 三维数据与渲染基础，内部开发阶段 |
| [V0.4](progress/V0.4.md) | 三维技术验证，内部开发阶段 |
| [V0.3.1](progress/V0.3.1.md) | 发布前完善 |
| [V0.3](progress/V0.3.md) | 交互地图浏览器 |
| [V0.2.1](progress/V0.2.1.md) | 多维度预览与洞穴分层 |
| [V0.2](progress/V0.2.md) | 世界缩略图 |
| [V0.1.1](progress/V0.1.1.md) | 质量与存档兼容性加固 |
| [V0.1](progress/V0.1.md) | 存档管理器 |

[后续版本范围](progress/DEFERRED_WORK.md)用于后续立项，不是本期执行任务，也不表示相关实现随当前源码交付。

</details>

<details>
<summary><strong>设计决策</strong></summary>

[决策目录](decisions/README.md)按编号从新到旧整理。当前范围首先核对 [DECISION-025：物理双模块拆分与无 UI SDK](decisions/DECISION-025.md) 与 [DECISION-024：纯本体交付边界](decisions/DECISION-024.md)，受限数据读取还需结合 DECISION-019、020、022。旧决策说明当时取舍，不能越过当前计划恢复已退出交付的探索路线。

</details>

<details>
<summary><strong>审查与维护</strong></summary>

- [审查记录规范](issues/README.md)：问题格式、状态与归档规则。
- [审查编号索引](issues/ISSUE_INDEX.md)：按文件查编号与记录。
- [已解决记录目录](issues/resolved/)：按版本查看历史审查；不在此逐一展开文件清单。

自动测试、真实存档、原生界面和性能实测分别记录。条件跳过不计通过，历史测试数量不能代替当前功能覆盖。

</details>
