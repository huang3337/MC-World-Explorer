# 代码审查：LwjglViewerWindow.java

- **审查日期**：2026-12-04
- **审查工具**：Gemini
- **审查范围**：LWJGL 三维视口窗口生命周期、跨线程命令投递与重定位状态唤醒同步
- **问题总数**：1 个（🔴 0 / 🟠 1 / 🟡 0 / 🟢 0）

### ISSUE-LWJWIN-001：`wakeOwnerLoop()` 跨线程无锁访问非 `volatile` 状态并调用 `glfwPostEmptyEvent()` 存在竞态风险

- **严重程度**：🟠 高
- **类别**：资源管理 / 安全性
- **文件**：`app/src/main/java/com/mcworldexplorer/viewer/lwjgl/LwjglViewerWindow.java`
- **行号**：88–90、138–142、399–442（审查时快照）
- **状态**：已修复

**问题描述**：
外部线程（JavaFX 主线程或预览协调器后台线程）调用 `clear()`、`updateRelocateStatus(...)`、`updateProfile(...)` 等方法时会触发 `wakeOwnerLoop()`，无锁读取非 `volatile` 字段 `glfwInitialized` 与 `window` 并调用 `glfwPostEmptyEvent()`；与此同时，`ownerThread` 可能正在执行 `destroyWindow()` 或 `terminateGlfw()`。

**当前代码**（审查时快照）：
```java
private void wakeOwnerLoop() {
    if (glfwInitialized && window != 0) {
        org.lwjgl.glfw.GLFW.glfwPostEmptyEvent();
    }
}
```

**问题分析**：
1. `glfwInitialized` 与 `window` 均为非 `volatile` 普通字段，跨线程读取缺少内存可见性保证。
2. 当外部线程通过条件判断后、`glfwPostEmptyEvent()` 调用前，`ownerThread` 可能已经完成 `glfwDestroyWindow(window)` 甚至 `glfwTerminate()`，导致原生层在 GLFW 已终止状态下收到 `glfwPostEmptyEvent()`，存在未定义行为或原生崩溃风险。
3. 此外，`show(...)` 与 `close()` 向 `commands` 队列投递指令时未调用 `wakeOwnerLoop()`，当窗口处于空闲 `glfwWaitEventsTimeout` 等待时可能出现最长 50ms 唤醒延迟。

**建议修改**：
引入专门的轻量级锁对象 `glfwWakeLock` 与受保护布尔状态 `glfwWakeable`：仅在 `createWindow(...)` 完成显示聚焦后在锁内置为 `true`，在 `destroyWindow()` 与 `terminateGlfw()` 开头于锁内置为 `false`；`wakeOwnerLoop()` 在同一把锁内检查 `glfwWakeable` 并执行 `glfwPostEmptyEvent()`，同时在 `show(...)` 和 `close()` 入队后补充调用 `wakeOwnerLoop()`。

**影响范围**：
三维预览窗口打开、切换场景、重定位状态更新与关闭退出时的跨线程安全性与响应性。

- **解决日期**：2026-12-04
- **实际修改**：在 `LwjglViewerWindow.java` 新增 `glfwWakeLock` 与 `glfwWakeable` 字段；在 `createWindow(...)` 尾部加锁置 `glfwWakeable = true`，在 `destroyWindow()` 与 `terminateGlfw()` 开始前置 `glfwWakeable = false`，在 `wakeOwnerLoop()` 锁内判断 `glfwWakeable` 后调用 `glfwPostEmptyEvent()`，并在 `show(...)`、`close()` 投递命令后调用 `wakeOwnerLoop()`。
- **验证证据**：`:mc-world-explorer-app:test` 全量通过。
