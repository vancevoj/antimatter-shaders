package rip.antimatter.shaders.uniform;

import org.joml.Matrix4f;

/** Small shared values prepared once from Antimatter's current, possibly retained, sun camera. */
final class NativeFrame {
    private NativeFrame() {}

    static void install(java.util.Map<String, Uniforms.Source> entries) {
        entries.put("nativeShadowMatrix", new Uniforms.Source() {
            private final ThreadLocal<Matrix4f> product = ThreadLocal.withInitial(Matrix4f::new);
            @Override public int kind() { return 0; }
            @Override public int size() { return 16; }
            @Override public void read(FrameState state, float[] values, int[] unused) {
                state.shadowProjection.mul(state.shadowModelView, product.get()).get(values);
            }
        });
        entries.put("nativeSunDir", new Uniforms.Source() {
            @Override public int kind() { return 0; }
            @Override public int size() { return 4; }
            @Override public void read(FrameState state, float[] values, int[] unused) {
                Matrix4f m = state.modelViewInv;
                var v = state.sun;
                values[0] = (m.m00()*v.x + m.m10()*v.y + m.m20()*v.z)*0.01f;
                values[1] = (m.m01()*v.x + m.m11()*v.y + m.m21()*v.z)*0.01f;
                values[2] = (m.m02()*v.x + m.m12()*v.y + m.m22()*v.z)*0.01f;
                values[3] = values[1];
            }
        });
    }
}
