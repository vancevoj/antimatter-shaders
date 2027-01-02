#version 330 core
#define AM_LEVEL 2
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
#define am_state ivec4(2,0,2, (4))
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

// The clouds have a picture of their own, three quarters as wide as the world's on High and half as wide below. Four frames fill it.
vec2 cloudGrid() { return max(vec2(1.0),floor(am_screen.xy*(AM_LEVEL >= 2 ? 0.75 : 0.5)+0.5)); }
int frame() { return am_frameIndex; }
// Across from the one before in every frame.
ivec2 turn() { int i = frame()&3; return ivec2((i+1)>>1&1,i&1); }
vec3 skyRay(vec2 uv) { return unit(mat3(am_viewInv)*(am_projInv*vec4(uv*2.0-1.0,1.0,1.0)).xyz); }

// From where to where a ray is in the layer of the clouds, in blocks. Nothing of it: the first is not smaller than the second.
const float FARTHEST = 7600.0;
vec2 cloudSpan(vec3 dir) {
    float up = abs(dir.y) > 0.0005 ? dir.y : (dir.y >= 0.0 ? 0.0005 : -0.0005);
    vec2 limits = (vec2(BASE,TOP)-am_camera.y)/up;
    return vec2(max(0.0,min(limits.x,limits.y)),min(FARTHEST,max(limits.x,limits.y)));
}

// Puts the clouds together from four frames and more. What was there last time is followed to where it stands now, so the picture stays sharp and
// calm while the eye turns and moves. x and y: light, z: how much is covered, w: that times how far away it is in thousands of blocks. All of them
// fade together, so they may be mixed. Below 0: nobody has looked there, land is in front of it.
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
    ivec2 texel = ivec2(gl_FragCoord.xy), few = ivec2(vec2(textureSize(colortex7, 0))), now = turn();
    vec2 full = am_target.xy, at = vec2(texel-now)*0.5;
    ivec2 mid = ivec2(floor(at+0.5));
    vec4 low = vec4(1e9), high = vec4(-1e9), near = vec4(0.0), calm = vec4(0.0), own = vec4(0.0,0.0,0.0,-1.0);
    float sum = 0.0, all_ = 0.0;
    for (int i=0; i<9; ++i) {
        ivec2 q = clamp(mid+ivec2(i%3-1,i/3-1),ivec2(0),few-1);
        vec4 v = texelFetch(colortex7, q, 0);
        if (i == 4) own = v;
        if (v.w < 0.0) continue;
        vec2 away = at-vec2(q);
        float w = exp(-2.0*dot(away,away));
        near += v*w; sum += w;
        w = sqrt(sqrt(w)); calm += v*w; all_ += w;
        low = min(low,v); high = max(high,v);
    }
    if (sum <= 0.0) return vec4(0.0,0.0,0.0,-1.0);
    near /= sum; calm /= all_;
    vec3 ray = skyRay(gl_FragCoord.xy/full);
    // How far away it is. Where there is none, as far as the middle of the layer.
    vec2 span = cloudSpan(ray);
    float d = near.z > 0.004 ? near.w/near.z*1000.0 : min(0.5*(span.x+span.y),6000.0);
    // The eye has moved, and the wind has carried the clouds on.
    vec4 was = am_prevView*vec4(ray*d+am_moved+vec3((8192.0/3600.0)*am_timeStep,0.0,0.0),1.0);
    vec4 clip = am_prevProj*vec4(was.xyz,1.0);
    vec2 uv = clip.xy/max(clip.w,1e-5)*0.5+0.5;
    bool mine = all(equal(texel,mid*2+now));
    vec4 fresh = mine && own.w >= 0.0 ? own : near;
    if (clip.w <= 0.0 || any(lessThan(uv,vec2(0.0))) || any(greaterThan(uv,vec2(1.0)))) return calm;
    vec4 old = before(uv*full,full), lone = texture(colortex8, uv);
    if (lone.w < 0.0 || old.w < -0.0005) {
        // Beside what was hidden: only what is known there counts.
        old = texelFetch(colortex8, clamp(ivec2(uv*full),ivec2(0),ivec2(full)-1), 0);
        if (old.w < 0.0) return calm;
    }
    old = max(old,vec4(0.0));
    // Nothing leaves what stands around it now by much. A small puff is met by one ray and missed by the next, so there is some room.
    vec4 room = (high-low)*0.25+vec4(0.03,0.03,0.03,0.03);
    old = clamp(old,low-room,high+room);
    // A texel has a look of its own in every fourth frame. The mean goes over a fifth of a second whatever the frame rate is, and over less where the eye passes clouds quickly.
    float rush = smoothstep(0.0006,0.0060,length(am_moved)/max(d,1.0));
    float share = clamp(am_timeStep*4.0/0.20,0.07,0.40);
    // Since how many frames is this place in view? It came in at the edge the picture moves away from. Young ones have little behind them, so what they see now counts for more.
    vec2 here = gl_FragCoord.xy/full, move = here-uv, way = mix(1.0-here,here,step(0.0,move))/max(abs(move),vec2(1e-5));
    float young = 1.0/(1.0+min(way.x,way.y)*0.25);
    return mine ? mix(old,mix(fresh,calm,0.7*smoothstep(0.1,0.3,young)),max(max(share,young),0.5*rush)) : mix(old,calm,max(0.30*rush,0.5*smoothstep(0.1,0.4,young)));
}

layout(location = 0) out vec4 am_out;
void main() {
    am_uv = gl_FragCoord.xy * am_target.zw;
    am_out = am_run_0();
}
