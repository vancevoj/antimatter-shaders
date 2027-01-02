package rip.antimatter.shaders.pack;

import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.Rebuild;

import java.io.IOException;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A pack read for a smaller picture, the full size of which is put together by {@link Rebuild}: what the pack itself says
 * about that (docs/SHADERS-NOTES.md), and packs that draw less than the full size on their own.
 */
public final class SmallPicture {
    /** Defined in every program and in shaders.properties while the full size is put together from several frames. */
    public static final String MACRO = "ANTIMATTER_FULL_SIZE";
    /** shaders.properties: false, or the part of the width and height the pack wants to draw. */
    public static final String SIZE = "antimatter.fullSize";
    /** shaders.properties: the program that mixes the picture with the last one, or none. Without it that program is looked for. */
    public static final String MIXES = "antimatter.mixes";
    public static final float LEAST = .25f;
    /** What Auto draws of the width and height in a window of the usual size, from about 1080 lines on. */
    public static final float USUAL = .5f;

    /** What Auto draws: the more pixels the full size has, the fewer of them are missed. {@code lines}: height of the full size; a window's frame takes some of the screen's. */
    public static float usual(int lines) {
        return lines >= 2000 ? .4f : lines >= 1000 ? USUAL : lines >= 850 ? .58f : .67f;
    }

    /**
     * A side of the small picture. Even: packs work with half of it, and an odd one leaves a line in the middle of the sky (Complementary). Below half of the full
     * size packs that work with a quarter have few pixels left there, so that is a whole number too.
     */
    public static int side(int full, float part) {
        int step = part < .5f ? 4 : 2;
        return Math.max(step, Math.min(full, step * Math.round(part * full / step)));
    }

    private static final Pattern NAME = Pattern.compile("(?i)(?:taau_?)?(?:internal_?)?(?:render|resolution)_?scale(?:_option)?");

    private SmallPicture() {
    }

    /** The pack as it is to be drawn: with {@link ShaderPack#joins} and {@link ShaderPack#size} set, or unchanged when it does not want that. */
    public static ShaderPack of(ShaderPack pack, PackSource src, Map<String, String> macros, String options, String dimension) throws IOException {
        if (pack.nativeReader != null) {
            pack.joins = true;
            return pack;
        }
        if (!FastRendering.small()) return pack;
        String wish = pack.props.get(SIZE);
        if (wish != null && wish.trim().equalsIgnoreCase("false")) {
            Log.info(pack.src.name + " wants all of its picture (" + SIZE + ")");
            return pack;
        }
        if (FastRendering.keepsPixels(FastRendering.chosen() == FastRendering.AUTO && held(HELD, pack.src.name))) {
            Log.info(pack.src.name + " keeps its full size on Auto, it is on the list of packs that are not ready for a smaller one");
            return pack;
        }
        Map<String, String> told = new java.util.HashMap<>(macros);
        told.put(MACRO, "1");
        ShaderPack p = ShaderPack.load(src, told, options);
        p.shadowLimit = pack.shadowLimit;
        p = whole(p, src, told, options, dimension);
        if (FastRendering.keepsPixels(FastRendering.chosen() == FastRendering.AUTO && blocks(p, dimension))) {
            Log.info(pack.src.name + " has a look of large pixels, Auto keeps its full size");
            return pack;
        }
        p.joins = true;
        double x = number(p.props.get(SIZE));
        if (x > 0) p.size = (float) rip.antimatter.plain.Old.clamp(x, LEAST, 1);
        return p;
    }

    private static final java.util.Set<String> HELD = list();

    private static java.util.Set<String> list() {
        try (java.io.InputStream in = SmallPicture.class.getResourceAsStream("/assets/antimatter_shaders/full_size.txt")) {
            return in == null ? java.util.Set.of() : lines(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException e) {
            return java.util.Set.of();
        }
    }

    static java.util.Set<String> lines(String text) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String l : text.split("\\R")) if (!l.startsWith("#") && !plain(l).isEmpty()) out.add(plain(l));
        return out;
    }

    static boolean held(java.util.Set<String> list, String pack) {
        return list.contains(plain(pack.endsWith(".zip") ? pack.substring(0, pack.length() - 4) : pack));
    }

    /** Sites and browsers change signs in file names. */
    private static String plain(String name) {
        return name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    /** The program named by {@link #MIXES}; null: not said, "": none. */
    public static String mixes(ShaderPack pack) {
        if (pack.nativeReader != null) return "";
        String m = pack.props.get(MIXES);
        return m == null ? null : m.trim().equalsIgnoreCase("none") ? "" : m.trim();
    }

    /**
     * Some packs draw a smaller picture themselves and enlarge it over several frames (an option like ResolutionScale, 0.75 from the start). Two such
     * ways do not go together: the same pack, or one read again with that option at its largest. The player's file is not touched.
     */
    static ShaderPack whole(ShaderPack pack, PackSource src, Map<String, String> macros, String options, String dimension) throws IOException {
        for (Options.Option o : pack.options.all.values()) {
            if (!NAME.matcher(o.name).matches()) continue;
            String now = pack.options.value(o.name), most = null;
            double is = number(now), best = is;
            for (String v : o.values) {
                double x = number(v);
                if (x > best && x <= 1) {
                    best = x;
                    most = v;
                }
            }
            if (most == null) continue;
            ShaderPack other = ShaderPack.load(src, macros, options);
            other.options.set(o.name, most);
            other = ShaderPack.load(src, macros, other.options.save());
            if (land(pack, dimension).equals(land(other, dimension))) continue; // it is about something else (mirrors, clouds)
            other.size = Math.max(.5f, (float) is * .8f);
            other.shadowLimit = pack.shadowLimit;
            Log.info(pack.src.name + " draws " + now + " of its size (" + o.name + "), here all of a smaller picture");
            return other;
        }
        return pack;
    }

    /** One of its last programs makes blocks of several pixels. */
    static boolean blocks(ShaderPack pack, String dimension) throws IOException {
        String folder = pack.folderFor(dimension);
        for (int i = -1; i < 100; i++) {
            ShaderPack.Program p = pack.resolve(folder, i < 0 ? "final" : i == 0 ? "composite" : "composite" + i);
            if (p != null && p.fsh() != null && Rebuild.blocks(p.fsh(), pack.standard())) return true;
        }
        return false;
    }

    /** What places the corners of the land. */
    private static String land(ShaderPack pack, String dimension) throws IOException {
        ShaderPack.Program p = pack.resolve(pack.folderFor(dimension), "gbuffers_terrain");
        return p == null ? "" : Rebuild.reached(p.vsh(), pack.standard());
    }

    /** 0.75, or 75 for the same; below 0 when it is no number. */
    private static double number(String s) {
        try {
            double x = Double.parseDouble(s.trim());
            return x > 1 ? x / 100 : x;
        } catch (NumberFormatException | NullPointerException e) {
            return -1;
        }
    }
}
