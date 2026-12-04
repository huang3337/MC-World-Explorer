package com.mcworldexplorer.viewer.lwjgl;

import com.mcworldexplorer.viewer.ViewerPerformanceProfile;
import com.mcworldexplorer.viewer.ViewerRelocateListener;
import com.mcworldexplorer.viewer.ViewerWindow;
import com.mcworldexplorer.viewer.ViewerWindowContent;
import com.mcworldexplorer.voxel.data.ChunkRectangle;
import com.mcworldexplorer.voxel.render.lwjgl.LwjglSceneRenderer;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.windows.WindowsLibrary;

import java.nio.IntBuffer;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.lwjgl.glfw.Callbacks.glfwFreeCallbacks;
import static org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MAJOR;
import static org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MINOR;
import static org.lwjgl.glfw.GLFW.GLFW_FALSE;
import static org.lwjgl.glfw.GLFW.GLFW_OPENGL_CORE_PROFILE;
import static org.lwjgl.glfw.GLFW.GLFW_OPENGL_FORWARD_COMPAT;
import static org.lwjgl.glfw.GLFW.GLFW_OPENGL_PROFILE;
import static org.lwjgl.glfw.GLFW.GLFW_RESIZABLE;
import static org.lwjgl.glfw.GLFW.GLFW_TRUE;
import static org.lwjgl.glfw.GLFW.GLFW_VISIBLE;
import static org.lwjgl.glfw.GLFW.glfwCreateWindow;
import static org.lwjgl.glfw.GLFW.glfwDefaultWindowHints;
import static org.lwjgl.glfw.GLFW.glfwDestroyWindow;
import static org.lwjgl.glfw.GLFW.glfwFocusWindow;
import static org.lwjgl.glfw.GLFW.glfwGetFramebufferSize;
import static org.lwjgl.glfw.GLFW.glfwInit;
import static org.lwjgl.glfw.GLFW.glfwMakeContextCurrent;
import static org.lwjgl.glfw.GLFW.glfwPollEvents;
import static org.lwjgl.glfw.GLFW.glfwSetWindowTitle;
import static org.lwjgl.glfw.GLFW.glfwSetErrorCallback;
import static org.lwjgl.glfw.GLFW.glfwShowWindow;
import static org.lwjgl.glfw.GLFW.glfwSwapBuffers;
import static org.lwjgl.glfw.GLFW.glfwSwapInterval;
import static org.lwjgl.glfw.GLFW.glfwTerminate;
import static org.lwjgl.glfw.GLFW.glfwWindowHint;
import static org.lwjgl.glfw.GLFW.glfwWindowShouldClose;
import static org.lwjgl.opengl.GL11.GL_BACK;
import static org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11.GL_CULL_FACE;
import static org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11.glClear;
import static org.lwjgl.opengl.GL11.glClearColor;
import static org.lwjgl.opengl.GL11.glCullFace;
import static org.lwjgl.opengl.GL11.glEnable;
import static org.lwjgl.opengl.GL11.glViewport;

public final class LwjglViewerWindow implements ViewerWindow {
    private static volatile String lastDevice = "尚未打开三维窗口";

    public static String lastDevice() { return lastDevice; }
    private static final int DEFAULT_WIDTH = 1280;
    private static final int DEFAULT_HEIGHT = 800;

    private final BlockingQueue<Command> commands = new LinkedBlockingQueue<>();
    private final AtomicBoolean closeRequested = new AtomicBoolean();
    private final Object glfwWakeLock = new Object();
    private final Thread ownerThread;

