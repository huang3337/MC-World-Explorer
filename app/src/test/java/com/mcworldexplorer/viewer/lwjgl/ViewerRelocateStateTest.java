package com.mcworldexplorer.viewer.lwjgl;

import com.mcworldexplorer.viewer.ViewerPerformanceProfile;
import com.mcworldexplorer.voxel.data.ChunkRectangle;
import com.mcworldexplorer.voxel.mesh.MeshBounds;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;

class ViewerRelocateStateTest {

    @Test
    void allowedSidesAndSliderMappingFollowPerformanceProfiles() {
        assertArrayEquals(new int[]{1, 3}, ViewerRelocateState.allowedSides(ViewerPerformanceProfile.BASIC));
        assertArrayEquals(new int[]{1, 3, 5, 7, 9, 11, 13, 15, 16},
                ViewerRelocateState.allowedSides(ViewerPerformanceProfile.ENHANCED));

        ViewerRelocateState state = new ViewerRelocateState();
        state.syncScene(ChunkRectangle.target(0, 0, 0, 0), ViewerPerformanceProfile.BASIC);
        assertEquals(1, state.selectedSide());
        assertTrue(state.rangeLabel().contains("1×1"));

        state.stepSlider(1);
        assertEquals(3, state.selectedSide());
        assertTrue(state.rangeLabel().contains("基础档上限 3×3"));

        state.stepSlider(5);
        assertEquals(3, state.selectedSide());
        state.stepSlider(-5);
        assertEquals(1, state.selectedSide());

        state.syncScene(ChunkRectangle.target(0, 0, 7, 7), ViewerPerformanceProfile.ENHANCED);
        assertEquals(7, state.selectedSide());
        state.setSliderNormalized(1.0);
        assertEquals(16, state.selectedSide());
        state.setSliderNormalized(0.0);
        assertEquals(1, state.selectedSide());

        state.setSliderNormalized(1.0);
        state.updateProfile(ViewerPerformanceProfile.BASIC);
        assertEquals(3, state.selectedSide());
    }

    @Test
    void resolvesWorldCoordinatesAndChunkCentersIncludingNegativeFloorDivBoundaries() {
        ViewerOrbitCameraState.CameraPose freePose = new ViewerOrbitCameraState.CameraPose(
                -0.1, 70.9, -16.1,
                100.0, 64.0, 100.0);
        ViewerRelocateState.CameraLocation freeLoc = ViewerRelocateState.resolveCameraLocation(
                0L, 0L, freePose, false);
        assertEquals(-1L, freeLoc.worldX());
        assertEquals(70, freeLoc.worldY());
        assertEquals(-17L, freeLoc.worldZ());
        assertEquals(-1, freeLoc.chunkX());
        assertEquals(-2, freeLoc.chunkZ());

        ViewerOrbitCameraState.CameraPose exactNegativeBoundary = new ViewerOrbitCameraState.CameraPose(
                0.0, 64.0, 0.0,
                -16.0, 65.2, 15.99);
        ViewerRelocateState.CameraLocation orbitLoc = ViewerRelocateState.resolveCameraLocation(
                32L, -32L, exactNegativeBoundary, true);
        assertEquals(16L, orbitLoc.worldX());
        assertEquals(65, orbitLoc.worldY());
        assertEquals(-17L, orbitLoc.worldZ());
        assertEquals(1, orbitLoc.chunkX());
        assertEquals(-2, orbitLoc.chunkZ());

        ViewerRelocateState state = new ViewerRelocateState();
        state.syncScene(ChunkRectangle.target(0, 0, 2, 2), ViewerPerformanceProfile.ENHANCED);
        state.setSliderNormalized(0.25); // index 2 -> side 5
        assertEquals(5, state.selectedSide());
        ChunkRectangle relocated = state.targetFor(orbitLoc);
        assertEquals(ChunkRectangle.centered(1, -2, 5, 5), relocated);

        // Extreme coordinate clamp prevents int overflow in ChunkRectangle.centered.
        ViewerOrbitCameraState.CameraPose extremePose = new ViewerOrbitCameraState.CameraPose(
                Double.MAX_VALUE / 4, 64.0, -Double.MAX_VALUE / 4,
                0.0, 64.0, 0.0);
        ViewerRelocateState.CameraLocation clamped = ViewerRelocateState.resolveCameraLocation(
                0L, 0L, extremePose, false);
        assertDoesNotThrow(() -> state.targetFor(clamped));
    }

