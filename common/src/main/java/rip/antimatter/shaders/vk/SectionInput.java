package rip.antimatter.shaders.vk;

import java.util.Set;
import org.lwjgl.vulkan.VK12;

/** 26.3 stores four ordinary block vertices for each face, plus a 16-byte instance
 * for indirect draws. The separate draw path supplies that instance as a uniform.
 * Slots 8 and 9 are shared with non-terrain programs, which read different data. */
final class SectionInput {
    private SectionInput() {}

    static Program.Vertices vertices(boolean indirect) {
        return indirect ? new Program.Vertices(16, 1, new int[]{0, 1},
                new int[]{VK12.VK_FORMAT_R32G32B32_SINT, VK12.VK_FORMAT_R32_SFLOAT},
                new int[]{0, 12}) : Program.Vertices.NONE;
    }

    static void begin(StringBuilder s, Set<String> needed, boolean indirect) {
        s.append(indirect ? "layout(location = 0) in ivec3 am_ChunkPosition;\n"
                : "layout(std140, set = 1, binding = 0) uniform am_SectionBlock { ivec3 am_ChunkPosition; float am_Visibility; };\n");
        boolean tags = needed.contains("am_MidBlock") || needed.contains("am_Entity");
        if (tags) s.append("""
                layout(std430, set = 1, binding = 7) readonly buffer am_StateBlock { int am_States[]; };
                layout(std430, set = 1, binding = 8) readonly buffer am_MaterialBlock { uvec2 am_Materials[]; };
                """);
        s.append("""
                layout(std430, set = 1, binding = 9) readonly buffer am_VertexBlock { uint am_Words26[]; };
                vec3 am_readPos26(int k) {
                    return uintBitsToFloat(uvec3(am_Words26[k], am_Words26[k+1], am_Words26[k+2]));
                }
                vec2 am_readUv26(int k) {
                    return uintBitsToFloat(uvec2(am_Words26[k+4], am_Words26[k+5]));
                }
                void am_fetch() {
                    int am_at = am_FirstWord + gl_VertexIndex * 7;
                    int am_base = am_at - ((gl_VertexIndex - gl_BaseVertex) & 3) * 7;
                    vec3 am_p = am_readPos26(am_at);
                """);
        if (needed.contains("am_Position")) s.append("    am_Position = am_p + vec3(am_ChunkPosition - am_CameraBlock.xyz) + am_CameraPart.xyz;\n");
        if (needed.contains("am_Color")) s.append("    am_Color = unpackUnorm4x8(am_Words26[am_at+3]);\n");
        if (needed.contains("am_UV0")) s.append("    am_UV0 = am_readUv26(am_at);\n");
        if (needed.contains("am_UV1")) s.append("    am_UV1 = ivec2(0, 10);\n");
        if (needed.contains("am_UV2")) s.append("    am_UV2 = ivec2(am_Words26[am_at+6] & 65535u, am_Words26[am_at+6] >> 16u);\n");
        if (needed.contains("am_Normal") || needed.contains("am_Tangent")) s.append("""
                    vec3 am_p0 = am_readPos26(am_base), am_p1 = am_readPos26(am_base + 7);
                    vec3 am_e = am_readPos26(am_base + 14) - am_p0;
                    vec3 am_n = cross(am_e, am_readPos26(am_base + 21) - am_p1);
                    am_n = dot(am_n, am_n) > 0.0 ? normalize(am_n) : vec3(0.0, 1.0, 0.0);
                """);
        if (needed.contains("am_Normal")) s.append("    am_Normal = am_n;\n");
        if (needed.contains("am_MidTex") || needed.contains("am_Tangent")) s.append("""
                    vec2 am_u0 = am_readUv26(am_base), am_u1 = am_readUv26(am_base + 7);
                    vec2 am_u2 = am_readUv26(am_base + 14);
                """);
        if (needed.contains("am_MidTex")) s.append("    am_MidTex = vec4((am_u0 + am_u1 + am_u2 + am_readUv26(am_base + 21)) * 0.25, 0.0, 1.0);\n");
        if (needed.contains("am_Tangent")) s.append("""
                    vec2 am_d1 = am_u1 - am_u0, am_d2 = am_u2 - am_u0;
                    float am_det = am_d1.x * am_d2.y - am_d2.x * am_d1.y;
                    float am_r = am_det == 0.0 ? 1.0 : 1.0 / am_det;
                    vec3 am_tg = am_r * (am_d2.y * (am_p1 - am_p0) - am_d1.y * am_e);
                    vec3 am_bt = am_r * (am_d1.x * am_e - am_d2.x * (am_p1 - am_p0));
                    am_tg = dot(am_tg, am_tg) > 0.0 ? normalize(am_tg) : vec3(1.0, 0.0, 0.0);
                    am_Tangent = vec4(am_tg, dot(am_bt, cross(am_tg, am_n)) < 0.0 ? -1.0 : 1.0);
                """);
        if (tags) s.append("""
                    uvec2 am_pair = am_Materials[am_base / 28];
                    uint am_state = am_pair.x & 0xFFFFFFu;
                    int am_id = (am_pair.y & 0x80000000u) != 0u && am_state < uint(am_States.length()) ? am_States[am_state] : 0xFFFFFF;
                """);
        if (needed.contains("am_Entity")) s.append("    am_Entity = vec4(float(am_id << 8 >> 8), (am_pair.x & 0x1000000u) != 0u ? 1.0 : 0.0, 0.0, 1.0);\n");
        if (needed.contains("am_MidBlock")) s.append("    am_MidBlock = vec4((vec3(uvec3(am_pair.y, am_pair.y >> 4u, am_pair.y >> 8u) & 15u) + 0.5 - am_p) * 64.0, float(uint(am_id) >> 24u));\n");
    }
}
