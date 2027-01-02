package rip.antimatter.shaders.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import rip.antimatter.shaders.glsl.LandSkins;
import rip.antimatter.shaders.lamps.LampVolume;
import rip.antimatter.shaders.lamps.PlacedLamps;
import rip.antimatter.shaders.pack.BlackWatch;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.Aside;
import rip.antimatter.shaders.glsl.ProgramSpec;
import rip.antimatter.shaders.glsl.Reads;
import rip.antimatter.shaders.glsl.Rebuild;
import rip.antimatter.shaders.glsl.Stage;
import rip.antimatter.shaders.glsl.Translated;
import rip.antimatter.shaders.pack.NoiseVolume;
import rip.antimatter.shaders.pack.PackInfo;
import rip.antimatter.shaders.pack.ShaderPack;
import net.minecraft.client.Minecraft;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The pack's full screen and compute programs in their order, and the images, textures and buffers behind every name a
 * program uses. Between two programs the graphics card waits only when the second one touches what the first one wrote.
 */
final class Screens {
    private final Renderer r;
    private final Geometry geometry;
    private final Map<String, List<Screen>> passes = new LinkedHashMap<>();
    private final Map<Program, Screen.Kept> kept = new IdentityHashMap<>();
    private final Sets sets = new Sets();
    private Textures textures;
    final ShadowMap shadow;
    Image white, black, flat, noShadow;
    /** Stand-ins for names nothing is behind, by kind of sampler or image. */
    private final Map<String, Image> nothing = new HashMap<>();
    private final Levels levels;
    private Gpu.Buffer nobody;
    /** For uniform blocks of a pack's own. */
    private Gpu.Buffer zeros;
    /** The pack has no final program: colortex0 goes to the screen as it is. */
    private Screen plain;
    private boolean watershadow, centre;
    private int madeFor = -1;

    /** One of the pack's own images (image.NAME). */
    private static final class Own {
        final PackInfo.Image about;
        final Format.F format;
        final int dimensions;
        Image image;

        Own(PackInfo.Image about) {
            this.about = about;
            format = Format.drawable(about.internal, true);
            dimensions = about.z > 0 ? 3 : about.y > 0 ? 2 : 1;
        }
    }

    private final Map<String, Own> images = new LinkedHashMap<>(), byName = new HashMap<>();
    private final Map<Integer, Gpu.Buffer> storage = new HashMap<>();

    Screens(Renderer r) {
        this.r = r;
        geometry = new Geometry(Geometry.Kind.SCREEN, null, false, r.colour);
        shadow = new ShadowMap(r, this);
        levels = new Levels(r);
    }

    /** Which screen sized images there are. {@code world}: the ones the world is drawn into. */
    void plan(int[] world) {
        int used = 0, paired = 0, mips = 0, stored = 0;
        // smaller levels nobody reads are not made; the world reads what a pass before it has left
        int near = 0;
        for (PackInfo.Program g : r.info.geometry.values()) for (String s : texts(g)) {
            Matcher f = NAMED.matcher(s);
            while (f.find()) near |= 1 << ShaderPack.bufferIndex(f.group());
        }
        for (var e : r.info.passes.entrySet()) for (PackInfo.Program p : e.getValue()) {
            if (e.getKey().startsWith("shadow") || (p.mipmaps & ~near) == 0) continue;
            p.mipmaps = p.mipmaps & near | Reads.smaller(p.mipmaps & ~near, r.pack.standard(), ShaderPack::bufferIndex, p.sources.values().toArray(new String[0]));
        }
        for (int w : world) used |= 1 << w;
        for (var e : r.info.passes.entrySet()) {
            boolean light = e.getKey().startsWith("shadow");
            for (PackInfo.Program p : e.getValue()) {
                stored |= numbers(p, IMAGES);
                for (PackInfo.Compute c : p.computes) if (!light) mips |= c.mipmaps;
                if (light) continue;
                mips |= p.mipmaps;
                paired |= p.flipOn;
                if (e.getKey().equals("final") || !p.sources.containsKey(Stage.FRAGMENT)) continue;
                for (int b : p.drawBuffers == null ? new int[]{0} : p.drawBuffers) if (b >= 0 && b < 16) paired |= 1 << b;
            }
        }
        for (int b : r.info.flipBefore.values()) paired |= b;
        for (PackInfo.Program p : r.info.geometry.values()) stored |= numbers(p, IMAGES);
        for (int i = 0; i < 16; i++) {
            PackInfo.Target t = r.info.targets[i] == null ? r.info.targets[i] = new PackInfo.Target() : r.info.targets[i];
            int b = 1 << i;
            if (t.used || ((used | paired | mips | stored) & b) != 0) r.targets.buffers[i] = new Targets.Buffer(i, t, (paired & b) != 0, (mips & b) != 0, (stored & b) != 0);
        }
        for (PackInfo.Image i : r.info.images) {
            Own o = new Own(i);
            images.put(i.name, o);
            byName.put(i.name, o);
            if (i.sampler != null) byName.putIfAbsent(i.sampler, o);
        }
        watershadow = anywhere(Pattern.compile("\\bwatershadow\\b"));
        shadow.plan();
        textures = new Textures(r.info.textures);
    }

    private static final Pattern NAMED = Pattern.compile("\\b(colortex\\d+|gcolor|gdepth|gnormal|composite|gaux[1-4])\\b");
    private static final Pattern IMAGES = Pattern.compile("\\bcolorimg(\\d+)\\b");

    /** The numbers a pattern finds in all texts of a program, as bits. */
    static int numbers(PackInfo.Program p, Pattern pattern) {
        int m = 0;
        for (String s : texts(p)) {
            Matcher f = pattern.matcher(s);
            while (f.find()) m |= 1 << Integer.parseInt(f.group(1));
        }
        return m & 0xFFFF;
    }

    private static List<String> texts(PackInfo.Program p) {
        List<String> all = new ArrayList<>(p.sources.values());
        for (PackInfo.Compute c : p.computes) all.add(c.source);
        return all;
    }

    private boolean anywhere(Pattern p) {
        for (PackInfo.Program g : r.info.geometry.values()) for (String s : texts(g)) if (p.matcher(s).find()) return true;
        for (var l : r.info.passes.values()) for (PackInfo.Program g : l) for (String s : texts(g)) if (p.matcher(s).find()) return true;
        return false;
    }

    // ---- programs

    Map<String, List<Future<Screen>>> start(ExecutorService pool) {
        Map<String, List<Future<Screen>>> out = new LinkedHashMap<>();
        for (var e : r.info.passes.entrySet()) {
            List<Future<Screen>> l = new ArrayList<>();
            boolean light = e.getKey().startsWith("shadow"), last = e.getKey().equals("final");
            for (PackInfo.Program p : e.getValue()) l.add(pool.submit(() -> warm(make(p), light, last)));
            out.put(e.getKey(), l);
        }
        shadow.start(pool);
        for (Targets.Buffer[] l : new Targets.Buffer[][]{r.targets.buffers, shadow.colors}) for (Targets.Buffer b : l) if (b != null && b.mips) levels.start(geometry);
        levelled = pool.submit(() -> { // the driver's part of it here too, or the first picture does it
            for (Targets.Buffer[] l : new Targets.Buffer[][]{r.targets.buffers, shadow.colors}) for (Targets.Buffer b : l) if (b != null && b.mips) levels.ready(b.format.vk());
        });
        return out;
    }

    private Future<?> levelled;

    void done(Map<String, List<Future<Screen>>> started) throws Exception {
        int all = 0, good = 0;
        for (var e : started.entrySet()) {
            List<Screen> l = new ArrayList<>();
            for (Future<Screen> f : e.getValue()) {
                all++;
                Screen s = f.get();
                if (s == null) continue;
                good++;
                l.add(s);
            }
            passes.put(e.getKey(), l);
        }
        levelled.get();
        if (all > 0 && good == 0) throw new IllegalStateException("no full screen program of " + r.pack.src.name + " could be made");
        shadow.done();
        List<Screen> last = passes.get("final");
        if (last == null || last.isEmpty() || last.getFirst().program == null) {
            PackInfo.Program p = new PackInfo.Program();
            p.name = "antimatter_final";
            p.folder = "";
            p.drawBuffers = new int[]{0};
            p.sources.put(Stage.VERTEX, "#version 120\nvarying vec2 uv;\nvoid main() {\n    gl_Position = ftransform();\n    uv = gl_MultiTexCoord0.xy;\n}\n");
            p.sources.put(Stage.FRAGMENT, "#version 120\nuniform sampler2D colortex0;\nvarying vec2 uv;\nvoid main() {\n    gl_FragData[0] = vec4(texture2D(colortex0, uv).rgb, 1.0);\n}\n");
            plain = make(p);
        }
        if (r.state.moving) {
            parts();
            join.pipeline(Passes.pass(joined(screenFormat()), 0, 0), 3);
        }
        needs();
        centre = r.uniforms.reads("centerDepthSmooth");
    }

