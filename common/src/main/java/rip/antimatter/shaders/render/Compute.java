package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import rip.antimatter.shaders.CrashGuard;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.Progress;
import rip.antimatter.shaders.glsl.Mend;
import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.glsl.Translations;
import rip.antimatter.shaders.glsl.Translator;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.shaders.uniform.Uniforms;
import rip.antimatter.api.ShaderBridge;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What some packs do beside drawing into their buffers: compute programs (every group of full screen programs may have
 * them, setup and begin are mostly made of them), images and storage buffers of their own, colour buffers used as images,
 * a shadow map read in two ways at once, up to eight shadowcolor buffers, geometry stages, blending by buffer. What a pack
 * asks for is read by {@link PackInfo}, the same as on 26.4.1.
 *
 * <p>Only made for a pack that has something of this in the folder in use: the others run exactly as they did before it
 * existed. Needs OpenGL 4.3. Render thread.
 */
final class Compute {
    /** Numbers of {@link Pipeline#STAGE_NAMES}, for the textures a pack puts behind names of one group only. */
    static final int PREPARE = 3, BEGIN = 4, SETUP = 5, SHADOWCOMP = 6;
    private static final int BARRIERS = GL42C.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT | GL42C.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42C.GL_FRAMEBUFFER_BARRIER_BIT
            | GL43C.GL_SHADER_STORAGE_BARRIER_BIT | GL42C.GL_COMMAND_BARRIER_BIT;
    /** A program that leaves something behind besides its outputs. */
    private static final Pattern STORES = Pattern.compile("\\bimage(?:Store|Atomic\\w*)\\s*\\(|\\batomic\\w*\\s*\\(|\\bbuffer\\s+\\w+\\s*\\{");
    private static final Pattern COLOR_IMAGE = Pattern.compile("\\bcolorimg(\\d+)\\b");

    private final Pipeline p;
    final PackInfo info;
    /** The programs that draw the light's map write into images or buffers. */
    final boolean light;
    private final Map<String, List<Pipeline.Pass>> own = new LinkedHashMap<>();
    private final Map<String, PackImage> images = new LinkedHashMap<>(), samplers = new HashMap<>();
    private final Map<Integer, Integer> buffers = new HashMap<>();
    private int nobody;
    private int width, height;
    /** Something was written that later reads have to wait for. */
    private boolean wrote;

    private Compute(Pipeline p, PackInfo info) {
        this.p = p;
        this.info = info;
        for (PackInfo.Image i : info.images) {
            PackImage m = new PackImage(i);
            images.put(i.name, m);
            if (i.sampler != null) samplers.putIfAbsent(i.sampler, m);
        }
        boolean stores = !groupOf("shadow").isEmpty() || groupOf("shadowcomp").stream().anyMatch(x -> !x.computes.isEmpty());
        for (Map.Entry<String, PackInfo.Program> e : info.geometry.entrySet()) {
            if (!stores && e.getKey().startsWith("shadow")) for (String s : e.getValue().sources.values()) stores |= STORES.matcher(String.join("\n", p.pack.live(s))).find();
        }
        light = stores;
    }

    /** OpenGL 4.3 or what it is made of. */
    static boolean here() {
        return Card.now().compute();
    }

    /** Null for a pack that does nothing of this here. */
    static Compute of(Pipeline p) throws IOException {
        return here() && asked(p.pack, p.folder) ? new Compute(p, PackInfo.read(p.pack, p.folder)) : null;
    }

    private static boolean asked(ShaderPack pack, String folder) throws IOException {
        for (String k : pack.props.keySet()) if (k.startsWith("image.") || k.startsWith("bufferObject.")) return true;
        for (String f : pack.src.list()) {
            if (!f.startsWith(folder + "/") || f.indexOf('/', folder.length() + 1) > 0 || !(f.endsWith(".csh") || f.endsWith(".fsh"))) continue;
            String name = f.substring(folder.length() + 1, f.length() - 4);
            if (f.endsWith(".csh") ? pack.enabled(folder, name) : pack.has(folder, name) && images(pack, f)) return true;
        }
        return false;
    }

