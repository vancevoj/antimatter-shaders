package rip.antimatter.shaders.render;

import java.util.List;
import org.joml.Matrix4d;
import org.joml.Vector4d;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LightRayTest {
    @Test void unknownMarchAndInactiveShadowPassStayUntouched() {
        String unknown = "vec4 GetVolumetricLight() { return vec4(0.0); }";
        assertSame(unknown, RayLoops.transform(unknown, List.of()));
        assertSame(unknown, RayLoops.transform(unknown, List.of("wpos = shadowProjection * other;")));
        String simple = "void main() {}";
        assertSame(simple, RayLoops.transform(simple, List.of(simple)));
    }

    @Test void homogeneousStepMatchesReprojection() {
        double near = .05, far = 768, span = 2 * far / (far - near);
        var view = new Matrix4d().perspective(1.14, 1.77, near, far).invert();
        var model = new Matrix4d().translation(0, 1.6, 0).rotateY(.7).rotateX(.5);
        var light = new Matrix4d().ortho(-128, 128, -128, 128, -256, 256).rotateZ(.42);
        for (double x : new double[]{-1, -.3, 0, .5, 1}) {
            for (double y : new double[]{-1, 0, .5, 1}) {
                var direction = new Vector4d(x, y, span - 1, 1).mul(view).mul(model);
                var offset = new Vector4d(0, 0, -near * span, 0).mul(view).mul(model);
                for (double d : new double[]{near, .2, 1, 23, 87, 192, far}) {
                    double depth = (1.0 - near / d) * far / (far - near);
                    var reference = new Vector4d(x, y, 2 * depth - 1, 1).mul(view);
                    reference.div(reference.w).mul(model);
                    var world = new Vector4d(direction).mul(d).add(offset);
                    world.div(world.w);
                    assertTrue(world.equals(reference, 1e-8));
                    var projected = new Vector4d(direction).mul(light).mul(d).add(new Vector4d(offset).mul(light));
                    projected.div(projected.w);
                    assertTrue(projected.equals(reference.mul(light), 1e-8));
                }
            }
        }
    }

    @Test
    void alteredCloudLoopIsKeptIntact() {
        String skip = "if (skyFade < 0.7) continue;";
        String other = "vec4 GetVolumetricClouds() { for(;;) { " + skip + " } return volumetricClouds; }";
        assertSame(other, RayLoops.transform(other, List.of(skip)));
        assertSame(other, RayLoops.transform(other, List.of()));
    }

    @Test void groupVoteCannotEnableUnknownRayIntegrals() {
        String source = "vec4 GetVolumetricLight() { return volumetricLight; }";
        assertSame(source, RayLoops.transform(source, List.of("wpos = shadowProjection * other;"), true));
    }

    @Test void sunlightIntegralMatchesAClearRayCutAtAnySample() {
        for (double step : new double[]{4.0, 5.3, 8.75, 19.25}) {
            for (double jitter : new double[]{0, .12, .41, .999}) {
                for (int end = 0; end < 250; end++) {
                    double expected = 0;
                    for (int i = 0; i < 10; i++) {
                        double distance = 1 + (i + jitter) * step;
                        if (distance > end) break;
                        double t = Math.min(1, distance / 5);
                        expected += distance * t * t * (3 - 2 * t);
                    }
                    double start = 1 + step * jitter;
                    double n = Math.max(0, Math.min(10, Math.floor((end - start) / step) + 1));
                    double sum = n * (start + .5 * (n - 1) * step);
                    double fade = Math.min(1, start / 5);
                    sum -= Math.min(n, 1) * start * (1 - fade * fade * (3 - 2 * fade));
                    assertEquals(expected, sum, 1e-9);
                }
            }
        }
    }
}