    private GLFWErrorCallback errorCallback;
    private LwjglSceneRenderer renderer;
    private GlfwViewerOrbitController controller;
    private ViewerNavigationOverlay overlay;
    private ViewerNavigationOverlay targetOverlay;
    private ViewerRelocateOverlay relocateOverlay;
    private ViewerRelocateState relocateState;
    private volatile ViewerRelocateListener relocateListener = ViewerRelocateListener.NONE;
    private ViewerTargetOutline targetOutline;
    private com.mcworldexplorer.voxel.mesh.MeshBounds targetBounds;
    private long targetAnchorX, targetAnchorZ;
    private com.mcworldexplorer.voxel.mesh.VoxelTargetIndex targets;
    private long lastTargetNanos;
    private com.mcworldexplorer.voxel.mesh.VoxelTargetIndex.Query previousTarget;
    private java.util.List<String> targetLines = java.util.List.of();
    private ViewerLoadedArea loadedArea;
    private long lastFrameNanos;
    private DrawState lastDraw;
    private ViewerOrbitCameraState.CameraPose lastTargetPose;
    private long window;
    private boolean glfwInitialized;
    private boolean glfwWakeable;
    private boolean capabilitiesCreated;

    public LwjglViewerWindow() {
        ownerThread = new Thread(this::runLoop, "lwjgl-viewer-window");
        ownerThread.setDaemon(true);
        ownerThread.start();
    }

    @Override
    public void show(ViewerWindowContent content, Completion completion) {
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(completion, "completion");
        if (closeRequested.get()) {
            completion.onFailed(new IllegalStateException("viewer window is closed"));
            return;
        }
        commands.offer(new ShowCommand(content, completion));
        wakeOwnerLoop();
    }

    @Override
    public void clear() {
        if (!closeRequested.get()) {
            commands.offer(ClearCommand.INSTANCE);
            wakeOwnerLoop();
        }
    }

    @Override
    public void setRelocateListener(ViewerRelocateListener listener) {
        this.relocateListener = listener == null ? ViewerRelocateListener.NONE : listener;
    }

    @Override
    public void updateRelocateStatus(boolean loading, String statusText) {
        if (!closeRequested.get()) {
            commands.offer(new StatusCommand(loading, statusText));
            wakeOwnerLoop();
        }
    }

    @Override
    public void updateProfile(ViewerPerformanceProfile profile) {
        if (!closeRequested.get() && profile != null) {
            commands.offer(new ProfileCommand(profile));
            wakeOwnerLoop();
        }
    }

    private void wakeOwnerLoop() {
        synchronized (glfwWakeLock) {
            if (glfwWakeable) {
                org.lwjgl.glfw.GLFW.glfwPostEmptyEvent();
            }
        }
    }