    /** A drawing program that uses a colour buffer as an image. */
    private static boolean images(ShaderPack pack, String file) throws IOException {
        String text = pack.expand(file);
        return text.contains("colorimg") && COLOR_IMAGE.matcher(String.join("\n", pack.live(text))).find();
    }

    // ------------------------------------------------------------------------------------------- what there is

    private List<PackInfo.Program> groupOf(String group) {
        return info.passes.getOrDefault(group, List.of());
    }

    /** The drawing programs of a group; one without a vertex stage gets the usual one. */
    List<ShaderPack.Program> drawn(String group) {
        List<ShaderPack.Program> out = new ArrayList<>();
        for (PackInfo.Program x : groupOf(group)) {
            if (x.sources.containsKey(Stage.FRAGMENT)) out.add(new ShaderPack.Program(x.name, x.folder, x.sources.get(Stage.VERTEX), x.sources.get(Stage.GEOMETRY), x.sources.get(Stage.FRAGMENT)));
        }
        return out;
    }

    /** All programs drawn over the whole screen, final last. */
    Map<String, ShaderPack.Program> fullscreen() {
        Map<String, ShaderPack.Program> out = new LinkedHashMap<>();
        for (String g : new String[]{"begin", "prepare", "deferred", "composite", "final"}) for (ShaderPack.Program x : drawn(g)) out.put(x.name(), x);
        return out;
    }

    /** The buffers that some program uses as an image, a bit each. */
    int stored() {
        int bits = 0;
        List<PackInfo.Program> all = new ArrayList<>(info.geometry.values());
        info.passes.values().forEach(all::addAll);
        for (PackInfo.Program x : all) {
            List<String> texts = new ArrayList<>(x.sources.values());
            for (PackInfo.Compute c : x.computes) texts.add(c.source);
            for (String t : texts) {
                var m = COLOR_IMAGE.matcher(t);
                while (m.find()) bits |= 1 << Integer.parseInt(m.group(1));
            }
        }
        return bits & 0xFFFF;
    }

    /** Buffers that change sides because the pack says so, not because something was drawn. */
    int paired() {
        int bits = 0;
        for (int b : info.flipBefore.values()) bits |= b;
        return bits;
    }

    /** The pack's own words about one drawing program. */
    PackInfo.Program about(String name) {
        for (List<PackInfo.Program> l : info.passes.values()) for (PackInfo.Program x : l) if (x.name.equals(name)) return x;
        return null;
    }

    /** Rules for blending of a program that draws the world ({@code asked}: gbuffers_terrain_solid, whatever stands in for it). */
    Blending blending(String asked, int[] outputs) {
        PackInfo.Program x = info.geometry.get(asked);
        return x == null ? null : Blending.of(x.blend, outputs);
    }

    // ------------------------------------------------------------------------------------------- programs

    /** On its way through the driver. */
    private record Started(PackInfo.Compute about, int program, int shader, String key, String text) {
    }

    private final Map<String, List<Started>> started = new HashMap<>();

    /** Every compute program is handed to the driver, so that it can work on them side by side. */
    void start() {
        List<PackInfo.Compute> all = new ArrayList<>();
        info.passes.values().forEach(l -> l.forEach(x -> all.addAll(x.computes)));
        for (List<PackInfo.Program> l : info.passes.values()) {
            for (PackInfo.Program x : l) {
                List<Started> s = new ArrayList<>();
                for (PackInfo.Compute c : x.computes) {
                    CrashGuard.stage("compiling " + c.name);
                    Progress.alive();
                    try {
                        s.add(start(c));
                    } catch (RuntimeException e) {
                        failed(c.name, e);
                    }
                }
                started.put(x.name, s);
            }
        }
        if (!all.isEmpty()) Log.info(p.pack.src.name + ": " + all.size() + " compute programs, " + images.size() + " images, " + info.buffers.size() + " storage buffers" + (light ? ", the light writes into them" : ""));
    }

