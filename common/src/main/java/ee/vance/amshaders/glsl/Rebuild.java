package ee.vance.amshaders.glsl;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The pack draws a smaller picture, moved by a part of a pixel in every frame, and the full size is put together from the
 * frames before: where a point was in the last frame follows from its depth and the two cameras, what is found there counts
 * as long as it fits to what the new picture shows around it, and every new pixel counts the more the closer it lies to
 * the pixel wanted. These are the programs for that, in the language of packs so that both versions of the game take them, and
 * what has to change in a pack for it: its own movement of the picture stands still, and its own mixing with the last frame
 * finds nothing there, because both are done here.
 */
public final class Rebuild {
    /** Images and values the programs below read. */
    public static final String SMALL = "amSmall", SMALL_DEPTH = "amSmallDepth", PAST = "amPast", SURE = "amPastSure", AGAIN = "amAgain", BACK = "amBack", THEN = "amThen", WHO = "amWho", WHO_SEEN = "amWhoSeen", MOTION = "amMotionBlock", STEP = "amStep", LINE = "amLine";
    /** In front of the name of a value that no longer follows the number of the frame. */
    public static final String STILL = "amStill_";
    /** The matrix of the last frame that takes everything out of the picture. */
    public static final String GONE = "amGone_gbufferPreviousProjection";
    /** The same for programs that take only its diagonal and its last column: divided by the matrix's own w (Photon), and by the depth (Bliss, Sildur's, MakeUp). */
    public static final String GONE_OWN = "amGoneOwn_gbufferPreviousProjection", GONE_PIECES = "amGonePieces_gbufferPreviousProjection";
    /** And for those that take the diagonal alone (Super Duper Vanilla). */
    public static final String GONE_DIAGONAL = "amGoneDiagonal_gbufferPreviousProjection";
    /** What a program does with the matrix ({@link #way}); one that does several things needs the last of them. */
    public static final int WHOLE = 0, OWN = 1, PIECES = 2, DIAGONAL = 3;

    private Rebuild() {
    }

    public static final String VERTEX = "#version 130\nvoid main() {\n    gl_Position = ftransform();\n}\n";

    /**
     * For the end of a program that draws things with a will of their own: whose the pixel is, under the depth it lies at, the nearest of all. A pixel
     * that something else covers later has another depth and is nobody's.
     */
    public static final String NOTE = """

            layout(r32ui) uniform uimage2D amWho;
            uniform int amWhose;
            void amNote() {
                if (amWhose != 0) imageAtomicMin(amWho, ivec2(gl_FragCoord.xy), uint(clamp(gl_FragCoord.z, 0.0, 1.0) * 1048575.0) << 12 | uint(amWhose));
            }
            """;

