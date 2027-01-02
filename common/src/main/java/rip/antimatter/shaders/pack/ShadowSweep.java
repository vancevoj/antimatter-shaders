package rip.antimatter.shaders.pack;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** Whether something can be in the picture itself, or throw its shadow into it: its box, and all the way the light goes on behind it. Render thread. */
public final class ShadowSweep {
    /** How far a shadow falls: from the farthest that casts to the edge of the map. */
    private static final float FALL = 96;
    /** What a figure may stand out of its box, and what the eye turns until the map is drawn again. */
    private static final double ROOM = 1.5;

    private final Vector4f[] planes = {new Vector4f(), new Vector4f(), new Vector4f(), new Vector4f(), new Vector4f(), new Vector4f()};
    private final float[] falls = new float[6];
    private final Matrix4f both = new Matrix4f();
    private final Vector3f light = new Vector3f();

    /** For this frame. {@code fromLight}: from the light's space to the space around the camera, the light looks along -z. */
    public void look(Matrix4fc projection, Matrix4fc view, Matrix4fc fromLight) {
        fromLight.transformDirection(light.set(0, 0, -1)).normalize(FALL);
        projection.mul(view, both);
        for (int i = 0; i < 6; i++) {
            both.frustumPlane(i, planes[i]);
            falls[i] = Math.max(0, planes[i].x * light.x + planes[i].y * light.y + planes[i].z * light.z);
        }
    }

    /** The box, from the camera. */
    public boolean seen(double x0, double y0, double z0, double x1, double y1, double z1) {
        for (int i = 0; i < 6; i++) {
            Vector4f p = planes[i];
            // a number that is none is never less: such a box is drawn
            if (p.x * (p.x > 0 ? x1 : x0) + p.y * (p.y > 0 ? y1 : y0) + p.z * (p.z > 0 ? z1 : z0) + p.w + falls[i] < -ROOM) return false;
        }
        return true;
    }
}