    /** Which copies and clears nobody would notice. */
    private void needs() {
        boolean one = false, two = false;
        for (List<Screen> l : passes.values()) {
            for (Screen s : l) {
                List<Program> ps = new ArrayList<>(s.computes);
                if (s.program != null) ps.add(s.program);
                for (Program p : ps) for (Translated.Resource x : p.t.resources) {
                    one |= x.name().equals("depthtex1");
                    two |= x.name().equals("depthtex2");
                }
            }
        }
        for (PackInfo.Program p : r.info.geometry.values()) {
            for (String s : texts(p)) {
                String t = DECLARED.matcher(s).replaceAll("");
                one |= t.contains("depthtex1") || t.contains("depthtex0") || t.contains("gdepthtex");
                two |= t.contains("depthtex2");
            }
        }
        r.targets.wantDepth1 = one || join != null;
        r.targets.wantDepth2 = two;
        // The other side of a pair needs no clear when the first thing that happens to it is a program that fills it.
        Set<Integer> decided = new java.util.HashSet<>();
        for (String g : List.of("begin", "prepare", "deferred", "composite")) {
            int before = r.info.flipBefore.getOrDefault(g, 0);
            for (int i = 0; i < 16; i++) if ((before & 1 << i) != 0) decided.add(i);
            for (Screen s : passes.getOrDefault(g, List.of())) {
                if (!s.computes.isEmpty()) for (Program p : s.computes) for (Translated.Resource x : p.t.resources) if (x.name().startsWith("colorimg")) decided.add(Integer.parseInt(x.name().substring(8)));
                for (int k = 0; k < s.writes.length; k++) {
                    int b = s.writes[k];
                    if (b < 0 || b > 15 || r.targets.buffers[b] == null || !decided.add(b)) continue;
                    r.targets.buffers[b].clearOther = !s.covers(k);
                }
                for (int i = 0; i < 16; i++) if ((s.flips & 1 << i) != 0) decided.add(i);
            }
        }
        // Never written by a full screen program: nobody looks at the other side, unless it was forced to flip.
    }

    private static final Pattern DECLARED = Pattern.compile("(?m)^\\s*uniform\\s+(?:highp\\s+)?sampler2D(?:Shadow)?\\s+[\\w\\s,]+;");

    private Screen make(PackInfo.Program p) {
        Screen s;
        try {
            int[] db = p.drawBuffers;
            Program main = null;
            if (p.sources.containsKey(Stage.FRAGMENT)) {
                int[] slots = slots(db);
                Translated t = compile(p, slots, true);
                if (db == null) {
                    db = new int[Math.max(1, t.outputs)];
                    for (int i = 0; i < db.length; i++) db[i] = i;
                }
                main = new Program(p.name, t, 0);
            }
            s = new Screen(p.name, p, main, main == null ? new int[0] : db);
            if (main != null && FAST) quick(s, p, db);
            if (main != null && Watch.compares("shorter") && Shorter.fragment(p.sources.get(Stage.FRAGMENT), r.pairs) != p.sources.get(Stage.FRAGMENT)) s.other = new Screen(p.name, p, new Program(p.name, compile(p, slots(p.drawBuffers), false), 0), db);
        } catch (RuntimeException | StackOverflowError e) { // nested without end
            r.problem(p.name, e);
            s = new Screen(p.name, p, null, new int[0]);
            if (p.computes.isEmpty()) return null;
        }
        for (PackInfo.Compute c : p.computes) {
            try {
                s.computes.add(new Program(c.name, r.compiler.compile(r.spec(c.name, ProgramSpec.Kind.COMPUTE, Map.of(Stage.COMPUTE, c.source), geometry, null)), 0));
                s.computeAbout.add(c);
            } catch (RuntimeException | StackOverflowError e) { // nested without end
                r.problem(c.name, e);
            }
        }
        return s.program == null && s.computes.isEmpty() ? null : s;
    }

    /** Debug, -Dantimatter_shaders.aside=true: with Fast Rendering dear, soft effects are drawn at half the width and height. */
    private final boolean FAST = rip.antimatter.shaders.pack.FastRendering.on() && Boolean.getBoolean("antimatter_shaders.aside");

    /** Names behind which the pack has images of its own. */
    private Set<String> own() {
        Set<String> names = new java.util.HashSet<>();
        for (PackInfo.Texture t : r.info.textures) if (!"gbuffers".equals(t.stage)) names.add(t.name);
        for (PackInfo.Image i : r.info.images) if (i.sampler != null) names.add(i.sampler);
        return names;
    }

    /** Makes the quick way of a pass. Whatever goes wrong with it, the pass stays as the pack wrote it. */
    private void quick(Screen s, PackInfo.Program p, int[] db) {
        if (p.scale != 1 || p.offsetX != 0 || p.offsetY != 0 || p.sources.size() != 2 || !p.sources.containsKey(Stage.VERTEX)) return;
        try {
            int written = 0;
            for (int b : db) if (b >= 0 && b < 16) written |= 1 << b;
            String v = Aside.expanded(p.sources.get(Stage.VERTEX), r.pack.standard()), f = Aside.expanded(Shorter.fragment(p.sources.get(Stage.FRAGMENT), r.pairs), r.pack.standard());
            Aside.Cut c = Aside.cut(v, f, ShaderPack::bufferIndex, written, own());
            if (c == null) return;
            Program side = new Program(p.name + " aside", r.compiler.compile(r.spec(p.name + " aside", ProgramSpec.Kind.FULLSCREEN, Map.of(Stage.VERTEX, c.vertex(), Stage.FRAGMENT, c.side()), geometry, null)), 0);
            try {
                s.quick = new Screen(p.name, p, new Program(p.name + " quick", r.compiler.compile(r.spec(p.name + " quick", ProgramSpec.Kind.FULLSCREEN, Map.of(Stage.VERTEX, v, Stage.FRAGMENT, c.fragment()), geometry, slots(p.drawBuffers))), 0), db);
            } catch (RuntimeException e) {
                side.discard();
                throw e;
            }
            s.side = side;
            s.sideImages = c.images();
            s.choice = new DepthFirst();
            Log.info(String.format(java.util.Locale.ROOT, "%s: %s at half the size, about %.0f%% of its work", p.name, String.join(", ", c.what()), c.share() * 100));
        } catch (RuntimeException | StackOverflowError e) {
            Log.warn(p.name + " has no quick way: " + e.getMessage());
        }
    }

    private static int[] slots(int[] db) {
        if (db == null) return null;
        int[] slots = new int[db.length];
        for (int i = 0; i < db.length; i++) slots[i] = db[i] >= 0 && db[i] < 16 ? i : -1;
        return slots;
    }

    /** {@code shorter}: with the loops {@link Shorter} knows a quicker way for; should that not compile, as the pack has it. */
    private Translated compile(PackInfo.Program p, int[] slots, boolean shorter) {
        String text = p.sources.get(Stage.FRAGMENT), quick = shorter ? Shorter.fragment(text, r.pairs) : text;
        if (quick != text) {
            Map<Stage, String> all = new java.util.EnumMap<>(p.sources);
            all.put(Stage.FRAGMENT, quick);
            try {
                return r.compiler.compile(r.spec(p.name, ProgramSpec.Kind.FULLSCREEN, all, geometry, slots));
            } catch (RuntimeException e) {
                Log.warn(p.name + " stays as the pack has it: " + e.getMessage());
            }
        }
        return r.compiler.compile(r.spec(p.name, ProgramSpec.Kind.FULLSCREEN, p.sources, geometry, slots));
    }

