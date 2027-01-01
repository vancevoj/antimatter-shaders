#version 330 core
#define AM_LEVEL 1
#define AM_FRAGMENT 1
uniform ivec3 previousCameraPositionInt;
uniform vec3 previousCameraPositionFract;
#define am_moved (vec3(cameraPositionInt - previousCameraPositionInt) + cameraPositionFract - previousCameraPositionFract)

uniform mat4 gbufferPreviousProjection;
#define am_prevProj gbufferPreviousProjection

uniform mat4 gbufferPreviousModelView;
#define am_prevView gbufferPreviousModelView

uniform float frameTime;
#define am_timeStep frameTime

uniform int frameCounter;
#define am_frameIndex frameCounter

#define AM_SKY_VISIBLE 1
#define AM_SUN_VISIBLE 1
#define AM_DAY 1
#define AM_NIGHT 0
#define AM_UNDERWATER 0
#define AM_IN_LAVA 0
#define AM_RAINING 0
#define AM_THUNDER 0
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
#define am_target vec4(max(vec2(1.0),floor(vec2(viewWidth,viewHeight)*0.75+0.5)),1.0/max(vec2(1.0),floor(vec2(viewWidth,viewHeight)*0.75+0.5)))
#define am_reset 0.0
uniform sampler2D colortex7;
uniform sampler2D colortex8;
#define AM_FRAME 1
uniform sampler2D colortex6;
vec4 am_frame(ivec2 p) { return texelFetch(colortex6, p, 0); }
vec4 am_frameSample(vec2 uv) { return texture(colortex6, uv); }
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
vec2 am_uv;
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


vec3 skyTop() { return am_frame(ivec2(0,63)).rgb; }
vec3 skyLine() { return am_frame(ivec2(1,63)).rgb; }
vec3 sunTint() { return am_frame(ivec2(2,63)).rgb; }
vec3 shadeTint() { return am_frame(ivec2(3,63)).rgb; }
vec4 field(vec2 lattice) {
    vec2 p = fract(lattice*(1.0/62.0))*62.0;
    return am_frameSample((p+0.5)*(1.0/64.0));
}
vec4 roundField(vec2 lattice) {
    vec2 f = fract(lattice);
    return field(floor(lattice) + f*f*(3.0-2.0*f));
}
vec3 air(vec3 dir) {
    float mu = sat(dot(dir,am_sunDir.xyz));
    vec3 c = mix(skyLine(),skyTop(),1.0 - pow4(1.0 - sat(dir.y)));
    float band = (1.0-smoothstep(0.0,0.39,abs(dir.y))) * goldenHour();
    c += vec3(0.46,0.167,0.038) * band * (0.25+0.75*mu) * clearSky();
    c += vec3(0.26,0.194,0.101) * pow4(pow4(mu)) * clearSky() * smoothstep(-0.18,0.12,am_sunDir.y);
    return c;
}

#ifndef AM_CLOUD_ORIGIN
#define AM_CLOUD_ORIGIN am_camera.xz
#endif

// Where clouds stand, for the clouds and for the shadows they throw on the land.
// The world repeats every 8192 blocks for the eye's place, so every pattern takes a whole number of turns in it.
const float TURN = 1.0/8192.0;
const float BASE = 192.0, TOP = 520.0, TALL = TOP-BASE;

// One turn of the clock's hour carries the sky once around: 2.3 blocks a second, without a jump.
vec2 wind() { return vec2(am_time.x*(8192.0/3600.0),0.0); }

// x: how firmly a cloud stands here (below 0: how clear the sky is), y: how tall it grows, z: where its base lies
vec3 weatherMap(vec2 p) {
    vec4 n = am_noise(vec3(p*(3.0*TURN),0.13));
    float firm = (n.r*0.70+n.g*0.30-mix(0.480,0.13,am_weather.x))*5.24;
    float tall = mix(0.18+0.82*sat(firm)*sat((n.b*0.6+n.a*0.4-0.20)*2.174),0.55,am_weather.x);
    return vec3(min(firm,1.0),tall,(0.11+0.20*am_weather.x)*mix(n.a,n.b,0.5*am_weather.x));
}

