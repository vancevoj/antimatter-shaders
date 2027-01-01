package rip.antimatter.shaders.render;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.api.ShaderBridge;
import rip.antimatter.frame.VisibleSections;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * One short-lived sample of all three opaque layers, including their depth
 * and temporal sampling phase. Only the terrain store's indirect draws can
 * use it. Leave the sky, liquids, moving objects and mod callbacks live.
 */
final class TerrainSample {
    private static final String VERTEX = "bb31d018141d1aaec17dcaa8908fa8bcbf0ae33bd2dc5cc29b0135d0064436e2";
    private static final String FRAGMENT = "7fabbe420b39039f5f712e007a0f9ae3d720eb1231d8e12d5939c5527c62150e";
    private static final int SOLID = Roles.ST_TERRAIN_SOLID;
    private static final int LAST = Roles.ST_TERRAIN_CUTOUT;
    private final Matrix4f view = new Matrix4f(), projection = new Matrix4f();
    private final TerrainSampleStorage store = new TerrainSampleStorage();
    private final Pipeline p;
    private long captured, tick, mesh, shadow;
    private boolean tickCovered, crossed;
    private int frame = -1, generation, refills, jitter, depth, currentDepth, layer, seen;
    private int light, light2;
    private double x, y, z;
    private boolean candidate, reuse, restored, failed, reported;
    private int captures, replays, tickReplays;

    private TerrainSample(Pipeline p) {
        this.p = p;
    }

    static TerrainSample create(Pipeline p, Map<String, List<String>> stages) throws IOException {
        if (Boolean.getBoolean("antimatter_shaders.fullNearTerrain") || !Card.now().samples()) return null;
        ShaderPack.Program a = p.pack.resolve(p.folder, "gbuffers_terrain_solid");
        ShaderPack.Program b = p.pack.resolve(p.folder, "gbuffers_terrain_cutout");
        // The verified stages write exactly 0, 6, 5 and standard depth, without
        // image side effects. Unknown programs, options and vertex waves stay live.
        if (a == null || b == null || a.gsh() != null || b.gsh() != null
                || !a.vsh().equals(b.vsh()) || !a.fsh().equals(b.fsh())
                || !known(stages.get(a.vsh()), VERTEX) || !known(stages.get(a.fsh()), FRAGMENT)) return null;
        Log.info("Coherent terrain samples available for " + a.name());
        return new TerrainSample(p);
    }

    private static boolean known(List<String> source, String hash) {
        if (source == null) return false;
        String text = String.join("\n", source);
        return RayLoops.matches(text, 0, text.length(), hash);
    }

    static boolean fresh(int frames, long ns) {
        return frames > 0 && frames <= 4 && ns >= 0 && ns < 16_000_000L;
    }

    // One frame containing a tick can take longer just getting to
    // rendering. Count that work inside a hard 20 ms maximum.
    static boolean fresh(int frames, long ns, boolean crossed) {
        return crossed ? frames > 0 && frames <= 5 && ns >= 0 && ns < 20_000_000L : fresh(frames, ns);
    }

    // At a tick boundary allow just the first frame to consume the
    // previous sample. The next draw must refresh even if the view is still.
    static boolean validTick(long step, boolean covered) {
        return !covered && (step == 0 || step == 1);
    }

    static boolean sameView(Matrix4f a, Matrix4f b, Matrix4f proj, int height) {
        // Use the distant rotation bound at twice the actual height, at
        // most 0.24 pixels even at a corner. Never allow translation.
        return DhLand.still(a, b, proj, height * 2, 0, 0, 0, 0);
    }

    // Only the cumulative drift since capture gets extra room at a
    // tick. Consecutive frames still need to agree within 0.24 pixels.
    static boolean withinCapture(Matrix4f a, Matrix4f b, Matrix4f proj, int height, boolean crossed) {
        return crossed ? DhLand.still(a, b, proj, height, 0, 0, 0, 0) : sameView(a, b, proj, height);
    }