    private Started start(PackInfo.Compute c) {
        String text = text(c);
        if (!p.rehearsal) return start(c, text);
        p.queue(text, null, null);
        return new Started(c, 0, 0, null, text);
    }

    /** Made where nobody waits for it. */
    static boolean ahead(String text) {
        String key = CrashGuard.key(ShaderBridge.programKey("compute", text), text, null, null);
        try {
            return key != null && ShaderBridge.startCompute(key, text);
        } catch (LinkageError olderCore) {
            return false;
        }
    }

    private String text(PackInfo.Compute c) {
        Translator.Target t = new Translator.Target();
        t.kind = Translator.Kind.COMPOSITE;
        t.attributes = java.util.Set.of();
        t.macros = p.pack.standard();
        t.maxGlsl = p.maxGlsl;
        return Translations.compute(c.source, t).vsh;
    }

    /** All of them translated ahead of {@link #start()}, which finds them in the memory of {@link Translations}. Any thread. */
    void texts() {
        info.passes.values().forEach(l -> l.forEach(x -> x.computes.forEach(c -> {
            try {
                text(c);
            } catch (RuntimeException e) {
                // told when it is started
            }
        })));
    }

    /** The driver is still at work on one of them. Asks without waiting. */
    boolean linking() {
        for (List<Started> l : started.values()) for (Started s : l) if (s.shader != 0 && GL20C.glGetProgrami(s.program, Pipeline.COMPLETION_STATUS) == 0) return true;
        return false;
    }

    private static Started start(PackInfo.Compute c, String text) {
        String key = CrashGuard.key(ShaderBridge.programKey("compute", text), text, null, null);
        return ahead(text) ? new Started(c, 0, 0, key, text) : here(c, text, key);
    }

    private static Started here(PackInfo.Compute c, String text, String key) {
        int program = GlStateManager.glCreateProgram();
        if (CrashGuard.loadProgram(program, key)) return new Started(c, program, 0, key, text);
        int s = GL20C.glCreateShader(GL43C.GL_COMPUTE_SHADER);
        GL20C.glShaderSource(s, rip.antimatter.shaders.glsl.Older.fit(text, rip.antimatter.shaders.Shaders.maxGlsl()));
        GL20C.glCompileShader(s);
        GL20C.glAttachShader(program, s);
        ShaderBridge.beforeLink(program, key);
        GL20C.glLinkProgram(program);
        return new Started(c, program, s, key, text);
    }

    private Dispatch finish(Started s) {
        CrashGuard.stage("linking " + s.about.name);
        if (s.program == 0) s = here(s.about, s.text, s.key);
        try {
            if (s.shader != 0) {
                try {
                    if (GL20C.glGetShaderi(s.shader, GL20C.GL_COMPILE_STATUS) == 0) {
                        String log = GL20C.glGetShaderInfoLog(s.shader);
                        throw new ProgramError.CompileException(s.about.name, "compute", log, s.about.name + ".csh: " + log.trim().lines().limit(3).reduce((a, b) -> a + " | " + b).orElse(""));
                    }
                    if (GL20C.glGetProgrami(s.program, GL20C.GL_LINK_STATUS) == 0) {
                        String log = GL20C.glGetProgramInfoLog(s.program);
                        throw new ProgramError.CompileException(s.about.name, "link", log, s.about.name + " link: " + log.trim());
                    }
                } finally {
                    GL20C.glDeleteShader(s.shader);
                }
                ShaderBridge.saveProgram(s.program, s.key);
            }
            int[] local = new int[3];
            GL20C.glGetProgramiv(s.program, GL43C.GL_COMPUTE_WORK_GROUP_SIZE, local);
            return new Dispatch(s.about, p.linked(s.about.name, s.program, new int[0], bits(s.about.mipmaps)), local);
        } catch (RuntimeException e) {
            GlStateManager.glDeleteProgram(s.program);
            String shorter = Mend.text(s.text);
            if (shorter != s.text) return finish(start(s.about, shorter));
            failed(s.about.name, e);
            return null;
        }
    }

