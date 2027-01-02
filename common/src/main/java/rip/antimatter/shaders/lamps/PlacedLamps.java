package rip.antimatter.shaders.lamps;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.uniform.FrameState;
import rip.antimatter.shaders.uniform.Uniforms;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Tells {@link LampVolume} what stands in the world, for a pack that gives its lamps colours. Sections are read on a thread of its own and kept; one is read again when a block
 * in it changed that light has to do with, and the volume is made again then or when the camera has moved on. The render thread only hands over the chunks and takes
 * the finished colours.
 */
public final class PlacedLamps implements Uniforms.Source {
    /** The names the packs' programs know them by. */
    public static final String SAMPLER = "nativeHues", ON = "nativeHue";
    /**
     * What a program needs for it: {@code am_lampTint(place, normal, warm)} gives the colour of the light at a place (from the camera, along the world's axes), {@code warm}
     * where no coloured lamp reaches. {@code am_lampCamera}: the camera, wrapped around at 1024 blocks. Glsl 1.30 or newer.
     */
    public static final String GLSL = """
            uniform sampler3D nativeHues;
            uniform float nativeHue, nativeTint;
            vec3 am_lampTint(vec3 pos, vec3 normal, vec3 warm) {
                float edge = max(max(abs(pos.x), abs(pos.z)), 2.0 * abs(pos.y));
                if (nativeHue < 0.5 || edge >= 50.0) return warm;
                vec4 hue = texture(nativeHues, (pos + am_lampCamera + normal * 0.9) * vec3(1.0 / 128.0, 1.0 / 64.0, 1.0 / 128.0));
                hue *= nativeTint * (1.0 - smoothstep(38.0, 50.0, edge));
                return warm * (1.0 - hue.a) + hue.rgb;
            }
            """;
    /** The camera may move so many blocks from the middle before the volume follows; the programs fade out before its rim comes into view ({@link #GLSL}). */
    private static final int LOOSE = 6, LOOSE_UP = 4;
    /** Between two changes of blocks (ns): whoever builds quickly does not make every block a new volume. */
    private static final long PAUSE = 100_000_000L;
    private static final short[] AIR = new short[0], SOLID = new short[4097];

    static {
        Arrays.fill(SOLID, 0, 4096, LampVolume.block(15, 0, 0));
    }

    private static final ExecutorService HELPER;

