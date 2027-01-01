package rip.antimatter.shaders.render;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BloomTapsTest {
    @Test void sameWeightForEverySourceTexel() {
        double[] offset = {-15.0 / 7, -0.6, 0.6, 15.0 / 7};
        int[] mass = {7, 25, 25, 7};
        int[] kernel = {1, 6, 15, 20, 15, 6, 1};
        for (int x = -3; x <= 3; x++) {
            for (int y = -3; y <= 3; y++) {
                double w = 0;
                for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 4; j++) {
                        w += mass[i] * mass[j] * Math.max(0, 1 - Math.abs(x - offset[i]))
                                * Math.max(0, 1 - Math.abs(y - offset[j]));
                    }
                }
                assertEquals(kernel[x + 3] * kernel[y + 3], w, 1e-10);
            }
        }
    }

    @Test void unknownFiltersAreUnchanged() {
        String source = "float weight[7]; vec3 BloomTile() { gl_FragData[0] = vec4(blur); }";
        String vertex = "texCoord = gl_MultiTexCoord0.xy;";
        var live = List.of("const bool colortex0MipmapEnabled = true;", source);
        assertSame(source, BloomTaps.transform(vertex, source, live));
        assertSame(source, BloomTaps.transform(vertex, source, List.of()));
        assertSame(source, BloomTaps.transform("", source, live));
    }
}
