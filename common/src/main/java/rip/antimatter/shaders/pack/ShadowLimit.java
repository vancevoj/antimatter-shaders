package rip.antimatter.shaders.pack;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The core's shared Shadow quality setting as applied to an OptiFine format pack: {@code percent} of the pack's
 * shadowMapResolution (100: the pack's) and a cap in blocks on its shadowDistance (0: none). Applied by rewriting the
 * pack's own {@code const int shadowMapResolution = N;} and {@code const float shadowDistance = D;} lines when its
 * sources are read (after the option values), so the shadow map the add-on allocates, the shadow matrices it builds and
 * the pack's own GLSL math all see the same reduced values. Only literal values are rewritten: a const set from a macro
 * or an expression keeps the pack's value. Pure data, unit tested.
 */
public final class ShadowLimit {
    public final String mode;
    public final int percent;
    public final int distance;
    public final String reason;

    public ShadowLimit(String mode, int percent, int distance, String reason) {
        percent = Math.max(25, Math.min(100, percent));
        distance = Math.max(0, distance);
        this.mode = mode;
        this.percent = percent;
        this.distance = distance;
        this.reason = reason;
    }

    public String mode() { return mode; }
    public int percent() { return percent; }
    public int distance() { return distance; }
    public String reason() { return reason; }
    /** The pack's own values (an older core, safe mode, discrete graphics). */
    public static final ShadowLimit NONE = new ShadowLimit("off", 100, 0, "the pack's own settings");
    /** A reduced map never goes below this many pixels (unless the pack's own value is smaller). */
    public static final int MIN_RESOLUTION = 512;

    private static final Pattern RESOLUTION = Pattern.compile("(const\\s+(int|float)\\s+shadowMapResolution\\s*=\\s*)([^;]+?)(\\s*;)");
    private static final Pattern DISTANCE = Pattern.compile("(const\\s+(int|float)\\s+shadowDistance\\s*=\\s*)([^;]+?)(\\s*;)");

    /** True when nothing of the pack changes. */
    public boolean none() {
        return percent >= 100 && distance <= 0;
    }

    /** Same effect on a pack (the reason text aside). */
    public boolean sameAs(ShadowLimit o) {
        return o != null && none() == o.none() && (none() || percent == o.percent && distance == o.distance);
    }

    /** The reduced resolution of a pack value. */
    public int resolution(int pack) {
        if (percent >= 100 || pack <= 0) return pack;
        return Math.max(Math.min(pack, MIN_RESOLUTION), Math.round(pack * (percent / 100f)));
    }

    /** The capped distance of a pack value. */
    public float distance(float pack) {
        return distance > 0 && pack > distance ? distance : pack;
    }

    /** "Shadow quality: auto 50% 64 blocks (integrated graphics, mid class)". */
    public String line() {
        return "Shadow quality: " + mode + " " + percent + "% " + (distance > 0 ? distance + " blocks" : "pack distance")
                + " (" + reason + ")";
    }

    /** One source file with its shadow const lines rewritten; the same text when nothing applies. */
    public String apply(String text) {
        if (none() || text.indexOf("shadow") < 0) {
            return text;
        }
        String out = text;
        if (percent < 100 && out.contains("shadowMapResolution")) {
            out = rewrite(out, RESOLUTION, true);
        }
        if (distance > 0 && out.contains("shadowDistance")) {
            out = rewrite(out, DISTANCE, false);
        }
        return out;
    }

    private String rewrite(String text, Pattern p, boolean res) {
        Matcher m = p.matcher(text);
        StringBuilder sb = null;
        int last = 0;
        while (m.find()) {
            double v;
            try {
                v = Cpp.number(m.group(3));
            } catch (RuntimeException notLiteral) {
                continue; // a macro or an expression: the pack's value stays
            }
            boolean isInt = m.group(2).equals("int");
            String repl;
            if (res) {
                int r = resolution((int) Math.round(v));
                if (r == (int) Math.round(v)) continue;
                repl = isInt ? Integer.toString(r) : r + ".0";
            } else {
                float d = distance((float) v);
                if (d == (float) v) continue;
                repl = isInt ? Integer.toString((int) d) : (int) d + ".0";
            }
            if (sb == null) sb = new StringBuilder(text.length());
            sb.append(text, last, m.start(3)).append(repl);
            last = m.end(3);
        }
        if (sb == null) return text;
        return sb.append(text, last, text.length()).toString();
    }
}