// The full picture of the clouds is as large as the world's on High and three quarters of it on Medium. Sixteen frames fill it.
vec2 cloudGrid() { return max(vec2(1.0),floor(am_screen.xy*(AM_LEVEL >= 2 ? 1.0 : 0.75)+0.5)); }
int frame() { return am_frameIndex; }
// Far apart from one frame to the next.
ivec2 turn() {
    int i = frame()&15;
    ivec2 a = ivec2(i&1,((i>>1)^i)&1), b = ivec2((i>>2)&1,((i>>3)^(i>>2))&1);
    return a.yx*2+b.yx;
}
vec3 skyRay(vec2 uv) { return unit(mat3(am_viewInv)*(am_projInv*vec4(uv*2.0-1.0,1.0,1.0)).xyz); }

// Puts the clouds together from sixteen frames. What was there last time is followed to where it stands now,
// so the picture stays sharp and calm while the eye turns and moves.
vec4 before(vec2 p, vec2 size) {
    // A reading that keeps edges sharp when it falls between the texels.
    vec2 c = floor(p-0.5)+0.5, f = p-c, g = f*f, k = g*f;
    vec2 w0 = -0.5*k+g-0.5*f, w1 = 1.5*k-2.5*g+1.0, w3 = 0.5*k-0.5*g, w2 = 1.0-w0-w1-w3;
    vec2 s = w1+w2, m = (c+w2/s)/size, a = (c-1.0)/size, b = (c+2.0)/size;
    vec4 sum = texture(colortex8, m)*(s.x*s.y)+texture(colortex8, vec2(m.x,a.y))*(s.x*w0.y)+texture(colortex8, vec2(m.x,b.y))*(s.x*w3.y)
             + texture(colortex8, vec2(a.x,m.y))*(w0.x*s.y)+texture(colortex8, vec2(b.x,m.y))*(w3.x*s.y);
    return sum/(s.x*s.y+s.x*(w0.y+w3.y)+s.y*(w0.x+w3.x));
}
vec4 am_run_0() {
    ivec2 texel = ivec2(gl_FragCoord.xy);
    vec2 full = am_target.xy, few = vec2(vec2(textureSize(colortex7, 0)));
    ivec2 cell = min(texel/4,ivec2(few)-1), now = turn();
    vec2 at = (vec2(texel-now)*0.25+0.5);
    ivec2 mid = clamp(ivec2(at),ivec2(0),ivec2(few)-1);
    vec4 low = vec4(1e9), high = vec4(-1e9), near = vec4(0.0);
    float sum = 0.0, first = 1e9, seen = 0.0;
    vec4 around[9];
    for (int i=0; i<9; ++i) {
        around[i] = texelFetch(colortex7, clamp(mid+ivec2(i%3-1,i/3-1),ivec2(0),ivec2(few)-1), 0);
        if (around[i].w > 0.0 && around[i].z > 0.0) first = min(first,around[i].w);
        else seen = max(seen,around[i].w);
    }
    for (int i=0; i<9; ++i) {
        ivec2 q = clamp(mid+ivec2(i%3-1,i/3-1),ivec2(0),ivec2(few)-1);
        vec4 v = around[i];
        if (v.w <= 0.0) continue;
        if (v.z <= 0.0) {
            // Land stands in front of where the clouds are: it says nothing about them.
            if (first < 1e8 && v.w < 0.85*first) continue;
            v.w = 7600.0;
        }
        vec2 away = abs(at-0.5-vec2(q));
        float w = max(1.0-away.x,0.0)*max(1.0-away.y,0.0)+0.0005;
        near += v*w; sum += w;
        low = min(low,v); high = max(high,v);
    }
    // All of this texel lies behind land that stands in front of the clouds around it, or that has just come: what is behind it is not known any more.
    vec4 own = texelFetch(colortex7, cell, 0);
    if (own.w > 0.0 && own.z <= 0.0 && first < 1e8 && own.w < 0.85*first) return vec4(0.0,0.0,0.0,own.w);
    if (sum <= 0.0) return vec4(0.0);
    near /= sum;
    vec3 ray = skyRay(gl_FragCoord.xy/full);
    // The eye has moved, and the wind has carried the clouds on.
    vec4 was = am_prevView*vec4(ray*near.w+am_moved+vec3((8192.0/3600.0)*am_timeStep,0.0,0.0),1.0);
    vec4 clip = am_prevProj*vec4(was.xyz,1.0);
    vec2 uv = clip.xy/max(clip.w,1e-5)*0.5+0.5;
    bool kept = clip.w > 0.0 && all(greaterThan(uv,vec2(0.0))) && all(lessThan(uv,vec2(1.0)));
    vec4 old = vec4(0.0);
    float knew = 7600.0;
    if (kept) {
        vec2 p = uv*full;
        ivec2 same = ivec2(p);
        old = texelFetch(colortex8, clamp(same,ivec2(0),ivec2(full)-1), 0);
        kept = old.w > 0.0 && old.w < 1e5;
        knew = old.w;
        // Land stood here, or right beside it, until now and has moved away: what is remembered ends at it. The clouds behind it are new.
        if (first < 1e8) for (int i=0; i<5; ++i) {
            vec4 v = i == 0 ? old : texelFetch(colortex8, clamp(same+ivec2(i == 1 ? 2 : i == 2 ? -2 : 0,i == 3 ? 2 : i == 4 ? -2 : 0),ivec2(0),ivec2(full)-1), 0);
            if (v.w < (v.z <= 0.002 ? 0.85 : 0.5)*first) kept = false;
        }
        if (kept && any(greaterThan(abs(fract(p)-0.5),vec2(0.02)))) old = before(p,full);
    }
    // Where the picture's size does not divide by four, its last rows have no texel of their own in the small one. They follow their neighbours.
    bool rim = any(greaterThan(texel,ivec2(few)*4-1));
    bool mine = rim || texel == cell*4+now;
    vec4 fresh = mine && !rim ? own : near;
    if (mine && fresh.w <= 0.0) fresh = near;
    // No cloud anywhere around and land that is nearer than what is remembered: that was behind it.
    if (first > 1e8 && kept && seen < 0.85*knew && own.w > 0.0) return vec4(0.0,0.0,0.0,max(own.w,1.0));
    if (fresh.z <= 0.0) fresh.w = 7600.0;
    if (!kept) return near.z > 0.0 ? near : vec4(0.0,0.0,0.0,max(seen,1.0));
    if (old.z <= 0.002) old.w = 7600.0;
    // A small puff is met by one ray and missed by the next. So what is remembered counts for more than a single look, and it is only
    // drawn towards what stands around it now, not cut off at it. Only where the eye passes clouds quickly the new picture has to win.
    float calmly = smoothstep(900.0,3200.0,near.w), rush = smoothstep(0.0004,0.0040,length(am_moved)/max(near.w,1.0));
    // The same while the eye turns: what has just come into view would stay coarse for long.
    if (kept) rush = max(rush,0.85*smoothstep(0.35,2.5,distance(uv*full,gl_FragCoord.xy)));
    if (mine || rush > 0.0) {
        vec4 room = (high-low)*0.30+vec4(0.02,0.02,0.02,40.0+400.0*calmly);
        old = mix(old,clamp(old,low-room,high+room),rim ? 1.0 : max(rush,0.12));
    }
    old = max(mine ? mix(old,fresh,max(mix(0.16,0.10,calmly),0.45*rush)) : old,vec4(0.0,0.0,0.0,1.0));
    if (old.z <= 0.002) old.w = max(seen,1.0);
    return old;
}
layout(location = 0) out vec4 am_out;
void main() {
    am_uv = gl_FragCoord.xy * am_target.zw;
    am_out = am_run_0();
}
