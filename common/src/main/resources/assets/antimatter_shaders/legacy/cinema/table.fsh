#version 330 core
#define AM_FRAME_PROGRAM 1
uniform int heldItemId, heldItemId2, heldBlockLightValue, heldBlockLightValue2;

#define CINEMA 1
#define RAIN 0.30
#define EXPOSURE 1.0
#define WATER_CLARITY 1.0
#define HAZE 1.0
#define SOFTNESS 0.68
#define LAMP_STRENGTH 1.0
#define AM_WATER_MASK 1
uniform mat4 gbufferProjection, gbufferProjectionInverse;
uniform mat4 gbufferModelView, gbufferModelViewInverse;
uniform mat4 nativeShadowMatrix;
uniform vec3 fogColor, skyColor;
uniform vec4 nativeSunDir, nativeControls;
uniform ivec3 cameraPositionInt;
uniform vec3 cameraPositionFract;
uniform float eyeAltitude, viewWidth, viewHeight, near, far;
uniform float frameTimeCounter, rainStrength, wetness, nightVision, blindness;
uniform int isEyeInWater, dhRenderDistance;
uniform bool hasSkylight, hasCeiling;
uniform ivec2 eyeBrightnessSmooth;
#define am_view gbufferModelView
#define am_viewInv gbufferModelViewInverse
#define am_proj gbufferProjection
#define am_projInv gbufferProjectionInverse
#define am_shadowMatrix nativeShadowMatrix
#define am_sunDir nativeSunDir
#define am_fogColor vec4(fogColor,1.0)
#define am_skyColor vec4(skyColor,1.0)
#define am_screen vec4(viewWidth,viewHeight,1.0/viewWidth,1.0/viewHeight)
#define am_time vec4(frameTimeCounter,0.0,0.0,0.0)
#define am_weather vec4(rainStrength,0.0,wetness,float(isEyeInWater))
#define am_camera vec4(vec3(cameraPositionInt & ivec3(1023,-1,1023)) + cameraPositionFract, near)
#define AM_CLOUD_ORIGIN (vec2(cameraPositionInt.xz & ivec2(8191)) + cameraPositionFract.xz)
#define am_cameraDelta vec4(0.0,0.0,0.0,max(far,float(dhRenderDistance)))
#define am_eye vec4(vec2(eyeBrightnessSmooth.yx) / 240.0,nightVision,blindness)
#define am_state ivec4(1,0,2, (4))
#define am_shadowInfo vec4(0.0,1.0/1.0,0,0.0)
#define am_lampTint(pos,normal,warm) (warm)
uniform sampler3D nativeNoise;
#define am_noise(p) textureLod(nativeNoise,p,0.0)
#define AM_SOLID 0
#define AM_CUTOUT 1
#define AM_TRANSLUCENT 2
#define AM_TRIPWIRE 3
float am_luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
vec3 am_viewPos(vec2 uv, float depth) {
    vec4 p = am_projInv * vec4(vec3(uv, depth) * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
}
vec3 am_playerPos(vec2 uv, float depth) { return (am_viewInv * vec4(am_viewPos(uv, depth), 1.0)).xyz; }
float am_linearDepth(float depth) {
    float z = depth * 2.0 - 1.0;
    return -(am_projInv[2][2] * z + am_projInv[3][2]) / (am_projInv[2][3] * z + am_projInv[3][3]);
}
vec3 am_viewDir(vec2 uv) {
    return normalize(vec3((uv * 2.0 - 1.0) * vec2(am_projInv[0][0], am_projInv[1][1]), -1.0));
}
vec2 am_octEncode(vec3 n) {
    n /= abs(n.x) + abs(n.y) + abs(n.z);
    vec2 e = n.z >= 0.0 ? n.xy : (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
    return e * 0.5 + 0.5;
}
vec3 am_octDecode(vec2 e) {
    e = e * 2.0 - 1.0;
    vec3 n = vec3(e, 1.0 - abs(e.x) - abs(e.y));
    float t = max(-n.z, 0.0);
    n.xy += vec2(n.x >= 0.0 ? -t : t, n.y >= 0.0 ? -t : t);
    return normalize(n);
}
#line 1
float sat(float x) { return clamp(x, 0.0, 1.0); }
float sq(float x) { return x*x; }
float pow4(float x) { x *= x; return x*x; }
float pow5(float x) { return pow4(x)*x; }
vec3 unit(vec3 v) { return v*inversesqrt(max(dot(v,v), 1e-9)); }
bool openWorld() { return (am_state.w & 12) != 0; }
float dayLight() { return smoothstep(-0.14,0.26,am_sunDir.y); }
float goldenHour() { return 1.0 - smoothstep(0.0,0.43,abs(am_sunDir.y - 0.055)); }
float clearSky() { return 1.0 - am_weather.x; }
float sunlight() { return smoothstep(0.00,0.15,abs(am_sunDir.y)) * sq(clearSky()); }
vec3 lightDir() { return am_sunDir.y >= 0.0 ? am_sunDir.xyz : -am_sunDir.xyz; }
vec3 lampColor(int id) {
    if (id == 11) return vec3(1.000,0.280,0.060);
    if (id == 12) return vec3(0.070,0.790,1.000);
    if (id == 13) return vec3(0.460,1.000,0.910);
    if (id == 14) return vec3(1.000,0.048,0.027);
    if (id == 15) return vec3(0.660,0.220,1.000);
    if (id == 16) return vec3(0.320,1.000,0.380);
    if (id == 17) return vec3(1.000,0.700,0.260);
    if (id == 18) return vec3(0.880,0.810,1.000);
    if (id == 19) return vec3(0.060,0.430,1.000);
    return vec3(1.00,0.49,0.15);
}


// Antimatter Cinema. The color of open shade and direct irradiance are independent.
vec4 palette(int i, float day, float glow, float clear) {
    vec3 orbit = am_sunDir.xyz, zenith, horizon, indirect, direct;
    zenith = mix(vec3(0.028,0.052,0.132), vec3(0.172,0.312,0.486), day);
    horizon = mix(vec3(0.120,0.191,0.322), vec3(0.600,0.680,0.730), day);
    horizon = mix(horizon, vec3(0.960,0.480,0.285), glow * 0.84);
    zenith = mix(zenith, vec3(0.132,0.140,0.262), glow * 0.70);
    // Under a storm the air is as dark as its clouds. Brighter, everything in the rain would fade to white.
    vec3 gray = mix(vec3(0.050,0.064,0.090), vec3(0.235,0.272,0.318), day);
    horizon = mix(gray * 1.14, horizon, clear);
    zenith = mix(gray * 0.72, zenith, clear);
    indirect = mix(vec3(0.056,0.080,0.142), vec3(0.132,0.162,0.208), day);
    indirect = mix(indirect, vec3(0.098,0.094,0.142), glow * 0.80);
    indirect *= 0.85 + 0.15 * clear;
    vec3 sunlight = mix(vec3(1.88,1.68,1.38), vec3(2.50,1.04,0.430), glow);
    direct = mix(vec3(0.118,0.172,0.285), sunlight, step(0.0, orbit.y));
    direct *= clear * clear * smoothstep(0.0, 0.16, abs(orbit.y));
    return vec4(i==0 ? zenith : i==1 ? horizon : i==2 ? direct : indirect,1.0);
}


// One tiny native table. The last row stores lighting, the first 63
// rows give a seamless field with four independent smooth channels.
vec4 frameValue(ivec2 p) {
    if (p.y == 63) {
#ifdef AM_HELD_LIGHT
        if (p.x == 4) {
            vec3 a = lampColor(heldItemId)*sq(float(heldBlockLightValue)*(1.0/15.0));
            vec3 b = lampColor(heldItemId2)*sq(float(heldBlockLightValue2)*(1.0/15.0));
            return vec4(max(a,b)+0.18*min(a,b),1.0);
        }
#endif
        return palette(p.x,dayLight(),goldenHour(),clearSky());
    }
    uvec4 k = uvec4(uint(p.x % 62 + 67 * (p.y % 62))) + uvec4(87u,3243u,767u,47u);
    // Adjacent blue and alpha slices turn one bilinear fetch into a
    // trilinear field by interpolating between heights in the volume.
    k.w = uint((p.x+13)%62 + 67*((p.y+29)%62)) + 767u;
    k = k * 747796405u + 2891336453u;
    k = ((k >> ((k >> 28u) + 4u)) ^ k) * 277803737u;
    return vec4(((k >> 22u) ^ k) >> 16u) * (1.0/65535.0);
}
layout(location = 0) out vec4 am_out;
void main() {
    am_out = frameValue(ivec2(gl_FragCoord.xy));
}
