package com.mcworldexplorer.viewer.lwjgl;

import com.mcworldexplorer.voxel.render.lwjgl.VoxelShaderProgram;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;

import static org.lwjgl.opengl.GL33.*;

/**
 * Lightweight top-right HUD overlay in the LWJGL 3D window for anchor coordinate display,
 * chunk radius slider adjustment, and on-demand relocation triggering.
 */
final class ViewerRelocateOverlay implements AutoCloseable {
    private final VoxelShaderProgram shader;
    private int vao;
    private int vbo;
    private int texture;
    private int imageWidth;
    private int imageHeight;
    private String previousIdentity = "";

    ViewerRelocateOverlay() throws IOException {
        shader = new VoxelShaderProgram();
        try {
            vao = glGenVertexArrays();
            vbo = glGenBuffers();
            texture = glGenTextures();
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glBufferData(GL_ARRAY_BUFFER, 6L * 5 * Float.BYTES, GL_DYNAMIC_DRAW);
            glVertexAttribPointer(0, 3, GL_FLOAT, false, 5 * Float.BYTES, 0L);
            glEnableVertexAttribArray(0);
            glVertexAttribPointer(2, 2, GL_FLOAT, false, 5 * Float.BYTES, 3L * Float.BYTES);
            glEnableVertexAttribArray(2);
            glBindTexture(GL_TEXTURE_2D, texture);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        } finally {
            glBindVertexArray(0);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
        }
    }