    /**
     * Outputs: colour in ten bits (0), how much is known (1), the picture to show (2). The six small pixels around every pixel of the full size
     * and five reads of the last picture, which also give the neighbours for sharpening. This runs for every pixel of the screen, so what is
     * read, worked out and written here is as little as a calm picture allows.
     * <p>Land more than 100 blocks away stands still. Its steps, snow on them above all, are lines thinner than a small pixel, and most frames miss them. What was
     * collected there is not taken for something that has gone, as long as nothing nearer was in this place in the last three pictures either: the two bits of alpha
     * of output 0 count them. In rain and snowfall it is as everywhere, or the drops in front of far land would fade.
     */
    public static final String JOIN = """
            #version 400 compatibility
            uniform sampler2D amSmall;
            uniform sampler2D amSmallDepth;
            uniform sampler2D depthtex1;
            uniform sampler2D amPast;
            uniform sampler2D amPastSure;
            #ifdef AM_MOVERS
            uniform usampler2D amWhoSeen;
            #endif
            uniform mat4 amAgain;
            uniform mat4 amBack;
            uniform mat4 amThen;
            uniform vec4 amStep;
            uniform vec4 amLine;
            uniform float amLobe;
            uniform float rainStrength;
            #ifdef AM_MOVERS
            layout(std430, binding = 0) readonly buffer amMotionBlock { vec4 amMotion[]; };
            #endif

            vec3 split(vec3 c) {
                return vec3(dot(c, vec3(0.25, 0.5, 0.25)), 0.5 * (c.r - c.b), dot(c, vec3(-0.25, 0.5, -0.25)));
            }

            vec3 whole(vec3 c) {
                float t = c.x - c.z;
                return vec3(t + c.y, c.x + c.z, t - c.y);
            }

            void main() {
                ivec2 most = textureSize(amSmall, 0) - 1;
                vec2 small = vec2(most + 1), full = vec2(textureSize(amPast, 0)), uv = gl_FragCoord.xy / full;
                vec2 at = uv * small + amStep.xy, ratio = full / small;
                ivec2 middle = ivec2(floor(at)), corner = ivec2(floor(at - 0.5));
                // the small pixel it lies in, the three around it on the side it leans to and the two opposite: with fewer of them what counts as usual here
                // would change with every step, and the picture would be restless
                ivec2 lean = ivec2(corner.x < middle.x ? -1 : 1, corner.y < middle.y ? -1 : 1);
                ivec2 around[6] = ivec2[6](ivec2(0), ivec2(lean.x, 0), ivec2(0, lean.y), lean, ivec2(-lean.x, 0), ivec2(0, -lean.y));
                vec3 mean = vec3(0.0), square = vec3(0.0), sharp = vec3(0.0), soft = vec3(0.0), low = vec3(9.0), high = vec3(-9.0);
                float sharps = 0.0, softs = 0.0;
                for (int i = 0; i < 6; i++) {
                    ivec2 q = middle + around[i];
                    vec3 c = split(texelFetch(amSmall, clamp(q, ivec2(0), most), 0).rgb);
                    vec2 d = vec2(q) + 0.5 - at, o = d * ratio;
                    // weights like a bell curve's: s by the distance in full pixels, w in small ones
                    float s = max(1.0 - 0.42 * dot(o, o), 0.0), w = max(1.0 - 0.42 * dot(d, d), 0.0);
                    s *= s;
                    s *= s;
                    w *= w;
                    w *= w;
                    sharp += c * s;
                    sharps += s;
                    soft += c * w;
                    softs += w;
                    mean += c;
                    square += c * c;
                    low = min(low, c);
                    high = max(high, c);
                }
                mean /= 6.0;
                soft /= softs;
                vec3 spread = sqrt(max(square / 6.0 - mean * mean, vec3(0.0)));
                // the nearest of the four depths around it says how it moved
                vec4 z = textureGather(amSmallDepth, at / small);
                float near = min(min(z.x, z.y), min(z.z, z.w));
                ivec2 mine = middle - corner;
                float own = mine.y == 0 ? (mine.x == 0 ? z.w : z.z) : (mine.x == 0 ? z.x : z.y);
                vec4 here = vec4(uv * 2.0 - 1.0, near * 2.0 - 1.0, 1.0), p = amAgain * here;
                // far land: its collected picture is trusted. The sky is as far, and beside the outline of land it does no harm
                float deep = near * 2.0 - 1.0 + amLine.x;
                bool distant = near >= 1.0 || abs(amLine.y) > 100.0 * abs(deep), trust = distant && near < 1.0 && rainStrength < 0.01;
                #ifdef AM_MOVERS
                ivec2 nearest = corner + (z.w == near ? ivec2(0) : z.z == near ? ivec2(1, 0) : z.x == near ? ivec2(0, 1) : ivec2(1));
                uint who = texelFetch(amWhoSeen, clamp(nearest, ivec2(0), most), 0).r;
                if (who != 0xffffffffu && abs(int(who >> 12) - int(near * 1048575.0)) < 3) {
                    int k = int(amLine.z) + int(who & 4095u) * 2;
                    vec4 a = amMotion[k], b = amMotion[k + 1], h = amBack * here;
                    vec3 v = h.xyz / h.w - a.xyz;
                    p = amThen * vec4(vec3(v.x * a.w + v.z * b.w, v.y, v.z * a.w - v.x * b.w) + b.xyz, 1.0);
                    trust = false;
                }
                #endif
                vec2 then = p.xy / p.w * 0.5 + 0.5;
                float behind = texelFetch(depthtex1, clamp(middle, ivec2(0), most), 0).r;
                if (behind > own + 1e-6 && amStep.z > 0.0) { // water or glass: what is seen may be what lies behind it, which moved another way
                    vec4 g = amAgain * vec4(here.xy, behind * 2.0 - 1.0, 1.0);
                    vec2 other = g.xy / g.w * 0.5 + 0.5;
                    vec3 a = split(texture(amPast, then).rgb) - soft, b = split(texture(amPast, other).rgb) - soft;
                    if (dot(b, b) < dot(a, a)) then = other;
                }
                bool held = near < 0.5626;
                if (held) then = uv;
                float known = 0.0, bare = 0.0;
                vec3 old = soft, sides = vec3(0.0), lowest = vec3(0.0), highest = vec3(0.0);
                if (amStep.z > 0.0 && p.w > 0.0 && then.x > 0.0 && then.y > 0.0 && then.x < 1.0 && then.y < 1.0) {
                    // the last picture between its pixels, by Catmull and Rom's curve: five reads, the corners count for nothing
                    vec2 e = then * full - 0.5, f = fract(e), base = floor(e) + 0.5;
                    vec2 wa = f * (-0.5 + f * (1.0 - 0.5 * f)), wb = 1.0 + f * f * (-2.5 + 1.5 * f), wc = f * (0.5 + f * (2.0 - 1.5 * f)), wd = f * f * (-0.5 + 0.5 * f);
                    vec2 m = wb + wc, x0 = (base - 1.0) / full, x1 = (base + wc / m) / full, x2 = (base + 2.0) / full;
                    vec4 nu = texture(amPast, vec2(x1.x, x0.y)), nl = texture(amPast, vec2(x0.x, x1.y)), nm = texture(amPast, x1), nr = texture(amPast, vec2(x2.x, x1.y)), nd = texture(amPast, vec2(x1.x, x2.y));
                    vec3 ku = nu.rgb, kl = nl.rgb, km = nm.rgb, kr = nr.rgb, kd = nd.rgb;
                    bare = nm.a;
                    trust = trust && min(min(nu.a, nl.a), min(nm.a, min(nr.a, nd.a))) > 0.99;
                    float u = m.x * wa.y, l = wa.x * m.y, c = m.x * m.y, r = wd.x * m.y, d = m.x * wd.y;
                    vec3 h = max((ku * u + kl * l + km * c + kr * r + kd * d) / (u + l + c + r + d), vec3(0.0));
                    sides = 0.25 * (ku + kl + kr + kd);
                    lowest = min(min(ku, kl), min(kr, kd));
                    highest = max(max(ku, kl), max(kr, kd));
                    known = texture(amPastSure, then).r * 20.0;
                    old = split(h);
                    float still = 1.0 - min(length((then - uv) * full) * 2.0, 1.0);
                    // the last picture as coarse as the new one: where the two differ something else is there now (waves, a mob, a shadow)
                    vec3 apart = abs(split(0.5 * (km + sides)) - soft) / (spread + 0.012);
                    float other = smoothstep(mix(0.35, 0.9, still), mix(1.1, 2.2, still), max(apart.x, max(apart.y, apart.z)));
                    // a line thinner than a small pixel, the side of a snowy leaf block seen from above or a blade of grass: the last picture differs from the new one only
                    // there, on both sides of it they agree. Most frames miss it, so it stays while the camera stands still. Shadows and beasts are wider
                    // Asked only where the middle of the last picture stands out from the mean of its four sides: else all water and grass go through it, and it took a
                    // fifteenth of the time of this whole program
                    vec3 alone = abs(km - sides);
                    float thin = 0.0;
                    if (still > 0.0 && max(alone.x, max(alone.y, alone.z)) > 0.03 && rainStrength < 0.01) {
                        vec3 plain = whole(soft), am = abs(km - plain), al = abs(kl - plain), ar = abs(kr - plain), au = abs(ku - plain), ad = abs(kd - plain);
                        vec3 across = max(al, ar), along = max(au, ad);
                        float beside = min(max(across.x, max(across.y, across.z)), max(along.x, max(along.y, along.z)));
                        thin = still * (1.0 - smoothstep(0.6, 1.0, beside / (max(am.x, max(am.y, am.z)) + 0.004)));
                        if (thin > 0.0) { // and what lies beside it has been there for some pictures: where a shadow or a beast has just gone, single columns of it are left over for a moment
                            vec2 side = max(across.x, max(across.y, across.z)) < max(along.x, max(along.y, along.z)) ? vec2(1.5, 0.0) / full : vec2(0.0, 1.5) / full;
                            thin *= smoothstep(3.0, 6.0, 20.0 * min(texture(amPastSure, then - side).r, texture(amPastSure, then + side).r));
                        }
                    }
                    // so much may the last picture lie outside of what is usual here. Wide where nothing moves and nothing else has come: a blade of grass lies between
                    // the small pixels in most frames and would be cut away in all of those, the more the smaller the picture is
                    vec3 room = spread * mix(1.1, 5.0, still * (1.0 - other)) + mix(0.02, 0.004, other), centre = clamp(mean, low, high), away = old - centre, k = abs(away) / room;
                    float over = max(k.x, max(k.y, k.z));
                    if (over > 1.0 && !trust) {
                        old = mix(centre + away / over, old, thin);
                        known *= mix(1.0, 0.45, min((over - 1.0) * 0.5, 1.0) * (1.0 - thin));
                    }
                    // something else is there now: gone after the same number of frames at every size, with few pixels each of them brings less
                    known = min(known, trust ? mix(clamp(amLine.y / deep * 0.04 + 2.0, 6.0, 10.0), 19.0, still) : mix(mix(mix(5.0, amStep.w, still), 1.6 * min(1.0, 4.0 / (ratio.x * ratio.y)), other),
                            min(known, 19.0), thin));
                }
                bool any = known > 0.02;
                if (!any) {
                    old = soft;
                    known = 0.3;
                }
                float fresh = min(sharps, 1.0);
                sharp = sharps > 1e-5 ? sharp / sharps : soft;
                float a = fresh / (1.0 + sharp.x), b = known / (1.0 + old.x);
                vec3 now = max(whole((sharp * a + old * b) / (a + b)), vec3(0.0));
                // half a step of the ten bits, other in every frame, or small differences would never get through
                float grain = fract(52.9829189 * fract(dot(gl_FragCoord.xy + amStep.xy * 977.0, vec2(0.06711056, 0.00583715)))) - 0.5;
                gl_FragData[0] = vec4(now + grain / 1023.0, distant ? min(bare + 0.34, 1.0) : 0.0);
                gl_FragData[1] = vec4((known + fresh) / 20.0, 0.0, 0.0, 1.0);
                // shown a little sharper (Upscale Sharpening of Video Settings: 0 off, half of it from the start), more where it was moved between pixels
                // again and again; the neighbours are the last picture's, and nothing leaves what they span by much
                vec3 shown = now;
                if (any && amLobe < 0.0) {
                    float much = (0.05 + 0.18 * clamp((8.0 + 1.0 / amLobe) / 3.0, 0.0, 1.0)) * mix(1.9, 1.0, clamp((known + fresh - 5.5) / 5.0, 0.0, 1.0));
                    lowest = min(lowest, now);
                    highest = max(highest, now);
                    vec3 slack = (highest - lowest) * 0.12;
                    shown = clamp(now + (now - sides) * 4.0 * much, max(lowest - slack, vec3(0.0)), highest + slack);
                }
                gl_FragData[2] = vec4(shown, 1.0);
            }
            """;

