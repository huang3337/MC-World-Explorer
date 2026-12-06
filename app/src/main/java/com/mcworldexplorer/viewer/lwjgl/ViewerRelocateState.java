package com.mcworldexplorer.viewer.lwjgl;

import com.mcworldexplorer.viewer.ViewerPerformanceProfile;
import com.mcworldexplorer.voxel.data.ChunkRectangle;

import java.util.Objects;

import static org.lwjgl.glfw.GLFW.GLFW_MOD_ALT;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_SUPER;
import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT;
import static org.lwjgl.glfw.GLFW.GLFW_PRESS;
import static org.lwjgl.glfw.GLFW.GLFW_RELEASE;
import static org.lwjgl.glfw.GLFW.GLFW_REPEAT;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_G;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_BRACKET;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT_BRACKET;

/**
 * Pure state machine, layout calculator, and hit-tester for the 3D viewport relocate HUD bar.
 * Runs exclusively on the GLFW owner thread (and directly in unit tests without OpenGL).
 */
final class ViewerRelocateState {
    private static final int[] BASIC_SIDES = {1, 3};
    private static final int[] ENHANCED_SIDES = {1, 3, 5, 7, 9, 11, 13, 15, 16};

    private ViewerPerformanceProfile profile = ViewerPerformanceProfile.BASIC;
    private int selectedIndex = 1;
    private boolean expanded = true;
    private boolean loading;
    private String statusText = "";
    private boolean draggingSlider;
    private boolean buttonHovered;
    private boolean sliderHovered;
    private boolean toggleHovered;

    static int[] allowedSides(ViewerPerformanceProfile profile) {
        return profile == ViewerPerformanceProfile.ENHANCED
                ? ENHANCED_SIDES.clone()
                : BASIC_SIDES.clone();
    }

    static CameraLocation resolveCameraLocation(
            long anchorWorldX,
            long anchorWorldZ,
            ViewerOrbitCameraState.CameraPose pose,
            boolean orbitMode) {
        Objects.requireNonNull(pose, "pose");
        double localX = orbitMode ? pose.focusX() : pose.eyeX();
        double localY = orbitMode ? pose.focusY() : pose.eyeY();
        double localZ = orbitMode ? pose.focusZ() : pose.eyeZ();
        long worldX = (long) Math.floor(anchorWorldX + localX);
        int worldY = (int) Math.clamp((long) Math.floor(localY), Integer.MIN_VALUE, Integer.MAX_VALUE);
        long worldZ = (long) Math.floor(anchorWorldZ + localZ);
        long rawChunkX = Math.floorDiv(worldX, 16L);
        long rawChunkZ = Math.floorDiv(worldZ, 16L);
        int margin = ChunkRectangle.MAX_TARGET_SIZE;
        int chunkX = (int) Math.clamp(rawChunkX, (long) Integer.MIN_VALUE + margin, (long) Integer.MAX_VALUE - margin);
        int chunkZ = (int) Math.clamp(rawChunkZ, (long) Integer.MIN_VALUE + margin, (long) Integer.MAX_VALUE - margin);
        return new CameraLocation(worldX, worldY, worldZ, chunkX, chunkZ);
    }

    void syncScene(ChunkRectangle target, ViewerPerformanceProfile profile) {
        this.profile = profile == null ? ViewerPerformanceProfile.BASIC : profile;
        int[] sides = sidesArray();
        if (target == null) {
            this.selectedIndex = Math.clamp(this.selectedIndex, 0, sides.length - 1);
            return;
        }
        double targetSide = (target.width() + target.depth()) / 2.0;
        this.selectedIndex = nearestIndex(sides, targetSide);
    }

    void updateProfile(ViewerPerformanceProfile nextProfile) {
        ViewerPerformanceProfile resolved = nextProfile == null ? ViewerPerformanceProfile.BASIC : nextProfile;
        if (resolved == this.profile) {
            return;
        }
        int currentSide = selectedSide();
        this.profile = resolved;
        this.selectedIndex = nearestIndex(sidesArray(), currentSide);
    }

    void setStatus(boolean loading, String statusText) {
        this.loading = loading;
        this.statusText = statusText == null ? "" : statusText.trim();
        if (loading) {
            this.draggingSlider = false;
        }
    }

    ViewerPerformanceProfile profile() {
        return profile;
    }

    int selectedIndex() {
        return selectedIndex;
    }

    int selectedSide() {
        int[] sides = sidesArray();
        return sides[Math.clamp(selectedIndex, 0, sides.length - 1)];
    }

    int sideCount() {
        return sidesArray().length;
    }

    double sliderFraction() {
        int count = sideCount();
        return count <= 1 ? 1.0 : (double) selectedIndex / (count - 1);
    }

    boolean expanded() {
        return expanded;
    }

    void setExpanded(boolean expanded) {
        this.expanded = expanded;
        if (!expanded) {
            draggingSlider = false;
            buttonHovered = false;
            sliderHovered = false;
        }
    }

    boolean loading() {
        return loading;
    }

    String statusText() {
        return statusText;
    }

    boolean draggingSlider() {
        return draggingSlider;
    }

