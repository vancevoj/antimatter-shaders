package rip.antimatter.shaders;

import rip.antimatter.core.Config;
import rip.antimatter.core.Feature;
import rip.antimatter.early.HardwareDefaults;
import rip.antimatter.shading.Pack;
import rip.antimatter.shaders.pack.ShadowLimit;
import rip.antimatter.shaders.gui.Notice;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.PackSource;
import rip.antimatter.shaders.pack.ShaderPack;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.lwjgl.opengl.GLContext;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL13.*;
import static org.lwjgl.opengl.GL14.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/** Runs a local shader pack in the game's OpenGL compatibility context. */
final class FilePack implements AutoCloseable {
    private final LegacyRenderer host;
    private final Pack.Device device;
    private final Screen screen;
    private final Camera camera;
    private final int dimension;
    private final ShadowLimit limit = quality();
    private long revision = Config.revision();
    private final Map<PackInfo.Program, PackProgram> linked = new LinkedHashMap<>();
    private final List<PackInfo.Program> queue = new ArrayList<>();
    private FutureTask<Read> pending;
    private PackInfo info;
    private PackTargets targets;
    private PackTextures textures;
    private PackUniforms uniforms;
    private PackMaterials materials;
    private int draw, read, previous, frames;
    private boolean active, inLayer, pushed, translucent, ready;
    private PackInfo.Program ground, lake;
    private PackProgram terrain, water, merge;
    private boolean drawingLand, outerDepth;
    private PackLand land;
    private final FloatBuffer original = Buffers.floats(16);
    private float originalFar;
    private boolean shared, lightMatrix;

    private static final class Read {
        final PackInfo info;
        final PackMaterials materials;

        Read(Path path, String options, String world, Map<String, String> macros, ShadowLimit limit) throws IOException {
            try (PackSource source = PackSource.open(path)) {
                if (source == null) throw new IOException("No shaders folder in " + path.getFileName());
                ShaderPack pack = ShaderPack.load(source, macros, options);
                pack.shadowLimit = limit;
                info = PackInfo.read(pack, pack.folderFor(world));
                materials = new PackMaterials(pack);
                pack.forget();
            }
        }
    }

    FilePack(LegacyRenderer host, PackSettings settings, Pack.Device device, Screen screen, Camera camera, int dimension) throws IOException {
        if (!GLContext.getCapabilities().OpenGL30) throw new IOException("Shader packs need OpenGL 3.0");
        this.host = host;
        this.device = device;
        this.screen = screen;
        this.camera = camera;
        this.dimension = dimension;
        Path path = settings.archive(settings.selected());
        String options = settings.settings(settings.selected());
        String world = dimension == -1 ? "minecraft:the_nether" : dimension == 1 ? "minecraft:the_end" : "minecraft:overworld";
        Map<String, String> definitions = macros();
        pending = new FutureTask<>(() -> new Read(path, options, world, definitions, limit));
        Thread worker = new Thread(pending, "Antimatter shader reader");
        worker.setDaemon(true);
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
        Notice.say("Reading " + settings.display(settings.selected()));
    }

    private static ShadowLimit quality() {
        String mode = Config.text(HardwareDefaults.SHADOW_KEY, "auto");
        if ("75".equals(mode)) return new ShadowLimit(mode, 75, HardwareDefaults.SHADOW_75_DISTANCE, "Shadow Quality");
        if ("50".equals(mode)) return new ShadowLimit(mode, 50, HardwareDefaults.SHADOW_50_DISTANCE, "Shadow Quality");
        if (!"auto".equals(mode)) return ShadowLimit.NONE;
        int[] choice = HardwareDefaults.autoShadow(HardwareDefaults.previewClass());
        return new ShadowLimit(mode, choice[0], choice[1], "graphics card");
    }

    boolean changed() {
        if (revision == Config.revision()) return false;
        revision = Config.revision();
        return !limit.sameAs(quality());
    }

