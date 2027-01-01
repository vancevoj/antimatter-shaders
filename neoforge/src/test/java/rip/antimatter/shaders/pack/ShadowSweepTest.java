package rip.antimatter.shaders.pack;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ShadowSweepTest {
    /** The player at -1443.5 120 308.5 looks along +z and 25 degrees down. Place, width, height. */
    private static final double[][] SCENE = {{-1441, 120, 314, 0.9, 1.4}, {-1444, 120, 314, 0.6, 1.95}, {-1446.5, 120, 314, 0.6, 1.95}, {-1449, 120, 314, 0.5, 1.975},
            {-1438.5, 120, 315, 0.6, 2.9}, {-1441, 124, 316, 0.9, 0.5}};
    private static final double X = -1443.5, Y = 121.62, Z = 308.5;

    private static ShadowSweep sweep(float down, float sunX, float sunY) {
        ShadowSweep s = new ShadowSweep();
        Matrix4f view = new Matrix4f().rotateX((float) Math.toRadians(down)).rotateY((float) Math.PI);
        s.look(new Matrix4f().perspective((float) Math.toRadians(70), 16 / 9f, 0.05f, 768), view, new Matrix4f().lookAt(sunX, sunY, 0, 0, 0, 0, 0, 0, 1).invert());
        return s;
    }

    private static boolean seen(ShadowSweep s, double x, double y, double z, double wide, double high) {
        return s.seen(x - wide / 2 - X, y - Y, z - wide / 2 - Z, x + wide / 2 - X, y + high - Y, z + wide / 2 - Z);
    }

    @Test
    void allSixOfTheSceneAreChosenAndSeen() {
        ShadowPick<double[]> pick = new ShadowPick<>(64, 32, 0.012f);
        ShadowSweep s = sweep(25, 100, 65);
        pick.begin(0);
        for (int i = 0; i < SCENE.length; i++) {
            double[] e = SCENE[i];
            double dx = e[0] - X, dy = e[1] - Y, dz = e[2] - Z;
            pick.offer(e, i + 2, dx * dx + dy * dy + dz * dz, Math.max(e[3], e[4]), false);
        }
        pick.end();
        assertEquals(SCENE.length, pick.things().stream().filter(e -> seen(s, e[0], e[1], e[2], e[3], e[4])).count());
    }

    @Test
    void aShadowComesIntoThePictureFromOutside() {
        assertTrue(seen(sweep(25, 100, 65), X + 30, 120, 330, 1, 2), "left of the picture, the light comes from there");
        assertFalse(seen(sweep(25, -100, 65), X + 30, 120, 330, 1, 2), "left of the picture, the light goes away from it");
    }

    @Test
    void whatIsBehindIsLeftOut() {
        ShadowSweep s = sweep(25, 100, 65);
        assertFalse(seen(s, X, 120, 290, 1, 2));
        assertTrue(seen(s, X, 120, Z, 0.6, 1.8), "the player is where the eye is");
        assertTrue(s.seen(Double.NaN, 0, 0, Double.NaN, 1, 1), "a box that is none is drawn");
    }
}