    static {
        ThreadPoolExecutor p = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "Antimatter Shaders lamps");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 2);
            return t;
        });
        p.allowCoreThreadTimeOut(true);
        HELPER = p;
    }

    /** The one whose pack draws; changes of the world go to it. */
    private static volatile PlacedLamps listening;

    /** Group in the volume by the pack's block id. */
    private final byte[] groups;
    private final float[][] colours;
    /** Both are made when they are needed for the first time: some megabytes. Helper, and the render thread while that rests. */
    private LampVolume volume;
    private byte[] out;

    // render thread
    private ClientLevel level;
    private int x, y, z;
    private long looked, next;
    private boolean known, shown, wait;
    // from any thread
    private final Set<Long> changed = ConcurrentHashMap.newKeySet();
    private volatile boolean news;
    // from the helper
    private volatile int done;
    private static final int NOTHING = 0, COLOURS = 1, PLAIN = 2, AGAIN = 3;
    /** Sections as the volume wants them. Helper only. */
    private final Map<Long, short[]> sections = new HashMap<>();

    /** @param colours red, green, blue by the pack's block id; an id that is not here gives the plain warm light */
    public PlacedLamps(Map<Integer, float[]> colours) {
        int most = 0;
        for (int id : colours.keySet()) most = Math.max(most, id);
        groups = new byte[most + 1];
        float[][] all = new float[colours.size() + 1][];
        int n = 0;
        for (var e : new java.util.TreeMap<>(colours).entrySet()) {
            all[++n] = e.getValue();
            groups[e.getKey()] = (byte) n;
        }
        this.colours = all;
    }

    // ---- what happens in the world

    /** A block became another one. */
    public static void changed(BlockPos p, BlockState was, BlockState is) {
        PlacedLamps l = listening;
        if (l == null || was == is || was.getLightEmission() == is.getLightEmission() && LightOf.takes(was) == LightOf.takes(is) && (is.getLightEmission() == 0 || was.getBlock() == is.getBlock())) return;
        if (Math.abs(p.getX() - l.x) > LampVolume.WIDTH / 2 + 16 || Math.abs(p.getZ() - l.z) > LampVolume.WIDTH / 2 + 16 || Math.abs(p.getY() - l.y) > LampVolume.HEIGHT / 2 + 16) return;
        l.changed.add(key(p.getX() >> 4, p.getY() >> 4, p.getZ() >> 4));
        l.news = true;
    }

    /** A chunk has come, or has come anew. */
    public static void loaded(int cx, int cz) {
        PlacedLamps l = listening;
        if (l == null || Math.abs((cx << 4) + 8 - l.x) > LampVolume.WIDTH / 2 + 24 || Math.abs((cz << 4) + 8 - l.z) > LampVolume.WIDTH / 2 + 24) return;
        for (int sy = (l.y - LampVolume.HEIGHT / 2 >> 4) - 1; sy <= (l.y + LampVolume.HEIGHT / 2 >> 4) + 1; sy++) l.changed.add(key(cx, sy, cz));
        l.news = true;
    }

    private static long key(int x, int y, int z) {
        return (x & 0x3FFFFFL) << 42 | (y & 0xFFFFFL) << 22 | z & 0x3FFFFFL;
    }

    // ---- once a frame, render thread

    /** The colours that have just become ready ({@link LampVolume#BYTES} bytes), to be put on the graphics card now, or null. */
    public byte[] frame(FrameState s) {
        long now = System.nanoTime();
        ClientLevel l = Minecraft.getInstance().level;
        int bx = (int) Math.floor(s.camX), by = (int) Math.floor(s.camY), bz = (int) Math.floor(s.camZ);
        boolean gone = l != level || now - looked > 1_000_000_000L; // shaders were off for a while, and nobody listened
        looked = now;
        if (wait && done != NOTHING) {
            wait = false;
            boolean fresh = done == COLOURS;
            if (done != AGAIN) shown = known && fresh;
            done = NOTHING;
            if (shown && fresh && l == level) return out; // the next one is asked for in the next frame: it writes to the same place
        }
        if (listening != this) {
            listening = this;
            gone = true;
        }
        int away = Math.max(Math.abs(bx - x), Math.abs(bz - z)), up = Math.abs(by - y);
        if (gone || away > LampVolume.WIDTH / 4 || up > LampVolume.HEIGHT / 4) known = shown = false; // another place: what is there belongs to the old one
        if (gone) {
            level = l;
            forget = true;
        }
        if (l == null || s.ids == null || s.ids.blockStates == null || wait) return null;
        boolean moved = !known || away > LOOSE || up > LOOSE_UP;
        if (!moved && !(news && now >= next)) return null;
        news = false;
        next = now + PAUSE;
        x = bx;
        y = by;
        z = bz;
        known = wait = true;
        int x0 = bx - LampVolume.WIDTH / 2 - 2 >> 4, z0 = bz - LampVolume.WIDTH / 2 - 2 >> 4, n = (LampVolume.WIDTH >> 4) + 2;
        LevelChunkSection[][] chunks = new LevelChunkSection[n * n][];
        for (int cz = 0; cz < n; cz++) for (int cx = 0; cx < n; cx++) {
            LevelChunk c = l.getChunkSource().getChunk(x0 + cx, z0 + cz, ChunkStatus.FULL, false);
            if (c != null) chunks[cz * n + cx] = c.getSections();
        }
        int bottom = LightOf.lowest(l);
        int[] ids = s.ids.blockStates;
        boolean all = forget;
        forget = false;
        HELPER.execute(() -> make(chunks, x0, z0, n, bottom, ids, bx, by, bz, all));
        return null;
    }

    private boolean forget = true;

    /** The world is left while the pack rests: nothing of it is held on to. Render thread. */
    public void leave() {
        level = null;
        close();
        HELPER.execute(sections::clear);
    }

    /** The pack goes. */
    public void close() {
        if (listening == this) listening = null;
    }

    // ---- the helper

    private void make(LevelChunkSection[][] chunks, int x0, int z0, int n, int bottom, int[] ids, int cx, int cy, int cz, boolean all) {
        int result = PLAIN;
        try {
            if (volume == null) {
                volume = new LampVolume(colours);
                out = new byte[LampVolume.BYTES];
            }
            if (all) {
                sections.clear();
                changed.clear();
            }
            for (var i = changed.iterator(); i.hasNext(); ) {
                Long k = i.next();
                i.remove(); // before it is read: what changes meanwhile comes again
                sections.remove(k);
            }
            Set<Long> used = new java.util.HashSet<>();
            boolean lit = volume.fill((sx, sy, sz) -> {
                int c = (sz - z0) * n + sx - x0, s = sy - bottom;
                LevelChunkSection[] column = sx < x0 || sz < z0 || sx >= x0 + n || sz >= z0 + n ? null : chunks[c];
                if (column == null || s < 0 || s >= column.length || column[s] == null) return null; // not kept: it may come any moment
                long k = key(sx, sy, sz);
                used.add(k);
                short[] b = sections.computeIfAbsent(k, q -> read(column[s], ids));
                return b == AIR ? null : b;
            }, cx, cy, cz, out);
            sections.keySet().retainAll(used);
            if (lit) result = COLOURS;
            failed = 0;
        } catch (RuntimeException e) {
            // a section can change while it is read: what is shown stays, and it is read once more
            sections.clear();
            result = ++failed < 20 ? AGAIN : PLAIN;
            if (failed == 20) Log.warn("The colours of placed lamps are left out here: " + e);
            else news = failed < 20;
        } catch (Error e) {
            Log.warn("The colours of placed lamps are left out here: " + e);
        }
        done = result;
    }

    /** In a row. */
    private int failed;

    private short[] read(LevelChunkSection s, int[] ids) {
        if (s.hasOnlyAir() || !s.maybeHas(b -> b.getLightEmission() != 0 || LightOf.takes(b) != 0)) return AIR;
        if (!s.maybeHas(b -> b.getLightEmission() != 0 || LightOf.takes(b) != 15)) return SOLID;
        short[] out = new short[4097];
        BlockState last = null;
        short value = 0;
        for (int y = 0, i = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++, i++) {
            BlockState b = s.getBlockState(x, y, z);
            if (b != last) {
                last = b;
                int gives = b.getLightEmission(), group = 0;
                if (gives != 0) {
                    int state = Block.getId(b), id = state < 0 || state >= ids.length ? -1 : ids[state];
                    if (id >= 0 && id < groups.length) group = groups[id];
                }
                value = LampVolume.block(LightOf.takes(b), gives, group);
                if (group != 0) out[4096] = 1; // here is colour (LampVolume)
            }
            out[i] = value;
        }
        return out;
    }

    // ---- the uniform: whether there is any colour in reach

    @Override
    public int kind() {
        return 0;
    }

    @Override
    public int size() {
        return 1;
    }

    @Override
    public void read(FrameState s, float[] values, int[] unused) {
        values[0] = shown ? 1 : 0;
    }
}