    private static int version(String text) {
        if (text == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)\\.(\\d)(\\d?)").matcher(text);
        if (!m.find()) return 0;
        return Integer.parseInt(m.group(1) + m.group(2) + (m.group(3).isEmpty() ? "0" : m.group(3)));
    }

    static Map<String, String> macros() {
        Set<String> extensions = new HashSet<>();
        String text = glGetString(GL_EXTENSIONS);
        if (text != null) extensions.addAll(Arrays.asList(text.split(" ")));
        Map<String,String> flags = ShaderPack.standardMacros(version(glGetString(GL_VERSION)), version(glGetString(GL_SHADING_LANGUAGE_VERSION)),
                glGetString(GL_VENDOR), glGetString(GL_RENDERER), extensions);
        PackBiomes.flags(flags);
        return flags;
    }

    boolean ready() { return ready; }
    boolean oldLighting() { return info == null || info.oldLighting; }
    boolean separateAo() { return info != null && info.separateAo; }
    boolean clouds() { return info != null && "off".equals(info.clouds); }

    void stitch(Map<String,float[]> regions) {
        if (materials != null) materials.stitch(regions, host.atlasWidth, host.atlasHeight);
        if (land != null) land.stitch(regions, materials);
    }

    int material(float u, float v) { return materials == null ? 0 : materials.lookup(u, v); }

    private boolean prepare(Map<String,float[]> regions) throws IOException {
        if (ready) return true;
        if (pending != null) {
            if (!pending.isDone()) return false;
            try {
                Read result = pending.get();
                info = result.info;
                materials = result.materials;
            } catch (ExecutionException ex) {
                throw new IOException("Cannot read " + host.name() + ": " + ex.getCause().getMessage(), ex.getCause());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("Pack loading interrupted", ex);
            }
            pending = null;
            if (!info.images.isEmpty() || !info.buffers.isEmpty())
                throw new IOException("This shader pack needs image or storage buffers");
            Set<PackInfo.Program> used = new LinkedHashSet<>(info.geometry.values());
            for (List<PackInfo.Program> programs : info.passes.values()) used.addAll(programs);
            for (PackInfo.Program p : used) {
                if (!p.computes.isEmpty()) throw new IOException("This shader pack needs compute shaders");
                if (!p.sources.isEmpty()) queue.add(p);
            }
            if (queue.isEmpty()) throw new IOException("No shader programs for this dimension");
            ground = info.geometry.get("gbuffers_terrain_cutout");
            if (ground == null) ground = info.geometry.get("gbuffers_terrain");
            lake = info.geometry.get("gbuffers_water");
            uniforms = new PackUniforms(info, camera);
            stitch(regions);
        }
        // One driver link per game frame. The player can cancel from the menu.
        if (linked.size() < queue.size()) {
            Notice.building(host.name(), linked.size(), queue.size());
            PackInfo.Program p = queue.get(linked.size());
            linked.put(p, new PackProgram(info.pack, p));
            if (p != ground && p != lake) p.sources.clear();
            return false;
        }
        queue.clear();
        ready = true;
        device.rebuild();
        Notice.say(host.name() + " on");
        return true;
    }

    private boolean readyLand(Map<String,float[]> regions) throws IOException {
        shared = false;
        if (host.landRange <= 0 || ground == null || lake == null) return true;
        if (land == null) {
            land = new PackLand();
            land.stitch(regions, materials);
        }
        if (merge == null) {
            merge = PackLand.merge(info);
            return false;
        }
        if (terrain == null) {
            terrain = new PackProgram(info.pack, ground, true, false);
            if (ground != lake) ground.sources.clear();
            return false;
        }
        if (water == null) {
            try {
                water = new PackProgram(info.pack, lake, true, true);
            } catch (IOException tile) {
                // An unusual texture overload can still use the atlas centre.
                if (lake.sources.size() != 2) throw tile;
                water = new PackProgram(info.pack, lake, true, true, false);
            }
            lake.sources.clear();
            return false;
        }
        FloatBuffer m = camera.projection;
        float near = m.get(14) / (m.get(10) - 1);
        originalFar = m.get(14) / (m.get(10) + 1);
        if (!(near > 0 && originalFar > near)) return true;
        for (int i = 0; i < 16; i++) original.put(i, m.get(i));
        float far = Math.max(originalFar, host.landRange * 1.5f + 512);
        m.put(10, -(far+near)/(far-near)).put(14, -2*far*near/(far-near));
        shared = camera.invert(m, camera.clip);
        return true;
    }