    @Override
    public void close() {
        if (!closeRequested.compareAndSet(false, true)) {
            return;
        }
        commands.offer(CloseCommand.INSTANCE);
        wakeOwnerLoop();
        if (Thread.currentThread() == ownerThread) {
            return;
        }
        try {
            ownerThread.join(5_000);
            if (ownerThread.isAlive()) {
                ownerThread.interrupt();
                ownerThread.join(1_000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void runLoop() {
        try {
            while (!closeRequested.get()) {
                Command command;
                while ((command = window == 0
                        ? commands.poll(100, TimeUnit.MILLISECONDS)
                        : commands.poll()) != null) {
                    if (command == CloseCommand.INSTANCE) {
                        return;
                    }
                    if (command == ClearCommand.INSTANCE) {
                        destroyWindow();
                        break;
                    }
                    if (command instanceof StatusCommand statusCommand) {
                        if (relocateState != null) {
                            relocateState.setStatus(statusCommand.loading(), statusCommand.statusText());
                            lastDraw = null;
                        }
                        continue;
                    }
                    if (command instanceof ProfileCommand profileCommand) {
                        if (relocateState != null) {
                            relocateState.updateProfile(profileCommand.profile());
                            lastDraw = null;
                        }
                        continue;
                    }
                    handleShow((ShowCommand) command);
                }
                if (window != 0) {
                    if (glfwWindowShouldClose(window)) {
                        destroyWindow();
                    } else {
                        drawFrame();
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            destroyWindow();
            terminateGlfw();
            failPendingCommands();
        }
    }

    private void handleShow(ShowCommand command) {
        if (!command.completion().isCurrent()) {
            return;
        }
        boolean creating = window == 0;
        try {
            if (creating) {
                if (!createWindow(command.content(), command.completion())) {
                    destroyWindow();
                    return;
                }
            } else {
                long previousAnchorX = targetAnchorX;
                long previousAnchorZ = targetAnchorZ;
                if (!renderer.replace(
                        command.content().snapshot(), command.completion()::isCurrent)) {
                    return;
                }
                if (command.content().preserveCameraOnReplace()) {
                    double deltaX = (double) (previousAnchorX - command.content().snapshot().anchorWorldX());
                    double deltaZ = (double) (previousAnchorZ - command.content().snapshot().anchorWorldZ());
                    controller.reanchor(command.content().snapshot().bounds(), deltaX, deltaZ);
                } else {
                    controller.reset(command.content().snapshot().bounds());
                }
                loadedArea = new ViewerLoadedArea(command.content().snapshot());
                resetTargets(command.content().snapshot());
                relocateState.syncScene(resolvedTarget(command.content()), command.content().profile());
                relocateState.setStatus(false, "");
                lastFrameNanos = System.nanoTime();
                glfwSetWindowTitle(window, command.content().title());
                if (!command.content().preserveCameraOnReplace()) {
                    glfwFocusWindow(window);
                }
            }
            command.completion().onShown();
        } catch (Throwable failure) {
            if (creating) {
                destroyWindow();
            }
            command.completion().onFailed(failure);
        }
    }

    private boolean createWindow(
            ViewerWindowContent content,
            Completion completion) throws Exception {
        initializeGlfw();
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_RESIZABLE, GLFW_TRUE);
        window = glfwCreateWindow(
                DEFAULT_WIDTH, DEFAULT_HEIGHT, content.title(), 0, 0);
        if (window == 0) {
            throw new IllegalStateException("无法创建 OpenGL 3.3 Core 三维窗口");
        }
        disablePreviewIme(window);
        glfwMakeContextCurrent(window);
        glfwSwapInterval(1);
        GL.createCapabilities();
        capabilitiesCreated = true;
        lastDevice = org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER)
                + " · OpenGL " + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VERSION);
        glEnable(GL_DEPTH_TEST);
        glEnable(GL_CULL_FACE);
        glCullFace(GL_BACK);
        glClearColor(0.118f, 0.133f, 0.149f, 1.0f);
        renderer = new LwjglSceneRenderer();
        if (!renderer.replace(content.snapshot(), completion::isCurrent)) {
            return false;
        }
        relocateState = new ViewerRelocateState();
        relocateState.syncScene(resolvedTarget(content), content.profile());
        controller = new GlfwViewerOrbitController(
                window,
                content.snapshot().bounds(),
                relocateState,
                this::dispatchRelocateRequest,
                this::dispatchCancelRelocate);
        org.lwjgl.glfw.GLFW.glfwSetWindowRefreshCallback(window, handle -> lastDraw = null);
        loadedArea = new ViewerLoadedArea(content.snapshot());
        overlay = new ViewerNavigationOverlay();
        targetOverlay = new ViewerNavigationOverlay();
        relocateOverlay = new ViewerRelocateOverlay();
        targetOutline = new ViewerTargetOutline();
        resetTargets(content.snapshot());
        lastFrameNanos = System.nanoTime();
        glfwShowWindow(window);
        glfwFocusWindow(window);
        synchronized (glfwWakeLock) {
            glfwWakeable = true;
        }
        return true;
    }

    private static void disablePreviewIme(long window) {
        if (org.lwjgl.glfw.GLFW.glfwGetPlatform() != org.lwjgl.glfw.GLFW.GLFW_PLATFORM_WIN32) return;
        // The preview takes navigation keys. Detach only its HWND from the Windows input context.
        try (var imm = new WindowsLibrary(java.nio.file.Path.of(System.getenv("SystemRoot"), "System32", "imm32.dll").toString())) {
            long associate = imm.getFunctionAddress("ImmAssociateContext");
            if (associate != 0) {
                long hwnd = org.lwjgl.glfw.GLFWNativeWin32.glfwGetWin32Window(window);
                org.lwjgl.system.JNI.callPPP(hwnd, 0L, associate);
            }
        } catch (RuntimeException | LinkageError unavailable) {
            org.slf4j.LoggerFactory.getLogger(LwjglViewerWindow.class).warn("无法关闭三维窗口的输入法", unavailable);
        }
    }

    private void initializeGlfw() {
        if (glfwInitialized) {
            return;
        }
        errorCallback = GLFWErrorCallback.createPrint(System.err);
        errorCallback.set();
        if (!glfwInit()) {
            throw new IllegalStateException("GLFW 初始化失败");
        }
        glfwInitialized = true;
    }

    private void drawFrame() {
        glfwPollEvents();
        long now = System.nanoTime();
        controller.update((now - lastFrameNanos) / 1_000_000_000.0);
        lastFrameNanos = now;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            glfwGetFramebufferSize(window, width, height);
            int framebufferWidth = width.get(0);
            int framebufferHeight = height.get(0);
            if (framebufferWidth <= 0 || framebufferHeight <= 0) {
                lastDraw = null;
                org.lwjgl.glfw.GLFW.glfwWaitEventsTimeout(.05); return;
            }
            var navigation = controller.navigation();
            var pose = navigation.pose();
            var scaleX = stack.mallocFloat(1); var scaleY = stack.mallocFloat(1);
            org.lwjgl.glfw.GLFW.glfwGetWindowContentScale(window, scaleX, scaleY);
            ViewerRelocateState.CameraLocation location = ViewerRelocateState.resolveCameraLocation(
                    targetAnchorX, targetAnchorZ, pose, navigation.orbitMode());
            String relocateSignature = relocateState.renderSignature(
                    location, framebufferWidth, framebufferHeight, scaleY.get(0));
            var draw = new DrawState(pose, controller.state().distance(), navigation.controls(),
                    navigation.speed(), framebufferWidth, framebufferHeight, scaleY.get(0), relocateSignature);
            boolean queryTarget = !pose.equals(lastTargetPose) && (lastTargetPose == null
                    || now - lastTargetNanos >= 33_000_000L);
            if (draw.equals(lastDraw) && !queryTarget) {
                // Input/expose wakes the owner immediately. Bound the wait for queued scene commands.
                org.lwjgl.glfw.GLFW.glfwWaitEventsTimeout(.05);
                lastFrameNanos = System.nanoTime();
                return;
            }
            glViewport(0, 0, framebufferWidth, framebufferHeight);
            glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            var viewProjection = ViewerCameraMatrices.viewProjection(pose, draw.distance(), framebufferWidth, framebufferHeight);
            renderer.draw(viewProjection);
            String status = loadedArea.notice(pose) + (navigation.orbitMode() ? "" : " · 速度 " + Math.round(draw.speed()) + " 格/秒");
            if (queryTarget) {
                var query = targets.query(pose.eyeX(),pose.eyeY(),pose.eyeZ(),
                        pose.focusX()-pose.eyeX(),pose.focusY()-pose.eyeY(),pose.focusZ()-pose.eyeZ());
                if (!query.sameTarget(previousTarget)) {
                    targetLines = targets.lines(query);
                    targetBounds = ViewerTargetOutline.bounds(query.hit().orElse(null), targetAnchorX, targetAnchorZ);
                }
                previousTarget = query;
                lastTargetNanos = now;
                lastTargetPose = pose;
            }
            targetOutline.draw(viewProjection, targetBounds, framebufferWidth, framebufferHeight);
            overlay.draw(framebufferWidth, framebufferHeight, draw.scale(), draw.controls(), status, true);
            targetOverlay.drawTarget(framebufferWidth, framebufferHeight, scaleY.get(0), targetLines);
            relocateOverlay.draw(framebufferWidth, framebufferHeight, scaleY.get(0), relocateState, location);
            glfwSwapBuffers(window);
            lastDraw = draw;
        }
    }

    private void resetTargets(com.mcworldexplorer.voxel.mesh.VoxelSceneSnapshot snapshot) {
        lastDraw = null;
        lastTargetPose = null;
        targets = new com.mcworldexplorer.voxel.mesh.VoxelTargetIndex(snapshot);
        targetAnchorX = snapshot.anchorWorldX(); targetAnchorZ = snapshot.anchorWorldZ(); targetBounds = null;
        targetLines = java.util.List.of(); previousTarget = null; lastTargetNanos = 0;
    }

    private void destroyWindow() {
        synchronized (glfwWakeLock) {
            glfwWakeable = false;
        }
        if (window == 0) {
            return;
        }
        try {
            if (controller != null) controller.release();
            if (overlay != null) overlay.close();
            if (targetOverlay != null) targetOverlay.close();
            if (relocateOverlay != null) relocateOverlay.close();
            if (targetOutline != null) targetOutline.close();
            if (renderer != null) {
                renderer.close();
            }
        } finally {
            renderer = null;
            overlay = null;
            targetOverlay = null;
            relocateOverlay = null;
            relocateState = null;
            targets = null; previousTarget = null; targetLines = java.util.List.of();
            targetOutline = null; targetBounds = null;
            loadedArea = null;
            controller = null;
            if (capabilitiesCreated) {
                GL.setCapabilities(null);
                capabilitiesCreated = false;
            }
            glfwFreeCallbacks(window);
            glfwDestroyWindow(window);
            window = 0;
        }
    }

    private void terminateGlfw() {
        synchronized (glfwWakeLock) {
            glfwWakeable = false;
        }
        if (glfwInitialized) {
            glfwTerminate();
            glfwInitialized = false;
        }
        if (errorCallback != null) {
            glfwSetErrorCallback(null);
            errorCallback.free();
            errorCallback = null;
        }
    }

    private void failPendingCommands() {
        Command command;
        while ((command = commands.poll()) != null) {
            if (command instanceof ShowCommand show) {
                show.completion().onFailed(new IllegalStateException("viewer window is closed"));
            }
        }
    }

    private void dispatchRelocateRequest() {
        if (controller == null || relocateState == null || relocateState.loading()) {
            return;
        }
        var navigation = controller.navigation();
        ViewerRelocateState.CameraLocation location = ViewerRelocateState.resolveCameraLocation(
                targetAnchorX, targetAnchorZ, navigation.pose(), navigation.orbitMode());
        ChunkRectangle nextTarget = relocateState.targetFor(location);
        relocateState.setStatus(true, "正在请求重定位…");
        lastDraw = null;
        relocateListener.onRelocateRequested(nextTarget);
    }

    private void dispatchCancelRelocate() {
        if (relocateState == null || !relocateState.loading()) {
            return;
        }
        relocateState.setStatus(true, "正在取消重定位…");
        lastDraw = null;
        relocateListener.onCancelRelocate();
    }

    private static ChunkRectangle resolvedTarget(ViewerWindowContent content) {
        if (content.target() != null) {
            return content.target();
        }
        var chunks = content.snapshot().chunks();
        if (chunks.isEmpty()) {
            return null;
        }
        int minX = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (var chunk : chunks) {
            minX = Math.min(minX, chunk.coordinate().x());
            minZ = Math.min(minZ, chunk.coordinate().z());
            maxX = Math.max(maxX, chunk.coordinate().x());
            maxZ = Math.max(maxZ, chunk.coordinate().z());
        }
        return ChunkRectangle.target(minX, minZ, maxX, maxZ);
    }

    private record DrawState(
            ViewerOrbitCameraState.CameraPose pose,
            double distance,
            String controls,
            double speed,
            int width,
            int height,
            float scale,
            String relocateSignature) {}

    private sealed interface Command permits ShowCommand, CloseCommand, ClearCommand, StatusCommand, ProfileCommand {
    }

    private record ShowCommand(
            ViewerWindowContent content,
            Completion completion) implements Command {
    }

    private record StatusCommand(boolean loading, String statusText) implements Command {
    }

    private record ProfileCommand(ViewerPerformanceProfile profile) implements Command {
    }

    private enum ClearCommand implements Command { INSTANCE }

    private enum CloseCommand implements Command {
        INSTANCE
    }
}
