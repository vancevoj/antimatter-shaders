#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D amPackSky;
uniform sampler2D amSkyDepth;
uniform sampler2D amNearDepth;
uniform sampler2D amSurfaceDepth;
layout(std140) uniform DhFrame {
    mat4 gbufferProjectionInverse;
    mat4 dhProjectionInverse;
    vec3 fogColor;
    float far;
    float rainStrength;
    float blindness;
    float darknessFactor;
    int isEyeInWater;
    vec3 shadowLightPosition;
    vec3 skyColor;
    int amDhClassicFog;
    vec3 upPosition;
    int dhRenderDistance;
    int amDhKeepFog;
};
layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 0) out vec2 uv;
layout(location = 1) out vec4 packLight;
layout(location = 2) out vec3 viewRay;

vec3 view(vec2 at) {
    return (gbufferProjectionInverse * vec4(2.0 * at - 1.0, 0.0, 1.0)).xyz;
}

// A handful of reads per fullscreen vertex. Sample the actual post-processed
// sky, avoiding terrain, water, the hand and isolated bright sun pixels.
vec4 skyLight() {
    ivec2 size = textureSize(amPackSky, 0);
    // A one-pixel placeholder disables both the sky reads and the fragment lighting.
    if (size.x == 1) return vec4(0.0, 0.0, 0.0, -1.0);
    ivec2 full = textureSize(amNearDepth, 0);
    vec4 total = vec4(0.0);
    for (int y = 0; y < size.y; ++y) {
        for (int x = 0; x < size.x; ++x) {
            ivec2 p = ivec2(x, y);
            vec2 sampleUV = (vec2(p) + 0.5) / vec2(size);
            // Prefer the visible horizon, which moves with pitch and roll.
            // A lower sky pixel can be the empty background under DH land.
            float elevation = dot(normalize(view(sampleUV)), upPosition * 0.01);
            if (elevation < -0.16) continue;
            ivec2 q = ivec2(sampleUV * vec2(full));
            float z = texelFetch(amNearDepth, q, 0).r;
            if (z != 1.0 && z != texelFetch(amSkyDepth, q, 0).r) continue;
            float front = texelFetch(amSurfaceDepth, q, 0).r;
            if (front > 0.0 && front < z) continue;
            vec3 c = texelFetch(amPackSky, p, 0).rgb;
            // Weight each side separately. Quad interpolation preserves the
            // difference between looking into the sun and away from it.
            float side = 1.0 - abs(sampleUV.x - UV0.x);
            float height = 6.0 * (elevation - 0.04);
            float w = (0.06 + side * side) / (1.0 + height * height);
            w *= smoothstep(-0.16, -0.035, elevation);
            w *= 1.0 - 0.92 * smoothstep(0.90, 1.0, min(c.r, min(c.g, c.b)));
            total += vec4(c, 1.0) * w;
        }
    }
    return vec4(total.rgb / max(total.a, 0.001), smoothstep(0.05, 1.65, total.a));
}

void main() {
    uv = UV0;
    viewRay = view(UV0);
    packLight = skyLight();
    gl_Position = vec4(Position.xy * 2.0 - 1.0, 0.0, 1.0);
}
