package rip.antimatter.shaders.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The shadow pass runs only when a live program declares a shadow texture; shadowtex1 and shadowcolor only when read. */
class ShadowScanTest {
    private static String scan(String... lines) {
        Shadow s = new Shadow(null);
        for (String l : lines) {
            s.scan(l);
        }
        return s.declared();
    }

    @Test
    void declarationsAsPacksWriteThem() {
        assertEquals("shadowtex0", scan("uniform sampler2DShadow shadowtex0;"));
        assertEquals("shadowtex0 shadowtex1", scan("uniform sampler2D shadowtex1, shadowtex0;"));
        assertEquals("shadowcolor0 shadowcolor1", scan("  uniform   sampler2D shadowcolor;", "uniform sampler2D shadowcolor1; // light shafts"));
        assertEquals("shadow watershadow", scan("uniform sampler2DShadow shadow;", "uniform sampler2DShadow watershadow;"));
        assertEquals("shadowtex1", scan("layout(binding = 3) uniform highp sampler2D shadowtex1;"));
    }

    @Test
    void notDeclarations() {
        assertEquals("", scan("float shadow = texture2D(shadowtex0, uv).r;", "// uniform sampler2D shadowtex1 is read in composite",
                "uniform sampler2D colortex4;", "uniform mat4 shadowModelView;", "uniform sampler2D shadowtex0Unused;"));
    }
}