    @Test
    void reanchorPreservesWorldCameraPositionViewDirectionAndModeState() {
        MeshBounds oldBounds = new MeshBounds(0, 0, 0, 48, 120, 48);
        MeshBounds newBounds = new MeshBounds(0, -64, 0, 80, 128, 80);
        long oldAnchorX = 160L;
        long oldAnchorZ = -320L;
        long newAnchorX = 240L;
        long newAnchorZ = -208L;
        double deltaX = (double) (oldAnchorX - newAnchorX);
        double deltaZ = (double) (oldAnchorZ - newAnchorZ);

        // 1. Free camera captured state
        ViewerNavigationState nav = new ViewerNavigationState(oldBounds);
        nav.focus(true);
        nav.mouseButton(GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, 200, 200);
        assertTrue(nav.captured());
        nav.cursor(200, 200, 800);
        nav.cursor(260, 175, 800);
        nav.key(GLFW_KEY_W, GLFW_PRESS, 0);
        nav.update(0.08);
        nav.scroll(1.0);

        ViewerOrbitCameraState.CameraPose beforeFree = nav.pose();
        double beforeWorldX = oldAnchorX + beforeFree.eyeX();
        double beforeWorldY = beforeFree.eyeY();
        double beforeWorldZ = oldAnchorZ + beforeFree.eyeZ();
        double beforeDirX = beforeFree.focusX() - beforeFree.eyeX();
        double beforeDirY = beforeFree.focusY() - beforeFree.eyeY();
        double beforeDirZ = beforeFree.focusZ() - beforeFree.eyeZ();
        double beforeSpeed = nav.speed();

        nav.reanchor(newBounds, deltaX, deltaZ);

        assertTrue(nav.captured(), "reanchor must preserve free camera mouse capture");
        assertFalse(nav.orbitMode());
        assertEquals(beforeSpeed, nav.speed(), 1e-6);
        ViewerOrbitCameraState.CameraPose afterFree = nav.pose();
        assertEquals(beforeWorldX, newAnchorX + afterFree.eyeX(), 1e-6);
        assertEquals(beforeWorldY, afterFree.eyeY(), 1e-6);
        assertEquals(beforeWorldZ, newAnchorZ + afterFree.eyeZ(), 1e-6);
        assertEquals(beforeDirX, afterFree.focusX() - afterFree.eyeX(), 1e-6);
        assertEquals(beforeDirY, afterFree.focusY() - afterFree.eyeY(), 1e-6);
        assertEquals(beforeDirZ, afterFree.focusZ() - afterFree.eyeZ(), 1e-6);

        // 2. Orbit mode state
        nav.key(GLFW_KEY_O, GLFW_PRESS, 0);
        nav.key(GLFW_KEY_O, GLFW_RELEASE, 0);
        assertTrue(nav.orbitMode());
        nav.mouseButton(GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, 300, 300);
        nav.cursor(380, 340, 800);
        nav.mouseButton(GLFW_MOUSE_BUTTON_LEFT, GLFW_RELEASE, 380, 340);

        ViewerOrbitCameraState.CameraPose beforeOrbit = nav.pose();
        double beforeOrbitEyeX = oldAnchorX + beforeOrbit.eyeX();
        double beforeOrbitEyeY = beforeOrbit.eyeY();
        double beforeOrbitEyeZ = oldAnchorZ + beforeOrbit.eyeZ();
        double beforeOrbitDirX = beforeOrbit.focusX() - beforeOrbit.eyeX();
        double beforeOrbitDirY = beforeOrbit.focusY() - beforeOrbit.eyeY();
        double beforeOrbitDirZ = beforeOrbit.focusZ() - beforeOrbit.eyeZ();

        nav.reanchor(newBounds, deltaX, deltaZ);

        assertTrue(nav.orbitMode(), "reanchor must preserve orbitMode");
        ViewerOrbitCameraState.CameraPose afterOrbit = nav.pose();
        assertEquals(beforeOrbitEyeX, newAnchorX + afterOrbit.eyeX(), 1e-6);
        assertEquals(beforeOrbitEyeY, afterOrbit.eyeY(), 1e-6);
        assertEquals(beforeOrbitEyeZ, newAnchorZ + afterOrbit.eyeZ(), 1e-6);
        assertEquals(beforeOrbitDirX, afterOrbit.focusX() - afterOrbit.eyeX(), 1e-6);
        assertEquals(beforeOrbitDirY, afterOrbit.focusY() - afterOrbit.eyeY(), 1e-6);
        assertEquals(beforeOrbitDirZ, afterOrbit.focusZ() - afterOrbit.eyeZ(), 1e-6);
    }