    private int[] bits(int mask) {
        int[] out = new int[Integer.bitCount(mask)];
        int n = 0;
        for (int i = 0; i < 16; i++) if ((mask & 1 << i) != 0 && p.targets.buffers[i] != null) out[n++] = i;
        return Arrays.copyOf(out, n);
    }

    private void failed(String name, RuntimeException e) {
        p.errors.add(name + ": " + e.getMessage());
        ProgramError.add(p.problems, ProgramError.of(p.pack, p.folder, name, "", e));
        Log.warn("compute program " + name + " failed: " + e.getMessage());
    }

    /** One compute program and how often it runs. */
    record Dispatch(PackInfo.Compute about, Pipeline.Pass pass, int[] local) {
    }

    /** {@code passes}: the drawing programs of the group that could be made. Afterwards every step of the group is there in its order, compute programs with the step they belong to. */
    void arrange(String group, List<Pipeline.Pass> passes) {
        Map<String, Pipeline.Pass> made = new HashMap<>();
        for (Pipeline.Pass x : passes) made.put(x.name, x);
        passes.clear();
        for (PackInfo.Program x : groupOf(group)) {
            Pipeline.Pass pass = made.get(x.name);
            List<Dispatch> list = new ArrayList<>();
            if (!started.containsKey(x.name)) throw new IllegalStateException(x.name + " is wanted before start()"); // else it would be missing without a word
            for (Started s : started.get(x.name)) {
                Progress.alive();
                Dispatch d = finish(s);
                if (d != null) list.add(d);
            }
            if (pass == null) {
                if (list.isEmpty() && x.flipOn == 0) continue;
                pass = new Pipeline.Pass(x.name, 0, new int[0], Map.of(), null);
                pass.outputs = new PassTargets(x.name, pass.drawBuffers, p.pack.props);
            } else {
                pass.blending = Blending.of(x.blend, pass.drawBuffers);
            }
            pass.computes = list.isEmpty() ? null : list;
            passes.add(pass);
        }
    }

    /** The groups the other packs do not have. */
    void arrange(List<Pipeline.Pass> begin) {
        arrange("begin", begin);
        own.put("begin", begin);
        for (String g : new String[]{"setup", "shadow"}) {
            List<Pipeline.Pass> l = new ArrayList<>();
            arrange(g, l);
            own.put(g, l);
        }
    }

    // ------------------------------------------------------------------------------------------- a frame

    /** The world has this size from here on: what goes with it is made anew, then the pack sets itself up. */
    private void size(int w, int h) {
        if (w == width && h == height) return;
        boolean first = width == 0;
        width = w;
        height = h;
        for (PackImage i : images.values()) if (first || i.about.relative) i.make(w, h);
        for (PackInfo.Buffer b : info.buffers) {
            Integer old = buffers.get(b.index);
            if (old != null && !b.relative) continue;
            if (old != null) GL15C.glDeleteBuffers(old);
            buffers.put(b.index, buffer(b));
        }
        wrote = true;
        group("setup");
    }

    private int buffer(PackInfo.Buffer b) {
        long size = b.relative ? (long) Math.ceil((double) b.size * Math.round(width * b.x) * Math.round(height * b.y)) : b.size;
        return buffer(Math.max(16, size + 3 & ~3L), b.content);
    }