    /** {@link #JOIN} for a version of the game where things that move by themselves are known ({@link #NOTE}). */
    public static String movers(String join) {
        return join.replaceFirst("#version 400", "#version 430").replaceFirst("\n", "\n#define AM_MOVERS\n");
    }

    // ------------------------------------------------------------------------------------------- what changes in a pack

    private static final Pattern FUNCTION = Pattern.compile("\\b(\\w+)\\s*\\(([^(){};]*)\\)\\s*\\{"), CALL = Pattern.compile("\\b(\\w+)\\s*\\(");
    private static final Set<String> WORDS = Set.of("if", "for", "while", "switch");
    private static final Pattern SAMPLED = Pattern.compile("\\b(colortex\\d+|gcolor|gdepth|gnormal|composite|gaux[1-4])\\b");

    /** The same for a stage as the pack wrote it. */
    public static String reached(String source, Map<String, String> macros) {
        return reached(Aside.expanded(source, macros));
    }

    /** The text of all functions main can come to. {@code source}: {@link Aside#expanded}. */
    static String reached(String source) {
        Map<String, String> bodies = new HashMap<>();
        Matcher m = FUNCTION.matcher(source);
        for (int from = 0; m.find(from); ) {
            int depth = 1, i = m.end();
            for (; i < source.length() && depth > 0; i++) {
                char c = source.charAt(i);
                if (c == '{') depth++;
                else if (c == '}') depth--;
            }
            if (!WORDS.contains(m.group(1))) bodies.merge(m.group(1), source.substring(m.end(), i), String::concat);
            from = i;
        }
        StringBuilder out = new StringBuilder();
        Deque<String> open = new ArrayDeque<>(Set.of("main"));
        Set<String> seen = new HashSet<>(open);
        while (!open.isEmpty()) {
            String b = bodies.get(open.poll());
            if (b == null) continue;
            out.append(b).append('\n');
            Matcher c = CALL.matcher(b);
            while (c.find()) if (bodies.containsKey(c.group(1)) && seen.add(c.group(1))) open.add(c.group(1));
        }
        return out.toString();
    }

