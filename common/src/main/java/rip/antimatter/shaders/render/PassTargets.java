package rip.antimatter.shaders.render;

import java.util.Map;
import java.util.regex.Pattern;

/**
 * Immutable pack directives for a prepare, deferred or composite pass. A write always needs
 * a second image, even if flipping is disabled. A forced flip needs one even without a write.
 */
final class PassTargets {
    final int written;
    final int flips;
    private final int[] outputs;
    private final int[] attachments;
    private final int[] cached;
    private int generation = -1;
    /** scale.<pass> of shaders.properties: the part of its buffers a pass covers, and where that part begins. */
    private float scale = 1, offsetX, offsetY;

    PassTargets(String name, int[] outputs, Map<String, String> properties) {
        this(name, outputs, properties, null);
    }

    PassTargets(String name, int[] outputs, Map<String, String> properties, String scaled) {
        if (scaled != null) {
            String[] v = scaled.trim().split("\\s+");
            try {
                float s = Float.parseFloat(v[0]), x = v.length > 1 ? Float.parseFloat(v[1]) : 0, y = v.length > 2 ? Float.parseFloat(v[2]) : 0;
                if (s > 0 && s <= 1 && x >= 0 && y >= 0 && x < 1 && y < 1) {
                    scale = s;
                    offsetX = x;
                    offsetY = y;
                }
            } catch (NumberFormatException e) {
                // not a number: the whole buffer
            }
        }
        this.outputs = outputs;
        this.attachments = new int[outputs.length];
        int writes = 0;
        for (int i : outputs) {
            if (i < 0 || i >= 16) throw new IllegalArgumentException("Invalid output index " + i);
            writes |= 1 << i;
        }
        int changes = 0;
        for (int i = 0; i < 16; i++) {
            String value = properties.get("flip." + name + ".colortex" + i);
            if ((writes & (1 << i)) != 0 ? !"false".equals(value) : "true".equals(value)) changes |= 1 << i;
        }
        written = writes;
        flips = changes;
        cached = new int[outputs.length <= 8 ? 1 << outputs.length : 0];
    }

    int paired() {
        return written | flips;
    }

    int framebuffer(Targets targets, int allocation) {
        if (generation != allocation) {
            java.util.Arrays.fill(cached, 0);
            generation = allocation;
        }
        int order = 0;
        for (int k = 0; k < outputs.length; k++) {
            Targets.Buffer b = targets.buffers[outputs[k]];
            if (b.mainIsA) order |= 1 << k;
            attachments[k] = b.alt();
        }
        if (cached.length == 0) return targets.fbo(attachments, 0);
        if (cached[order] == 0) cached[order] = targets.fbo(attachments, 0);
        return cached[order];
    }

    /** The viewport: x, y, width, height. Buffers of one pass have one size; where they do not, the smaller counts. */
    int[] view(Targets targets) {
        int w = Integer.MAX_VALUE, h = Integer.MAX_VALUE;
        for (int i : outputs) {
            Targets.Buffer b = targets.buffers[i];
            w = Math.min(w, b.width(targets.width));
            h = Math.min(h, b.height(targets.height));
        }
        if (outputs.length == 0) {
            w = targets.width;
            h = targets.height;
        }
        return new int[]{Math.round(w * offsetX), Math.round(h * offsetY), Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale))};
    }

    void flip(Targets targets) {
        for (int mask = flips; mask != 0; mask &= mask - 1) {
            Targets.Buffer b = targets.buffers[Integer.numberOfTrailingZeros(mask)];
            if (b != null) b.flip();
        }
    }

    /**
     * The two masks describe the physical images behind the current main and alternate names.
     * Start empty at each independent sequence of fullscreen passes. No assumptions about which
     * physical side is main at the start, or what the world rendered into either side between groups.
     */
    static final class Mipmaps {
        private int main, alternate;

        int required(int[] requested, PassTargets outputs) {
            int reads = 0;
            for (int index : requested) reads |= 1 << index;
            int build = reads & ~main;
            main |= reads;
            if (outputs != null) {
                // Every output targets the other image, even when flip=false. A forced flip
                // can also expose an old image that has not been written by this pass.
                alternate &= ~outputs.written;
                int swaps = (main ^ alternate) & outputs.flips;
                main ^= swaps;
                alternate ^= swaps;
            }
            return build;
        }
    }

    private static final Pattern COMMENTS = Pattern.compile("(?s)/\\*.*?\\*/|//[^\\r\\n]*");
    private static final Pattern FETCH_MACRO = Pattern.compile("#\\s*define\\s+texelFetch\\b");

    // Some packs request mipmaps but read only explicit level-zero texels.
    // Check all expanded stages including inactive branches. A macro, helper
    // call or even one ambiguous sampling operation keeps the requested chain.
    static boolean baseFetchOnly(String sampler, String alias, String... stages) {
        String target = alias == null ? sampler : "(?:" + sampler + "|" + alias + ")";
        Pattern uses = Pattern.compile("\\buniform\\s+sampler2D\\s+" + target + "\\s*;"
                + "|\\b(texelFetch)\\s*\\(\\s*" + target + "\\s*,\\s*\\w+\\s*,\\s*0\\s*\\)"
                + "|\\b(" + target + ")\\b");
        boolean fetched = false;
        for (String stage : stages) {
            if (stage == null) continue;
            stage = stage.replace("\\\r\n", "").replace("\\\n", "").replace("\\\r", "");
            String source = COMMENTS.matcher(stage).replaceAll(" ");
            if (source.contains("##") || FETCH_MACRO.matcher(source).find()) return false;
            var matches = uses.matcher(source);
            while (matches.find()) {
                if (matches.group(2) != null) return false;
                if (matches.group(1) != null) fetched = true;
            }
        }
        return fetched;
    }

    static final int HAND = 4, OPAQUE = 8;
    static final int ALL_INPUTS = HAND | OPAQUE | PbrAtlas.BOTH;

    private static final Pattern HAND_DECLARATION =
            Pattern.compile("(?m)^[ \\t]*uniform[ \\t]+sampler2D[ \\t]+depthtex2[ \\t]*;[ \\t]*$");

    // Lazy world shaders are linked later. Keep both depth snapshots and both PBR maps
    // wherever macro expansion might build a sampler name. Match even inactive branches.
    static int inputs(String stage) {
        if (stage == null) return 0;
        if (stage.contains("##")) return ALL_INPUTS;
        int mask = 0;
        // Banner art in a block comment can include a backslash at the end of a line.
        // Join escaped newlines first, so a split use or token paste still keeps the copy.
        if (stage.indexOf('\\') >= 0) {
            stage = stage.replace("\\\r\n", "").replace("\\\n", "").replace("\\\r", "");
            if (stage.contains("##")) return ALL_INPUTS;
            mask = OPAQUE | PbrAtlas.BOTH;
        }
        // Only ignore a plain declaration on a line by itself. Every other reference
        // counts, including macro bodies, comments and conditionally compiled code.
        if (stage.contains("depthtex2") && HAND_DECLARATION.matcher(stage).replaceAll("").contains("depthtex2")) mask |= HAND;
        if (stage.contains("depthtex1") || stage.contains("depthtex0") || stage.contains("gdepthtex")) mask |= OPAQUE;
        if (stage.contains("normals")) mask |= PbrAtlas.NORMAL;
        if (stage.contains("specular")) mask |= PbrAtlas.SPECULAR;
        return mask;
    }

    static boolean maySampleHandDepth(String stage) {
        return (inputs(stage) & HAND) != 0;
    }
}
