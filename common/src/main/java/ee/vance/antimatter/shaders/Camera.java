package ee.vance.antimatter.shaders;

import java.nio.FloatBuffer;

/** Column-major matrices. Reject singular camera frames without feeding NaNs into cloud history. */
final class Camera {
    final FloatBuffer view = Buffers.floats(16), projection = Buffers.floats(16);
    final FloatBuffer inverse = Buffers.floats(16), clip = Buffers.floats(16);
    final FloatBuffer lastView = Buffers.floats(16), lastProjection = Buffers.floats(16);
    private final double[] scratch = new double[32];
    final double[] pos = new double[3], last = new double[3];

    boolean update(double x, double y, double z, boolean fresh) {
        pos[0] = x;
        pos[1] = y;
        pos[2] = z;
        if (!invert(view, inverse) || !invert(projection, clip)) return false;
        if (fresh) keep();
        return true;
    }

    // Older versions draw relative to the interpolated entity and put the eye offset
    // into the model-view matrix. The native graph needs camera-relative positions.
    boolean fixed(double x, double y, double z, boolean fresh) {
        if (!update(x, y, z, false)) return false;
        for (int i = 0; i < 3; i++) {
            pos[i] += inverse.get(12 + i);
            view.put(12 + i, 0);
            inverse.put(12 + i, 0);
        }
        if (fresh) keep();
        return true;
    }

    void keep() {
        for (int i = 0; i < 16; i++) {
            lastView.put(i, view.get(i));
            lastProjection.put(i, projection.get(i));
        }
        System.arraycopy(pos, 0, last, 0, 3);
    }

    boolean invert(FloatBuffer matrix, FloatBuffer target) {
        double[] a = scratch;
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) {
                a[r * 8 + c] = matrix.get(c * 4 + r);
                a[r * 8 + c + 4] = r == c ? 1 : 0;
            }
        }
        for (int col = 0; col < 4; col++) {
            int row = 8 * col, pivot = row;
            for (int i = row + 8; i < 32; i += 8)
                if (Math.abs(a[i + col]) > Math.abs(a[pivot + col])) pivot = i;
            double d = a[pivot + col];
            if (!Double.isFinite(d) || Math.abs(d) < 1e-12) return false;
            for (int j = 0; j < 8; j++) {
                double f = a[pivot + j];
                a[pivot + j] = a[row + j];
                a[row + j] = f / d;
            }
            for (int i = 0; i < 32; i += 8) {
                if (row == i) continue;
                double times = a[i + col];
                for (int j = 0; j < 8; j++) a[i + j] -= times * a[row + j];
            }
        }
        for (int i = 0; i < 16; i++) {
            float f = (float) a[(i % 4) * 8 + i / 4 + 4];
            if (!Float.isFinite(f)) return false;
            target.put(i, f);
        }
        return true;
    }
}