    /** The driver's part of the work, also on the pool: otherwise the first frame does it. */
    private Screen warm(Screen s, boolean light, boolean last) {
        if (s == null) return null;
        if (s.other != null) warm(s.other, light, last);
        if (s.quick != null) {
            warm(s.quick, light, last);
            s.sidePipeline(Passes.pass(small(s.sideImages), 0, 0));
        }
        for (Program p : s.computes) p.computePipeline();
        if (s.program == null) return s;
        int[] formats;
        if (last) {
            formats = new int[]{screenFormat()};
        } else {
            Targets.Buffer[] buffers = light ? shadow.colors : r.targets.buffers;
            formats = new int[s.writes.length];
            for (int i = 0; i < formats.length; i++) {
                Targets.Buffer b = s.writes[i] >= 0 && s.writes[i] < buffers.length ? buffers[s.writes[i]] : null;
                if (b == null) return s; // it is never drawn
                formats[i] = b.format.vk();
            }
        }
        s.pipeline(Passes.pass(formats, 0, 0), formats.length);
        return s;
    }

    private static int screenFormat() {
        return VulkanConst.toVk(Minecraft.getInstance().gameRenderer.mainRenderTarget().getColorTexture().getFormat());
    }

    /** Programs of a group (after {@link #done}). */
    List<Screen> group(String name) {
        return passes.getOrDefault(name, List.of());
    }

    // ---- textures and buffers

    /** Render thread, before the first frame. */
    void textures() {
        white = solid("white", 255, 255, 255, 255);
        black = solid("black", 0, 0, 0, 0);
        flat = solid("flat normals", 128, 128, 255, 255);
        noShadow = Image.depth("no shadows", 1, 1, 1);
        noShadow.clear(Gpu.cmd(), 1, 0, 0, 0);
        // made now: a program of the world may ask for one while its pass is open, and nothing can be cleared in there
        for (String kind : new String[]{"", "u", "i"}) for (int d = 1; d < 4; d++) nothing(kind + "sampler" + d + "D");
        textures.upload();
        if (r.state.lamps != null) hues = Image.texture("colours of placed lamps", VK12.VK_FORMAT_R8G8B8A8_UNORM, LampVolume.ACROSS, LampVolume.UP, LampVolume.ACROSS, 3, new byte[LampVolume.BYTES]);
        if (r.pack.noise()) noise = Image.texture("noise", VK12.VK_FORMAT_R8G8B8A8_UNORM, NoiseVolume.SIDE, NoiseVolume.SIDE, NoiseVolume.SIDE, 3, NoiseVolume.start().join());
        zeros = new Gpu.Buffer(Gpu.maxUniforms, VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT, true, false);
        MemoryUtil.memSet(zeros.address, 0, zeros.size);
    }

    /** The colours of placed lamps, or null: the pack has none. */
    private Image hues;
    /** The volume of noise, or null: the pack reads none. */
    private Image noise;

    /** Before anything of a frame reads them; whoever read them before has been waited for, and the caller waits for the copy. */
    void lamps(VkCommandBuffer c) {
        if (hues == null) return;
        byte[] now = r.state.lamps.frame(r.state);
        if (now == null) return;
        Gpu.Buffer b = Gpu.RING.take(now.length, 16);
        Gpu.copy(now, Gpu.RING.address);
        hues.upload(c, b, Gpu.RING.offset, 0, LampVolume.ACROSS, LampVolume.UP, LampVolume.ACROSS);
    }

    /** Every frame, before the game opens the world's pass. */
    void touch() {
        textures.touch();
    }

    private static Image solid(String name, int red, int green, int blue, int alpha) {
        return Image.texture(name, 37, 1, 1, 1, 2, new byte[]{(byte) red, (byte) green, (byte) blue, (byte) alpha});
    }

    /** One black texel of the kind a sampler or image asks for. */
    private Image nothing(String glsl) {
        boolean u = glsl.startsWith("u"), i = glsl.startsWith("i") && !glsl.startsWith("image");
        int d = dimensions(glsl);
        return nothing.computeIfAbsent((u ? "u" : i ? "i" : "f") + d, k -> {
            Image m = new Image("nothing", u ? 41 : i ? 42 : 37, 1, 1, 1, d, 1, false, Image.LOADED | VK12.VK_IMAGE_USAGE_STORAGE_BIT);
            m.clear(Gpu.cmd(), 0, 0, 0, 0);
            return m;
        });
    }

    static int dimensions(String glsl) {
        return glsl.contains("3D") ? 3 : glsl.contains("1D") ? 1 : 2;
    }

    /** The first thing in a frame: images and buffers of the pack fit the screen, and what has to start empty does. */
    private void begin() {
        VkCommandBuffer c = r.commands;
        if (textures.renewed) {
            textures.renewed = false;
            changed();
        }
        boolean anew = madeFor != r.targets.generation;
        if (anew) {
            madeFor = r.targets.generation;
            changed();
            for (Own o : images.values()) {
                if (o.image != null && !o.about.relative) continue;
                if (o.image != null) o.image.close();
                float kx = o.about.relative ? r.targets.width : 1, ky = o.about.relative ? r.targets.height : 1;
                int w = Math.max(1, Math.round(o.about.x * kx)), h = o.dimensions > 1 ? Math.max(1, Math.round(o.about.y * ky)) : 1, d = o.dimensions > 2 ? Math.max(1, Math.round(o.about.z)) : 1;
                o.image = new Image(o.about.name, o.format.vk(), w, h, d, o.dimensions, 1, false, Image.LOADED | VK12.VK_IMAGE_USAGE_STORAGE_BIT);
                o.image.clear(c, 0, 0, 0, 0);
            }
            int most = 0;
            for (List<Screen> l : passes.values()) for (Screen s : l) if (s.quick != null) most = Math.max(most, s.sideImages);
            for (int i = 0; i < most; i++) {
                if (small[i] != null) small[i].close();
                small[i] = new Image("small " + i, VK12.VK_FORMAT_R16G16B16A16_SFLOAT, (r.targets.width + 1) / 2, (r.targets.height + 1) / 2, 1, 2, 1, false, Image.DRAWN);
            }
            for (PackInfo.Buffer b : r.info.buffers) {
                Gpu.Buffer old = storage.get(b.index);
                if (old != null && !b.relative) continue;
                if (old != null) old.close();
                storage.put(b.index, buffer(c, b));
            }
            Gpu.full(c);
        }
        boolean any = false;
        for (Own o : images.values()) {
            if (!o.about.clear || anew) continue;
            o.image.clear(c, 0, 0, 0, 0);
            any = true;
        }
        if (any) Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
        if (anew) steps("setup");
    }

