package rip.antimatter.shaders.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;

/**
 * The sky below vanilla's sky disc. Vanilla's disc (a fan at y = 16 reaching 512 blocks out) covers only directions
 * more than about 1.8 degrees above the horizon; everything lower keeps the clear colour, so a pack's
 * gbuffers_skybasic, which computes the sky from the view direction, never runs there and a hard band shows between
 * its sky and the fog colour near the horizon. Right after the disc, the same program draws a small closed cylinder
 * around the camera (side up to 5 degrees above the horizon, a cap straight down): every direction of the lower sky
 * gets the pack's sky. Close to the camera so no far plane clips it; the sky writes no depth, so terrain covers it as
 * it covers the disc. One static buffer, built once. Render thread only.
 */
public final class Horizon {
    /** Debug: vanilla's disc only ({@code -Dantimatter_shaders.noHorizon=true}). */
    public static final boolean OFF = Boolean.getBoolean("antimatter_shaders.noHorizon");
    private static final int SEGMENTS = 16;
    private static final float RADIUS = 16f;
    /** Top of the side: 5 degrees above the horizon at the radius, overlapping the disc (same colour per direction). */
    private static final float TOP = (float) (RADIUS * Math.tan(Math.toRadians(5.0)));
    private static final float BOTTOM = -RADIUS;
    private static VertexBuffer buffer;

    private Horizon() {
    }

    /** Draws the lower sky with the sky disc's shader, matrices and state (called right after the disc). */
    public static void draw(Matrix4f modelView, Matrix4f projection, ShaderInstance shader) {
        if (buffer == null) {
            build();
        }
        buffer.bind();
        buffer.drawWithShader(modelView, projection, shader);
        VertexBuffer.unbind();
    }

    private static void build() {
        BufferBuilder b = Tesselator.getInstance().getBuilder();
        b.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION);
        for (int i = 0; i < SEGMENTS; i++) {
            double a0 = Math.PI * 2 * i / SEGMENTS;
            double a1 = Math.PI * 2 * (i + 1) / SEGMENTS;
            float x0 = (float) (Math.cos(a0) * RADIUS);
            float z0 = (float) (Math.sin(a0) * RADIUS);
            float x1 = (float) (Math.cos(a1) * RADIUS);
            float z1 = (float) (Math.sin(a1) * RADIUS);
            // side (both windings: culling may be on)
            quad(b, x0, z0, x1, z1);
            quad(b, x1, z1, x0, z0);
            // bottom cap
            b.addVertex(0f, BOTTOM, 0f);
            b.addVertex(x0, BOTTOM, z0);
            b.addVertex(x1, BOTTOM, z1);
            b.addVertex(0f, BOTTOM, 0f);
            b.addVertex(x1, BOTTOM, z1);
            b.addVertex(x0, BOTTOM, z0);
        }
        MeshData mesh = b.buildOrThrow();
        buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
        buffer.bind();
        buffer.upload(mesh);
        VertexBuffer.unbind();
    }

    private static void quad(BufferBuilder b, float x0, float z0, float x1, float z1) {
        b.addVertex(x0, BOTTOM, z0);
        b.addVertex(x1, BOTTOM, z1);
        b.addVertex(x1, TOP, z1);
        b.addVertex(x0, BOTTOM, z0);
        b.addVertex(x1, TOP, z1);
        b.addVertex(x0, TOP, z0);
    }
}
