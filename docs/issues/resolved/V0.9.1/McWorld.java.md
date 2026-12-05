# 代码审查：McWorld.java

- **审查日期**：2026-12-05
- **审查工具**：Gemini
- **审查范围**：存档只读门面、`exportScene(...)` 多粒度分发路由与 `exportGltfStreaming(...)` 流式世界资源加载流程
- **问题总数**：1 个（🔴 0 / 🟠 0 / 🟡 1 / 🟢 0）

### ISSUE-MCWORLD-002：`exportScene` 存在不可达的 glTF 分支死代码且 `exportGltfStreaming` 重复实现资源加载

- **严重程度**：🟡 中
- **类别**：代码质量 / 模块耦合
- **文件**：`sdk/src/main/java/com/mcworldexplorer/sdk/McWorld.java`
- **行号**：349–405、437–540（审查时快照）
- **状态**：已修复

**问题描述**：
1. 在 `exportScene(...)` 中，前方 `if (exporter instanceof GltfSceneExporter gltfExporter)` 已通过覆盖全部 `ExportGranularity` 枚举的 `switch` 表达式提前返回，后方第 394–403 行仍保留第二个不可达的 `if (exporter instanceof GltfSceneExporter gltfExporter)` 死代码分支。
2. `exportGltfStreaming(...)` 手工重复实现了打开 `InstanceResourceSource`、`VoxelAreaLoader`、`BlockTextureSet`、计算选区锚点及记录资源归档警告的整套样板流程，与已抽取的包内加载器 `GltfWorldSource` 逻辑重复。

**当前代码**（审查时快照）：
```java
        VoxelSceneSnapshot snapshot = buildSceneInternal(effectiveRequest, progress);
        if (exporter instanceof WavefrontObjExporter objExporter) {
            return objExporter.exportWithContext(
                    snapshot,
                    outputDirectory,
                    baseName,
                    effectiveOptions,
                    effectiveRequest.cancellation(),
                    progress,
                    worldContext);
        }
        if (exporter instanceof GltfSceneExporter gltfExporter) {
            return gltfExporter.exportWithContext(
                    snapshot,
                    outputDirectory,
                    baseName,
                    effectiveOptions,
                    effectiveRequest.cancellation(),
                    progress,
                    worldContext);
        }
```

**问题分析**：
不可达死代码分支会误导后续维护者对 `GltfSceneExporter` 调用路径的判断；重复的归档打开与资源加载代码使三路 glTF 导出在进度通知、取消检查或资源校验调整时容易出现行为漂移。

**建议修改**：
移除 `exportScene(...)` 中的不可达 `GltfSceneExporter` 分支，并让 `exportGltfStreaming(...)` 统一委托 `GltfWorldSource.open(...)` 与 `recordArchiveWarnings(...)`。

**影响范围**：
`McWorld` 全部 glTF 2.0 导出路径的可维护性与资源加载一致性。

- **解决日期**：2026-12-05
- **实际修改**：移除 `McWorld.exportScene(...)` 中第二个 `GltfSceneExporter` 死分支，并将 `exportGltfStreaming(...)` 重构为复用 `GltfWorldSource.open(...)` 与 `worldSource.recordArchiveWarnings(code -> session.addWarning(code, 1L))`。
- **验证证据**：`GltfStreamingExportTest`、`GltfBlockSplitExportTest`、`GltfInstancedExportTest` 与全套 `:mc-world-explorer-sdk:test` 全部通过。