    private Gpu.Buffer buffer(VkCommandBuffer c, PackInfo.Buffer about) {
        long size = about.relative ? (long) Math.ceil((double) about.size * Math.round(r.targets.width * about.x) * Math.round(r.targets.height * about.y)) : about.size;
        size = Math.max(16, size + 3 & ~3L);
        Gpu.Buffer b = new Gpu.Buffer(size, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK12.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT, false, false);
        VK12.vkCmdFillBuffer(c, b.handle, 0, VK12.VK_WHOLE_SIZE, 0);
        if (about.content != null && about.content.length > 0) {
            Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, Gpu.STAGE_COPY, Gpu.WRITE);
            Gpu.Buffer from = Gpu.RING.take(about.content.length, 16);
            Gpu.copy(about.content, Gpu.RING.address);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VK12.vkCmdCopyBuffer(c, from.handle, b.handle, VkBufferCopy.calloc(1, stack).srcOffset(Gpu.RING.offset).size(Math.min(size, about.content.length)));
            }
        }
        return b;
    }

    // ---- the images behind names

    private String stage = "composite";
    /** Bits of the buffers this stage has written by now ("final" belongs to composite): a texture the pack puts in place of such a buffer counts only until then. */
    private int written;
    private int mipmapped;

    private final class Names implements Screen.Images {
        final boolean world;

        Names(boolean world) {
            this.world = world;
        }

        @Override
        public Image sampler(Translated.Resource x, long[] out) {
            return find(x, out, world);
        }

        @Override
        public Image image(Translated.Resource x, long[] out) {
            Image i;
            Own own = images.get(x.name());
            if (own == null) own = byName.get(x.name());
            if (own != null) {
                i = own.image;
            } else if (x.name().startsWith("colorimg")) {
                Targets.Buffer b = r.targets.buffers[Integer.parseInt(x.name().substring(8))];
                i = b == null ? null : b.main();
            } else if (x.name().equals(Rebuild.WHO)) {
                i = who;
            } else if (x.name().startsWith("shadowcolorimg")) {
                i = shadow.color(Integer.parseInt(x.name().substring(14)));
            } else {
                i = null;
            }
            if (i == null || i.store == 0) i = nothing(x.glsl());
            out[0] = i.store;
            return i;
        }

        @Override
        public Gpu.Buffer storage(Translated.Resource x) {
            if (x.name().equals(Rebuild.MOTION) && r.world.tags != null && r.world.tags.movers != null) return r.world.tags.movers.buffer;
            Gpu.Buffer b = storage.get(x.index());
            if (b != null) return b;
            if (nobody == null) {
                nobody = new Gpu.Buffer(1 << 16, VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT, true, false);
                MemoryUtil.memSet(nobody.address, 0, nobody.size);
                Log.warn("The pack uses storage buffer " + x.index() + " (" + x.name() + ") without saying how big it is");
            }
            return nobody;
        }

        @Override
        public long uniforms() {
            return r.uniformBuffer.handle;
        }

        @Override
        public long zeros() {
            return zeros.handle;
        }
    }

    private final Names screenNames = new Names(false), worldNames = new Names(true);

    private static int smooth(int format) {
        return !Image.integer(format) && Gpu.supports(format, Gpu.FILTERED) ? Gpu.LINEAR : Gpu.NEAREST;
    }

    /** {@code world}: asked for by a program that draws the world, which must not read what it draws into. */
    private Image find(Translated.Resource x, long[] out, boolean world) {
        String name = x.name(), glsl = x.glsl();
        if (hues != null && name.equals(PlacedLamps.SAMPLER)) {
            out[0] = hues.view;
            out[1] = Gpu.sampler(Gpu.LINEAR); // it goes on at its rims from the other side
            return null;
        }
        if (noise != null && name.equals(NoiseVolume.SAMPLER)) {
            out[0] = noise.view;
            out[1] = Gpu.sampler(Gpu.LINEAR);
            return null;
        }
        if (name.equals(LandSkins.SAMPLER) && LandPictures.sheet() != null) {
            out[0] = LandPictures.sheet().view;
            out[1] = Gpu.sampler(Gpu.ATLAS);
            return null;
        }
        if (name.equals(LandSkins.ATLAS)) {
            out[0] = LandPictures.blocks();
            out[1] = Gpu.sampler(Gpu.ATLAS);
            return null;
        }
        boolean compare = glsl.contains("Shadow");
        int b = ShaderPack.bufferIndex(name);
        boolean real = !world && b >= 0 && b < 16 && (written & 1 << b) != 0;
        if (!real && textures.find(world ? "gbuffers" : stage.equals("final") ? "composite" : stage, name, dimensions(glsl), out)) return null;
        if (turned != null && name.equals(TURNED)) {
            out[0] = turned.view;
            out[1] = Gpu.sampler(Gpu.NEAREST | Gpu.CLAMP);
            return turned;
        }
        if (guest != null && name.equals(GUEST)) {
            out[0] = guest.view;
            out[1] = Gpu.sampler(Gpu.NEAREST | Gpu.CLAMP);
            return guest;
        }
        if (name.startsWith(Aside.IMAGE)) {
            Image s = small[name.charAt(Aside.IMAGE.length()) - '0'];
            out[0] = (s == null ? black : s).view;
            out[1] = Gpu.sampler(Gpu.NEAREST | Gpu.CLAMP);
            return s;
        }
        Image part = finished == null ? null : switch (name) {
            case Rebuild.SMALL -> finished;
            case Rebuild.SMALL_DEPTH -> r.targets.depth;
            case Rebuild.PAST -> past[pastAt];
            case Rebuild.SURE -> sure[pastAt];
            case Rebuild.WHO_SEEN -> who;
            default -> null;
        };
        if (part != null) {
            out[0] = part.view;
            out[1] = Gpu.sampler((name.equals(Rebuild.PAST) || name.equals(Rebuild.SURE) || name.equals(Rebuild.SMALL) ? Gpu.LINEAR : Gpu.NEAREST) | Gpu.CLAMP);
            return part;
        }
        Own own = byName.get(name);
        if (own != null && own.image != null) {
            out[0] = own.image.view;
            out[1] = Gpu.sampler(smooth(own.format.vk()) | Gpu.CLAMP);
            return own.image;
        }
        Image i = null;
        int flags = Gpu.NEAREST | Gpu.CLAMP;
        if (b >= 0 && b < 16 && !compare) {
            Targets.Buffer t = r.targets.buffers[b];
            if (t != null) {
                Image copy = world ? r.world.copies[b] : null;
                i = copy != null ? copy : t.main();
                if (world && copy == null && r.world.into(b)) i = nothing(glsl); // seen for the first time in the middle of a frame: the copy comes with the next one
                // the world reads the smaller levels a pass before it has made (a pass of its own that does nothing else, in Glimmer)
                flags = smooth(t.format.vk()) | Gpu.CLAMP | (i.mips > 1 && (world ? i.mipped : (mipmapped & 1 << b) != 0) ? Gpu.MIPMAP : 0);
            }
        } else {
            switch (name) {
                case "depthtex0", "gdepthtex" -> i = world ? r.targets.depth1 : r.targets.depth;
                case "depthtex1" -> i = r.targets.depth1;
                case "depthtex2" -> i = r.targets.depth2;
                case "shadowtex0", "shadowtex0HW", "watershadow" -> i = shadow.depth(0);
                case "shadowtex1", "shadowtex1HW" -> i = shadow.depth(1);
                case "shadow" -> i = shadow.depth(watershadow ? 1 : 0);
                case "normals" -> i = world ? flat : null;
                case "dhDepthTex", "dhDepthTex0" -> i = r.distance == null || r.distance.joined ? white : r.distance.drawing ? r.distance.depth1 : r.distance.depth;
                case "dhDepthTex1" -> i = r.distance == null || r.distance.joined ? white : r.distance.depth1;
                default -> {
                    if (name.startsWith("shadowcolor")) {
                        int k = name.length() > 11 ? name.charAt(11) - '0' : 0;
                        i = k >= 0 && k < 8 ? shadow.color(k) : null;
                        flags = shadow.colorFlags(k);
                        if (i == null) i = white;
                    }
                }
            }
            if (name.startsWith("shadowtex") || name.equals("shadow") || name.equals("watershadow")) flags = shadow.depthFlags(name.startsWith("shadowtex1") || name.equals("shadow") && watershadow ? 1 : 0, compare);
        }
        if (compare && (i == null || i.aspect != VK12.VK_IMAGE_ASPECT_DEPTH_BIT)) {
            i = noShadow;
            flags = Gpu.LINEAR | Gpu.CLAMP | Gpu.COMPARE;
        }
        if (compare) flags |= Gpu.COMPARE;
        // a name nothing is behind ("texture", "tex", "lightmap" ...) is the first unit's, and there the first buffer is
        if (i == null && !world && glsl.equals("sampler2D") && r.targets.buffers[0] != null) {
            i = r.targets.buffers[0].main();
            flags = smooth(i.format) | Gpu.CLAMP;
        }
        if (i == null || Image.integer(i.format) != (glsl.startsWith("u") || glsl.startsWith("i"))) {
            if (i == null && name.startsWith("depthtex")) i = white;
            else i = nothing(glsl);
        }
        out[0] = i.view;
        out[1] = Gpu.sampler(flags);
        return i;
    }

    /** Binds the pack's side (set 0) of a program that draws the world. */
    void bindWorld(Program p) {
        if (p.t.resources.isEmpty()) return;
        Screen.bind(r.commands, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, p, set(p, worldNames).handle, r.uniformAt);
    }

    private Screen.Set set(Program p, Names names) {
        return Screen.set(p, kept.computeIfAbsent(p, k -> new Screen.Kept()), sets, names, r.uniformRoom);
    }

    // ---- what mods draw into the world with shaders of their own

    /**
     * No pack has a program for such things, Better Clouds' clouds for one. They are drawn with the mod's own pipeline into a clear picture of the kind the
     * game has, and that is laid over what the pack has drawn so far. Blending on nothing leaves colours that are as weak already as they are clear.
     * The game counts depth backwards, far is 0, and packs want far at 1: the world's depth is turned round for the mod, and what it writes is turned back.
     */
    static final String GUEST = "amGuest";
    private static final String GUEST_OVER = """
            #version 130
            uniform sampler2D amGuest;
            varying vec2 uv;
            void main() {
                vec4 c = texture2D(amGuest, uv);
                if (c == vec4(0.0)) discard;
                gl_FragData[0] = c;
                gl_FragData[1] = c;
            }
            """;
    private static final String TURNED = "amTurned";
    private static final String TURN = """
            #version 130
            uniform sampler2D amTurned;
            varying vec2 uv;
            void main() {
                gl_FragDepth = 1.0 - texture2D(amTurned, uv).r;
            }
            """;
    private Image guest, guestDepth, turned;
    private Screen over, turner;
    private long turnAll, turnNearer;
    /** The pass for them is open, and the world's is not. */
    boolean guesting;

    /** Opens the clear picture. {@code format}: of the game's own, which the pipelines of mods are made for. */
    void guest(int format) {
        int w = r.targets.width, h = r.targets.height;
        if (guest == null || guest.width != w || guest.height != h || guest.format != format) {
            if (guest != null) guest.close();
            if (guestDepth != null) guestDepth.close();
            guest = new Image("mods", format, w, h, 1, 2, 1, false, Image.DRAWN);
            guestDepth = Image.depth("depth for mods", w, h, 1);
            Passes.forget();
            changed();
        }
        if (over == null) {
            PackInfo.Program clouds = r.info.geometry.get(Role.CLOUDS.program);
            int to = clouds == null || clouds.drawBuffers == null || clouds.drawBuffers.length == 0 ? 0 : clouds.drawBuffers[0];
            PackInfo.Program p = new PackInfo.Program();
            p.name = "antimatter_mods";
            p.folder = "";
            // Our own packs note in a second buffer where water is, and what covers the water takes that away.
            boolean mark = r.pack.nativeFormat() && r.targets.buffers[2] != null;
            p.drawBuffers = mark ? new int[]{to, 2} : new int[]{to};
            p.blend = mark ? Map.of(to, new PackInfo.Blend(false, 1, 0x303, 1, 0x303), 2, new PackInfo.Blend(false, 0, 0x303, 0, 0x303)) : Map.of(to, new PackInfo.Blend(false, 1, 0x303, 1, 0x303));
            p.sources.put(Stage.VERTEX, "#version 120\nvarying vec2 uv;\nvoid main() {\n    gl_Position = ftransform();\n    uv = gl_MultiTexCoord0.xy;\n}\n");
            p.sources.put(Stage.FRAGMENT, mark ? GUEST_OVER : GUEST_OVER.replace("    gl_FragData[1] = c;\n", ""));
            over = make(p);
            p = new PackInfo.Program();
            p.name = "antimatter_mods_depth";
            p.folder = "";
            p.drawBuffers = new int[0];
            p.sources.put(Stage.VERTEX, "#version 120\nvarying vec2 uv;\nvoid main() {\n    gl_Position = ftransform();\n    uv = gl_MultiTexCoord0.xy;\n}\n");
            p.sources.put(Stage.FRAGMENT, TURN);
            turner = make(p);
            if (over == null || turner == null) throw new IllegalStateException("the programs for what mods draw could not be made");
            long only = Passes.pass(new int[0], r.targets.depth.format, 0);
            turnAll = turner.program.pipeline(new Program.State(only, Program.Vertices.NONE, VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, false, 3 | VK12.VK_COMPARE_OP_ALWAYS << 2, 0, 0, List.of(), 0, -1, false, false));
            turnNearer = turner.program.pipeline(new Program.State(only, Program.Vertices.NONE, VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, false, 3 | VK12.VK_COMPARE_OP_LESS << 2, 0, 0, List.of(), 0, -1, false, false));
        }
        turnDepth(r.targets.depth, guestDepth, turnAll);
        int[] formats = {format};
        long pass = Passes.pass(formats, r.targets.depth.format, 0);
        Passes.begin(r.commands, Passes.pass(formats, r.targets.depth.format, Passes.CLEAR), Passes.frame(pass, w, h, guest.target, guestDepth.target), 0, 0, w, h, 1, new float[5], true);
        guesting = true;
    }

    private void turnDepth(Image from, Image to, long pipeline) {
        VkCommandBuffer c = r.commands;
        turned = from;
        long pass = Passes.pass(new int[0], to.format, 0);
        Passes.begin(c, pass, Passes.frame(pass, to.width, to.height, to.target), 0, 0, to.width, to.height, 0, null, true);
        Passes.view(c, 0, 0, to.width, to.height, 0, 1);
        Passes.scissor(c, 0, 0, to.width, to.height);
        VK12.vkCmdBindPipeline(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        Screen.bind(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, turner.program, set(turner.program, screenNames).handle, r.uniformAt);
        VK12.vkCmdDraw(c, 4, 1, 0, 0);
        VK12.vkCmdEndRenderPass(c);
        Gpu.barrier(c, Gpu.STAGE_DEPTH, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
    }

    /** What was drawn there goes into the pack's picture. The world's pass can begin again after it. */
    void guestDone() {
        guesting = false;
        VkCommandBuffer c = r.commands;
        VK12.vkCmdEndRenderPass(c);
        Gpu.barrier(c, Gpu.STAGE_COLOR | Gpu.STAGE_DEPTH, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
        if (Dump.now()) Dump.image(c, "mods", guest);
        turnDepth(guestDepth, r.targets.depth, turnNearer);
        int n = over.writes.length;
        long[] views = new long[n];
        int[] formats = new int[n];
        for (int i = 0; i < n; i++) {
            Image to = r.targets.buffers[over.writes[i]].main();
            views[i] = to.target;
            formats[i] = to.format;
        }
        draw(over, set(over.program, screenNames), views, formats, guest.width, guest.height, Passes.LOAD);
        Gpu.barrier(c, Gpu.STAGE_COLOR, Gpu.WRITE, Gpu.STAGE_ALL, Gpu.READ | Gpu.WRITE);
    }

    void dropGuest() {
        if (guest != null) guest.close();
        if (guestDepth != null) guestDepth.close();
        guest = guestDepth = turned = null;
    }

    // ---- what has been written and not yet waited for

    private final Set<Image> wrote = Collections.newSetFromMap(new IdentityHashMap<>());
    private long wroteIn;
    private boolean wroteStorage;

    private void wrote(Image i, long stages) {
        wrote.add(i);
        i.mipped = false;
        wroteIn |= stages;
    }

    /** Waits for everything written so far when one of these images (or storage) is in it. */
    private void before(long stages, Image[] reads, Image[] draws, boolean storages) {
        if (wroteIn == 0) return;
        boolean wait = storages && wroteStorage;
        for (int i = 0; !wait && reads != null && i < reads.length; i++) wait = reads[i] != null && wrote.contains(reads[i]);
        for (int i = 0; !wait && draws != null && i < draws.length; i++) wait = wrote.contains(draws[i]);
        if (wait) settle(stages);
    }

    private void settle(long stages) {
        if (wroteIn == 0) return;
        Gpu.barrier(r.commands, wroteIn, Gpu.WRITE, stages, Gpu.READ | Gpu.WRITE);
        wroteIn = 0;
        wroteStorage = false;
        wrote.clear();
    }

    private static final long LATER = Gpu.STAGE_VERTEX | Gpu.STAGE_FRAGMENT | Gpu.STAGE_COLOR | Gpu.STAGE_COMPUTE | Gpu.STAGE_COPY
            | org.lwjgl.vulkan.KHRSynchronization2.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT_KHR;

    private static boolean stores(Program p) {
        for (Translated.Resource x : p.t.resources) if (x.type() == Translated.Type.STORAGE || x.type() == Translated.Type.IMAGE) return true;
        return false;
    }

    // ---- running them

    /** All programs of a group; every buffer one writes changes sides afterwards. "begin" is the first call of a frame, "shadowcomp" draws the shadow map first. */
    void run(String group) {
        Watch.mark(r.commands, group);
        if (Dump.lab("no" + group)) return;
        if (group.equals("begin")) begin();
        if (group.equals("composite") && centre) sampleCentre();
        for (int a : r.world.attachments) r.targets.buffers[a].main().mipped = false;
        if (group.equals("shadowcomp")) shadow.render();
        else steps(group);
    }

    void steps(String group) {
        boolean light = group.startsWith("shadow");
        Targets.Buffer[] buffers = light ? shadow.colors : r.targets.buffers;
        int before = r.info.flipBefore.getOrDefault(group, 0);
        for (int i = 0; i < buffers.length; i++) if ((before & 1 << i) != 0 && buffers[i] != null) buffers[i].flip();
        written = light ? 0 : before;
        List<Screen> l = passes.get(group);
        if (l == null || l.isEmpty()) return;
        stage = group;
        int w = light ? shadow.resolution : r.targets.width, h = light ? shadow.resolution : r.targets.height;
        for (Screen x : l) {
            Screen s = x.other != null && Watch.off("shorter") ? x.other : x;
            boolean asked = s.quick != null && !light && fits(s, buffers);
            if (asked) {
                s.choice.frame(r.commands);
                if ((s.choice.on || ALWAYS) && !Watch.off("quick")) s = x.quick;
            }
            for (int i = 0; i < s.computes.size(); i++) compute(s.computeAbout.get(i), s.computes.get(i), buffers, w, h, i > 0 && r.info.concurrentCompute);
            if (s.program != null) {
                Image[] to = new Image[s.writes.length];
                boolean fine = true;
                for (int i = 0; i < to.length; i++) {
                    int b = s.writes[i];
                    Targets.Buffer t = b >= 0 && b < buffers.length ? buffers[b] : null;
                    fine &= t != null;
                    if (t != null) to[i] = t.alt();
                }
                if (fine && asked) x.choice.begin(r.commands);
                if (fine && s != x && s == x.quick) aside(x, buffers);
                if (fine) draw(s, buffers, to);
                if (fine && asked) x.choice.end(r.commands);
            }
            for (int m = s.flips; m != 0; m &= m - 1) {
                int b = Integer.numberOfTrailingZeros(m);
                if (b < buffers.length && buffers[b] != null) buffers[b].flip();
            }
            if (!light) written |= s.flips;
        }
        settle(Gpu.STAGE_ALL);
    }

    private static final boolean ALWAYS = Boolean.getBoolean("antimatter_shaders.fastAlways");
    /** The small images, half as wide and high as the screen: every pass that uses them fills them first. */
    private final Image[] small = new Image[Aside.MOST_IMAGES];

    private static int[] small(int n) {
        int[] f = new int[n];
        java.util.Arrays.fill(f, VK12.VK_FORMAT_R16G16B16A16_SFLOAT);
        return f;
    }

    /** All it writes is as large as the screen: the small images and the depth belong to that size. */
    private boolean fits(Screen s, Targets.Buffer[] buffers) {
        for (int b : s.writes) {
            Image i = b >= 0 && b < buffers.length && buffers[b] != null ? buffers[b].alt() : null;
            if (i == null || i.width != r.targets.width || i.height != r.targets.height) return false;
        }
        return true;
    }

    /** Works out the dear parts of the pass that comes next, one pixel in four. */
    private void aside(Screen s, Targets.Buffer[] buffers) {
        int n = s.sideImages, w = (r.targets.width + 1) / 2, h = (r.targets.height + 1) / 2;
        long[] views = new long[n];
        Image[] to = new Image[n];
        for (int i = 0; i < n; i++) {
            to[i] = small[i];
            views[i] = small[i].target;
        }
        mipmaps(s.about.mipmaps, buffers);
        Screen.Set set = s.side.t.resources.isEmpty() ? null : set(s.side, screenNames);
        before(LATER, set == null ? null : set.images, to, false);
        VkCommandBuffer c = r.commands;
        if (Watch.ON) Watch.mark(c, s.name + " aside");
        long loads = 0;
        for (int i = 0; i < n; i++) loads |= (long) Passes.DROP << i * 2;
        int[] formats = small(n);
        long pass = Passes.pass(formats, 0, 0);
        Passes.begin(c, Passes.pass(formats, 0, loads), Passes.frame(pass, w, h, views), 0, 0, w, h, n, null, false);
        Passes.view(c, 0, 0, w, h, 0, 1);
        Passes.scissor(c, 0, 0, w, h);
        VK12.vkCmdBindPipeline(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, s.sidePipeline(pass));
        if (set != null) Screen.bind(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, s.side, set.handle, r.uniformAt);
        VK12.vkCmdDraw(c, 4, 1, 0, 0);
        VK12.vkCmdEndRenderPass(c);
        for (Image i : to) wrote(i, Gpu.STAGE_COLOR);
        if (Dump.now()) for (Image i : to) Dump.image(c, s.name + "_" + i.name.replace(' ', '_'), i);
    }

    /** Makes the smaller levels of an image. The caller has waited for the first and waits for {@link Levels#STAGES}. */
    void levels(Image i) {
        if (Watch.ON) Watch.mark(r.commands, "mipmaps " + i.name);
        levels.make(r.commands, i, kept, sets);
    }

    private void mipmaps(int bits, Targets.Buffer[] buffers) {
        mipmapped = bits;
        for (int m = bits; m != 0; m &= m - 1) {
            int k = Integer.numberOfTrailingZeros(m);
            Image i = k < buffers.length && buffers[k] != null ? buffers[k].main() : null;
            if (i == null || i.mips < 2 || i.mipped) continue;
            if (wrote.contains(i)) settle(LATER);
            levels(i);
            wrote.add(i);
            wroteIn |= Levels.STAGES;
        }
    }

    private void compute(PackInfo.Compute about, Program p, Targets.Buffer[] buffers, int w, int h, boolean together) {
        VkCommandBuffer c = r.commands;
        Watch.mark(c, "compute " + p.name);
        mipmaps(about.mipmaps, buffers);
        Screen.Set set = p.t.resources.isEmpty() ? null : set(p, screenNames);
        boolean stores = stores(p);
        if (!together) before(LATER, set == null ? null : set.images, null, stores);
        VK12.vkCmdBindPipeline(c, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, p.computePipeline());
        if (set != null) Screen.bind(c, VK12.VK_PIPELINE_BIND_POINT_COMPUTE, p, set.handle, r.uniformAt);
        Gpu.Buffer from = about.indirectBuffer >= 0 ? storage.get(about.indirectBuffer) : null;
        if (from != null) {
            if (wroteStorage) settle(LATER);
            VK12.vkCmdDispatchIndirect(c, from.handle, about.indirectOffset);
        } else if (about.relative != null) {
            int[] g = p.t.workGroup == null ? new int[]{1, 1, 1} : p.t.workGroup;
            int x = (int) Math.ceil(Math.ceil(w * about.relative[0]) / Math.max(1, g[0])), y = (int) Math.ceil(Math.ceil(h * about.relative[1]) / Math.max(1, g[1]));
            VK12.vkCmdDispatch(c, Math.max(1, x), Math.max(1, y), 1);
        } else {
            VK12.vkCmdDispatch(c, about.groups[0], about.groups[1], about.groups[2]);
        }
        stored(p, set, Gpu.STAGE_COMPUTE);
    }

    /** Notes what a program may have written besides its attachments. */
    private void stored(Program p, Screen.Set set, long stages) {
        if (set == null) return;
        for (int i = 0; i < p.t.resources.size(); i++) {
            Translated.Resource x = p.t.resources.get(i);
            if (x.type() == Translated.Type.STORAGE) {
                wroteStorage = true;
                wroteIn |= stages;
            } else if (x.type() == Translated.Type.IMAGE && set.images[i] != null) {
                wrote(set.images[i], stages);
            }
        }
    }

    /** The final program into the game's own picture. */
    void fin(long view, int format, int w, int h) {
        List<Screen> l = passes.get("final");
        stage = "final";
        Screen s = l == null || l.isEmpty() ? null : l.getFirst();
        if (s != null) for (int i = 0; i < s.computes.size(); i++) compute(s.computeAbout.get(i), s.computes.get(i), r.targets.buffers, w, h, i > 0 && r.info.concurrentCompute);
        if (s == null || s.program == null) s = plain;
        mipmaps(s.about.mipmaps, r.targets.buffers);
        Screen.Set set = s.program.t.resources.isEmpty() ? null : set(s.program, screenNames);
        before(LATER, set == null ? null : set.images, null, stores(s.program));
        draw(s, set, new long[]{view}, new int[]{format}, w, h, Passes.LOAD);
        stored(s.program, set, Gpu.STAGE_FRAGMENT);
        wroteIn |= Gpu.STAGE_COLOR;
        settle(Gpu.STAGE_ALL);
        r.state.renderStage = 0;
    }

    // ---- the full size from small pictures (glsl/Rebuild)

    private Screen join;
    /** The last two of the full size and how much is known of each pixel; {@link #pastAt}: the newer ones. */
    private final Image[] past = new Image[2], sure = new Image[2];
    private int pastAt;
    private boolean pastThere;

    /** Whose every pixel of the small picture is. */
    private Image who;

    /** Before the world is drawn: every pixel is nobody's. Barriers are the caller's. */
    void nobody(VkCommandBuffer c) {
        if (who == null || who.width != r.targets.width || who.height != r.targets.height) {
            if (who != null) who.close();
            who = new Image("whose", VK12.VK_FORMAT_R32_UINT, r.targets.width, r.targets.height, 1, 2, 1, false, Image.LOADED | VK12.VK_IMAGE_USAGE_STORAGE_BIT);
            changed();
        }
        who.clear(c, -1);
    }

    /** There is a picture of the full size from the last frame. */
    boolean pastKnown() {
        return pastThere;
    }

    /** Debug: other texts for {@link Rebuild#JOIN}, files with a colon between them, that take turns every 64 frames (the table of times has a line for each). */
    private static final String[] LAB = System.getProperty("antimatter_shaders.joinFile", "").isEmpty() ? null : System.getProperty("antimatter_shaders.joinFile").split(":");
    private Screen[] joins;
    private int turn;

    private static String lab(String file) {
        try {
            return java.nio.file.Files.readString(java.nio.file.Path.of(file));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private void parts() {
        if (LAB == null) {
            join = part("antimatter_join", Rebuild.JOIN);
            return;
        }
        joins = new Screen[LAB.length];
        for (int i = 0; i < LAB.length; i++) joins[i] = part("antimatter_join " + java.nio.file.Path.of(LAB[i]).getFileName(), lab(LAB[i]));
        join = joins[0];
    }

    private Screen part(String name, String text) {
        PackInfo.Program j = new PackInfo.Program();
        j.name = name;
        j.folder = "";
        j.drawBuffers = new int[]{0, 1, 2};
        j.sources.put(Stage.VERTEX, Rebuild.VERTEX);
        j.sources.put(Stage.FRAGMENT, Rebuild.movers(text));
        Screen s = make(j);
        if (s == null) throw new IllegalStateException("the program for the full size could not be made");
        return s;
    }

    private void dropPast() {
        for (Image i : new Image[]{past[0], past[1], sure[0], sure[1]}) if (i != null) i.close();
        past[0] = past[1] = sure[0] = sure[1] = null;
        pastThere = false;
    }

    private static final int PAST = VK12.VK_FORMAT_A2B10G10R10_UNORM_PACK32, SURE = VK12.VK_FORMAT_R8_UNORM;

    /** What {@link #join} writes to, the game's own picture last. */
    private static int[] joined(int format) {
        return new int[]{PAST, SURE, format};
    }

    /** The pack's last program into the small picture, then the full size into the game's own. */
    void rebuild(long view, int format, int w, int h) {
        int sw = r.targets.width, sh = r.targets.height;
        finished(format, sw, sh);
        if (past[0] == null || past[0].width != w || past[0].height != h) {
            dropPast();
            for (int i = 0; i < 2; i++) {
                past[i] = new Image("full size " + i, PAST, w, h, 1, 2, 1, false, Image.DRAWN);
                sure[i] = new Image("full size, how sure " + i, SURE, w, h, 1, 2, 1, false, Image.DRAWN);
            }
            changed();
        }
        fin(finished.target, format, sw, sh);
        Image[] to = {past[1 - pastAt], sure[1 - pastAt]};
        if (who != null) wrote(who, Gpu.STAGE_FRAGMENT);
        settle(LATER);
        if (joins != null) join = joins[turn++ / 64 % joins.length];
        Screen.Set set = set(join.program, screenNames);
        draw(join, set, new long[]{to[0].target, to[1].target, view}, joined(format), w, h, (long) Passes.DROP | (long) Passes.DROP << 2);
        for (Image i : to) wrote(i, Gpu.STAGE_COLOR);
        pastAt = 1 - pastAt;
        pastThere = true;
        settle(Gpu.STAGE_ALL);
        lookForBlack(to[0]);
        if (Dump.now()) for (Image i : new Image[]{finished, to[0]}) Dump.image(r.commands, i.name.replace(' ', '_'), i);
    }

    // ---- Render Scale below 100: the pack's finished picture is smaller than the game's

    private static final String LARGER = """
            #version 130
            uniform sampler2D amSmall;
            uniform float amLobe;
            varying vec2 uv;
            void main() {
                vec2 one = 1.0 / vec2(textureSize(amSmall, 0));
                vec3 c = texture2D(amSmall, uv).rgb;
                if (amLobe < 0.0) {
                    // the core's rule: even areas take all of it, hard edges little, and nothing leaves the range of the five
                    vec3 up = texture2D(amSmall, uv + vec2(0.0, one.y)).rgb, down = texture2D(amSmall, uv - vec2(0.0, one.y)).rgb;
                    vec3 right = texture2D(amSmall, uv + vec2(one.x, 0.0)).rgb, left = texture2D(amSmall, uv - vec2(one.x, 0.0)).rgb;
                    vec3 low = min(c, min(min(up, down), min(left, right))), high = max(c, max(max(up, down), max(left, right)));
                    vec3 weight = sqrt(clamp(min(low, 1.0 - high) / max(high, vec3(1.0 / 256.0)), 0.0, 1.0)) * amLobe;
                    c = clamp((c + weight * (up + down + left + right)) / (1.0 + 4.0 * weight), low, high);
                }
                gl_FragData[0] = vec4(c, 1.0);
            }
            """;
    private Screen larger;
    private Image finished;

    /** The pack's last program into a picture of its own size, and that one, sharpened, onto all of the game's. */
    void enlarge(long view, int format, int w, int h) {
        int sw = r.targets.width, sh = r.targets.height;
        if (larger == null) {
            PackInfo.Program p = new PackInfo.Program();
            p.name = "antimatter_larger";
            p.folder = "";
            p.drawBuffers = new int[]{0};
            p.sources.put(Stage.VERTEX, "#version 120\nvarying vec2 uv;\nvoid main() {\n    gl_Position = ftransform();\n    uv = gl_MultiTexCoord0.xy;\n}\n");
            p.sources.put(Stage.FRAGMENT, LARGER);
            larger = make(p);
            if (larger == null) throw new IllegalStateException("the program for Render Scale could not be made");
        }
        finished(format, sw, sh);
        fin(finished.target, format, sw, sh);
        draw(larger, set(larger.program, screenNames), new long[]{view}, new int[]{format}, w, h, Passes.LOAD);
        wroteIn |= Gpu.STAGE_COLOR;
        settle(Gpu.STAGE_ALL);
    }

    private void finished(int format, int w, int h) {
        if (finished != null && finished.width == w && finished.height == h && finished.format == format) return;
        if (finished != null) finished.close();
        finished = new Image("finished", format, w, h, 1, 2, 1, false, Image.DRAWN);
        changed();
    }

    void dropSmall() {
        if (finished != null) finished.close();
        finished = null;
        if (who != null) who.close();
        who = null;
        dropPast();
    }

    private void draw(Screen s, Targets.Buffer[] buffers, Image[] to) {
        int n = to.length, w = Integer.MAX_VALUE, h = Integer.MAX_VALUE;
        long[] views = new long[n];
        int[] formats = new int[n];
        long loads = 0;
        for (int i = 0; i < n; i++) {
            views[i] = to[i].target;
            formats[i] = to[i].format;
            w = Math.min(w, to[i].width);
            h = Math.min(h, to[i].height);
            if (s.covers(i) && !Dump.lab("nodrop")) loads |= (long) Passes.DROP << i * 2;
        }
        for (int i = 0; i < n; i++) if (to[i].width != w || to[i].height != h) loads &= ~(3L << i * 2);
        mipmaps(s.about.mipmaps, buffers);
        Screen.Set set = s.program.t.resources.isEmpty() ? null : set(s.program, screenNames);
        before(LATER, set == null ? null : set.images, to, stores(s.program));
        draw(s, set, views, formats, w, h, loads);
        for (Image i : to) wrote(i, Gpu.STAGE_COLOR);
        if (Dump.now()) for (int i = 0; i < n; i++) Dump.image(r.commands, s.name + "_" + s.writes[i], to[i]);
        stored(s.program, set, Gpu.STAGE_FRAGMENT | Gpu.STAGE_VERTEX);
    }

    private void draw(Screen s, Screen.Set set, long[] views, int[] formats, int w, int h, long loads) {
        VkCommandBuffer c = r.commands;
        if (Watch.ON) Watch.mark(c, s.name + " " + w + "x" + h + (s.about.scale != 1 ? " *" + s.about.scale : ""));
        long pass = Passes.pass(formats, 0, 0);
        Passes.begin(c, loads == 0 ? pass : Passes.pass(formats, 0, loads), Passes.frame(pass, w, h, views), 0, 0, w, h, formats.length, null, false);
        Passes.view(c, w * s.about.offsetX, h * s.about.offsetY, Math.max(1, w * s.about.scale), Math.max(1, h * s.about.scale), 0, 1);
        Passes.scissor(c, 0, 0, w, h);
        VK12.vkCmdBindPipeline(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, s.pipeline(pass, formats.length));
        if (set != null) Screen.bind(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, s.program, set.handle, r.uniformAt);
        VK12.vkCmdDraw(c, 4, 1, 0, 0);
        VK12.vkCmdEndRenderPass(c);
    }

    // ---- does the finished picture turn black again and again?

    private static final int POINTS = BlackWatch.WIDE * BlackWatch.HIGH;
    private final BlackWatch blackWatch = new BlackWatch();
    private final Gpu.Buffer[] points = new Gpu.Buffer[6];
    private final long[] pointsOf = {-1, -1, -1, -1, -1, -1};
    private final float[] brightest = new float[POINTS];
    private int pointsAt;

    /** Reads the points of a picture the graphics card has finished (some frames old, nobody waits) and asks for this one's: ten bits for each colour. */
    private void lookForBlack(Image d) {
        long now = Gpu.submit();
        for (int n = 0; n < points.length; n++) { // the oldest first
            int i = (pointsAt + n) % points.length;
            if (pointsOf[i] < 0) continue;
            if (pointsOf[i] > now - 2) break;
            pointsOf[i] = -1;
            for (int k = 0; k < POINTS; k++) {
                int v = MemoryUtil.memGetInt(points[i].address + k * 4L);
                brightest[k] = Math.max(v & 1023, Math.max(v >>> 10 & 1023, v >>> 20 & 1023)) / 1023f;
            }
            if (blackWatch.next(brightest)) rip.antimatter.shaders.pack.FastRendering.turnsBlack();
        }
        int i = pointsAt;
        if (pointsOf[i] >= 0) return; // still on its way
        if (points[i] == null) points[i] = new Gpu.Buffer(POINTS * 4, VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT, true, true);
        VkCommandBuffer c = r.commands;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var x = VkBufferImageCopy.calloc(POINTS, stack);
            for (int k = 0; k < POINTS; k++) {
                x.get(k).bufferOffset(k * 4L);
                x.get(k).imageSubresource().aspectMask(1).layerCount(1);
                x.get(k).imageOffset().set((k % BlackWatch.WIDE * 2 + 1) * d.width / (2 * BlackWatch.WIDE), (k / BlackWatch.WIDE * 2 + 1) * d.height / (2 * BlackWatch.HIGH), 0);
                x.get(k).imageExtent().set(1, 1, 1);
            }
            VK12.vkCmdCopyImageToBuffer(c, d.image, Image.GENERAL, points[i].handle, x);
        }
        Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, org.lwjgl.vulkan.KHRSynchronization2.VK_PIPELINE_STAGE_2_HOST_BIT_KHR, org.lwjgl.vulkan.KHRSynchronization2.VK_ACCESS_2_HOST_READ_BIT_KHR);
        pointsOf[i] = now;
        pointsAt = (i + 1) % points.length;
    }

    // ---- the depth in the middle of the screen, for packs that focus on it

    private final Gpu.Buffer[] centres = new Gpu.Buffer[4];
    private final long[] centreOf = {-1, -1, -1, -1};
    private int centreAt;
    private boolean centreKnown;
    private float centreSmooth = 1;

    /** Reads the newest value the graphics card has finished (some frames old, nobody waits) and asks for this frame's. */
    private void sampleCentre() {
        long now = Gpu.submit(), best = -1;
        float value = 0;
        for (int i = 0; i < centres.length; i++) {
            if (centreOf[i] < 0 || centreOf[i] > now - 2 || centreOf[i] <= best) continue;
            best = centreOf[i];
            value = MemoryUtil.memGetFloat(centres[i].address);
        }
        if (best >= 0) {
            float half = 1;
            try {
                half = Float.parseFloat(r.info.consts.getOrDefault("centerDepthHalflife", "1").trim());
            } catch (NumberFormatException ignored) {
                // the default
            }
            if (!centreKnown) centreSmooth = value;
            centreKnown = true;
            centreSmooth += (value - centreSmooth) * (half <= 0 ? 1 : 1 - (float) Math.pow(0.5, r.state.frameTime * rip.antimatter.shaders.uniform.FrameState.SMOOTH_TICKS_PER_SECOND / half));
            r.state.centerDepth = centreSmooth;
        }
        int i = centreAt = (centreAt + 1) % centres.length;
        if (centreOf[i] > now - 2) return; // still on its way
        if (centres[i] == null) centres[i] = new Gpu.Buffer(16, VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT, true, true);
        VkCommandBuffer c = r.commands;
        Image d = r.targets.depth;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var x = VkBufferImageCopy.calloc(1, stack);
            x.imageSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_DEPTH_BIT).layerCount(1);
            x.imageOffset().set(d.width / 2, d.height / 2, 0);
            x.imageExtent().set(1, 1, 1);
            VK12.vkCmdCopyImageToBuffer(c, d.image, Image.GENERAL, centres[i].handle, x);
        }
        Gpu.barrier(c, Gpu.STAGE_COPY, Gpu.WRITE, org.lwjgl.vulkan.KHRSynchronization2.VK_PIPELINE_STAGE_2_HOST_BIT_KHR, org.lwjgl.vulkan.KHRSynchronization2.VK_ACCESS_2_HOST_READ_BIT_KHR);
        centreOf[i] = now;
    }

    /** Images were made anew: every set that names one is out of date. */
    void changed() {
        kept.clear();
        sets.close();
    }

    void close() {
        changed();
        for (List<Screen> l : passes.values()) for (Screen s : l) s.close();
        passes.clear();
        if (plain != null) plain.close();
        for (Image i : small) if (i != null) i.close();
        if (joins != null) for (Screen s : joins) s.close();
        else if (join != null) join.close();
        if (larger != null) larger.close();
        dropSmall();
        dropGuest();
        levels.close();
        shadow.close();
        if (textures != null) textures.close();
        for (Own o : images.values()) if (o.image != null) o.image.close();
        for (Gpu.Buffer b : storage.values()) b.close();
        for (Gpu.Buffer b : centres) if (b != null) b.close();
        for (Gpu.Buffer b : points) if (b != null) b.close();
        if (nobody != null) nobody.close();
        if (zeros != null) zeros.close();
        for (Image i : nothing.values()) i.close();
        for (Image i : new Image[]{white, black, flat, noShadow, hues, noise}) if (i != null) i.close();
        if (r.state.lamps != null) r.state.lamps.close();
    }
}