    boolean buttonHovered() {
        return buttonHovered;
    }

    boolean sliderHovered() {
        return sliderHovered;
    }

    boolean toggleHovered() {
        return toggleHovered;
    }

    void stepSlider(int delta) {
        int[] sides = sidesArray();
        selectedIndex = Math.clamp(selectedIndex + delta, 0, sides.length - 1);
    }

    void setSliderNormalized(double ratio) {
        int[] sides = sidesArray();
        if (sides.length <= 1 || !Double.isFinite(ratio)) {
            selectedIndex = 0;
            return;
        }
        double clamped = Math.clamp(ratio, 0.0, 1.0);
        selectedIndex = (int) Math.round(clamped * (sides.length - 1));
    }

    ChunkRectangle targetFor(CameraLocation location) {
        Objects.requireNonNull(location, "location");
        int side = selectedSide();
        return ChunkRectangle.centered(location.chunkX(), location.chunkZ(), side, side);
    }

    String rangeLabel() {
        int side = selectedSide();
        int radius = side / 2;
        int chunks = side * side;
        String base = String.format("范围 %d×%d（半径 %d · %d 区块）", side, side, radius, chunks);
        if (profile == ViewerPerformanceProfile.BASIC && side == 3) {
            return base + " · 基础档上限 3×3";
        }
        return base;
    }

    Layout layout(int fbWidth, int fbHeight, float scale) {
        float s = Math.clamp(scale, 1.0f, 2.0f);
        float margin = Math.round(10 * s);
        if (!expanded) {
            float pillW = Math.min(Math.round((loading ? 136 : 108) * s), Math.max(80, fbWidth - margin * 2));
            float pillH = Math.round(30 * s);
            float px = Math.max(margin, fbWidth - pillW - margin);
            float py = margin;
            Rect panel = new Rect(px, py, pillW, pillH);
            Rect empty = new Rect(0, 0, 0, 0);
            return new Layout(panel, panel, empty, empty, empty, s, false);
        }

        float panelW = Math.min(Math.round(356 * s), Math.max(200, fbWidth - margin * 2));
        float pad = Math.round(10 * s);
        float lineH = Math.round(18 * s);
        boolean hasStatus = !statusText.isEmpty();
        float trackAreaH = Math.round(22 * s);
        float buttonH = Math.round(28 * s);
        float statusH = hasStatus ? Math.round(20 * s) : 0;
        float panelH = pad
                + lineH        // header
                + Math.round(4 * s)
                + lineH        // coordinates
                + Math.round(3 * s)
                + lineH        // range
                + Math.round(4 * s)
                + trackAreaH   // slider
                + (hasStatus ? Math.round(4 * s) + statusH : 0)
                + Math.round(6 * s)
                + buttonH
                + pad;

        float px = Math.max(margin, fbWidth - panelW - margin);
        float py = margin;
        Rect panel = new Rect(px, py, panelW, panelH);

        float toggleW = Math.round(58 * s);
        Rect toggleHit = new Rect(px + panelW - pad - toggleW, py + pad - Math.round(2 * s),
                toggleW, lineH + Math.round(4 * s));

        float trackX = px + pad + Math.round(6 * s);
        float trackW = Math.max(40, panelW - (pad + Math.round(6 * s)) * 2);
        float trackY = py + pad + lineH * 3 + Math.round(11 * s) + (trackAreaH - Math.round(6 * s)) / 2f;
        float trackH = Math.round(6 * s);
        Rect sliderTrack = new Rect(trackX, trackY, trackW, trackH);
        Rect sliderHit = new Rect(trackX - Math.round(8 * s), trackY - Math.round(10 * s),
                trackW + Math.round(16 * s), trackH + Math.round(20 * s));

        float buttonY = py + panelH - pad - buttonH;
        Rect actionButton = new Rect(px + pad, buttonY, panelW - pad * 2, buttonH);
        return new Layout(panel, toggleHit, sliderTrack, sliderHit, actionButton, s, true);
    }

    MouseResult mouseButton(
            int button,
            int action,
            double fbX,
            double fbY,
            int fbWidth,
            int fbHeight,
            float scale,
            boolean captured) {
        if (captured || !Double.isFinite(fbX) || !Double.isFinite(fbY)) {
            draggingSlider = false;
            return MouseResult.IGNORED;
        }
        Layout current = layout(fbWidth, fbHeight, scale);
        if (button != GLFW_MOUSE_BUTTON_LEFT) {
            return current.panel().contains(fbX, fbY) ? MouseResult.CONSUMED : MouseResult.IGNORED;
        }
        if (action == GLFW_RELEASE) {
            if (draggingSlider) {
                draggingSlider = false;
                return MouseResult.CONSUMED;
            }
            return current.panel().contains(fbX, fbY) ? MouseResult.CONSUMED : MouseResult.IGNORED;
        }
        if (action != GLFW_PRESS) {
            return current.panel().contains(fbX, fbY) ? MouseResult.CONSUMED : MouseResult.IGNORED;
        }
        if (!current.panel().contains(fbX, fbY)) {
            return MouseResult.IGNORED;
        }
        if (!expanded) {
            expanded = true;
            return MouseResult.CONSUMED;
        }
        if (current.toggleHit().contains(fbX, fbY)) {
            setExpanded(false);
            return MouseResult.CONSUMED;
        }
        if (!loading && current.sliderHit().contains(fbX, fbY)) {
            draggingSlider = true;
            setSliderNormalized((fbX - current.sliderTrack().x()) / Math.max(1f, current.sliderTrack().width()));
            return MouseResult.CONSUMED;
        }
        if (current.actionButton().contains(fbX, fbY)) {
            return loading ? MouseResult.CANCEL_REQUESTED : MouseResult.RELOCATE_REQUESTED;
        }
        return MouseResult.CONSUMED;
    }