    private static boolean word(String text, String w) {
        return Pattern.compile("\\b" + w + "\\b").matcher(text).find();
    }

    /**
     * Whether a full screen program mixes the picture with the one before: it asks where a point was, and reads a buffer that
     * it writes and that is never cleared, beside the new picture.
     *
     * @param buffer the number of a buffer by the name of a sampler
     * @param kept   whether the pack keeps that buffer from frame to frame
     */
    public static boolean mixes(String vertex, String fragment, Map<String, String> macros, int[] writes, ToIntFunction<String> buffer, IntPredicate kept) {
        String f = reached(Aside.expanded(fragment, macros));
        if (!word(f, "gbufferPreviousProjection") && (vertex == null || !word(reached(Aside.expanded(vertex, macros)), "gbufferPreviousProjection"))) return false;
        int read = 0;
        Matcher m = SAMPLED.matcher(f);
        while (m.find()) {
            int b = buffer.applyAsInt(m.group(1));
            if (b >= 0 && b < 31) read |= 1 << b;
        }
        // the last picture and the new one are two buffers; a program that smears one picture along its movement reads only that
        if (Integer.bitCount(read) < 2) return false;
        for (int b : writes == null ? new int[]{0} : writes) if (b >= 0 && b < 31 && (read & 1 << b) != 0 && kept.test(b)) return true;
        return false;
    }

    private static final Pattern STEP_WORDS = Pattern.compile("(?i)\\b\\w*(?:jitter|taa)\\w*\\b"), PLACE = Pattern.compile("\\bgl_Position\\b[^;]*=[^;]*;");

    /**
     * Whether a pack moves what it draws by parts of a pixel, asked of the stage that places the land's corners. The number of the frame in it is not
     * enough, it may be for leaves in the wind; one of the pack's own values made of it and of the size of the picture is ({@code steps}).
     */
    public static boolean moves(String vertex, Map<String, String> macros, Set<String> counted, Set<String> steps) {
        String v = reached(Aside.expanded(vertex, macros));
        for (String s : steps) if (word(v, s)) return true;
        boolean named = STEP_WORDS.matcher(v).find();
        for (String c : counted) {
            if (!word(v, c)) continue;
            if (named) return true;
            Matcher m = PLACE.matcher(v);
            while (m.find()) if (word(m.group(), c)) return true;
        }
        return false;
    }