    void begin(int mainDepth) {
        layer = seen = 0;
        candidate = reuse = restored = false;
        var s = p.state;
        var level = Minecraft.getInstance().level;
        currentDepth = mainDepth;
        if (failed || mainDepth == 0 || level == null || s.frameTime > 0.012f
                || p.targets.width <= 0 || p.targets.height <= 0
                || (long) p.targets.width * p.targets.height > 4_200_000
                || s.eyeInWater != 0 || s.heavyFog || s.nightVision != 0 || s.blindness != 0
                || s.darkness != 0 || s.rain != 0 || s.thunder != 0 || level.getSkyFlashTime() > 0
                || s.camX != s.prevCamX || s.camY != s.prevCamY || s.camZ != s.prevCamZ
                || !s.projection.equals(s.prevProjection)
                || !sameView(s.modelView, s.prevModelView, s.projection, p.targets.height)
                || p.uniforms.terrainPhase() < 0) {
            frame = -1;
            return;
        }
        candidate = true;
        long step = level.getGameTime() - tick;
        crossed = step == 1;
        reuse = frame >= 0 && fresh(s.frameCounter - frame, System.nanoTime() - captured, crossed)
                && depth == mainDepth && generation == p.allocGen && validTick(step, tickCovered)
                && x == s.camX && y == s.camY && z == s.camZ && light == s.heldLight && light2 == s.heldLight2
                && s.projection.equals(projection) && withinCapture(s.modelView, view, projection, p.targets.height, crossed)
                && unchanged();
        if (reuse) p.uniforms.repeatTerrainPhase(jitter);
    }

    private boolean unchanged() {
        return mesh == ShaderBridge.terrainVersion() && refills == VisibleSections.refills()
                && shadow == p.shadow.lastPublication();
    }

    void layer(int stage) {
        layer = candidate && stage >= SOLID && stage <= LAST ? stage : 0;
    }

    boolean skipDraw() {
        if (layer == 0 || !p.inWorld || Draw.phase != Draw.WORLD) return false;
        if (seen == 0) {
            if (layer != SOLID) {
                candidate = reuse = false;
                return false;
            }
            // Recheck after shadow and visibility work for this frame.
            if (reuse && unchanged()) {
                restored = store.restore();
                if (restored) {
                    replays++;
                    if (crossed) {
                        tickCovered = true;
                        if (++tickReplays == 1) Log.info("First tick covered by a recent opaque sample");
                    }
                    if (!reported) {
                        Log.info("First coherent opaque terrain sample reused");
                        reported = true;
                    }
                }
            }
        }
        seen |= 1 << (layer - SOLID);
        return restored;
    }

    void endLayer() {
        int stage = layer;
        layer = 0;
        if (stage != LAST || !candidate || restored) return;
        candidate = false;
        frame = -1;
        if (seen != 7 || !p.errors.isEmpty()) return;
        var s = p.state;
        try {
            store.capture(p.targets, currentDepth);
        } catch (RuntimeException | LinkageError error) {
            failed = true;
            store.close();
            Log.warn("Drawing live terrain after storage failure " + error.getMessage());
            return;
        }
        captures++;
        captured = System.nanoTime();
        tickCovered = false;
        tick = Minecraft.getInstance().level.getGameTime();
        frame = s.frameCounter;
        generation = p.allocGen;
        refills = VisibleSections.refills();
        mesh = ShaderBridge.terrainVersion();
        shadow = p.shadow.lastPublication();
        depth = currentDepth;
        x = s.camX;
        y = s.camY;
        z = s.camZ;
        light = s.heldLight;
        light2 = s.heldLight2;
        view.set(s.modelView);
        projection.set(s.projection);
        jitter = p.uniforms.terrainPhase();
    }

    void close() {
        if (captures > 0) Log.info("Opaque terrain samples saved " + captures + ", reused " + replays + ", tick hits " + tickReplays);
        store.close();
    }
}