    boolean sharedDepth() { return active && shared; }

    int distant(boolean wet) {
        if (!sharedDepth()) return -1;
        end();
        if (wet) opaque();
        device.sync();
        previous = glGetInteger(GL_CURRENT_PROGRAM);
        if (previous != 0) return -1;
        device.projection(camera.projection);
        inLayer = true;
        PackInfo.Program p = wet ? lake : ground;
        PackProgram shader = wet ? water : terrain;
        targets.output(targets.scene, p.drawBuffers, targets.depth[0], false);
        glPushAttrib(GL_COLOR_BUFFER_BIT | GL_POLYGON_BIT | GL_TEXTURE_BIT | GL_TRANSFORM_BIT);
        pushed = true;
        if (wet) {
            glEnable(GL_BLEND);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO);
        } else glDisable(GL_BLEND);
        cutout(p, !wet);
        blends(p);
        // The real terrain renderer normally activates the 16 by 16 lightmap.
        // The outer draw precedes that call and needs the same half texel offset.
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, host.lightmap());
        glMatrixMode(GL_TEXTURE);
        glPushMatrix();
        lightMatrix = true;
        glLoadIdentity();
        glScalef(1/256f, 1/256f, 1/256f);
        glTranslatef(8, 8, 8);
        glMatrixMode(GL_MODELVIEW);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, host.atlas);
        bind(shader, p, "gbuffers", wet ? 17 : 10);
        drawingLand = !wet;
        return land.bind(shader, originalFar, info);
    }

    boolean begin(int w, int h, FloatBuffer fog, Map<String,float[]> regions) throws IOException {
        if (!Feature.TERRAIN.on() || !Feature.GL.on())
            throw new IOException("Enable Terrain renderer in Advanced and reload the pack.");
        if (!prepare(regions) || !readyLand(regions)) return false;
        draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        screen.begin();
        try {
            if (targets == null || targets.width != w || targets.height != h) {
                try (Unpack pixels = new Unpack()) {
                    if (targets != null) targets.close();
                    targets = new PackTargets(info, w, h);
                    if (textures == null) textures = new PackTextures(info, targets);
                    else textures.buffers = targets;
                }
                frames = 0;
            }
            if (frames == 0) camera.keep();
            uniforms.frame(host, w, h, dimension, materials.item(host.itemName, host.heldItem), fog);
            targets.clear(fog);
            if (frames == 0) passes("setup");
            passes("begin");
            if (info.shadow.on) {
                shadows();
                passes("shadowcomp");
            }
            passes("prepare");
        } finally { screen.end(); }
        active = true;
        translucent = outerDepth = false;
        targets.view();
        return true;
    }

    private void bind(PackInfo.Program program, String group, int stage) {
        PackProgram shader = linked.get(program);
        if (shader == null) throw new IllegalStateException("No program for " + program.name);
        bind(shader, program, group, stage);
    }

    private void bind(PackProgram shader, PackInfo.Program program, String group, int stage) {
        device.program(shader.id);
        uniforms.set("renderStage", stage);
        uniforms.set("alphaTestRef", Float.isNaN(program.alphaTest) ? .1f : program.alphaTest);
        uniforms.apply(shader);
        textures.bind(shader, group);
    }

    private static void blends(PackInfo.Program p) {
        if (p.blend == null) return;
        PackInfo.Blend all = p.blend.get(-1);
        if (all != null) {
            if (all.off) glDisable(GL_BLEND);
            else {
                glEnable(GL_BLEND);
                glBlendFuncSeparate(all.src, all.dst, all.srcAlpha, all.dstAlpha);
            }
        }
        int[] slots = p.drawBuffers == null ? PackTargets.FIRST : p.drawBuffers;
        for (int i = 0; i < slots.length; i++) {
            PackInfo.Blend b = p.blend.get(slots[i]);
            if (b == null) continue;
            if (b.off) glDisablei(GL_BLEND, i);
            else {
                glEnablei(GL_BLEND, i);
                if (GLContext.getCapabilities().OpenGL40)
                    org.lwjgl.opengl.GL40.glBlendFuncSeparatei(i, b.src, b.dst, b.srcAlpha, b.dstAlpha);
            }
        }
    }

    private static void cutout(PackInfo.Program p, boolean mixed) {
        float ref = Float.isNaN(p.alphaTest) ? mixed ? .1f : -1f : p.alphaTest;
        if (ref < 0) glDisable(GL_ALPHA_TEST);
        else {
            glAlphaFunc(GL_GREATER, ref);
            glEnable(GL_ALPHA_TEST);
        }
    }

    private void shadows() {
        PackInfo.Program p = info.geometry.get("shadow_solid");
        if (p == null) p = info.geometry.get("shadow");
        if (p == null || !info.shadow.terrain) return;
        targets.output(targets.shade, p.drawBuffers, targets.shadow[0], false);
        glPushAttrib(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT | GL_POLYGON_BIT | GL_ENABLE_BIT | GL_VIEWPORT_BIT);
        int previous = glGetInteger(GL_CURRENT_PROGRAM);
        try {
            glViewport(0, 0, targets.size, targets.size);
            glDepthMask(true);
            glDepthFunc(GL_LEQUAL);
            glEnable(GL_DEPTH_TEST);
            glDisable(GL_CULL_FACE);
            glDisable(GL_BLEND);
            cutout(p, false);
            glEnable(GL_POLYGON_OFFSET_FILL);
            glPolygonOffset(1, 1);
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, host.lightmap());
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, host.atlas);
            bind(p, "gbuffers", 8);
            int reach = Math.min(host.distance + 32, Math.round(info.shadow.distance * 1.5f));
            device.cast(camera.pos[0], camera.pos[1], camera.pos[2], reach, uniforms.sunView, uniforms.sunProjection);
            targets.copyDepth(true, 1);
            for (int i = 0; i < 2; i++) if (info.shadow.mipmap[i])
                PackTargets.mip(targets.shadow[i], info.shadow.nearest[i] ? GL_NEAREST : GL_LINEAR);
            for (int i = 0; i < targets.shade.length; i++) if (info.shadow.colorMipmap[i] && targets.shade[i] != null)
                PackTargets.mip(targets.shade[i].read, targets.shade[i].filter);
        } finally {
            textures.release();
            device.program(previous);
            glPopAttrib();
        }
    }

    private void passes(String group) {
        List<PackInfo.Program> programs = info.passes.get(group);
        boolean light = group.equals("shadowcomp"), output = group.equals("final");
        PackTargets.Pair[] colors = light ? targets.shade : targets.scene;
        PackTargets.flip(colors, info.flipBefore.getOrDefault(group, 0));
        if (programs.isEmpty()) return;
        glPushAttrib(GL_CURRENT_BIT | GL_COLOR_BUFFER_BIT | GL_VIEWPORT_BIT | GL_TRANSFORM_BIT);
        glMatrixMode(GL_PROJECTION);
        glPushMatrix();
        glLoadIdentity();
        glOrtho(0, 1, 0, 1, -1, 1);
        glMatrixMode(GL_MODELVIEW);
        glPushMatrix();
        glLoadIdentity();
        glColor4f(1, 1, 1, 1);
        int previous = glGetInteger(GL_CURRENT_PROGRAM);
        try {
            for (PackInfo.Program p : programs) {
                if (!linked.containsKey(p)) continue;
                glDisable(GL_BLEND);
                if (output) {
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
                    glViewport(0, 0, targets.width, targets.height);
                } else targets.output(colors, p.drawBuffers, 0, true);
                PackTargets.mips(colors, p.mipmaps);
                if (p.scale != 1 || p.offsetX != 0 || p.offsetY != 0)
                    glViewport(Math.round(targets.width*p.offsetX), Math.round(targets.height*p.offsetY),
                            Math.max(1,Math.round(targets.width*p.scale)), Math.max(1,Math.round(targets.height*p.scale)));
                bind(p, group, 0);
                blends(p);
                quad();
                if (!output) PackTargets.flip(colors, targets.mask & ~p.flipOff | p.flipOn);
            }
        } finally {
            textures.release();
            device.program(previous);
            glMatrixMode(GL_MODELVIEW);
            glPopMatrix();
            glMatrixMode(GL_PROJECTION);
            glPopMatrix();
            glPopAttrib();
        }
    }

    private static void quad() {
        glBegin(GL_QUADS);
        glTexCoord2f(0, 0); glVertex2f(0, 0);
        glTexCoord2f(1, 0); glVertex2f(1, 0);
        glTexCoord2f(1, 1); glVertex2f(1, 1);
        glTexCoord2f(0, 1); glVertex2f(0, 1);
        glEnd();
    }

    // A coarse tile may still cover the camera while its children arrive.
    // Real opaque pixels always win. Reuse the two standard depth copies
    // before the deferred stage needs them, without another full-size image.
    private void keepOuterDepth() {
        int before = glGetInteger(GL_TEXTURE_BINDING_2D);
        try {
            targets.copyDepth(false, 2);
            glClear(GL_DEPTH_BUFFER_BIT);
            outerDepth = true;
        } finally { glBindTexture(GL_TEXTURE_2D, before); }
    }

    private void mergeDepth() {
        int old = glGetInteger(GL_CURRENT_PROGRAM);
        glPushAttrib(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT | GL_TEXTURE_BIT);
        try {
            glEnable(GL_DEPTH_TEST);
            glDepthMask(true);
            glDepthFunc(GL_ALWAYS);
            glColorMask(false, false, false, false);
            device.program(merge.id);
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, targets.depth[1]);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, targets.depth[2]);
            glUniform1i(glGetUniformLocation(merge.id, "amNear"), 1);
            glUniform1i(glGetUniformLocation(merge.id, "amFar"), 0);
            quad();
        } finally {
            device.program(old);
            glPopAttrib();
        }
    }

    private void opaque() {
        if (translucent) return;
        translucent = true;
        screen.begin();
        try {
            targets.view();
            targets.copyDepth(false, 1);
            if (outerDepth) {
                mergeDepth();
                targets.copyDepth(false, 1);
            }
            targets.copyDepth(false, 2);
            passes("deferred");
        } finally {
            screen.end();
            targets.view();
        }
    }

    void terrain(boolean water, int layer) {
        if (water) opaque();
        if (shared) device.projection(camera.projection);
        String name = water ? "gbuffers_water" : layer == 0 ? "gbuffers_terrain_solid"
                : layer == 1 ? "gbuffers_terrain_cutout_mip" : "gbuffers_terrain_cutout";
        stage(name, water ? 17 : 8 + layer);
    }

    void stage(String name, int stage) {
        end();
        if (name == null || !active) return;
        PackInfo.Program p = info.geometry.get(name);
        if (p == null && name.startsWith("gbuffers_terrain")) p = info.geometry.get("gbuffers_terrain");
        if (p == null) return;
        device.sync();
        previous = glGetInteger(GL_CURRENT_PROGRAM);
        if (previous != 0) return;
        inLayer = true;
        targets.output(targets.scene, p.drawBuffers, targets.depth[0], false);
        if (stage == 16) {
            glPushAttrib(GL_VIEWPORT_BIT | GL_COLOR_BUFFER_BIT);
            pushed = true;
            // Keep first-person depth in the central eighth of the range.
            glDepthRange(.4375, .5625);
            blends(p);
        } else if (name.startsWith("gbuffers_terrain") || name.equals("gbuffers_water")) {
            glPushAttrib(GL_COLOR_BUFFER_BIT | GL_POLYGON_BIT | GL_DEPTH_BUFFER_BIT);
            pushed = true;
            // The old translucent layer normally keeps the riverbed's depth.
            // File packs use both depths to compute absorption and reflections.
            if (stage == 17) glDepthMask(true);
            cutout(p, stage == 9 || stage == 10);
            if (stage == 8 ? info.backFaceSolid : stage == 17 ? info.backFaceTranslucent : info.backFaceCutout)
                glDisable(GL_CULL_FACE);
            blends(p);
        }
        bind(p, "gbuffers", stage);
        if (stage == 1 && dimension == 0 && info.sky) horizon();
    }

    // The flat vanilla sky mesh stops above the horizon. Cover the remaining
    // directions with the pack's sky shader, without writing world depth.
    private void horizon() {
        glPushAttrib(GL_CURRENT_BIT | GL_ENABLE_BIT | GL_DEPTH_BUFFER_BIT);
        try {
            glDepthMask(false);
            glDisable(GL_CULL_FACE);
            glDisable(GL_ALPHA_TEST);
            glDisable(GL_BLEND);
            glColor4f(host.skyRed, host.skyGreen, host.skyBlue, 1);
            glBegin(GL_QUADS);
            for (int i = 0; i < 4; i++) {
                int x = (i == 0 || i == 3) ? -16 : 16;
                int z = (i < 2) ? -16 : 16;
                glVertex3f(x, -16, z);
                glVertex3f(-z, -16, x);
                glVertex3f(-z, 6, x);
                glVertex3f(x, 6, z);
            }
            glVertex3f(-16, -16, -16);
            glVertex3f(-16, -16, 16);
            glVertex3f(16, -16, 16);
            glVertex3f(16, -16, -16);
            glEnd();
        } finally { glPopAttrib(); }
    }


    void end() {
        if (!inLayer) return;
        inLayer = false;
        device.sync();
        device.program(previous);
        if (drawingLand) {
            drawingLand = false;
            keepOuterDepth();
        }
        if (lightMatrix) {
            glActiveTexture(GL_TEXTURE1);
            glMatrixMode(GL_TEXTURE);
            glPopMatrix();
            glActiveTexture(GL_TEXTURE0);
            glMatrixMode(GL_MODELVIEW);
            lightMatrix = false;
        }
        if (pushed) {
            glPopAttrib();
            pushed = false;
        }
        textures.release();
        targets.view();
    }

    private void restore() {
        if (!active) return;
        active = false;
        if (shared) device.projection(original);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
    }

    void finish() {
        if (!active) return;
        try {
            end();
            opaque();
            screen.begin();
            try {
                passes("composite");
                if (info.passes.get("final").isEmpty()) {
                    targets.view();
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
                    glBlitFramebuffer(0, 0, targets.width, targets.height, 0, 0, targets.width, targets.height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
                } else passes("final");
                frames++;
                camera.keep();
            } finally { screen.end(); }
        } finally { restore(); }
    }

    @Override public void close() {
        if (pending != null) pending.cancel(true);
        try { end(); }
        finally {
            restore();
            for (PackProgram shader : linked.values()) shader.close();
            linked.clear();
            if (merge != null) merge.close();
            if (terrain != null) terrain.close();
            if (water != null) water.close();
            if (textures != null) textures.close();
            if (targets != null) targets.close();
        }
    }
}