    /** A place on the screen, by the names packs give it, rounded in steps of something: floor(uv * n) / n or floor(uv / n) * n. */
    private static final String SPOT = "((?:\\w*tex_?coords?|\\w*uvs?|coords?|txcoord|st)(?:\\.(?:xy|st))?)", STEPS = "([A-Za-z_]\\w*(?:\\.(?:xy|st))?|vec2\\s*\\((?:[^;()]|\\([^;()]*\\))*\\))";
    private static final Pattern IN_STEPS = Pattern.compile("(?i)\\bfloor\\s*\\(\\s*" + SPOT + "\\s*([*/])\\s*" + STEPS + "\\s*(?:\\+\\s*[\\d.]+\\s*)?\\)\\s*(?:\\+\\s*[\\d.]+\\s*)?([*/])\\s*" + STEPS);
    private static final Pattern STEP_BY_STEP = Pattern.compile("(?i)\\b(\\w+)\\s*=\\s*\\1\\s*([*/])\\s*" + STEPS + "\\s*;\\s*\\1\\s*=\\s*floor\\s*\\(\\s*\\1\\s*\\)\\s*;\\s*\\1\\s*=\\s*\\1\\s*([*/])\\s*" + STEPS + "\\s*;");
    private static final Pattern WHOLE_SIZE = Pattern.compile("(?i)vec2\\(viewwidth,viewheight\\)|(?:i?vec2\\()?texturesize\\(.*|(?:view|screen)(?:size|res|resolution)?|resolution|1(?:\\.0?)?/\\w*(?:pixel|texel)\\w*");

    /**
     * Whether a full screen program makes blocks of several pixels, a look like old games: at a smaller size the blocks were larger. Rounding to the
     * middle of a pixel (steps as many as the picture has pixels) is not that. {@code source}: {@link Aside#expanded}.
     */
    public static boolean blocks(String source, Map<String, String> macros) {
        String all = Aside.expanded(source, macros), f = reached(all);
        Matcher m = IN_STEPS.matcher(f);
        while (m.find()) if (!m.group(2).equals(m.group(4)) && same(m.group(3), m.group(5)) && !pixels(m.group(3), all)) return true;
        m = STEP_BY_STEP.matcher(f);
        while (m.find()) if (!m.group(2).equals(m.group(4)) && same(m.group(3), m.group(5)) && !pixels(m.group(3), all)) return true;
        return false;
    }

    private static boolean same(String a, String b) {
        return a.replaceAll("\\s", "").equals(b.replaceAll("\\s", ""));
    }

    /** {@code n}, or what the program sets it to, is the number of pixels, or one of their number's inverse. */
    private static boolean pixels(String n, String source) {
        String s = n.replaceAll("\\s", "");
        Matcher m = Pattern.compile("\\b" + Pattern.quote(s.replaceAll("\\.\\w+$", "")) + "\\s*=\\s*([^;]+);").matcher(source);
        if (s.matches("[\\w.]+") && m.find()) s = m.group(1).replaceAll("\\s", "");
        return WHOLE_SIZE.matcher(s).matches();
    }

    private static final Pattern KEPT_VALUE = Pattern.compile("\\bfloat\\s+(\\w+)\\s*=\\s*(?:texture|texture2D|textureLod|texture2DLod|texelFetch|texelFetch2D)\\s*\\(\\s*(\\w+)\\s*,[^;]*\\)\\s*\\.[aw]\\s*;");

    /**
     * Whether a program that mixes frames ({@link #mixes}) works in a brightness it keeps beside the picture: it reads that from a buffer it writes and
     * divides colours by it (Kappa and its relatives). Such a program cuts strong lights off in the new picture and has them only in the last ones.
     * Without those the automatic exposure takes the night for darker than it is, so this program goes on mixing.
     */
    public static boolean measures(String fragment, Map<String, String> macros, int[] writes, ToIntFunction<String> buffer) {
        String f = reached(Aside.expanded(fragment, macros));
        Matcher m = KEPT_VALUE.matcher(f);
        while (m.find()) {
            int b = buffer.applyAsInt(m.group(2));
            boolean own = false;
            for (int w : writes == null ? new int[]{0} : writes) own |= w == b;
            if (!own) continue;
            // by its own name, or handed to a function that calls it the same; one over it is a weight (how old a pixel is), no colour
            Matcher by = Pattern.compile("(\\w[\\w.]*|\\))\\s*/\\s*(?:max\\s*\\(\\s*)?" + m.group(1) + "\\b").matcher(f);
            while (by.find()) if (!Character.isDigit(by.group(1).charAt(0))) return true;
        }
        return false;
    }

