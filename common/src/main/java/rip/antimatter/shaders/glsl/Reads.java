package rip.antimatter.shaders.glsl;

import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What a full screen program really reads of the pack's buffers. */
public final class Reads {
    private static final Pattern DECLARED = Pattern.compile("\\buniform\\s+[^;{}]*;"), USED = Pattern.compile("(?:\\b(\\w+)\\s*\\(\\s*)?\\b(colortex\\d+|gcolor|gdepth|gnormal|composite|gaux[1-4])\\b");
    /** These never look at a smaller level than the one they are told, and packs tell them 0. */
    private static final Set<String> FIRST = Set.of("texelFetch", "texelFetch2D", "texelFetchOffset", "textureGather", "textureGatherOffset", "textureGatherOffsets", "textureSize", "textureSize2D");
    private static final Pattern LEVEL = Pattern.compile("^\\s*,(?:[^,()]|\\((?:[^()]|\\((?:[^()]|\\([^()]*\\))*\\))*\\))*,\\s*0\\s*[,)]");

    private Reads() {
    }

    /**
     * Many packs ask for the smaller levels of a buffer in a program that no longer reads them. {@code asked}: bits of the buffers; what is
     * left of them has a read that may see a smaller level. A name handed on to a function counts as one.
     */
    public static int smaller(int asked, Map<String, String> macros, ToIntFunction<String> buffer, String... stages) {
        int out = 0;
        for (String s : stages) {
            if (s == null || (asked & ~out) == 0) continue;
            String t = DECLARED.matcher(Aside.expanded(s, macros)).replaceAll(" ");
            Matcher m = USED.matcher(t);
            while (m.find()) {
                int b = buffer.applyAsInt(m.group(2));
                if (b < 0 || b > 30 || (asked & 1 << b) == 0 || (out & 1 << b) != 0) continue;
                String by = m.group(1);
                if (by == null || !FIRST.contains(by) || by.startsWith("texelFetch") && !LEVEL.matcher(t.substring(m.end(), Math.min(t.length(), m.end() + 400))).find()) out |= 1 << b;
            }
        }
        return out;
    }
}
