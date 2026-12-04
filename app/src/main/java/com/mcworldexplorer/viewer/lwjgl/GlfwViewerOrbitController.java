package com.mcworldexplorer.viewer.lwjgl;

import com.mcworldexplorer.voxel.mesh.MeshBounds;
import org.lwjgl.system.MemoryStack;

import java.util.Objects;

import static org.lwjgl.glfw.GLFW.*;

/** GLFW binding for both free and legacy orbit navigation. Owned by the render thread. */
final class GlfwViewerOrbitController {
    private final long window;
    private final ViewerNavigationState navigation;
    private final ViewerRelocateState relocateState;
    private final Runnable onRelocate;
    private final Runnable onCancelRelocate;
    private boolean appliedCapture;

    GlfwViewerOrbitController(long window, MeshBounds bounds) {
        this(window, bounds, new ViewerRelocateState(), () -> {}, () -> {});
    }

    GlfwViewerOrbitController(
            long window,
            MeshBounds bounds,
            ViewerRelocateState relocateState,
            Runnable onRelocate,
            Runnable onCancelRelocate) {
        this.window = window;
        this.relocateState = Objects.requireNonNull(relocateState, "relocateState");
        this.onRelocate = Objects.requireNonNull(onRelocate, "onRelocate");
        this.onCancelRelocate = Objects.requireNonNull(onCancelRelocate, "onCancelRelocate");
        navigation = new ViewerNavigationState(bounds);
        navigation.focus(glfwGetWindowAttrib(window, GLFW_FOCUSED) == GLFW_TRUE);
        glfwSetMouseButtonCallback(window, (handle, button, action, modifiers) -> {
            try (var stack = MemoryStack.stackPush()) {
                var x = stack.mallocDouble(1);
                var y = stack.mallocDouble(1);
                var winW = stack.mallocInt(1);
                var winH = stack.mallocInt(1);
                var fbW = stack.mallocInt(1);
                var fbH = stack.mallocInt(1);
                var scaleX = stack.mallocFloat(1);
                var scaleY = stack.mallocFloat(1);
                glfwGetCursorPos(handle, x, y);
                glfwGetWindowSize(handle, winW, winH);
                glfwGetFramebufferSize(handle, fbW, fbH);
                glfwGetWindowContentScale(handle, scaleX, scaleY);
                double cursorX = x.get(0);
                double cursorY = y.get(0);
                double fbX = cursorX * ((double) fbW.get(0) / Math.max(1, winW.get(0)));
                double fbY = cursorY * ((double) fbH.get(0) / Math.max(1, winH.get(0)));
                ViewerRelocateState.MouseResult hudResult = relocateState.mouseButton(
                        button, action, fbX, fbY, fbW.get(0), fbH.get(0), scaleY.get(0), navigation.captured());
                if (hudResult != ViewerRelocateState.MouseResult.IGNORED) {
                    if (hudResult == ViewerRelocateState.MouseResult.RELOCATE_REQUESTED) {
                        onRelocate.run();
                    } else if (hudResult == ViewerRelocateState.MouseResult.CANCEL_REQUESTED) {
                        onCancelRelocate.run();
                    }
                    return;
                }
                navigation.mouseButton(button, action, cursorX, cursorY);
                if (navigation.captured()) {
                    relocateState.clearHover();
                }
                syncCapture();
            }
        });
        glfwSetCursorPosCallback(window, (handle, x, y) -> {
            try (var stack = MemoryStack.stackPush()) {
                var winW = stack.mallocInt(1);
                var winH = stack.mallocInt(1);
                var fbW = stack.mallocInt(1);
                var fbH = stack.mallocInt(1);
                var scaleX = stack.mallocFloat(1);
                var scaleY = stack.mallocFloat(1);
                glfwGetWindowSize(handle, winW, winH);
                glfwGetFramebufferSize(handle, fbW, fbH);
                glfwGetWindowContentScale(handle, scaleX, scaleY);
                if (!navigation.captured()) {
                    double fbX = x * ((double) fbW.get(0) / Math.max(1, winW.get(0)));
                    double fbY = y * ((double) fbH.get(0) / Math.max(1, winH.get(0)));
                    boolean draggingSliderBefore = relocateState.draggingSlider();
                    boolean consumed = relocateState.cursorMove(
                            fbX, fbY, fbW.get(0), fbH.get(0), scaleY.get(0), false);
                    if (draggingSliderBefore || (consumed && relocateState.draggingSlider())) {
                        return;
                    }
                }
                navigation.cursor(x, y, winH.get(0));
            }
        });
        glfwSetScrollCallback(window, (handle, x, y) -> navigation.scroll(y));
        glfwSetKeyCallback(window, (handle, key, scanCode, action, modifiers) -> {
            ViewerRelocateState.KeyResult keyResult = relocateState.handleKey(
                    key, action, modifiers, navigation.captured());
            if (keyResult == ViewerRelocateState.KeyResult.RELEASE_AND_EXPAND) {
                navigation.release();
                relocateState.clearHover();
                syncCapture();
                return;
            }
            if (keyResult == ViewerRelocateState.KeyResult.CONSUMED) {
                return;
            }
            navigation.key(key, action, modifiers);
            if (navigation.captured()) {
                relocateState.clearHover();
            }
            syncCapture();
            if (navigation.closeRequested()) glfwSetWindowShouldClose(handle, true);
        });
        glfwSetWindowFocusCallback(window, (handle, focused) -> {
            navigation.focus(focused);
            if (!focused) relocateState.clearHover();
            syncCapture();
        });
        glfwSetWindowIconifyCallback(window, (handle, iconified) -> {
            navigation.iconify(iconified);
            if (iconified) relocateState.clearHover();
            syncCapture();
        });
        glfwSetWindowCloseCallback(window, handle -> release());
    }
    void reset(MeshBounds bounds) { navigation.reset(bounds); relocateState.clearHover(); syncCapture(); }
    void reanchor(MeshBounds bounds, double anchorDeltaX, double anchorDeltaZ) {
        navigation.reanchor(bounds, anchorDeltaX, anchorDeltaZ);
        syncCapture();
    }
    void release() { navigation.release(); relocateState.clearHover(); syncCapture(); }
    void update(double seconds) { navigation.update(seconds); }
    ViewerNavigationState navigation() { return navigation; }
    // Retained for orbit-only mathematical probes; rendering uses navigation.pose().
    ViewerOrbitCameraState state() { return navigation.orbit(); }
    private void syncCapture() {
        boolean captured = navigation.captured();
        if (captured == appliedCapture) return;
        appliedCapture = captured;
        glfwSetInputMode(window, GLFW_CURSOR, captured ? GLFW_CURSOR_DISABLED : GLFW_CURSOR_NORMAL);
        if (glfwRawMouseMotionSupported()) glfwSetInputMode(window, GLFW_RAW_MOUSE_MOTION, captured ? GLFW_TRUE : GLFW_FALSE);
    }
    static boolean exceedsClickThreshold(double px, double py, double x, double y) {
        double dx = x - px, dy = y - py; return dx * dx + dy * dy > 16;
    }
    static double yawDeltaFor(double deltaX) { return -deltaX * .005; }
    static double pitchDeltaFor(double deltaY) { return deltaY * .005; }
}