    private static int buffer(long size, byte[] content) {
        int id = GL15C.glGenBuffers();
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, id);
        GL15C.glBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, size, GL15C.GL_DYNAMIC_COPY);
        GL43C.glClearBufferData(GL43C.GL_SHADER_STORAGE_BUFFER, GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT, (java.nio.ByteBuffer) null);
        if (content != null && content.length > 0) {
            java.nio.ByteBuffer from = MemoryUtil.memAlloc((int) Math.min(size, content.length));
            from.put(content, 0, from.capacity()).flip();
            GL15C.glBufferSubData(GL43C.GL_SHADER_STORAGE_BUFFER, 0, from);
            MemoryUtil.memFree(from);
        }
        GL15C.glBindBuffer(GL43C.GL_SHADER_STORAGE_BUFFER, 0);
        return id;
    }

    /** The first thing in a frame, when the buffers have been cleared. */
    void begin() {
        boolean anew = width != p.targets.width || height != p.targets.height;
        size(p.targets.width, p.targets.height);
        if (!anew) for (PackImage i : images.values()) if (i.about.clear) i.clear();
        group("begin");
    }

    /** Runs a group of its own: setup, begin, shadow. */
    void group(String name) {
        List<Pipeline.Pass> l = own.get(name);
        if (l == null || l.isEmpty()) return;
        if (!name.equals("shadow")) {
            p.runPasses(l, name.equals("begin") ? BEGIN : SETUP);
            return;
        }
        p.begin();
        for (Pipeline.Pass x : l) if (x.computes != null) run(x, SHADOWCOMP, p.shadow.resolution, p.shadow.resolution);
        p.end();
    }

    /** Buffers that change sides before a group. */
    int before(int stage, boolean last) {
        String group = stage == BEGIN ? "begin" : stage == PREPARE ? "prepare" : stage == 1 ? "deferred" : stage == 2 && !last ? "composite" : null;
        int flips = group == null ? 0 : info.flipBefore.getOrDefault(group, 0);
        for (int i = 0; i < 16; i++) if ((flips & 1 << i) != 0 && p.targets.buffers[i] != null) p.targets.buffers[i].flip();
        return flips;
    }

    /** The compute programs of a step; {@code w}, {@code h}: what they count their groups by. */
    void run(Pipeline.Pass step, int stage, int w, int h) {
        for (int i = 0; i < step.computes.size(); i++) {
            Dispatch d = step.computes.get(i);
            if (i == 0 || !info.concurrentCompute) settle();
            p.mipmapsBefore(d.pass);
            p.use(d.pass, stage);
            Integer from = d.about.indirectBuffer < 0 ? null : buffers.get(d.about.indirectBuffer);
            if (from != null) {
                GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, from);
                GL43C.glDispatchComputeIndirect(d.about.indirectOffset);
                GL15C.glBindBuffer(GL43C.GL_DISPATCH_INDIRECT_BUFFER, 0);
            } else if (d.about.relative != null) {
                GL43C.glDispatchCompute(groups(w, d.about.relative[0], d.local[0]), groups(h, d.about.relative[1], d.local[1]), 1);
            } else {
                GL43C.glDispatchCompute(d.about.groups[0], d.about.groups[1], d.about.groups[2]);
            }
            wrote = true;
            p.mipmapsAfter(d.pass);
        }
        settle();
    }

    private static int groups(int size, float part, int local) {
        return Math.max(1, (int) Math.ceil(Math.ceil(size * part) / Math.max(1, local)));
    }

    /** Whatever reads next sees what has been written. */
    void settle() {
        if (!wrote) return;
        wrote = false;
        GL42C.glMemoryBarrier(BARRIERS);
    }

    // ------------------------------------------------------------------------------------------- what programs use

    /** The images and storage buffers of a linked program. */
    static final class Access {
        final String[] names;
        final int[] places, storage;

        Access(String[] names, int[] places, int[] storage) {
            this.names = names;
            this.places = places;
            this.storage = storage;
        }
    }

    /** OpenGL's number of an image uniform's type. */
    static boolean image(int type) {
        return type >= GL42C.GL_IMAGE_1D && type <= GL42C.GL_UNSIGNED_INT_IMAGE_2D_MULTISAMPLE_ARRAY;
    }

    /** Null for a program with neither. */
    Access access(int program) {
        List<String> names = new ArrayList<>();
        List<Integer> places = new ArrayList<>();
        for (Map.Entry<String, int[]> e : Uniforms.active(program).entrySet()) {
            if (!image(e.getValue()[1])) continue;
            names.add(e.getKey());
            places.add(e.getValue()[0]);
        }
        int n = GL43C.glGetProgramInterfacei(program, GL43C.GL_SHADER_STORAGE_BLOCK, GL43C.GL_ACTIVE_RESOURCES);
        int[] storage = new int[n];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int i = 0; i < n; i++) {
                var out = stack.mallocInt(1);
                GL43C.glGetProgramResourceiv(program, GL43C.GL_SHADER_STORAGE_BLOCK, i, stack.ints(GL43C.GL_BUFFER_BINDING), null, out);
                storage[i] = out.get(0);
            }
        }
        return names.isEmpty() && n == 0 ? null : new Access(names.toArray(new String[0]), places.stream().mapToInt(Integer::intValue).toArray(), storage);
    }

    /** The program is in use and about to run. */
    void bind(Access a) {
        for (int i = 0; i < a.names.length; i++) {
            String n = a.names[i];
            int texture = 0, format = GL30C.GL_RGBA32F;
            PackImage own = images.get(n);
            if (own == null) own = samplers.get(n);
            if (own != null) {
                texture = own.texture;
                format = own.internal;
            } else if (n.startsWith("colorimg")) {
                int b = ShaderPack.bufferIndex("colortex" + n.substring(8));
                Targets.Buffer t = b < 0 ? null : p.targets.buffers[b];
                if (t != null) {
                    texture = t.main();
                    format = t.internal;
                }
            } else if (n.startsWith("shadowcolorimg")) {
                int k = Shadow.number(n);
                texture = k < 0 ? 0 : p.shadow.image(k);
                format = k < 0 ? format : p.shadow.imageFormat(k);
            }
            GL20C.glUniform1i(a.places[i], i);
            GL42C.glBindImageTexture(i, texture, 0, true, 0, GL15C.GL_READ_WRITE, format);
        }
        for (int b : a.storage) if (b != quads) GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, b, storage(b));
        wrote = true;
    }

    private int storage(int index) {
        Integer b = buffers.get(index);
        if (b != null) return b;
        if (nobody == 0) {
            nobody = buffer(1 << 16, null);
            Log.warn(p.pack.src.name + " uses storage buffer " + index + " without saying how big it is");
        }
        return nobody;
    }

    /** The texture behind a sampler's name when it is one of the pack's own images, else 0. */
    int texture(String name, String kind) {
        PackImage i = samplers.get(name);
        if (i == null) i = images.get(name);
        return i != null && i.kind().equals(kind) ? i.texture : 0;
    }

    /** Names of the pack's own images that programs drawing the world may read. */
    java.util.Set<String> names() {
        java.util.Set<String> all = new java.util.HashSet<>(samplers.keySet());
        all.addAll(images.keySet());
        return all;
    }

    /** A program that draws the world is in use, everything else about it is set. */
    void world(PackInstance inst, Pipeline.ProgState ps) {
        if (!ps.looked) {
            ps.looked = true;
            ps.access = access(ps.program);
            ps.quads = quads < 0 ? -1 : GL20C.glGetUniformLocation(ps.program, "am_quadAt");
        }
        if (ps.access != null) bind(ps.access);
        if (ps.quads >= 0) corners(ps.quads);
        if (inst.blending != null) inst.blending.apply();
    }

    // ---- the four corners of a face of an entity (Translator.Target.quads)

    /** The storage buffer such programs read the vertices from, -1: vertex stages have none here. */
    final int quads = Card.now().quads();
    /** Of UV0, in both formats these programs draw. */
    private static final int UV0 = 2;

    /** The vertices about to be drawn, wherever whoever draws them keeps them. */
    void corners(int place) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var i = stack.mallocInt(1);
            GL20C.glGetVertexAttribiv(UV0, GL15C.GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING, i);
            int buffer = i.get(0);
            GL20C.glGetVertexAttribiv(UV0, GL20C.GL_VERTEX_ATTRIB_ARRAY_TYPE, i);
            boolean fine = buffer != 0 && i.get(0) == GL11C.GL_FLOAT;
            GL20C.glGetVertexAttribiv(UV0, GL20C.GL_VERTEX_ATTRIB_ARRAY_STRIDE, i);
            int step = i.get(0);
            var p = stack.mallocPointer(1);
            GL20C.glGetVertexAttribPointerv(UV0, GL20C.GL_VERTEX_ATTRIB_ARRAY_POINTER, p);
            long at = p.get(0);
            fine &= step > 0 && step % 4 == 0 && at % 4 == 0 && at < Integer.MAX_VALUE;
            if (fine) GL30C.glBindBufferBase(GL43C.GL_SHADER_STORAGE_BUFFER, quads, buffer);
            GL20C.glUniform2i(place, fine ? (int) (at / 4) : 0, fine ? step / 4 : 0);
        }
    }

    // ---- shadowtex0HW beside shadowtex0: one texture, compared by one sampler and read as it is by the other

    private final int[] compare = new int[2];
    private long compared;

    /** {@code which}: 0 or 1 for the shadow depth compared on this unit, -1: whatever is there says itself how it is read. */
    void sampler(int unit, int which) {
        if (which < 0) {
            if (unit < 64 && (compared & 1L << unit) != 0) {
                GL33C.glBindSampler(unit, 0);
                compared &= ~(1L << unit);
            }
            return;
        }
        if (compare[which] == 0) {
            int s = compare[which] = GL33C.glGenSamplers();
            GL33C.glSamplerParameteri(s, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
            GL33C.glSamplerParameteri(s, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
            GL33C.glSamplerParameteri(s, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
            GL33C.glSamplerParameteri(s, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
            GL33C.glSamplerParameteri(s, GL14C.GL_TEXTURE_COMPARE_MODE, GL30C.GL_COMPARE_REF_TO_TEXTURE);
            GL33C.glSamplerParameteri(s, GL14C.GL_TEXTURE_COMPARE_FUNC, GL11C.GL_LEQUAL);
        }
        GL33C.glBindSampler(unit, compare[which]);
        compared |= 1L << unit;
    }

    /** The game draws next: every unit is as it knows it. */
    void leave() {
        for (; compared != 0; compared &= compared - 1) GL33C.glBindSampler(Long.numberOfTrailingZeros(compared), 0);
        settle();
    }

    // ------------------------------------------------------------------------------------------- the end

    /** The images and buffers go, the programs stay. */
    void release() {
        for (PackImage i : images.values()) i.close();
        for (int b : buffers.values()) GL15C.glDeleteBuffers(b);
        buffers.clear();
        width = height = 0;
    }

    void close() {
        release();
        leave();
        for (List<Pipeline.Pass> l : own.values()) close(l);
        own.clear();
        for (int s : compare) if (s != 0) GL33C.glDeleteSamplers(s);
        Arrays.fill(compare, 0);
        if (nobody != 0) GL15C.glDeleteBuffers(nobody);
        nobody = 0;
    }

    static void close(List<Pipeline.Pass> l) {
        for (Pipeline.Pass x : l) {
            if (x.computes != null) for (Dispatch d : x.computes) GlStateManager.glDeleteProgram(d.pass.program);
            if (x.program != 0) GlStateManager.glDeleteProgram(x.program);
        }
        l.clear();
    }
}