    private static final String RIM = "(?:0|1|0?\\.0*|0\\.0*|1\\.0*|0?\\.5)f?(?![\\w.])";
    private static final Pattern AT_RIM = Pattern.compile("[\\w.)\\]]+\\s*[<>]=?\\s*" + RIM + "|(?<![\\w.])" + RIM + "\\s*[<>]=?\\s*[\\w(]|\\bstep\\s*\\(|abs\\s*\\([^;]*-\\s*0?\\.5"),
            OF_PLACE = Pattern.compile("(?i)coord|uv|pos|prev|prv|past|reproj|hist|old|last|st\\b|tc|vel"),
            HELD_IN = Pattern.compile("(?i)\\b(?:lessThan|greaterThan)\\w*\\s*\\(|\\b\\w*(?:inside|outside|bound|offscreen|onscreen|inrange|rangecheck|outofrange|screenmask|is_?valid)\\w*\\s*\\("
                    + "|(?:saturate|clamp01|clamp)\\s*\\([^;]*\\)\\s*[!=]=|[!=]=\\s*(?:saturate|clamp01|clamp)\\s*\\(|floor\\s*\\([^;]*\\)\\s*[!=]=");

    /**
     * Whether the program that mixes frames asks somewhere if a place lies on the last picture. Nearly all do, and only for them "far outside"
     * means that nothing of it counts. One that does not (VanilleTix, Aurora Fantasy) takes the colour of the picture's edge there and tints
     * everything with it, so it has to go on mixing.
     */
    public static boolean asks(String fragment, Map<String, String> macros) {
        for (String line : reached(fragment, macros).split("[;\\n]")) {
            if (HELD_IN.matcher(line).find() || AT_RIM.matcher(line).find() && OF_PLACE.matcher(line).find()) return true;
        }
        return false;
    }

    private static final Pattern BLUR_ON = Pattern.compile("(?m)^[ \\t]*#define[ \\t]+MOTION_?BLUR[ \\t]*(?://.*)?$"), BLUR = Pattern.compile("(?i)\\bmotion_?blur\\w*\\s*\\(");

    /**
     * The same program that finds nothing of the last frame. {@code way}: {@link #way} of its stages. Motion blur in the same program is
     * switched off: it takes its length from the way to that place far outside and would smear the whole picture (MakeUp).
     */
    public static String alone(String source, int way, Map<String, String> macros) {
        Matcher on = BLUR_ON.matcher(source);
        if (on.find() && BLUR.matcher(reached(source, macros)).find()) source = on.replaceAll("");
        return source.replaceAll("\\bgbufferPreviousProjection\\b", way == WHOLE ? GONE : way == OWN ? GONE_OWN : way == PIECES ? GONE_PIECES : GONE_DIAGONAL);
    }

    private static final Pattern DEFINED = Pattern.compile("\\b(\\w+)\\s*\\(([^(){};]*)\\)\\s*\\{");

    /**
     * Whether the stages multiply with the last frame's matrix or take it apart (its first two columns by themselves), and where the divisor
     * comes from then. Each wants other numbers to land outside the picture. A divisor that follows the depth makes places so large near the
     * camera that the curve Photon puts through the last picture's pixels came to 0 / 0 along the edges, and those few pixels made every
     * second frame black.
     */
    public static int way(Map<String, String> macros, String... stages) {
        int way = WHOLE;
        for (String s : stages) {
            if (s == null) continue;
            String all = Aside.expanded(s, macros);
            way = Math.max(way, way(all, all, "gbufferPreviousProjection", 4));
        }
        return way;
    }

    private static int way(String all, String text, String name, int deep) {
        String column = "\\b" + name + "\\b\\s*\\)*\\s*\\[\\s*";
        if (Pattern.compile(column + "[01]\\s*]").matcher(text).find()) {
            // without the sideways part of the last column every point would land in the middle of the last picture
            if (!Pattern.compile(column + "3\\s*]\\s*(?:\\.\\s*\\w*[xyrgst]|[^\\s.\\[]|\\[\\s*[01])").matcher(text).find()) return DIAGONAL;
            return Pattern.compile(column + "[23]\\s*]\\s*(?:\\.\\s*\\w*w\\b|[^\\s.\\[])").matcher(text).find() ? OWN : PIECES;
        }
        int way = WHOLE;
        if (deep == 0) return way;
        Matcher m = Pattern.compile("\\bmat4\\s+(\\w+)\\s*=[^;]*\\b" + name + "\\b[^;]*;").matcher(text);
        while (m.find()) if (!m.group(1).equals(name)) way = Math.max(way, way(all, text, m.group(1), deep - 1));
        for (m = Pattern.compile("\\b" + name + "\\b").matcher(text); m.find(); ) {
            // which argument of which function it is
            int depth = 0, argument = 0, i = m.start() - 1;
            for (; i >= 0 && text.charAt(i) != ';' && text.charAt(i) != '{'; i--) {
                char c = text.charAt(i);
                if (c == ')' || c == ']') depth++;
                else if (c == '[') depth--;
                else if (c == ',' && depth == 0) argument++;
                else if (c == '(' && depth-- == 0) break;
            }
            if (i < 0 || text.charAt(i) != '(') continue;
            int end = i;
            while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
            int from = end;
            while (from > 0 && Character.isJavaIdentifierPart(text.charAt(from - 1))) from--;
            if (from == end) continue;
            String called = text.substring(from, end);
            Matcher f = DEFINED.matcher(all);
            while (f.find()) {
                String[] in = f.group(2).split(",");
                if (!f.group(1).equals(called) || argument >= in.length || !in[argument].contains("mat4")) continue;
                int open = 1, k = f.end();
                for (; k < all.length() && open > 0; k++) open += all.charAt(k) == '{' ? 1 : all.charAt(k) == '}' ? -1 : 0;
                String own = in[argument].trim();
                way = Math.max(way, way(all, all.substring(f.end(), k), own.substring(own.lastIndexOf(' ') + 1), deep - 1));
            }
        }
        return way;
    }