    @Test
    void relocatePanelConsumesClicksAndDragsWithoutTriggeringCaptureOrOrbit() {
        ViewerRelocateState relocate = new ViewerRelocateState();
        relocate.syncScene(ChunkRectangle.target(0, 0, 2, 2), ViewerPerformanceProfile.ENHANCED);
        ViewerNavigationState navigation = new ViewerNavigationState(new MeshBounds(0, 0, 0, 48, 80, 48));
        navigation.focus(true);

        int fbW = 1280;
        int fbH = 800;
        float scale = 1.0f;
        ViewerRelocateState.Layout layout = relocate.layout(fbW, fbH, scale);
        assertTrue(layout.expanded());

        // Click on slider right edge (100% -> 16x16) inside panel: consumed by HUD, navigation must stay uncaptured.
        double trackRightX = layout.sliderTrack().x() + layout.sliderTrack().width();
        double trackCenterY = layout.sliderTrack().y() + layout.sliderTrack().height() / 2.0;
        ViewerRelocateState.MouseResult sliderPress = relocate.mouseButton(
                GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, trackRightX, trackCenterY, fbW, fbH, scale, navigation.captured());
        assertEquals(ViewerRelocateState.MouseResult.CONSUMED, sliderPress);
        assertTrue(relocate.draggingSlider());
        assertEquals(16, relocate.selectedSide());
        assertFalse(navigation.captured());

        // Drag slider to left edge (0% -> 1x1).
        assertTrue(relocate.cursorMove(layout.sliderTrack().x(), trackCenterY, fbW, fbH, scale, false));
        assertEquals(1, relocate.selectedSide());
        assertEquals(ViewerRelocateState.MouseResult.CONSUMED,
                relocate.mouseButton(GLFW_MOUSE_BUTTON_LEFT, GLFW_RELEASE,
                        layout.sliderTrack().x(), trackCenterY, fbW, fbH, scale, false));
        assertFalse(relocate.draggingSlider());

        // Click relocate button -> returns RELOCATE_REQUESTED.
        double btnX = layout.actionButton().x() + layout.actionButton().width() / 2.0;
        double btnY = layout.actionButton().y() + layout.actionButton().height() / 2.0;
        assertEquals(ViewerRelocateState.MouseResult.RELOCATE_REQUESTED,
                relocate.mouseButton(GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, btnX, btnY, fbW, fbH, scale, false));
        assertFalse(navigation.captured());

        // Click loading state button -> returns CANCEL_REQUESTED.
        relocate.setStatus(true, "正在读取区块 1/9");
        ViewerRelocateState.Layout loadingLayout = relocate.layout(fbW, fbH, scale);
        double cancelBtnX = loadingLayout.actionButton().x() + loadingLayout.actionButton().width() / 2.0;
        double cancelBtnY = loadingLayout.actionButton().y() + loadingLayout.actionButton().height() / 2.0;
        assertEquals(ViewerRelocateState.MouseResult.CANCEL_REQUESTED,
                relocate.mouseButton(GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, cancelBtnX, cancelBtnY, fbW, fbH, scale, false));
        relocate.setStatus(false, "");

        // Click outside panel -> IGNORED so navigation can capture.
        assertEquals(ViewerRelocateState.MouseResult.IGNORED,
                relocate.mouseButton(GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, 120, 400, fbW, fbH, scale, false));
        navigation.mouseButton(GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, 120, 400);
        assertTrue(navigation.captured());

        // Press G while captured -> RELEASE_AND_EXPAND, releasing capture and forcing panel expanded.
        relocate.setExpanded(false);
        assertEquals(ViewerRelocateState.KeyResult.RELEASE_AND_EXPAND,
                relocate.handleKey(GLFW_KEY_G, GLFW_PRESS, 0, navigation.captured()));
        navigation.release();
        assertFalse(navigation.captured());
        assertTrue(relocate.expanded());

        // Bracket keys adjust slider when uncaptured and expanded.
        assertEquals(ViewerRelocateState.KeyResult.CONSUMED,
                relocate.handleKey(GLFW_KEY_RIGHT_BRACKET, GLFW_PRESS, 0, false));
        assertEquals(3, relocate.selectedSide());
        assertEquals(ViewerRelocateState.KeyResult.CONSUMED,
                relocate.handleKey(GLFW_KEY_LEFT_BRACKET, GLFW_PRESS, 0, false));
        assertEquals(1, relocate.selectedSide());
    }
}