    boolean cursorMove(
            double fbX,
            double fbY,
            int fbWidth,
            int fbHeight,
            float scale,
            boolean captured) {
        if (captured || !Double.isFinite(fbX) || !Double.isFinite(fbY)) {
            draggingSlider = false;
            buttonHovered = false;
            sliderHovered = false;
            toggleHovered = false;
            return false;
        }
        Layout current = layout(fbWidth, fbHeight, scale);
        if (draggingSlider && expanded && !loading) {
            setSliderNormalized((fbX - current.sliderTrack().x()) / Math.max(1f, current.sliderTrack().width()));
            sliderHovered = true;
            buttonHovered = false;
            toggleHovered = false;
            return true;
        }
        if (!expanded) {
            toggleHovered = current.toggleHit().contains(fbX, fbY);
            sliderHovered = false;
            buttonHovered = false;
            return toggleHovered;
        }
        toggleHovered = current.toggleHit().contains(fbX, fbY);
        sliderHovered = !loading && current.sliderHit().contains(fbX, fbY);
        buttonHovered = current.actionButton().contains(fbX, fbY);
        return current.panel().contains(fbX, fbY);
    }

    KeyResult handleKey(int key, int action, int modifiers, boolean captured) {
        int disallowedMods = GLFW_MOD_ALT | GLFW_MOD_CONTROL | GLFW_MOD_SUPER;
        if ((modifiers & disallowedMods) != 0) {
            return KeyResult.IGNORED;
        }
        if (key == GLFW_KEY_G && action == GLFW_PRESS) {
            if (captured) {
                setExpanded(true);
                return KeyResult.RELEASE_AND_EXPAND;
            }
            setExpanded(!expanded);
            return KeyResult.CONSUMED;
        }
        if (!captured && expanded && !loading && (action == GLFW_PRESS || action == GLFW_REPEAT)) {
            if (key == GLFW_KEY_LEFT_BRACKET) {
                stepSlider(-1);
                return KeyResult.CONSUMED;
            }
            if (key == GLFW_KEY_RIGHT_BRACKET) {
                stepSlider(1);
                return KeyResult.CONSUMED;
            }
        }
        return KeyResult.IGNORED;
    }

    void clearHover() {
        draggingSlider = false;
        buttonHovered = false;
        sliderHovered = false;
        toggleHovered = false;
    }

    String renderSignature(CameraLocation location, int fbWidth, int fbHeight, float scale) {
        Objects.requireNonNull(location, "location");
        float s = Math.clamp(scale, 1.0f, 2.0f);
        return expanded
                + "|" + profile.name()
                + "|" + selectedIndex
                + "|" + loading
                + "|" + statusText
                + "|" + buttonHovered
                + "|" + sliderHovered
                + "|" + toggleHovered
                + "|" + draggingSlider
                + "|" + location.worldX() + "," + location.worldY() + "," + location.worldZ()
                + "|" + location.chunkX() + "," + location.chunkZ()
                + "|" + fbWidth + "x" + fbHeight + "@" + s;
    }

    private int[] sidesArray() {
        return profile == ViewerPerformanceProfile.ENHANCED ? ENHANCED_SIDES : BASIC_SIDES;
    }

    private static int nearestIndex(int[] sides, double value) {
        int bestIndex = 0;
        double bestDiff = Double.MAX_VALUE;
        for (int i = 0; i < sides.length; i++) {
            double diff = Math.abs(sides[i] - value);
            if (diff < bestDiff) {
                bestDiff = diff;
                bestIndex = i;
            }
        }
        return bestIndex;
    }

    record CameraLocation(long worldX, int worldY, long worldZ, int chunkX, int chunkZ) {
    }

    record Rect(float x, float y, float width, float height) {
        boolean contains(double px, double py) {
            return width > 0 && height > 0
                    && px >= x && px <= x + width
                    && py >= y && py <= y + height;
        }
    }

    record Layout(
            Rect panel,
            Rect toggleHit,
            Rect sliderTrack,
            Rect sliderHit,
            Rect actionButton,
            float scale,
            boolean expanded) {
    }

    enum MouseResult {
        IGNORED,
        CONSUMED,
        RELOCATE_REQUESTED,
        CANCEL_REQUESTED
    }

    enum KeyResult {
        IGNORED,
        CONSUMED,
        RELEASE_AND_EXPAND
    }
}