    /** How packs write out a product with a projection, and what each leaves out. The matrix is group m, the place v. */
    private static final String M = "(?<m>\\w+)", MM = "\\(?\\k<m>\\)?", DIAGONAL_OF = "vec2\\(\\s*" + M + "\\[0]\\.x\\s*,\\s*\\k<m>\\[1]\\.y\\s*\\)\\s*\\*\\s*",
            DIAGONAL_3 = "vec3\\(\\s*" + M + "\\[0]\\.x\\s*,\\s*\\k<m>\\[1]\\.y\\s*,\\s*\\k<m>\\[2]\\.z\\s*\\)\\s*\\*\\s*";
    private static final Pattern[] WRITTEN_OUT = {
            // RenderPearl, Clarity, Mellow, Reverie: from the screen, and to it
            Pattern.compile("(?<all>" + DIAGONAL_OF + "\\w+(?:\\.xy)?)(?<rest>\\s*,\\s*\\k<m>\\[3]\\.z\\b)"),
            Pattern.compile("(?<all>" + DIAGONAL_OF + "(?<v>\\w+)\\.xy)(?<rest>\\s*,\\s*fma\\(\\s*\\k<m>\\[2]\\.z\\b)"),
            // Super Duper Vanilla
            Pattern.compile("(?<all>" + DIAGONAL_OF + "(?<v>\\w+)\\.xy)(?<rest>\\s*;)"),
            // projMAD of Chocapic13 and all who took it over
            Pattern.compile("(?<all>#define\\s+\\w+\\(\\s*" + M + "\\s*,\\s*(?<v>\\w+)\\s*\\)\\s*\\(diag\\w*\\(\\k<m>\\)\\s*\\*\\s*\\(\\k<v>\\)\\s*\\+\\s*" + MM + "\\[3]\\.xyz)(?<rest>\\))"),
            // Glimmer, Just Colored Lighting, Visual Vibrance, Escheridia, DrDestens
            Pattern.compile("(?<all>" + DIAGONAL_3 + "(?<v>\\w+)\\s*\\+\\s*\\k<m>\\[3]\\.xyz)(?<rest>)"),
            // Sildur's: the diagonal has a name of its own
            Pattern.compile("(?<all>\\b(?:projDiag|diagProjection)\\s*\\*\\s*(?<v>\\w+)\\s*\\+\\s*" + M + "\\[3]\\.xyz)(?<rest>)"),
            // Photon, Hysteria, a part of Bliss; Noble
            Pattern.compile("(?<all>vec4\\(\\s*" + M + "\\[0]\\.x\\s*,\\s*\\k<m>\\[1]\\.y\\s*,\\s*\\k<m>\\[2]\\.zw\\s*\\)\\s*\\*\\s*(?<v>\\w+)\\.xyzz\\s*\\+\\s*\\k<m>\\[3])(?<rest>(?!\\s*\\.))"),
            Pattern.compile("(?<all>\\bdiag(?:onal)?4\\(\\s*" + M + "\\s*\\)\\s*\\*\\s*(?<v>\\w+)\\.xyzz\\s*\\+\\s*\\k<m>\\[3])(?<rest>(?!\\s*\\.))")};
    private static final String[] LEFT_OUT = {" + ${m}[3].xy", " + ${m}[2].xy * ${v}.z", " + ${m}[2].xy * ${v}.z", " + vec3((${m})[2].xy * (${v}).z, 0.0)", " + vec3(${m}[2].xy * ${v}.z, 0.0)",
            " + vec3(${m}[2].xy * ${v}.z, 0.0)", " + vec4(${m}[2].xy * ${v}.z, 0.0, 0.0)", " + vec4(${m}[2].xy * ${v}.z, 0.0, 0.0)"};

    /**
     * Many packs write out the product with a projection and leave out what is 0 in the game's: the movement by parts of a pixel stands there. Without
     * it far flat ground came to lie below itself and was in its own shadow (RenderPearl), and the reflection of a far shore jumped from frame
     * to frame (Photon). This puts the missing summand back; for any other matrix it adds 0. The lines stay as they are.
     */
    public static String complete(String source) {
        for (int i = 0; i < WRITTEN_OUT.length; i++) if (has(source, MARKS[i])) source = WRITTEN_OUT[i].matcher(source).replaceAll("${all}" + LEFT_OUT[i] + "${rest}");
        return source;
    }

    /** What a text must have for each of {@link #WRITTEN_OUT}: most have none of it, and looking for words is far quicker than for the patterns. */
    private static final String[][] MARKS = {{"[0].x", "[3].z"}, {"[0].x", ".xy", "fma("}, {"[0].x", ".xy"}, {"#define", "diag", "[3].xyz"}, {"[0].x", "[3].xyz"}, {"iag", "[3].xyz", "Proj"},
            {"[0].x", "[2].zw", ".xyzz"}, {"diag", "4(", ".xyzz"}};