    void draw(
            int fbWidth,
            int fbHeight,
            float scale,
            ViewerRelocateState state,
            ViewerRelocateState.CameraLocation location) {
        if (fbWidth <= 0 || fbHeight <= 0) {
            return;
        }
        ViewerRelocateState.Layout layout = state.layout(fbWidth, fbHeight, scale);
        String identity = state.renderSignature(location, fbWidth, fbHeight, scale);
        if (!identity.equals(previousIdentity)) {
            upload(state, location, layout);
            previousIdentity = identity;
        }
        if (imageWidth <= 0 || imageHeight <= 0) {
            return;
        }
        boolean depth = glIsEnabled(GL_DEPTH_TEST);
        boolean cull = glIsEnabled(GL_CULL_FACE);
        boolean blend = glIsEnabled(GL_BLEND);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_CULL_FACE);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        try {
            shader.use();
            shader.setMvp(new Matrix4f().ortho2D(0, fbWidth, fbHeight, 0));
            shader.setOffset(0, 0);
            shader.setColor(0xFFFFFF, 1);
            shader.setShaded(false);
            shader.setTextured(true);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, texture);
            glBindVertexArray(vao);
            quad(layout.panel().x(), layout.panel().y(), imageWidth, imageHeight);
        } finally {
            glBindVertexArray(0);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            if (!blend) {
                glDisable(GL_BLEND);
            }
            if (depth) {
                glEnable(GL_DEPTH_TEST);
            }
            if (cull) {
                glEnable(GL_CULL_FACE);
            }
        }
    }

    private void quad(float x, float y, float w, float h) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var vertices = stack.floats(
                    x, y, 0, 0, 0,
                    x + w, y, 0, 1, 0,
                    x + w, y + h, 0, 1, 1,
                    x, y, 0, 0, 0,
                    x + w, y + h, 0, 1, 1,
                    x, y + h, 0, 0, 1);
            glBindBuffer(GL_ARRAY_BUFFER, vbo);
            glBufferSubData(GL_ARRAY_BUFFER, 0, vertices);
            glDrawArrays(GL_TRIANGLES, 0, 6);
        }
    }

    private void upload(
            ViewerRelocateState state,
            ViewerRelocateState.CameraLocation location,
            ViewerRelocateState.Layout layout) {
        float s = layout.scale();
        ViewerRelocateState.Rect panel = layout.panel();
        imageWidth = Math.max(1, Math.round(panel.width()));
        imageHeight = Math.max(1, Math.round(panel.height()));

        BufferedImage image = new BufferedImage(imageWidth, imageHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            int arc = Math.round(10 * s);
            g.setColor(new Color(24, 31, 40, 232));
            g.fillRoundRect(0, 0, imageWidth, imageHeight, arc, arc);
            g.setColor(new Color(74, 92, 114, 180));
            g.setStroke(new BasicStroke(Math.max(1.0f, s)));
            g.drawRoundRect(0, 0, imageWidth - 1, imageHeight - 1, arc, arc);

            Font bodyFont = new Font("Microsoft YaHei UI", Font.PLAIN, Math.round(12 * s));
            Font titleFont = new Font("Microsoft YaHei UI", Font.BOLD, Math.round(13 * s));

            if (!layout.expanded()) {
                g.setFont(titleFont);
                g.setColor(state.toggleHovered() ? new Color(138, 194, 255) : new Color(244, 246, 248));
                FontMetrics fm = g.getFontMetrics();
                String label = state.loading() ? "G 重定位中…" : "G 重定位";
                int tx = Math.max(4, (imageWidth - fm.stringWidth(label)) / 2);
                int ty = (imageHeight - fm.getHeight()) / 2 + fm.getAscent();
                g.drawString(label, tx, ty);
            } else {
                int pad = Math.round(10 * s);
                int lineH = Math.round(18 * s);
                int y = pad;

                g.setFont(titleFont);
                FontMetrics titleMetrics = g.getFontMetrics();
                g.setColor(new Color(244, 246, 248));
                g.drawString("重定位视口", pad, y + titleMetrics.getAscent());

                g.setFont(bodyFont);
                FontMetrics bodyMetrics = g.getFontMetrics();
                String toggleText = "收起 [G]";
                g.setColor(state.toggleHovered() ? new Color(138, 194, 255) : new Color(176, 190, 206));
                int toggleW = bodyMetrics.stringWidth(toggleText);
                g.drawString(toggleText, imageWidth - pad - toggleW, y + bodyMetrics.getAscent());

                y += lineH + Math.round(4 * s);
                String coordLine = String.format(
                        "X %d · Y %d · Z %d · 区块 (%d, %d)",
                        location.worldX(),
                        location.worldY(),
                        location.worldZ(),
                        location.chunkX(),
                        location.chunkZ());
                g.setColor(new Color(216, 226, 236));
                g.drawString(fitText(bodyMetrics, coordLine, imageWidth - pad * 2), pad, y + bodyMetrics.getAscent());

                y += lineH + Math.round(3 * s);
                g.setColor(new Color(164, 198, 240));
                g.drawString(fitText(bodyMetrics, state.rangeLabel(), imageWidth - pad * 2), pad, y + bodyMetrics.getAscent());

                ViewerRelocateState.Rect track = layout.sliderTrack();
                int trackX = Math.round(track.x() - panel.x());
                int trackY = Math.round(track.y() - panel.y());
                int trackW = Math.max(16, Math.round(track.width()));
                int trackH = Math.max(4, Math.round(track.height()));
                int trackArc = Math.round(3 * s);

                g.setColor(new Color(58, 71, 88));
                g.fillRoundRect(trackX, trackY, trackW, trackH, trackArc, trackArc);

                double fraction = state.sliderFraction();
                int fillW = Math.max(trackH, (int) Math.round(trackW * fraction));
                g.setColor(state.loading() ? new Color(92, 118, 150) : new Color(64, 148, 244));
                g.fillRoundRect(trackX, trackY, fillW, trackH, trackArc, trackArc);

                int count = state.sideCount();
                if (count > 1) {
                    int tickR = Math.max(2, Math.round(2 * s));
                    for (int i = 0; i < count; i++) {
                        int tx = trackX + (int) Math.round((double) i / (count - 1) * trackW);
                        g.setColor(i <= state.selectedIndex() ? new Color(194, 224, 255) : new Color(115, 130, 148));
                        g.fillOval(tx - tickR / 2, trackY + trackH / 2 - tickR / 2, tickR, tickR);
                    }
                }

                int knobR = Math.round(6 * s);
                int knobX = trackX + (int) Math.round(trackW * fraction);
                int knobY = trackY + trackH / 2;
                g.setColor(state.sliderHovered() || state.draggingSlider()
                        ? new Color(255, 255, 255)
                        : new Color(230, 238, 248));
                g.fillOval(knobX - knobR, knobY - knobR, knobR * 2, knobR * 2);

                if (!state.statusText().isEmpty()) {
                    int statusY = Math.round(layout.actionButton().y() - panel.y() - Math.round(22 * s));
                    g.setColor(state.loading() ? new Color(172, 212, 255) : new Color(242, 178, 122));
                    g.drawString(fitText(bodyMetrics, state.statusText(), imageWidth - pad * 2),
                            pad, statusY + bodyMetrics.getAscent());
                }

                ViewerRelocateState.Rect btn = layout.actionButton();
                int btnX = Math.round(btn.x() - panel.x());
                int btnY = Math.round(btn.y() - panel.y());
                int btnW = Math.round(btn.width());
                int btnH = Math.round(btn.height());
                int btnArc = Math.round(7 * s);

                Color btnBg;
                if (state.loading()) {
                    btnBg = state.buttonHovered() ? new Color(188, 72, 72) : new Color(152, 56, 56);
                } else {
                    btnBg = state.buttonHovered() ? new Color(56, 132, 224) : new Color(36, 94, 176);
                }
                g.setColor(btnBg);
                g.fillRoundRect(btnX, btnY, btnW, btnH, btnArc, btnArc);

                g.setFont(titleFont);
                FontMetrics btnMetrics = g.getFontMetrics();
                String btnLabel = state.loading() ? "取消重定位" : "以此为中心重定位";
                g.setColor(Color.WHITE);
                int labelX = btnX + Math.max(4, (btnW - btnMetrics.stringWidth(btnLabel)) / 2);
                int labelY = btnY + (btnH - btnMetrics.getHeight()) / 2 + btnMetrics.getAscent();
                g.drawString(btnLabel, labelX, labelY);
            }
        } finally {
            g.dispose();
        }

        ByteBuffer pixels = MemoryUtil.memAlloc(imageWidth * imageHeight * 4);
        try {
            for (int py = 0; py < imageHeight; py++) {
                for (int px = 0; px < imageWidth; px++) {
                    int argb = image.getRGB(px, py);
                    pixels.put((byte) (argb >> 16))
                            .put((byte) (argb >> 8))
                            .put((byte) argb)
                            .put((byte) (argb >> 24));
                }
            }
            pixels.flip();
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, texture);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, imageWidth, imageHeight, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    private static String fitText(FontMetrics metrics, String text, int width) {
        if (metrics.stringWidth(text) <= width) {
            return text;
        }
        int low = 0;
        int high = text.length();
        while (low < high) {
            int middle = (low + high + 1) / 2;
            if (metrics.stringWidth(text.substring(0, middle) + "…") <= width) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        if (low > 0 && Character.isHighSurrogate(text.charAt(low - 1))) {
            low--;
        }
        return text.substring(0, low) + "…";
    }

    @Override
    public void close() {
        if (texture != 0) {
            glDeleteTextures(texture);
        }
        if (vbo != 0) {
            glDeleteBuffers(vbo);
        }
        if (vao != 0) {
            glDeleteVertexArrays(vao);
        }
        texture = 0;
        vbo = 0;
        vao = 0;
        shader.close();
    }
}