    private static boolean has(String source, String[] marks) {
        for (String m : marks) if (!source.contains(m)) return false;
        return true;
    }

    /**
     * A stage before the pixels that moves nothing by parts of a pixel: what follows the number of the frame ({@code counted}) stands
     * still, and as such a movement is always a part of a pixel, the picture is said to have so many ({@code sized}) that it is none.
     * A stage without the number of the frame stays as it is.
     */
    public static String still(String source, Set<String> counted, Set<String> sized) {
        String s = words(source, counted);
        return s == source ? source : words(s, sized);
    }

    /** Every one of these words gets {@link #STILL} in front, in one pass over the text; without any the text itself. */
    private static String words(String text, Set<String> words) {
        if (words.isEmpty()) return text;
        int longest = 0, shortest = Integer.MAX_VALUE;
        for (String w : words) {
            longest = Math.max(longest, w.length());
            shortest = Math.min(shortest, w.length());
        }
        StringBuilder out = null;
        int from = 0;
        for (int i = 0, n = text.length(); i < n; ) {
            if (!letter(text.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            while (i < n && letter(text.charAt(i))) i++;
            if (i - start < shortest || i - start > longest || !words.contains(text.substring(start, i))) continue;
            if (out == null) out = new StringBuilder(n + 1024);
            out.append(text, from, start).append(STILL);
            from = start;
        }
        return out == null ? text : out.append(text, from, text.length()).toString();
    }

    private static boolean letter(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
    }

    private static final Pattern STEP_CALL = Pattern.compile("\\b([A-Za-z_]\\w*)\\s*\\(\\s*frameCounter\\s*\\)");
    private static final Set<String> NO_STEP = Set.of("float", "int", "uint", "vec2", "vec3", "vec4", "sin", "cos", "abs", "fract", "sqrt");

    /** Functions of the number of the frame that the stage placing the land's corners asks for the movement: getJitterOffset(frameCounter). */
    public static Set<String> stepCalls(String vertex, Map<String, String> macros) {
        Set<String> out = new HashSet<>();
        Matcher m = STEP_CALL.matcher(reached(Aside.expanded(vertex, macros)));
        while (m.find()) if (!NO_STEP.contains(m.group(1))) out.add(m.group(1));
        return out;
    }

    /**
     * Other programs take the movement back with the same function to find out where a pixel lies in the world. As nothing
     * moves any more they would be off by a part of a pixel, another one in every frame: Shrimple's ground flickered in its
     * own shadow.
     */
    public static String unmoved(String source, Set<String> calls) {
        for (String f : calls) if (source.contains(f)) source = source.replaceAll("\\b" + f + "\\s*\\(\\s*frameCounter\\s*\\)", "(0.0 * " + f + "(frameCounter))");
        return source;
    }

    private static final Set<String> PROJECTIONS = Set.of("gbufferProjection", "gbufferProjectionInverse");

    /** The same stage with the projection as it is without the movement: corners are moved by the viewport, all alike. */
    public static String steady(String source) {
        return words(source, PROJECTIONS);
    }

    /** The number of the frame and everything the pack makes of it. {@code own}: names of its values and what they are made of. */
    public static Set<String> counted(Map<String, String> own) {
        return made(own, Set.of("frameCounter"));
    }

    /** The size of the picture and everything the pack makes of it. */
    public static Set<String> sized(Map<String, String> own) {
        return made(own, Set.of("viewWidth", "viewHeight"));
    }

    private static Set<String> made(Map<String, String> own, Set<String> from) {
        Set<String> out = new HashSet<>(from);
        for (boolean more = true; more; ) {
            more = false;
            for (var e : own.entrySet()) {
                if (out.contains(e.getKey()) || e.getValue().contains("smooth")) continue;
                for (String n : Set.copyOf(out)) if (word(e.getValue(), n)) more |= out.add(e.getKey());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------- the movement

    /** Debug: -Dantimatter_shaders.finer=PART */
    private static final double FINER = Double.parseDouble(System.getProperty("antimatter_shaders.finer", "1"));

    /** By how many levels finer the world's textures are read than a picture of this part of the size asks for (0 or below 0). */
    public static float finer(float scale) {
        return scale < 1 ? (float) (FINER * Math.log(scale) / Math.log(2)) : 0;
    }

    /** Halton's row: {@code index} from 1. */
    static double halton(int index, int base) {
        double f = 1, r = 0;
        for (int i = index; i > 0; i /= base) {
            f /= base;
            r += f * (i % base);
        }
        return r;
    }

    /** By how much of a small pixel the picture is moved in a frame, across and up. {@code ratio}: full size by small size. */
    public static void step(int frame, double ratio, float[] out) {
        int n = ee.vance.antimatter.plain.Old.clamp((int) Math.ceil(8 * ratio * ratio), 8, 64), i = Math.floorMod(frame, n) + 1;
        out[0] = (float) (halton(i, 2) - .5);
        out[1] = (float) (halton(i, 3) - .5);
    }
}
